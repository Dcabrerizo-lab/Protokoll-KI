"""Gegenstück zum Hausserver für PC (und Vorlage für die App): koppeln, senden, abholen, löschen.

Das Zertifikat des Servers wird nicht über eine Zertifizierungsstelle geprüft, sondern über den beim
Koppeln (QR-Code) gespeicherten SHA-256-Fingerabdruck. Passt er nicht, bricht die Verbindung ab, bevor
irgendetwas gesendet wird.
"""
from __future__ import annotations

import hashlib
import hmac
import http.client
import json
import ssl
import time
import urllib.parse
from dataclasses import dataclass
from pathlib import Path
from typing import Callable


class HausError(Exception):
    pass


class ProtocolApprovedError(HausError):
    """Der Hausserver lehnt ab: das Protokoll ist freigegeben und wird nicht überschrieben (409)."""


def package_is_approved(package_file: Path) -> bool:
    """Freigegebenes Protokoll im Paket? Dann gar nicht erst senden."""
    import zipfile
    try:
        with zipfile.ZipFile(package_file) as z:
            a = (json.loads(z.read("protokoll.json").decode("utf-8")).get("meeting") or {}).get("approval")
    except Exception:  # noqa: BLE001
        return False
    return isinstance(a, dict) and a.get("status") == "freigegeben"


@dataclass
class Pairing:
    url: str
    fingerprint: str
    code: str
    name: str = ""
    urls: list[str] | None = None     # alle Adressen (Hausnetz, VPN), url = erste


def parse_pair_uri(uri: str) -> Pairing:
    u = urllib.parse.urlparse(uri)
    if u.scheme != "protokollki" or u.netloc != "pair":
        raise HausError("Kein Kopplungscode von Protokoll KI")
    q = urllib.parse.parse_qs(u.query)
    g = lambda k: (q.get(k) or [""])[0]  # noqa: E731
    if not g("u") or len(g("f")) != 64:
        raise HausError("Kopplungscode unvollständig")
    return Pairing(g("u"), g("f").lower(), g("c"), g("n"), list(q.get("u") or []))


class HausClient:
    def __init__(self, url: str, fingerprint: str, token: str = "", timeout: float = 30):
        u = urllib.parse.urlparse(url)
        self.tls = u.scheme == "https"
        self.host, self.port = u.hostname or "", u.port or (443 if self.tls else 80)
        self.fingerprint = fingerprint.lower()
        self.token = token
        self.timeout = timeout

    def _conn(self, timeout: float | None = None) -> http.client.HTTPConnection:
        t = timeout or self.timeout
        if not self.tls:
            return http.client.HTTPConnection(self.host, self.port, timeout=t)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE            # Prüfung über den Fingerabdruck (unten)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        c = http.client.HTTPSConnection(self.host, self.port, timeout=t, context=ctx)
        c.connect()
        der = c.sock.getpeercert(binary_form=True) or b""
        if not hmac.compare_digest(hashlib.sha256(der).hexdigest(), self.fingerprint):
            c.close()
            raise HausError("Das Zertifikat des Hausservers stimmt nicht. Es wurde nichts gesendet.")
        return c

    def _req(self, method: str, path: str, body: bytes | None = None, ctype: str = "application/json",
             timeout: float | None = None, headers: dict | None = None) -> tuple[int, bytes]:
        c = self._conn(timeout)
        try:
            h = {"Content-Type": ctype, **(headers or {})}
            if self.token:
                h["Authorization"] = f"Bearer {self.token}"
            c.request(method, path, body=body, headers=h)
            r = c.getresponse()
            return r.status, r.read()
        finally:
            c.close()

    def _json(self, method: str, path: str, obj=None, ok=(200,)) -> dict:
        st, raw = self._req(method, path, json.dumps(obj).encode() if obj is not None else None)
        try:
            data = json.loads(raw or b"{}")
        except ValueError:
            data = {}
        if st not in ok:
            raise HausError(data.get("error") or f"Hausserver antwortet mit Fehler {st}")
        return data

    # ------------------------------------------------------------ Schnittstelle

    def info(self) -> dict:
        return self._json("GET", "/api/v1/info")

    def pair(self, code: str, device: str) -> str:
        return self.pair_info(code, device)["token"]

    def pair_info(self, code: str, device: str) -> dict:
        """Koppeln; Antwort enthält u. a. "protected" (Gerät gehört zu einem Gremium)."""
        d = self._json("POST", "/api/v1/pair", {"code": code, "device": device})
        self.token = d["token"]
        self.protected = bool(d.get("protected"))
        return d

    protected = False

    @staticmethod
    def new_key() -> bytes:
        """Schlüssel je Auftrag: nur damit lässt sich das Ergebnis eines geschützten Auftrags öffnen."""
        import secrets
        return secrets.token_bytes(32)

    def submit(self, package_file: Path, key: bytes | None = None, protect: bool = False) -> str:
        import base64
        extra = {}
        if key is not None:
            extra["X-Job-Key"] = base64.urlsafe_b64encode(key).decode().rstrip("=")
        if protect:
            extra["X-Protect"] = "1"
        st, raw = self._req("POST", "/api/v1/jobs", Path(package_file).read_bytes(), "application/zip",
                            timeout=600, headers=extra)
        try:
            data = json.loads(raw or b"{}")
        except ValueError:
            data = {}
        if st == 409 and data.get("code") == "freigegeben":
            raise ProtocolApprovedError(data.get("error") or "Protokoll ist freigegeben")
        if st != 202:
            raise HausError(data.get("error") or f"Hausserver antwortet mit Fehler {st}")
        return data["jobId"]

    def status(self, job: str) -> dict:
        return self._json("GET", f"/api/v1/jobs/{job}")

    def result(self, job: str, target: Path, key: bytes | None = None) -> Path:
        st, raw = self._req("GET", f"/api/v1/jobs/{job}/result", timeout=120)
        if st != 200:
            raise HausError("Ergebnis noch nicht verfügbar")
        if key is not None:                         # geschützter Auftrag: erst hier wird es lesbar
            from cryptography.hazmat.primitives.ciphers.aead import AESGCM
            raw = AESGCM(key).decrypt(raw[:12], raw[12:], b"protokoll-ki-hausserver-v1")
        Path(target).write_bytes(raw)
        return Path(target)

    def templates(self) -> dict:
        """Vorlagen der Einrichtung: {"templates": [JSON wie templates.py], "updatedAt": ms, "orgName"}."""
        return self._json("GET", "/api/v1/templates")

    def delete(self, job: str) -> None:
        self._json("DELETE", f"/api/v1/jobs/{job}")

    def run(self, package_file: Path, target: Path, on_progress: Callable[[dict], bool] | None = None,
            poll: float = 2.0, max_wait: float = 6 * 3600, protect: bool = False) -> Path:
        """Senden, warten, abholen, auf dem Server löschen. on_progress -> False bricht ab (und löscht).

        Ein freigegebenes Protokoll wird nicht gesendet (ProtocolApprovedError), der Server lehnt es ohnehin ab.
        """
        if package_is_approved(package_file):
            raise ProtocolApprovedError("Protokoll ist freigegeben. Für eine neue Auswertung zuerst die "
                                        "Freigabe aufheben (Protokoll ändern oder neu erstellen).")
        key = self.new_key() if (protect or self.protected) else None
        job = self.submit(package_file, key=key, protect=protect)
        end = time.time() + max_wait
        try:
            while time.time() < end:
                s = self.status(job)
                if on_progress and on_progress(s) is False:
                    raise HausError("Abgebrochen")
                if s["status"] == "DONE":
                    return self.result(job, target, key=key)
                if s["status"] in ("ERROR", "GONE"):
                    raise HausError(s.get("error") or "Auswertung auf dem Hausserver fehlgeschlagen")
                time.sleep(poll)
            raise HausError("Hausserver hat nicht rechtzeitig geantwortet")
        finally:
            try:
                self.delete(job)
            except Exception:  # noqa: BLE001  Löschfrist auf dem Server greift ohnehin
                pass


