#!/usr/bin/env python3
"""Spracherkennung weiterer Besprechungssprachen auf den Testaufnahmen (scripts/e2e/scenarios/scenarios_ml.py):
Wortfehler und Rechenzeit je Sprache und Modell, dazu die automatische Spracherkennung.

Modi (Dateipräfixe wie im Modellkatalog):
  parakeet     Grundausstattung (25 europäische Sprachen)
  small        Sprachpaket (= Paket „Fachbegriffe genauer“), Sprache vorgegeben; bei "auto" selbst erkannt
  small-auto   Spracherkennung des Sprachpakets auf den ersten 30 s (Fehlerkennungen statt Wortfehlern)
  mix          Sprachwechsel: Sprache je Beitrag erkennen, dann Grundausstattung oder Sprachpaket (wie die App)
  turbo        großes mehrsprachiges Modell des PC-Programms, Sprache vorgegeben

Je Sprecherbeitrag ein Abschnitt (wie die App mit Sprechererkennung), Pegelangleich wie in der App. Wortfehler je
Beitrag gezählt (Chinesisch: Zeichenfehler). Aufnahmen mit Sprachwechsel tragen die Sprache je Zeile ("lang").

Aufruf: pip install sherpa-onnx==2.0.3 soundfile numpy
        python3 sprachen_bench.py --models <dir mit parakeet-*, small-*, turbo-*> <dir mit Szenario-WAV+JSON>
"""
import argparse
import glob
import json
import os
import re
import time

import numpy as np
import sherpa_onnx
import soundfile as sf

SR = 16000
# Sprachen der Grundausstattung (Rest braucht das Sprachpaket)
BASE_LANGS = {"bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt", "mt", "pl",
              "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk"}
# Zahl 18, die als Ziffern geschrieben werden kann, wie in der Referenz ausgeschrieben
EIGHTEEN = {"tr": "on sekiz", "pl": "osiemnastego", "ru": "восемнадцатого", "uk": "вісімнадцятого",
            "ar": "الثامن عشر", "fr": "dix-huit", "es": "dieciocho", "it": "diciotto", "nl": "achttien",
            "pt": "dezoito", "cs": "osmnáctého", "sk": "osemnásteho", "sl": "osemnajstega", "ro": "optsprezece",
            "hu": "tizennyolcadikán", "el": "δεκαοκτώ", "sv": "artonde", "da": "attende", "fi": "kahdeksastoista",
            "lv": "astoņpadsmitajā", "hr": "osamnaestog", "fa": "هجدهم", "vi": "mười tám", "ka": "თვრამეტ",
            "sw": "kumi na nane", "hi": "अठारह", "id": "delapan belas", "zh": "十八", "kk": "он сегізінші",
            "ne": "अठार"}


def norm(text, lang):
    t = text
    if lang in EIGHTEEN:
        t = re.sub(r"(?<!\d)18(?!\d)\.?(?:-?(?:го|ого|ти|та|ში|de|da|te|ta|inci|ncı|th|ján|án|e|a))?", EIGHTEEN[lang], t)
    if lang == "zh":
        t = t.replace("12", "十二").replace("2", "二")
        return [c for c in t if re.match(r"\w", c)]
    t = t.replace("İ", "i").replace("I", "ı") if lang == "tr" else t
    t = t.lower().replace("’", "'").replace("ё", "е")
    if lang in ("ar", "fa"):   # Diakritika, Alif-, Ya- und Kaf-Formen, Ta marbuta, Halbleerzeichen vereinheitlichen
        t = re.sub(r"[ً-ْـ]", "", t)
        t = re.sub(r"[إأآ]", "ا", t).replace("ة", "ه").replace("ى", "ي").replace("ی", "ي").replace("ک", "ك")
        t = t.replace("‌", "")
    if lang in ("hi", "ne"):   # Nukta und Satzzeichen
        t = t.replace("़", "").replace("।", " ")
    t = re.sub(r"[-–]", " ", t)
    return re.sub(r"[^\w' ]", " ", t).split()


def wer(ref, hyp):
    d = list(range(len(hyp) + 1))
    for i in range(1, len(ref) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(hyp) + 1):
            cur = min(d[j] + 1, d[j - 1] + 1, prev + (ref[i - 1] != hyp[j - 1]))
            prev, d[j] = d[j], cur
    return d[len(hyp)], len(ref)


def gain(x):
    peak = float(np.percentile(np.abs(x), 99.9)) or 1e-6
    return float(min(20.0, max(1.0, 0.5 / peak)))


def parakeet(m):
    return sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=f"{m}/parakeet-encoder.int8.onnx", decoder=f"{m}/parakeet-decoder.int8.onnx",
        joiner=f"{m}/parakeet-joiner.int8.onnx", tokens=f"{m}/parakeet-tokens.txt",
        num_threads=4, model_type="nemo_transducer")


