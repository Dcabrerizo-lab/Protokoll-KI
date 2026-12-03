"""Erzeugt app/src/test/resources/versionen_paritaet.json: Prompts, Belegprüfung, „Meine Aufgaben“ und
Übersetzung der weiteren Fassungen (versions.py).

Beide Seiten (App-Unit-Test VersionsTest und pc/tests/test_versions.py) vergleichen ihre Ausgabe mit
dieser Datei, so bleiben Handy und PC wortgleich. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_versions_golden.py
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import versions as V  # noqa: E402
from pkpc.model import (Meeting, MeetingVersion, Segment, Speaker, Summary, TaskItem, Topic,  # noqa: E402
                        meeting_to_json, version_to_json)

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/versionen_paritaet.json"
DATE = "Montag, 23.11.2026"


def meeting() -> Meeting:
    segs = [
        Segment(0, 0, 6, "Guten Morgen, wir sprechen heute über Frau Kaiser und den Dienstplan."),
        Segment(1, 6, 14, "Frau Kaiser braucht ab 15. Januar zwei Stunden mehr Betreuung am Tag."),
        Segment(0, 14, 20, "Herr Brandt stellt den Antrag beim Kostenträger bis Freitag."),
        Segment(2, 20, 27, "Ich mache den Dienstplan für Februar bis zum 20. Januar."),
        Segment(1, 27, 33, "Offen ist noch, wer die Vertretung im März übernimmt."),
        Segment(2, 33, 40, "Die Tour Nord wird ab März geteilt, das haben wir so beschlossen."),
    ]
    return Meeting(
        id="golden-1", title="Fallbesprechung Wohngruppe Nord", created_at=1795431600000,
        segments=segs, speakers=[Speaker(0, "Anna Becker"), Speaker(1, "Ben Ott"), Speaker(2, "Clara Wiese")],
        summary=Summary(
            "Besprochen wurden der Mehrbedarf von Frau Kaiser und der Dienstplan.",
            [Topic("Fall: Frau Kaiser", ["Ab 15. Januar zwei Stunden mehr Betreuung am Tag.", "Antrag folgt."], [1, 2]),
             Topic("Dienstplan", ["Dienstplan Februar bis 20. Januar."], [3])],
            ["Die Tour Nord wird ab März geteilt."], ["Vertretung im März ist offen."], [5], [4]),
        tasks=[TaskItem("Antrag beim Kostenträger stellen", "Herr Brandt", "Freitag", id="t1", ref=2),
               TaskItem("Dienstplan Februar erstellen", "Clara Wiese", "20.01.2027", id="t2", ref=3),
               TaskItem("Vertretung klären", "alle", "offen", id="t3", ref=4, done=True)],
        sensitive_terms=["Kaiser", "Diabetes"], template="FALLBESPRECHUNG",
    )


CASES = [
    ("rolle", "Leitung", "de", 8192), ("rolle", "Team", "de", 8192), ("rolle", "Angehörige von Frau Kaiser", "de", 8192),
    ("rolle", "Kostenträger", "de", 8192), ("rolle", "Hausmeister", "de", 8192),
    ("kurzfassung", "", "de", 8192), ("email", "", "de", 8192), ("aktenvermerk", "", "de", 8192),
    ("leichte_sprache", "", "de", 8192), ("email", "", "en", 8192),
    ("kurzfassung", "", "de", 2400),        # Transkript gekürzt
    ("aktenvermerk", "", "de", 1500),       # Transkript weggelassen
]

GROUNDING = [
    ("Frau Kaiser bekommt mehr Hilfe. Frau Müller hilft auch. Ab 15. Januar gilt das.", []),
    ("Die Tour Nord wird geteilt. Maria Schulz kommt am 27. März.", []),
    ("Herr Brandt stellt den Antrag. Er wurde am 31. Januar abgelehnt. Das kostet 4500 Euro.", []),
    ("## Worum ging es?\n- Frau Kaiser braucht mehr Hilfe.\n- Der Dienstplan kommt bis 20. Januar.\n\nBetreff: Neue Regelung Nord", []),
    ("Frau [anonym] braucht mehr Hilfe. Frau Kaiser hat Diabetes.", ["Kaiser", "Diabetes"]),
    ("z. B. Dr. Becker meinte: Das ist gut. Ende!", []),
]

REQUESTS = [
    {"kind": "rolle", "role": " Leitung ", "lang": ""}, {"kind": "rolle", "role": "leitung"},
    {"kind": "rolle", "role": ""}, {"kind": "unbekannt"}, {"kind": "uebersetzung", "lang": "EN"},
    {"kind": "uebersetzung", "lang": "de"}, {"kind": "uebersetzung", "lang": "xx"},
    {"kind": "meine_aufgaben", "role": "Clara Wiese"}, {"kind": "kurzfassung", "lang": "xx"}, "kaputt",
]

TRANSLATION_ANSWER = """H0: Minutes
H1: Summary
H2: Topics discussed
H3: Decisions
H4: Open items
H5: Tasks
H6: Responsible
H7: Due
H8: open
TITEL: Case review residential group North
U: The additional needs of Ms Kaiser and the duty roster were discussed.
**T1**: Case: Ms Kaiser
T1.1: From 15 January two more hours of care per day.
T1.2: Application to follow on 31 March.
T2: Duty roster
B1: The North route will be split from March.
O1: Cover in March is open.
A1: Submit application to the funding body
A2: Prepare February duty roster
A3: Clarify cover
X9: ignored"""


def golden() -> dict:
    m = meeting()
    cases = []
    for kind, role, lang, ctx in CASES:
        system, user = V.build_prompt(m, kind, role, lang, DATE, ctx)
        cases.append({"kind": kind, "role": role, "lang": lang, "context": ctx, "system": system, "user": user})
    source = V.protocol_text(m, DATE) + "\n\n" + V.transcript_text(m, 60000)
    ground = []
    for text, forbidden in GROUNDING:
        out, dropped = V.ground(text, source, forbidden)
        ground.append({"text": text, "forbidden": forbidden, "result": out, "dropped": dropped})
    lines = V.translation_lines(m)
    batches = V.translation_batches(lines, 400)
    prompts = [list(V.translate_prompt(b, "de", "en")) for b in batches]
    parsed = V.parse_translation(TRANSLATION_ANSWER, [k for k, _ in lines])
    src = dict(lines)
    accepted = {k: v for k, v in parsed.items() if V.check_translated_line(src[k], v)}
    summary, tasks, text = V.apply_translation(m, accepted)
    tv = MeetingVersion("v-en", "uebersetzung", "", "en", text, 1795431700000, "test", summary, tasks)
    reqs = V.requests_from_json(REQUESTS, "de")
    return {
        "meeting": meeting_to_json(m), "date": DATE, "source": source,
        "cases": cases,
        "grounding": ground,
        "myTasks": [{"person": p, "text": V.my_tasks_text(m, p, DATE)}
                    for p in ("Brandt", "Clara Wiese", "Frau Becker", "Dora")],
        "external": {r: V.is_external(r) for r in ("Angehörige von Frau Kaiser", "Kostenträger", "Leitung", "Team",
                                                     "Eltern", "Jugendamt")},
        "transcriptCut": [[n, V.transcript_text(m, n)] for n in (0, 200, 60000)],
        "redacted": V.redact("Frau KAISER hat Diabetes, kaiserlich.", V.redact_terms(m, "Kostenträger")),
        "budget": [[c, t, b, V.transcript_budget(c, t, b)] for c, t, b in
                   ((8192, 700, 1200), (2048, 900, 1000), (4096, 350, 2000), (100000, 700, 0))],
        "translation": {"lines": [list(x) for x in lines], "batchChars": 400, "batches": [[k for k, _ in b] for b in batches],
                        "prompts": prompts, "answer": TRANSLATION_ANSWER, "parsed": parsed,
                        "accepted": accepted, "version": version_to_json(tv)},
        "requests": {"input": REQUESTS, "output": [V.request_to_json(r) for r in reqs]},
        "labels": [[k, r, lang, V.label(MeetingVersion("x", k, r, lang))] for k, r, lang in
                   (("rolle", "Leitung", "de"), ("kurzfassung", "", "de"), ("email", "", "de"),
                    ("aktenvermerk", "", "de"), ("leichte_sprache", "", "de"), ("meine_aufgaben", "Anna", "de"),
                    ("uebersetzung", "", "en"), ("uebersetzung", "", "uk"))],
        "cleaned": [[raw, V.clean_output(raw)] for raw in
                    ("```\nText [3] mit Beleg [4, 5].\n\n\n\nZweiter Absatz.   \n```", "<think>x</think> Kurz.")],
    }


if __name__ == "__main__":
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print(OUT)
