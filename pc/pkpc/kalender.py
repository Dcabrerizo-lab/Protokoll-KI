"""Aufgabenliste als Datei, ohne Cloud (Kalenderdatei mit Fristen und Folgetermin: extras.ics).

* ``.csv`` (UTF-8 mit BOM, Semikolon): öffnet sich in deutschem Excel direkt als Tabelle und
  lässt sich in Planner, Notion, To Do usw. importieren.
"""
from __future__ import annotations

import csv
import io
import re
from datetime import date, datetime
from pathlib import Path

from . import dates
from .model import Meeting, TaskItem

CSV_HEADER = ["Nr.", "Aufgabe", "Verantwortlich", "Frist (Wortlaut)", "Fällig am", "Fällig (ISO)",
              "Erledigt", "Besprechung", "Datum der Besprechung", "Aufgaben-ID"]


def meeting_date(m: Meeting) -> date:
    return datetime.fromtimestamp(m.created_at / 1000).date()


def due_date(t: TaskItem, m: Meeting) -> date | None:
    """Frist als Datum, z. B. aus „Fr., 05.12.2026“ oder „bis Freitag“; None bei „offen“."""
    if not t.due or not t.due.strip() or t.due.strip().lower() == "offen":
        return None
    return dates.parse(t.due, meeting_date(m))


# ------------------------------------------------------------------ Nächster Termin

_NEXT_TITLE = re.compile(r"n(ä|ae)chste[rns]?\s+(termin|treffen|sitzung|besprechung|gespr(ä|ae)ch)", re.I)
_TIME = re.compile(r"\b([01]?\d|2[0-3])(?:[:.]([0-5]\d))?\s*uhr\b|\b([01]?\d|2[0-3]):([0-5]\d)\b", re.I)


# ------------------------------------------------------------------ .csv

def _cell(v: str) -> str:
    """Keine Formeln in Excel auslösen („=…“, „+…“, „-…“, „@…“)."""
    v = v.replace("\r\n", "\n").replace("\r", "\n")
    return "'" + v if v[:1] in ("=", "+", "-", "@", "\t") else v


def render_tasks_csv(m: Meeting) -> str:
    buf = io.StringIO()
    w = csv.writer(buf, delimiter=";", lineterminator="\r\n", quoting=csv.QUOTE_MINIMAL)
    w.writerow(CSV_HEADER)
    md = meeting_date(m)
    for i, t in enumerate(x for x in m.tasks if x.text.strip()):
        d = due_date(t, m)
        w.writerow([str(i + 1), _cell(t.text.strip()), _cell(t.owner.strip() or "offen"),
                    _cell(t.due.strip() or "offen"), f"{d:%d.%m.%Y}" if d else "",
                    d.isoformat() if d else "", "ja" if t.done else "nein",
                    _cell(m.title.strip() or "Besprechung"), f"{md:%d.%m.%Y}", t.id])
    return buf.getvalue()


def write_tasks_csv(m: Meeting, path: Path) -> Path:
    path = Path(path)
    tmp = path.with_suffix(".tmp.csv")
    tmp.write_bytes(render_tasks_csv(m).encode("utf-8-sig"))
    tmp.replace(path)
    return path
