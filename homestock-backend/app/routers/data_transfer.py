"""Full JSON export / import: GET /export and POST /import.

The export holds everything needed to rebuild the inventory on an empty
install: categories, zones (colour, icon, order), emplacements (photo,
description), objects with every column (expiry date, creation/modification
dates, added-by, quantity, category…) and the full wine record, enrichment
included. Columns are serialised generically from the SQLAlchemy tables, so a
column added later to a model is exported/imported without touching this
file. Embeddings are not exported: they are recomputed after an import.

Photos themselves are files on the ``homestock-photos`` volume and are not in
the JSON (see scripts/backup.sh for a complete backup).

Safety rules for /import:

* without ``?replace=true`` it refuses to run on a database that already
  holds zones or objects;
* with ``?replace=true`` it first writes the current data to
  ``PHOTOS_DIR/_backups/pre-import-<timestamp>.json`` (on the persistent
  photos volume) and aborts if that snapshot cannot be written and re-read;
* the payload is validated before anything is deleted, an empty payload is
  refused, and the whole wipe + re-insert runs in ONE transaction: any error
  rolls everything back.

Backward compatible with exports produced by older versions (no
``categories``, no dates, no wine enrichment, numbers sent as floats by the
Android app's Gson).
"""
import contextlib
import json
import logging
import os
import tempfile
from datetime import datetime, timezone

from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException
from sqlalchemy import Boolean, DateTime, Float, Integer, String, Text
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session, defer

from .. import models
from ..database import PHOTOS_DIR, get_db
from ..init_data import WINE_CATEGORY, seed_categories
from ..services.embedding_backfill import backfill_missing_embeddings

router = APIRouter(tags=["backup"])
log = logging.getLogger("homestock.transfer")

EXPORT_FORMAT_VERSION = 2
# Lives on the homestock-photos named volume (PHOTOS_DIR=/data/photos in
# docker-compose), so it survives container rebuilds. Not reachable through
# GET /photos/{name}, which only serves plain files at the top level.
SNAPSHOT_DIR = os.path.join(PHOTOS_DIR, "_backups")

# Columns never exported / imported. ids are renumbered on import (the
# relations are remapped), vectors are recomputed.
_SKIP_EXPORT = {"nom_embedding"}
_SKIP_IMPORT = {"id", "nom_embedding"}


# --------------------------------------------------------------------------
# Export
# --------------------------------------------------------------------------
def _row_to_dict(row, skip=_SKIP_EXPORT) -> dict:
    out = {}
    for col in row.__table__.columns:
        if col.key in skip:
            continue
        value = getattr(row, col.key)
        if isinstance(value, datetime):
            value = value.isoformat()
        out[col.key] = value
    return out


def build_export(db: Session) -> dict:
    categories = (
        db.query(models.Category).order_by(models.Category.ordre, models.Category.id).all()
    )
    zones = db.query(models.Zone).order_by(models.Zone.id).all()
    emplacements = db.query(models.Emplacement).order_by(models.Emplacement.id).all()
    objets = (
        db.query(models.Objet)
        .options(defer(models.Objet.nom_embedding))
        .order_by(models.Objet.id)
        .all()
    )
    vins = db.query(models.Vin).order_by(models.Vin.id).all()
    return {
        "format_version": EXPORT_FORMAT_VERSION,
        "exported_at": datetime.now(timezone.utc).isoformat(),
        "counts": {
            "categories": len(categories),
            "zones": len(zones),
            "emplacements": len(emplacements),
            "objets": len(objets),
            "vins": len(vins),
        },
        "categories": [_row_to_dict(c) for c in categories],
        "zones": [_row_to_dict(z) for z in zones],
        "emplacements": [_row_to_dict(e) for e in emplacements],
        "objets": [_row_to_dict(o) for o in objets],
        "vins": [_row_to_dict(v) for v in vins],
    }


@router.get("/export")
def export_data(db: Session = Depends(get_db)):
    """Export all data as JSON for backup / migration."""
    return build_export(db)


