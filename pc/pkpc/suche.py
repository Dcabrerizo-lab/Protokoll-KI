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


def _fold(s: str) -> tuple[str, list[int]]:
    """Gefaltete Fassung (klein, ä→ae …, Leerraum zusammengezogen) und zu jedem Zeichen die Stelle im Original.
    K12 (Fable 20.12.): Vorher wurde die Position aus dem gefalteten Text direkt im Original benutzt; bei vielen
    Umlauten oder Leerzeilen davor zeigte der Ausschnitt eine falsche Stelle."""
    out: list[str] = []
    pos: list[int] = []
    space = False
    for i, ch in enumerate(s):
        if ch.isspace():
            if not space:
                out.append(" ")
                pos.append(i)
            space = True
            continue
        space = False
        for c in ch.lower().translate(_FOLD):
            out.append(c)
            pos.append(i)
    return "".join(out), pos


def _norm(s: str) -> str:
    return _fold(unicodedata.normalize("NFC", s or ""))[0]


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
    disp = re.sub(r"\s+", " ", unicodedata.normalize("NFC", text or "")).strip()   # Leerzeilen nicht anzeigen
    if len(disp) <= width:
        return disp
    folded, pos = _fold(disp)
    i = folded.find(word)
    if i < 0:
        return disp[:width] + "…"
    hit = pos[i]
    start = max(0, hit - width // 3)
    if start > 0:                     # nicht mitten im Wort beginnen
        sp = disp.find(" ", start, hit)
        if sp >= 0:
            start = sp + 1
    end = min(len(disp), start + width)
    return ("…" if start > 0 else "") + disp[start:end] + ("…" if end < len(disp) else "")


def search(meetings: list[Meeting], query: str, limit: int = 50) -> list[dict]:
    return search_all(meetings, query, limit)[0]


def search_all(meetings: list[Meeting], query: str, limit: int = 50) -> tuple[list[dict], int]:
    """Treffer (höchstens limit) und Gesamtzahl. K13 (Fable 20.12.): Gibt es mehr Treffer als angezeigt, sagt die
    Oberfläche das jetzt („Suche verfeinern“), statt den Rest stillschweigend wegzulassen."""
    words = [w for w in _norm(query).split(" ") if len(w) >= 2]
    if not words:
        return [], 0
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
    return [h[2] for h in hits[:limit]], len(hits)
