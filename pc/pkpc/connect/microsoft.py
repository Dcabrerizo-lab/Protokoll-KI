"""Microsoft 365 über Microsoft Graph: Anmeldung per Gerätecode (kein offener Port, keine Weiterleitungsadresse
nötig – passt zum Hausserver ohne Internetadresse), E-Mail, To Do, Planner, Teams-Kanal, Kalender (Meeting-Bot).

Die Einrichtung braucht eine eigene App-Registrierung in Microsoft Entra ID (öffentlicher Client, Gerätecode
erlaubt), siehe docs/hausserver-anbindungen.md. Basisadressen sind für Tests per Umgebungsvariable änderbar.
"""
from __future__ import annotations

import base64
import json
import os
import threading
import time
import urllib.parse

from . import net
from .net import ConnectorError

LOGIN = os.environ.get("PK_MS_LOGIN", "https://login.microsoftonline.com").rstrip("/")
GRAPH = os.environ.get("PK_MS_GRAPH", "https://graph.microsoft.com/v1.0").rstrip("/")
SCOPES = ("offline_access User.Read User.ReadBasic.All Mail.Send Tasks.ReadWrite Team.ReadBasic.All "
          "Channel.ReadBasic.All ChannelMessage.Send Calendars.Read")
SERVICE = "Microsoft 365"
MAX_ATTACH = 3 * 1024 * 1024        # Rohgröße aller Anhänge einer Mail über Graph (Base64 wird ~4 MB)
TIMEZONE = "W. Europe Standard Time"     # Windows-Zeitzonenname, den To Do erwartet


class DeviceLogin:
    """Laufende Anmeldung per Gerätecode (eine zur Zeit)."""

    def __init__(self):
        self.lock = threading.Lock()
        self.state: dict = {}

    def start(self, store, sleep=time.sleep) -> dict:
        ms = store.ms()
        if not ms.get("clientId"):
            raise ConnectorError("Microsoft 365: zuerst die Anwendungs-ID (Client-ID) eintragen")
        r = net.request("POST", f"{LOGIN}/{ms.get('tenant') or 'organizations'}/oauth2/v2.0/devicecode",
                        form={"client_id": ms["clientId"], "scope": SCOPES}, service=SERVICE, sleep=sleep)
        b = r.json()
        if not b.get("device_code"):
            raise ConnectorError("Microsoft 365: keine Anmeldung möglich (Gerätecode-Fluss in der App-Registrierung "
                                 "erlauben: „Öffentliche Clientflows zulassen“)")
        with self.lock:
            self.state = {"deviceCode": b["device_code"], "userCode": b.get("user_code", ""),
                          "url": b.get("verification_uri") or "https://microsoft.com/devicelogin",
                          "expires": time.time() + float(b.get("expires_in") or 900),
                          "interval": max(1.0, float(b.get("interval") or 5)), "status": "warten", "next": 0.0}
            return self.public()

    def public(self) -> dict:
        s = self.state
        if not s:
            return {"status": "keine"}
        return {"status": s["status"], "userCode": s.get("userCode", ""), "url": s.get("url", ""),
                "validSec": max(0, int(s.get("expires", 0) - time.time())), "error": s.get("error", "")}

    def poll(self, store, sleep=time.sleep) -> dict:
        """Einmal nachfragen (die Verwaltungsseite ruft das alle paar Sekunden auf)."""
        with self.lock:
            s = self.state
            if not s or s["status"] != "warten":
                return self.public()
            if time.time() > s["expires"]:
                s["status"], s["error"] = "abgelaufen", "Code abgelaufen, bitte neu starten"
                return self.public()
            if time.time() < s["next"]:
                return self.public()
            ms = store.ms()
            try:
                r = net.request("POST", f"{LOGIN}/{ms.get('tenant') or 'organizations'}/oauth2/v2.0/token",
                                form={"grant_type": "urn:ietf:params:oauth:grant-type:device_code",
                                      "client_id": ms.get("clientId", ""), "device_code": s["deviceCode"]},
                                service=SERVICE, ok=(200, 400), retries=2, sleep=sleep)
            except ConnectorError as e:
                s["next"] = time.time() + s["interval"]
                s["error"] = str(e)
                return self.public()
            b = r.json()
            if r.status == 200 and b.get("access_token"):
                store.ms_store_tokens(b, account="")
                s["status"], s["error"] = "verbunden", ""
                s.pop("deviceCode", None)
            else:
                err = b.get("error", "")
                if err == "authorization_pending":
                    s["next"] = time.time() + s["interval"]
                elif err == "slow_down":
                    s["interval"] += 5
                    s["next"] = time.time() + s["interval"]
                elif err in ("authorization_declined", "access_denied"):
                    s["status"], s["error"] = "abgelehnt", "Anmeldung abgelehnt"
                elif err in ("expired_token", "code_expired"):
                    s["status"], s["error"] = "abgelaufen", "Code abgelaufen, bitte neu starten"
                else:
                    s["status"] = "fehler"
                    s["error"] = net.describe(400, SERVICE, b)
            done = s["status"] == "verbunden"
        if done:
            try:                                   # Kontoname nur zur Anzeige auf der Verwaltungsseite
                me = Graph(store, sleep=sleep).get("/me?$select=displayName,userPrincipalName")
                store.ms().update(account=me.get("userPrincipalName") or me.get("displayName") or "")
                store.save()
            except ConnectorError:
                pass
        return self.public()