# --------------------------------------------------------------------------
# Pre-import snapshot
# --------------------------------------------------------------------------
def write_snapshot(db: Session, prefix: str = "pre-import") -> str:
    """Write the current export to SNAPSHOT_DIR atomically and verify it.

    Raises on any failure — callers must abort the destructive operation.
    """
    if not os.path.ismount(PHOTOS_DIR):
        log.warning(
            "%s is not a mount point: the snapshot may not be on a persistent volume",
            PHOTOS_DIR,
        )
    os.makedirs(SNAPSHOT_DIR, exist_ok=True)
    snapshot = build_export(db)
    data = json.dumps(snapshot, ensure_ascii=False, default=str)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    final = os.path.join(SNAPSHOT_DIR, f"{prefix}-{stamp}.json")
    fd, tmp = tempfile.mkstemp(dir=SNAPSHOT_DIR, prefix=f".{prefix}-", suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            fh.write(data)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp, final)
    except BaseException:
        with contextlib.suppress(OSError):
            os.unlink(tmp)
        raise
    # Read it back: a snapshot we cannot parse is no snapshot.
    with open(final, encoding="utf-8") as fh:
        reread = json.load(fh)
    if reread.get("counts") != snapshot["counts"]:
        raise RuntimeError("snapshot verification failed (counts differ)")
    log.info("Pre-import snapshot written: %s (%s)", final, snapshot["counts"])
    return final


# --------------------------------------------------------------------------
# Import
# --------------------------------------------------------------------------
_REQUIRED = {
    "zones": ("id", "nom"),
    "emplacements": ("id", "zone_id", "nom_emplacement"),
    "objets": ("id", "nom", "emplacement_id"),
    "vins": ("objet_id",),
}


def _validate(payload) -> None:
    if not isinstance(payload, dict):
        raise HTTPException(422, "Format d'export invalide (objet JSON attendu)")
    for key in ("categories", "zones", "emplacements", "objets", "vins"):
        items = payload.get(key)
        if items is None:
            continue
        if not isinstance(items, list) or any(not isinstance(i, dict) for i in items):
            raise HTTPException(422, f"Format d'export invalide : « {key} » doit être une liste")
    for key, fields in _REQUIRED.items():
        for index, item in enumerate(payload.get(key) or []):
            missing = [f for f in fields if item.get(f) in (None, "")]
            if missing:
                raise HTTPException(
                    422,
                    f"Export invalide : {key}[{index}] sans {', '.join(missing)}. "
                    "Rien n'a été modifié.",
                )


def _parse_dt(value) -> datetime | None:
    if value is None or isinstance(value, datetime):
        return value
    s = str(value).strip()
    if not s:
        return None
    if s.endswith("Z"):
        s = s[:-1] + "+00:00"
    dt = datetime.fromisoformat(s)
    if dt.tzinfo is not None:
        # Columns are "timestamp without time zone", stored as UTC.
        dt = dt.astimezone(timezone.utc).replace(tzinfo=None)
    return dt


def _coerce(col, value):
    if value is None:
        return None
    t = col.type
    if isinstance(t, DateTime):
        return _parse_dt(value)
    if isinstance(t, Boolean):
        if isinstance(value, str):
            return value.strip().lower() in ("1", "true", "yes", "oui")
        return bool(value)
    if isinstance(t, Integer):
        return int(value)  # Gson sends 3.0 for 3
    if isinstance(t, Float):
        return float(value)
    if isinstance(t, (String, Text)):
        return str(value)
    return value


def _columns_from(model, data: dict, skip: set) -> dict:
    """Map an export dict onto the model's columns, coercing types.

    Unknown keys are ignored; missing keys and NULLs on NOT NULL columns fall
    back to the model default.
    """
    out = {}
    for col in model.__table__.columns:
        if col.key in skip or col.key not in data:
            continue
        value = _coerce(col, data[col.key])
        if value is None and not col.nullable:
            continue
        out[col.key] = value
    return out


def _key(value) -> int:
    return int(value)


def _import_categories(db: Session, items: list, replace: bool) -> None:
    existing = {c.nom: c for c in db.query(models.Category).all()}
    for c in items:
        nom = str(c.get("nom") or "").strip()
        if not nom:
            continue
        ordre = c.get("ordre")
        cat = existing.get(nom)
        if cat is None:
            cat = models.Category(
                nom=nom,
                ordre=int(ordre) if ordre is not None else 0,
                protegee=bool(c.get("protegee")) or nom == WINE_CATEGORY,
            )
            db.add(cat)
            existing[nom] = cat
        elif replace and ordre is not None:
            cat.ordre = int(ordre)
    db.flush()


