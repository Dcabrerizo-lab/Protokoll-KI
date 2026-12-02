#!/usr/bin/env python3
"""Akustische Nachprüfung von Kandidaten: Für Sätze mit offenen Kandidaten (fach_llm.groups) wird jede
Variante (Original / Kandidat eingesetzt) mit dem Whisper-Decoder auf derselben Audiostelle bewertet
(Wahrscheinlichkeit des ganzen Satzes, Teacher Forcing). Der Kandidat ersetzt die Stelle nur, wenn er
akustisch klar wahrscheinlicher ist als das Original. Kein freies Schreiben: nur Original oder Kandidat.

Modell: sherpa-onnx-whisper-turbo (int8-ONNX, GitHub-Release von k2-fsa/sherpa-onnx), onnxruntime.
Aufruf: python3 fach_rescore.py --whisper <dir> --wav <dir> --items fach_llm_items.json --out res.jsonl
        [--kinds pruef,normal] [--limit N] [--short]
Auswertung: python3 fach_rescore.py --eval res.jsonl --wav <dir> --items <items.json> [--whisper -]
--decode asr.json: statt Bewertung Whisper-Dekodierung mit Kandidaten-Prompt (Vergleich zum Prompt-Weg).
"""
import argparse
import base64
import json
import os
import sys
import time

import numpy as np
import onnxruntime as ort
import soundfile as sf

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))
from pkpc.audio import gain  # noqa: E402

PAT = r"""'s|'t|'re|'ve|'m|'ll|'d| ?\p{L}+| ?\p{N}+| ?[^\s\p{L}\p{N}]+|\s+(?!\S)|\s+"""


