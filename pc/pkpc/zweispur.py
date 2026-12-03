"""Zwei-Spur-Aufnahme von Online-Besprechungen: Mikrofon („Ich“) und Systemton (die anderen Teilnehmenden).

Ablauf nach der Aufnahme (prepare):
1. Versatz zwischen den Spuren je 30-s-Block per Kreuzkorrelation (GCC-PHAT) bestimmen: Startversatz der
   beiden Aufnahmeströme, Ausgabe-/Eingabelatenz und Taktdrift. Ohne Echo (Kopfhörer) bleibt der Versatz 0.
2. Übersprechen schätzen: wie stark der Systemton (Lautsprecher) im Mikrofon ankommt, je Frequenzband
   (unteres Quantil des Verhältnisses Mikrofon/Systemton, solange der Systemton aktiv ist).
3. Eigene Sprache erkennen: Mikrofonenergie, die über dem geschätzten Echo liegt (auch bei gleichzeitigem
   Sprechen). Echo-Anteile im Mikrofon werden gedämpft (Bandsperre je Rahmen, im Doppelsprechen nur anteilig).
4. Mischung für Wiedergabe, Handy-Paket und Fachbegriff-Durchgang: bereinigtes Mikrofon + ausgerichteter
   Systemton, beide auf gleichen Sprachpegel gebracht.

Danach liegen im Ordner: mic.wav (bereinigt), system.wav (ausgerichtet), audio.wav (Mischung) und die
Rahmen-Masken in „zweispur.npz“. Die Verarbeitung erkennt beide Spuren getrennt: die Mikrofonspur nur dort,
wo eigene Sprache ist (= eigener Name), die Systemtonspur mit Sprechererkennung (= die anderen). So gehen
auch Einwürfe beim gleichzeitigen Sprechen nicht verloren.
Alles reine numpy-Rechnung, blockweise, damit auch Stunden-Aufnahmen wenig Arbeitsspeicher brauchen.
"""
from __future__ import annotations

import json
import logging
import threading
import wave
from dataclasses import dataclass
from pathlib import Path

import numpy as np

log = logging.getLogger("pkpc")

RATE = 16000
NFFT = 512
HOP = NFFT // 2                      # 16 ms
FRAME_SEC = HOP / RATE
BLOCK = 30 * RATE                    # Analyseblock (Versatz, Echo-Kopplung)
MAX_LAG = int(0.8 * RATE)            # größter gesuchter Versatz zwischen den Spuren
_WIN = np.sqrt(np.hanning(NFFT + 1)[:NFFT]).astype(np.float32)   # sqrt-Hann: Analyse+Synthese = 1
_MS = 2.0 / (NFFT * NFFT * 0.5)      # Bandleistung -> mittleres Quadrat (dBFS-Bezug)

