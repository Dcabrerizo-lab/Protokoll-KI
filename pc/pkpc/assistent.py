"""Assistent ohne Cloud: Vorbereitung „Für die nächste Sitzung“, Wochenübersicht „Diese Woche“ und Vorlagenpakete.

Gleiche Regeln wie die App (assistent/Briefing.kt, assistent/WeeklyReview.kt, data/TemplatePacks.kt; Prüfung:
tests/test_assistent.py und app/src/test/resources/assistent_paritaet.json). Alles bleibt auf dem PC.
"""
from __future__ import annotations

import json
import re
from dataclasses import dataclass, field, replace
from datetime import date, datetime, timedelta
from pathlib import Path

from . import beschluesse as B
from . import templates as tpl
from .model import Meeting, TaskItem

# ------------------------------------------------------------------ Fristen (wie data/DueTasks.kt)

_DE = re.compile(r"(\d{1,2})\.(\d{1,2})\.(\d{4})")
_EN = re.compile(r"(\d{1,2}) (Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\w* (\d{4})")
_EN_MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]


def parse_due(due: str) -> date | None:
    """Fälligkeitstag aus dem Frist-Text („Fr, 05.12.2026“, „5 Dec 2026“) oder None."""
    en = _EN.search(due or "")
    m = en or _DE.search(due or "")
    if not m:
        return None
    try:
        d = int(m.group(1))
        mo = _EN_MONTHS.index(en.group(2)) + 1 if en else int(m.group(2))
        y = int(m.group(3))
        return date(y, mo, d) if y >= 2000 else None
    except ValueError:
        return None


# ------------------------------------------------------------------ Texte (Deutsch, Englisch wie EnAssistentTexts.kt)

_EN_TEXTS = {
    "Eröffnung und Genehmigung des Protokolls vom {0}": "Opening and approval of the minutes of {0}",
    "Rückblick auf die Besprechung vom {0}": "Review of the meeting of {0}",
    "Stand der offenen Aufgaben ({0})": "Status of open tasks ({0})",
    "Stand der offenen Aufgaben ({0}, davon {1} überfällig)": "Status of open tasks ({0}, {1} of them overdue)",
    "Umsetzung offener Beschlüsse ({0})": "Implementation of open decisions ({0})",
    "Termine und Fristen": "Dates and deadlines",
    "Verschiedenes": "Any other business",
    "Für die nächste Sitzung": "For the next meeting",
    "Termin: {0}": "Appointment: {0}",
    "Letztes Protokoll: {0} vom {1}": "Last minutes: {0} of {1}",
    "Vorschlag Tagesordnung": "Suggested agenda",
    "Offene Punkte aus dem letzten Protokoll": "Open items from the last minutes",
    "Offene Aufgaben": "Open tasks",
    "Offene Beschlüsse": "Open decisions",
    "Fristen": "Deadlines",
    "bis {0}": "by {0}",
    "überfällig": "overdue",
    "Frist {0}": "Deadline {0}",
}


def _t(lang: str, de: str, *args) -> str:
    s = _EN_TEXTS.get(de, de) if lang == "en" else de
    for i, a in enumerate(args):
        s = s.replace("{%d}" % i, str(a))
    return s


# ------------------------------------------------------------------ Vorbereitung (wie assistent/Briefing.kt)

GENERIC = {
    "besprechung", "aufnahme", "termin", "meeting", "neue", "neuer", "neues", "der", "die", "das", "und", "mit",
    "für", "zum", "zur", "von", "vom", "am", "im", "the", "and", "with", "for", "januar", "februar", "märz", "april",
    "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember", "uhr", "kw",
}
_NON_LETTER = re.compile(r"[\W\d_]+")
SERIES_DAYS = 365
SOON_DAYS = 7
DEADLINE_DAYS = 14
MAX_OVERDUE_DAYS = 60
DAY_MS = 24 * 3600 * 1000


@dataclass
class BriefTask:
    meeting_id: str
    task_id: str
    text: str
    owner: str
    due: str
    due_date: date | None
    overdue: bool
    meeting_title: str
    meeting_date: date

    def to_json(self) -> dict:
        return {"meetingId": self.meeting_id, "taskId": self.task_id, "text": self.text, "owner": self.owner,
                "due": self.due, "dueDate": self.due_date.isoformat() if self.due_date else "",
                "overdue": self.overdue, "meetingTitle": self.meeting_title,
                "meetingDate": self.meeting_date.isoformat()}


