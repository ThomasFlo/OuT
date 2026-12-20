"""Database engine, session factory and shared settings."""
import os

from sqlalchemy import create_engine
from sqlalchemy.orm import DeclarativeBase, sessionmaker

DATABASE_URL = os.environ.get(
    "DATABASE_URL",
    "postgresql+psycopg2://homestock:homestock@localhost:5432/homestock",
)
EMBEDDING_SERVICE_URL = os.environ.get(
    "EMBEDDING_SERVICE_URL", "http://localhost:9000"
)
PHOTOS_DIR = os.environ.get("PHOTOS_DIR", "./photos")
EMBEDDING_DIM = int(os.environ.get("EMBEDDING_DIM", "384"))
# Minimum cosine similarity for a semantic match (multilingual MiniLM,
# normalized embeddings). 0.4 everywhere (here, docker-compose.yml,
# .env.example): it is the value production has always effectively run with,
# because docker-compose injected 0.4 and overrode the old 0.25 code default.
# Lower values let unrelated objects through, and since results are fused by
# rank (RRF) — not by score — every semantic hit above the threshold shows up
# in the results, so a loose threshold directly means noisier answers.
SEMANTIC_THRESHOLD = float(os.environ.get("SEMANTIC_THRESHOLD", "0.4"))

engine = create_engine(DATABASE_URL, pool_pre_ping=True, future=True)
SessionLocal = sessionmaker(bind=engine, autoflush=False, autocommit=False, future=True)


class Base(DeclarativeBase):
    pass


def get_db():
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()
