#!/usr/bin/env python3
"""Geschwindigkeit auf demselben Rechner: eine ca. 10-minütige Aufnahme (aneinandergehängte normale Sätze)
mit Parakeet (20-s-Fenster wie die App), sherpa-onnx-Whisper turbo int8 (20-s-Fenster, so liefe es auf dem
Handy) und faster-whisper (CTranslate2 int8, mit und ohne Prompt). Ausgabe: Echtzeitfaktor je Verfahren.

Aufruf: python3 fach_speed.py --wav <dir> --parakeet <dir> --sherpa-whisper <dir> --ct2 <name|dir> [...]
"""
import argparse
import json
import os
import sys
import time

import numpy as np
import soundfile as sf

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import fach_asr  # noqa: E402
import fach_whisper as fw  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav", required=True)
    ap.add_argument("--parakeet")
    ap.add_argument("--sherpa-whisper")
    ap.add_argument("--ct2", action="append", default=[])
    ap.add_argument("--minutes", type=float, default=10)
    a = ap.parse_args()
    items = json.load(open(os.path.join(a.wav, "normal_manifest.json"), encoding="utf-8"))
    parts, total = [], 0
    for it in items:
        x, _ = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
        parts += [x, np.zeros(8000, np.float32)]
        total += len(x) + 8000
        if total > a.minutes * 60 * 16000:
            break
    x = np.concatenate(parts)
    sec = len(x) / 16000
    print(f"Aufnahme {sec:.0f} s, {os.cpu_count()} Kerne, 4 Threads")
    win = [x[i:i + 20 * 16000] for i in range(0, len(x), 20 * 16000)]
    if a.parakeet:
        rec = fach_asr.recognizer(a.parakeet)
        t0 = time.time()
        for w in win:
            fach_asr.recognize(rec, w)
        print(f"TEMPO\tParakeet int8 (sherpa-onnx)\t{(time.time() - t0) / sec:.3f}")
    if a.sherpa_whisper:
        import sherpa_onnx
        d = a.sherpa_whisper
        rec = sherpa_onnx.OfflineRecognizer.from_whisper(
            encoder=f"{d}/turbo-encoder.int8.onnx", decoder=f"{d}/turbo-decoder.int8.onnx",
            tokens=f"{d}/turbo-tokens.txt", language="de", num_threads=4)
        t0 = time.time()
        for w in win:
            st = rec.create_stream()
            st.accept_waveform(16000, w)
            rec.decode_stream(st)
        print(f"TEMPO\tWhisper turbo int8 (sherpa-onnx, 20-s-Fenster)\t{(time.time() - t0) / sec:.3f}")
    from faster_whisper import WhisperModel
    for m in a.ct2:
        model = WhisperModel(m, device="cpu", compute_type="int8", cpu_threads=4)
        for prompt in ("", fw.static_prompt("SOZIAL")):
            t0 = time.time()
            segs, _ = model.transcribe(x, language="de", beam_size=1, initial_prompt=prompt or None,
                                       condition_on_previous_text=False, without_timestamps=True)
            n = sum(len(s.text.split()) for s in segs)
            print(f"TEMPO\t{os.path.basename(m.rstrip('/'))} int8 (CTranslate2){' mit Prompt' if prompt else ''}"
                  f"\t{(time.time() - t0) / sec:.3f}\t{n} Wörter")


if __name__ == "__main__":
    main()
