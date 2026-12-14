"""Hausserver: Protokoll KI als Server im eigenen Haus (z. B. Puckenhof).

Zusatz zur Offline-Auswertung, kein Ersatz: Handy und PC werten weiter selbst aus. Ist ein Hausserver
gekoppelt und erreichbar, schicken sie die Aufnahme dorthin; der Server rechnet mit großen Modellen und
schickt das Protokoll zurück. Die Daten verlassen das Haus nicht.

Start:  python -m pkpc.hausserver [--port 8443] [--host 0.0.0.0]
        (oder ProtokollKI --hausserver)

Ablauf und Schnittstelle (alles HTTPS mit eigenem Zertifikat, das die App beim Koppeln fest speichert):
  GET    /api/v1/info                 ohne Anmeldung: Name, Version, Modell, Warteschlange
  POST   /api/v1/pair                 {"code", "device"} -> {"deviceId", "token"}  (Code von der Verwaltungsseite)
  POST   /api/v1/jobs                 Rumpf = .protokoll-Datei (ZIP) -> {"jobId"}
  GET    /api/v1/jobs/<id>            Status, Fortschritt, Platz in der Warteschlange
  GET    /api/v1/jobs/<id>/result     fertiges Protokoll als .protokoll-Datei (ohne Audio)
  DELETE /api/v1/jobs/<id>            Empfang bestätigt: Server löscht Audio und Ergebnis sofort
  GET    /api/v1/templates            Vorlagen der Einrichtung -> {"templates": [...], "updatedAt", "orgName"}
  Anmeldung: Kopfzeile "Authorization: Bearer <token>".

Verwaltungsseite: https://<server>:<port>/admin?t=<Verwaltungsschlüssel> (Schlüssel steht beim Start in der
Konsole und in hausserver.json). Dort: Kopplungscode/QR-Code, Geräte sperren, Warteschlange, Löschfrist.

Datenschutz: Das Logbuch enthält nie Inhalte (keine Titel, Namen, Texte), nur Zeitpunkt, Gerät, Dauer.
Aufträge werden nach Bestätigung, spätestens nach der Löschfrist (Standard 24 h), vollständig gelöscht.
Reste ohne Auftrag (Besprechungen, mitgeschickte Vorlagen, temporäre Dateien) räumt Jobs.sweep() ab;
Logbuch-Einträge älter als „Logbuch aufbewahren (Tage)“ (Standard 30) entfernt prune_log().
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import html
import json
import logging
import os
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import zipfile
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from . import __version__, catalog, core, package
from . import team as teamlib
from . import templates as tpl
from . import hausanbindung            # Anbindungen und Meeting-Bot (eigene Module)
from .llm import LocalLlm as _RealLlm   # vor jedem Austausch in HausProcessor._summarize
from .paths import app_data

log = logging.getLogger("pkpc.hausserver")

API = "/api/v1"
MAX_UPLOAD = 4 * 1024 ** 3            # 4 GB (mehrstündige Aufnahme als WAV)
PAIR_CODE_TTL = 600                   # Kopplungscode gilt 10 Minuten
PAIR_MAX_FAILS = 5                    # danach neue Codes und Sperre
PAIR_LOCK_MIN = 60                    # erste Sperre nach PAIR_MAX_FAILS Fehlversuchen (Sekunden)
PAIR_LOCK_MAX = 3600                  # längste Sperre
ORG_MAX_TEMPLATES = 100               # Vorlagen der Einrichtung
ORG_MAX_SECTIONS = 30
ORG_MAX_SIGNATURES = 6
LOG_FILE = "hausserver.log"
LOG_MAX_DAYS = 3650
_LOG_TS = re.compile(rb"^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2})")


def prune_log(path: Path, days: int, now: float | None = None) -> int:
    """Einträge im Logbuch entfernen, die älter als ``days`` Tage sind. Zeilen ohne Zeitstempel (z. B.
    Fehlerverläufe) gehören zum Eintrag davor. Die Datei wird an Ort und Stelle gekürzt, damit der
    laufende FileHandler (Anhängen) weiterschreibt. Rückgabe: Anzahl entfernter Einträge."""
    if days <= 0 or not path.exists():
        return 0
    limit = (now if now is not None else time.time()) - days * 86400
    handler = next((h for h in logging.getLogger().handlers
                    if isinstance(h, logging.FileHandler) and Path(h.baseFilename) == path.resolve()), None)
    if handler:
        handler.acquire()
    try:
        data = path.read_bytes()
        out: list[bytes] = []
        removed = 0
        keep = True
        for line in data.splitlines(keepends=True):
            mt = _LOG_TS.match(line)
            if mt:
                try:
                    t = time.mktime(time.strptime(mt.group(1).decode(), "%Y-%m-%d %H:%M:%S"))
                except ValueError:
                    t = limit
                keep = t >= limit
                removed += not keep
            if keep:
                out.append(line)
        if removed:
            with open(path, "r+b") as f:
                f.write(b"".join(out))
                f.truncate()
        return removed
    finally:
        if handler:
            handler.release()


# ------------------------------------------------------------------ Modelle des Servers

GGUF = catalog.HF_QWEN3_30B   # fester Stand, passend zu catalog.SHA256 (M5)

# Große Modelle für den Hausserver. Welches am besten deutsch protokolliert, wird auf der echten
# Hardware mit den Testbesprechungen (scripts/quality*) gemessen; bis dahin Qwen3 30B-A3B (Apache-2.0,
# Mixture-of-Experts: Qualität eines großen Modells, Tempo eines kleinen).
SERVER_SETS = [
    catalog.ModelSet(
        "haus-gross", "Hausserver (groß)",
        "Whisper large-v3-turbo und Qwen3 30B-A3B in hoher Genauigkeit (Q8). Ab 64 GB Speicher.",
        60.0, "turbo",
        catalog.ModelFile("Qwen3-30B-A3B-Instruct-2507-Q8_0.gguf",
                          [f"{GGUF}/Qwen3-30B-A3B-Instruct-2507-Q8_0.gguf"], 32_480_000_000),
        32768),
    catalog.ModelSet(
        "haus-mittel", "Hausserver (mittel)",
        "Whisper large-v3-turbo und Qwen3 30B-A3B (Q4). Ab 32 GB Speicher.",
        28.0, "turbo",
        catalog.ModelFile("Qwen3-30B-A3B-Instruct-2507-Q4_K_M.gguf",
                          [f"{GGUF}/Qwen3-30B-A3B-Instruct-2507-Q4_K_M.gguf"], 18_560_000_000),
        32768),
    # Nur für Messungen ohne Server-Hardware (z. B. GitHub-Runner mit 16 GB): dasselbe Modell, stärker
    # komprimiert (Q3), kleinerer Kontext. Wird nie automatisch gewählt (PK_MODEL_SET=haus-gross-q3).
    # Ergebnisse sind eine untere Grenze für haus-gross (Q8), das Tempo sagt nichts über echte Hardware.
    catalog.ModelSet(
        "haus-gross-q3", "Hausserver (Messung Q3)",
        "Whisper large-v3-turbo und Qwen3 30B-A3B (Q3, nur für Messungen auf kleinen Rechnern).",
        999.0, "turbo",
        catalog.ModelFile("Qwen3-30B-A3B-Instruct-2507-UD-Q3_K_XL.gguf",
                          [f"{GGUF}/Qwen3-30B-A3B-Instruct-2507-UD-Q3_K_XL.gguf"], 13_800_000_000),
        16384),
    # Nur für Messungen (Modellvergleich Dezember 2026, vergleich.yml): neuere Modelle gegen die bisherigen.
    # mess-q35-4b ↔ premium (Handy), mess-q35-9b ↔ ultra (PC), mess-q36-iq3 ↔ haus-gross-q3 (gleiche Größe).
    catalog.ModelSet(
        "mess-q35-4b", "Messung Qwen3.5 4B", "Parakeet und Qwen3.5 4B (Q4_K_M), nur für Messungen.", 999.0, "parakeet",
        catalog.ModelFile("Qwen3.5-4B-Q4_K_M.gguf",
                          [f"{catalog.HF_QWEN35_4B}/Qwen3.5-4B-Q4_K_M.gguf"],
                          2_740_000_000), 16384),
    catalog.ModelSet(
        "mess-q35-9b", "Messung Qwen3.5 9B", "Parakeet und Qwen3.5 9B (Q4_K_M), nur für Messungen.", 999.0, "parakeet",
        catalog.ModelFile("Qwen3.5-9B-Q4_K_M.gguf",
                          [f"{catalog.HF_QWEN35_9B}/Qwen3.5-9B-Q4_K_M.gguf"],
                          5_700_000_000), 16384),
    catalog.ModelSet(
        "mess-q36-iq3", "Messung Qwen3.6 35B-A3B", "Whisper turbo und Qwen3.6 35B-A3B (IQ3_S), nur für Messungen.",
        999.0, "turbo",
        catalog.ModelFile("Qwen3.6-35B-A3B-UD-IQ3_S.gguf",
                          [f"{catalog.HF_QWEN36_35B}/Qwen3.6-35B-A3B-UD-IQ3_S.gguf"],
                          13_700_000_000), 16384),
    # Nur für Messungen auf einem Mietserver mit 128 GB (Dezember 2026): größtes Modell, das noch auf den geplanten
    # 128-GB-Hausserver passt (Apache-2.0, 122B mit 10B aktiv, Q4 ca. 77 GB), gegen haus-gross (Q8 30B).
    catalog.ModelSet(
        "mess-q35-122b", "Messung Qwen3.5 122B-A10B", "Whisper turbo und Qwen3.5 122B-A10B (UD-Q4_K_XL), nur für Messungen.",
        999.0, "turbo",
        catalog.ModelFile("Qwen3.5-122B-A10B-UD-Q4_K_XL-00001-of-00003.gguf",
                          [f"{catalog.HF_QWEN35_122B}/Qwen3.5-122B-A10B-UD-Q4_K_XL-00001-of-00003.gguf"], 10_943_552),
        32768,
        files=[catalog.ModelFile(f"Qwen3.5-122B-A10B-UD-Q4_K_XL-0000{i}-of-00003.gguf",
                                 [f"{catalog.HF_QWEN35_122B}/Qwen3.5-122B-A10B-UD-Q4_K_XL-0000{i}-of-00003.gguf"], n)
               for i, n in ((2, 49_640_779_424), (3, 27_378_273_056))]),
]


def server_set() -> catalog.ModelSet:
    """PK_MODEL_SET erzwingt ein Paket (auch die normalen, z. B. 'kompakt' für Tests)."""
    forced = os.environ.get("PK_MODEL_SET")
    if forced:
        s = next((x for x in SERVER_SETS if x.id == forced), None) or catalog.by_id(forced)
        if s:
            return s
    ram = catalog.total_ram_gb()
    for s in SERVER_SETS:
        if ram >= s.min_ram_gb:
            return s
    return catalog.recommended()


# ------------------------------------------------------------------ Einstellungen und Geräte

ADMIN_COOKIE = "pk_admin"
CSP = ("default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; "
       "img-src 'self' data: blob:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")


ADMIN_SESSION_S = 8 * 3600          # Anmeldung gilt einen Arbeitstag (P2026-12-52)
_admin_sessions: dict[str, float] = {}
_admin_lock = threading.Lock()


def admin_session(admin_key: str = "") -> str:
    """Neue Verwaltungssitzung: Zufallswert (nicht aus dem Schlüssel ableitbar), läuft nach 8 h ab, Abmelden löscht
    ihn. Nur im Arbeitsspeicher: Neustart des Hausservers meldet alle ab."""
    tok = secrets.token_urlsafe(32)
    now = time.time()
    with _admin_lock:
        for k in [k for k, t in _admin_sessions.items() if t < now]:
            del _admin_sessions[k]
        _admin_sessions[tok] = now + ADMIN_SESSION_S
    return tok


def admin_session_ok(tok: str) -> bool:
    if not tok:
        return False
    with _admin_lock:
        until = next((t for k, t in _admin_sessions.items()
                      if hmac.compare_digest(k.encode(), tok.encode("utf-8", "replace"))), 0.0)
    return until > time.time()


def admin_logout(tok: str) -> None:
    with _admin_lock:
        _admin_sessions.pop(tok, None)


def key_ok(given: str, admin_key: str) -> bool:
    """Schlüsselvergleich in Bytes: Umlaute im eingegebenen Text gaben vorher 400/Abbruch (P2026-12-52)."""
    return hmac.compare_digest(given.encode("utf-8", "replace"), admin_key.encode("utf-8"))


def _cookie(header: str, name: str) -> str:
    for part in header.split(";"):
        k, _, v = part.strip().partition("=")
        if k == name:
            return v
    return ""


ADMIN_LOGIN = """<!doctype html><html lang="de"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Hausserver – Verwaltung</title>
<style>body{font-family:system-ui,sans-serif;max-width:420px;margin:12vh auto;padding:0 16px;color:#1d1d1f}
input,button{font:inherit;padding:10px;width:100%;box-sizing:border-box;margin-top:8px}
button{background:#1f5d8c;color:#fff;border:0;border-radius:8px}#e{color:#b3261e}</style></head><body>
<h1>Verwaltung des Hausservers</h1>
<p>Bitte den Verwaltungsschlüssel eingeben. Er stand beim ersten Start in der Konsole und steht in der Datei
hausserver.json (Eintrag „adminKey“). Sie haben ihn nicht? Fragen Sie Ihre IT oder die Person, die den Hausserver
eingerichtet hat.</p>
<input id="k" type="password" autocomplete="current-password" placeholder="Verwaltungsschlüssel" autofocus>
<button id="b">Anmelden</button><p id="e" role="alert"></p>
<script>async function go(){const r=await fetch('/admin/login',{method:'POST',headers:{'Content-Type':'application/json'},
body:JSON.stringify({key:document.getElementById('k').value})});if(r.ok)location.reload();
else document.getElementById('e').textContent='Schlüssel falsch.'}
document.getElementById('b').onclick=go;document.getElementById('k').onkeydown=e=>{if(e.key==='Enter')go()};</script>
</body></html>"""


def _hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


class Config:
    """hausserver.json: Name, Löschfrist, Verwaltungsschlüssel, gekoppelte Geräte (nur Hash des Schlüssels)."""

    def __init__(self, root: Path):
        self.file = root / "hausserver.json"
        self.lock = threading.Lock()
        self.data = {"name": socket.gethostname() or "Hausserver", "retentionHours": 24, "logRetentionDays": 30,
                     "adminKey": secrets.token_urlsafe(18), "devices": {}, "groups": {}}
        self.fresh = not self.file.exists()     # erster Start: Verwaltungsadresse mit Schlüssel einmal anzeigen
        if self.file.exists():
            try:
                self.data.update(json.loads(self.file.read_text("utf-8")))
            except ValueError:
                log.warning("hausserver.json unlesbar, Standardwerte")
        self.save()

    def save(self) -> None:
        with self.lock:
            tmp = self.file.with_suffix(".tmp")
            tmp.write_text(json.dumps(self.data, ensure_ascii=False, indent=1), "utf-8")
            os.chmod(tmp, 0o600)
            tmp.replace(self.file)

    @property
    def retention_sec(self) -> float:
        return max(1.0, float(self.data.get("retentionHours", 24))) * 3600

    @property
    def log_retention_days(self) -> int:
        """Logbuch aufbewahren (Tage): ältere Einträge in hausserver.log werden automatisch entfernt."""
        try:
            return max(1, min(LOG_MAX_DAYS, int(self.data.get("logRetentionDays", 30))))
        except (TypeError, ValueError):
            return 30

    def add_device(self, name: str, group: str = "") -> tuple[str, str]:
        did, token = secrets.token_hex(6), secrets.token_urlsafe(32)
        self.data["devices"][did] = {"name": name[:60] or "Gerät", "tokenHash": _hash(token),
                                     "created": int(time.time()), "lastSeen": 0, "blocked": False,
                                     "group": group if group in self.data.setdefault("groups", {}) else ""}
        self.save()
        return did, token

    def add_group(self, name: str) -> str:
        """Gremium (z. B. MAV, Betriebsrat): eigener Kopplungscode, alle Aufträge im geschützten Modus."""
        gid = secrets.token_hex(4)
        self.data.setdefault("groups", {})[gid] = {"name": name.strip()[:60] or "Gremium", "protected": True,
                                                   "created": int(time.time())}
        self.save()
        return gid

    def group_of(self, did: str) -> str:
        return self.data["devices"].get(did, {}).get("group", "")

    def is_protected(self, did: str) -> bool:
        g = self.data.setdefault("groups", {}).get(self.group_of(did))
        return bool(g and g.get("protected"))

    def device_for(self, token: str) -> str | None:
        h = _hash(token)
        for did, d in self.data["devices"].items():
            if hmac.compare_digest(d.get("tokenHash", ""), h) and not d.get("blocked"):
                return did
        return None

    def touch(self, did: str) -> None:
        d = self.data["devices"].get(did)
        if d and time.time() - d.get("lastSeen", 0) > 60:
            d["lastSeen"] = int(time.time())
            self.save()

    # ---------------------------------------------------- Vorlagen der Einrichtung

    def org_templates(self) -> list[tpl.CustomTemplate]:
        """Gespeicherte Vorlagen der Einrichtung, immer als origin=org, locked=true."""
        out = tpl.list_from_json(self.data.get("templates") or [])
        return [t.copy(origin=tpl.ORIGIN_ORG, locked=True, org_name=self.data["name"]) for t in out]

    def org_template(self, tid: str | None) -> tpl.CustomTemplate | None:
        return next((t for t in self.org_templates() if t.id == tid), None) if tid else None

    @property
    def templates_updated_at(self) -> int:
        """Stand der Vorlagenliste (ms); steigt bei jedem Anlegen, Ändern und Löschen."""
        return int(self.data.get("templatesUpdatedAt") or 0)

    def _stamp(self) -> int:
        now = max(int(time.time() * 1000), self.templates_updated_at + 1)
        self.data["templatesUpdatedAt"] = now
        return now

    def save_org_template(self, b: dict) -> tpl.CustomTemplate:
        """Anlegen oder (bekannte ID) ändern; prüft und bereinigt wie templates.py. ValueError bei Fehlern."""
        items = self.org_templates()
        tid = str(b.get("id") or "").strip()
        old = next((t for t in items if t.id == tid), None)
        if old is None and len(items) >= ORG_MAX_TEMPLATES:
            raise ValueError(f"Höchstens {ORG_MAX_TEMPLATES} Vorlagen")
        t = clean_org_template(b, old.id if old else tpl.ORG_ID_PREFIX + secrets.token_hex(8), 0,
                               self.data["name"])
        t = t.copy(updated_at=self._stamp())
        raw = [tpl.to_json(x) for x in items]
        i = next((i for i, x in enumerate(items) if x.id == t.id), -1)
        if i >= 0:
            raw[i] = tpl.to_json(t)
        else:
            raw.append(tpl.to_json(t))
        self.data["templates"] = raw
        self.save()
        return t

    def import_org_pack(self, b: dict) -> int:
        """Vorlagenpaket (.json wie templates.json der App oder assistent.pack_file) als Vorlagen der Einrichtung
        übernehmen: gleichnamige Vorlagen der Einrichtung werden ersetzt, neue angehängt. Liefert die Anzahl."""
        content = b.get("content")
        o = json.loads(str(content).lstrip("\ufeff")) if content is not None else b
        items = tpl.list_from_json(o)
        if not items:
            raise ValueError("Die Datei enthält keine Vorlagen.")
        current = self.org_templates()
        raw = [tpl.to_json(x) for x in current]
        stamp = self._stamp()
        n = 0
        for src in items:
            old = next((x for x in current if x.name.strip().lower() == src.name.strip().lower()), None)
            if old is None and len(raw) >= ORG_MAX_TEMPLATES:
                break
            t = clean_org_template(tpl.to_json(src), old.id if old else tpl.ORG_ID_PREFIX + secrets.token_hex(8),
                                   stamp, self.data["name"])
            i = next((i for i, x in enumerate(raw) if x.get("id") == t.id), -1)
            if i >= 0:
                raw[i] = tpl.to_json(t)
            else:
                raw.append(tpl.to_json(t))
            n += 1
        self.data["templates"] = raw
        self.save()
        return n

    def delete_org_template(self, tid: str) -> bool:
        items = self.org_templates()
        keep = [tpl.to_json(t) for t in items if t.id != tid]
        if len(keep) == len(items):
            return False
        self.data["templates"] = keep
        self._stamp()
        self.save()
        return True

    def templates_payload(self) -> dict:
        """Antwort von GET /api/v1/templates."""
        return {"templates": [tpl.to_json(t) for t in self.org_templates()],
                "updatedAt": self.templates_updated_at, "orgName": self.data["name"]}


def clean_org_template(b: dict, tid: str, updated_at: int, org_name: str = "") -> tpl.CustomTemplate:
    """Eingaben der Verwaltungsseite prüfen und bereinigen (gleiche Regeln wie eigene Vorlagen der App)."""
    if not isinstance(b, dict):
        raise ValueError("Vorlage fehlt")
    name = tpl.clean_title(b.get("name") or "")
    if not name:
        raise ValueError("Name der Vorlage fehlt")
    sections = []
    for s in b.get("sections") or []:
        if isinstance(s, dict):
            title, hint = tpl.clean_title(s.get("title") or ""), tpl.clean_hint(s.get("hint") or "")
        else:
            title, hint = tpl.clean_title(s), ""
        if title:
            sections.append(tpl.Section(title, hint))
    if not sections:
        raise ValueError("Mindestens ein Abschnitt mit Überschrift")
    if len(sections) > ORG_MAX_SECTIONS:
        raise ValueError(f"Höchstens {ORG_MAX_SECTIONS} Abschnitte")
    sigs = b.get("signatures") or []
    if isinstance(sigs, str):
        sigs = sigs.splitlines()
    signatures = [x for x in (tpl.clean_title(v) for v in sigs) if x][:ORG_MAX_SIGNATURES]
    keywords = b.get("keywords") or []
    if isinstance(keywords, str):
        keywords = keywords.split(",")
    from .branchen import BRANCHEN
    from .model import template_of
    branche = str(b.get("branche") or "") or None
    return tpl.CustomTemplate(
        id=tid, name=name, description=tpl.clean_hint(b.get("description") or ""),
        document_title=tpl.clean_title(b.get("documentTitle") or ""),
        sections=sections, signatures=signatures,
        show_participants=b.get("showParticipants", True) is not False,
        branche=branche if branche in BRANCHEN else None,
        keywords=[x for x in (tpl.clean_title(k) for k in keywords) if x][:20],
        base=template_of(str(b.get("base") or "")).name,
        origin=tpl.ORIGIN_ORG, locked=True, updated_at=updated_at, org_name=org_name[:60])


# ------------------------------------------------------------------ Zertifikat

def ensure_certificate(folder: Path, host_names: list[str]) -> tuple[Path, Path, str]:
    """Eigenes Zertifikat (10 Jahre). Die App prüft den Fingerabdruck statt einer Zertifizierungsstelle."""
    folder.mkdir(parents=True, exist_ok=True)
    cert, key = folder / "cert.pem", folder / "key.pem"
    if not (cert.exists() and key.exists()):
        openssl = shutil.which("openssl")
        if not openssl:
            raise RuntimeError("openssl fehlt (sudo apt install openssl)")
        san = ",".join([f"DNS:{h}" for h in host_names if not _is_ip(h)]
                       + [f"IP:{h}" for h in host_names if _is_ip(h)])
        subprocess.run([openssl, "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                        "-nodes", "-days", "3650", "-subj", "/CN=Protokoll KI Hausserver",
                        "-addext", f"subjectAltName={san}", "-keyout", str(key), "-out", str(cert)],
                       check=True, capture_output=True)
        os.chmod(key, 0o600)
    return cert, key, fingerprint(cert)


def fingerprint(cert: Path) -> str:
    der = ssl.PEM_cert_to_DER_cert(cert.read_text())
    return hashlib.sha256(der).hexdigest()


def _is_ip(h: str) -> bool:
    try:
        socket.inet_pton(socket.AF_INET6 if ":" in h else socket.AF_INET, h)
        return True
    except OSError:
        return False


def local_addresses() -> list[str]:
    """IP-Adressen im Hausnetz (für QR-Code und Zertifikat)."""
    out = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))     # sendet nichts, wählt nur die Schnittstelle
            out.append(s.getsockname()[0])
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in out and not ip.startswith("127."):
                out.append(ip)
    except OSError:
        pass
    return out or ["127.0.0.1"]


# ------------------------------------------------------------------ Arbeitsspeicher und Verschlüsselung

AAD = b"protokoll-ki-hausserver-v1"
PROTECTED_MAX_SEC = 2 * 3600          # geschützte Aufträge höchstens 2 h (falls das Gerät nie abholt)


def work_dir(root: Path) -> Path:
    """Arbeitsordner für Aufnahmen und Zwischenergebnisse: im Arbeitsspeicher (tmpfs), nie auf der Platte.

    Linux: /dev/shm. Abschalten mit PK_WORK_IN_RAM=0 (dann unter root/work).
    Hinweis für den Betrieb: Auslagerungsspeicher (Swap) abschalten oder verschlüsseln, sonst kann das
    Betriebssystem Arbeitsspeicher auf die Platte auslagern.
    """
    shm = Path("/dev/shm")
    if os.environ.get("PK_WORK_IN_RAM", "1") != "0" and shm.is_dir() and os.access(shm, os.W_OK):
        uid = os.getuid() if hasattr(os, "getuid") else 0
        d = shm / f"protokoll-ki-haus-{uid}-{hashlib.sha256(str(root).encode()).hexdigest()[:8]}"
    else:
        d = root / "work"
    shutil.rmtree(d, ignore_errors=True)          # Reste eines Absturzes
    d.mkdir(parents=True, exist_ok=True)
    os.chmod(d, 0o700)
    return d


def crypto_available() -> bool:
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # noqa: F401
        return True
    except ImportError:
        return False


def seal(data: bytes, key: bytes) -> bytes:
    """AES-256-GCM: 12 Byte Nonce + Geheimtext + 16 Byte Prüfsumme. Schlüssel kommt vom Gerät."""
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    nonce = secrets.token_bytes(12)
    return nonce + AESGCM(key).encrypt(nonce, data, AAD)


def unseal(blob: bytes, key: bytes) -> bytes:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    return AESGCM(key).decrypt(blob[:12], blob[12:], AAD)


def parse_job_key(value: str) -> bytes | None:
    import base64
    try:
        k = base64.urlsafe_b64decode(value.strip() + "=" * (-len(value.strip()) % 4))
    except (ValueError, TypeError):
        return None
    return k if len(k) == 32 else None


# ------------------------------------------------------------------ Aufträge

class _WarmLlm:
    """Sprachmodell bleibt zwischen Aufträgen geladen (spart je Auftrag das Laden großer Modelle)."""

    def __init__(self):
        self.lock = threading.Lock()
        self.real = None
        self.key = None

    def get(self, model_path, context, no_think):
        with self.lock:
            key = (str(model_path), context, no_think)
            if self.real is not None and (self.key != key or self.real._proc is None
                                          or self.real._proc.poll() is not None):
                self.real.close()
                self.real = None
            if self.real is None:
                t0 = time.time()
                self.real = _RealLlm(model_path, context, no_think)
                self.key = key
                log.info("Sprachmodell geladen in %.0f s (%s)", time.time() - t0, self.real.settings)
            self.real._cancel.clear()
            return _Lease(self.real)


class _Lease:
    """Wie LocalLlm, aber close() gibt nur frei statt zu beenden."""

    def __init__(self, real):
        self._real = real

    def __getattr__(self, name):
        return getattr(self._real, name)

    def close(self):
        self._real._cancel.clear()


class HausProcessor(core.Processor):
    """Wie am PC, aber ohne Word/PDF-Ablage und ohne Abgleich mit Besprechungen anderer Geräte.

    Server-Optimierungen gegenüber Handy/PC:
    - Sprachmodell bleibt geladen und wird schon während der Spracherkennung vorgeladen,
    - feinere Sprechererkennung (Fensterversatz 0,1 statt 0,2: weniger falsch zugeordnete Wörter),
    - großer Kontext: lange Sitzungen in einem Durchgang statt in Abschnitten.
    """

    def __init__(self, lib, settings, docs, model_set: catalog.ModelSet):
        self._set = model_set
        self._warm = _WarmLlm()
        self.before_summary: dict = {}      # Besprechung → Schritt vor der Zusammenfassung (Meeting-Bot: Namen)
        super().__init__(lib, settings, docs)
        self.nachpruefung = os.environ.get("PK_NACHPRUEFUNG", "1") != "0"   # zweiter Aufgaben-Durchgang (Zeit da)

    def model_set(self):
        return self._set if catalog.is_installed(self._set) else None

    def write_outputs(self, m):
        return {}

    def _preload(self) -> None:
        s = self._set
        try:
            self._warm.get(catalog.path(s.llm.name), s.context, s.no_think)
        except Exception:  # noqa: BLE001  wird beim Zusammenfassen erneut versucht und gemeldet
            log.warning("Vorladen des Sprachmodells fehlgeschlagen", exc_info=True)

    def _transcribe(self, mid, s):
        threading.Thread(target=self._preload, daemon=True).start()
        super()._transcribe(mid, s)

    def _summarize(self, mid, s, keep_edits=False):
        from . import llm
        hook = self.before_summary.pop(mid, None)
        if hook is not None:
            try:
                hook(mid)
            except Exception:  # noqa: BLE001  Zugabe, das Protokoll entsteht trotzdem
                log.warning("Schritt vor der Zusammenfassung übersprungen", exc_info=True)
        real_cls = llm.LocalLlm
        llm.LocalLlm = lambda path, ctx, no_think=False, **_: self._warm.get(path, ctx, no_think)
        try:
            super()._summarize(mid, s, keep_edits=keep_edits)
        finally:
            llm.LocalLlm = real_cls
        if not self.cancelled.is_set() and verify_enabled(s):
            self._verify(mid, s)
        if not self.cancelled.is_set():
            self._versions(mid, s)

    versions_after_summary = False     # weitere Fassungen erst nach der Gegenprüfung (auf dem Server immer erlaubt)

    def _versions(self, mid, s):
        if not self.version_requests(mid):
            return                      # nichts erbeten: kein Aufruf des Sprachmodells
        try:
            self.make_versions(mid, s, self._warm.get(catalog.path(s.llm.name), s.context, s.no_think))
        except Exception:  # noqa: BLE001  Protokoll ist fertig, nur die Fassungen fehlen
            log.warning("Weitere Fassungen übersprungen", exc_info=True)

    def _verify(self, mid, s):
        from . import gegenpruefung
        self._prog(mid, "SUMMARIZING", 0.99, "Gegenprüfung …")
        try:
            lease = self._warm.get(catalog.path(s.llm.name), s.context, s.no_think)
            checked, stats = gegenpruefung.verify(self.lib.get(mid), lease)
            self.lib.update(mid, lambda x: x.copy(tasks=checked.tasks, summary=checked.summary))
            log.info("Gegenprüfung: %(aufgaben)d Aufgaben, %(beschluesse)d Beschlüsse, "
                     "%(entfernt)d entfernt, %(ergaenzt)d ergänzt", stats)
        except Exception:  # noqa: BLE001  Protokoll bleibt dann wie erzeugt
            log.warning("Gegenprüfung übersprungen", exc_info=True)

    def cancel(self) -> None:
        self.cancelled.set()
        if self._warm.real is not None:
            self._warm.real.cancel()


def verify_enabled(s: catalog.ModelSet) -> bool:
    """Gegenprüfung nur mit großen Modellen (kleine Testmodelle prüfen unzuverlässig); PK_VERIFY=0/1 erzwingt."""
    env = os.environ.get("PK_VERIFY")
    return env == "1" if env in ("0", "1") else s.id.startswith("haus-")


def tune_for_server() -> None:
    """Einstellungen, die auf dem Server die Qualität erhöhen (Rechenzeit ist dort reichlich da)."""
    # Fensterversatz der Sprechererkennung: 0,2 wie Handy/PC. Das feinere 0,1 zählte in halligen Räumen mehr
    # Personen als anwesend waren (Vergleichsaufnahmen 06.12.: Leitungsrunde 6 statt 5, Fallbesprechung 4 statt 3;
    # mit 0,2 stimmte die Sprecherzahl in 4 von 5 Aufnahmen, mit 0,1 nur in 2). PK_SEG_SHIFT überschreibt.
    catalog.SEGMENTATION_SHIFT = float(os.environ.get("PK_SEG_SHIFT", "0.2"))


@dataclass
class Job:
    id: str
    meeting_id: str
    device: str
    created: float
    started: float = 0.0
    finished: float = 0.0
    protected: bool = False
    key: bytes | None = None          # nur bis zur Verschlüsselung des Ergebnisses im Arbeitsspeicher
    sealed: bytes | None = None       # verschlüsseltes Ergebnis (nur das Gerät kann es öffnen)
    error: str | None = None
    template_id: str | None = None    # Vorlage der Besprechung (wird mit dem letzten Auftrag vergessen)


APPROVED_ERROR = "Protokoll ist freigegeben"


class ProtocolApproved(Exception):
    """Die geschickte Besprechung ist freigegeben: Protokoll und Aufgaben dürfen nicht überschrieben werden."""

    def __init__(self):
        super().__init__(f"{APPROVED_ERROR}. Für eine neue Auswertung zuerst die Freigabe aufheben "
                         "(Protokoll ändern oder neu erstellen).")


def package_is_approved(upload: Path) -> bool:
    try:
        with zipfile.ZipFile(upload) as z:
            package.check_sizes(z)
            m = json.loads(z.read("protokoll.json").decode("utf-8")).get("meeting") or {}
    except Exception:  # noqa: BLE001
        return False
    a = m.get("approval")
    return isinstance(a, dict) and a.get("status") == "freigegeben"


class Jobs:
    def __init__(self, root: Path, cfg: Config, model_set: catalog.ModelSet, make_processor=None,
                 work: Path | None = None):
        self.root = root
        self.work = work or root
        self.cfg = cfg
        self.lock = threading.Lock()
        self.intake = threading.RLock()     # Annahme eines Auftrags gegen das Aufräumen verriegelt
        self.last_log_prune = 0.0
        self.jobs: dict[str, Job] = {}
        self.order: list[str] = []
        self.settings = core.SettingsStore(root)
        # Aufgabenabgleich nur mit dem, was das Gerät mitschickt, nie mit Daten anderer Geräte
        self.settings.update(track_tasks=False, watch_downloads=False, model_set=model_set.id)
        # Reste eines Absturzes: der Server hält nichts länger als nötig
        shutil.rmtree(root / "meetings", ignore_errors=True)
        self.lib = core.Library(self.work)            # Aufnahmen und Zwischenstände nur im Arbeitsordner
        self.model_set = model_set
        self.proc = (make_processor(self.lib, self.settings) if make_processor
                     else HausProcessor(self.lib, self.settings, root / "out", model_set))
        threading.Thread(target=self._cleanup_loop, daemon=True).start()
        threading.Thread(target=self._seal_loop, daemon=True).start()

    def submit(self, upload: Path, device: str, protected: bool = False, key: bytes | None = None) -> Job:
        if protected and (key is None or not crypto_available()):
            raise ValueError("Geschützter Auftrag braucht einen Schlüssel vom Gerät")
        if package_is_approved(upload):     # freigegebenes Protokoll nie überschreiben
            raise ProtocolApproved()
        mid = package.meeting_id(upload)
        with self.lock:
            same = [j for j in self.jobs.values() if j.meeting_id == mid]
        if any(j.device != device for j in same):
            raise PermissionError("Diese Besprechung gehört zu einem anderen Gerät")
        for j in same:                      # dasselbe Gerät schickt erneut: alter Auftrag entfällt
            self.delete(j)
        with self.intake:
            m, _ = core.import_file(self.lib, upload, "ALLGEMEIN")
            tid = self._use_template(m.custom_template_id, package.templates_of(upload))
            job = Job(secrets.token_hex(8), m.id, device, time.time(), protected=protected, key=key,
                      template_id=tid)
            with self.lock:
                self.jobs[job.id] = job
                self.order.append(job.id)
        # eine erneut geschickte Besprechung wird immer neu ausgewertet
        self.lib.update(m.id, lambda x: x.copy(status="RECORDED", segments=[], error=None))
        self.proc.enqueue(m.id)
        if protected:
            log.info("Geschützter Auftrag %s angenommen", job.id)     # ohne Gerät/Gremium
        else:
            log.info("Auftrag %s von Gerät %s angenommen", job.id, device)
        return job

    def _use_template(self, tid: str | None, sent: list) -> str | None:
        """Vorlage, mit der die Besprechung ausgewertet wird.

        Vorlage der Einrichtung (ID bekannt): immer die aktuelle Fassung des Servers, auch wenn das Gerät
        eine ältere oder gar keine mitschickt. Sonst die eigene Vorlage aus dem Paket, und zwar in der
        mitgeschickten Fassung (import_file übernimmt nur unbekannte IDs; hier zählt der Stand des Geräts).
        """
        if not tid:
            return None
        t = self.cfg.org_template(tid) or next((x for x in sent if x.id == tid), None)
        if t is None:
            return None                     # unbekannt: eingebaute Vorlage („Allgemein“) wie am PC
        self.lib.templates.save(t)
        return tid

    def _forget_template(self, j: Job) -> None:
        """Eigene Vorlage eines Geräts nicht länger als ihre Aufträge im Arbeitsordner halten."""
        if not j.template_id:
            return
        with self.lock:
            used = any(x.template_id == j.template_id for x in self.jobs.values() if x is not j)
        if not used:
            self.lib.templates.delete(j.template_id)

    # ---------------------------------------------------- geschützter Modus

    def _seal_loop(self) -> None:
        while True:
            time.sleep(0.5)
            try:
                self.seal_finished()
            except Exception:  # noqa: BLE001
                log.exception("Versiegeln")

    def seal_finished(self) -> int:
        """Fertige geschützte Aufträge sofort verschlüsseln und alle Klartextdaten löschen."""
        with self.lock:
            todo = [j for j in self.jobs.values() if j.protected and j.sealed is None and j.error is None]
        n = 0
        for j in todo:
            m = self.lib.get(j.meeting_id)
            if m is None or m.status not in ("DONE", "ERROR") or j.meeting_id in self.proc.queued:
                continue
            if m.status == "DONE":
                tmp = self.work / f"{j.id}{package.EXT}"
                try:
                    self._write_result(m, tmp)
                    j.sealed = seal(tmp.read_bytes(), j.key or b"")
                finally:
                    tmp.unlink(missing_ok=True)
            else:
                j.error = m.error or "Auswertung fehlgeschlagen"
            j.key = None
            j.finished = time.time()
            self.lib.delete(j.meeting_id)
            self._forget_template(j)
            log.info("Geschützter Auftrag %s fertig, Klartext gelöscht", j.id)
            n += 1
        return n

    def _write_result(self, m, target: Path) -> Path:
        ex = self.lib.extra.get(m.id, {})
        pkg = package.Package(m.copy(audio_file=""), ex.get("language") or "de",
                              list(ex.get("vocabulary") or []), "", created_by="hausserver")
        return package.write(target, pkg, None)

    def get(self, jid: str, device: str) -> Job | None:
        with self.lock:
            j = self.jobs.get(jid)
        return j if j and j.device == device else None

    def status(self, j: Job) -> dict:
        if j.sealed is not None:
            return {"jobId": j.id, "status": "DONE", "progress": 1.0, "text": "", "queuePosition": 0,
                    "error": None, "encrypted": True}
        if j.error is not None:
            return {"jobId": j.id, "status": "ERROR", "progress": 0.0, "text": "", "queuePosition": 0,
                    "error": j.error}
        m = self.lib.get(j.meeting_id)
        if m is None:
            return {"jobId": j.id, "status": "GONE"}
        f, text = self.lib.progress.get(j.meeting_id, (1.0 if m.status == "DONE" else 0.0, ""))
        if m.status in ("DONE", "ERROR") and not j.finished:
            j.finished = time.time()
            log.info("Auftrag %s %s nach %.0f s", j.id, m.status, j.finished - j.created)
        if j.protected and m.status == "DONE":
            m = m.copy(status="SUMMARIZING")          # erst nach dem Versiegeln „fertig“
        with self.lock:
            ahead = [self.jobs[x].meeting_id for x in self.order if x in self.jobs]
        waiting = [mid for mid in ahead if mid in self.proc.queued and mid != self.proc.current]
        pos = waiting.index(j.meeting_id) + 1 if j.meeting_id in waiting else 0
        return {"jobId": j.id, "status": m.status, "progress": round(f, 3), "text": text,
                "queuePosition": pos, "error": m.error if m.status == "ERROR" else None}

    def result(self, j: Job, target: Path) -> Path | None:
        if j.protected:
            return None                                # nur verschlüsselt, siehe sealed
        m = self.lib.get(j.meeting_id)
        if m is None or m.status != "DONE":
            return None
        return self._write_result(m, target)

    def delete(self, j: Job) -> None:
        with self.lock:
            self.jobs.pop(j.id, None)
            if j.id in self.order:
                self.order.remove(j.id)
        if j.meeting_id == self.proc.current or j.meeting_id in self.proc.queued:
            if j.meeting_id == self.proc.current:
                self.proc.cancel()
            # der Verarbeiter räumt beim nächsten Durchlauf ab; Daten sofort löschen
        j.key, j.sealed = None, None
        self.lib.delete(j.meeting_id)
        self._forget_template(j)
        log.info("Auftrag %s gelöscht", j.id)

    def _cleanup_loop(self) -> None:
        while True:
            time.sleep(60)
            try:
                self.cleanup()
            except Exception:  # noqa: BLE001
                log.exception("Aufräumen")

    def cleanup(self, now: float | None = None) -> int:
        now = now or time.time()
        limit = self.cfg.retention_sec
        with self.lock:
            old = [j for j in self.jobs.values()
                   if now - j.created > (min(limit, PROTECTED_MAX_SEC) if j.protected else limit)]
        for j in old:
            self.delete(j)
        try:
            self.sweep(now)
        except Exception:  # noqa: BLE001
            log.exception("Reste aufräumen")
        if now - self.last_log_prune >= 3600:        # Logbuch höchstens stündlich kürzen
            self.last_log_prune = now
            n = prune_log(self.root / LOG_FILE, self.cfg.log_retention_days, now)
            if n:
                log.info("Logbuch: %d alte Einträge entfernt", n)
        return len(old)

    def sweep(self, now: float | None = None) -> int:
        """Reste ohne Auftrag entfernen: Besprechungen und Vorlagen im Arbeitsordner, zu denen es keinen
        Auftrag mehr gibt (z. B. weitere Vorlagen aus einem Paket, abgebrochene Annahme), und liegen
        gebliebene temporäre Dateien. Rückgabe: Anzahl entfernter Reste."""
        now = now or time.time()
        n = 0
        with self.intake:
            with self.lock:
                live = {j.meeting_id for j in self.jobs.values()}
                used = {j.template_id for j in self.jobs.values() if j.template_id}
            busy = set(self.proc.queued) | {self.proc.current}
            for m in self.lib.all():
                if m.id not in live and m.id not in busy:
                    self.lib.delete(m.id)
                    n += 1
            for t in list(self.lib.templates.templates):
                if t.id not in used:
                    self.lib.templates.delete(t.id)
                    n += 1
            if self.work != self.root:                # nur im eigenen Arbeitsordner
                for p in self.work.glob("tmp*"):
                    try:
                        if now - p.stat().st_mtime > self.cfg.retention_sec:
                            if p.is_dir():
                                shutil.rmtree(p, ignore_errors=True)
                            else:
                                p.unlink(missing_ok=True)
                            n += 1
                    except OSError:
                        pass
        if n:
            log.info("Aufräumen: %d Reste ohne Auftrag entfernt", n)
        return n

    def snapshot(self) -> list[dict]:
        with self.lock:
            jobs = [self.jobs[x] for x in self.order if x in self.jobs]
        out = []
        for j in jobs:
            s = self.status(j)
            # geschützte Aufträge: auch die Verwaltung sieht nicht, wer sendet
            dev = "geschützt" if j.protected else self.cfg.data["devices"].get(j.device, {}).get("name", "?")
            out.append({"jobId": j.id, "device": dev, "status": s["status"], "progress": s.get("progress", 0),
                        "age": int(time.time() - j.created)})
        return out


# ------------------------------------------------------------------ Kopplung

class Pairing:
    """Einmal-Kopplungscodes: einer für das Haus, je einer pro Gremium (Gerät landet im Gremium)."""

    def __init__(self):
        self.lock = threading.Lock()
        self.codes: dict[str, tuple[str, float]] = {}     # Gremium ("" = Haus) -> (Code, seit)
        self.fails = 0
        self.locked_until = 0.0     # Sperre nach Fehlversuchen (wächst bis PAIR_LOCK_MAX)
        self.lock_sec = 0

    def _new(self, group: str) -> None:
        used = {c for c, _ in self.codes.values()}
        code = f"{secrets.randbelow(10 ** 6):06d}"
        while code in used:
            code = f"{secrets.randbelow(10 ** 6):06d}"
        self.codes[group] = (code, time.time())

    def current(self, group: str = "") -> str:
        with self.lock:
            c = self.codes.get(group)
            if c is None or time.time() - c[1] > PAIR_CODE_TTL:
                self._new(group)
            return self.codes[group][0]

    def valid_sec(self, group: str = "") -> int:
        c = self.codes.get(group)
        return int(PAIR_CODE_TTL - (time.time() - c[1])) if c else 0

    @property
    def since(self) -> float:
        return self.codes.get("", ("", time.time()))[1]

    def check(self, code: str) -> tuple[bool, str]:
        """(gültig, Gremium). Jeder Code gilt einmal; nach mehreren Fehlversuchen werden alle neu."""
        with self.lock:
            code = str(code).strip()
            if time.time() < self.locked_until:    # gesperrt: auch der richtige Code gilt jetzt nicht
                return False, ""
            for group, (c, since) in list(self.codes.items()):
                if time.time() - since > PAIR_CODE_TTL:
                    del self.codes[group]
                    continue
                if hmac.compare_digest(code.encode("utf-8"), c.encode("utf-8")):
                    self._new(group)
                    self.fails, self.lock_sec = 0, 0
                    return True, group
            self.fails += 1
            if self.fails >= PAIR_MAX_FAILS:
                # Durchprobieren: alle Codes verfallen (die Verwaltungsseite zeigt danach neue) und die
                # Kopplung ist gesperrt, jedes Mal doppelt so lange. Früher wurden die Codes nur erneuert –
                # ohne Sperre ließen sich über parallele Verbindungen beliebig viele Codes je Sekunde raten.
                self.codes.clear()
                self.fails = 0
                self.lock_sec = min(PAIR_LOCK_MAX, max(PAIR_LOCK_MIN, self.lock_sec * 2))
                self.locked_until = time.time() + self.lock_sec
            return False, ""


def pair_uri(url: str | list[str], fp: str, code: str, name: str) -> str:
    """Kopplungslink. Mehrere Adressen (z. B. Hausnetz und VPN für unterwegs) als wiederholtes u=."""
    urls = [url] if isinstance(url, str) else list(url)
    q = urllib.parse.urlencode({"u": urls, "f": fp, "c": code, "n": name}, doseq=True)
    return f"protokollki://pair?{q}"


def extra_urls(cfg: "Config", port: int) -> list[str]:
    """Zusätzliche Adressen für unterwegs (VPN, z. B. WireGuard der FritzBox oder des Servers).

    hausserver.json: "extraAddresses": ["10.8.0.1", "puckenhof.fritz.box"] oder PK_EXTRA_ADDRESSES (Komma).
    Ein offener Port ins Internet ist nicht nötig und nicht vorgesehen: unterwegs läuft alles durch den VPN.
    """
    items = list(cfg.data.get("extraAddresses") or [])
    items += [a.strip() for a in os.environ.get("PK_EXTRA_ADDRESSES", "").split(",") if a.strip()]
    out = []
    for a in items:
        a = str(a).strip()
        if not a:
            continue
        out.append(a if a.startswith("https://") else f"https://{a}:{port}")
    return out


# ------------------------------------------------------------------ HTTP

class Haus:
    def __init__(self, root: Path, model_set: catalog.ModelSet, make_processor=None):
        self.root = root
        root.mkdir(parents=True, exist_ok=True)
        self.cfg = Config(root)
        self.work = work_dir(root)
        self.jobs = Jobs(root, self.cfg, model_set, make_processor, self.work)
        self.pairing = Pairing()
        prune_log(root / LOG_FILE, self.cfg.log_retention_days)      # beim Start, danach stündlich
        self.fingerprint = ""
        self.urls: list[str] = []
        self.started = time.time()
        self.downloader = catalog.Downloader()
        self.teams = teamlib.Teams(root)            # Teambereich: nur Geheimtext (pkpc/team.py)
        self.teams.inbox = bool(self.cfg.data.get("teamInbox", True))
        self.team_only = False                      # --nur-team: ohne KI, nur Teambereich und Web-Ansicht
        hausanbindung.attach(self)

    def info(self) -> dict:
        s = self.jobs.model_set
        return {"app": "protokoll-ki-hausserver", "api": 1, "version": __version__, "name": self.cfg.data["name"],
                "model": {"id": s.id, "label": s.label, "ready": (not self.team_only) and catalog.is_installed(s)},
                "team": True, "teamOnly": self.team_only, "teamInbox": self.teams.inbox,
                "queue": len([x for x in self.jobs.snapshot() if x["status"] in ("QUEUED", "TRANSCRIBING",
                                                                                   "SUMMARIZING")])}


def make_handler(haus: Haus):
    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        server_version = "ProtokollKI-Hausserver"
        sys_version = ""

        def log_message(self, fmt, *args):   # keine Adressen/Pfade mit Inhalten ins Logbuch
            pass

        # ---------------------------------------------------- Hilfen
        def _send(self, code: int, body: bytes, ctype: str = "application/json; charset=utf-8",
                  extra: dict | None = None) -> None:
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            # P2026-12-44: keine Adresse an fremde Seiten weitergeben, nicht in fremde Seiten einbetten, nur eigene Inhalte
            self.send_header("Referrer-Policy", "no-referrer")
            self.send_header("X-Frame-Options", "DENY")
            self.send_header("Content-Security-Policy", CSP)
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body)

        def _json(self, code: int, obj) -> None:
            self._send(code, json.dumps(obj, ensure_ascii=False).encode())

        def _err(self, code: int, msg: str) -> None:
            self._json(code, {"error": msg})

        def _device(self) -> str | None:
            auth = self.headers.get("Authorization", "")
            if not auth.startswith("Bearer "):
                return None
            did = haus.cfg.device_for(auth[7:].strip())
            if did:
                haus.cfg.touch(did)
            return did

        def _admin(self, q: dict) -> bool:
            key = (q.get("t") or [""])[0] or self.headers.get("X-Admin-Key", "")
            if key:
                return key_ok(key, haus.cfg.data["adminKey"])
            c = _cookie(self.headers.get("Cookie", ""), ADMIN_COOKIE)
            if not admin_session_ok(c):
                return False
            if self.command in ("GET", "HEAD"):
                return True
            # Cookie allein reicht für Änderungen nicht (P2026-12-52): Anfrage muss von der eigenen Seite kommen
            # und JSON senden – ein Formular einer fremden Seite kann beides nicht.
            origin = self.headers.get("Origin", "")
            if origin and urllib.parse.urlparse(origin).netloc != (self.headers.get("Host") or ""):
                return False
            if self.headers.get("Sec-Fetch-Site", "") == "cross-site":
                return False
            ctype = (self.headers.get("Content-Type") or "").split(";")[0].strip().lower()
            return ctype == "application/json"

        def _admin_cookie(self) -> dict:
            return {"Set-Cookie": f"{ADMIN_COOKIE}={admin_session()}; Path=/; Max-Age={ADMIN_SESSION_S}; Secure; "
                                  "HttpOnly; SameSite=Strict"}

        def _length(self) -> int:
            try:
                n = int(self.headers.get("Content-Length") or 0)
            except ValueError:
                raise ValueError("Länge fehlt") from None
            if n < 0:       # -1 hieße „bis zum Verbindungsende lesen“: Anfrage hinge (Zufallstest)
                raise ValueError("Länge fehlt")
            return n

        def _body_json(self, limit: int = 65536) -> dict:
            n = self._length()
            if n > limit:
                raise ValueError("zu groß")
            v = json.loads(self.rfile.read(n) or b"{}")
            if not isinstance(v, dict):     # Liste/Zahl statt Objekt → 400 statt „Interner Fehler“ (Zufallstest)
                raise ValueError("kein Objekt")
            return v

        def _team(self, method: str) -> bool:
            """Teambereich (/api/v1/team/…) und Web-Ansicht (/team/). True = beantwortet."""
            u = urllib.parse.urlparse(self.path)
            p = u.path.rstrip("/")
            if method == "GET" and (p == "/team" or p.startswith("/team/")):
                if u.path == "/team":
                    self._send(301, b"", "text/plain", {"Location": "/team/"})
                    return True
                f = teamlib.web_file(p[len("/team/"):] if p != "/team" else "")
                if f is None:
                    self._err(404, "Unbekannt")
                    return True
                self._send(200, f[0], f[1], teamlib.WEB_HEADERS)
                return True
            if p != teamlib.API and not p.startswith(teamlib.API + "/"):
                return False
            r = teamlib.handle(haus.teams, method, p, urllib.parse.parse_qs(u.query), self.headers,
                               self._body_json_large, lambda: self._device() is not None)
            if r is None:
                return False
            self._json(*r)
            return True

        def _body_json_large(self) -> dict:
            try:
                n = self._length()
            except ValueError:
                raise teamlib.TeamError(400, "Ungültige Anfrage") from None
            if n > teamlib.MAX_BLOB + 4096:
                # Rest lesen (bis 16 MB), damit der Absender die Antwort bekommt statt eines Verbindungsabbruchs
                left = min(n, 16 * 1024 * 1024)
                while left > 0:
                    chunk = self.rfile.read(min(65536, left))
                    if not chunk:
                        break
                    left -= len(chunk)
                self.close_connection = True
                raise teamlib.TeamError(413, "Anfrage zu groß")
            try:
                v = json.loads(self.rfile.read(n) or b"{}")
            except ValueError:
                raise teamlib.TeamError(400, "Ungültige Anfrage")
            if not isinstance(v, dict):
                raise teamlib.TeamError(400, "Ungültige Anfrage")
            return v

        # ---------------------------------------------------- Routen
        def do_PUT(self):  # noqa: N802
            try:
                if self._team("PUT"):
                    return
            except Exception:  # noqa: BLE001
                log.exception("Anfrage fehlgeschlagen")
                return self._err(500, "Interner Fehler des Hausservers")
            return self._err(404, "Unbekannt")

        def do_GET(self):  # noqa: N802
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            p = u.path.rstrip("/")
            try:
                if self._team("GET"):
                    return
            except Exception:  # noqa: BLE001
                log.exception("Anfrage fehlgeschlagen")
                return self._err(500, "Interner Fehler des Hausservers")
            if hausanbindung.handle(self, haus, "GET", p, q):
                return
            if p in ("", "/health"):
                return self._json(200, {"ok": True})
            if p == f"{API}/info":
                return self._json(200, haus.info())
            if p == "/admin":
                if not self._admin(q):
                    return self._send(200, ADMIN_LOGIN.encode(), "text/html; charset=utf-8")
                if q.get("t"):
                    # Schlüssel aus der Adresse (Browserverlauf) in ein Sitzungs-Cookie tauschen (P2026-12-44)
                    return self._send(303, b"", "text/plain", {"Location": "/admin", **self._admin_cookie()})
                return self._send(200, admin_page(haus).encode(), "text/html; charset=utf-8")
            if p == "/admin/state":
                if not self._admin(q):
                    return self._err(403, "Kein Zugriff")
                return self._json(200, admin_state(haus))
            if p == f"{API}/templates":
                if not self._device():          # alle gekoppelten Geräte, auch die von Gremien
                    return self._err(401, "Gerät nicht gekoppelt")
                return self._json(200, haus.cfg.templates_payload())
            if p.startswith(f"{API}/jobs/"):
                did = self._device()
                if not did:
                    return self._err(401, "Gerät nicht gekoppelt")
                parts = p[len(API) + 6:].split("/")
                j = haus.jobs.get(parts[0], did)
                if j is None:
                    return self._err(404, "Auftrag unbekannt oder schon gelöscht")
                if len(parts) == 1:
                    return self._json(200, haus.jobs.status(j))
                if parts[1] == "result" and j.protected:
                    if j.sealed is None:
                        return self._err(409, "Noch nicht fertig")
                    return self._send(200, j.sealed, "application/octet-stream",
                                      {"X-Encryption": "aes-256-gcm"})
                if parts[1] == "result":
                    with tempfile.TemporaryDirectory(dir=haus.work) as d:
                        f = haus.jobs.result(j, Path(d) / f"ergebnis{package.EXT}")
                        if f is None:
                            return self._err(409, "Noch nicht fertig")
                        return self._send(200, f.read_bytes(), "application/zip")
            return self._err(404, "Unbekannt")

        def do_POST(self):  # noqa: N802
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            p = u.path.rstrip("/")
            if hausanbindung.handle(self, haus, "POST", p, q):
                return
            try:
                if self._team("POST"):
                    return
                if p == f"{API}/pair":
                    b = self._body_json()
                    ok, group = haus.pairing.check(str(b.get("code", "")))
                    if not ok:
                        time.sleep(1)                       # bremst Durchprobieren
                        return self._err(403, "Kopplungscode falsch oder abgelaufen")
                    did, token = haus.cfg.add_device(str(b.get("device") or "Gerät"), group)
                    log.info("Gerät %s gekoppelt", did)
                    g = haus.cfg.data["groups"].get(group, {})
                    return self._json(200, {"deviceId": did, "token": token, "name": haus.cfg.data["name"],
                                            "group": g.get("name", ""), "protected": haus.cfg.is_protected(did)})
                if p == f"{API}/jobs":
                    did = self._device()
                    if not did:
                        return self._err(401, "Gerät nicht gekoppelt")
                    if haus.team_only:
                        return self._err(503, "Dieser Server bietet nur den Teambereich, keine Auswertung")
                    if not catalog.is_installed(haus.jobs.model_set):
                        return self._err(503, "Die KI des Servers wird noch eingerichtet")
                    n = int(self.headers.get("Content-Length") or 0)
                    if n <= 0 or n > MAX_UPLOAD:
                        return self._err(413, "Datei fehlt oder ist zu groß")
                    protected = haus.cfg.is_protected(did) or self.headers.get("X-Protect") == "1"
                    key = parse_job_key(self.headers.get("X-Job-Key", "")) if protected else None
                    if protected and not crypto_available():
                        return self._err(503, "Geschützter Modus nicht verfügbar (Paket cryptography fehlt)")
                    if protected and key is None:
                        return self._err(400, "Geschützter Modus: Schlüssel des Geräts fehlt (App aktualisieren)")
                    fd, name = tempfile.mkstemp(dir=haus.work, suffix=package.EXT)   # im Arbeitsspeicher
                    os.close(fd)                        # Windows: offene Datei ließe sich nicht löschen
                    up = Path(name)
                    try:
                        with open(up, "wb") as out:
                            left = n
                            while left:
                                buf = self.rfile.read(min(left, 1 << 20))
                                if not buf:
                                    raise ValueError("Übertragung abgebrochen")
                                out.write(buf)
                                left -= len(buf)
                        if not package.is_package(up):
                            return self._err(400, "Keine Datei von Protokoll KI")
                        try:
                            job = haus.jobs.submit(up, did, protected, key)
                        except PermissionError as e:
                            return self._err(409, str(e))
                        except ProtocolApproved as e:
                            return self._json(409, {"error": str(e), "code": "freigegeben"})
                    finally:
                        up.unlink(missing_ok=True)
                    return self._json(202, {"jobId": job.id, "protected": job.protected})
                if p == "/admin/logout":
                    # Inhalt lesen, sonst steht er vor der nächsten Anfrage derselben Verbindung (501, Fable P1)
                    try:
                        self._body_json()
                    except ValueError:
                        pass
                    admin_logout(_cookie(self.headers.get("Cookie", ""), ADMIN_COOKIE))
                    return self._send(200, b"{}", extra={"Set-Cookie": f"{ADMIN_COOKIE}=; Path=/; Max-Age=0; "
                                                                        "Secure; HttpOnly; SameSite=Strict"})
                if p == "/admin/login":
                    b = self._body_json()
                    if not key_ok(str(b.get("key") or "").strip(), haus.cfg.data["adminKey"]):
                        time.sleep(1)                       # bremst Durchprobieren
                        return self._err(403, "Schlüssel falsch")
                    return self._send(200, b"{}", extra=self._admin_cookie())
                if p.startswith("/admin/"):
                    if not self._admin(q):
                        return self._err(403, "Kein Zugriff")
                    b = self._body_json(2_000_000 if p == "/admin/template-pack" else 65536)
                    if p == "/admin/block":
                        d = haus.cfg.data["devices"].get(str(b.get("deviceId")))
                        if d:
                            d["blocked"] = bool(b.get("blocked", True))
                            haus.cfg.save()
                    elif p == "/admin/remove":
                        haus.cfg.data["devices"].pop(str(b.get("deviceId")), None)
                        haus.cfg.save()
                    elif p == "/admin/group":
                        if str(b.get("name", "")).strip():
                            haus.cfg.add_group(str(b["name"]))
                    elif p == "/admin/group-remove":
                        gid = str(b.get("groupId"))
                        haus.cfg.data["groups"].pop(gid, None)
                        for d in haus.cfg.data["devices"].values():
                            if d.get("group") == gid:
                                d["blocked"] = True             # Geräte eines entfernten Gremiums sperren
                        haus.cfg.save()
                    elif p == "/admin/team-remove":
                        try:
                            haus.teams.delete(str(b.get("teamId") or ""), admin=True)
                        except teamlib.TeamError:
                            pass
                    elif p == "/admin/template":
                        haus.cfg.save_org_template(b)
                    elif p == "/admin/template-pack":
                        haus.cfg.import_org_pack(b)
                    elif p == "/admin/template-remove":
                        haus.cfg.delete_org_template(str(b.get("id") or ""))
                    elif p == "/admin/settings":
                        if "retentionHours" in b:
                            haus.cfg.data["retentionHours"] = max(1, min(720, int(b["retentionHours"])))
                        if "teamInbox" in b:
                            haus.cfg.data["teamInbox"] = bool(b["teamInbox"])
                            haus.teams.inbox = bool(b["teamInbox"])
                        if "logRetentionDays" in b:
                            haus.cfg.data["logRetentionDays"] = max(1, min(LOG_MAX_DAYS, int(b["logRetentionDays"])))
                            prune_log(haus.root / LOG_FILE, haus.cfg.log_retention_days)
                        if str(b.get("name", "")).strip():
                            haus.cfg.data["name"] = str(b["name"]).strip()[:60]
                        haus.cfg.save()
                    return self._json(200, admin_state(haus))
            except (ValueError, KeyError, TypeError) as e:
                return self._err(400, f"Ungültige Anfrage: {e}")
            except Exception:  # noqa: BLE001  Gerät bekommt immer eine Antwort
                log.exception("Anfrage fehlgeschlagen")
                return self._err(500, "Interner Fehler des Hausservers")
            return self._err(404, "Unbekannt")

        def do_DELETE(self):  # noqa: N802
            p = urllib.parse.urlparse(self.path).path.rstrip("/")
            try:
                if self._team("DELETE"):
                    return
            except Exception:  # noqa: BLE001
                log.exception("Anfrage fehlgeschlagen")
                return self._err(500, "Interner Fehler des Hausservers")
            u = urllib.parse.urlparse(self.path)
            p = u.path.rstrip("/")
            if hausanbindung.handle(self, haus, "DELETE", p, urllib.parse.parse_qs(u.query)):
                return
            if p.startswith(f"{API}/jobs/"):
                did = self._device()
                if not did:
                    return self._err(401, "Gerät nicht gekoppelt")
                j = haus.jobs.get(p[len(API) + 6:], did)
                if j is None:
                    return self._json(200, {"deleted": True})      # schon weg: Ziel erreicht
                haus.jobs.delete(j)
                return self._json(200, {"deleted": True})
            return self._err(404, "Unbekannt")

    return H


def admin_state(haus: Haus) -> dict:
    code = haus.pairing.current()
    url = haus.urls[0] if haus.urls else ""
    groups_cfg = haus.cfg.data.setdefault("groups", {})
    devices = [{"deviceId": k, "name": v["name"], "created": v["created"], "lastSeen": v["lastSeen"],
                "blocked": v.get("blocked", False), "group": groups_cfg.get(v.get("group", ""), {}).get("name", "")}
               for k, v in haus.cfg.data["devices"].items()]
    groups = []
    for gid, g in groups_cfg.items():
        gc = haus.pairing.current(gid)
        groups.append({"groupId": gid, "name": g["name"], "code": gc, "codeValidSec": haus.pairing.valid_sec(gid),
                       "pairUri": pair_uri(haus.urls or [url], haus.fingerprint, gc,
                                           f"{haus.cfg.data['name']} · {g['name']}")})
    return {"info": haus.info(), "code": code, "codeValidSec": haus.pairing.valid_sec(""),
            "pairUri": pair_uri(haus.urls or [url], haus.fingerprint, code, haus.cfg.data["name"]), "urls": haus.urls,
            "fingerprint": haus.fingerprint, "retentionHours": haus.cfg.data["retentionHours"],
            "logRetentionDays": haus.cfg.log_retention_days,
            "devices": devices, "groups": groups, "jobs": haus.jobs.snapshot(),
            "download": haus.downloader.snapshot(), "workInRam": str(haus.work).startswith("/dev/shm"),
            "templates": [tpl.to_json(t) for t in haus.cfg.org_templates()],
            "templatesUpdatedAt": haus.cfg.templates_updated_at,
            "teams": haus.teams.overview(), "teamOnly": haus.team_only, "teamInbox": haus.teams.inbox}


def _qr_svg(text: str) -> str:
    try:
        import segno
    except ImportError:
        return ""
    import io
    buf = io.BytesIO()
    segno.make(text, error="m").save(buf, kind="svg", scale=6, border=2)
    svg = buf.getvalue().decode()
    return svg[svg.find("<svg"):]


def admin_page(haus: Haus) -> str:
    st = admin_state(haus)
    qr = _qr_svg(st["pairUri"]) or "<p>(QR-Code: Paket „segno“ installieren)</p>"
    fp = " ".join(st["fingerprint"][i:i + 4] for i in range(0, 32, 4)).upper()
    rows = "".join(
        f"<tr><td>{html.escape(d['name'])}{(' · ' + html.escape(d['group'])) if d['group'] else ''}</td><td>{time.strftime('%d.%m.%Y %H:%M', time.localtime(d['lastSeen'])) if d['lastSeen'] else '–'}</td>"
        f"<td>{'gesperrt' if d['blocked'] else 'aktiv'}</td>"
        f"<td><button onclick=\"act('block',{{deviceId:'{d['deviceId']}',blocked:{str(not d['blocked']).lower()}}})\">"
        f"{'Entsperren' if d['blocked'] else 'Sperren'}</button> "
        f"<button onclick=\"act('remove',{{deviceId:'{d['deviceId']}'}})\">Entfernen</button></td></tr>"
        for d in st["devices"]) or "<tr><td colspan=4>Noch keine Geräte gekoppelt.</td></tr>"
    jobs = "".join(f"<tr><td>{html.escape(j['device'])}</td><td>{j['status']}</td>"
                   f"<td>{int(j['progress'] * 100)} %</td><td>{j['age'] // 60} min</td></tr>"
                   for j in st["jobs"]) or "<tr><td colspan=4>Keine Aufträge.</td></tr>"
    model = st["info"]["model"]
    groups = "".join(
        f"<div style='border-top:1px solid #eee;padding:8px 0'><b>{html.escape(g['name'])}</b>: Code "
        f"<span class='code' style='font-size:1.4em'>{g['code']}</span> {_qr_svg(g['pairUri'])}"
        f"<button onclick=\"if(confirm('Gremium entfernen? Seine Geräte werden gesperrt.'))act('group-remove',{{groupId:'{g['groupId']}'}})\">Entfernen</button></div>"
        for g in st["groups"]) or "<p>Noch kein Gremium angelegt.</p>"
    templates = _templates_section(st["templates"])
    teams = _teams_section(st)
    return f"""<!doctype html><html lang="de"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Protokoll KI Hausserver</title>
<style>body{{font-family:system-ui,sans-serif;max-width:860px;margin:24px auto;padding:0 16px;color:#1d2433;background:#f5f6f8}}
section{{background:#fff;border-radius:12px;padding:16px 20px;margin:16px 0;box-shadow:0 1px 3px #0001}}
table{{width:100%;border-collapse:collapse}}td,th{{text-align:left;padding:6px 4px;border-bottom:1px solid #eee}}
.code{{font-size:2.2em;letter-spacing:.2em;font-weight:700}}.fp{{font-family:monospace;color:#555}}</style></head><body>
<h1>Protokoll KI Hausserver: {html.escape(haus.cfg.data['name'])}</h1>
<p style="text-align:right"><button id="logout" onclick="fetch('/admin/logout',{{method:'POST',headers:{{'Content-Type':'application/json'}},body:'{{}}'}}).then(()=>location.replace('/admin'))">Abmelden</button></p>
<section><h2>Gerät koppeln</h2><p>In der App: Einstellungen → Hausserver → „QR-Code scannen“.</p>{qr}
<p>Oder von Hand: Adresse <b>{html.escape(st['urls'][0] if st['urls'] else '')}</b>, Code <span class="code">{st['code']}</span>
(gilt noch {max(0, st['codeValidSec']) // 60} min)</p><p class="fp">Fingerabdruck: {fp} …</p></section>
<section><h2>KI</h2><p>{html.escape(model['label'])}: {'bereit' if model['ready'] else 'wird eingerichtet …'}</p></section>
<section><h2>Aufträge</h2><table><tr><th>Gerät</th><th>Status</th><th>Fortschritt</th><th>Alter</th></tr>{jobs}</table>
<p>Aufträge werden gelöscht, sobald das Gerät das Ergebnis abgeholt hat, spätestens nach
<input id="ret" type="number" min="1" max="720" value="{st['retentionHours']}" style="width:4em"> Stunden
<button onclick="act('settings',{{retentionHours:+document.getElementById('ret').value}})">Speichern</button></p>
<p>Logbuch aufbewahren (Tage): <input id="logret" type="number" min="1" max="{LOG_MAX_DAYS}" value="{st['logRetentionDays']}" style="width:5em">
<button onclick="act('settings',{{logRetentionDays:+document.getElementById('logret').value}})">Speichern</button>
<br><small>Ältere Einträge in hausserver.log werden automatisch entfernt (beim Start und stündlich). Das Logbuch
enthält keine Inhalte, nur Zeitpunkt, Gerät und Dauer.</small></p></section>
<section><h2>Gremien mit geschütztem Bereich (z. B. MAV, Betriebsrat)</h2>
<p>Geräte, die mit dem Code eines Gremiums gekoppelt werden, senden nur noch geschützt: Verarbeitung nur im
Arbeitsspeicher, Ergebnis mit dem Schlüssel des Handys verschlüsselt, Klartext sofort gelöscht. Auch die
Verwaltung sieht nicht, welches Gerät sendet. Grenze: Während der Auswertung liegen die Daten kurz im
Arbeitsspeicher des Servers.</p>{groups}
<p><input id="gname" placeholder="Name des Gremiums"> <button onclick="act('group',{{name:document.getElementById('gname').value}})">Gremium anlegen</button></p></section>
{templates}
{teams}
{hausanbindung.admin_section(haus)}
<section><h2>Geräte</h2><table><tr><th>Name</th><th>Zuletzt</th><th>Status</th><th></th></tr>{rows}</table></section>
<script>const t=new URLSearchParams(location.search).get('t')||'';
async function act(a,b){{await fetch('/admin/'+a+'?t='+encodeURIComponent(t),{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify(b)}});location.reload()}}
let editing=false;setTimeout(function r(){{editing?setTimeout(r,15000):location.reload()}},15000)</script></body></html>"""


def _teams_section(st: dict) -> str:
    """Abschnitt „Teambereiche“: nur Kennung, Mitglieder, Größe, letzte Änderung. Inhalte kann der Server nicht lesen."""
    def size(b: int) -> str:
        return f"{b / 1024 ** 2:.1f} MB" if b >= 1024 ** 2 else f"{max(1, b // 1024)} KB"
    rows = "".join(
        f"<tr><td class='fp'>{t['teamId'][:8]}…</td><td>{t['members']}</td><td>{t['records']} · {size(t['bytes'])}</td>"
        f"<td>{time.strftime('%d.%m.%Y %H:%M', time.localtime(t['lastActivity'])) if t['lastActivity'] else '–'}</td>"
        f"<td><button onclick=\"if(confirm('Teambereich mit allen Einträgen endgültig löschen?'))"
        f"act('team-remove',{{teamId:'{t['teamId']}'}})\">Löschen</button></td></tr>"
        for t in st.get("teams") or []) or "<tr><td colspan=5>Noch kein Teambereich angelegt.</td></tr>"
    web = html.escape((st["urls"][0] if st["urls"] else "") + "/team/")
    return f"""<section><h2>Teambereiche (gemeinsame Aufgaben und Protokolle)</h2>
<p>Teams legt man in der App an (Einstellungen → Teambereich), Mitglieder kommen per Einladungslink dazu.
Alles ist Ende-zu-Ende verschlüsselt: Dieser Server speichert nur Geheimtext und sieht weder Aufgaben noch
Namen noch Protokolle. Web-Ansicht im Browser: <b>{web}</b> (Einladungslink aus der App öffnen).</p>
<table><tr><th>Team</th><th>Mitglieder</th><th>Einträge</th><th>Zuletzt geändert</th><th></th></tr>{rows}</table>
<p><label><input type="checkbox" id="teamInbox" {"checked" if st.get("teamInbox", True) else ""}
onchange="act('settings',{{teamInbox:this.checked}})"> Team-Postfach erlauben</label><br>
<small>Kurze Nachrichten, Protokolle und Aufgaben an Kollegen, ebenfalls Ende-zu-Ende verschlüsselt. Jedes Gerät
muss das Postfach zusätzlich selbst einschalten. Ausgeschaltet nimmt der Server keine Nachrichten mehr an und
gibt keine mehr aus. Nachrichten werden nach 90 Tagen gelöscht.</small></p></section>"""


def _templates_section(items: list[dict]) -> str:
    """Abschnitt „Vorlagen der Einrichtung“: Liste, Anlegen, Bearbeiten, Löschen."""
    from .model import TEMPLATES
    rows = "".join(
        f"<tr><td><b>{html.escape(t['name'])}</b><br><small>{html.escape(t.get('description') or '')}</small></td>"
        f"<td>{len(t.get('sections') or [])}</td>"
        f"<td>{time.strftime('%d.%m.%Y %H:%M', time.localtime(int(t.get('updatedAt') or 0) / 1000)) if t.get('updatedAt') else '–'}</td>"
        f"<td><button onclick='tplEdit({i})'>Bearbeiten</button> "
        f"<button onclick=\"if(confirm('Vorlage löschen? Sie verschwindet beim nächsten Abgleich von allen Geräten.'))"
        f"act('template-remove',{{id:TPL[{i}].id}})\">Löschen</button></td></tr>"
        for i, t in enumerate(items)) or "<tr><td colspan=4>Noch keine Vorlage der Einrichtung.</td></tr>"
    bases = "".join(f"<option value='{k}'>{html.escape(v.label)}</option>" for k, v in TEMPLATES.items())
    builtin = {k: {"documentTitle": v.document_title, "signatures": list(v.signatures)} for k, v in TEMPLATES.items()}
    data = json.dumps(items, ensure_ascii=False).replace("<", "\\u003c")  # nichts im Skript beendet es
    return f"""<section><h2>Vorlagen der Einrichtung</h2>
<p>Diese Vorlagen erhalten alle gekoppelten Geräte (auch die der Gremien) automatisch, sobald sie den Server
erreichen. Auf den Geräten sind sie gesperrt: Änderungen nur hier. Gelöschte Vorlagen verschwinden beim
nächsten Abgleich von den Geräten.</p>
<table><tr><th>Vorlage</th><th>Abschnitte</th><th>Geändert</th><th></th></tr>{rows}</table>
<p><button onclick="tplEdit(-1)">Neue Vorlage</button>
<label style="margin-left:12px">Vorlagenpaket importieren (.json): <input type="file" accept=".json,application/json" onchange="tplPack(this)"></label></p>
<div id="tplForm" style="display:none;border-top:1px solid #eee;margin-top:12px;padding-top:8px">
<h3 id="tplHead">Neue Vorlage</h3><input type="hidden" id="tplId">
<p><label>Name<br><input id="tplName" maxlength="80" style="width:100%"></label></p>
<p><label>Beschreibung<br><input id="tplDesc" maxlength="300" style="width:100%"></label></p>
<p><label>Ausgangsvorlage<br><select id="tplBase" onchange="tplBaseChanged()">{bases}</select></label></p>
<p><label>Überschrift des Protokolls<br><input id="tplTitle" maxlength="80" style="width:100%"></label></p>
<p><b>Abschnitte</b> (Überschrift und was hinein soll)</p><div id="tplSecs"></div>
<p><button onclick="tplAddSec('','')">Abschnitt hinzufügen</button></p>
<p><label>Unterschriftsfelder (eines je Zeile, leer = keines)<br><textarea id="tplSigs" rows="3" style="width:100%"></textarea></label></p>
<p><label><input type="checkbox" id="tplPart" checked> Teilnehmende im Protokoll aufführen</label></p>
<p id="tplErr" style="color:#b00020"></p>
<p><button onclick="tplSave()">Speichern</button> <button onclick="tplCancel()">Abbrechen</button></p></div>
<script>const TPL={data};const BUILTIN={json.dumps(builtin, ensure_ascii=False)};
function el(id){{return document.getElementById(id)}}
function tplAddSec(t,h){{const d=document.createElement('div');d.className='sec';d.style.margin='4px 0';
d.innerHTML="<input class='st' maxlength='80' placeholder='Überschrift' style='width:35%'> <input class='sh' maxlength='300' placeholder='Was hinein soll (optional)' style='width:50%'> <button>✕</button>";
d.querySelector('.st').value=t;d.querySelector('.sh').value=h;d.querySelector('button').onclick=()=>d.remove();el('tplSecs').appendChild(d)}}
function tplEdit(i){{editing=true;const t=i>=0?TPL[i]:{{name:'',description:'',documentTitle:'',sections:[],signatures:[],showParticipants:true,base:'ALLGEMEIN'}};
el('tplForm').style.display='block';el('tplHead').textContent=i>=0?'Vorlage bearbeiten':'Neue Vorlage';el('tplErr').textContent='';
el('tplId').value=t.id||'';el('tplName').value=t.name;el('tplDesc').value=t.description||'';el('tplTitle').value=t.documentTitle||'';
el('tplBase').value=t.base||'ALLGEMEIN';el('tplSigs').value=(t.signatures||[]).join('\\n');el('tplPart').checked=t.showParticipants!==false;
el('tplSecs').innerHTML='';(t.sections||[]).forEach(s=>tplAddSec(s.title,s.hint||''));if(!(t.sections||[]).length)tplAddSec('','');
el('tplForm').scrollIntoView()}}
function tplBaseChanged(){{const b=BUILTIN[el('tplBase').value];if(!b)return;if(!el('tplTitle').value)el('tplTitle').value=b.documentTitle;
if(!el('tplSigs').value)el('tplSigs').value=b.signatures.join('\\n')}}
function tplCancel(){{editing=false;el('tplForm').style.display='none'}}
async function tplPack(inp){{const f=inp.files&&inp.files[0];if(!f)return;const content=await f.text();
const r=await fetch('/admin/template-pack?t='+encodeURIComponent(t),{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify({{content}})}});
if(r.ok){{location.reload()}}else{{const e=await r.json().catch(()=>({{}}));alert(e.error||'Import fehlgeschlagen')}}}}
async function tplSave(){{const secs=[...document.querySelectorAll('#tplSecs .sec')].map(d=>({{title:d.querySelector('.st').value,hint:d.querySelector('.sh').value}}));
const b={{id:el('tplId').value,name:el('tplName').value,description:el('tplDesc').value,documentTitle:el('tplTitle').value,base:el('tplBase').value,
sections:secs,signatures:el('tplSigs').value.split('\\n'),showParticipants:el('tplPart').checked}};
const r=await fetch('/admin/template?t='+encodeURIComponent(t),{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify(b)}});
if(r.ok){{editing=false;location.reload()}}else{{const e=await r.json().catch(()=>({{}}));el('tplErr').textContent=e.error||'Speichern fehlgeschlagen'}}}}
</script></section>"""


class _Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 32

    def handle_error(self, request, client_address):   # abgebrochene Verbindungen: kein Inhalt ins Log
        log.debug("Verbindung abgebrochen", exc_info=True)


def serve(haus: Haus, host: str, port: int, tls: bool = True) -> ThreadingHTTPServer:
    addrs = local_addresses()
    srv = _Server((host, port), make_handler(haus))
    srv.daemon_threads = True
    real_port = srv.server_address[1]
    scheme = "https" if tls else "http"
    haus.urls = [f"{scheme}://{a}:{real_port}" for a in addrs]
    extra = extra_urls(haus.cfg, real_port) if tls else []
    haus.urls += [u for u in extra if u not in haus.urls]
    if extra and os.environ.get("PK_PUBLIC_ONLY") == "1":
        haus.urls = list(extra)       # Container/Mietserver: interne Adressen gehören nicht in den Kopplungslink
    hosts = [urllib.parse.urlparse(u).hostname for u in extra]
    addrs = addrs + [h for h in hosts if h and h not in addrs]
    if tls:
        cert, key, haus.fingerprint = ensure_certificate(
            haus.root / "tls", addrs + [socket.gethostname(), "localhost", "127.0.0.1"])
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ctx.load_cert_chain(cert, key)
        # Handschlag erst im Bearbeiter-Thread: ein langsames Gerät blockiert nicht die Annahme
        srv.socket = ctx.wrap_socket(srv.socket, server_side=True, do_handshake_on_connect=False)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


def _lade_fach(d: "catalog.Downloader", s: catalog.ModelSet) -> None:
    """Zusatzpaket „Fachbegriffe genauer“ (zweite Spracherkennung, ~1 GB) nach dem KI-Paket laden: auf dem Server
    immer an (genug Leistung), die Auswertung prüft verhörte Fachbegriffe dann ein zweites Mal."""
    def run() -> None:
        while d.running:
            time.sleep(2)
        if catalog.is_installed(s) and not catalog.is_installed(catalog.FACH):
            log.info("Lade Zusatzpaket %s …", catalog.FACH.label)
            d.start(catalog.FACH)
    threading.Thread(target=run, daemon=True).start()


def download_only(s: catalog.ModelSet) -> int:
    """Lädt das Paket (und „Fachbegriffe genauer“) in PK_MODELS_DIR (fortsetzbar). 0 = vollständig, 1 = Fehler."""
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
    fach = hasattr(s, "whisper")         # Zusatzpaket nach jedem KI-Paket (nicht nach sich selbst)
    if catalog.is_installed(s) and fach and not catalog.is_installed(catalog.FACH):
        return download_only(catalog.FACH)   # type: ignore[arg-type]
    if catalog.is_installed(s):
        log.info("Modelle %s sind vollständig.", s.id)
        return 0
    d = catalog.Downloader()
    d.start(s)
    time.sleep(0.2)
    last = ""
    while d.running:
        snap = d.snapshot()
        if snap["status"] != last:
            last = snap["status"]
            log.info("%s", last)
        time.sleep(2)
    if d.error or not catalog.is_installed(s):
        log.error("%s", d.error or "Modelle unvollständig")
        return 1
    log.info("Modelle %s vollständig geladen.", s.id)
    return download_only(catalog.FACH) if fach else 0   # type: ignore[arg-type]


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="protokoll-ki-hausserver", description=__doc__.split("\n")[0])
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8443)
    ap.add_argument("--no-download", action="store_true", help="Modelle nicht automatisch laden")
    ap.add_argument("--nur-team", action="store_true",
                    help="Nur Teambereich und Web-Ansicht, ohne KI (läuft auf jedem kleinen Rechner, z. B. NAS)")
    ap.add_argument("--download-only", action="store_true",
                    help="nur die Modelle laden und beenden (Mietserver: gemeinsamer, danach schreibgeschützter Ordner)")
    a = ap.parse_args(argv)
    if a.download_only:
        return download_only(server_set())
    root = app_data() / "hausserver"
    root.mkdir(parents=True, exist_ok=True)
    os.chmod(root, 0o700)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s",
                        handlers=[logging.FileHandler(root / "hausserver.log", encoding="utf-8"),
                                  logging.StreamHandler()])
    s = server_set()
    tune_for_server()
    haus = Haus(root, s)
    haus.team_only = a.nur_team
    if not catalog.is_installed(s) and not a.no_download and not a.nur_team:
        log.info("Lade KI-Modelle %s (einmalig, %.1f GB) …", s.id, s.download_bytes / 1e9)
        haus.downloader.start(s)
    if not a.no_download and not a.nur_team:
        _lade_fach(haus.downloader, s)
    serve(haus, a.host, a.port)
    print(f"\nProtokoll KI Hausserver läuft ({'nur Teambereich' if a.nur_team else s.label}).", flush=True)
    for u in haus.urls:
        # Schlüssel nur beim ersten Start in die Konsole (landet sonst bei jedem Start im Systemlogbuch, P2026-12-44)
        print(f"  Verwaltung: {u}/admin" + (f"?t={haus.cfg.data['adminKey']}" if haus.cfg.fresh else ""), flush=True)
    if not haus.cfg.fresh:
        print(f"  Verwaltungsschlüssel: in {haus.cfg.file} (Eintrag adminKey)", flush=True)
    print(f"  Kopplungscode: {haus.pairing.current()} (10 min gültig, neuer Code auf der Verwaltungsseite)",
          flush=True)
    try:
        threading.Event().wait()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
