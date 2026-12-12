"""Teambereich: gemeinsame Aufgabenliste und geteilte Protokolle über mehrere Geräte, Ende-zu-Ende verschlüsselt.

Läuft auf dem Hausserver (oder einem beliebigen Rechner im Haus mit ``python -m pkpc.hausserver --nur-team``).
Der Server speichert nur Geheimtext: Er kennt weder Aufgaben noch Namen noch Protokolle, sondern nur zufällige
Kennungen, Größen und Zeitpunkte. Den Schlüssel haben nur die Geräte und Browser der Mitglieder.

Schlüssel und Verschlüsselung (gleich in App, iPhone, PC und Web-Ansicht, siehe docs/team.md):
  Teamschlüssel K      32 Zufallsbytes, erzeugt auf dem Gerät, das das Team anlegt; nur im Einladungslink.
  Inhaltsschlüssel     HKDF-SHA256(K, salt="protokollki-team", info="enc:" + teamId, 32 Byte)
  Eintrag              base64( Nonce(12) || AES-256-GCM(Inhaltsschlüssel, Nonce, JSON, AAD = teamId + "/" + recordId) )
                       Die AAD bindet jeden Eintrag an Team und Kennung: der Server kann nichts vertauschen.

Zugang: Jedes Mitglied hat einen eigenen Zugangsschlüssel (der Server speichert nur dessen Hash). Entfernen
sperrt den Zugang sofort. Beitreten geht nur mit einem Einladungscode (einmalig, befristet) aus dem
Einladungslink; der Link enthält außerdem K hinter dem ``#`` bzw. im App-Link, der Code allein reicht nicht
zum Lesen, K allein nicht zum Abrufen.

Schnittstelle (unter /api/v1/team, Antworten JSON):
  POST   /api/v1/team                         Team anlegen (nur gekoppelte Geräte) -> {teamId, memberId, token}
  POST   /api/v1/team/<t>/join                {code} -> {memberId, token, role}
  GET    /api/v1/team/<t>/sync?since=<seq>    -> {seq, role, memberId, records:[{id, seq, blob}], members:[...]}
  PUT    /api/v1/team/<t>/records/<id>        {blob, base} -> {seq} | 409 {current:{id, seq, blob}}
  POST   /api/v1/team/<t>/invite              {role, hours} -> {code, expires}
  POST   /api/v1/team/<t>/members/<m>/remove  Mitglied entfernen (Verwaltung) oder selbst austreten
  POST   /api/v1/team/<t>/members/<m>/role    {role} (nur Verwaltung)
  DELETE /api/v1/team/<t>                     Team mit allen Einträgen löschen (nur Verwaltung)
  Anmeldung: Kopfzeile "X-Team-Token: <Zugangsschlüssel>".
Rollen: "admin" (Verwaltung: einladen, Rollen, entfernen, löschen), "edit" (lesen, ändern, einladen als
edit/read), "read" (nur lesen, z. B. Web-Ansicht für die Leitung).

Gleichzeitiges Ändern: Jeder Eintrag hat eine fortlaufende Nummer (seq). Wer ändert, schickt die Nummer
seines Stands mit (base). Hat inzwischen jemand anders geändert, antwortet der Server 409 mit dem neuen Stand;
das Gerät wendet seine Änderung (nur die geänderten Felder) auf den neuen Stand an und schickt erneut.
So gehen gleichzeitige Änderungen verschiedener Felder nie verloren.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import threading
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

log = logging.getLogger("pkpc.team")

API = "/api/v1/team"
ROLES = ("read", "edit", "admin")
MAX_BLOB = 768 * 1024                 # ein Eintrag (base64), reicht für lange Protokolle
MAX_TEAM_BYTES = 64 * 1024 ** 2       # alle Einträge eines Teams zusammen
MAX_RECORDS = 20000
MAX_MEMBERS = 200
MAX_TEAMS = 500
INVITE_MAX_HOURS = 24 * 14
JOIN_MAX_FAILS = 10                   # Fehlversuche je Team und Stunde, danach Pause
INBOX_PREFIX = "n-"                   # Nachrichten des Team-Postfachs (Inhalt verschlüsselt, nur die Kennung ist sichtbar)
INBOX_DAYS = 90                       # Nachrichten werden nach 90 Tagen vom Server gelöscht
_RID = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
_TID = re.compile(r"^[a-f0-9]{16}$")
_MID = re.compile(r"^[a-f0-9]{12}$")
# Einladungscode: ohne verwechselbare Zeichen (0/O, 1/I/L), gut vorlesbar
_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
SALT = b"protokollki-team"


def _hash(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def _b64u(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def _unb64u(s: str) -> bytes:
    s = s.strip()
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def role_rank(r: str) -> int:
    return ROLES.index(r) if r in ROLES else -1


# ------------------------------------------------------------------ Verschlüsselung (Geräteseite)

def new_team_key() -> str:
    return _b64u(secrets.token_bytes(32))


def parse_team_key(value: str) -> bytes | None:
    try:
        k = _unb64u(value)
    except (ValueError, TypeError):
        return None
    return k if len(k) == 32 else None


def content_key(team_key: bytes, team_id: str) -> bytes:
    """HKDF-SHA256 (RFC 5869) ohne Fremdpaket: extract + ein Block expand."""
    prk = hmac.new(SALT, team_key, hashlib.sha256).digest()
    return hmac.new(prk, ("enc:" + team_id).encode() + b"\x01", hashlib.sha256).digest()


def seal_record(key: bytes, team_id: str, rid: str, obj: dict) -> str:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    nonce = secrets.token_bytes(12)
    data = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode()
    return base64.b64encode(nonce + AESGCM(key).encrypt(nonce, data, f"{team_id}/{rid}".encode())).decode()


def open_record(key: bytes, team_id: str, rid: str, blob: str) -> dict:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    raw = base64.b64decode(blob)
    obj = json.loads(AESGCM(key).decrypt(raw[:12], raw[12:], f"{team_id}/{rid}".encode()))
    if not isinstance(obj, dict):
        raise ValueError("Eintrag ist kein Objekt")
    return obj


# ------------------------------------------------------------------ Einladungslinks

@dataclass
class Invite:
    urls: list[str]
    fingerprint: str
    team_id: str
    code: str
    key: str
    name: str = ""


def invite_uri(inv: Invite) -> str:
    """App-Link (Android, iPhone): protokollki://team?u=…&f=…&t=…&c=…&k=…&n=…"""
    import urllib.parse
    q = [("u", u) for u in inv.urls] + [("f", inv.fingerprint), ("t", inv.team_id), ("c", inv.code),
                                         ("k", inv.key), ("n", inv.name)]
    return "protokollki://team?" + urllib.parse.urlencode(q)


