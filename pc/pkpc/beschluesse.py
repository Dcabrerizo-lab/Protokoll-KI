"""Beschlussregister über alle Besprechungen (oder je Art/Gremium).

Datum, Abstimmungsergebnis, Frist, Quelle, Status (offen/umgesetzt/entfällt) und Suche. Offene Beschlüsse
früherer Sitzungen derselben Art werden zu Beginn der nächsten Sitzung angezeigt und wie offene Aufgaben
dem Protokoll-Prompt mitgegeben (`open_tasks_for`).

Wortgleich mit data/DecisionRegister.kt der App (Prüfung: tests/test_beschluesse.py und
app/src/test/resources/beschluesse_paritaet.json).
"""
from __future__ import annotations

import calendar
import re
from dataclasses import dataclass
from datetime import date, datetime
from pathlib import Path

from .model import DecisionState, Meeting, template_of

OPEN = "offen"
DONE = "umgesetzt"
DROPPED = "entfällt"
OVERDUE = "überfällig"
STATUSES = (OPEN, DONE, DROPPED)
TASK_PREFIX = "beschluss:"

CSV_HEADER = ["Datum", "Besprechung", "Art", "Nr.", "Beschluss", "Abstimmung", "Ergebnis", "Frist",
              "Status", "Stelle in der Aufnahme", "Notiz"]


@dataclass
class Entry:
    meeting_id: str
    meeting_title: str
    created_at: int
    date: str                   # TT.MM.JJJJ der Besprechung
    art: str                    # Vorlage (eingebaut: Name, eigene: "custom:<id>")
    art_label: str
    number: int                 # 1-basiert wie im Protokoll
    text: str
    key: str
    ref: int
    source: str                 # Stelle in der Aufnahme („01:23“)
    vote: str
    result: str                 # angenommen, abgelehnt, vertagt oder leer
    due: str                    # ISO, leer = keine Frist
    status: str
    note: str
    overdue: bool

    def to_json(self) -> dict:
        return {"meetingId": self.meeting_id, "meetingTitle": self.meeting_title, "createdAt": self.created_at,
                "date": self.date, "art": self.art, "artLabel": self.art_label, "number": self.number,
                "text": self.text, "key": self.key, "ref": self.ref, "source": self.source, "vote": self.vote,
                "result": self.result, "due": self.due, "status": self.status, "note": self.note,
                "overdue": self.overdue}


# ------------------------------------------------------------------ Erkennen

_NON_WORD = re.compile(r"[\W_]+")


def key(text: str) -> str:
    """Normalisierter Beschlusstext als Schlüssel (klein, nur Buchstaben/Ziffern, höchstens 120 Zeichen)."""
    return _NON_WORD.sub(" ", text.lower()).strip()[:120].strip()


_L = r"[^\W\d_]"
_YES_A = re.compile(r"(\d{1,4})\s*(?:ja-stimmen|ja-stimme|ja|stimmen dafür|dafür)(?!" + _L + ")")
_YES_B = re.compile(r"(?<!" + _L + r")ja(?:-stimmen)?\s*[:=]\s*(\d{1,4})")
_NO_A = re.compile(r"(\d{1,4})\s*(?:nein-stimmen|nein-stimme|nein|gegenstimmen|gegenstimme|dagegen)(?!" + _L + ")")
_NO_B = re.compile(r"(?<!" + _L + r")nein(?:-stimmen)?\s*[:=]\s*(\d{1,4})")
_ABST_A = re.compile(r"(\d{1,4})\s*(?:enthaltungen|enthaltung)(?!" + _L + ")")
_ABST_B = re.compile(r"(?<!" + _L + r")enthaltung(?:en)?\s*[:=]\s*(\d{1,4})")
_REJECTED = re.compile(r"abgelehnt|nicht angenommen|nicht beschlossen")
_DEFERRED = re.compile(r"vertagt|zurückgestellt")
# Beschluss mit etwas zu tun (sonst gilt er mit der Abstimmung als umgesetzt, z. B. „Haushalt genehmigt“)
_ACTION = re.compile(r"(?<!" + _L + r")(?:wird|werden|soll|sollen|muss|müssen|bis|offen|umsetzen|organisieren|erstellen|"
                     r"prüfen|klären|beschaffen|einführen|beauftragt|überarbeiten|erarbeiten|einladen|informieren|vorlegen)(?!"
                     + _L + ")")
