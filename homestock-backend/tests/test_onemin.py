"""Pure tests of the 1min.ai analysis path (no DB, no network).

Run with either:
    python3 -m pytest homestock-backend/tests/test_onemin.py
    python3 homestock-backend/tests/test_onemin.py
"""
import asyncio
import os
import sys
import types
from contextlib import aclosing

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
try:  # imported at top level by the modules; not needed for these tests
    import httpx  # noqa: F401
except ImportError:
    sys.modules["httpx"] = types.ModuleType("httpx")

from app.services import onemin  # noqa: E402
from app.services import wine_enrichment as we  # noqa: E402

SONAR_ANSWER = (
    '{"summary": "Le Domaine de Beaurenard signe un blanc expressif, issu de Clairette '
    'et Roussanne[1][2]. Servir à 10–12 °C [3].", "apogee_year_min": 2026, '
    '"apogee_year_max": 2030, "keeping_year_max": 2034, '
    '"pairings_ideal": ["Noix de Saint-Jacques rôties, beurre citronné[1]", "Homard grillé"], '
    '"pairings_possible": ["Fromages de chèvre affinés"], "confidence": "Haute"}'
)


def test_strip_citations():
    assert we.strip_citations("Minérale[1][2]. Fraîche [3].") == "Minérale. Fraîche."
    assert we.strip_citations("Vin [1, 2] **ample**  et  long") == "Vin ample et long"
    assert we.strip_citations("Pas de citation") == "Pas de citation"
    assert we.strip_citations("[1]") is None
    assert we.strip_citations(None) is None


def test_validate_llm_years():
    assert we.validate_llm_years(2023, 2027, 2031, 2033) == (2027, 2031, 2033)
    assert we.validate_llm_years(2023, "2027", 2031.0, 2033) == (2027, 2031, 2033)
    assert we.validate_llm_years(2023, 2023, 2023, 2023) == (2023, 2023, 2023)
    assert we.validate_llm_years(None, 2027, 2031, 2033) is None        # no vintage
    assert we.validate_llm_years(2023, 2022, 2031, 2033) is None        # before vintage
    assert we.validate_llm_years(2023, 2031, 2027, 2033) is None        # min > max
    assert we.validate_llm_years(2023, 2027, 2034, 2033) is None        # max > keep
    assert we.validate_llm_years(2023, 2027, 2031, 2084) is None        # > 60 years
    assert we.validate_llm_years(2023, 2027, 2031, 2083) == (2027, 2031, 2083)
    assert we.validate_llm_years(2023, None, 2031, 2033) is None
    assert we.validate_llm_years(2023, True, 2031, 2033) is None
    assert we.validate_llm_years(2023, "vers 2027", 2031, 2033) is None
    assert we.validate_llm_years(2023, 2027.5, 2031, 2033) is None


def test_finalize_parses_json_and_cleans():
    window = (2026, 2031, 2038)
    e, confidence = we.finalize_onemin(SONAR_ANSWER, vintage=2023, window=window)
    assert e.llm_status == "ok"
    assert e.summary.startswith("Le Domaine de Beaurenard signe") and "[" not in e.summary
    assert e.summary.endswith("Servir à 10–12 °C.")
    assert (e.apogee_year_min, e.apogee_year_max, e.keeping_year_max) == (2026, 2030, 2034)
    # Commas inside a dish would split it into two chips on the phone.
    assert e.pairings_ideal == ["Noix de Saint-Jacques rôties – beurre citronné", "Homard grillé"]
    assert e.pairings_possible == ["Fromages de chèvre affinés"]
    assert confidence == "haute"


def test_finalize_tolerant_json():
    window = (2028, 2033, 2038)
    fenced = "Voici l'analyse :\n```json\n" + SONAR_ANSWER + "\n```\nBonne dégustation [4]."
    e, _ = we.finalize_onemin(fenced, vintage=2023, window=window)
    assert e.llm_status == "ok" and e.apogee_year_min == 2026
    # Citation markers outside strings make the JSON invalid until stripped.
    broken = '{"summary": "Beau vin." [1], "apogee_year_min": 2027, "apogee_year_max": 2030, ' \
             '"keeping_year_max": 2035, "pairings_ideal": ["Coq au vin"], "pairings_possible": []}'
    e, _ = we.finalize_onemin(broken, vintage=2023, window=window)
    assert e.summary == "Beau vin." and e.keeping_year_max == 2035


def test_finalize_falls_back_to_computed_window():
    window = (2028, 2033, 2038)
    bad = SONAR_ANSWER.replace('"keeping_year_max": 2034', '"keeping_year_max": 2120')
    e, _ = we.finalize_onemin(bad, vintage=2023, window=window)
    assert (e.apogee_year_min, e.apogee_year_max, e.keeping_year_max) == window
    # No vintage: never any year, whatever the LLM says.
    e, _ = we.finalize_onemin(SONAR_ANSWER, vintage=None, window=(None, None, None))
    assert (e.apogee_year_min, e.apogee_year_max, e.keeping_year_max) == (None, None, None)


