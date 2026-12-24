"""HomeStock FastAPI application: REST API, WebSocket sync, startup seeding."""
import logging

from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from sqlalchemy import text

from . import models  # noqa: F401 - registers the tables for create_all()
from .database import Base, engine
from .init_data import seed_categories, seed_zones
from .migrations import run_startup_migrations
from .routers import (
    app_update,
    categories,
    data_transfer,
    locations,
    objects,
    photos,
    search,
    wine,
    zones,
)
from .services.websocket import manager, set_event_loop

logging.basicConfig(level=logging.INFO)
log = logging.getLogger("homestock")

app = FastAPI(title="HomeStock API", version="1.0.0")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

app.include_router(zones.router)
app.include_router(categories.router)
app.include_router(locations.router)
app.include_router(objects.router)
app.include_router(search.router)
app.include_router(wine.router)
app.include_router(photos.router)
app.include_router(app_update.router)
# GET /export and POST /import (full JSON backup / restore).
app.include_router(data_transfer.router)

# Strong references to fire-and-forget startup tasks (asyncio only keeps weak
# ones, so an unreferenced task can be garbage-collected mid-flight).
_background_tasks: set = set()


@app.on_event("startup")
async def on_startup() -> None:
    import asyncio

    set_event_loop(asyncio.get_running_loop())
    # Ensure pgvector extension exists, then create tables and indexes.
    with engine.begin() as conn:
        conn.execute(text("CREATE EXTENSION IF NOT EXISTS vector"))
        conn.execute(text("CREATE EXTENSION IF NOT EXISTS pg_trgm"))
    Base.metadata.create_all(bind=engine)
    with engine.begin() as conn:
        # Idempotent migrations for the columns added after the initial
        # schema (wine enrichment, zone site). Postgres' "ADD COLUMN IF NOT
        # EXISTS" makes re-running on a fresh table a no-op. Additive only:
        # nullable, no default, existing rows untouched.
        for ddl in (
            "ALTER TABLE zones ADD COLUMN IF NOT EXISTS site VARCHAR(80)",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS enrichment_summary TEXT",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS apogee_year_min INTEGER",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS apogee_year_max INTEGER",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS keeping_year_max INTEGER",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS pairings_ideal TEXT",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS pairings_possible TEXT",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS enriched_at TIMESTAMP",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS enrichment_source VARCHAR(64)",
            "ALTER TABLE vins ADD COLUMN IF NOT EXISTS enrichment_credits INTEGER",
        ):
            conn.execute(text(ddl))
    # Data-preserving schema fixes (see app/migrations.py): drops the old
    # IVFFlat index — built on an empty table it made semantic search miss
    # rows; an exact scan is fast at household scale — and turns the
    # zone -> emplacement -> objet FKs from ON DELETE CASCADE into RESTRICT.
    run_startup_migrations(engine)
    with engine.begin() as conn:
        # GIN trigram index to accelerate full-text / fuzzy matching.
        conn.execute(
            text(
                "CREATE INDEX IF NOT EXISTS objets_nom_trgm_idx "
                "ON objets USING gin (nom gin_trgm_ops)"
            )
        )
    from .database import SessionLocal

    db = SessionLocal()
    try:
        seed_zones(db)
        seed_categories(db)
    finally:
        db.close()
    # Refresh planner statistics (cheap at this size).
    with engine.begin() as conn:
        conn.execute(text("ANALYZE objets"))

    # Compute vectors for objects saved while the embeddings service was
    # down. Non-blocking, retries until the service answers, only ever
    # writes rows whose nom_embedding IS NULL.
    from .services.embedding_backfill import backfill_forever

    task = asyncio.create_task(backfill_forever())
    _background_tasks.add(task)
    task.add_done_callback(_background_tasks.discard)

    # Pre-warm the optional local LLM (tier "local") so its first analysis
    # doesn't pay the cold start, but only when the Ollama container is
    # actually running (compose profile "local-llm", off by default). Runs
    # in the background, never blocks or fails startup; the reference is
    # kept so the task isn't garbage-collected mid-flight.
    prewarm = asyncio.create_task(_prewarm_ollama())
    _background_tasks.add(prewarm)
    prewarm.add_done_callback(_background_tasks.discard)

    log.info("HomeStock API ready.")


async def _prewarm_ollama() -> None:
    """Load the local wine-enrichment model into Ollama's RAM at startup.

    Skipped unless the optional Ollama container answers: it is probed
    (GET /api/tags, 1.5 s) a few times during the first ~minute, since it
    may boot together with the API; if it never answers, nothing happens.

    Sends a 1-token /api/chat request with exactly the model, OPTIONS
    (num_ctx, num_thread) and keep_alive of a real analysis, plus its system
    prompt: any num_ctx difference makes Ollama reload the model on the
    first analysis (the old 512-vs-2048 pre-warm was wasted), and the shared
    prompt prefix lands in Ollama's cache. Ollama may still be pulling the
    model, so retry with backoff (5 s → 60 s) for ~10 min. Never raises.
    """
    import asyncio
    import time

    import httpx as _httpx

    from .services.wine_enrichment import (
        MODEL,
        ollama_available,
        ollama_base_url,
        prewarm_payload,
    )

    base = ollama_base_url()
    if not base:
        return
    try:
        for wait in (0.0, 5.0, 10.0, 20.0, 30.0):
            if wait:
                await asyncio.sleep(wait)
            if await ollama_available(use_cache=False):
                break
        else:
            log.info("Ollama not running (optional, compose profile local-llm): no pre-warm")
            return
    except asyncio.CancelledError:
        raise
    except Exception as exc:  # noqa: BLE001 — must never crash startup
        log.warning("Ollama probe failed: %s: %s", type(exc).__name__, exc)
        return
    payload = prewarm_payload()
    give_up_at = time.monotonic() + 600.0
    delay = 5.0
    attempt = 0
    while True:
        attempt += 1
        try:
            # Generous read timeout: paging ~2 GB on a swapping NAS is slow.
            timeout = _httpx.Timeout(300.0, connect=10.0)
            async with _httpx.AsyncClient(timeout=timeout) as client:
                r = await client.post(f"{base}/api/chat", json=payload)
            if r.status_code == 200:
                log.info("Ollama pre-warmed (model %s, attempt %d)", MODEL, attempt)
                return
            log.warning("Ollama pre-warm attempt %d: HTTP %d %s",
                        attempt, r.status_code, r.text[:120])
        except asyncio.CancelledError:
            raise
        except Exception as exc:  # noqa: BLE001 — must never crash startup
            log.warning("Ollama pre-warm attempt %d failed: %s: %s",
                        attempt, type(exc).__name__, exc)
        if time.monotonic() + delay > give_up_at:
            log.warning("Ollama pre-warm abandoned after %d attempts", attempt)
            return
        await asyncio.sleep(delay)
        delay = min(delay * 2, 60.0)


@app.get("/health")
def health():
    return {"status": "ok"}


@app.websocket("/ws")
async def websocket_endpoint(websocket: WebSocket):
    await manager.connect(websocket)
    try:
        while True:
            # Keep the connection alive; clients may send pings.
            await websocket.receive_text()
    except WebSocketDisconnect:
        await manager.disconnect(websocket)


# GET /export and POST /import live in app/routers/data_transfer.py.
