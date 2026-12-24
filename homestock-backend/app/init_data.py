"""Default seed data: 21 zones and the predefined category list."""
from sqlalchemy import func
from sqlalchemy.orm import Session

from . import models

# Palette shared with the Android zone editor (ZoneIcons.ZONE_COLORS):
# bleu #4A90D9 (the default for a new zone), bleu-vert #00897B, vert #43A047,
# olive #9E9D24, jaune #F9A825, orange #FB8C00, rouge #E53935, rose #D81B60,
# violet #8E24AA, indigo #3949AB, marron #6D4C41, gris-bleu #546E7A.
# Each default zone gets its own colour (the first 12 use the whole palette,
# repeats are kept far apart) so they can be told apart at a glance. Only used
# to seed a NEW install (seed_zones does nothing once a zone exists): existing
# zones keep their colours.
DEFAULT_ZONES = [
    # Intérieur — Maison (15)
    ("Entrée", "door-front", "#4A90D9"),
    ("Couloir", "horizontal-rule", "#546E7A"),
    ("Salon", "weekend", "#FB8C00"),
    ("Salle à manger", "dining", "#E53935"),
    ("Cuisine", "kitchen", "#F9A825"),
    ("Cellier / Arrière-cuisine", "shelves", "#9E9D24"),
    ("Chambre principale", "bed", "#8E24AA"),
    ("Chambre 2", "bed", "#3949AB"),
    ("Chambre 3", "bed", "#D81B60"),
    ("Salle de bain principale", "bathtub", "#00897B"),
    ("Salle de bain 2 / WC", "wc", "#43A047"),
    ("Bureau", "desk", "#6D4C41"),
    ("Grenier", "roofing", "#546E7A"),
    ("Cave", "cellar", "#E53935"),
    ("Buanderie", "local-laundry-service", "#00897B"),
    # Extérieur (6)
    ("Abri 1", "warehouse", "#43A047"),
    ("Abri 2", "warehouse", "#6D4C41"),
    ("Abri 3", "warehouse", "#9E9D24"),
    ("Abri 4", "warehouse", "#3949AB"),
    ("Terrasse", "deck", "#F9A825"),
    ("Coin barbecue", "outdoor-grill", "#FB8C00"),
]

DEFAULT_CATEGORIES = [
    "Outillage",
    "Électricité & plomberie",
    "Jardinage",
    "Sport & loisirs",
    "Vêtements & chaussures",
    "Ski & montagne",
    "Équipement de camping",
    "Décoration & saisonnier",
    "Alimentation & épicerie",
    "Boissons & cave à vins",
    "Produits ménagers",
    "Pharmacie & santé",
    "Papiers & documents",
    "Électronique & câbles",
    "Jouets & jeux",
    "Livres & médias",
    "Bricolage & visserie",
    "Autre",
]


# The wine category is special-cased by the apps (dedicated cellar screen),
# so it must keep this exact label — it is seeded as protected.
WINE_CATEGORY = "Boissons & cave à vins"


def seed_zones(db: Session) -> None:
    """Insert the 21 default zones only if no zone exists yet."""
    existing = db.query(models.Zone).count()
    if existing:
        return
    for order, (nom, icone, couleur) in enumerate(DEFAULT_ZONES):
        db.add(models.Zone(nom=nom, icone=icone, couleur=couleur, ordre=order))
    db.commit()


def seed_categories(db: Session) -> None:
    """Ensure the categories table is populated.

    Seeds the defaults when empty, then reconciles with any category label
    already used by existing objects (so pre-existing or imported data with
    custom categories shows up as a manageable category).
    """
    existing_names = {c.nom for c in db.query(models.Category.nom).all()}
    if not existing_names:
        for order, nom in enumerate(DEFAULT_CATEGORIES):
            db.add(models.Category(nom=nom, ordre=order, protegee=(nom == WINE_CATEGORY)))
            existing_names.add(nom)

    used = {row[0] for row in db.query(models.Objet.categorie).distinct().all() if row[0]}
    next_order = (db.query(func.max(models.Category.ordre)).scalar() or 0) + 1
    for nom in sorted(used - existing_names):
        db.add(models.Category(nom=nom, ordre=next_order, protegee=(nom == WINE_CATEGORY)))
        next_order += 1
    db.commit()
