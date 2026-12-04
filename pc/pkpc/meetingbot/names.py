"""Sprechernamen aus der Besprechungsoberfläche den erkannten Stimmen zuordnen.

Der Bot notiert, wann welcher Name als „spricht gerade“ markiert ist. Nach der Sprechererkennung zählt für jede
Stimme (speaker_id), wie lange ihre Redebeiträge mit welchem Namen zusammenfallen. Ein Name wird nur vergeben,
wenn er eindeutig überwiegt; jede Person höchstens einmal (lieber „Person 2“ als ein falscher Name).
"""
from __future__ import annotations

import logging

log = logging.getLogger("pkpc")

LAG = 0.6              # Oberflächen markieren Sprechende etwas verzögert (s)
MIN_SECONDS = 4.0      # so viel gemeinsame Zeit braucht eine Zuordnung mindestens
MIN_SHARE = 0.6        # Anteil des häufigsten Namens an der Redezeit mit Namensangabe


def intervals(timeline: list[tuple[float, list[str]]], end: float) -> list[tuple[float, float, str]]:
    """Aus Zustandswechseln (Zeit, Namen) Abschnitte (von, bis, Name); mehrere Namen gleichzeitig zählen nicht."""
    out = []
    tl = sorted(timeline, key=lambda x: x[0])
    for i, (t, ns) in enumerate(tl):
        t2 = tl[i + 1][0] if i + 1 < len(tl) else end
        if len(ns) == 1 and t2 > t:
            out.append((t - LAG, t2 - LAG, ns[0]))
    return out


def assign(segments, timeline: list[tuple[float, list[str]]], exclude: list[str] | None = None) -> dict[int, str]:
    """speaker_id → Name."""
    if not segments or not timeline:
        return {}
    ex = {e.strip().lower() for e in exclude or [] if e}
    end = max(x.end for x in segments) + 5
    iv = [x for x in intervals(timeline, end) if x[2].strip() and x[2].strip().lower() not in ex]
    votes: dict[int, dict[str, float]] = {}
    for sg in segments:
        for a, b, name in iv:
            ov = min(sg.end, b) - max(sg.start, a)
            if ov > 0:
                votes.setdefault(sg.speaker_id, {}).setdefault(name.strip(), 0.0)
                votes[sg.speaker_id][name.strip()] += ov
    cands = []
    for sid, v in votes.items():
        total = sum(v.values())
        for name, sec in v.items():
            if sec >= MIN_SECONDS and sec / total >= MIN_SHARE:
                cands.append((sec, sid, name))
    # derselbe Name bei zwei Stimmen etwa gleich stark: unklar, dann keine Zuordnung für diesen Namen
    best: dict[str, list[float]] = {}
    for sec, _sid, name in cands:
        best.setdefault(name.lower(), []).append(sec)
    unclear = {n for n, v in best.items() if len(v) > 1 and sorted(v)[-2] >= 0.67 * max(v)}
    out: dict[int, str] = {}
    used: set[str] = set(unclear)
    for sec, sid, name in sorted(cands, reverse=True):
        if sid in out or name.lower() in used:
            continue
        out[sid] = name
        used.add(name.lower())
    return out


def apply(lib, mid: str, timeline, exclude=None) -> int:
    """Namen in die Besprechung schreiben (vor der Zusammenfassung). Gibt die Zahl der benannten Stimmen zurück."""
    from ..model import Speaker  # noqa: PLC0415
    m = lib.get(mid)
    if m is None:
        return 0
    found = assign(m.segments, timeline, exclude)
    if not found:
        return 0
    have = {s.id: s for s in m.speakers}
    sp = []
    for sid in sorted({x.speaker_id for x in m.segments} | set(have)):
        cur = have.get(sid)
        if sid in found and (cur is None or not cur.name or cur.name.startswith(("Person ", "Sprecher"))):
            sp.append(Speaker(sid, found[sid], cur.profile_id if cur else None))
        elif cur is not None:
            sp.append(cur)
    lib.update(mid, lambda x: x.copy(speakers=sp))
    log.info("Meeting-Bot: %d Stimmen benannt", len(found))
    return len(found)
