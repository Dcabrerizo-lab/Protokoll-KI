"""Sprachverbesserung bei Lärm vor der Spracherkennung (Port von engine/SpeechEnhancer.kt).

Nur bei Bedarf ([measure]): geringer Störabstand (unter [SNR_LIMIT] dB) und schwankendes Störgeräusch (ab
[SPREAD_MIN] dB: Café, Straße, Fernmikrofon mit Hall). Dann wird die Aufnahme mit DPDFNet (Apache-2.0, 8,8 MB,
sherpa-onnx) in Blöcken entrauscht. Saubere Aufnahmen und gleichmäßiges Rauschen bleiben unverändert.
"""
from __future__ import annotations

from typing import Callable

import numpy as np

from . import audio, catalog

RATE = 16000
MODEL = catalog.ENHANCER
FRAME = 400
SNR_LIMIT = 18.0
SPREAD_MIN = 4.0   # Rauschen ~1 dB, Café ~6 dB
BLOCK_SEC = 30.0
OVERLAP_SEC = 0.5
ATTENUATION_LIMIT_DB = 12.0   # volle Dämpfung hinterließ Filterspuren, die die Erkennung störten


def measure(samples: np.ndarray) -> tuple[float, float]:
    """(Störabstand, Schwankung des Störgeräuschs) in dB: Rahmenenergie 90. zu 10. bzw. 30. zu 5. Perzentil der
    25-ms-Rahmen. Wie SpeechEnhancer.measure (Index = Anteil × (Anzahl - 1)). Unter 20 Rahmen: (99, 0)."""
    n = len(samples) // FRAME
    if n < 20:
        return 99.0, 0.0
    e = np.sort((samples[: n * FRAME].astype(np.float64).reshape(n, FRAME) ** 2).mean(axis=1))

    def q(p: float) -> float:
        return float(e[int(p * (n - 1))]) + 1e-12
    return float(10 * np.log10(q(0.9) / q(0.1))), float(10 * np.log10(q(0.3) / q(0.05)))


def snr_db(samples: np.ndarray) -> float:
    return measure(samples)[0]


def needed(samples: np.ndarray) -> bool:
    """Geringer Störabstand UND schwankendes Störgeräusch (Stimmengewirr, Verkehr, Hall); gleichmäßiges Rauschen
    bleibt unverändert (dort brachte das Entrauschen nichts und kostete Namen)."""
    snr, spread = measure(samples)
    return snr < SNR_LIMIT and spread >= SPREAD_MIN


def available() -> bool:
    try:
        return catalog.path(MODEL).is_file()
    except Exception:
        return False


def _denoiser(threads: int):
    import sherpa_onnx as so
    mc = so.OfflineSpeechDenoiserModelConfig(
        dpdfnet=so.OfflineSpeechDenoiserDpdfNetModelConfig(model=str(catalog.path(MODEL)),
                                                            attenuation_limit_db=ATTENUATION_LIMIT_DB),
        num_threads=threads)
    return so.OfflineSpeechDenoiser(so.OfflineSpeechDenoiserConfig(model=mc))


def enhance(samples: np.ndarray, threads: int = 1,
            on_progress: Callable[[float], bool] | None = None) -> np.ndarray:
    """Pegelangleich, dann blockweise entrauschen (Blöcke [BLOCK_SEC] mit [OVERLAP_SEC] Überblendung).
    Ergebnis gleich lang, float32 -1..1. Ein Thread: das Modell rechnet Rahmen für Rahmen, mit zwei Threads
    war es mehr als doppelt so langsam (Messung 03.12.: 30 s Audio in 2,7 s statt 6,4 s)."""
    x = audio.normalize(samples.astype(np.float32))
    den = _denoiser(threads)
    block, ov = int(BLOCK_SEC * RATE), int(OVERLAP_SEC * RATE)
    out = np.zeros(len(x), dtype=np.float32)
    pos = 0
    while pos < len(x):
        a = max(0, pos - ov)
        b = min(len(x), pos + block)
        r = den(x[a:b], RATE)
        y = np.asarray(r.samples, dtype=np.float32)[: b - a]
        if len(y) < b - a:
            y = np.pad(y, (0, b - a - len(y)))
        if a < pos:   # Überblendung mit dem Ende des vorigen Blocks
            k = pos - a
            w = (np.arange(k, dtype=np.float32) + 0.5) / k
            out[a:pos] = out[a:pos] * (1 - w) + y[:k] * w
            out[pos:b] = y[k:]
        else:
            out[a:b] = y
        pos = b
        if on_progress and not on_progress(pos / len(x)):
            break
    return np.clip(out, -1, 1)


def prepare(samples: np.ndarray, threads: int = 1) -> tuple[np.ndarray, dict]:
    """Audio für die Spracherkennung: entrauscht, wenn nötig und das Modell vorhanden ist."""
    snr, spread = measure(samples)
    info = {"snr": round(snr, 1), "spread": round(spread, 1), "enhanced": False}
    if snr < SNR_LIMIT and spread >= SPREAD_MIN and available():
        info["enhanced"] = True
        return enhance(samples, threads), info
    return samples, info
