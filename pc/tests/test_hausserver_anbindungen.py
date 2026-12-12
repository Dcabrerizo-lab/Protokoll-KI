"""Anbindungen des Hausservers: standardmäßig aus, nur nach Freigabe am Gerät, Umfang/Gremien/Empfänger geprüft,
Inhalte korrekt bei Outlook, To Do, Planner, Teams, Notion, Slack, SMTP und Webhook, keine Inhalte im Logbuch,
keine Geheimnisse nach außen. Alle Zieldienste sind nachgebaut (tests/mock_dienste.py), es geht nichts ins Internet.
"""
import hashlib
from datetime import datetime
import hmac
import json
import logging
import os
import stat
import time
import urllib.request
import ssl

import pytest

from mock_dienste import Dienste, Smtp
from pkpc import catalog, hausclient, hausserver
from pkpc.connect import content, microsoft, net, store as store_mod, targets as tg
from pkpc.connect.content import Share
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic, meeting_to_json

from test_hausserver import FakeProcessor, paired

CID = "11111111-2222-3333-4444-555555555555"
GEHEIM = "Kontonummer DE12 3456"          # darf nie im Logbuch stehen


@pytest.fixture()
def dienste(monkeypatch):
    d = Dienste()
    monkeypatch.setattr(microsoft, "LOGIN", d.url + "/login")
    monkeypatch.setattr(microsoft, "GRAPH", d.url + "/graph")
    monkeypatch.setattr(tg, "NOTION", d.url + "/notion")
    monkeypatch.setattr(tg, "SLACK_API", d.url + "/slack/api")
    yield d
    d.close()


@pytest.fixture()
def server(tmp_path, monkeypatch):
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), FakeProcessor)
    haus.connect.sharer.sleep = lambda s: None
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    url = f"https://127.0.0.1:{srv.server_address[1]}"
    yield haus, url
    srv.shutdown()
    import shutil
    shutil.rmtree(haus.work, ignore_errors=True)     # Arbeitsordner im RAM (/dev/shm) nicht liegen lassen


def meeting(**kw) -> Meeting:
    base = dict(id="m-77", title="Teamsitzung Wohngruppe 3", created_at=int(datetime(2026, 12, 3, 10).timestamp() * 1000), status="DONE",
                location="Besprechungsraum", participants=["Anna Berg", "Max Muster"],
                speakers=[Speaker(0, "Anna Berg"), Speaker(1, "Max Muster")],
                segments=[Segment(0, 0, 5, f"Bitte die {GEHEIM} nicht ins Protokoll."),
                          Segment(1, 5, 9, "Ich kümmere mich um den Dienstplan.")],
                summary=Summary("Dienstplan und Ausflug besprochen.", [Topic("Dienstplan", ["Dezember steht"])],
                                ["Ausflug am 12.12."], ["Budget klären"]),
                tasks=[TaskItem("Dienstplan Januar erstellen", "Max Muster", "Fr., 05.12.2026", id="t1"),
                       TaskItem("Ausflug buchen", "Anna Berg", "bis Freitag", id="t2"),
                       TaskItem("Alt und erledigt", "offen", "offen", done=True, id="t3")])
    base.update(kw)
    return Meeting(**base)


