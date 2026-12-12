"""Online-Besprechungen ohne Bot mitschneiden: Mikrofon und Systemton (Lautsprecher/Headset) gleichzeitig.

Windows: WASAPI-Loopback, Linux: Monitorquelle von PulseAudio/PipeWire – beides über das Paket „soundcard“
(BSD-Lizenz, reines Python über cffi). Jede Spur wird als eigene WAV-Datei (16 kHz mono) laufend geschrieben;
zweispur.prepare richtet sie nach dem Stopp aus, entfernt das Lautsprecher-Echo und mischt sie.

Außerdem: erkennen, ob gerade ein Besprechungsprogramm (Teams, Zoom, Webex, Softphone …) das Mikrofon nutzt.
"""
from __future__ import annotations

import logging
import re
import subprocess
import sys
import threading
import time
import wave
from contextlib import contextmanager
from pathlib import Path

import numpy as np

log = logging.getLogger("pkpc")

RATE = 16000
BLOCK = RATE // 10          # 100 ms je Lesevorgang
START_WAIT = 15.0           # Sekunden, die alle Spuren zusammen zum Starten haben (Windows-Geräte brauchen teils länger)


# ------------------------------------------------------------------ soundcard laden

_sc = None
_sc_error: str | None = None


_sc_lock = threading.Lock()


def _soundcard():
    """soundcard erst bei Bedarf laden (Linux: verbindet sich beim Import mit dem Tonserver).

    Windows: soundcard initialisiert COM beim Import selbst und hält ein „schon initialisiert“ (S_FALSE)
    für einen Fehler. Deshalb in einem frischen Thread ohne COM laden."""
    global _sc, _sc_error
    with _sc_lock:
        if _sc is not None:
            return _sc
        if not sys.argv or not sys.argv[0]:      # soundcard leitet daraus den Programmnamen für Pulse ab
            sys.argv = ["protokoll-ki"] + sys.argv[1:]
        box: dict = {}

        def load():
            try:
                import soundcard
                box["sc"] = soundcard
            except BaseException as e:  # noqa: BLE001
                box["err"] = e
        t = threading.Thread(target=load, name="soundcard-laden", daemon=True)
        t.start()
        t.join(30)
        if "sc" not in box:
            e = box.get("err")
            _sc_error = (str(e) or type(e).__name__) if e else "Zeitüberschreitung"
            raise RuntimeError(unavailable_text(_sc_error)) from e
        sc = box["sc"]
        _sc, _sc_error = sc, None
        try:
            if sys.platform.startswith("linux"):
                sc.set_name("Protokoll KI")
        except Exception:  # noqa: BLE001
            pass
        return sc


def unavailable_text(detail: str = "") -> str:
    if sys.platform.startswith("linux"):
        base = ("Der Systemton kann nicht aufgenommen werden: Es wurde kein PulseAudio-/PipeWire-Tonserver gefunden "
                "(Paket „pipewire-pulse“ oder „pulseaudio“).")
    else:
        base = "Der Systemton kann nicht aufgenommen werden."
    return f"{base} ({detail})" if detail else base


@contextmanager
def _com():
    """Windows: COM im aktuellen Thread bereitstellen (WASAPI), danach wieder freigeben."""
    if sys.platform != "win32":
        yield
        return
    import ctypes
    ole32 = ctypes.windll.ole32
    hr = ole32.CoInitializeEx(None, 0)          # COINIT_MULTITHREADED
    try:
        yield
    finally:
        if hr in (0, 1):                         # S_OK, S_FALSE: wir haben initialisiert
            ole32.CoUninitialize()


def available() -> tuple[bool, str]:
    try:
        _soundcard()
        return True, ""
    except Exception as e:  # noqa: BLE001
        return False, str(e)


# ------------------------------------------------------------------ Geräte

