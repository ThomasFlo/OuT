"""1min.ai client (AI aggregator) used by the wine analysis.

One POST per analysis to https://api.1min.ai/api/chat-with-ai with the
``API-KEY`` header. The answer text is in
``aiRecord.aiRecordDetail.resultObject[0]``, the credits spent in
``aiRecord.metadata.credit`` and the model's display name in
``aiRecord.modelDetail.name``. Errors come back as
``{"errorCode": "...", "message": "..."}`` with a 4xx/5xx status.

Env vars (read at call time, so a redeploy with a new .env is enough):

* ``ONEMIN_API_KEY``        — the key (required in production);
* ``ONEMIN_MODEL_STANDARD`` — model of the "standard" tier (default ``sonar``,
  Perplexity Sonar, web-grounded, ~1 750 credits per analysis);
* ``ONEMIN_MODEL_PRO``      — "pro" tier (default ``sonar-pro``, ~15 000);
* ``ONEMIN_MODEL_EXTRA``    — "extra" tier (default ``gpt-5.5`` + web search);
* ``ONEMIN_MODEL_VISION``   — photo scan of a shelf, POST /vins/scan (default
  ``gemini-3-flash-preview``, see wine_scan.py);
* ``ONEMIN_WEB_SEARCH``     — ``auto`` (default: off for ``sonar*`` models,
  which already search the web themselves, on for the others), ``true`` or
  ``false`` (all tiers);
* ``ONEMIN_TIMEOUT_S``      — HTTP timeout of one call (default 120 s);
* ``ONEMIN_ALLOW_NO_KEY=1`` — tests only: call without a key (a proxy adds it).
"""
from __future__ import annotations

import logging
import os

import httpx

from .wine_enrichment import EnrichmentDisabled, EnrichmentError

log = logging.getLogger("homestock.onemin")

ONEMIN_URL = "https://api.1min.ai/api/chat-with-ai"
DEFAULT_TIMEOUT_S = 120.0

# tier -> (env var, default model)
TIER_MODELS: dict[str, tuple[str, str]] = {
    "standard": ("ONEMIN_MODEL_STANDARD", "sonar"),
    "pro": ("ONEMIN_MODEL_PRO", "sonar-pro"),
    "extra": ("ONEMIN_MODEL_EXTRA", "gpt-5.5"),
}

MISSING_KEY_MESSAGE = (
    "Clé 1min.ai manquante : ajoute ONEMIN_API_KEY dans le fichier .env du NAS "
    "puis redéploie."
)

# Display names for the models we recommend (for other models, the name
# 1min.ai returns in its answers is used once seen, else the model id).
MODEL_LABELS: dict[str, str] = {
    "sonar": "Perplexity Sonar",
    "sonar-pro": "Perplexity Sonar Pro",
    "gemini-3-flash-preview": "Gemini 3 Flash",
    "mistral-medium-latest": "Mistral Medium",
    "gpt-5.4-mini": "GPT-5.4 mini",
    "gpt-5.5": "GPT-5.5",
    "deepseek-v4-pro": "DeepSeek V4 Pro",
    "qwen3.7-plus": "Qwen3.7 Plus",
}

# Credits per wine analysis measured with the analysis prompt (December
# 2026): (without web search, with web search or None if not measured).
# Only used until the database holds real runs of the model (see
# GET /vins/enrich/info). gpt-5.5 + web: 89 775 credits in 11 s.
BENCHMARK_CREDITS: dict[str, tuple[int, int | None]] = {
    "sonar": (1750, None),
    "sonar-pro": (15000, None),
    "gemini-3-flash-preview": (2600, 6600),
    "mistral-medium-latest": (1850, 5200),
    "gpt-5.4-mini": (4300, None),
    "gpt-5.5": (55000, 90000),
    "deepseek-v4-pro": (27000, None),
    "qwen3.7-plus": (11000, None),
}
DEFAULT_ESTIMATE = 5000
# Web search typically adds 2 600 – 4 000 credits (benchmark).
WEB_SEARCH_EXTRA = 3500

# Display names returned by 1min.ai, remembered for /vins/enrich/info.
_seen_labels: dict[str, str] = {}


# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

def api_key() -> str:
    return os.environ.get("ONEMIN_API_KEY", "").strip()


def allow_no_key() -> bool:
    return os.environ.get("ONEMIN_ALLOW_NO_KEY", "").strip().lower() in ("1", "true", "yes", "oui")