# Frequenzbänder (150 Hz bis 7 kHz, nach oben breiter)
_EDGES = np.unique(np.round(np.geomspace(150, 7000, 25) / (RATE / NFFT)).astype(int))
NBANDS = len(_EDGES) - 1
_BAND_OF_BIN = np.clip(np.searchsorted(_EDGES, np.arange(NFFT // 2 + 1), side="right") - 1, 0, NBANDS - 1)

ALPHA = 6.0          # Sicherheitszuschlag auf das geschätzte Echo (~8 dB, Schätzung schwankt je Rahmen)
G_MIN = 0.05         # Dämpfung des Mikrofons bei reinem Echo (-26 dB)
SPEECH_MS = 10 ** (-55 / 10)         # absolute Sprachschwelle (Bandenergie, -55 dBFS)

_locks: dict[str, threading.Lock] = {}
_locks_guard = threading.Lock()


# ------------------------------------------------------------------ Dateien

class WavReader:
    """16-Bit-Mono-WAV mit wahlfreiem Zugriff; außerhalb der Datei kommen Nullen."""

    def __init__(self, path: str | Path):
        self.w = wave.open(str(path), "rb")
        if self.w.getsampwidth() != 2 or self.w.getnchannels() != 1:
            raise ValueError(f"{path}: erwartet 16 Bit mono")
        self.rate = self.w.getframerate()
        self.n = self.w.getnframes()

    def read(self, start: int, count: int) -> np.ndarray:
        out = np.zeros(count, np.float32)
        a, b = max(0, start), min(self.n, start + count)
        if b > a:
            self.w.setpos(a)
            x = np.frombuffer(self.w.readframes(b - a), dtype="<i2").astype(np.float32) / 32768.0
            out[a - start:a - start + len(x)] = x
        return out

    def close(self) -> None:
        self.w.close()


class WavWriter:
    def __init__(self, path: str | Path):
        self.w = wave.open(str(path), "wb")
        self.w.setnchannels(1)
        self.w.setsampwidth(2)
        self.w.setframerate(RATE)

    def write(self, x: np.ndarray) -> None:
        self.w.writeframes((np.clip(x, -1, 1) * 32767).astype("<i2").tobytes())

    def close(self) -> None:
        self.w.close()


def read_all(path: str | Path) -> np.ndarray:
    r = WavReader(path)
    try:
        return r.read(0, r.n)
    finally:
        r.close()


# ------------------------------------------------------------------ Versatz (Kreuzkorrelation)

def gcc_phat(a: np.ndarray, b: np.ndarray, max_lag: int = MAX_LAG) -> tuple[int, float]:
    """Versatz, um den a gegenüber b verzögert ist (a[n] ≈ b[n - lag]), und Güte (Spitze / Streuung).

    PHAT-Gewichtung (abgeschwächt) im Sprachband, damit Raumhall und Klangfarbe des Lautsprechers
    die Spitze nicht verschmieren."""
    n = len(a) + len(b)
    nfft = 1 << (n - 1).bit_length()
    A = np.fft.rfft(a, nfft)
    B = np.fft.rfft(b, nfft)
    R = A * np.conj(B)
    f = np.fft.rfftfreq(nfft, 1 / RATE)
    R = R / (np.abs(R) ** 0.8 + 1e-12)
    R[(f < 200) | (f > 6000)] = 0
    cc = np.fft.irfft(R, nfft)
    cc = np.concatenate([cc[-max_lag:], cc[:max_lag + 1]])
    i = int(np.argmax(cc))
    spread = float(np.std(cc)) + 1e-12
    return i - max_lag, float(cc[i] / spread)


def _active_share(x: np.ndarray) -> float:
    """Anteil der 25-ms-Rahmen über -50 dBFS."""
    n = len(x) // 400
    if n == 0:
        return 0.0
    rms2 = (x[:n * 400].astype(np.float64).reshape(n, 400) ** 2).mean(axis=1)
    return float((rms2 > 1e-5).mean())


def block_lags(mic: WavReader, sys: WavReader, total: int) -> tuple[list[int], bool]:
    """Versatz je Block und ob überhaupt ein Echo gefunden wurde. Blöcke ohne klares Echo erben den
    Nachbarwert (ohne jedes Echo, z. B. mit Kopfhörer: 0)."""
    lags: list[float | None] = []
    for start in range(0, total, BLOCK):
        a = mic.read(start, BLOCK)
        b = sys.read(start, BLOCK)
        if _active_share(b) < 0.05 or _active_share(a) < 0.02:
            lags.append(None)
            continue
        lag, q = gcc_phat(a, b)
        lags.append(lag if q > 7.0 else None)
    valid = [x for x in lags if x is not None]
    if not valid:
        return [0] * len(lags), False
    out: list[int] = []
    for i, x in enumerate(lags):
        if x is None:   # nächster gültiger Nachbar
            j = min((k for k in range(len(lags)) if lags[k] is not None), key=lambda k: abs(k - i))
            x = lags[j]
        out.append(int(x))
    # Ausreißer glätten (Median über drei Blöcke)
    sm = [int(np.median(out[max(0, i - 1):i + 2])) for i in range(len(out))]
    return sm, True


# ------------------------------------------------------------------ STFT blockweise

class Stft:
    """Kurzzeit-Fourier-Transformation am Stück über aufeinanderfolgende Blöcke (50 % Überlappung)."""

    def __init__(self):
        self.tail_in = np.zeros(NFFT - HOP, np.float32)
        self.tail_out = np.zeros(NFFT - HOP, np.float32)

    def analyse(self, x: np.ndarray) -> np.ndarray:
        """x: Länge Vielfaches von HOP. Rahmen i ist um Probe i*HOP (relativ zum Blockanfang) zentriert."""
        buf = np.concatenate([self.tail_in, x])
        n = len(x) // HOP
        idx = np.arange(NFFT)[None, :] + HOP * np.arange(n)[:, None]
        self.tail_in = buf[len(buf) - (NFFT - HOP):]
        return np.fft.rfft(buf[idx] * _WIN, axis=1)

    def synth(self, F: np.ndarray) -> np.ndarray:
        """Überlappen und addieren; Ausgabe um HOP Proben verzögert."""
        fr = (np.fft.irfft(F, NFFT, axis=1) * _WIN).astype(np.float32)
        n = len(fr)
        out = np.zeros((n + 1) * HOP, np.float32)
        out[:HOP] += self.tail_out
        out[:n * HOP] += fr[:, :HOP].reshape(-1)
        out[HOP:(n + 1) * HOP] += fr[:, HOP:].reshape(-1)
        self.tail_out = out[n * HOP:].copy()
        return out[:n * HOP]


def band_power(F: np.ndarray) -> np.ndarray:
    P = (F.real ** 2 + F.imag ** 2).astype(np.float32)
    out = np.zeros((len(F), NBANDS), np.float32)
    for k in range(NBANDS):
        out[:, k] = P[:, _EDGES[k]:_EDGES[k + 1]].sum(axis=1)
    return out


# ------------------------------------------------------------------ Masken

def _reverb(P: np.ndarray, decay: float = 0.6) -> np.ndarray:
    """Nachhall-Hüllkurve: Systemton klingt im Raum nach (−2,2 dB je Rahmen, ~0,4 s bis −60 dB)."""
    out = P.copy()
    for t in range(1, len(out)):
        np.maximum(out[t], out[t - 1] * decay, out=out[t])
    return out


def _smooth_mask(m: np.ndarray, before: int = 3, after: int = 8, min_raw: int = 4, max_gap: int = 15,
                 min_run: int = 16) -> np.ndarray:
    """Kurze Ausreißer entfernen, Vorlauf/Nachlauf ergänzen, kurze Lücken schließen (Rahmen à 16 ms)."""
    m = m.astype(bool).copy()
    for a, b in _runs(m):
        if b - a < min_raw:
            m[a:b] = False
    if not m.any():
        return m
    d = m.copy()
    for k in range(1, after + 1):
        d[k:] |= m[:-k]
    for k in range(1, before + 1):
        d[:-k] |= m[k:]
    out = d.copy()
    prev_end = None
    for a, b in _runs(d):
        if prev_end is not None and a - prev_end <= max_gap:
            out[prev_end:a] = True
        prev_end = b
    for a, b in _runs(out):
        if b - a < min_run:
            out[a:b] = False
    return out


def _runs(m: np.ndarray) -> list[tuple[int, int]]:
    """Zusammenhängende True-Abschnitte [a, b)."""
    if not len(m):
        return []
    x = np.concatenate([[False], m.astype(bool), [False]])
    d = np.flatnonzero(x[1:] != x[:-1])
    return list(zip(d[0::2].tolist(), d[1::2].tolist()))


@dataclass
class Analysis:
    near: np.ndarray        # eigene Sprache im Mikrofon (je Rahmen, geglättet)
    sys: np.ndarray         # Systemton aktiv (geglättet)
    gains: np.ndarray       # Mikrofon-Verstärkung je Rahmen und Band (Amplitude)
    lags: list[int]
    coupling_db: float      # mittlere Echo-Kopplung (Mikrofon/Systemton), sehr klein = Kopfhörer
    headset: bool


def analyse_bands(Pm: np.ndarray, Ps: np.ndarray, blocks: np.ndarray | None = None,
                  echo_found: bool = True) -> Analysis:
    """Masken und Dämpfung aus den Bandleistungen von Mikrofon (Pm) und ausgerichtetem Systemton (Ps)."""
    n = len(Pm)
    if blocks is None:
        blocks = np.arange(n) // (BLOCK // HOP)
    Es = Ps.sum(axis=1) * _MS
    Em = Pm.sum(axis=1) * _MS
    s_floor = float(np.quantile(Es, 0.1)) if n else 0.0
    m_floor = float(np.quantile(Em, 0.1)) if n else 0.0
    sys_raw = (Es > SPEECH_MS) & (Es > 8 * s_floor)
    Pr = _reverb(Ps)
    # Echo-Kopplung je Band: unteres Quantil von Mikrofon/Systemton bei aktivem Systemton, je Block,
    # dann über benachbarte Blöcke gemittelt (Lautstärke kann sich während der Besprechung ändern)
    nb = int(blocks.max()) + 1 if n else 0
    est: list[np.ndarray | None] = []
    for k in range(nb):
        sel = (blocks == k) & sys_raw
        if sel.sum() >= 40:
            est.append(np.quantile(Pm[sel] / (Pr[sel] + 1e-12), 0.3, axis=0))
        else:
            est.append(None)
    have = [e for e in est if e is not None]
    glob = np.median(np.stack(have), axis=0) if have else np.zeros(NBANDS, np.float32)
    H = np.zeros((nb, NBANDS), np.float32)
    for k in range(nb):
        near_est = [est[j] for j in range(max(0, k - 1), min(nb, k + 2)) if est[j] is not None]
        H[k] = np.median(np.stack(near_est), axis=0) if near_est else glob
    echo = ALPHA * H[blocks] * Pr if n else Pr
    res = np.maximum(Pm - echo, 0)
    Er = res.sum(axis=1) * _MS
    Ee = echo.sum(axis=1) * _MS
    near_raw = (Er > 8 * m_floor) & (Er > Ee) & (Er > SPEECH_MS)
    near = _smooth_mask(near_raw)
    sysm = _smooth_mask(sys_raw)
    # Kopplung in dB (über Bänder gemittelt); unter -30 dB praktisch kein Lautsprecher-Echo
    if have and sys_raw.any():      # nach Sprachenergie gewichtet: Bänder ohne Systemton zählen kaum
        w = Ps[sys_raw].mean(axis=0)
        coupling = float(10 * np.log10(float((glob * w).sum() / (w.sum() + 1e-20)) + 1e-12))
    else:
        coupling = -99.0
    headset = coupling < -30 or not echo_found

    # Dämpfung des Mikrofons: reines Echo stark, Doppelsprechen nur um den Echo-Anteil je Band
    sys_tail = _smooth_mask(sys_raw, before=1, after=25, min_raw=1, max_gap=0, min_run=1)
    G = np.ones((n, NBANDS), np.float32)
    if not headset:
        dt = sys_tail & near
        only_echo = sys_tail & ~near
        G[only_echo] = G_MIN
        if dt.any():
            G[dt] = np.sqrt(np.clip(1 - echo[dt] / (Pm[dt] + 1e-12), G_MIN ** 2, 1))
    else:
        G[sys_tail & ~near] = 0.3        # Kopfhörer: nur Rauschen leiser, wenn die anderen sprechen
    # schnell runter, langsam wieder hoch? Umgekehrt: Sprache nicht abschneiden -> schnell hoch, langsam runter
    for t in range(1, n):
        np.maximum(G[t], G[t - 1] * 0.7, out=G[t])

    return Analysis(near, sysm, G, [], coupling, headset)


# ------------------------------------------------------------------ Gesamtablauf

def track_paths(folder: Path) -> tuple[Path, Path]:
    return folder / "mic.wav", folder / "system.wav"


def _gain_from_rms2(rms2: np.ndarray) -> float:
    """Wie audio.gain: lautere Hälfte der aktiven Rahmen auf ca. -20 dBFS, höchstens 30-fach."""
    rms = np.sqrt(rms2[rms2 > 1e-7])
    if len(rms) < 10:
        return 1.0
    med = np.median(rms)
    loud = rms[rms >= med]
    return float(min(0.1 / max(float(loud.mean()), 1e-5), 30.0))


def prepare(folder: Path, out_mix: Path, offsets: dict | None = None) -> dict:
    """Beide Spuren auswerten, Systemton ausrichten, Mischung schreiben. Ergebnis-Infos (auch in tracks.json).

    offsets: Startversatz der Spuren in Sekunden ({"mic": t, "system": t}), aus der Aufnahme. Idempotent:
    ist schon ausgewertet (zweispur.npz und Mischung vorhanden), passiert nichts."""
    key = str(folder)
    with _locks_guard:
        lock = _locks.setdefault(key, threading.Lock())
    with lock:
        info_f = folder / "tracks.json"
        npz = folder / "zweispur.npz"
        if npz.exists() and out_mix.exists() and info_f.exists():
            return json.loads(info_f.read_text("utf-8"))
        mic_p, sys_p = track_paths(folder)
        _apply_offsets(mic_p, sys_p, offsets or {})
        mic, sysr = WavReader(mic_p), WavReader(sys_p)
        try:
            total = max(mic.n, sysr.n)
            total = (total + HOP - 1) // HOP * HOP
            lags, echo_found = block_lags(mic, sysr, total)

            def lag_at(start: int) -> int:
                return lags[min(start // BLOCK, len(lags) - 1)] if lags else 0

            # Durchgang 1: Bandleistungen (Mikrofon, ausgerichteter Systemton), Pegel
            sm, ss = Stft(), Stft()
            Pm_l, Ps_l, blk_l = [], [], []
            mic_rms2, sys_rms2 = [], []
            for k, start in enumerate(range(0, total, BLOCK)):
                cnt = min(BLOCK, total - start)
                a = mic.read(start, cnt)
                b = sysr.read(start - lag_at(start), cnt)
                Pm_l.append(band_power(sm.analyse(a)))
                Ps_l.append(band_power(ss.analyse(b)))
                blk_l.append(np.full(cnt // HOP, k, np.int32))
                for x, acc in ((a, mic_rms2), (b, sys_rms2)):
                    m = len(x) // 400
                    acc.append((x[:m * 400].astype(np.float64).reshape(m, 400) ** 2).mean(axis=1))
            Pm, Ps, blocks = np.concatenate(Pm_l), np.concatenate(Ps_l), np.concatenate(blk_l)
            ana = analyse_bands(Pm, Ps, blocks, echo_found)
            ana.lags = lags
            del Pm, Ps, Pm_l, Ps_l
            # Pegel: Mikrofon nur dort, wo eigene Sprache ist; Systemton dort, wo er aktiv ist
            mr, sr = np.concatenate(mic_rms2), np.concatenate(sys_rms2)
            idx = np.minimum((np.arange(len(mr)) * 400 + 200) // HOP, max(0, len(ana.near) - 1))
            near_25 = ana.near[idx] if len(ana.near) else np.zeros(len(mr), bool)
            g_mic = _gain_from_rms2(mr[near_25]) if near_25.sum() >= 10 else _gain_from_rms2(mr)
            g_sys = _gain_from_rms2(sr)

            # Durchgang 2: Mikrofon bereinigen, Systemton ausrichten, mischen
            sm2 = Stft()
            mix_w, sys_w = WavWriter(out_mix), WavWriter(folder / "system.aligned.tmp")
            mic_w = WavWriter(folder / "mic.clean.tmp")
            f0 = 0
            try:
                for start in range(0, total + HOP, BLOCK):
                    cnt = min(BLOCK, total + HOP - start)
                    F = sm2.analyse(mic.read(start, cnt))
                    nfr = len(F)
                    G = np.ones((nfr, NBANDS), np.float32)
                    g_part = ana.gains[f0:f0 + nfr]
                    G[:len(g_part)] = g_part
                    f0 += nfr
                    clean = sm2.synth(F * G[:, _BAND_OF_BIN])   # Proben [start-HOP, start-HOP+cnt)
                    a0 = start - HOP
                    lo, hi = max(0, -a0), min(len(clean), total - a0)
                    if hi <= lo:
                        continue
                    clean = clean[lo:hi]
                    i0 = a0 + lo
                    b = sysr.read(i0 - lag_at(min(start, total - 1)), len(clean))
                    out = clean * g_mic + b * g_sys
                    peak = np.abs(out)
                    over = peak > 0.95
                    if over.any():               # weiche Begrenzung statt Übersteuern
                        out[over] = np.sign(out[over]) * (0.95 + 0.05 * np.tanh((peak[over] - 0.95) / 0.05))
                    mix_w.write(out)
                    sys_w.write(b)
                    mic_w.write(clean)
            finally:
                mix_w.close()
                sys_w.close()
                mic_w.close()
        finally:
            mic.close()
            sysr.close()
        (folder / "system.aligned.tmp").replace(sys_p)   # ausgerichtet ersetzt das Original
        (folder / "mic.clean.tmp").replace(mic_p)         # bereinigt (ohne Echo) ersetzt das Original
        np.savez_compressed(npz, near=ana.near, sys=ana.sys, frame_sec=FRAME_SEC)
        info = {"lags_ms": [round(x * 1000 / RATE) for x in lags], "coupling_db": round(ana.coupling_db, 1),
                "headset": ana.headset, "gain_mic": round(g_mic, 2), "gain_system": round(g_sys, 2),
                "ich_sec": round(float(ana.near.sum()) * FRAME_SEC, 1),
                "system_sec": round(float(ana.sys.sum()) * FRAME_SEC, 1)}
        info_f.write_text(json.dumps(info), "utf-8")
        log.info("Zwei-Spur-Aufnahme ausgewertet: %s", info)
        return info


def _apply_offsets(mic_p: Path, sys_p: Path, offsets: dict) -> None:
    """Startversatz der Aufnahmeströme ausgleichen: die später gestartete Spur vorne mit Stille auffüllen."""
    om, osys = float(offsets.get("mic", 0.0)), float(offsets.get("system", 0.0))
    base = min(om, osys)
    for p, o in ((mic_p, om), (sys_p, osys)):
        pad = int(round((o - base) * RATE))
        if pad <= 0 or not p.exists():
            continue
        x = read_all(p)
        w = WavWriter(p.with_suffix(".tmp"))
        w.write(np.concatenate([np.zeros(pad, np.float32), x]))
        w.close()
        p.with_suffix(".tmp").replace(p)


def load_analysis(folder: Path) -> dict | None:
    f = folder / "zweispur.npz"
    if not f.exists():
        return None
    d = np.load(f)
    return {"near": d["near"], "sys": d["sys"], "frame_sec": float(d["frame_sec"])}


# ------------------------------------------------------------------ Sprecher und Abschnitte

def mask_turns(mask: np.ndarray, frame_sec: float, speaker: int, max_gap: float = 0.5) -> list:
    """Abschnitte (transcribe.Turn) aus einer Rahmen-Maske; Lücken bis max_gap werden überbrückt."""
    from .transcribe import Turn
    out: list = []
    for a, b in _runs(mask):
        ta, tb = a * frame_sec, b * frame_sec
        if out and ta - out[-1].end <= max_gap:
            out[-1] = Turn(out[-1].start, tb, speaker)
        else:
            out.append(Turn(ta, tb, speaker))
    return out


def gate(samples: np.ndarray, mask: np.ndarray, frame_sec: float, pad: float = 0.25) -> np.ndarray:
    """Nur die Abschnitte der Maske hörbar lassen (mit pad Sekunden Rand und weichen Übergängen).
    Für die Mikrofonspur: Restecho und Geräusche außerhalb eigener Sprache erreichen die Erkennung nicht."""
    if not len(mask):
        return np.zeros_like(samples)
    hop = int(round(frame_sec * RATE))
    m = np.repeat(mask.astype(np.float32), hop)[:len(samples)]
    if len(m) < len(samples):
        m = np.concatenate([m, np.zeros(len(samples) - len(m), np.float32)])
    k = int(pad * RATE)
    if k > 0:   # Rand: Maske verbreitern (gleitendes Maximum über Faltung), dann weich ausblenden
        wide = np.convolve(m, np.ones(2 * k + 1, np.float32), mode="same") > 0
        fade = np.convolve(wide.astype(np.float32), np.ones(801, np.float32) / 801, mode="same")
        m = np.clip(fade * 1.0, 0, 1)
    return (samples * m).astype(np.float32)


def speech_gain(samples: np.ndarray, mask: np.ndarray, frame_sec: float) -> float:
    """Pegelangleich (wie audio.gain) nur über die Abschnitte der Maske; außerhalb ist die Spur stumm."""
    from .audio import gain
    hop = int(round(frame_sec * RATE))
    m = np.repeat(mask.astype(bool), hop)[:len(samples)]
    return gain(samples[:len(m)][m]) if m.sum() >= RATE // 2 else 1.0


def merge_segments(*passes: list) -> list:
    """Segmente getrennt erkannter Spuren zeitlich zusammenführen."""
    return sorted((g for p in passes for g in p), key=lambda g: (g.start, g.end))


def renumber_remote(segments: list, fixed: int = 0) -> tuple[list, dict[int, int]]:
    """Sprechernummern der anderen Teilnehmenden lückenlos ab 1 in Reihenfolge des ersten Auftretens."""
    remap: dict[int, int] = {fixed: fixed}
    for g in segments:
        if g.speaker_id not in remap:
            remap[g.speaker_id] = len(remap)
    return [type(g)(remap[g.speaker_id], g.start, g.end, g.text) for g in segments], remap
