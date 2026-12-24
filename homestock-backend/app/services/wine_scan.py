"""Read the bottles on a photo of a cellar shelf (POST /vins/scan).

Two 1min.ai calls (``onemin.py`` holds the key handling and error messages):

1. ``POST https://api.1min.ai/api/assets`` (multipart field ``asset``): the
   answer's ``asset.key`` (``images/2026_12_24_..._cave.jpg``) names the
   uploaded image;
2. ``POST https://api.1min.ai/api/chat-with-ai`` with the vision model and
   ``promptObject.attachments.images = [key]``. The text (a JSON object,
   sometimes wrapped in ```json fences) is in
   ``aiRecord.aiRecordDetail.resultObject[0]``, the credits in
   ``aiRecord.metadata.credit``.

Model: ``ONEMIN_MODEL_VISION`` (default ``gemini-3-flash-preview``: 3.7 s and
~7 000 credits on a 4-bottle photo, reads the labels and the price stickers;
gpt-5.4-mini cost twice as much and read less).

Everything below the HTTP calls is pure (no DB, no network) and unit-tested
in tests/test_wine_scan.py: JSON extraction, normalisation of each bottle to
the app's vocabulary (types Rouge / Blanc / Rosé / Champagne / Autre, price
"21,90 €"), merging of identical bottles, and the best-effort match with the
wines already in the cellar.

The owner's old handwritten notes on the bottles ("T 2016 88 2025") are
obsolete: the prompt tells the model to ignore them (and never to take a year
from them), and nothing handwritten is returned.
"""
from __future__ import annotations

import json
import logging
import os
import re
from dataclasses import dataclass
from datetime import datetime, timezone

import httpx

from . import onemin
from .wine_enrichment import EnrichmentError, _norm

log = logging.getLogger("homestock.wine_scan")

ASSETS_URL = "https://api.1min.ai/api/assets"
DEFAULT_VISION_MODEL = "gemini-3-flash-preview"
# The phone sends a JPEG already downscaled to ~2048 px (≈ 0.5–1.5 MB).
MAX_IMAGE_BYTES = 15 * 1024 * 1024
MAX_BOTTLES = 40

NOTHING_DETECTED_MESSAGE = (
    "Aucune bouteille de vin reconnue sur la photo. Reprends-la plus près, "
    "étiquettes bien visibles et sans reflet."
)
UNREADABLE_ANSWER_MESSAGE = (
    "La lecture des étiquettes a échoué (réponse illisible de 1min.ai). Réessaie."
)

SCAN_PROMPT = """Tu es sommelier et assistant d'inventaire de cave. Sur cette photo, identifie CHAQUE bouteille de vin visible (même partiellement), de gauche à droite.
Réponds UNIQUEMENT avec un JSON valide : {"bouteilles":[{"position":1,"nom":"nom du château/domaine + cuvée","domaine":"...","appellation":"...","classement":"Grand Cru Classé / Grand Cru / null","millesime":2009,"type":"rouge|blanc|rosé|effervescent|liquoreux","prix_etiquette":"prix lu sur une étiquette de prix (autocollant de caviste), ou null","confiance":"haute|moyenne|faible"}]}
Le millésime est l'année IMPRIMÉE sur l'étiquette ou la collerette. Ignore complètement les inscriptions manuscrites (feutre, stylo, crayon) sur les bouteilles ou les étiquettes : ce sont de vieilles notes personnelles, ne les recopie pas et n'en tire jamais le millésime ni aucun autre champ.
N'invente rien : si un champ est illisible, mets null. Ignore les bières et autres boissons."""


class ScanError(EnrichmentError):
    """The photo was read but holds nothing usable (HTTP 422)."""


# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

def vision_model() -> str:
    """ONEMIN_MODEL_VISION (read at call time), default gemini-3-flash-preview."""
    return os.environ.get("ONEMIN_MODEL_VISION", "").strip() or DEFAULT_VISION_MODEL


# ---------------------------------------------------------------------------
# Pure helpers: JSON extraction and normalisation
# ---------------------------------------------------------------------------

_FENCE = re.compile(r"```(?:json|JSON)?\s*(.*?)```", re.S)
_NULLS = {"", "null", "none", "n/a", "na", "nc", "inconnu", "inconnue", "illisible",
          "aucun", "aucune", "non visible", "-", "?", "…", "..."}


