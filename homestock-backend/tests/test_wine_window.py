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
    assert vintage <= lo <= hi <= keep, (vintage, window)


def test_beaujolais_crus():
    assert compute_window("Moulin-à-Vent", "Domaine Labruyère", 2023, "Rouge") == (2028, 2033, 2038)
    assert compute_window("Fleurie", None, 2022, "Rouge") == (2026, 2030, 2032)
    assert compute_window("Brouilly", None, 2022, "Rouge") == (2025, 2028, 2030)
    # Côte de Brouilly is a "classique" cru, not plain Brouilly.
    assert compute_window("Côte de Brouilly", None, 2022, "Rouge") == (2026, 2030, 2032)
    assert compute_window("Beaujolais Nouveau", None, 2024, "Rouge") == (2024, 2025, 2026)
    # Vieilles Vignes +15 %: (5, 10, 15) → (6, 12, 17)
    assert compute_window("Morgon", "Vieilles Vignes", 2020, "Rouge") == (2026, 2032, 2037)


def test_chateauneuf_rouge_et_blanc():
    assert compute_window("Châteauneuf-du-Pape", "Vieux Télégraphe", 2019, "Rouge") == (2027, 2034, 2044)
    assert compute_window("CHATEAUNEUF DU PAPE", None, 2020, "Blanc") == (2023, 2028, 2035)


def test_rhone_nord_ordering():
    assert compute_window("Crozes-Hermitage", None, 2020, "Rouge") == (2025, 2030, 2035)
    assert compute_window("Hermitage", "Chave", 2015, "Rouge") == (2025, 2035, 2050)


def test_bordeaux():
    assert compute_window("Pauillac Grand Cru Classé", "Château Pichon Baron", 2015, "Rouge") \
        == (2025, 2035, 2045)
    assert compute_window("Margaux", "Château Margaux", 2010, "Rouge") == (2025, 2040, 2060)
    assert compute_window("Saint-Émilion Grand Cru", "Château X", 2016, "Rouge") == (2023, 2031, 2036)
    assert compute_window("St-Emilion", None, 2018, "Rouge") == (2022, 2026, 2030)
    # Satellite must not be read as Pomerol / Saint-Émilion.
    assert compute_window("Lalande-de-Pomerol", None, 2018, "Rouge") == (2022, 2026, 2030)
    assert compute_window("Montagne-Saint-Émilion", None, 2018, "Rouge") == (2022, 2026, 2030)
    assert compute_window("Pomerol", None, 2018, "Rouge") == (2026, 2033, 2040)
    # Second wine of a first growth is not treated as the grand vin.
    assert compute_window("Pauillac", "Carruades de Lafite", 2016, "Rouge") == (2022, 2028, 2034)
    assert compute_window("Bordeaux Supérieur", None, 2020, "Rouge") == (2023, 2026, 2028)


def test_bourgogne():
    assert compute_window("Bourgogne", "Domaine Y", 2022, "Blanc") == (2024, 2026, 2028)
    assert compute_window("Meursault", None, 2020, "Blanc") == (2024, 2028, 2035)
    assert compute_window("Meursault 1er Cru Charmes", None, 2020, None) == (2026, 2035, 2045)
    assert compute_window("Puligny-Montrachet", None, 2020, "Blanc") == (2024, 2028, 2035)
    assert compute_window("Bâtard-Montrachet", None, 2017, "Blanc") == (2023, 2032, 2042)
    assert compute_window("Gevrey-Chambertin", None, 2018, "Rouge") == (2026, 2030, 2036)
    assert compute_window("Gevrey-Chambertin Premier Cru", None, 2018, "Rouge") == (2026, 2033, 2040)
    assert compute_window("Charmes-Chambertin Grand Cru", None, 2015, "Rouge") == (2030, 2040, 2055)
    assert compute_window("Hautes-Côtes de Beaune", None, 2020, "Rouge") == (2023, 2025, 2028)
    assert compute_window("Chablis Premier Cru", "Montée de Tonnerre", 2019, "Blanc") == (2023, 2029, 2037)
    assert compute_window("Chablis", None, 2022, "Blanc") == (2024, 2026, 2028)


