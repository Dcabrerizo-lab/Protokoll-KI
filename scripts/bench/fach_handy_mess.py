#!/usr/bin/env python3
"""Messung der akustischen Fachbegriff-Nachprüfung der Handy-App (FachNachpruefung.kt / FachStellen.kt),
nachgebaut in Python: Parakeet-Wörter → Sätze (bis . ? !) → Korrektur → offene Stellen (fach_llm.groups,
Suche 0,62, 8 Kandidaten) → Whisper small bewertet Original und Varianten per Teacher Forcing (kurzes
Encoder-Fenster) → Auswahl.

Je Satz mit Vorschlag ≥ 0,72 werden die Bewertungen unter mehreren Prompt-Arten gespeichert, damit die
Auswertung Regeln ohne neue Rechnung vergleichen kann:
  none   ohne Prompt (bisherige App)
  kand   <|startofprev|> Kandidaten-Prompt (wie PC: fach_zweitdurchgang.prompt des rohen Satzes)
Zusätzlich (Option --decode) die freie Whisper-Dekodierung mit Kandidaten-Prompt (Kandidatenquelle).

  asr:   python3 fach_handy_mess.py asr --wav <dir> --parakeet <dir> --out asr.jsonl [--shard 0/4]
  score: python3 fach_handy_mess.py score --wav <dir> --asr asr.jsonl --whisper <dir> --out sc.jsonl [--shard]
  auswerten: python3 fach_handy_mess.py auswerten --wav <dir> --asr asr.jsonl --res sc.jsonl[,…]
"""
import argparse
import glob
import json
import os
import sys
import time
from collections import defaultdict

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))
import branchen_bench as bb  # noqa: E402
from pkpc import vocabulary as v  # noqa: E402

RATE = 16000
RAND_VOR, RAND_NACH, MAX_SATZ = 0.25, 0.35, 28.0
SCHWELLE = 0.72
NORMAL_BRANCHE = "SOZIAL"


def items_of(wav, conds, normal_every):
    man = [i for i in json.load(open(os.path.join(wav, "manifest.json"), encoding="utf-8"))
           if i["set"] == "pruef" and i["cond"] in conds]
    nm = os.path.join(wav, "normal_manifest.json")
    if os.path.exists(nm) and normal_every:
        man += [dict(x, branche=NORMAL_BRANCHE, normal=True)
                for x in json.load(open(nm, encoding="utf-8"))[::normal_every]]
    return man


def read_jsonl(paths):
    out = {}
    for p in paths:
        for f in sorted(glob.glob(p)) if any(c in p for c in "*?") else [p]:
            for ln in open(f, encoding="utf-8", errors="replace"):
                i = ln.find("{")
                if i < 0:
                    continue
                try:
                    r = json.loads(ln[i:])
                except ValueError:
                    continue
                if "id" in r:
                    out[r["id"] + ("#" + str(r["satz"]) if "satz" in r else "")] = r
    return out


# ------------------------------------------------------------------ Parakeet

def run_asr(a):
    import sherpa_onnx as so
    import soundfile as sf
    from pkpc.audio import gain
    from pkpc.transcribe import tokens_to_words
    p = a.parakeet
    rec = so.OfflineRecognizer.from_transducer(
        encoder=f"{p}/encoder.int8.onnx", decoder=f"{p}/decoder.int8.onnx", joiner=f"{p}/joiner.int8.onnx",
        tokens=f"{p}/tokens.txt", num_threads=a.threads, decoding_method="greedy_search",
        model_type="nemo_transducer")
    si, sn = map(int, a.shard.split("/"))
    items = items_of(a.wav, a.conds.split(","), a.normal_every)[si::sn]
    done = set(read_jsonl([a.out])) if os.path.exists(a.out) else set()
    out = open(a.out, "a", encoding="utf-8")
    for it in items:
        path = os.path.join(a.wav, it["id"] + ".wav")
        if it["id"] in done or not os.path.exists(path):
            continue
        x, _ = sf.read(path, dtype="float32")
        g = gain(x)
        st = rec.create_stream()
        st.accept_waveform(RATE, x if 0.9 <= g <= 1.1 else np.clip(x * g, -1, 1).astype(np.float32))
        rec.decode_stream(st)
        r = st.result
        ws = tokens_to_words(list(r.tokens), list(r.timestamps), list(getattr(r, "durations", []) or []) or None, 0.0)
        out.write(json.dumps({"id": it["id"], "words": [[w.text, round(w.start, 3), round(w.end, 3)] for w in ws]},
                             ensure_ascii=False) + "\n")
        out.flush()


