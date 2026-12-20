"""Idempotent, data-preserving schema migrations run at API startup.

Rules for anything added here (the database holds the household's only copy
of its inventory):

* additive or constraint/index-only changes — never DROP TABLE, TRUNCATE or
  DELETE rows;
* safe to run on every boot: each step checks the current state first and is
  a no-op once applied;
* each step runs in its own transaction so a failure rolls back cleanly and
  leaves the previous schema intact.
"""
import logging

from sqlalchemy import text
from sqlalchemy.engine import Engine

log = logging.getLogger("homestock.migrations")

# (table, column, referenced table) of the foreign keys that used to be
# ON DELETE CASCADE and must now be ON DELETE RESTRICT. vins.objet_id stays
# CASCADE on purpose: a wine row is part of its object and has no meaning
# on its own.
_RESTRICT_FKS = (
    ("emplacements", "zone_id", "zones"),
    ("objets", "emplacement_id", "emplacements"),
)

# The IVFFlat index created by earlier versions. It was built while the table
# was empty, so its 100 lists were trained on nothing; with the default
# ivfflat.probes = 1 it silently missed most rows. An exact scan over a
# household inventory (a few thousand rows at most) is fast and correct.
_OBSOLETE_INDEXES = ("objets_embedding_idx",)


def _quote_ident(name: str) -> str:
    return '"' + name.replace('"', '""') + '"'


def _fk_constraints(conn, table: str, column: str, ref_table: str):
    """Return [(conname, confdeltype)] for single-column FKs table.column -> ref_table."""
    rows = conn.execute(
        text(
            """
            SELECT c.conname, c.confdeltype
              FROM pg_constraint c
              JOIN pg_class t      ON t.oid = c.conrelid
              JOIN pg_namespace n  ON n.oid = t.relnamespace
              JOIN pg_class r      ON r.oid = c.confrelid
              JOIN pg_attribute a  ON a.attrelid = c.conrelid
                                  AND a.attnum = c.conkey[1]
             WHERE c.contype = 'f'
               AND array_length(c.conkey, 1) = 1
               AND n.nspname = current_schema()
               AND t.relname = :table
               AND r.relname = :ref
               AND a.attname = :col
            """
        ),
        {"table": table, "ref": ref_table, "col": column},
    ).all()
    return [(row[0], row[1]) for row in rows]


def cascade_fks_to_restrict(engine: Engine) -> None:
    """Turn the zone/emplacement/objet FKs from CASCADE into RESTRICT.

    Only touches a constraint whose ``confdeltype`` is ``'c'`` (CASCADE); the
    DROP + ADD pair runs inside one transaction, so if re-creating it fails
    the original constraint is restored by the rollback. Existing rows already
    satisfy the FK (it was enforced before), so validation cannot fail on
    consistent data.
    """
    for table, column, ref_table in _RESTRICT_FKS:
        with engine.begin() as conn:
            # Don't wait forever behind a long-running query at boot.
            conn.execute(text("SET LOCAL lock_timeout = '15s'"))
            for conname, deltype in _fk_constraints(conn, table, column, ref_table):
                if deltype != "c":
                    continue
                log.warning(
                    "Migrating FK %s (%s.%s -> %s) from ON DELETE CASCADE to RESTRICT",
                    conname, table, column, ref_table,
                )
                q_con = _quote_ident(conname)
                conn.execute(text(f"ALTER TABLE {table} DROP CONSTRAINT {q_con}"))
                conn.execute(
                    text(
                        f"ALTER TABLE {table} ADD CONSTRAINT {q_con} "
                        f"FOREIGN KEY ({column}) REFERENCES {ref_table}(id) "
                        "ON DELETE RESTRICT"
                    )
                )


def drop_obsolete_indexes(engine: Engine) -> None:
    """Drop indexes that are known to be harmful. Index-only, no data touched."""
    with engine.begin() as conn:
        for name in _OBSOLETE_INDEXES:
            conn.execute(text(f"DROP INDEX IF EXISTS {_quote_ident(name)}"))


def run_startup_migrations(engine: Engine) -> None:
    """Entry point called from app.main on startup, after create_all()."""
    drop_obsolete_indexes(engine)
    cascade_fks_to_restrict(engine)