@dataclass
class Deadline:
    date: date
    text: str
    decision: bool
    overdue: bool

    def to_json(self) -> dict:
        return {"date": self.date.isoformat(), "text": self.text, "decision": self.decision, "overdue": self.overdue}


@dataclass
class Briefing:
    title: str
    event_begin: int | None
    last: Meeting | None
    series: list[Meeting]
    tasks: list[BriefTask]
    other_due: list[BriefTask]
    decisions: list[B.Entry]
    open_points: list[str]
    deadlines: list[Deadline]
    agenda: list[str]

    @property
    def is_empty(self) -> bool:
        return self.last is None and not self.tasks and not self.other_due and not self.decisions

    def to_json(self) -> dict:
        return {"title": self.title, "eventBegin": self.event_begin,
                "last": ({"id": self.last.id, "title": self.last.title,
                          "date": B.local_date(self.last.created_at).strftime("%d.%m.%Y")} if self.last else None),
                "series": [m.id for m in self.series],
                "tasks": [t.to_json() for t in self.tasks], "otherDue": [t.to_json() for t in self.other_due],
                "decisions": [{**e.to_json(), "dueText": B.display_date(e.due)} for e in self.decisions],
                "openPoints": self.open_points, "deadlines": [d.to_json() for d in self.deadlines],
                "agenda": self.agenda, "empty": self.is_empty}


def title_words(title: str) -> set[str]:
    return {w for w in _NON_LETTER.split((title or "").lower()) if len(w) >= 3 and w not in GENERIC}


def similar(a: set[str], b: set[str]) -> bool:
    if not a or not b:
        return False
    return len(a & b) * 2 >= len(a | b)


def _usable(m: Meeting) -> bool:
    s = m.summary
    empty = not s.overview.strip() and not s.topics
    return m.status == "DONE" and (not empty or bool(m.tasks) or bool(s.decisions))


def _formal(m: Meeting) -> bool:
    return bool(m.custom_template_id) or m.template != "ALLGEMEIN"


def series(meetings: list[Meeting], title: str | None, art: str | None, now: int,
           exclude_id: str | None = None) -> list[Meeting]:
    start = now - SERIES_DAYS * DAY_MS
    done = sorted((m for m in meetings if m.id != exclude_id and start <= m.created_at < now and _usable(m)),
                  key=lambda m: -m.created_at)
    words = title_words(title or "")
    by_title = [m for m in done if similar(title_words(m.title), words)] if words else []
    if by_title:
        return by_title
    by_art = [] if art is None or art == "ALLGEMEIN" else [m for m in done if B.art(m) == art]
    if by_art or words or art is not None:
        return by_art
    if not done:
        return []
    newest = done[0]
    w, a = title_words(newest.title), B.art(newest)
    return [m for m in done if m.id == newest.id or similar(title_words(m.title), w)
            or (a != "ALLGEMEIN" and B.art(m) == a)]


def task_of(m: Meeting, t: TaskItem, today: date) -> BriefTask:
    d = parse_due(t.due)
    return BriefTask(m.id, t.id, t.text, t.owner, t.due, d, d is not None and d < today, m.title,
                     B.local_date(m.created_at))


def _task_key(t: BriefTask):
    return (not t.overdue, t.due_date or date.max, -t.meeting_date.toordinal())


def _norm(s: str) -> str:
    return _NON_LETTER.sub(" ", s.lower()).strip()


_MISC = re.compile(r"verschiedenes|sonstiges|any other business|aob|miscellaneous")