# ------------------------------------------------------------------ Sätze wie FachNachpruefung.kt

def saetze(words):
    import re
    out, first = [], 0
    for i, w in enumerate(words):
        if w[0][-1:] in ".?!" or i == len(words) - 1:
            ws = words[first:i + 1]
            t = re.sub(r"\s+", " ", re.sub(r" ([.,!?;:])", r"\1", " ".join(x[0] for x in ws))).strip()
            if t:
                out.append((ws[0][1], ws[-1][2], t))
            first = i + 1
    return out


def bounds(sl, i, n):
    s0, s1, _ = sl[i]
    if s1 - s0 > MAX_SATZ or s1 - s0 < 0.2:
        return None
    prev_end = sl[i - 1][1] if i > 0 else 0.0
    next_start = sl[i + 1][0] if i + 1 < len(sl) else n / RATE
    a = min(max(int((s0 - min(RAND_VOR, max(0.08, (s0 - prev_end) / 2))) * RATE), 0), n)
    b = min(max(int((s1 + min(RAND_NACH, max(0.08, (next_start - s1) / 2))) * RATE), a), n)
    return None if b - a < RATE // 4 else (a, b)


def variants(text, groups, thr=SCHWELLE):
    import fach_llm
    out = []
    for gi, g in enumerate(groups):
        for ci, c in enumerate(g["cands"]):
            if c[1] < thr:
                continue
            ans = " ".join(f"{j + 1}:{fach_llm.LETTERS[ci] if j == gi else '0'}" for j in range(len(groups)))
            out.append((gi, ci, fach_llm.apply({"text": text, "groups": groups}, ans)))
    return out


def apply_pick(text, groups, pick):
    import fach_llm
    ans = " ".join(f"{gi + 1}:{fach_llm.LETTERS[pick[gi]] if gi in pick else '0'}" for gi in range(len(groups)))
    return fach_llm.apply({"text": text, "groups": groups}, ans)


# ------------------------------------------------------------------ Whisper (Teacher Forcing mit Prompt)

def score_prompt(sc, kv, texts, prompt_tokens):
    """Wie fach_rescore.Scorer.score, aber mit <|startofprev|> Prompt vor dem Präfix (je Text eine Zeile)."""
    k, vv = kv
    pre = ([sc.sot_prev] + prompt_tokens if prompt_tokens else []) + sc.prefix
    out = []
    for t in texts:   # batch 1 wie die App
        s = pre + sc.tok.encode(" " + t.strip()) + [sc.eot]
        toks = np.array([s], dtype=np.int64)
        zeros = np.zeros((sc.layers, 1, 448, sc.width), dtype=np.float32)
        lg = sc.dec.run(["logits"], {
            "tokens": toks, "in_n_layer_self_k_cache": zeros, "in_n_layer_self_v_cache": zeros,
            "n_layer_cross_k": k, "n_layer_cross_v": vv, "offset": np.zeros(1, dtype=np.int64)})[0][0]
        lp = lg - lg.max(-1, keepdims=True)
        lp = lp - np.log(np.exp(lp).sum(-1, keepdims=True))
        p = len(pre)
        per = [float(lp[j - 1, s[j]]) for j in range(p, len(s))]
        out.append(per)
    return out


def stellen_prompt(groups):
    terms = list(dict.fromkeys(c[0] for g in groups for c in g["cands"]))
    return ", ".join(terms) + "." if terms else ""


