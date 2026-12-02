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
  Anmeldung: Kopfzeile "Authorization: Bearer <token>".

Verwaltungsseite: https://<server>:<port>/admin?t=<Verwaltungsschlüssel> (Schlüssel steht beim Start in der
Konsole und in hausserver.json). Dort: Kopplungscode/QR-Code, Geräte sperren, Warteschlange, Löschfrist.

Datenschutz: Das Logbuch enthält nie Inhalte (keine Titel, Namen, Texte), nur Zeitpunkt, Gerät, Dauer.
Aufträge werden nach Bestätigung, spätestens nach der Löschfrist (Standard 24 h), vollständig gelöscht.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import html
import json
import logging
import os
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
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from . import __version__, catalog, core, package
from .llm import LocalLlm as _RealLlm   # vor jedem Austausch in HausProcessor._summarize
from .paths import app_data

log = logging.getLogger("pkpc.hausserver")

API = "/api/v1"
MAX_UPLOAD = 4 * 1024 ** 3            # 4 GB (mehrstündige Aufnahme als WAV)
PAIR_CODE_TTL = 600                   # Kopplungscode gilt 10 Minuten
PAIR_MAX_FAILS = 5                    # danach neuer Code


# ------------------------------------------------------------------ Modelle des Servers

GGUF = "https://huggingface.co/unsloth/Qwen3-30B-A3B-Instruct-2507-GGUF/resolve/main"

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

def _hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


class Config:
    """hausserver.json: Name, Löschfrist, Verwaltungsschlüssel, gekoppelte Geräte (nur Hash des Schlüssels)."""

    def __init__(self, root: Path):
        self.file = root / "hausserver.json"
        self.lock = threading.Lock()
        self.data = {"name": socket.gethostname() or "Hausserver", "retentionHours": 24,
                     "adminKey": secrets.token_urlsafe(18), "devices": {}}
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

    def add_device(self, name: str) -> tuple[str, str]:
        did, token = secrets.token_hex(6), secrets.token_urlsafe(32)
        self.data["devices"][did] = {"name": name[:60] or "Gerät", "tokenHash": _hash(token),
                                     "created": int(time.time()), "lastSeen": 0, "blocked": False}
        self.save()
        return did, token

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
        super().__init__(lib, settings, docs)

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

    def _summarize(self, mid, s):
        from . import llm
        real_cls = llm.LocalLlm
        llm.LocalLlm = lambda path, ctx, no_think=False, **_: self._warm.get(path, ctx, no_think)
        try:
            super()._summarize(mid, s)
        finally:
            llm.LocalLlm = real_cls
        if self.cancelled.is_set() or not verify_enabled(s):
            return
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
    catalog.SEGMENTATION_SHIFT = float(os.environ.get("PK_SEG_SHIFT", "0.1"))


@dataclass
class Job:
    id: str
    meeting_id: str
    device: str
    created: float
    started: float = 0.0
    finished: float = 0.0


