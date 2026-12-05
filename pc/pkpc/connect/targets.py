"""Senden an die einzelnen Zieldienste. Jede Funktion bekommt den freigegebenen Umfang (content.Share) und gibt
eine kurze Ergebniszeile ohne Inhalte zurück (für Gerät, Verwaltungsseite und Logbuch).
"""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import smtplib
import ssl
import tempfile
import time
from email.message import EmailMessage
from email.utils import formataddr, make_msgid
from pathlib import Path

from . import content, microsoft, net
from .content import Share
from .net import ConnectorError

NOTION = os.environ.get("PK_NOTION_API", "https://api.notion.com/v1").rstrip("/")
NOTION_VERSION = "2025-09-03"
SLACK_API = os.environ.get("PK_SLACK_API", "https://slack.com/api").rstrip("/")
SMTP_TIMEOUT = 30


# ------------------------------------------------------------------ Prüfen beim Speichern

def validate(kind: str, t: dict) -> None:
    s, sec = t.get("settings", {}), t.get("secrets", {})
    if kind in ("teams_webhook", "webhook") and sec.get("url"):
        net.check_url(sec["url"], "Webhook")
    if kind == "slack":
        if sec.get("url"):
            u = net.check_url(sec["url"], "Slack-Webhook")
            if not u.startswith("https://hooks.slack.com/") and not net.is_private_host(u) \
                    and not os.environ.get("PK_SLACK_ANY_HOOK"):
                raise ValueError("Slack-Webhook: Adresse beginnt mit https://hooks.slack.com/")
        if sec.get("token") and not sec["token"].startswith("xoxb-"):
            raise ValueError("Slack: Bot-Token beginnt mit xoxb-")
    if kind == "notion":
        for k in ("databaseId", "taskDatabaseId"):
            if s.get(k):
                s[k] = notion_id(s[k])
    if kind == "email_smtp":
        if s.get("port"):
            p = int(s["port"])
            if not 1 <= p <= 65535:
                raise ValueError("SMTP: Port ungültig")
            s["port"] = str(p)
        if s.get("security") and s["security"] not in ("starttls", "ssl", "none"):
            raise ValueError("SMTP: Verschlüsselung starttls, ssl oder none")
        if s.get("security") == "none" and s.get("host") and not net.is_private_host("http://" + s["host"]):
            raise ValueError("SMTP: ohne Verschlüsselung nur zu einem Mailserver im eigenen Netz")


def ready(kind: str, t: dict) -> str:
    """Leer = sendebereit, sonst was fehlt (für die Verwaltungsseite)."""
    s, sec = t.get("settings", {}), t.get("secrets", {})
    need = {
        "outlook_todo": [("listId", s)], "planner": [("planId", s)],
        "teams": [("teamId", s), ("channelId", s)], "teams_webhook": [("url", sec)],
        "notion": [("token", sec)], "webhook": [("url", sec)],
        "email_smtp": [("host", s), ("sender", s)],
    }.get(kind, [])
    missing = [k for k, d in need if not d.get(k)]
    if kind == "notion" and not (s.get("databaseId") or s.get("taskDatabaseId")):
        missing.append("databaseId")
    if kind == "slack" and not (sec.get("url") or (sec.get("token") and s.get("channel"))):
        missing.append("url oder token+channel")
    return ", ".join(missing)


def notion_id(v: str) -> str:
    """Notion-Kennung aus Link oder Kennung (32 Hexzeichen, mit oder ohne Bindestriche)."""
    v = v.strip()
    m = re.findall(r"[0-9a-fA-F]{32}|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", v)
    if not m:
        raise ValueError("Notion: Datenbank-Link oder Kennung (32 Zeichen) eintragen")
    h = m[-1].replace("-", "").lower()
    return f"{h[:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:]}"


# ------------------------------------------------------------------ Aufgaben-Ziele mit Doppelten-Schutz

