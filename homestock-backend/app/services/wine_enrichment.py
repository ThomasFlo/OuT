"""Wine enrichment: deterministic drinking window + short local-LLM note.

Two halves:

* ``compute_window()`` is pure Python. It maps colour + appellation/domaine
  to an ageing profile (offsets in years after the vintage) taken from a
  lookup table, so the dates are instant, reproducible and never absurd.
  Asking a 3B model to do the table lookup + arithmetic produced garbage
  dates, and the ~1400-token prompt it needed took ~140 s to evaluate cold
  on the NAS CPU.
* ``enrich_wine_stream()`` asks the local Ollama model only for the French
  tasting note and the food pairings (short prompt, JSON-schema constrained
  output), one analysis at a time behind a process-wide semaphore and with a
  server-side deadline. The years saved in the DB always come from
  ``compute_window()``, never from the LLM.

If ``OLLAMA_BASE_URL`` is empty, the endpoints raise EnrichmentDisabled
(HTTP 503 / stream error code "disabled").

Env vars: OLLAMA_BASE_URL, OLLAMA_MODEL, LLM_KEEP_ALIVE (default "30m"),
LLM_DEADLINE_S (default 170), LLM_NUM_THREAD (optional int).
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
from dataclasses import dataclass, field

import httpx

log = logging.getLogger("homestock.wine_enrichment")


# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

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


# ---------------------------------------------------------------------------
# Deterministic drinking window
# ---------------------------------------------------------------------------

ROUGE, BLANC, ROSE, EFF, LIQ, MUT = (
    "rouge", "blanc", "rose", "effervescent", "liquoreux", "mute",
)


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
    # Years after the vintage: (apogee start, apogee end, keep until).
    offsets: tuple[int, int, int]
    match: re.Pattern[str]
    requires: tuple[re.Pattern[str], ...] = ()
    unless: re.Pattern[str] | None = None
    strict: bool = False     # an unknown colour (type "Autre") cannot match
    cru: bool = False        # tier already includes "grand cru / 1er cru"
    modifiers: bool = True   # Vieilles Vignes / Réserve / cru bumps allowed
    generic: bool = False    # colour fallback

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
_CHAMPAGNE = r"(?<!fine )(?<!grande )(?<!petite )champagne"
_CHAMPAGNE_HOUSES = (
    "moet", "chandon", "veuve clicquot", "clicquot", "ruinart", "krug",
    "bollinger", "taittinger", "laurent perrier", "pol roger", "roederer",
    "mumm", "heidsieck", "lanson", "deutz", "billecart", "pommery", "gosset",
    "drappier", "jacquesson", "perrier jouet", "feuillatte", "henriot",
    "philipponnat", "ayala", "duval leroy", "canard duchene", "de venoge",
    "thienot", "selosse", "egly ouriet", "larmandier", "agrapart", "vilmart",
    "bruno paillard", "delamotte", "joseph perrier", "dom perignon",
)
_EFF_WORDS = (
    _CHAMPAGNE, *_CHAMPAGNE_HOUSES, "cremant", "mousseux", "petillant",
    "pet nat", "petnat", "prosecco", "cava", "franciacorta", "spumante", "sekt",
    r"(?<!d )asti", "moscato d asti", "lambrusco", "blanquette de limoux",
    "clairette de die", "methode traditionnelle", "methode champenoise",
    "brut", "extra brut", "brut nature",
)
_LIQ_WORDS = (
    "moelleux", "liquoreux", "doux", "sauternes", "barsac", "yquem",
    "coteaux du layon", "bonnezeaux", "quarts de chaume", "coteaux de l aubance",
    "monbazillac", "loupiac", "sainte croix du mont", "saussignac", "cerons",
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

# --- Bourgogne vocabulary ----------------------------------------------------

_BURG_ROUGE_VILLAGES = (
    "gevrey chambertin", "morey saint denis", "chambolle musigny", "vougeot",
    "vosne romanee", "nuits saint georges", "fixin", "marsannay",
    "cote de nuits villages", "pommard", "volnay",
    r"(?<!cotes de )(?<!cote de )beaune", "aloxe corton", "savigny les beaune",
    "chorey les beaune", "monthelie", "auxey duresses", "santenay",
    "chassagne montrachet", "pernand vergelesses", "ladoix", "saint romain",
    "saint aubin", "maranges", "blagny", "cote de beaune villages",
    "mercurey", "givry", "rully",
)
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
    r"(?<!aloxe )(?<!ladoix )(?<!pernand )corton",
)
_BURG_GC_BLANC = (
    r"(?<!puligny )(?<!chassagne )montrachet", "corton charlemagne",
    "charlemagne", r"(?<!aloxe )(?<!ladoix )(?<!pernand )corton",
)
_CHABLIS_CRUS = (
    "grand cru", "1er cru", "vaudesir", "valmur", "blanchot", "bougros",
    "preuses", "grenouilles", "les clos", "montee de tonnerre", "fourchaume",
    "mont de milieu", "vaillons", "montmains", "vaucoupin", "cote de lechet",
    "beauroy", "vosgros", "butteaux", "sechet", "beugnons", "melinots",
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
    "belle epoque", "grande dame", "sir winston churchill", "salon",
    "clos des goisses", "dom ruinart", "grand siecle", "cuvee louise",
    "noble cuvee", "clos du mesnil", "cuvee prestige", "prestige",
    "cuvee william deutz", "amour de deutz",
)

# Most specific first: the first matching rule wins.
_RULES: tuple[_Rule, ...] = (
    # ---- Vins mutés / fortifiés ------------------------------------------
    _r("Porto vintage", {MUT}, (15, 40, 60), ("vintage",),
       requires=[("porto", "port")], unless=("lbv", "late bottled"),
       strict=True, cru=True, modifiers=False),
    _r("Porto LBV", {MUT}, (4, 10, 15), ("lbv", "late bottled"),
       strict=True, modifiers=False),
    _r("Porto", {MUT}, (3, 20, 40), ("porto", "port", "tawny", "colheita"),
       strict=True, modifiers=False),
    _r("Muscat doux naturel", {MUT}, (1, 4, 8), ("muscat",), strict=True, modifiers=False),
    _r("Vin doux naturel (Banyuls, Maury, Rivesaltes)", {MUT}, (3, 20, 40),
       ("banyuls", "maury", "rivesaltes", "rasteau", "rancio"), strict=True, modifiers=False),
    _r("Vin muté", {MUT}, (3, 15, 30), _ANY, strict=True, modifiers=False, generic=True),

    # ---- Effervescents ---------------------------------------------------
    _r("Champagne cuvée de prestige", {EFF}, (12, 25, 40), _CHAMPAGNE_PRESTIGE,
       strict=True, cru=True, modifiers=False),
    _r("Champagne brut sans année", {EFF}, (3, 5, 8),
       ("bsa", "brut sans annee", "sans annee", "non millesime", "nm"),
       requires=[(_CHAMPAGNE, *_CHAMPAGNE_HOUSES)], strict=True, modifiers=False),
    _r("Champagne millésimé", {EFF}, (8, 15, 25), (_CHAMPAGNE, *_CHAMPAGNE_HOUSES),
       strict=True, modifiers=False),
    _r("Prosecco / Asti / pétillant léger", {EFF}, (0, 1, 2),
       ("prosecco", r"(?<!d )asti", "moscato", "clairette de die", "lambrusco",
        "pet nat", "petnat", "petillant naturel"), strict=True, modifiers=False),
    _r("Crémant / méthode traditionnelle", {EFF}, (2, 4, 6),
       ("cremant", "blanquette de limoux", "franciacorta", "trento", "cava",
        "sekt", "methode traditionnelle", "vouvray", "montlouis", "saumur"),
       strict=True, modifiers=False),
    _r("Effervescent", {EFF}, (1, 3, 5), _ANY, strict=True, modifiers=False, generic=True),

    # ---- Liquoreux / moelleux --------------------------------------------
    _r("Sauternes / Barsac", {LIQ}, (10, 25, 50), ("sauternes", "barsac", "yquem"),
       strict=True, cru=True),
    _r("Liquoreux de Loire (Layon, Vouvray moelleux)", {LIQ}, (8, 20, 40),
       ("coteaux du layon", "layon", "bonnezeaux", "quarts de chaume", "chaume",
        "coteaux de l aubance", "vouvray", "montlouis", "savennieres"),
       strict=True),
    _r("Alsace vendanges tardives / SGN", {LIQ}, (8, 20, 40),
       ("vendanges? tardives?", "selection de grains nobles", "sgn", "vt"),
       strict=True, cru=True),
    _r("Tokaji", {LIQ}, (8, 25, 50), ("tokaji?", "tokay aszu", "aszu"), strict=True),
    _r("Vin de paille / grands liquoreux allemands", {LIQ}, (5, 20, 40),
       ("vin de paille", "beerenauslese", "trockenbeerenauslese", "eiswein", "icewine"),
       strict=True),
    _r("Jurançon moelleux", {BLANC, LIQ}, (4, 12, 20), ("jurancon", "pacherenc"),
       unless=("sec",)),
    _r("Liquoreux du Sud-Ouest", {LIQ}, (5, 15, 25),
       ("monbazillac", "loupiac", "cadillac", "sainte croix du mont", "saussignac",
        "cerons", "bergerac"), strict=True),
    _r("Liquoreux / moelleux", {LIQ}, (5, 15, 25), _ANY, strict=True, generic=True),

    # ---- Rosés -----------------------------------------------------------
    _r("Rosé de garde (Tavel, Bandol)", {ROSE}, (1, 3, 5), ("tavel", "bandol"),
       strict=True, modifiers=False),
    _r("Rosé", {ROSE}, (0, 1, 2), _ANY, strict=True, modifiers=False, generic=True),

    # ---- Primeurs (avant tout le reste pour les rouges/blancs) ------------
    _r("Vin nouveau / primeur", {ROUGE, BLANC}, (0, 1, 2), ("nouveau", "primeur"),
       modifiers=False),

    # ---- Beaujolais ------------------------------------------------------
    _r("Beaujolais cru structuré (Morgon, Moulin-à-Vent)", _R, (5, 10, 15),
       ("morgon", "moulin a vent")),
    _r("Beaujolais cru classique (Fleurie, Juliénas…)", _R, (4, 8, 10),
       ("fleurie", "julienas", "chenas", "cote de brouilly")),
    _r("Beaujolais cru léger (Brouilly, Chiroubles…)", _R, (3, 6, 8),
       ("brouilly", "chiroubles", "regnie", "saint amour")),
    _r("Beaujolais / Beaujolais-Villages", _R, (2, 4, 6), ("beaujolais",)),

    # ---- Bourgogne rouge -------------------------------------------------
    _r("Bourgogne rouge grand cru", _R, (15, 25, 40), _BURG_GC_ROUGE, cru=True),
    _r("Bourgogne rouge grand cru", _R, (15, 25, 40), ("grand cru",),
       requires=[_BURG_CTX_ROUGE], cru=True),
    _r("Bourgogne rouge 1er cru", _R, (8, 15, 22), ("1er cru",),
       requires=[_BURG_CTX_ROUGE], cru=True),
    _r("Bourgogne rouge village Côte de Nuits", _R, (8, 12, 18),
       ("gevrey chambertin", "morey saint denis", "chambolle musigny", "vougeot",
        "vosne romanee", "nuits saint georges", "fixin", "marsannay")),
    _r("Bourgogne rouge village Côte de Beaune", _R, (6, 10, 15),
       ("pommard", "volnay", r"(?<!cotes de )(?<!cote de )beaune", "aloxe corton",
        "savigny les beaune", "chorey les beaune", "monthelie", "auxey duresses",
        "santenay", "chassagne montrachet", "pernand vergelesses", "ladoix",
        "saint romain", "saint aubin", "maranges", "blagny",
        "cote de nuits villages", "cote de beaune villages")),
    _r("Bourgogne rouge Côte chalonnaise", _R, (4, 7, 10),
       ("mercurey", "givry", "rully", "cote chalonnaise")),
    _r("Bourgogne rouge régional / Hautes-Côtes", _R, (3, 5, 8),
       ("bourgogne", "hautes cotes", "coteaux bourguignons", "passetoutgrains?",
        "irancy", "epineuil", "macon")),

    # ---- Bourgogne blanc -------------------------------------------------
    _r("Chablis 1er cru / grand cru", _B, (4, 10, 18), _CHABLIS_CRUS,
       requires=[("chablis",)], unless=("petit chablis",), cru=True),
    _r("Petit Chablis", _B, (1, 3, 5), ("petit chablis",)),
    _r("Chablis", _B, (2, 4, 6), ("chablis",)),
    _r("Bourgogne blanc 1er cru / grand cru", _B, (6, 15, 25), _BURG_GC_BLANC, cru=True),
    _r("Bourgogne blanc 1er cru / grand cru", _B, (6, 15, 25), ("grand cru", "1er cru"),
       requires=[_BURG_CTX_BLANC], cru=True),
    _r("Bourgogne blanc village (Meursault, Puligny…)", _B, (4, 8, 15),
       ("meursault", "puligny montrachet", "chassagne montrachet", "saint aubin",
        "saint romain", "auxey duresses", "pernand vergelesses",
        "savigny les beaune", r"(?<!cotes de )(?<!cote de )beaune", "ladoix",
        "santenay", "monthelie", "morey saint denis", "nuits saint georges",
        "vougeot", "marsannay", "fixin")),
    _r("Pouilly-Fuissé", _B, (3, 6, 10), ("pouilly fuisse", "pouilly loche",
                                          "pouilly vinzelles")),
    _r("Bourgogne blanc régional / Mâcon", _B, (2, 4, 6),
       ("bourgogne", "macon", "saint veran", "vire clesse", "montagny", "rully",
        "mercurey", "givry", "bouzeron", "aligote", "hautes cotes")),

    # ---- Bordeaux rouge --------------------------------------------------
    _r("Bordeaux 1er grand cru classé", _R, (15, 30, 50), _BORDEAUX_ICONS,
       unless=_BORDEAUX_SECOND_WINES, cru=True),
    _r("Saint-Émilion grand cru classé", _R, (8, 18, 25), ("grand cru classe",),
       requires=[(_SAINT_EMILION,)], cru=True),
    _r("Grand cru classé Médoc / Graves", _R, (10, 20, 30),
       ("grand cru classe", "cru classe"), requires=[_MEDOC_GRAVES], cru=True),
    _r("Satellites de Saint-Émilion / Pomerol, Fronsac", _R, (4, 8, 12),
       ("montagne saint emilion", "lussac saint emilion", "puisseguin saint emilion",
        "saint georges saint emilion", "lalande de pomerol", "fronsac",
        "canon fronsac")),
    _r("Saint-Émilion grand cru", _R, (7, 15, 20), ("grand cru",),
       requires=[(_SAINT_EMILION,)], cru=True),
    _r("Pomerol", _R, (8, 15, 22), (r"(?<!lalande de )pomerol",)),
    _r("Saint-Émilion", _R, (4, 8, 12), (_SAINT_EMILION,)),
    _r("Médoc communal / cru bourgeois", _R, (6, 12, 18),
       ("cru bourgeois", "pauillac", "saint julien", "saint estephe", "margaux",
        "listrac", "moulis", "pessac leognan")),
    _r("Graves rouge", _R, (4, 8, 12), ("graves",)),
    _r("Médoc / Haut-Médoc", _R, (5, 10, 15), ("haut medoc", "medoc")),
    _r("Côtes de Bordeaux", _R, (4, 7, 10),
       ("cotes de bordeaux", "blaye", "cotes de bourg", "castillon", "francs",
        "cadillac")),
    _r("Bordeaux / Bordeaux supérieur", _R, (3, 6, 8), ("bordeaux",)),

    # ---- Bordeaux blanc --------------------------------------------------
    _r("Pessac-Léognan blanc", _B, (3, 6, 10), ("pessac leognan",)),
    _r("Graves blanc", _B, (2, 4, 6), ("graves",)),
    _r("Bordeaux blanc sec", _B, (1, 3, 5), ("bordeaux", "entre deux mers", "blaye",
                                              "cotes de bourg")),

    # ---- Rhône rouge -----------------------------------------------------
    _r("Hermitage", _R, (10, 20, 35), (r"(?<!crozes )hermitage", r"(?<!crozes )ermitage"),
       cru=True),
    _r("Côte-Rôtie / Cornas", _R, (10, 18, 25), ("cote rotie", "cornas"), cru=True),
    _r("Châteauneuf-du-Pape", _R, (8, 15, 25), ("chateauneuf du pape", "chateauneuf"),
       cru=True),
    _r("Crozes-Hermitage / Saint-Joseph", _R, (5, 10, 15),
       ("crozes hermitage", "crozes ermitage", "saint joseph")),
    _r("Gigondas / Vacqueyras", _R, (6, 12, 18), ("gigondas", "vacqueyras")),
    _r("Crus du Rhône sud (Rasteau, Cairanne, Lirac…)", _R, (4, 8, 12),
       ("rasteau", "cairanne", "vinsobres", "lirac", "beaumes de venise")),
    _r("Côtes du Rhône Villages", _R, (3, 6, 8), ("cotes du rhone villages",)),
    _r("Côtes du Rhône", _R, (2, 4, 6),
       ("cotes du rhone", "ventoux", "luberon", "costieres de nimes",
        "grignan les adhemar", "collines rhodaniennes")),

    # ---- Rhône blanc -----------------------------------------------------
    _r("Hermitage blanc", _B, (5, 15, 25), (r"(?<!crozes )hermitage",
                                            r"(?<!crozes )ermitage"), cru=True),
    _r("Châteauneuf-du-Pape blanc", _B, (3, 8, 15), ("chateauneuf",), cru=True),
    _r("Condrieu", _B, (1, 4, 6), ("condrieu", "chateau grillet")),
    _r("Rhône nord blanc", _B, (2, 5, 8), ("crozes hermitage", "crozes ermitage",
                                           "saint joseph", "saint peray")),
    _r("Côtes du Rhône blanc", _B, (1, 3, 5),
       ("cotes du rhone", "ventoux", "luberon", "costieres de nimes", "lirac",
        "vacqueyras", "gigondas")),

    # ---- Loire (blancs d'abord : couleur inconnue → Sancerre blanc) -------
    _r("Muscadet", _B, (0, 2, 4), ("muscadet", "gros plant")),
    _r("Savennières", _B, (4, 12, 20), ("savennieres", "coulee de serrant",
                                        "roche aux moines")),
    _r("Vouvray / Montlouis sec", _B, (3, 8, 15), ("vouvray", "montlouis", "jasnieres")),
    _r("Sancerre / Pouilly-Fumé", _B, (2, 4, 6),
       ("sancerre", "pouilly fume", "blanc fume de pouilly", "menetou salon",
        "quincy", "reuilly", "coteaux du giennois")),
    _r("Anjou / Saumur / Touraine blanc", _B, (1, 3, 5),
       ("anjou", "saumur", "touraine", "cheverny", "cour cheverny", "valencay")),
    _r("Chinon / Bourgueil / Saumur-Champigny", _R, (3, 6, 10),
       ("chinon", "bourgueil", "saumur champigny")),
    _r("Sancerre / Menetou-Salon rouge", _R, (2, 5, 8),
       ("sancerre", "menetou salon", "reuilly")),
    _r("Touraine / Anjou rouge", _R, (2, 4, 6),
       ("touraine", "anjou", "saumur", "cheverny", "coteaux du loir",
        "saint pourcain", "cote roannaise", "valencay", "haut poitou")),

    # ---- Sud-Ouest, Languedoc-Roussillon, Provence, Corse -----------------
    _r("Bandol / Cahors / Madiran", _R, (5, 10, 15), ("bandol", "cahors", "madiran")),
    _r("Sud-Ouest structuré (Pécharmant, Irouléguy…)", _R, (3, 7, 12),
       ("pecharmant", "irouleguy", "saint mont", "marcillac")),
    _r("Crus du Languedoc-Roussillon", _R, (3, 6, 10),
       ("pic saint loup", "terrasses du larzac", "faugeres", "saint chinian",
        "minervois", "corbieres", "la clape", "pezenas", "fitou", "cabardes",
        "malepere", "collioure", "cotes du roussillon villages",
        "gres de montpellier", "montpeyroux", "la liviniere", "boutenac",
        "languedoc villages")),
    _r("Sud-Ouest", _R, (2, 5, 8),
       ("bergerac", "cotes de duras", "buzet", "marmandais", "fronton", "gaillac",
        "brulhois")),
    _r("Provence / Corse rouge", _R, (2, 5, 8),
       ("cotes de provence", "coteaux d aix", "coteaux varois", "baux de provence",
        "palette", "bellet", "provence", "patrimonio", "ajaccio", "corse")),
    _r("Languedoc / Pays d'Oc", _R, (1, 3, 5),
       ("languedoc", "pays d oc", "oc", "herault", "cotes catalanes",
        "cotes du roussillon", "roussillon", "cevennes", "vin de pays", "igp",
        "vin de france")),

    # ---- Alsace, Jura, Savoie --------------------------------------------
    _r("Vin jaune / Château-Chalon", _B, (10, 30, 50), ("vin jaune", "chateau chalon"),
       cru=True),
    _r("Riesling / Gewurztraminer / Pinot gris", _B, (3, 8, 15),
       ("riesling", "gewurztraminer", "gewurz", "pinot gris")),
    _r("Alsace courant", _B, (1, 3, 5),
       ("alsace", "sylvaner", "pinot blanc", "edelzwicker", "klevener", "auxerrois")),
    _r("Alsace rouge", _R, (2, 4, 6), ("alsace",)),
    _r("Jura blanc", _B, (2, 8, 12), ("arbois", "cotes du jura", "l etoile", "jura")),
    _r("Jura rouge", _R, (2, 5, 8), ("arbois", "cotes du jura", "jura", "poulsard",
                                     "trousseau")),
    _r("Savoie rouge (Mondeuse)", _R, (2, 5, 8), ("mondeuse",)),
    _r("Savoie blanc", _B, (1, 3, 5), ("savoie", "apremont", "chignin", "roussette",
                                       "jacquere", "abymes", "crepy", "seyssel")),
    _r("Savoie rouge", _R, (2, 4, 6), ("savoie",)),

    # ---- Quelques classiques étrangers -------------------------------------
    _r("Barolo / Barbaresco / Brunello", _R, (8, 20, 30),
       ("barolo", "barbaresco", "brunello", "taurasi"), cru=True),
    _r("Amarone", _R, (5, 15, 25), ("amarone",)),
    _r("Espagne gran reserva", _R, (8, 20, 30), ("gran reserva",), modifiers=False),
    _r("Espagne reserva", _R, (5, 12, 20), ("reserva",),
       requires=[("rioja", "ribera del duero", "navarra", "priorat", "toro")],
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

    # ---- Repli par couleur -------------------------------------------------
    _r("Rouge", _R, (3, 6, 10), _ANY, strict=True, generic=True),
    _r("Blanc", _B, (1, 3, 5), _ANY, strict=True, generic=True),
)

_MOD_CRU = _alt("grand cru", "1er cru")
_MOD_RESERVE = _alt("reserve", "reserva", "riserva", "cuvee prestige", "prestige")
_MOD_VV = _alt("vieilles? vignes?", "vv")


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


def _match_rule(appellation: str | None, domaine: str | None,
                type_: str | None) -> tuple[_Rule | None, str]:
    text = _norm(appellation, domaine)
    colour = _infer_colour(type_, text, _norm(appellation))
    if not text and colour is None:
        return None, text
    for rule in _RULES:
        if rule.matches(text, colour):
            return rule, text
    return None, text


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
) -> tuple[int | None, int | None, int | None]:
    """Drinking window ``(apogee_year_min, apogee_year_max, keeping_year_max)``.

    Pure and deterministic. Returns ``(None, None, None)`` when there is no
    valid vintage (never invents one) or when neither the colour nor the
    appellation is recognised. Guarantees vintage ≤ min ≤ max ≤ keep.
    """
    vintage = _valid_vintage(millesime)
    if vintage is None:
        return (None, None, None)
    rule, text = _match_rule(appellation, domaine, type_)
    if rule is None:
        return (None, None, None)

    factor = 1.0
    if rule.modifiers:
        if not rule.cru and _MOD_CRU.search(text):
            factor *= 1.3
        if _MOD_RESERVE.search(text):
            factor *= 1.2
        if _MOD_VV.search(text):
            factor *= 1.15
        factor = min(factor, 1.5)
    start, end, keep = (int(o * factor + 0.5) for o in rule.offsets)
    start = max(start, 0)
    end = max(end, start)
    keep = max(keep, end)
    return (vintage + start, vintage + end, vintage + keep)


def window_family(appellation: str | None, domaine: str | None,
                  type_: str | None) -> str | None:
    """Human label of the matched family (None for colour fallbacks)."""
    rule, _ = _match_rule(appellation, domaine, type_)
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


class EnrichmentError(Exception):
    """Raised when the analysis cannot produce anything usable."""


class EnrichmentDisabled(EnrichmentError):
    """Raised when no LLM is configured — endpoint maps this to 503."""


# One analysis at a time: two phones asking together would otherwise make
# Ollama split a weak CPU in two (or reload the model) and both time out.
_LLM_SEMAPHORE = asyncio.Semaphore(1)
_waiters: list[object] = []


def _queue_position(ticket: object) -> int:
    try:
        return _waiters.index(ticket) + 1
    except ValueError:
        return 1


def _build_user_prompt(*, appellation, domaine, vintage, type_, window, family) -> str:
    lines = [f"Vin : {appellation or 'appellation inconnue'}"
             + (f" {vintage}" if vintage else " (sans millésime)")]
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
) -> WineEnrichment:
    """Non-streaming variant: same pipeline, returns only the final result."""
    final: WineEnrichment | None = None
    async with aclosing(enrich_wine_stream(
        appellation=appellation, domaine=domaine, millesime=millesime, type_=type_,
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


async def enrich_wine_stream(
    *,
    appellation: str | None,
    domaine: str | None,
    millesime: int | None,
    type_: str | None,
):
    """Run one analysis, yielding progress events.

    Wire-ready events (forwarded as-is by the router):
      {"type": "started"}
      {"type": "window", "apogee_year_min", "apogee_year_max", "keeping_year_max"}
      {"type": "queued", "position": n}      while another analysis runs
      {"type": "ping"}                        after ~15 s without any event
      {"type": "summary", "text": "..."}      cumulative summary so far
    Terminal event (the router persists it, then sends the DTO):
      {"type": "done", "enrichment": WineEnrichment}
    Raises EnrichmentDisabled before anything when no LLM is configured, and
    EnrichmentError only when there is nothing at all to save.
    """
    base_url = ollama_base_url()
    if not base_url:
        raise EnrichmentDisabled(
            "Analyse désactivée : OLLAMA_BASE_URL n'est pas configuré sur le serveur."
        )

    window = compute_window(appellation, domaine, millesime, type_)
    family = window_family(appellation, domaine, type_)
    yield {"type": "started"}
    yield {
        "type": "window",
        "apogee_year_min": window[0],
        "apogee_year_max": window[1],
        "keeping_year_max": window[2],
    }

    user_prompt = _build_user_prompt(
        appellation=appellation, domaine=domaine,
        vintage=_valid_vintage(millesime), type_=type_,
        window=window, family=family,
    )
    payload = _chat_payload(user_prompt, stream=True)
    run = _LLMRun()
    async with aclosing(_run_llm(base_url, payload, run)) as events:
        async for event in events:
            yield event

    enrichment = _finalize(window, run)
    if enrichment.llm_status == "failed" and window[0] is None:
        # Nothing to save at all: surface the actionable reason.
        raise EnrichmentError(run.error or "Le modèle n'a rien répondu. Réessaie.")
    if enrichment.llm_status != "ok":
        log.warning("Enrichment ended with status %s: %s",
                    enrichment.llm_status, run.error or run.done_reason)
    yield {"type": "done", "enrichment": enrichment}


async def _run_llm(base_url: str, payload: dict, run: _LLMRun):
    """Wait for the LLM slot, then stream the Ollama answer into ``run``.

    Yields queued / ping / summary events. Never raises for LLM failures:
    they are recorded in ``run.error`` / ``run.timed_out``.
    """
    ticket = object()
    acquire: asyncio.Future | None = None
    acquired = False
    last_sent = time.monotonic()
    try:
        if _LLM_SEMAPHORE.locked() or _waiters:
            _waiters.append(ticket)
            position = _queue_position(ticket)
            yield {"type": "queued", "position": position}
            last_sent = time.monotonic()
            acquire = asyncio.ensure_future(_LLM_SEMAPHORE.acquire())
            while True:
                since = time.monotonic() - last_sent
                await asyncio.wait({acquire}, timeout=max(0.05, min(2.0, PING_INTERVAL_S - since)))
                if acquire.done():
                    break
                new_position = _queue_position(ticket)
                if new_position != position:
                    position = new_position
                    yield {"type": "queued", "position": position}
                    last_sent = time.monotonic()
                elif time.monotonic() - last_sent >= PING_INTERVAL_S - 0.05:
                    yield {"type": "ping"}
                    last_sent = time.monotonic()
            acquire.result()
            acquired = True
            _waiters.remove(ticket)
        else:
            await _LLM_SEMAPHORE.acquire()
            acquired = True

        t_start = time.monotonic()
        deadline = t_start + LLM_DEADLINE_S
        log.info("Ollama %s: prompt ~%d chars, deadline %.0fs",
                 MODEL, len(SYSTEM_PROMPT) + len(payload["messages"][1]["content"]),
                 LLM_DEADLINE_S)
        queue: asyncio.Queue = asyncio.Queue()
        pump = asyncio.create_task(_pump_ollama(base_url, payload, queue))
        getter: asyncio.Future | None = None
        last_summary: str | None = None
        try:
            while True:
                now = time.monotonic()
                if now >= deadline:
                    run.timed_out = True
                    run.error = (f"Le modèle n'a pas fini en {int(LLM_DEADLINE_S)} s "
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
                    log.info("Ollama finished in %.1fs (done_reason=%s)",
                             time.monotonic() - t_start, value)
                    break
                else:
                    run.error = value
                    break
        finally:
            if getter is not None:
                getter.cancel()
            pump.cancel()
    finally:
        if ticket in _waiters:
            _waiters.remove(ticket)
        if acquired:
            _LLM_SEMAPHORE.release()
        elif acquire is not None:
            if acquire.done() and not acquire.cancelled() and acquire.exception() is None:
                _LLM_SEMAPHORE.release()  # granted just as we were cancelled
            else:
                acquire.cancel()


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
        queue.put_nowait(("error", "Ollama injoignable : vérifie que le conteneur "
                                   "homestock-ollama tourne (docker ps)."))
    except httpx.TimeoutException:
        queue.put_nowait(("error", "Ollama ne répond pas (délai dépassé). Réessaie."))
    except httpx.HTTPError as exc:
        log.warning("Ollama call failed: %r", exc)
        queue.put_nowait(("error", f"Appel au modèle échoué : {type(exc).__name__}."))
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
