#!/usr/bin/env python3
"""Kandidaten-Fachbegriffe für einen erkannten Satz: Begriffe des Branchen-Wortschatzes, deren Schreibweise
oder Klang einem Fenster aus 1–4 Wörtern ähnelt (auch schon richtig geschriebene). Grundlage für
  - den Kontext-Prompt eines zweiten Erkennungsdurchgangs (Whisper mit initial prompt) und
  - die gezielte Korrektur mit dem Sprachmodell (Auswahl „unverändert“ oder ein Kandidat).
Nur Messwerkzeug (scripts/bench), nicht Teil der App.
"""
import os
import re
import sys

from rapidfuzz.distance import Indel

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))
from pkpc.fachkorrektur import key  # noqa: E402
from pkpc.vocabulary import cologne_phonetic  # noqa: E402

WORD = re.compile(r"[\wÄÖÜäöüß]+(?:-[\wÄÖÜäöüß]+)*")


def _sim(a, b):
    return 1.0 - Indel.normalized_distance(a, b)


def windows(text, kmax=4):
    toks = list(WORD.finditer(text))
    for i in range(len(toks)):
        for k in range(1, min(kmax, len(toks) - i) + 1):
            yield toks[i].start(), toks[i + k - 1].end(), text[toks[i].start():toks[i + k - 1].end()]


def _prep(domain):
    out = []
    for t in domain:
        k = key(t)
        if k:
            out.append((t, k, cologne_phonetic(t)))
    return out


_CACHE = {}
STOP = {"und", "oder", "aber", "die", "der", "das", "den", "dem", "des", "ein", "eine", "einen", "einem",
        "einer", "ist", "sind", "war", "wir", "sie", "ich", "es", "er", "zu", "in", "im", "an", "am", "auf",
        "mit", "von", "vor", "für", "um", "so", "wie", "wenn", "dass", "nicht", "auch", "noch", "nur", "uns",
        "sich", "hat", "haben", "wird", "werden", "kann", "muss", "müssen", "jetzt", "durch", "über", "bei"}


def candidates(text, domain, top=8, min_score=0.62, strict=False):
    """[(Begriff, Score, (start, ende, Fenstertext))] absteigend; je Begriff das beste Fenster."""
    k = tuple(domain)
    terms = _CACHE.get(k)
    if terms is None:
        terms = _CACHE[k] = _prep(k)
    wins = []
    for s, e, w in windows(text):
        kw = key(w)
        if kw:
            wins.append((s, e, w, kw, cologne_phonetic(w)))
    best = {}
    for t, kt, ct in terms:
        short = len(kt) <= 5
        for s, e, w, kw, cw in wins:
            if abs(len(kw) - len(kt)) > max(3, len(kt) // 2):
                continue
            if strict and (len(kw) < 4 or w.lower() in STOP or w.split()[0].lower() in STOP
                           or w.split()[-1].lower() in STOP):
                continue
            sc = _sim(kw, kt)
            if ct and cw and (not strict or (len(kt) >= 7 and len(ct) >= 4 and sc >= 0.6)):
                sc = max(sc, 0.95 * _sim(cw, ct))
            if short:
                sc -= 0.1   # Abkürzungen: nur sehr nahe Fenster
            if strict and len(kw) < len(kt) and (kt.endswith(kw) or kt.startswith(kw)) and " " not in w:
                sc -= 0.1   # Teil eines Kompositums ("Beratung" in Fallberatung) ist meist richtig
            if sc >= min_score and (t not in best or sc > best[t][0]):
                best[t] = (sc, (s, e, w))
    ranked = sorted(best.items(), key=lambda x: -x[1][0])[:top]
    return [(t, sc, win) for t, (sc, win) in ranked]


def prompt(text, domain, top=12, max_chars=600):
    """Kontext-Prompt aus Kandidaten (für Whisper), Komma-Liste."""
    terms = [t for t, _, _ in candidates(text, domain, top=top)]
    out = []
    for t in terms:
        if len(", ".join(out + [t])) > max_chars:
            break
        out.append(t)
    return ", ".join(out) + "." if out else ""