_ACCEPTED = re.compile(r"angenommen|beschlossen|einstimmig|zugestimmt|stimmt zu|stimmen zu|genehmigt|ohne gegenstimme|mehrheitlich")


def _count(t: str, *patterns) -> int | None:
    for p in patterns:
        m = p.search(t)
        if m:
            return int(m.group(1))
    return None


def vote_counts(text: str) -> tuple[int | None, int | None, int | None]:
    """(Ja, Nein, Enthaltungen) aus dem Beschlusstext; None = nicht genannt."""
    t = text.lower()
    return _count(t, _YES_A, _YES_B), _count(t, _NO_A, _NO_B), _count(t, _ABST_A, _ABST_B)


def parse_vote(text: str) -> tuple[str, str]:
    """(Abstimmung, Ergebnis) aus dem Beschlusstext: „einstimmig (7 Ja)“, „5 Ja, 1 Nein, 2 Enthaltungen“."""
    t = text.lower()
    yes = _count(t, _YES_A, _YES_B)
    no = _count(t, _NO_A, _NO_B)
    abst = _count(t, _ABST_A, _ABST_B)
    parts = []
    if yes is not None:
        parts.append(f"{yes} Ja")
    if no is not None:
        parts.append(f"{no} Nein")
    if abst is not None:
        parts.append("1 Enthaltung" if abst == 1 else f"{abst} Enthaltungen")
    counts = ", ".join(parts)
    word = ("einstimmig" if "einstimmig" in t else "ohne Gegenstimme" if "ohne gegenstimme" in t
            else "mehrheitlich" if "mehrheitlich" in t else "")
    vote = f"{word} ({counts})" if word and counts else word or counts
    if _REJECTED.search(t):
        result = "abgelehnt"
    elif _DEFERRED.search(t):
        result = "vertagt"
    elif _ACCEPTED.search(t):
        result = "angenommen"
    elif yes is not None and no is not None:
        result = "angenommen" if yes > no else "abgelehnt"
    else:
        result = ""
    return vote, result


_MONTHS = ["januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober",
           "november", "dezember"]
_DUE_DATE = re.compile(r"(?<!" + _L + r")(?:bis|spätestens|frist|zum|am)\s*:?\s*(?:(?:zum|am|spätestens)\s+)?"
                       r"(\d{1,2})\.\s?(\d{1,2})\.(?:\s?(\d{4}|\d{2})(?!\d))?")
_DUE_MONTH = re.compile(r"(?<!" + _L + r")(?:bis|spätestens|frist)\s*:?\s*(?:(?:zum|ende|spätestens)\s+)*"
                        r"(januar|februar|märz|maerz|april|mai|juni|juli|august|september|oktober|november|dezember)"
                        r"(?:\s+(\d{4}))?")


def _last_day(y: int, mo: int) -> date:
    return date(y, mo, calendar.monthrange(y, mo)[1])


def parse_due(text: str, meeting_date: date) -> str:
    """Frist aus dem Beschlusstext („bis 31.01.“, „bis Ende März 2027“) als ISO-Datum; leer, wenn keine."""
    t = text.lower()
    m = _DUE_DATE.search(t)
    if m:
        d, mo, y = int(m.group(1)), int(m.group(2)), m.group(3) or ""
        try:
            if y:
                return date(2000 + int(y) if len(y) == 2 else int(y), mo, d).isoformat()
            x = date(meeting_date.year, mo, d)
            if x < meeting_date:
                x = date(x.year + 1, mo, d)
            return x.isoformat()
        except ValueError:
            return ""
    m = _DUE_MONTH.search(t)
    if m:
        name = "märz" if m.group(1) == "maerz" else m.group(1)
        mo = _MONTHS.index(name) + 1
        y = m.group(2) or ""
        x = _last_day(int(y) if y else meeting_date.year, mo)
        if not y and x < meeting_date:
            x = _last_day(x.year + 1, mo)
        return x.isoformat()
    return ""