def agenda(last: Meeting | None, event_agenda: list[str], open_points: list[str], tasks: list[BriefTask],
           decisions: list[B.Entry], has_deadlines: bool, lang: str = "de") -> list[str]:
    out: list[str] = []
    seen: set[str] = set()

    def add(s: str):
        t = re.sub(r"\s+", " ", s.strip())[:140]
        k = _norm(t)
        if t and k not in seen:
            seen.add(k)
            out.append(t)

    if last is not None:
        day = B.local_date(last.created_at).strftime("%d.%m.%Y")
        add(_t(lang, "Eröffnung und Genehmigung des Protokolls vom {0}", day) if _formal(last)
            else _t(lang, "Rückblick auf die Besprechung vom {0}", day))
    event_misc = [x for x in event_agenda if _MISC.search(x.lower())]   # „Verschiedenes“ aus dem Termin ans Ende
    for x in event_agenda:
        if x not in event_misc:
            add(x)
    for x in open_points[:5]:
        add(x)
    overdue = sum(1 for t in tasks if t.overdue)
    if tasks:
        add(_t(lang, "Stand der offenen Aufgaben ({0}, davon {1} überfällig)", len(tasks), overdue) if overdue
            else _t(lang, "Stand der offenen Aufgaben ({0})", len(tasks)))
    if decisions:
        add(_t(lang, "Umsetzung offener Beschlüsse ({0})", len(decisions)))
    if has_deadlines:
        add(_t(lang, "Termine und Fristen"))
    for x in event_misc:
        add(x)
    if not any(_MISC.search(x.lower()) for x in out):
        add(_t(lang, "Verschiedenes"))
    return out[:15]


def build(meetings: list[Meeting], today: date, now: int, title: str | None = None, art: str | None = None,
          event_begin: int | None = None, event_agenda: list[str] | None = None, exclude_id: str | None = None,
          lang: str = "de", label=B.default_label) -> Briefing:
    ser = series(meetings, title, art, now, exclude_id)
    last = ser[0] if ser else None
    ids = {m.id for m in ser}
    tasks = sorted((task_of(m, t, today) for m in ser for t in m.tasks if not t.done), key=_task_key)[:15]
    soon, oldest = today + timedelta(days=SOON_DAYS), today - timedelta(days=MAX_OVERDUE_DAYS)
    other = [task_of(m, t, today) for m in meetings if m.id not in ids and m.id != exclude_id
             for t in m.tasks if not t.done]
    other = sorted((t for t in other if t.due_date is not None and oldest <= t.due_date <= soon), key=_task_key)[:10]
    decisions = [e for m in ser for e in B.entries(m, today, label) if e.status == B.OPEN]
    decisions.sort(key=lambda e: (not e.overdue, -e.created_at, e.number))
    decisions = decisions[:10]
    points = []
    for p in (last.summary.open_points if last else []):
        p = p.strip()
        if p and p not in points:
            points.append(p)
    points = points[:8]
    limit = today + timedelta(days=DEADLINE_DAYS)
    deadlines = [Deadline(t.due_date, t.text, False, t.overdue) for t in tasks + other
                 if t.due_date is not None and oldest <= t.due_date <= limit]
    for e in decisions:
        try:
            d = date.fromisoformat(e.due)
        except ValueError:
            continue
        if oldest <= d <= limit:
            deadlines.append(Deadline(d, e.text, True, e.overdue))
    deadlines = sorted(deadlines, key=lambda d: d.date)[:10]
    ag = agenda(last, event_agenda or [], points, tasks, decisions, bool(deadlines), lang)
    shown = (title or "").strip() or (last.title if last else "")
    return Briefing(shown, event_begin, last, ser, tasks, other, decisions, points, deadlines, ag)


def to_text(b: Briefing, lang: str = "de") -> str:
    """Text zum Teilen (wie BriefingRules.toText)."""
    def d(x: date) -> str:
        return x.strftime("%d.%m.%Y")
    lines = [_t(lang, "Für die nächste Sitzung") + (f": {b.title}" if b.title.strip() else "")]
    if b.event_begin:
        lines.append(_t(lang, "Termin: {0}", datetime.fromtimestamp(b.event_begin / 1000).strftime("%d.%m.%Y, %H:%M")))
    if b.last:
        lines.append(_t(lang, "Letztes Protokoll: {0} vom {1}", b.last.title, d(B.local_date(b.last.created_at))))
    if b.agenda:
        lines += ["", _t(lang, "Vorschlag Tagesordnung")] + [f"{i + 1}. {s}" for i, s in enumerate(b.agenda)]
    if b.open_points:
        lines += ["", _t(lang, "Offene Punkte aus dem letzten Protokoll")] + [f"• {p}" for p in b.open_points]
    tasks = b.tasks + b.other_due
    if tasks:
        lines += ["", _t(lang, "Offene Aufgaben")]
        for t in tasks:
            who = t.owner if t.owner.strip() and t.owner != "offen" else None
            due = d(t.due_date) if t.due_date else (t.due if t.due.strip() and t.due != "offen" else None)
            extra = ", ".join(x for x in (who, _t(lang, "bis {0}", due) if due else None,
                                          _t(lang, "überfällig") if t.overdue else None) if x)
            lines.append(f"• {t.text}" + (f" ({extra})" if extra else ""))
    if b.decisions:
        lines += ["", _t(lang, "Offene Beschlüsse")]
        for e in b.decisions:
            lines.append(f"• {e.text} ({e.date}" + (", " + _t(lang, "Frist {0}", B.display_date(e.due)) if e.due else "")
                         + (", " + _t(lang, "überfällig") if e.overdue else "") + ")")
    if b.deadlines:
        lines += ["", _t(lang, "Fristen")]
        lines += [f"• {d(x.date)}: {x.text}" + (" (" + _t(lang, "überfällig") + ")" if x.overdue else "") for x in b.deadlines]
    return "\n".join(lines).rstrip()