def web_link(base_url: str, inv: Invite) -> str:
    """Link für den Browser: alles Geheime steht hinter ``#`` und wird nie an den Server geschickt."""
    import urllib.parse
    frag = urllib.parse.urlencode([("t", inv.team_id), ("c", inv.code), ("k", inv.key), ("n", inv.name)])
    return f"{base_url.rstrip('/')}/team/#{frag}"


def parse_invite(text: str) -> Invite:
    import urllib.parse
    text = text.strip()
    u = urllib.parse.urlparse(text)
    if u.scheme == "protokollki" and u.netloc == "team":
        q = urllib.parse.parse_qs(u.query)
        urls = [x for x in q.get("u") or [] if x.startswith("https://")]
        fp = (q.get("f") or [""])[0].lower()
    elif u.scheme == "https" and u.path.rstrip("/").endswith("/team"):
        q = urllib.parse.parse_qs(u.fragment)
        urls, fp = [f"https://{u.netloc}"], ""
    else:
        raise ValueError("Kein Einladungslink von Protokoll KI")
    g = lambda k: (q.get(k) or [""])[0]  # noqa: E731
    if not _TID.match(g("t")) or not g("c") or parse_team_key(g("k")) is None or not urls:
        raise ValueError("Der Einladungslink ist unvollständig")
    return Invite(urls, fp, g("t"), g("c").upper(), g("k"), g("n"))


