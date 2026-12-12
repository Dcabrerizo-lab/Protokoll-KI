"""Hausserver: Koppeln, Anmeldung, Aufträge, Löschen, Zertifikatsprüfung (ohne echte KI)."""
import threading
import time
import zipfile
import json

import pytest

from pkpc import catalog, hausclient, hausserver, package
from pkpc.model import Meeting, Summary


class FakeProcessor:
    """Ersetzt die KI: markiert Aufträge nach kurzer Zeit als fertig."""

    def __init__(self, lib, settings):
        self.lib, self.queued, self.current = lib, set(), None
        self.cancelled = threading.Event()

    def enqueue(self, mid, summary_only=False):
        self.queued.add(mid)
        self.lib.update(mid, lambda m: m.copy(status="QUEUED"))

        def work():
            time.sleep(0.3)
            self.current = mid
            self.lib.update(mid, lambda m: m.copy(status="DONE", summary=Summary(overview="Fertig vom Server")))
            self.current = None
            self.queued.discard(mid)
        threading.Thread(target=work, daemon=True).start()

    def cancel(self):
        self.cancelled.set()


@pytest.fixture()
def server(tmp_path, monkeypatch):
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), FakeProcessor)
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    url = f"https://127.0.0.1:{srv.server_address[1]}"
    yield haus, url
    srv.shutdown()
    import shutil
    shutil.rmtree(haus.work, ignore_errors=True)


def make_package(path, mid="m-1", with_audio=True):
    m = Meeting(id=mid, title="Teambesprechung", created_at=1764590000000, audio_file="", status="RECORDED")
    audio = None
    if with_audio:
        audio = path.parent / "a.wav"
        import numpy as np
        from pkpc import audio as au
        au.write_wav(str(audio), np.zeros(32000, dtype=np.float32))
    return package.write(path, package.Package(m, vocabulary=["Puckenhof"], created_by="android"), audio)


def paired(haus, url, name="Handy Anna"):
    c = hausclient.HausClient(url, haus.fingerprint)
    c.pair(haus.pairing.current(), name)
    return c


def test_info_without_login(server):
    haus, url = server
    info = hausclient.HausClient(url, haus.fingerprint).info()
    assert info["app"] == "protokoll-ki-hausserver" and info["api"] == 1


def test_wrong_fingerprint_sends_nothing(server):
    haus, url = server
    c = hausclient.HausClient(url, "0" * 64)
    with pytest.raises(hausclient.HausError, match="Zertifikat"):
        c.info()


def test_pairing_code_once_and_wrong_code(server):
    haus, url = server
    code = haus.pairing.current()
    c = hausclient.HausClient(url, haus.fingerprint)
    with pytest.raises(hausclient.HausError):
        c.pair("000000" if code != "000000" else "111111", "X")
    c.pair(code, "Handy")
    assert c.token
    with pytest.raises(hausclient.HausError):          # derselbe Code ein zweites Mal
        hausclient.HausClient(url, haus.fingerprint).pair(code, "Fremd")
    assert "tokenHash" in next(iter(haus.cfg.data["devices"].values()))
    assert c.token not in (haus.root / "hausserver.json").read_text()


def test_jobs_need_login(server, tmp_path):
    haus, url = server
    c = hausclient.HausClient(url, haus.fingerprint, token="falsch")
    with pytest.raises(hausclient.HausError, match="gekoppelt"):
        c.submit(make_package(tmp_path / "x.protokoll"))


def test_full_roundtrip_and_deletion(server, tmp_path):
    haus, url = server
    c = paired(haus, url)
    seen = []
    out = c.run(make_package(tmp_path / "x.protokoll"), tmp_path / "ergebnis.protokoll",
                on_progress=lambda s: seen.append(s["status"]) or True, poll=0.1)
    with zipfile.ZipFile(out) as z:
        assert "audio.wav" not in z.namelist()          # Audio geht nicht zurück
        info = json.loads(z.read("protokoll.json"))
    assert info["createdBy"] == "hausserver"
    assert info["meeting"]["id"] == "m-1"
    assert info["meeting"]["summary"]["overview"] == "Fertig vom Server"
    assert "DONE" in seen
    # nach dem Abholen ist auf dem Server nichts mehr übrig
    assert haus.jobs.jobs == {}
    assert not any((haus.work / "meetings").iterdir())
    assert not (haus.root / "meetings").exists()          # nichts auf der Platte


