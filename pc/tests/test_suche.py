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


def test_p87_ausschnitt_zeigt_die_richtige_stelle():
    """P2026-12-87 (Fable K12): Die Position aus dem umgeformten Text (ä→ae, Leerraum zusammengezogen) wurde direkt im
    Original benutzt. Bei vielen Umlauten oder Leerzeilen davor zeigte der Ausschnitt eine falsche Stelle."""
    text = ("Überörtliche Größenänderungen für Bühnen und Fußgängerübergänge. " * 6) + "\n\n\n\n" * 30 \
        + "Am Ende steht der Zielbegriff Hilfeplangespräch im Satz."
    snip = suche._snippet(text, suche._norm("Hilfeplangespräch"))
    assert "Hilfeplangespräch" in snip, snip
    assert "\n" not in snip
    ms = [_m("a", "Umlaute", 1, segments=[Segment(0, 0, 3, text)])]
    hit = suche.search(ms, "hilfeplangespraech")[0]
    assert "Hilfeplangespräch" in hit["snippet"]
    # kurze Texte bleiben ganz, Leerzeilen werden zu einem Leerzeichen
    assert suche._snippet("Erste Zeile\n\n\nzweite", "zweite") == "Erste Zeile zweite"


def test_p88_mehr_treffer_als_angezeigt_wird_gemeldet():
    """P2026-12-88 (Fable K13): höchstens 50 Treffer, der Rest fehlte ohne Hinweis. Jetzt Gesamtzahl für den Hinweis
    „Weitere Treffer gefunden“; die Oberfläche sucht neu, wenn eine Besprechung fertig wird."""
    ms = [_m(f"m{i}", f"Sitzung {i}", i, segments=[Segment(0, 0, 1, "Budget besprochen")]) for i in range(60)]
    hits, total = suche.search_all(ms, "budget")
    assert len(hits) == 50 and total == 60
    assert len(suche.search(ms, "budget")) == 50
    from pathlib import Path
    ui = (Path(__file__).resolve().parents[1] / "pkpc/ui/index.html").read_text("utf-8")
    assert "Weitere Treffer gefunden" in ui and "refreshSearchIfChanged()" in ui
