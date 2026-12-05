"""Was geteilt wird: aus der vom Menschen geprüften Besprechung den gewählten Umfang zusammenstellen.

Umfang (connect.LEVELS):
* aufgaben  – Titel, Datum, ausgewählte Aufgaben
* ergebnis  – zusätzlich Zusammenfassung, Themen, Beschlüsse, offene Punkte (Ergebnisprotokoll)
* wort      – zusätzlich das Wortprotokoll

Teilnehmernamen und Ort gehören zum Kopf und werden ab „ergebnis“ mitgeschickt.
"""
from __future__ import annotations

import html
import re
from dataclasses import dataclass, field
from datetime import datetime, timezone

from .. import kalender
from ..model import Meeting, TaskItem
from . import level_rank

FOOTER = "Erstellt mit Protokoll KI (KI-gestützt, vor Weitergabe geprüft und freigegeben durch die Nutzerin bzw. den Nutzer)."


@dataclass
class Share:
    meeting: Meeting
    level: str = "ergebnis"
    task_ids: list[str] | None = None     # None = alle offenen Aufgaben
    note: str = ""                        # kurze Nachricht der teilenden Person (optional)
    shared_by: str = ""                   # Gerätename
    recipients: list[str] = field(default_factory=list)   # nur E-Mail

    @property
    def with_summary(self) -> bool:
        return level_rank(self.level) >= 1

    @property
    def with_transcript(self) -> bool:
        return level_rank(self.level) >= 2

    def tasks(self) -> list[TaskItem]:
        ts = [t for t in self.meeting.tasks if t.text.strip()]
        if self.task_ids is None:
            return [t for t in ts if not t.done]
        want = set(self.task_ids)
        return [t for t in ts if t.id in want]

    @property
    def title(self) -> str:
        return (self.meeting.title or "").strip() or "Besprechung"

    @property
    def date(self) -> datetime:
        return datetime.fromtimestamp(self.meeting.created_at / 1000)


def owner(t: TaskItem) -> str:
    o = (t.owner or "").strip()
    return "" if o.lower() in ("", "offen", "-", "–") else o


def due_text(t: TaskItem) -> str:
    d = (t.due or "").strip()
    return "" if d.lower() in ("", "offen", "-", "–") else d


def due_iso(t: TaskItem, m: Meeting) -> str:
    d = kalender.due_date(t, m)
    return d.isoformat() if d else ""


def date_de(s: Share) -> str:
    return s.date.strftime("%d.%m.%Y %H:%M")


def participants(m: Meeting) -> list[str]:
    from ..export import participants as from_segments     # noqa: PLC0415
    names = [p for p in (m.participants or []) if p.strip()] or from_segments(m)
    return list(dict.fromkeys(names))


def transcript(m: Meeting) -> list[dict]:
    return [{"speaker": m.speaker_name(x.speaker_id), "start": round(x.start, 2), "end": round(x.end, 2),
             "text": x.text.strip()} for x in m.segments if x.text.strip()]


def task_line(t: TaskItem) -> str:
    bits = [t.text.strip()]
    o, d = owner(t), due_text(t)
    if o:
        bits.append(f"Verantwortlich: {o}")
    if d:
        bits.append(f"Frist: {d}")
    return " · ".join(bits)


def task_description(s: Share, t: TaskItem) -> str:
    """Beschreibung einer Aufgabe beim Zieldienst (Planner, To Do, Notion)."""
    lines = [f"Aus der Besprechung „{s.title}“ vom {date_de(s)}."]
    if owner(t):
        lines.append(f"Verantwortlich laut Protokoll: {owner(t)}")
    if due_text(t):
        lines.append(f"Frist laut Protokoll: {due_text(t)}")
    lines.append("Übertragen mit Protokoll KI.")
    return "\n".join(lines)


# ------------------------------------------------------------------ strukturiert (Webhook, Notion)

def payload(s: Share, server: str = "") -> dict:
    m = s.meeting
    out = {
        "event": "protokoll.geteilt",
        "schema": 1,
        "sentAt": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "server": server,
        "sharedBy": s.shared_by,
        "content": s.level,
        "note": s.note,
        "meeting": {"id": m.id, "title": s.title, "date": s.date.astimezone().isoformat(timespec="minutes"),
                    "durationSec": round(m.duration_sec), "template": m.template},
        "tasks": [{"id": t.id, "text": t.text.strip(), "owner": owner(t), "due": due_text(t),
                   "dueDate": due_iso(t, m), "done": bool(t.done)} for t in s.tasks()],
    }
    if s.with_summary:
        out["meeting"].update(location=m.location, participants=participants(m), chair=m.chair,
                              minuteTaker=m.minute_taker)
        sm = m.summary
        out["summary"] = {"overview": sm.overview, "topics": [{"title": tp.title, "points": list(tp.points)}
                                                               for tp in sm.topics],
                          "decisions": list(sm.decisions), "openPoints": list(sm.open_points)}
        out["markdown"] = markdown(s)
    if s.with_transcript:
        out["transcript"] = transcript(m)
    return out