def test_other_device_cannot_read_or_overwrite(server, tmp_path):
    haus, url = server
    a = paired(haus, url, "A")
    b = paired(haus, url, "B")
    job = a.submit(make_package(tmp_path / "x.protokoll"))
    with pytest.raises(hausclient.HausError):
        b.status(job)
    with pytest.raises(hausclient.HausError, match="anderen Gerät"):
        b.submit(make_package(tmp_path / "y.protokoll"))  # gleiche Besprechungs-ID
    b.delete(job)                                         # wirkt nicht auf fremde Aufträge
    assert a.status(job)["status"] in ("QUEUED", "DONE")


def test_blocked_device(server, tmp_path):
    haus, url = server
    c = paired(haus, url)
    did = next(iter(haus.cfg.data["devices"]))
    haus.cfg.data["devices"][did]["blocked"] = True
    with pytest.raises(hausclient.HausError):
        c.submit(make_package(tmp_path / "x.protokoll"))


def test_retention_deletes_old_jobs(server, tmp_path):
    haus, url = server
    c = paired(haus, url)
    job = c.submit(make_package(tmp_path / "x.protokoll"))
    assert haus.jobs.cleanup() == 0
    assert haus.jobs.cleanup(now=time.time() + 25 * 3600) == 1
    with pytest.raises(hausclient.HausError):
        c.status(job)


def test_rejects_non_package(server, tmp_path):
    haus, url = server
    c = paired(haus, url)
    f = tmp_path / "x.protokoll"
    f.write_bytes(b"kein zip")
    with pytest.raises(hausclient.HausError, match="Keine Datei"):
        c.submit(f)


def test_admin_page_needs_key(server):
    haus, url = server
    c = hausclient.HausClient(url, haus.fingerprint)
    st, raw = c._req("GET", "/admin")
    assert st == 200 and b"Verwaltungsschl" in raw and haus.pairing.current().encode() not in raw
    st, _ = c._req("GET", "/admin/state")
    assert st == 403
    st, raw = c._req("GET", "/admin/state", headers={"X-Admin-Key": haus.cfg.data["adminKey"]})
    assert st == 200


def test_p44_verwaltungsschluessel_nicht_in_adresse(server):
    """P2026-12-44: Der Verwaltungsschlüssel stand dauerhaft in der Adresse (Browserverlauf). Jetzt: einmal tauschen
    gegen ein Sitzungs-Cookie (abgeleitet, nicht der Schlüssel), Anmeldeseite ohne Schlüssel, Schutz-Kopfzeilen."""
    import json as _json
    haus, url = server
    key = haus.cfg.data["adminKey"]
    c = hausclient.HausClient(url, haus.fingerprint)

    def req(method, path, body=None, headers=None):
        conn = c._conn(None)
        try:
            conn.request(method, path, body=body, headers=headers or {})
            r = conn.getresponse()
            return r.status, dict(r.getheaders()), r.read()
        finally:
            conn.close()
    st, h, _ = req("GET", f"/admin?t={key}")
    assert st == 303 and h["Location"] == "/admin"
    cookie = h["Set-Cookie"].split(";")[0]
    assert key not in cookie and "HttpOnly" in h["Set-Cookie"] and "SameSite=Strict" in h["Set-Cookie"]
    st, h, raw = req("GET", "/admin", headers={"Cookie": cookie})
    assert st == 200 and haus.pairing.current().encode() in raw
    assert h["Referrer-Policy"] == "no-referrer" and h["X-Frame-Options"] == "DENY"
    assert "frame-ancestors 'none'" in h["Content-Security-Policy"]
    st, _, _ = req("GET", "/admin", headers={"Cookie": "pk_admin=falsch"})
    st2, _, raw = req("GET", "/admin/state", headers={"Cookie": "pk_admin=falsch"})
    assert st2 == 403
    st, h, _ = req("POST", "/admin/login", _json.dumps({"key": key}).encode(), {"Content-Type": "application/json"})
    cookie2 = h["Set-Cookie"].split(";")[0]
    assert st == 200 and cookie2 != cookie and req("GET", "/admin/state", headers={"Cookie": cookie2})[0] == 200
    st, _, _ = req("POST", "/admin/login", b'{"key":"x"}', {"Content-Type": "application/json"})
    assert st == 403