def art(m: Meeting) -> str:
    """Art der Besprechung (Gremium): eingebaute Vorlage oder eigene Vorlage."""
    return f"custom:{m.custom_template_id}" if m.custom_template_id else m.template


def default_label(m: Meeting) -> str:
    return template_of(m.template).label


def local_date(ms: int) -> date:
    return datetime.fromtimestamp(ms / 1000).date()


def display_date(iso: str) -> str:
    try:
        return date.fromisoformat(iso).strftime("%d.%m.%Y")
    except ValueError:
        return iso


def _clock(sec: float) -> str:
    s = max(0, int(sec))
    h, mi, x = s // 3600, s % 3600 // 60, s % 60
    return f"{h}:{mi:02d}:{x:02d}" if h > 0 else f"{mi:02d}:{x:02d}"


# ------------------------------------------------------------------ Register

def entries(m: Meeting, today: date, label=default_label) -> list[Entry]:
    """Beschlüsse einer Besprechung mit Stand."""
    if not m.summary.decisions:
        return []
    day = local_date(m.created_at)
    states = {s.key: s for s in m.decision_states}
    out = []
    for i, raw in enumerate(m.summary.decisions):
        text = raw.strip()
        if not text:
            continue
        k = key(text)
        st = states.get(k)
        vote, result = parse_vote(text)
        due = (st.due.strip() if st and st.due.strip() else "") or parse_due(text, day)
        if st and st.status in STATUSES:
            status = st.status
        elif result == "abgelehnt":
            status = DROPPED
        elif result == "vertagt" or due or _ACTION.search(text.lower()):
            status = OPEN
        else:
            status = DONE
        ref = m.summary.decision_refs[i] if i < len(m.summary.decision_refs) else -1
        source = _clock(m.segments[ref].start) if 0 <= ref < len(m.segments) else ""
        out.append(Entry(m.id, m.title, m.created_at, day.strftime("%d.%m.%Y"), art(m), label(m), i + 1, text, k,
                         ref, source, vote, result, due, status, st.note if st else "",
                         status == OPEN and bool(due) and due < today.isoformat()))
    return out


def register(meetings: list[Meeting], today: date, art_filter: str | None = None, query: str = "",
             status: str | None = None, label=default_label) -> list[Entry]:
    """Alle Beschlüsse, neueste Besprechung zuerst; Filter nach Art, Status (auch „überfällig“) und Suchwörtern."""
    words = [w for w in query.lower().split() if w]
    out = []
    for m in sorted((m for m in meetings if art_filter is None or art(m) == art_filter),
                    key=lambda m: -m.created_at):
        for e in entries(m, today, label):
            if status == OVERDUE and not e.overdue:
                continue
            if status and status != OVERDUE and e.status != status:
                continue
            hay = " ".join([e.text, e.meeting_title, e.vote, e.result, e.art_label, e.note, e.date]).lower()
            if all(w in hay for w in words):
                out.append(e)
    return out


def arts(meetings: list[Meeting], label=default_label) -> list[tuple[str, str]]:
    """Arten (Gremien), die Beschlüsse haben: (art, Anzeigename), häufigste zuerst."""
    groups: dict[str, list[Meeting]] = {}
    for m in meetings:
        if any(d.strip() for d in m.summary.decisions):
            groups.setdefault(art(m), []).append(m)
    items = sorted(groups.items(), key=lambda kv: (-len(kv[1]), label(kv[1][0])))
    return [(k, label(v[0])) for k, v in items]


def open_for(meeting: Meeting, meetings: list[Meeting], today: date, limit: int = 10, days: int = 365,
             label=default_label) -> list[Entry]:
    """Offene Beschlüsse früherer Sitzungen derselben Art: überfällige zuerst, dann die neuesten."""
    start = meeting.created_at - days * 24 * 3600 * 1000
    a = art(meeting)
    cands = [m for m in meetings if m.id != meeting.id and art(m) == a and start <= m.created_at < meeting.created_at]
    out = []
    for m in sorted(cands, key=lambda m: -m.created_at):
        out += [e for e in entries(m, today, label) if e.status == OPEN]
    out.sort(key=lambda e: (not e.overdue, -e.created_at, e.number))
    return out[:limit]