def devices() -> dict:
    """Mikrofone und Systemton-Quellen mit sinnvollem Standard (Standard-Mikrofon, Ton des Standard-Ausgabegeräts)."""
    try:
        sc = _soundcard()
    except Exception as e:  # noqa: BLE001
        return {"available": False, "error": str(e), "mics": [], "systems": []}
    with _com():
        try:
            allm = sc.all_microphones(include_loopback=True)
            spk = _safe(sc.default_speaker)
            dmic = _safe(sc.default_microphone)
        except Exception as e:  # noqa: BLE001
            return {"available": False, "error": unavailable_text(str(e)), "mics": [], "systems": []}
        mics, systems = [], []
        for m in allm:
            entry = {"id": str(m.id), "name": _nice(m.name)}
            (systems if _is_loopback(m) else mics).append(entry)
        dsys = _default_system_id(systems, spk)
        dmic_id = str(dmic.id) if dmic is not None and not _is_loopback(dmic) else (mics[0]["id"] if mics else "")
        for e in mics:
            e["default"] = e["id"] == dmic_id
        for e in systems:
            e["default"] = e["id"] == dsys
        return {"available": True, "error": "", "mics": mics, "systems": systems,
                "defaultMic": dmic_id, "defaultSystem": dsys}


def _safe(fn):
    try:
        return fn()
    except Exception:  # noqa: BLE001
        return None


def _is_loopback(m) -> bool:
    try:
        return bool(m.isloopback)
    except Exception:  # noqa: BLE001
        return "monitor" in str(getattr(m, "id", "")).lower()


def _nice(name: str) -> str:
    return re.sub(r"^Monitor of ", "Ton von ", str(name))


def _default_system_id(systems: list[dict], spk) -> str:
    if not systems:
        return ""
    if spk is not None:
        sid, sname = str(getattr(spk, "id", "")), str(getattr(spk, "name", ""))
        for e in systems:              # Linux: "<sink>.monitor", Windows: gleiche ID/Name wie der Lautsprecher
            if e["id"] in (sid, sid + ".monitor"):
                return e["id"]
        for e in systems:
            if sname and (e["name"] == sname or e["name"].endswith(sname)):
                return e["id"]
    return systems[0]["id"]


# ------------------------------------------------------------------ Aufnahme

class _Track:
    """Eine Spur: liest in einem eigenen Thread vom Gerät und schreibt laufend in eine WAV-Datei."""

    def __init__(self, kind: str, dev_id: str, path: Path | None, owner: "OnlineRecorder"):
        self.kind, self.dev_id, self.path, self.owner = kind, dev_id, path, owner
        self.level = 0.0
        self.peak_hold = 0.0
        self.frames = 0
        self.t_first: float | None = None   # Zeitpunkt der ersten Probe (perf_counter)
        self.padded = 0                      # mit Stille aufgefüllte Proben (Gerät lieferte nichts)
        self.error: str | None = None
        self.started = threading.Event()
        self.stop = threading.Event()
        self.last_active = time.time()
        self.heard = False                   # schon einmal Ton gehabt?
        self.thread = threading.Thread(target=self._run, name=f"aufnahme-{kind}", daemon=True)

    def _open(self, sc):
        dev = sc.get_microphone(self.dev_id, include_loopback=True)
        return dev.recorder(samplerate=RATE, blocksize=BLOCK)

    def _run(self) -> None:
        w = None
        try:
            with _com():
                sc = _soundcard()
                rec = self._open(sc)
                with rec:
                    if self.path is not None:
                        w = wave.open(str(self.path), "wb")
                        w.setnchannels(1)
                        w.setsampwidth(2)
                        w.setframerate(RATE)
                    self.started.set()
                    while not self.stop.is_set():
                        data = rec.record(numframes=BLOCK)
                        x = data.mean(axis=1) if data.ndim > 1 else data
                        x = np.nan_to_num(x.astype(np.float32))
                        now = time.perf_counter()
                        if self.t_first is None:
                            self.t_first = now - len(x) / RATE
                        rms = float(np.sqrt(np.mean(x ** 2))) if len(x) else 0.0
                        self.level = min(1.0, rms * 6)
                        if rms > 0.003:
                            self.last_active = time.time()
                            self.heard = True
                        if self.owner.paused:
                            continue
                        # Liefert das Gerät eine Zeit lang nichts (Linux: Ausgabe ruht, Strom startet später),
                        # mit Stille auffüllen, damit beide Spuren auf der Uhrzeit bleiben. Am Anfang genau,
                        # danach erst ab 1 s Rückstand (Takt der Soundkarte weicht leicht von der Uhr ab).
                        self._pad(w, self.owner.position(now) - len(x), 0.1 if self.frames == 0 else 1.0)
                        self._write(w, x)
                    self._pad(w, self.owner.position(self.owner.t_stop or time.perf_counter()), 0.5)
        except Exception as e:  # noqa: BLE001
            log.exception("Aufnahme %s", self.kind)
            self.error = str(e) or type(e).__name__
            self.started.set()
        finally:
            if w is not None:
                w.close()

    def _write(self, w, x: np.ndarray) -> None:
        if w is not None:
            w.writeframes((np.clip(x, -1, 1) * 32767).astype("<i2").tobytes())
        self.frames += len(x)

    def _pad(self, w, expected: int, limit_sec: float) -> None:
        gap = expected - self.frames
        if gap > limit_sec * RATE:
            self._write(w, np.zeros(gap, np.float32))
            self.padded += gap


