"""Pure-Python tests of the deterministic drinking window (no DB, no LLM).

Run with either:
    python3 -m pytest homestock-backend/tests/test_wine_window.py
    python3 homestock-backend/tests/test_wine_window.py
"""
import os
import sys
import types

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
try:  # the module imports httpx at top level; not needed for these tests
    import httpx  # noqa: F401
except ImportError:
    sys.modules["httpx"] = types.ModuleType("httpx")

from app.services import wine_enrichment as we  # noqa: E402
from app.services.wine_enrichment import compute_window  # noqa: E402

NONE = (None, None, None)


def _check_invariants(vintage, window):
    lo, hi, keep = window
    assert vintage <= lo <= hi <= keep <= vintage + we.MAX_KEEP_YEARS, (vintage, window)


def _offsets(appellation, type_="Rouge", vintage=2017, cuvee=None, domaine=None):
    """(start, end, keep) in years after the vintage. 2017 is an average
    year in every vintage chart."""
    window = compute_window(appellation, domaine, vintage, type_, cuvee=cuvee)
    assert window != NONE, (appellation, cuvee, type_)
    _check_invariants(vintage, window)
    return tuple(year - vintage for year in window)


def _assert_between(window, start, end, keep):
    """Each year of ``window`` lies in its inclusive (low, high) range."""
    for year, (low, high) in zip(window, (start, end, keep)):
        assert low <= year <= high, (window, start, end, keep)


def test_beaujolais_crus():
    assert compute_window("Moulin-à-Vent", "Domaine Labruyère", 2023, "Rouge") == (2028, 2033, 2038)
    # 2022 is a structured year in Beaujolais (+15 %).
    assert compute_window("Fleurie", None, 2022, "Rouge") == (2024, 2029, 2032)
    assert compute_window("Brouilly", None, 2022, "Rouge") == (2024, 2028, 2030)
    # Côte de Brouilly is its own cru, between Brouilly and Juliénas.
    assert compute_window("Côte de Brouilly", None, 2022, "Rouge") == (2025, 2029, 2032)
    assert compute_window("Beaujolais Nouveau", None, 2024, "Rouge") == (2024, 2025, 2026)
    assert compute_window("Beaujolais-Villages Nouveau", None, 2024, "Rouge") == (2024, 2025, 2026)
    # Vieilles Vignes +15 %, and 2020 is a structured year (+15 %).
    assert compute_window("Morgon", "Vieilles Vignes", 2020, "Rouge") == (2024, 2031, 2035)
    assert we.window_family("Beaujolais", None, "Blanc") == "Beaujolais blanc"
    # Spellings: accents, hyphens, "St", "Côte de Py".
    assert _offsets("MOULIN A VENT") == _offsets("Moulin-à-Vent") == (5, 10, 15)
    assert _offsets("St-Amour") == _offsets("Saint Amour") == (2, 5, 7)
    assert _offsets("Julienas") == _offsets("Juliénas") == _offsets("Chenas") == (3, 7, 10)
    assert _offsets("Regnie") == _offsets("Régnié") == (2, 5, 7)
    assert _offsets("Morgon Cote de Py") == _offsets("Morgon", cuvee="Côte du Py") == (4, 9, 14)


def test_beaujolais_ageing_hierarchy():
    # From the longest keepers to the earliest drinkers (average vintage).
    ladder = [
        "Moulin-à-Vent", "Morgon Côte du Py", "Morgon", "Chénas", "Juliénas",
        "Côte de Brouilly", "Fleurie", "Saint-Amour", "Brouilly", "Régnié",
        "Chiroubles", "Beaujolais-Villages", "Beaujolais",
    ]
    offsets = [_offsets(name) for name in ladder]
    for (name, longer), shorter in zip(zip(ladder, offsets), offsets[1:]):
        assert longer[1] >= shorter[1] and longer[2] >= shorter[2], (name, longer, shorter)
    by_name = dict(zip(ladder, offsets))
    assert by_name["Moulin-à-Vent"][2] >= by_name["Morgon"][2] + 3
    assert by_name["Morgon"][2] > by_name["Juliénas"][2] > by_name["Fleurie"][2] \
        > by_name["Brouilly"][2] > by_name["Chiroubles"][2] > by_name["Beaujolais"][2]
    assert by_name["Juliénas"][2] > by_name["Côte de Brouilly"][2] > by_name["Brouilly"][2]
    # Light crus are at their best young; none is "ready" later than 5 years.
    assert by_name["Chiroubles"][0] <= 2 and by_name["Beaujolais"][0] == 1
    assert all(start <= 5 and keep <= 15 for start, _, keep in offsets)


