#!/usr/bin/env python3
"""Erzeugt die Audios der Fachbegriff-Messung (Sätze aus fach_saetze.py) mit Piper-Stimmen.

Aufruf (TTS braucht sherpa-onnx 1.12.x wie in e2e.yml):
  python3 fach_audio.py <voices_dir> <out_dir> [--normal europarl_raw.zip]
--normal: zusätzlich 1200 normale Sätze (Europarl, ohne Fachbegriffe) für den Fehlkorrekturtest auf
erkannten Texten (normal_manifest.json).
Ergebnis: <out_dir>/<id>.wav (16 kHz) und <out_dir>/manifest.json mit Satz, Begriffen, Stimme, Bedingung.

Bedingungen: klar (leises Grundrauschen), laerm (Stimmengewirr + rosa Rauschen, ~10 dB SNR),
fern (Hall, Tiefpass 3,4 kHz, -30 dB, Mikrofonrauschen ~20 dB SNR).
Entwicklungssatz: thorsten-medium, ramona-low, karlsson-low; Prüfsatz: thorsten-medium, kerstin-low,
eva_k-x_low, pavoque-low (zwei Stimmen nur im Prüfsatz).
"""
import json
import os
import sys

import numpy as np
import scipy.signal as ss
import sherpa_onnx
import soundfile as sf

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fach_saetze as fs  # noqa: E402

SR = 16000
PLAN = {
    "dev": (fs.ENTWICKLUNG, {"klar": ["thorsten-medium", "ramona-low", "karlsson-low"],
                             "laerm": ["thorsten-medium", "ramona-low", "karlsson-low"]}),
    "pruef": (fs.PRUEF, {"klar": ["thorsten-medium", "kerstin-low", "eva_k-x_low", "pavoque-low"],
                         "laerm": ["thorsten-medium", "kerstin-low", "eva_k-x_low", "pavoque-low"],
                         "fern": ["thorsten-medium", "kerstin-low"]}),
}
BABBLE = [
    "Hast du schon gehört, dass das Café am Markt bald schließt?",
    "Ich nehme noch einen Milchkaffee und ein Stück Apfelkuchen.",
    "Am Wochenende fahren wir zu meiner Schwester nach Hamburg.",
    "Die Bahn hatte heute wieder zwanzig Minuten Verspätung.",
    "Kannst du mir mal den Zucker herüberreichen?",
    "Das Wetter soll ja ab Mittwoch besser werden.",
]


def main():
    vd, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    rng = np.random.default_rng(2026)
    tts = {}

    def say(voice, text):
        if voice not in tts:
            d = f"{vd}/vits-piper-de_DE-{voice}"
            cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
                vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=f"{d}/de_DE-{voice}.onnx", tokens=f"{d}/tokens.txt",
                                                           data_dir=f"{d}/espeak-ng-data"), num_threads=4))
            tts[voice] = sherpa_onnx.OfflineTts(cfg)
        a = tts[voice].generate(text, sid=0, speed=1.05)
        s = ss.resample_poly(np.array(a.samples, dtype=np.float32), SR, a.sample_rate).astype(np.float32)
        return s / (max(1e-6, np.abs(s).max()) / 0.6)

    # Stimmengewirr aus anderen Stimmen, gefiltert, mehrlagig
    gewirr = np.zeros(SR * 60, dtype=np.float32)
    clips = [say(v, t) for v in ["ramona-low", "kerstin-low", "karlsson-low"] for t in BABBLE]
    for _ in range(5):
        pos = int(rng.uniform(0, 2) * SR)
        while pos < len(gewirr):
            c = clips[int(rng.integers(len(clips)))] * float(rng.uniform(0.4, 1.0))
            e = min(len(gewirr), pos + len(c))
            gewirr[pos:e] += c[: e - pos]
            pos = e + int(rng.uniform(0.2, 1.2) * SR)
    gewirr = ss.lfilter(*ss.butter(2, [200 / (SR / 2), 3500 / (SR / 2)], "band"), gewirr).astype(np.float32)

    def mix(x, noise, snr):
        n = noise[: len(x)] * np.sqrt(np.mean(x ** 2) / (10 ** (snr / 10)) / max(1e-12, np.mean(noise[: len(x)] ** 2)))
        return (x + n).astype(np.float32)

    def cond(x, c):
        pad = np.zeros(int(0.4 * SR), dtype=np.float32)
        x = np.concatenate([pad, x, pad])
        if c == "klar":
            return x + rng.standard_normal(len(x)).astype(np.float32) * 0.003
        if c == "laerm":
            off = int(rng.integers(0, len(gewirr) - len(x) - 1))
            w = rng.standard_normal(len(x))
            pink = ss.lfilter([0.0499, -0.0960, 0.0506, -0.0044], [1, -2.4950, 2.0173, -0.5222], w).astype(np.float32)
            return mix(x, gewirr[off:off + len(x)] + 0.5 * pink / (np.std(pink) + 1e-9) * np.std(gewirr), 10)
        if c == "fern":
            n = int(SR * 0.8)
            t = np.arange(n) / SR
            h = rng.standard_normal(n) * 10 ** (-3 * t / 0.6) * 0.25
            h[0] = 1.0
            y = ss.fftconvolve(x, h)[: len(x)]
            y = ss.lfilter(*ss.butter(4, 3400 / (SR / 2)), y).astype(np.float32)
            y = y / np.abs(y).max() * 0.03
            return mix(y, rng.standard_normal(len(y)).astype(np.float32), 20)
        raise ValueError(c)

    if "--normal" in sys.argv:
        import normaltext
        sents = [x for x in normaltext.europarl(sys.argv[sys.argv.index("--normal") + 1])
                 if 6 <= len(x.split()) <= 22][::7][:1200]
        voices = ["thorsten-medium", "kerstin-low", "eva_k-x_low", "pavoque-low", "ramona-low", "karlsson-low"]
        norm_manifest = []
        for i, s in enumerate(sents):
            voice = voices[i % len(voices)]
            c = "laerm" if i % 3 == 2 else "klar"
            uid = f"normal-{i:04d}-{voice.split('-')[0]}-{c}"
            path = f"{out}/{uid}.wav"
            if not os.path.exists(path):
                sf.write(path, np.clip(cond(say(voice, s), c), -1, 1), SR, subtype="PCM_16")
            norm_manifest.append({"id": uid, "set": "normal", "voice": voice, "cond": c, "ref": s, "terms": []})
        json.dump(norm_manifest, open(f"{out}/normal_manifest.json", "w"), ensure_ascii=False, indent=0)
        print("normal", len(norm_manifest), flush=True)
        return

    manifest = []
    for part, (sets, plan) in PLAN.items():
        for b, lst in sets.items():
            for si, s in enumerate(lst):
                for c, voices in plan.items():
                    for voice in voices:
                        uid = f"{part}-{b.lower()}-{si:02d}-{voice.split('-')[0]}-{c}"
                        path = f"{out}/{uid}.wav"
                        if not os.path.exists(path):
                            sf.write(path, np.clip(cond(say(voice, fs.spoken(s)), c), -1, 1), SR, subtype="PCM_16")
                        manifest.append({"id": uid, "set": part, "branche": b, "satz": si, "voice": voice, "cond": c,
                                         "ref": fs.plain(s), "terms": fs.terms(s)})
        print(part, len(manifest), flush=True)
    json.dump(manifest, open(f"{out}/manifest.json", "w"), ensure_ascii=False, indent=0)


if __name__ == "__main__":
    main()
