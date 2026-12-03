"""Erzeugt app/src/test/resources/versionen_paritaet.json: Prompts, Belegprüfung, „Meine Aufgaben“,
Übersetzung und Fachsystem-Entwürfe (Pflegebericht, Hilfeplan, Arztbrief, Übergabe; Text fürs
Fachsystem und Felder) der weiteren Fassungen (versions.py).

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


def pflege_meeting() -> Meeting:
    """Dienstübergabe mit zwei Bewohnern (Frau Kaiser, Herr Yilmaz), Medikament und Trinkmenge."""
    segs = [
        Segment(0, 0, 6, "Wir beginnen mit Frau Kaiser aus Wohnbereich 2."),
        Segment(1, 6, 14, "Frau Kaiser hat heute Nacht unruhig geschlafen und war morgens verwirrt."),
        Segment(0, 14, 20, "Laut Hausarzt bekommt sie weiter 5 mg Ramipril am Morgen."),
        Segment(1, 20, 27, "Sie hat gestern nur 800 ml getrunken, wir bieten öfter Getränke an."),
        Segment(2, 27, 33, "Herr Yilmaz ist gestern im Bad gestürzt, ohne sichtbare Verletzung."),
        Segment(2, 33, 40, "Dr. Brandt schaut sich Herrn Yilmaz am Donnerstag an."),
        Segment(0, 40, 47, "Die Tochter von Herrn Yilmaz wird informiert, das übernimmt Clara bis heute Abend."),
    ]
    return Meeting(
        id="golden-pflege", title="Übergabe Wohnbereich 2", created_at=1795431600000, segments=segs,
        speakers=[Speaker(0, "Anna Becker"), Speaker(1, "Ben Ott"), Speaker(2, "Clara Wiese")],
        summary=Summary(
            "Besprochen wurden Frau Kaiser und Herr Yilmaz.",
            [Topic("Frau Kaiser", ["Unruhige Nacht, morgens verwirrt.", "Trinkmenge 800 ml, Getränke öfter anbieten."], [1, 3]),
             Topic("Herr Yilmaz", ["Sturz im Bad ohne sichtbare Verletzung.", "Dr. Brandt kommt am Donnerstag."], [4, 5])],
            [], [], [], []),
        tasks=[TaskItem("Tochter von Herrn Yilmaz informieren", "Clara Wiese", "heute Abend", id="p1", ref=6),
               TaskItem("Getränke öfter anbieten", "alle", "offen", id="p2", ref=3)],
        sensitive_terms=["Kaiser", "Yilmaz", "Ramipril", "Sturz"], template="FALLBESPRECHUNG",
    )


FACH_CASES = [
    ("pflegebericht", "", "de", 8192), ("pflegebericht", "Frau Kaiser", "de", 8192), ("hilfeplan", "", "de", 8192),
    ("hilfeplan", "Klientin Frau Kaiser", "de", 8192),    # „Klientin“: trotzdem intern, keine Anonymisierung
    ("arztbrief", "Herr Yilmaz", "de", 8192), ("uebergabe_bericht", "", "de", 8192),
    ("uebergabe_bericht", "Wohnbereich 2", "de", 2400),
]

# (Text, medizinisch streng, role für die Eingrenzung)
FACH_GROUNDING = [
    ("Frau Kaiser bekommt 5 mg Ramipril. Sie bekommt 10 mg Ramipril.", True, ""),
    ("Frau Kaiser hat Diabetes. Sie war morgens verwirrt. Sie trank 800 ml.", True, ""),
    ("Frau Kaiser hat Diabetes. Sie war morgens verwirrt. Sie trank 800 ml.", False, ""),
    ("Herr Yilmaz bekommt Ibuprofen. Er bekommt Metoprolol. Er ist im Bad gestürzt.", True, ""),
    ("Gabe von 2 IE Insulin. Trinkmenge 1,5 l.", True, ""),
    ("Ramipril-Gabe am Morgen. Sie trank 800 ML. Kein Hinweis auf Gastritis. 2 Tbl. Ramipril.", True, ""),
    ("## Frau Kaiser\n- Sie war verwirrt.\n\n## Herr Yilmaz\n- Er ist im Bad gestürzt.\n- Keine Verletzung.\n"
     "## Offene Aufgaben\n- Getränke öfter anbieten.", False, "Frau Kaiser"),
    ("Frau Kaiser trinkt wenig. Anders als Herr Yilmaz schläft sie schlecht. Clara informiert die Tochter.", False,
     "Frau Kaiser"),
    ("Frau K. war unruhig. Frau Y. ist gestürzt. Sie trank 800 ml.", False, "Frau Kaiser"),
    ("Frau Kaiser trinkt wenig. Anders als Herr Yilmaz schläft sie schlecht. Clara informiert die Tochter.", False,
     "Wohnbereich 2"),
    ("Herr Yilmaz ist gestürzt. Dr. Brandt kommt am Donnerstag. Frau Kaiser war verwirrt.", True, "Herrn Yilmaz"),
]

FACH_ROLES = ("Frau Kaiser", "Frau M.", "Kaiser", "Wohnbereich 2", "Herrn Yilmaz", "Hr. Ott", "")

FACH_TEXTS = [
    "Entwurf – ärztlich zu prüfen\n\n## Anlass\n- Sturz im Bad [4].\n## Anamnese und Verlauf:\n- **Keine** sichtbare "
    "Verletzung, *keine* Schmerzen [4, 5].\n## Procedere\n- Dr. Brandt kommt am Donnerstag.\n  - Tochter informieren.\n"
    "## Sonstiges\n- Siehe [Hinweis](https://example.org/a).",
    "Datum: Montag, 23.11.2026\n\nFrau Kaiser hat unruhig geschlafen. Sie war morgens verwirrt. Laut Hausarzt bekommt "
    "sie weiter 5 mg Ramipril am Morgen. Sie hat gestern nur 800 ml getrunken.\n\n---\n\n> Getränke öfter anbieten.",
    "```\n# Übergabe\n### Frau Kaiser\n1. Unruhige Nacht\n* Trinkmenge 800 ml\n\n\n\n`Code` bleibt Text.\n```",
]
FACH_LIMITS = [(None, "plain", False), (None, "label", True), (90, "plain", False), (90, "plain", True),
               (60, "label", False), (12, "plain", False), (5, "plain", False)]

FIELD_TEXTS = [
    ("hilfeplan", "", "## Ausgangslage\n- Frau Kaiser lebt in Wohnbereich 2.\n## Ziele\n- keine Angaben\n"
                      "## Vereinbarte Hilfen\n- Getränke öfter anbieten.\n## Nächster Termin\n- Donnerstag\n"
                      "## Ziele\n- Mehr trinken.\n## Sonstiges\n- Tochter informieren."),
    ("arztbrief", "Herr Yilmaz", FACH_TEXTS[0]),
    ("pflegebericht", "Frau Kaiser", FACH_TEXTS[1]),
    ("pflegebericht", "", "Datum: Montag, 23.11.2026\n## Frau Kaiser\n- Unruhige Nacht.\n## Herr Yilmaz\n- Sturz im Bad."),
    ("uebergabe_bericht", "", "Kurzer Überblick.\n## Frau Kaiser\n- Verwirrt.\n## Offene Aufgaben\n- Tochter informieren."),
    ("aktenvermerk", "", "Datum: Montag\nAnwesend: Anna, Ben\nBetreff: Übergabe\nAktenvermerk über die Übergabe."),
    ("email", "", "Betreff: Übergabe\n\nHallo zusammen,\nkurz die Ergebnisse."),
    ("kurzfassung", "", "Fünf Sätze. Noch einer."),
]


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
    {"kind": "pflegebericht"}, {"kind": "arztbrief", "role": "Frau Kaiser"}, {"kind": "arztbrief", "role": "frau kaiser"},
    {"kind": "uebergabe_bericht", "role": "Wohnbereich 2"}, {"kind": "hilfeplan", "lang": "en"},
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


def _pf(pf):
    return None if pf is None else {"allowed": sorted(pf.allowed), "others": list(pf.others)}


def fach() -> dict:
    m = pflege_meeting()
    source = V.protocol_text(m, DATE) + "\n\n" + V.transcript_text(m, 60000)
    cases = []
    for kind, role, lang, ctx in FACH_CASES:
        system, user = V.build_prompt(m, kind, role, lang, DATE, ctx)
        cases.append({"kind": kind, "role": role, "lang": lang, "context": ctx, "system": system, "user": user})
    ground = []
    for text, medical, role in FACH_GROUNDING:
        out, dropped = V.ground(text, source + "\n" + role, [], medical, V.person_filter(m, role, source))
        ground.append({"text": text, "medical": medical, "role": role, "result": out, "dropped": dropped})
    plain = []
    for text in FACH_TEXTS:
        for limit, style, crlf in FACH_LIMITS:
            plain.append({"text": text, "maxChars": limit, "style": style, "crlf": crlf,
                          "result": V.to_fachsystem_text(text, limit, style, crlf)})
    fields = [{"kind": k, "role": r, "text": t,
               "fields": [list(f) for f in V.field_map(MeetingVersion("x", k, r, "de", t))]} for k, r, t in FIELD_TEXTS]
    return {
        "meeting": meeting_to_json(m), "source": source, "cases": cases, "grounding": ground,
        "personTerms": V.person_terms(m, source),
        "personFilter": [{"role": r, "filter": _pf(V.person_filter(m, r, source))} for r in FACH_ROLES],
        "plain": plain, "fields": fields,
        "finish": [[k, t, V.finish(k, t)] for k, t in (("arztbrief", "## Anlass\n- Sturz."),
                                                       ("arztbrief", V.ARZTBRIEF_MARK + "\n\n## Anlass"),
                                                       ("pflegebericht", "- Sturz."))],
    }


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
                    ("uebersetzung", "", "en"), ("uebersetzung", "", "uk"), ("pflegebericht", "", "de"),
                    ("pflegebericht", " Frau M. ", "de"), ("hilfeplan", "", "de"), ("arztbrief", "Herr Yilmaz", "de"),
                    ("uebergabe_bericht", "Wohnbereich 2", "de"))],
        "cleaned": [[raw, V.clean_output(raw)] for raw in
                    ("```\nText [3] mit Beleg [4, 5].\n\n\n\nZweiter Absatz.   \n```", "<think>x</think> Kurz.")],
        "fach": fach(),
    }


if __name__ == "__main__":
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print(OUT)
