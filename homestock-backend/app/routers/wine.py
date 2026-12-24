"""Cave à vins endpoints: listing, stats, enrichment (single and batch),
photo scan of a shelf and 'open a bottle'."""
import asyncio
import json
import logging
from contextlib import aclosing
from datetime import datetime

from fastapi import APIRouter, Depends, File, HTTPException, UploadFile
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import StreamingResponse
from sqlalchemy import func, or_
from sqlalchemy.orm import Session, joinedload

from .. import models, schemas
from ..database import SessionLocal, get_db
from ..services import onemin, wine_scan
from ..services.websocket import broadcast_sync
from ..services.wine_enrichment import (
    DEFAULT_TIER,
    LOCAL_TIER_LABEL,
    LOCAL_TIER_NOTE,
    ONEMIN_TIERS,
    EnrichmentDisabled,
    EnrichmentError,
    WineEnrichment,
    enrich_wine,
    enrich_wine_stream,
    normalize_tier,
    ollama_available,
    ollama_base_url,
    MODEL as ENRICHMENT_MODEL,
)
from .photos import UNSUPPORTED_MESSAGE, photo_extension, save_photo_bytes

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


@router.get("/enrich/info")
async def wine_enrich_info():
    """Analysis tiers offered to the phone, with an estimate of the 1min.ai
    credits one analysis costs (average of the last 10 real runs of that
    model, else the benchmark table) and whether each tier is usable now.

    Declared before the /{objet_id}/... routes on purpose.
    """
    tiers_models = {tier: onemin.tier_model(tier) for tier in ONEMIN_TIERS}
    averages = await run_in_threadpool(_recent_credit_averages, set(tiers_models.values()))
    key_ok = onemin.is_configured()
    tiers: list[dict] = []
    for tier, model in tiers_models.items():
        web = onemin.web_search_enabled(model)
        avg = averages.get(model)
        estimate = avg if avg is not None else onemin.static_estimate(model, web)
        entry = {
            "tier": tier,
            "model": model,
            "label": onemin.tier_label(tier, model, web),
            "estimated_credits": onemin.round_credits(estimate),
            "web_search": web,
            "available": key_ok,
        }
        if not key_ok:
            entry["note"] = onemin.MISSING_KEY_MESSAGE
        tiers.append(entry)
    tiers.append({
        "tier": "local",
        "model": ENRICHMENT_MODEL,
        "label": LOCAL_TIER_LABEL,
        "estimated_credits": 0,
        "web_search": False,
        "available": await ollama_available(),
        "note": LOCAL_TIER_NOTE,
    })
    return {"provider": "1min.ai", "default_tier": DEFAULT_TIER, "tiers": tiers}


def _recent_credit_averages(model_names: set[str]) -> dict[str, float]:
    """Average credits of the last 10 wines analysed with each 1min.ai model
    (runs in the threadpool, own short-lived session). Never raises."""
    out: dict[str, float] = {}
    try:
        with SessionLocal() as s:
            for model in model_names:
                source = f"1min.ai/{model}"
                rows = (
                    s.query(models.Vin.enrichment_credits)
                    .filter(models.Vin.enrichment_source.in_([source, f"{source} (partiel)"]))
                    .filter(models.Vin.enrichment_credits.isnot(None))
                    .filter(models.Vin.enrichment_credits > 0)
                    .order_by(models.Vin.enriched_at.desc().nullslast(), models.Vin.id.desc())
                    .limit(10)
                    .all()
                )
                credits = [r[0] for r in rows]
                if credits:
                    out[model] = sum(credits) / len(credits)
    except Exception:  # noqa: BLE001 — the info endpoint must always answer
        log.exception("Could not average the recent enrichment credits")
    return out


