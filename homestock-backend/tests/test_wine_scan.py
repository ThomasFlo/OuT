"""Pure tests of the photo scan (POST /vins/scan) and the zone site: JSON
parsing, normalisation, merge, match with the cellar (no DB, no network).

Run with either:
    python3 -m pytest homestock-backend/tests/test_wine_scan.py
    python3 homestock-backend/tests/test_wine_scan.py
"""
import os
import sys
import types

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
try:  # imported at top level by the modules; not needed for these tests
    import httpx  # noqa: F401
except ImportError:
    sys.modules["httpx"] = types.ModuleType("httpx")

from app.services import wine_scan as ws  # noqa: E402

# Shape of the real gemini-3-flash-preview answer on the example photo
# (4 Bordeaux, price stickers), wrapped in fences as it often is. The model
# was asked to ignore the handwritten notes; an extra key must be dropped.
GEMINI_ANSWER = """```json
{
  "bouteilles": [
    {"position": 1, "nom": "Château Marquis d'Alesme", "domaine": "Château Marquis d'Alesme",
     "appellation": "Margaux", "classement": "Grand Cru Classé", "millesime": 2009,
     "type": "rouge", "prix_etiquette": "39,90 €", "confiance": "haute"},
    {"position": 2, "nom": "Château Fombrauge", "domaine": "Bernard Magrez",
     "appellation": "Saint-Émilion Grand Cru", "classement": "Grand Cru Classé",
     "millesime": "2009", "type": "Rouge", "prix_etiquette": "24.50€", "confiance": "haute",
     "notes_manuscrites": "T 2018 91 2030"},
    {"position": 3, "nom": "Château Bel-Air", "domaine": null, "appellation": "Pomerol",
     "classement": null, "millesime": 2009, "type": "rouge", "prix_etiquette": null,
     "confiance": "moyenne"},
    {"position": 4, "nom": "Château Rol Valentin", "domaine": "Château Rol Valentin",
     "appellation": "Saint-Émilion Grand Cru", "classement": "null", "millesime": 2008,
     "type": "rouge", "prix_etiquette": "€ 32", "confiance": "high"}
  ]
}
```"""


def test_extract_json_variants():
    assert ws.extract_json('{"bouteilles": []}') == {"bouteilles": []}
    assert ws.extract_json('Voici :\n```json\n{"a": 1}\n```\nVoilà.') == {"a": 1}
    assert ws.extract_json('Réponse : {"a": [1, 2]} merci') == {"a": [1, 2]}
    assert ws.extract_json('[{"nom": "X"}]') == [{"nom": "X"}]
    assert ws.extract_json("pas de json") is None
    assert ws.extract_json(None) is None


def test_parse_example_answer():
    bottles = ws.parse_scan_answer(GEMINI_ANSWER, current_year=2026)
    assert [b["nom"] for b in bottles] == [
        "Château Marquis d'Alesme", "Château Fombrauge", "Château Bel-Air", "Château Rol Valentin"]
    assert [b["millesime"] for b in bottles] == [2009, 2009, 2009, 2008]
    assert {b["type"] for b in bottles} == {"Rouge"}
    first, second, third, fourth = bottles
    assert first["appellation"] == "Margaux" and first["classement"] == "Grand Cru Classé"
    assert first["prix_etiquette"] == "39,90 €" and first["prix_achat"] == 39.9
    assert second["prix_etiquette"] == "24,50 €" and second["domaine"] == "Bernard Magrez"
    assert third["domaine"] is None and third["prix_etiquette"] is None
    assert third["confiance"] == "moyenne"
    assert fourth["classement"] is None and fourth["prix_etiquette"] == "32,00 €"
    assert fourth["confiance"] == "haute"
    for b in bottles:
        # The owner's old handwritten notes are never returned.
        assert "notes_manuscrites" not in b
        assert b["quantite"] == 1 and b["existing_objet_id"] is None
        assert set(b) == {"nom", "domaine", "appellation", "classement", "millesime", "type",
                          "prix_etiquette", "prix_achat", "confiance", "quantite",
                          "existing_objet_id"}


def test_prompt_ignores_handwriting():
    assert "notes_manuscrites" not in ws.SCAN_PROMPT
    assert "manuscrites" in ws.SCAN_PROMPT and "Ignore" in ws.SCAN_PROMPT
    assert '"prix_etiquette"' in ws.SCAN_PROMPT and '"millesime"' in ws.SCAN_PROMPT
    body = ws.vision_body("images/x_cave.jpg", "gemini-3-flash-preview")
    assert body["type"] == "UNIFY_CHAT_WITH_AI" and body["model"] == "gemini-3-flash-preview"
    assert body["promptObject"]["attachments"] == {"images": ["images/x_cave.jpg"]}


