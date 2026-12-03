"""Ordnung der Liste (Schlagworte, Filter) und Einwilligungs-Vermerk: Datenformat wie die App, Export, Filter."""
import re
from pathlib import Path

from pkpc import export
from pkpc.model import (Meeting, MeetingConsent, Speaker, TaskItem, clean_tags, matches_filter, meeting_from_json, meeting_to_json,
                        people_of)

ROOT = Path(__file__).resolve().parents[2]
DAY = 86_400_000


def test_json_roundtrip_and_backward_compatible():
    m = Meeting(id="k1", title="T", created_at=1, tags=["Fall Müller", "Team"], consent_noted=True,
                participants=["Anna Schmidt"])
    j = meeting_to_json(m)
    assert j["tags"] == ["Fall Müller", "Team"] and j["consentNoted"] is True and j["participants"] == ["Anna Schmidt"]
    back = meeting_from_json(j)
    assert back.tags == ["Fall Müller", "Team"] and back.consent_noted and back.participants == ["Anna Schmidt"]
    # alte Dateien ohne die neuen Felder
    old = meeting_from_json({"id": "k2", "title": "Alt", "createdAt": 5})
    assert old.tags == [] and old.consent_noted is False and old.participants == []


def test_consent_sentence_as_note_identical_to_app_and_recorded_consent_wins():
    kt = (ROOT / "app/src/main/java/de/protokollki/export/ExportContent.kt").read_text("utf-8")
    assert re.search(r'const val CONSENT_SENTENCE = "([^"]+)"', kt).group(1) == export.CONSENT_SENTENCE
    m = Meeting(id="k3", title="Teamsitzung", created_at=1_700_000_000_000, consent_noted=True)
    blocks = export.build_blocks(m)
    assert [b.text for b in blocks if b.kind == "vermerk"] == [export.CONSENT_SENTENCE]
    assert export.CONSENT_SENTENCE not in [b.text for b in export.build_blocks(m.copy(consent_noted=False))]
    en = export.build_blocks(m.copy(language="en"))
    assert "All attendees were informed about the recording." in [b.text for b in en]
    # erfasste Einwilligung ersetzt den Hinweis-Vermerk: nur ein Vermerk, nichts doppelt
    c = m.copy(consent=MeetingConsent(method="abgehakt", participants=["Anna"]))
    notes = [b.text for b in export.build_blocks(c) if b.kind == "vermerk"]
    assert len(notes) == 1 and notes[0].startswith("Einwilligung der Anwesenden eingeholt")


def test_clean_tags():
    assert clean_tags(["#Team, team", " Fall  Müller ;Projekt X", ""]) == ["Team", "Fall Müller", "Projekt X"]


def test_people_of_skips_default_names_and_open():
    m = Meeting(id="k4", title="", created_at=1, participants=["Anna Schmidt"],
                speakers=[Speaker(0, "Person 1"), Speaker(1, "Ben Wagner")],
                tasks=[TaskItem("A", "anna schmidt"), TaskItem("B", "offen"), TaskItem("C", "Frau Becker")])
    assert people_of(m) == ["Anna Schmidt", "Ben Wagner", "Frau Becker"]


def test_filter():
    now = 100 * DAY
    a = Meeting(id="a", title="A", created_at=now - 2 * DAY, tags=["Team"], template="DIENSTBESPRECHUNG",
                tasks=[TaskItem("x", "Ben", done=False)])
    b = Meeting(id="b", title="B", created_at=now - 40 * DAY, tags=["Fall"], tasks=[TaskItem("y", "Anna", done=True)])
    assert matches_filter(a, tag="team") and not matches_filter(b, tag="team")
    assert matches_filter(a, template="DIENSTBESPRECHUNG") and not matches_filter(b, template="DIENSTBESPRECHUNG")
    assert matches_filter(b, person="anna") and not matches_filter(a, person="anna")
    assert matches_filter(a, period="MONTH", now_ms=now) and not matches_filter(b, period="MONTH", now_ms=now)
    assert matches_filter(a, open_tasks=True) and not matches_filter(b, open_tasks=True)
    assert matches_filter(b)
