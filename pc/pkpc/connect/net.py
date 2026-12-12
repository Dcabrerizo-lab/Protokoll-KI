"""HTTP für die Anbindungen: nur Standardbibliothek, Wiederholen bei 429/5xx/Netzfehlern, Retry-After beachten.

Fehlermeldungen für Menschen (deutsch), ohne Inhalte der Anfrage.
"""
from __future__ import annotations

import json
import socket
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field

USER_AGENT = "ProtokollKI-Hausserver/1"
MAX_RETRY_AFTER = 30.0          # länger wartet ein Teilen-Vorgang nicht auf einen Dienst


class ConnectorError(Exception):
    """Fehler beim Zieldienst. status: HTTP-Status (0 = Netz), auth: Anmeldung ungültig/abgelaufen."""

    def __init__(self, message: str, status: int = 0, auth: bool = False, retryable: bool = False):
        super().__init__(message)
        self.status = status
        self.auth = auth
        self.retryable = retryable


@dataclass
class Response:
    status: int
    body: bytes = b""
    headers: dict = field(default_factory=dict)

    def json(self):
        if not self.body:
            return {}
        try:
            return json.loads(self.body.decode("utf-8"))
        except ValueError:
            return {}

    def header(self, name: str) -> str:
        for k, v in self.headers.items():
            if k.lower() == name.lower():
                return v
        return ""


def _ssl_context() -> ssl.SSLContext:
    ctx = ssl.create_default_context()
    try:                                       # eigene CA-Liste (z. B. Unternehmens-Proxy), falls vorhanden
        import certifi                         # noqa: PLC0415
        ctx.load_verify_locations(certifi.where())
    except Exception:  # noqa: BLE001
        pass
    return ctx


_CTX = None


class _SameHostRedirect(urllib.request.HTTPRedirectHandler):
    """Weiterleitungen nur zum selben Rechner und nie von https zu http. Vorher folgte urlopen jeder Weiterleitung
    und schickte den Authorization-Kopf (Zugangstoken) mit, auch an einen fremden Rechner (P2026-12-36).
    Abgelehnte Weiterleitung → Fehler mit dem 3xx-Status."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        old, new = urllib.parse.urlsplit(req.full_url), urllib.parse.urlsplit(newurl)
        if new.scheme.lower() != old.scheme.lower() or new.netloc.lower() != old.netloc.lower():
            return None
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _open(req, timeout: float, https: bool):
    global _CTX
    handlers = [_SameHostRedirect()]
    if https:
        if _CTX is None:
            _CTX = _ssl_context()
        handlers.append(urllib.request.HTTPSHandler(context=_CTX))
    return urllib.request.build_opener(*handlers).open(req, timeout=timeout)


def _retry_after(r: Response, attempt: int) -> float:
    v = r.header("Retry-After")
    try:
        return min(MAX_RETRY_AFTER, max(0.0, float(v)))
    except ValueError:
        return min(MAX_RETRY_AFTER, 1.5 * (2 ** attempt))


def describe(status: int, service: str, body: dict | None = None) -> str:
    detail = ""
    if isinstance(body, dict):
        e = body.get("error")
        if isinstance(e, dict):
            detail = str(e.get("message") or e.get("code") or "")
        elif isinstance(e, str):
            detail = str(body.get("error_description") or body.get("message") or e)
        elif body.get("message"):
            detail = str(body["message"])
    detail = detail.strip().splitlines()[0][:200] if detail.strip() else ""
    base = {
        400: "Anfrage abgelehnt",
        401: "Anmeldung ungültig oder abgelaufen",
        403: "Keine Berechtigung",
        404: "Ziel nicht gefunden (gelöscht oder keine Freigabe für die Anbindung?)",
        409: "Konflikt beim Zieldienst",
        413: "Inhalt zu groß",
        429: "Zu viele Anfragen, bitte später erneut",
    }.get(status, "Dienst nicht erreichbar" if status >= 500 or status == 0 else f"Fehler {status}")
    return f"{service}: {base}" + (f" ({detail})" if detail else "")


def request(method: str, url: str, *, headers: dict | None = None, json_body=None, data: bytes | None = None,
            form: dict | None = None, timeout: float = 20.0, retries: int = 3, service: str = "Dienst",
            sleep=time.sleep, ok=(200, 201, 202, 204)) -> Response:
    """Anfrage mit Wiederholung. Wirft ConnectorError, wenn der Status nicht in ok liegt."""
    if not url.lower().startswith(("https://", "http://")):
        raise ConnectorError(f"{service}: ungültige Adresse")
    h = {"User-Agent": USER_AGENT, "Accept": "application/json"}
    h.update(headers or {})
    if json_body is not None:
        data = json.dumps(json_body, ensure_ascii=False).encode("utf-8")
        h.setdefault("Content-Type", "application/json; charset=utf-8")
    elif form is not None:
        data = urllib.parse.urlencode(form).encode()
        h.setdefault("Content-Type", "application/x-www-form-urlencoded")
    last: ConnectorError | None = None
    for attempt in range(max(1, retries)):
        req = urllib.request.Request(url, data=data, method=method, headers=h)
        try:
            resp = _open(req, timeout, url.lower().startswith("https://"))
            with resp:
                r = Response(resp.status, resp.read(), dict(resp.headers.items()))
        except urllib.error.HTTPError as e:
            try:
                body = e.read()
            except Exception:  # noqa: BLE001
                body = b""
            r = Response(e.code, body, dict(e.headers.items()) if e.headers else {})
        except (urllib.error.URLError, socket.timeout, TimeoutError, ConnectionError, ssl.SSLError, OSError) as e:
            reason = getattr(e, "reason", e)
            last = ConnectorError(f"{service}: nicht erreichbar ({type(reason).__name__})", 0, retryable=True)
            if attempt + 1 < retries:
                sleep(min(MAX_RETRY_AFTER, 1.5 * (2 ** attempt)))
            continue
        if r.status in ok:
            return r
        if r.status == 429 or r.status >= 500:
            last = ConnectorError(describe(r.status, service, r.json()), r.status, retryable=True)
            if attempt + 1 < retries:
                sleep(_retry_after(r, attempt))
            continue
        raise ConnectorError(describe(r.status, service, r.json()), r.status, auth=r.status == 401)
    raise last or ConnectorError(f"{service}: nicht erreichbar")


def is_private_host(url: str) -> bool:
    """Ziel im eigenen Netz (dann ist auch http:// erlaubt)."""
    import ipaddress                                   # noqa: PLC0415
    host = (urllib.parse.urlparse(url).hostname or "").lower()
    if host in ("localhost",) or host.endswith((".local", ".lan", ".home.arpa", ".fritz.box", ".internal")):
        return True
    try:
        ip = ipaddress.ip_address(host)
        return ip.is_private or ip.is_loopback
    except ValueError:
        return False


def check_url(url: str, what: str) -> str:
    """https:// Pflicht, http:// nur im eigenen Netz. Gibt die bereinigte Adresse zurück."""
    url = (url or "").strip()
    p = urllib.parse.urlparse(url)
    if p.scheme not in ("https", "http") or not p.hostname:
        raise ValueError(f"{what}: Adresse muss mit https:// beginnen")
    if p.scheme == "http" and not is_private_host(url):
        raise ValueError(f"{what}: unverschlüsseltes http:// nur im eigenen Netz erlaubt")
    if p.username or p.password:
        raise ValueError(f"{what}: Zugangsdaten nicht in die Adresse schreiben")
    return url