def _task_loop(s: Share, tid: str, store, create, complete) -> str:
    """Neue Aufgaben anlegen, schon übertragene überspringen bzw. als erledigt markieren."""
    made = skipped = closed = failed = 0
    first_err = ""
    ts = s.tasks()
    if not ts:
        return "keine Aufgaben ausgewählt"
    for t in ts:
        prev = store.sent_get(tid, s.meeting.id, t.id)
        try:
            if prev:
                if t.done and not prev.get("done") and complete:
                    complete(prev["ext"])
                    store.sent_put(tid, s.meeting.id, t.id, prev["ext"], done=True)
                    closed += 1
                else:
                    skipped += 1
                continue
            ext = create(t)
            if ext and t.done and complete:
                complete(ext)
            store.sent_put(tid, s.meeting.id, t.id, ext or "?", done=t.done)
            made += 1
        except ConnectorError as e:
            if e.auth:
                raise
            failed += 1
            first_err = first_err or str(e)
    parts = [f"{made} Aufgabe{'n' if made != 1 else ''} angelegt"]
    if closed:
        parts.append(f"{closed} als erledigt markiert")
    if skipped:
        parts.append(f"{skipped} schon vorhanden")
    if failed:
        if not made and not closed:
            raise ConnectorError(first_err or "Aufgaben nicht übertragen")
        parts.append(f"{failed} fehlgeschlagen ({first_err})")
    return ", ".join(parts)


# ------------------------------------------------------------------ Microsoft