def whisper(m, prefix, lang):
    return sherpa_onnx.OfflineRecognizer.from_whisper(
        encoder=f"{m}/{prefix}-encoder.int8.onnx", decoder=f"{m}/{prefix}-decoder.int8.onnx",
        tokens=f"{m}/{prefix}-tokens.txt", language=lang, task="transcribe", num_threads=4, tail_paddings=1000)


def lang_id(m, prefix):
    cfg = sherpa_onnx.SpokenLanguageIdentificationConfig(
        whisper=sherpa_onnx.SpokenLanguageIdentificationWhisperConfig(
            encoder=f"{m}/{prefix}-encoder.int8.onnx", decoder=f"{m}/{prefix}-decoder.int8.onnx"),
        num_threads=4)
    return sherpa_onnx.SpokenLanguageIdentification(cfg)


def decode(rec, x):
    s = rec.create_stream()
    # sonst Abbruch nach 6 Token je Sekunde (Arabisch, Kyrillisch und viele andere brauchen mehr Token je Wort)
    if hasattr(s, "set_option"):
        s.set_option("max_tokens_per_second", "20")
    s.accept_waveform(SR, x)
    rec.decode_stream(s)
    return s.result.text


def identify(lid, x):
    s = lid.create_stream()
    s.accept_waveform(SR, x[: SR * 30])
    return lid.compute(s)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--models", required=True)
    ap.add_argument("--nur", default="parakeet,small,small-auto,mix,turbo")
    ap.add_argument("--szenarien", default="", help="nur diese (kommagetrennt)")
    ap.add_argument("dir")
    a = ap.parse_args()
    want = a.nur.split(",")
    only = set(filter(None, a.szenarien.split(",")))
    files = sorted(f for f in glob.glob(f"{a.dir}/*.json") if os.path.exists(f[:-5] + ".wav")
                   and (not only or os.path.basename(f)[:-5] in only))
    rows = []
    pk = parakeet(a.models) if {"parakeet", "mix"} & set(want) else None
    lid = lang_id(a.models, "small") if {"small-auto", "mix"} & set(want) else None
    small_by_lang = {}
    for f in files:
        meta = json.load(open(f))
        lang = meta.get("language", "de")
        x, sr = sf.read(f[:-5] + ".wav", dtype="float32")
        x = x * gain(x)
        dur = len(x) / SR
        refs = [(r["text"], r.get("lang", lang)) for r in meta["ref"]]
        pieces = [x[int(r["start"] * SR):int(r["end"] * SR) + SR // 5] for r in meta["ref"]]
        for model in want:
            t0 = time.time()
            extra = ""
            if model == "parakeet":
                hyps = [decode(pk, p) for p in pieces]
            elif model in ("small", "turbo"):
                rec = whisper(a.models, model, "" if lang == "auto" else lang)
                t0 = time.time()
                hyps = [decode(rec, p) for p in pieces]
            elif model == "mix":
                hyps, found = [], []
                for p in pieces:
                    got = identify(lid, p)
                    found.append(got)
                    if got in BASE_LANGS:
                        hyps.append(decode(pk, p))
                    else:
                        if got not in small_by_lang:
                            small_by_lang[got] = whisper(a.models, "small", got)
                        hyps.append(decode(small_by_lang[got], p))
                wrong = sum(g != rl for g, (_, rl) in zip(found, refs))
                extra = f"  Sprache je Beitrag: {','.join(found)} ({wrong} falsch)"
            else:
                if lang == "auto":
                    continue
                # Spracherkennung auf den ersten Beiträgen (bis 30 s), wie die App bei „automatisch“
                found = identify(lid, np.concatenate(pieces))
                secs = time.time() - t0
                print(f"{meta['scenario']:20s} {model:10s} erkannt: {found} in {secs:.1f} s")
                rows.append((meta["scenario"], lang, model, 0 if found == lang else 1, 1, secs, dur))
                continue
            secs = time.time() - t0
            e = n = 0
            for (rt, rl), h in zip(refs, hyps):
                de, dn = wer(norm(rt, rl), norm(h, rl))
                e, n = e + de, n + dn
            rows.append((meta["scenario"], lang, model, e, n, secs, dur))
            print(f"{meta['scenario']:20s} {model:10s} WER {100 * e / n:5.1f} %  RTF {secs / dur:.2f}{extra}")
            print(f"    {' | '.join(hyps)}")
    print("\nZusammenfassung (Wortfehler % bzw. Fehlerkennungen bei small-auto, Echtzeitfaktor in Klammern):")
    langs = sorted({r[1] for r in rows})
    print(f"{'Sprache':8s}" + "".join(f"{m:>16s}" for m in want))
    for lang in langs:
        line = [f"{lang:8s}"]
        for model in want:
            sel = [r for r in rows if r[1] == lang and r[2] == model]
            if sel:
                e, n = sum(r[3] for r in sel), sum(r[4] for r in sel)
                rtf = sum(r[5] for r in sel) / sum(r[6] for r in sel)
                line.append(f"{100 * e / n:8.1f} ({rtf:4.2f})")
            else:
                line.append(f"{'–':>16s}")
        print("".join(line))


if __name__ == "__main__":
    main()