def test_beaujolais_2024_delivery():
    """The ten 2024 crus of the December 2026 delivery (cuvée = fiche name).
    2024 was a light, fresh vintage: ranges reconcile the table with the
    sonar-pro opinions gathered in December 2026."""
    expected = [
        # appellation, cuvée, apogee start, apogee end, keep until
        ("Morgon", "Les Grands Cras", (2026, 2028), (2030, 2032), (2032, 2035)),
        ("Morgon", "Les Charmes", (2026, 2028), (2029, 2031), (2032, 2034)),
        ("Morgon", "La Benoîte fût de chêne", (2026, 2028), (2030, 2033), (2033, 2036)),
        ("Morgon", "Côte du Py", (2027, 2028), (2031, 2034), (2033, 2037)),
        ("Chiroubles", None, (2025, 2027), (2027, 2029), (2028, 2031)),
        ("Juliénas", "Les Chanoriers", (2026, 2028), (2029, 2031), (2031, 2034)),
        ("Chénas", None, (2026, 2028), (2029, 2031), (2031, 2034)),
        ("Fleurie", "La Chapelle des Bois", (2026, 2027), (2028, 2030), (2030, 2033)),
        ("Brouilly", None, (2025, 2026), (2027, 2029), (2029, 2030)),
        ("Saint-Amour", None, (2025, 2027), (2027, 2029), (2029, 2031)),
    ]
    windows = {}
    for appellation, cuvee, start, end, keep in expected:
        window = compute_window(appellation, None, 2024, "Rouge", cuvee=cuvee)
        _check_invariants(2024, window)
        _assert_between(window, start, end, keep)
        windows[cuvee or appellation] = window
        # Same answer whatever the way the fiche was filled in.
        name = f"{appellation} {cuvee or ''} 2024".replace("  ", " ")
        assert compute_window(appellation, None, 2024, "Rouge", cuvee=name) == window
        assert compute_window(None, None, 2024, "Rouge", cuvee=name) == window
        assert compute_window(appellation, "Domaine du Test", 2024, "Rouge", cuvee=name) == window
        if cuvee:
            assert compute_window(f"{appellation} « {cuvee} »", None, 2024, "Rouge") == window

    # Exact values, so that a change of the table is a conscious one.
    assert windows["Les Grands Cras"] == (2027, 2031, 2034)
    assert windows["Les Charmes"] == (2027, 2031, 2033)
    assert windows["La Benoîte fût de chêne"] == (2027, 2032, 2035)
    assert windows["Côte du Py"] == (2027, 2032, 2036)
    assert windows["Chiroubles"] == (2026, 2027, 2029)
    assert windows["Les Chanoriers"] == (2027, 2031, 2033)
    assert windows["Chénas"] == (2027, 2030, 2033)
    assert windows["La Chapelle des Bois"] == (2026, 2030, 2032)
    assert windows["Brouilly"] == windows["Saint-Amour"] == (2026, 2028, 2030)

    # Among the four Morgons: Côte du Py > oak-aged > Grands Cras > Les Charmes.
    morgons = [windows[c] for c in ("Côte du Py", "La Benoîte fût de chêne",
                                    "Les Grands Cras", "Les Charmes")]
    for longer, shorter in zip(morgons, morgons[1:]):
        assert longer[1] >= shorter[1] and longer[2] > shorter[2], (longer, shorter)
    # « Les Charmes » is the supple, early Morgon: no lieu-dit bonus.
    assert windows["Les Charmes"] == compute_window("Morgon", None, 2024, "Rouge")
    # The light crus are ready on delivery, the Morgons from 2027.
    for name in ("Chiroubles", "Brouilly", "Saint-Amour", "La Chapelle des Bois"):
        assert windows[name][0] <= 2026 <= windows[name][1]
    assert all(w[0] == 2027 for w in morgons)
    # 2024 is lighter than 2023 (average) and than 2022 (structured).
    for appellation in ("Morgon", "Fleurie", "Chiroubles", "Brouilly", "Moulin-à-Vent"):
        light, average, structured = (_offsets(appellation, vintage=v)
                                      for v in (2024, 2023, 2022))
        assert light[1] < average[1] <= structured[1], appellation
        assert light[2] < average[2] < structured[2], appellation
        assert light[0] <= average[0] <= structured[0], appellation