@router.post("/import")
def import_data(
    payload: dict,
    background_tasks: BackgroundTasks,
    replace: bool = False,
    db: Session = Depends(get_db),
):
    """Import a previously exported JSON dump.

    By default the import is rejected if the database already contains data,
    to avoid creating silent duplicates on repeated imports. Pass
    ``?replace=true`` to replace zones / emplacements / objets / vins; the
    current content is snapshotted to the photos volume first (import aborted
    if that fails). Categories are merged, never deleted.
    """
    _validate(payload)
    zones_in = payload.get("zones") or []
    emps_in = payload.get("emplacements") or []
    objets_in = payload.get("objets") or []
    vins_in = payload.get("vins") or []

    snapshot_path = None
    if replace:
        if not zones_in and not objets_in:
            raise HTTPException(
                400,
                "Fichier d'export vide : aucune zone ni objet. "
                "Import annulé, la base n'a pas été modifiée.",
            )
        try:
            snapshot_path = write_snapshot(db)
        except Exception as exc:  # noqa: BLE001
            log.exception("Pre-import snapshot failed")
            raise HTTPException(
                500,
                f"Impossible d'écrire la sauvegarde avant import ({exc}). "
                "Import annulé, la base n'a pas été modifiée.",
            )
    else:
        existing = db.query(models.Zone).count() + db.query(models.Objet).count()
        if existing:
            raise HTTPException(
                409,
                "La base contient déjà des données. "
                "Utilisez ?replace=true pour écraser.",
            )

    try:
        if replace:
            # Children first: the FKs are ON DELETE RESTRICT. Everything below
            # happens in the same transaction, committed only at the very end.
            db.query(models.Vin).delete(synchronize_session=False)
            db.query(models.Objet).delete(synchronize_session=False)
            db.query(models.Emplacement).delete(synchronize_session=False)
            db.query(models.Zone).delete(synchronize_session=False)
            db.flush()

        _import_categories(db, payload.get("categories") or [], replace)

        id_map_zone: dict[int, int] = {}
        id_map_emp: dict[int, int] = {}

        for z in zones_in:
            zone = models.Zone(**_columns_from(models.Zone, z, _SKIP_IMPORT))
            db.add(zone)
            db.flush()
            id_map_zone[_key(z["id"])] = zone.id

        for e in emps_in:
            cols = _columns_from(models.Emplacement, e, _SKIP_IMPORT | {"zone_id"})
            zone_id = _key(e["zone_id"])
            emp = models.Emplacement(zone_id=id_map_zone.get(zone_id, zone_id), **cols)
            db.add(emp)
            db.flush()
            id_map_emp[_key(e["id"])] = emp.id

        vins_by_objet = {_key(v["objet_id"]): v for v in vins_in}
        nb_vins = 0
        for o in objets_in:
            cols = _columns_from(models.Objet, o, _SKIP_IMPORT | {"emplacement_id"})
            emp_id = _key(o["emplacement_id"])
            obj = models.Objet(emplacement_id=id_map_emp.get(emp_id, emp_id), **cols)
            db.add(obj)
            db.flush()
            v = vins_by_objet.get(_key(o["id"]))
            if v is not None:
                vcols = _columns_from(models.Vin, v, _SKIP_IMPORT | {"objet_id"})
                db.add(models.Vin(objet_id=obj.id, **vcols))
                nb_vins += 1
        db.commit()
    except (ValueError, TypeError, IntegrityError) as exc:
        db.rollback()
        detail = getattr(exc, "orig", exc)
        raise HTTPException(
            422, f"Valeur invalide dans l'export ({detail}). Rien n'a été modifié."
        )

    # Register any category label used by the imported objects.
    seed_categories(db)
    # Vectors are computed after the response, in batches, NULL rows only.
    background_tasks.add_task(backfill_missing_embeddings)

    # The Android client parses this as Map<String, String>: flat strings only.
    result = {
        "status": "ok",
        "message": (
            f"{len(zones_in)} zone(s), {len(emps_in)} emplacement(s), "
            f"{len(objets_in)} objet(s), {nb_vins} vin(s) importé(s)"
        ),
    }
    if snapshot_path:
        result["snapshot"] = os.path.basename(snapshot_path)
    return result