def test_finalize_salvage_and_failure():
    window = (2028, 2033, 2038)
    truncated = '{"summary": "Une phrase complète. Une autre coup'
    e, _ = we.finalize_onemin(truncated, vintage=2023, window=window)
    assert e.llm_status == "partial" and e.summary == "Une phrase complète."
    assert e.apogee_year_min == 2028
    prose = "Ce vin est un rouge souple et fruité [1]. À boire jeune."
    e, _ = we.finalize_onemin(prose, vintage=2023, window=window)
    assert e.llm_status == "partial" and e.summary == "Ce vin est un rouge souple et fruité. À boire jeune."
    try:
        we.finalize_onemin('{"foo": 1}', vintage=2023, window=window)
    except we.EnrichmentError as exc:
        assert "illisible" in str(exc)
    else:
        raise AssertionError("an unreadable answer must raise")


def test_prompt():
    p = we.build_onemin_prompt(appellation="Moulin-à-Vent", domaine="Gérard Boyer",
                               vintage=2023, type_="Rouge", nom="Moulin-à-Vent 2023")
    assert "Vin : Moulin-à-Vent — Gérard Boyer — millésime 2023 — rouge.\nSchéma :" in p
    assert '{"summary"' in p and "{{" not in p
    p = we.build_onemin_prompt(appellation="IGP Pays d'Oc", domaine="Jeff Carrel",
                               vintage=None, type_="Autre", nom="Villa des Anges")
    assert "Vin : IGP Pays d'Oc — Jeff Carrel — sans millésime.\n" in p
    assert "« Villa des Anges »" in p and "mets null" in p


def test_tiers_and_config():
    assert we.normalize_tier(None) == we.normalize_tier("") == "standard"
    assert we.normalize_tier(" PRO ") == "pro"
    try:
        we.normalize_tier("ultra")
    except ValueError:
        pass
    else:
        raise AssertionError("unknown tier must raise")
    saved = {k: os.environ.pop(k, None) for k in (
        "ONEMIN_MODEL_STANDARD", "ONEMIN_MODEL_PRO", "ONEMIN_MODEL_EXTRA", "ONEMIN_WEB_SEARCH")}
    try:
        assert [onemin.tier_model(t) for t in we.ONEMIN_TIERS] == ["sonar", "sonar-pro", "gpt-5.5"]
        assert onemin.web_search_enabled("sonar") is False
        assert onemin.web_search_enabled("gpt-5.5") is True
        assert onemin.tier_label("extra", "gpt-5.5", True) == "Extra · GPT-5.5 + web"
        assert onemin.tier_label("standard", "sonar", False) == "Standard · Perplexity Sonar"
        os.environ["ONEMIN_WEB_SEARCH"] = "false"
        assert onemin.web_search_enabled("gpt-5.5") is False
        os.environ["ONEMIN_MODEL_PRO"] = "mistral-medium-latest"
        assert onemin.tier_model("pro") == "mistral-medium-latest"
    finally:
        for k, v in saved.items():
            os.environ.pop(k, None)
            if v is not None:
                os.environ[k] = v
    assert onemin.round_credits(1750) == 1800 and onemin.round_credits(1728) == 1700
    assert onemin.round_credits(0) == 0 and onemin.round_credits(55) == 60
    assert onemin.static_estimate("sonar", False) == 1750
    assert onemin.static_estimate("unknown-model", False) == onemin.DEFAULT_ESTIMATE
    assert onemin.static_estimate("mistral-medium-latest", True) == 5200


def test_parse_response_and_errors():
    ok = {"aiRecord": {"status": "SUCCESS", "aiRecordDetail": {"resultObject": ["{}"]},
                       "metadata": {"credit": 1728}, "modelDetail": {"name": "Sonar"}}}
    assert onemin.parse_response(200, ok, "sonar") == ("{}", 1728, "Sonar")
    cases = [
        (400, {"errorCode": "UNSUPPORTED_MODEL", "message": "Model x is not supported"}, "ONEMIN_MODEL"),
        (401, {"message": "Unauthorized"}, "Clé 1min.ai refusée"),
        (403, None, "Clé 1min.ai refusée"),
        (402, {"message": "Payment required"}, "Crédits 1min.ai insuffisants"),
        (400, {"errorCode": "INSUFFICIENT_CREDITS", "message": "Not enough credit"}, "Crédits"),
        (429, {"message": "Too many requests"}, "Trop de demandes"),
        (503, None, "indisponible"),
        (200, {"aiRecord": {"status": "FAILED"}}, "statut FAILED"),
        (200, {"aiRecord": {"aiRecordDetail": {"resultObject": [""]}}}, "vide"),
    ]
    for status, data, expected in cases:
        try:
            onemin.parse_response(status, data, "x")
        except we.EnrichmentError as exc:
            assert expected in str(exc), (status, data, str(exc))
        else:
            raise AssertionError((status, data))


