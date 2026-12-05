"""Erzeugt die Testaufnahmen des Vergleichstests und die Musterlösung.

  python make_vergleich.py <voices_dir> <out_dir> [<selbsttest_dir>]

voices_dir: Ordner mit vits-piper-de_DE-<stimme> (wie scripts/e2e/scenarios/make_audio.py)
out_dir:    <id>.wav (16 kHz mono) und <id>.mp3 (zum Hochladen in andere Dienste, z. B. Plaud)
selbsttest_dir (Standard pc/selbsttest): <id>.ogg (Opus, klein) und musterloesung.json für den Selbsttest
"""
import json
import os
import subprocess
import sys
from pathlib import Path

import numpy as np
import scipy.signal as ss
import sherpa_onnx

sys.path.insert(0, os.path.dirname(__file__))
from szenarien import DATUM, SZENARIEN, VOICES  # noqa: E402

VOICE_DIR, OUT = sys.argv[1], Path(sys.argv[2])
SELF = Path(sys.argv[3]) if len(sys.argv) > 3 else Path(__file__).resolve().parents[2] / "pc" / "selbsttest"
OUT.mkdir(parents=True, exist_ok=True)
SELF.mkdir(parents=True, exist_ok=True)
SR = 16000
rng = np.random.default_rng(7)


def load_voice(name):
    d = f"{VOICE_DIR}/vits-piper-de_DE-{name}"
    cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
        vits=sherpa_onnx.OfflineTtsVitsModelConfig(
            model=f"{d}/de_DE-{name}.onnx", tokens=f"{d}/tokens.txt", data_dir=f"{d}/espeak-ng-data"),
        num_threads=4))
    return sherpa_onnx.OfflineTts(cfg)


TTS = {k: load_voice(v) for k, v in VOICES.items()}


def say(spk, text, speed=1.0):
    a = TTS[spk].generate(text, sid=0, speed=speed)
    s = ss.resample_poly(np.array(a.samples, dtype=np.float32), SR, a.sample_rate).astype(np.float32)
    return s / (max(1e-6, np.abs(s).max()) / 0.6)


def synth(lines):
    out, ref, t = [], [], 0.0
    # leicht unterschiedliche Sprechtempi und Lautstärken je Person (wie im echten Raum)
    tempo = {k: float(rng.uniform(0.85, 0.97)) for k in VOICES}
    gain = {k: float(rng.uniform(0.7, 1.0)) for k in VOICES}
    for spk, text in lines:
        s = say(spk, text, tempo[spk]) * gain[spk]
        ref.append({"spk": spk, "start": round(t, 2), "end": round(t + len(s) / SR, 2), "text": text})
        out.append(s)
        t += len(s) / SR
        gap = float(rng.uniform(0.4, 1.2))
        out.append(np.zeros(int(SR * gap), dtype=np.float32))
        t += gap
    return np.concatenate(out), ref


def reverb(x, rt60):
    n = int(SR * rt60)
    ir = rng.standard_normal(n).astype(np.float32) * np.exp(-6.9 * np.arange(n) / n).astype(np.float32)
    ir[0] = 1.0
    ir[1:int(SR * 0.004)] = 0
    y = ss.fftconvolve(x, ir / np.sqrt(np.sum(ir ** 2)))[:len(x)]
    return (0.6 * x + 0.8 * y).astype(np.float32)


def at_snr(sig, noise, snr_db):
    p = np.mean(sig[np.abs(sig) > 0.01] ** 2) if np.any(np.abs(sig) > 0.01) else np.mean(sig ** 2)
    return noise * np.sqrt(p / (10 ** (snr_db / 10)) / max(1e-12, np.mean(noise ** 2)))


BABBLE_TEXT = [
    "Hast du schon gehört, dass die Kantine nächste Woche umgebaut wird?",
    "Ich nehme noch einen Kaffee, möchtest du auch einen?",
    "Am Wochenende waren wir mit den Kindern im Schwimmbad, das war richtig voll.",
    "Kannst du mir mal das Salz geben, bitte?",
    "Der Bus war heute wieder zwanzig Minuten zu spät, das nervt langsam.",
    "Wir überlegen, im Sommer nach Holland zu fahren, an die Küste.",
    "Das Wetter soll ab Donnerstag besser werden, sagen sie im Radio.",
    "Hast du die neue Kaffeemaschine schon ausprobiert? Die ist super.",
]


