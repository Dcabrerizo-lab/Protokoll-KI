"""Bearbeiten von Hand: Transkript, Protokoll und Aufgaben (Port von data/ManualEdit.kt).

Geänderte Teile tragen den Merker ``edited``; „Neu erstellen“ kann sie erhalten (:func:`keep_edited`).
Quellenbelege (Index eines Redebeitrags) werden beim Teilen und Zusammenführen mitgeführt.
Gemeinsame Prüffälle mit der App: app/src/test/resources/bearbeiten_faelle.json.
"""
from __future__ import annotations

import math
import re
from dataclasses import replace

from .model import Meeting, Speaker, Summary, TaskItem, Topic


def edit_segment_text(m: Meeting, index: int, text: str) -> Meeting:
    if not 0 <= index < len(m.segments):
        return m
    t = text.strip()
    seg = m.segments[index]
    if not t or t == seg.text.strip():
        return m
    segs = list(m.segments)
    segs[index] = replace(seg, text=t, edited=True)
    return m.copy(segments=segs)


# ------------------------------------------------------------ Überall ersetzen

def pattern(find: str, whole_word: bool = True) -> re.Pattern | None:
    """Groß-/Kleinschreibung egal; ganze Wörter = kein Buchstabe/keine Ziffer direkt davor/danach."""
    f = find.strip()
    if not f:
        return None
    core = re.escape(f)
    if whole_word:
        core = rf"(?<![^\W_]){core}(?![^\W_])"
    return re.compile(core, re.IGNORECASE)


def _count_in(text: str, rx: re.Pattern, repl: str) -> int:
    return sum(1 for x in rx.finditer(text) if x.group(0) != repl)


def _protocol_texts(m: Meeting) -> list[str]:
    s = m.summary
    out = [s.overview]
    for t in s.topics:
        out += [t.title] + list(t.points)
    out += list(s.decisions) + list(s.open_points)
    for t in m.tasks:
        out += [t.text, t.owner]
    return out


def count(m: Meeting, find: str, repl: str, whole_word: bool = True) -> tuple[int, int]:
    """(Stellen im Transkript, Stellen in Protokoll und Aufgaben), die sich ändern würden."""
    rx = pattern(find, whole_word)
    if rx is None:
        return 0, 0
    r = repl.strip()
    return (sum(_count_in(g.text, rx, r) for g in m.segments),
            sum(_count_in(t, rx, r) for t in _protocol_texts(m)))


def replace_all(m: Meeting, find: str, repl: str, whole_word: bool = True) -> Meeting:
    """Alle Vorkommen ersetzen; geänderte Redebeiträge gelten als bearbeitet (Protokoll nur korrigiert)."""
    rx = pattern(find, whole_word)
    if rx is None:
        return m
    r = repl.strip()

    def f(t: str) -> str:
        return rx.sub(lambda x: x.group(0) if x.group(0) == r else r, t)

    segs = []
    for g in m.segments:
        n = f(g.text)
        segs.append(g if n == g.text else replace(g, text=n, edited=True))
    s = m.summary
    summary = replace(s, overview=f(s.overview),
                      topics=[replace(t, title=f(t.title), points=[f(p) for p in t.points]) for t in s.topics],
                      decisions=[f(x) for x in s.decisions], open_points=[f(x) for x in s.open_points])
    tasks = [replace(t, text=f(t.text), owner=f(t.owner)) for t in m.tasks]
    return m.copy(segments=segs, summary=summary, tasks=tasks)


# ------------------------------------------------------------ Teilen / Zusammenführen

def split_point(text: str, pos: int) -> int:
    """Cursor mitten in einem Wort → Wortanfang."""
    p = max(0, min(len(text), pos))
    while 0 < p < len(text) and text[p - 1].isalnum() and text[p].isalnum():
        p -= 1
    return p


def can_split(text: str, pos: int) -> bool:
    p = split_point(text, pos)
    return bool(text[:p].strip()) and bool(text[p:].strip())


def split_time(start: float, end: float, len_a: int, len_b: int) -> float:
    """Zeitpunkt der Teilung anteilig nach Zeichen, auf 1/100 s gerundet (wie ManualEdit.kt)."""
    total = len_a + len_b
    if total <= 0 or end <= start:
        return start
    t = start + (end - start) * len_a / total
    return math.floor(t * 100.0 + 0.5) / 100.0


def _remap(m: Meeting, f) -> Meeting:
    def g(r: int) -> int:
        return r if r < 0 else f(r)
    s = m.summary
    summary = replace(s, topics=[replace(t, refs=[g(r) for r in t.refs]) for t in s.topics],
                      decision_refs=[g(r) for r in s.decision_refs],
                      open_point_refs=[g(r) for r in s.open_point_refs])
    return m.copy(summary=summary, tasks=[replace(t, ref=g(t.ref)) for t in m.tasks],
                  follow_ups=[replace(x, ref=g(x.ref)) for x in m.follow_ups])