def test_p52_verwaltung_fremde_seite_umlaute_abmelden(server, monkeypatch):
    """P2026-12-52 (Fable N3/N4/N13): Cookie allein erlaubt keine Änderung von fremder Seite (Origin) oder per
    Formular (text/plain); Sitzung läuft ab und lässt sich abmelden; Umlaute im Schlüssel/Cookie geben 403 statt
    400/Abbruch; Anmeldeseite verweist Laien an die IT."""
    import json as _json
    haus, url = server
    key = haus.cfg.data["adminKey"]
    c = hausclient.HausClient(url, haus.fingerprint)

    def req(method, path, body=None, headers=None):
        conn = c._conn(None)
        try:
            conn.request(method, path, body=body, headers=headers or {})
            r = conn.getresponse()
            return r.status, dict(r.getheaders()), r.read()
        finally:
            conn.close()
    monkeypatch.setattr(hausserver.time, "sleep", lambda s: None)
    st, _, raw = req("GET", "/admin")
    assert "Fragen Sie Ihre IT".encode() in raw
    st, h, _ = req("POST", "/admin/login", _json.dumps({"key": key}).encode(), {"Content-Type": "application/json"})
    cookie = h["Set-Cookie"].split(";")[0]
    assert "Max-Age=" in h["Set-Cookie"]
    host = url.split("://", 1)[1]
    body = _json.dumps({"retentionHours": 5}).encode()
    own = {"Cookie": cookie, "Content-Type": "application/json", "Origin": "https://" + host, "Host": host}
    assert req("POST", "/admin/settings", body, {**own, "Origin": "https://boese.example"})[0] == 403
    assert req("POST", "/admin/settings", body, {**own, "Content-Type": "text/plain"})[0] == 403
    assert req("POST", "/admin/settings", body, {**own, "Sec-Fetch-Site": "cross-site"})[0] == 403
    assert haus.cfg.data.get("retentionHours") != 5
    assert req("POST", "/admin/settings", body, own)[0] == 200
    # Umlaute: sauber 403, keine 400 und kein Verbindungsabbruch
    assert req("POST", "/admin/login", _json.dumps({"key": "schlüssel"}).encode(),
               {"Content-Type": "application/json"})[0] == 403
    assert req("GET", "/admin/state", headers={"Cookie": "pk_admin=schl\xfcssel"})[0] == 403
    assert req("GET", "/admin/state", headers={"X-Admin-Key": "schl\xfcssel"})[0] == 403
    # Abmelden: Cookie gilt danach nicht mehr
    # wie der Browser: Abmelden und Anmeldeseite auf DERSELBEN Verbindung (vorher 501 „{}GET /admin“)
    conn = c._conn(None)
    try:
        conn.request("POST", "/admin/logout", body=b"{}", headers={"Cookie": cookie, "Content-Type": "application/json"})
        r = conn.getresponse()
        st, h = r.status, dict(r.getheaders())
        r.read()
        conn.request("GET", "/admin")
        r2 = conn.getresponse()
        assert r2.status == 200 and "Verwaltungsschl".encode() in r2.read()
    finally:
        conn.close()
    assert st == 200 and "Max-Age=0" in h["Set-Cookie"]
    assert req("GET", "/admin/state", headers={"Cookie": cookie})[0] == 403
    # Ablauf
    st, h, _ = req("POST", "/admin/login", _json.dumps({"key": key}).encode(), {"Content-Type": "application/json"})
    cookie = h["Set-Cookie"].split(";")[0]
    real = time.time
    monkeypatch.setattr(hausserver.time, "time", lambda: real() + hausserver.ADMIN_SESSION_S + 60)
    assert req("GET", "/admin/state", headers={"Cookie": cookie})[0] == 403


