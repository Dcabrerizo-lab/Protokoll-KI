#!/usr/bin/env python3
"""Spracherkennung (Parakeet TDT, greedy wie die App, mit Pegelangleich wie AudioLevel.kt) für die
Audios aus fach_audio.py bzw. eine Liste beliebiger WAV-Dateien. Ergebnis wird als JSON {id: text}
zwischengespeichert, damit die Korrektur-Messung (fach_bench.py) ohne erneute Erkennung läuft.

Aufruf:  pip install sherpa-onnx==2.0.3 soundfile numpy
         python3 fach_asr.py --parakeet <dir> --wav <dir mit manifest.json> --out asr.json
"""
import argparse
import json
import os
import sys
import time

import numpy as np
import soundfile as sf

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "pc"))
from pkpc.audio import gain  # noqa: E402


def recognizer(p, threads=4):
    import sherpa_onnx
    return sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=f"{p}/encoder.int8.onnx", decoder=f"{p}/decoder.int8.onnx", joiner=f"{p}/joiner.int8.onnx",
        tokens=f"{p}/tokens.txt", num_threads=threads, model_type="nemo_transducer", decoding_method="greedy_search")


def recognize(rec, x):
    x = (x * gain(x)).astype(np.float32)
    st = rec.create_stream()
    st.accept_waveform(16000, x)
    rec.decode_stream(st)
    return st.result.text.strip()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--parakeet", required=True)
    ap.add_argument("--wav", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--manifest", default="manifest.json")
    a = ap.parse_args()
    items = json.load(open(os.path.join(a.wav, a.manifest), encoding="utf-8"))
    out = json.load(open(a.out, encoding="utf-8")) if os.path.exists(a.out) else {}
    rec = recognizer(a.parakeet)
    t0, sec, n = time.time(), 0.0, 0
    for it in items:
        if it["id"] in out:
            continue
        x, _ = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
        out[it["id"]] = recognize(rec, x)
        sec += len(x) / 16000
        n += 1
        if n % 100 == 0:
            json.dump(out, open(a.out, "w", encoding="utf-8"), ensure_ascii=False, indent=0)
            print(f"{n} erkannt, {sec:.0f} s Audio in {time.time() - t0:.0f} s", flush=True)
    json.dump(out, open(a.out, "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    print(f"fertig: {n} neu, {sec:.0f} s Audio in {time.time() - t0:.0f} s")


if __name__ == "__main__":
    main()