class Graph:
    def __init__(self, store, sleep=time.sleep):
        self.store = store
        self.sleep = sleep

    def token(self, force: bool = False) -> str:
        ms = self.store.ms()
        if not ms.get("refreshToken"):
            raise ConnectorError("Microsoft 365: nicht angemeldet (Verwaltungsseite → Anbindungen → Anmelden)",
                                 auth=True)
        if not force and ms.get("accessToken") and time.time() < float(ms.get("expires") or 0):
            return ms["accessToken"]
        try:
            r = net.request("POST", f"{LOGIN}/{ms.get('tenant') or 'organizations'}/oauth2/v2.0/token",
                            form={"grant_type": "refresh_token", "client_id": ms["clientId"],
                                  "refresh_token": ms["refreshToken"], "scope": SCOPES},
                            service=SERVICE, sleep=self.sleep)
        except ConnectorError as e:
            if e.status in (400, 401):
                self.store.ms_sign_out()
                raise ConnectorError("Microsoft 365: Anmeldung abgelaufen, bitte auf der Verwaltungsseite neu "
                                     "anmelden", e.status, auth=True) from e
            raise
        self.store.ms_store_tokens(r.json())
        return self.store.ms()["accessToken"]

    def call(self, method: str, path: str, body=None, headers: dict | None = None, ok=(200, 201, 202, 204)):
        url = path if path.startswith("http") else GRAPH + path
        for attempt in range(2):
            h = {"Authorization": f"Bearer {self.token(force=attempt > 0)}"}
            h.update(headers or {})
            try:
                return net.request(method, url, headers=h, json_body=body, service=SERVICE, sleep=self.sleep, ok=ok)
            except ConnectorError as e:
                if e.status == 401 and attempt == 0:
                    continue                        # Token abgelaufen: einmal erneuern
                raise
        raise ConnectorError(f"{SERVICE}: Anmeldung ungültig", 401, auth=True)

    def get(self, path: str) -> dict:
        return self.call("GET", path).json()

    def get_all(self, path: str, limit: int = 500) -> list[dict]:
        out: list[dict] = []
        url = path
        while url and len(out) < limit:
            b = self.get(url)
            out += b.get("value") or []
            nxt = b.get("@odata.nextLink") or ""
            # Folgeseite nur bei Microsoft Graph abrufen (sonst ginge das Zugangstoken an eine fremde Adresse)
            url = nxt if isinstance(nxt, str) and nxt.startswith(GRAPH + "/") else ""
        return out[:limit]

    # ---------------------------------------------------- Auswahllisten für die Verwaltungsseite
    def todo_lists(self) -> list[dict]:
        return [{"id": x["id"], "name": x.get("displayName", "")} for x in self.get_all("/me/todo/lists")]

    def plans(self) -> list[dict]:
        return [{"id": x["id"], "name": x.get("title", "")} for x in self.get_all("/me/planner/plans")]

    def buckets(self, plan_id: str) -> list[dict]:
        return [{"id": x["id"], "name": x.get("name", "")}
                for x in self.get_all(f"/planner/plans/{_seg(plan_id)}/buckets")]

    def teams(self) -> list[dict]:
        return [{"id": x["id"], "name": x.get("displayName", "")} for x in self.get_all("/me/joinedTeams")]

    def channels(self, team_id: str) -> list[dict]:
        return [{"id": x["id"], "name": x.get("displayName", "")}
                for x in self.get_all(f"/teams/{_seg(team_id)}/channels")]

    # ---------------------------------------------------- Aktionen
    def send_mail(self, to: list[str], subject: str, html: str, attachments: list[tuple[str, str, bytes]]) -> None:
        msg = {"subject": subject[:255], "body": {"contentType": "HTML", "content": html},
               "toRecipients": [{"emailAddress": {"address": a}} for a in to]}
        if attachments:
            # Graph nimmt Anhänge in einer Anfrage nur bis etwa 3 MB an (Base64 + Rest der Nachricht < 4 MB)
            if sum(len(d) for _, _, d in attachments) > MAX_ATTACH:
                raise ConnectorError(f"{SERVICE}: Anhänge zu groß für den Versand (höchstens 3 MB). Bitte ohne "
                                     "Anhang senden oder den Ergebnisumfang verringern.", 413)
            msg["attachments"] = [{"@odata.type": "#microsoft.graph.fileAttachment", "name": n, "contentType": ct,
                                   "contentBytes": base64.b64encode(data).decode()} for n, ct, data in attachments]
        self.call("POST", "/me/sendMail", {"message": msg, "saveToSentItems": True})

    def todo_create(self, list_id: str, title: str, body: str, due_iso: str) -> str:
        b = {"title": title[:255], "body": {"content": body, "contentType": "text"}}
        if due_iso:
            b["dueDateTime"] = {"dateTime": f"{due_iso}T00:00:00", "timeZone": TIMEZONE}
        return self.call("POST", f"/me/todo/lists/{_seg(list_id)}/tasks", b).json().get("id", "")

    def todo_complete(self, list_id: str, task_id: str) -> None:
        self.call("PATCH", f"/me/todo/lists/{_seg(list_id)}/tasks/{_seg(task_id)}", {"status": "completed"})

    def find_user(self, name: str) -> str | None:
        """Eindeutige Person zum Namen aus dem Protokoll, sonst None (lieber nicht zuweisen als falsch)."""
        name = name.strip()
        if len(name) < 3:
            return None
        q = urllib.parse.quote(f"displayName eq '{name.replace(chr(39), chr(39) * 2)}'")
        try:
            items = self.get(f"/users?$filter={q}&$select=id,displayName&$top=2").get("value") or []
        except ConnectorError:
            return None
        return items[0]["id"] if len(items) == 1 else None

    def planner_create(self, plan_id: str, bucket_id: str, title: str, description: str, due_iso: str,
                       assignee: str | None) -> str:
        b: dict = {"planId": plan_id, "title": title[:255]}
        if bucket_id:
            b["bucketId"] = bucket_id
        if due_iso:
            b["dueDateTime"] = f"{due_iso}T10:00:00Z"
        if assignee:
            b["assignments"] = {assignee: {"@odata.type": "#microsoft.graph.plannerAssignment", "orderHint": " !"}}
        tid = self.call("POST", "/planner/tasks", b).json().get("id", "")
        if tid and description:
            for attempt in range(3):            # Details entstehen bei Planner manchmal erst kurz danach
                try:
                    det = self.call("GET", f"/planner/tasks/{_seg(tid)}/details")
                    etag = det.json().get("@odata.etag") or det.header("ETag")
                    self.call("PATCH", f"/planner/tasks/{_seg(tid)}/details", {"description": description[:30000]},
                              headers={"If-Match": etag})
                    break
                except ConnectorError as e:
                    if e.status not in (404, 409, 412) or attempt == 2:
                        break                   # Aufgabe steht, Beschreibung ist Zugabe
                    self.sleep(1.0)
        return tid

    def planner_complete(self, task_id: str) -> None:
        r = self.call("GET", f"/planner/tasks/{_seg(task_id)}")
        etag = r.json().get("@odata.etag") or r.header("ETag")
        self.call("PATCH", f"/planner/tasks/{_seg(task_id)}", {"percentComplete": 100}, headers={"If-Match": etag})

    def channel_message(self, team_id: str, channel_id: str, subject: str, html: str) -> None:
        self.call("POST", f"/teams/{_seg(team_id)}/channels/{_seg(channel_id)}/messages",
                  {"subject": subject[:250], "body": {"contentType": "html", "content": html}})

    def calendar_view(self, start_iso: str, end_iso: str) -> list[dict]:
        q = urllib.parse.urlencode({"startDateTime": start_iso, "endDateTime": end_iso,
                                    "$select": "id,subject,start,end,categories,onlineMeeting,isOnlineMeeting,"
                                               "isCancelled,body,location", "$top": "50"})
        return self.get_all(f"/me/calendarView?{q}", limit=200)


def _seg(v: str) -> str:
    return urllib.parse.quote(str(v), safe="")


def json_dumps(o) -> str:
    return json.dumps(o, ensure_ascii=False)