# ------------------------------------------------------------------ Wochenübersicht (wie assistent/WeeklyReview.kt)

@dataclass
class WeeklyReview:
    start: date
    end: date
    week: int
    meetings: list[Meeting]
    new_tasks: list[BriefTask]
    done_tasks: list[BriefTask]
    overdue_tasks: list[BriefTask]
    due_next_week: list[BriefTask]
    decisions: list[B.Entry]
    overdue_decisions: list[B.Entry]

    @property
    def is_empty(self) -> bool:
        return not (self.meetings or self.new_tasks or self.done_tasks or self.overdue_tasks or self.decisions
                    or self.overdue_decisions)

    def to_json(self, label=B.default_label) -> dict:
        return {"from": self.start.isoformat(), "to": self.end.isoformat(), "week": self.week,
                "meetings": [{"id": m.id, "title": m.title, "date": B.local_date(m.created_at).strftime("%d.%m.%Y"),
                              "label": label(m)} for m in self.meetings],
                "newTasks": [t.to_json() for t in self.new_tasks], "doneTasks": [t.to_json() for t in self.done_tasks],
                "overdueTasks": [t.to_json() for t in self.overdue_tasks],
                "dueNextWeek": [t.to_json() for t in self.due_next_week],
                "decisions": [{**e.to_json(), "dueText": B.display_date(e.due)} for e in self.decisions],
                "overdueDecisions": [{**e.to_json(), "dueText": B.display_date(e.due)} for e in self.overdue_decisions],
                "empty": self.is_empty}


def week_start(day: date) -> date:
    return day - timedelta(days=day.weekday())


def weekly(meetings: list[Meeting], day: date, today: date, label=B.default_label) -> WeeklyReview:
    start = week_start(day)
    end = start + timedelta(days=6)

    def in_week(ms: int) -> bool:
        return start <= B.local_date(ms) <= end

    week = sorted((m for m in meetings if in_week(m.created_at) and m.status != "RECORDING"
                   and (m.status != "ERROR" or m.segments)), key=lambda m: m.created_at)
    ids = {m.id for m in week}
    pairs = [(m, t) for m in meetings for t in m.tasks]
    new = [task_of(m, t, today) for m, t in pairs if m.id in ids]
    done = [task_of(m, t, today) for m, t in pairs if t.done and (in_week(t.done_at) if t.done_at > 0 else m.id in ids)]
    open_ = [task_of(m, t, today) for m, t in pairs if not t.done]
    overdue = sorted((t for t in open_ if t.overdue), key=_task_key)
    nxt = today + timedelta(days=7)
    due_next = sorted((t for t in open_ if t.due_date is not None and today <= t.due_date <= nxt), key=lambda t: t.due_date)
    decisions = [e for m in week for e in B.entries(m, today, label)]
    overdue_dec = [e for m in sorted(meetings, key=lambda m: -m.created_at) for e in B.entries(m, today, label) if e.overdue]
    return WeeklyReview(start, end, start.isocalendar()[1], week, new, done, overdue, due_next, decisions, overdue_dec)


def stamp_done(old: Meeting | None, new: Meeting, now: int) -> Meeting:
    """Zeitpunkt des Abhakens setzen (wie TaskTracker.stampDone der App)."""
    before = {t.id: t for t in (old.tasks if old else [])}
    changed, tasks = False, []
    for t in new.tasks:
        prev = before.get(t.id)
        if t.done and not t.done_at and (prev is None or not prev.done):
            t, changed = replace(t, done_at=now), True
        elif t.done and not t.done_at and prev is not None and prev.done_at:
            t, changed = replace(t, done_at=prev.done_at), True
        elif not t.done and t.done_at:
            t, changed = replace(t, done_at=0), True
        tasks.append(t)
    return new.copy(tasks=tasks) if changed else new