def send_outlook_mail(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    to = s.recipients or _default_recips(t)
    if not to:
        raise ConnectorError("E-Mail: keine Empfänger angegeben")
    microsoft.Graph(store, sleep).send_mail(to, f"Protokoll: {s.title} ({s.date:%d.%m.%Y})", content.html_body(s),
                                            _attachments(s, t))
    return f"E-Mail an {len(to)} Empfänger gesendet"


def send_outlook_todo(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    g, lid = microsoft.Graph(store, sleep), t["settings"]["listId"]
    return _task_loop(s, tid, store,
                      lambda x: g.todo_create(lid, x.text.strip(), content.task_description(s, x),
                                              content.due_iso(x, s.meeting)),
                      lambda ext: g.todo_complete(lid, ext))


def send_planner(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    g, st = microsoft.Graph(store, sleep), t["settings"]
    assign = str(st.get("assign", "1")).lower() not in ("0", "false", "nein", "")
    cache: dict[str, str | None] = {}

    def who(x):
        o = content.owner(x)
        if not assign or not o:
            return None
        if o not in cache:
            cache[o] = g.find_user(o)
        return cache[o]

    return _task_loop(s, tid, store,
                      lambda x: g.planner_create(st["planId"], st.get("bucketId", ""), x.text.strip(),
                                                 content.task_description(s, x), content.due_iso(x, s.meeting), who(x)),
                      g.planner_complete)


def send_teams(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    st = t["settings"]
    body = content.html_body(s)
    if len(body) > 24000:            # Teams-Nachrichten sind begrenzt (ca. 28 KB)
        body = body[:24000].rsplit("<", 1)[0] + "<p><i>… gekürzt. Vollständig im Protokoll.</i></p>"
    microsoft.Graph(store, sleep).channel_message(st["teamId"], st["channelId"], f"Protokoll: {s.title}", body)
    return "Nachricht im Kanal veröffentlicht"


# ------------------------------------------------------------------ Teams-Workflows-Webhook

def adaptive_card(s: Share) -> dict:
    body: list[dict] = [{"type": "TextBlock", "text": s.title, "weight": "Bolder", "size": "Large", "wrap": True}]
    for head, lines, kind in content.sections(s):
        if kind == "utter":
            continue
        if head:
            body.append({"type": "TextBlock", "text": head, "weight": "Bolder", "spacing": "Medium", "wrap": True})
        for ln in lines:
            pre = "☐ " if kind == "task" else "• " if kind == "bullet" else ""
            body.append({"type": "TextBlock", "text": pre + ln, "wrap": True, "spacing": "Small"})
    body.append({"type": "TextBlock", "text": content.FOOTER, "isSubtle": True, "size": "Small", "wrap": True})
    card = {"$schema": "http://adaptivecards.io/schemas/adaptive-card.json", "type": "AdaptiveCard",
            "version": "1.4", "body": body}
    def size():
        return len(json.dumps(card, ensure_ascii=False).encode())
    if size() > 26000:
        footer = body.pop()
        while size() > 25500 and len(body) > 1:
            body.pop()
        body += [{"type": "TextBlock", "text": "… gekürzt, vollständig im Protokoll", "isSubtle": True,
                  "wrap": True}, footer]
    return {"type": "message", "attachments": [{"contentType": "application/vnd.microsoft.card.adaptive",
                                                "contentUrl": None, "content": card}]}


def send_teams_webhook(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    net.request("POST", t["secrets"]["url"], json_body=adaptive_card(s), service="Teams-Webhook", sleep=sleep)
    return "Nachricht an Teams gesendet"


# ------------------------------------------------------------------ Slack

def _slack_esc(x: str) -> str:
    return x.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def slack_messages(s: Share) -> list[dict]:
    """Slack-Nachrichten (je höchstens 45 Blöcke, Abschnitte ≤ 2900 Zeichen)."""
    blocks: list[dict] = [{"type": "header", "text": {"type": "plain_text", "text": s.title[:150]}}]
    for head, lines, kind in content.sections(s):
        if kind == "utter":
            continue
        pre = "☐ " if kind == "task" else "• " if kind == "bullet" else ""
        text = (f"*{_slack_esc(head)}*\n" if head else "") + "\n".join(pre + _slack_esc(x) for x in lines)
        for part in content.split_text(text, 2900):
            blocks.append({"type": "section", "text": {"type": "mrkdwn", "text": part}})
    blocks.append({"type": "context", "elements": [{"type": "mrkdwn", "text": _slack_esc(content.FOOTER)}]})
    msgs, cur = [], []
    for b in blocks:
        cur.append(b)
        if len(cur) == 45:
            msgs.append(cur)
            cur = []
    if cur:
        msgs.append(cur)
    return [{"text": f"Protokoll: {s.title}" + (f" (Teil {i + 1})" if i else ""), "blocks": m}
            for i, m in enumerate(msgs)]


def send_slack(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    msgs = slack_messages(s)
    sec = t["secrets"]
    if sec.get("token") and t["settings"].get("channel"):
        ts = None
        for m in msgs:
            body = dict(m, channel=t["settings"]["channel"])
            if ts:
                body["thread_ts"] = ts
            r = net.request("POST", f"{SLACK_API}/chat.postMessage", json_body=body, service="Slack", sleep=sleep,
                            headers={"Authorization": f"Bearer {sec['token']}"}).json()
            if not r.get("ok"):
                err = str(r.get("error") or "unbekannt")
                hint = {"not_in_channel": "Bot zuerst in den Kanal einladen", "channel_not_found": "Kanal unbekannt",
                        "invalid_auth": "Token ungültig", "token_revoked": "Token widerrufen",
                        "missing_scope": "Bot braucht die Berechtigung chat:write"}.get(err, err)
                raise ConnectorError(f"Slack: {hint}", auth=err in ("invalid_auth", "token_revoked"))
            ts = ts or r.get("ts")
    else:
        for m in msgs:
            net.request("POST", sec["url"], json_body=m, service="Slack", sleep=sleep)
    return f"Nachricht an Slack gesendet{f' ({len(msgs)} Teile)' if len(msgs) > 1 else ''}"


# ------------------------------------------------------------------ Notion

class Notion:
    def __init__(self, token: str, sleep=time.sleep):
        self.h = {"Authorization": f"Bearer {token}", "Notion-Version": NOTION_VERSION}
        self.sleep = sleep

    def call(self, method: str, path: str, body=None) -> dict:
        return net.request(method, NOTION + path, headers=self.h, json_body=body, service="Notion",
                           sleep=self.sleep).json()

    def data_source(self, database_id: str) -> tuple[str, dict]:
        db = self.call("GET", f"/databases/{database_id}")
        ds = db.get("data_sources") or []
        if not ds:
            raise ConnectorError("Notion: Datenbank hat keine Datenquelle")
        dsid = ds[0]["id"]
        props = self.call("GET", f"/data_sources/{dsid}").get("properties") or {}
        return dsid, props


def _rt(text: str) -> list[dict]:
    return [{"type": "text", "text": {"content": p}} for p in content.split_text(text, 1900) if p][:90] or \
        [{"type": "text", "text": {"content": ""}}]


def notion_blocks(s: Share) -> list[dict]:
    out: list[dict] = []
    for head, lines, kind in content.sections(s):
        if head:
            out.append({"object": "block", "type": "heading_2", "heading_2": {"rich_text": _rt(head)}})
        for ln in lines:
            if kind == "task":
                out.append({"object": "block", "type": "to_do", "to_do": {"rich_text": _rt(ln), "checked": False}})
            elif kind == "bullet":
                out.append({"object": "block", "type": "bulleted_list_item",
                            "bulleted_list_item": {"rich_text": _rt(ln)}})
            else:
                out.append({"object": "block", "type": "paragraph", "paragraph": {"rich_text": _rt(ln)}})
    out.append({"object": "block", "type": "paragraph",
                "paragraph": {"rich_text": [{"type": "text", "text": {"content": content.FOOTER},
                                             "annotations": {"italic": True, "color": "gray"}}]}})
    return out


def _prop(props: dict, typ: str, hint: str = "") -> str | None:
    names = [n for n, p in props.items() if p.get("type") == typ]
    if hint:
        pref = [n for n in names if re.search(hint, n, re.I)]
        if pref:
            return pref[0]
    return names[0] if names else None


def send_notion(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    n = Notion(t["secrets"]["token"], sleep)
    st, out = t["settings"], []
    if st.get("databaseId") and (s.with_summary or not st.get("taskDatabaseId")):
        dsid, props = n.data_source(st["databaseId"])
        title = _prop(props, "title")
        if not title:
            raise ConnectorError("Notion: Datenbank ohne Titelspalte")
        p: dict = {title: {"title": _rt(f"{s.title}")}}
        date = _prop(props, "date", "datum|date")
        if date:
            p[date] = {"date": {"start": s.date.astimezone().isoformat(timespec="minutes")}}
        blocks = notion_blocks(s)
        page = n.call("POST", "/pages", {"parent": {"type": "data_source_id", "data_source_id": dsid},
                                         "properties": p, "children": blocks[:100]})
        for i in range(100, len(blocks), 100):
            n.call("PATCH", f"/blocks/{page['id']}/children", {"children": blocks[i:i + 100]})
        out.append("Protokollseite angelegt")
    if st.get("taskDatabaseId"):
        dsid, props = n.data_source(st["taskDatabaseId"])
        title = _prop(props, "title")
        due = _prop(props, "date", "frist|fällig|due|bis")
        done = _prop(props, "checkbox", "erledigt|done|fertig")
        own = _prop(props, "rich_text", "verantw|zuständig|owner|person|wer")
        src = _prop(props, "rich_text", "besprechung|protokoll|quelle|meeting")
        if not title:
            raise ConnectorError("Notion: Aufgaben-Datenbank ohne Titelspalte")

        def create(x):
            p: dict = {title: {"title": _rt(x.text.strip())}}
            d = content.due_iso(x, s.meeting)
            if due and d:
                p[due] = {"date": {"start": d}}
            if done:
                p[done] = {"checkbox": bool(x.done)}
            if own and content.owner(x):
                p[own] = {"rich_text": _rt(content.owner(x))}
            if src and src != own:
                p[src] = {"rich_text": _rt(f"{s.title} ({s.date:%d.%m.%Y})")}
            return n.call("POST", "/pages", {"parent": {"type": "data_source_id", "data_source_id": dsid},
                                             "properties": p}).get("id", "")

        def complete(ext):
            if done:
                n.call("PATCH", f"/pages/{ext}", {"properties": {done: {"checkbox": True}}})

        out.append(_task_loop(s, tid, store, create, complete if done else None))
    if not out:
        raise ConnectorError("Notion: keine Datenbank eingetragen")
    return "; ".join(out)


# ------------------------------------------------------------------ Webhook

def sign(secret: str, ts: str, body: bytes) -> str:
    return "sha256=" + hmac.new(secret.encode(), ts.encode() + b"." + body, hashlib.sha256).hexdigest()


def send_webhook(s: Share, tid: str, t: dict, store, sleep=time.sleep, server: str = "") -> str:
    body = json.dumps(content.payload(s, server), ensure_ascii=False).encode("utf-8")
    ts = str(int(time.time()))
    h = {"Content-Type": "application/json; charset=utf-8", "X-ProtokollKI-Event": "protokoll.geteilt",
         "X-ProtokollKI-Timestamp": ts, "X-ProtokollKI-Delivery": hashlib.sha256(body + ts.encode()).hexdigest()[:24]}
    if t["secrets"].get("secret"):
        h["X-ProtokollKI-Signature"] = sign(t["secrets"]["secret"], ts, body)
    net.request("POST", t["secrets"]["url"], headers=h, data=body, service="Webhook", sleep=sleep)
    return "An Webhook übergeben"


# ------------------------------------------------------------------ E-Mail (SMTP)

def _default_recips(t: dict) -> list[str]:
    from .store import _recips                   # noqa: PLC0415
    return _recips(t.get("settings", {}).get("defaultRecipients", ""))


def _attachments(s: Share, t: dict) -> list[tuple[str, str, bytes]]:
    from ..export import sanitize_file_name      # noqa: PLC0415
    base = sanitize_file_name(s.title) or "Protokoll"
    out = [(f"{base}.md", "text/markdown", content.markdown(s).encode("utf-8"))]
    if str(t.get("settings", {}).get("attachDocx", "1")).lower() not in ("0", "false", "nein", ""):
        doc = docx_bytes(s)
        if doc:
            out.append((f"{base}.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", doc))
    return out


def docx_bytes(s: Share) -> bytes | None:
    """Word-Datei im gewählten Umfang (ohne Wortprotokoll, wenn nicht freigegeben)."""
    try:
        from .. import export                    # noqa: PLC0415
        m = s.meeting
        if not s.with_transcript:
            m = m.copy(segments=[])
        if not s.with_summary:
            return None                          # nur Aufgaben: Liste im Text genügt
        with tempfile.TemporaryDirectory() as d:
            p = export.write_docx(export.build_blocks(m), Path(d) / "p.docx")
            return p.read_bytes()
    except Exception:  # noqa: BLE001  Anhang ist Zugabe
        return None


def send_email_smtp(s: Share, tid: str, t: dict, store, sleep=time.sleep) -> str:
    st, sec = t["settings"], t["secrets"]
    to = s.recipients or _default_recips(t)
    if not to:
        raise ConnectorError("E-Mail: keine Empfänger angegeben")
    msg = EmailMessage()
    msg["Subject"] = f"Protokoll: {s.title} ({s.date:%d.%m.%Y})"
    msg["From"] = formataddr(("Protokoll KI", st["sender"]))
    msg["To"] = ", ".join(to)
    msg["Message-ID"] = make_msgid(domain=st["sender"].split("@")[-1])
    msg.set_content(content.plain_text(s))
    msg.add_alternative(f"<html><body style='font-family:sans-serif'>{content.html_body(s)}</body></html>",
                        subtype="html")
    for name, ctype, data in _attachments(s, t):
        main, sub = ctype.split("/", 1)
        msg.add_attachment(data, maintype=main, subtype=sub, filename=name)
    host, sec_mode = st["host"], st.get("security") or "starttls"
    port = int(st.get("port") or (465 if sec_mode == "ssl" else 587 if sec_mode == "starttls" else 25))
    ctx = ssl.create_default_context()
    if os.environ.get("PK_SMTP_CAFILE"):
        ctx.load_verify_locations(os.environ["PK_SMTP_CAFILE"])
    try:
        if sec_mode == "ssl":
            srv = smtplib.SMTP_SSL(host, port, timeout=SMTP_TIMEOUT, context=ctx)
        else:
            srv = smtplib.SMTP(host, port, timeout=SMTP_TIMEOUT)
        with srv:
            srv.ehlo()
            if sec_mode == "starttls":
                srv.starttls(context=ctx)
                srv.ehlo()
            if st.get("user"):
                srv.login(st["user"], sec.get("password", ""))
            refused = srv.send_message(msg)
    except smtplib.SMTPAuthenticationError as e:
        raise ConnectorError("E-Mail: Anmeldung am Mailserver fehlgeschlagen", 401, auth=True) from e
    except smtplib.SMTPRecipientsRefused as e:
        raise ConnectorError("E-Mail: Mailserver lehnt alle Empfänger ab") from e
    except (smtplib.SMTPException, OSError, ssl.SSLError) as e:
        raise ConnectorError(f"E-Mail: Mailserver nicht erreichbar oder Fehler ({type(e).__name__})") from e
    n = len(to) - len(refused or {})
    return f"E-Mail an {n} Empfänger gesendet" + (f", {len(refused)} abgelehnt" if refused else "")


SENDERS = {
    "outlook_mail": send_outlook_mail, "outlook_todo": send_outlook_todo, "planner": send_planner,
    "teams": send_teams, "teams_webhook": send_teams_webhook, "slack": send_slack, "notion": send_notion,
    "webhook": send_webhook, "email_smtp": send_email_smtp,
}