# ------------------------------------------------------------------ Server: Speicher

class TeamError(Exception):
    def __init__(self, code: int, msg: str, extra: dict | None = None):
        super().__init__(msg)
        self.code, self.msg, self.extra = code, msg, extra or {}


class Teams:
    """Alle Teams eines Servers: je Team eine JSON-Datei in ``teams/`` (nur Geheimtext und Kennungen)."""

    def __init__(self, root: Path):
        self.dir = root / "teams"
        self.dir.mkdir(parents=True, exist_ok=True)
        try:
            os.chmod(self.dir, 0o700)
        except OSError:
            pass
        self.lock = threading.RLock()
        self._cache: dict[str, dict] = {}
        self._fails: dict[str, list[float]] = {}
        # Team-Postfach für die ganze Einrichtung erlaubt (Verwaltungsseite); auf den Geräten zusätzlich ein Schalter
        self.inbox = True

    # ---------------------------------------------------- Dateien
    def _file(self, tid: str) -> Path:
        return self.dir / f"{tid}.json"

    def _load(self, tid: str) -> dict:
        if not _TID.match(tid or ""):
            raise TeamError(404, "Team unbekannt")
        t = self._cache.get(tid)
        if t is None:
            f = self._file(tid)
            if not f.exists():
                raise TeamError(404, "Team unbekannt")
            try:
                t = json.loads(f.read_text("utf-8"))
            except ValueError:
                log.error("Team %s: Datei unlesbar", tid)
                raise TeamError(500, "Teamdaten beschädigt")
            self._cache[tid] = t
        return t

    def _save(self, t: dict) -> None:
        f = self._file(t["id"])
        tmp = f.with_suffix(".tmp")
        tmp.write_text(json.dumps(t, separators=(",", ":")), "utf-8")
        try:
            os.chmod(tmp, 0o600)
        except OSError:
            pass
        tmp.replace(f)

    def ids(self) -> list[str]:
        return sorted(p.stem for p in self.dir.glob("*.json") if _TID.match(p.stem))

    # ---------------------------------------------------- Anlegen, Beitreten
    def create(self) -> tuple[str, str, str]:
        with self.lock:
            if len(self.ids()) >= MAX_TEAMS:
                raise TeamError(507, "Zu viele Teams auf diesem Server")
            tid = secrets.token_hex(8)
            while self._file(tid).exists():
                tid = secrets.token_hex(8)
            now = int(time.time())
            t = {"id": tid, "v": 1, "created": now, "lastActivity": now, "seq": 0, "bytes": 0,
                 "members": {}, "invites": {}, "records": {}}
            mid, token = self._add_member(t, "admin")
            self._cache[tid] = t
            self._save(t)
            log.info("Team %s angelegt", tid)
            return tid, mid, token

    def _add_member(self, t: dict, role: str) -> tuple[str, str]:
        if len([m for m in t["members"].values() if not m.get("revoked")]) >= MAX_MEMBERS:
            raise TeamError(507, "Zu viele Mitglieder")
        mid, token = secrets.token_hex(6), secrets.token_urlsafe(32)
        while mid in t["members"]:
            mid = secrets.token_hex(6)
        t["members"][mid] = {"tokenHash": _hash(token), "role": role, "created": int(time.time()),
                             "lastSeen": int(time.time()), "revoked": False}
        return mid, token

    def invite(self, tid: str, token: str, role: str, hours: float) -> dict:
        with self.lock:
            t, mid, me = self._auth(tid, token)
            if role not in ROLES:
                raise TeamError(400, "Unbekannte Rolle")
            if me["role"] == "read":
                raise TeamError(403, "Nur lesen: Einladen nicht erlaubt")
            if role_rank(role) > role_rank(me["role"]):
                raise TeamError(403, "Höhere Rolle als die eigene nicht erlaubt")
            hours = max(0.25, min(float(hours or 24), INVITE_MAX_HOURS))
            code = "".join(secrets.choice(_CODE_ALPHABET) for _ in range(12))
            now = time.time()
            t["invites"] = {h: i for h, i in t.get("invites", {}).items() if i["expires"] > now}
            t["invites"][_hash(code)] = {"role": role, "expires": int(now + hours * 3600), "by": mid}
            self._save(t)
            return {"code": code, "expires": int(now + hours * 3600), "role": role}

    def join(self, tid: str, code: str) -> dict:
        with self.lock:
            t = self._load(tid)
            now = time.time()
            fails = [x for x in self._fails.get(tid, []) if now - x < 3600]
            self._fails[tid] = fails
            if len(fails) >= JOIN_MAX_FAILS:
                raise TeamError(429, "Zu viele Fehlversuche, bitte in einer Stunde erneut versuchen")
            h = _hash(re.sub(r"[\s-]", "", str(code or "")).upper())
            inv = t.get("invites", {}).get(h)
            if not inv or inv["expires"] < now:
                fails.append(now)
                raise TeamError(403, "Einladung ungültig oder abgelaufen")
            del t["invites"][h]                                  # einmalig
            mid, token = self._add_member(t, inv["role"])
            t["lastActivity"] = int(now)
            self._save(t)
            log.info("Team %s: neues Mitglied", tid)
            return {"memberId": mid, "token": token, "role": inv["role"]}

    # ---------------------------------------------------- Anmeldung
    def _auth(self, tid: str, token: str) -> tuple[dict, str, dict]:
        t = self._load(tid)
        h = _hash(token or "")
        for mid, m in t["members"].items():
            if hmac.compare_digest(m["tokenHash"], h):
                if m.get("revoked"):
                    raise TeamError(403, "Zugang zum Team wurde entfernt")
                if time.time() - m.get("lastSeen", 0) > 60:
                    m["lastSeen"] = int(time.time())
                    self._save(t)
                return t, mid, m
        raise TeamError(401, "Kein Zugang zu diesem Team")

    # ---------------------------------------------------- Abgleich
    def sync(self, tid: str, token: str, since: int = 0) -> dict:
        with self.lock:
            t, mid, me = self._auth(tid, token)
            self._purge_inbox(t)
            recs = [{"id": rid, "seq": r["seq"], "blob": r["blob"]}
                    for rid, r in t["records"].items()
                    if r["seq"] > since and (self.inbox or not rid.startswith(INBOX_PREFIX))]
            recs.sort(key=lambda r: r["seq"])
            members = [{"id": k, "role": m["role"], "created": m["created"], "lastSeen": m["lastSeen"],
                        "revoked": bool(m.get("revoked"))} for k, m in t["members"].items()]
            return {"seq": t["seq"], "role": me["role"], "memberId": mid, "records": recs, "members": members,
                    "full": since <= 0, "inbox": self.inbox}

    def put(self, tid: str, token: str, rid: str, blob: str, base: int) -> dict:
        with self.lock:
            t, mid, me = self._auth(tid, token)
            if me["role"] == "read":
                raise TeamError(403, "Nur lesen: Ändern nicht erlaubt")
            if not _RID.match(rid or ""):
                raise TeamError(400, "Ungültige Kennung")
            if not isinstance(blob, str) or not blob or len(blob) > MAX_BLOB:
                raise TeamError(413, "Eintrag fehlt oder ist zu groß")
            try:
                raw = base64.b64decode(blob, validate=True)
            except (ValueError, TypeError):
                raise TeamError(400, "Eintrag ist nicht verschlüsselt")
            if len(raw) < 12 + 16 + 2:
                raise TeamError(400, "Eintrag ist nicht verschlüsselt")
            cur = t["records"].get(rid)
            if (cur["seq"] if cur else 0) != int(base or 0):
                raise TeamError(409, "Eintrag wurde inzwischen geändert",
                                {"current": {"id": rid, "seq": cur["seq"], "blob": cur["blob"]} if cur else None})
            if rid.startswith("m-") and rid != f"m-{mid}" and me["role"] != "admin":
                raise TeamError(403, "Fremdes Mitgliedsprofil")
            if rid.startswith(INBOX_PREFIX) and not self.inbox:
                raise TeamError(403, "Das Team-Postfach ist auf diesem Server abgeschaltet")
            size = t.get("bytes", 0) - (len(cur["blob"]) if cur else 0) + len(blob)
            if size > MAX_TEAM_BYTES:
                raise TeamError(507, "Speicher des Teams voll")
            if not cur and len(t["records"]) >= MAX_RECORDS:
                raise TeamError(507, "Zu viele Einträge im Team")
            t["seq"] += 1
            t["records"][rid] = {"seq": t["seq"], "blob": blob, "t": int(time.time())}
            t["bytes"] = size
            t["lastActivity"] = int(time.time())
            self._save(t)
            return {"seq": t["seq"]}

    def _purge_inbox(self, t: dict) -> None:
        """Nachrichten älter als INBOX_DAYS löschen (der Server sieht nur Kennung und Zeitpunkt)."""
        old = time.time() - INBOX_DAYS * 86400
        gone = [rid for rid, r in t["records"].items() if rid.startswith(INBOX_PREFIX) and r.get("t", 0) < old]
        if gone:
            for rid in gone:
                t["bytes"] = t.get("bytes", 0) - len(t["records"].pop(rid)["blob"])
            self._save(t)

    # ---------------------------------------------------- Verwaltung
    def remove_member(self, tid: str, token: str, target: str) -> dict:
        with self.lock:
            t, mid, me = self._auth(tid, token)
            if target != mid and me["role"] != "admin":
                raise TeamError(403, "Nur die Verwaltung des Teams kann Mitglieder entfernen")
            m = t["members"].get(target)
            if not m:
                raise TeamError(404, "Mitglied unbekannt")
            if m["role"] == "admin" and not any(k != target and x["role"] == "admin" and not x.get("revoked")
                                                for k, x in t["members"].items()):
                raise TeamError(409, "Das letzte Mitglied der Verwaltung kann nicht gehen; Team stattdessen löschen")
            m["revoked"] = True
            m["tokenHash"] = "-"                                 # Zugang ist endgültig weg
            t["invites"] = {h: i for h, i in t.get("invites", {}).items() if i.get("by") != target}
            self._save(t)
            return {"removed": target}

    def set_role(self, tid: str, token: str, target: str, role: str) -> dict:
        with self.lock:
            t, mid, me = self._auth(tid, token)
            if me["role"] != "admin":
                raise TeamError(403, "Nur die Verwaltung des Teams kann Rollen ändern")
            if role not in ROLES:
                raise TeamError(400, "Unbekannte Rolle")
            m = t["members"].get(target)
            if not m or m.get("revoked"):
                raise TeamError(404, "Mitglied unbekannt")
            if target == mid and role != "admin" and not any(
                    k != mid and x["role"] == "admin" and not x.get("revoked") for k, x in t["members"].items()):
                raise TeamError(409, "Mindestens ein Mitglied muss das Team verwalten")
            m["role"] = role
            self._save(t)
            return {"memberId": target, "role": role}

    def delete(self, tid: str, token: str | None = None, admin: bool = False) -> None:
        with self.lock:
            if not admin:
                _, _, me = self._auth(tid, token or "")
                if me["role"] != "admin":
                    raise TeamError(403, "Nur die Verwaltung des Teams kann es löschen")
            self._load(tid)
            self._cache.pop(tid, None)
            self._file(tid).unlink(missing_ok=True)
            log.info("Team %s gelöscht", tid)

    def overview(self) -> list[dict]:
        """Für die Verwaltungsseite des Servers: nur Kennung, Größe, Zahlen, Zeitpunkte (keine Inhalte)."""
        out = []
        with self.lock:
            for tid in self.ids():
                try:
                    t = self._load(tid)
                except TeamError:
                    continue
                out.append({"teamId": tid, "created": t["created"], "lastActivity": t.get("lastActivity", 0),
                            "members": len([m for m in t["members"].values() if not m.get("revoked")]),
                            "records": len(t["records"]), "bytes": t.get("bytes", 0)})
        return out