def _parse_tier(tier: str | None) -> str:
    try:
        return normalize_tier(tier)
    except ValueError:
        raise HTTPException(
            400, f"Niveau d'analyse inconnu « {tier} » : standard, pro, extra ou local."
        ) from None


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
        nom=obj.nom,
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
    are touched. The years come from the 1min.ai answer when coherent, else
    from compute_window() (always for the local tier); the LLM texts only
    overwrite existing ones when the answer is complete.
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
        base = final.source or ENRICHMENT_MODEL
        if authoritative:
            source = base
        elif final.llm_status == "partial":
            source = f"{base} (partiel)"
        else:
            source = "dates seules"
        v.enrichment_source = source[:64]
        # 1min.ai credits spent by this analysis (None for the local tier).
        v.enrichment_credits = final.credits
        s.commit()
        s.refresh(obj)
        return schemas.ObjetOut.model_validate(obj).model_dump(mode="json")


@router.post("/{objet_id}/enrich", response_model=schemas.ObjetOut)
async def enrich_vin(objet_id: int, tier: str | None = None, db: Session = Depends(get_db)):
    """Fill in the drinking window and the sommelier note.

    ``?tier=standard|pro|extra`` (1min.ai, default standard) or ``local``.
    Same pipeline as /enrich/stream, without progress events. Idempotent.
    400 for an unknown tier, 503 when the tier is not configured, 502 when
    the analysis failed (1min.ai: nothing is saved). With the local tier, the
    computed window is still saved if the LLM fails (200).
    """
    tier = _parse_tier(tier)
    wine_args = _load_wine_args(db, objet_id)
    # Don't pin a pooled DB connection for the whole LLM call.
    db.close()
    try:
        result = await enrich_wine(**wine_args, tier=tier)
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
async def enrich_vin_stream(objet_id: int, tier: str | None = None,
                            db: Session = Depends(get_db)):
    """Streaming variant of /enrich (application/x-ndjson, one event per line),
    same ``?tier=`` parameter (400 for an unknown tier, before streaming):

      {"type":"started"}
      {"type":"window","apogee_year_min":2028,"apogee_year_max":2033,
       "keeping_year_max":2038}                      ← estimate, instantly
                                                       (years may be null);
                                                       re-sent if the final
                                                       years differ
      {"type":"queued","position":1}                 ← other analyses run;
                                                       re-sent when it changes
      {"type":"ping"}                                ← heartbeat after ~15 s
                                                       without other events
      {"type":"summary","text":"Le Moulin-à-Vent…"}  ← summary (cumulative
                                                       for local, once and
                                                       complete for 1min.ai)
      {"type":"done","objet":{...ObjetOut...},       ← terminal, after persist
       "credits":1728,"model":"sonar",
       "model_label":"Perplexity Sonar","tier":"standard",
       "tier_label":"Standard · Perplexity Sonar","confidence":"haute"}
      {"type":"error","message":"…","code"?:"…"}     ← terminal on failure

    A 1min.ai failure sends `error` and saves nothing. With the local tier,
    if the LLM fails or times out the computed window is still persisted and
    `done` is sent (the summary may be missing or partial).
    """
    tier = _parse_tier(tier)
    wine_args = _load_wine_args(db, objet_id)

    async def emit():
        try:
            final = None
            done_extra: dict = {}
            async with aclosing(enrich_wine_stream(**wine_args, tier=tier)) as events:
                async for event in events:
                    if event.get("type") == "done":
                        final = event["enrichment"]
                        done_extra = {k: v for k, v in event.items()
                                      if k not in ("type", "enrichment")}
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
            yield _ndjson({"type": "done", "objet": payload, **done_extra})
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


# ---------------------------------------------------------------------------
# Batch enrichment: POST /vins/enrich-batch
# ---------------------------------------------------------------------------

MAX_BATCH = 50
# Strong references to the running batches (asyncio keeps only weak ones) and
# the wines queued or being analysed by one, so a second batch skips them.
_batch_tasks: set[asyncio.Task] = set()
_batch_pending: set[int] = set()


async def _estimate_per_wine(tier: str) -> int:
    """Estimated 1min.ai credits of one analysis with ``tier`` (0 for local):
    average of the last real runs of that model, else the benchmark."""
    if tier not in ONEMIN_TIERS:
        return 0
    model = onemin.tier_model(tier)
    averages = await run_in_threadpool(_recent_credit_averages, {model})
    avg = averages.get(model)
    estimate = avg if avg is not None else onemin.static_estimate(
        model, onemin.web_search_enabled(model))
    return onemin.round_credits(estimate)