class Jobs:
    def __init__(self, root: Path, cfg: Config, model_set: catalog.ModelSet, make_processor=None):
        self.root = root
        self.cfg = cfg
        self.lock = threading.Lock()
        self.jobs: dict[str, Job] = {}
        self.order: list[str] = []
        self.settings = core.SettingsStore(root)
        # Aufgabenabgleich nur mit dem, was das Gerät mitschickt, nie mit Daten anderer Geräte
        self.settings.update(track_tasks=False, watch_downloads=False, model_set=model_set.id)
        # Reste eines Absturzes: der Server hält nichts länger als nötig
        shutil.rmtree(root / "meetings", ignore_errors=True)
        self.lib = core.Library(root)
        self.model_set = model_set
        self.proc = (make_processor(self.lib, self.settings) if make_processor
                     else HausProcessor(self.lib, self.settings, root / "out", model_set))
        threading.Thread(target=self._cleanup_loop, daemon=True).start()

    def submit(self, upload: Path, device: str) -> Job:
        mid = package.meeting_id(upload)
        with self.lock:
            same = [j for j in self.jobs.values() if j.meeting_id == mid]
        if any(j.device != device for j in same):
            raise PermissionError("Diese Besprechung gehört zu einem anderen Gerät")
        for j in same:                      # dasselbe Gerät schickt erneut: alter Auftrag entfällt
            self.delete(j)
        m, _ = core.import_file(self.lib, upload, "ALLGEMEIN")
        job = Job(secrets.token_hex(8), m.id, device, time.time())
        with self.lock:
            self.jobs[job.id] = job
            self.order.append(job.id)
        # eine erneut geschickte Besprechung wird immer neu ausgewertet
        self.lib.update(m.id, lambda x: x.copy(status="RECORDED", segments=[], error=None))
        self.proc.enqueue(m.id)
        log.info("Auftrag %s von Gerät %s angenommen", job.id, device)
        return job

    def get(self, jid: str, device: str) -> Job | None:
        with self.lock:
            j = self.jobs.get(jid)
        return j if j and j.device == device else None

    def status(self, j: Job) -> dict:
        m = self.lib.get(j.meeting_id)
        if m is None:
            return {"jobId": j.id, "status": "GONE"}
        f, text = self.lib.progress.get(j.meeting_id, (1.0 if m.status == "DONE" else 0.0, ""))
        if m.status in ("DONE", "ERROR") and not j.finished:
            j.finished = time.time()
            log.info("Auftrag %s %s nach %.0f s", j.id, m.status, j.finished - j.created)
        with self.lock:
            ahead = [self.jobs[x].meeting_id for x in self.order if x in self.jobs]
        waiting = [mid for mid in ahead if mid in self.proc.queued and mid != self.proc.current]
        pos = waiting.index(j.meeting_id) + 1 if j.meeting_id in waiting else 0
        return {"jobId": j.id, "status": m.status, "progress": round(f, 3), "text": text,
                "queuePosition": pos, "error": m.error if m.status == "ERROR" else None}

    def result(self, j: Job, target: Path) -> Path | None:
        m = self.lib.get(j.meeting_id)
        if m is None or m.status != "DONE":
            return None
        ex = self.lib.extra.get(m.id, {})
        pkg = package.Package(m.copy(audio_file=""), ex.get("language") or "de",
                              list(ex.get("vocabulary") or []), "", created_by="hausserver")
        return package.write(target, pkg, None)

    def delete(self, j: Job) -> None:
        with self.lock:
            self.jobs.pop(j.id, None)
            if j.id in self.order:
                self.order.remove(j.id)
        if j.meeting_id == self.proc.current or j.meeting_id in self.proc.queued:
            if j.meeting_id == self.proc.current:
                self.proc.cancel()
            # der Verarbeiter räumt beim nächsten Durchlauf ab; Daten sofort löschen
        self.lib.delete(j.meeting_id)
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
            old = [j for j in self.jobs.values() if now - j.created > limit]
        for j in old:
            self.delete(j)
        return len(old)

    def snapshot(self) -> list[dict]:
        with self.lock:
            jobs = [self.jobs[x] for x in self.order if x in self.jobs]
        out = []
        for j in jobs:
            s = self.status(j)
            dev = self.cfg.data["devices"].get(j.device, {}).get("name", "?")
            out.append({"jobId": j.id, "device": dev, "status": s["status"], "progress": s.get("progress", 0),
                        "age": int(time.time() - j.created)})
        return out


# ------------------------------------------------------------------ Kopplung

