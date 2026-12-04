"""Anbindungen am PC ohne Hausserver: standardmäßig aus, Einrichten über /anbindungen (nur mit Programm-Schlüssel),
Teilen einer Besprechung aus der Bibliothek an einen (nachgebauten) Webhook, Oberfläche lädt den Dialog."""
import json
import threading
import time
import urllib.request
from http.server import ThreadingHTTPServer

import pytest

from mock_dienste import Dienste
from pkpc import core, pcanbindung
from test_hausserver_anbindungen import meeting


@pytest.fixture()
def web(tmp_path, monkeypatch):
    from pkpc import server
    monkeypatch.setattr(pcanbindung, "_pc", pcanbindung.PcHaus(tmp_path / "anb"))
    pcanbindung._pc.connect.sharer.sleep = lambda s: None
    app = server.App.__new__(server.App)
    app.settings = core.SettingsStore(tmp_path)
    app.lib = core.Library(tmp_path)
    app.docs = tmp_path / "docs"
    app.proc = core.Processor(app.lib, app.settings, app.docs)
    app.retention = core.Retention(app.lib, app.settings, tmp_path)
    app.token = "tok"
    app.lib.save(meeting())
    srv = ThreadingHTTPServer(("127.0.0.1", 0), server.make_handler(app))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{srv.server_address[1]}"

    def call(path, body=None, token="tok", raw=False):
        req = urllib.request.Request(base + path, data=None if body is None else json.dumps(body).encode(),
                                     headers={"X-Token": token, "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req) as r:
                data = r.read()
                return r.status, data.decode() if raw else json.loads(data)
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read() or b"{}")
    yield app, call
    srv.shutdown()


def test_pc_share_off_by_default_then_webhook(web):
    app, call = web
    d = Dienste()
    try:
        st, t = call("/api/connect/targets")
        assert st == 200 and t["enabled"] is False and t["targets"] == []
        assert call("/api/connect/share", {"meetingId": "m-77", "targets": ["x"], "confirmed": True})[0] == 403
        assert call("/admin/connect/state", token="falsch")[0] == 403
        st, s = call("/admin/connect/target", {"kind": "webhook", "label": "Ablage", "enabled": True,
                                               "maxLevel": "ergebnis", "secrets": {"url": d.url + "/hook/pc"}})
        assert st == 200 and "bot" not in s
        call("/admin/connect/global", {"enabled": True})
        st, t = call("/api/connect/targets")
        tid = t["targets"][0]["id"]
        st, r = call("/api/connect/share", {"meetingId": "m-77", "targets": [tid], "level": "ergebnis",
                                            "confirmed": True})
        assert st == 202
        for _ in range(100):
            if r["done"]:
                break
            time.sleep(0.05)
            r = call(f"/api/connect/share/{r['shareId']}")[1]
        assert r["results"][0]["status"] == "ok", r
        p = json.loads(d.of("/hook/pc")[0]["raw"])
        assert p["meeting"]["title"] == "Teamsitzung Wohngruppe 3" and p["sharedBy"] == "PC"
        assert "transcript" not in p
        assert call("/api/connect/share", {"meetingId": "unbekannt", "targets": [tid], "confirmed": True})[0] == 404
    finally:
        d.close()


def test_pc_pages_load(web):
    app, call = web
    st, page = call("/anbindungen?t=tok", raw=True)
    assert st == 200 and "Anbindungen erlauben" in page and '<section id="bot">' not in page
    st, js = call("/anbindung.js?t=tok", raw=True)
    assert st == 200 and "async function shareServices" in js
    from pkpc import server
    html = (server.Path(server.__file__).parent / "ui" / "index.html").read_text("utf-8")
    assert "/anbindung.js?t=__TOKEN__" in html and "shareServices(M.id)" in html