def test_pair_uri_roundtrip():
    uri = hausserver.pair_uri("https://192.168.1.20:8443", "ab" * 32, "123456", "Puckenhof")
    p = hausclient.parse_pair_uri(uri)
    assert (p.url, p.fingerprint, p.code, p.name) == ("https://192.168.1.20:8443", "ab" * 32, "123456", "Puckenhof")


def test_server_model_choice(monkeypatch):
    monkeypatch.delenv("PK_MODEL_SET", raising=False)
    monkeypatch.setattr(catalog, "total_ram_gb", lambda: 125.0)
    assert hausserver.server_set().id == "haus-gross"
    monkeypatch.setattr(catalog, "total_ram_gb", lambda: 31.0)
    assert hausserver.server_set().id == "haus-mittel"
    monkeypatch.setenv("PK_MODEL_SET", "kompakt")
    assert hausserver.server_set().id == "kompakt"


# ------------------------------------------------------------------ Gegenprüfung

class FakeLlm:
    def __init__(self, answer):
        self.answer, self.prompts = answer, []

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.prompts.append(user)
        return self.answer


def _meeting_for_check():
    from pkpc.model import Segment, Speaker, TaskItem
    segs = [Segment(0, 0, 3, "Frau Becker holt bis Freitag drei Angebote ein."),
            Segment(1, 3, 6, "Wir beschließen, die Tour Nord ab März zu teilen."),
            Segment(0, 6, 9, "Vielleicht könnte man mal über einen Ausflug nachdenken.")]
    return Meeting(id="g", title="T", created_at=0, segments=segs,
                   speakers=[Speaker(0, "Anna"), Speaker(1, "Ben")],
                   tasks=[TaskItem("Drei Angebote einholen", "offen", "offen"),
                          TaskItem("Ausflug organisieren", "Ben", "offen")],
                   summary=Summary(overview="x", decisions=["Tour Nord ab März teilen", "Neues Auto kaufen"],
                                   decision_refs=[2, 1]))


def test_verify_drops_unsupported_and_fills_only_literal_values():
    from pkpc import gegenpruefung
    ans = json.dumps({"aufgaben": [{"nr": 1, "belegt": True, "verantwortlich": "Frau Becker", "frist": "bis Freitag"},
                                   {"nr": 2, "belegt": False}],
                      "beschluesse": [{"nr": 1, "belegt": True}, {"nr": 2, "belegt": False}]})
    m, st = gegenpruefung.verify(_meeting_for_check(), FakeLlm(ans))
    assert [t.text for t in m.tasks] == ["Drei Angebote einholen"]
    assert m.tasks[0].owner == "Frau Becker" and m.tasks[0].due == "bis Freitag"
    assert m.summary.decisions == ["Tour Nord ab März teilen"] and m.summary.decision_refs == [2]
    assert st["entfernt"] == 2 and st["ergaenzt"] == 2


def test_verify_ignores_invented_names_and_bad_answers():
    from pkpc import gegenpruefung
    ans = json.dumps({"aufgaben": [{"nr": 1, "belegt": True, "verantwortlich": "Herr Erfunden", "frist": "morgen früh"}]})
    m, _ = gegenpruefung.verify(_meeting_for_check(), FakeLlm(ans))
    assert m.tasks[0].owner == "offen" and m.tasks[0].due == "offen"   # nicht wörtlich im Transkript
    assert len(m.tasks) == 2 and len(m.summary.decisions) == 2           # fehlende Urteile = belegt
    m2, _ = gegenpruefung.verify(_meeting_for_check(), FakeLlm("kein json"))
    assert len(m2.tasks) == 2


def test_verify_only_with_big_models(monkeypatch):
    monkeypatch.delenv("PK_VERIFY", raising=False)
    assert hausserver.verify_enabled(hausserver.SERVER_SETS[0])
    assert not hausserver.verify_enabled(catalog.by_id("kompakt"))
    monkeypatch.setenv("PK_VERIFY", "1")
    assert hausserver.verify_enabled(catalog.by_id("kompakt"))


