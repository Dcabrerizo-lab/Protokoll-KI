#!/usr/bin/env python3
"""Sprecherzahl, Rechenzeit und Speicher je Verfahren auf den 5 Benchmark-Besprechungen (pc/selbsttest/*.ogg).

  --verfahren sherpa   wie die App: pyannote-Segmentierung fp32 (Fensterversatz 0,2) + CAM++ 0,6 + Zusammenlegen
  --verfahren c1       pyannote speaker-diarization-community-1 (pyannote.audio 4, VBx)
Ausgabe: eine JSON-Zeile je Datei; Spitzen-Speicher des Prozesses steht am Ende (ru_maxrss, MB).
"""
import argparse
import json
import os
import resource
import sys
import time

import numpy as np
import soundfile as sf
from scipy.signal import resample_poly

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import asr_diar_bench as b  # noqa: E402

ap = argparse.ArgumentParser()
ap.add_argument("--verfahren", choices=["sherpa", "c1"], required=True)
ap.add_argument("--models", required=True)
ap.add_argument("--c1", default="")
ap.add_argument("--threads", type=int, default=4)
ap.add_argument("--muster", default="pc/selbsttest/musterloesung.json")
ap.add_argument("dateien", nargs="+")
a = ap.parse_args()

soll = {s["id"]: s["sprecher"] for s in json.load(open(a.muster))["szenarien"]}
emb = f"{a.models}/emb/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
for f in a.dateien:
    x, sr = sf.read(f, dtype="float32", always_2d=True)
    x = x.mean(axis=1)
    if sr != b.SR:
        x = resample_poly(x, b.SR, sr).astype(np.float32)
    name = os.path.basename(f).rsplit(".", 1)[0]
    if a.verfahren == "sherpa":   # Zeiten ohne Laden der Modelle
        turns, t = b.diarize(a.models, emb, 0.6, x, a.threads, "model.onnx@0.2")
        t0 = time.perf_counter()
        turns, _ = b.consolidate_like_app(x, turns, emb, a.threads)
        t += time.perf_counter() - t0
    else:
        turns, t = b.diarize_community1(a.c1, x, a.threads)
    print(json.dumps({"datei": name, "verfahren": a.verfahren, "sprecher": len({k for *_, k in turns}),
                      "soll": soll.get(name), "sek": round(t, 1), "dauer": round(len(x) / b.SR, 1)}), flush=True)
print(json.dumps({"verfahren": a.verfahren, "ram_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024)}))
