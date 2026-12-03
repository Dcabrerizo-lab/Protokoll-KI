#!/usr/bin/env python3
"""Auswertung der CI-Messung (fach-mess.yml): Job-Logs mit RES-/LLM-Zeilen einlesen und
Fachbegriffe richtig (roh / mit Korrektur), WER auf normalen Sätzen, Halluzinationen bei Stille,
Kombination Parakeet+Whisper und die Sprachmodell-Korrektur ausgeben.

Aufruf: python3 fach_auswertung.py --wav <dir> --logs <dir mit *.log> [--items fach_llm_items.json]
Log-Dateinamen: whisper-<modell>-<prompt>-<shard>.log, llm-<stufe>-<shard>.log
"""
import argparse
import glob
import json
import os
import re
import sys
from collections import defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import branchen_bench as bb  # noqa: E402
import fach_llm  # noqa: E402
from pkpc import vocabulary as v  # noqa: E402


def words(s):
    return re.sub(r"[^\wäöüß ]+", " ", s.lower().replace("-", " ")).split()


def wer_counts(ref, hyp):
    r, h = words(ref), words(hyp)
    d = list(range(len(h) + 1))
    for i in range(1, len(r) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(h) + 1):
            cur = d[j]
            d[j] = min(d[j] + 1, d[j - 1] + 1, prev + (r[i - 1] != h[j - 1]))
            prev = cur
    return d[len(h)], len(r)


def read_logs(pattern, tag):
    out = {}
    for f in glob.glob(pattern):
        for ln in open(f, encoding="utf-8", errors="replace"):
            i = ln.find(tag + "\t")
            if i >= 0:
                try:
                    r = json.loads(ln[i + len(tag) + 1:])
                except ValueError:
                    continue
                out[r["id"]] = r
    return out


def pct(a, b):
    return f"{100 * a / max(b, 1):5.1f}%"


