"""Branchen-Fassungen (branchenarbeit.py, versions.py): Gleichheit mit der App über branchen_paritaet.json und
fachliche Einzelfälle (Fristberechnung, Verneinung, Eingrenzung, Erzeugen über versions.generate)."""
import importlib.util
import json
from datetime import date
from pathlib import Path

from pkpc import branchenarbeit as B
from pkpc import versions as V
from pkpc.model import MeetingVersion, Segment, version_from_json, version_to_json

ROOT = Path(__file__).resolve().parents[2]
GOLDEN = json.loads((ROOT / "app/src/test/resources/branchen_paritaet.json").read_text("utf-8"))


def _tool():
    spec = importlib.util.spec_from_file_location("make_branchen_golden", ROOT / "pc/tools/make_branchen_golden.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


TOOL = _tool()


def test_golden_is_current():
    """Die Datei entspricht dem Code (sonst: cd pc && python3 tools/make_branchen_golden.py)."""
    fresh = json.loads(json.dumps(TOOL.golden(), ensure_ascii=False))
    for key in GOLDEN:
        assert fresh[key] == GOLDEN[key], key


def test_holidays_and_easter_known_dates():
    assert B.easter(2026) == date(2026, 4, 5)
    assert B.easter(2027) == date(2027, 3, 28)
    assert B.easter(2030) == date(2030, 4, 21)
    h = B.holidays(2027)
    assert h[date(2027, 3, 26)] == "Karfreitag" and h[date(2027, 5, 6)] == "Christi Himmelfahrt"
    assert h[date(2027, 5, 17)] == "Pfingstmontag"


def test_period_rules_bgb():
    # § 188 Abs. 2: Wochenfrist endet am gleichen Wochentag; § 188 Abs. 3: Monatsletzter
    assert B.add_period(date(2026, 11, 23), 1, "wochen") == date(2026, 11, 30)
    assert B.add_period(date(2026, 1, 31), 1, "monate") == date(2026, 2, 28)
    assert B.add_period(date(2028, 1, 31), 1, "monate") == date(2028, 2, 29)
    assert B.add_period(date(2026, 12, 23), 3, "tage") == date(2026, 12, 26)


def test_court_deadline_shifts_to_next_workday():
    regel = next(r for r in B.REGELN if r.id == "versaeumnisurteil")
    # Zustellung Sa 12.12.2026 → Ende Sa 26.12.2026 (2. Weihnachtstag) → So → Mo 28.12.
    end, safe, note = B.compute(regel, date(2026, 12, 12))
    assert end == date(2026, 12, 28) and safe == end and "2. Weihnachtstag" in note


def test_mav_deadline_is_never_moved_later():
    regel = next(r for r in B.REGELN if r.id == "betrvg_99")
    # Unterrichtung Sa 28.11.2026 → Ende Sa 05.12.: vorsorglich Fr 04.12., Fristende bleibt
    end, safe, note = B.compute(regel, date(2026, 11, 28))
    assert end == date(2026, 12, 5) and safe == date(2026, 12, 4) and "vorsorglich" in note
    # Karfreitag 2027 (26.03.) als Fristende → Do 25.03.
    end, safe, _ = B.compute(regel, date(2027, 3, 19))
    assert end == date(2027, 3, 26) and safe == date(2027, 3, 25)


def test_negated_and_done_matters_do_not_start_deadlines():
    m = TOOL.br_meeting()
    ids = [f.regel.id for f in B.fristen(m, "MITBESTIMMUNG", "BetrVG", date(2026, 11, 23))[0]]
    assert "betrvg_102a" not in ids          # „steht diesmal nicht an“
    assert ids == ["betrvg_99", "betrvg_102"]
    r = [f.regel.id for f in B.fristen(TOOL.recht_meeting(), "RECHT", "", date(2026, 11, 23))[0]]
    assert "klage_bescheid" not in r and "mahnbescheid" not in r   # „kein Widerspruchsbescheid“, „erledigt“


def test_mvg_probezeit_distinction():
    m = TOOL.mav_meeting()
    m.segments = [Segment(0, 0, 5, "Die ordentliche Kündigung von Herrn Weber nach der Probezeit liegt vor.")]
    assert [f.regel.id for f in B.fristen(m, "MITBESTIMMUNG", "MVG-EKD")[0]] == ["mvg_42"]
    m.segments = [Segment(0, 0, 5, "Frau Roth soll noch in der Probezeit gekündigt werden.")]
    assert [f.regel.id for f in B.fristen(m, "MITBESTIMMUNG", "MVG-EKD")[0]] == ["mvg_46"]


def test_law_detection():
    assert B.detect_law(TOOL.mav_meeting()) == "MVG-EKD"
    assert B.detect_law(TOOL.br_meeting()) == "BetrVG"
    assert B.detect_law(TOOL.pflege_meeting()) == ""


def test_risks_respect_negation_and_person():
    m = TOOL.pflege_meeting()
    items = B.risikohinweise(m)
    pairs = {(p, r.id) for p, r, _, _ in items}
    assert ("Frau Kaiser", "sturz") not in pairs            # „nicht gestürzt“
    assert ("Herr Yilmaz", "haut") not in pairs             # „keine Rötung“
    assert ("Herr Yilmaz", "sturz") in pairs and ("Herr Yilmaz", "medikation") in pairs
    assert not any(r.id == "vital" and p == "Herr Yilmaz" and "Fieber" in s for p, r, _, s in items)
    assert "Frau Kaiser" not in B.risikohinweise_text(m, "Herr Yilmaz")


def test_icd_only_mentioned_not_negated_not_family():
    codes = [c for c, *_ in B.icd_vorschlaege(TOOL.medizin_meeting())]
    assert codes == ["E11", "I10", "J18", "G47", "I21", "M54"]
    assert "F32" not in codes and "G20" not in codes and "E14" not in codes


def test_generate_rule_kinds_without_llm_and_tasks_roundtrip():
    class NoLlm:
        context_size = 8192

        def complete(self, *a, **k):
            raise AssertionError("kein Sprachmodell erwartet")

    m = TOOL.mav_meeting()
    v = V.generate(m, V.VersionRequest("fristen", "MAVO", ""), NoLlm())
    assert v.model == "" and v.tasks and all(t.edited for t in v.tasks)
    assert V.label(v) == "Fristen (MAVO)"
    back = version_from_json(json.loads(json.dumps(version_to_json(v))))
    assert [t.due for t in back.tasks] == [t.due for t in v.tasks]
    for kind in ("risikohinweise", "icd_vorschlaege", "beschlusspruefung"):
        assert V.generate(m, V.VersionRequest(kind, "", ""), NoLlm()).text


def test_llm_kind_is_grounded_and_marked():
    class Llm:
        context_size = 8192

        def complete(self, system, user, max_tokens, temperature, grammar, progress):
            return "## Warum waren Sie bei uns?\n- Sie haben Bluthochdruck.\n- Frau Müller bekommt 50 mg Metoprolol."

    m = TOOL.medizin_meeting()
    v = V.generate(m, V.VersionRequest("patientenbrief", "Herr Yilmaz", ""), Llm())
    assert v.text.startswith(V.ARZTBRIEF_MARK)
    assert "Metoprolol" not in v.text and "Bluthochdruck" in v.text


def test_new_kinds_have_prompts_tokens_labels():
    for k in V.BRANCH_LLM_KINDS:
        assert k in V.PROMPTS and k in V.MAX_TOKENS and V.label(MeetingVersion("x", k)) != k
    for k in V.RULE_KINDS:
        assert V.label(MeetingVersion("x", k)) != k
    assert set(B.ALL_KINDS) <= set(V.KINDS)
