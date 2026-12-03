#!/usr/bin/env python3
"""Golden-Dateien für die akustische Fachbegriff-Nachprüfung der Handy-App (Kotlin gegen Python-Referenz).

Schreibt nach app/src/test/resources/fach_handy/:
  mel.json        Log-Mel (faster-whisper FeatureExtractor, wie fach_rescore.py) eines festen Signals,
                  80 und 128 Bänder, kurzes und volles Fenster (Ausschnitte)
  tokens.txt      Teil-Wortschatz von Whisper (alle Einträge, die das Zerlegen der Testtexte berührt;
                  damit zerlegt er genau wie der volle Wortschatz)
  tokenizer.json  Texte und Token-IDs (tiktoken mit dem Muster aus fach_rescore.py)
  stellen.json    Sätze, Branche und offene Stellen (fach_llm.groups mit Suche 0,62 und 8 Kandidaten,
                  wie die Messung items62)
  prompts.json    Kontext-Prompt je Satz (pkpc.fach_zweitdurchgang.prompt, wie am PC) für die Sätze aus
                  stellen.json

Aufruf: python3 fach_handy_golden.py --tokens <small-tokens.txt> --items <items62.json>
        python3 fach_handy_golden.py --prompts   (nur prompts.json aus der vorhandenen stellen.json)
"""
import argparse
import base64
import json
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))
OUT = os.path.join(HERE, "..", "..", "app", "src", "test", "resources", "fach_handy")

TEXTS_EXTRA = [
    "Die eAU wird jetzt direkt über den TI-Konnektor verschickt, das E-Rezept auch.",
    "Nach § 37 SGB V gibt's häusliche Krankenpflege – 3 Mal täglich, ab 1.12.2026.",
    "Straße, Größe, Äpfel, Öl, Übergabe: ÄÖÜ äöü ß.",
    "  zwei  Leerzeichen\nund Zeilenumbruch\tTab ",
    "Café naïve résumé Ñandú – „Anführungszeichen“ und ‚einfache‘ … Ellipse!",
    "Wir haben's, ihr habt's, sie'll – 'Apostrophe' am Rand '",
    "Kosten: 1.250,50 € (netto) bzw. 99 % — 2×3=6; e-mail@beispiel.de #Tag",
    "",
]


