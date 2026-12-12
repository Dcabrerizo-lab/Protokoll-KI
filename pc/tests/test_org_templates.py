"""Vorlagen der Einrichtung: Format-Erweiterung, Verwaltung am Hausserver, Abgleich, Aufträge damit."""
import http.client
import json
import ssl
import threading
import time
import urllib.parse

import pytest

from pkpc import catalog, hausclient, hausserver, package, templates as tpl
from pkpc.model import Meeting, Summary

from test_hausserver import paired  # noqa: F401  (Hilfsfunktion)


# ------------------------------------------------------------------ Format

def test_default_fields_are_not_written_old_json_unchanged():
    old = {"id": "eigen-1", "name": "Team", "description": "", "documentTitle": "",
           "sections": [{"title": "A", "hint": ""}], "signatures": [], "showParticipants": True,
           "branche": None, "keywords": [], "base": "ALLGEMEIN"}
    t = tpl.from_json(old)
    assert (t.origin, t.locked, t.updated_at, t.org_name) == ("user", False, 0, "")
    assert tpl.to_json(t) == old                       # byte-gleich: keine neuen Schlüssel
    assert list(tpl.to_json(t)) == list(old)


def test_org_fields_roundtrip_and_sanitised():
    t = tpl.CustomTemplate("org-1", "Übergabe", sections=[tpl.Section("A")], origin="org", locked=True,
                           updated_at=1764590000123, org_name="Puckenhof")
    o = tpl.to_json(t)
    assert list(o)[-4:] == ["origin", "locked", "updatedAt", "orgName"]   # neue Felder am Ende
    assert tpl.from_json(json.loads(json.dumps(o))) == t
    bad = {**o, "origin": "hacker", "locked": "ja", "updatedAt": "x"}
    b = tpl.from_json(bad)
    assert (b.origin, b.locked, b.updated_at) == ("user", False, 0)


def test_package_carries_org_fields(tmp_path):
    t = tpl.CustomTemplate("org-1", "Übergabe", sections=[tpl.Section("A")], origin="org", locked=True,
                           updated_at=5, org_name="Haus")
    m = Meeting(id="m", title="x", created_at=1, audio_file="", custom_template_id="org-1")
    f = package.write(tmp_path / "a.protokoll", package.Package(m, templates=[t]), None)
    assert package.templates_of(f) == [t]
    assert package.read(f, None).templates == [t]


# ------------------------------------------------------------------ Prüfen und Bereinigen

def test_clean_org_template_rules():
    t = hausserver.clean_org_template({
        "name": ' Übergabe "Nord":\n', "description": "Je\nBewohner", "documentTitle": 'Protokoll "X"',
        "sections": [{"title": 'Für den "nächsten" Dienst:', "hint": "Was\n zu tun ist"}, {"title": "  "},
                     "Termine\\Fristen"],
        "signatures": "Leitung\n\n PDL ", "base": "UEBERGABE", "branche": "PFLEGE", "showParticipants": False,
    }, "org-x", 7, "Haus")
    assert t.name == "Übergabe 'Nord'"
    assert [s.title for s in t.sections] == ["Für den 'nächsten' Dienst", "Termine/Fristen"]
    assert t.sections[0].hint == "Was zu tun ist"
    assert t.signatures == ["Leitung", "PDL"] and t.base == "UEBERGABE" and t.branche == "PFLEGE"
    assert t.document_title == "Protokoll 'X'" and t.description == "Je Bewohner"
    assert (t.origin, t.locked, t.updated_at, t.org_name, t.show_participants) == ("org", True, 7, "Haus", False)


@pytest.mark.parametrize("bad, msg", [
    ({"sections": [{"title": "A"}]}, "Name"),
    ({"name": "X", "sections": [{"title": " "}]}, "Abschnitt"),
    ({"name": "X", "sections": [{"title": f"S{i}"} for i in range(31)]}, "30"),
])
def test_clean_org_template_rejects(bad, msg):
    with pytest.raises(ValueError, match=msg):
        hausserver.clean_org_template(bad, "org-x", 1)


def test_unknown_base_and_branche_fall_back():
    t = hausserver.clean_org_template({"name": "X", "sections": ["A"], "base": "GIBTSNICHT", "branche": "NIX"},
                                      "org-x", 1)
    assert t.base == "ALLGEMEIN" and t.branche is None


# ------------------------------------------------------------------ Server

