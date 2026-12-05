"""Teambereich: Ende-zu-Ende-Verschlüsselung, Zugang, gleichzeitiges Ändern, Rollen, Web-Ansicht."""
import base64
import json
import threading

import pytest

from pkpc import catalog, hausclient, hausserver, team


class _NoProcessor:
    def __init__(self, lib, settings):
        self.queued, self.current = set(), None

    def enqueue(self, mid, summary_only=False):
        pass

    def cancel(self):
        pass


@pytest.fixture()
def server(tmp_path, monkeypatch):
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), _NoProcessor)
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    url = f"https://127.0.0.1:{srv.server_address[1]}"
    yield haus, url
    srv.shutdown()
    import shutil
    shutil.rmtree(haus.work, ignore_errors=True)


def _req(haus, url, method, path, body=None, token=None, bearer=None, raw=False):
    c = hausclient.HausClient(url, haus.fingerprint)
    conn = c._conn()
    h = {}
    if token:
        h["X-Team-Token"] = token
    if bearer:
        h["Authorization"] = f"Bearer {bearer}"
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        h["Content-Type"] = "application/json"
    conn.request(method, path, body=data, headers=h)
    r = conn.getresponse()
    b = r.read()
    hdr = dict(r.getheaders())
    conn.close()
    if raw:
        return r.status, b, hdr
    return r.status, json.loads(b or b"{}")


def _device(haus, url):
    code = haus.pairing.current()
    st, o = _req(haus, url, "POST", "/api/v1/pair", {"code": code, "device": "Testhandy"})
    assert st == 200
    return o["token"]


def _new_team(haus, url, name="Team Puckenhof"):
    bearer = _device(haus, url)
    st, o = _req(haus, url, "POST", "/api/v1/team", {}, bearer=bearer)
    assert st == 200, o
    m = team.Membership([url], haus.fingerprint, o["teamId"], team.new_team_key(), o["memberId"], o["token"], "admin")
    s = team.TeamSession(m)
    s.change("team", {"kind": "team", "name": name})
    s.change("m-" + m.member_id, {"kind": "member", "name": "Anna"})
    s.sync()
    return s


def _join(haus, url, owner: team.TeamSession, role="edit", name="Ben"):
    st, inv = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/invite", {"role": role, "hours": 1},
                   token=owner.m.token)
    assert st == 200, inv
    st, j = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/join", {"code": inv["code"]})
    assert st == 200, j
    m = team.Membership([url], haus.fingerprint, owner.m.team_id, owner.m.key, j["memberId"], j["token"], j["role"])
    s = team.TeamSession(m)
    s.sync()
    if role != "read":
        s.change("m-" + m.member_id, {"kind": "member", "name": name})
        s.sync()
    return s


# ------------------------------------------------------------------ Verschlüsselung

def test_hkdf_matches_standard():
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.kdf.hkdf import HKDF
    k = bytes(range(32))
    ref = HKDF(algorithm=hashes.SHA256(), length=32, salt=b"protokollki-team", info=b"enc:0123456789abcdef").derive(k)
    assert team.content_key(k, "0123456789abcdef") == ref


def test_fixed_vector_for_other_platforms():
    """Feste Werte, die App (Kotlin), iPhone (Swift) und Web-Ansicht ebenfalls prüfen (docs/team.md)."""
    k = bytes(range(32))
    assert team.content_key(k, "0123456789abcdef").hex() == FIXED_CONTENT_KEY
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    ck = team.content_key(k, "0123456789abcdef")
    blob = base64.b64decode(FIXED_BLOB)
    assert json.loads(AESGCM(ck).decrypt(blob[:12], blob[12:], b"0123456789abcdef/t-1")) == {"kind": "task", "text": "Äpfel kaufen"}
    assert team.open_record(ck, "0123456789abcdef", "t-1", FIXED_BLOB)["text"] == "Äpfel kaufen"


