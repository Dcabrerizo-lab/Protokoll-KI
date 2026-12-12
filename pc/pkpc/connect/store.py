"""Einstellungen der Anbindungen (anbindungen.json im Serverordner, nur für den Serverdienst lesbar).

Aufbau:
{
  "enabled": false,                       # Hauptschalter „Anbindungen erlauben“ (Standard: aus)
  "allowedMailDomains": ["puckenhof.de"], # E-Mail nur an diese Domänen (leer = jede Adresse)
  "microsoft": {"clientId": "", "tenant": "organizations", "account": "", "refreshToken": "", ...},
  "targets": {"<id>": {"kind": "planner", "label": "...", "enabled": true, "maxLevel": "aufgaben",
                        "allowProtected": false, "settings": {...}, "secrets": {...}}},
  "sent": {"<hash>": {"ext": "<id beim Zieldienst>", "at": 0}}
}
Geheimnisse (Token, Passwörter, Webhook-Adressen) verlassen den Server nie: weder an Geräte noch an
die Verwaltungsseite (dort nur „gespeichert“). Unter Windows ist die ganze Datei zusätzlich mit DPAPI an das
Benutzerkonto des Dienstes gebunden (chmod wirkt dort nicht, P2026-12-36); unter Linux schützt der Dateimodus 600.
"""
from __future__ import annotations

import base64
import copy
import hashlib
import json
import logging
import os
import re
import secrets
import threading
import time
from pathlib import Path

from . import LEVELS, level_rank

log = logging.getLogger("pkpc")

FILE = "anbindungen.json"
SENT_KEEP_DAYS = 400              # Zuordnung Aufgabe → Zieldienst (nur Kennungen) gut ein Jahr

# Art → (Bezeichnung, möglicher Höchstumfang, Felder in settings, Felder in secrets)
KINDS: dict[str, dict] = {
    "outlook_mail": {"label": "Outlook / Exchange Online (E-Mail)", "levels": LEVELS, "ms": True,
                     "settings": ["defaultRecipients"], "secrets": []},
    "outlook_todo": {"label": "Outlook-Aufgaben (Microsoft To Do)", "levels": ("aufgaben",), "ms": True,
                     "settings": ["listId", "listName"], "secrets": []},
    "planner": {"label": "Microsoft Planner", "levels": ("aufgaben",), "ms": True,
                "settings": ["planId", "planName", "bucketId", "bucketName", "assign"], "secrets": []},
    "teams": {"label": "Microsoft Teams (Kanal, über Microsoft-Konto)", "levels": ("aufgaben", "ergebnis"), "ms": True,
              "settings": ["teamId", "teamName", "channelId", "channelName"], "secrets": []},
    "teams_webhook": {"label": "Microsoft Teams (Workflows-Webhook)", "levels": ("aufgaben", "ergebnis"),
                      "settings": [], "secrets": ["url"]},
    "notion": {"label": "Notion", "levels": LEVELS,
               "settings": ["databaseId", "taskDatabaseId"], "secrets": ["token"]},
    "slack": {"label": "Slack", "levels": ("aufgaben", "ergebnis"),
              "settings": ["channel"], "secrets": ["url", "token"]},
    "email_smtp": {"label": "E-Mail über eigenen Mailserver (SMTP, z. B. Exchange im Haus)", "levels": LEVELS,
                   "settings": ["host", "port", "security", "user", "sender", "defaultRecipients", "attachDocx"],
                   "secrets": ["password"]},
    "webhook": {"label": "Webhook / REST (eigenes System)", "levels": LEVELS,
                "settings": [], "secrets": ["url", "secret"]},
}

MS_DEFAULT_TENANT = "organizations"
DPAPI_PREFIX = "PKDPAPI1:"


def _dpapi(data: bytes, protect: bool) -> bytes | None:
    """Windows-DPAPI (Benutzerkonto); None, wenn nicht verfügbar oder fehlgeschlagen."""
    if os.name != "nt":
        return None
    try:
        import ctypes                                    # noqa: PLC0415
        from ctypes import wintypes                      # noqa: PLC0415

        class Blob(ctypes.Structure):
            _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

        buf = ctypes.create_string_buffer(data, len(data))
        inp, out = Blob(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char))), Blob()
        crypt32 = ctypes.windll.crypt32
        fn = crypt32.CryptProtectData if protect else crypt32.CryptUnprotectData
        if not fn(ctypes.byref(inp), None, None, None, None, 0x1, ctypes.byref(out)):   # 0x1: keine Rückfrage
            return None
        try:
            return ctypes.string_at(out.pbData, out.cbData)
        finally:
            ctypes.windll.kernel32.LocalFree(out.pbData)
    except Exception:  # noqa: BLE001
        return None


def seal(text: str, protect=_dpapi) -> str:
    enc = protect(text.encode("utf-8"), True)
    return DPAPI_PREFIX + base64.b64encode(enc).decode() if enc else text