def lcs_paare(a, b):
    """Gleiche Wörter in gleicher Reihenfolge (längste gemeinsame Teilfolge, feste Auflösung bei Gleichstand),
    wie FachStellen.lcsPaare: [(i, j)]."""
    n, m = len(a), len(b)
    dp = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(n - 1, -1, -1):
        for j in range(m - 1, -1, -1):
            dp[i][j] = dp[i + 1][j + 1] + 1 if a[i] == b[j] else max(dp[i + 1][j], dp[i][j + 1])
    out, i, j = [], 0, 0
    while i < n and j < m:
        if a[i] == b[j] and dp[i][j] == dp[i + 1][j + 1] + 1:
            out.append((i, j))
            i += 1
            j += 1
        elif dp[i + 1][j] >= dp[i][j + 1]:
            i += 1
        else:
            j += 1
    return out


def decode_groups(korr, decodes, dom, groups):
    """Stellen aus freien Dekodierungen (wie FachStellen.dekodierStellen): Branchenbegriffe, die dort
    (korrigiert) genau stehen, im korrigierten Parakeet-Satz aber nicht und unter keinem Vorschlag; die Stelle im
    Satz liegt zwischen den gleichen Nachbarwörtern (höchstens 4 Wörter)."""
    import re
    from pkpc import fach_zweitdurchgang as fz
    from pkpc.fachkorrektur import key
    from rapidfuzz.distance import Indel
    wre = re.compile(r"[\wÄÖÜäöüß]+(?:-[\wÄÖÜäöüß]+)*")
    kt = list(wre.finditer(korr))
    ka = [m.group(0).lower() for m in kt]
    have = {t for t in dom if fz.gefunden(t, korr)}
    known = {c[0] for g in groups for c in g["cands"]}
    out = []
    for d in decodes:
        d = v.correct(d or "", [], dom)
        dt = list(wre.finditer(d))
        da = [m.group(0).lower() for m in dt]
        if not dt or not kt:
            continue
        pairs = lcs_paare(da, ka)
        for t in dom:
            if t in have or t in known or any(g["cands"][0][0] == t for g in out) or not fz.gefunden(t, d):
                continue
            n = len(wre.findall(t))
            i = next((i for i in range(len(da) - n + 1) if fz.gefunden(t, " ".join(m.group(0) for m in dt[i:i + n]))), None)
            if i is None:
                continue
            lo = max([j + 1 for x, j in pairs if x < i], default=0)
            hi = min([j for x, j in pairs if x >= i + n], default=len(ka))
            if hi <= lo or hi - lo > 4:
                continue
            s0, e0 = kt[lo].start(), kt[hi - 1].end()
            win = korr[s0:e0]
            sim = round(1.0 - Indel.normalized_distance(key(win), key(t)), 3) if key(win) else 0.0
            if any(s0 < g["end"] and e0 > g["start"] for g in out):
                continue
            out.append({"start": s0, "end": e0, "win": win, "cands": [[t, sim]]})
    return sorted(out, key=lambda g: g["start"])


