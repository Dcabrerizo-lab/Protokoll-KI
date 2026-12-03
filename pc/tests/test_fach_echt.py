"""Zweiter Fachbegriff-Durchgang mit echten Modellen (Parakeet, Whisper turbo, Silero-VAD).

Läuft nur, wenn die Modelle unter PK_MODELS_DIR liegen (CI: pc.yml nach dem Ende-zu-Ende-Test mit
PK_FACH=1, der sie wie beim Kunden lädt). Lokal ohne Modelle: übersprungen.
"""
import time
from pathlib import Path

import numpy as np
import pytest

from pkpc import audio, branchen, catalog
from pkpc import fach_zweitdurchgang as fz
from pkpc import transcribe as tr
from pkpc import vocabulary as v

DATA = Path(__file__).parent / "data"
NEEDED = [f.name for f in catalog.FACH.all_files()] + [f.name for f in catalog.whisper_files("parakeet")]

pytestmark = pytest.mark.skipif(not all(catalog.path(n).exists() for n in NEEDED),
                                reason="Modelle für den Fachbegriff-Durchgang nicht geladen")


@pytest.fixture(scope="module")
def whisper():
    from pkpc.whisper_prompt import WhisperPrompt
    t0 = time.time()
    w = WhisperPrompt(catalog.path("turbo-encoder.int8.onnx"), catalog.path("turbo-decoder.int8.onnx"),
                      catalog.path("turbo-tokens.txt"), threads=4)
    print(f"Whisper geladen in {time.time() - t0:.1f} s")
    return w


@pytest.fixture(scope="module")
def vad():
    return fz.Vad(str(catalog.path(catalog.SILERO_VAD)))


def test_verhoerter_fachbegriff_wird_im_zweiten_durchgang_richtig(whisper, vad):
    dom = branchen.terms("PFLEGE", list(branchen.UNTERBEREICHE))
    a = audio.read_mono16k(DATA / "fach_thrombose.wav")
    b = audio.read_mono16k(DATA / "fach_normal.wav")
    pause = np.zeros(16000 * 2, np.float32)
    samples = np.concatenate([pause, a, pause, b, pause, pause]).astype(np.float32)
    words: list = []
    t0 = time.time()
    raw = tr.transcribe_parakeet(samples, [], lambda d, t, s: True, words_out=words)
    t_asr = time.time() - t0
    segs = [type(g)(g.speaker_id, g.start, g.end, v.correct(g.text, [], dom)) for g in raw]
    calls = []

    class Spy:   # Whisper-Rohausgaben fürs Protokoll
        def transcribe(self, x, prompt=""):
            o = whisper.transcribe(x, prompt)
            calls.append((round(len(x) / 16000, 2), prompt[:80], o))
            return o
    res = fz.pruefe(samples, words, segs, dom, [], Spy(), vad)
    print("Whisper:", calls)
    print("Wörter:", [(w.text, round(w.start, 2), round(w.end, 2)) for w in words])
    before = " ".join(g.text for g in segs)
    after = " ".join(g.text for g in res.segments)
    print(f"Parakeet {t_asr:.1f} s, zweiter Durchgang {res.sekunden:.1f} s, {res.info()}")
    print("vorher: ", before)
    print("nachher:", after)
    assert "Thromboseprophylaxe" in after
    assert "Praxisanleitung" in after and "Pflegehilfskraft" in after     # richtiger Satz bleibt richtig
    assert res.saetze == 2 and res.geprueft >= 1
    if "Thromboseprophylaxe" not in before:
        assert res.verbessert >= 1


def test_stille_und_rauschen_halten_vad_auf(vad):
    rng = np.random.default_rng(3)
    assert not fz.ist_sprache(np.zeros(16000 * 5, np.float32), vad)
    noise = (rng.standard_normal(16000 * 5) * 0.01).astype(np.float32)        # -40 dBFS weißes Rauschen
    assert not fz.ist_sprache(noise, vad)
    t = np.arange(16000 * 5) / 16000
    hum = (0.03 * np.sin(2 * np.pi * 50 * t)).astype(np.float32)
    assert not fz.ist_sprache(hum, vad)
    assert fz.ist_sprache(audio.read_mono16k(DATA / "fach_normal.wav"), vad)


def test_whisper_mit_prompt_direkt(whisper):
    x = audio.read_mono16k(DATA / "fach_thrombose.wav")
    t0 = time.time()
    text = whisper.transcribe(x, "Kontrakturenprophylaxe, Thromboseprophylaxe, Wohnbereichsleitung.")
    print(f"{time.time() - t0:.1f} s: {text}")
    assert "Thromboseprophylaxe" in text
