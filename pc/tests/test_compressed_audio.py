"""Komprimierte Tonspur im .protokoll-Paket (Handy -> Hausserver über 4G/5G).

Das Handy schickt AAC-LC 32 kbit/s mono 16 kHz in audio.m4a (AudioCompressor.kt) statt 16-kHz-WAV.
Geprüft wird: Paket wird gelesen, Dauer bleibt, Signal bleibt nahezu gleich und – falls das
Parakeet-Modell vorhanden ist – die Spracherkennung wird nicht messbar schlechter.
"""
from __future__ import annotations

import json
import os
import zipfile
from pathlib import Path

import numpy as np
import pytest

from pkpc import audio, package
from pkpc.model import Meeting

av = pytest.importorskip("av")

ROOT = Path(__file__).resolve().parents[2]
MEETING_WAV = ROOT / "scripts" / "e2e" / "meeting.wav"
BITRATE = 32_000          # wie AudioCompressor.BIT_RATE in der App


def encode(samples: np.ndarray, path: Path, codec: str = "aac", bitrate: int = BITRATE) -> Path:
    """Wie das Handy: 16 kHz mono PCM -> AAC-LC (.m4a) bzw. Opus (.opus)."""
    fmt = "mp4" if codec == "aac" else "ogg"
    pcm = (np.clip(samples, -1, 1) * 32767).astype("<i2")
    with av.open(str(path), "w", format=fmt) as c:
        s = c.add_stream(codec, rate=16000 if codec == "aac" else 48000)
        s.bit_rate = bitrate
        s.layout = "mono"
        fr = av.AudioFrame.from_ndarray(pcm.reshape(1, -1), format="s16", layout="mono")
        fr.sample_rate = 16000
        rs = av.AudioResampler(format=s.codec_context.format.name, layout="mono", rate=s.codec_context.sample_rate)
        for f in rs.resample(fr) + rs.resample(None):
            for p in s.encode(f):
                c.mux(p)
        for p in s.encode(None):
            c.mux(p)
    return path


