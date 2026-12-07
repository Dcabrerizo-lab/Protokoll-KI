"""Zweiter Erkennungsdurchgang für Fachbegriffe (nur PC, optionales Modellpaket „Fachbegriffe genauer“).

Ablauf wie gemessen (scripts/bench/fach_kandidaten.py, fach_whisper.py, fach_auswertung.py):
  1. Parakeet erkennt alles; jeder Satz wird wie bisher korrigiert (vocabulary.correct).
  2. Nur Sätze mit „offenen“ Kandidaten – ein Fenster aus 1–4 Wörtern ähnelt einem Branchenbegriff
     (Ähnlichkeit ≥ SCHWELLE), der Begriff steht aber nicht genau so da – gehen ein zweites Mal durch
     Whisper, mit einem Kontext-Prompt aus den Kandidaten-Branchenbegriffe des Parakeet-Satzes.
     Whisper hört dabei den ganzen Abschnitt zusammenhängender Sätze (bis 12 s, wie die Ausschnitte der
     Messung); die Ausgabe wird per Wortabgleich den einzelnen Sätzen zugeordnet.
  3. Der Whisper-Satz (ebenfalls korrigiert) ersetzt den Parakeet-Satz nur, wenn er mehr Branchenbegriffe
     exakt enthält (bei Gleichstand nur, wenn er einen Begriff zu einem längeren erweitert). Sonst bleibt
     alles wie bisher.
Messung (CI, 4 Kerne, Prüfsatz 2970 Begriffe, scripts/bench/fach_pc_mess.py): klar 88,9 → 97,1 %,
Lärm 83,2 → 95,6 %, 0 von 240 normalen Sätzen geändert, Stille nie an Whisper.
Zusätzlich gehen Sätze mit englischen Ausrutschern von Parakeet an Whisper ([englisch], [waehle_drift]).
Vor Whisper prüfen Pegel und Sprachaktivität (VAD) den Ausschnitt, damit Whisper bei Stille oder
Rauschen nichts erfindet. Die Handy-App hat diesen Schritt nicht (zu langsam auf dem Handy); die
Paritätstests (test_parity.py) betreffen ihn deshalb nicht.
"""
from __future__ import annotations

import difflib
import logging
import re
import time
from dataclasses import dataclass, field
from typing import Callable, Protocol

import numpy as np

from . import vocabulary as v
from .fachkorrektur import key
from .model import Segment

log = logging.getLogger(__name__)

RATE = 16000
SCHWELLE = 0.72        # offene Stelle: Kandidat mindestens so ähnlich (fach_llm.THR in der Messung)
OFFEN_TOP = 6
PROMPT_TOP = 12        # Kandidaten im Prompt (höchstens; Mindestähnlichkeit PROMPT_MIN)
PROMPT_MIN = 0.62
PROMPT_ZEICHEN = 600
RAND_VOR = 0.25        # Sekunden Audio vor dem ersten und nach dem letzten Wort des Satzes
RAND_NACH = 0.35
MAX_SATZ = 28.0        # längere Sätze passen nicht in ein Whisper-Fenster (30 s)
MAX_ABSCHNITT = 12.0   # Sätze ohne längere Pause bis zu dieser Länge gemeinsam an Whisper
MAX_PAUSE = 1.0
MIN_PEGEL_DB = -55.0   # leiser Ausschnitt (RMS der lauteren Hälfte) gilt als Stille
MIN_SPRACHE = 0.25     # Anteil Sprache laut VAD, darunter kein zweiter Durchgang
# Akustische Nachprüfung danach (wie die Handy-App, FachStellen.kt): verbliebene offene Stellen per
# Teacher Forcing auf demselben Ausschnitt bewerten (Vorschläge als Prompt, Gegenprobe ohne Prompt); ein
# Vorschlag ersetzt nur nach derselben Regel wie in der App.
NACHPRUEFUNG = True
NACH_SUCHE = 0.62
NACH_SCHWELLE = 0.72   # Mindest-Ähnlichkeit eines Vorschlags, der bewertet wird (FachStellen.SCHWELLE)
NACH_ABSTAND = 0.0
NACH_GEWICHT_OHNE = 0.15  # Gegenprobe ohne Prompt (FachStellen.GEWICHT_OHNE)
NACH_HOCH = 0.85          # ab dieser Ähnlichkeit Spielraum NACH_HOCH_ABSTAND (FachStellen.HOCH_AEHNLICH)
NACH_HOCH_ABSTAND = 2.0

_WORD = re.compile(r"[\wÄÖÜäöüß]+(?:-[\wÄÖÜäöüß]+)*")
_STOP = {"und", "oder", "aber", "die", "der", "das", "den", "dem", "des", "ein", "eine", "einen", "einem",
         "einer", "ist", "sind", "war", "wir", "sie", "ich", "es", "er", "zu", "in", "im", "an", "am", "auf",
         "mit", "von", "vor", "für", "um", "so", "wie", "wenn", "dass", "nicht", "auch", "noch", "nur", "uns",
         "sich", "hat", "haben", "wird", "werden", "kann", "muss", "müssen", "jetzt", "durch", "über", "bei"}


# ------------------------------------------------------------------ Kandidaten (Text)

try:
    from rapidfuzz.distance import Indel as _Indel

    def _sim(a: str, b: str) -> float:
        return 1.0 - _Indel.normalized_distance(a, b)
