"""Pydantic request/response schemas."""
from datetime import datetime
from typing import Annotated

from pydantic import BaseModel, BeforeValidator, ConfigDict

# Max length of Zone.site (VARCHAR(80)).
SITE_MAX_LEN = 80


def normalize_site(value) -> str | None:
    """Zone site label: trimmed, inner whitespace collapsed, at most 80
    chars. None / "" / blank mean home ("Chez nous") and are stored as NULL,
    so the apps can send "" to move a zone back home (Gson drops nulls)."""
    if value is None:
        return None
    text = " ".join(str(value).split())
    return text[:SITE_MAX_LEN].rstrip() or None


SiteLabel = Annotated[str | None, BeforeValidator(normalize_site)]


# ----- Categories -----
class CategoryCreate(BaseModel):
    nom: str


class CategoryUpdate(BaseModel):
    nom: str


class CategoryOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: int
    nom: str
    ordre: int = 0
    protegee: bool = False
    nb_objets: int = 0


# ----- Zones -----
class ZoneBase(BaseModel):
    nom: str
    icone: str = "home"
    couleur: str = "#4A90D9"
    actif: bool = True
    ordre: int = 0
    # None = home ("Chez nous"), else e.g. "Chez mes parents".
    site: SiteLabel = None


class ZoneCreate(ZoneBase):
    pass


class ZoneUpdate(BaseModel):
    nom: str | None = None
    icone: str | None = None
    couleur: str | None = None
    actif: bool | None = None
    ordre: int | None = None
    # Absent = unchanged (older apps never send it); "" or null = back home.
    site: SiteLabel = None


class ZoneOut(ZoneBase):
    model_config = ConfigDict(from_attributes=True)
    id: int
    nb_objets: int = 0
    nb_emplacements: int = 0


# ----- Emplacements -----
class EmplacementBase(BaseModel):
    zone_id: int
    nom_emplacement: str
    photo_url: str | None = None
    description: str | None = None


class EmplacementCreate(EmplacementBase):
    pass


class EmplacementUpdate(BaseModel):
    zone_id: int | None = None
    nom_emplacement: str | None = None
    photo_url: str | None = None
    description: str | None = None


class EmplacementOut(EmplacementBase):
    model_config = ConfigDict(from_attributes=True)
    id: int
    nb_objets: int = 0


# ----- Vin -----
class VinBase(BaseModel):
    appellation: str | None = None
    domaine: str | None = None
    millesime: int | None = None
    type: str | None = None
    nombre_bouteilles: int | None = None
    emplacement_rangee: str | None = None
    notes_degustation: str | None = None
    prix_achat: float | None = None
    a_boire_partir: int | None = None


class VinEnrichment(BaseModel):
    enrichment_summary: str | None = None
    apogee_year_min: int | None = None
    apogee_year_max: int | None = None
    keeping_year_max: int | None = None
    pairings_ideal: str | None = None
    pairings_possible: str | None = None
    enriched_at: datetime | None = None
    enrichment_source: str | None = None
    enrichment_credits: int | None = None


class VinOut(VinBase, VinEnrichment):
    model_config = ConfigDict(from_attributes=True)
    id: int
    objet_id: int


class WinePriorityItem(BaseModel):
    """A single row of the priority list ('which wines to drink soon')."""
    model_config = ConfigDict(from_attributes=True)
    objet_id: int
    nom: str
    appellation: str | None = None
    domaine: str | None = None
    millesime: int | None = None
    type: str | None = None
    nombre_bouteilles: int | None = None
    apogee_year_max: int | None = None
    keeping_year_max: int | None = None
    photo_url: str | None = None
    urgency: str  # "past_peak" | "near_limit" | "past_limit"
    reason: str  # human-readable French explanation
    # Site of the bottle's zone (None = home), for the "Chez mes parents" badge.
    zone_site: str | None = None


# ----- Wine photo scan (POST /vins/scan) -----
class ScannedBottle(BaseModel):
    """One bottle read on a photo by the vision model, normalised."""
    nom: str | None = None
    domaine: str | None = None
    appellation: str | None = None
    classement: str | None = None
    millesime: int | None = None
    type: str | None = None  # Rouge | Blanc | Rosé | Champagne | Autre
    # Price sticker as read, formatted "21,90 €"; prix_achat is its value.
    prix_etiquette: str | None = None
    prix_achat: float | None = None
    confiance: str | None = None  # haute | moyenne | faible
    # Identical bottles on the photo are merged: how many were seen.
    quantite: int = 1
    # Best-effort match with a wine already in the cellar (server objet id).
    existing_objet_id: int | None = None


class WineScanOut(BaseModel):
    photo_url: str | None = None
    credits: int | None = None
    model: str
    model_label: str | None = None
    bouteilles: list[ScannedBottle]


# ----- Batch enrichment (POST /vins/enrich-batch) -----
class EnrichBatchRequest(BaseModel):
    ids: list[int]
    tier: str | None = None


# ----- Objets -----
class ObjetBase(BaseModel):
    nom: str
    emplacement_id: int
    categorie: str = "Autre"
    sous_categorie: str | None = None
    quantite: int | None = None
    unite: str | None = None
    etat: str | None = None
    date_expiration: datetime | None = None
    photo_url: str | None = None
    notes: str | None = None
    ajoute_par: str | None = None


class ObjetCreate(ObjetBase):
    vin: VinBase | None = None


class ObjetUpdate(BaseModel):
    nom: str | None = None
    emplacement_id: int | None = None
    categorie: str | None = None
    sous_categorie: str | None = None
    quantite: int | None = None
    unite: str | None = None
    etat: str | None = None
    date_expiration: datetime | None = None
    photo_url: str | None = None
    notes: str | None = None
    ajoute_par: str | None = None
    vin: VinBase | None = None


class ObjetOut(ObjetBase):
    model_config = ConfigDict(from_attributes=True)
    id: int
    date_ajout: datetime
    date_modification: datetime
    emplacement: EmplacementOut | None = None
    vin: VinOut | None = None


class ObjetSearchResult(ObjetOut):
    score: float = 0.0
    zone_nom: str | None = None
    # Site of the zone (None = home), e.g. "Chez mes parents".
    zone_site: str | None = None


# ----- Search -----
class SearchRequest(BaseModel):
    query: str
    limit: int = 20
    # None -> server falls back to the configured SEMANTIC_THRESHOLD default.
    threshold: float | None = None


# ----- WebSocket sync event -----
class SyncEvent(BaseModel):
    entity: str  # "objet" | "zone" | "emplacement"
    action: str  # "created" | "updated" | "deleted"
    id: int
    data: dict | None = None