def test_pair_uri_with_vpn_addresses(tmp_path, monkeypatch):
    uri = hausserver.pair_uri(["https://192.168.178.20:8443", "https://10.8.0.1:8443"], "cd" * 32, "654321", "P")
    p = hausclient.parse_pair_uri(uri)
    assert p.url == "https://192.168.178.20:8443"
    assert p.urls == ["https://192.168.178.20:8443", "https://10.8.0.1:8443"]
    cfg = hausserver.Config(tmp_path)
    cfg.data["extraAddresses"] = ["10.8.0.1", "https://puckenhof.example:9443"]
    monkeypatch.setenv("PK_EXTRA_ADDRESSES", "100.64.0.5")
    assert hausserver.extra_urls(cfg, 8443) == ["https://10.8.0.1:8443", "https://puckenhof.example:9443",
                                                "https://100.64.0.5:8443"]


def test_admin_state_lists_all_addresses(server):
    haus, url = server
    haus.urls.append("https://10.8.0.1:8443")
    p = hausclient.parse_pair_uri(hausserver.admin_state(haus)["pairUri"])
    assert "https://10.8.0.1:8443" in p.urls and p.url == haus.urls[0]


# ------------------------------------------------------------------ Gremien / geschützter Modus

def _group_client(haus, url, name="MAV-Handy"):
    gid = haus.cfg.add_group("MAV")
    c = hausclient.HausClient(url, haus.fingerprint)
    info = c.pair_info(haus.pairing.current(gid), name)
    return c, gid, info


def test_work_dir_in_ram(server):
    haus, _ = server
    import sys
    if sys.platform.startswith("linux"):
        assert str(haus.work).startswith("/dev/shm/")
    if sys.platform != "win32":                      # Windows kennt keine Unix-Rechte
        assert oct(haus.work.stat().st_mode)[-3:] == "700"


def test_group_pairing_marks_device_protected(server):
    haus, url = server
    c, gid, info = _group_client(haus, url)
    assert info["protected"] is True and info["group"] == "MAV"
    did = next(k for k, v in haus.cfg.data["devices"].items() if v["group"] == gid)
    assert haus.cfg.is_protected(did)
    # Hauscode bleibt davon getrennt
    assert haus.pairing.current("") != haus.pairing.current(gid)


def test_protected_job_needs_device_key(server, tmp_path):
    pytest.importorskip("cryptography")
    haus, url = server
    c, _, _ = _group_client(haus, url)
    st, raw = c._req("POST", "/api/v1/jobs", make_package(tmp_path / "x.protokoll").read_bytes(), "application/zip")
    assert st == 400 and "Schlüssel" in json.loads(raw)["error"]


def test_protected_roundtrip_encrypted_and_plaintext_gone(server, tmp_path):
    pytest.importorskip("cryptography")
    haus, url = server
    c, _, _ = _group_client(haus, url)
    key = c.new_key()
    job = c.submit(make_package(tmp_path / "x.protokoll", mid="mav-1"), key=key)
    for _ in range(100):
        if c.status(job)["status"] == "DONE":
            break
        time.sleep(0.1)
    j = haus.jobs.jobs[job]
    assert j.sealed is not None and j.key is None               # Schlüssel nicht mehr auf dem Server
    assert haus.jobs.lib.get("mav-1") is None                    # Klartext sofort gelöscht, vor dem Abholen
    assert not any((haus.work / "meetings").iterdir())
    st, blob = c._req("GET", f"/api/v1/jobs/{job}/result")
    assert st == 200 and b"Fertig vom Server" not in blob and not blob.startswith(b"PK")
    with pytest.raises(Exception):
        hausserver.unseal(blob, b"\0" * 32)                    # falscher Schlüssel: nichts lesbar
    out = c.result(job, tmp_path / "e.protokoll", key=key)
    with zipfile.ZipFile(out) as z:
        info = json.loads(z.read("protokoll.json"))
    assert info["meeting"]["summary"]["overview"] == "Fertig vom Server"
    # Verwaltung und Logbuch: kein Gerätename, kein Gremium
    snap = haus.jobs.snapshot()
    assert snap[0]["device"] == "geschützt"
    c.delete(job)
    assert job not in haus.jobs.jobs


