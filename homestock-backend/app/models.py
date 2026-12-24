"""SQLAlchemy ORM models for HomeStock, including the pgvector embedding column."""
from datetime import datetime

from pgvector.sqlalchemy import Vector
from sqlalchemy import (
    Boolean,
    DateTime,
    Float,
    ForeignKey,
    Integer,
    String,
    Text,
    func,
)
from sqlalchemy.orm import Mapped, mapped_column, relationship

from .database import EMBEDDING_DIM, Base


class Category(Base):
    __tablename__ = "categories"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    nom: Mapped[str] = mapped_column(String(120), nullable=False, unique=True)
    ordre: Mapped[int] = mapped_column(Integer, default=0)
    # System categories (e.g. the wine category, which the apps special-case)
    # cannot be renamed or deleted from the UI.
    protegee: Mapped[bool] = mapped_column(Boolean, default=False)


class Zone(Base):
    __tablename__ = "zones"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    nom: Mapped[str] = mapped_column(String(120), nullable=False)
    icone: Mapped[str] = mapped_column(String(64), default="home")
    couleur: Mapped[str] = mapped_column(String(16), default="#4A90D9")
    actif: Mapped[bool] = mapped_column(Boolean, default=True)
    ordre: Mapped[int] = mapped_column(Integer, default=0)
    # The place / house the zone is in: NULL = home ("Chez nous"), otherwise
    # a free label such as "Chez mes parents" (bottles kept in another
    # cellar). Added later: ALTER TABLE ... ADD COLUMN IF NOT EXISTS in
    # app/main.py.
    site: Mapped[str | None] = mapped_column(String(80), nullable=True)

    # ON DELETE RESTRICT (see Emplacement.zone_id): deleting a zone that still
    # holds emplacements must fail instead of silently wiping them.
    # passive_deletes="all" stops the ORM from trying to NULL the children's
    # FK itself, so the database's RESTRICT is the one that answers.
    emplacements: Mapped[list["Emplacement"]] = relationship(
        back_populates="zone", passive_deletes="all"
    )


class Emplacement(Base):
    __tablename__ = "emplacements"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    # RESTRICT, not CASCADE: a bug or a stray DELETE on a zone must never take
    # its emplacements (and their objects) with it. The API already refuses to
    # delete a non-empty zone and offers /zones/{id}/migrate instead.
    # Existing databases are converted by app/migrations.py at startup.
    zone_id: Mapped[int] = mapped_column(
        ForeignKey("zones.id", ondelete="RESTRICT"), nullable=False, index=True
    )
    nom_emplacement: Mapped[str] = mapped_column(String(255), nullable=False)
    photo_url: Mapped[str | None] = mapped_column(String(512), nullable=True)
    description: Mapped[str | None] = mapped_column(Text, nullable=True)

    zone: Mapped["Zone"] = relationship(back_populates="emplacements")
    objets: Mapped[list["Objet"]] = relationship(
        back_populates="emplacement", passive_deletes="all"
    )


class Objet(Base):
    __tablename__ = "objets"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    nom: Mapped[str] = mapped_column(String(255), nullable=False)
    nom_embedding: Mapped[list[float] | None] = mapped_column(
        Vector(EMBEDDING_DIM), nullable=True
    )
    # RESTRICT, not CASCADE: same reasoning as Emplacement.zone_id — objects
    # are only ever removed one by one (DELETE /objets/{id}), never as a side
    # effect of deleting their emplacement.
    emplacement_id: Mapped[int] = mapped_column(
        ForeignKey("emplacements.id", ondelete="RESTRICT"), nullable=False, index=True
    )
    categorie: Mapped[str] = mapped_column(String(120), default="Autre")
    sous_categorie: Mapped[str | None] = mapped_column(String(255), nullable=True)
    quantite: Mapped[int | None] = mapped_column(Integer, nullable=True)
    unite: Mapped[str | None] = mapped_column(String(64), nullable=True)
    etat: Mapped[str | None] = mapped_column(String(64), nullable=True)
    date_expiration: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    photo_url: Mapped[str | None] = mapped_column(String(512), nullable=True)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    ajoute_par: Mapped[str | None] = mapped_column(String(120), nullable=True)
    date_ajout: Mapped[datetime] = mapped_column(DateTime, server_default=func.now())
    date_modification: Mapped[datetime] = mapped_column(
        DateTime, server_default=func.now(), onupdate=func.now()
    )

    emplacement: Mapped["Emplacement"] = relationship(back_populates="objets")
    vin: Mapped["Vin | None"] = relationship(
        back_populates="objet", cascade="all, delete-orphan", uselist=False
    )


class Vin(Base):
    __tablename__ = "vins"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    objet_id: Mapped[int] = mapped_column(
        ForeignKey("objets.id", ondelete="CASCADE"), nullable=False, unique=True
    )
    appellation: Mapped[str | None] = mapped_column(String(255), nullable=True)
    domaine: Mapped[str | None] = mapped_column(String(255), nullable=True)
    millesime: Mapped[int | None] = mapped_column(Integer, nullable=True)
    type: Mapped[str | None] = mapped_column(String(64), nullable=True)
    nombre_bouteilles: Mapped[int | None] = mapped_column(Integer, nullable=True)
    emplacement_rangee: Mapped[str | None] = mapped_column(String(255), nullable=True)
    notes_degustation: Mapped[str | None] = mapped_column(Text, nullable=True)
    prix_achat: Mapped[float | None] = mapped_column(Float, nullable=True)
    a_boire_partir: Mapped[int | None] = mapped_column(Integer, nullable=True)

    # AI-enriched description (1min.ai, or the optional local LLM). Populated
    # on demand by POST /vins/{id}/enrich[/stream]; nullable so a wine
    # without enrichment still works.
    enrichment_summary: Mapped[str | None] = mapped_column(Text, nullable=True)
    apogee_year_min: Mapped[int | None] = mapped_column(Integer, nullable=True)
    apogee_year_max: Mapped[int | None] = mapped_column(Integer, nullable=True)
    keeping_year_max: Mapped[int | None] = mapped_column(Integer, nullable=True)
    pairings_ideal: Mapped[str | None] = mapped_column(Text, nullable=True)
    pairings_possible: Mapped[str | None] = mapped_column(Text, nullable=True)
    enriched_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    enrichment_source: Mapped[str | None] = mapped_column(String(64), nullable=True)
    # 1min.ai credits spent by the last analysis (None: local or never).
    # Added later: ALTER TABLE ... ADD COLUMN IF NOT EXISTS in app/main.py.
    enrichment_credits: Mapped[int | None] = mapped_column(Integer, nullable=True)

    objet: Mapped["Objet"] = relationship(back_populates="vin")