def babble(n):
    """Stimmengewirr (Kantine): mehrere Stimmen gleichzeitig, leicht gedämpft, dazu Geschirrklappern."""
    out = np.zeros(n, dtype=np.float32)
    for layer in range(6):
        pos = int(rng.uniform(0, SR * 2))
        k = list(VOICES)[layer % len(VOICES)]
        while pos < n:
            s = say(k, BABBLE_TEXT[int(rng.integers(len(BABBLE_TEXT)))], float(rng.uniform(0.9, 1.15)))
            s = s[: n - pos] * float(rng.uniform(0.5, 1.0))
            out[pos:pos + len(s)] += s
            pos += len(s) + int(rng.uniform(0.2, 2.0) * SR)
    out = ss.lfilter(*ss.butter(2, 3500 / (SR / 2)), out).astype(np.float32)
    out = reverb(out, 0.7)
    # Geschirr: kurze, helle Klicks
    clat = np.zeros(n, dtype=np.float32)
    for _ in range(int(n / SR * 0.8)):
        p = int(rng.uniform(0, n - 2000))
        L = int(rng.uniform(300, 1500))
        burst = rng.standard_normal(L).astype(np.float32) * np.exp(-np.arange(L) / (L / 5)).astype(np.float32)
        clat[p:p + L] += burst * float(rng.uniform(0.5, 2.0))
    clat = ss.lfilter(*ss.butter(2, 2000 / (SR / 2), "high"), clat).astype(np.float32)
    return out + 0.15 * clat * np.sqrt(np.mean(out ** 2) / max(1e-12, np.mean(clat ** 2)))


def fan(n):
    """Lüftung: tiefes, gleichmäßiges Rauschen."""
    w = rng.standard_normal(n).astype(np.float32)
    return ss.lfilter(*ss.butter(2, 400 / (SR / 2)), w).astype(np.float32)


def klang(audio, art):
    floor = rng.standard_normal(len(audio)).astype(np.float32) * 0.002
    if art == "klar":
        return audio + floor
    if art == "laerm":       # Kantine, ca. 6 dB Abstand zwischen Sprache und Lärm
        return audio + at_snr(audio, babble(len(audio)), 6.0) + floor
    if art == "leise":       # Handy weit weg: Hall, sehr leise, Grundrauschen
        y = reverb(audio, 0.6) * 0.15
        return y + at_snr(y, fan(len(y)), 22.0) + floor * 0.3
    if art == "raum":        # Besprechungsraum mit Hall und Lüftung
        y = reverb(audio, 0.5)
        return y + at_snr(y, fan(len(y)), 15.0) + floor
    raise ValueError(art)


def to_file(wav: Path, target: Path, args: list[str]):
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(wav), *args, str(target)], check=True)


def main():
    import soundfile as sf
    muster = {"datum": DATUM, "szenarien": []}
    for sc in SZENARIEN:
        audio, ref = synth(sc["lines"])
        audio = np.clip(klang(audio, sc["klang"]), -1, 1).astype(np.float32)
        wav = OUT / f"{sc['id']}.wav"
        sf.write(wav, audio, SR, subtype="PCM_16")
        to_file(wav, OUT / f"{sc['id']}.mp3", ["-ac", "1", "-b:a", "96k"])
        to_file(wav, SELF / f"{sc['id']}.ogg", ["-ac", "1", "-c:a", "libopus", "-b:a", "32k", "-application", "voip"])
        names = sorted({spk for spk, _ in sc["lines"]})
        muster["szenarien"].append({
            **{k: v for k, v in sc.items() if k not in ("lines",)},
            "datei": f"{sc['id']}.ogg", "dauer_s": round(len(audio) / SR, 1),
            "stimmen": names, "transkript": ref,
        })
        print(f"{sc['id']}: {len(audio) / SR / 60:.1f} min, {len(names)} Stimmen")
    (SELF / "musterloesung.json").write_text(json.dumps(muster, ensure_ascii=False, indent=1), "utf-8")


if __name__ == "__main__":
    main()
