"""Erzeugt app/src/test/resources/branchen_paritaet.json: Branchen-Fassungen (Prompts, Bezeichnungen, Prüfvermerke),
Fristenberechnung (Feiertage, §§ 187/188 BGB, Wochenende), Fristen aus dem Gespräch, Risikohinweise, ICD-10-Vorschläge
und Beschlussprüfung (branchenarbeit.py und versions.py).

Beide Seiten (App-Unit-Test BranchenarbeitTest und pc/tests/test_branchenarbeit.py) vergleichen ihre Ausgabe mit
dieser Datei. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_branchen_golden.py
"""
import json
import sys
from datetime import date, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import branchenarbeit as B  # noqa: E402
from pkpc import versions as V  # noqa: E402
from pkpc.model import Meeting, MeetingVersion, Segment, Speaker, Summary, TaskItem, Topic, meeting_to_json  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/branchen_paritaet.json"
DATE = "Montag, 23.11.2026"
START = date(2026, 11, 23)


def _m(mid, title, texts, speakers=("Anna Becker", "Ben Ott", "Clara Wiese"), decisions=(), tasks=(), participants=(),
       terms=()) -> Meeting:
    segs = [Segment(i % len(speakers), i * 7.0, i * 7.0 + 6.5, t) for i, t in enumerate(texts)]
    return Meeting(id=mid, title=title, created_at=1795431600000, segments=segs,
                   speakers=[Speaker(i, n) for i, n in enumerate(speakers)],
                   summary=Summary("Kurzer Überblick.", [Topic("Thema", [texts[0]], [0])], list(decisions), [], [], []),
                   tasks=list(tasks), participants=list(participants), sensitive_terms=list(terms))


def mav_meeting() -> Meeting:
    return _m("golden-mav", "Sitzung der Mitarbeitervertretung", [
        "Die Dienststellenleitung hat uns am Montag den Antrag zur Einstellung von Frau Demir als Pflegefachkraft geschickt.",
        "Außerdem ist die Eingruppierung von Herrn Lang in die Entgeltgruppe P8 vorgesehen.",
        "Zur ordentlichen Kündigung von Herrn Weber nach der Probezeit gibt es noch keine Stellungnahme.",
        "Die fristlose Kündigung im Fall Schmitz wurde uns heute mitgeteilt.",
        "Frau Arslan soll für sechs Monate in die Tagespflege versetzt werden.",
        "Wir stimmen der Einstellung von Frau Demir zu, einstimmig mit 7 Ja.",
    ], speakers=("Vorsitz", "Schriftführung", "Mitglied"),
        decisions=["Der Einstellung von Frau Demir wird zugestimmt, einstimmig mit 7 Ja."])


def br_meeting() -> Meeting:
    return _m("golden-br", "Betriebsratssitzung", [
        "Der Arbeitgeber will Herrn Krause zum Monatsende kündigen, die Anhörung kam gestern.",
        "Außerdem beantragt der Arbeitgeber die Versetzung von Frau Nowak in die Filiale Süd.",
        "Eine außerordentliche Kündigung steht diesmal nicht an.",
    ])


def recht_meeting() -> Meeting:
    return _m("golden-recht", "Mandantengespräch Kündigung", [
        "Die Kündigung ist Herrn Peters am Freitag zugegangen, wir prüfen eine Kündigungsschutzklage.",
        "Gegen den Bescheid der Familienkasse legen wir Widerspruch ein.",
        "Im zweiten Verfahren kam ein Versäumnisurteil, dagegen muss Einspruch eingelegt werden.",
        "Über eine Berufung reden wir, wenn das Urteil zugestellt ist.",
        "Der Mahnbescheid ist erledigt, da kam kein Widerspruchsbescheid.",
    ], speakers=("Rechtsanwältin Roth", "Herr Peters"))


def pflege_meeting() -> Meeting:
    return _m("golden-pflege-b", "Übergabe Wohnbereich 3", [
        "Wir fangen mit Frau Kaiser an.",
        "Frau Kaiser ist heute Nacht nicht gestürzt, sie war aber unruhig.",
        "Am Steiß hat sie eine Rötung, die wir zweistündlich kontrollieren.",
        "Sie hat nur 700 ml getrunken und klagt über Schmerzen im Knie.",
        "Bei Herrn Yilmaz keine Rötung, keine Schmerzen.",
        "Herr Yilmaz ist gestern beim Toilettengang ausgerutscht und hat die Tabletten am Abend verweigert.",
        "Sein Blutzucker war zu hoch, die Ärztin wurde informiert.",
        "Die Tochter von Herrn Yilmaz kommt morgen.",
        "Allgemein: Im Wohnbereich gab es kein Fieber.",
    ])


