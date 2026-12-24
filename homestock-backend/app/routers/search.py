"""Hybrid search: three rankers fused via Reciprocal Rank Fusion (RRF).

- Semantic (pgvector cosine on multilingual embeddings) — handles paraphrases.
- Full-text French with prefix matching (``to_tsquery`` + ``:*``) — handles
  morphology and short prefixes like "mando" → "mandalorian".
- Fuzzy trigram + ILIKE prefix (``pg_trgm``) — handles typos like
  "mandolorian" → "mandalorian" and very short prefixes that the FTS misses.
"""
import logging
import re

from fastapi import APIRouter, Depends
from sqlalchemy import text
from sqlalchemy.orm import Session, joinedload

from .. import models, schemas
from ..database import SEMANTIC_THRESHOLD, get_db
from ..services.embedding import SEARCH_TIMEOUT_S, embed_one

router = APIRouter(prefix="/search", tags=["search"])
log = logging.getLogger("homestock.search")

RRF_K = 60  # standard RRF damping constant
FUZZY_THRESHOLD = 0.2  # pg_trgm similarity threshold
WORD_FUZZY_THRESHOLD = 0.5  # pg_trgm word_similarity threshold (query inside a longer name)


def _isolated(db: Session, name: str, fn, *args):
    """Run one ranker inside a SAVEPOINT.

    In PostgreSQL a failed statement aborts the whole transaction; without
    the savepoint, e.g. a pgvector error in the semantic ranker would make the
    full-text and fuzzy rankers fail too and the user would get a 500 instead
    of degraded-but-useful results.
    """
    try:
        with db.begin_nested():
            return fn(db, *args)
    except Exception:  # noqa: BLE001 - degrade, never fail the whole search
        log.exception("Search ranker %s failed; ignoring it for this query", name)
        return []


def _semantic_ranking(db: Session, vector, limit: int, threshold: float):
    """Return [(objet_id, cosine_similarity)] above threshold, best first.

    Exact scan (no ANN index): for a household inventory it is fast and,
    unlike the old IVFFlat index, never misses a row.
    """
    if vector is None:
        return []
    # pgvector cosine distance operator is <=> ; similarity = 1 - distance.
    distance = models.Objet.nom_embedding.cosine_distance(vector)
    rows = (
        db.query(models.Objet.id, distance.label("dist"))
        .filter(models.Objet.nom_embedding.isnot(None))
        .order_by(distance)
        .limit(limit * 3)
        .all()
    )
    out = []
    for obj_id, dist in rows:
        similarity = 1.0 - float(dist)
        if similarity >= threshold:
            out.append((obj_id, similarity))
    return out


_FTS_DOC = (
    "to_tsvector('french', "
    "coalesce(nom,'') || ' ' || coalesce(sous_categorie,'') || ' ' || "
    "coalesce(notes,'') || ' ' || coalesce(categorie,''))"
)


def _prefix_tsquery(query: str) -> str:
    """Turn a free-text query into a ``to_tsquery`` string with prefix wildcards.

    "mug mando" -> "mug:* & mando:*". Punctuation and tsquery operators are
    stripped so user input can't break the query.
    """
    words = re.findall(r"[\wÀ-ÿ]+", query, flags=re.UNICODE)
    return " & ".join(f"{w}:*" for w in words if w)


def _fulltext_ranking(db: Session, query: str, limit: int):
    """French ts_vector ranking with prefix matching on every term."""
    tsq = _prefix_tsquery(query)
    if not tsq:
        return []
    sql = text(
        f"SELECT id, ts_rank({_FTS_DOC}, to_tsquery('french', :q)) AS rank "
        f"FROM objets WHERE {_FTS_DOC} @@ to_tsquery('french', :q) "
        "ORDER BY rank DESC LIMIT :lim"
    )
    try:
        # Savepoint: a rejected tsquery must not abort the outer transaction,
        # otherwise the plainto_tsquery fallback below could never run.
        with db.begin_nested():
            rows = db.execute(sql, {"q": tsq, "lim": limit * 3}).all()
    except Exception:
        # If the constructed tsquery is somehow invalid, fall back to plain.
        sql = text(
            f"SELECT id, ts_rank({_FTS_DOC}, plainto_tsquery('french', :q)) AS rank "
            f"FROM objets WHERE {_FTS_DOC} @@ plainto_tsquery('french', :q) "
            "ORDER BY rank DESC LIMIT :lim"
        )
        rows = db.execute(sql, {"q": query, "lim": limit * 3}).all()
    return [(row[0], float(row[1])) for row in rows]