class RecordingProcessor:
    """Ersetzt die KI und merkt sich, mit welcher Vorlage ausgewertet wurde (wie core.Processor)."""
    used: dict = {}

    def __init__(self, lib, settings):
        self.lib, self.queued, self.current = lib, set(), None

    def enqueue(self, mid, summary_only=False):
        self.queued.add(mid)
        self.lib.update(mid, lambda m: m.copy(status="QUEUED"))

        def work():
            time.sleep(0.2)
            m = self.lib.get(mid)
            c = self.lib.custom_template(m)
            RecordingProcessor.used[mid] = c
            self.lib.update(mid, lambda m: m.copy(status="DONE", summary=Summary(overview="ok")))
            self.queued.discard(mid)
        threading.Thread(target=work, daemon=True).start()

    def cancel(self):
        pass


@pytest.fixture()
def server(tmp_path, monkeypatch):
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    monkeypatch.setenv("PK_WORK_IN_RAM", "0")
    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), RecordingProcessor)
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    yield haus, f"https://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()


def admin(url, haus, path, body=None, key=None):
    u = urllib.parse.urlparse(url)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
    c = http.client.HTTPSConnection(u.hostname, u.port, context=ctx, timeout=10)
    k = key if key is not None else haus.cfg.data["adminKey"]
    if body is None:
        c.request("GET", path, headers={"X-Admin-Key": k})
    else:
        c.request("POST", path, json.dumps(body), {"Content-Type": "application/json", "X-Admin-Key": k})
    r = c.getresponse()
    raw = r.read()
    c.close()
    try:
        return r.status, json.loads(raw)
    except ValueError:
        return r.status, raw.decode()


TPL = {"name": "Übergabe Wohngruppe", "description": "Je Bewohner", "documentTitle": "Übergabeprotokoll",
       "base": "UEBERGABE", "sections": [{"title": "Bewohner", "hint": "Befinden, Maßnahmen"},
                                         {"title": "Termine", "hint": ""}],
       "signatures": ["Übergebende Fachkraft"], "showParticipants": True}


def test_admin_crud(server):
    haus, url = server
    st, s = admin(url, haus, "/admin/template", TPL)
    assert st == 200 and len(s["templates"]) == 1
    t = s["templates"][0]
    assert t["id"].startswith("org-") and t["origin"] == "org" and t["locked"] is True
    assert t["updatedAt"] > 0 and s["templatesUpdatedAt"] == t["updatedAt"]
    # Bearbeiten: gleiche ID, neuer Stand
    st, s2 = admin(url, haus, "/admin/template", {**TPL, "id": t["id"], "name": "Übergabe Nord"})
    assert st == 200 and [x["name"] for x in s2["templates"]] == ["Übergabe Nord"]
    assert s2["templates"][0]["id"] == t["id"] and s2["templatesUpdatedAt"] > s["templatesUpdatedAt"]
    # unbekannte ID legt neu an (keine fremden IDs übernehmen)
    st, s3 = admin(url, haus, "/admin/template", {**TPL, "id": "eigen-fremd"})
    assert len(s3["templates"]) == 2 and s3["templates"][1]["id"].startswith("org-")
    # dauerhaft in hausserver.json
    saved = json.loads(haus.cfg.file.read_text("utf-8"))
    assert [x["name"] for x in saved["templates"]] == ["Übergabe Nord", "Übergabe Wohngruppe"]
    # Löschen
    st, s4 = admin(url, haus, "/admin/template-remove", {"id": t["id"]})
    assert [x["id"] for x in s4["templates"]] == [s3["templates"][1]["id"]]
    assert s4["templatesUpdatedAt"] > s3["templatesUpdatedAt"]
    # Seite zeigt den Abschnitt
    st, page = admin(url, haus, "/admin")
    assert st == 200 and "Vorlagen der Einrichtung" in page and "Übergabe Wohngruppe" in page


def test_admin_validation_and_auth(server):
    haus, url = server
    st, e = admin(url, haus, "/admin/template", {**TPL, "name": "  "})
    assert st == 400 and "Name" in e["error"]
    st, e = admin(url, haus, "/admin/template", {**TPL, "sections": []})
    assert st == 400 and "Abschnitt" in e["error"]
    st, _ = admin(url, haus, "/admin/template", TPL, key="falsch")
    assert st == 403
    assert haus.cfg.org_templates() == []


def test_admin_page_escapes_template_texts(server):
    haus, url = server
    haus.cfg.save_org_template({**TPL, "name": "<b>X</b></script>", "description": "<img src=x>"})
    page = hausserver.admin_page(haus)
    assert "<b>X</b>" not in page and "<img src=x>" not in page and page.count("</script>") == page.count("<script")   # kein Text beendet ein Skript


