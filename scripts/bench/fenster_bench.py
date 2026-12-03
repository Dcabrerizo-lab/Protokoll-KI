#!/usr/bin/env python3
"""Erkennungsfenster für Parakeet im Vergleich, so wie die App erkennt (Transcriber.recognizeWindow mit Nachprüfung
wortloser Lücken, Pegelangleich, Diarisierung + planChunks wie die App):

  fest        feste Fenster 15–25 s am leisesten Punkt (App: Deutsch, Live-Mitschrift)
  sprecher    ein Fenster je Sprecherabschnitt (TokenAlign.turnWindows, Monologe am leisesten Punkt geteilt)
  gemeinsam   wie sprecher, Abschnitte ohne Pause dazwischen (Durcheinanderreden) in einem Fenster
              (TokenAlign.joinOverlapping; App: andere Sprachen)

Ausgabe: Wortfehler je Szenario und gewichtet je Gruppe (normal / Stress / Durcheinander / Fernmikrofon+Hall+Lärm).
Messung 03.12. (27 deutsche, 8 englische Szenarien):
  deutsch ohne Fern+Hall+Lärm  fest 15,1 %  sprecher 15,5 %  gemeinsam 15,3 %   (normal 6,8 / 6,7 / 7,4 %,
                                Durcheinander 15,9 / 24,9 / 19,2 %, Fern+Hall+Lärm 94 / 84 / 89 %)
  englisch                      fest 5,5 %   sprecher 3,1 %   gemeinsam 2,9 %

Aufruf: pip install sherpa-onnx==2.0.3 soundfile scipy numpy
        python3 fenster_bench.py --models <dir wie asr_diar_bench.py> <dir mit Szenario-WAV+JSON>...
"""
import argparse
import glob
import json
import os
import re
import sys

import numpy as np
import soundfile as sf

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))
import asr_diar_bench as b  # noqa: E402
from pkpc import transcribe as tr  # noqa: E402

SR = 16000
EMB = "emb/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
ONES_EN = "zero one two three four five six seven eight nine".split()


def norm(text, lang):
    text = re.sub(r"(?<=\d) (?=\d)", "", text)   # Zifferngruppen („123 4567“) wie ausgeschrieben zählen
    if lang != "en":
        return b.norm_text(text)
    text = re.sub(r"\d", lambda m: " " + ONES_EN[int(m.group(0))] + " ", text.lower())
    return re.sub(r"[^\w' ]", " ", re.sub(r"[-–/]", " ", text)).split()


def wer(ref, hyp):
    d = list(range(len(hyp) + 1))
    for i in range(1, len(ref) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(hyp) + 1):
            cur = min(d[j] + 1, d[j - 1] + 1, prev + (ref[i - 1] != hyp[j - 1]))
            prev, d[j] = d[j], cur
    return d[len(hyp)], len(ref)


def plans(x, chunks):
    total = len(x) / SR
    q = lambda a, bb: tr._quietest(x, a, bb)  # noqa: E731
    speech = lambda ws: [w for w in ws if any(c.end > w[0] and c.start < w[1] for c in chunks)]  # noqa: E731
    return {
        "fest": speech(tr.windows(total, q)),
        "sprecher": speech(tr.turn_windows([(c.start, c.end) for c in chunks], total, quietest=q)),
        "gemeinsam": speech(tr.turn_windows(tr.join_overlapping(chunks), total, quietest=q)),
    }


def group(name):
    if "fern_hall" in name:
        return "fern+hall+lärm"
    if "durcheinander" in name:
        return "durcheinander"
    return "stress" if "stress" in name else "normal"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--models", required=True)
    ap.add_argument("dirs", nargs="+")
    a = ap.parse_args()
    asr = b.Asr(a.models, 4).rec
    tot = {}
    for wav in [f for d in a.dirs for f in sorted(glob.glob(os.path.join(d, "*.wav")))]:
        meta = json.load(open(wav[:-4] + ".json", encoding="utf-8"))
        if not meta.get("ref"):
            continue
        name, lang = os.path.basename(wav)[:-4], meta.get("language", "de")
        x, _ = sf.read(wav, dtype="float32")
        if x.ndim > 1:
            x = x.mean(axis=1)
        g = b.audio_gain(x)
        xg = x if 0.9 <= g <= 1.1 else np.clip(x * g, -1, 1).astype(np.float32)
        turns, _ = b.diarize(a.models, os.path.join(a.models, EMB), 0.6, x, 4, seg="model.onnx@0.2")
        chunks = tr.plan_chunks([tr.Turn(s, e, k) for s, e, k in turns], x)
        ref = norm(" ".join(r["text"] for r in meta["ref"]), lang)
        line = f"{name:28s}"
        for k, wins in plans(x, chunks).items():
            words = []
            for wa, wb in wins:
                ia, ib = max(0, int(wa * SR)), min(len(xg), int(wb * SR))
                if ib - ia >= SR // 4:
                    words += tr.recognize_window(asr, xg[ia:ib], ia / SR)
            e, n = wer(ref, norm(" ".join(w.text for w in words), lang))
            for key in (f"{lang} alle", f"{lang} {group(name)}"):
                t = tot.setdefault(key, {}).setdefault(k, [0, 0])
                t[0] += e
                t[1] += n
            line += f"  {k} {100 * e / max(1, n):5.1f}"
        print(line, flush=True)
    print()
    for key, v in sorted(tot.items()):
        print(f"{key:24s}" + "".join(f"  {k} {100 * e / max(1, n):5.2f} % ({n} W)" for k, (e, n) in v.items()))


if __name__ == "__main__":
    main()