class OnlineRecorder:
    """Mikrofon + Systemton gleichzeitig. Ohne Pfade nur Pegel (Vorschau im Startdialog)."""

    def __init__(self):
        self.lock = threading.Lock()
        self.active = False
        self.preview = False
        self.paused = False
        self.meeting_id: str | None = None
        self.tracks: dict[str, _Track] = {}
        self.error: str | None = None
        self.t0 = 0.0                 # Start (perf_counter), gemeinsame Uhr beider Spuren
        self.t_stop: float | None = None
        self._paused_sum = 0.0
        self._pause_t: float | None = None

    def state(self) -> dict:
        mic, sysr = self.tracks.get("mic"), self.tracks.get("system")
        frames = max((t.frames for t in self.tracks.values()), default=0)
        now = time.time()
        return {"active": self.active, "online": True, "paused": self.paused, "meetingId": self.meeting_id,
                "seconds": frames / RATE, "level": round(max(mic.level if mic else 0, sysr.level if sysr else 0), 3),
                "levels": {"mic": round(mic.level, 3) if mic else None, "system": round(sysr.level, 3) if sysr else None},
                # seit wann ohne Ton (Hinweis „kein Systemton“ in der Oberfläche)
                "silent": {k: round(now - t.last_active, 1) for k, t in self.tracks.items()},
                "heard": {k: t.heard for k, t in self.tracks.items()},
                "errors": {k: t.error for k, t in self.tracks.items() if t.error},
                "error": self.error}

    def start(self, meeting_id: str | None, folder: Path | None, mic_id: str | None, system_id: str | None) -> dict:
        """Startet beide Spuren. folder None: nur Vorschau (Pegel). Rückgabe: welche Spuren laufen."""
        _soundcard()
        with self.lock:
            if self.active and not self.preview:
                raise RuntimeError("Es läuft bereits eine Aufnahme.")
            self._stop_tracks()
            self.error = None
            self.paused = False
            self.preview = folder is None
            devs = {"mic": mic_id, "system": system_id}
            for kind, dev in devs.items():
                if not dev:
                    continue
                path = folder / f"{kind}.wav" if folder is not None else None
                self.tracks[kind] = _Track(kind, dev, path, self)
            if not self.tracks:
                raise RuntimeError("Bitte Mikrofon oder Systemton auswählen.")
            self.t0, self.t_stop, self._paused_sum, self._pause_t = time.perf_counter(), None, 0.0, None
            for t in self.tracks.values():
                t.thread.start()
            deadline = time.monotonic() + START_WAIT
            for t in self.tracks.values():
                t.started.wait(max(0.0, deadline - time.monotonic()))
            failed = {k: t.error for k, t in self.tracks.items() if t.error or not t.started.is_set()}
            for k in failed:
                # Spur, die als fehlgeschlagen gemeldet wird, darf nicht still weiterlaufen (P2026-12-45)
                self.tracks[k].stop.set()
            if failed and len(failed) == len(self.tracks):
                msg = "; ".join(f"{_label(k)}: {e or 'startet nicht'}" for k, e in failed.items())
                self._stop_tracks()
                raise RuntimeError(f"Die Aufnahme konnte nicht gestartet werden ({msg}).")
            self.meeting_id = meeting_id
            self.active = True
            return {"tracks": [k for k, t in self.tracks.items() if not t.error],
                    "failed": {k: e for k, e in failed.items()}}

    def position(self, t: float) -> int:
        """Soll-Position (Proben) zur Zeit t: seit dem Start, ohne Pausen."""
        paused = self._paused_sum + ((t - self._pause_t) if self._pause_t is not None else 0.0)
        return int((t - self.t0 - paused) * RATE)

    def pause(self, paused: bool) -> None:
        if paused and self._pause_t is None:
            self._pause_t = time.perf_counter()
        elif not paused and self._pause_t is not None:
            self._paused_sum += time.perf_counter() - self._pause_t
            self._pause_t = None
        self.paused = paused

    def _stop_tracks(self) -> None:
        for t in self.tracks.values():
            t.stop.set()
        for t in self.tracks.values():
            if t.thread.is_alive():
                t.thread.join(3)
        self.tracks = {}

    def stop(self) -> tuple[str | None, float, dict]:
        """Beendet die Aufnahme. Rückgabe: (Besprechung, Sekunden, Spuren-Infos mit Startversatz)."""
        with self.lock:
            if not self.active:
                return None, 0.0, {}
            tracks = dict(self.tracks)
            self.pause(False)
            self.t_stop = time.perf_counter()
            for t in tracks.values():
                t.stop.set()
            for t in tracks.values():
                t.thread.join(5)
                if t.thread.is_alive() and t.path is not None:
                    # Gerät hängt im Lesen: Kopf der WAV-Datei trotzdem auf den geschriebenen Stand bringen,
                    # sonst gilt die Aufnahme als leer oder kaputt (P2026-12-45)
                    t.error = t.error or "Das Gerät hat beim Beenden nicht reagiert."
                    fix_wav_header(t.path)
            # Beide Spuren laufen auf der gemeinsamen Uhr (Lücken mit Stille gefüllt): kein Startversatz mehr
            info = {"offsets": {k: 0.0 for k, t in tracks.items() if t.frames > 0},
                    "padded": {k: round(t.padded / RATE, 2) for k, t in tracks.items() if t.padded},
                    "files": {k: str(t.path) for k, t in tracks.items() if t.path and t.frames > 0},
                    "errors": {k: t.error for k, t in tracks.items() if t.error}}
            sec = max((t.frames for t in tracks.values()), default=0) / RATE
            mid = None if self.preview else self.meeting_id
            self.tracks = {}
            self.active = self.preview = False
            self.meeting_id = None
            return mid, sec, info

    def stop_preview(self) -> None:
        with self.lock:
            if self.active and self.preview:
                self._stop_tracks()
                self.active = self.preview = False