# ------------------------------------------------------------------ Text (Markdown, HTML, Slack)

def sections(s: Share) -> list[tuple[str, list[str], str]]:
    """Gliederung unabhängig vom Ziel: (Überschrift, Zeilen, Art) mit Art para|bullet|task|utter."""
    m = s.meeting
    out: list[tuple[str, list[str], str]] = []
    head = [f"Datum: {date_de(s)}"]
    if s.with_summary:
        if m.location.strip():
            head.append(f"Ort: {m.location.strip()}")
        ps = participants(m)
        if ps:
            head.append("Teilnehmende: " + ", ".join(ps))
    if s.note.strip():
        head.append(f"Nachricht: {s.note.strip()}")
    out.append(("", head, "para"))
    if s.with_summary:
        sm = m.summary
        if sm.overview.strip():
            out.append(("Zusammenfassung", [sm.overview.strip()], "para"))
        for tp in sm.topics:
            pts = [p.strip() for p in tp.points if p.strip()]
            if tp.title.strip() or pts:
                out.append((tp.title.strip() or "Thema", pts, "bullet"))
        if any(d.strip() for d in sm.decisions):
            out.append(("Beschlüsse", [d.strip() for d in sm.decisions if d.strip()], "bullet"))
        if any(p.strip() for p in sm.open_points):
            out.append(("Offene Punkte", [p.strip() for p in sm.open_points if p.strip()], "bullet"))
    ts = s.tasks()
    if ts:
        out.append(("Aufgaben", [task_line(t) for t in ts], "task"))
    if s.with_transcript:
        lines = [f"{u['speaker']} [{_ts(u['start'])}]: {u['text']}" for u in transcript(m)]
        if lines:
            out.append(("Wortprotokoll", lines, "utter"))
    return out


def _ts(sec: float) -> str:
    sec = int(sec)
    return f"{sec // 3600:d}:{sec % 3600 // 60:02d}:{sec % 60:02d}" if sec >= 3600 else f"{sec // 60:02d}:{sec % 60:02d}"


_MD_SPECIAL = re.compile(r"([\\`*_\[\]<>|#])")


def _md(t: str) -> str:
    return _MD_SPECIAL.sub(r"\\\1", t)


def markdown(s: Share) -> str:
    out = [f"# {_md(s.title)}\n"]
    for head, lines, kind in sections(s):
        if head:
            out.append(f"\n## {_md(head)}\n")
        for ln in lines:
            if kind == "para":
                out.append(f"{_md(ln)}  ")
            elif kind == "task":
                out.append(f"- [ ] {_md(ln)}")
            elif kind == "utter":
                out.append(f"{_md(ln)}\n")
            else:
                out.append(f"- {_md(ln)}")
    out.append(f"\n---\n*{FOOTER}*\n")
    return "\n".join(out).replace("\n\n\n", "\n\n")


def html_body(s: Share) -> str:
    e = html.escape
    out = [f"<h1 style='font-size:20px'>{e(s.title)}</h1>"]
    for head, lines, kind in sections(s):
        if head:
            out.append(f"<h2 style='font-size:16px;margin-top:18px'>{e(head)}</h2>")
        if kind == "para":
            out.append("<p>" + "<br>".join(e(x) for x in lines) + "</p>")
        elif kind == "utter":
            out += [f"<p style='margin:4px 0'>{e(x)}</p>" for x in lines]
        else:
            box = "☐ " if kind == "task" else ""
            out.append("<ul>" + "".join(f"<li>{box}{e(x)}</li>" for x in lines) + "</ul>")
    out.append(f"<hr><p style='color:#666;font-size:12px'><i>{e(FOOTER)}</i></p>")
    return "\n".join(out)


def plain_text(s: Share) -> str:
    out = [s.title, "=" * min(60, len(s.title))]
    for head, lines, kind in sections(s):
        if head:
            out += ["", head, "-" * min(60, len(head))]
        for ln in lines:
            out.append(("☐ " if kind == "task" else "• " if kind == "bullet" else "") + ln)
    out += ["", FOOTER]
    return "\n".join(out)


def split_text(t: str, limit: int) -> list[str]:
    """Text in Stücke ≤ limit Zeichen, bevorzugt an Zeilen-, dann Wortgrenzen."""
    t = t or ""
    if len(t) <= limit:
        return [t]
    out: list[str] = []
    while len(t) > limit:
        cut = t.rfind("\n", 0, limit)
        if cut < limit // 2:
            cut = t.rfind(" ", 0, limit)
        if cut < limit // 2:
            cut = limit
        out.append(t[:cut].rstrip())
        t = t[cut:].lstrip()
    if t:
        out.append(t)
    return out