def is_configured() -> bool:
    return bool(api_key()) or allow_no_key()


def check_configured() -> None:
    """Raise EnrichmentDisabled (HTTP 503 / stream code "disabled") when the
    key is missing."""
    if not is_configured():
        raise EnrichmentDisabled(MISSING_KEY_MESSAGE)


def tier_model(tier: str) -> str:
    """1min.ai model of a tier ("standard", "pro" or "extra")."""
    env, default = TIER_MODELS[tier]
    return os.environ.get(env, "").strip() or default


def timeout_s() -> float:
    raw = os.environ.get("ONEMIN_TIMEOUT_S", "").strip()
    try:
        return max(10.0, float(raw)) if raw else DEFAULT_TIMEOUT_S
    except ValueError:
        log.warning("ONEMIN_TIMEOUT_S=%r invalide, %ss utilisé", raw, DEFAULT_TIMEOUT_S)
        return DEFAULT_TIMEOUT_S


def web_search_enabled(model: str) -> bool:
    """ONEMIN_WEB_SEARCH: "auto" (default) = off for sonar* (Perplexity
    already searches the web, paying twice is useless), on otherwise."""
    raw = os.environ.get("ONEMIN_WEB_SEARCH", "").strip().lower()
    if raw in ("1", "true", "yes", "oui", "on"):
        return True
    if raw in ("0", "false", "no", "non", "off"):
        return False
    if raw not in ("", "auto"):
        log.warning("ONEMIN_WEB_SEARCH=%r invalide, « auto » utilisé", raw)
    return not model.lower().startswith("sonar")


def model_label(model: str, fallback: str | None = None) -> str:
    """Display name: our table first (stable labels), then the name 1min.ai
    returned (``fallback`` or remembered), else the model id."""
    return MODEL_LABELS.get(model) or fallback or _seen_labels.get(model) or model


def tier_label(tier: str, model: str, web_search: bool) -> str:
    """"Standard · Perplexity Sonar", "Extra · GPT-5.5 + web"."""
    name = {"standard": "Standard", "pro": "Pro", "extra": "Extra"}.get(tier, tier.capitalize())
    return f"{name} · {model_label(model)}" + (" + web" if web_search else "")


def static_estimate(model: str, web_search: bool) -> int:
    """Benchmark credits for one analysis (DEFAULT_ESTIMATE if unknown)."""
    base, web = BENCHMARK_CREDITS.get(model, (DEFAULT_ESTIMATE, None))
    if web_search:
        return web if web is not None else base + WEB_SEARCH_EXTRA
    return base


def round_credits(value: float) -> int:
    """Round for display: to the hundred from 1 000 up, else to the ten."""
    step = 100 if value >= 1000 else 10
    return int(value / step + 0.5) * step


# ---------------------------------------------------------------------------
# HTTP call
# ---------------------------------------------------------------------------

def build_body(prompt: str, model: str, web_search: bool) -> dict:
    return {
        "type": "UNIFY_CHAT_WITH_AI",
        "model": model,
        "promptObject": {
            "prompt": prompt,
            "settings": {
                "webSearchSettings": {
                    "webSearch": bool(web_search),
                    "numOfSite": 3,
                    "maxWord": 800,
                },
            },
        },
    }


def _error_text(data) -> tuple[str, str]:
    """(errorCode, message) of a 1min.ai error body (either may be "")."""
    if not isinstance(data, dict):
        return "", ""
    code = str(data.get("errorCode") or data.get("code") or "").strip()
    message = data.get("message") or data.get("error") or data.get("detail") or ""
    if isinstance(message, dict):
        message = message.get("message") or ""
    elif isinstance(message, list):
        message = "; ".join(str(m) for m in message)
    return code, " ".join(str(message).split())[:200]


