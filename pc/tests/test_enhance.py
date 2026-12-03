"""Sprachverbesserung bei Lärm: Störabstand (Parität mit SpeechEnhancerTest.kt) und Blockverarbeitung."""
import numpy as np

from pkpc import audio, enhance


def _signal():
    i = np.arange(48000)
    x = (0.003 * np.sin(2 * np.pi * i * 1234 / 16000)).astype(np.float32)
    x[:16000] += (0.3 * np.sin(2 * np.pi * i[:16000] * 440 / 16000)).astype(np.float32)
    x[32000:40000] += (0.1 * np.sin(2 * np.pi * i[32000:40000] * 300 / 16000)).astype(np.float32)
    return x


def test_snr_like_app():
    assert abs(enhance.snr_db(_signal()) - 40.0175) < 0.01
    assert enhance.snr_db(np.zeros(1000, np.float32)) == 99.0
    assert not enhance.needed(_signal())


class _Identity:
    calls = 0

    def __call__(self, x, rate):
        _Identity.calls += 1

        class R:
            samples = x
            sample_rate = rate
        return R()


def test_blocks_identity(monkeypatch):
    n = 16000 * 75
    x = (0.05 * np.sin(2 * np.pi * np.arange(n) * 200 / 16000)).astype(np.float32)
    _Identity.calls = 0
    monkeypatch.setattr(enhance, "_denoiser", lambda threads: _Identity())
    y = enhance.enhance(x)
    assert _Identity.calls == 3 and len(y) == n
    assert np.allclose(y, audio.normalize(x), atol=1e-5)


def test_prepare_without_model_keeps_audio(monkeypatch):
    monkeypatch.setattr(enhance, "available", lambda: False)
    rng = np.random.default_rng(1)
    x = (rng.standard_normal(16000 * 5) * 0.1).astype(np.float32)   # reines Rauschen: Störabstand klein
    y, info = enhance.prepare(x)
    assert y is x and info["enhanced"] is False and info["snr"] < enhance.SNR_LIMIT