# ------------------------------------------------------------------ Server: HTTP (eingehängt in hausserver.py)

# Web-Ansicht: strenge Sicherheitsregeln (nur eigene Skripte, keine fremden Verbindungen, nicht einbettbar)
WEB_HEADERS = {
    "Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; img-src 'self' data:; "
                               "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    "Referrer-Policy": "no-referrer",
    "X-Frame-Options": "DENY",
    "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
}


def web_file(name: str) -> tuple[bytes, str] | None:
    """Dateien der Web-Ansicht (pkpc/ui/team/)."""
    from .paths import resource
    files = {"": ("index.html", "text/html; charset=utf-8"), "index.html": ("index.html", "text/html; charset=utf-8"),
             "team.js": ("team.js", "text/javascript; charset=utf-8")}
    if name not in files:
        return None
    f, ctype = files[name]
    return (resource("pkpc/ui/team") / f).read_bytes(), ctype


def handle(teams: Teams, method: str, path: str, query: dict, headers, body: Callable[[], dict],
           device_ok: Callable[[], bool]) -> tuple[int, dict] | None:
    """Bearbeitet /api/v1/team/…; None = nicht zuständig. ``device_ok`` prüft die Kopplung (nur zum Anlegen)."""
    if path != API and not path.startswith(API + "/"):
        return None
    parts = [p for p in path[len(API):].split("/") if p]
    token = headers.get("X-Team-Token", "") or ""
    try:
        if not parts:
            if method != "POST":
                return 405, {"error": "Nur POST"}
            if not device_ok():
                return 401, {"error": "Nur gekoppelte Geräte können Teams anlegen"}
            tid, mid, tok = teams.create()
            return 200, {"teamId": tid, "memberId": mid, "token": tok, "role": "admin"}
        tid = parts[0]
        rest = parts[1:]
        if method == "POST" and rest == ["join"]:
            b = body()
            return 200, teams.join(tid, str(b.get("code") or ""))
        if method == "GET" and rest == ["sync"]:
            try:
                since = int((query.get("since") or ["0"])[0])
            except ValueError:
                since = 0
            return 200, teams.sync(tid, token, since)
        if method == "PUT" and len(rest) == 2 and rest[0] == "records":
            b = body()
            return 200, teams.put(tid, token, rest[1], b.get("blob"), int(b.get("base") or 0))
        if method == "POST" and rest == ["invite"]:
            b = body()
            return 200, teams.invite(tid, token, str(b.get("role") or "edit"), b.get("hours") or 24)
        if method == "POST" and len(rest) == 3 and rest[0] == "members" and rest[2] == "remove":
            return 200, teams.remove_member(tid, token, rest[1])
        if method == "POST" and len(rest) == 3 and rest[0] == "members" and rest[2] == "role":
            b = body()
            return 200, teams.set_role(tid, token, rest[1], str(b.get("role") or ""))
        if method == "DELETE" and not rest:
            teams.delete(tid, token)
            return 200, {"deleted": True}
        return 404, {"error": "Unbekannt"}
    except TeamError as e:
        return e.code, {"error": e.msg, **e.extra}
    except (ValueError, TypeError, KeyError, AttributeError):
        # fremde Feldtypen („base“: Liste …) → 400 statt „Interner Fehler“ (Zufallstest test_fuzz.py)
        return 400, {"error": "Ungültige Anfrage"}