def test_cuvee_modifiers():
    plain = _offsets("Morgon")
    assert plain == (3, 8, 11)
    assert _offsets("Morgon", cuvee=None) == _offsets("Morgon", cuvee="") == plain
    assert _offsets("Morgon", cuvee="Morgon 2017") == plain
    # A little more for a noted climat (+10 %), oak or old vines (+15 %)...
    for cuvee in ("Corcelette", "Grand Cras", "Les Grands Cras", "Vieilles Vignes",
                  "Élevé en fûts de chêne", "Cuvée fût de chêne", "Barrique"):
        bumped = _offsets("Morgon", cuvee=cuvee)
        assert plain[2] < bumped[2] <= plain[2] + 3, (cuvee, bumped)
        assert plain[1] <= bumped[1] <= plain[1] + 2, (cuvee, bumped)
    # ... but none for the supple climats, nor for a domaine named after one.
    for cuvee in ("Les Charmes", "Douby", "Les Micouds"):
        assert _offsets("Morgon", cuvee=cuvee) == plain
    assert _offsets("Fleurie", domaine="Domaine de la Chapelle des Bois") == _offsets("Fleurie")
    assert _offsets("Fleurie", cuvee="La Chapelle des Bois")[2] > _offsets("Fleurie")[2]
    assert _offsets("Moulin-à-Vent", cuvee="Clos de Rochegrès")[2] > _offsets("Moulin-à-Vent")[2]
    # Mentions stack, capped at +25 % (+50 % with a cru mention).
    stacked = _offsets("Morgon", cuvee="Corcelette Vieilles Vignes Réserve fût de chêne")
    assert stacked == (4, 10, 14)
    assert _offsets("Pouilly-Fuissé 1er cru", "Blanc", cuvee="Réserve Vieilles Vignes") \
        == (5, 9, 15)
    # Oak is the norm at cru level: no bonus there.
    assert _offsets("Châteauneuf-du-Pape", cuvee="élevé en fût de chêne") \
        == _offsets("Châteauneuf-du-Pape")
    # « Champagne » is also a climat of Fleurie, not a sparkling wine.
    assert we.window_family("Fleurie", None, "Rouge", cuvee="Champagne") == "Fleurie"


def test_cuvee_refines_but_never_moves_the_region():
    # The fiche name refines a wine inside its region...
    assert we.window_family("Bourgogne", None, "Blanc", cuvee="Chablis 1er cru Vaillons") \
        == "Chablis 1er cru"
    assert we.window_family("Beaujolais", None, "Rouge", cuvee="Morgon Côte du Py") \
        == "Morgon Côte du Py"
    assert we.window_family("Beaujolais", None, "Rouge", cuvee="Beaujolais Nouveau 2024") \
        == "Vin nouveau / primeur"
    assert we.window_family("Champagne", "Louis Roederer", "Champagne", cuvee="Cristal") \
        == "Champagne cuvée de prestige"
    assert we.window_family("Alsace", None, "Blanc", cuvee="Riesling Vendanges Tardives") \
        == "Vendanges tardives"
    assert we.window_family("Vouvray", None, "Blanc", cuvee="Moelleux") \
        .startswith("Grands liquoreux de Loire")
    assert we.window_family("Jurançon", None, "Blanc", cuvee="Vendanges tardives") \
        == "Jurançon / Pacherenc moelleux"
    # ... names it when the appellation is empty or generic...
    assert we.window_family(None, None, "Rouge", cuvee="Chiroubles 2024") == "Chiroubles"
    assert we.window_family("Vin de France", None, "Rouge", cuvee="Morgon") == "Morgon"
    assert we.window_family("", None, "Champagne", cuvee="Ruinart Blanc de Blancs") \
        == "Champagne millésimé"
    # ... but neither the cuvée nor the domaine moves a known appellation.
    chinon = compute_window("Chinon", None, 2022, "Rouge")
    assert compute_window("Chinon", None, 2022, "Rouge", cuvee="Les Graves") == chinon
    assert compute_window("Chinon", "Domaine des Graves", 2022, "Rouge") == chinon
    assert we.window_family("Pic Saint-Loup", "Ermitage du Pic Saint-Loup", "Rouge") \
        == "Crus du Languedoc-Roussillon"
    assert we.window_family("Côtes du Rhône", None, "Rouge", cuvee="Cuvée Margaux") \
        == "Côtes du Rhône"
    # The domaine still identifies the great names of an appellation.
    assert we.window_family("Margaux", "Château Margaux", "Rouge") \
        == "Bordeaux 1er grand cru classé"
    assert we.window_family("Pomerol", "Petrus", "Rouge") == "Bordeaux 1er grand cru classé"