def term_table(items, texts, label, dom_correct=True):
    """texts: id -> Text. Ergebnis je Bedingung: (richtig, gesamt)."""
    st = defaultdict(lambda: [0, 0])
    for it in items:
        if it["id"] not in texts:
            continue
        t = texts[it["id"]]
        if dom_correct:
            t = v.correct(t, [], bb.domain_terms(it["branche"]))
        for term in it["terms"]:
            for k in (it["cond"], "gesamt"):
                st[k][0] += bb.found(term, t)
                st[k][1] += 1
    print(f"{label:58}" + "  ".join(f"{k} {pct(*st[k])}" for k in ("klar", "laerm", "fern", "gesamt")) +
          f"  (n={st['gesamt'][1]})")
    return st


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav", required=True)
    ap.add_argument("--logs", required=True)
    ap.add_argument("--items")
    ap.add_argument("--local-asr")
    a = ap.parse_args()
    man = [i for i in json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8")) if i["set"] == "pruef"]
    normal = {i["id"]: i for i in json.load(open(os.path.join(a.wav, "normal_manifest.json"), encoding="utf-8"))}
    configs = sorted({re.sub(r"-\d+_\d+\.log$", "", os.path.basename(f)) for f in glob.glob(f"{a.logs}/whisper-*.log")})
    res = {c: read_logs(f"{a.logs}/{c}-*.log", "RES") for c in configs}
    if a.local_asr:
        loc = json.load(open(a.local_asr, encoding="utf-8"))
        term_table(man, loc, "Parakeet lokal (Vergleich), roh", False)
        term_table(man, loc, "Parakeet lokal, + Korrektur", True)
    print("\n== Fachbegriffe richtig (Prüfsatz) ==")
    for c in configs:
        r = res[c]
        if not r:
            continue
        ids = {i["id"] for i in man if i["id"] in r}
        sub = [i for i in man if i["id"] in ids]
        para = {k: x["parakeet"] for k, x in r.items() if x.get("parakeet")}
        if c.endswith("-none"):
            term_table(sub, para, f"Parakeet (CI, gleiche Audios) roh [{c}]", False)
            term_table(sub, para, f"Parakeet (CI) + Korrektur [{c}]", True)
        term_table(sub, {k: x["text"] for k, x in r.items()}, f"{c} roh", False)
        term_table(sub, {k: x["text"] for k, x in r.items()}, f"{c} + Korrektur", True)
    print("\n== WER normale Sätze (Europarl, ohne Fachbegriffe) ==")
    for c in configs:
        r = res[c]
        e = n = ep = 0
        cnt = 0
        for k, x in r.items():
            if k in normal:
                d, m = wer_counts(normal[k]["ref"], x["text"])
                e += d
                n += m
                if x.get("parakeet"):
                    ep += wer_counts(normal[k]["ref"], x["parakeet"])[0]
                cnt += 1
        if n:
            print(f"{c:30} Whisper WER {pct(e, n)}   Parakeet WER {pct(ep, n)}   ({cnt} Sätze, {n} Wörter)")
    print("\n== Stille/Rauschen (20 s ohne Sprache): ausgegebene Wörter ==")
    for c in configs:
        r = res[c]
        rows = [(k, x["text"]) for k, x in sorted(r.items()) if k.startswith("still-")]
        tot = sum(len(t.split()) for _, t in rows if not _.endswith("-vad"))
        totv = sum(len(t.split()) for _, t in rows if _.endswith("-vad"))
        para = sum(len(x.get("parakeet", "").split()) for k, x in r.items() if k.startswith("still-"))
        print(f"{c:30} ohne VAD {tot:3} Wörter, mit VAD {totv:3}, Parakeet {para:3} | " +
              " | ".join(f"{k}: {t[:40]}" for k, t in rows if t and not k.endswith("-vad"))[:300])
    print("\n== Geschwindigkeit (Summe Dekodierzeit / Audiodauer, nur Prüfsatz-Ausschnitte) ==")
    for c in configs:
        sec = sum(x["sec"] for k, x in res[c].items() if not k.startswith("still-"))
        print(f"{c:30} {sec:.0f} s Rechenzeit für {len([1 for k in res[c] if not k.startswith('still-')])} Ausschnitte")
    # Kombination: Parakeet-Text, außer Whisper(+Prompt) enthält mehr Branchenbegriffe genau
    print("\n== Kombination Parakeet + Whisper (Regel ohne Referenz) ==")
    for c in configs:
        if c.endswith("-none"):
            continue
        r = res[c]
        sub = [i for i in man if i["id"] in r]
        comb = {}
        for it in sub:
            dom = bb.domain_terms(it["branche"])
            p = v.correct(r[it["id"]]["parakeet"], [], dom)
            w = v.correct(r[it["id"]]["text"], [], dom)
            hp = sum(bb.found(t, p) for t in dom)
            hw = sum(bb.found(t, w) for t in dom)
            comb[it["id"]] = w if hw > hp else p
        term_table(sub, comb, f"Kombi Parakeet/{c} (mehr Begriffe gewinnt)", False)
        bad = 0
        tot = 0
        for k, nx in normal.items():
            if k in r:
                p, w = r[k]["parakeet"], r[k]["text"]
                dom = bb.domain_terms("SOZIAL")
                pick = w if sum(bb.found(t, w) for t in dom) > sum(bb.found(t, p) for t in dom) else p
                tot += 1
                bad += pick != p
        print(f"{'':58}normale Sätze: Whisper-Text gewählt in {bad}/{tot}")
    if a.items:
        llm_eval(a, man, normal)


def llm_eval(a, man, normal):
    items = {x["id"]: x for x in json.load(open(a.items, encoding="utf-8"))}
    stages = sorted({re.sub(r"-\d+_\d+\.log$", "", os.path.basename(f)) for f in glob.glob(f"{a.logs}/llm-*.log")})
    ref = {i["id"]: i for i in man}
    print("\n== Sprachmodell: gezielte Korrektur ==")
    for st in stages:
        r = read_logs(f"{a.logs}/{st}-*.log", "LLM")
        if not r:
            continue
        for thr in (0.72, 0.78, 0.84):
            cnt = defaultdict(lambda: [0, 0, 0])   # vorher richtig, nachher richtig, gesamt
            for k, it in items.items():
                if it["kind"] != "pruef":
                    continue
                new = fach_llm.apply(it, r.get(k, {}).get("antwort", ""), thr)
                for term in ref[k]["terms"]:
                    for c in (it["cond"], "gesamt"):
                        cnt[c][0] += bb.found(term, it["text"])
                        cnt[c][1] += bb.found(term, new)
                        cnt[c][2] += 1
            fehl = defaultdict(lambda: [0, 0, 0])   # Sätze mit Stellen, geänderte Sätze, Wörter
            ex = defaultdict(list)
            for k, it in items.items():
                if it["kind"] == "pruef":
                    continue
                f = fehl[it["kind"]]
                f[2] += len(it["text"].split())
                if not it["groups"] or not any(c[1] >= thr for g in it["groups"] for c in g["cands"]):
                    continue
                f[0] += 1
                new = fach_llm.apply(it, r.get(k, {}).get("antwort", ""), thr)
                if new != it["text"]:
                    f[1] += 1
                    ex[it["kind"]].append((it["text"], new))
            print(f"{st} Schwelle {thr}: " + "  ".join(
                f"{c} {pct(cnt[c][0], cnt[c][2])} → {pct(cnt[c][1], cnt[c][2])}" for c in ("klar", "laerm", "fern", "gesamt")))
            print("      Fehlkorrekturen: " + "  ".join(
                f"{kind}: {f[1]} Sätze geändert ({f[0]} geprüft, {f[2]} Wörter; {1000 * f[0] / max(f[2], 1):.1f} Prüfungen je 1000 Wörter)"
                for kind, f in fehl.items()))
            if thr == 0.72:
                for kind, lst in ex.items():
                    for o, n in lst[:6]:
                        print(f"        {kind}: {o[:110]}  →  {n[:110]}")
        pn = [x["prompt_n"] or 0 for x in r.values()]
        cn = [x.get("cache_n") or 0 for x in r.values()]
        gn = [x["predicted_n"] or 0 for x in r.values()]
        ms = [x["ms"] for x in r.values()]
        n = len(r)
        print(f"      {n} Aufrufe: je Aufruf neu eingelesen {sum(pn) / n:.0f} Tokens (aus Zwischenspeicher {sum(cn) / n:.0f}), "
              f"geschrieben {sum(gn) / n:.1f}, CI {sum(ms) / n / 1000:.2f} s; S23+ (15 T/s lesen, 5 T/s schreiben) "
              f"≈ {(sum(pn) / n) / 15 + (sum(gn) / n) / 5:.1f} s je Satz")


if __name__ == "__main__":
    main()
