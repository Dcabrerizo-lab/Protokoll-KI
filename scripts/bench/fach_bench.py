#!/usr/bin/env python3
"""Messung Fachbegriffe: Wie viele Fachbegriffe stehen nach der Spracherkennung richtig geschrieben im
Transkript – roh, mit der vorsichtigen Korrektur (vocabulary.correct) und zusätzlich mit dem zweiten
Schritt (fachkorrektur.correct) – und wie oft werden richtige Wörter fälschlich geändert?

Voraussetzungen (siehe fach_audio.py, fach_asr.py):
  <wav>/manifest.json  Sätze, Begriffe, Stimme, Bedingung (Entwicklungs- und Prüfsatz)
  asr.json             Erkennungsergebnis je Audio
Fehlkorrekturen werden gesucht in
  1. den erkannten Testsätzen außerhalb der Fachbegriffe,
  2. fehlerfreien Texten (Szenarien, Goldstandard, Projekttexte; branchen_bench.reference_texts) und,
     mit --europarl, ca. 550 000 Wörtern Europarl-Reden – mit dem Wortschatz ALLER Branchen,
  3. mit --normal-asr: Erkennungsergebnisse normal gesprochener Sätze (Europarl, ohne Fachbegriffe).

Aufruf: python3 fach_bench.py --wav <dir> --asr asr.json [--set dev|pruef] [--europarl europarl_raw.zip]
        [--normal-asr normal.json] [--json out.json] [--fehler]
"""
import argparse
import json
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import branchen_bench as bb  # noqa: E402
from pkpc import vocabulary as v  # noqa: E402

STUFEN = ["roh", "vorher", "nachher"]


def pipeline(raw, dom):
    """Roh, heutige Korrektur, Korrektur + zweiter Schritt (wie Vocabulary.correct mit Branche)."""
    old = v.correct(raw, [], dom, second=False)
    return {"roh": raw, "vorher": old, "nachher": v.correct(raw, [], dom)}


def bench(items, asr, which):
    rows, fails, extra = {}, [], []
    for it in items:
        if it["set"] != which or it["id"] not in asr:
            continue
        dom = bb.domain_terms(it["branche"])
        out = pipeline(asr[it["id"]], dom)
        r = rows.setdefault(it["branche"], {"n": 0, **{s: 0 for s in STUFEN}, "schlechter": 0})
        rc = rows.setdefault("cond:" + it["cond"], {"n": 0, **{s: 0 for s in STUFEN}, "schlechter": 0})
        rv = rows.setdefault("cond:" + it["voice"].split("-")[0], {"n": 0, **{s: 0 for s in STUFEN}, "schlechter": 0})
        rvc = rows.setdefault("cond:" + it["voice"].split("-")[0] + "/" + it["cond"],
                              {"n": 0, **{s: 0 for s in STUFEN}, "schlechter": 0})
        for t in it["terms"]:
            ok = {s: bb.found(t, out[s]) for s in STUFEN}
            for row in (r, rc, rv, rvc):
                row["n"] += 1
                for s in STUFEN:
                    row[s] += ok[s]
                row["schlechter"] += ok["vorher"] and not ok["nachher"]
            if not ok["nachher"]:
                fails.append((it["branche"], it["voice"], it["cond"], t, out["nachher"]))
        for old, new in bb.changes(out["roh"], out["nachher"]):
            if not any(t in new for t in it["terms"]):
                extra.append((it["id"], old, new, out["nachher"]))
    return rows, fails, extra


def false_on(texts, label):
    t0 = time.time()
    bad = []
    for t in texts:
        c = v.correct(t, [], bb.ALL_TERMS)
        if c != t:
            bad.append((bb.changes(t, c), t))
    words = sum(len(t.split()) for t in texts)
    print(f"{label}: {len(texts)} Sätze, {words} Wörter, {len(bad)} Sätze geändert ({time.time() - t0:.0f} s)")
    return words, bad


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav")
    ap.add_argument("--asr")
    ap.add_argument("--set", default="dev")
    ap.add_argument("--europarl")
    ap.add_argument("--normal-asr")
    ap.add_argument("--json")
    ap.add_argument("--fehler", action="store_true", help="verbleibende Fehler ausgeben")
    a = ap.parse_args()
    result = {}
    if a.wav and a.asr:
        items = json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8"))
        asr = json.load(open(a.asr, encoding="utf-8"))
        rows, fails, extra = bench(items, asr, a.set)
        print(f"\nSatz: {a.set}")
        print(f"{'':16}{'Begriffe':>9}{'roh':>12}{'vorher':>12}{'nachher':>12}{'schlechter':>11}")
        tot = {"n": 0, **{s: 0 for s in STUFEN}, "schlechter": 0}
        for b, r in sorted(rows.items(), key=lambda x: (x[0].startswith("cond:"), x[0])):
            if not b.startswith("cond:"):
                for key in tot:
                    tot[key] += r[key]
            print(f"{b:<16}{r['n']:>9}" + "".join(f"{r[s]:>6} ({100 * r[s] / r['n']:3.0f}%)" for s in STUFEN)
                  + f"{r['schlechter']:>11}")
            if b == sorted(x for x in rows if not x.startswith("cond:"))[-1]:
                print(f"{'GESAMT':<16}{tot['n']:>9}" + "".join(
                    f"{tot[s]:>6} ({100 * tot[s] / tot['n']:4.1f}%)" for s in STUFEN) + f"{tot['schlechter']:>11}")
        print(f"\nÄnderungen außerhalb der Fachbegriffe: {len(extra)}")
        for e in extra:
            print(f"  {e[0]}: „{e[1]}“ → „{e[2]}“ | {e[3]}")
        if a.fehler:
            print(f"\nVerbleibende Fehler: {len(fails)}")
            for f in sorted(fails, key=lambda x: (x[0], x[3])):
                print(f"  {f[0][:4]} {f[1][:8]:8} {f[2]:5} {f[3]!r:34} | {f[4]}")
        result[a.set] = {"zeilen": rows, "gesamt": tot, "sonstige": extra, "fehler": fails}
    words, bad = false_on(bb.reference_texts(), "Referenztexte")
    for ch, t in bad:
        print("  FEHL:", ch, "|", t)
    result["referenz"] = {"woerter": words, "fehl": bad}
    if a.europarl:
        import normaltext
        words, bad = false_on(normaltext.europarl(a.europarl), "Europarl")
        for ch, t in bad:
            print("  FEHL:", ch, "|", t[:160])
        result["europarl"] = {"woerter": words, "fehl": bad}
    if a.normal_asr:
        asr = json.load(open(a.normal_asr, encoding="utf-8"))
        n, ch_all, first = 0, [], 0
        for key, raw in asr.items():
            n += len(raw.split())
            out = pipeline(raw, bb.ALL_TERMS)
            first += len(bb.changes(out["roh"], out["vorher"]))
            for ch in bb.changes(out["vorher"], out["nachher"]):
                ch_all.append((key, ch, raw))
        print(f"Normale Sprache erkannt: {len(asr)} Sätze, {n} Wörter, Wortschatz aller Branchen: erster Schritt "
              f"ändert {first} Stellen, zweiter Schritt {len(ch_all)}")
        for c in ch_all:
            print(f"  {c[0]}: „{c[1][0]}“ → „{c[1][1]}“ | {c[2][:160]}")
        result["normal_asr"] = {"woerter": n, "aenderungen": ch_all}
    if a.json:
        json.dump(result, open(a.json, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