def _existing_wine_ids(ids: list[int]) -> set[int]:
    with SessionLocal() as s:
        rows = s.query(models.Vin.objet_id).filter(models.Vin.objet_id.in_(ids)).all()
    return {r[0] for r in rows}


def _wine_args_or_none(objet_id: int) -> dict | None:
    with SessionLocal() as s:
        try:
            return _load_wine_args(s, objet_id)
        except HTTPException:
            return None


async def _run_enrich_batch(ids: list[int], tier: str) -> None:
    """Analyse the wines one after the other with the regular pipeline,
    persisting and broadcasting each result as soon as it is known. A
    failure on one wine is logged and the batch goes on; a missing key /
    disabled tier stops it."""
    done = failed = spent = 0
    try:
        for objet_id in ids:
            try:
                args = await run_in_threadpool(_wine_args_or_none, objet_id)
                if args is None:
                    continue  # deleted meanwhile
                result = await enrich_wine(**args, tier=tier)
                payload = await run_in_threadpool(_persist_enrichment, objet_id, result)
                if payload is not None:
                    broadcast_sync("objet", "updated", objet_id)
                    done += 1
                    spent += result.credits or 0
            except EnrichmentDisabled as exc:
                log.warning("Batch enrichment stopped: %s", exc)
                break
            except EnrichmentError as exc:
                failed += 1
                log.warning("Batch enrichment of objet %d failed: %s", objet_id, exc)
            except asyncio.CancelledError:
                raise
            except Exception:  # noqa: BLE001 — one bad wine must not stop the batch
                failed += 1
                log.exception("Batch enrichment of objet %d crashed", objet_id)
            finally:
                _batch_pending.discard(objet_id)
    finally:
        _batch_pending.difference_update(ids)
        log.info("Batch enrichment (%s): %d done, %d failed, %d credits",
                 tier, done, failed, spent)


@router.post("/enrich-batch", status_code=202)
async def enrich_batch(payload: schemas.EnrichBatchRequest):
    """Analyse several wines in the background (e.g. right after a photo
    import). Body ``{"ids": [objet ids], "tier": "standard"}`` (tier
    optional, same values as /{id}/enrich). Answers 202 at once:

      {"status": "accepted", "tier": "standard", "queued": 4,
       "ids": [12, 13, 14, 15], "skipped": [99],
       "estimated_credits_per_wine": 1800, "estimated_credits": 7200}

    ``skipped``: unknown / non-wine ids and wines already queued by another
    batch. The wines are analysed sequentially (the 1min.ai gate keeps a slot
    free for interactive analyses); each result is saved like /{id}/enrich
    and announced with a sync event (entity "objet", action "updated").
    400 for an unknown tier or an empty list, 503 when the tier is not
    configured (missing 1min.ai key, local tier disabled).
    """
    tier = _parse_tier(payload.tier)
    if tier in ONEMIN_TIERS and not onemin.is_configured():
        raise HTTPException(503, onemin.MISSING_KEY_MESSAGE)
    if tier not in ONEMIN_TIERS and not ollama_base_url():
        raise HTTPException(
            503, "Analyse locale désactivée : OLLAMA_BASE_URL n'est pas configuré sur le serveur.")
    ids = list(dict.fromkeys(i for i in payload.ids if isinstance(i, int) and i > 0))
    if not ids:
        raise HTTPException(400, "Aucun vin à analyser.")
    if len(ids) > MAX_BATCH:
        raise HTTPException(400, f"Trop de vins d'un coup ({len(ids)}) : {MAX_BATCH} au maximum.")
    found = await run_in_threadpool(_existing_wine_ids, ids)
    queued = [i for i in ids if i in found and i not in _batch_pending]
    skipped = [i for i in ids if i not in queued]
    per_wine = await _estimate_per_wine(tier)
    if queued:
        _batch_pending.update(queued)
        task = asyncio.create_task(_run_enrich_batch(queued, tier))
        _batch_tasks.add(task)
        task.add_done_callback(_batch_tasks.discard)
    return {
        "status": "accepted",
        "tier": tier,
        "queued": len(queued),
        "ids": queued,
        "skipped": skipped,
        "estimated_credits_per_wine": per_wine,
        "estimated_credits": per_wine * len(queued),
    }