def prompt_text(e: Entry, english: bool = False) -> str:
    """Text für die Liste offener Aufgaben im Protokoll-Prompt."""
    if not e.due:
        due = ""
    elif english:
        due = f" (due {display_date(e.due)}{', overdue' if e.overdue else ''})"
    else:
        due = f" (Frist {display_date(e.due)}{', überschritten' if e.overdue else ''})"
    return ("Implement decision: " if english else "Beschluss umsetzen: ") + e.text + due


def prompt_owner(e: Entry, english: bool = False) -> str:
    return f"decision of {e.date}" if english else f"Beschluss vom {e.date}"


def task_id(e: Entry) -> str:
    return TASK_PREFIX + e.key


def key_of_task_id(tid: str) -> str | None:
    return tid[len(TASK_PREFIX):] if tid.startswith(TASK_PREFIX) else None


def with_state(m: Meeting, k: str, status: str, due: str | None = None, note: str | None = None,
               now: int = 0) -> Meeting:
    """Stand eines Beschlusses setzen (due/note None = unverändert)."""
    old = next((s for s in m.decision_states if s.key == k), None)
    st = DecisionState(k, status, due if due is not None else (old.due if old else ""),
                       note if note is not None else (old.note if old else ""), now)
    return m.copy(decision_states=[s for s in m.decision_states if s.key != k] + [st])


def merge_states(local: list[DecisionState], incoming: list[DecisionState]) -> list[DecisionState]:
    """Der zuletzt geänderte Stand gewinnt."""
    out: dict[str, DecisionState] = {}
    for s in list(local) + list(incoming):
        o = out.get(s.key)
        if o is None or s.changed_at > o.changed_at:
            out[s.key] = s
    return list(out.values())


# ------------------------------------------------------------------ Export

def rows(es: list[Entry]) -> list[list[str]]:
    return [[e.date, e.meeting_title, e.art_label, str(e.number), e.text, e.vote, e.result, display_date(e.due),
             f"{OPEN} ({OVERDUE})" if e.overdue else e.status, e.source, e.note] for e in es]


def csv_cell(s: str) -> str:
    return '"' + s.replace('"', '""') + '"' if any(c in s for c in ';"\n\r') else s


def csv_table(rws: list[list[str]]) -> str:
    """CSV nach RFC 4180 mit Semikolon (deutsches Excel), UTF-8-BOM und CRLF."""
    return "﻿" + "".join(";".join(csv_cell(c) for c in r) + "\r\n" for r in rws)


def csv(es: list[Entry]) -> str:
    return csv_table([CSV_HEADER] + rows(es))


def blocks(es: list[Entry], title: str = "Beschlussregister", organization: str = ""):
    """Blöcke für Word/PDF (export.write_docx/write_pdf)."""
    from .export import Block
    out = [Block("title", text=title, label="Übersicht")]
    if organization:
        out.append(Block("meta", label="Einrichtung", text=organization))
    out.append(Block("meta", label="Stand", text=datetime.now().strftime("%d.%m.%Y")))
    out.append(Block("meta", label="Beschlüsse", text=str(len(es))))
    out.append(Block("table", header=["Datum", "Besprechung", "Beschluss", "Abstimmung", "Frist", "Status"],
                     rows=[[r[0], r[1], f"{r[3]}. {r[4]}", " – ".join(x for x in (r[5], r[6]) if x), r[7], r[8]]
                           for r in rows(es)],
                     weights=[0.12, 0.18, 0.38, 0.14, 0.09, 0.09]))
    return out


def export(es: list[Entry], folder: Path, fmt: str, organization: str = "") -> Path:
    """Register als csv, docx oder pdf in [folder] schreiben."""
    from . import export as ex
    folder.mkdir(parents=True, exist_ok=True)
    base = folder / f"Beschlussregister {datetime.now():%Y-%m-%d}"
    if fmt == "csv":
        p = base.with_suffix(".csv")
        p.write_text(csv(es), "utf-8", newline="")
        return p
    if fmt == "docx":
        return ex.write_docx(blocks(es, organization=organization), base.with_suffix(".docx"))
    return ex.write_pdf(blocks(es, organization=organization), base.with_suffix(".pdf"), "Beschlussregister")