def test_protected_jobs_expire_after_two_hours(server, tmp_path):
    pytest.importorskip("cryptography")
    haus, url = server
    c, _, _ = _group_client(haus, url)
    c.submit(make_package(tmp_path / "x.protokoll", mid="mav-2"), key=c.new_key())
    haus.cfg.data["retentionHours"] = 24
    assert haus.jobs.cleanup(now=time.time() + 2.5 * 3600) == 1


def test_normal_device_can_opt_in(server, tmp_path):
    pytest.importorskip("cryptography")
    haus, url = server
    c = paired(haus, url)
    key = c.new_key()
    job = c.submit(make_package(tmp_path / "x.protokoll", mid="opt-1"), key=key, protect=True)
    assert haus.jobs.jobs[job].protected


def test_group_codes_are_one_time_and_separate(server):
    haus, url = server
    gid = haus.cfg.add_group("Betriebsrat")
    code = haus.pairing.current(gid)
    ok, g = haus.pairing.check(code)
    assert ok and g == gid
    assert haus.pairing.check(code) == (False, "")


def test_protected_log_has_no_device(server, tmp_path, caplog):
    pytest.importorskip("cryptography")
    import logging
    haus, url = server
    c, _, _ = _group_client(haus, url, name="Handy Vorsitz MAV")
    did = next(k for k, v in haus.cfg.data["devices"].items() if v["group"])
    with caplog.at_level(logging.INFO, logger="pkpc.hausserver"):
        c.submit(make_package(tmp_path / "x.protokoll", mid="mav-3"), key=c.new_key())
        time.sleep(1.2)
    text = caplog.text
    assert "Geschützter Auftrag" in text
    assert did not in text and "Vorsitz" not in text and "MAV" not in text


# ---------------------------------------------------------------- Einwilligung, Freigabe, Verlauf

def _package_with(path, **kw):
    from pkpc.model import HistoryEntry, MeetingConsent
    m = Meeting(id="m-f", title="Teambesprechung", created_at=1764590000000, audio_file="",
                status="RECORDED", consent=MeetingConsent("gesprochen", 1764590000000, ["Anna"], "Ja.", 0.0, 8.0),
                history=[HistoryEntry(1764590100000, "Anna", "geändert", "ab" * 32, "nach Freigabe geändert", "H4sI")],
                **kw)
    return m, package.write(path, package.Package(m, created_by="android"), None)


def test_new_fields_pass_through_unchanged(server, tmp_path):
    from pkpc.model import Approval, meeting_to_json
    haus, url = server
    m, pkg = _package_with(tmp_path / "x.protokoll",
                           approval=Approval("entwurf", "Anna", 1764590050000, "ab" * 32, "", extra={"neu": True}))
    out = paired(haus, url).run(pkg, tmp_path / "ergebnis.protokoll", poll=0.1)
    with zipfile.ZipFile(out) as z:
        got = json.loads(z.read("protokoll.json"))["meeting"]
    sent = meeting_to_json(m)
    for k in ("consent", "approval", "history"):
        assert got[k] == sent[k], k
    assert got["summary"]["overview"] == "Fertig vom Server"


def test_approved_protocol_is_rejected(server, tmp_path):
    from pkpc.model import Approval
    haus, url = server
    _, pkg = _package_with(tmp_path / "x.protokoll", approval=Approval("freigegeben", "Anna", 1764590050000, "ab" * 32))
    c = paired(haus, url)
    # direkt an den Server: 409 mit deutlicher Meldung, nichts angenommen
    st, raw = c._req("POST", "/api/v1/jobs", pkg.read_bytes(), "application/zip")
    body = json.loads(raw)
    assert st == 409 and body["code"] == "freigegeben" and body["error"].startswith("Protokoll ist freigegeben")
    assert haus.jobs.jobs == {} and not any((haus.work / "meetings").iterdir())
    with pytest.raises(hausclient.ProtocolApprovedError, match="freigegeben"):
        c.submit(pkg)
    with pytest.raises(hausclient.ProtocolApprovedError):     # run sendet gar nicht erst
        c.run(pkg, tmp_path / "e.protokoll", poll=0.1)
    assert issubclass(hausclient.ProtocolApprovedError, hausclient.HausError)
