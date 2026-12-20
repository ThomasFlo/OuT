"""Cave à vins endpoints: listing, stats, enrichment and 'open a bottle'."""
import json
import logging
from contextlib import aclosing
from datetime import datetime

from fastapi import APIRouter, Depends, HTTPException
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import StreamingResponse
from sqlalchemy import func, or_
from sqlalchemy.orm import Session, joinedload

from .. import models, schemas
from ..database import SessionLocal, get_db
from ..services.websocket import broadcast_sync
from ..services.wine_enrichment import (
    EnrichmentDisabled,
    EnrichmentError,
    WineEnrichment,
    enrich_wine,
    enrich_wine_stream,
    MODEL as ENRICHMENT_MODEL,
)

log = logging.getLogger("homestock.wine")

router = APIRouter(prefix="/vins", tags=["vins"])


@router.get("", response_model=list[schemas.ObjetOut])
def list_vins(
    type: str | None = None,
    millesime: int | None = None,
    domaine: str | None = None,
    db: Session = Depends(get_db),
):
    query = (
        db.query(models.Objet)
        .join(models.Vin, models.Vin.objet_id == models.Objet.id)
        .options(joinedload(models.Objet.emplacement), joinedload(models.Objet.vin))
    )
    if type:
        query = query.filter(models.Vin.type == type)
    if millesime is not None:
        query = query.filter(models.Vin.millesime == millesime)
    if domaine:
        query = query.filter(models.Vin.domaine.ilike(f"%{domaine}%"))
    return query.all()


@router.get("/stats")
def wine_stats(db: Session = Depends(get_db)):
    total = db.query(func.coalesce(func.sum(models.Vin.nombre_bouteilles), 0)).scalar()
    by_type = (
        db.query(models.Vin.type, func.coalesce(func.sum(models.Vin.nombre_bouteilles), 0))
        .group_by(models.Vin.type)
        .all()
    )
    return {
        "total_bouteilles": int(total or 0),
        "par_type": {(t or "Autre"): int(n) for t, n in by_type},
    }


def _load_wine_args(db: Session, objet_id: int) -> dict:
    obj = (
        db.query(models.Objet)
        .options(joinedload(models.Objet.vin))
        .filter(models.Objet.id == objet_id)
        .first()
    )
    if not obj or not obj.vin:
        raise HTTPException(404, "Vin introuvable")
    # Plain values only: ORM instances must not outlive the request session.
    return dict(
        appellation=obj.vin.appellation,
        domaine=obj.vin.domaine,
        millesime=obj.vin.millesime,
        type_=obj.vin.type,
    )


def _merge_text(current: str | None, new: str | None, authoritative: bool) -> str | None:
    """Never replace something with nothing; only a full LLM answer may
    replace an existing text, a partial one only fills an empty field."""
    if not new:
        return current
    if authoritative or not current:
        return new
    return current


def _persist_enrichment(objet_id: int, final: WineEnrichment) -> dict | None:
    """Write an enrichment result with its own short-lived session.

    Runs in the threadpool. Returns the serialized ObjetOut, or None if the
    wine vanished meanwhile. Only the enrichment columns of the `vins` row
    are touched. The years always come from compute_window(); the LLM texts
    only overwrite existing ones when the answer is complete.
    """
    with SessionLocal() as s:
        obj = (
            s.query(models.Objet)
            .options(joinedload(models.Objet.vin), joinedload(models.Objet.emplacement))
            .filter(models.Objet.id == objet_id)
            .first()
        )
        if not obj or not obj.vin:
            return None
        v = obj.vin
        authoritative = final.llm_status in ("ok", "truncated")
        v.apogee_year_min = final.apogee_year_min
        v.apogee_year_max = final.apogee_year_max
        v.keeping_year_max = final.keeping_year_max
        v.enrichment_summary = _merge_text(v.enrichment_summary, final.summary, authoritative)
        # Lists are stored comma-joined; the Android client splits on ", ".
        v.pairings_ideal = _merge_text(
            v.pairings_ideal, ", ".join(final.pairings_ideal), authoritative)
        v.pairings_possible = _merge_text(
            v.pairings_possible, ", ".join(final.pairings_possible), authoritative)
        v.enriched_at = datetime.utcnow()
        if authoritative:
            source = ENRICHMENT_MODEL
        elif final.llm_status == "partial":
            source = f"{ENRICHMENT_MODEL} (partiel)"
        else:
            source = "dates seules"
        v.enrichment_source = source[:64]
        s.commit()
        s.refresh(obj)
        return schemas.ObjetOut.model_validate(obj).model_dump(mode="json")


