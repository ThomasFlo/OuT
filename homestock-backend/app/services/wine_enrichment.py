"""Wine enrichment: drinking window + sommelier note + food pairings.

The user picks a tier for each analysis (``?tier=``, default ``standard``):

* ``standard`` / ``pro`` / ``extra`` — one call to 1min.ai
  (``app/services/onemin.py``; models ONEMIN_MODEL_STANDARD / _PRO / _EXTRA,
  default sonar / sonar-pro / gpt-5.5). The answer is a JSON object
  (summary, apogee/keeping years, pairings, confidence). Its years are kept
  when they are coherent (vintage ≤ min ≤ max ≤ keep, keep − vintage ≤ 60),
  otherwise the ``compute_window()`` estimate is used. A failed call saves
  nothing.
* ``local`` (discouraged, needs the opt-in Ollama container) — the
  historical path: the local Ollama model only writes the note and the
  pairings (short prompt, JSON-schema constrained output, server-side
  deadline); the years always come from ``compute_window()``. If
  ``OLLAMA_BASE_URL`` is empty, it raises EnrichmentDisabled (HTTP 503 /
  stream error code "disabled").

``compute_window()`` is pure Python. It maps colour + appellation/domaine
(+ the cuvée or lieu-dit read in the fiche name) to an ageing profile
(offsets in years after the vintage) taken from a lookup table, then
applies the label modifiers (vieilles vignes, fût de chêne, noted climats…)
and a small vintage chart for the main red regions, so the estimate is
instant, reproducible and never absurd. It is streamed to the phone at once
and is the fallback when the LLM's years are unusable.

Each provider has its own concurrency gate (Ollama: one analysis at a time,
1min.ai: two), with ``queued`` / ``ping`` events while waiting.

Env vars: ONEMIN_* (see onemin.py); for the local tier OLLAMA_BASE_URL,
OLLAMA_MODEL, LLM_KEEP_ALIVE (default "30m"), LLM_DEADLINE_S (default 170),
LLM_NUM_THREAD (optional int).
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import time
import unicodedata
from contextlib import aclosing
from dataclasses import dataclass, field, replace
from typing import Awaitable, Callable

import httpx

log = logging.getLogger("homestock.wine_enrichment")


# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

# Analysis tiers, chosen by the user for each analysis (?tier=...).
# standard / pro / extra go to 1min.ai (model per tier, see onemin.py);
# local is the historical Ollama pipeline (opt-in container, discouraged).
TIER_STANDARD, TIER_PRO, TIER_EXTRA, TIER_LOCAL = "standard", "pro", "extra", "local"
ONEMIN_TIERS = (TIER_STANDARD, TIER_PRO, TIER_EXTRA)
TIERS = (*ONEMIN_TIERS, TIER_LOCAL)
DEFAULT_TIER = TIER_STANDARD
TIER_NAMES = {TIER_STANDARD: "Standard", TIER_PRO: "Pro", TIER_EXTRA: "Extra",
              TIER_LOCAL: "Local"}
LOCAL_TIER_LABEL = "Local · gratuit (déconseillé)"
LOCAL_TIER_NOTE = ("Lent et peu fiable sur le NAS ; nécessite le conteneur Ollama "
                   "(docker compose --profile local-llm up -d).")


def normalize_tier(raw: str | None) -> str:
    """The tier named by ``raw`` (None/blank → DEFAULT_TIER).
    Raises ValueError for an unknown tier."""
    tier = (raw or "").strip().lower() or DEFAULT_TIER
    if tier not in TIERS:
        raise ValueError(tier)
    return tier


DEFAULT_BASE_URL = "http://homestock-ollama:11434"
DEFAULT_MODEL = "llama3.2:3b"
PING_INTERVAL_S = 15.0


def _env_float(name: str, default: float, minimum: float) -> float:
    raw = os.environ.get(name, "").strip()
    if not raw:
        return default
    try:
        return max(minimum, float(raw))
    except ValueError:
        log.warning("%s=%r invalide, valeur par défaut %s utilisée", name, raw, default)
        return default


def _env_int_opt(name: str) -> int | None:
    raw = os.environ.get(name, "").strip()
    if not raw:
        return None
    try:
        value = int(raw)
    except ValueError:
        log.warning("%s=%r invalide, ignoré", name, raw)
        return None
    return value if value > 0 else None


def _keep_alive(raw: str) -> str | int:
    # Ollama accepts a duration string ("30m") or a number of seconds; a bare
    # "-1" must be sent as a number or Ollama rejects it.
    raw = raw.strip() or "30m"
    return int(raw) if re.fullmatch(r"-?\d+", raw) else raw


def ollama_base_url() -> str | None:
    base = os.environ.get("OLLAMA_BASE_URL", DEFAULT_BASE_URL).strip().rstrip("/")
    return base or None


def _model_name() -> str:
    return os.environ.get("OLLAMA_MODEL", DEFAULT_MODEL).strip() or DEFAULT_MODEL


# Resolved once so the pre-warm, the enrichment call and the
# `enrichment_source` column all agree.
MODEL = _model_name()
# The NAS swaps under memory pressure: let Ollama unload the model after a
# while instead of pinning ~2 GB forever (keep_alive=-1).
LLM_KEEP_ALIVE = _keep_alive(os.environ.get("LLM_KEEP_ALIVE", "30m"))
# Total budget of one analysis, measured once it holds the LLM slot.
LLM_DEADLINE_S = _env_float("LLM_DEADLINE_S", 170.0, minimum=10.0)
LLM_NUM_THREAD = _env_int_opt("LLM_NUM_THREAD")

# Shared by the enrichment call AND the startup pre-warm: Ollama reloads the
# model whenever num_ctx / num_thread differ between two requests, which used
# to make the pre-warm useless (512 vs 2048).
OPTIONS: dict = {
    "temperature": 0.3,
    # ~150 system + ~80 user + 300 generated tokens fit comfortably.
    "num_ctx": 1024,
    "num_predict": 300,
}
if LLM_NUM_THREAD:
    OPTIONS["num_thread"] = LLM_NUM_THREAD

SYSTEM_PROMPT = (
    "Tu es sommelier. Réponds uniquement en JSON : "
    '{"summary": "...", "pairings_ideal": ["..."], "pairings_possible": ["..."]}.\n'
    "summary : 2 à 4 phrases en français sur le style du vin (robe, arômes, "
    "bouche), cohérentes avec la fenêtre de dégustation fournie ; "
    "ne cite aucune autre année.\n"
    "pairings_ideal : 3 plats ; pairings_possible : 2 plats ; en français, "
    "minuscules sauf noms propres.\n"
    "Si tu ne connais pas ce vin, reste général sur son appellation, "
    "sans rien inventer sur le domaine."
)

# Ollama structured outputs: the grammar forces exactly these keys, in this
# order (summary first so it can be streamed to the phone as it is typed).
RESPONSE_SCHEMA: dict = {
    "type": "object",
    "properties": {
        "summary": {"type": "string"},
        "pairings_ideal": {"type": "array", "items": {"type": "string"}, "maxItems": 4},
        "pairings_possible": {"type": "array", "items": {"type": "string"}, "maxItems": 3},
    },
    "required": ["summary", "pairings_ideal", "pairings_possible"],
}


def _chat_payload(user_prompt: str, *, stream: bool, prewarm: bool = False) -> dict:
    options = dict(OPTIONS)
    if prewarm:
        options["num_predict"] = 1
    payload: dict = {
        "model": MODEL,
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": user_prompt},
        ],
        "stream": stream,
        "keep_alive": LLM_KEEP_ALIVE,
        "options": options,
    }
    if not prewarm:
        payload["format"] = RESPONSE_SCHEMA
    if MODEL.lower().rsplit("/", 1)[-1].startswith("qwen3"):
        # Qwen3 "thinks" first by default: minutes of hidden tokens on a CPU.
        payload["think"] = False
    return payload


def prewarm_payload() -> dict:
    """/api/chat body for the startup pre-warm (same model/options/keep_alive
    and system prompt as a real analysis, so the model and the prompt prefix
    are already loaded when the first user asks)."""
    return _chat_payload("Vin : Bourgogne 2020\nType : Rouge", stream=False, prewarm=True)


# The Ollama container is optional (compose profile "local-llm"): probe it
# quickly and remember the answer for a minute (GET /vins/enrich/info is
# called each time a wine fiche opens).
OLLAMA_PROBE_TIMEOUT_S = 1.5
OLLAMA_PROBE_TTL_S = 60.0
_ollama_probe: tuple[float, bool] | None = None


async def ollama_available(*, use_cache: bool = True) -> bool:
    """True when OLLAMA_BASE_URL is set and GET {base}/api/tags answers 200
    within ~1.5 s. Never raises."""
    global _ollama_probe
    base = ollama_base_url()
    if not base:
        return False
    now = time.monotonic()
    if use_cache and _ollama_probe is not None and now - _ollama_probe[0] < OLLAMA_PROBE_TTL_S:
        return _ollama_probe[1]
    try:
        timeout = httpx.Timeout(OLLAMA_PROBE_TIMEOUT_S)
        async with httpx.AsyncClient(timeout=timeout) as client:
            resp = await asyncio.wait_for(client.get(f"{base}/api/tags"),
                                          OLLAMA_PROBE_TIMEOUT_S + 0.5)
        ok = resp.status_code == 200
    except asyncio.CancelledError:
        raise
    except Exception:  # noqa: BLE001 — unreachable, DNS failure, timeout…
        ok = False
    _ollama_probe = (time.monotonic(), ok)
    return ok


# ---------------------------------------------------------------------------
# Deterministic drinking window
# ---------------------------------------------------------------------------

ROUGE, BLANC, ROSE, EFF, LIQ, MUT = (
    "rouge", "blanc", "rose", "effervescent", "liquoreux", "mute",
)
# Years further than this after the vintage are never produced by
# compute_window() and are rejected as absurd in an LLM answer.
MAX_KEEP_YEARS = 60


def _alt(*words: str) -> re.Pattern[str]:
    """Whole-word alternation on normalised text (fragments may be regexes)."""
    return re.compile(r"\b(?:" + "|".join(words) + r")\b")


_ANY = re.compile("")


def _norm(*parts: str | None) -> str:
    """Accent-stripped, lowercase, punctuation-free text with a few label
    abbreviations expanded (St → saint, 1ère/premier → 1er, GCC)."""
    s = " ".join(p for p in parts if p)
    s = s.replace("œ", "oe").replace("Œ", "oe").replace("æ", "ae").replace("Æ", "ae")
    s = unicodedata.normalize("NFKD", s)
    s = "".join(c for c in s if not unicodedata.combining(c)).lower()
    s = re.sub(r"[^a-z0-9]+", " ", s)
    s = re.sub(r"\bste\b", "sainte", s)
    s = re.sub(r"\bst\b", "saint", s)
    s = re.sub(r"\b(?:premiers?|premieres?|1ers?|1eres?|1re)\b", "1er", s)
    s = re.sub(r"\bgcc\b", "grand cru classe", s)
    return " ".join(s.split())


@dataclass(frozen=True)
class _Rule:
    label: str
    colours: frozenset
    # Years after the vintage: (apogee start, apogee end, keep until), for an
    # average vintage and a classic cuvée of a good producer.
    offsets: tuple[int, int, int]
    match: re.Pattern[str]
    requires: tuple[re.Pattern[str], ...] = ()
    unless: re.Pattern[str] | None = None
    strict: bool = False     # an unknown colour (type "Autre") cannot match
    cru: bool = False        # tier already includes "grand cru / 1er cru" and oak ageing
    modifiers: bool = True   # Vieilles Vignes / Réserve / fût / cru bumps allowed
    generic: bool = False    # fallback: no family label, never anchors a wine
    region: str = ""         # set by _region(); "" = no region (never blocked)
    chart: str | None = None  # key of _VINTAGE_STEPS when the vintage matters

    def matches(self, text: str, colour: str | None) -> bool:
        if colour is None:
            if self.strict:
                return False
        elif colour not in self.colours:
            return False
        if not self.match.search(text):
            return False
        if any(not p.search(text) for p in self.requires):
            return False
        return not (self.unless and self.unless.search(text))


def _r(label: str, colours, offsets, match, **kw) -> _Rule:
    if isinstance(match, (tuple, list)):
        match = _alt(*match)
    kw["requires"] = tuple(_alt(*p) if isinstance(p, (tuple, list)) else p
                           for p in kw.get("requires", ()))
    if isinstance(kw.get("unless"), (tuple, list)):
        kw["unless"] = _alt(*kw["unless"])
    return _Rule(label, frozenset(colours), offsets, match, **kw)


def _region(name: str, *rules: _Rule, chart: str | None = None) -> tuple[_Rule, ...]:
    """Tag a block of rules with its region (and a default vintage chart)."""
    return tuple(replace(r, region=name, chart=r.chart or chart) for r in rules)


_R, _B, _RO = {ROUGE}, {BLANC}, {ROSE}

# --- colour markers (strong words that override / complete the type) -------

_MUT_WORDS = (
    "porto", "vintage port", "tawny", "colheita", "lbv", "late bottled",
    "banyuls", r"maury(?! sec)", "rivesaltes", "vin doux naturel", "vdn",
    "muscat de beaumes de venise", "muscat de frontignan", "muscat de lunel",
    "muscat de mireval", "muscat de saint jean de minervois", "muscat du cap corse",
    "muscat de rivesaltes", "pineau des charentes", "floc de gascogne", "macvin",
    "xeres", "jerez", "sherry", "manzanilla", "oloroso", "amontillado",
    "madere", "madeira", "marsala", "rancio",
)
# Not the Cognac crus, nor « Champagne », a climat of Fleurie.
_CHAMPAGNE = r"(?<!fine )(?<!grande )(?<!petite )(?<!fleurie )champagne"
_CHAMPAGNE_HOUSES = (
    "moet", "chandon", "veuve clicquot", "clicquot", "ruinart", "krug",
    "bollinger", "taittinger", "laurent perrier", "pol roger", "roederer",
    "mumm", "heidsieck", "lanson", "deutz", "billecart", "pommery", "gosset",
    "drappier", "jacquesson", "perrier jouet", "feuillatte", "henriot",
    "philipponnat", "ayala", "duval leroy", "canard duchene", "de venoge",
    "thienot", "selosse", "egly ouriet", "larmandier", "agrapart", "vilmart",
    "bruno paillard", "delamotte", "joseph perrier", "dom perignon",
)
_CHAMPAGNE_CTX = (_CHAMPAGNE, *_CHAMPAGNE_HOUSES)
_EFF_WORDS = (
    *_CHAMPAGNE_CTX, "cremant", "mousseux", "petillant",
    "pet nat", "petnat", "prosecco", "cava", "franciacorta", "spumante", "sekt",
    r"(?<!d )asti", "moscato d asti", "lambrusco", "blanquette de limoux",
    "clairette de die", "methode traditionnelle", "methode champenoise",
    "brut", "extra brut", "brut nature",
)
_LIQ_WORDS = (
    "moelleux", "liquoreux", "doux", "sauternes", "barsac", "yquem",
    "coteaux du layon", "bonnezeaux", "quarts de chaume", "coteaux de l aubance",
    "monbazillac", "loupiac", "sainte croix du mont", "saussignac", "cerons",
    # Cadillac is sweet; « Cadillac Côtes de Bordeaux » is a dry red.
    r"cadillac(?! cotes de bordeaux)",
    "vendanges? tardives?", "selection de grains nobles", "sgn", "tokaji?",
    "tokay aszu", "aszu", "vin de paille", "beerenauslese",
    "trockenbeerenauslese", "eiswein", "icewine", "passerille",
)
_MUT_MARK = _alt(*_MUT_WORDS)
_EFF_MARK = _alt(*_EFF_WORDS)
_LIQ_MARK = _alt(*_LIQ_WORDS)
_ROSE_MARK = _alt("rose", "rosado", "rosato", "clairet", "tavel")

_TYPE_COLOURS = (
    (MUT, _alt("mutes?", "fortifies?", "vdn", "vin doux naturel", "porto", "port",
               "xeres", "sherry", "madere")),
    (EFF, _alt("champagne", "effervescents?", "mousseux", "petillants?",
               "cremant", "sparkling", "bulles?", "prosecco", "cava")),
    (LIQ, _alt("liquoreux", "moelleux", "doux", "sweet", "dessert")),
    (ROSE, _alt("roses?", "rosado", "rosato", "pink")),
    (BLANC, _alt("blancs?", "white", "blanco", "bianco")),
    (ROUGE, _alt("rouges?", "red", "tinto", "rosso")),
)

# --- Beaujolais vocabulary ---------------------------------------------------

# Noted climats that growers bottle apart: a parcel selection keeps a little
# longer than the estate's plain cuvée (+10 %). Deliberately absent: Morgon
# « Côte du Py » / « Javernières » (own rule, the cru's longest keepers) and
# Morgon « Les Charmes », « Douby », « Les Micouds » (the most supple,
# earliest-drinking Morgons: no bonus). Any « Clos » counts.
_BEAUJOLAIS_CLIMATS = (
    "grands? cras", "corcelette",                                    # Morgon
    "rochegres", "la rochelle", "champ de cour", "thorins",          # Moulin-à-Vent
    "carquelins?", "verillats", "rouchaux",
    "chapelle des bois", "roilette", "moriers", "poncie",            # Fleurie
    "grille midi", "la madone", "garants", "garands", "montgenas",
    "chanoriers", "mouilles", "capitans", "beauvernay", "bottiere",  # Juliénas
    "vayolette",
    "blemonts", "brureaux",                                          # Chénas
    "pisse vieille", "sept vignes", "zaccharie", "godefroy",         # (Côte de) Brouilly
    "cote de besset", "en paradis",                                  # Saint-Amour
    "chatenay", "vallieres",                                         # Chiroubles, Régnié
    "clos",
)

# --- Bourgogne vocabulary ----------------------------------------------------

_BURG_NUITS_VILLAGES = (
    "gevrey chambertin", "morey saint denis", "chambolle musigny", "vougeot",
    "vosne romanee", "nuits saint georges",
)
_BURG_BEAUNE_VILLAGES = (
    "pommard", "volnay", r"(?<!cotes de )(?<!cote de )beaune", "aloxe corton",
    "savigny les beaune", "chorey les beaune", "monthelie", "auxey duresses",
    "santenay", "chassagne montrachet", "pernand vergelesses", "ladoix",
    "saint romain", "saint aubin", "maranges", "blagny",
    "cote de beaune villages",
    # Lighter Côte de Nuits villages keep like a Côte de Beaune.
    "fixin", "marsannay", "cote de nuits villages",
)
_BURG_CHALONNAISE = ("mercurey", "givry", "rully", "montagny")
_BURG_ROUGE_VILLAGES = (*_BURG_NUITS_VILLAGES, *_BURG_BEAUNE_VILLAGES,
                        "mercurey", "givry", "rully")
_BURG_CTX_ROUGE = _alt(*_BURG_ROUGE_VILLAGES, "bourgogne", "cote d or",
                       "hautes cotes de nuits", "hautes cotes de beaune")
_BURG_CTX_BLANC = _alt(*_BURG_ROUGE_VILLAGES, "meursault", "puligny montrachet",
                       "montagny", "bourgogne", "cote d or")
_BURG_GC_ROUGE = (
    r"(?<!gevrey )chambertin", r"(?<!chambolle )musigny", "clos de vougeot",
    "clos vougeot", "richebourg", "romanee conti", "romanee saint vivant",
    "la romanee", "la tache", "grands echezeaux", r"(?<!flagey )echezeaux",
    "bonnes mares", "clos de tart", "clos de la roche", "clos saint denis",
    "clos des lambrays", "la grande rue",
    # Corton-Charlemagne is white: never a red grand cru, even without colour.
    r"(?<!aloxe )(?<!ladoix )(?<!pernand )corton(?! charlemagne)",
)
_BURG_GC_BLANC = (
    r"(?<!puligny )(?<!chassagne )montrachet", "corton charlemagne",
    "charlemagne", r"(?<!aloxe )(?<!ladoix )(?<!pernand )corton",
)
_CHABLIS_GRANDS_CRUS = (
    "grand cru", "vaudesir", "valmur", "blanchots?", "bougros", "preuses",
    "grenouilles", "les clos", "moutonne",
)
_CHABLIS_1ERS_CRUS = (
    "1er cru", "montee de tonnerre", "fourchaume",
    "mont de milieu", "vaillons", "montmains", "vaucoupin", "cote de lechet",
    "beauroy", "vosgros", "butteaux", "sechets?", "beugnons", "melinots",
    "vau de vey", "vaulorent", "l homme mort", "les lys", "troesmes",
)

_BORDEAUX_ICONS = (
    r"lafite(?: rothschild)?", r"chateau latour(?! martillac| a pomerol)",
    "chateau margaux", "mouton rothschild", r"(?<!larrivet )haut brion",
    "petrus", "cheval blanc", "ausone", "1er grand cru classe",
)
_BORDEAUX_SECOND_WINES = (
    "carruades", "forts de latour", "pavillon rouge", "petit mouton",
    "clarence de haut brion", "petit cheval", "chapelle d ausone",
)
_MEDOC_GRAVES = ("pauillac", "margaux", "saint julien", "saint estephe",
                 "haut medoc", "medoc", "listrac", "moulis", "pessac leognan",
                 "graves")
_SAINT_EMILION = r"(?<!montagne )(?<!lussac )(?<!puisseguin )(?<!georges )saint emilion"

_CHAMPAGNE_PRESTIGE = (
    "dom perignon", "cristal", "krug", "grande annee", "comtes de champagne",
    "belle epoque", "grande dame", "sir winston churchill",
    "clos des goisses", "dom ruinart", "grand siecle", "cuvee louise",
    "noble cuvee", "clos du mesnil", "cuvee william deutz", "amour de deutz",
)
# Words and non-vintage cuvée names of the big houses.
_CHAMPAGNE_NV = (
    "bsa", "brut sans annee", "sans annee", "non millesime", "nm", "nv",
    "non vintage", "multi vintage", "brut reserve", "brut imperial", "imperial",
    "special cuvee", "carte jaune", "yellow label", "brut 1er",  # _norm: premier → 1er
    "cordon rouge", "brut tradition", "brut majeur", "black label",
    "grande reserve", "brut souverain", "royale reserve",
)
_SPAIN = ("rioja", "ribera del duero", "navarra", "priorat", "toro", "bierzo",
          "penedes", "valdepenas", "jumilla", "espagne", "espana", "spain")

# Most specific first: the first matching rule wins. Offsets were reviewed
# with a sommelier's eye and cross-checked against Perplexity sonar-pro
# (December 2026); the tests pin the classics.
_RULES: tuple[_Rule, ...] = (
    # ---- Vins mutés / fortifiés ------------------------------------------
    *_region(
        "mutes",
        _r("Porto vintage", {MUT}, (15, 40, 60), ("vintage",),
           requires=[("porto", "port")], unless=("lbv", "late bottled"),
           strict=True, cru=True, modifiers=False),
        _r("Porto LBV", {MUT}, (4, 10, 15), ("lbv", "late bottled"),
           strict=True, modifiers=False),
        _r("Porto", {MUT}, (3, 20, 40), ("porto", "port", "tawny", "colheita"),
           strict=True, modifiers=False),
        _r("Muscat doux naturel", {MUT}, (1, 4, 8), ("muscat",), strict=True,
           modifiers=False),
        _r("Vin doux naturel (Banyuls, Maury, Rivesaltes)", {MUT}, (3, 20, 40),
           ("banyuls", "maury", "rivesaltes", "rasteau", "rancio"), strict=True,
           modifiers=False),
        _r("Vin muté", {MUT}, (3, 15, 30), _ANY, strict=True, modifiers=False,
           generic=True),
    ),

    # ---- Effervescents ---------------------------------------------------
    *_region(
        "effervescents",
        _r("Champagne cuvée de prestige", {EFF}, (12, 25, 40), _CHAMPAGNE_PRESTIGE,
           strict=True, cru=True, modifiers=False),
        # « Prestige » is also a Crémant cuvée name: Champagne context needed.
        _r("Champagne cuvée de prestige", {EFF}, (12, 25, 40),
           ("salon", "cuvee prestige", "prestige"), requires=[_CHAMPAGNE_CTX],
           strict=True, cru=True, modifiers=False),
        # The "vintage" of a non-vintage Champagne is its base year: on sale
        # about three years later, at its best during the three that follow.
        _r("Champagne brut sans année", {EFF}, (3, 6, 9), _CHAMPAGNE_NV,
           requires=[_CHAMPAGNE_CTX],
           unless=(r"(?<!non )millesimee?", r"(?<!non )(?<!multi )vintage"),
           strict=True, modifiers=False),
        _r("Champagne millésimé", {EFF}, (7, 14, 22), _CHAMPAGNE_CTX,
           strict=True, modifiers=False),
        _r("Prosecco / Asti / pétillant léger", {EFF}, (0, 1, 2),
           ("prosecco", r"(?<!d )asti", "moscato", "clairette de die", "lambrusco",
            "pet nat", "petnat", "petillant naturel", "cerdon"),
           strict=True, modifiers=False),
        _r("Crémant / méthode traditionnelle", {EFF}, (2, 4, 6),
           ("cremant", "blanquette de limoux", "franciacorta", "trento", "cava",
            "sekt", "methode traditionnelle", "vouvray", "montlouis", "saumur"),
           strict=True, modifiers=False),
        _r("Effervescent", {EFF}, (1, 3, 5), _ANY, strict=True, modifiers=False,
           generic=True),
    ),

    # ---- Liquoreux / moelleux (appellations first, label terms last) ------
    *_region(
        "liquoreux",
        _r("Sauternes / Barsac", {LIQ}, (10, 25, 50), ("sauternes", "barsac", "yquem"),
           strict=True, cru=True),
        _r("Grands liquoreux de Loire (Quarts de Chaume, Bonnezeaux, Vouvray)",
           {LIQ}, (5, 18, 35),
           ("bonnezeaux", "quarts de chaume", "chaume", "vouvray", "montlouis",
            "savennieres"), strict=True, cru=True),
        # A plain Layon / Aubance is enjoyed younger than a Quarts de Chaume.
        _r("Coteaux du Layon / Aubance", {LIQ}, (4, 15, 25),
           ("coteaux du layon", "layon", "coteaux de l aubance", "aubance",
            "coteaux de saumur", "anjou"), strict=True),
        _r("Jurançon / Pacherenc moelleux", {BLANC, LIQ}, (3, 12, 20),
           ("jurancon", "pacherenc"), unless=("sec",)),
        _r("Tokaji", {LIQ}, (8, 25, 50), ("tokaji?", "tokay aszu", "aszu"), strict=True),
        _r("Liquoreux de Bordeaux et du Sud-Ouest (Loupiac, Monbazillac…)", {LIQ},
           (3, 12, 20),
           ("monbazillac", "loupiac", "cadillac", "sainte croix du mont",
            "saussignac", "cerons"), strict=True),
        _r("Vin de paille / grands liquoreux allemands", {LIQ}, (5, 20, 40),
           ("vin de paille", "beerenauslese", "trockenbeerenauslese", "eiswein",
            "icewine"), strict=True),
        _r("Sélection de grains nobles", {LIQ}, (8, 20, 40),
           ("selection de grains nobles", "sgn"), strict=True, cru=True),
        _r("Vendanges tardives", {LIQ}, (5, 15, 25), ("vendanges? tardives?", "vt"),
           strict=True, cru=True),
        # An unknown « moelleux / doux » (Gascogne, Bergerac, Gaillac…) is
        # most often a simple wine: stay prudent.
        _r("Liquoreux / moelleux", {LIQ}, (2, 7, 12), _ANY, strict=True, generic=True),
    ),

    # ---- Rosés (released the spring after the harvest) ---------------------
    *_region(
        "roses",
        _r("Rosé de garde (Tavel, Bandol, Riceys)", {ROSE}, (1, 3, 5),
           ("tavel", "bandol", "riceys"), strict=True, modifiers=False),
        _r("Rosé", {ROSE}, (1, 2, 3), _ANY, strict=True, modifiers=False, generic=True),
    ),

    # ---- Primeurs et clairets (avant tout le reste, sans région) ----------
    _r("Vin nouveau / primeur", {ROUGE, BLANC}, (0, 1, 2), ("nouveau", "primeur"),
       unless=("nouveau monde",), modifiers=False),
    # Bordeaux Clairet entered as "Rouge" drinks like a rosé.
    _r("Clairet", {ROUGE}, (1, 2, 3), ("clairet",), modifiers=False),

    # ---- Beaujolais (ageing hierarchy of the ten crus) ----------------------
    *_region(
        "beaujolais",
        # Schist and manganese slope: the most structured Morgon.
        _r("Morgon Côte du Py", _R, (4, 9, 14), ("cote d[ue] py", "javernieres")),
        _r("Moulin-à-Vent", _R, (5, 10, 15), ("moulin a vent",)),
        _r("Morgon", _R, (3, 8, 11), ("morgon",)),
        _r("Juliénas / Chénas", _R, (3, 7, 10), ("julienas", "chenas")),
        _r("Côte de Brouilly", _R, (3, 6, 9), ("cote de brouilly",)),
        _r("Fleurie", _R, (2, 6, 9), ("fleurie",)),
        _r("Saint-Amour / Brouilly / Régnié", _R, (2, 5, 7),
           ("saint amour", "brouilly", "regnie")),
        # The highest, lightest cru: at its best on its young fruit.
        _r("Chiroubles", _R, (2, 4, 6), ("chiroubles",)),
        _r("Beaujolais-Villages", _R, (1, 3, 5),
           ("beaujolais villages", "beaujolais lantignie", "beaujolais leynes",
            "beaujolais pierres dorees")),
        _r("Beaujolais", _R, (1, 2, 4), ("beaujolais", "coteaux du lyonnais")),
        chart="beaujolais",
    ),
    *_region("beaujolais", _r("Beaujolais blanc", _B, (1, 3, 5), ("beaujolais",))),

    # ---- Bourgogne rouge -------------------------------------------------
    *_region(
        "bourgogne",
        _r("Bourgogne rouge grand cru", _R, (10, 22, 35), _BURG_GC_ROUGE, cru=True),
        _r("Bourgogne rouge grand cru", _R, (10, 22, 35), ("grand cru",),
           requires=[_BURG_CTX_ROUGE], cru=True),
        # Mercurey / Givry / Rully: well below a Côte d'Or premier cru.
        _r("Côte chalonnaise rouge 1er cru", _R, (4, 9, 13), ("1er cru",),
           requires=[_BURG_CHALONNAISE], cru=True),
        _r("Bourgogne rouge 1er cru", _R, (7, 14, 20), ("1er cru",),
           requires=[_BURG_CTX_ROUGE], cru=True),
        _r("Bourgogne rouge village Côte de Nuits", _R, (6, 12, 18),
           _BURG_NUITS_VILLAGES),
        _r("Bourgogne rouge village (Côte de Beaune, Marsannay, Fixin)", _R,
           (5, 10, 15), _BURG_BEAUNE_VILLAGES),
        _r("Bourgogne rouge Côte chalonnaise", _R, (3, 7, 10),
           ("mercurey", "givry", "rully", "cote chalonnaise")),
        # Strict: without a colour, a Mâcon is far more likely white.
        _r("Mâcon rouge", _R, (1, 3, 5), ("macon",), strict=True),
        _r("Bourgogne rouge régional / Hautes-Côtes", _R, (2, 5, 8),
           ("bourgogne", "hautes cotes", "coteaux bourguignons", "passetoutgrains?",
            "irancy", "epineuil")),
        chart="bourgogne_rouge",
    ),

    # ---- Bourgogne blanc -------------------------------------------------
    *_region(
        "bourgogne",
        _r("Chablis grand cru", _B, (5, 12, 18), _CHABLIS_GRANDS_CRUS,
           requires=[("chablis",)], unless=("petit chablis",), cru=True),
        _r("Chablis 1er cru", _B, (4, 9, 14), _CHABLIS_1ERS_CRUS,
           requires=[("chablis",)], unless=("petit chablis",), cru=True),
        _r("Petit Chablis", _B, (1, 3, 4), ("petit chablis",)),
        _r("Chablis", _B, (2, 5, 7), ("chablis",)),
        _r("Bourgogne blanc grand cru", _B, (7, 16, 25), _BURG_GC_BLANC, cru=True),
        _r("Bourgogne blanc grand cru", _B, (7, 16, 25), ("grand cru",),
           requires=[_BURG_CTX_BLANC], cru=True),
        # Montagny / Rully 1er cru: drink long before a Puligny 1er cru.
        _r("Côte chalonnaise blanc 1er cru", _B, (3, 6, 9), ("1er cru",),
           requires=[_BURG_CHALONNAISE], cru=True),
        _r("Bourgogne blanc 1er cru", _B, (5, 12, 18), ("1er cru",),
           requires=[_BURG_CTX_BLANC], cru=True),
        _r("Bourgogne blanc village (Meursault, Puligny, Chassagne)", _B, (3, 8, 13),
           ("meursault", "puligny montrachet", "chassagne montrachet", "saint aubin")),
        _r("Bourgogne blanc village", _B, (2, 6, 10),
           ("saint romain", "auxey duresses", "pernand vergelesses",
            "savigny les beaune", r"(?<!cotes de )(?<!cote de )beaune", "ladoix",
            "santenay", "monthelie", "maranges", "morey saint denis",
            "nuits saint georges", "vougeot", "marsannay", "fixin")),
        _r("Pouilly-Fuissé", _B, (3, 6, 10), ("pouilly fuisse", "pouilly loche",
                                              "pouilly vinzelles")),
        _r("Bourgogne blanc régional / Mâcon", _B, (1, 4, 6),
           ("bourgogne", "macon", "saint veran", "vire clesse", "montagny", "rully",
            "mercurey", "givry", "bouzeron", "aligote", "hautes cotes",
            "saint bris")),
    ),

    # ---- Bordeaux rouge --------------------------------------------------
    *_region(
        "bordeaux",
        _r("Bordeaux 1er grand cru classé", _R, (15, 30, 50), _BORDEAUX_ICONS,
           unless=_BORDEAUX_SECOND_WINES, cru=True),
        _r("Saint-Émilion grand cru classé", _R, (8, 18, 25), ("grand cru classe",),
           requires=[(_SAINT_EMILION,)], cru=True),
        _r("Grand cru classé Médoc / Graves", _R, (8, 20, 30),
           ("grand cru classe", "cru classe"), requires=[_MEDOC_GRAVES], cru=True),
        _r("Satellites de Saint-Émilion / Pomerol, Fronsac", _R, (4, 8, 12),
           ("montagne saint emilion", "lussac saint emilion",
            "puisseguin saint emilion", "saint georges saint emilion",
            "lalande de pomerol", "fronsac", "canon fronsac")),
        # « Grand cru » alone is an appellation here, not a classification.
        _r("Saint-Émilion grand cru", _R, (5, 10, 15), ("grand cru",),
           requires=[(_SAINT_EMILION,)], cru=True),
        _r("Pomerol", _R, (6, 13, 20), (r"(?<!lalande de )pomerol",)),
        _r("Saint-Émilion", _R, (4, 8, 12), (_SAINT_EMILION,)),
        _r("Médoc communal / cru bourgeois", _R, (5, 11, 16),
           ("cru bourgeois", "pauillac", "saint julien", "saint estephe", "margaux",
            "listrac", "moulis", "pessac leognan")),
        _r("Graves rouge", _R, (4, 8, 12), ("graves",)),
        _r("Médoc / Haut-Médoc", _R, (4, 9, 14), ("haut medoc", "medoc")),
        _r("Côtes de Bordeaux", _R, (3, 7, 10),
           ("cotes de bordeaux", "blaye", "cotes de bourg", "castillon", "francs",
            "cadillac")),
        _r("Bordeaux / Bordeaux supérieur", _R, (2, 5, 8), ("bordeaux",)),
        chart="bordeaux_rouge",
    ),

    # ---- Bordeaux blanc --------------------------------------------------
    *_region(
        "bordeaux",
        _r("Pessac-Léognan blanc", _B, (3, 7, 12), ("pessac leognan",)),
        _r("Graves blanc", _B, (2, 4, 7), ("graves",)),
        _r("Bordeaux blanc sec", _B, (1, 3, 5),
           ("bordeaux", "entre deux mers", "blaye", "cotes de bourg")),
    ),

    # ---- Rhône rouge -----------------------------------------------------
    *_region(
        "rhone",
        _r("Hermitage", _R, (8, 20, 30),
           (r"(?<!crozes )hermitage", r"(?<!crozes )ermitage"), cru=True,
           chart="rhone_nord"),
        _r("Côte-Rôtie / Cornas", _R, (7, 15, 22), ("cote rotie", "cornas"), cru=True,
           chart="rhone_nord"),
        _r("Châteauneuf-du-Pape", _R, (6, 14, 22),
           ("chateauneuf du pape", "chateauneuf"), cru=True),
        _r("Saint-Joseph", _R, (4, 8, 12), ("saint joseph",), chart="rhone_nord"),
        _r("Crozes-Hermitage", _R, (3, 8, 11),
           ("crozes hermitage", "crozes ermitage"), chart="rhone_nord"),
        _r("Gigondas", _R, (4, 10, 15), ("gigondas",)),
        _r("Crus du Rhône sud (Vacqueyras, Rasteau, Cairanne, Lirac…)", _R, (3, 8, 12),
           ("vacqueyras", "rasteau", "cairanne", "vinsobres", "lirac",
            "beaumes de venise")),
        _r("Côtes du Rhône Villages", _R, (2, 5, 8),
           ("cotes du rhone villages", "seguret", "sablet", "plan de dieu",
            "laudun", "signargues", "visan", "valreas", "massif d uchaux")),
        _r("Côtes du Rhône", _R, (1, 4, 6),
           ("cotes du rhone", "ventoux", "luberon", "costieres de nimes",
            "grignan les adhemar", "collines rhodaniennes", "duche d uzes")),
        chart="rhone_sud",
    ),

    # ---- Rhône blanc -----------------------------------------------------
    *_region(
        "rhone",
        _r("Hermitage blanc", _B, (5, 15, 25), (r"(?<!crozes )hermitage",
                                                r"(?<!crozes )ermitage"), cru=True),
        _r("Châteauneuf-du-Pape blanc", _B, (3, 7, 12), ("chateauneuf",), cru=True),
        _r("Condrieu", _B, (1, 4, 6), ("condrieu", "chateau grillet")),
        _r("Rhône nord blanc", _B, (2, 5, 8), ("crozes hermitage", "crozes ermitage",
                                               "saint joseph", "saint peray")),
        _r("Côtes du Rhône blanc", _B, (1, 3, 5),
           ("cotes du rhone", "ventoux", "luberon", "costieres de nimes", "lirac",
            "vacqueyras", "gigondas", "cairanne", "laudun")),
    ),

    # ---- Loire (blancs d'abord : couleur inconnue → Sancerre blanc) -------
    *_region(
        "loire",
        # Crus communaux (long lees ageing) are Muscadets for keeping.
        _r("Muscadet cru communal", _B, (3, 8, 12),
           ("clisson", "gorges", "le pallet", "goulaine", "chateau thebaud",
            "monnieres saint fiacre", "mouzillon tillieres"),
           requires=[("muscadet",)]),
        _r("Muscadet", _B, (1, 3, 5), ("muscadet", "gros plant")),
        _r("Savennières", _B, (4, 12, 20), ("savennieres", "coulee de serrant",
                                            "roche aux moines")),
        _r("Vouvray / Montlouis sec", _B, (3, 8, 15), ("vouvray", "montlouis",
                                                        "jasnieres")),
        _r("Sancerre / Pouilly-Fumé", _B, (1, 4, 6),
           ("sancerre", "pouilly fume", "blanc fume de pouilly", "menetou salon",
            "quincy", "reuilly", "coteaux du giennois")),
        _r("Anjou / Saumur / Touraine blanc", _B, (1, 3, 5),
           ("anjou", "saumur", "touraine", "cheverny", "cour cheverny", "valencay")),
        _r("Chinon / Bourgueil / Saumur-Champigny", _R, (3, 7, 10),
           ("chinon", "bourgueil", "saumur champigny")),
        _r("Sancerre / Menetou-Salon rouge", _R, (2, 5, 8),
           ("sancerre", "menetou salon", "reuilly")),
        _r("Touraine / Anjou rouge", _R, (2, 4, 6),
           ("touraine", "anjou", "saumur", "cheverny", "coteaux du loir",
            "saint pourcain", "cote roannaise", "cotes du forez", "valencay",
            "haut poitou")),
    ),

    # ---- Sud-Ouest, Languedoc-Roussillon, Provence, Corse -----------------
    *_region("provence",
             _r("Bandol", _R, (5, 12, 18), ("bandol",))),
    *_region(
        "sud-ouest",
        _r("Madiran", _R, (5, 12, 18), ("madiran",)),
        _r("Cahors", _R, (5, 10, 15), ("cahors",)),
        _r("Sud-Ouest structuré (Pécharmant, Irouléguy…)", _R, (3, 7, 12),
           ("pecharmant", "irouleguy", "saint mont", "marcillac")),
    ),
    *_region(
        "languedoc",
        _r("Crus du Languedoc-Roussillon", _R, (3, 7, 10),
           ("pic saint loup", "terrasses du larzac", "faugeres", "saint chinian",
            "minervois", "corbieres", "la clape", "pezenas", "fitou", "cabardes",
            "malepere", "collioure", "cotes du roussillon villages", "maury sec",
            "gres de montpellier", "montpeyroux", "la liviniere", "boutenac",
            "languedoc villages")),
    ),
    *_region(
        "sud-ouest",
        _r("Sud-Ouest", _R, (2, 5, 8),
           ("bergerac", "cotes de duras", "buzet", "marmandais", "fronton", "gaillac",
            "brulhois")),
    ),
    *_region(
        "provence",
        _r("Provence / Corse rouge", _R, (2, 5, 8),
           ("cotes de provence", "coteaux d aix", "coteaux varois", "baux de provence",
            "palette", "bellet", "provence", "patrimonio", "ajaccio", "corse")),
    ),
    *_region(
        "languedoc",
        _r("Languedoc / Pays d'Oc", _R, (1, 3, 5),
           ("languedoc", "pays d oc", "oc", "herault", "cotes catalanes",
            "cotes du roussillon", "roussillon", "cevennes")),
    ),

    # ---- Alsace, Jura, Savoie --------------------------------------------
    *_region(
        "etranger",
        _r("Riesling allemand (Kabinett, Spätlese, Auslese)", _B, (3, 10, 20),
           ("kabinett", "spatlese", "auslese", "grosses gewachs", "mosel",
            "rheingau", "nahe")),
    ),
    *_region(
        "jura",
        _r("Vin jaune / Château-Chalon", _B, (10, 30, 50),
           ("vin jaune", "chateau chalon"), cru=True),
    ),
    *_region(
        "alsace",
        _r("Alsace grand cru", _B, (4, 12, 20), ("grand cru",),
           requires=[("alsace", "riesling", "gewurztraminer", "gewurz",
                      "pinot gris", "muscat")], cru=True),
        _r("Riesling / Gewurztraminer / Pinot gris", _B, (2, 7, 12),
           ("riesling", "gewurztraminer", "gewurz", "pinot gris")),
        _r("Alsace courant", _B, (1, 3, 5),
           ("alsace", "sylvaner", "pinot blanc", "edelzwicker", "klevener",
            "auxerrois")),
        _r("Alsace rouge", _R, (2, 4, 6), ("alsace",)),
    ),
    *_region(
        "jura",
        _r("Jura blanc", _B, (2, 8, 12), ("arbois", "cotes du jura", "l etoile", "jura")),
        _r("Jura rouge", _R, (2, 5, 8), ("arbois", "cotes du jura", "jura", "poulsard",
                                         "trousseau")),
    ),
    *_region(
        "savoie",
        _r("Savoie rouge (Mondeuse)", _R, (2, 5, 8), ("mondeuse",)),
        _r("Savoie blanc", _B, (1, 3, 5),
           ("savoie", "apremont", "chignin", "roussette", "jacquere", "abymes",
            "crepy", "seyssel", "bugey")),
        _r("Savoie rouge", _R, (2, 4, 6), ("savoie", "bugey")),
    ),

    # ---- Quelques classiques étrangers -------------------------------------
    *_region(
        "etranger",
        _r("Barolo / Barbaresco / Brunello", _R, (8, 20, 30),
           ("barolo", "barbaresco", "brunello", "taurasi"), cru=True),
        _r("Supertoscans", _R, (6, 15, 25),
           ("sassicaia", "ornellaia", "masseto", "solaia", "tignanello"), cru=True),
        _r("Amarone", _R, (5, 15, 25), ("amarone",)),
        # Spain only: a Chilean « Gran Reserva » is an everyday wine.
        _r("Espagne gran reserva", _R, (8, 20, 30), ("gran reserva",),
           requires=[_SPAIN], modifiers=False),
        _r("Espagne reserva", _R, (5, 12, 18), ("reserva",), requires=[_SPAIN],
           modifiers=False),
        _r("Espagne crianza", _R, (3, 7, 10), ("crianza",), modifiers=False),
        _r("Ribera del Duero / Priorat", _R, (5, 12, 18), ("ribera del duero", "priorat",
                                                             "toro")),
        _r("Toscane / Italie de garde", _R, (4, 10, 15),
           ("chianti classico", "vino nobile", "bolgheri", "montefalco", "aglianico")),
        _r("Rouge italien / ibérique courant", _R, (2, 5, 8),
           ("chianti", "valpolicella", "montepulciano d abruzzo", "primitivo",
            "barbera", "dolcetto", "nero d avola", "rosso di montalcino", "langhe",
            "rioja", "douro", "dao", "bairrada")),
        _r("Cabernet du Nouveau Monde (Napa, Coonawarra…)", _R, (5, 12, 18),
           ("napa", "oakville", "rutherford", "stags leap", "coonawarra",
            "margaret river", "maipo")),
        _r("Shiraz australien (Barossa, McLaren Vale)", _R, (4, 10, 15),
           ("barossa", "mclaren vale", "hunter valley")),
        _r("Malbec argentin / rouge chilien", _R, (2, 6, 10),
           ("mendoza", "malbec", "lujan de cuyo", "uco", "colchagua", "carmenere")),
        _r("Pinot noir du Nouveau Monde", _R, (2, 6, 10),
           ("oregon", "willamette", "central otago", "martinborough", "sonoma",
            "russian river", "yarra")),
    ),

    # ---- Replis ------------------------------------------------------------
    # No region and generic: a « Vin de France » named after a cru in its
    # cuvée is still read by that name.
    _r("Vin de France / IGP", _R, (1, 3, 5), ("vin de pays", "igp", "vin de france"),
       generic=True),
    _r("Rouge", _R, (2, 5, 8), _ANY, strict=True, generic=True),
    _r("Blanc", _B, (1, 3, 5), _ANY, strict=True, generic=True),
)

# --- label modifiers (multiplied, capped: see compute_window) ----------------

_MOD_CRU = _alt("grand cru", "1er cru")
_MOD_RESERVE = _alt("reserve", "reserva", "riserva", "cuvee prestige", "prestige",
                    "tete de cuvee", "cuvee speciale")
_MOD_VV = _alt("vieilles? vignes?", "vv", "vignes centenaires")
# « Élevé en fût de chêne » on a label names the estate's structured cuvée;
# ignored for cru-level rules, where oak ageing is the norm.
_MOD_OAK = _alt("futs? de chene", "eleve en futs?", "vieilli en futs?",
                "eleve en barriques?", "barriques?")
# region -> noted climats, searched in the appellation and the cuvée only (a
# « Domaine du Clos… » does not make every wine of the estate a parcel one).
_MOD_CLIMATS = {"beaujolais": _alt(*_BEAUJOLAIS_CLIMATS)}

# --- vintage character ---------------------------------------------------------

# chart -> {vintage: step}; each step scales the three offsets by ±15 %.
#   -1 light year, earlier and shorter than average   (-2: very weak)
#   +1 structured year, later and longer than average (+2: exceptional)
# Only clear-cut vintages on which critics agree; a missing year is average
# (0). To add a year, wait for the wines to be bottled and reviewed. Reds
# only: whites and sweet wines do not follow the same years.
# 2024: rain and mildew from Beaujolais to Bordeaux, small crop, light and
# fresh reds to drink on their fruit.
_VINTAGE_STEP = 0.15
_VINTAGE_STEPS: dict[str, dict[int, int]] = {
    "beaujolais": {2009: 1, 2015: 1, 2020: 1, 2022: 1, 2021: -1, 2024: -1},
    "bourgogne_rouge": {2005: 2, 2010: 1, 2015: 1, 2019: 1, 2020: 1,
                        2007: -1, 2011: -1, 2021: -1, 2024: -1},
    "bordeaux_rouge": {2005: 2, 2009: 1, 2010: 2, 2015: 1, 2016: 2, 2018: 1,
                       2019: 1, 2020: 1, 2022: 1,
                       2007: -1, 2013: -2, 2021: -1, 2024: -1},
    "rhone_nord": {2005: 1, 2009: 1, 2010: 2, 2015: 2, 2019: 1, 2020: 1,
                   2008: -1, 2014: -1, 2021: -1},
    "rhone_sud": {2005: 1, 2007: 1, 2010: 2, 2016: 2, 2019: 1,
                  2002: -2, 2008: -1, 2013: -1, 2014: -1, 2021: -1},
}


def _infer_colour(type_: str | None, text: str, appellation_text: str) -> str | None:
    """Colour family from the type plus strong appellation markers.

    Markers win over the type for mutés and sparkling wines (a "Rouge"
    Porto, a "Rosé" Champagne) and over a "Blanc" type for sweet wines
    (Sauternes entered as Blanc).
    """
    type_text = _norm(type_)
    explicit = next((c for c, p in _TYPE_COLOURS if p.search(type_text)), None) \
        if type_text else None
    if _MUT_MARK.search(text):
        return MUT
    if _EFF_MARK.search(text):
        return EFF
    if _LIQ_MARK.search(text) and explicit in (None, BLANC, LIQ):
        return LIQ
    if explicit:
        return explicit
    if _ROSE_MARK.search(appellation_text) or re.search(r"\btavel\b", text):
        return ROSE
    return None


def _first_rule(text: str, colour: str | None) -> _Rule | None:
    return next((rule for rule in _RULES if rule.matches(text, colour)), None)


def _match_rule(appellation: str | None, domaine: str | None, type_: str | None,
                cuvee: str | None = None) -> tuple[_Rule | None, str]:
    """The rule of a wine and the normalised text it was matched on.

    The domaine and ``cuvee`` (the fiche name: cuvée, lieu-dit, sometimes
    the whole wine) are free text. They refine a wine inside the region of
    its appellation (Morgon → Côte du Py, Chablis → 1er cru, Margaux →
    Château Margaux) and name it when the appellation is empty or unknown,
    but never move a recognised appellation to another region: Chinon
    « Les Graves » stays a Chinon, « Ermitage du Pic Saint-Loup » a
    Pic Saint-Loup.
    """
    anchor_text = _norm(appellation)
    text = _norm(appellation, cuvee, domaine)
    colour = _infer_colour(type_, text, _norm(appellation, cuvee))
    if not text and colour is None:
        return None, text
    rule = _first_rule(text, colour)
    if rule is not None and rule.region and anchor_text and text != anchor_text:
        anchor = _first_rule(anchor_text, colour)
        if anchor is not None and not anchor.generic and anchor.region \
                and anchor.region != rule.region:
            rule = anchor
    return rule, text


def _valid_vintage(millesime) -> int | None:
    if millesime is None or isinstance(millesime, bool):
        return None
    try:
        year = int(millesime)
    except (TypeError, ValueError):
        return None
    return year if 1800 <= year <= 2100 else None


def compute_window(
    appellation: str | None,
    domaine: str | None,
    millesime: int | None,
    type_: str | None,
    cuvee: str | None = None,
) -> tuple[int | None, int | None, int | None]:
    """Drinking window ``(apogee_year_min, apogee_year_max, keeping_year_max)``.

    Pure and deterministic. ``cuvee`` is the optional cuvée / lieu-dit text
    (the fiche name). Returns ``(None, None, None)`` when there is no valid
    vintage (never invents one: a non-vintage Champagne needs its base
    year) or when neither the colour nor the appellation is recognised.
    Guarantees vintage ≤ min ≤ max ≤ keep ≤ vintage + MAX_KEEP_YEARS.
    """
    vintage = _valid_vintage(millesime)
    if vintage is None:
        return (None, None, None)
    rule, text = _match_rule(appellation, domaine, type_, cuvee)
    if rule is None:
        return (None, None, None)

    factor = 1.0
    if rule.modifiers:
        # Cuvée mentions stack up to +25 %; a cru mention on a non-cru rule
        # adds 30 %; +50 % in all.
        if _MOD_RESERVE.search(text):
            factor *= 1.2
        if _MOD_VV.search(text):
            factor *= 1.15
        if not rule.cru and _MOD_OAK.search(text):
            factor *= 1.15
        climats = _MOD_CLIMATS.get(rule.region)
        if climats and not rule.cru and climats.search(_norm(appellation, cuvee)):
            factor *= 1.1
        factor = min(factor, 1.25)
        if not rule.cru and _MOD_CRU.search(text):
            factor *= 1.3
        factor = min(factor, 1.5)
    step = _VINTAGE_STEPS.get(rule.chart or "", {}).get(vintage, 0)
    factor *= 1 + _VINTAGE_STEP * step
    # Round half up; the epsilon absorbs binary noise (50 × 1.15 = 57.4999…).
    start, end, keep = (int(o * factor + 0.5 + 1e-9) for o in rule.offsets)
    keep = min(max(keep, end), MAX_KEEP_YEARS)
    end = min(max(end, start), keep)
    start = min(max(start, 0), end)
    return (vintage + start, vintage + end, vintage + keep)


def window_family(appellation: str | None, domaine: str | None,
                  type_: str | None, cuvee: str | None = None) -> str | None:
    """Human label of the matched family (None for colour fallbacks)."""
    rule, _ = _match_rule(appellation, domaine, type_, cuvee)
    return rule.label if rule is not None and not rule.generic else None


# ---------------------------------------------------------------------------
# LLM call
# ---------------------------------------------------------------------------

@dataclass
class WineEnrichment:
    summary: str | None
    apogee_year_min: int | None
    apogee_year_max: int | None
    keeping_year_max: int | None
    pairings_ideal: list[str] = field(default_factory=list)
    pairings_possible: list[str] = field(default_factory=list)
    # "ok" full answer · "truncated" cut by num_predict, trimmed to the last
    # sentence · "partial" interrupted (deadline / error) · "failed" no text.
    llm_status: str = "ok"
    llm_error: str | None = None
    # Saved in vins.enrichment_source ("1min.ai/sonar", "llama3.2:3b"…) and
    # vins.enrichment_credits (1min.ai credits spent, None for local).
    source: str | None = None
    credits: int | None = None


class EnrichmentError(Exception):
    """Raised when the analysis cannot produce anything usable."""


class EnrichmentDisabled(EnrichmentError):
    """Raised when the chosen tier is not configured — endpoint maps this to 503."""


class _Gate:
    """Concurrency limit + FIFO of waiting tickets (for "queued" positions)."""

    def __init__(self, permits: int) -> None:
        self.semaphore = asyncio.Semaphore(permits)
        self.waiters: list[object] = []

    def position(self, ticket: object) -> int:
        try:
            return self.waiters.index(ticket) + 1
        except ValueError:
            return 1


# Ollama: one analysis at a time — two phones asking together would
# otherwise make it split a weak CPU in two (or reload the model) and both
# time out. 1min.ai: remote, a couple in parallel is fine.
_OLLAMA_GATE = _Gate(1)
_ONEMIN_GATE = _Gate(2)


def _build_user_prompt(*, appellation, domaine, vintage, type_, window, family,
                       cuvee=None) -> str:
    lines = [f"Vin : {appellation or 'appellation inconnue'}"
             + (f" {vintage}" if vintage else " (sans millésime)")]
    if cuvee:
        lines.append(f"Cuvée : {cuvee}")
    if domaine:
        lines.append(f"Domaine : {domaine}")
    if type_:
        lines.append(f"Type : {type_}")
    if family:
        lines.append(f"Famille : {family}")
    start, end, keep = window
    if start is not None:
        lines.append(f"Fenêtre de dégustation : apogée {start}-{end}, "
                     f"garde jusqu'en {keep}.")
    else:
        lines.append("Pas de fenêtre de dégustation : ne cite aucune année.")
    return "\n".join(lines)


async def enrich_wine(
    *,
    appellation: str | None,
    domaine: str | None,
    millesime: int | None,
    type_: str | None,
    nom: str | None = None,
    tier: str = DEFAULT_TIER,
) -> WineEnrichment:
    """Non-streaming variant: same pipeline, returns only the final result."""
    final: WineEnrichment | None = None
    async with aclosing(enrich_wine_stream(
        appellation=appellation, domaine=domaine, millesime=millesime, type_=type_,
        nom=nom, tier=tier,
    )) as events:
        async for event in events:
            if event.get("type") == "done":
                final = event["enrichment"]
    if final is None:
        raise EnrichmentError("L'analyse s'est terminée sans résultat. Réessaie.")
    return final


@dataclass
class _LLMRun:
    text: str = ""
    done_reason: str | None = None
    error: str | None = None
    timed_out: bool = False
    # 1min.ai only: credits spent and the model's display name.
    credits: int | None = None
    model_label: str | None = None


def _window_event(window: tuple) -> dict:
    return {
        "type": "window",
        "apogee_year_min": window[0],
        "apogee_year_max": window[1],
        "keeping_year_max": window[2],
    }


async def enrich_wine_stream(
    *,
    appellation: str | None,
    domaine: str | None,
    millesime: int | None,
    type_: str | None,
    nom: str | None = None,
    tier: str = DEFAULT_TIER,
):
    """Run one analysis with the given tier, yielding progress events.

    Wire-ready events (forwarded as-is by the router):
      {"type": "started"}
      {"type": "window", "apogee_year_min", "apogee_year_max", "keeping_year_max"}
                                              compute_window() estimate at once;
                                              re-sent (1min.ai) if the final
                                              years differ
      {"type": "queued", "position": n}      while other analyses run
      {"type": "ping"}                        after ~15 s without any event
      {"type": "summary", "text": "..."}      summary (cumulative for local,
                                              once and complete for 1min.ai)
    Terminal event (the router persists it, then sends the DTO):
      {"type": "done", "enrichment": WineEnrichment, "credits": int | None,
       "model": str, "model_label": str, "tier": str, ...}
    Raises EnrichmentDisabled before anything when the tier is not
    configured, ValueError for an unknown tier, and EnrichmentError when
    there is nothing to save (any 1min.ai failure: nothing is saved then).
    """
    tier = normalize_tier(tier)
    if tier == TIER_LOCAL:
        stream = _enrich_ollama_stream(
            appellation=appellation, domaine=domaine, millesime=millesime, type_=type_,
            nom=nom)
    else:
        stream = _enrich_onemin_stream(
            appellation=appellation, domaine=domaine, millesime=millesime, type_=type_,
            nom=nom, tier=tier)
    async with aclosing(stream) as events:
        async for event in events:
            yield event


async def _enrich_onemin_stream(*, appellation, domaine, millesime, type_, nom, tier):
    from . import onemin  # lazy: onemin imports this module

    onemin.check_configured()
    model = onemin.tier_model(tier)
    web = onemin.web_search_enabled(model)
    vintage = _valid_vintage(millesime)
    window = compute_window(appellation, domaine, millesime, type_, cuvee=nom)
    yield {"type": "started"}
    yield _window_event(window)

    prompt = build_onemin_prompt(appellation=appellation, domaine=domaine,
                                 vintage=vintage, type_=type_, nom=nom)
    log.info("1min.ai %s tier=%s web=%s: prompt %d chars", model, tier, web, len(prompt))
    run = _LLMRun()

    async def pump(queue: asyncio.Queue) -> None:
        await _pump_onemin(prompt, model, web, queue)

    async with aclosing(_run_llm(pump, run, gate=_ONEMIN_GATE,
                                 deadline_s=onemin.timeout_s() + 15.0)) as events:
        async for event in events:
            yield event

    if run.error or not run.text.strip():
        # Nothing is saved: the user sees the failure and can retry.
        raise EnrichmentError(run.error or "1min.ai n'a rien répondu. Réessaie.")
    enrichment, confidence = finalize_onemin(run.text, vintage=vintage, window=window)
    enrichment.source = f"1min.ai/{model}"
    enrichment.credits = run.credits
    years = (enrichment.apogee_year_min, enrichment.apogee_year_max,
             enrichment.keeping_year_max)
    if years != tuple(window):
        yield _window_event(years)
    if enrichment.summary:
        yield {"type": "summary", "text": enrichment.summary}
    label = onemin.model_label(model, fallback=run.model_label)
    yield {
        "type": "done",
        "enrichment": enrichment,
        "credits": run.credits,
        "model": model,
        "model_label": label,
        "tier": tier,
        "tier_label": onemin.tier_label(tier, model, web),
        "confidence": confidence,
    }


async def _enrich_ollama_stream(*, appellation, domaine, millesime, type_, nom=None):
    base_url = ollama_base_url()
    if not base_url:
        raise EnrichmentDisabled(
            "Analyse locale désactivée : OLLAMA_BASE_URL n'est pas configuré sur le serveur."
        )

    window = compute_window(appellation, domaine, millesime, type_, cuvee=nom)
    family = window_family(appellation, domaine, type_, cuvee=nom)
    yield {"type": "started"}
    yield _window_event(window)

    user_prompt = _build_user_prompt(
        appellation=appellation, domaine=domaine,
        vintage=_valid_vintage(millesime), type_=type_,
        window=window, family=family,
        cuvee=_informative_name(nom, appellation, domaine),
    )
    payload = _chat_payload(user_prompt, stream=True)
    run = _LLMRun()
    log.info("Ollama %s: prompt ~%d chars, deadline %.0fs",
             MODEL, len(SYSTEM_PROMPT) + len(user_prompt), LLM_DEADLINE_S)

    async def pump(queue: asyncio.Queue) -> None:
        await _pump_ollama(base_url, payload, queue)

    async with aclosing(_run_llm(pump, run, gate=_OLLAMA_GATE,
                                 deadline_s=LLM_DEADLINE_S)) as events:
        async for event in events:
            yield event

    enrichment = _finalize(window, run)
    enrichment.source = MODEL
    if enrichment.llm_status == "failed" and window[0] is None:
        # Nothing to save at all: surface the actionable reason.
        raise EnrichmentError(run.error or "Le modèle local n'a rien répondu. Réessaie.")
    if enrichment.llm_status != "ok":
        log.warning("Enrichment ended with status %s: %s",
                    enrichment.llm_status, run.error or run.done_reason)
    yield {
        "type": "done",
        "enrichment": enrichment,
        "credits": None,
        "model": MODEL,
        "model_label": f"IA locale ({MODEL})",
        "tier": TIER_LOCAL,
        "tier_label": LOCAL_TIER_LABEL,
    }


async def _run_llm(pump: Callable[[asyncio.Queue], Awaitable[None]], run: _LLMRun,
                   *, gate: _Gate, deadline_s: float):
    """Wait for a slot of ``gate``, then run ``pump`` (a background task
    feeding ``("token", str)`` … ``("end", reason)``, or ``("result",
    (text, credits, label))``, or ``("error", message)`` into a queue) and
    record its outcome into ``run``.

    Yields queued / ping / summary events. Never raises for LLM failures:
    they are recorded in ``run.error`` / ``run.timed_out``.
    """
    ticket = object()
    acquire: asyncio.Future | None = None
    acquired = False
    last_sent = time.monotonic()
    try:
        if gate.semaphore.locked() or gate.waiters:
            gate.waiters.append(ticket)
            position = gate.position(ticket)
            yield {"type": "queued", "position": position}
            last_sent = time.monotonic()
            acquire = asyncio.ensure_future(gate.semaphore.acquire())
            while True:
                since = time.monotonic() - last_sent
                await asyncio.wait({acquire}, timeout=max(0.05, min(2.0, PING_INTERVAL_S - since)))
                if acquire.done():
                    break
                new_position = gate.position(ticket)
                if new_position != position:
                    position = new_position
                    yield {"type": "queued", "position": position}
                    last_sent = time.monotonic()
                elif time.monotonic() - last_sent >= PING_INTERVAL_S - 0.05:
                    yield {"type": "ping"}
                    last_sent = time.monotonic()
            acquire.result()
            acquired = True
            gate.waiters.remove(ticket)
        else:
            await gate.semaphore.acquire()
            acquired = True

        t_start = time.monotonic()
        deadline = t_start + deadline_s
        queue: asyncio.Queue = asyncio.Queue()
        task = asyncio.create_task(pump(queue))
        getter: asyncio.Future | None = None
        last_summary: str | None = None
        try:
            while True:
                now = time.monotonic()
                if now >= deadline:
                    run.timed_out = True
                    run.error = (f"L'analyse n'a pas abouti en {int(deadline_s)} s "
                                 "(serveur trop chargé). Réessaie plus tard.")
                    break
                if getter is None:
                    getter = asyncio.ensure_future(queue.get())
                wait = min(deadline - now, max(0.05, PING_INTERVAL_S - (now - last_sent)))
                done, _ = await asyncio.wait({getter}, timeout=wait)
                if not done:
                    if time.monotonic() - last_sent >= PING_INTERVAL_S - 0.05 \
                            and time.monotonic() < deadline:
                        yield {"type": "ping"}
                        last_sent = time.monotonic()
                    continue
                kind, value = getter.result()
                getter = None
                if kind == "token":
                    if not run.text:
                        log.info("First token after %.1fs", time.monotonic() - t_start)
                    run.text += value
                    summary, _closed = _extract_json_string(run.text, "summary")
                    if summary is not None:
                        summary = summary.lstrip()
                        if summary and summary != last_summary:
                            last_summary = summary
                            yield {"type": "summary", "text": summary}
                            last_sent = time.monotonic()
                elif kind == "end":
                    run.done_reason = value
                    log.info("LLM finished in %.1fs (done_reason=%s)",
                             time.monotonic() - t_start, value)
                    break
                elif kind == "result":
                    run.text, run.credits, run.model_label = value
                    run.done_reason = "stop"
                    log.info("LLM answered in %.1fs", time.monotonic() - t_start)
                    break
                else:
                    run.error = value
                    break
        finally:
            if getter is not None:
                getter.cancel()
            task.cancel()
    finally:
        if ticket in gate.waiters:
            gate.waiters.remove(ticket)
        if acquired:
            gate.semaphore.release()
        elif acquire is not None:
            if acquire.done() and not acquire.cancelled() and acquire.exception() is None:
                gate.semaphore.release()  # granted just as we were cancelled
            else:
                acquire.cancel()


async def _pump_onemin(prompt: str, model: str, web_search: bool,
                       queue: asyncio.Queue) -> None:
    """Background task: push ("result", (text, credits, label)) or
    ("error", message) into ``queue``."""
    from . import onemin

    try:
        result = await onemin.onemin_chat(prompt, model, web_search)
        queue.put_nowait(("result", result))
    except asyncio.CancelledError:
        raise
    except EnrichmentError as exc:
        queue.put_nowait(("error", str(exc)))
    except Exception as exc:  # noqa: BLE001 — must always unblock the reader
        log.exception("Unexpected error while calling 1min.ai")
        queue.put_nowait(("error", f"Erreur pendant l'analyse : {type(exc).__name__}."))


async def _pump_ollama(base_url: str, payload: dict, queue: asyncio.Queue) -> None:
    """Background task: push ("token", str) … then ("end", done_reason) or
    ("error", message) into ``queue``."""
    try:
        reason = await _stream_chat(base_url, payload, queue)
        queue.put_nowait(("end", reason))
    except asyncio.CancelledError:
        raise
    except EnrichmentError as exc:
        queue.put_nowait(("error", str(exc)))
    except httpx.ConnectError:
        queue.put_nowait(("error", "IA locale injoignable : le conteneur homestock-ollama "
                                   "ne tourne pas (docker compose --profile local-llm up -d)."))
    except httpx.TimeoutException:
        queue.put_nowait(("error", "L'IA locale ne répond pas (délai dépassé). Réessaie."))
    except httpx.HTTPError as exc:
        log.warning("Ollama call failed: %r", exc)
        queue.put_nowait(("error", f"Appel à l'IA locale échoué : {type(exc).__name__}."))
    except Exception as exc:  # noqa: BLE001 — must always unblock the reader
        log.exception("Unexpected error while streaming from Ollama")
        queue.put_nowait(("error", f"Erreur pendant l'analyse : {type(exc).__name__}."))


async def _stream_chat(base_url: str, payload: dict, queue: asyncio.Queue) -> str | None:
    timeout = httpx.Timeout(connect=10.0, read=LLM_DEADLINE_S + 30.0, write=30.0, pool=10.0)
    formats = [payload.get("format")]
    if isinstance(formats[0], dict):
        formats.append("json")  # Ollama < 0.5 only knows format="json"
    async with httpx.AsyncClient(timeout=timeout) as client:
        for attempt, fmt in enumerate(formats):
            body = dict(payload, format=fmt)
            async with client.stream("POST", f"{base_url}/api/chat", json=body) as resp:
                if resp.status_code == 400 and attempt + 1 < len(formats):
                    detail = (await resp.aread())[:200].decode("utf-8", "replace")
                    log.warning("Ollama rejected the JSON schema (%s); retrying "
                                "with format=json", detail)
                    continue
                if resp.status_code == 404:
                    raise EnrichmentError(
                        f"Modèle « {MODEL} » absent d'Ollama. Lance « docker exec "
                        f"homestock-ollama ollama pull {MODEL} »."
                    )
                if resp.status_code >= 400:
                    detail = (await resp.aread())[:200].decode("utf-8", "replace")
                    raise EnrichmentError(f"Ollama a renvoyé {resp.status_code} : {detail}")
                async for line in resp.aiter_lines():
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        chunk = json.loads(line)
                    except json.JSONDecodeError:
                        continue
                    if chunk.get("error"):
                        raise EnrichmentError(f"Ollama : {str(chunk['error'])[:200]}")
                    token = (chunk.get("message") or {}).get("content") or ""
                    if token:
                        queue.put_nowait(("token", token))
                    if chunk.get("done"):
                        return chunk.get("done_reason")
                return None
    return None


# ---------------------------------------------------------------------------
# Parsing helpers
# ---------------------------------------------------------------------------

_JSON_ESCAPES = {'"': '"', "\\": "\\", "/": "/", "b": "\b", "f": "\f",
                 "n": "\n", "r": "\r", "t": "\t"}
_SENTENCE_END = re.compile(r"[.!?…](?=[\s\"»)]|$)")
_PARTIAL_NOTE = " (Analyse interrompue : relance-la pour la compléter.)"


def _read_json_string(s: str, i: int) -> tuple[str, bool, int]:
    """Decode a JSON string body starting at s[i] (after the opening quote).
    Returns (value, closed, index after it); tolerates truncation."""
    out: list[str] = []
    n = len(s)
    while i < n:
        c = s[i]
        if c == "\\":
            if i + 1 >= n:
                break
            esc = s[i + 1]
            if esc == "u":
                hexa = s[i + 2:i + 6]
                if len(hexa) < 4:
                    break
                i += 6
                try:
                    cp = int(hexa, 16)
                except ValueError:
                    continue
                if 0xD800 <= cp < 0xDC00 and s[i:i + 2] == "\\u":
                    try:
                        low = int(s[i + 2:i + 6], 16)
                    except ValueError:
                        low = 0
                    if 0xDC00 <= low < 0xE000:
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00)
                        i += 6
                if not 0xD800 <= cp < 0xE000:
                    out.append(chr(cp))
                continue
            out.append(_JSON_ESCAPES.get(esc, esc))
            i += 2
            continue
        if c == '"':
            return "".join(out), True, i + 1
        out.append(c)
        i += 1
    return "".join(out), False, n


def _extract_json_string(text: str, key: str) -> tuple[str | None, bool]:
    """Value of ``"key": "..."`` in a possibly incomplete JSON document."""
    m = re.search(r'"' + re.escape(key) + r'"\s*:\s*"', text)
    if not m:
        return None, False
    value, closed, _ = _read_json_string(text, m.end())
    return value, closed


def _extract_partial_summary(accumulated: str) -> str | None:
    return _extract_json_string(accumulated, "summary")[0]


def _extract_partial_list(text: str, key: str) -> list[str]:
    """Fully-closed strings of ``"key": [ ... `` in an incomplete JSON."""
    m = re.search(r'"' + re.escape(key) + r'"\s*:\s*\[', text)
    if not m:
        return []
    items: list[str] = []
    i = m.end()
    while i < len(text):
        c = text[i]
        if c in " \t\r\n,":
            i += 1
        elif c == '"':
            value, closed, i = _read_json_string(text, i + 1)
            if not closed:
                break
            items.append(value)
        else:
            break
    return _safe_str_list(items)


def _parse_json_object(content: str) -> dict | None:
    content = content.strip()
    if content.startswith("```"):
        content = content.strip("`")
        if content.lower().startswith("json"):
            content = content[4:].lstrip()
    start, end = content.find("{"), content.rfind("}")
    candidates = [content[start:end + 1]] if 0 <= start < end else []
    candidates.append(content)
    for candidate in candidates:
        try:
            parsed = json.loads(candidate)
        except json.JSONDecodeError:
            continue
        if isinstance(parsed, dict):
            return parsed
    return None


def _clean_text(value) -> str | None:
    if value is None:
        return None
    text = " ".join(str(value).split())
    return text or None


def _trim_to_sentence(text: str | None) -> str | None:
    text = _clean_text(text)
    if not text:
        return None
    last = None
    for m in _SENTENCE_END.finditer(text):
        last = m.end()
    if last is None:
        return None
    return text[:last].strip() or None


def _safe_str_list(v, limit: int = 5) -> list[str]:
    if not isinstance(v, list):
        return []
    out: list[str] = []
    for x in v:
        s = _clean_text(x)
        if s and s.lower() not in (o.lower() for o in out):
            out.append(s)
    return out[:limit]


def _finalize(window: tuple, run: _LLMRun) -> WineEnrichment:
    start, end, keep = window
    text = run.text.strip()
    interrupted = run.timed_out or run.error is not None
    parsed = _parse_json_object(text) if text else None

    summary = _clean_text(parsed.get("summary")) if parsed else None
    ideal = _safe_str_list(parsed.get("pairings_ideal")) if parsed else []
    possible = _safe_str_list(parsed.get("pairings_possible")) if parsed else []

    if summary:
        status = "ok"
    else:
        raw, closed = _extract_json_string(text, "summary")
        ideal = ideal or _extract_partial_list(text, "pairings_ideal")
        possible = possible or _extract_partial_list(text, "pairings_possible")
        summary = _clean_text(raw) if closed else _trim_to_sentence(raw)
        if summary and not interrupted:
            status = "truncated"  # done_reason == "length": cut at a sentence
        elif summary or ideal or possible:
            status = "partial"
            if summary and not closed:
                summary += _PARTIAL_NOTE
        else:
            status = "failed"
    if run.done_reason == "length" and status == "ok":
        log.info("Ollama hit num_predict but the JSON was complete")

    return WineEnrichment(
        summary=summary,
        apogee_year_min=start,
        apogee_year_max=end,
        keeping_year_max=keep,
        pairings_ideal=ideal,
        pairings_possible=possible,
        llm_status=status,
        llm_error=run.error,
    )


# ---------------------------------------------------------------------------
# 1min.ai prompt and answer parsing
# ---------------------------------------------------------------------------

# Benchmarked on sonar / sonar-pro / gemini / mistral / gpt (December 2026).
ONEMIN_PROMPT = """Tu es sommelier. Analyse ce vin de ma cave et réponds UNIQUEMENT avec un objet JSON valide, sans texte autour ni balises Markdown.
Vin : {wine}.
{extra}Schéma :
{{"summary": "2 à 4 phrases en français : style du domaine et de la cuvée, cépages, profil du millésime, conseil de service (température, carafe)",
 "apogee_year_min": année à partir de laquelle il est à son apogée (entier),
 "apogee_year_max": dernière année de l'apogée (entier),
 "keeping_year_max": année limite de garde raisonnable (entier),
 "pairings_ideal": ["3 accords idéaux précis"],
 "pairings_possible": ["3 accords possibles"],
 "confidence": "haute|moyenne|faible (connais-tu vraiment cette cuvée ?)"}}
Les années sont absolues (ex. 2027), cohérentes : millésime ≤ apogee_year_min ≤ apogee_year_max ≤ keeping_year_max."""

# Perplexity answers carry citation markers: "…minérale[1][2]." / "[1, 3]".
_CITATION = re.compile(r"\s*\[\d+(?:\s*[,–-]\s*\d+)*\]")
_GENERIC_NAMES = {"bouteille", "vin", "vin rouge", "vin blanc", "vin rose"}


def _informative_name(nom: str | None, appellation: str | None,
                      domaine: str | None) -> str | None:
    """The fiche name when it tells more than appellation + domaine (often
    the cuvée), else None."""
    if not nom or not nom.strip():
        return None
    n = re.sub(r"\b(?:1[89]|20)\d\d\b", " ", _norm(nom))
    n = " ".join(n.split())
    if not n or n in _GENERIC_NAMES:
        return None
    if n in _norm(appellation, domaine):
        return None
    return " ".join(nom.split())


def build_onemin_prompt(*, appellation: str | None, domaine: str | None,
                        vintage: int | None, type_: str | None,
                        nom: str | None = None) -> str:
    parts = [" ".join((appellation or "").split()) or "appellation inconnue"]
    if domaine and domaine.strip():
        parts.append(" ".join(domaine.split()))
    parts.append(f"millésime {vintage}" if vintage else "sans millésime")
    colour = " ".join((type_ or "").split())
    if colour and _norm(colour) not in ("autre", "other", "inconnu"):
        parts.append(colour.lower())
    extra: list[str] = []
    label = _informative_name(nom, appellation, domaine)
    if label:
        extra.append(f"Nom sur ma fiche : « {label} » (souvent la cuvée).")
    if not vintage:
        extra.append("Millésime inconnu : mets null pour les trois années.")
    return ONEMIN_PROMPT.format(wine=" — ".join(parts),
                                extra="".join(line + "\n" for line in extra))


def strip_citations(value) -> str | None:
    """Text without citation markers ([1], [2][3]), Markdown bold or extra
    whitespace; None when empty."""
    if value is None:
        return None
    text = _CITATION.sub("", str(value)).replace("**", "")
    return _clean_text(text)


def _as_year(value) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    if isinstance(value, str) and re.fullmatch(r"\s*\d{4}\s*", value):
        return int(value)
    return None


def validate_llm_years(vintage: int | None, apogee_min, apogee_max,
                       keep) -> tuple[int, int, int] | None:
    """The LLM's (min, max, keep) when usable: integer years with
    vintage ≤ min ≤ max ≤ keep and keep − vintage ≤ MAX_KEEP_YEARS.
    None otherwise, and always None without a vintage."""
    if vintage is None:
        return None
    lo, hi, kp = (_as_year(v) for v in (apogee_min, apogee_max, keep))
    if lo is None or hi is None or kp is None:
        return None
    if not vintage <= lo <= hi <= kp:
        return None
    if kp - vintage > MAX_KEEP_YEARS:
        return None
    return (lo, hi, kp)


def _clean_pairings(value, limit: int = 5) -> list[str]:
    """Dishes without citations; commas inside a dish become " – " because
    the list is stored comma-joined and the phone splits it on ","."""
    if isinstance(value, str):
        value = value.split(",")
    if not isinstance(value, list):
        return []
    items: list[str] = []
    for x in value:
        if not isinstance(x, (str, int, float)) or isinstance(x, bool):
            continue
        s = strip_citations(x)
        if not s:
            continue
        s = re.sub(r"\s*[,;]\s*", " – ", s).strip(" –-.")
        if s:
            items.append(s)
    return _safe_str_list(items, limit)


def finalize_onemin(text: str, *, vintage: int | None,
                    window: tuple) -> tuple[WineEnrichment, str | None]:
    """Turn a 1min.ai answer into a WineEnrichment (+ the "confidence" it
    reported). Years: the LLM's when valid, else ``window`` (the
    compute_window() estimate); never any without a vintage. Raises
    EnrichmentError when nothing usable can be read."""
    parsed = _parse_json_object(text)
    if parsed is None:
        parsed = _parse_json_object(_CITATION.sub("", text))
    llm_years = None
    confidence = None
    if parsed is not None:
        raw_summary = parsed.get("summary")
        summary = strip_citations(raw_summary) if isinstance(raw_summary, str) else None
        ideal = _clean_pairings(parsed.get("pairings_ideal"))
        possible = _clean_pairings(parsed.get("pairings_possible"))
        llm_years = validate_llm_years(vintage, parsed.get("apogee_year_min"),
                                       parsed.get("apogee_year_max"),
                                       parsed.get("keeping_year_max"))
        conf = parsed.get("confidence")
        confidence = _clean_text(conf).lower() if isinstance(conf, str) and conf.strip() else None
        status = "ok" if summary else "partial"
    else:
        # Truncated JSON or plain prose: keep what can be read.
        raw, closed = _extract_json_string(text, "summary")
        summary = strip_citations(raw if closed else _trim_to_sentence(raw)) if raw else None
        ideal = _clean_pairings(_extract_partial_list(text, "pairings_ideal"))
        possible = _clean_pairings(_extract_partial_list(text, "pairings_possible"))
        if summary is None and "{" not in text:
            summary = strip_citations(_trim_to_sentence(text[:1500]) or text[:1500])
        status = "partial"
    if not summary and not ideal and not possible:
        raise EnrichmentError("Réponse de 1min.ai illisible. Réessaie.")
    if llm_years is None:
        log.info("1min.ai years unusable (%s), compute_window() estimate kept",
                 None if parsed is None else (parsed.get("apogee_year_min"),
                                              parsed.get("apogee_year_max"),
                                              parsed.get("keeping_year_max")))
    start, end, keep = llm_years or (window if vintage is not None else (None, None, None))
    return WineEnrichment(
        summary=summary,
        apogee_year_min=start,
        apogee_year_max=end,
        keeping_year_max=keep,
        pairings_ideal=ideal,
        pairings_possible=possible,
        llm_status=status,
    ), confidence
