"""Markierte Stellen („Markieren“ während der Aufnahme): Datenmodell, Austauschformat und Prompt."""
import json

from pkpc import generator as g, package
from pkpc.model import Meeting, Segment, Speaker, highlighted_segments, meeting_from_json, meeting_to_json


class RecordingModel:
    context_size = 8192

    def __init__(self):
        self.calls = []

    def count_tokens(self, text):
        return len(text) // 4 + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append(user)
        return ('{"zusammenfassung":"Z.","themen":[{"titel":"Budget","punkte":["[MARKIERT] Budget steigt. [1]"]}],'
                '"beschluesse":[],"offene_punkte":[],"aufgaben":[],"erledigte_aufgaben":[],"sensible_daten":[]}')


SEGS = [Segment(0, 0.0, 4.0, "Guten Morgen zusammen."),
        Segment(1, 5.0, 9.0, "Das Budget steigt um zehn Prozent."),
        Segment(0, 30.0, 35.0, "Dann zum nächsten Punkt.")]
SPK = [Speaker(0, "Anna"), Speaker(1, "Ben")]


def test_highlight_maps_to_segment():
    assert highlighted_segments(SEGS, [6.0]) == {1}
    assert highlighted_segments(SEGS, [15.0]) == {1}       # in der Pause: Beitrag davor
    assert highlighted_segments(SEGS, [28.0]) == {2}       # weit nach dem letzten, kurz vor dem nächsten
    assert highlighted_segments(SEGS, [22.0]) == set()
    assert highlighted_segments(SEGS, []) == set()


def test_json_roundtrip_and_backward_compatible():
    m = Meeting(id="x1", title="T", created_at=1, segments=SEGS, highlights=[6.5, 90.25])
    j = meeting_to_json(m)
    assert j["highlights"] == [6.5, 90.25]
    back = meeting_from_json(json.loads(json.dumps(j)))
    assert back.highlights == [6.5, 90.25]
    old = dict(j)
    del old["highlights"]
    assert meeting_from_json(old).highlights == []


def test_package_keeps_highlights(tmp_path):
    m = Meeting(id="m1", title="B", created_at=1, highlights=[12.5])
    f = package.write(tmp_path / "x.protokoll", package.Package(m), None)
    assert package.read(f, None).meeting.highlights == [12.5]


def test_prompt_marks_lines_and_adds_rule():
    model = RecordingModel()
    res = g.ProtocolGenerator(model).generate("T", 1795392000000, SEGS, SPK, True, highlights=[6.0])
    prompt = model.calls[0]
    assert "[1] [MARKIERT] Ben: Das Budget steigt" in prompt
    assert "[0] Anna: Guten Morgen" in prompt
    assert g.HIGHLIGHT_RULE in prompt
    # Kennzeichnung aus der Modellantwort wird entfernt
    assert res.summary.topics[0].points == ["Budget steigt."]


def test_prompt_without_highlights_unchanged():
    a, b = RecordingModel(), RecordingModel()
    g.ProtocolGenerator(a).generate("T", 1795392000000, SEGS, SPK, True)
    g.ProtocolGenerator(b).generate("T", 1795392000000, SEGS, SPK, True, highlights=[])
    assert a.calls[0] == b.calls[0]
    assert "MARKIERT" not in a.calls[0]
    assert g.extra_rules(False, False) == g.extra_rules(False, False, "ALLGEMEIN", False)


def test_prompt_nennt_teilnehmerliste_wie_app():
    from pkpc import vocabulary
    a, b = RecordingModel(), RecordingModel()
    g.ProtocolGenerator(a).generate("T", 1795392000000, SEGS, SPK, True, participants=["Frau Becker", " ", "Herr Wagner"])
    assert "Teilnehmende laut Einladung: Frau Becker, Herr Wagner" in a.calls[0]
    g.ProtocolGenerator(b).generate("T", 1795392000000, SEGS, SPK, True)
    assert "laut Einladung" not in b.calls[0]
    assert vocabulary.participant_terms(["Frau Dr. Anna Becker", "Herr Brandt", "Prof. Thiel"]) == \
        ["Anna Becker", "Becker", "Brandt", "Thiel"]