# ------------------------------------------------------------------ Gerät: Abgleich (PC, Tests; Vorlage für App/iPhone)

def now_ms() -> int:
    return int(time.time() * 1000)


def new_record_id(kind: str) -> str:
    return f"{kind[0]}-{uuid.uuid4().hex[:20]}"


@dataclass
class Membership:
    urls: list[str]
    fingerprint: str
    team_id: str
    key: str                       # Teamschlüssel K (base64url)
    member_id: str
    token: str
    role: str = "edit"
    name: str = ""                 # Name des Teams (verschlüsselt im Eintrag "team", lokal zwischengespeichert)


@dataclass
class TeamState:
    """Lokaler Stand eines Geräts: entschlüsselte Einträge, Nummer des letzten Abgleichs, ausstehende Änderungen."""
    seq: int = 0
    records: dict[str, dict] = field(default_factory=dict)      # id -> Inhalt
    seqs: dict[str, int] = field(default_factory=dict)          # id -> seq auf dem Server
    pending: list[dict] = field(default_factory=list)           # [{id, patch}]
    members: list[dict] = field(default_factory=list)
    role: str = "edit"
    inbox: bool = True                                          # Team-Postfach vom Server erlaubt


def apply_patch(base: dict | None, patch: dict, by: str, ts: int) -> dict:
    out = dict(base or {})
    out.update(patch)
    out["v"] = 1
    out["updatedAt"] = ts
    out["updatedBy"] = by
    if base is None and "createdAt" not in out:
        out["createdAt"] = ts
    return out