FIXED_CONTENT_KEY = "fcd55e08d45f758569fba709ea094176ba2e71512a3d9daf5ef7a716ce880c01"
FIXED_BLOB = "ZGVmZ2hpamtsbW5vwrwGAH7u8BOyswOsg1toQWRoZVLtuCJxO2OglWN6uCyoJg7Di3nqgClhTF4WrE//1mytjbV0"


def test_record_bound_to_team_and_id():
    k = team.content_key(b"\x01" * 32, "aaaaaaaaaaaaaaaa")
    blob = team.seal_record(k, "aaaaaaaaaaaaaaaa", "t-1", {"text": "x"})
    assert team.open_record(k, "aaaaaaaaaaaaaaaa", "t-1", blob) == {"text": "x"}
    with pytest.raises(Exception):
        team.open_record(k, "aaaaaaaaaaaaaaaa", "t-2", blob)      # vertauscht
    with pytest.raises(Exception):
        team.open_record(team.content_key(b"\x02" * 32, "aaaaaaaaaaaaaaaa"), "aaaaaaaaaaaaaaaa", "t-1", blob)


def test_server_stores_only_ciphertext(server):
    haus, url = server
    s = _new_team(haus, url, "Geheimes Team")
    s.add_task("Frau Müller anrufen wegen Hilfeplan", owner="Anna", due="2026-12-10")
    s.sync()
    data = (haus.root / "teams" / f"{s.m.team_id}.json").read_text("utf-8")
    for secret in ("Müller", "Mu\\u0308ller", "Hilfeplan", "Anna", "Geheimes", "2026-12-10", s.m.key):
        assert secret not in data
    assert s.m.token not in data                    # nur Hash des Zugangs


# ------------------------------------------------------------------ Zugang

def test_create_needs_paired_device(server):
    haus, url = server
    st, o = _req(haus, url, "POST", "/api/v1/team", {})
    assert st == 401
    st, o = _req(haus, url, "POST", "/api/v1/team", {}, bearer="falsch")
    assert st == 401


def test_invite_once_and_wrong_codes(server):
    haus, url = server
    s = _new_team(haus, url)
    st, inv = _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/invite", {"role": "edit"}, token=s.m.token)
    assert st == 200 and len(inv["code"]) == 12
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/join", {"code": inv["code"].lower()})
    assert st == 200                                   # Groß/Klein egal
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/join", {"code": inv["code"]})
    assert st == 403                                   # einmalig
    for _ in range(team.JOIN_MAX_FAILS):
        _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/join", {"code": "FALSCH"})
    st, inv2 = _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/invite", {"role": "edit"}, token=s.m.token)
    st, o = _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/join", {"code": inv2["code"]})
    assert st == 429                                   # Durchprobieren gebremst


def test_expired_invite(server, monkeypatch):
    haus, url = server
    s = _new_team(haus, url)
    st, inv = _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/invite", {"role": "edit", "hours": 1}, token=s.m.token)
    real = team.time.time
    monkeypatch.setattr(team.time, "time", lambda: real() + 2 * 3600)
    st, o = _req(haus, url, "POST", f"/api/v1/team/{s.m.team_id}/join", {"code": inv["code"]})
    assert st == 403


def test_unknown_team_and_token(server):
    haus, url = server
    s = _new_team(haus, url)
    assert _req(haus, url, "GET", "/api/v1/team/ffffffffffffffff/sync", token=s.m.token)[0] == 404
    assert _req(haus, url, "GET", "/api/v1/team/../../etc/sync")[0] == 404
    assert _req(haus, url, "GET", f"/api/v1/team/{s.m.team_id}/sync", token="falsch")[0] == 401
    assert _req(haus, url, "GET", f"/api/v1/team/{s.m.team_id}/sync")[0] == 401


def test_read_role_cannot_write_or_invite(server):
    haus, url = server
    owner = _new_team(haus, url)
    reader = _join(haus, url, owner, role="read")
    assert reader.m.role == "read"
    reader.add_task("geht nicht")
    with pytest.raises(team.TeamError) as e:
        reader.sync()
    assert e.value.code == 403
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/invite", {"role": "read"}, token=reader.m.token)
    assert st == 403


