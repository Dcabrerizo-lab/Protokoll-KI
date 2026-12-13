"""Volltextsuche über alle Besprechungen am PC (M6, Laienprüfung 13.12.2026).

Vorher gab es am PC nur Filter (Schlagwort, Person, Ordner); am Handy dagegen „Durchsuchen oder fragen“. Gesucht wird in
Titel, Überblick, Themen, Beschlüssen, offenen Punkten, Aufgaben (mit Zuständigen), Notizen und Transkript. Alle Wörter
der Anfrage müssen vorkommen (Groß-/Kleinschreibung und Umlaut-Schreibweisen egal). Alles bleibt auf dem PC.
"""
from __future__ import annotations

import re
import unicodedata

from .model import Meeting

_FOLD = str.maketrans({"ä": "ae", "ö": "oe", "ü": "ue", "ß": "ss"})


def _norm(s: str) -> str:
    s = unicodedata.normalize("NFC", s or "").lower().translate(_FOLD)
    return re.sub(r"\s+", " ", s)


def _fields(m: Meeting) -> list[tuple[str, str]]:
    """(Bereich, Text) in der Reihenfolge, in der ein Treffer am aussagekräftigsten ist."""
    out: list[tuple[str, str]] = [("Titel", m.title or "")]
    s = m.summary
    out.append(("Protokoll", s.overview or ""))
    for t in s.topics:
        out.append(("Protokoll", t.title))
        out += [("Protokoll", p) for p in t.points]
    out += [("Beschluss", d) for d in s.decisions]
    out += [("Offener Punkt", o) for o in s.open_points]
    out += [("Aufgabe", f"{t.text} ({t.owner})" if t.owner and t.owner != "offen" else t.text) for t in m.tasks]
    out += [("Notiz", n.text) for n in m.notes if n.text]
    out += [("Notiz", n.ocr) for n in m.notes if n.ocr]
    out += [("Transkript", seg.text) for seg in m.segments]
    return [(k, v) for k, v in out if v and v.strip()]


def _snippet(text: str, word: str, width: int = 90) -> str:
    folded = _norm(text)
    i = folded.find(word)
    if i < 0 or len(text) <= width:
        return text[:width] + ("…" if len(text) > width else "")
    # Position im gefalteten Text grob auf das Original übertragen (Umlaute verlängern nur geringfügig)
    start = max(0, i - width // 3)
    piece = text[start:start + width]
    return ("…" if start > 0 else "") + piece + ("…" if start + width < len(text) else "")


def search(meetings: list[Meeting], query: str, limit: int = 50) -> list[dict]:
    words = [w for w in _norm(query).split(" ") if len(w) >= 2]
    if not words:
        return []
    hits: list[tuple[int, int, dict]] = []
    for m in meetings:
        fields = _fields(m)
        whole = _norm(" ".join(v for _, v in fields))
        if not all(w in whole for w in words):
            continue
        # erster Bereich, der das erste Wort enthält, als Ausschnitt; Titeltreffer zuerst, dann neueste
        where, snip = "", ""
        for k, v in fields:
            if words[0] in _norm(v):
                where, snip = k, _snippet(v, words[0])
                break
        title_hit = all(w in _norm(m.title or "") for w in words)
        hits.append((0 if title_hit else 1, -int(m.created_at or 0),
                     {"id": m.id, "title": m.title or "Besprechung", "where": where, "snippet": snip}))
    hits.sort(key=lambda h: (h[0], h[1]))
    return [h[2] for h in hits[:limit]]