def mel_golden():
    from faster_whisper.feature_extractor import FeatureExtractor
    rng = np.random.default_rng(7)
    n = 8000   # 0,5 s
    t = np.arange(n) / 16000
    x = (0.3 * np.sin(2 * np.pi * 220 * t) + 0.2 * np.sin(2 * np.pi * 1870 * t) * (t > 0.2)
         + 0.05 * rng.standard_normal(n))
    pcm = np.clip(np.round(x * 12000), -32768, 32767).astype(np.int16)
    xf = pcm.astype(np.float32) / 32768
    out = {"pcm16": pcm.tolist(), "cases": []}
    for n_mels in (80, 128):
        fe = FeatureExtractor(feature_size=n_mels)
        full = fe(xf, padding=480000 - len(xf))
        frames = min(3000, (len(xf) // 160 + 100) // 2 * 2)
        short = full[:, :frames]
        filt = fe.mel_filters
        out["cases"].append({
            "n_mels": n_mels, "frames": frames,
            "short_first20": np.round(short[:, :20], 6).tolist(),
            "short_last10": np.round(short[:, -10:], 6).tolist(),
            "full_frames_2990_3000": np.round(full[:, 2990:3000], 6).tolist(),
            "short_sum": float(short.astype(np.float64).sum()),
            "filter_row_sums": [float(r) for r in filt.astype(np.float64).sum(axis=1)],
        })
    return out


def tokenizer_golden(tokens_file, texts):
    import fach_rescore
    import tiktoken
    ranks = {}
    for ln in open(tokens_file, encoding="utf-8"):
        p = ln.split()
        if len(p) == 2:
            ranks[base64.b64decode(p[0])] = int(p[1])
    tok = tiktoken.Encoding(name="whisper", pat_str=fach_rescore.PAT, mergeable_ranks=ranks, special_tokens={})
    import regex
    pat = regex.compile(fach_rescore.PAT)
    used = {bytes([b]) for b in range(256)}

    def bpe(piece):
        # wie tiktoken: ganze Stücke direkt, sonst Paare mit kleinstem Rang verbinden; alle berührten Einträge merken
        if piece in ranks:
            used.add(piece)
            return
        parts = [bytes([b]) for b in piece]
        while len(parts) > 1:
            best, idx = None, -1
            for i in range(len(parts) - 1):
                r = ranks.get(parts[i] + parts[i + 1])
                if r is not None:
                    used.add(parts[i] + parts[i + 1])
                    if best is None or r < best:
                        best, idx = r, i
            if idx < 0:
                break
            parts[idx:idx + 2] = [parts[idx] + parts[idx + 1]]

    cases = []
    for t in texts:
        for m in pat.finditer(t):
            bpe(m.group(0).encode("utf-8"))
        cases.append({"text": t, "ids": tok.encode(t)})
    sub = sorted(((k, v) for k, v in ranks.items() if k in used), key=lambda kv: kv[1])
    with open(os.path.join(OUT, "tokens.txt"), "w", encoding="utf-8") as f:
        for k, v in sub:
            f.write(f"{base64.b64encode(k).decode()} {v}\n")
    return {"cases": cases, "vocab": len(sub)}


def stellen_golden(items):
    import branchen_bench as bb
    import fach_llm
    out = []
    for it in items:
        dom = bb.domain_terms(it["branche"])
        g = fach_llm.groups(it["text"], dom, thr=0.62, top=8)
        out.append({"branche": it["branche"], "text": it["text"], "groups": g})
    return out


def prompts_golden():
    import branchen_bench as bb
    from pkpc import fach_zweitdurchgang as fz
    cases = json.load(open(os.path.join(OUT, "stellen.json"), encoding="utf-8"))
    out = []
    for c in cases:
        out.append({"branche": c["branche"], "text": c["text"],
                    "prompt": fz.prompt(c["text"], bb.domain_terms(c["branche"]))})
    for b, t in (("SOZIAL", "Die Hilfe Plan Konferenz ist morgen, das Job Zentrum lädt ein."),
                 ("PFLEGE", "die die der und"), ("RECHT", "")):
        out.append({"branche": b, "text": t, "prompt": fz.prompt(t, bb.domain_terms(b))})
    json.dump(out, open(os.path.join(OUT, "prompts.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    print("prompts.json", len(out))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tokens")
    ap.add_argument("--items")
    ap.add_argument("--n", type=int, default=300)
    ap.add_argument("--prompts", action="store_true")
    a = ap.parse_args()
    os.makedirs(OUT, exist_ok=True)
    if a.prompts:
        return prompts_golden()
    items = [x for x in json.load(open(a.items, encoding="utf-8")) if x["kind"] in ("pruef", "normal")]
    # gleichmäßig über den Prüfsatz verteilt, Sätze mit Stellen bevorzugt
    with_g = [x for x in items if x["groups"]]
    without = [x for x in items if not x["groups"]]
    pick = with_g[::max(1, len(with_g) // (a.n * 3 // 4))][:a.n * 3 // 4] + without[::max(1, len(without) // (a.n // 4))][:a.n // 4]
    json.dump(mel_golden(), open(os.path.join(OUT, "mel.json"), "w"), separators=(",", ":"))
    texts = TEXTS_EXTRA + [x["text"] for x in pick]
    texts += [" " + t.strip() for t in texts]   # wie beim Bewerten: führendes Leerzeichen
    json.dump(tokenizer_golden(a.tokens, texts), open(os.path.join(OUT, "tokenizer.json"), "w", encoding="utf-8"),
              ensure_ascii=False, separators=(",", ":"))
    json.dump(stellen_golden(pick), open(os.path.join(OUT, "stellen.json"), "w", encoding="utf-8"),
              ensure_ascii=False, indent=0)
    prompts_golden()
    for f in sorted(os.listdir(OUT)):
        print(f, os.path.getsize(os.path.join(OUT, f)))


if __name__ == "__main__":
    main()
