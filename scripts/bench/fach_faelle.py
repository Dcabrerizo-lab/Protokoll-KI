#!/usr/bin/env python3
"""Erzeugt die Paritätsfälle der Fachbegriff-Korrektur (app/src/test/resources/fachkorrektur_faelle.json):
echte Erkennungsergebnisse der Messung (fach_bench.py) und normale Sätze, jeweils mit dem Ergebnis der
PC-Version (vocabulary.correct mit Branchen-Wortschatz, beide Schritte). FachkorrekturTest.kt und
pc/tests/test_fachkorrektur.py prüfen, dass App und PC genau dieses Ergebnis liefern.

Aufruf: python3 fach_faelle.py --wav <dir> --asr asr.json [--normal-asr normal.json] [--europarl europarl_raw.zip]
"""
import argparse
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import branchen_bench as bb  # noqa: E402
from pkpc import vocabulary as v  # noqa: E402

OUT = os.path.join(bb.ROOT, "app/src/test/resources/fachkorrektur_faelle.json")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav", required=True)
    ap.add_argument("--asr", required=True)
    ap.add_argument("--normal-asr")
    ap.add_argument("--europarl")
    a = ap.parse_args()
    items = json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8"))
    asr = json.load(open(a.asr, encoding="utf-8"))
    cases, seen = [], set()
    for idx, it in enumerate(items):
        raw = asr.get(it["id"])
        if raw is None or raw in seen:
            continue
        dom = bb.domain_terms(it["branche"])
        out = v.correct(raw, [], dom)
        # alle Fälle mit Änderung im zweiten Schritt, dazu jeder fünfte übrige
        if out != v.correct(raw, [], dom, second=False) or idx % 5 == 0:
            seen.add(raw)
            cases.append({"branche": it["branche"], "text": raw, "erwartet": out})
    extra = []
    if a.normal_asr:
        extra += list(json.load(open(a.normal_asr, encoding="utf-8")).values())[::4]
    if a.europarl:
        import normaltext
        extra += normaltext.europarl(a.europarl)[::200]
    for t in extra:
        cases.append({"branche": "ALLE", "text": t, "erwartet": v.correct(t, [], bb.ALL_TERMS)})
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(cases, f, ensure_ascii=False, indent=0)
    print(len(cases), "Fälle →", OUT)


if __name__ == "__main__":
    main()
