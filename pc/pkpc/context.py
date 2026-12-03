"""Kontext fürs Protokoll: Notizen, Fotos (erkannter Text) und markierte Stellen.

Gleiche Regeln und Texte wie engine/MeetingContext.kt der App (Parität per Test). Der Kontextblock steht in
den Kopfdaten, also hinter dem vorberechneten Prompt-Anfang; ohne Notizen bleibt der Prompt unverändert.
"""
from __future__ import annotations

import re

from .model import MeetingNote, Segment, Summary, TaskItem, Topic

MAX_CHARS = 1800
MAX_ITEM = 500

HEAD_DE = "Notizen und Fotos der Protokollführung (ergänzende Hinweise, nicht Teil des Gesprächs; nur übernehmen, was zum Gespräch passt):"
HEAD_EN = "Notes and photos from the minute taker (additional hints, not part of the conversation; only use what fits the conversation):"
MORE_DE = "- … (weitere Notizen gekürzt)"
MORE_EN = "- … (further notes shortened)"
MARKED_DE = "Markierte Stelle"
MARKED_EN = "Marked passage"
MARKED_TOPIC_DE = "Markierte Stellen"
MARKED_TOPIC_EN = "Marked passages"


def segment_at(segments: list[Segment], sec: float) -> int:
    """Redebeitrag zu einer Zeit: der, in den sie fällt, sonst der letzte davor (sonst der erste); -1 ohne Transkript."""
    if not segments:
        return -1
    for i, s in enumerate(segments):
        if s.start <= sec <= s.end:
            return i
    before = [i for i, s in enumerate(segments) if s.start <= sec]
    if before:
        return max(before, key=lambda i: segments[i].start)
    return 0


def clip(text: str, limit: int) -> str:
    """Text auf eine Zeile bringen und an einer Wortgrenze kürzen."""
    one = re.sub(r"\s+", " ", re.sub(r"\s*\n\s*", " / ", text)).strip()
    if len(one) <= limit:
        return one
    cut = one[:limit]
    sp = cut.rfind(" ")
    return (cut[:sp] if sp > limit // 2 else cut).rstrip(" ,;/") + " …"


def line(n: MeetingNote, segments: list[Segment], lang: str = "de") -> str | None:
    text = n.text.strip()
    ocr = n.ocr.strip()
    if not text and not ocr:
        return None
    idx = segment_at(segments, n.at_sec)
    en = lang == "en"
    where = (f"At line [{idx}]: " if en else f"Zu Zeile [{idx}]: ") if idx >= 0 else ""
    if n.is_photo:
        if text:
            cap = f'Photo "{clip(text, 120)}"' if en else f"Foto „{clip(text, 120)}“"
        else:
            cap = "Photo" if en else "Foto"
        body = cap + ((", recognised text: " if en else ", darauf erkannter Text: ") + clip(ocr, MAX_ITEM) if ocr else "")
    else:
        body = ("Note: " if en else "Notiz: ") + clip(text, MAX_ITEM)
    return f"- {where}{body}"


def prompt_block(notes: list[MeetingNote], segments: list[Segment], lang: str = "de") -> str:
    """Kontextblock für die Kopfdaten ("" ohne verwertbare Notizen), höchstens MAX_CHARS Zeichen."""
    lines = [x for x in (line(n, segments, lang) for n in sorted(notes, key=lambda n: n.at_sec)) if x]
    useful = [x for x in lines if not (x.endswith(": Foto") or x.endswith(": Photo") or x in ("- Foto", "- Photo"))]
    if not useful:
        return ""
    out = HEAD_EN if lang == "en" else HEAD_DE
    for i, x in enumerate(useful):
        if len(out) + 1 + len(x) > MAX_CHARS:
            if i > 0:
                out += "\n" + (MORE_EN if lang == "en" else MORE_DE)
            break
        out += "\n" + x
    return out


def _cited(s: Summary, tasks: list[TaskItem]) -> set[int]:
    refs = [r for t in s.topics for r in t.refs] + list(s.decision_refs) + list(s.open_point_refs) + [t.ref for t in tasks]
    return {r for r in refs if r >= 0}


def nearest_topic(s: Summary, ref: int) -> int:
    """Thema, dessen Belegstellen ref am nächsten liegen (-1 ohne Themen)."""
    if not s.topics:
        return -1
    best, dist = -1, None
    for i, t in enumerate(s.topics):
        for r in t.refs:
            if r >= 0 and (dist is None or abs(r - ref) < dist):
                best, dist = i, abs(r - ref)
    return best if best >= 0 else len(s.topics) - 1


def _ref_at(t: Topic, i: int) -> int:
    return t.refs[i] if i < len(t.refs) else -1


def ensure_highlights(s: Summary, segments: list[Segment], marked: set[int], tasks: list[TaskItem],
                      lang: str = "de") -> Summary:
    """Markierte Stellen sicher im Protokoll (wie MeetingContext.ensureHighlights)."""
    if not marked or not segments:
        return s
    topics = [Topic(t.title, list(t.points), list(t.refs)) for t in s.topics]
    out = Summary(s.overview, topics, list(s.decisions), list(s.open_points), list(s.decision_refs),
                  list(s.open_point_refs))
    for r in sorted(marked):
        if not 0 <= r < len(segments):
            continue
        if any(abs(c - r) <= 1 for c in _cited(out, tasks)):
            continue
        text = clip(segments[r].text, 240).rstrip(". …")
        if len(text.split(" ")) < 3:
            continue
        if lang == "en":
            point = f'{MARKED_EN}: "{text}"'
        else:
            point = f"{MARKED_DE}: „{text}“"
        t = nearest_topic(out, r)
        if t < 0:
            out.topics.append(Topic(MARKED_TOPIC_EN if lang == "en" else MARKED_TOPIC_DE, [point], [r]))
        else:
            topic = out.topics[t]
            padded = [_ref_at(topic, i) for i in range(len(topic.points))]
            at = next((i for i, x in enumerate(padded) if x > r), len(topic.points))
            topic.points.insert(at, point)
            padded.insert(at, r)
            topic.refs = padded
    return out


def place_in_topics(s: Summary, segments: list[Segment], notes: list[MeetingNote]) -> dict[int, list[MeetingNote]]:
    """Thema je Notiz (nächstgelegene Belege); -1 = ohne Themen oder ohne Transkript (Anhang)."""
    out: dict[int, list[MeetingNote]] = {}
    for n in sorted(notes, key=lambda n: n.at_sec):
        idx = segment_at(segments, n.at_sec)
        key = -1 if idx < 0 else nearest_topic(s, idx)
        out.setdefault(key, []).append(n)
    return out


def search_text(n: MeetingNote) -> str:
    return " ".join(x for x in (n.text, n.ocr) if x.strip())