def test_chateauneuf_rouge_et_blanc():
    # 2019 is a structured year in the southern Rhône (+15 %).
    assert compute_window("Châteauneuf-du-Pape", "Vieux Télégraphe", 2019, "Rouge") == (2026, 2035, 2044)
    assert compute_window("CHATEAUNEUF DU PAPE", None, 2020, "Blanc") == (2023, 2027, 2032)


def test_rhone_nord_ordering():
    assert compute_window("Crozes-Hermitage", None, 2020, "Rouge") == (2023, 2029, 2033)
    assert compute_window("Hermitage", "Chave", 2015, "Rouge") == (2025, 2041, 2054)
    ladder = ["Hermitage", "Côte-Rôtie", "Saint-Joseph", "Crozes-Hermitage"]
    keeps = [_offsets(name)[2] for name in ladder]
    assert keeps == sorted(keeps, reverse=True) and keeps[0] > keeps[-1]
    ladder = ["Châteauneuf-du-Pape", "Gigondas", "Vacqueyras", "Côtes du Rhône Villages",
              "Côtes du Rhône"]
    keeps = [_offsets(name)[2] for name in ladder]
    assert keeps == sorted(keeps, reverse=True) and len(set(keeps)) == len(keeps)


def test_bordeaux():
    assert compute_window("Pauillac Grand Cru Classé", "Château Pichon Baron", 2015, "Rouge") \
        == (2024, 2038, 2050)
    # First growth in an exceptional year: capped at MAX_KEEP_YEARS.
    assert compute_window("Margaux", "Château Margaux", 2010, "Rouge") == (2030, 2049, 2070)
    assert compute_window("Saint-Émilion Grand Cru", "Château X", 2016, "Rouge") == (2023, 2029, 2036)
    assert compute_window("St-Emilion", None, 2018, "Rouge") == (2023, 2027, 2032)
    # Satellite must not be read as Pomerol / Saint-Émilion.
    assert compute_window("Lalande-de-Pomerol", None, 2018, "Rouge") == (2023, 2027, 2032)
    assert compute_window("Montagne-Saint-Émilion", None, 2018, "Rouge") == (2023, 2027, 2032)
    assert compute_window("Pomerol", None, 2018, "Rouge") == (2025, 2033, 2041)
    # Second wine of a first growth is not treated as the grand vin.
    assert compute_window("Pauillac", "Carruades de Lafite", 2016, "Rouge") == (2023, 2030, 2037)
    assert compute_window("Bordeaux Supérieur", None, 2020, "Rouge") == (2022, 2026, 2029)
    # Clairet drinks like a rosé, even entered as "Rouge".
    assert compute_window("Bordeaux Clairet", None, 2024, "Rouge") == (2025, 2026, 2027)
    # Cadillac is sweet, Cadillac Côtes de Bordeaux a dry red.
    assert we.window_family("Cadillac", None, "Blanc").startswith("Liquoreux de Bordeaux")
    assert we.window_family("Cadillac Côtes de Bordeaux", None, None) == "Côtes de Bordeaux"


def test_bourgogne():
    assert compute_window("Bourgogne", "Domaine Y", 2022, "Blanc") == (2023, 2026, 2028)
    assert compute_window("Meursault", None, 2020, "Blanc") == (2023, 2028, 2033)
    assert compute_window("Meursault 1er Cru Charmes", None, 2020, None) == (2025, 2032, 2038)
    assert compute_window("Puligny-Montrachet", None, 2020, "Blanc") == (2023, 2028, 2033)
    assert compute_window("Bâtard-Montrachet", None, 2017, "Blanc") == (2024, 2033, 2042)
    assert compute_window("Gevrey-Chambertin", None, 2018, "Rouge") == (2024, 2030, 2036)
    assert compute_window("Gevrey-Chambertin Premier Cru", None, 2018, "Rouge") == (2025, 2032, 2038)
    assert compute_window("Charmes-Chambertin Grand Cru", None, 2015, "Rouge") == (2027, 2040, 2055)
    assert compute_window("Hautes-Côtes de Beaune", None, 2020, "Rouge") == (2022, 2026, 2029)
    assert compute_window("Chablis Premier Cru", "Montée de Tonnerre", 2019, "Blanc") == (2023, 2028, 2033)
    assert compute_window("Chablis", None, 2022, "Blanc") == (2024, 2027, 2029)


