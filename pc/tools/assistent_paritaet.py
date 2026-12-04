"""Erzeugt app/src/test/resources/assistent_paritaet.json: Besprechungen und erwartete Vorbereitung bzw.
Wochenübersicht (pkpc/assistent.py). Geprüft von tests/test_assistent.py und assistent/AssistentParityTest.kt.

    cd pc && python tools/assistent_paritaet.py
"""
from __future__ import annotations

import json
import sys
from datetime import date, datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import assistent as A  # noqa: E402
from pkpc.model import Meeting, Summary, TaskItem, meeting_to_json  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "app/src/test/resources/assistent_paritaet.json"


def ms(y, mo, d, h=12):
    return int(datetime(y, mo, d, h, tzinfo=timezone.utc).timestamp() * 1000)


def meetings() -> list[Meeting]:
    m1 = Meeting("m1", "Teamsitzung Nord", ms(2026, 11, 19), status="DONE", template="TEAMSITZUNG",
                 summary=Summary(overview="Touren und Dienstplan.", open_points=["Urlaubsplanung 2027 klären", "Neue Software testen"],
                                 decisions=["Die Tour Nord wird ab März geteilt.",
                                            "Herr Wagner erstellt bis 01.12.2026 den Dienstplan."]),
                 tasks=[TaskItem("Angebote einholen", "Frau Becker", "Fr, 27.11.2026", id="t1"),
                        TaskItem("Dienstplan aktualisieren", "offen", "offen", id="t2"),
                        TaskItem("Protokoll verschicken", "Herr Wagner", "offen", True, id="t3", done_at=ms(2026, 12, 1, 10))])
    m2 = Meeting("m2", "Teamsitzung Nord", ms(2026, 12, 1), status="DONE", template="TEAMSITZUNG",
                 summary=Summary(overview="Fahrzeuge.", open_points=["Fahrzeugwartung", "Urlaubsplanung 2027 klären"]),
                 tasks=[TaskItem("Fahrzeuge zur Inspektion bringen", "Herr Wagner", "Mo, 07.12.2026", id="t4"),
                        TaskItem("Schlüssel abgeben", "Frau Becker", "offen", True, id="t5")])
    m3 = Meeting("m3", "Vorstandssitzung Förderverein", ms(2026, 10, 15), status="DONE", template="VEREINSSITZUNG",
                 summary=Summary(overview="Sommerfest und Beitrag.",
                                 decisions=["Das Sommerfest wird organisiert, bis 30.11.2026 Angebote vorlegen.",
                                            "Der Beitrag wurde einstimmig genehmigt."]),
                 tasks=[TaskItem("Kassenprüfung organisieren", "Frau Kaiser", "Do, 10.12.2026", id="t6")])
    m4 = Meeting("m4", "Elterngespräch Familie K.", ms(2026, 12, 2), status="DONE", template="ELTERNGESPRAECH",
                 summary=Summary(overview="Schule und Freizeit."),
                 tasks=[TaskItem("Termin beim Jugendamt vereinbaren", "Frau Becker", "Fr, 04.12.2026", id="t7"),
                        TaskItem("Unterlagen kopieren", "Frau Becker", "offen", True, id="t8", done_at=ms(2026, 11, 20))])
    m5 = Meeting("m5", "Besprechung 03.12.2026", ms(2026, 12, 3, 9), status="RECORDING")
    m6 = Meeting("m6", "Dienstbesprechung Sommer", ms(2026, 8, 1), status="DONE", template="DIENSTBESPRECHUNG",
                 summary=Summary(overview="Sommerplanung."),
                 tasks=[TaskItem("Hitzeschutzplan aushängen", "Herr Wagner", "Di, 01.09.2026", id="t9")])
    return sorted([m1, m2, m3, m4, m5, m6], key=lambda m: -m.created_at)


def brief_json(b: A.Briefing) -> dict:
    return {"title": b.title, "last": b.last.id if b.last else None, "series": [m.id for m in b.series],
            "tasks": [[t.task_id, t.overdue, t.due_date.isoformat() if t.due_date else ""] for t in b.tasks],
            "otherDue": [t.task_id for t in b.other_due],
            "decisions": [[e.meeting_id, e.number, e.overdue] for e in b.decisions],
            "openPoints": b.open_points,
            "deadlines": [[d.date.isoformat(), d.text, d.decision, d.overdue] for d in b.deadlines],
            "agenda": b.agenda, "empty": b.is_empty, "text": A.to_text(b)}


def weekly_json(r: A.WeeklyReview) -> dict:
    ids = lambda ts: [t.task_id for t in ts]  # noqa: E731
    return {"from": r.start.isoformat(), "to": r.end.isoformat(), "week": r.week, "meetings": [m.id for m in r.meetings],
            "newTasks": ids(r.new_tasks), "doneTasks": ids(r.done_tasks), "overdueTasks": ids(r.overdue_tasks),
            "dueNextWeek": ids(r.due_next_week), "decisions": [[e.meeting_id, e.number] for e in r.decisions],
            "overdueDecisions": [[e.meeting_id, e.number] for e in r.overdue_decisions], "empty": r.is_empty}


SCENARIOS = [
    {"name": "titel", "title": "Teamsitzung Nord", "art": None, "agenda": []},
    {"name": "art", "title": None, "art": "VEREINSSITZUNG", "agenda": []},
    {"name": "neueste", "title": None, "art": None, "agenda": []},
    {"name": "termin", "title": "Fallbesprechung Wohngruppe", "art": None, "agenda": ["Neue Klientin", "Verschiedenes"]},
]
WEEKS = ["2026-12-03", "2026-11-26"]


def golden() -> dict:
    ms_ = meetings()
    today = date(2026, 12, 3)
    now = ms(2026, 12, 3, 13)
    out = {"today": today.isoformat(), "now": now, "meetings": [meeting_to_json(m) for m in ms_], "briefings": [], "weeks": []}
    for s in SCENARIOS:
        b = A.build(ms_, today, now, title=s["title"], art=s["art"], event_agenda=s["agenda"])
        out["briefings"].append({**s, "want": brief_json(b)})
    for d in WEEKS:
        out["weeks"].append({"day": d, "want": weekly_json(A.weekly(ms_, date.fromisoformat(d), today))})
    return out


if __name__ == "__main__":
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print("geschrieben:", OUT)