def error_message(status: int, data, model: str) -> str:
    """French, actionable message for a failed 1min.ai call."""
    code, message = _error_text(data)
    haystack = f"{code} {message}".lower()
    detail = f" ({message})" if message else ""
    key_msg = (f"Clé 1min.ai refusée (HTTP {status}){detail}. Vérifie ONEMIN_API_KEY "
               "dans le fichier .env du NAS puis redéploie.")
    credits_msg = (f"Crédits 1min.ai insuffisants (HTTP {status}){detail}. "
                   "Recharge le compte 1min.ai puis réessaie.")
    rate_msg = (f"Trop de demandes envoyées à 1min.ai (HTTP {status}){detail}. "
                "Réessaie dans une minute.")
    if code == "UNSUPPORTED_MODEL" or "not supported" in haystack:
        return (f"Modèle « {model} » refusé par 1min.ai{detail}. "
                "Change ONEMIN_MODEL dans le fichier .env du NAS puis redéploie.")
    if status in (401, 403):
        return key_msg
    if status == 402:
        return credits_msg
    if status == 429:
        return rate_msg
    if any(w in haystack for w in ("credit", "insufficient", "balance", "quota")):
        return credits_msg
    if any(w in haystack for w in ("api key", "api_key", "apikey", "unauthorized",
                                   "forbidden", "invalid key")):
        return key_msg
    if any(w in haystack for w in ("rate limit", "too many")):
        return rate_msg
    if status >= 500:
        return f"1min.ai est indisponible (HTTP {status}){detail}. Réessaie plus tard."
    suffix = f", {code}" if code else ""
    return f"1min.ai a renvoyé une erreur (HTTP {status}{suffix}){detail}. Réessaie."


def parse_response(status: int, data, model: str) -> tuple[str, int | None, str | None]:
    """(text, credits, model display name) of a 1min.ai answer, or raise
    EnrichmentError with a French message."""
    if status >= 400 or not isinstance(data, dict) or data.get("errorCode"):
        raise EnrichmentError(error_message(status, data, model))
    record = data.get("aiRecord")
    if not isinstance(record, dict):
        raise EnrichmentError(error_message(status if status >= 400 else 502, data, model))
    rec_status = str(record.get("status") or "SUCCESS").upper()
    if rec_status != "SUCCESS":
        raise EnrichmentError(f"1min.ai n'a pas pu répondre (statut {rec_status}). Réessaie.")
    detail = record.get("aiRecordDetail") or {}
    result = detail.get("resultObject") if isinstance(detail, dict) else None
    if isinstance(result, list):
        text = result[0] if result else ""
    else:
        text = result or ""
    text = text if isinstance(text, str) else str(text)
    if not text.strip():
        raise EnrichmentError("1min.ai a renvoyé une réponse vide. Réessaie.")
    metadata = record.get("metadata") or {}
    credits = metadata.get("credit") if isinstance(metadata, dict) else None
    try:
        credits = int(round(float(credits))) if credits is not None else None
    except (TypeError, ValueError):
        credits = None
    model_detail = record.get("modelDetail") or {}
    label = model_detail.get("name") if isinstance(model_detail, dict) else None
    label = str(label).strip() if label else None
    return text, credits, label or None


async def onemin_chat(prompt: str, model: str, web_search: bool) -> tuple[str, int | None, str | None]:
    """One 1min.ai chat call: returns (text, credits used, model display name).

    Raises EnrichmentDisabled when no key is configured and EnrichmentError
    (French message) for any network / API failure.
    """
    check_configured()
    headers = {"Content-Type": "application/json"}
    key = api_key()
    if key:
        headers["API-KEY"] = key
    body = build_body(prompt, model, web_search)
    limit = timeout_s()
    timeout = httpx.Timeout(limit, connect=10.0)
    try:
        async with httpx.AsyncClient(timeout=timeout) as client:
            resp = await client.post(ONEMIN_URL, json=body, headers=headers)
    except httpx.TimeoutException:
        raise EnrichmentError(
            f"1min.ai n'a pas répondu en {int(limit)} s. Réessaie dans un instant.") from None
    except httpx.ConnectError:
        raise EnrichmentError(
            "Impossible de joindre 1min.ai : vérifie l'accès Internet du NAS.") from None
    except httpx.HTTPError as exc:
        log.warning("1min.ai call failed: %r", exc)
        raise EnrichmentError(f"Appel à 1min.ai échoué : {type(exc).__name__}.") from None
    try:
        data = resp.json()
    except ValueError:
        data = None
        log.warning("1min.ai HTTP %d, non-JSON body: %s", resp.status_code, resp.text[:200])
    text, credits, label = parse_response(resp.status_code, data, model)
    if label:
        _seen_labels[model] = label
    log.info("1min.ai %s (web=%s): %d chars, %s credits",
             model, web_search, len(text), credits)
    return text, credits, label