# ------------------------------------------------------------ Anbindungen und Meeting-Bot (Hausserver ab 12/2026)

def _client_ext():
    """Methoden für Teilen und Meeting-Bot; ältere Server antworten mit 404 (dann ausblenden)."""

    def connectors(self) -> dict:
        """{"enabled", "targets": [{"id","label","levels","email","defaultRecipients","tasksOnly"}], …}."""
        try:
            return self._json("GET", "/api/v1/connectors")
        except HausError:
            return {"enabled": False, "targets": []}

    def share(self, meeting_json: dict, targets: list[str], level: str = "ergebnis",
              task_ids: list[str] | None = None, recipients: list[str] | None = None, note: str = "") -> dict:
        """Teilen an Ziele des Servers; confirmed=True heißt: ein Mensch hat es gerade ausdrücklich ausgelöst."""
        body = {"meeting": meeting_json, "targets": targets, "level": level, "confirmed": True,
                "recipients": recipients or [], "note": note}
        if task_ids is not None:
            body["taskIds"] = task_ids
        return self._json("POST", "/api/v1/share", body, ok=(202,))

    def share_status(self, share_id: str) -> dict:
        return self._json("GET", f"/api/v1/share/{share_id}")

    def share_wait(self, *a, poll: float = 1.0, max_wait: float = 180, **kw) -> dict:
        s = self.share(*a, **kw)
        end = time.time() + max_wait
        while not s.get("done") and time.time() < end:
            time.sleep(poll)
            s = self.share_status(s["shareId"])
        return s

    def bot(self) -> dict:
        try:
            return self._json("GET", "/api/v1/bot")
        except HausError:
            return {"enabled": False, "sessions": []}

    def bot_send(self, url: str, title: str = "", start_ms: int | None = None, language: str = "de",
                 key: bytes | None = None) -> dict:
        import base64
        body = json.dumps({"url": url, "title": title, "startAt": start_ms, "language": language}).encode()
        extra = {"X-Job-Key": base64.urlsafe_b64encode(key).decode().rstrip("=")} if key else None
        st, raw = self._req("POST", "/api/v1/bot/sessions", body, headers=extra)
        data = json.loads(raw or b"{}")
        if st != 201:
            raise HausError(data.get("error") or f"Hausserver antwortet mit Fehler {st}")
        return data

    def bot_stop(self, session_id: str) -> dict:
        return self._json("POST", f"/api/v1/bot/sessions/{session_id}/stop", {})

    def bot_remove(self, session_id: str) -> None:
        self._json("DELETE", f"/api/v1/bot/sessions/{session_id}")

    for f in (connectors, share, share_status, share_wait, bot, bot_send, bot_stop, bot_remove):
        setattr(HausClient, f.__name__, f)


_client_ext()