def run_score(a):
    import soundfile as sf
    import fach_llm
    import fach_rescore
    from pkpc import fach_zweitdurchgang as fz
    from pkpc.audio import gain
    if a.kand_v1:
        fz.KANDIDATEN_V2 = False
    sc = fach_rescore.Scorer(a.whisper, a.threads)
    asr = read_jsonl([a.asr])
    si, sn = map(int, a.shard.split("/"))
    items = [it for it in items_of(a.wav, a.conds.split(","), a.normal_every) if it["id"] in asr][si::sn]
    done = set(read_jsonl([a.out])) if os.path.exists(a.out) else set()
    out = open(a.out, "a", encoding="utf-8")
    modes = a.modes.split(",")
    n = 0
    t_all = 0.0
    for it in items:
        dom = bb.domain_terms(it["branche"])
        words = asr[it["id"]]["words"]
        sl = saetze(words)
        x = None
        if not sl and f"{it['id']}#0" not in done:   # nichts erkannt: Begriffe zählen als verfehlt
            line = json.dumps({"id": it["id"], "satz": 0, "raw": "", "korr": "", "groups": []}, ensure_ascii=False)
            out.write(line + "\n")
            if a.log:
                print("HRES\t" + line, flush=True)
        for i, (s0, s1, raw) in enumerate(sl):
            if f"{it['id']}#{i}" in done:
                continue
            korr = v.correct(raw, [], dom)
            groups = fach_llm.groups(korr, dom, thr=0.62, top=8)
            rec = {"id": it["id"], "satz": i, "raw": raw, "korr": korr, "groups": groups}
            vs = variants(korr, groups, a.var_min)
            if vs:
                if x is None:
                    x, _ = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
                    g = gain(x)
                    x = np.clip(x * g, -1, 1).astype(np.float32)
                r = bounds(sl, i, len(x))
                if r is not None:
                    clip = x[r[0]:r[1]][:480000]
                    t0 = time.time()
                    kv = sc.encode(clip, True)
                    rec["enc_s"] = round(time.time() - t0, 3)
                    texts = [korr] + [t for _, _, t in vs]
                    rec["var"] = [[gi, ci] for gi, ci, _ in vs]
                    rec["scores"] = {}
                    rec["dec_s"] = {}
                    for m in modes:
                        t1 = time.time()
                        if m == "none":
                            pt = []
                        elif m == "kand":
                            pr = fz.prompt(raw, dom)
                            pt = sc.tok.encode(" " + pr)[-223:] if pr else []
                        elif m == "stellen":   # nur die Vorschläge der offenen Stellen (FachStellen.prompt)
                            pr = stellen_prompt(groups)
                            pt = sc.tok.encode(" " + pr) if pr else []
                        else:
                            raise SystemExit(f"Prompt-Art {m}?")
                        rec["scores"][m] = score_prompt(sc, kv, texts, pt)
                        rec["dec_s"][m] = round(time.time() - t1, 3)
                    if a.decode:
                        t1 = time.time()
                        mt = int(len(clip) / RATE * 6) + 8
                        rec["decode"] = fach_rescore.transcribe(sc, kv, fz.prompt(raw, dom), max_tokens=mt)
                        rec["decode_s"] = round(time.time() - t1, 3)
                        sp = stellen_prompt(groups)
                        rec["decode_st"] = fach_rescore.transcribe(sc, kv, sp, max_tokens=mt)
                        # Kandidaten aus der freien Dekodierung: neue Begriffe an der zugeordneten Stelle einsetzen
                        dg = decode_groups(korr, [rec["decode"], rec["decode_st"]], dom, groups)
                        if dg:
                            dp = sp[:-1] + ", " + ", ".join(g["cands"][0][0] for g in dg) + "." if sp else \
                                ", ".join(g["cands"][0][0] for g in dg) + "."
                            dt = [korr] + [apply_pick(korr, [g], {0: 0}) for g in dg]
                            rec["dgroups"] = dg
                            rec["dscores"] = {"stellen": score_prompt(sc, kv, dt, sc.tok.encode(" " + dp)),
                                              "none": score_prompt(sc, kv, dt, [])}
                    t_all += time.time() - t0
                    n += 1
            line = json.dumps(rec, ensure_ascii=False)
            out.write(line + "\n")
            out.flush()
            if a.log:
                print("HRES\t" + line, flush=True)
        if n and n % 50 == 0:
            print(f"{n} Sätze bewertet, {t_all / n:.2f} s je Satz", flush=True)
    print(f"fertig: {n} Sätze, {t_all / max(n, 1):.2f} s je Satz", flush=True)


# ------------------------------------------------------------------ Auswertung

def decide(rec, mode, margin=0.0, thr=SCHWELLE, norm=None):
    """Je Stelle der beste Vorschlag, wenn er das Original um mehr als margin übertrifft."""
    s = rec["scores"][mode]
    tot = [sum(x) for x in s]
    best = {}
    for (gi, ci), sv in zip(rec["var"], tot[1:]):
        if sv - tot[0] > margin and rec["groups"][gi]["cands"][ci][1] >= thr:
            if gi not in best or sv > best[gi][1]:
                best[gi] = (ci, sv)
    return {gi: c for gi, (c, _) in best.items()}


