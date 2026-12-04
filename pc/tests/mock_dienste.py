"""Nachgebaute Zieldienste für die Tests der Anbindungen (Microsoft-Anmeldung und Graph, Notion, Slack, Webhook,
SMTP). Sie prüfen die Anfragen streng (Kopfzeilen, Pflichtfelder, Grenzen) wie die echten Dienste und
protokollieren alles für die Prüfungen in den Tests.
"""
from __future__ import annotations

import json
import socketserver
import threading
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Dienste:
    def __init__(self):
        self.calls: list[dict] = []
        self.fail: dict[str, list[int]] = {}       # Pfad-Anfang → Statusfolge (z. B. [500, 429])
        self.device_polls = ["authorization_pending", "slow_down", "ok"]
        self.tokens = {"access": "AT-1", "refresh": "RT-1"}
        self.expired_access: set[str] = set()
        self.refresh_ok = True
        self.users = {"Anna Berg": ["u-anna"], "Max Muster": ["u-max1", "u-max2"]}
        self.planner_tasks: dict[str, dict] = {}
        self.todo: dict[str, dict] = {}
        self.notion_pages: list[dict] = []
        self.notion_blocks: dict[str, list] = {}
        self.slack_ok = True
        self.slack_error = "not_in_channel"
        self.calendar: list[dict] = []
        self.n = 0
        d = self

        class H(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *a):
                pass

            def _body(self):
                n = int(self.headers.get("Content-Length") or 0)
                return self.rfile.read(n) if n else b""

            def _send(self, code, obj=None, headers=None):
                b = json.dumps(obj).encode() if obj is not None else b""
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(b)))
                for k, v in (headers or {}).items():
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(b)

            def do_GET(self):
                d.handle(self, "GET", b"")

            def do_POST(self):
                d.handle(self, "POST", self._body())

            def do_PATCH(self):
                d.handle(self, "PATCH", self._body())

        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.url = f"http://127.0.0.1:{self.srv.server_address[1]}"
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()

    def close(self):
        self.srv.shutdown()

    def of(self, prefix: str) -> list[dict]:
        return [c for c in self.calls if c["path"].startswith(prefix)]

    # ------------------------------------------------------------------ Verteilung
    def handle(self, h, method, raw):
        u = urllib.parse.urlparse(h.path)
        path = u.path
        ctype = h.headers.get("Content-Type", "")
        if "json" in ctype:
            body = json.loads(raw or b"{}")
        elif "x-www-form-urlencoded" in ctype:
            body = {k: v[0] for k, v in urllib.parse.parse_qs(raw.decode()).items()}
        else:
            body = raw
        call = {"method": method, "path": path, "query": urllib.parse.parse_qs(u.query), "body": body,
                "headers": {k.lower(): v for k, v in h.headers.items()}, "raw": raw}
        self.calls.append(call)
        for pre, seq in self.fail.items():
            if path.startswith(pre) and seq:
                code = seq.pop(0)
                return h._send(code, {"error": {"code": "x", "message": f"Simuliert {code}"}},
                               {"Retry-After": "0"} if code == 429 else None)
        if path.startswith("/login/"):
            return self.login(h, path, body)
        if path.startswith("/graph/"):
            auth = h.headers.get("Authorization", "")
            tok = auth[7:] if auth.startswith("Bearer ") else ""
            if tok != self.tokens["access"] or tok in self.expired_access:
                return h._send(401, {"error": {"code": "InvalidAuthenticationToken", "message": "expired"}})
            return self.graph(h, method, path[len("/graph"):], call["query"], body)
        if path.startswith("/notion/"):
            return self.notion(h, method, path[len("/notion"):], body)
        if path.startswith("/slack/"):
            return self.slack(h, path, body)
        if path.startswith("/hook/"):
            return h._send(200, {"ok": True})
        return h._send(404, {"error": "unbekannt"})

    # ------------------------------------------------------------------ Microsoft-Anmeldung
    def login(self, h, path, body):
        assert body.get("client_id") == "11111111-2222-3333-4444-555555555555", body
        if path.endswith("/devicecode"):
            assert "offline_access" in body["scope"] and "Tasks.ReadWrite" in body["scope"]
            return h._send(200, {"device_code": "DC-1", "user_code": "ABCD-EFGH", "expires_in": 900, "interval": 1,
                                 "verification_uri": "https://microsoft.com/devicelogin"})
        if body.get("grant_type") == "urn:ietf:params:oauth:grant-type:device_code":
            assert body["device_code"] == "DC-1"
            nxt = self.device_polls.pop(0) if self.device_polls else "ok"
            if nxt != "ok":
                return h._send(400, {"error": nxt, "error_description": nxt})
            return h._send(200, {"access_token": self.tokens["access"], "refresh_token": self.tokens["refresh"],
                                 "expires_in": 3600, "token_type": "Bearer"})
        if body.get("grant_type") == "refresh_token":
            if not self.refresh_ok or body.get("refresh_token") != self.tokens["refresh"]:
                return h._send(400, {"error": "invalid_grant", "error_description": "AADSTS70000 abgelaufen"})
            self.n += 1
            self.tokens = {"access": f"AT-{self.n + 1}", "refresh": f"RT-{self.n + 1}"}
            return h._send(200, {"access_token": self.tokens["access"], "refresh_token": self.tokens["refresh"],
                                 "expires_in": 3600})
        return h._send(400, {"error": "unsupported_grant_type"})

    # ------------------------------------------------------------------ Graph
    def graph(self, h, method, path, q, body):
        if path == "/me" or path.startswith("/me?"):
            return h._send(200, {"displayName": "Verwaltung", "userPrincipalName": "verwaltung@puckenhof.de"})
        if path == "/me/sendMail" and method == "POST":
            msg = body["message"]
            assert msg["subject"] and msg["body"]["contentType"] == "HTML"
            assert all("@" in r["emailAddress"]["address"] for r in msg["toRecipients"])
            for a in msg.get("attachments", []):
                assert a["@odata.type"] == "#microsoft.graph.fileAttachment" and a["contentBytes"]
            return h._send(202)
        if path == "/me/todo/lists":
            return h._send(200, {"value": [{"id": "L1", "displayName": "Aufgaben"}]})
        if path.startswith("/me/todo/lists/L1/tasks"):
            if method == "POST":
                assert len(body["title"]) <= 255 and body["body"]["contentType"] == "text"
                if "dueDateTime" in body:
                    assert body["dueDateTime"]["dateTime"].endswith("T00:00:00") and body["dueDateTime"]["timeZone"]
                tid = f"T{len(self.todo) + 1}"
                self.todo[tid] = dict(body, status="notStarted")
                return h._send(201, {"id": tid})
            tid = path.rsplit("/", 1)[1]
            self.todo[tid]["status"] = body["status"]
            return h._send(200, {"id": tid})
        if path == "/me/planner/plans":
            return h._send(200, {"value": [{"id": "P1", "title": "Puckenhof Team"}]})
        if path == "/planner/plans/P1/buckets":
            return h._send(200, {"value": [{"id": "B1", "name": "Aus Protokollen"}]})
        if path == "/users":
            f = q.get("$filter", [""])[0]
            name = f.split("'", 1)[1].rsplit("'", 1)[0].replace("''", "'")
            return h._send(200, {"value": [{"id": i, "displayName": name} for i in self.users.get(name, [])][:2]})
        if path == "/planner/tasks" and method == "POST":
            assert body["planId"] == "P1" and len(body["title"]) <= 255
            if "dueDateTime" in body:
                assert body["dueDateTime"].endswith("Z")
            for uid, a in (body.get("assignments") or {}).items():
                assert a["@odata.type"] == "#microsoft.graph.plannerAssignment" and a["orderHint"]
            tid = f"PT{len(self.planner_tasks) + 1}"
            self.planner_tasks[tid] = dict(body, percentComplete=0, etag='W/"1"', details={})
            return h._send(201, {"id": tid})
        if path.startswith("/planner/tasks/"):
            parts = path.split("/")
            t = self.planner_tasks[parts[3]]
            if path.endswith("/details"):
                if method == "GET":
                    return h._send(200, {"@odata.etag": 'W/"d1"', "description": ""})
                assert h.headers.get("If-Match") == 'W/"d1"'
                t["details"] = body
                return h._send(204)
            if method == "GET":
                return h._send(200, {"@odata.etag": t["etag"], "id": parts[3]})
            assert h.headers.get("If-Match") == t["etag"]
            t["percentComplete"] = body["percentComplete"]
            return h._send(204)
        if path == "/me/joinedTeams":
            return h._send(200, {"value": [{"id": "TM1", "displayName": "Leitung"}]})
        if path == "/teams/TM1/channels":
            return h._send(200, {"value": [{"id": "C1", "displayName": "Protokolle"}],
                                 "@odata.nextLink": None})
        if path == "/teams/TM1/channels/C1/messages" and method == "POST":
            assert body["body"]["contentType"] == "html" and len(body["body"]["content"]) < 28000
            return h._send(201, {"id": "msg1"})
        if path == "/me/calendarView":
            assert "startDateTime" in q and "endDateTime" in q
            return h._send(200, {"value": self.calendar})
        return h._send(404, {"error": {"code": "NotFound", "message": path}})

    # ------------------------------------------------------------------ Notion
    def notion(self, h, method, path, body):
        assert h.headers.get("Notion-Version") == "2025-09-03"
        assert h.headers.get("Authorization") == "Bearer ntn_geheim"
        if path.startswith("/databases/") and method == "GET":
            dbid = path.rsplit("/", 1)[1]
            return h._send(200, {"id": dbid, "data_sources": [{"id": f"ds-{dbid[:8]}", "name": "x"}]})
        if path.startswith("/data_sources/"):
            if "aaaaaaaa" in path:
                return h._send(200, {"properties": {"Name": {"type": "title"}, "Datum": {"type": "date"},
                                                    "Notiz": {"type": "rich_text"}}})
            return h._send(200, {"properties": {"Aufgabe": {"type": "title"}, "Frist": {"type": "date"},
                                                "Erledigt": {"type": "checkbox"},
                                                "Verantwortlich": {"type": "rich_text"},
                                                "Besprechung": {"type": "rich_text"}}})
        if path == "/pages" and method == "POST":
            assert body["parent"]["type"] == "data_source_id"
            ch = body.get("children", [])
            assert len(ch) <= 100
            for b in ch:
                for rt in b[b["type"]].get("rich_text", []):
                    assert len(rt["text"]["content"]) <= 2000
            pid = f"page-{len(self.notion_pages) + 1}"
            self.notion_pages.append(dict(body, id=pid))
            self.notion_blocks[pid] = list(ch)
            return h._send(200, {"id": pid})
        if path.startswith("/blocks/") and method == "PATCH":
            pid = path.split("/")[2]
            assert len(body["children"]) <= 100
            self.notion_blocks[pid] += body["children"]
            return h._send(200, {"results": []})
        if path.startswith("/pages/") and method == "PATCH":
            pid = path.split("/")[2]
            for p in self.notion_pages:
                if p["id"] == pid:
                    p["properties"].update(body["properties"])
            return h._send(200, {"id": pid})
        return h._send(404, {"message": "unbekannt"})

    # ------------------------------------------------------------------ Slack
    def slack(self, h, path, body):
        assert len(body["blocks"]) <= 50
        for b in body["blocks"]:
            if b["type"] == "section":
                assert len(b["text"]["text"]) <= 3000
        if path == "/slack/api/chat.postMessage":
            assert h.headers.get("Authorization") == "Bearer xoxb-123"
            if not self.slack_ok:
                return h._send(200, {"ok": False, "error": self.slack_error})
            return h._send(200, {"ok": True, "ts": "171.1"})
        return h._send(200, {"ok": True})