def admin(haus, url, path, body=None):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
    req = urllib.request.Request(f"{url}{path}?t={haus.cfg.data['adminKey']}",
                                 data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Content-Type": "application/json"}, method="POST" if body is not None else "GET")
    try:
        with urllib.request.urlopen(req, context=ctx) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


def target(haus, kind, **kw) -> str:
    b = {"kind": kind, "label": kw.pop("label", kind), "enabled": True, "maxLevel": kw.pop("maxLevel", "wort")}
    b.update(kw)
    return haus.connect.store.save_target(b)


def share(c, tids, level="ergebnis", m=None, **kw):
    return c.share_wait(meeting_to_json(m or meeting()), tids, level, poll=0.05, **kw)


# ------------------------------------------------------------------ Grundsätze

def test_everything_off_by_default(server):
    haus, url = server
    c = paired(haus, url)
    assert c.connectors()["enabled"] is False and c.connectors()["targets"] == []
    assert c.bot()["enabled"] is False
    with pytest.raises(hausclient.HausError, match="ausgeschaltet"):
        c.share(meeting_to_json(meeting()), ["x"])
    assert not (haus.root / "anbindungen.json").exists() or not json.loads(
        store_mod.unseal((haus.root / "anbindungen.json").read_text()))["enabled"]


def test_disabled_target_and_unconfirmed_share_refused(server, dienste):
    haus, url = server
    tid = target(haus, "webhook", secrets={"url": dienste.url + "/hook/a"}, enabled=False)
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    assert c.connectors()["targets"] == []
    with pytest.raises(hausclient.HausError, match="ausgeschaltet"):
        c.share(meeting_to_json(meeting()), [tid])
    haus.connect.store.save_target({"id": tid, "enabled": True})
    st, raw = c._req("POST", "/api/v1/share", json.dumps({"meeting": meeting_to_json(meeting()),
                                                          "targets": [tid]}).encode())
    assert st == 403 and "bestätigt" in json.loads(raw)["error"]
    assert dienste.calls == []


def test_level_above_maximum_refused(server, dienste):
    haus, url = server
    tid = target(haus, "webhook", maxLevel="aufgaben", secrets={"url": dienste.url + "/hook/a"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    assert c.connectors()["targets"][0]["levels"] == ["aufgaben"]
    with pytest.raises(hausclient.HausError, match="höchstens"):
        c.share(meeting_to_json(meeting()), [tid], "wort")
    assert share(c, [tid], "aufgaben")["results"][0]["status"] == "ok"


def test_protected_group_only_to_released_targets(server, dienste):
    haus, url = server
    a = target(haus, "webhook", label="Intern", secrets={"url": dienste.url + "/hook/a"})
    b = target(haus, "webhook", label="MAV-Ablage", secrets={"url": dienste.url + "/hook/b"}, allowProtected=True)
    haus.connect.store.set_enabled(True)
    gid = haus.cfg.add_group("MAV")
    c = hausclient.HausClient(url, haus.fingerprint)
    c.pair(haus.pairing.current(gid), "Handy MAV")
    assert [t["id"] for t in c.connectors()["targets"]] == [b]
    with pytest.raises(hausclient.HausError, match="Gremium"):
        c.share(meeting_to_json(meeting()), [a])
    r = share(c, [b], "aufgaben")
    assert r["results"][0]["status"] == "ok"
    body = json.loads(dienste.of("/hook/b")[0]["raw"])
    assert body["sharedBy"] == "geschützt"              # auch der Zieldienst erfährt das Gerät nicht


def test_mail_domains_restricted(server, dienste):
    haus, url = server
    smtp = Smtp()
    try:
        tid = target(haus, "email_smtp", settings={"host": "127.0.0.1", "port": str(smtp.port), "security": "none",
                                                   "sender": "protokoll@puckenhof.de"})
        haus.connect.store.set_enabled(True)
        haus.connect.store.set_mail_domains("puckenhof.de")
        c = paired(haus, url)
        with pytest.raises(hausclient.HausError, match="nicht erlaubt"):
            c.share(meeting_to_json(meeting()), [tid], recipients=["chef@gmail.com"])
        with pytest.raises(hausclient.HausError, match="Ungültige"):
            c.share(meeting_to_json(meeting()), [tid], recipients=["kein-mail"])
        with pytest.raises(hausclient.HausError, match="Empfänger"):
            c.share(meeting_to_json(meeting()), [tid])
        r = share(c, [tid], "ergebnis", recipients=["leitung@puckenhof.de", "team@wg3.puckenhof.de"])
        assert r["results"][0]["status"] == "ok", r
        assert smtp.mails[0]["to"] == ["leitung@puckenhof.de", "team@wg3.puckenhof.de"]
        raw = smtp.mails[0]["data"].decode("utf-8", "replace")
        assert "Teamsitzung Wohngruppe 3" in raw and "multipart/alternative" in raw
        assert ".docx" in raw and ".md" in raw
        assert GEHEIM not in raw                         # Ergebnisprotokoll ohne Wortprotokoll
    finally:
        smtp.close()


def test_secrets_never_leave_server_and_file_private(server, dienste):
    haus, url = server
    target(haus, "slack", secrets={"url": dienste.url + "/hook/slack-geheim"})
    target(haus, "notion", secrets={"token": "ntn_geheim"}, settings={"databaseId": "a" * 32})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    pub = json.dumps(c.connectors())
    st, adm = admin(haus, url, "/admin/connect/state")
    assert st == 200
    for s in ("slack-geheim", "ntn_geheim"):
        assert s not in pub and s not in json.dumps(adm)
    st, page = 200, hausserver.admin_page(haus)
    assert "ntn_geheim" not in page and "slack-geheim" not in page
    if os.name != "nt":                                    # Windows kennt keine Unix-Rechte
        assert stat.S_IMODE(os.stat(haus.root / "anbindungen.json").st_mode) == 0o600
    else:                                                  # dort DPAPI: Geheimnisse nicht im Klartext (P2026-12-36)
        raw = (haus.root / "anbindungen.json").read_text()
        assert raw.startswith(store_mod.DPAPI_PREFIX) and "ntn_geheim" not in raw


def test_p36_geheimnisse_verschluesselt_und_kaputte_datei(tmp_path):
    """P2026-12-36: Klartext-Geheimnisse unter Windows; gültiges JSON ohne Objekt brach den Start ab."""
    fake = lambda data, protect: bytes(b ^ 0x5A for b in data)          # noqa: E731  (DPAPI-Ersatz)
    sealed = store_mod.seal('{"token": "geheim"}', protect=fake)
    assert sealed.startswith(store_mod.DPAPI_PREFIX) and "geheim" not in sealed
    assert store_mod.unseal(sealed, protect=fake) == '{"token": "geheim"}'
    with pytest.raises(ValueError):
        store_mod.unseal(sealed, protect=lambda d, p: None)
    for bad in ("[1, 2]", "null", '"text"', "42", store_mod.DPAPI_PREFIX + "AAAA"):
        (tmp_path / store_mod.FILE).write_text(bad, "utf-8")
        st = store_mod.Store(tmp_path)
        assert st.enabled is False and st.data["targets"] == {}


def test_p36_weiterleitung_nur_zum_selben_rechner():
    """P2026-12-36: Weiterleitung schickte den Authorization-Kopf an einen fremden Rechner."""
    import http.server
    import threading
    seen = []

    class H(http.server.BaseHTTPRequestHandler):
        def do_GET(self):  # noqa: N802
            seen.append((self.path, self.headers.get("Authorization")))
            if self.path == "/fremd":
                self.send_response(302)
                self.send_header("Location", "http://localhost:%d/ziel" % self.server.server_port)   # anderer Name
            elif self.path == "/gleich":
                self.send_response(302)
                self.send_header("Location", "/ziel")
            else:
                self.send_response(200)
            self.send_header("Content-Length", "0")
            self.end_headers()

        def log_message(self, *a):
            pass

    srv = http.server.HTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        base = f"http://127.0.0.1:{srv.server_port}"
        r = net.request("GET", base + "/gleich", headers={"Authorization": "Bearer x"}, retries=1, sleep=lambda s: None)
        assert r.status == 200 and seen[-1] == ("/ziel", "Bearer x")
        n = len(seen)
        with pytest.raises(net.ConnectorError) as e:
            net.request("GET", base + "/fremd", headers={"Authorization": "Bearer x"}, retries=1, sleep=lambda s: None)
        assert e.value.status == 302 and len(seen) == n + 1               # Ziel nie aufgerufen
    finally:
        srv.shutdown()


def test_p36_naechste_seite_nur_bei_graph(monkeypatch):
    calls = []

    class G(microsoft.Graph):
        def __init__(self):
            pass

        def get(self, path):
            calls.append(path)
            if len(calls) == 1:
                return {"value": [{"id": 1}], "@odata.nextLink": "https://boese.example/v1.0/x?$skip=1"}
            return {"value": []}

    assert G().get_all("/me/todo/lists") == [{"id": 1}] and calls == ["/me/todo/lists"]
    assert microsoft.MAX_ATTACH <= 3 * 1024 * 1024


def test_admin_endpoints_need_key(server):
    haus, url = server
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
    for p in ("/admin/connect/state", "/admin/connect/global"):
        req = urllib.request.Request(url + p + "?t=falsch", data=b"{}" if p.endswith("global") else None,
                                     method="POST" if p.endswith("global") else "GET")
        with pytest.raises(urllib.error.HTTPError) as e:
            urllib.request.urlopen(req, context=ctx)
        assert e.value.code == 403
    assert not haus.connect.store.enabled


def test_admin_page_contains_sections_and_escapes(server):
    haus, url = server
    haus.connect.store.save_target({"kind": "webhook", "label": "<script>alert(1)</script>"})
    page = hausserver.admin_page(haus)
    assert "Meeting-Bot" in page and "Anbindungen (Outlook" in page
    assert "<script>alert(1)</script>" not in page        # Daten im Skript maskiert (<)


# ------------------------------------------------------------------ Webhook

def test_webhook_signed_levels_and_retry(server, dienste):
    haus, url = server
    tid = target(haus, "webhook", secrets={"url": dienste.url + "/hook/w", "secret": "s3cr3t"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url, "Handy Anna")
    dienste.fail["/hook/w"] = [500, 429]                   # erst Fehler, dann klappt es
    r = share(c, [tid], "aufgaben")
    assert r["results"][0]["status"] == "ok", r
    calls = dienste.of("/hook/w")
    assert len(calls) == 3
    last = calls[-1]
    ts = last["headers"]["x-protokollki-timestamp"]
    sig = "sha256=" + hmac.new(b"s3cr3t", ts.encode() + b"." + last["raw"], hashlib.sha256).hexdigest()
    assert hmac.compare_digest(last["headers"]["x-protokollki-signature"], sig)
    p = json.loads(last["raw"])
    assert p["event"] == "protokoll.geteilt" and p["content"] == "aufgaben" and p["sharedBy"] == "Handy Anna"
    assert [t["id"] for t in p["tasks"]] == ["t1", "t2"]   # erledigte nicht (Standard: offene Aufgaben)
    assert p["tasks"][0]["dueDate"] == "2026-12-05" and p["tasks"][0]["owner"] == "Max Muster"
    assert "summary" not in p and "transcript" not in p and "participants" not in p["meeting"]
    share(c, [tid], "wort")
    p = json.loads(dienste.of("/hook/w")[-1]["raw"])
    assert p["summary"]["decisions"] == ["Ausflug am 12.12."] and p["transcript"][0]["speaker"] == "Anna Berg"
    assert p["meeting"]["participants"] == ["Anna Berg", "Max Muster"]


def test_webhook_selected_tasks_only(server, dienste):
    haus, url = server
    tid = target(haus, "webhook", secrets={"url": dienste.url + "/hook/w"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    share(c, [tid], "aufgaben", task_ids=["t2", "t3"])
    p = json.loads(dienste.of("/hook/w")[-1]["raw"])
    assert [t["id"] for t in p["tasks"]] == ["t2", "t3"] and "x-protokollki-signature" not in dienste.of(
        "/hook/w")[-1]["headers"]


def test_webhook_failure_reported_without_content_in_log(server, dienste, caplog):
    haus, url = server
    tid = target(haus, "webhook", secrets={"url": dienste.url + "/hook/w"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    dienste.fail["/hook/w"] = [404]
    with caplog.at_level(logging.INFO, logger="pkpc"):
        r = share(c, [tid], "wort")
    assert r["results"][0]["status"] == "fehler" and "nicht gefunden" in r["results"][0]["text"]
    assert GEHEIM not in caplog.text and "Dienstplan" not in caplog.text
    assert "Fehler" in haus.connect.store.admin_targets()[0]["lastResult"] or "nicht gefunden" in \
        haus.connect.store.admin_targets()[0]["lastResult"]


def test_url_rules():
    from pkpc.connect import net
    assert net.check_url("https://example.org/x", "W")
    assert net.check_url("http://192.168.1.20:8080/h", "W")
    for bad in ("http://example.org/x", "ftp://x", "javascript:alert(1)", "https://user:pw@example.org"):
        with pytest.raises(ValueError):
            net.check_url(bad, "W")


# ------------------------------------------------------------------ Microsoft

def ms_login(haus, dienste):
    st = haus.connect.store
    st.set_ms_app(CID, "organizations")
    lg = haus.connect.login
    p = lg.start(st)
    assert p["userCode"] == "ABCD-EFGH" and p["status"] == "warten"
    seen = []
    for _ in range(30):
        lg.state["next"] = 0
        p = lg.poll(st)
        seen.append(p["status"])
        if p["status"] != "warten":
            break
    assert p["status"] == "verbunden", seen
    assert st.ms_connected() and st.ms()["account"] == "verwaltung@puckenhof.de"
    return st


def test_microsoft_device_login_pending_slowdown_success(server, dienste):
    haus, url = server
    st = ms_login(haus, dienste)
    assert haus.connect.login.state["interval"] >= 6              # slow_down erhöht den Abstand
    assert "RT-1" not in json.dumps(admin(haus, url, "/admin/connect/state")[1])
    with pytest.raises(ValueError):
        st.set_ms_app("keine-guid", "organizations")


def test_microsoft_token_refresh_and_expired_signin(server, dienste):
    haus, url = server
    st = ms_login(haus, dienste)
    g = microsoft.Graph(st)
    dienste.expired_access.add("AT-1")                            # Dienst hält das Token für abgelaufen
    assert g.todo_lists()[0]["id"] == "L1"                        # 401 → einmal erneuern → klappt
    assert st.ms()["refreshToken"] == "RT-2"
    dienste.refresh_ok = False
    st.ms()["expires"] = 0
    with pytest.raises(microsoft.ConnectorError, match="neu anmelden"):
        g.todo_lists()
    assert not st.ms_connected()                                  # abgelaufen: abgemeldet, nichts gesendet


def test_planner_assign_due_details_no_duplicates_done(server, dienste):
    haus, url = server
    ms_login(haus, dienste)
    tid = target(haus, "planner", maxLevel="aufgaben", settings={"planId": "P1", "bucketId": "B1"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    assert c.connectors()["targets"][0]["tasksOnly"] is True
    r = share(c, [tid], "ergebnis")                               # Planner nimmt nur Aufgaben
    assert r["results"][0]["status"] == "ok" and "2 Aufgaben angelegt" in r["results"][0]["text"], r
    t1, t2 = dienste.planner_tasks["PT1"], dienste.planner_tasks["PT2"]
    assert t1["title"] == "Dienstplan Januar erstellen" and t1["dueDateTime"] == "2026-12-05T10:00:00Z"
    assert "assignments" not in t1                                # zwei „Max Muster“: lieber nicht zuweisen
    assert list(t2["assignments"]) == ["u-anna"] and t2["dueDateTime"].startswith("2026-12-04")  # Do 03.12. → „bis Freitag“
    assert "Teamsitzung Wohngruppe 3" in t1["details"]["description"]
    # erneut teilen: keine Doppelten; jetzt erledigt → percentComplete 100
    m = meeting(tasks=[TaskItem("Dienstplan Januar erstellen", "Max Muster", "Fr., 05.12.2026", done=True, id="t1"),
                       TaskItem("Ausflug buchen", "Anna Berg", "bis Freitag", id="t2")])
    r = share(c, [tid], "aufgaben", m=m, task_ids=["t1", "t2"])
    assert "0 Aufgaben angelegt" in r["results"][0]["text"] and "1 als erledigt" in r["results"][0]["text"]
    assert len(dienste.planner_tasks) == 2 and dienste.planner_tasks["PT1"]["percentComplete"] == 100
    assert not any(GEHEIM in json.dumps(c_["body"]) for c_ in dienste.calls if isinstance(c_["body"], dict))


def test_todo_create_and_complete(server, dienste):
    haus, url = server
    ms_login(haus, dienste)
    tid = target(haus, "outlook_todo", settings={"listId": "L1"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    share(c, [tid], "aufgaben", task_ids=["t1", "t3"])
    assert dienste.todo["T1"]["dueDateTime"]["dateTime"] == "2026-12-05T00:00:00"
    assert dienste.todo["T2"]["status"] == "completed"           # t3 war schon erledigt


def test_outlook_mail_and_teams_channel(server, dienste):
    haus, url = server
    ms_login(haus, dienste)
    mail = target(haus, "outlook_mail", settings={"defaultRecipients": "team@puckenhof.de"})
    teams = target(haus, "teams", maxLevel="ergebnis", settings={"teamId": "TM1", "channelId": "C1"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    r = share(c, [mail, teams], "ergebnis")
    assert [x["status"] for x in r["results"]] == ["ok", "ok"], r
    m = dienste.of("/graph/me/sendMail")[0]["body"]["message"]
    assert m["toRecipients"] == [{"emailAddress": {"address": "team@puckenhof.de"}}]
    assert {a["name"] for a in m["attachments"]} == {"Teamsitzung Wohngruppe 3.md", "Teamsitzung Wohngruppe 3.docx"}
    msg = dienste.of("/graph/teams/TM1/channels/C1/messages")[0]["body"]
    assert "Ausflug am 12.12." in msg["body"]["content"] and "<script" not in msg["body"]["content"]


def test_microsoft_targets_hidden_until_signed_in(server, dienste):
    haus, url = server
    target(haus, "outlook_todo", settings={"listId": "L1"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    assert c.connectors()["targets"] == []
    ms_login(haus, dienste)
    assert len(c.connectors()["targets"]) == 1


def test_admin_lists_for_pickers(server, dienste):
    haus, url = server
    ms_login(haus, dienste)
    st, j = admin(haus, url, "/admin/connect/ms-list", {"what": "buckets", "id": "P1"})
    assert st == 200 and j["items"] == [{"id": "B1", "name": "Aus Protokollen"}]
    st, j = admin(haus, url, "/admin/connect/ms-list", {"what": "channels", "id": "TM1"})
    assert j["items"][0]["name"] == "Protokolle"


# ------------------------------------------------------------------ Notion, Slack, Teams-Webhook

def test_notion_protocol_page_and_task_database(server, dienste):
    haus, url = server
    long_topics = [Topic(f"Thema {i}", [f"Punkt {i}." * 400]) for i in range(60)]   # > 100 Blöcke, > 2000 Zeichen
    tid = target(haus, "notion", secrets={"token": "ntn_geheim"},
                 settings={"databaseId": "https://www.notion.so/team/Protokolle-" + "a" * 32 + "?v=1",
                           "taskDatabaseId": "b" * 8 + "-" + "b" * 4 + "-" + "b" * 4 + "-" + "b" * 4 + "-" + "b" * 12})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    m = meeting(summary=Summary("Viel besprochen.", long_topics, ["B1"], []))
    r = share(c, [tid], "ergebnis", m=m)
    assert r["results"][0]["status"] == "ok", r
    page = dienste.notion_pages[0]
    assert page["parent"]["data_source_id"] == "ds-aaaaaaaa"
    assert page["properties"]["Name"]["title"][0]["text"]["content"] == "Teamsitzung Wohngruppe 3"
    assert "Datum" in page["properties"]
    assert len(dienste.notion_blocks[page["id"]]) > 100              # Rest per PATCH angehängt
    tasks = dienste.notion_pages[1:]
    assert len(tasks) == 2
    p = tasks[0]["properties"]
    assert p["Aufgabe"]["title"][0]["text"]["content"] == "Dienstplan Januar erstellen"
    assert p["Frist"]["date"]["start"] == "2026-12-05" and p["Erledigt"]["checkbox"] is False
    assert p["Verantwortlich"]["rich_text"][0]["text"]["content"] == "Max Muster"
    assert "Teamsitzung" in p["Besprechung"]["rich_text"][0]["text"]["content"]


def test_slack_webhook_and_bot_errors(server, dienste, monkeypatch):
    haus, url = server
    hook = target(haus, "slack", maxLevel="ergebnis", secrets={"url": dienste.url + "/hook/slack"})
    bot = target(haus, "slack", label="Slack Bot", maxLevel="ergebnis", secrets={"token": "xoxb-123"},
                 settings={"channel": "C0123"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    big = meeting(summary=Summary("x", [Topic(f"T{i}", ["a" * 500]) for i in range(80)], [], []))
    r = share(c, [hook, bot], "ergebnis", m=big)
    assert [x["status"] for x in r["results"]] == ["ok", "ok"], r
    assert len(dienste.of("/hook/slack")) >= 2                       # aufgeteilt (≤ 50 Blöcke)
    posts = dienste.of("/slack/api/chat.postMessage")
    assert posts[1]["body"]["thread_ts"] == "171.1"                   # Fortsetzung im Thread
    dienste.slack_ok = False
    r = share(c, [bot], "aufgaben")
    assert r["results"][0]["status"] == "fehler" and "einladen" in r["results"][0]["text"]
    with pytest.raises(ValueError):
        haus.connect.store.save_target({"kind": "slack", "secrets": {"url": "https://evil.example/x"}})
    with pytest.raises(ValueError):
        haus.connect.store.save_target({"kind": "slack", "secrets": {"token": "xoxp-user"}})


def test_teams_workflow_card_size_and_escaping(server, dienste):
    haus, url = server
    tid = target(haus, "teams_webhook", maxLevel="ergebnis", secrets={"url": dienste.url + "/hook/teams"})
    haus.connect.store.set_enabled(True)
    c = paired(haus, url)
    big = meeting(summary=Summary("<b>fett</b>", [Topic(f"T{i}", ["ä" * 900]) for i in range(80)], [], []))
    share(c, [tid], "ergebnis", m=big)
    body = dienste.of("/hook/teams")[0]["raw"]
    assert len(body) < 28000
    card = json.loads(body)["attachments"][0]
    assert card["contentType"] == "application/vnd.microsoft.card.adaptive"
    texts = [b["text"] for b in card["content"]["body"]]
    assert texts[0] == "Teamsitzung Wohngruppe 3" and texts[-1] == content.FOOTER and any("gekürzt" in t for t in texts)


def test_admin_probe_uses_no_real_data(server, dienste):
    haus, url = server
    tid = target(haus, "webhook", secrets={"url": dienste.url + "/hook/probe"})
    st, j = admin(haus, url, "/admin/connect/test", {"id": tid})
    assert st == 200 and j["ok"]
    p = json.loads(dienste.of("/hook/probe")[0]["raw"])
    assert p["meeting"]["title"] == "Probesendung Protokoll KI"


def test_share_status_belongs_to_device(server, dienste):
    haus, url = server
    tid = target(haus, "webhook", secrets={"url": dienste.url + "/hook/w"})
    haus.connect.store.set_enabled(True)
    a, b = paired(haus, url, "A"), paired(haus, url, "B")
    r = share(a, [tid], "aufgaben")
    with pytest.raises(hausclient.HausError):
        b.share_status(r["shareId"])
    job = haus.connect.sharer.jobs[r["shareId"]]
    assert job.done and "meeting" not in json.dumps(job.public())


def test_markdown_escapes_and_split():
    s = Share(meeting(title="A *fett* [Link](x)"), "ergebnis")
    md = content.markdown(s)
    assert "\\*fett\\*" in md and "\\[Link\\]" in md
    parts = content.split_text("wort " * 1000, 300)
    assert all(len(p) <= 300 for p in parts) and "".join(parts).replace(" ", "") == ("wort" * 1000)


def _browser_ok():
    from pkpc.meetingbot import browser
    return browser.available()[0]


@pytest.mark.skipif(not _browser_ok(), reason="Playwright/Chromium fehlt")
def test_admin_page_scripts_work_in_browser(server, dienste):
    """Verwaltungsseite im echten Browser: keine Skriptfehler, Ziel anlegen, Hauptschalter, Bot-Einstellungen."""
    from playwright.sync_api import sync_playwright
    haus, url = server
    errors = []
    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path=os.environ.get("PK_BOT_CHROMIUM") or None)
        page = b.new_page(ignore_https_errors=True)
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.on("dialog", lambda d: d.accept())
        page.goto(f"{url}/admin?t={haus.cfg.data['adminKey']}")
        assert page.locator("#conBox").inner_text().strip() and page.locator("#botBox").inner_text().strip()
        page.select_option("#conKind", "webhook")
        page.click("text=Neues Ziel")
        page.fill("#cfLabel", "Ablage im Haus")
        page.check("#cfOn")
        page.fill(".cx[data-n='url']", dienste.url + "/hook/admin")
        page.click("#conForm >> text=Speichern")
        # ohne wait_for_function: die Verwaltungsseite verbietet per CSP das Auswerten von Text als Skript (P2026-12-44)
        page.locator("#conBox", has_text="Ablage im Haus").wait_for()
        page.locator("#conBox input[type=checkbox]").first.check()        # Anbindungen erlauben (bestätigt)
        page.wait_for_timeout(500)
        page.locator("#botOn").check()
        page.wait_for_timeout(500)
        b.close()
    assert errors == [], errors
    st = haus.connect.store
    assert st.enabled and st.admin_targets()[0]["label"] == "Ablage im Haus" and st.admin_targets()[0]["enabled"]
    assert st.target(st.admin_targets()[0]["id"])["secrets"]["url"].endswith("/hook/admin")
    assert haus.bots.enabled
