"""Namen aus direkter Anrede in fremdsprachigen Transkripten („Dzień dobry, Pani Nowak“, „Günaydın Yılmaz Bey“).

Sprachunabhängig über Anredewörter vieler Sprachen; gleiche Regeln wie ForeignNames.kt der App.
"""
from __future__ import annotations

import re

# Anredewort vor dem Namen (pl, en, fr, es, it, pt, nl, cs/sk, ro, tr, uk, ru, de)
_BEFORE = ("Pani|Panie|Pana|Panu|Pan|Mr|Mrs|Ms|Miss|Madame|Monsieur|Mme|Señora|Señor|Sra|Sr|"
           r"Signora|Signor|Sig\.ra|Sig|Senhora|Senhor|Meneer|Mevrouw|Paní|Pane|Pán|Domnul|Doamna|Doamnă|Bay|Bayan|"
           "Пані|Пане|Пан|Господин|Госпожа|Frau|Herr")
# Anredewort nach dem Namen (tr)
_AFTER = "Bey|Hanım|Hanim"
_NAME = r"[^\W\d_](?:[^\W\d_]|['’-]){1,30}"
_TITLE_FIRST = re.compile(rf"(?<![^\W\d_])(?i:{_BEFORE})\.?\s+(?:Dr\.?\s+)?({_NAME})")
_TITLE_AFTER = re.compile(rf"(?<![^\W\d_])({_NAME})\s+(?i:{_AFTER})(?![^\W\d_])")
_LABEL = re.compile(r"^Person (\d+)$")


def _upper(name: str) -> bool:
    return name[:1].isupper()


def addressed(text: str) -> list[str]:
    """Angeredete Namen in text, wie gesprochen („Pani Nowak“, „Yılmaz Bey“)."""
    found = [(m.start(), m.group(0).strip()) for m in _TITLE_FIRST.finditer(text) if _upper(m.group(1))]
    found += [(m.start(), m.group(0).strip()) for m in _TITLE_AFTER.finditer(text) if _upper(m.group(1))]
    out, seen = [], set()
    for _, n in sorted(found):
        if n.lower() not in seen:
            seen.add(n.lower())
            out.append(n)
    return out


def addressed_all(segments) -> list[str]:
    out, seen = [], set()
    for s in segments:
        for n in addressed(s.text):
            if n.lower() not in seen:
                seen.add(n.lower())
                out.append(n)
    return out


def speaker_names(segments) -> dict[int, str]:
    """Sprecher-ID -> Name: Wen ein Beitrag anredet, der spricht als Nächstes (anderer Sprecher). Nur eindeutig."""
    votes: dict[int, dict[str, int]] = {}
    not_me: dict[int, set[str]] = {}
    for i, seg in enumerate(segments):
        names = addressed(seg.text)
        if not names:
            continue
        not_me.setdefault(seg.speaker_id, set()).update(n.lower() for n in names)
        nxt = next((s for s in segments[i + 1:] if s.speaker_id != seg.speaker_id), None)
        if nxt is None:
            continue
        for n in names:
            v = votes.setdefault(nxt.speaker_id, {})
            v[n] = v.get(n, 0) + 1
    best = {}
    for spk, names in votes.items():
        ranked = sorted(((n, c) for n, c in names.items() if n.lower() not in not_me.get(spk, set())),
                        key=lambda x: -x[1])
        if not ranked or (len(ranked) > 1 and ranked[0][1] == ranked[1][1]):
            continue
        best[spk] = ranked[0][0]
    counts: dict[str, int] = {}
    for n in best.values():
        counts[n.lower()] = counts.get(n.lower(), 0) + 1
    return {k: v for k, v in best.items() if counts[v.lower()] == 1}


def surname(n: str) -> str:
    """„Pani Nowak“ -> „Nowak“, „Yılmaz Bey“ -> „Yılmaz“."""
    m = _TITLE_FIRST.fullmatch(n) or _TITLE_AFTER.fullmatch(n)
    return m.group(1) if m else n


_SENTENCE = re.compile(r"[^.!?]+[.!?]?")
_WORD = re.compile(r"[^\W_]{4,}")


def _stems(t: str) -> set[str]:
    return {w[:5] for w in _WORD.findall(t.lower())}


def asked_person(task_text: str, segments, ref: int, known: dict[int, str]) -> str | None:
    """Passender Satz des Belegs ist eine Frage und der Beleg redet genau eine andere Person an: diese (wie die App)."""
    if not (0 <= ref < len(segments)):
        return None
    seg = segments[ref]
    w = _stems(task_text)
    sentences = [x.strip() for x in _SENTENCE.findall(seg.text) if x.strip()]
    if not sentences:
        return None
    best = max(sentences, key=lambda x: len(_stems(x) & w))
    if len(_stems(best) & w) < 2 or not best.endswith("?"):
        return None
    me = known.get(seg.speaker_id)
    names = [n for n in addressed(seg.text) if not (me and n.lower() == me.lower())]
    return names[0] if len(names) == 1 else None


def owner(owner_: str, task_text: str, segments, known: dict[int, str], ref: int = -1) -> str:
    """Verantwortliche bei fremdsprachigem Transkript nachschärfen (siehe ForeignNames.owner der App)."""
    everyone = addressed_all(segments)
    low = task_text.lower()
    for n in everyone:
        if n.lower() in low or surname(n).lower() in low:
            return n
    m = _LABEL.match(owner_.strip())
    sid = int(m.group(1)) - 1 if m else None
    if sid is None or (0 <= ref < len(segments) and segments[ref].speaker_id == sid):
        asked = asked_person(task_text, segments, ref, known)
        if asked:
            return asked
    if sid is None:
        return owner_
    if sid in known:
        return known[sid]
    if not any(s.speaker_id == sid for s in segments):
        free = [n for n in everyone if all(n.lower() != k.lower() for k in known.values())]
        if len(free) == 1:
            return free[0]
    return owner_