# ------------------------------------------------------------------ SMTP (nur das Nötigste, ohne TLS)

class Smtp:
    def __init__(self):
        self.mails: list[dict] = []
        outer = self

        class H(socketserver.StreamRequestHandler):
            def handle(self):
                w = lambda s: self.wfile.write((s + "\r\n").encode())   # noqa: E731
                w("220 test ESMTP")
                frm, rcpt = "", []
                while True:
                    line = self.rfile.readline().decode(errors="replace").strip()
                    if not line:
                        return
                    up = line.upper()
                    if up.startswith(("EHLO", "HELO")):
                        w("250-test")
                        w("250 SIZE 10000000")
                    elif up.startswith("MAIL FROM"):
                        frm = line.split(":", 1)[1].strip()
                        w("250 OK")
                    elif up.startswith("RCPT TO"):
                        rcpt.append(line.split(":", 1)[1].strip().strip("<>"))
                        w("250 OK")
                    elif up == "DATA":
                        w("354 go")
                        data = []
                        while True:
                            ln = self.rfile.readline()
                            if ln in (b".\r\n", b".\n", b""):
                                break
                            data.append(ln)
                        outer.mails.append({"from": frm, "to": rcpt, "data": b"".join(data)})
                        w("250 OK")
                    elif up == "QUIT":
                        w("221 bye")
                        return
                    else:
                        w("250 OK")

        class S(socketserver.ThreadingTCPServer):
            allow_reuse_address = True
            daemon_threads = True

        self.srv = S(("127.0.0.1", 0), H)
        self.port = self.srv.server_address[1]
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()

    def close(self):
        self.srv.shutdown()