def test_api_templates_needs_pairing_and_serves_groups(server):
    haus, url = server
    with pytest.raises(hausclient.HausError):
        hausclient.HausClient(url, haus.fingerprint, token="falsch").templates()
    haus.cfg.save_org_template(TPL)
    c = paired(haus, url)
    d = c.templates()
    assert d["orgName"] == haus.cfg.data["name"] and d["updatedAt"] == haus.cfg.templates_updated_at
    [t] = d["templates"]
    assert t["origin"] == "org" and t["locked"] is True and t["orgName"] == haus.cfg.data["name"]
    assert tpl.from_json(t).used_sections[0].title == "Bewohner"
    # Gremien-Gerät bekommt sie auch
    gid = haus.cfg.add_group("MAV")
    g = hausclient.HausClient(url, haus.fingerprint)
    g.pair(haus.pairing.current(gid), "Handy MAV")
    assert g.templates()["templates"] == d["templates"]
    # gesperrtes Gerät nicht
    did = next(k for k, v in haus.cfg.data["devices"].items() if v["name"] == "Handy Anna")
    haus.cfg.data["devices"][did]["blocked"] = True
    with pytest.raises(hausclient.HausError):
        c.templates()


def test_empty_payload():
    import tempfile
    from pathlib import Path
    cfg = hausserver.Config(Path(tempfile.mkdtemp()))
    assert cfg.templates_payload() == {"templates": [], "updatedAt": 0, "orgName": cfg.data["name"]}


def _package(tmp_path, mid, template_id, templates=()):
    import numpy as np
    from pkpc import audio as au
    a = tmp_path / f"{mid}.wav"
    au.write_wav(str(a), np.zeros(32000, dtype=np.float32))
    m = Meeting(id=mid, title="Übergabe", created_at=1764590000000, audio_file="", status="RECORDED",
                custom_template_id=template_id)
    return package.write(tmp_path / f"{mid}.protokoll", package.Package(m, templates=list(templates),
                                                                         created_by="android"), a)


def _wait(c, job):
    for _ in range(100):
        if c.status(job)["status"] == "DONE":
            return
        time.sleep(0.05)
    raise AssertionError("Auftrag nicht fertig")


def test_job_uses_current_org_template_even_without_or_with_old_copy(server, tmp_path):
    haus, url = server
    org = haus.cfg.save_org_template(TPL)
    c = paired(haus, url)
    # 1) Gerät schickt die Vorlage nicht mit
    j1 = c.submit(_package(tmp_path, "m-org-1", org.id))
    _wait(c, j1)
    used = RecordingProcessor.used["m-org-1"]
    assert used is not None and used.id == org.id and [s.title for s in used.used_sections] == ["Bewohner", "Termine"]
    # 2) Gerät schickt eine veraltete Fassung: Server nimmt seine aktuelle
    old = org.copy(name="Alt", sections=[tpl.Section("Veraltet")], updated_at=1)
    j2 = c.submit(_package(tmp_path, "m-org-2", org.id, [old]))
    _wait(c, j2)
    assert RecordingProcessor.used["m-org-2"].name == "Übergabe Wohngruppe"
    # nach dem Abholen bleibt keine Vorlage im Arbeitsordner (die echte steht in hausserver.json)
    c.delete(j1)
    c.delete(j2)
    assert haus.jobs.lib.templates.templates == []
    assert haus.cfg.org_template(org.id) is not None


def test_job_uses_sent_custom_template_in_sent_version(server, tmp_path):
    haus, url = server
    c = paired(haus, url)
    v1 = tpl.CustomTemplate("eigen-abc", "Eigene", sections=[tpl.Section("Erste Fassung")])
    j1 = c.submit(_package(tmp_path, "m-own-1", v1.id, [v1]))
    _wait(c, j1)
    assert RecordingProcessor.used["m-own-1"] == v1
    v2 = v1.copy(sections=[tpl.Section("Zweite Fassung")])
    j2 = c.submit(_package(tmp_path, "m-own-2", v1.id, [v2]))       # j1 noch nicht abgeholt
    _wait(c, j2)
    assert RecordingProcessor.used["m-own-2"].sections[0].title == "Zweite Fassung"
    c.delete(j1)
    assert haus.jobs.lib.templates.find(v1.id) is not None            # j2 braucht sie noch
    c.delete(j2)
    assert haus.jobs.lib.templates.find(v1.id) is None


def test_job_with_unknown_template_falls_back(server, tmp_path):
    haus, url = server
    c = paired(haus, url)
    j = c.submit(_package(tmp_path, "m-unk", "org-geloescht"))
    _wait(c, j)
    assert RecordingProcessor.used["m-unk"] is None


def test_real_processor_resolves_custom_template_from_library(tmp_path):
    """core.Processor gibt die Vorlage aus der Bibliothek an den Generator (Pfad des Servers)."""
    from pkpc import core
    lib = core.Library(tmp_path)
    t = tpl.CustomTemplate("org-1", "Übergabe", sections=[tpl.Section("Bewohner")], origin="org", locked=True)
    lib.templates.save(t)
    m = lib.create("x", status="RECORDED")
    m = lib.save(m.copy(custom_template_id="org-1"))
    assert lib.custom_template(m) == t