def test_champagne():
    assert compute_window("Champagne", "Bollinger", None, "Champagne") == NONE
    assert compute_window("Champagne", "Bollinger", 2012, "Champagne") == (2020, 2027, 2037)
    assert compute_window("Champagne brut sans année", "Moët", 2021, "Champagne") == (2024, 2026, 2029)
    assert compute_window("Champagne", "Dom Pérignon", 2013, None) == (2025, 2038, 2053)
    # A rosé Champagne entered as "Rosé" is still a sparkling wine.
    assert compute_window("Champagne Rosé", None, 2015, "Rosé") == (2023, 2030, 2040)
    assert compute_window("Crémant d'Alsace", None, 2021, "Blanc") == (2023, 2025, 2027)
    # Cognac "Fine Champagne" is not a sparkling wine.
    assert compute_window("Fine Champagne", None, 2000, None) == NONE


def test_liquoreux():
    assert compute_window("Sauternes", "Château Suduiraut", 2015, "Blanc") == (2025, 2040, 2065)
    assert compute_window("Sauternes 1er cru classé", None, 2015, None) == (2025, 2040, 2065)
    assert compute_window("Coteaux du Layon", None, 2018, "Blanc") == (2026, 2038, 2058)
    assert compute_window("Alsace Gewurztraminer Vendanges Tardives", None, 2017, "Blanc") \
        == (2025, 2037, 2057)


def test_rose():
    assert compute_window("Côtes de Provence", "Château Z", 2023, "Rosé") == (2023, 2024, 2025)
    assert compute_window("Tavel", None, 2022, None) == (2023, 2025, 2027)


def test_mutes():
    assert compute_window("Porto Vintage", "Taylor's", 2011, "Autre") == (2026, 2051, 2071)
    assert compute_window("Banyuls", None, 2015, "Rouge") == (2018, 2035, 2055)
    assert compute_window("Muscat de Beaumes-de-Venise", None, 2020, "Blanc") == (2021, 2024, 2028)


def test_fallbacks_and_unknowns():
    assert compute_window("Vin de Mars", None, 2020, "Rouge") == (2023, 2026, 2030)
    assert compute_window("Vin de Mars", None, 2020, "Blanc") == (2021, 2023, 2025)
    assert compute_window("Vin de Mars", None, 2020, "Autre") == NONE
    assert compute_window(None, None, 2020, None) == NONE
    assert compute_window("", "", 2020, "") == NONE


def test_missing_or_invalid_vintage():
    assert compute_window("Pomerol", "Château Y", None, "Rouge") == NONE
    assert compute_window("Pomerol", None, 0, "Rouge") == NONE
    assert compute_window("Pomerol", None, 23, "Rouge") == NONE
    assert compute_window("Pomerol", None, True, "Rouge") == NONE


def test_table_and_output_invariants():
    for rule in we._RULES:
        a, b, k = rule.offsets
        assert 0 <= a <= b <= k, rule.label
    samples = [
        ("Morgon", "Vieilles Vignes Réserve", "Rouge"),
        ("Bourgogne Grand Cru", "Réserve Vieilles Vignes", "Rouge"),
        ("Alsace Grand Cru Riesling", "Cuvée prestige", "Blanc"),
        ("Rioja Gran Reserva", None, "Rouge"),
        ("Côtes du Rhône", None, "Rosé"),
        ("Sancerre", None, None),
        ("Pays d'Oc", None, "Rouge"),
    ]
    for appellation, domaine, type_ in samples:
        for vintage in (1985, 2005, 2024):
            window = compute_window(appellation, domaine, vintage, type_)
            assert window != NONE, (appellation, type_)
            _check_invariants(vintage, window)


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
