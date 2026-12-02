#!/usr/bin/env python3
"""Erzeugt die Schutzliste des Branchen-Wortschatzes (GESCHUETZT in engine/Branchenwortschatz.kt
und pc/pkpc/branchen.py).

Geschützt wird jedes häufige deutsche Wort (Wortfrequenzliste wordfreq, Zipf >= --zipf), das die
Schreibkorrektur (vocabulary.correct oder der zweite Schritt fachkorrektur.correct) sonst durch einen
Branchenbegriff ersetzen würde, obwohl es selbst richtig ist
(z. B. "verletzung" → "Versetzung", "beschuss" → "Beschluss"). Die Korrektur-Logik ist die der
PC-Version (pc/pkpc/vocabulary.py, Port von Vocabulary.kt).

Aufruf:  pip install wordfreq rapidfuzz
         python3 scripts/bench/branchen_schutz.py [--zipf 1.5] [--schreiben]
Ohne --schreiben wird die Liste nur ausgegeben.
"""
import argparse
import re
import sys
from pathlib import Path

from rapidfuzz import process
from rapidfuzz.distance import Levenshtein
from wordfreq import top_n_list, zipf_frequency

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pc"))
from pkpc import branchen, fachkorrektur as fk, vocabulary as v  # noqa: E402

KT = ROOT / "app/src/main/java/de/protokollki/engine/Branchenwortschatz.kt"
PY = ROOT / "pc/pkpc/branchen.py"


def all_terms() -> list[str]:
    out = []
    for b in branchen.BRANCHEN:
        out += branchen.terms(b, list(branchen.UNTERBEREICHE))
    return v.clean_terms(out)


def protected(zipf: float) -> list[str]:
    branchen.protected_norms.cache_clear()
    real = branchen.protected_norms
    branchen.protected_norms = lambda: frozenset()   # ohne Schutzliste prüfen
    try:
        words = [w for w in top_n_list("de", 400000) if zipf_frequency(w, "de") >= zipf and v.WORD.fullmatch(w)]
        norms = sorted({v.norm(w) for w in words})
        entries = [e for e in v._entries(all_terms(), True) if e.words == 1]
        known = {e.norm for e in v._entries(all_terms(), True)}
        forms = {x for e in v._entries(all_terms(), True) for x in v._stems(v.flat(e.norm))}
        hits = set()
        for e in entries:
            for cand, dist, _ in process.extract(e.norm, norms, scorer=Levenshtein.distance,
                                                 score_cutoff=4, limit=None):
                if cand == e.norm:
                    continue
                s = v._Span(cand, 0, len(cand), [cand])
                if v._match(s, e, known, forms) != v.NO:
                    hits.add(cand)
        # zweiter Schritt (fachkorrektur): jedes Wort, das er allein ändern würde
        terms = all_terms()
        for w in words:
            if fk.correct(w, terms) != w:
                hits.add(v.norm(w))
        return sorted(hits - {v.norm(t) for t in terms})   # Begriffe selbst nie
    finally:
        branchen.protected_norms = real


def write(block: list[str]) -> None:
    body = "\n".join(block)
    for p in (KT, PY):
        s = p.read_text("utf-8")
        pat = r'(GESCHUETZT = """\n)(.*?)(""")'
        s2 = re.sub(pat, lambda m: m.group(1) + (body + "\n" if body else "") + m.group(3), s, count=1, flags=re.S)
        assert s2 != s or body in s, p
        p.write_text(s2, "utf-8")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--zipf", type=float, default=1.5)
    ap.add_argument("--schreiben", action="store_true")
    a = ap.parse_args()
    words = protected(a.zipf)
    print(f"{len(words)} geschützte Wörter", file=sys.stderr)
    if a.schreiben:
        write(words)
    else:
        print("\n".join(words))


if __name__ == "__main__":
    main()