def extract_json(text: str):
    """The JSON object (or list) in a model answer: bare, inside ```json
    fences, or surrounded by prose. None when nothing parses."""
    if not isinstance(text, str):
        return None
    candidates: list[str] = []
    fenced = _FENCE.search(text)
    if fenced:
        candidates.append(fenced.group(1))
    candidates.append(text)
    for chunk in list(candidates):
        for open_c, close_c in (("{", "}"), ("[", "]")):
            start, end = chunk.find(open_c), chunk.rfind(close_c)
            if 0 <= start < end:
                candidates.append(chunk[start:end + 1])
    for candidate in candidates:
        try:
            parsed = json.loads(candidate.strip())
        except (json.JSONDecodeError, ValueError):
            continue
        if isinstance(parsed, (dict, list)):
            return parsed
    return None


def raw_bottles(parsed) -> list[dict]:
    """The list of bottle dicts of a parsed answer ({"bouteilles": [...]},
    another list-valued key, or a bare list)."""
    if isinstance(parsed, list):
        items = parsed
    elif isinstance(parsed, dict):
        items = parsed.get("bouteilles")
        if not isinstance(items, list):
            items = next((v for v in parsed.values() if isinstance(v, list)), [])
    else:
        items = []
    return [b for b in items if isinstance(b, dict)]


def clean_text(value, limit: int = 120) -> str | None:
    """Collapsed whitespace, None for empty / "null"-like values."""
    if value is None or isinstance(value, bool):
        return None
    text = " ".join(str(value).split()).strip(" .;,")
    if text.lower() in _NULLS:
        return None
    return text[:limit].rstrip() or None


def parse_vintage(value, *, current_year: int | None = None) -> int | None:
    """A plausible vintage (1900 … current year) or None."""
    year_now = current_year or datetime.now(timezone.utc).year
    year: int | None = None
    if isinstance(value, bool) or value is None:
        return None
    if isinstance(value, int):
        year = value
    elif isinstance(value, float) and value.is_integer():
        year = int(value)
    else:
        m = re.search(r"\b(19\d{2}|20\d{2})\b", str(value))
        year = int(m.group(1)) if m else None
    if year is None or not 1900 <= year <= year_now:
        return None
    return year


# The app's colours (WineTypes.ALL on Android).
_TYPE_RULES = (
    ("Champagne", re.compile(r"\b(?:champagne|effervescents?|mousseux|petillants?|cremant"
                             r"|sparkling|bulles?|prosecco|cava)\b")),
    ("Rosé", re.compile(r"\b(?:roses?|rosado|rosato|pink|clairet)\b")),
    # Sweet wines are white in the app's 5 colours (the analysis recognises
    # Sauternes & co. from the appellation).
    ("Blanc", re.compile(r"\b(?:blancs?|white|liquoreux|moelleux|doux|sweet)\b")),
    ("Rouge", re.compile(r"\b(?:rouges?|red|tinto|rosso)\b")),
)


def normalize_type(value, appellation: str | None = None) -> str | None:
    """Rouge / Blanc / Rosé / Champagne / Autre (None when unknown)."""
    text = _norm(clean_text(value))
    for label, pattern in _TYPE_RULES:
        if text and pattern.search(text):
            return label
    if re.search(r"\bchampagne\b", _norm(appellation)):
        return "Champagne"
    return "Autre" if text else None


_PRICE = re.compile(r"(\d{1,5})(?:\s*[.,€]\s*(\d{1,2}))?")


def parse_price(value) -> tuple[str | None, float | None]:
    """("21,90 €", 21.9) from a sticker text such as "21.90€", "€ 21,9",
    "21€90" or 21.9. Unparseable text is returned as read, with no value."""
    if value is None or isinstance(value, bool):
        return None, None
    if isinstance(value, (int, float)):
        amount = float(value)
    else:
        text = clean_text(value, limit=40)
        if text is None:
            return None, None
        # "1 250,00 €": drop the thousands separators first.
        compact = re.sub(r"(?<=\d)[ \u202f\xa0](?=\d{3}\b)", "", text)
        m = _PRICE.search(compact)
        if not m:
            return text, None
        cents = m.group(2) or "0"
        if len(cents) == 1:
            cents += "0"
        amount = int(m.group(1)) + int(cents) / 100
    if not 0 < amount < 100000:
        return None, None
    amount = round(amount, 2)
    formatted = f"{amount:.2f}".replace(".", ",") + " €"
    return formatted, amount


def normalize_confidence(value) -> str | None:
    text = _norm(clean_text(value))
    if text in ("haute", "high", "elevee", "forte", "bonne"):
        return "haute"
    if text in ("moyenne", "medium", "moderee", "moyen"):
        return "moyenne"
    if text in ("faible", "low", "basse"):
        return "faible"
    return None


