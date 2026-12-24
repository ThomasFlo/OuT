"""Photo upload and serving with cache headers."""
import os
import uuid

from fastapi import APIRouter, File, HTTPException, UploadFile
from fastapi.responses import FileResponse

from ..database import PHOTOS_DIR

router = APIRouter(prefix="/photos", tags=["photos"])

ALLOWED = {"image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp"}
UNSUPPORTED_MESSAGE = "Format non supporté (jpeg/png/webp)"


def photo_extension(content_type: str | None) -> str | None:
    """File extension for an accepted image MIME type, None otherwise."""
    return ALLOWED.get((content_type or "").split(";")[0].strip().lower())


def save_photo_bytes(content: bytes, content_type: str | None) -> str:
    """Write an uploaded image to PHOTOS_DIR under a random name and return
    its public path ("/photos/<hex>.jpg"). Raises HTTPException(400) for an
    unsupported type. Shared by POST /photos and POST /vins/scan."""
    ext = photo_extension(content_type)
    if ext is None:
        raise HTTPException(400, UNSUPPORTED_MESSAGE)
    os.makedirs(PHOTOS_DIR, exist_ok=True)
    name = f"{uuid.uuid4().hex}{ext}"
    path = os.path.join(PHOTOS_DIR, name)
    with open(path, "wb") as fh:
        fh.write(content)
    return f"/photos/{name}"


@router.post("")
async def upload_photo(file: UploadFile = File(...)):
    if photo_extension(file.content_type) is None:
        raise HTTPException(400, UNSUPPORTED_MESSAGE)
    content = await file.read()
    return {"photo_url": save_photo_bytes(content, file.content_type)}


@router.get("/{name}")
def get_photo(name: str):
    # Prevent path traversal.
    safe = os.path.basename(name)
    path = os.path.join(PHOTOS_DIR, safe)
    if not os.path.isfile(path):
        raise HTTPException(404, "Photo introuvable")
    return FileResponse(
        path,
        headers={"Cache-Control": "public, max-age=31536000, immutable"},
    )
