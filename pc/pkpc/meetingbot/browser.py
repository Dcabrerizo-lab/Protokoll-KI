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
                with wave.open(path, "rb") as r:
                    pcm = r.readframes(trim_to)
                with wave.open(path, "wb") as w:
                    w.setnchannels(1)
                    w.setsampwidth(2)
                    w.setframerate(RATE)
                    w.writeframes(pcm)
                self.frames = trim_to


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
    ua = ("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
          "Chrome/131.0.0.0 Safari/537.36")
    with sync_playwright() as pw:
        kw = dict(headless=opts.headless, args=args)
        if opts.executable:
            kw["executable_path"] = opts.executable
        ctx_kw = dict(locale="en-US", user_agent=ua, viewport={"width": 1280, "height": 800},
                      permissions=["microphone"], ignore_https_errors=False)
        if opts.profile_dir:
            ctx = pw.chromium.launch_persistent_context(opts.profile_dir, **kw, **ctx_kw)
            browser = None
        else:
            browser = pw.chromium.launch(**kw)
            ctx = browser.new_context(**ctx_kw)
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


def _session(ctx, platform, url, sink: WavSink, opts: Options, stop, status, prof, res: Result) -> Result:
    import json  # noqa: PLC0415

    js_prof = {"speaker": prof.get("speaker", []), "participants": prof.get("participants", [])}
    ctx.add_init_script(f"window.__pkProfile = {json.dumps(js_prof)};\n" + CAPTURE_JS)

    def on_audio(_src, b64):
        try:
            sink.add(base64.b64decode(b64))
        except Exception:  # noqa: BLE001
            pass

    def on_event(_src, ev):
        if not isinstance(ev, dict):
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
    page.goto(platforms.browser_url(platform, url, prof), wait_until="domcontentloaded", timeout=60000)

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

    page.evaluate("window.__pkStart && window.__pkStart()")
    started = time.time()
    status("aufnahme", "Schreibt mit")
    sink.last_sound = time.time()
    if opts.notice.strip():
        _post_notice(page, prof, opts.notice.strip())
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
        if _any_visible(page, prof.get("ended", [])) or not _any_visible(page, prof.get("in_meeting", [])):
            mark = sink.frames - RATE           # Ende liegt im letzten Prüfabstand
            # kurz nachprüfen (Oberfläche baut manchmal um)
            page.wait_for_timeout(3000)
            if _any_visible(page, prof.get("ended", [])) or not _any_visible(page, prof.get("in_meeting", [])):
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


def _post_notice(page, prof: dict, text: str) -> None:
    """Hinweis im Chat (Transparenz). Klappt das nicht, läuft die Aufnahme trotzdem; der Name des Bots zeigt es."""
    try:
        if not _first_visible(page, prof.get("chat_input", []), 0):
            b = _first_visible(page, prof.get("chat_open", []), 5)
            if b is not None:
                b.click()
        box = _first_visible(page, prof.get("chat_input", []), 8)
        if box is None:
            log.info("Meeting-Bot: Chat-Hinweis nicht möglich")
            return
        box.click()
        page.keyboard.insert_text(text)
        page.keyboard.press("Enter")
        log.info("Meeting-Bot: Hinweis im Chat gesendet")
    except Exception:  # noqa: BLE001
        log.info("Meeting-Bot: Chat-Hinweis nicht möglich", exc_info=True)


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
