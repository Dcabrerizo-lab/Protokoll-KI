#!/usr/bin/env python3
"""Fehlkorrekturtest auf den Szenario-Aufnahmen (scripts/e2e/scenarios/out/*.wav, normale Besprechungen):
Parakeet-Erkennung in 20-s-Fenstern wie die App, dann Korrektur mit dem Wortschatz ALLER Branchen.
Jede Änderung wird zur Durchsicht ausgegeben (erster und zweiter Schritt getrennt).

Aufruf: python3 fach_szenarien.py --parakeet <dir> [--cache szen.json]
"""
import argparse
import glob
import json
import os
import sys

import soundfile as sf

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import branchen_bench as bb  # noqa: E402
import fach_asr  # noqa: E402
from pkpc import vocabulary as v  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--parakeet", required=True)
    ap.add_argument("--cache")
    a = ap.parse_args()
    cache = json.load(open(a.cache, encoding="utf-8")) if a.cache and os.path.exists(a.cache) else {}
    rec = None
    words = first = second = 0
    for path in sorted(glob.glob(os.path.join(bb.ROOT, "scripts/e2e/scenarios/out/*.wav"))):
        name = os.path.basename(path)
        if name.startswith("en_"):          # englische Szenarien: Fachkorrektur gilt nur für Deutsch
            continue
        if name not in cache:
            rec = rec or fach_asr.recognizer(a.parakeet)
            x, sr = sf.read(path, dtype="float32")
            if x.ndim > 1:
                x = x.mean(axis=1)
            cache[name] = " ".join(fach_asr.recognize(rec, x[i:i + 20 * sr]) for i in range(0, len(x), 20 * sr))
            if a.cache:
                json.dump(cache, open(a.cache, "w", encoding="utf-8"), ensure_ascii=False, indent=0)
        raw = cache[name]
        words += len(raw.split())
        old = v.correct(raw, [], bb.ALL_TERMS, second=False)
        new = v.correct(raw, [], bb.ALL_TERMS)
        for ch in bb.changes(raw, old):
            first += 1
            print(f"  1. {name}: „{ch[0]}“ → „{ch[1]}“")
        for ch in bb.changes(old, new):
            second += 1
            print(f"  2. {name}: „{ch[0]}“ → „{ch[1]}“")
    print(f"Szenario-Aufnahmen: {words} erkannte Wörter, erster Schritt {first}, zweiter Schritt {second} Änderungen")


if __name__ == "__main__":
    main()