def test_missing_key_disables():
    saved = {k: os.environ.pop(k, None) for k in ("ONEMIN_API_KEY", "ONEMIN_ALLOW_NO_KEY")}
    try:
        assert not onemin.is_configured()
        try:
            onemin.check_configured()
        except we.EnrichmentDisabled as exc:
            assert "ONEMIN_API_KEY" in str(exc)
        else:
            raise AssertionError("a missing key must disable 1min.ai")
        os.environ["ONEMIN_ALLOW_NO_KEY"] = "1"
        assert onemin.is_configured()
    finally:
        for k, v in saved.items():
            os.environ.pop(k, None)
            if v is not None:
                os.environ[k] = v


async def _collect(**kwargs):
    events = []
    async with aclosing(we.enrich_wine_stream(**kwargs)) as stream:
        async for event in stream:
            events.append(event)
    return events


def _with_fake_chat(fake, coro_factory):
    saved_chat = onemin.onemin_chat
    saved_env = os.environ.get("ONEMIN_ALLOW_NO_KEY")
    onemin.onemin_chat = fake
    os.environ["ONEMIN_ALLOW_NO_KEY"] = "1"
    try:
        return asyncio.run(coro_factory())
    finally:
        onemin.onemin_chat = saved_chat
        if saved_env is None:
            os.environ.pop("ONEMIN_ALLOW_NO_KEY", None)
        else:
            os.environ["ONEMIN_ALLOW_NO_KEY"] = saved_env


def test_stream_events_with_fake_onemin():
    calls = []

    async def fake(prompt, model, web_search):
        calls.append((model, web_search))
        return SONAR_ANSWER, 1857, "Perplexity Sonar"

    wine = dict(appellation="Châteauneuf-du-Pape", domaine="Domaine de Beaurenard",
                millesime=2023, type_="Blanc", nom=None)
    events = _with_fake_chat(fake, lambda: _collect(**wine))
    types_ = [e["type"] for e in events]
    assert types_ == ["started", "window", "window", "summary", "done"], types_
    assert events[1]["apogee_year_min"] == we.compute_window(
        "Châteauneuf-du-Pape", "Domaine de Beaurenard", 2023, "Blanc")[0]
    assert events[2]["keeping_year_max"] == 2034
    done = events[-1]
    assert done["credits"] == 1857 and done["model"] == "sonar" and done["tier"] == "standard"
    assert done["model_label"] == "Perplexity Sonar"
    assert done["enrichment"].source == "1min.ai/sonar" and done["enrichment"].credits == 1857
    assert calls == [("sonar", False)]

    events = _with_fake_chat(fake, lambda: _collect(**wine, tier="extra"))
    assert events[-1]["model"] == "gpt-5.5" and calls[-1] == ("gpt-5.5", True)


def test_stream_window_reads_the_cuvee_in_the_fiche_name():
    async def fake(prompt, model, web_search):
        return '{"summary": "Beau Morgon.", "pairings_ideal": ["Coq au vin"]}', 1700, None

    wine = dict(appellation="Morgon", domaine=None, millesime=2024, type_="Rouge")
    nom = "Morgon Côte du Py 2024"
    events = _with_fake_chat(fake, lambda: _collect(**wine, nom=nom))
    expected = we.compute_window("Morgon", None, 2024, "Rouge", cuvee=nom)
    assert expected == (2027, 2032, 2036) != we.compute_window("Morgon", None, 2024, "Rouge")
    # No usable year in the answer: the estimate (with its cuvée) is kept,
    # sent once, and saved.
    assert [e["type"] for e in events] == ["started", "window", "summary", "done"]
    window = events[1]
    assert (window["apogee_year_min"], window["apogee_year_max"],
            window["keeping_year_max"]) == expected
    final = events[-1]["enrichment"]
    assert (final.apogee_year_min, final.apogee_year_max, final.keeping_year_max) == expected
    # Without a name, the plain appellation window.
    events = _with_fake_chat(fake, lambda: _collect(**wine))
    assert events[1]["keeping_year_max"] == we.compute_window("Morgon", None, 2024, "Rouge")[2]


def test_stream_failure_saves_nothing():
    async def fake(prompt, model, web_search):
        raise we.EnrichmentError("Crédits 1min.ai insuffisants (HTTP 402).")

    async def run():
        try:
            await _collect(appellation="Moulin-à-Vent", domaine=None, millesime=2023,
                           type_="Rouge")
        except we.EnrichmentError as exc:
            return str(exc)
        return None

    assert _with_fake_chat(fake, run) == "Crédits 1min.ai insuffisants (HTTP 402)."


def test_stream_queue_with_two_slots():
    gate_events = {}

    async def fake(prompt, model, web_search):
        await asyncio.sleep(0.2)
        return SONAR_ANSWER, 1700, None

    async def run():
        wine = dict(appellation="Moulin-à-Vent", domaine=None, millesime=2023, type_="Rouge")
        results = await asyncio.gather(*(_collect(**wine) for _ in range(3)))
        gate_events["queued"] = sum(
            1 for events in results for e in events if e["type"] == "queued")
        gate_events["done"] = sum(1 for events in results if events[-1]["type"] == "done")
        gate_events["free"] = not we._ONEMIN_GATE.semaphore.locked() and not we._ONEMIN_GATE.waiters

    _with_fake_chat(fake, run)
    assert gate_events == {"queued": 1, "done": 3, "free": True}, gate_events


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
