"""Client for the standalone embedding microservice.

Network failures are swallowed so that the API keeps working (objects are
simply stored without a vector and fall back to full-text search; the
background backfill in ``embedding_backfill`` fills them in later).
"""
import json
import logging
import os
import urllib.error
import urllib.request
from typing import List

from ..database import EMBEDDING_SERVICE_URL

log = logging.getLogger("homestock.embedding")

# Indexing (create/update/backfill) can afford to wait for a cold model on a
# weak NAS CPU. An interactive search cannot: past a few seconds we'd rather
# answer with full-text + fuzzy results only.
INDEX_TIMEOUT_S = float(os.environ.get("EMBEDDING_TIMEOUT_S", "30"))
SEARCH_TIMEOUT_S = float(os.environ.get("SEARCH_EMBEDDING_TIMEOUT_S", "3"))


def _post(path: str, payload: dict, timeout: float = INDEX_TIMEOUT_S) -> dict | None:
    url = f"{EMBEDDING_SERVICE_URL}{path}"
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except (urllib.error.URLError, TimeoutError, OSError, ValueError) as exc:
        # ValueError covers a garbled JSON body (json.JSONDecodeError).
        log.warning("Embedding service unavailable: %s", exc)
        return None


def embed_texts(
    texts: List[str], timeout: float = INDEX_TIMEOUT_S
) -> List[List[float]] | None:
    if not texts:
        return []
    result = _post("/embed", {"texts": texts}, timeout=timeout)
    if result is None:
        return None
    return result.get("embeddings")


def embed_one(text: str, timeout: float = INDEX_TIMEOUT_S) -> List[float] | None:
    vectors = embed_texts([text], timeout=timeout)
    if not vectors:
        return None
    return vectors[0]


def build_embedding_text(nom: str, description: str | None, categorie: str | None) -> str:
    """Concatenate the fields used to build an object's semantic vector."""
    parts = [nom]
    if categorie:
        parts.append(categorie)
    if description:
        parts.append(description)
    return " — ".join(p for p in parts if p)


def objet_embedding_text(
    nom: str, sous_categorie: str | None, notes: str | None, categorie: str | None
) -> str:
    """Embedding text for an object — single source of truth for every caller."""
    return build_embedding_text(
        nom=nom,
        description=" ".join(p for p in [sous_categorie, notes] if p) or None,
        categorie=categorie,
    )
