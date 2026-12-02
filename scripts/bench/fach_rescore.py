#!/usr/bin/env python3
"""Akustische Nachprüfung von Kandidaten: Für Sätze mit offenen Kandidaten (fach_llm.groups) wird jede
Variante (Original / Kandidat eingesetzt) mit dem Whisper-Decoder auf derselben Audiostelle bewertet
(Wahrscheinlichkeit des ganzen Satzes, Teacher Forcing). Der Kandidat ersetzt die Stelle nur, wenn er
akustisch klar wahrscheinlicher ist als das Original. Kein freies Schreiben: nur Original oder Kandidat.

Modell: sherpa-onnx-whisper-turbo (int8-ONNX, GitHub-Release von k2-fsa/sherpa-onnx), onnxruntime.
Aufruf: python3 fach_rescore.py --whisper <dir> --wav <dir> --items fach_llm_items.json --out res.jsonl
        [--kinds pruef,normal] [--limit N]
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
        self.enc = ort.InferenceSession(f"{d}/turbo-encoder.int8.onnx", so, providers=["CPUExecutionProvider"])
        self.dec = ort.InferenceSession(f"{d}/turbo-decoder.int8.onnx", so, providers=["CPUExecutionProvider"])
        meta = self.enc.get_modelmeta().custom_metadata_map
        ranks = {}
        for ln in open(f"{d}/turbo-tokens.txt", encoding="utf-8"):
            p = ln.split()
            if len(p) == 2:
                ranks[base64.b64decode(p[0])] = int(p[1])
        n = len(ranks)
        self.tok = tiktoken.Encoding(name="whisper", pat_str=PAT, mergeable_ranks=ranks, special_tokens={})
        de = int(meta["all_language_tokens"].split(",")[meta["all_language_codes"].split(",").index("de")])
        self.prefix = [int(meta["sot"]), de, int(meta["transcribe"]), int(meta["no_timestamps"])]
        self.eot = int(meta["eot"])
        self.fe = FeatureExtractor(feature_size=int(meta["n_mels"]))
        assert n > 50000

    def encode(self, x):
        mel = self.fe(x, padding=480000 - len(x) if len(x) < 480000 else 0)[:, :3000]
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
        zeros = np.zeros((4, B, 448, 1280), dtype=np.float32)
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
    ap.add_argument("--whisper", required=True)
    ap.add_argument("--wav", required=True)
    ap.add_argument("--items", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--kinds", default="pruef,normal")
    ap.add_argument("--conds", default="klar,laerm,fern")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--every", type=int, default=1)
    a = ap.parse_args()
    sc = Scorer(a.whisper)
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
        kv = sc.encode(x)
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