def test_bourgogne_tiers():
    red = [_offsets(name) for name in (
        "Clos de Vougeot Grand Cru", "Gevrey-Chambertin 1er Cru", "Gevrey-Chambertin",
        "Pommard", "Mercurey", "Bourgogne Pinot Noir")]
    assert [o[2] for o in red] == sorted((o[2] for o in red), reverse=True)
    white = [_offsets(name, "Blanc") for name in (
        "Corton-Charlemagne Grand Cru", "Puligny-Montrachet 1er Cru", "Meursault",
        "Santenay", "Mâcon-Villages")]
    assert [o[2] for o in white] == sorted((o[2] for o in white), reverse=True)
    # A Côte chalonnaise 1er cru is not a Côte d'Or 1er cru.
    assert _offsets("Mercurey 1er Cru") == _offsets("Givry Premier Cru") == (4, 9, 13)
    assert _offsets("Mercurey 1er Cru")[2] < _offsets("Volnay 1er Cru")[2]
    assert _offsets("Montagny 1er Cru", "Blanc") == _offsets("Rully 1er Cru", "Blanc") == (3, 6, 9)
    # Chablis: grand cru > 1er cru > village > petit.
    chablis = [_offsets(name, "Blanc") for name in (
        "Chablis Grand Cru Les Clos", "Chablis 1er Cru Vaillons", "Chablis", "Petit Chablis")]
    assert [o[2] for o in chablis] == [18, 14, 7, 4]
    assert _offsets("Chablis", "Blanc", cuvee="Vaudésir") == _offsets("Chablis Grand Cru", "Blanc")
    # Without a colour: Corton-Charlemagne and Mâcon-Villages are whites.
    assert we.window_family("Corton-Charlemagne Grand Cru", None, None) == "Bourgogne blanc grand cru"
    assert we.window_family("Corton", None, None) == "Bourgogne rouge grand cru"
    assert we.window_family("Mâcon-Villages", None, None) == "Bourgogne blanc régional / Mâcon"
    assert we.window_family("Mâcon", None, "Rouge") == "Mâcon rouge"


def test_champagne():
    # No vintage, no years: a non-vintage Champagne needs its base year.
    assert compute_window("Champagne", "Bollinger", None, "Champagne") == NONE
    assert compute_window("Champagne brut sans année", None, None, "Champagne") == NONE
    assert compute_window("Champagne", "Bollinger", 2012, "Champagne") == (2019, 2026, 2034)
    assert compute_window("Champagne brut sans année", "Moët", 2021, "Champagne") == (2024, 2027, 2030)
    for label in ("Champagne NV", "Champagne non millésimé", "Champagne Brut Réserve",
                  "Champagne Special Cuvée"):
        assert compute_window(label, "Bollinger", 2021, "Champagne") == (2024, 2027, 2030), label
    assert compute_window("Champagne", "Moët", 2021, "Champagne", cuvee="Brut Impérial") \
        == (2024, 2027, 2030)
    assert we.window_family("Champagne millésimé Brut Réserve", None, "Champagne") \
        == "Champagne millésimé"
    assert compute_window("Champagne", "Dom Pérignon", 2013, None) == (2025, 2038, 2053)
    assert compute_window("Champagne", "Bollinger", 2014, "Champagne", cuvee="La Grande Année") \
        == (2026, 2039, 2054)
    # A rosé Champagne entered as "Rosé" is still a sparkling wine.
    assert compute_window("Champagne Rosé", None, 2015, "Rosé") == (2022, 2029, 2037)
    assert compute_window("Crémant d'Alsace", None, 2021, "Blanc") == (2023, 2025, 2027)
    # « Cuvée Prestige » on a Crémant is not a prestige Champagne.
    assert compute_window("Crémant d'Alsace", None, 2021, "Champagne", cuvee="Cuvée Prestige") \
        == (2023, 2025, 2027)
    # Cognac "Fine Champagne" is not a sparkling wine.
    assert compute_window("Fine Champagne", None, 2000, None) == NONE


def test_liquoreux():
    assert compute_window("Sauternes", "Château Suduiraut", 2015, "Blanc") == (2025, 2040, 2065)
    assert compute_window("Sauternes 1er cru classé", None, 2015, None) == (2025, 2040, 2065)
    assert compute_window("Coteaux du Layon", None, 2018, "Blanc") == (2022, 2033, 2043)
    assert compute_window("Quarts de Chaume", None, 2018, "Blanc") == (2023, 2036, 2053)
    assert compute_window("Alsace Gewurztraminer Vendanges Tardives", None, 2017, "Blanc") \
        == (2022, 2032, 2042)
    assert compute_window("Alsace Riesling SGN", None, 2017, "Blanc") == (2025, 2037, 2057)
    # An unknown « moelleux » is most often a simple wine.
    assert compute_window("Côtes de Gascogne moelleux", None, 2022, "Blanc") == (2024, 2029, 2034)
    assert compute_window("Côtes de Bergerac moelleux", None, 2022, "Blanc") == (2024, 2029, 2034)
    assert compute_window("Monbazillac", None, 2022, "Blanc") == (2025, 2034, 2042)