def test_edit_cannot_invite_admin_or_remove_others(server):
    haus, url = server
    owner = _new_team(haus, url)
    ed = _join(haus, url, owner, role="edit")
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/invite", {"role": "admin"}, token=ed.m.token)
    assert st == 403
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/members/{owner.m.member_id}/remove", {},
                 token=ed.m.token)
    assert st == 403
    # fremdes Mitgliedsprofil überschreiben: nicht erlaubt
    ed.change("m-" + owner.m.member_id, {"kind": "member", "name": "Gefälscht"})
    with pytest.raises(team.TeamError):
        ed.sync()


def test_removed_member_loses_access_immediately(server):
    haus, url = server
    owner = _new_team(haus, url)
    ben = _join(haus, url, owner)
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/members/{ben.m.member_id}/remove", {},
                 token=owner.m.token)
    assert st == 200
    with pytest.raises(team.TeamError) as e:
        ben.sync()
    assert e.value.code in (401, 403)


def test_last_admin_cannot_leave_or_demote(server):
    haus, url = server
    owner = _new_team(haus, url)
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/members/{owner.m.member_id}/remove", {},
                 token=owner.m.token)
    assert st == 409
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/members/{owner.m.member_id}/role",
                 {"role": "edit"}, token=owner.m.token)
    assert st == 409


def test_member_can_leave(server):
    haus, url = server
    owner = _new_team(haus, url)
    ben = _join(haus, url, owner)
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/members/{ben.m.member_id}/remove", {},
                 token=ben.m.token)
    assert st == 200
    owner.sync()
    assert [m for m in owner.state.members if m["id"] == ben.m.member_id][0]["revoked"]


def test_role_change_takes_effect(server):
    haus, url = server
    owner = _new_team(haus, url)
    ben = _join(haus, url, owner, role="read")
    st, _ = _req(haus, url, "POST", f"/api/v1/team/{owner.m.team_id}/members/{ben.m.member_id}/role",
                 {"role": "edit"}, token=owner.m.token)
    assert st == 200
    ben.sync()
    assert ben.m.role == "edit"
    ben.add_task("Jetzt geht es")
    ben.sync()


# ------------------------------------------------------------------ Abgleich

def test_two_devices_share_tasks(server):
    haus, url = server
    anna = _new_team(haus, url)
    ben = _join(haus, url, anna)
    rid = anna.add_task("Dienstplan Januar erstellen", owner="Ben", due="2026-12-15",
                        meetingTitle="Teamsitzung", meetingDate=1764590000000)
    anna.sync()
    ben.sync()
    tasks = dict(ben.tasks())
    assert tasks[rid]["text"] == "Dienstplan Januar erstellen" and tasks[rid]["owner"] == "Ben"
    ben.set_done(rid, True, "Ben")
    ben.sync()
    anna.sync()
    t = dict(anna.tasks())[rid]
    assert t["done"] is True and t["doneBy"] == "Ben" and t["updatedBy"] == ben.m.member_id
    # Team- und Mitgliedsnamen kommen verschlüsselt bei allen an
    assert ben.state.records["team"]["name"] == "Team Puckenhof"
    assert ben.state.records["m-" + anna.m.member_id]["name"] == "Anna"


def test_concurrent_changes_of_different_fields_both_survive(server):
    haus, url = server
    anna = _new_team(haus, url)
    ben = _join(haus, url, anna)
    rid = anna.add_task("Bericht schreiben", owner="offen", due="offen")
    anna.sync()
    ben.sync()
    # beide ändern gleichzeitig (offline) unterschiedliche Felder
    anna.change(rid, {"due": "2026-12-20"})
    ben.change(rid, {"owner": "Ben"})
    ben.sync()
    anna.sync()                  # bekommt 409, wendet nur „due“ auf Bens Stand an
    ben.sync()
    for s in (anna, ben):
        t = dict(s.tasks())[rid]
        assert t["due"] == "2026-12-20" and t["owner"] == "Ben", s.m.member_id


