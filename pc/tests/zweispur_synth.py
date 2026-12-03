"""Synthetische Zwei-Spur-Aufnahmen (Mikrofon + Systemton) aus echten Sprachaufnahmen des Repos.

Fernsprecher: Ausschnitte aus scripts/e2e/meeting.wav (mehrere Stimmen). Eigene Stimme („Ich“):
tests/data/fach_*.wav. Echo: Systemton über Lautsprecher mit Raumhall und Verzögerung ins Mikrofon.
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

import numpy as np

from pkpc import audio

RATE = 16000
ROOT = Path(__file__).resolve().parents[2]
DATA = Path(__file__).parent / "data"


def _load():
    meeting = audio.read_mono16k(ROOT / "scripts/e2e/meeting.wav")
    a = audio.read_mono16k(DATA / "fach_thrombose.wav")
    b = audio.read_mono16k(DATA / "fach_normal.wav")
    return meeting, a, b


def room_ir(rt60: float = 0.3, seed: int = 1) -> np.ndarray:
    """Raumimpulsantwort: Direktschall plus exponentiell abklingender Nachhall."""
    rng = np.random.default_rng(seed)
    n = int(rt60 * RATE)
    t = np.arange(n) / RATE
    h = rng.standard_normal(n) * np.exp(-6.9 * t / rt60) * 0.25
    h[0] = 1.0
    return (h / np.sqrt(np.sum(h ** 2))).astype(np.float32)


@dataclass
class Scene:
    mic: np.ndarray
    system: np.ndarray
    near_truth: np.ndarray      # je Probe: eigene Stimme aktiv
    sys_truth: np.ndarray       # je Probe: Systemton aktiv
    near_times: list            # (Start, Ende, Datei) der eigenen Beiträge


def _place(dst: np.ndarray, x: np.ndarray, t: float, truth: np.ndarray | None = None) -> None:
    a = int(t * RATE)
    b = min(len(dst), a + len(x))
    dst[a:b] += x[:b - a]
    if truth is not None:
        truth[a:b] |= _active(x[:b - a])


def _active(x: np.ndarray) -> np.ndarray:
    """Sprachaktivität je Probe (25-ms-Rahmen über -45 dBFS)."""
    n = len(x) // 400
    act = np.zeros(len(x), bool)
    if n:
        r = np.sqrt((x[:n * 400].reshape(n, 400) ** 2).mean(axis=1)) > 0.0056
        act[:n * 400] = np.repeat(r, 400)
    return act


def scene(echo: bool = True, double_talk: bool = False, delay: float = 0.07, echo_gain: float = 0.35,
          sys_start_offset: float = 0.0, seed: int = 3) -> Scene:
    """40 s Besprechung: Ferngespräch 0–12 s und 22–32 s, eigene Beiträge 13 s und 33 s
    (bei double_talk zusätzlich 26 s, mitten im Ferngespräch)."""
    meeting, a, b = _load()
    rng = np.random.default_rng(seed)
    n = 40 * RATE
    sys = np.zeros(n, np.float32)
    near = np.zeros(n, np.float32)
    st = np.zeros(n, bool)
    nt = np.zeros(n, bool)
    _place(sys, meeting[: 12 * RATE] * 0.8, 0.0, st)
    _place(sys, meeting[30 * RATE: 40 * RATE] * 0.8, 22.0, st)
    times = [(13.0, 13.0 + len(a) / RATE, "thrombose"), (33.0, 33.0 + len(b) / RATE, "normal")]
    _place(near, a * 0.9, 13.0, nt)
    _place(near, b * 0.9, 33.0, nt)
    if double_talk:
        _place(near, b * 0.9, 26.0, nt)
        times.append((26.0, 26.0 + len(b) / RATE, "normal"))
    mic = near.copy()
    if echo:
        e = np.convolve(sys, room_ir(), mode="full")[:n] * echo_gain
        d = int(delay * RATE)
        mic[d:] += e[: n - d]
    mic += rng.standard_normal(n).astype(np.float32) * 0.0007      # Raumrauschen ~ -63 dBFS
    sys = sys + rng.standard_normal(n).astype(np.float32) * 0.00005
    if sys_start_offset > 0:   # Systemton-Aufnahme startete später: vorne fehlen Proben
        k = int(sys_start_offset * RATE)
        sys = np.concatenate([sys[k:], np.zeros(k, np.float32)])
        st = np.concatenate([st[k:], np.zeros(k, bool)])
    return Scene(np.clip(mic, -1, 1).astype(np.float32), np.clip(sys, -1, 1).astype(np.float32), nt, st, times)


def frames(truth: np.ndarray, hop: int, n: int) -> np.ndarray:
    """Probenmaske auf Rahmen (Mitte bei i*hop)."""
    idx = np.minimum(np.arange(n) * hop, len(truth) - 1)
    return truth[idx]