def test_unreadable_and_empty_answers():
    try:
        ws.parse_scan_answer("Je ne vois pas de bouteille.")
    except ws.ScanError as exc:
        assert "illisible" in str(exc)
    else:
        raise AssertionError("an answer without JSON must raise")
    assert ws.parse_scan_answer('{"bouteilles": []}') == []
    # Entries with nothing identifying (beer, unreadable) are dropped.
    assert ws.parse_scan_answer(
        '{"bouteilles": [{"nom": null, "domaine": "null", "appellation": ""}, "x"]}') == []


def test_normalizers():
    assert ws.clean_text("  Château   Bel-Air  ") == "Château Bel-Air"
    assert ws.clean_text("NULL") is None and ws.clean_text("illisible") is None
    assert ws.clean_text(True) is None
    assert ws.parse_vintage(2009, current_year=2026) == 2009
    assert ws.parse_vintage("Millésime 2016", current_year=2026) == 2016
    assert ws.parse_vintage(2009.0, current_year=2026) == 2009
    assert ws.parse_vintage(2031, current_year=2026) is None  # future
    assert ws.parse_vintage(1850, current_year=2026) is None
    assert ws.parse_vintage("NV", current_year=2026) is None
    assert ws.parse_vintage(True, current_year=2026) is None
    assert ws.normalize_type("rouge") == "Rouge"
    assert ws.normalize_type("rosé") == "Rosé"
    assert ws.normalize_type("blanc") == "Blanc"
    assert ws.normalize_type("liquoreux") == "Blanc"
    assert ws.normalize_type("effervescent") == "Champagne"
    assert ws.normalize_type(None, "Champagne") == "Champagne"
    assert ws.normalize_type("orange") == "Autre"
    assert ws.normalize_type(None) is None
    assert ws.parse_price("21,90 €") == ("21,90 €", 21.9)
    assert ws.parse_price("21.9€") == ("21,90 €", 21.9)
    assert ws.parse_price("21€90") == ("21,90 €", 21.9)
    assert ws.parse_price("1 250,00 €") == ("1250,00 €", 1250.0)
    assert ws.parse_price(18) == ("18,00 €", 18.0)
    assert ws.parse_price("prix effacé") == ("prix effacé", None)
    assert ws.parse_price(None) == (None, None) and ws.parse_price("null") == (None, None)
    assert ws.normalize_confidence("Haute") == "haute"
    assert ws.normalize_confidence("low") == "faible"
    assert ws.normalize_confidence("???") is None


def test_classement_already_in_appellation_is_dropped():
    b = ws.normalize_bottle({"nom": "Château Figeac", "appellation": "Saint-Émilion Grand Cru",
                             "classement": "Grand Cru", "millesime": 2015, "type": "rouge"})
    assert b["classement"] is None
    b = ws.normalize_bottle({"domaine": "Domaine Leflaive", "appellation": "Puligny-Montrachet"})
    assert b["nom"] == "Domaine Leflaive" and b["millesime"] is None


def test_merge_identical_bottles():
    answer = ('{"bouteilles": ['
              '{"nom": "Château Fombrauge", "appellation": "Saint-Emilion", "millesime": 2009, '
              '"type": "rouge"},'
              '{"nom": "Chateau Fombrauge", "appellation": "Saint-Émilion", "millesime": 2009, '
              '"type": "rouge", "prix_etiquette": "24,50 €"},'
              '{"nom": "Château Fombrauge", "appellation": "Saint-Emilion", "millesime": 2010, '
              '"type": "rouge"}]}')
    bottles = ws.parse_scan_answer(answer, current_year=2026)
    assert [(b["millesime"], b["quantite"]) for b in bottles] == [(2009, 2), (2010, 1)]
    assert bottles[0]["prix_etiquette"] == "24,50 €"  # filled from the duplicate


def test_identity_and_appellation_keys():
    assert ws.identity_key("Château Marquis d'Alesme") == "marquis d alesme"
    assert ws.identity_key("Ch. Fombrauge 2009") == "fombrauge"
    assert ws.identity_key("Domaine de la Romanée-Conti") == "romanee conti"
    assert ws.appellation_key("Saint-Émilion Grand Cru") == "saint emilion"
    assert ws.appellation_key("St Emilion") == "saint emilion"
    assert ws.appellation_key("Margaux Grand Cru Classé en 1855") == "margaux"
    assert ws.appellation_key("Pomerol") == "pomerol"


