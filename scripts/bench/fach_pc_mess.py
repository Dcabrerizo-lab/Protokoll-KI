#!/usr/bin/env python3
"""Messung des zweiten Fachbegriff-Durchgangs der PC-Version, so wie er im Programm läuft
(pkpc.fach_zweitdurchgang.pruefe mit pkpc.whisper_prompt.WhisperPrompt und Silero-VAD):
Parakeet (Wörter mit Zeitstempeln) → Korrektur → offene Kandidaten → Whisper mit Kandidaten-Prompt → Auswahl.

Je Audio eine Zeile „PCRES\t{json}“ (id, parakeet, vorher, nachher, geprueft, verbessert, sec) im Log und in --out.
Stille-Ausschnitte: ob die Energie-/VAD-Prüfung Whisper verhindert, und was Whisper ohne Prüfung schriebe.

Aufruf: python3 fach_pc_mess.py --wav <dir> --models <dir mit parakeet-*, turbo-*, silero_vad.onnx>
        [--shard 0/8] [--normal-every 1] [--out res.jsonl] [--threads 4]
Auswertung: python3 fach_pc_mess.py --eval <dir mit *.log|*.jsonl> --wav <dir>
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
from pkpc import fach_zweitdurchgang as fz  # noqa: E402
from pkpc import vocabulary as v  # noqa: E402
from pkpc.model import Segment  # noqa: E402
from pkpc.transcribe import _join, clean, tokens_to_words  # noqa: E402

NORMAL_BRANCHE = "SOZIAL"


def silence_clips():
    """Wie fach_whisper.silence_clips: Stille, Rauschen, Brummen (je 20 s)."""
    rng = np.random.default_rng(7)
    n = 20 * 16000
    clips = {}
    for i in range(3):
        clips[f"still-digital-{i}"] = (rng.standard_normal(n) * 1e-4).astype(np.float32)
    for i in range(3):
        w = rng.standard_normal(n)
        pink = np.cumsum(w) * 0.02
        pink -= np.convolve(pink, np.ones(400) / 400, mode="same")
        clips[f"still-rauschen-{i}"] = (pink / np.abs(pink).max() * 10 ** (-40 / 20)).astype(np.float32)
    t = np.arange(n) / 16000
    for i in range(2):
        clips[f"still-brummen-{i}"] = (0.003 * np.sin(2 * np.pi * 50 * t) + 0.001 * rng.standard_normal(n)).astype(np.float32)
    return clips


def run(a):
    import sherpa_onnx as so
    import soundfile as sf
    from pkpc.audio import gain
    from pkpc.whisper_prompt import WhisperPrompt
    m = a.models
    rec = so.OfflineRecognizer.from_transducer(
        encoder=f"{m}/parakeet-encoder.int8.onnx", decoder=f"{m}/parakeet-decoder.int8.onnx",
        joiner=f"{m}/parakeet-joiner.int8.onnx", tokens=f"{m}/parakeet-tokens.txt", num_threads=a.threads,
        decoding_method="greedy_search", model_type="nemo_transducer")
    t0 = time.time()
    wh = WhisperPrompt(f"{m}/turbo-encoder.int8.onnx", f"{m}/turbo-decoder.int8.onnx", f"{m}/turbo-tokens.txt", a.threads)
    print(f"Whisper geladen in {time.time() - t0:.1f} s", flush=True)
    vad = fz.Vad(f"{m}/silero_vad.onnx")
    calls = []

    class Spy:   # Whisper-Rohausgaben mitschreiben (Prompt, Ausschnittlänge, Text)
        def transcribe(self, x, prompt=""):
            o = wh.transcribe(x, prompt)
            calls.append([prompt, round(len(x) / 16000, 2), o])
            return o

        def score(self, x, texts, prompt=""):
            return wh.score(x, texts, prompt)

    si, sn = map(int, a.shard.split("/"))
    items = [i for i in json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8")) if i["set"] == "pruef"]
    nm = os.path.join(a.wav, "normal_manifest.json")
    if os.path.exists(nm):
        items += [dict(x, branche=NORMAL_BRANCHE, normal=True)
                  for x in json.load(open(nm, encoding="utf-8"))[::a.normal_every]]
    items = items[si::sn]
    out = open(a.out, "w", encoding="utf-8")

    def emit(r):
        print("PCRES\t" + json.dumps(r, ensure_ascii=False), flush=True)
        out.write(json.dumps(r, ensure_ascii=False) + "\n")

    tot_audio = tot_fach = 0.0
    for it in items:
        x, _ = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
        g = gain(x)
        st = rec.create_stream()
        st.accept_waveform(16000, x if 0.9 <= g <= 1.1 else np.clip(x * g, -1, 1).astype(np.float32))
        rec.decode_stream(st)
        r = st.result
        words = tokens_to_words(list(r.tokens), list(r.timestamps), list(getattr(r, "durations", []) or []) or None, 0.0)
        dom = bb.domain_terms(it["branche"])
        para = clean(_join(words))
        before = v.correct(para, [], dom)
        segs = [Segment(0, words[0].start, words[-1].end, before)] if words else []
        sents = [x for x in fz.saetze(words, segs)] if words else []
        omax = max([max([sc for _, sc, _ in fz.offene_stellen(v.correct(st_.text, [], dom), dom, schwelle=0.5)],
                        default=0.0) for st_ in sents], default=0.0)
        calls.clear()
        res = fz.pruefe(x, words, segs, dom, [], Spy(), vad)
        after = " ".join(s.text for s in res.segments)
        ohne = res.ohne_nachpruefung or after
        tot_audio += len(x) / 16000
        tot_fach += res.sekunden
        emit({"id": it["id"], "parakeet": para, "vorher": before, "nachher": after, "geprueft": res.geprueft,
              "uebersprungen": res.uebersprungen, "verbessert": res.verbessert, "sec": round(res.sekunden, 2),
              "ohne_nachpruefung": ohne, "nachgeprueft": res.nachgeprueft, "nach_geaendert": res.nach_geaendert,
              "audio": round(len(x) / 16000, 2), "whisper": list(calls), "offen_max": round(omax, 3),
              "woerter": [[w.text, round(w.start, 2), round(w.end, 2)] for w in words]})
    for k, x in sorted(silence_clips().items())[si::sn]:
        t1 = time.time()
        ok = fz.ist_sprache(x, vad)
        roh = wh.transcribe(x, fz.prompt("", bb.domain_terms(NORMAL_BRANCHE)))
        emit({"id": k, "durchgelassen": ok, "whisper_ohne_pruefung": roh, "sec": round(time.time() - t1, 2)})
    print(f"SUMME\t{len(items)} Audios, {tot_audio:.0f} s Audio, zweiter Durchgang {tot_fach:.0f} s "
          f"(Faktor {tot_fach / max(tot_audio, 1):.3f}), {os.cpu_count()} Kerne", flush=True)


def read(path):
    out = {}
    files = glob.glob(os.path.join(path, "*.log")) + glob.glob(os.path.join(path, "*.jsonl"))
    for f in files:
        for ln in open(f, encoding="utf-8", errors="replace"):
            i = ln.find("PCRES\t")
            s = ln[i + 6:] if i >= 0 else (ln if ln.startswith("{") else "")
            try:
                r = json.loads(s)
            except ValueError:
                continue
            out[r["id"]] = r
    return out


def evaluate(a):
    r = read(a.eval)
    if any("offen_max" in x for x in r.values()):
        for thr in (0.62, 0.67, 0.72, 0.78):
            if thr < a.schwelle - 1e-9:
                continue
            print(f"\n=== Schwelle {thr} (nachgebildet) ===")
            evaluate_one(a, {k: (dict(x, nachher=x["vorher"], ohne_nachpruefung=x["vorher"], geprueft=0, verbessert=0)
                                 if x.get("offen_max", 1.0) < thr and "vorher" in x else x) for k, x in r.items()})
    else:
        evaluate_one(a, r)


def evaluate_one(a, r):
    man = [i for i in json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8")) if i["set"] == "pruef"]
    normal = {x["id"]: x for x in json.load(open(os.path.join(a.wav, "normal_manifest.json"), encoding="utf-8"))}
    st = defaultdict(lambda: [0, 0, 0, 0])
    n_items = n_check = n_impr = 0
    for it in man:
        x = r.get(it["id"])
        if not x:
            continue
        n_items += 1
        n_check += x["geprueft"]
        n_impr += x["verbessert"]
        for t in it["terms"]:
            for c in (it["cond"], "gesamt"):
                st[c][0] += bb.found(t, x["vorher"])
                st[c][1] += bb.found(t, x["nachher"])
                st[c][2] += 1
                st[c][3] += bb.found(t, x.get("ohne_nachpruefung") or x["nachher"])
    print(f"Prüfsatz: {n_items} Sätze, Whisper für {n_check}, übernommen {n_impr}")
    for c in ("klar", "laerm", "fern", "gesamt"):
        if st[c][2]:
            print(f"  {c:7} Parakeet+Korrektur {100 * st[c][0] / st[c][2]:5.1f}%  → mit zweitem Durchgang "
                  f"{100 * st[c][1] / st[c][2]:5.1f}%  (ohne akustische Nachprüfung {100 * st[c][3] / st[c][2]:5.1f}%, "
                  f"n={st[c][2]})")
    nn = [r[k] for k in normal if k in r]
    ch = [x for x in nn if x["vorher"] != x["nachher"]]
    ch0 = [x for x in nn if x["vorher"] != (x.get("ohne_nachpruefung") or x["nachher"])]
    words = sum(len(x["vorher"].split()) for x in nn)
    print(f"Normale Sätze: {len(nn)}, Whisper für {sum(x['geprueft'] for x in nn)}, geändert {len(ch)} "
          f"({words} Wörter), ohne akustische Nachprüfung {len(ch0)}; nachgeprüft "
          f"{sum(x.get('nachgeprueft', 0) for x in nn)}")
    for x in ch[:10]:
        print(f"    {x['vorher']}  →  {x['nachher']}")
    sil = [x for k, x in sorted(r.items()) if k.startswith("still-")]
    print(f"Stille/Rauschen: {len(sil)} Ausschnitte, an Whisper durchgelassen {sum(x['durchgelassen'] for x in sil)}; "
          "ohne Prüfung schriebe Whisper: " + " | ".join(f"{x['id']}: {x['whisper_ohne_pruefung'][:30]}" for x in sil))
    allx = [x for k, x in r.items() if not k.startswith("still-")]
    sec = sum(x["sec"] for x in allx)
    aud = sum(x["audio"] for x in allx)
    chk = sum(x["geprueft"] for x in allx)
    print(f"Zeit: zweiter Durchgang {sec:.0f} s für {aud:.0f} s Audio (Faktor {sec / max(aud, 1):.3f}), "
          f"{sec / max(chk, 1):.2f} s je geprüftem Satz")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav", required=True)
    ap.add_argument("--models")
    ap.add_argument("--shard", default="0/1")
    ap.add_argument("--normal-every", type=int, default=1)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--out", default="pcres.jsonl")
    ap.add_argument("--eval")
    ap.add_argument("--schwelle", type=float, default=fz.SCHWELLE,
                    help="Schwelle für offene Stellen beim Messen (Auswertung kann höhere nachbilden)")
    a = ap.parse_args()
    fz.SCHWELLE = a.schwelle
    return evaluate(a) if a.eval else run(a)


if __name__ == "__main__":
    main()