def medizin_meeting() -> Meeting:
    return _m("golden-med", "Sprechstunde Herr Yilmaz", [
        "Herr Yilmaz hat einen bekannten Diabetes mellitus Typ 2 und Bluthochdruck.",
        "Es besteht der Verdacht auf eine Lungenentzündung, wir machen ein Röntgenbild.",
        "Eine Depression liegt nicht vor, er schläft aber schlecht, also eine Schlafstörung.",
        "Zustand nach Herzinfarkt vor drei Jahren.",
        "Sein Vater hatte Parkinson.",
        "Wegen der Rückenschmerzen bekommt er Physiotherapie, Diabetes bleibt eingestellt.",
    ], speakers=("Dr. Brandt", "Herr Yilmaz"), terms=["Yilmaz"])


def verein_meeting() -> Meeting:
    return _m("golden-verein", "Mitgliederversammlung Förderverein", [
        "Ich begrüße die anwesenden Mitglieder zur Mitgliederversammlung.",
        "Wir stimmen über den Haushalt und die Satzungsänderung ab.",
    ], speakers=("Vorsitz", "Kasse", "Mitglied A", "Mitglied B"), decisions=[
        "Der Haushalt 2027 wird mit 12 Ja, 3 Nein und 2 Enthaltungen angenommen.",
        "Die Satzungsänderung zu § 5 wird mit 11 Ja und 4 Nein beschlossen.",
        "Die Satzung wird geändert (Beitragsordnung) mit 9 Ja, 3 Nein, 5 Enthaltungen.",
        "Der Vorstand wird einstimmig entlastet.",
        "Die Änderung des Vereinszwecks wird mit 15 Ja beschlossen.",
        "Das Sommerfest findet im Juli statt.",
        "Die Auflösung des Vereins wird mit 5 Ja und 10 Nein abgelehnt.",
    ], participants=["Vorsitz", "Kasse", "Mitglied A", "Mitglied B", "Gast"])


SUBAREA_CASES = [("ALLGEMEIN", []), ("MEDIZIN", []), ("PFLEGE", []), ("SOZIAL", []), ("SOZIAL", ["JUGENDHILFE"]),
                 ("SOZIAL", ["EINGLIEDERUNGSHILFE"]), ("SOZIAL", ["JUGENDHILFE", "BERATUNG"]), ("RECHT", []),
                 ("VERWALTUNG", []), ("MITBESTIMMUNG", []), ("VEREIN", []), ("UNBEKANNT", [])]

PROMPT_CASES = [("sis", ""), ("sis", "Frau Kaiser"), ("teilhabeplan", "Herr Yilmaz"), ("verlaufsbericht", "Frau Kaiser"),
                ("stellungnahme", ""), ("patientenbrief", "Herr Yilmaz"), ("mandantenmemo", ""), ("anhoerung", ""),
                ("bescheid_bausteine", ""), ("mitgliederinfo", ""), ("fortbildungsnachweis", "")]

LABELS = [("sis", ""), ("sis", " Frau Kaiser "), ("fristen", ""), ("fristen", "mvg-ekd"), ("fristen", "auto"),
          ("beschlusspruefung", "12/30/50%"), ("risikohinweise", "Herr Yilmaz"), ("icd_vorschlaege", ""),
          ("fortbildungsnachweis", ""), ("stellungnahme", "Einstellung Frau Demir")]

REQUESTS = [{"kind": "fristen", "role": "MAVO"}, {"kind": "fristen"}, {"kind": "beschlusspruefung", "role": "12/30/10"},
            {"kind": "sis", "role": "Frau Kaiser"}, {"kind": "sis", "role": "frau kaiser"}, {"kind": "icd_vorschlaege"},
            {"kind": "risikohinweise"}, {"kind": "fortbildungsnachweis"}, {"kind": "tagesordnung"}]

FINISH = [("patientenbrief", "## Warum waren Sie bei uns?"), ("bescheid_bausteine", "## Sachverhalt"),
          ("stellungnahme", "Betreff: Stellungnahme"), ("stellungnahme", "Entwurf – vom Gremium zu beschließen\n\nBetreff: x"),
          ("sis", "## 1. Kognitive und kommunikative Fähigkeiten")]

VOTES = ["5 Ja, 2 Nein", "3 Ja, 3 Nein, 1 Enthaltung", "Satzungsänderung mit 9 Ja und 3 Nein", "Satzungsänderung mit 8 Ja und 3 Nein",
         "einstimmig angenommen", "ohne Gegenstimme", "Zweckänderung einstimmig", "Antrag angenommen",
         "Auflösung des Vereins: Ja: 20, Nein: 6", "Neufassung der Satzung: 0 Ja, 0 Nein"]

QUORUMS = ["12/30/50%", "12/30/10", "8/30/50%", "12//50%", "", "abc/30/x", "7/ 20 / 7", "0/0/0", "12/30/1000000"]

PERIODS = [(date(2026, 11, 23), 1, "wochen"), (date(2026, 1, 31), 1, "monate"), (date(2028, 1, 31), 1, "monate"),
           (date(2026, 12, 23), 3, "tage"), (date(2026, 3, 31), 2, "monate"), (date(2026, 12, 31), 1, "monate")]