class Pairing:
    def __init__(self):
        self.lock = threading.Lock()
        self._new()

    def _new(self) -> None:
        self.code = f"{secrets.randbelow(10 ** 6):06d}"
        self.since = time.time()
        self.fails = 0

    def current(self) -> str:
        with self.lock:
            if time.time() - self.since > PAIR_CODE_TTL:
                self._new()
            return self.code

    def check(self, code: str) -> bool:
        with self.lock:
            if time.time() - self.since > PAIR_CODE_TTL:
                self._new()
                return False
            ok = hmac.compare_digest(str(code).strip(), self.code)
            if ok:
                self._new()            # jeder Code nur einmal
            else:
                self.fails += 1
                if self.fails >= PAIR_MAX_FAILS:
                    self._new()
            return ok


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
        self.jobs = Jobs(root, self.cfg, model_set, make_processor)
        self.pairing = Pairing()
        self.fingerprint = ""
        self.urls: list[str] = []
        self.started = time.time()
        self.downloader = catalog.Downloader()

    def info(self) -> dict:
        s = self.jobs.model_set
        return {"app": "protokoll-ki-hausserver", "api": 1, "version": __version__, "name": self.cfg.data["name"],
                "model": {"id": s.id, "label": s.label, "ready": catalog.is_installed(s)},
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
            return bool(key) and hmac.compare_digest(key, haus.cfg.data["adminKey"])

        def _body_json(self) -> dict:
            n = int(self.headers.get("Content-Length") or 0)
            if n > 65536:
                raise ValueError("zu groß")
            return json.loads(self.rfile.read(n) or b"{}")

        # ---------------------------------------------------- Routen
        def do_GET(self):  # noqa: N802
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            p = u.path.rstrip("/")
            if p in ("", "/health"):
                return self._json(200, {"ok": True})
            if p == f"{API}/info":
                return self._json(200, haus.info())
            if p == "/admin":
                if not self._admin(q):
                    return self._send(403, "Kein Zugriff".encode(), "text/plain; charset=utf-8")
                return self._send(200, admin_page(haus).encode(), "text/html; charset=utf-8")
            if p == "/admin/state":
                if not self._admin(q):
                    return self._err(403, "Kein Zugriff")
                return self._json(200, admin_state(haus))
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
                if parts[1] == "result":
                    with tempfile.TemporaryDirectory(dir=haus.root) as d:
                        f = haus.jobs.result(j, Path(d) / f"ergebnis{package.EXT}")
                        if f is None:
                            return self._err(409, "Noch nicht fertig")
                        return self._send(200, f.read_bytes(), "application/zip")
            return self._err(404, "Unbekannt")

        def do_POST(self):  # noqa: N802
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            p = u.path.rstrip("/")
            try:
                if p == f"{API}/pair":
                    b = self._body_json()
                    if not haus.pairing.check(str(b.get("code", ""))):
                        time.sleep(1)                       # bremst Durchprobieren
                        return self._err(403, "Kopplungscode falsch oder abgelaufen")
                    did, token = haus.cfg.add_device(str(b.get("device") or "Gerät"))
                    log.info("Gerät %s gekoppelt", did)
                    return self._json(200, {"deviceId": did, "token": token, "name": haus.cfg.data["name"]})
                if p == f"{API}/jobs":
                    did = self._device()
                    if not did:
                        return self._err(401, "Gerät nicht gekoppelt")
                    if not catalog.is_installed(haus.jobs.model_set):
                        return self._err(503, "Die KI des Servers wird noch eingerichtet")
                    n = int(self.headers.get("Content-Length") or 0)
                    if n <= 0 or n > MAX_UPLOAD:
                        return self._err(413, "Datei fehlt oder ist zu groß")
                    fd, name = tempfile.mkstemp(dir=haus.root, suffix=package.EXT)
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
                            job = haus.jobs.submit(up, did)
                        except PermissionError as e:
                            return self._err(409, str(e))
                    finally:
                        up.unlink(missing_ok=True)
                    return self._json(202, {"jobId": job.id})
                if p.startswith("/admin/"):
                    if not self._admin(q):
                        return self._err(403, "Kein Zugriff")
                    b = self._body_json()
                    if p == "/admin/block":
                        d = haus.cfg.data["devices"].get(str(b.get("deviceId")))
                        if d:
                            d["blocked"] = bool(b.get("blocked", True))
                            haus.cfg.save()
                    elif p == "/admin/remove":
                        haus.cfg.data["devices"].pop(str(b.get("deviceId")), None)
                        haus.cfg.save()
                    elif p == "/admin/settings":
                        if "retentionHours" in b:
                            haus.cfg.data["retentionHours"] = max(1, min(720, int(b["retentionHours"])))
                        if str(b.get("name", "")).strip():
                            haus.cfg.data["name"] = str(b["name"]).strip()[:60]
                        haus.cfg.save()
                    return self._json(200, admin_state(haus))
            except (ValueError, KeyError) as e:
                return self._err(400, f"Ungültige Anfrage: {e}")
            except Exception:  # noqa: BLE001  Gerät bekommt immer eine Antwort
                log.exception("Anfrage fehlgeschlagen")
                return self._err(500, "Interner Fehler des Hausservers")
            return self._err(404, "Unbekannt")

        def do_DELETE(self):  # noqa: N802
            p = urllib.parse.urlparse(self.path).path.rstrip("/")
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
    devices = [{"deviceId": k, "name": v["name"], "created": v["created"], "lastSeen": v["lastSeen"],
                "blocked": v.get("blocked", False)} for k, v in haus.cfg.data["devices"].items()]
    return {"info": haus.info(), "code": code, "codeValidSec": int(PAIR_CODE_TTL - (time.time() - haus.pairing.since)),
            "pairUri": pair_uri(haus.urls or [url], haus.fingerprint, code, haus.cfg.data["name"]), "urls": haus.urls,
            "fingerprint": haus.fingerprint, "retentionHours": haus.cfg.data["retentionHours"],
            "devices": devices, "jobs": haus.jobs.snapshot(), "download": haus.downloader.snapshot()}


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
        f"<tr><td>{html.escape(d['name'])}</td><td>{time.strftime('%d.%m.%Y %H:%M', time.localtime(d['lastSeen'])) if d['lastSeen'] else '–'}</td>"
        f"<td>{'gesperrt' if d['blocked'] else 'aktiv'}</td>"
        f"<td><button onclick=\"act('block',{{deviceId:'{d['deviceId']}',blocked:{str(not d['blocked']).lower()}}})\">"
        f"{'Entsperren' if d['blocked'] else 'Sperren'}</button> "
        f"<button onclick=\"act('remove',{{deviceId:'{d['deviceId']}'}})\">Entfernen</button></td></tr>"
        for d in st["devices"]) or "<tr><td colspan=4>Noch keine Geräte gekoppelt.</td></tr>"
    jobs = "".join(f"<tr><td>{html.escape(j['device'])}</td><td>{j['status']}</td>"
                   f"<td>{int(j['progress'] * 100)} %</td><td>{j['age'] // 60} min</td></tr>"
                   for j in st["jobs"]) or "<tr><td colspan=4>Keine Aufträge.</td></tr>"
    model = st["info"]["model"]
    return f"""<!doctype html><html lang="de"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Protokoll KI Hausserver</title>
<style>body{{font-family:system-ui,sans-serif;max-width:860px;margin:24px auto;padding:0 16px;color:#1d2433;background:#f5f6f8}}
section{{background:#fff;border-radius:12px;padding:16px 20px;margin:16px 0;box-shadow:0 1px 3px #0001}}
table{{width:100%;border-collapse:collapse}}td,th{{text-align:left;padding:6px 4px;border-bottom:1px solid #eee}}
.code{{font-size:2.2em;letter-spacing:.2em;font-weight:700}}.fp{{font-family:monospace;color:#555}}</style></head><body>
<h1>Protokoll KI Hausserver: {html.escape(haus.cfg.data['name'])}</h1>
<section><h2>Gerät koppeln</h2><p>In der App: Einstellungen → Hausserver → „QR-Code scannen“.</p>{qr}
<p>Oder von Hand: Adresse <b>{html.escape(st['urls'][0] if st['urls'] else '')}</b>, Code <span class="code">{st['code']}</span>
(gilt noch {max(0, st['codeValidSec']) // 60} min)</p><p class="fp">Fingerabdruck: {fp} …</p></section>
<section><h2>KI</h2><p>{html.escape(model['label'])}: {'bereit' if model['ready'] else 'wird eingerichtet …'}</p></section>
<section><h2>Aufträge</h2><table><tr><th>Gerät</th><th>Status</th><th>Fortschritt</th><th>Alter</th></tr>{jobs}</table>
<p>Aufträge werden gelöscht, sobald das Gerät das Ergebnis abgeholt hat, spätestens nach
<input id="ret" type="number" min="1" max="720" value="{st['retentionHours']}" style="width:4em"> Stunden
<button onclick="act('settings',{{retentionHours:+document.getElementById('ret').value}})">Speichern</button></p></section>
<section><h2>Geräte</h2><table><tr><th>Name</th><th>Zuletzt</th><th>Status</th><th></th></tr>{rows}</table></section>
<script>const t=new URLSearchParams(location.search).get('t');
async function act(a,b){{await fetch('/admin/'+a+'?t='+encodeURIComponent(t),{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify(b)}});location.reload()}}
setTimeout(()=>location.reload(),15000)</script></body></html>"""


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


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="protokoll-ki-hausserver", description=__doc__.split("\n")[0])
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8443)
    ap.add_argument("--no-download", action="store_true", help="Modelle nicht automatisch laden")
    a = ap.parse_args(argv)
    root = app_data() / "hausserver"
    root.mkdir(parents=True, exist_ok=True)
    os.chmod(root, 0o700)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s",
                        handlers=[logging.FileHandler(root / "hausserver.log", encoding="utf-8"),
                                  logging.StreamHandler()])
    s = server_set()
    tune_for_server()
    haus = Haus(root, s)
    if not catalog.is_installed(s) and not a.no_download:
        log.info("Lade KI-Modelle %s (einmalig, %.1f GB) …", s.id, s.download_bytes / 1e9)
        haus.downloader.start(s)
    serve(haus, a.host, a.port)
    print(f"\nProtokoll KI Hausserver läuft ({s.label}).", flush=True)
    for u in haus.urls:
        print(f"  Verwaltung: {u}/admin?t={haus.cfg.data['adminKey']}", flush=True)
    print(f"  Kopplungscode: {haus.pairing.current()} (10 min gültig, neuer Code auf der Verwaltungsseite)",
          flush=True)
    try:
        threading.Event().wait()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
