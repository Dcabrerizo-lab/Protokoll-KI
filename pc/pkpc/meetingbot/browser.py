"""Der Bot im Browser: Chromium (Playwright) tritt der Besprechung als Gast bei, nimmt den Ton auf, merkt sich,
wer gerade spricht, und verlässt die Besprechung am Ende wieder. Alles läuft auf dem Hausserver.
"""
from __future__ import annotations

import base64
import logging
import math
import os
import struct
import threading
import time
import wave
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

from . import platforms

log = logging.getLogger("pkpc")

RATE = 16000
CAPTURE_JS = (Path(__file__).parent / "capture.js").read_text("utf-8")


class BotStopped(Exception):
    pass


class JoinError(Exception):
    """Beitreten nicht möglich (Text für Menschen)."""


def available() -> tuple[bool, str]:
    try:
        import playwright.sync_api  # noqa: F401, PLC0415
    except ImportError:
        return False, ("Browser für den Meeting-Bot fehlt: pip install playwright && "
                       "python -m playwright install --with-deps chromium")
    return True, ""


def silence_wav(path: Path, seconds: float = 2.0) -> Path:
    """Stilles „Mikrofon“ für den Browser: der Bot sendet nie Ton in die Besprechung."""
    if not path.exists():
        with wave.open(str(path), "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(RATE)
            w.writeframes(b"\0\0" * int(RATE * seconds))
    return path


@dataclass
class Options:
    name: str = "Protokoll KI (Mitschrift)"
    notice: str = ""                       # Chat-Hinweis nach dem Beitreten (leer = keiner)
    require_notice: bool = False           # ohne gesendeten Chat-Hinweis nicht aufnehmen
    lobby_wait_sec: int = 15 * 60          # so lange im Warteraum warten
    join_timeout_sec: int = 120
    max_sec: int = 4 * 3600
    silence_end_sec: int = 15 * 60         # so lange nichts zu hören: Besprechung gilt als beendet
    headless: bool = True
    executable: str = field(default_factory=lambda: os.environ.get("PK_BOT_CHROMIUM", ""))  # leer = Playwright
    profile_dir: str = ""                  # dauerhaftes Browserprofil (z. B. angemeldetes Google-Konto für Meet)


@dataclass
class Result:
    seconds: float = 0.0
    speakers: list[tuple[float, list[str]]] = field(default_factory=list)   # (Zeit, Namen)
    participants: list[str] = field(default_factory=list)
    ended_by: str = ""
    trim_to: int | None = None         # Abtastwerte bis zum erkannten Ende
    notice_posted: bool | None = None  # None = kein Hinweis eingestellt


class WavSink:
    """Schreibt PCM laufend in eine WAV-Datei und misst die Lautstärke (für „Stille = Ende“)."""

    def __init__(self, path: Path):
        self.w = wave.open(str(path), "wb")
        self.w.setnchannels(1)
        self.w.setsampwidth(2)
        self.w.setframerate(RATE)
        self.frames = 0
        self.last_sound = time.time()
        self.lock = threading.Lock()

    def add(self, pcm: bytes) -> None:
        if len(pcm) % 2:
            pcm = pcm[:-1]
        if not pcm:
            return
        a = np.frombuffer(pcm, dtype="<i2")
        rms = math.sqrt(float(np.mean(a.astype(np.float32) ** 2))) if a.size else 0.0
        with self.lock:
            self.w.writeframes(pcm)
            self.frames += a.size
            if rms > 60:                       # etwa −55 dBFS: Sprache oder Geräusch
                self.last_sound = time.time()

    @property
    def seconds(self) -> float:
        return self.frames / RATE

    def close(self, trim_to: int | None = None) -> None:
        """trim_to: nur die ersten n Abtastwerte behalten (Ton nach dem Ende der Besprechung abschneiden)."""
        with self.lock:
            path = self.w._file.name if hasattr(self.w, "_file") and hasattr(self.w._file, "name") else None
            self.w.close()
            if trim_to is not None and path and 0 <= trim_to < self.frames:
                truncate_wav(Path(path), trim_to)
                self.frames = trim_to


def truncate_wav(path: Path, frames: int) -> None:
    """Kürzt eine 16-bit-Mono-WAV-Datei auf `frames` Abtastwerte, ohne sie in den Speicher zu lesen (vorher wurde
    die ganze Datei gelesen: 4 h ≈ 460 MB). Schreibt die Längen im Kopf neu."""
    with open(path, "r+b") as f:
        head = f.read(12)
        if head[:4] != b"RIFF" or head[8:12] != b"WAVE":
            raise ValueError("keine WAV-Datei")
        while True:
            ch = f.read(8)
            if len(ch) < 8:
                raise ValueError("WAV ohne Daten")
            cid, size = ch[:4], struct.unpack("<I", ch[4:])[0]
            if cid == b"data":
                start = f.tell()
                n = min(size, frames * 2)
                f.truncate(start + n)
                f.seek(start - 4)
                f.write(struct.pack("<I", n))
                f.seek(4)
                f.write(struct.pack("<I", start + n - 8))
                return
            f.seek(size + (size & 1), 1)


def user_agent(version: str) -> str:
    """Browserkennung passend zum tatsächlich gestarteten Chromium (fest eingetragenes „Chrome/131“ lehnen Teams und
    Meet irgendwann als veraltet ab)."""
    major = (version or "").split(".")[0]
    major = major if major.isdigit() else "140"
    system = "Windows NT 10.0; Win64; x64" if os.name == "nt" else "X11; Linux x86_64"
    return f"Mozilla/5.0 ({system}) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{major}.0.0.0 Safari/537.36"


def _first_visible(page, sels: list[str], timeout: float):
    """Ersten sichtbaren Treffer aus mehreren Selektoren innerhalb timeout Sekunden (sonst None)."""
    end = time.time() + timeout
    while True:
        for sel in sels:
            try:
                loc = page.locator(sel).first
                if loc.count() and loc.is_visible():
                    return loc
            except Exception:  # noqa: BLE001  ungültiger/veralteter Selektor: nächster
                continue
        if time.time() >= end:
            return None
        page.wait_for_timeout(300)


def _any_visible(page, sels: list[str]) -> bool:
    return _first_visible(page, sels, 0) is not None


def run(platform: str, url: str, wav: Path, opts: Options, stop: threading.Event, status=lambda s, t="": None,
        prof: dict | None = None, work: Path | None = None) -> Result:
    """Kompletter Ablauf eines Bots. status(code, text) meldet: startet, beitreten, warteraum, aufnahme."""
    from playwright.sync_api import sync_playwright  # noqa: PLC0415

    prof = prof or platforms.PROFILES[platform]
    work = work or wav.parent
    res = Result()
    sink = WavSink(wav)
    status("startet", "Browser startet")
    args = ["--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream",
            f"--use-file-for-fake-audio-capture={silence_wav(work / 'stille.wav')}",
            "--autoplay-policy=no-user-gesture-required", "--disable-blink-features=AutomationControlled",
            "--no-first-run", "--no-default-browser-check", "--disable-notifications", "--mute-audio"]
    if os.geteuid() == 0 if hasattr(os, "geteuid") else False:
        args.append("--no-sandbox")
    with sync_playwright() as pw:
        kw = dict(headless=opts.headless, args=args)
        if opts.executable:
            kw["executable_path"] = opts.executable
        ctx_kw = dict(locale="en-US", viewport={"width": 1280, "height": 800},
                      permissions=["microphone"], ignore_https_errors=False)
        if opts.profile_dir:
            probe = pw.chromium.launch(**kw)          # Version für die Kennung (dauerhaftes Profil liefert keine)
            version = probe.version
            probe.close()
            ctx = pw.chromium.launch_persistent_context(opts.profile_dir, **kw, **ctx_kw, user_agent=user_agent(version))
            browser = None
        else:
            browser = pw.chromium.launch(**kw)
            ctx = browser.new_context(**ctx_kw, user_agent=user_agent(browser.version))
        try:
            return _session(ctx, platform, url, sink, opts, stop, status, prof, res)
        finally:
            sink.close(res.trim_to)
            res.seconds = sink.seconds
            try:
                ctx.close()
                if browser:
                    browser.close()
            except Exception:  # noqa: BLE001
                pass


MEETING_DOMAINS = ("teams.microsoft.com", "teams.live.com", "teams.cloud.microsoft", "zoom.us", "zoom.com",
                   "meet.google.com")


def _host(u: str) -> str:
    from urllib.parse import urlsplit  # noqa: PLC0415
    try:
        return (urlsplit(u).hostname or "").lower()
    except ValueError:
        return ""


def trusted_source(src, allowed: set[str]) -> bool:
    """Ton/Ereignisse nur aus dem Hauptrahmen einer Besprechungsseite (gleicher Host wie die Einladung oder bekannte
    Dienst-Domain). Werbung, eingebettete Rahmen oder eine weitergeleitete fremde Seite können nichts einspeisen."""
    try:
        frame, page = src.get("frame"), src.get("page")
        if frame is None or page is None or frame != page.main_frame:
            return False
        h = _host(frame.url)
    except Exception:  # noqa: BLE001
        return False
    if not h:
        return False
    return h in allowed or any(h == d or h.endswith("." + d) for d in MEETING_DOMAINS)


def _session(ctx, platform, url, sink: WavSink, opts: Options, stop, status, prof, res: Result) -> Result:
    import json  # noqa: PLC0415

    js_prof = {"speaker": prof.get("speaker", []), "participants": prof.get("participants", [])}
    ctx.add_init_script(f"window.__pkProfile = {json.dumps(js_prof)};\n" + CAPTURE_JS)

    start_url = platforms.browser_url(platform, url, prof)
    allowed = {h for h in (_host(url), _host(start_url)) if h}

    def on_audio(src, b64):
        if not trusted_source(src, allowed):    # P2026-12-46: nur die Besprechungsseite selbst liefert Ton
            return
        try:
            sink.add(base64.b64decode(b64))
        except Exception:  # noqa: BLE001
            pass

    def on_event(src, ev):
        if not isinstance(ev, dict) or not trusted_source(src, allowed):
            return
        if ev.get("type") == "speaker":
            res.speakers.append((float(ev.get("t") or 0), [str(x)[:80] for x in ev.get("names") or []][:6]))
        elif ev.get("type") == "participants":
            names = [str(x)[:80] for x in ev.get("names") or []][:200]
            res.participants = list(dict.fromkeys(names))
        elif ev.get("type") == "source":
            log.info("Meeting-Bot: Tonquelle %s (%s)", ev.get("n"), ev.get("why"))

    ctx.expose_binding("__pkAudio", on_audio)
    ctx.expose_binding("__pkEvent", on_event)
    page = ctx.new_page()
    page.set_default_timeout(15000)
    status("beitreten", f"Öffne {platforms.PLATFORM_LABELS.get(platform, platform)}")
    page.goto(start_url, wait_until="domcontentloaded", timeout=60000)

    for step in prof.get("steps", []):
        if stop.is_set():
            raise BotStopped()
        if prof.get("blocked") and _any_visible(page, prof["blocked"]):
            raise JoinError("Der Dienst verlangt eine Sicherheitsprüfung (Captcha). Bitte den Bot in diesem Fall "
                            "nicht nutzen oder die Besprechung ohne Captcha (z. B. mit Konto im Browserprofil) öffnen.")
        if _any_visible(page, prof.get("in_meeting", [])):
            break
        loc = _first_visible(page, step["sel"], float(step.get("timeout", 15)))
        if loc is None:
            if step.get("optional"):
                continue
            if _any_visible(page, prof.get("in_meeting", [])) or _any_visible(page, prof.get("lobby", [])):
                break
            if _any_visible(page, prof.get("ended", [])):
                raise JoinError("Die Besprechung ist beendet oder der Beitritt wurde abgelehnt")
            raise JoinError(f"Beitreten nicht möglich (Schritt „{step['name']}“ nicht gefunden). Die Oberfläche "
                            f"des Dienstes hat sich vermutlich geändert oder Gäste sind nicht zugelassen.")
        try:
            act = step.get("action", "click")
            if act == "fill":
                loc.fill(opts.name)
            elif act == "press":
                loc.press(step.get("key", "Enter"))
            else:
                loc.click()
        except Exception as e:  # noqa: BLE001
            if not step.get("optional"):
                raise JoinError(f"Beitreten nicht möglich (Schritt „{step['name']}“: {type(e).__name__})") from e
        page.wait_for_timeout(500)

    # Warteraum / Einlass
    deadline = time.time() + opts.lobby_wait_sec
    join_deadline = time.time() + opts.join_timeout_sec
    told_lobby = False
    while not _any_visible(page, prof.get("in_meeting", [])):
        if stop.is_set():
            raise BotStopped()
        if _any_visible(page, prof.get("ended", [])):
            raise JoinError("Einlass abgelehnt oder Besprechung beendet")
        if prof.get("blocked") and _any_visible(page, prof["blocked"]):
            raise JoinError("Der Dienst verlangt eine Sicherheitsprüfung (Captcha)")
        in_lobby = _any_visible(page, prof.get("lobby", []))
        if in_lobby and not told_lobby:
            status("warteraum", "Wartet auf Einlass durch die Organisation")
            told_lobby = True
        if time.time() > (deadline if (in_lobby or told_lobby) else join_deadline):
            raise JoinError("Nicht eingelassen (Wartezeit abgelaufen)" if told_lobby
                            else "Beitreten nicht möglich (Besprechung nicht gefunden oder Gäste nicht erlaubt)")
        page.wait_for_timeout(1000)

    # Hinweis im Chat vor dem Mitschneiden (Transparenz gegenüber den Teilnehmenden)
    if opts.notice.strip():
        res.notice_posted = _post_notice(page, prof, opts.notice.strip())
        if not res.notice_posted and opts.require_notice:
            _leave(page, prof)
            raise JoinError("Der Hinweis im Chat ließ sich nicht senden. Laut Einstellung wird ohne Hinweis nicht "
                            "aufgenommen.")
    page.evaluate("window.__pkStart && window.__pkStart()")
    started = time.time()
    status("aufnahme", "Schreibt mit" if res.notice_posted is not False else "Schreibt mit (Chat-Hinweis nicht gesendet)")
    sink.last_sound = time.time()
    # Zoom: Computeraudio kann nach dem Einlass erneut gefragt werden
    for step in prof.get("steps", []):
        if step.get("name") == "Computeraudio":
            loc = _first_visible(page, step["sel"], 3)
            if loc is not None:
                try:
                    loc.click()
                except Exception:  # noqa: BLE001
                    pass

    while True:
        page.wait_for_timeout(1000)
        if stop.is_set():
            res.ended_by = "gestoppt"
            break
        ended = _any_visible(page, prof.get("ended", []))
        if ended or not _any_visible(page, prof.get("in_meeting", [])):
            mark = sink.frames - RATE           # Ende liegt im letzten Prüfabstand
            if _confirm_end(page, prof, sink, ended, stop):
                res.ended_by = "beendet"
                res.trim_to = max(0, mark)
                break
        if time.time() - sink.last_sound > opts.silence_end_sec:
            res.ended_by = "stille"
            break
        if time.time() - started > opts.max_sec:
            res.ended_by = "höchstdauer"
            break
    try:
        page.evaluate("window.__pkStop && window.__pkStop()")
    except Exception:  # noqa: BLE001
        pass
    if res.ended_by != "beendet":
        _leave(page, prof)
    return res


END_CONFIRM_SEC = 30


def _confirm_end(page, prof: dict, sink: WavSink, ended_marker: bool, stop, wait=None, now=time.time) -> bool:
    """Ende bestätigen. Mit Ende-Anzeige reicht eine kurze Nachprüfung. Fehlt nur die Bedienleiste (Umbau der
    Oberfläche, Bildschirmfreigabe), gilt die Besprechung erst als beendet, wenn sie END_CONFIRM_SEC lang fehlt UND
    in dieser Zeit kein Ton kam (vorher reichten etwa 4 s, der Ton wurde abgeschnitten)."""
    wait = wait or page.wait_for_timeout
    if ended_marker:
        wait(3000)
        return _any_visible(page, prof.get("ended", [])) or not _any_visible(page, prof.get("in_meeting", []))
    t0 = now()
    while now() - t0 < END_CONFIRM_SEC:
        if stop.is_set():
            return False
        wait(2000)
        if _any_visible(page, prof.get("ended", [])):
            return True
        if _any_visible(page, prof.get("in_meeting", [])):
            return False
    return now() - sink.last_sound >= END_CONFIRM_SEC


def _post_notice(page, prof: dict, text: str) -> bool:
    """Hinweis im Chat (Transparenz). Rückgabe: gesendet. Ergebnis steht im Status und im Bot-Ergebnis."""
    try:
        if not _first_visible(page, prof.get("chat_input", []), 0):
            b = _first_visible(page, prof.get("chat_open", []), 5)
            if b is not None:
                b.click()
        box = _first_visible(page, prof.get("chat_input", []), 8)
        if box is None:
            log.info("Meeting-Bot: Chat-Hinweis nicht möglich")
            return False
        box.click()
        page.keyboard.insert_text(text)
        page.keyboard.press("Enter")
        log.info("Meeting-Bot: Hinweis im Chat gesendet")
        return True
    except Exception:  # noqa: BLE001
        log.info("Meeting-Bot: Chat-Hinweis nicht möglich", exc_info=True)
        return False


def _leave(page, prof: dict) -> None:
    try:
        b = _first_visible(page, prof.get("leave", []), 3)
        if b is not None:
            b.click()
            c = _first_visible(page, prof.get("leave_confirm", []), 3)
            if c is not None:
                c.click()
            page.wait_for_timeout(1000)
    except Exception:  # noqa: BLE001
        pass


def pcm16(samples: np.ndarray) -> bytes:
    return struct.pack(f"<{len(samples)}h", *np.clip(samples, -32768, 32767).astype(int))