def test_rose():
    assert compute_window("Côtes de Provence", "Château Z", 2023, "Rosé") == (2024, 2025, 2026)
    assert compute_window("Tavel", None, 2022, None) == (2023, 2025, 2027)
    assert compute_window("Rosé des Riceys", None, 2022, "Rosé") == (2023, 2025, 2027)


def test_mutes():
    assert compute_window("Porto Vintage", "Taylor's", 2011, "Autre") == (2026, 2051, 2071)
    assert compute_window("Banyuls", None, 2015, "Rouge") == (2018, 2035, 2055)
    assert compute_window("Muscat de Beaumes-de-Venise", None, 2020, "Blanc") == (2021, 2024, 2028)


def test_classics():
    """Classics cross-checked with sonar-pro (December 2026)."""
    _assert_between(compute_window("Moulin-à-Vent", None, 2023, "Rouge"),
                    (2027, 2029), (2032, 2034), (2036, 2039))
    _assert_between(compute_window("Châteauneuf-du-Pape", None, 2023, "Blanc"),
                    (2025, 2027), (2029, 2031), (2033, 2036))
    _assert_between(compute_window("Châteauneuf-du-Pape", None, 2019, "Rouge"),
                    (2025, 2027), (2033, 2036), (2040, 2045))
    # 2016, an exceptional Médoc year: a communal wine, then a classed growth.
    _assert_between(compute_window("Pauillac", None, 2016, "Rouge"),
                    (2022, 2025), (2029, 2033), (2035, 2040))
    _assert_between(compute_window("Pauillac Grand Cru Classé", None, 2016, "Rouge"),
                    (2025, 2028), (2038, 2044), (2048, 2056))
    _assert_between(compute_window("Chablis 1er cru", None, 2022, "Blanc"),
                    (2025, 2026), (2030, 2032), (2034, 2037))
    _assert_between(compute_window("Sancerre", None, 2024, "Blanc"),
                    (2025, 2025), (2027, 2028), (2029, 2031))
    assert compute_window("Sancerre", None, 2024, None) == compute_window("Sancerre", None, 2024, "Blanc")
    # Champagne NV: nothing without a year, the base year otherwise.
    assert compute_window("Champagne", None, None, "Champagne", cuvee="Brut sans année") == NONE
    _assert_between(compute_window("Champagne", None, 2021, "Champagne", cuvee="Brut sans année"),
                    (2024, 2026), (2026, 2029), (2029, 2031))
    _assert_between(compute_window("Sauternes", None, 2015, "Blanc"),
                    (2023, 2025), (2038, 2045), (2055, 2065))
    _assert_between(compute_window("Gevrey-Chambertin", None, 2018, "Rouge"),
                    (2023, 2025), (2029, 2032), (2034, 2036))
    _assert_between(compute_window("Crozes-Hermitage", None, 2020, "Rouge"),
                    (2023, 2024), (2028, 2030), (2032, 2034))


def test_other_regions():
    assert _offsets("Côte-Rôtie") == _offsets("Cornas") == (7, 15, 22)
    assert _offsets("Sancerre", "Blanc") == _offsets("Pouilly-Fumé", "Blanc") == (1, 4, 6)
    assert _offsets("Muscadet Sèvre et Maine sur lie", "Blanc") == (1, 3, 5)
    assert _offsets("Muscadet Sèvre et Maine Clisson", "Blanc") == (3, 8, 12)
    assert _offsets("Chinon") == (3, 7, 10)
    assert _offsets("Bandol") == _offsets("Madiran") == (5, 12, 18)
    assert _offsets("Cahors") == (5, 10, 15)
    assert _offsets("Maury sec") == _offsets("Pic Saint-Loup") == (3, 7, 10)
    assert _offsets("Alsace Riesling", "Blanc") == (2, 7, 12)
    assert _offsets("Alsace Grand Cru Riesling Schlossberg", "Blanc") == (4, 12, 20)
    assert _offsets("Mosel Riesling Kabinett", "Blanc") == (3, 10, 20)
    # A Spanish Gran Reserva, not a Chilean everyday « Gran Reserva ».
    assert _offsets("Rioja Gran Reserva") == (8, 20, 30)
    assert _offsets("Valle Central Gran Reserva Carmenere") == (2, 7, 12)
    assert _offsets("Napa Valley Cabernet Sauvignon") == (5, 12, 18)
    assert _offsets("Mendoza Malbec") == (2, 6, 10)
    assert we.window_family("Bolgheri Sassicaia", None, "Rouge") == "Supertoscans"
    # "Vin de France" / IGP: prudent, and no family label.
    assert _offsets("Vin de France") == _offsets("IGP Côtes de Gascogne") == (1, 3, 5)
    assert we.window_family("Vin de France", None, "Rouge") is None
    assert we.window_family("IGP Pays d'Oc", None, "Rouge") == "Languedoc / Pays d'Oc"


