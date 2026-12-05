#!/usr/bin/env python3
"""Messwerkzeug: Prüf-Audios entrauschen wie die Sprachverbesserung aus Branch „laerm“ (pkpc/enhance.py dort):
Störabstand der 25-ms-Rahmen (90. gegen 10. Perzentil) unter 18 dB → DPDFNet (sherpa-onnx, Dämpfung höchstens
12 dB) in 30-s-Blöcken. Mit --immer wird jedes Audio entrauscht (z. B. Fernmikrofon, das die Schwelle nicht
erreicht). Schreibt die Audios und manifest.json der gewählten Bedingungen in ein neues Verzeichnis.

  python3 fach_enhance.py --wav fach_wav --model dpdfnet_baseline.onnx --conds laerm,fern --out fach_wav_enh
"""
import argparse
import json
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))
from pkpc import audio  # noqa: E402

RATE, FRAME, SNR_LIMIT, BLOCK_SEC, OVERLAP_SEC, ATT_DB = 16000, 400, 18.0, 30.0, 0.5, 12.0


def snr_db(x):
    n = len(x) // FRAME
    if n < 20:
        return 99.0
    e = np.sort((x[: n * FRAME].astype(np.float64).reshape(n, FRAME) ** 2).mean(axis=1))
    return float(10 * np.log10((e[int(0.9 * (n - 1))] + 1e-12) / (e[int(0.1 * (n - 1))] + 1e-12)))


def denoiser(model):
    import sherpa_onnx as so
    mc = so.OfflineSpeechDenoiserModelConfig(
        dpdfnet=so.OfflineSpeechDenoiserDpdfNetModelConfig(model=model, attenuation_limit_db=ATT_DB), num_threads=1)
    return so.OfflineSpeechDenoiser(so.OfflineSpeechDenoiserConfig(model=mc))


def enhance(den, samples):
    x = audio.normalize(samples.astype(np.float32))
    block, ov = int(BLOCK_SEC * RATE), int(OVERLAP_SEC * RATE)
    out = np.zeros(len(x), dtype=np.float32)
    pos = 0
    while pos < len(x):
        a, b = max(0, pos - ov), min(len(x), pos + block)
        y = np.asarray(den(x[a:b], RATE).samples, dtype=np.float32)[: b - a]
        if len(y) < b - a:
            y = np.pad(y, (0, b - a - len(y)))
        if a < pos:
            k = pos - a
            w = (np.arange(k, dtype=np.float32) + 0.5) / k
            out[a:pos] = out[a:pos] * (1 - w) + y[:k] * w
            out[pos:b] = y[k:]
        else:
            out[a:b] = y
        pos = b
    return np.clip(out, -1, 1)


def main():
    import soundfile as sf
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--conds", default="laerm,fern")
    ap.add_argument("--out", required=True)
    ap.add_argument("--immer", action="store_true")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    conds = a.conds.split(",")
    man = [it for it in json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8")) if it["cond"] in conds]
    den = denoiser(a.model)
    stat = {c: [0, 0, []] for c in conds}
    for it in man:
        x, sr = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
        s = snr_db(x)
        st = stat[it["cond"]]
        st[0] += 1
        st[2].append(s)
        if a.immer or s < SNR_LIMIT:
            x = enhance(den, x)
            st[1] += 1
        sf.write(os.path.join(a.out, it["id"] + ".wav"), x, sr)
    json.dump(man, open(os.path.join(a.out, "manifest.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    for c, (n, e, s) in stat.items():
        print(f"{c}: {n} Audios, entrauscht {e}, Störabstand Median {np.median(s):.1f} dB (min {min(s):.1f})")


if __name__ == "__main__":
    main()