def _task(t: TaskItem) -> dict:
    return {"text": t.text, "owner": t.owner, "due": t.due, "id": t.id, "ref": t.ref, "edited": t.edited}


def fristen_cases() -> list:
    out = []
    for m, branche, role in ((mav_meeting(), "MITBESTIMMUNG", "MVG-EKD"), (mav_meeting(), "MITBESTIMMUNG", "MAVO"),
                             (mav_meeting(), "MITBESTIMMUNG", ""), (br_meeting(), "MITBESTIMMUNG", "BetrVG"),
                             (br_meeting(), "MITBESTIMMUNG", ""), (recht_meeting(), "RECHT", ""),
                             (pflege_meeting(), "MITBESTIMMUNG", "")):
        for start in (START, date(2026, 12, 19), date(2026, 3, 28)):
            text, tasks = B.fristen_text(m, branche, role, start)
            out.append({"meeting": m.id, "branche": branche, "role": role, "start": start.isoformat(), "text": text,
                        "tasks": [_task(t) for t in tasks]})
    return out


def computes() -> list:
    out = []
    starts = [START + timedelta(days=d) for d in range(0, 40, 3)] + [date(2027, 3, 19), date(2027, 4, 26), date(2027, 12, 22)]
    for r in B.REGELN:
        for s in starts:
            end, safe, note = B.compute(r, s)
            out.append([r.id, s.isoformat(), end.isoformat(), safe.isoformat(), note])
    return out


def golden() -> dict:
    meetings = [mav_meeting(), br_meeting(), recht_meeting(), pflege_meeting(), medizin_meeting(), verein_meeting()]
    pm = pflege_meeting()
    prompts = []
    for kind, role in PROMPT_CASES:
        for m in (pm, medizin_meeting()):
            for ctx in (8192, 2400):
                system, user = V.build_prompt(m, kind, role, "de", DATE, ctx)
                prompts.append({"meeting": m.id, "kind": kind, "role": role, "context": ctx, "system": system, "user": user})
    return {
        "meetings": [meeting_to_json(m) for m in meetings],
        "date": DATE,
        "kinds": [[b, s, B.kinds_for(b, s)] for b, s in SUBAREA_CASES],
        "allKinds": list(V.KINDS),
        "prompts": prompts,
        "labels": [[k, r, V.label(MeetingVersion("x", k, r, "de"))] for k, r in LABELS],
        "requests": {"input": REQUESTS, "output": [V.request_to_json(r) for r in V.requests_from_json(REQUESTS, "de")]},
        "finish": [[k, t, V.finish(k, t)] for k, t in FINISH],
        "external": [[k, r, V.is_external_for(k, r)] for k, r in
                     (("mitgliederinfo", ""), ("verlaufsbericht", "Kostenträger"), ("stellungnahme", ""),
                      ("patientenbrief", "Herr Yilmaz"), ("rolle", "Kostenträger"))],
        "easter": [[y, B.easter(y).isoformat()] for y in range(2024, 2036)],
        "holidays": [[y, sorted(d.isoformat() for d in B.holidays(y))] for y in (2026, 2027, 2028)],
        "periods": [[s.isoformat(), n, u, B.add_period(s, n, u).isoformat()] for s, n, u in PERIODS],
        "computes": computes(),
        "detectLaw": [[m.id, B.detect_law(m)] for m in meetings],
        "normalizeLaw": [[r, B.normalize_law(r)] for r in ("BetrVG", "betrvg", " MVG EKD", "mvgekd", "MAVO", "auto", "")],
        "fristen": fristen_cases(),
        "risiko": [[m.id, p, B.risikohinweise_text(m, p)] for m, p in
                   ((pm, ""), (pm, "Herr Yilmaz"), (pm, "Frau Kaiser"), (pm, "Herrn Otto"), (medizin_meeting(), ""),
                    (mav_meeting(), ""))],
        "icd": [[m.id, p, B.icd_text(m, p)] for m, p in ((medizin_meeting(), ""), (medizin_meeting(), "Herr Yilmaz"),
                                                          (pm, ""), (recht_meeting(), ""))],
        "votes": [[v, B.check_vote(v)] for v in VOTES],
        "quorums": [[q, list(B.parse_quorum(q))] for q in QUORUMS],
        "verein": [[q, B.beschlusspruefung_text(verein_meeting(), q)] for q in QUORUMS[:6]],
        "generate": [[m.id, k, r, *(lambda x: [x[0], [_task(t) for t in x[1]]])(B.generate_text(m, k, r))] for m, k, r in
                     ((pm, "risikohinweise", ""), (medizin_meeting(), "icd_vorschlaege", ""),
                      (verein_meeting(), "beschlusspruefung", "17/40/25%"))],
    }


if __name__ == "__main__":
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print(OUT)