def fix_wav_header(path: Path) -> None:
    """Setzt RIFF- und data-Länge einer 16-bit-PCM-WAV (44-Byte-Kopf von wave) auf die tatsächliche Dateigröße."""
    try:
        with open(path, "r+b") as f:
            head = f.read(44)
            if len(head) < 44 or head[:4] != b"RIFF" or head[36:40] != b"data":
                return
            size = f.seek(0, 2)
            data = (size - 44) // 2 * 2
            f.seek(4)
            f.write((36 + data).to_bytes(4, "little"))
            f.seek(40)
            f.write(data.to_bytes(4, "little"))
    except OSError:
        log.warning("WAV-Kopf nicht korrigierbar: %s", path)


def _label(kind: str) -> str:
    return {"mic": "Mikrofon", "system": "Systemton"}.get(kind, kind)


# ------------------------------------------------------------------ Besprechungsprogramm erkennen

_APPS = [  # (Teil des Prozess-/Paketnamens, Anzeigename)
    ("msteams", "Microsoft Teams"), ("ms-teams", "Microsoft Teams"), ("teams", "Microsoft Teams"),
    ("cpthost", "Zoom"), ("zoom", "Zoom"), ("webex", "Webex"), ("atmgr", "Webex"), ("ciscocollab", "Webex"),
    ("skype", "Skype"), ("discord", "Discord"), ("slack", "Slack"), ("gotomeeting", "GoTo Meeting"),
    ("jitsi", "Jitsi"), ("bigbluebutton", "BigBlueButton"),
    ("3cx", "Telefon (3CX)"), ("microsip", "Telefon (MicroSIP)"), ("zoiper", "Telefon (Zoiper)"),
    ("phoner", "Telefon (Phoner)"), ("linphone", "Telefon (Linphone)"), ("bria", "Telefon (Bria)"),
    ("placetel", "Telefon (Placetel)"), ("sipgate", "Telefon (sipgate)"), ("starface", "Telefon (STARFACE)"),
    ("chrome", "Browser (z. B. Google Meet)"), ("msedge", "Browser (z. B. Google Meet)"),
    ("firefox", "Browser (z. B. Google Meet)"), ("brave", "Browser (z. B. Google Meet)"),
    ("chromium", "Browser (z. B. Google Meet)"), ("opera", "Browser (z. B. Google Meet)"),
]