def test_vintage_chart():
    charts = {rule.chart for rule in we._RULES if rule.chart}
    assert charts == set(we._VINTAGE_STEPS)
    for rule in we._RULES:
        if rule.chart:   # reds only
            assert rule.colours == frozenset({we.ROUGE}), rule.label
    for chart, years in we._VINTAGE_STEPS.items():
        for year, step in years.items():
            assert 1990 <= year <= 2030 and step in (-2, -1, 1, 2), (chart, year, step)
    assert we._VINTAGE_STEPS["beaujolais"][2024] == -1
    # Bordeaux: 2016 (exceptional) > 2017 (average) > 2021 (light) > 2013 (weak).
    ladder = [_offsets("Pauillac Grand Cru Classé", vintage=v) for v in (2016, 2017, 2021, 2013)]
    assert ladder[1] == (8, 20, 30)
    for longer, shorter in zip(ladder, ladder[1:]):
        assert all(a > b for a, b in zip(longer, shorter)), (longer, shorter)
    # Whites, rosés, sparkling and sweet wines ignore the charts.
    for appellation, type_ in (("Chablis", "Blanc"), ("Bordeaux", "Blanc"),
                               ("Beaujolais", "Blanc"), ("Tavel", "Rosé"),
                               ("Champagne", "Champagne"), ("Sauternes", "Blanc")):
        assert len({_offsets(appellation, type_, vintage=v)
                    for v in (2013, 2016, 2017, 2021, 2024)}) == 1, appellation
    assert _offsets("Beaujolais Nouveau", vintage=2024) == (0, 1, 2)


def test_fallbacks_and_unknowns():
    assert compute_window("Vin de Mars", None, 2020, "Rouge") == (2022, 2025, 2028)
    assert compute_window("Vin de Mars", None, 2020, "Blanc") == (2021, 2023, 2025)
    assert compute_window("Vin de Mars", None, 2020, "Autre") == NONE
    assert compute_window(None, None, 2020, None) == NONE
    assert compute_window("", "", 2020, "") == NONE
    assert compute_window(None, None, 2020, "Autre", cuvee="Bouteille 2020") == NONE


def test_missing_or_invalid_vintage():
    assert compute_window("Pomerol", "Château Y", None, "Rouge") == NONE
    assert compute_window("Pomerol", None, 0, "Rouge") == NONE
    assert compute_window("Pomerol", None, 23, "Rouge") == NONE
    assert compute_window("Pomerol", None, True, "Rouge") == NONE
    assert compute_window("Morgon", None, None, "Rouge", cuvee="Côte du Py 2024") == NONE
    assert compute_window("Morgon", None, "2024", "Rouge") == compute_window("Morgon", None, 2024, "Rouge")