except ImportError:  # pragma: no cover  (rapidfuzz ist im Paket; Rückfall nur für Entwicklungsumgebungen)
    def _sim(a: str, b: str) -> float:
        if not a and not b:
            return 1.0
        prev = [0] * (len(b) + 1)
        for ca in a:
            cur = [0]
            for j, cb in enumerate(b):
                cur.append(prev[j] + 1 if ca == cb else max(prev[j + 1], cur[j]))
            prev = cur
        return 2.0 * prev[-1] / (len(a) + len(b))


def _windows(text: str, kmax: int = 4, teile: bool = False):
    """(start, ende, Fenstertext, Wortzahl); mit teile zusätzlich die Teile von Bindestrich-Wörtern."""
    toks = list(_WORD.finditer(text))
    for i in range(len(toks)):
        for k in range(1, min(kmax, len(toks) - i) + 1):
            yield toks[i].start(), toks[i + k - 1].end(), text[toks[i].start():toks[i + k - 1].end()], k
        if teile and "-" in toks[i].group():
            pos = toks[i].start()
            for part in toks[i].group().split("-"):
                if part:
                    yield pos, pos + len(part), part, 1
                pos += len(part) + 1


_PREP: dict[tuple[str, ...], list[tuple[str, str, str]]] = {}


def _prep(domain: list[str]) -> list[tuple[str, str, str]]:
    k = tuple(domain)
    out = _PREP.get(k)
    if out is None:
        out = [(t, key(t), v.cologne_phonetic(t)) for t in k if key(t)]
        if len(_PREP) > 16:
            _PREP.clear()
        _PREP[k] = out
    return out


# Weitere Kandidaten (streng): Fenster bis Wortzahl des Begriffs + 1, Bindestrich-Teile, Abkürzungen über
# Buchstabennamen („A P V“ → SAPV), Fenster mit Füllwort am Rand nur als Erweiterung eines Kandidaten.
KANDIDATEN_V2 = True
_BUCHSTABE = {"a": "a", "b": "be", "c": "ze", "d": "de", "e": "e", "f": "ef", "g": "ge", "h": "ha", "i": "i",
              "j": "jot", "k": "ka", "l": "el", "m": "em", "n": "en", "o": "o", "p": "pe", "q": "ku", "r": "er",
              "s": "es", "t": "te", "u": "u", "v": "fau", "w": "we", "x": "ix", "y": "ypsilon", "z": "zet"}


def abkuerzung(term: str) -> bool:
    """Abkürzung: höchstens 5 Buchstaben, ein Großbuchstabe nach dem ersten Zeichen (SAPV, VOB, beA)."""
    return len(key(term)) <= 5 and any(c.isupper() for c in term[1:])


def buchstabiert(w: str) -> str:
    """Gesprochene Form: Einzelbuchstaben und Großbuchstaben-Wörter (bis 5) als Buchstabennamen."""
    out = []
    for tok in re.findall(r"[\wÄÖÜäöüß]+", w):
        if len(tok) == 1 or (tok.isupper() and len(tok) <= 5):
            out.append("".join(_BUCHSTABE.get(c, c) for c in key(tok)))
        else:
            out.append(key(tok))
    return "".join(out)