def unseal(text: str, protect=_dpapi) -> str:
    """Klartext der Datei; ValueError, wenn sie verschlüsselt ist und hier nicht entschlüsselt werden kann."""
    if not text.startswith(DPAPI_PREFIX):
        return text
    plain = protect(base64.b64decode(text[len(DPAPI_PREFIX):]), False)
    if plain is None:
        raise ValueError("nicht entschlüsselbar (anderes Benutzerkonto oder anderer Rechner)")
    return plain.decode("utf-8")


def hash_key(*parts: str) -> str:
    return hashlib.sha256("\x1f".join(parts).encode()).hexdigest()[:40]


_DOMAIN = re.compile(r"^[a-z0-9.-]+\.[a-z]{2,}$")
EMAIL = re.compile(r"^[^@\s<>\"',;]+@([A-Za-z0-9.-]+\.[A-Za-z]{2,})$")


class Store:
    def __init__(self, root: Path):
        self.file = root / FILE
        self.lock = threading.RLock()
        self.data: dict = {"enabled": False, "allowedMailDomains": [], "microsoft": {}, "targets": {}, "sent": {}}
        if self.file.exists():
            try:
                loaded = json.loads(unseal(self.file.read_text("utf-8")))
                if not isinstance(loaded, dict):         # gültiges JSON, aber kein Objekt: wie unlesbar
                    raise ValueError("kein Objekt")
                self.data.update(loaded)
            except (ValueError, UnicodeDecodeError):
                log.warning("%s unlesbar, Anbindungen bleiben aus", FILE)
                self.data["enabled"] = False

    # ---------------------------------------------------- Speichern
    def save(self) -> None:
        with self.lock:
            tmp = self.file.with_suffix(".tmp")
            fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(seal(json.dumps(self.data, ensure_ascii=False, indent=1)))
            os.chmod(tmp, 0o600)
            tmp.replace(self.file)

    # ---------------------------------------------------- Hauptschalter
    @property
    def enabled(self) -> bool:
        return bool(self.data.get("enabled"))

    def set_enabled(self, on: bool) -> None:
        with self.lock:
            self.data["enabled"] = bool(on)
            self.save()

    def set_mail_domains(self, value) -> list[str]:
        items = value if isinstance(value, list) else re.split(r"[\s,;]+", str(value or ""))
        out = []
        for d in items:
            d = str(d).strip().lower().lstrip("@")
            if not d:
                continue
            if not _DOMAIN.match(d):
                raise ValueError(f"Ungültige Domäne: {d}")
            out.append(d)
        with self.lock:
            self.data["allowedMailDomains"] = sorted(set(out))
            self.save()
        return self.data["allowedMailDomains"]

    def mail_allowed(self, address: str) -> bool:
        m = EMAIL.match(address.strip())
        if not m:
            return False
        doms = self.data.get("allowedMailDomains") or []
        dom = m.group(1).lower()
        return not doms or any(dom == d or dom.endswith("." + d) for d in doms)

    # ---------------------------------------------------- Ziele
    def targets(self) -> dict[str, dict]:
        return self.data.setdefault("targets", {})

    def target(self, tid: str) -> dict | None:
        return self.targets().get(tid)

    def save_target(self, b: dict) -> str:
        kind = str(b.get("kind") or "")
        spec = KINDS.get(kind)
        tid = str(b.get("id") or "")
        with self.lock:
            old = self.targets().get(tid) if tid else None
            if old:
                kind = old["kind"]
                spec = KINDS[kind]
            if not spec:
                raise ValueError("Unbekannte Art der Anbindung")
            t = copy.deepcopy(old) if old else {"kind": kind, "created": int(time.time()), "settings": {},
                                                 "secrets": {}, "enabled": False}
            label = str(b.get("label") or "").strip()[:60]
            t["label"] = label or t.get("label") or spec["label"]
            if "enabled" in b:
                t["enabled"] = bool(b["enabled"])
            lvl = str(b.get("maxLevel") or t.get("maxLevel") or spec["levels"][0])
            if lvl not in spec["levels"]:
                lvl = spec["levels"][-1] if level_rank(lvl) > level_rank(spec["levels"][-1]) else spec["levels"][0]
            t["maxLevel"] = lvl
            if "allowProtected" in b:
                t["allowProtected"] = bool(b["allowProtected"])
            t.setdefault("allowProtected", False)
            for k in spec["settings"]:
                if k in (b.get("settings") or {}):
                    v = b["settings"][k]
                    t["settings"][k] = v if isinstance(v, (bool, int)) else str(v).strip()[:500]
            for k in spec["secrets"]:
                v = (b.get("secrets") or {}).get(k)
                if v is None:
                    continue                          # leer gelassen = bisheriges Geheimnis behalten
                v = str(v).strip()
                if v == "":
                    continue
                if v == "-":                          # ausdrücklich löschen
                    t["secrets"].pop(k, None)
                else:
                    t["secrets"][k] = v[:2000]
            from . import targets as tg               # noqa: PLC0415  (Prüfung je Art)
            tg.validate(kind, t)
            if not tid:
                tid = secrets.token_hex(4)
            self.targets()[tid] = t
            self.save()
        return tid

    def remove_target(self, tid: str) -> bool:
        with self.lock:
            ok = self.targets().pop(tid, None) is not None
            if ok:
                self.data["sent"] = {k: v for k, v in self.data.get("sent", {}).items() if v.get("t") != tid}
                self.save()
            return ok

    def public_targets(self, protected: bool = False) -> list[dict]:
        """Für Geräte: nur eingeschaltete, nutzbare Ziele, ohne Einstellungen und Geheimnisse."""
        if not self.enabled:
            return []
        out = []
        for tid, t in self.targets().items():
            if not t.get("enabled") or (protected and not t.get("allowProtected")):
                continue
            spec = KINDS.get(t["kind"])
            if not spec:
                continue
            if spec.get("ms") and not self.ms_connected():
                continue
            lv = [x for x in LEVELS if level_rank(x) <= level_rank(t.get("maxLevel", "aufgaben"))
                  and x in spec["levels"]]
            out.append({"id": tid, "kind": t["kind"], "label": t.get("label") or spec["label"],
                        "service": spec["label"], "levels": lv, "email": t["kind"] in ("outlook_mail", "email_smtp"),
                        "defaultRecipients": _recips(t.get("settings", {}).get("defaultRecipients", "")),
                        "tasksOnly": spec["levels"] == ("aufgaben",)})
        return sorted(out, key=lambda x: x["label"].lower())

    def admin_targets(self) -> list[dict]:
        out = []
        for tid, t in self.targets().items():
            spec = KINDS.get(t["kind"], {})
            out.append({"id": tid, "kind": t["kind"], "service": spec.get("label", t["kind"]),
                        "label": t.get("label", ""), "enabled": bool(t.get("enabled")),
                        "maxLevel": t.get("maxLevel", "aufgaben"), "levels": list(spec.get("levels", ())),
                        "allowProtected": bool(t.get("allowProtected")), "settings": dict(t.get("settings", {})),
                        "secretsSet": sorted(k for k, v in t.get("secrets", {}).items() if v),
                        "lastResult": t.get("lastResult", "")})
        return sorted(out, key=lambda x: x["label"].lower())

    def note_result(self, tid: str, text: str) -> None:
        with self.lock:
            t = self.target(tid)
            if t is not None:
                t["lastResult"] = f"{time.strftime('%d.%m.%Y %H:%M')}: {text}"[:300]
                self.save()

    # ---------------------------------------------------- Microsoft-Konto
    def ms(self) -> dict:
        return self.data.setdefault("microsoft", {})

    def ms_connected(self) -> bool:
        return bool(self.ms().get("refreshToken") and self.ms().get("clientId"))

    def set_ms_app(self, client_id: str, tenant: str) -> None:
        cid = (client_id or "").strip()
        ten = (tenant or "").strip() or MS_DEFAULT_TENANT
        if cid and not re.fullmatch(r"[0-9a-fA-F-]{36}", cid):
            raise ValueError("Anwendungs-ID (Client-ID) hat das Format 00000000-0000-0000-0000-000000000000")
        if not re.fullmatch(r"[A-Za-z0-9.-]{1,100}", ten):
            raise ValueError("Mandant (Tenant) ungültig")
        with self.lock:
            ms = self.ms()
            if ms.get("clientId") != cid or ms.get("tenant") != ten:
                for k in ("refreshToken", "accessToken", "expires", "account"):
                    ms.pop(k, None)
            ms["clientId"], ms["tenant"] = cid, ten
            self.save()

    def ms_store_tokens(self, tok: dict, account: str | None = None) -> None:
        with self.lock:
            ms = self.ms()
            ms["accessToken"] = tok.get("access_token", "")
            ms["expires"] = time.time() + float(tok.get("expires_in") or 3600) - 120
            if tok.get("refresh_token"):
                ms["refreshToken"] = tok["refresh_token"]
            if account is not None:
                ms["account"] = account
            self.save()

    def ms_sign_out(self) -> None:
        with self.lock:
            for k in ("refreshToken", "accessToken", "expires", "account"):
                self.ms().pop(k, None)
            self.save()

    # ---------------------------------------------------- Gesendete Aufgaben
    def sent_get(self, tid: str, meeting_id: str, task_id: str) -> dict | None:
        return self.data.setdefault("sent", {}).get(hash_key(tid, meeting_id, task_id))

    def sent_put(self, tid: str, meeting_id: str, task_id: str, ext: str, done: bool = False) -> None:
        with self.lock:
            self.data.setdefault("sent", {})[hash_key(tid, meeting_id, task_id)] = {
                "t": tid, "ext": str(ext)[:300], "at": int(time.time()), "done": bool(done)}
            self.save()

    def prune_sent(self, now: float | None = None) -> int:
        now = now or time.time()
        with self.lock:
            sent = self.data.setdefault("sent", {})
            old = [k for k, v in sent.items() if now - v.get("at", 0) > SENT_KEEP_DAYS * 86400]
            for k in old:
                sent.pop(k)
            if old:
                self.save()
            return len(old)


def _recips(v) -> list[str]:
    items = v if isinstance(v, list) else re.split(r"[\s,;]+", str(v or ""))
    return [x.strip() for x in items if x and EMAIL.match(x.strip())]