def test_find_existing():
    cellar = [
        ws.CellarWine(10, "Margaux 2009", None, "Margaux", 2009),               # generic name
        ws.CellarWine(11, "Château Marquis d'Alesme", "Marquis d'Alesme", "Margaux", 2009),
        ws.CellarWine(12, "Fombrauge", "Château Fombrauge", "Saint-Émilion grand cru", 2009),
        ws.CellarWine(13, "Château Bel-Air", None, "Bordeaux", 2009),           # other Bel-Air
        ws.CellarWine(14, "Château Rol Valentin 2008", None, None, 2008),       # no appellation
        ws.CellarWine(15, "Château Fombrauge", None, "Saint-Emilion", 2010),    # other vintage
    ]
    bottles = ws.parse_scan_answer(GEMINI_ANSWER, current_year=2026)
    ws.attach_matches(bottles, cellar)
    assert [b["existing_objet_id"] for b in bottles] == [11, 12, None, 14]

    # Same domaine but another vintage: no match.
    other = {"nom": "Château Marquis d'Alesme", "domaine": None, "appellation": "Margaux",
             "millesime": 2010}
    assert ws.find_existing(other, cellar) is None
    # A bottle known only by its appellation never matches a generic fiche.
    generic = {"nom": "Margaux", "domaine": None, "appellation": "Margaux", "millesime": 2009}
    assert ws.find_existing(generic, cellar) is None
    # Several candidates: the exact appellation first, then the oldest fiche.
    twins = [ws.CellarWine(30, "Château X", None, "Pauillac", 2015),
             ws.CellarWine(20, "Château X", None, None, 2015),
             ws.CellarWine(25, "Château X", None, "Pauillac", 2015)]
    x = {"nom": "Château X", "domaine": None, "appellation": "Pauillac", "millesime": 2015}
    assert ws.find_existing(x, twins) == 25
    assert ws.find_existing(x, []) is None


def test_asset_key_and_errors():
    data = {"asset": {"key": "images/2026_12_24_19_19_37_677_703194_cave.jpg"},
            "fileContent": {"path": "images/other.jpg"}}
    assert ws.asset_key_from(200, data, "m") == "images/2026_12_24_19_19_37_677_703194_cave.jpg"
    assert ws.asset_key_from(200, {"fileContent": {"path": "images/a.jpg"}}, "m") == "images/a.jpg"
    for status, body in ((401, {"message": "Unauthorized"}), (200, {"asset": {}}), (500, None)):
        try:
            ws.asset_key_from(status, body, "m")
        except ws.EnrichmentError as exc:
            assert "1min.ai" in str(exc)
        else:
            raise AssertionError(f"HTTP {status} must raise")


def test_vision_model_env():
    saved = os.environ.pop("ONEMIN_MODEL_VISION", None)
    try:
        assert ws.vision_model() == "gemini-3-flash-preview"
        os.environ["ONEMIN_MODEL_VISION"] = " gpt-5.4-mini "
        assert ws.vision_model() == "gpt-5.4-mini"
    finally:
        os.environ.pop("ONEMIN_MODEL_VISION", None)
        if saved is not None:
            os.environ["ONEMIN_MODEL_VISION"] = saved


def test_zone_site_normalization():
    try:
        from app import schemas
    except ImportError:  # pydantic not installed here: covered in the API image
        return
    assert schemas.normalize_site(None) is None
    assert schemas.normalize_site("   ") is None
    assert schemas.normalize_site("  Chez   mes parents ") == "Chez mes parents"
    assert len(schemas.normalize_site("x" * 200)) == 80
    z = schemas.ZoneCreate(nom="Cave", site=" Chez mes parents ")
    assert z.site == "Chez mes parents"
    assert schemas.ZoneCreate(nom="Cave").site is None
    # "" moves a zone back home; an absent field leaves it unchanged.
    assert schemas.ZoneUpdate(site="").model_dump(exclude_unset=True) == {"site": None}
    assert schemas.ZoneUpdate(nom="Cave").model_dump(exclude_unset=True) == {"nom": "Cave"}


if __name__ == "__main__":
    failures = 0
    for name, fn in sorted(globals().items()):
        if name.startswith("test_") and callable(fn):
            try:
                fn()
                print(f"ok   {name}")
            except AssertionError as exc:
                failures += 1
                print(f"FAIL {name}: {exc!r}")
    sys.exit(1 if failures else 0)