# ------------------------------------------------------------------ Export (wie export/AssistantExport.kt)

def _task_rows(ts: list[BriefTask]) -> list[list[str]]:
    return [[t.text, t.owner, t.due_date.strftime("%d.%m.%Y") if t.due_date else t.due,
             f"{t.meeting_title} ({t.meeting_date.strftime('%d.%m.%Y')})"] for t in ts]


_TASK_HEAD = ["Aufgabe", "Verantwortlich", "Frist", "Besprechung"]
_TASK_W = [0.42, 0.18, 0.14, 0.26]


def weekly_blocks(r: WeeklyReview, organization: str = "", label=B.default_label):
    from .export import Block
    d = lambda x: x.strftime("%d.%m.%Y")  # noqa: E731
    out = [Block("title", text=f"KW {r.week}: {d(r.start)} bis {d(r.end)}", label="Wochenübersicht")]
    if organization:
        out.append(Block("meta", label="Einrichtung", text=organization))
    out.append(Block("meta", label="Besprechungen", text=str(len(r.meetings))))
    out.append(Block("meta", label="Aufgaben",
                     text=f"{len(r.new_tasks)} neu, {len(r.done_tasks)} erledigt, {len(r.overdue_tasks)} überfällig"))
    out.append(Block("meta", label="Beschlüsse", text=str(len(r.decisions))))
    out.append(Block("divider"))
    out.append(Block("heading", text="Besprechungen"))
    if r.meetings:
        out.append(Block("table", header=["Datum", "Besprechung", "Vorlage", "Aufgaben"],
                         rows=[[d(B.local_date(m.created_at)), m.title, label(m),
                                f"{sum(1 for t in m.tasks if not t.done)} / {len(m.tasks)}"] for m in r.meetings],
                         weights=[0.14, 0.46, 0.25, 0.15]))
    else:
        out.append(Block("para", text="Keine"))
    for head, ts in (("Neue Aufgaben", r.new_tasks), ("Erledigte Aufgaben", r.done_tasks),
                     ("Überfällige Aufgaben", r.overdue_tasks), ("In den nächsten 7 Tagen fällig", r.due_next_week)):
        if ts:
            out.append(Block("heading", text=head))
            out.append(Block("table", header=_TASK_HEAD, rows=_task_rows(ts), weights=_TASK_W))
    decs = list({(e.meeting_id, e.key): e for e in r.decisions + r.overdue_decisions}.values())
    if decs:
        out.append(Block("heading", text="Beschlüsse"))
        out.append(Block("table", header=["Datum", "Beschluss", "Frist", "Status"],
                         rows=[[x[0], x[4], x[7], x[8]] for x in B.rows(decs)], weights=[0.14, 0.56, 0.14, 0.16]))
    return out


def briefing_blocks(b: Briefing, organization: str = ""):
    from .export import Block
    d = lambda x: x.strftime("%d.%m.%Y")  # noqa: E731
    out = [Block("title", text=b.title or "Vorbereitung", label="Für die nächste Sitzung")]
    if organization:
        out.append(Block("meta", label="Einrichtung", text=organization))
    if b.last:
        out.append(Block("meta", label="Letztes Protokoll", text=f"{b.last.title} ({d(B.local_date(b.last.created_at))})"))
    out.append(Block("divider"))
    if b.agenda:
        out.append(Block("heading", text="Vorschlag Tagesordnung"))
        out += [Block("num", number=i + 1, text=s) for i, s in enumerate(b.agenda)]
    if b.open_points:
        out.append(Block("heading", text="Offene Punkte aus dem letzten Protokoll"))
        out += [Block("bullet", text=p) for p in b.open_points]
    if b.tasks or b.other_due:
        out.append(Block("heading", text="Offene Aufgaben"))
        out.append(Block("table", header=_TASK_HEAD, rows=_task_rows(b.tasks + b.other_due), weights=_TASK_W))
    if b.decisions:
        out.append(Block("heading", text="Offene Beschlüsse"))
        out.append(Block("table", header=["Datum", "Beschluss", "Frist"],
                         rows=[[e.date, e.text, B.display_date(e.due) + (" (überfällig)" if e.overdue else "")]
                               for e in b.decisions], weights=[0.16, 0.62, 0.22]))
    if b.deadlines:
        out.append(Block("heading", text="Fristen"))
        out += [Block("bullet", text=f"{d(x.date)}: {x.text}" + (" (überfällig)" if x.overdue else "")) for x in b.deadlines]
    return out


