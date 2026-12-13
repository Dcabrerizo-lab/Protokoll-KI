"""M6 (Laienprüfung 13.12., P2026-12-68): am PC gab es keine Suche über die Besprechungen, nur Filter. Jetzt Volltextsuche
in Titel, Protokoll, Aufgaben, Notizen und Transkript; alle Wörter müssen vorkommen, Umlaute und Großschreibung egal."""
import json
import threading
import urllib.request
from http.server import ThreadingHTTPServer

from pkpc import suche
from pkpc.model import Meeting, MeetingNote, Segment, Summary, TaskItem, Topic


def _m(mid, title, at, **kw):
    return Meeting(id=mid, title=title, created_at=at, **kw)


def test_p68_volltext_ueber_alle_bereiche():
    ms = [
        _m("a", "Teamsitzung Nord", 1, segments=[Segment(0, 0, 3, "Der Dienstplan für Januar ist fertig.")]),
        _m("b", "Vorstand", 2, summary=Summary("Kurz.", [Topic("Sommerfest", ["Getränke über den Förderverein."])]),
           tasks=[TaskItem("Angebote einholen", "Herr Brandt")]),
        _m("c", "Übergabe", 3, notes=[MeetingNote(text="Frau Meier braucht neue Hörgeräte")]),
    ]
    assert [h["id"] for h in suche.search(ms, "dienstplan")] == ["a"]
    assert suche.search(ms, "dienstplan")[0]["where"] == "Transkript"
    assert [h["id"] for h in suche.search(ms, "foerderverein getraenke")] == ["b"]   # Umlaut-Schreibweise egal
    assert [h["id"] for h in suche.search(ms, "Brandt")] == ["b"]                    # Zuständige gehören dazu
    assert [h["id"] for h in suche.search(ms, "hörgeräte")] == ["c"]
    assert suche.search(ms, "dienstplan sommerfest") == []                           # alle Wörter müssen passen
    assert suche.search(ms, "a") == []                                               # zu kurz


def test_p68_titeltreffer_zuerst_dann_neueste():
    ms = [_m("x", "Alt", 1, segments=[Segment(0, 0, 1, "Budget besprochen")]),
          _m("y", "Neu", 5, segments=[Segment(0, 0, 1, "Budget besprochen")]),
          _m("z", "Budget 2027", 2)]
    assert [h["id"] for h in suche.search(ms, "budget")] == ["z", "y", "x"]


def test_p68_api_suche(tmp_path, monkeypatch):
    monkeypatch.setenv("PK_DATA_DIR", str(tmp_path / "data"))
    monkeypatch.setenv("PK_OUTPUT_DIR", str(tmp_path / "docs"))
    monkeypatch.setenv("PK_MODELS_DIR", str(tmp_path / "models"))
    monkeypatch.setenv("PK_NO_MEETING_DETECT", "1")
    from pkpc import server
    app = server.App()
    app.proc.enqueue = lambda *a, **k: None
    m = app.lib.create("Fallbesprechung", status="DONE")
    app.lib.save(m.copy(segments=[Segment(0, 0, 2, "Hilfeplan bis Freitag")]))
    srv = ThreadingHTTPServer(("127.0.0.1", 0), server.make_handler(app))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        base = f"http://127.0.0.1:{srv.server_address[1]}"
        req = urllib.request.Request(base + "/api/search?q=hilfeplan", headers={"X-Token": app.token})
        hits = json.loads(urllib.request.urlopen(req).read())["hits"]
        assert [h["id"] for h in hits] == [m.id]
        try:   # ohne Kennung kein Zugriff
            urllib.request.urlopen(base + "/api/search?q=hilfeplan")
            raise AssertionError("ohne Token erreichbar")
        except urllib.error.HTTPError as e:
            assert e.code == 403
    finally:
        srv.shutdown()
        if hasattr(app.retention, "stop"):
            app.retention.stop()
