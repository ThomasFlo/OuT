"""Fill in missing object embeddings in the background.

Objects saved while the embeddings container was down (or still loading its
model) are stored with ``nom_embedding = NULL`` and are invisible to semantic
search. This module computes those vectors later, in small batches.

Safety: it only ever writes rows whose ``nom_embedding`` is still NULL, with
a raw UPDATE that touches no other column (in particular it does not bump
``date_modification``, which the apps use for ordering/sync).
"""
import asyncio
import logging

from sqlalchemy import text

from .. import models
from ..database import SessionLocal
from .embedding import embed_texts, objet_embedding_text

log = logging.getLogger("homestock.embedding.backfill")

BATCH_SIZE = 16
# After a successful pass, look again from time to time: objects created
# during a later embeddings outage get picked up without a restart.
RECHECK_INTERVAL_S = 600
RETRY_MIN_S = 10
RETRY_MAX_S = 300

_UPDATE_SQL = text(
    "UPDATE objets SET nom_embedding = CAST(:vec AS vector) "
    "WHERE id = :id AND nom_embedding IS NULL"
)


def _vector_literal(vec: list[float]) -> str:
    return "[" + ",".join(repr(float(x)) for x in vec) + "]"


def backfill_missing_embeddings(batch_size: int = BATCH_SIZE) -> int | None:
    """Embed every object whose vector is NULL.

    Returns the number of rows filled, or ``None`` if the embeddings service
    could not be reached (the caller retries later). Blocking: run it in a
    worker thread.
    """
    filled = 0
    last_id = 0
    db = SessionLocal()
    try:
        while True:
            rows = (
                db.query(
                    models.Objet.id,
                    models.Objet.nom,
                    models.Objet.sous_categorie,
                    models.Objet.notes,
                    models.Objet.categorie,
                )
                .filter(models.Objet.nom_embedding.is_(None), models.Objet.id > last_id)
                .order_by(models.Objet.id)
                .limit(batch_size)
                .all()
            )
            # Release the read snapshot before the (slow) HTTP call.
            db.rollback()
            if not rows:
                return filled
            texts = [
                objet_embedding_text(r.nom, r.sous_categorie, r.notes, r.categorie)
                for r in rows
            ]
            vectors = embed_texts(texts)
            if vectors is None or len(vectors) != len(rows):
                return None
            for row, vec in zip(rows, vectors):
                result = db.execute(
                    _UPDATE_SQL, {"id": row.id, "vec": _vector_literal(vec)}
                )
                filled += result.rowcount or 0
            db.commit()
            last_id = rows[-1].id
    except Exception:  # noqa: BLE001 - never crash the API for a backfill
        db.rollback()
        log.exception("Embedding backfill aborted")
        return None
    finally:
        db.close()


async def backfill_forever() -> None:
    """Startup task: retry until the embeddings service answers, then re-check
    periodically. Never raises; never blocks the event loop."""
    delay = RETRY_MIN_S
    while True:
        try:
            filled = await asyncio.to_thread(backfill_missing_embeddings)
        except Exception:  # noqa: BLE001
            log.exception("Embedding backfill crashed")
            filled = None
        if filled is None:
            log.info("Embedding backfill: service not ready, retry in %ss", delay)
            await asyncio.sleep(delay)
            delay = min(delay * 2, RETRY_MAX_S)
            continue
        if filled:
            log.info("Embedding backfill: %d object(s) indexed", filled)
        delay = RETRY_MIN_S
        await asyncio.sleep(RECHECK_INTERVAL_S)
