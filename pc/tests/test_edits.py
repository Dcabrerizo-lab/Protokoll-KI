"""Bearbeiten von Hand (pkpc/edits.py): gleiche Ergebnisse wie die App (data/ManualEdit.kt)."""
import json
from pathlib import Path

import pytest

from pkpc import edits
from pkpc.model import meeting_from_json, meeting_to_json

ROOT = Path(__file__).resolve().parents[2]
FAELLE = json.loads((ROOT / "app/src/test/resources/bearbeiten_faelle.json").read_text("utf-8"))
BASE = meeting_from_json(FAELLE["meeting"])


def _run(f):
    if f["op"] == "replace":
        return edits.replace_all(BASE, f["find"], f["repl"], f["wholeWord"])
    if f["op"] == "split":
        return edits.split_segment(BASE, f["index"], f["text"], f["pos"], f["speaker"])
    if f["op"] == "merge":
        return edits.merge_with_previous(BASE, f["index"])
    return edits.edit_segment_text(BASE, f["index"], f["text"])


@pytest.mark.parametrize("f", FAELLE["faelle"], ids=[f["name"] for f in FAELLE["faelle"]])
def test_gemeinsame_faelle(f):
    j = meeting_to_json(_run(f))
    for k, v in f["expect"].items():
        assert j[k] == v, k
    if "count" in f:
        assert list(edits.count(BASE, f["find"], f["repl"], f["wholeWord"])) == f["count"]


def test_neu_erstellen_behaelt_handaenderungen():
    k = FAELLE["neuErstellen"]
    old = meeting_from_json(k["old"])
    new = meeting_from_json(FAELLE["meeting"] | k["new"])
    s, t = edits.keep_edited(old, new.summary, new.tasks)
    j = meeting_to_json(new.copy(summary=s, tasks=t))
    assert j["summary"] == k["expect"]["summary"]
    assert j["tasks"] == k["expect"]["tasks"]
    # ohne Handänderungen bleibt das neue Protokoll unverändert
    s2, t2 = edits.keep_edited(BASE, new.summary, new.tasks)
    assert s2 == new.summary and t2 == new.tasks
    assert edits.has_protocol_edits(old) and not edits.has_protocol_edits(edits.clear_protocol_edits(old))


def test_json_abwaertskompatibel():
    # alte Dateien ohne Merker lesen sich ohne Fehler, ungeänderte Daten erzeugen keine neuen Felder
    j = meeting_to_json(BASE)
    assert "e" not in j["segments"][0] and "edited" not in j["tasks"][0] and "overviewEdited" not in j["summary"]
    m = edits.split_segment(BASE, 0, BASE.segments[0].text, 13, None)
    back = meeting_from_json(json.loads(json.dumps(meeting_to_json(m))))
    assert back.segments[0].edited and back.segments[1].edited and not back.segments[2].edited
    t = edits.set_task(BASE, "Neu", "Anna", "05.01.2027")
    back = meeting_from_json(meeting_to_json(t))
    assert back.tasks[-1].edited and back.tasks[-1].owner == "Anna"


def test_aufgaben_bearbeiten():
    m = edits.set_task(BASE, "Frau Maier anrufen", "Anna", "offen", True, "t2")
    assert m.tasks[1].done and not m.tasks[1].edited      # nur abgehakt: kein Inhalt geändert
    m = edits.set_task(m, "Frau Maier zurückrufen", "Ben", "12.01.2027", True, "t2")
    assert m.tasks[1].edited and m.tasks[1].owner == "Ben"
    assert edits.set_task(m, "  ", task_id="t2").tasks == [m.tasks[0], m.tasks[2]]


def test_split_point_und_zeit():
    assert edits.split_point("Hallo Welt", 8) == 6
    assert edits.split_point("Hallo Welt", 5) == 5
    assert not edits.can_split("Hallo", 0) and edits.can_split("Hallo Welt", 6)
    assert edits.split_time(10.0, 20.0, 1, 3) == 12.5
    assert edits.split_time(5.0, 5.0, 1, 1) == 5.0


def test_server_bearbeiten(tmp_path, monkeypatch):
    """Weboberfläche: Text, Ersetzen (mit Wörterbuch), Teilen, Aufgaben und Rückgängig über update_meeting."""
    from pkpc import server

    class Lib:
        def __init__(self):
            self.m = BASE

        def update(self, mid, ch):
            self.m = ch(self.m)
            return self.m

        def get(self, mid):
            return self.m

    class Settings:
        class value:
            vocabulary = ["Alt"]

        @classmethod
        def update(cls, **kw):
            cls.value.vocabulary = kw["vocabulary"]

    app = server.App.__new__(server.App)
    app.lib, app.settings = Lib(), Settings
    app.proc = type("P", (), {"write_outputs": lambda self, m: None})()
    app.update_meeting("m1", {"segmentText": {"index": 0, "text": "Hallo zusammen."}})
    assert app.lib.m.segments[0].text == "Hallo zusammen." and app.lib.m.segments[0].edited
    assert app.replace_count("m1", {"find": "maier", "repl": "Meier"}) == {"transcript": 1, "protocol": 3}
    snap = meeting_to_json(app.lib.m)
    app.update_meeting("m1", {"replace": {"find": "maier", "repl": "Meier", "vocabulary": True}})
    assert "Meier" in Settings.value.vocabulary and "Frau Meier" in app.lib.m.segments[2].text
    app.update_meeting("m1", {"split": {"index": 1, "text": app.lib.m.segments[1].text, "pos": 40, "speaker": 1}})
    assert len(app.lib.m.segments) == 5
    app.update_meeting("m1", {"task": {"id": "", "text": "Eigene Aufgabe", "owner": "Cem", "due": "03.02.2027"}})
    assert app.lib.m.tasks[-1].text == "Eigene Aufgabe" and app.lib.m.tasks[-1].edited
    app.update_meeting("m1", {"restore": {k: snap[k] for k in ("segments", "speakers", "summary", "tasks", "followUps")}})
    assert len(app.lib.m.segments) == 4 and app.lib.m.segments[2].text == BASE.segments[2].text
    assert len(app.lib.m.tasks) == 3