def split_segment(m: Meeting, index: int, text: str, pos: int, speaker_id: int | None = None,
                  new_name: str | None = None) -> Meeting:
    """Beitrag an der Cursorstelle teilen; zweiter Teil gehört ``speaker_id`` (None = gleiche Person)."""
    if not 0 <= index < len(m.segments):
        return m
    seg = m.segments[index]
    p = split_point(text, pos)
    a, b = text[:p].strip(), text[p:].strip()
    if not a or not b:
        return m
    t = split_time(seg.start, seg.end, len(a), len(b))
    sid = seg.speaker_id if speaker_id is None else speaker_id
    first = replace(seg, end=t, text=a, edited=True)
    second = replace(seg, start=t, text=b, speaker_id=sid, edited=True)
    segs = list(m.segments[:index]) + [first, second] + list(m.segments[index + 1:])
    speakers = list(m.speakers)
    if sid != seg.speaker_id and all(s.id != sid for s in speakers):
        speakers.append(Speaker(sid, (new_name or "").strip() or f"Person {sid + 1}"))
    return _remap(m.copy(segments=segs, speakers=speakers), lambda r: r + 1 if r > index else r)


def merge_with_previous(m: Meeting, index: int) -> Meeting:
    """Beitrag an den vorigen anhängen; Belege rücken mit."""
    if index <= 0 or index >= len(m.segments):
        return m
    prev, cur = m.segments[index - 1], m.segments[index]
    merged = replace(prev, end=max(prev.end, cur.end),
                     text=" ".join(x for x in (prev.text.strip(), cur.text.strip()) if x), edited=True)
    segs = list(m.segments[:index - 1]) + [merged] + list(m.segments[index + 1:])
    used = {g.speaker_id for g in segs}
    speakers = [s for s in m.speakers if s.id in used]
    return _remap(m.copy(segments=segs, speakers=speakers), lambda r: r - 1 if r >= index else r)


# ------------------------------------------------------------ Aufgaben

def set_task(m: Meeting, text: str, owner: str = "offen", due: str = "offen", done: bool = False,
             task_id: str | None = None) -> Meeting:
    """Aufgabe ändern (bekannte id) oder anlegen; leerer Text = löschen."""
    text = text.strip()
    if not text:
        return delete_task(m, task_id) if task_id else m
    owner = owner.strip() or "offen"
    due = due.strip() or "offen"
    for i, t in enumerate(m.tasks):
        if task_id and t.id == task_id:
            changed = (t.text, t.owner, t.due) != (text, owner, due)
            if not changed and t.done == done:
                return m
            tasks = list(m.tasks)
            tasks[i] = replace(t, text=text, owner=owner, due=due, done=done, edited=t.edited or changed,
                               done_note=t.done_note if done else None)
            return m.copy(tasks=tasks)
    new = TaskItem(text, owner, due, done, edited=True)
    if task_id:
        new.id = task_id
    return m.copy(tasks=list(m.tasks) + [new])


def delete_task(m: Meeting, task_id: str) -> Meeting:
    return m.copy(tasks=[t for t in m.tasks if t.id != task_id])


# ------------------------------------------------------------ Neu erstellen

def has_protocol_edits(m: Meeting) -> bool:
    s = m.summary
    return (s.overview_edited or s.decisions_edited or s.open_points_edited
            or any(t.edited for t in s.topics) or any(t.edited for t in m.tasks))


def clear_protocol_edits(m: Meeting) -> Meeting:
    s = m.summary
    return m.copy(summary=replace(s, topics=[replace(t, edited=False) for t in s.topics], overview_edited=False,
                                  decisions_edited=False, open_points_edited=False),
                  tasks=[replace(t, edited=False) for t in m.tasks])


def _norm(s: str) -> str:
    return re.sub(r"[\W_]+", " ", s.lower()).strip()


def keep_edited(old: Meeting, summary: Summary, tasks: list[TaskItem]) -> tuple[Summary, list[TaskItem]]:
    """Neues Protokoll mit den von Hand geänderten Teilen aus ``old`` zusammenführen (wie ManualEdit.kt)."""
    o = old.summary
    s = summary
    if o.overview_edited:
        s = replace(s, overview=o.overview, overview_edited=True)
    if o.decisions_edited:
        s = replace(s, decisions=list(o.decisions), decision_refs=list(o.decision_refs), decisions_edited=True)
    if o.open_points_edited:
        s = replace(s, open_points=list(o.open_points), open_point_refs=list(o.open_point_refs),
                    open_points_edited=True)
    if any(t.edited for t in o.topics):
        topics: list[Topic] = list(s.topics)
        for i, t in enumerate(o.topics):
            if not t.edited:
                continue
            j = next((k for k, x in enumerate(topics) if not x.edited and _norm(x.title) == _norm(t.title)), -1)
            if j >= 0:
                topics[j] = t
            else:
                topics.insert(min(i, len(topics)), t)
        s = replace(s, topics=topics)
    kept = [(i, t) for i, t in enumerate(old.tasks) if t.edited]
    if not kept:
        return s, tasks
    texts = {_norm(t.text) for _, t in kept}
    out = [t for t in tasks if _norm(t.text) not in texts]
    for i, t in kept:
        out.insert(min(i, len(out)), t)
    return s, out