def app_name(raw: str) -> str | None:
    r = raw.lower().replace("#", "\\")
    base = re.split(r"[\\/]", r)[-1] or r
    if "protokoll" in base:
        return None
    # Ganze Namensteile vergleichen statt Teilwort: „teams“ steckte in „steamservice“, „zoom“ in „zoomit“,
    # „opera“ in „operator“ (P2026-12-45). Anfangsgleich nur bei langen, eindeutigen Namen („discordptb“).
    tokens = [x for x in re.split(r"[^a-z0-9]+", re.sub(r"\.(exe|app|desktop)$", "", base)) if x]
    for key, label in _APPS:
        for tok in tokens:
            if tok == key or (tok.startswith(key) and (len(key) >= 6 or key in _PREFIX_OK)):
                return label
    return None


_PREFIX_OK = {"3cx", "skype", "webex", "slack"}


def mic_users() -> list[str]:
    """Programme, die gerade das Mikrofon benutzen (ohne uns). Windows: Datenschutz-Protokoll der
    Mikrofon-Nutzung in der Registry (LastUsedTimeStop = 0 heißt „läuft gerade“); Linux: pactl."""
    try:
        if sys.platform == "win32":
            return _mic_users_windows()
        if sys.platform.startswith("linux"):
            return _mic_users_linux()
    except Exception:  # noqa: BLE001
        log.debug("Mikrofon-Nutzung nicht lesbar", exc_info=True)
    return []


def _mic_users_windows() -> list[str]:
    import winreg
    base = r"Software\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\microphone"
    out: list[str] = []

    def scan(path: str) -> None:
        try:
            k = winreg.OpenKey(winreg.HKEY_CURRENT_USER, path)
        except OSError:
            return
        with k:
            i = 0
            while True:
                try:
                    name = winreg.EnumKey(k, i)
                except OSError:
                    break
                i += 1
                if name == "NonPackaged":
                    continue
                try:
                    with winreg.OpenKey(k, name) as sub:
                        stop, _ = winreg.QueryValueEx(sub, "LastUsedTimeStop")
                        start, _ = winreg.QueryValueEx(sub, "LastUsedTimeStart")
                except OSError:
                    continue
                if stop == 0 and start:
                    out.append(name)
    scan(base)
    scan(base + r"\NonPackaged")
    return out


def _mic_users_linux() -> list[str]:
    from shutil import which
    from .paths import clean_env
    if not which("pactl"):
        return []
    r = subprocess.run(["pactl", "list", "source-outputs"], capture_output=True, text=True, timeout=3,
                       env=clean_env())
    out = []
    for line in r.stdout.splitlines():
        m = re.search(r'application\.(?:process\.binary|name) = "([^"]+)"', line)
        if m:
            out.append(m.group(1))
    return out


def detect_meeting() -> str | None:
    """Name des Besprechungsprogramms, das gerade das Mikrofon nutzt, sonst None."""
    names = [app_name(x) for x in mic_users()]
    names = [n for n in names if n]
    if not names:
        return None
    # echte Besprechungsprogramme vor Browsern
    names.sort(key=lambda n: n.startswith("Browser"))
    return names[0]