GEWICHT_OHNE = 0.15  # FachStellen.GEWICHT_OHNE
HOCH = (0.85, 2.0)   # FachStellen.HOCH_AEHNLICH, HOCH_ABSTAND


def zulaessig(window, term, neu, vorher, kompositum=False):
    """Wie FachStellen.zulaessig: kein richtiger Begriff geht verloren. kompositum (frühere Regel): auch kein
    einzelnes Wort nur zum längeren Kompositum ergänzen."""
    from pkpc import fach_zweitdurchgang as fz
    from pkpc.fachkorrektur import key
    if any(not fz.gefunden(t, neu) for t in vorher):
        return False
    if not kompositum or any(c.isspace() for c in window):
        return True
    kt = key(term)
    return not any(len(x) >= 5 and kt.startswith(x) and len(kt) > len(x) + 2 for x in v._stems(key(window)))


def app_rule(rec, dom, mode="stellen", thr=SCHWELLE, gewicht=GEWICHT_OHNE, dekodiert=None, kompositum=False,
             gleich=True, hoch=HOCH):
    """Regel der App (FachNachpruefung.pruefe): zulässige Varianten, Bewertung mit Prompt [mode], Gegenprobe
    ohne Prompt (Gewinn + gewicht × Gewinn ohne Prompt > 0), je Stelle der höchste Gewinn mit Prompt.
    gleich: Vorschlag mit gleichem Schlüssel wie das Fenster (nur Leerzeichen, Bindestriche, Groß/klein,
    Punkte anders) gewinnt ohne Akustik. hoch (Ähnlichkeit, Abstand): ab dieser Ähnlichkeit darf der Gewinn
    bis zu −Abstand betragen. kompositum: frühere Schutzregel (kein Wort nur zum Kompositum verlängern).
    dekodiert (Mindestähnlichkeit): zusätzlich Stellen aus der freien Dekodierung nach derselben Regel."""
    from pkpc import fach_zweitdurchgang as fz
    from pkpc.fachkorrektur import key
    korr, groups = rec["korr"], rec["groups"]
    if dekodiert is not None and rec.get("dgroups"):
        base = app_rule(rec, dom, mode, thr, gewicht)
        if base != korr:
            return base   # Parakeet-Vorschlag gewonnen: so lassen
        vorher = [t for t in dom if fz.gefunden(t, korr)]
        ds, dn = [sum(x) for x in rec["dscores"]["stellen"]], [sum(x) for x in rec["dscores"]["none"]]
        best = None
        for k, g in enumerate(rec["dgroups"]):
            term, sim = g["cands"][0]
            neu = apply_pick(korr, [g], {0: 0})
            if sim < dekodiert or not zulaessig(g["win"], term, neu, vorher):
                continue
            d, o = ds[k + 1] - ds[0], dn[k + 1] - dn[0]
            if d > 0 and d + gewicht * o > 0 and (best is None or d > best[0]):
                best = (d, neu)
        return best[1] if best else korr
    vorher = [t for t in dom if fz.gefunden(t, korr)]
    sp = [sum(x) for x in rec["scores"][mode]]
    sn = [sum(x) for x in rec["scores"]["none"]]
    best = {}
    for k, (gi, ci) in enumerate(rec["var"]):
        term, sim = groups[gi]["cands"][ci]
        if sim < thr:
            continue
        if not zulaessig(groups[gi]["win"], term, apply_pick(korr, groups, {gi: ci}), vorher, kompositum):
            continue
        if gleich and key(groups[gi]["win"]) == key(term):
            if gi not in best or best[gi][1] < float("inf"):
                best[gi] = (ci, float("inf"))
            continue
        d, dn = sp[k + 1] - sp[0], sn[k + 1] - sn[0]
        m = hoch[1] if hoch and sim >= hoch[0] else 0.0
        if d > -m and d + m + gewicht * dn > 0 and (gi not in best or d > best[gi][1]):
            best[gi] = (ci, d)
    return apply_pick(korr, groups, {g: c for g, (c, _) in best.items()})