def normalize_bottle(raw: dict, *, current_year: int | None = None) -> dict | None:
    """One bottle in the /vins/scan shape, or None when nothing identifies it."""
    nom = clean_text(raw.get("nom"))
    domaine = clean_text(raw.get("domaine"))
    appellation = clean_text(raw.get("appellation"))
    if not (nom or domaine or appellation):
        return None
    classement = clean_text(raw.get("classement"), limit=80)
    if classement and appellation and _norm(classement) in _norm(appellation):
        classement = None  # already part of the appellation
    prix_text, prix_value = parse_price(raw.get("prix_etiquette", raw.get("prix")))
    return {
        "nom": nom or domaine or appellation,
        "domaine": domaine,
        "appellation": appellation,
        "classement": classement,
        "millesime": parse_vintage(raw.get("millesime"), current_year=current_year),
        "type": normalize_type(raw.get("type"), appellation),
        "prix_etiquette": prix_text,
        "prix_achat": prix_value,
        "confiance": normalize_confidence(raw.get("confiance")),
        "quantite": 1,
        "existing_objet_id": None,
    }


def _bottle_key(b: dict) -> tuple:
    return (_norm(b.get("nom")), _norm(b.get("domaine")), _norm(b.get("appellation")),
            b.get("millesime"), b.get("type"))


def merge_duplicates(bottles: list[dict]) -> list[dict]:
    """Identical bottles (same name, domaine, appellation, vintage, colour)
    become one entry with quantite = how many were seen; order is kept."""
    merged: dict[tuple, dict] = {}
    for b in bottles:
        key = _bottle_key(b)
        if key in merged:
            first = merged[key]
            first["quantite"] += b.get("quantite") or 1
            for field in ("classement", "prix_etiquette", "prix_achat", "confiance"):
                if first.get(field) is None and b.get(field) is not None:
                    first[field] = b[field]
        else:
            merged[key] = dict(b)
    return list(merged.values())


def parse_scan_answer(text: str, *, current_year: int | None = None) -> list[dict]:
    """Model answer → normalised, merged bottles (possibly empty).
    Raises ScanError when the answer holds no JSON at all."""
    parsed = extract_json(text)
    if parsed is None:
        raise ScanError(UNREADABLE_ANSWER_MESSAGE)
    bottles = [
        b for b in (normalize_bottle(r, current_year=current_year) for r in raw_bottles(parsed))
        if b is not None
    ]
    return merge_duplicates(bottles)[:MAX_BOTTLES]


# ---------------------------------------------------------------------------
# Matching with the wines already in the cellar (pure)
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class CellarWine:
    objet_id: int
    nom: str | None
    domaine: str | None
    appellation: str | None
    millesime: int | None


_YEAR = re.compile(r"\b(?:18|19|20)\d{2}\b")
_GENERIC_PREFIX = re.compile(r"^(?:chateau|domaine|dom|ch)\s+")
_PARTICLE = re.compile(r"^(?:de la|de l|du|des|de|d)\s+")
_CLASSIFICATION = re.compile(
    r"\b(?:1er grand cru classe [ab]?|1er grand cru classe|grand cru classe(?: en 1855)?"
    r"|1er cru classe|cru classe|grand cru|1er cru|cru bourgeois(?: superieur| exceptionnel)?"
    r"|appellation(?: d origine)?|controlee|protegee|aoc|aop|en 1855)\b"
)


def identity_key(text: str | None) -> str:
    """Château / domaine / name, comparable: accents, case, years, the
    "Château" / "Domaine" prefix and a leading "de la"/"du" are dropped."""
    s = _YEAR.sub(" ", _norm(text))
    s = " ".join(s.split())
    s = _GENERIC_PREFIX.sub("", s)
    s = _PARTICLE.sub("", s)
    return s.strip()


def appellation_key(text: str | None) -> str:
    """Appellation without its classification words ("Saint-Émilion Grand
    Cru" and "Saint-Emilion" compare equal)."""
    s = _CLASSIFICATION.sub(" ", _norm(text))
    return " ".join(_YEAR.sub(" ", s).split())


def _identity_keys(nom, domaine, appellation) -> set[str]:
    own_app = appellation_key(appellation)
    keys = {identity_key(nom), identity_key(domaine)}
    # A name that is just the appellation ("Margaux 2009", generated by the
    # app when only the appellation was typed) identifies nothing.
    return {k for k in keys if k and k != own_app}