def test_many_parallel_writers_no_lost_update(server):
    haus, url = server
    anna = _new_team(haus, url)
    rid = anna.add_task("Zähler")
    anna.sync()
    sessions = [_join(haus, url, anna, name=f"P{i}") for i in range(4)]
    errors = []

    def work(s, i):
        try:
            for j in range(5):
                s.change(rid, {f"f{i}_{j}": True})
                s.sync()
        except Exception as e:  # noqa: BLE001
            errors.append(e)
    th = [threading.Thread(target=work, args=(s, i)) for i, s in enumerate(sessions)]
    for t in th:
        t.start()
    for t in th:
        t.join()
    assert not errors
    anna.sync()
    rec = anna.state.records[rid]
    assert all(rec.get(f"f{i}_{j}") for i in range(4) for j in range(5))


def test_offline_changes_kept_until_sync(server):
    haus, url = server
    anna = _new_team(haus, url)
    rid = anna.add_task("Offline angelegt")
    assert anna.state.pending and dict(anna.tasks())[rid]["text"] == "Offline angelegt"
    anna.sync()
    assert not anna.state.pending


def test_incremental_sync_only_new(server):
    haus, url = server
    anna = _new_team(haus, url)
    ben = _join(haus, url, anna)
    ben.sync()                       # eigener Profileintrag ist jetzt auch abgeholt
    seq = ben.state.seq
    anna.add_task("Neu")
    anna.sync()
    code, res = ben.transport.sync(seq)
    assert code == 200 and len(res["records"]) == 1


def test_tampered_record_is_ignored(server):
    haus, url = server
    anna = _new_team(haus, url)
    ben = _join(haus, url, anna)
    rid = anna.add_task("Echt")
    anna.sync()
    # Server (oder Angreifer mit Zugang) legt einen kaputten Eintrag ab: wird ignoriert, nichts stürzt ab
    t = haus.teams._load(anna.m.team_id)
    t["seq"] += 1
    t["records"]["t-boese"] = {"seq": t["seq"], "blob": base64.b64encode(b"x" * 60).decode(), "t": 0}
    # vertauschter Eintrag: echter Geheimtext unter anderer Kennung
    t["seq"] += 1
    t["records"]["t-kopie"] = {"seq": t["seq"], "blob": t["records"][rid]["blob"], "t": 0}
    ben.sync()
    assert "t-boese" not in ben.state.records and "t-kopie" not in ben.state.records
    assert dict(ben.tasks())[rid]["text"] == "Echt"


def test_rejects_plaintext_and_oversize(server):
    haus, url = server
    anna = _new_team(haus, url)
    st, o = _req(haus, url, "PUT", f"/api/v1/team/{anna.m.team_id}/records/t-1", {"blob": "kein base64!", "base": 0},
                 token=anna.m.token)
    assert st == 400
    st, o = _req(haus, url, "PUT", f"/api/v1/team/{anna.m.team_id}/records/t-1",
                 {"blob": base64.b64encode(b"a" * 10).decode(), "base": 0}, token=anna.m.token)
    assert st == 400
    big = base64.b64encode(b"a" * (team.MAX_BLOB)).decode()
    st, o = _req(haus, url, "PUT", f"/api/v1/team/{anna.m.team_id}/records/t-1", {"blob": big, "base": 0},
                 token=anna.m.token)
    assert st == 413
    st, o = _req(haus, url, "PUT", f"/api/v1/team/{anna.m.team_id}/records/bad%20id", {"blob": "x", "base": 0},
                 token=anna.m.token)
    assert st in (400, 404)


def test_conflict_returns_current(server):
    haus, url = server
    anna = _new_team(haus, url)
    rid = anna.add_task("A")
    anna.sync()
    blob = team.seal_record(anna.key, anna.m.team_id, rid, {"kind": "task", "text": "B"})
    st, o = _req(haus, url, "PUT", f"/api/v1/team/{anna.m.team_id}/records/{rid}", {"blob": blob, "base": 0},
                 token=anna.m.token)
    assert st == 409 and o["current"]["seq"] == anna.state.seqs[rid]