class TeamSession:
    """Abgleich eines Geräts mit dem Teambereich (gleicher Ablauf in App, iPhone und Web-Ansicht)."""

    def __init__(self, membership: Membership, state: TeamState | None = None, transport=None):
        self.m = membership
        self.state = state or TeamState()
        self.key = content_key(parse_team_key(membership.key) or b"", membership.team_id)
        self.transport = transport or _HttpTransport(membership)

    # Änderungen werden erst lokal vorgemerkt (auch ohne Verbindung) und beim Abgleich geschickt
    def change(self, rid: str, patch: dict) -> None:
        self.state.pending.append({"id": rid, "patch": patch, "ts": now_ms()})
        self.state.records[rid] = apply_patch(self.state.records.get(rid), patch, self.m.member_id, now_ms())

    def add_task(self, text: str, owner: str = "offen", due: str = "offen", **extra) -> str:
        rid = new_record_id("task")
        self.change(rid, {"kind": "task", "text": text, "owner": owner, "due": due, "done": False, **extra})
        return rid

    def set_done(self, rid: str, done: bool, by_name: str = "") -> None:
        self.change(rid, {"done": done, "doneAt": now_ms() if done else 0, "doneBy": by_name if done else ""})

    def send_message(self, text: str, to: list[str] | None = None, ref: dict | None = None) -> str:
        """Nachricht ins Team-Postfach ([to] = Mitglieder-IDs, leer = alle; [ref] = {kind, id} eines Eintrags)."""
        rid = INBOX_PREFIX + uuid.uuid4().hex[:20]
        msg = {"kind": "msg", "text": text, "to": list(to or []), "from": self.m.member_id, "sentAt": now_ms()}
        if ref:
            msg["ref"] = ref
        self.change(rid, msg)
        return rid

    def messages(self) -> list[tuple[str, dict]]:
        """Nachrichten an mich oder an alle, älteste zuerst."""
        me = self.m.member_id
        out = [(k, v) for k, v in self.state.records.items()
               if v.get("kind") == "msg" and not v.get("deleted") and (not v.get("to") or me in v["to"] or v.get("from") == me)]
        return sorted(out, key=lambda x: (x[1].get("sentAt") or 0, self.state.seqs.get(x[0], 1 << 60), x[0]))

    def tasks(self, include_deleted: bool = False) -> list[tuple[str, dict]]:
        return [(k, v) for k, v in self.state.records.items()
                if v.get("kind") == "task" and (include_deleted or not v.get("deleted"))]

    def sync(self) -> int:
        """Holt Neues, schickt Ausstehendes. Rückgabe: Zahl der vom Server übernommenen Einträge."""
        got = self._pull()
        retries = 0
        dropped = 0
        while self.state.pending:
            op = self.state.pending[0]
            rid = op["id"]
            base_seq = self.state.seqs.get(rid, 0)
            server_rec = self._server_copy(rid)
            new = apply_patch(server_rec, op["patch"], self.m.member_id, op.get("ts") or now_ms())
            code, res = self.transport.put(rid, seal_record(self.key, self.m.team_id, rid, new), base_seq)
            if code == 200:
                self.state.seqs[rid] = res["seq"]
                self._server[rid] = new
                self.state.pending.pop(0)
                self.state.records[rid] = self._view(rid)
                continue
            if code == 409 and retries < 20:
                retries += 1
                cur = res.get("current")
                if cur:
                    self._accept(cur)
                continue
            if code == 403 and rid.startswith(INBOX_PREFIX):
                # Postfach zentral abgeschaltet: Nachricht verwerfen, Aufgaben und Protokolle trotzdem abgleichen
                self.state.pending.pop(0)
                self.state.records.pop(rid, None)
                dropped += 1
                continue
            raise TeamError(code, res.get("error", "Abgleich fehlgeschlagen"))
        if dropped:
            raise TeamError(403, "Das Team-Postfach ist auf dem Hausserver abgeschaltet. Die Nachricht wurde nicht gesendet.")
        return got

    # ---------------------------------------------------- intern
    @property
    def _server(self) -> dict:
        if not hasattr(self, "_srv"):
            self._srv = {}
        return self._srv

    def _server_copy(self, rid: str) -> dict | None:
        return self._server.get(rid) if rid in self.state.seqs else None

    def _view(self, rid: str) -> dict:
        """Stand vom Server plus noch nicht bestätigte eigene Änderungen."""
        v = self._server.get(rid)
        for op in self.state.pending:
            if op["id"] == rid:
                v = apply_patch(v, op["patch"], self.m.member_id, op.get("ts") or now_ms())
        return v or {}

    def _accept(self, rec: dict) -> bool:
        rid = rec["id"]
        try:
            obj = open_record(self.key, self.m.team_id, rid, rec["blob"])
        except Exception:  # noqa: BLE001  falscher Schlüssel oder manipuliert: ignorieren
            log.warning("Team: Eintrag %s nicht lesbar", rid)
            return False
        self._server[rid] = obj
        self.state.seqs[rid] = rec["seq"]
        self.state.records[rid] = self._view(rid)
        return True

    def _pull(self) -> int:
        code, res = self.transport.sync(self.state.seq)
        if code != 200:
            raise TeamError(code, res.get("error", "Abgleich fehlgeschlagen"))
        n = sum(1 for r in res["records"] if self._accept(r))
        self.state.seq = max(self.state.seq, res["seq"])
        self.state.members = res["members"]
        self.state.inbox = bool(res.get("inbox", True))
        self.state.role = res["role"]
        self.m.role = res["role"]
        return n


class _HttpTransport:
    def __init__(self, m: Membership):
        self.m = m

    def _client(self):
        from .hausclient import HausClient
        return HausClient(self.m.urls[0], self.m.fingerprint)

    def _req(self, method: str, path: str, body: dict | None = None) -> tuple[int, dict]:
        c = self._client()
        conn = c._conn()
        try:
            data = json.dumps(body).encode() if body is not None else None
            hdr = {"X-Team-Token": self.m.token}
            if data is not None:
                hdr["Content-Type"] = "application/json"
            conn.request(method, path, body=data, headers=hdr)
            r = conn.getresponse()
            raw = r.read()
            try:
                return r.status, json.loads(raw or b"{}")
            except ValueError:
                return r.status, {"error": raw.decode("utf-8", "replace")[:200]}
        finally:
            conn.close()

    def sync(self, since: int) -> tuple[int, dict]:
        return self._req("GET", f"{API}/{self.m.team_id}/sync?since={since}")

    def put(self, rid: str, blob: str, base: int) -> tuple[int, dict]:
        return self._req("PUT", f"{API}/{self.m.team_id}/records/{rid}", {"blob": blob, "base": base})