def find_existing(bottle: dict, cellar: list[CellarWine]) -> int | None:
    """Server id of the cellar wine this bottle most likely is: same
    normalised domaine or name, same appellation (classification ignored,
    or missing on one side) and same vintage. None when nothing matches."""
    keys = _identity_keys(bottle.get("nom"), bottle.get("domaine"), bottle.get("appellation"))
    if not keys:
        return None
    app = appellation_key(bottle.get("appellation"))
    vintage = bottle.get("millesime")
    best: tuple[int, int] | None = None
    for wine in cellar:
        if wine.millesime != vintage:
            continue
        if not keys & _identity_keys(wine.nom, wine.domaine, wine.appellation):
            continue
        wine_app = appellation_key(wine.appellation)
        if app and wine_app and app != wine_app:
            continue
        # Prefer an exact appellation match, then the oldest fiche.
        rank = (0 if app == wine_app else 1, wine.objet_id)
        if best is None or rank < best:
            best = rank
    return best[1] if best else None


def attach_matches(bottles: list[dict], cellar: list[CellarWine]) -> list[dict]:
    for b in bottles:
        b["existing_objet_id"] = find_existing(b, cellar)
    return bottles


# ---------------------------------------------------------------------------
# 1min.ai calls
# ---------------------------------------------------------------------------

def _headers(json_body: bool) -> dict:
    headers = {"Content-Type": "application/json"} if json_body else {}
    key = onemin.api_key()
    if key:
        headers["API-KEY"] = key
    return headers


def _response_json(resp: httpx.Response):
    try:
        return resp.json()
    except ValueError:
        log.warning("1min.ai HTTP %d, non-JSON body: %s", resp.status_code, resp.text[:200])
        return None


def asset_key_from(status: int, data, model: str) -> str:
    """The uploaded image's key, or raise EnrichmentError (French)."""
    if status >= 400 or not isinstance(data, dict) or data.get("errorCode"):
        raise EnrichmentError(
            "Envoi de la photo à 1min.ai refusé : " + onemin.error_message(status, data, model))
    asset = data.get("asset")
    key = asset.get("key") if isinstance(asset, dict) else None
    if not key:
        content = data.get("fileContent")
        key = content.get("path") if isinstance(content, dict) else None
    if not key:
        raise EnrichmentError("1min.ai n'a pas accepté la photo (réponse inattendue). Réessaie.")
    return str(key)


def vision_body(asset_key: str, model: str) -> dict:
    return {
        "type": "UNIFY_CHAT_WITH_AI",
        "model": model,
        "promptObject": {
            "prompt": SCAN_PROMPT,
            "attachments": {"images": [asset_key]},
        },
    }


async def _post(client: httpx.AsyncClient, url: str, **kwargs) -> httpx.Response:
    limit = onemin.timeout_s()
    try:
        return await client.post(url, **kwargs)
    except httpx.TimeoutException:
        raise EnrichmentError(
            f"1min.ai n'a pas répondu en {int(limit)} s. Réessaie dans un instant.") from None
    except httpx.ConnectError:
        raise EnrichmentError(
            "Impossible de joindre 1min.ai : vérifie l'accès Internet du NAS.") from None
    except httpx.HTTPError as exc:
        log.warning("1min.ai call failed: %r", exc)
        raise EnrichmentError(f"Appel à 1min.ai échoué : {type(exc).__name__}.") from None


@dataclass
class ScanResult:
    bottles: list[dict]
    credits: int | None
    model: str
    model_label: str


async def scan_image(content: bytes, content_type: str, filename: str = "cave.jpg",
                     *, model: str | None = None) -> ScanResult:
    """Upload the photo to 1min.ai, ask the vision model, return the
    normalised bottles (not yet matched with the cellar).

    Raises EnrichmentDisabled (no key), EnrichmentError (1min.ai failure,
    French message) or ScanError (no bottle recognised).
    """
    onemin.check_configured()
    model = model or vision_model()
    limit = onemin.timeout_s()
    timeout = httpx.Timeout(limit, connect=10.0)
    async with httpx.AsyncClient(timeout=timeout) as client:
        resp = await _post(client, ASSETS_URL, headers=_headers(json_body=False),
                           files={"asset": (filename, content, content_type)})
        asset_key = asset_key_from(resp.status_code, _response_json(resp), model)
        resp = await _post(client, onemin.ONEMIN_URL, headers=_headers(json_body=True),
                           json=vision_body(asset_key, model))
    text, credits, label = onemin.parse_response(resp.status_code, _response_json(resp), model)
    bottles = parse_scan_answer(text)
    log.info("Wine scan %s: %d bottle(s), %s credits", model, len(bottles), credits)
    if not bottles:
        raise ScanError(NOTHING_DETECTED_MESSAGE)
    return ScanResult(bottles=bottles, credits=credits, model=model,
                      model_label=onemin.model_label(model, fallback=label))