class Scorer:
    def __init__(self, d, threads=4):
        import tiktoken
        from faster_whisper.feature_extractor import FeatureExtractor
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        name = next(f for f in os.listdir(d) if f.endswith("-encoder.int8.onnx")).split("-")[0]   # turbo, small …
        self.enc = ort.InferenceSession(f"{d}/{name}-encoder.int8.onnx", so, providers=["CPUExecutionProvider"])
        self.dec = ort.InferenceSession(f"{d}/{name}-decoder.int8.onnx", so, providers=["CPUExecutionProvider"])
        shp = self.dec.get_inputs()[1].shape   # [Schichten, n_audio, 448, Breite]
        self.layers, self.width = shp[0], shp[3]
        meta = self.enc.get_modelmeta().custom_metadata_map
        ranks = {}
        for ln in open(f"{d}/{name}-tokens.txt", encoding="utf-8"):
            p = ln.split()
            if len(p) == 2:
                ranks[base64.b64decode(p[0])] = int(p[1])
        n = len(ranks)
        self.tok = tiktoken.Encoding(name="whisper", pat_str=PAT, mergeable_ranks=ranks, special_tokens={})
        de = int(meta["all_language_tokens"].split(",")[meta["all_language_codes"].split(",").index("de")])
        self.prefix = [int(meta["sot"]), de, int(meta["transcribe"]), int(meta["no_timestamps"])]
        self.eot = int(meta["eot"])
        self.sot_prev = int(meta["sot_prev"])
        self.fe = FeatureExtractor(feature_size=int(meta["n_mels"]))
        assert n > 50000

    def encode(self, x, short=False):
        """short: nur die Länge des Ausschnitts (+1 s) statt 30 s kodieren (Encoder 3–6-mal schneller)."""
        frames = min(3000, (len(x) // 160 + 100) // 2 * 2) if short else 3000
        mel = self.fe(x, padding=480000 - len(x) if len(x) < 480000 else 0)[:, :frames]
        mel = mel[None].astype(np.float32)
        k, v = self.enc.run(None, {"mel": mel})
        return k, v

    def score(self, kv, texts):
        """Summe der Log-Wahrscheinlichkeiten je Text (gleiche Audiostelle)."""
        k, v = kv
        seqs = [self.prefix + self.tok.encode(" " + t.strip()) + [self.eot] for t in texts]
        L = max(len(s) for s in seqs)
        B = len(seqs)
        toks = np.full((B, L), self.eot, dtype=np.int64)
        for i, s in enumerate(seqs):
            toks[i, :len(s)] = s
        zeros = np.zeros((self.layers, B, 448, self.width), dtype=np.float32)
        logits = self.dec.run(["logits"], {
            "tokens": toks, "in_n_layer_self_k_cache": zeros, "in_n_layer_self_v_cache": zeros,
            "n_layer_cross_k": np.repeat(k, B, axis=1), "n_layer_cross_v": np.repeat(v, B, axis=1),
            "offset": np.zeros(1, dtype=np.int64)})[0]
        lp = logits - logits.max(-1, keepdims=True)
        lp = lp - np.log(np.exp(lp).sum(-1, keepdims=True))
        out = []
        for i, s in enumerate(seqs):
            p = len(self.prefix)
            out.append(float(sum(lp[i, j - 1, s[j]] for j in range(p, len(s)))))
        return out


def transcribe(sc, kv, prompt="", max_tokens=160):
    """Greedy-Dekodierung mit Kontext-Prompt (<|startofprev|> Prompt <|sot|> de transcribe notimestamps)."""
    k, v = kv
    pre = []
    if prompt:
        pre = [sc.sot_prev] + sc.tok.encode(" " + prompt.strip())[-223:]
    toks = pre + sc.prefix
    zeros = np.zeros((sc.layers, 1, 448, sc.width), dtype=np.float32)
    feed = {"tokens": np.array([toks], dtype=np.int64), "in_n_layer_self_k_cache": zeros,
            "in_n_layer_self_v_cache": zeros, "n_layer_cross_k": k, "n_layer_cross_v": v,
            "offset": np.zeros(1, dtype=np.int64)}
    out, offset = [], 0
    for _ in range(max_tokens):
        lo, ck, cv = sc.dec.run(None, feed)
        offset += feed["tokens"].shape[1]
        lg = lo[0, -1].copy()
        lg[sc.eot + 1:] = -np.inf   # keine Sonder- und Zeitmarken
        t = int(lg.argmax())
        if t == sc.eot or offset >= 447:
            break
        out.append(t)
        # Wiederholungsschleife (v. a. bei kurzem Encoder-Fenster): die letzten 6 Tokens gab es schon →
        # ab Beginn der Wiederholung abschneiden
        L = len(out)
        if L >= 12:
            j = next((j for j in range(L - 6) if out[j:j + 6] == out[L - 6:]), None)
            if j is not None:
                per, r = L - 6 - j, L - 6
                while r - 1 - per >= 0 and out[r - 1] == out[r - 1 - per]:
                    r -= 1
                out = out[:r]
                break
        feed = {"tokens": np.array([[t]], dtype=np.int64), "in_n_layer_self_k_cache": ck,
                "in_n_layer_self_v_cache": cv, "n_layer_cross_k": k, "n_layer_cross_v": v,
                "offset": np.array([offset], dtype=np.int64)}
    return sc.tok.decode(out).strip()


def variants(item):
    """Original und je Stelle/Kandidat eine Variante mit genau dieser einen Ersetzung."""
    import fach_llm
    out = []
    for gi, g in enumerate(item["groups"]):
        for ci in range(len(g["cands"])):
            ans = " ".join(f"{j + 1}:{fach_llm.LETTERS[ci] if j == gi else '0'}" for j in range(len(item["groups"])))
            out.append((gi, ci, fach_llm.apply(item, ans)))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--whisper")
    ap.add_argument("--wav", required=True)
    ap.add_argument("--items", required=True)
    ap.add_argument("--out")
    ap.add_argument("--kinds", default="pruef,normal")
    ap.add_argument("--conds", default="klar,laerm,fern")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--every", type=int, default=1)
    ap.add_argument("--no-prompt", dest="prompt", action="store_false")
    ap.add_argument("--eval", help="Ergebnisdatei auswerten (Fachbegriffe vorher/nachher, Änderungen normaler Sätze)")
    ap.add_argument("--short", action="store_true", help="Encoder nur über die Ausschnittlänge")
    ap.add_argument("--decode", help="statt Bewertung: Whisper-Dekodierung mit Kandidaten-Prompt aus diesem "
                                     "Parakeet-Ergebnis (asr.json) für alle Prüfsatz-Ausschnitte")
    a = ap.parse_args()
    if a.eval:
        return evaluate(a)
    sc = Scorer(a.whisper)
    if a.decode:
        return decode_all(a, sc)
    kinds, conds = a.kinds.split(","), a.conds.split(",")
    items = [x for x in json.load(open(a.items, encoding="utf-8"))
             if x["groups"] and x["kind"] in kinds and (x["kind"] != "pruef" or x["cond"] in conds)][::a.every]
    if a.limit:
        items = items[:a.limit]
    done = set()
    if os.path.exists(a.out):
        done = {json.loads(ln)["id"] for ln in open(a.out, encoding="utf-8")}
    out = open(a.out, "a", encoding="utf-8")
    t_enc = t_dec = 0.0
    n = 0
    for it in items:
        if it["id"] in done:
            continue
        x, _ = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
        x = (x * gain(x)).astype(np.float32)[:480000]
        t0 = time.time()
        kv = sc.encode(x, a.short)
        t1 = time.time()
        vs = variants(it)
        scores = sc.score(kv, [it["text"]] + [v[2] for v in vs])
        t2 = time.time()
        t_enc += t1 - t0
        t_dec += t2 - t1
        n += 1
        rec = {"id": it["id"], "orig": scores[0], "var": [[gi, ci, s] for (gi, ci, _), s in zip(vs, scores[1:])],
               "enc_s": round(t1 - t0, 2), "dec_s": round(t2 - t1, 2)}
        out.write(json.dumps(rec) + "\n")
        out.flush()
        if n % 25 == 0:
            print(f"{n} Sätze, Encoder {t_enc / n:.2f} s, Decoder {t_dec / n:.2f} s je Satz", flush=True)
    print(f"fertig: {n} Sätze, Encoder {t_enc / max(n, 1):.2f} s, Decoder {t_dec / max(n, 1):.2f} s je Satz")


def decode_all(a, sc):
    import branchen_bench as bb
    import fach_kandidaten as fk
    asr = json.load(open(a.decode, encoding="utf-8"))
    conds = a.conds.split(",")
    man = [i for i in json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8"))
           if i["set"] == "pruef" and i["cond"] in conds][::a.every]
    done = {json.loads(ln)["id"] for ln in open(a.out, encoding="utf-8")} if os.path.exists(a.out) else set()
    out = open(a.out, "a", encoding="utf-8")
    te = td = 0.0
    n = 0
    for it in man:
        if it["id"] in done:
            continue
        x, _ = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
        x = (x * gain(x)).astype(np.float32)[:480000]
        prompt = fk.prompt(asr[it["id"]], bb.domain_terms(it["branche"])) if a.prompt else ""
        t0 = time.time()
        kv = sc.encode(x, a.short)
        t1 = time.time()
        text = transcribe(sc, kv, prompt, max_tokens=int(len(x) / 16000 * 6) + 8)
        te += t1 - t0
        td += time.time() - t1
        n += 1
        out.write(json.dumps({"id": it["id"], "text": text, "prompt": prompt, "enc_s": round(t1 - t0, 2),
                              "dec_s": round(time.time() - t1, 2)}, ensure_ascii=False) + "\n")
        out.flush()
        if n % 25 == 0:
            print(f"{n} Ausschnitte, Encoder {te / n:.2f} s, Decoder {td / n:.2f} s", flush=True)
    print(f"fertig: {n}, Encoder {te / max(n, 1):.2f} s, Decoder {td / max(n, 1):.2f} s")


def evaluate(a):
    import branchen_bench as bb
    import fach_llm
    from collections import defaultdict
    items = {x["id"]: x for x in json.load(open(a.items, encoding="utf-8"))}
    man = {i["id"]: i for i in json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8"))}
    rs = {}
    for ln in open(a.eval, encoding="utf-8"):
        r = json.loads(ln)
        rs[r["id"]] = r
    pruef = [k for k, it in items.items() if it["kind"] == "pruef" and (not it["groups"] or k in rs)]
    print(f"{len(rs)} bewertete Sätze; Prüfsatz: {len(pruef)} Sätze (unbewertete mit Stellen ausgelassen)")
    for margin in (0.0, 1.0, 2.0):
        for thr in (0.62, 0.72, 0.78, 0.84):
            cnt = defaultdict(lambda: [0, 0, 0, 0])
            for k in pruef:
                it = items[k]
                new = fach_llm.apply(it, decide(it, rs[k], margin, thr)) if k in rs else it["text"]
                for t in man[k]["terms"]:
                    for c in (it["cond"], "gesamt"):
                        a0, a1 = bb.found(t, it["text"]), bb.found(t, new)
                        cnt[c][0] += a0
                        cnt[c][1] += a1
                        cnt[c][2] += 1
                        cnt[c][3] += a0 and not a1
            ch = tot = 0
            for k, it in items.items():
                if it["kind"] == "normal" and k in rs and any(c[1] >= thr for g in it["groups"] for c in g["cands"]):
                    tot += 1
                    ch += fach_llm.apply(it, decide(it, rs[k], margin, thr)) != it["text"]
            print(f"Abstand {margin:.0f} Schwelle {thr}: " + "  ".join(
                f"{c} {100 * v[0] / v[2]:.1f}→{100 * v[1] / v[2]:.1f}%" + (f" (−{v[3]})" if v[3] else "")
                for c, v in ((c, cnt[c]) for c in ("klar", "laerm", "fern", "gesamt")) if v[2]) +
                f" | normale Sätze: {ch} von {tot} geprüften geändert")
    enc = [r["enc_s"] for r in rs.values()]
    dec = [r["dec_s"] for r in rs.values()]
    print(f"Zeit je Satz: Encoder {sum(enc) / len(enc):.2f} s, Decoder {sum(dec) / len(dec):.2f} s")


def decide(item, rec, margin=0.0, min_score=0.0):
    """Antwortstring wie fach_llm: je Stelle der beste Kandidat, wenn er das Original um margin übertrifft."""
    import fach_llm
    best = {}
    for gi, ci, s in rec["var"]:
        if s - rec["orig"] > margin and item["groups"][gi]["cands"][ci][1] >= min_score:
            if gi not in best or s > best[gi][1]:
                best[gi] = (ci, s)
    return " ".join(f"{gi + 1}:{fach_llm.LETTERS[best[gi][0]] if gi in best else '0'}"
                    for gi in range(len(item["groups"])))


if __name__ == "__main__":
    main()