def test_delete_team(server):
    haus, url = server
    anna = _new_team(haus, url)
    ben = _join(haus, url, anna)
    st, _ = _req(haus, url, "DELETE", f"/api/v1/team/{anna.m.team_id}", token=ben.m.token)
    assert st == 403
    st, _ = _req(haus, url, "DELETE", f"/api/v1/team/{anna.m.team_id}", token=anna.m.token)
    assert st == 200
    assert not (haus.root / "teams" / f"{anna.m.team_id}.json").exists()
    with pytest.raises(team.TeamError):
        ben.sync()


def test_admin_overview_has_no_content(server):
    haus, url = server
    anna = _new_team(haus, url, "Leitungsrunde")
    anna.add_task("Vertraulich")
    anna.sync()
    st = hausserver.admin_state(haus)
    assert st["teams"][0]["teamId"] == anna.m.team_id and st["teams"][0]["members"] == 1
    page = hausserver.admin_page(haus)
    assert "Teambereiche" in page and "Leitungsrunde" not in page and "Vertraulich" not in page
    # Verwaltung kann ein Team löschen
    key = haus.cfg.data["adminKey"]
    c = hausclient.HausClient(url, haus.fingerprint)
    conn = c._conn()
    conn.request("POST", f"/admin/team-remove?t={key}", body=json.dumps({"teamId": anna.m.team_id}),
                 headers={"Content-Type": "application/json"})
    assert conn.getresponse().status == 200
    conn.close()
    assert hausserver.admin_state(haus)["teams"] == []


def test_teams_survive_restart(server, tmp_path):
    haus, url = server
    anna = _new_team(haus, url)
    rid = anna.add_task("Bleibt")
    anna.sync()
    again = team.Teams(haus.root)
    res = again.sync(anna.m.team_id, anna.m.token, 0)
    assert any(r["id"] == rid for r in res["records"])


# ------------------------------------------------------------------ Links, Web-Ansicht, nur Team

def test_invite_links_roundtrip():
    inv = team.Invite(["https://192.168.1.5:8443", "https://10.8.0.1:8443"], "ab" * 32, "0123456789abcdef",
                      "ABCDEFGHJKMN", team.new_team_key(), "Team Süd & Nord")
    back = team.parse_invite(team.invite_uri(inv))
    assert back == inv
    w = team.parse_invite(team.web_link("https://192.168.1.5:8443", inv))
    assert w.team_id == inv.team_id and w.key == inv.key and w.code == inv.code and w.name == inv.name
    assert "#" in team.web_link("https://x:1", inv).split("/team/")[1][:1]     # Geheimes nur hinter #
    with pytest.raises(ValueError):
        team.parse_invite("protokollki://team?t=zz&c=1&k=2")
    with pytest.raises(ValueError):
        team.parse_invite("https://example.org/irgendwas")


def test_web_view_served_with_strict_headers(server):
    haus, url = server
    st, body, hdr = _req(haus, url, "GET", "/team/", raw=True)
    assert st == 200 and b"team.js" in body
    csp = hdr.get("Content-Security-Policy", "")
    assert "script-src 'self'" in csp and "frame-ancestors 'none'" in csp and "connect-src 'self'" in csp
    st, js, hdr = _req(haus, url, "GET", "/team/team.js", raw=True)
    assert st == 200 and b"crypto.subtle" in js and hdr["Content-Type"].startswith("text/javascript")
    st, _, hdr = _req(haus, url, "GET", "/team", raw=True)
    assert st == 301 and hdr["Location"] == "/team/"
    assert _req(haus, url, "GET", "/team/../hausserver.json", raw=True)[0] == 404
    assert _req(haus, url, "GET", "/team/geheim.txt", raw=True)[0] == 404


def test_web_view_never_uses_innerhtml():
    from pkpc.paths import resource
    js = (resource("pkpc/ui/team") / "team.js").read_text("utf-8")
    assert "innerHTML" not in js and "eval(" not in js and "document.write" not in js