def make_package(tmp: Path, audio_file: Path, entry: str) -> Path:
    info = {"format": "protokoll-ki", "version": 1, "createdBy": "android",
            "settings": {"language": "de", "vocabulary": [], "organization": ""}, "openTasks": [],
            "meeting": {"id": "m1", "title": "Teamsitzung", "createdAt": 1, "audioFile": "audio.wav",
                        "status": "RECORDED"}}
    f = tmp / "x.protokoll"
    with zipfile.ZipFile(f, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as z:
        z.writestr("protokoll.json", json.dumps(info))
        z.write(audio_file, entry, compress_type=zipfile.ZIP_STORED)
    return f


def aligned(x: np.ndarray, y: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Versatz durch den Encoder-Vorlauf (AAC: 1024 Samples) herausrechnen."""
    win = min(len(x), len(y), 16000 * 5)
    best, lag = -np.inf, 0
    for d in range(0, 2049, 16):
        v = float(np.dot(x[:win - 2048], y[d:d + win - 2048]))
        if v > best:
            best, lag = v, d
    for d in range(max(lag - 16, 0), lag + 17):
        v = float(np.dot(x[:win - 2048], y[d:d + win - 2048]))
        if v > best:
            best, lag = v, d
    y = y[lag:]
    n = min(len(x), len(y))
    return x[:n], y[:n]


@pytest.fixture(scope="module")
def speech() -> np.ndarray:
    return audio.read_mono16k(MEETING_WAV)


@pytest.mark.parametrize("codec,entry", [("aac", "audio.m4a"), ("libopus", "audio.opus")])
def test_compressed_package_roundtrip(tmp_path, speech, codec, entry):
    if codec not in av.codecs_available:
        pytest.skip(f"{codec} fehlt in PyAV")
    comp = encode(speech, tmp_path / ("a" + Path(entry).suffix), codec, 32_000 if codec == "aac" else 24_000)
    f = make_package(tmp_path, comp, entry)
    assert package.is_package(f) and package.meeting_id(f) == "m1"
    target = tmp_path / "out" / "audio.wav"
    back = package.read(f, target)
    assert back.meeting.audio_file == str(target) and target.exists()
    assert sorted(p.name for p in target.parent.iterdir()) == ["audio.wav"]      # Zwischendatei weg
    y = audio.read_mono16k(target)                                               # 16 kHz mono PCM16
    assert abs(len(y) - len(speech)) / 16000 < 0.1
    a, b = aligned(speech, y)
    corr = float(np.corrcoef(a, b)[0, 1])
    snr = 10 * np.log10(float((a ** 2).sum()) / float(((a - b) ** 2).sum()))
    assert corr > 0.99 and snr > 15, (corr, snr)


def test_wav_takes_precedence(tmp_path):
    wav = tmp_path / "a.wav"
    audio.write_wav(wav, np.full(16000, 0.1, dtype=np.float32))
    m4a = encode(np.zeros(32000, dtype=np.float32), tmp_path / "a.m4a")
    f = tmp_path / "y.protokoll"
    package.write(f, package.Package(Meeting(id="m2", title="T", created_at=1)), wav)
    with zipfile.ZipFile(f, "a") as z:
        z.write(m4a, "audio.m4a")
    back = package.read(f, tmp_path / "out" / "audio.wav")
    assert len(audio.read_mono16k(back.meeting.audio_file)) == 16000


def test_broken_compressed_audio_leaves_nothing(tmp_path):
    bad = tmp_path / "bad.m4a"
    bad.write_bytes(b"kein Audio" * 100)
    f = make_package(tmp_path, bad, "audio.m4a")
    target = tmp_path / "out" / "audio.wav"
    with pytest.raises(Exception):
        package.read(f, target)
    assert not any(target.parent.iterdir())


def test_size_per_minute(tmp_path, speech):
    """Datenvolumen: 32 kbit/s AAC sind rund 0,25 MB je Minute (ca. 15 MB/h) statt 1,9 MB (115 MB/h)."""
    comp = encode(speech, tmp_path / "a.m4a")
    per_min = comp.stat().st_size / (len(speech) / 16000) * 60
    print(f"AAC {BITRATE // 1000} kbit/s: {per_min / 1e6:.3f} MB/min, {per_min * 60 / 1e6:.1f} MB/h "
          f"(WAV {MEETING_WAV.stat().st_size / (len(speech) / 16000) * 60 / 1e6:.3f} MB/min)")
    assert per_min * 60 < 20e6


def _parakeet_dir() -> Path | None:
    env = os.environ.get("PK_PARAKEET_DIR")
    if env and (Path(env) / "encoder.int8.onnx").exists():
        return Path(env)
    return None


def _recognizer():
    so = pytest.importorskip("sherpa_onnx")
    d = _parakeet_dir()
    if d is not None:
        files = {k: d / f"{k}.int8.onnx" for k in ("encoder", "decoder", "joiner")} | {"tokens": d / "tokens.txt"}
    else:
        from pkpc import catalog
        files = {k: catalog.path(f"parakeet-{k}.int8.onnx") for k in ("encoder", "decoder", "joiner")}
        files["tokens"] = catalog.path("parakeet-tokens.txt")
    if not all(Path(p).exists() for p in files.values()):
        pytest.skip("Parakeet-Modell nicht vorhanden (PK_PARAKEET_DIR setzen)")
    return so.OfflineRecognizer.from_transducer(**{k: str(v) for k, v in files.items()}, num_threads=4,
                                                decoding_method="greedy_search", model_type="nemo_transducer")


def _words(text: str) -> list[str]:
    return [w.strip('.,!?;:"').lower() for w in text.split() if w.strip('.,!?;:"')]


def _wer(ref: list[str], hyp: list[str]) -> float:
    d = list(range(len(hyp) + 1))
    for i in range(1, len(ref) + 1):
        p, d[0] = d[0], i
        for j in range(1, len(hyp) + 1):
            p, d[j] = d[j], min(d[j] + 1, d[j - 1] + 1, p + (ref[i - 1] != hyp[j - 1]))
    return d[len(hyp)] / max(len(ref), 1)


def test_asr_not_worse_with_aac(tmp_path, speech):
    """Abweichung des Transkripts (AAC gegen WAV) im Rahmen der Schwankung, die schon eine
    unhörbare Änderung (leises Rauschen) am WAV erzeugt (gemessen: ca. 3-5 % der Wörter)."""
    rec = _recognizer()

    def text(x: np.ndarray) -> list[str]:
        out = []
        for a in range(0, len(x), 16000 * 20):
            st = rec.create_stream()
            st.accept_waveform(16000, x[a:a + 16000 * 20])
            rec.decode_stream(st)
            out += _words(st.result.text)
        return out

    ref = text(speech)
    f = make_package(tmp_path, encode(speech, tmp_path / "a.m4a"), "audio.m4a")
    y = audio.read_mono16k(package.read(f, tmp_path / "out" / "audio.wav").meeting.audio_file)
    rng = np.random.default_rng(0)
    noise_floor = _wer(ref, text((speech + rng.normal(0, 10 ** (-50 / 20), len(speech))).astype(np.float32)))
    wer = _wer(ref, text(y))
    print(f"Parakeet: Abweichung AAC {wer:.3f}, Rauschen -50 dBFS {noise_floor:.3f}")
    assert wer <= max(noise_floor * 2, 0.08), (wer, noise_floor)