def _fuzzy_ranking(db: Session, query: str, limit: int):
    """Trigram similarity + word-level matching on the object name.

    Covers the cases the FTS misses, anywhere in the name (« Mug Mandalorian »):
    - typos ("mandolorian" vs "mandalorian") via ``word_similarity()``;
    - short fragments ("mando") via a word-prefix / substring ``LIKE``.
    """
    clean = query.strip().lower()
    if not clean:
        return []
    like = clean.replace("!", "!!").replace("%", "!%").replace("_", "!_")
    # A 1-2 letter fragment inside a word is noise; only match it as a prefix.
    contains = f"%{like}%" if len(clean) >= 3 else f"{like}%"
    sql = text(
        "SELECT id, GREATEST("
        "  similarity(lower(nom), :q),"
        "  word_similarity(:q, lower(nom)),"
        "  CASE WHEN lower(nom) LIKE :prefix ESCAPE '!' THEN 0.95"
        "       WHEN lower(nom) LIKE :word_prefix ESCAPE '!' THEN 0.9"
        "       WHEN lower(nom) LIKE :contains ESCAPE '!' THEN 0.7"
        "       ELSE 0 END"
        ") AS sim "
        "FROM objets "
        "WHERE similarity(lower(nom), :q) >= :thr "
        "   OR word_similarity(:q, lower(nom)) >= :wthr "
        "   OR lower(nom) LIKE :contains ESCAPE '!' "
        "ORDER BY sim DESC LIMIT :lim"
    )
    rows = db.execute(
        sql,
        {
            "q": clean,
            "prefix": f"{like}%",
            "word_prefix": f"% {like}%",
            "contains": contains,
            "thr": FUZZY_THRESHOLD,
            "wthr": WORD_FUZZY_THRESHOLD,
            "lim": limit * 3,
        },
    ).all()
    return [(row[0], float(row[1])) for row in rows]


def _reciprocal_rank_fusion(*rankings: list[tuple[int, float]]):
    """Combine multiple ranked lists into one fused score per id."""
    fused: dict[int, float] = {}
    for ranking in rankings:
        for rank_index, (obj_id, _score) in enumerate(ranking):
            fused[obj_id] = fused.get(obj_id, 0.0) + 1.0 / (RRF_K + rank_index + 1)
    return sorted(fused.items(), key=lambda kv: kv[1], reverse=True)


@router.post("", response_model=list[schemas.ObjetSearchResult])
def search(req: schemas.SearchRequest, db: Session = Depends(get_db)):
    query = req.query.strip()
    if not query:
        return []

    threshold = req.threshold if req.threshold is not None else SEMANTIC_THRESHOLD
    # Short timeout: if the embeddings container is slow or down, answer with
    # full-text + fuzzy results instead of making the user wait 30 s.
    vector = embed_one(query, timeout=SEARCH_TIMEOUT_S)
    semantic = _isolated(db, "semantic", _semantic_ranking, vector, req.limit, threshold)
    fulltext = _isolated(db, "fulltext", _fulltext_ranking, query, req.limit)
    fuzzy = _isolated(db, "fuzzy", _fuzzy_ranking, query, req.limit)
    fused = _reciprocal_rank_fusion(semantic, fulltext, fuzzy)[: req.limit]

    if not fused:
        return []

    ids = [obj_id for obj_id, _ in fused]
    score_by_id = dict(fused)
    objets = (
        db.query(models.Objet)
        .options(joinedload(models.Objet.emplacement), joinedload(models.Objet.vin))
        .filter(models.Objet.id.in_(ids))
        .all()
    )
    by_id = {o.id: o for o in objets}

    results: list[schemas.ObjetSearchResult] = []
    for obj_id, score in fused:
        obj = by_id.get(obj_id)
        if not obj:
            continue
        result = schemas.ObjetSearchResult.model_validate(obj)
        result.score = round(score, 4)
        if obj.emplacement and obj.emplacement.zone_id:
            zone = db.get(models.Zone, obj.emplacement.zone_id)
            result.zone_nom = zone.nom if zone else None
            result.zone_site = zone.site if zone else None
        results.append(result)
    return results