@router.post("/{objet_id}/enrich", response_model=schemas.ObjetOut)
async def enrich_vin(objet_id: int, db: Session = Depends(get_db)):
    """Fill in the drinking window (computed) and the sommelier note (local LLM).

    Same pipeline as /enrich/stream, without progress events. Idempotent.
    503 when no LLM is configured, 502 when nothing at all could be produced.
    If the LLM fails or times out, the computed window is still saved (200).
    """
    wine_args = _load_wine_args(db, objet_id)
    # Don't pin a pooled DB connection for the whole (minutes-long) LLM call.
    db.close()
    try:
        result = await enrich_wine(**wine_args)
    except EnrichmentDisabled as exc:
        raise HTTPException(503, str(exc))
    except EnrichmentError as exc:
        raise HTTPException(502, str(exc))

    payload = await run_in_threadpool(_persist_enrichment, objet_id, result)
    if payload is None:
        raise HTTPException(404, "Le vin a été supprimé pendant l'analyse.")
    broadcast_sync("objet", "updated", objet_id)
    return payload


def _ndjson(event: dict) -> str:
    return json.dumps(event, ensure_ascii=False) + "\n"


@router.post("/{objet_id}/enrich/stream")
async def enrich_vin_stream(objet_id: int, db: Session = Depends(get_db)):
    """Streaming variant of /enrich (application/x-ndjson, one event per line):

      {"type":"started"}
      {"type":"window","apogee_year_min":2028,"apogee_year_max":2033,
       "keeping_year_max":2038}                      ← computed instantly
                                                       (years may be null)
      {"type":"queued","position":1}                 ← another analysis runs;
                                                       re-sent when it changes
      {"type":"ping"}                                ← heartbeat after ~15 s
                                                       without other events
      {"type":"summary","text":"Le Moulin-à-Vent…"}  ← cumulative summary
      {"type":"done","objet":{...ObjetOut...}}       ← terminal, after persist
      {"type":"error","message":"…","code"?:"…"}     ← terminal on failure

    If the LLM fails or times out, the computed window is still persisted and
    `done` is sent (the summary may be missing or partial).
    """
    wine_args = _load_wine_args(db, objet_id)

    async def emit():
        try:
            final = None
            async with aclosing(enrich_wine_stream(**wine_args)) as events:
                async for event in events:
                    if event.get("type") == "done":
                        final = event["enrichment"]
                    else:
                        yield _ndjson(event)
            if final is None:
                yield _ndjson({
                    "type": "error",
                    "message": "L'analyse s'est terminée sans résultat. Réessaie.",
                })
                return

            # The request-scoped `db` session is already CLOSED here:
            # FastAPI >= 0.106 runs the teardown of yield-dependencies
            # before the StreamingResponse body is iterated. Persist with a
            # fresh, short-lived session in the threadpool instead.
            payload = await run_in_threadpool(_persist_enrichment, objet_id, final)
            if payload is None:
                yield _ndjson({
                    "type": "error",
                    "message": "Le vin a été supprimé pendant l'analyse.",
                })
                return
            broadcast_sync("objet", "updated", objet_id)
            yield _ndjson({"type": "done", "objet": payload})
        except EnrichmentDisabled as exc:
            yield _ndjson({"type": "error", "message": str(exc), "code": "disabled"})
        except EnrichmentError as exc:
            yield _ndjson({"type": "error", "message": str(exc)})
        except Exception as exc:  # noqa: BLE001 — never close the stream silently
            log.exception("Wine enrichment stream failed for objet %d", objet_id)
            yield _ndjson({
                "type": "error",
                "message": f"Erreur serveur : {type(exc).__name__}: {exc}"[:300],
            })

    return StreamingResponse(
        emit(),
        media_type="application/x-ndjson",
        # Keep reverse proxies (NAS nginx…) from buffering the heartbeats.
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@router.get("/priority", response_model=list[schemas.WinePriorityItem])
def wines_priority(db: Session = Depends(get_db)):
    """Wines we should drink soon, ranked by urgency.

    A wine is flagged when it has at least one bottle left AND either:
      * we're past its keeping_year_max (drink-by passed, top priority);
      * we're past its apogee_year_max (out of the peak window);
      * keeping_year_max is within ~2 years of today (window closing).

    Returns wines flagged as ranked by urgency:
      * past_limit   — drink-by date passed, top priority (red)
      * past_peak    — out of the peak window (orange)
      * near_limit   — keeping_year_max within ~2 years
      * at_peak      — currently inside the optimal window (drink now)

    Wines whose peak is still years away are intentionally NOT returned —
    they are not actionable yet and would clutter the list.

    Wines without enrichment are also not returned — we don't fabricate
    urgency. The client surfaces a hint about enriching them.
    """
    current_year = datetime.utcnow().year
    near_threshold = current_year + 2

    candidates = (
        db.query(models.Objet)
        .join(models.Vin, models.Vin.objet_id == models.Objet.id)
        .options(joinedload(models.Objet.vin), joinedload(models.Objet.emplacement))
        .filter(
            (models.Vin.nombre_bouteilles.is_(None))
            | (models.Vin.nombre_bouteilles > 0)
        )
        .filter(
            or_(
                models.Vin.keeping_year_max.isnot(None),
                models.Vin.apogee_year_max.isnot(None),
                models.Vin.apogee_year_min.isnot(None),
            )
        )
        .all()
    )

    items: list[schemas.WinePriorityItem] = []
    for obj in candidates:
        vin = obj.vin
        apogee_min = vin.apogee_year_min
        apogee_max = vin.apogee_year_max
        keep_max = vin.keeping_year_max

        urgency: str | None = None
        reason: str | None = None
        if keep_max is not None and current_year > keep_max:
            urgency = "past_limit"
            reason = (
                f"À ne plus boire : date limite passée ({keep_max})."
            )
        elif apogee_max is not None and current_year > apogee_max:
            urgency = "past_peak"
            reason = (
                f"Hors fenêtre optimale depuis {apogee_max}, "
                f"à boire avant {keep_max}." if keep_max else
                f"Hors fenêtre optimale depuis {apogee_max}."
            )
        elif keep_max is not None and keep_max <= near_threshold:
            urgency = "near_limit"
            reason = f"Fenêtre se ferme bientôt (avant {keep_max})."
        elif (
            apogee_min is not None
            and apogee_min <= current_year
            and (apogee_max is None or current_year <= apogee_max)
        ):
            urgency = "at_peak"
            reason = (
                f"Dans sa fenêtre d'apogée (jusqu'à {apogee_max})."
                if apogee_max else "Dans sa fenêtre d'apogée."
            )

        if urgency is None:
            continue

        items.append(
            schemas.WinePriorityItem(
                objet_id=obj.id,
                nom=obj.nom,
                appellation=vin.appellation,
                domaine=vin.domaine,
                millesime=vin.millesime,
                type=vin.type,
                nombre_bouteilles=vin.nombre_bouteilles,
                apogee_year_max=apogee_max,
                keeping_year_max=keep_max,
                photo_url=obj.photo_url,
                urgency=urgency,
                reason=reason,
            )
        )

    # Most urgent first: past_limit > past_peak > near_limit > at_peak.
    # Within a tier, prefer the one whose window dies sooner — that's the
    # bottle to open next.
    rank = {"past_limit": 0, "past_peak": 1, "near_limit": 2, "at_peak": 3}
    items.sort(key=lambda x: (rank[x.urgency], x.keeping_year_max or 9999))
    return items


@router.post("/{objet_id}/deboucher", response_model=schemas.ObjetOut)
def open_bottle(objet_id: int, db: Session = Depends(get_db)):
    obj = (
        db.query(models.Objet)
        .options(joinedload(models.Objet.vin), joinedload(models.Objet.emplacement))
        .filter(models.Objet.id == objet_id)
        .first()
    )
    if not obj or not obj.vin:
        raise HTTPException(404, "Vin introuvable")
    current = obj.vin.nombre_bouteilles or 0
    if current <= 0:
        raise HTTPException(400, "Plus aucune bouteille")
    # The wine bottle count is the single source of truth; the generic
    # objet.quantite is intentionally left untouched to avoid double-counting.
    obj.vin.nombre_bouteilles = current - 1
    db.commit()
    db.refresh(obj)
    broadcast_sync("objet", "updated", obj.id)
    return obj
