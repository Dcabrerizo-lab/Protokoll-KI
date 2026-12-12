"""Aufgaben-Nachbearbeitung wie in der App (ProtocolGenerator.kt): übersehene Zusagen ergänzen, Fristen nur aus dem
Gespräch, Sprecherpräfix entfernen, Ein-Wort-Aufgaben verwerfen. Gleiche Fälle prüfen App (TaskRulesParityTest) und
iPhone (ParityTests.testTaskRules): app/src/test/resources/aufgaben_paritaet.json."""
import json
import sys
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pc"))
sys.path.insert(0, str(ROOT / "pc" / "tools"))

from pkpc import generator as G  # noqa: E402
from pkpc import transkriptregeln as TR  # noqa: E402
from pkpc.model import Segment, TaskItem  # noqa: E402

GOLDEN_TEXT = (ROOT / "app/src/test/resources/aufgaben_paritaet.json").read_text("utf-8")
GOLDEN = json.loads(GOLDEN_TEXT)
MONTAG = date(2026, 11, 23)


def seg(s, t):
    return Segment(s, 0.0, 1.0, t)


def test_golden_aktuell_und_fuer_iphone_gleich():
    import make_aufgaben_golden
    assert make_aufgaben_golden.golden() == GOLDEN
    assert (ROOT / "ios/Core/Tests/ProtokollCoreTests/Fixtures/aufgaben_paritaet.json").read_text("utf-8") == GOLDEN_TEXT


def test_sprecherpraefix_wird_entfernt():
    raw = '{"aufgaben":[{"aufgabe":"Frau Dr. Kaiser: elternbrief schreiben [0]","verantwortlich":"x","frist":"offen"},' \
          '{"aufgabe":"Person 2: Dienstplan aushängen","verantwortlich":"x","frist":"offen"}]}'
    assert [t.text for t in G.parse_tasks(raw, 1)] == ["Elternbrief schreiben", "Dienstplan aushängen"]


def test_ein_wort_und_ablauf_sind_keine_aufgaben():
    assert not G.keep_task("Verschiedenes")
    assert not G.keep_task("  Budget ")
    assert not G.keep_task("Eröffnen der Sitzung")
    assert not G.keep_task("Insulintherapie - Basalinsulin abends")
    assert G.keep_task("Angebote einholen")


def test_frist_nur_aus_dem_gespraech():
    segs = [seg(0, "Den Dienstplan hänge ich aus."), seg(1, "Gut.")]
    t = TaskItem("Dienstplan aushängen", due="Ende Januar", ref=0)
    assert G.check_due(t, segs, MONTAG) == "offen"
    segs = [seg(0, "Frau Kaiser, schreiben Sie bitte den Elternbrief bis zum zwanzigsten Dezember.")]
    assert G.check_due(TaskItem("Elternbrief schreiben", ref=0), segs, MONTAG) == "zum 20. Dezember"
    assert G.check_due(TaskItem("Elternbrief schreiben", due="gestern", ref=0), segs, MONTAG) == "zum 20. Dezember"


def test_vergessene_zusage_wird_aufgabe():
    segs = [seg(0, "Herr Wolf, können Sie bitte bis Freitag drei Angebote einholen?"), seg(1, "Ja, mache ich."),
            seg(2, "Ich kümmere mich um die Raumbuchung für den Workshop.")]
    tasks, pending = G.nachbearbeiten([TaskItem("Angebote einholen", "Herr Wolf", "Freitag", ref=0)], segs, MONTAG)
    assert pending
    assert [(t.text, t.due, t.ref) for t in tasks] == [
        ("Angebote einholen", "Fr., 27.11.2026", 0),
        ("Sich um die Raumbuchung für den Workshop kümmern", "offen", 2)]


def test_satzformen():
    assert TR.phrase_task("Können Sie den Dienstplan bis Mittwoch aushängen?") == "Den Dienstplan bis Mittwoch aushängen"
    assert TR.phrase_task("Ich melde beide beim Sprachkurs an.") == "Beide beim Sprachkurs anmelden"
    assert TR.phrase_task("Frau Wolf fordert eine Folgeverordnung an") == "Eine Folgeverordnung anfordern"
    assert [c.sentence for c in TR.commitments([seg(0, "Frau Wolf fordert die Verordnung an und bestellt Material.")])] \
        == ["Frau Wolf fordert die Verordnung an", "Frau Wolf bestellt Material."]