# ------------------------------------------------------------------ Vorlagenpakete (wie data/TemplatePacks.kt)

PACKS_FILE = Path(__file__).parent / "ui" / "vorlagenpakete.json"
MAX_IMPORT = 100


@dataclass
class TemplatePack:
    id: str
    name: str
    branche: str | None
    description: str
    templates: list[tpl.CustomTemplate] = field(default_factory=list)

    def to_json(self, known: set[str] | None = None) -> dict:
        return {"id": self.id, "name": self.name, "branche": self.branche, "description": self.description,
                "templates": [{"id": t.id, "name": t.name, "description": t.description} for t in self.templates],
                "added": known is not None and all(t.id in known for t in self.templates)}


def parse_packs(text: str) -> list[TemplatePack]:
    try:
        o = json.loads(text)
    except ValueError:
        return []
    if not isinstance(o, dict):
        return []
    by_id = {t.id: t for t in tpl.list_from_json(o)}
    out = []
    for i, p in enumerate(o.get("packs") or []):
        if not isinstance(p, dict):
            continue
        items = [by_id[x] for x in p.get("templates") or [] if x in by_id]
        if items:
            out.append(TemplatePack(str(p.get("id") or f"paket{i}"), str(p.get("name") or "").strip() or items[0].name,
                                    p.get("branche") or None, str(p.get("description") or "").strip(), items))
    return out


def builtin_packs() -> list[TemplatePack]:
    try:
        return parse_packs(PACKS_FILE.read_text("utf-8"))
    except OSError:
        return []


def ordered(packs: list[TemplatePack], own: str) -> list[TemplatePack]:
    return sorted(packs, key=lambda p: 0 if p.branche == own else 1 if p.branche == "ALLGEMEIN" else 2)


def templates_from_file(text: str) -> list[tpl.CustomTemplate]:
    """Vorlagen aus einer Datei: alle als eigene, änderbare Vorlagen. ValueError ohne Vorlagen."""
    try:
        o = json.loads(text.lstrip("﻿"))
    except ValueError:
        raise ValueError("Die Datei ist keine Vorlagendatei (JSON).") from None
    if not isinstance(o, dict):
        raise ValueError("Die Datei ist keine Vorlagendatei (JSON).")
    items = [t.copy(origin=tpl.ORIGIN_USER, locked=False, updated_at=0, org_name="") for t in tpl.list_from_json(o)]
    items = [t for t in items if t.used_sections][:MAX_IMPORT]
    if not items:
        raise ValueError("Die Datei enthält keine Vorlagen.")
    return items


def merge(local: list[tpl.CustomTemplate], incoming: list[tpl.CustomTemplate]):
    """(neu, schon vorhanden); gleiche ID wie eine Vorlage der Einrichtung: neue ID."""
    by_id = {t.id: t for t in local}
    added, known, seen = [], [], set()
    for t in incoming:
        if t.id in seen:
            continue
        seen.add(t.id)
        have = by_id.get(t.id)
        if have is None:
            added.append(t)
        elif have.is_org:
            added.append(t.copy(id=tpl.new_id()))
        else:
            known.append(t)
    return added, known


def pack_file(name: str, items: list[tpl.CustomTemplate]) -> str:
    """Eigene Vorlagen als Paketdatei (wie TemplatePacks.toFile)."""
    clean = [t.copy(origin=tpl.ORIGIN_USER, locked=False, updated_at=0, org_name="") for t in items]
    return json.dumps({"version": 1, "templates": [tpl.to_json(t) for t in clean], "pack": {"name": name.strip()[:80]}},
                      ensure_ascii=False, indent=1)


__all__ = ["parse_due", "build", "series", "agenda", "to_text", "weekly", "week_start", "stamp_done",
           "weekly_blocks", "briefing_blocks", "parse_packs", "builtin_packs", "ordered", "templates_from_file",
           "merge", "pack_file", "Briefing", "BriefTask", "Deadline", "WeeklyReview", "TemplatePack"]