# ---------------------------------------------------------------------------
# Photo scan: POST /vins/scan
# ---------------------------------------------------------------------------

async def _read_limited(file: UploadFile, limit: int) -> bytes:
    chunks: list[bytes] = []
    size = 0
    while True:
        chunk = await file.read(1024 * 1024)
        if not chunk:
            break
        size += len(chunk)
        if size > limit:
            raise HTTPException(
                413, f"Photo trop lourde ({limit // (1024 * 1024)} Mo maximum). "
                     "Reprends-la ou choisis une image plus légère.")
        chunks.append(chunk)
    return b"".join(chunks)


def _cellar_wines() -> list[wine_scan.CellarWine]:
    """Every wine of the cellar (plain values), for the duplicate match."""
    with SessionLocal() as s:
        rows = (
            s.query(models.Objet.id, models.Objet.nom, models.Vin.domaine,
                    models.Vin.appellation, models.Vin.millesime)
            .join(models.Vin, models.Vin.objet_id == models.Objet.id)
            .order_by(models.Objet.id)
            .all()
        )
    return [wine_scan.CellarWine(*row) for row in rows]


@router.post("/scan", response_model=schemas.WineScanOut)
async def scan_wines(file: UploadFile = File(...)):
    """Read every bottle on a photo of a shelf (multipart field ``file``,
    JPEG/PNG/WebP, 15 MB max — the app sends a ~2048 px JPEG).

    The vision model (ONEMIN_MODEL_VISION, default gemini-3-flash-preview)
    reads the labels and the price stickers; handwritten notes are ignored.
    The photo is then kept in PHOTOS_DIR (like POST /photos) so the app can
    use it as the new bottles' photo. Nothing is created: the app shows the
    bottles for review and saves them itself.

      {"photo_url": "/photos/<hex>.jpg", "credits": 7031,
       "model": "gemini-3-flash-preview", "model_label": "Gemini 3 Flash",
       "bouteilles": [{"nom", "domaine", "appellation", "classement",
                       "millesime", "type" (Rouge|Blanc|Rosé|Champagne|Autre),
                       "prix_etiquette" ("21,90 €"), "prix_achat" (21.9),
                       "confiance" (haute|moyenne|faible), "quantite",
                       "existing_objet_id" (wine already in the cellar or null)}]}

    400 bad format, 413 too large, 503 missing 1min.ai key, 502 1min.ai
    error, 422 no bottle recognised (French ``detail`` each time).
    """
    content_type = (file.content_type or "").split(";")[0].strip().lower()
    ext = photo_extension(content_type)
    if ext is None:
        raise HTTPException(400, UNSUPPORTED_MESSAGE)
    content = await _read_limited(file, wine_scan.MAX_IMAGE_BYTES)
    if not content:
        raise HTTPException(400, "Photo vide : reprends-la.")
    try:
        result = await wine_scan.scan_image(content, content_type, filename=f"cave{ext}")
    except EnrichmentDisabled as exc:
        raise HTTPException(503, str(exc))
    except wine_scan.ScanError as exc:
        raise HTTPException(422, str(exc))
    except EnrichmentError as exc:
        raise HTTPException(502, str(exc))

    # Kept only once something was recognised (no orphan files on failures).
    photo_url = await run_in_threadpool(save_photo_bytes, content, content_type)
    try:
        cellar = await run_in_threadpool(_cellar_wines)
        wine_scan.attach_matches(result.bottles, cellar)
    except Exception:  # noqa: BLE001 — the match is a convenience only
        log.exception("Could not match the scanned bottles with the cellar")
    return {
        "photo_url": photo_url,
        "credits": result.credits,
        "model": result.model,
        "model_label": result.model_label,
        "bouteilles": result.bottles,
    }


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
        .options(
            joinedload(models.Objet.vin),
            joinedload(models.Objet.emplacement).joinedload(models.Emplacement.zone),
        )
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
                zone_site=(obj.emplacement.zone.site
                           if obj.emplacement and obj.emplacement.zone else None),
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