def test_table_and_output_invariants():
    for rule in we._RULES:
        a, b, k = rule.offsets
        assert 0 <= a <= b <= k <= we.MAX_KEEP_YEARS, rule.label
        assert a < k, rule.label
    samples = [
        ("Morgon", "Vieilles Vignes Réserve", "Rouge"),
        ("Morgon Côte du Py", "Vieilles Vignes fût de chêne", "Rouge"),
        ("Bourgogne Grand Cru", "Réserve Vieilles Vignes", "Rouge"),
        ("Alsace Grand Cru Riesling", "Cuvée prestige", "Blanc"),
        ("Rioja Gran Reserva", None, "Rouge"),
        ("Côtes du Rhône", None, "Rosé"),
        ("Sancerre", None, None),
        ("Pays d'Oc", None, "Rouge"),
        ("Sauternes 1er cru", "Réserve Vieilles Vignes cuvée prestige", "Blanc"),
        ("Porto Vintage", None, "Autre"),
        ("Margaux", "Château Margaux", "Rouge"),
        ("Hermitage", None, "Rouge"),
        ("Chiroubles", None, "Rouge"),
        ("Beaujolais Nouveau", None, "Rouge"),
        ("Champagne", "Krug", "Champagne"),
    ]
    for appellation, domaine, type_ in samples:
        for vintage in range(1985, 2027):
            window = compute_window(appellation, domaine, vintage, type_)
            assert window != NONE, (appellation, type_)
            _check_invariants(vintage, window)
            assert compute_window(appellation, None, vintage, type_, cuvee=domaine) != NONE
    # Every rule, every charted vintage: a light year never empties a window.
    for rule in we._RULES:
        for step in (-2, -1, 0, 1, 2):
            scaled = [int(o * (1 + we._VINTAGE_STEP * step) + 0.5 + 1e-9) for o in rule.offsets]
            assert scaled[0] <= scaled[1] <= scaled[2] and scaled[0] < scaled[2], (rule.label, step)


def test_partial_json_helpers():
    text = '{"summary": "Robe rubis. Nez de cerise \\u00e9pic\u00e9e. Bouche ample et'
    value, closed = we._extract_json_string(text, "summary")
    assert not closed and value.startswith("Robe rubis. Nez de cerise épicée.")
    assert we._trim_to_sentence(value) == "Robe rubis. Nez de cerise épicée."
    assert we._trim_to_sentence("sans point final") is None
    text2 = '{"summary": "Fin.", "pairings_ideal": ["coq au vin", "bœuf bourguignon", "civ'
    assert we._extract_partial_list(text2, "pairings_ideal") == ["coq au vin", "bœuf bourguignon"]


def test_finalize_statuses():
    window = (2028, 2033, 2038)
    ok = we._finalize(window, we._LLMRun(
        text='{"summary": "Beau vin.", "pairings_ideal": ["a"], "pairings_possible": []}',
        done_reason="stop"))
    assert ok.llm_status == "ok" and ok.summary == "Beau vin."
    assert (ok.apogee_year_min, ok.apogee_year_max, ok.keeping_year_max) == window
    cut = we._finalize(window, we._LLMRun(
        text='{"summary": "Une phrase. Une autre phrase coup', done_reason="length"))
    assert cut.llm_status == "truncated" and cut.summary == "Une phrase."
    late = we._finalize(window, we._LLMRun(
        text='{"summary": "Une phrase. Une autre', timed_out=True, error="délai"))
    assert late.llm_status == "partial"
    assert late.summary.startswith("Une phrase.") and "interrompue" in late.summary
    dead = we._finalize(window, we._LLMRun(error="Ollama injoignable"))
    assert dead.llm_status == "failed" and dead.summary is None
    assert (dead.apogee_year_min, dead.keeping_year_max) == (2028, 2038)


def test_local_prompt_mentions_the_cuvee():
    window = compute_window("Morgon", None, 2024, "Rouge", cuvee="Côte du Py")
    prompt = we._build_user_prompt(
        appellation="Morgon", domaine="Domaine du Test", vintage=2024, type_="Rouge",
        window=window, family=we.window_family("Morgon", None, "Rouge", cuvee="Côte du Py"),
        cuvee=we._informative_name("Côte du Py", "Morgon", "Domaine du Test"))
    assert prompt.splitlines() == [
        "Vin : Morgon 2024", "Cuvée : Côte du Py", "Domaine : Domaine du Test", "Type : Rouge",
        "Famille : Morgon Côte du Py",
        "Fenêtre de dégustation : apogée 2027-2032, garde jusqu'en 2036.",
    ]
    # A name that only repeats the appellation adds no line.
    prompt = we._build_user_prompt(
        appellation="Morgon", domaine=None, vintage=2024, type_="Rouge", window=window,
        family=None, cuvee=we._informative_name("Morgon 2024", "Morgon", None))
    assert "Cuvée" not in prompt


def test_payloads():
    payload = we._chat_payload("Vin : test", stream=True)
    assert payload["options"] is not we.OPTIONS
    assert payload["options"]["num_ctx"] == we.OPTIONS["num_ctx"] == 1024
    assert payload["format"] == we.RESPONSE_SCHEMA
    warm = we.prewarm_payload()
    assert warm["options"]["num_predict"] == 1
    assert warm["options"]["num_ctx"] == payload["options"]["num_ctx"]
    assert warm["keep_alive"] == payload["keep_alive"]
    assert warm["messages"][0] == payload["messages"][0]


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