def kandidaten(text: str, domain: list[str], top: int = 8, min_score: float = PROMPT_MIN,
               strict: bool = False) -> list[tuple[str, float, tuple[int, int, str]]]:
    """Branchenbegriffe, deren Schreibweise oder Klang einem Fenster aus 1–4 Wörtern ähnelt (auch schon
    richtig geschriebene): [(Begriff, Ähnlichkeit, (start, ende, Fenstertext))], beste zuerst."""
    v2 = strict and KANDIDATEN_V2
    terms = _prep(domain)
    kmax = max([4] + [len(_WORD.findall(t)) + 1 for t, _, _ in terms]) if v2 else 4
    wins = []
    for s, e, w, n in _windows(text, kmax, teile=v2):
        kw = key(w)
        if kw:
            parts = w.split()
            stop = w.lower() in _STOP or parts[0].lower() in _STOP or parts[-1].lower() in _STOP
            core = None
            if v2 and stop and w.lower() not in _STOP:   # Kern ohne Füllwörter am Rand
                toks = list(_WORD.finditer(w))
                a, b = 0, len(toks)
                while a < b and toks[a].group().lower() in _STOP:
                    a += 1
                while b > a and toks[b - 1].group().lower() in _STOP:
                    b -= 1
                if a < b:
                    core = (s + toks[a].start(), s + toks[b - 1].end())
            wins.append((s, e, w, kw, v.cologne_phonetic(w), n, stop, core, buchstabiert(w) if v2 else ""))
    best: dict[str, tuple[float, tuple[int, int, str]]] = {}
    ext: dict[tuple[str, int, int], tuple[float, tuple[int, int, str]]] = {}
    for t, kt, ct in terms:
        short = len(kt) <= 5
        abk = v2 and abkuerzung(t)
        bt = buchstabiert(t) if abk else ""
        nmax = max(4, len(_WORD.findall(t)) + 1) if v2 else 4
        for s, e, w, kw, cw, n, stop, core, bw in wins:
            if n > nmax:
                continue
            if abk:
                if abs(len(bw) - len(bt)) > max(3, len(bt) // 2) or (strict and stop):
                    continue
                sc = max(_sim(kw, kt), _sim(bw, bt)) - 0.1
                if sc >= min_score and (t not in best or sc > best[t][0]):
                    best[t] = (sc, (s, e, w))
                continue
            if abs(len(kw) - len(kt)) > max(3, len(kt) // 2):
                continue
            if strict and (len(kw) < 4 or (stop and core is None)):
                continue
            sc = _sim(kw, kt)
            if ct and cw and (not strict or (len(kt) >= 7 and len(ct) >= 4 and sc >= 0.6)):
                sc = max(sc, 0.95 * _sim(cw, ct))
            if short:
                sc -= 0.1   # Abkürzungen: nur sehr nahe Fenster
            if strict and len(kw) < len(kt) and (kt.endswith(kw) or kt.startswith(kw)) and " " not in w:
                sc -= 0.1   # Teil eines Kompositums ("Beratung" in Fallberatung) ist meist richtig
            if strict and stop:   # nur als Erweiterung desselben Kandidaten ohne Füllwort am Rand
                k3 = (t, core[0], core[1])
                if k3 not in ext or sc > ext[k3][0]:
                    ext[k3] = (sc, (s, e, w))
                continue
            if sc >= min_score and (t not in best or sc > best[t][0]):
                best[t] = (sc, (s, e, w))
    for t, (sc, (s, e, w)) in list(best.items()):
        x = ext.get((t, s, e))
        if x and x[0] > sc:
            best[t] = x
    ranked = sorted(best.items(), key=lambda x: -x[1][0])[:top]
    return [(t, sc, win) for t, (sc, win) in ranked]


def prompt(text: str, domain: list[str], top: int = PROMPT_TOP, max_chars: int = PROMPT_ZEICHEN) -> str:
    """Kontext-Prompt für Whisper: Kandidaten als Komma-Liste („Begriff, Begriff, Begriff.“)."""
    out: list[str] = []
    for t, _, _ in kandidaten(text, domain, top=top):
        if len(", ".join(out + [t])) > max_chars:
            break
        out.append(t)
    return ", ".join(out) + "." if out else ""


def _same(a: str, b: str) -> bool:
    """Gleiche Schreibweise; Groß-/Kleinschreibung nur am Wortanfang egal."""
    return a == b or (a[1:] == b[1:] and a[:1].lower() == b[:1].lower())


def gefunden(term: str, text: str) -> bool:
    """Fachbegriff exakt im Text. Das letzte Wort (Kern) muss genau stimmen, vorangehende Adjektive
    dürfen gebeugt sein („der besonderen Wohnform“ für „Besondere Wohnform“)."""
    tw = [w.rstrip("-") for w in v.WORD.findall(term)]
    tt = [t.rstrip("-") if not term.endswith("-") else t for t in v.WORD.findall(text)]
    for i in range(len(tt) - len(tw) + 1):
        ok = True
        for j, w in enumerate(tw):
            t = tt[i + j]
            if j == len(tw) - 1 or w == "und":
                ok = _same(t, w)
            else:
                ok = _same(t, w) or bool(v._stems(v.flat(t)) & v._stems(v.flat(w)))
            if not ok:
                break
        if ok and tw:
            return True
    return False


def treffer(text: str, domain: list[str]) -> int:
    """Anzahl der Branchenbegriffe, die exakt im Text stehen."""
    return sum(1 for t in domain if gefunden(t, text))


def offene_stellen(text: str, domain: list[str], schwelle: float | None = None,
                   top: int = OFFEN_TOP) -> list[tuple[str, float, tuple[int, int, str]]]:
    """Kandidaten (streng, ≥ schwelle), deren Begriff noch nicht exakt im (korrigierten) Satz steht."""
    if not domain or not text.strip():
        return []
    schwelle = SCHWELLE if schwelle is None else schwelle
    return [c for c in kandidaten(text, domain, top=top, min_score=schwelle, strict=True)
            if not gefunden(c[0], text)]


@dataclass
class Stelle:
    """Offene Stelle eines Satzes (wie FachStellen.Stelle in der App): Zeichenbereich und Vorschläge."""
    start: int
    end: int
    window: str
    vorschlaege: list[tuple[str, float]]


def stellen(text: str, domain: list[str]) -> list[Stelle]:
    """Offene Stellen für die akustische Nachprüfung, genau wie FachStellen.stellen in der App: Kandidaten
    (streng, Suche NACH_SUCHE, höchstens 8), deren Begriff noch nicht genau so dasteht; überlappende
    Kandidaten bilden eine Stelle mit höchstens 3 Vorschlägen (Ähnlichkeit auf 3 Stellen gerundet)."""
    if not domain or not text.strip():
        return []
    out: list[Stelle] = []
    for t, sc, (s, e, w) in kandidaten(text, domain, top=8, min_score=NACH_SUCHE, strict=True):
        if gefunden(t, text):
            continue
        g = next((g for g in out if s < g.end and e > g.start), None)
        if g is None:
            out.append(Stelle(s, e, w, [(t, round(sc, 3))]))
        elif len(g.vorschlaege) < 3:
            g.vorschlaege.append((t, round(sc, 3)))
    return sorted(out, key=lambda g: g.start)


def einsetzen(text: str, st: list[Stelle], wahl: dict[int, int]) -> str:
    """Gewählte Vorschläge (Stelle → Vorschlag) in den Text einsetzen."""
    out, shift = text, 0
    for i, g in enumerate(st):
        if i in wahl:
            term = g.vorschlaege[wahl[i]][0]
            out = out[:g.start + shift] + term + out[g.end + shift:]
            shift += len(term) - (g.end - g.start)
    return out


def zulaessig(window: str, term: str, neu: str, vorher: list[str]) -> bool:
    """Wie FachStellen.zulaessig: kein im Original richtiger Begriff ([vorher]) geht verloren."""
    return all(gefunden(t, neu) for t in vorher)


def gleiche_schreibung(st: list[Stelle], gi: int, ci: int) -> bool:
    """Vorschlag unterscheidet sich vom Fenster nur in Leerzeichen, Bindestrichen, Punkten oder Groß-/Klein-
    schreibung (gleicher Schlüssel): gewinnt ohne akustische Bewertung (wie FachStellen.gleicheSchreibung)."""
    return key(st[gi].window) == key(st[gi].vorschlaege[ci][0])


def varianten(text: str, st: list[Stelle], domain: list[str] | None = None) -> list[tuple[int, int, str]]:
    """Je Vorschlag ≥ NACH_SCHWELLE eine Variante mit genau dieser einen Ersetzung: (Stelle, Vorschlag, Text);
    mit [domain] nur zulässige (wie FachStellen.varianten)."""
    vorher = [t for t in domain if gefunden(t, text)] if domain else []
    out = []
    for gi, g in enumerate(st):
        for ci, (term, sc) in enumerate(g.vorschlaege):
            if sc < NACH_SCHWELLE:
                continue
            neu = einsetzen(text, st, {gi: ci})
            if domain is None or zulaessig(g.window, term, neu, vorher):
                out.append((gi, ci, neu))
    return out


def nach_prompt(st: list[Stelle]) -> str:
    """Kontext-Prompt der Nachprüfung: alle Vorschläge der offenen Stellen („A, B, C.“), wie FachStellen.prompt."""
    terms = list(dict.fromkeys(t for g in st for t, _ in g.vorschlaege))
    return ", ".join(terms) + "." if terms else ""


def spielraum(st: list[Stelle] | None, gi: int, ci: int) -> float:
    """NACH_HOCH_ABSTAND für Vorschläge ab NACH_HOCH, sonst 0 (wie FachStellen.spielraum)."""
    return NACH_HOCH_ABSTAND if st is not None and st[gi].vorschlaege[ci][1] >= NACH_HOCH else 0.0


def anwaerter(original: float, scores: list[float], vs: list[tuple[int, int, str]] | None = None,
              st: list[Stelle] | None = None) -> list[int]:
    """Varianten, die mit Prompt das Original übertreffen (nur sie brauchen die Gegenprobe ohne Prompt)."""
    return [k for k, s in enumerate(scores)
            if s - original > NACH_ABSTAND - (spielraum(st, vs[k][0], vs[k][1]) if vs else 0.0)]


def entscheide(original: float, vs: list[tuple[int, int, str]], scores: list[float],
               ohne: dict[int, float] | None = None, st: list[Stelle] | None = None) -> dict[int, int]:
    """Je Stelle der Vorschlag mit der höchsten Bewertung, wenn er das Original um mehr als NACH_ABSTAND
    übertrifft und (mit [ohne], Gewinn ohne Prompt je Variante) Gewinn + NACH_GEWICHT_OHNE × Gewinn ohne
    Prompt > 0 ist (wie FachStellen.entscheide). Mit [st]: gleiche Schreibung gewinnt immer (der erste)."""
    best: dict[int, tuple[int, float]] = {}
    for k, ((gi, ci, _), s) in enumerate(zip(vs, scores)):
        if st is not None and gleiche_schreibung(st, gi, ci):
            if gi not in best or best[gi][1] < float("inf"):
                best[gi] = (ci, float("inf"))
            continue
        m = spielraum(st, gi, ci)
        if ohne is not None:
            if k not in ohne or s - original + m + NACH_GEWICHT_OHNE * ohne[k] <= 0:
                continue
        if s - original > NACH_ABSTAND - m and (gi not in best or s > best[gi][1]):
            best[gi] = (ci, s)
    return {gi: ci for gi, (ci, _) in best.items()}


def _norm_words(s: str) -> list[str]:
    return [w.lower() for w in _WORD.findall(s)]


def zuschneiden(whisper: str, vorher: str = "", nachher: str = "") -> str:
    """Wörter am Rand, die Whisper aus dem Nachbarsatz mithört (Audio-Rand), wegschneiden: vorne das Ende
    des vorigen Satzes, hinten der Anfang des nächsten (wortgleich, ohne Groß-/Kleinschreibung)."""
    wt = list(_WORD.finditer(whisper))
    a = [m.group(0).lower() for m in wt]
    start, end = 0, len(whisper)
    nv = _norm_words(nachher)
    for k in range(min(len(a) - 1, len(nv), 6), 0, -1):
        if a[len(a) - k:] == nv[:k]:
            end = wt[len(a) - k - 1].end()
            break
    pv = _norm_words(vorher)
    for k in range(min(len(a) - 1, len(pv), 6), 0, -1):
        if a[:k] == pv[len(pv) - k:]:
            start = wt[k].start()
            break
    out = whisper[start:end].strip(" ,;")
    if end < len(whisper) and out[-1:] not in ".?!":
        out += "."
    return out if out.strip(" .") else whisper


def aufteilen(whisper: str, saetze_text: list[str]) -> list[str]:
    """Whisper-Text eines Abschnitts den Parakeet-Sätzen zuordnen (Wortabgleich): je Satz der passende Teil."""
    if len(saetze_text) == 1:
        return [whisper.strip()]
    wt = list(_WORD.finditer(whisper))
    b = [m.group(0).lower() for m in wt]
    a, starts = [], []
    for s in saetze_text:
        starts.append(len(a))
        a += _norm_words(s)
    if not b:
        return [""] * len(saetze_text)
    ops = difflib.SequenceMatcher(a=a, b=b, autojunk=False).get_opcodes()

    def mapped(k: int) -> int:
        for op, i1, i2, j1, j2 in ops:
            if i1 <= k < i2:
                if op == "equal":
                    return j1 + (k - i1)
                return j1 + round((k - i1) * (j2 - j1) / (i2 - i1)) if op == "replace" else j1
        return len(b)

    cuts = [0] + [mapped(k) for k in starts[1:]] + [len(b)]
    out = []
    for j in range(len(saetze_text)):
        c0, c1 = cuts[j], max(cuts[j], cuts[j + 1])
        if c0 >= len(b) or c1 <= c0:
            out.append("")
            continue
        s0 = wt[c0].start() if c0 > 0 else 0
        s1 = wt[c1].start() if c1 < len(b) else len(whisper)
        out.append(whisper[s0:s1].strip(" ,;"))
    return out


# Parakeet (mehrsprachig, Sprache nicht festlegbar) rutscht bei Hall/leisen Stellen manchmal ins Englische
# („I got for Dienst“, „How 1000 Euro“, „Documentation Software“, „Exactly.“). Solche Sätze gehen ebenfalls an
# Whisper (dort ist Deutsch fest eingestellt). Nur eindeutig englische Wörter, keine Lehnwörter (Team, Software,
# Meeting, okay …) und keine Wörter, die es auch im Deutschen gibt (so, in, an, was, will, man, also, hat …).
ENGLISCH = frozenset("""the to of and for you your i i'm i'll it's got get how what is are were with this
that these those there they them we our my me be been being have has had does did would could should please
thanks thank exactly yes yeah well right because about which who where when why from into just very really
documentation""".split())
_EN_WORT = re.compile(r"[A-Za-z']+")


def englisch(text: str) -> int:
    """Anzahl eindeutig englischer Wörter (für deutsche Besprechungen)."""
    return sum(1 for w in _EN_WORT.findall(text) if w.lower() in ENGLISCH)


_NACH_TITEL = re.compile(r"(?<![^\W\d_])(?:Frau|Herrn?)\s+(?:Dr\.\s+)?([^\W\d_][\w-]*)")


_ANREDE = re.compile(r"(?<![^\W\d_])(?:Frau|Herrn?)\s+(?:Dr\.\s+)?[A-ZÄÖÜ]")


def anrede_fehlt(parakeet: str, whisper: str) -> bool:
    """Whisper lässt eine Anrede weg („…, Frau Lorenz?“ vom Satzanfang): der Name ginge im Transkript verloren."""
    return len(_ANREDE.findall(whisper)) < len(_ANREDE.findall(parakeet))


def titel_begriffe(text: str, domain: list[str]) -> set[str]:
    """Branchenbegriffe direkt nach „Frau/Herr“: dort steht ein Name. Whisper schreibt mit der Begriffsliste im
    Prompt sonst z. B. „Frau GMAV“ statt „Frau Graf“."""
    keys = {key(t) for t in domain}
    return {key(m.group(1)) for m in _NACH_TITEL.finditer(text)} & keys


_KUERZEL = re.compile(r"(?<![^\W\d_])[A-ZÄÖÜ]{2,}(?![^\W\d_])")


def neue_kuerzel(parakeet: str, whisper: str, domain: list[str]) -> set[str]:
    """Abkürzungen, die nur Whisper schreibt und die kein Branchenbegriff sind („Them Sitzung“ → „TM-Sitzung“)."""
    return set(_KUERZEL.findall(whisper)) - set(_KUERZEL.findall(parakeet)) - set(domain)


def waehle_drift(parakeet: str, whisper: str, domain: list[str]) -> tuple[str, bool]:
    """Englisch-Ausrutscher: Whisper gewinnt, wenn es weniger englische Wörter hat und kein Branchenbegriff
    verloren geht (sonst die Regel [waehle])."""
    if whisper.strip() and (titel_begriffe(whisper, domain) - titel_begriffe(parakeet, domain)
                            or anrede_fehlt(parakeet, whisper)):
        return parakeet, False
    if not whisper.strip() or englisch(whisper) >= englisch(parakeet) or neue_kuerzel(parakeet, whisper, domain):
        return waehle(parakeet, whisper, domain)
    tw = {t for t in domain if gefunden(t, whisper)}
    kw = [key(t) for t in tw]
    tp = {t for t in domain if gefunden(t, parakeet)}
    if all(t in tw or any(key(t) in k and key(t) != k for k in kw) for t in tp):
        return whisper, True
    return parakeet, False


def waehle(parakeet: str, whisper: str, domain: list[str]) -> tuple[str, bool]:
    """Auswahlregel: Whisper gewinnt nur mit mehr exakt geschriebenen Branchenbegriffen. Bei Gleichstand
    nur, wenn Whisper jeden Parakeet-Begriff enthält oder zu einem längeren Begriff erweitert
    („Dekubitus Risiko“ → „Dekubitusrisiko“) und dazu einen neuen hat. Beide Texte sind schon korrigiert.
    Ergebnis: (Text, Whisper gewählt)."""
    if not whisper.strip() or titel_begriffe(whisper, domain) - titel_begriffe(parakeet, domain) \
            or anrede_fehlt(parakeet, whisper):
        return parakeet, False
    tp = {t for t in domain if gefunden(t, parakeet)}
    tw = {t for t in domain if gefunden(t, whisper)}
    kw = [key(t) for t in tw]
    # Kein Parakeet-Begriff darf verloren gehen (Whisper schreibt sonst z. B. die Prompt-Liste ab)
    behalten = all(t in tw or any(key(t) in k and key(t) != k for k in kw) for t in tp)
    if behalten and (len(tw) > len(tp) or (len(tw) == len(tp) and tw != tp)):
        return whisper, True
    return parakeet, False


# ------------------------------------------------------------------ Audio-Prüfung

def pegel_db(x: np.ndarray) -> float:
    """Pegel der lauteren Hälfte der 25-ms-Abschnitte in dBFS (wie audio.gain)."""
    frame = 400
    n = len(x) // frame
    if n == 0:
        return -120.0
    rms = np.sqrt((x[:n * frame].astype(np.float64).reshape(n, frame) ** 2).mean(axis=1))
    loud = rms[rms >= np.median(rms)]
    return float(20 * np.log10(max(float(loud.mean()) if len(loud) else 0.0, 1e-6)))


class Vad:
    """Silero-VAD über sherpa-onnx: Anteil Sprache in einem Ausschnitt (0 … 1)."""

    def __init__(self, model: str, threads: int = 1):
        import sherpa_onnx as so
        self._so = so
        self.cfg = so.VadModelConfig(
            silero_vad=so.SileroVadModelConfig(model=model, threshold=0.5, min_silence_duration=0.25,
                                               min_speech_duration=0.15, window_size=512),
            sample_rate=RATE, num_threads=threads)

    def anteil(self, x: np.ndarray) -> float:
        vad = self._so.VoiceActivityDetector(self.cfg, buffer_size_in_seconds=60)
        x = np.asarray(x, dtype=np.float32)
        speech = 0

        def take():
            nonlocal speech
            while not vad.empty():
                speech += len(vad.front.samples)
                vad.pop()

        for i in range(0, len(x), 512):      # in Fensterlänge füttern (am Stück erkennt sherpa nur den Anfang)
            vad.accept_waveform(x[i:i + 512])
            take()
        vad.flush()
        take()
        return speech / max(1, len(x))


def ist_sprache(x: np.ndarray, vad: "Vad | Callable[[np.ndarray], float] | None", gain: float = 1.0) -> bool:
    """Energie- und VAD-Prüfung vor Whisper (Halluzinationen bei Stille/Rauschen vermeiden). Der Pegel zählt
    roh, die VAD hört die angeglichene Fassung ([gain] wie für Whisper): leise Aufnahmen (Handy weit weg) galten
    sonst als Stille und bekamen nie einen zweiten Durchgang (Vergleichsaufnahme „Übergabe leise“: VAD 0–25 %
    roh, 83–98 % angeglichen)."""
    if len(x) < RATE // 4 or pegel_db(x) < MIN_PEGEL_DB:
        return False
    if vad is None:
        return True
    if gain != 1.0:
        x = np.clip(x * gain, -1, 1).astype(np.float32)
    try:
        share = vad.anteil(x) if hasattr(vad, "anteil") else vad(x)
    except Exception as e:  # noqa: BLE001  VAD defekt: nur Energieprüfung
        log.warning("VAD übersprungen: %s", e)
        return True
    return share >= MIN_SPRACHE


# ------------------------------------------------------------------ Durchgang über ein Transkript

class Erkenner(Protocol):
    def transcribe(self, x: np.ndarray, prompt: str = "") -> str: ...


@dataclass
class Satz:
    seg: int
    start: float
    end: float
    text: str            # Parakeet, roh


@dataclass
class Ergebnis:
    segments: list[Segment]
    saetze: int = 0           # Sätze insgesamt
    geprueft: int = 0         # Sätze mit offenen Kandidaten, deren Abschnitt Whisper gehört hat
    uebersprungen: int = 0    # offen, aber Stille/zu lang
    verbessert: int = 0       # Whisper-Fassung übernommen
    sekunden: float = 0.0     # Rechenzeit des zweiten Durchgangs
    beispiele: list[tuple[str, str]] = field(default_factory=list)
    nachgeprueft: int = 0     # Sätze mit offenen Stellen, die die akustische Nachprüfung bewertet hat
    nach_geaendert: int = 0   # davon geändert
    ohne_nachpruefung: str = ""   # Gesamttext vor der Nachprüfung (nur Messung; leer = unverändert)

    def info(self) -> dict:
        return {"saetze": self.saetze, "geprueft": self.geprueft, "uebersprungen": self.uebersprungen,
                "verbessert": self.verbessert, "nachgeprueft": self.nachgeprueft,
                "nach_geaendert": self.nach_geaendert, "sekunden": round(self.sekunden, 1)}


def satz_woerter(segments: list[Segment]) -> list:
    """Ohne Wortzeiten (Whisper als Spracherkennung): je Satz eines Beitrags ein „Wort“ mit nach der Textlänge
    geschätzten Zeiten, damit [saetze]/[pruefe] satzweise entscheiden (ein weggelassener Satz verwirft nur sich)."""
    from .transcribe import Word
    out = []
    for g in segments:
        teile = [t for t in re.split(r"(?<=[.?!])\s+", g.text.strip()) if t]
        total = sum(len(t) + 1 for t in teile) or 1
        pos = 0
        for t in teile:
            a = g.start + (g.end - g.start) * pos / total
            pos += len(t) + 1
            b = g.start + (g.end - g.start) * pos / total
            out.append(Word(t if t[-1:] in ".?!" else t + ".", a, b))
    return out


def saetze(words, segments: list[Segment]) -> list[Satz]:
    """Parakeet-Wörter (mit Zeitstempeln) den Beiträgen zuordnen und an . ? ! in Sätze teilen."""
    from .transcribe import _join, clean
    out: list[Satz] = []
    si = 0
    cur: list = []

    def flush():
        if cur:
            t = clean(_join(cur))
            if t:
                out.append(Satz(si, cur[0].start, cur[-1].end, t))
            cur.clear()

    eps = 1e-6
    for w in words:
        while si + 1 < len(segments) and w.start >= segments[si + 1].start - eps:
            flush()
            si += 1
        if not (segments[si].start - eps <= w.start <= segments[si].end + eps):
            continue   # Wort ohne Beitrag (z. B. leerer Beitrag entfernt)
        cur.append(w)
        if w.text[-1:] in ".?!":
            flush()
    flush()
    return out


def abschnitte(sl: list[Satz], offen: list[bool]) -> list[list[int]]:
    """Aufeinanderfolgende Sätze ohne längere Pause zu Abschnitten bis MAX_ABSCHNITT Sekunden zusammenfassen
    (Whisper hört so ganze Sätze mit Zusammenhang, wie im Messaufbau); nur Abschnitte mit offenen Sätzen."""
    groups: list[list[int]] = []
    for i, s in enumerate(sl):
        g = groups[-1] if groups else None
        if (g and s.start - sl[g[-1]].end < MAX_PAUSE and s.end - sl[g[0]].start <= MAX_ABSCHNITT):
            g.append(i)
        else:
            groups.append([i])
    return [g for g in groups if any(offen[i] for i in g)]


def pruefe(samples: np.ndarray, words, segments: list[Segment], domain: list[str], own: list[str],
           erkenner: Erkenner, vad=None,
           on_progress: Callable[[int, int], bool] | None = None) -> Ergebnis:
    """Zweiter Durchgang über ein fertiges (korrigiertes) Transkript. [words] sind die Parakeet-Wörter,
    aus denen [segments] entstanden sind. Beiträge ohne Verbesserung bleiben unverändert."""
    t0 = time.time()
    res = Ergebnis(list(segments))
    if not domain or not words or not segments:
        return res
    sl = saetze(words, segments)
    res.saetze = len(sl)
    fixed = [v.correct(s.text, own, domain) for s in sl]
    drift = [englisch(f) > 0 for f in fixed]
    offen = [bool(offene_stellen(f, domain)) or d for f, d in zip(fixed, drift)]
    todo = abschnitte(sl, offen)
    if on_progress and not on_progress(0, len(todo)):
        return res
    final = list(fixed)
    ohne: dict[int, str] = {}   # Stand vor der akustischen Nachprüfung (Messung)
    changed: set[int] = set()
    gain = _gain(samples)
    for n, grp in enumerate(todo):
        first, last = sl[grp[0]], sl[grp[-1]]
        prev_end = sl[grp[0] - 1].end if grp[0] > 0 else 0.0
        next_start = sl[grp[-1] + 1].start if grp[-1] + 1 < len(sl) else len(samples) / RATE
        # Rand höchstens bis zur Mitte der Pause zum Nachbarsatz (weniger Mithören)
        a = max(0, int((first.start - min(RAND_VOR, max(0.08, (first.start - prev_end) / 2))) * RATE))
        b = min(len(samples), int((last.end + min(RAND_NACH, max(0.08, (next_start - last.end) / 2))) * RATE))
        clip = samples[a:b]
        n_open = sum(offen[i] for i in grp)
        if last.end - first.start > MAX_SATZ or not ist_sprache(clip, vad, gain):
            res.uebersprungen += n_open
        else:
            res.geprueft += n_open
            x = clip if gain == 1.0 else np.clip(clip * gain, -1, 1).astype(np.float32)
            raw_text = " ".join(sl[i].text for i in grp)
            pr = prompt(raw_text, domain)
            try:
                raw = erkenner.transcribe(x, pr)
            except Exception as e:  # noqa: BLE001  ein Abschnitt misslingt: Parakeet-Fassung behalten
                log.warning("Fachbegriff-Durchgang: Abschnitt übersprungen: %s", e)
                raw = ""
            w = _whisper_text(raw, len(clip), raw_text,
                              sl[grp[0] - 1].text if grp[0] > 0 else "",
                              sl[grp[-1] + 1].text if grp[-1] + 1 < len(sl) else "")
            parts = aufteilen(w, [sl[i].text for i in grp]) if w else []
            for i, wpart in zip(grp, parts):   # Regel je Satz des Abschnitts (wie im Messaufbau je Ausschnitt)
                if not _laenge_ok(wpart, sl[i].text) or prompt_kopie(wpart, sl[i].text, pr.rstrip(".").split(", ")):
                    continue
                pick, won = (waehle_drift if drift[i] else waehle)(fixed[i], v.correct(wpart, own, domain), domain)
                if won:
                    final[i] = pick
                    changed.add(sl[i].seg)
                    res.verbessert += 1
                    if len(res.beispiele) < 20:
                        res.beispiele.append((fixed[i], pick))
            ohne.update({i: final[i] for i in grp})
            if NACHPRUEFUNG and hasattr(erkenner, "score"):
                _nachpruefen(x, grp, final, domain, erkenner, res, changed, sl)
        if on_progress and not on_progress(n + 1, len(todo)):
            break
    if changed:
        segs = list(segments)
        for si in changed:
            g = segs[si]
            segs[si] = Segment(g.speaker_id, g.start, g.end,
                               " ".join(final[i] for i, s in enumerate(sl) if s.seg == si))
        res.segments = segs
        res.ohne_nachpruefung = " ".join(ohne.get(i, final[i]) for i in range(len(sl)))
    res.sekunden = time.time() - t0
    return res


def _nachpruefen(x: np.ndarray, grp: list[int], final: list[str], domain: list[str], erkenner,
                 res: "Ergebnis", changed: set[int], sl: list[Satz]) -> None:
    """Akustische Nachprüfung der verbliebenen offenen Stellen eines Abschnitts (wie die Handy-App): Whisper
    bewertet den Abschnittstext mit dem Original-Satz und mit je einem eingesetzten Vorschlag."""
    for i in grp:
        st = stellen(final[i], domain)
        vs = varianten(final[i], st, domain)
        if not vs:
            continue

        def mit(satz: str) -> str:
            return " ".join(satz if j == i else final[j] for j in grp)
        try:
            scores = erkenner.score(x, [mit(final[i])] + [mit(t) for _, _, t in vs], nach_prompt(st))
            anw = anwaerter(scores[0], scores[1:], vs, st)
            o = erkenner.score(x, [mit(final[i])] + [mit(vs[k][2]) for k in anw]) if anw else [0.0]
        except Exception as e:  # noqa: BLE001  Bewertung misslingt: Satz bleibt
            log.warning("Fachbegriff-Nachprüfung übersprungen: %s", e)
            return
        res.nachgeprueft += 1
        wahl = entscheide(scores[0], vs, scores[1:], {k: o[j + 1] - o[0] for j, k in enumerate(anw)}, st)
        if wahl:
            neu = einsetzen(final[i], st, wahl)
            if len(res.beispiele) < 20:
                res.beispiele.append((final[i], neu))
            final[i] = neu
            changed.add(sl[i].seg)
            res.nach_geaendert += 1


def _gain(samples: np.ndarray) -> float:
    from . import audio
    g = audio.gain(samples)
    return 1.0 if 0.9 <= g <= 1.1 else g


def prompt_kopie(whisper: str, parakeet: str, terms: list[str]) -> bool:
    """Whisper schreibt die Prompt-Liste ab: Der letzte Komma-Abschnitt ist genau ein Prompt-Begriff
    („Die Delegiertenversammlung, Landessportbund, Mitgliederversammlung“), oder die Fassung endet mit einem
    Prompt-Begriff und ist deutlich kürzer als der Parakeet-Satz (≥ 3 Wörter, < 90 % der Buchstaben; „…, die
    Satzungszweck“ statt „Die Satzung muss das erlauben.“)."""
    w = whisper.strip().rstrip(".;:!? ")
    terms = [t for t in terms if t]
    if "," in w and w.rsplit(",", 1)[1].strip() in terms:
        return True
    w = w.rstrip(", ")
    if not any(w.endswith(t) and (len(w) == len(t) or not w[-len(t) - 1].isalnum()) for t in terms):
        return False
    return (len(_WORD.findall(parakeet)) - len(_WORD.findall(whisper)) >= 3
            and len(key(whisper)) < 0.9 * len(key(parakeet)))


def _laenge_ok(whisper: str, parakeet: str) -> bool:
    """Whisper-Fassung etwa so lang wie die Parakeet-Fassung (sonst abgeschnitten oder halluziniert)."""
    nw, np_ = len(_WORD.findall(whisper)), len(_WORD.findall(parakeet))
    return nw > 0 and np_ / 2 - 1 <= nw <= 2 * np_ + 3


def _whisper_text(raw: str, n_samples: int, parakeet: str, vorher: str = "", nachher: str = "") -> str:
    """Whisper-Ausgabe säubern; Halluzinationen, Mitgehörtes vom Nachbarsatz und stark abweichende
    Längen verwerfen."""
    from .transcribe import clean, is_hallucination
    t = clean(raw)
    if not t or is_hallucination(t, n_samples):
        return ""
    t = zuschneiden(t, vorher, nachher)
    return t if _laenge_ok(t, parakeet) else ""
