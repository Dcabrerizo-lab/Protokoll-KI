#!/usr/bin/env python3
"""Messung Whisper (faster-whisper/CTranslate2, int8) auf dem Fachbegriff-Prüfsatz, normalen Sätzen und Stille,
ohne und mit Kontext-Prompt (initial prompt):
  none     kein Prompt
  branche  feste Liste der Branchenbegriffe (so viele wie in den Prompt passen, Reihenfolge des Wortschatzes)
  kand     Kandidaten aus dem Parakeet-Ergebnis desselben Ausschnitts (fach_kandidaten.prompt)
Ergebnis je Audio als Zeilen „RES\t{json}“ im Log und in --out (id, text, parakeet, prompt, sec).

Aufruf: python3 fach_whisper.py --wav <dir> --model <ct2-dir|name> --prompt kand --parakeet <dir>
        [--shard 0/5] [--normal-every 5] [--out res.jsonl] [--beam 1]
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
import branchen_bench as bb  # noqa: E402
import fach_kandidaten as fk  # noqa: E402
from pkpc.audio import gain  # noqa: E402

NORMAL_BRANCHE = "SOZIAL"   # normale Sätze: Prompt aus dem größten Wortschatz


def static_prompt(branche, max_chars=600):
    out = []
    for t in bb.domain_terms(branche):
        if len(", ".join(out + [t])) > max_chars:
            break
        out.append(t)
    return ", ".join(out) + "."


def silence_clips():
    """Stille und Rauschen ohne Sprache (je 20 s) für den Halluzinationstest."""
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
        hum = 0.003 * np.sin(2 * np.pi * 50 * t) + 0.001 * rng.standard_normal(n)
        clips[f"still-brummen-{i}"] = hum.astype(np.float32)
    return clips


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wav", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--prompt", default="none", choices=["none", "branche", "kand"])
    ap.add_argument("--parakeet")
    ap.add_argument("--shard", default="0/1")
    ap.add_argument("--normal-every", type=int, default=5)
    ap.add_argument("--beam", type=int, default=1)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--out", default="res.jsonl")
    a = ap.parse_args()
    from faster_whisper import WhisperModel
    si, sn = map(int, a.shard.split("/"))
    items = [i for i in json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8")) if i["set"] == "pruef"]
    nm = os.path.join(a.wav, "normal_manifest.json")
    if os.path.exists(nm):
        items += json.load(open(nm, encoding="utf-8"))[::a.normal_every]
    items = items[si::sn]
    clips = {k: v for j, (k, v) in enumerate(sorted(silence_clips().items())) if j % sn == si}
    model = WhisperModel(a.model, device="cpu", compute_type="int8", cpu_threads=a.threads)
    rec = None
    if a.parakeet:
        import fach_asr
        rec = fach_asr.recognizer(a.parakeet)
    out = open(a.out, "w", encoding="utf-8")
    t_all = audio_all = 0.0

    def run(x, prompt):
        t0 = time.time()
        segs, _ = model.transcribe(x, language="de", beam_size=a.beam, initial_prompt=prompt or None,
                                   condition_on_previous_text=False, vad_filter=False, without_timestamps=True)
        text = " ".join(s.text.strip() for s in segs).strip()
        return text, time.time() - t0

    for it in items:
        x, _ = sf.read(os.path.join(a.wav, it["id"] + ".wav"), dtype="float32")
        x = (x * gain(x)).astype(np.float32)
        branche = it.get("branche", NORMAL_BRANCHE)
        para = ""
        if rec is not None:
            import fach_asr
            para = fach_asr.recognize(rec, x)
        prompt = ""
        if a.prompt == "branche":
            prompt = static_prompt(branche)
        elif a.prompt == "kand":
            prompt = fk.prompt(para, bb.domain_terms(branche))
        text, sec = run(x, prompt)
        t_all += sec
        audio_all += len(x) / 16000
        r = {"id": it["id"], "text": text, "parakeet": para, "prompt": prompt, "sec": round(sec, 2)}
        print("RES\t" + json.dumps(r, ensure_ascii=False), flush=True)
        out.write(json.dumps(r, ensure_ascii=False) + "\n")
    for k, x in clips.items():
        x = (x * gain(x)).astype(np.float32)
        for vad in (False, True):
            t0 = time.time()
            segs, _ = model.transcribe(x, language="de", beam_size=a.beam, condition_on_previous_text=False,
                                       vad_filter=vad, without_timestamps=True,
                                       initial_prompt=static_prompt(NORMAL_BRANCHE) if a.prompt != "none" else None)
            text = " ".join(s.text.strip() for s in segs).strip()
            para = fach_asr_text(rec, x) if (rec is not None and not vad) else ""
            r = {"id": f"{k}{'-vad' if vad else ''}", "text": text, "parakeet": para, "prompt": "", "sec": round(time.time() - t0, 2)}
            print("RES\t" + json.dumps(r, ensure_ascii=False), flush=True)
            out.write(json.dumps(r, ensure_ascii=False) + "\n")
    print(f"SUMME\t{len(items)} Audios, {audio_all:.0f} s Audio, Whisper {t_all:.0f} s (Faktor {t_all / max(audio_all, 1):.2f})")


def fach_asr_text(rec, x):
    import fach_asr
    return fach_asr.recognize(rec, x)


if __name__ == "__main__":
    main()