def final_texts(res, ids, rule):
    """id → (korrigierter Text aller Sätze, Text nach der Nachprüfung)."""
    by = defaultdict(list)
    for k, r in res.items():
        by[r["id"]].append(r)
    out = {}
    for i in ids:
        rs = sorted(by.get(i, []), key=lambda r: r["satz"])
        before = " ".join(r["korr"] for r in rs)
        after = " ".join(rule(r) if "scores" in r else r["korr"] for r in rs)
        out[i] = (before, after)
    return out


def evaluate(a):
    res = read_jsonl(a.res.split(","))
    items = items_of(a.wav, a.conds.split(","), a.normal_every)
    have = {r["id"] for r in res.values()}
    items = [it for it in items if it["id"] in have]
    modes = sorted({m for r in res.values() for m in r.get("scores", {})})
    rules = {}
    for m in modes:
        for margin in (0.0, 0.5, 1.0, 2.0):
            rules[f"{m} Abstand {margin}"] = (lambda m, margin: lambda r: apply_pick(
                r["korr"], r["groups"], decide(r, m, margin)))(m, margin)
    for m in modes:
        if m != "none" and "none" in modes:
            for g in (0.1, 0.15, 0.2):
                rules[f"App-Regel {m} Gewicht {g}"] = (lambda m, g: lambda r: app_rule(
                    r, bb.domain_terms(r["_branche"]), m, gewicht=g))(m, g)
            rules[f"frühere App-Regel {m}"] = (lambda m: lambda r: app_rule(
                r, bb.domain_terms(r["_branche"]), m, gewicht=0.1, kompositum=True, gleich=False, hoch=None))(m)
            rules[f"App-Regel {m} ohne Spielraum"] = (lambda m: lambda r: app_rule(
                r, bb.domain_terms(r["_branche"]), m, hoch=None))(m)
            for hoch in ((0.9, 2.0), (0.85, 3.0)):
                rules[f"App-Regel {m} hoch {hoch[0]}/{hoch[1]}"] = (lambda m, hoch: lambda r: app_rule(
                    r, bb.domain_terms(r["_branche"]), m, hoch=hoch))(m, hoch)
            for thr in (0.62, 0.67):
                rules[f"App-Regel {m} Schwelle {thr}"] = (lambda m, thr: lambda r: app_rule(
                    r, bb.domain_terms(r["_branche"]), m, thr=thr))(m, thr)
            if any("dgroups" in r for r in res.values()):
                for ds in (0.0, 0.4, 0.5, 0.6):
                    rules[f"App-Regel {m} + Dekodier-Kandidaten ≥{ds}"] = (lambda m, ds: lambda r: app_rule(
                        r, bb.domain_terms(r["_branche"]), m, dekodiert=ds))(m, ds)
    if "none" in modes and "kand" in modes:
        def both(r, margin=0.0):
            p0, p1 = decide(r, "none", margin), decide(r, "kand", margin)
            return apply_pick(r["korr"], r["groups"], {g: c for g, c in p1.items() if p0.get(g) == c})

        def either(r):
            p0, p1 = decide(r, "none"), decide(r, "kand")
            p = dict(p1)
            p.update(p0)
            return apply_pick(r["korr"], r["groups"], p)
        rules["beide einig"] = both
        rules["none oder kand"] = either
    if any("decode" in r for r in res.values()):
        from pkpc import fach_zweitdurchgang as fz

        def dec_rule(r):
            dom = bb.domain_terms(r["_branche"])
            w = v.correct(r.get("decode", ""), [], dom)
            return fz.waehle(r["korr"], w, dom)[0] if fz._laenge_ok(w, r["korr"]) else r["korr"]
        rules["freie Dekodierung (PC-Regel)"] = dec_rule
    br = {it["id"]: it["branche"] for it in items}
    for r in res.values():
        r["_branche"] = br.get(r["id"], NORMAL_BRANCHE)
    # Obergrenze: richtiger Begriff unter den Varianten
    ids = [it["id"] for it in items]
    print(f"{len(items)} Audios, {sum('scores' in r for r in res.values())} Sätze bewertet; Prompt-Arten: {modes}")
    for name, rule in [("ohne Nachprüfung", lambda r: r["korr"])] + list(rules.items()):
        ft = final_texts(res, ids, rule)
        cnt = defaultdict(lambda: [0, 0, 0, 0])
        ch = nn = 0
        for it in items:
            b, f = ft[it["id"]]
            if it.get("normal"):
                nn += 1
                ch += b != f
                continue
            for t in it["terms"]:
                for c in (it["cond"], "gesamt"):
                    a0, a1 = bb.found(t, b), bb.found(t, f)
                    cnt[c][0] += a0
                    cnt[c][1] += a1
                    cnt[c][2] += 1
                    cnt[c][3] += a0 and not a1
        print(f"{name:32} " + "  ".join(f"{c} {100 * x[1] / x[2]:.1f}%" + (f" (−{x[3]})" if x[3] else "")
                                         for c, x in ((c, cnt[c]) for c in ("klar", "laerm", "fern", "gesamt")) if x[2])
              + f" | normale Sätze geändert: {ch}/{nn}")
    # Obergrenze der Kandidaten
    ft = final_texts(res, ids, lambda r: r["korr"])
    up = defaultdict(lambda: [0, 0])
    for it in items:
        if it.get("normal"):
            continue
        rs = [r for r in res.values() if r["id"] == it["id"]]
        for t in it["terms"]:
            ok = bb.found(t, ft[it["id"]][0]) or any(
                c[0] == t and c[1] >= SCHWELLE and "scores" in r for r in rs for g in r["groups"] for c in g["cands"])
            up[it["cond"]][0] += ok
            up[it["cond"]][1] += 1
    print("Obergrenze (Begriff schon richtig oder unter den bewerteten Vorschlägen): " +
          "  ".join(f"{c} {100 * x[0] / x[1]:.1f}%" for c, x in up.items()))
    sc = [r for r in res.values() if "scores" in r]
    if sc:
        print(f"Zeit je bewertetem Satz (Host): Encoder {np.mean([r['enc_s'] for r in sc]):.2f} s, " +
              ", ".join(f"Decoder {m} {np.mean([r['dec_s'][m] for r in sc]):.2f} s" for m in modes) +
              (f", freie Dekodierung {np.mean([r['decode_s'] for r in sc if 'decode_s' in r]):.2f} s"
               if any('decode_s' in r for r in sc) else ""))
    if a.misses:
        rule = rules[a.misses]
        ft = final_texts(res, ids, rule)
        for it in items:
            if it.get("normal"):
                b, f = ft[it["id"]]
                if b != f:
                    print(f"  NORMAL {b}  →  {f}")
                continue
            b, f = ft[it["id"]]
            miss = [t for t in it["terms"] if not bb.found(t, f)]
            if miss:
                print(f"  MISS {it['id']} {miss}: {f}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["asr", "score", "auswerten"])
    ap.add_argument("--wav", required=True)
    ap.add_argument("--parakeet")
    ap.add_argument("--whisper")
    ap.add_argument("--asr")
    ap.add_argument("--out")
    ap.add_argument("--res")
    ap.add_argument("--shard", default="0/1")
    ap.add_argument("--conds", default="klar,laerm,fern")
    ap.add_argument("--normal-every", type=int, default=1)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--modes", default="none,stellen")
    ap.add_argument("--var-min", type=float, default=SCHWELLE, help="Varianten ab dieser Ähnlichkeit bewerten")
    ap.add_argument("--decode", action="store_true")
    ap.add_argument("--kand-v1", action="store_true", help="frühere Kandidatensuche (ohne KANDIDATEN_V2)")
    ap.add_argument("--log", action="store_true", help="Ergebnisse zusätzlich als HRES-Zeilen ausgeben (CI-Log)")
    ap.add_argument("--misses", help="Regelname: verfehlte Begriffe und geänderte normale Sätze ausgeben")
    a = ap.parse_args()
    {"asr": run_asr, "score": run_score, "auswerten": evaluate}[a.cmd](a)


if __name__ == "__main__":
    main()