def test_team_only_mode_refuses_jobs(server, tmp_path):
    haus, url = server
    haus.team_only = True
    bearer = _device(haus, url)
    st, o = _req(haus, url, "POST", "/api/v1/jobs", {"x": 1}, bearer=bearer)
    assert st == 503 and "Teambereich" in o["error"]
    assert haus.info()["teamOnly"] is True and haus.info()["model"]["ready"] is False
    st, o = _req(haus, url, "POST", "/api/v1/team", {}, bearer=bearer)
    assert st == 200


# ------------------------------------------------------------------ Team-Postfach

def _admin(haus, url, action, body):
    key = haus.cfg.data["adminKey"]
    c = hausclient.HausClient(url, haus.fingerprint)
    conn = c._conn()
    conn.request("POST", f"/admin/{action}?t={key}", body=json.dumps(body), headers={"Content-Type": "application/json"})
    st = conn.getresponse().status
    conn.close()
    return st


def test_inbox_messages_to_all_and_to_one(server):
    haus, url = server
    anna = _new_team(haus, url)
    ben = _join(haus, url, anna, name="Ben")
    cem = _join(haus, url, anna, name="Cem")
    t = anna.add_task("Dienstplan prüfen")
    anna.send_message("Bitte bis Freitag ansehen", ref={"kind": "task", "id": t})
    anna.send_message("Nur für Ben", to=[ben.m.member_id])
    anna.sync()
    ben.sync()
    cem.sync()
    assert [m["text"] for _, m in ben.messages()] == ["Bitte bis Freitag ansehen", "Nur für Ben"]
    assert [m["text"] for _, m in cem.messages()] == ["Bitte bis Freitag ansehen"]
    assert ben.messages()[0][1]["ref"] == {"kind": "task", "id": t}
    assert ben.messages()[0][1]["from"] == anna.m.member_id
    assert ben.state.inbox is True
    # Server sieht nur Geheimtext
    raw = (haus.root / "teams" / f"{anna.m.team_id}.json").read_text("utf-8")
    assert "Freitag" not in raw and "Nur für Ben" not in raw


def test_inbox_can_be_switched_off_centrally(server):
    haus, url = server
    anna = _new_team(haus, url)
    ben = _join(haus, url, anna)
    anna.send_message("Vorher geschickt")
    anna.sync()
    assert _admin(haus, url, "settings", {"teamInbox": False}) == 200
    assert haus.teams.inbox is False and haus.cfg.data["teamInbox"] is False
    ben.sync()
    assert ben.state.inbox is False and ben.messages() == []
    rid = anna.send_message("Nachher")
    anna.add_task("Weiter möglich")
    with pytest.raises(team.TeamError) as e:
        anna.sync()
    assert e.value.code == 403 and "abgeschaltet" in e.value.msg
    # Nachricht verworfen, Aufgabe trotzdem angekommen, nichts hängt in der Warteschlange
    assert anna.state.pending == [] and rid not in anna.state.records
    ben.sync()
    assert "Weiter möglich" in [v["text"] for _, v in ben.tasks()]
    anna.sync()
    assert "abgeschaltet" in hausserver.admin_page(haus) or "Team-Postfach erlauben" in hausserver.admin_page(haus)
    # Einstellung übersteht einen Neustart
    again = hausserver.Haus(haus.root, catalog.by_id("kompakt"), _NoProcessor)
    assert again.teams.inbox is False
    assert _admin(haus, url, "settings", {"teamInbox": True}) == 200
    ben.state.seq = 0
    ben.sync()
    assert [m["text"] for _, m in ben.messages()] == ["Vorher geschickt"]


def test_inbox_messages_expire_after_90_days(server, monkeypatch):
    haus, url = server
    anna = _new_team(haus, url)
    anna.send_message("Alt")
    t = anna.add_task("Bleibt")
    anna.sync()
    f = haus.teams._load(anna.m.team_id)
    for rid, r in f["records"].items():
        r["t"] -= 91 * 86400
    res = haus.teams.sync(anna.m.team_id, anna.m.token, 0)
    ids = [r["id"] for r in res["records"]]
    assert t in ids and not any(i.startswith("n-") for i in ids)
