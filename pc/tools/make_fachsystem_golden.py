"""Erzeugt app/src/test/resources/fachsystem_paritaet.json und beschluesse_paritaet.json: Ausgaben von
fachsystem.py (Gliederung, Felder, GDT, FHIR, CSV, JSON) und beschluesse.py (Register, Abstimmung, Fristen).

Beide Seiten (App-Unit-Tests FachsystemTest/DecisionRegisterTest und pc/tests/test_fachsystem.py,
test_beschluesse.py) vergleichen ihre Ausgabe mit diesen Dateien, so bleiben Handy und PC gleich.
Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_fachsystem_golden.py
"""
import json
import sys
from datetime import date
from pathlib import Path
from zoneinfo import ZoneInfo

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parent))

from make_versions_golden import meeting as base_meeting  # noqa: E402
from pkpc import beschluesse as B  # noqa: E402
from pkpc import fachsystem as F  # noqa: E402
from pkpc.model import DecisionState, Meeting, MeetingVersion, Summary, Topic, meeting_to_json  # noqa: E402

RES = Path(__file__).resolve().parents[2] / "app/src/test/resources"
TZ = "Europe/Berlin"
DAY = 24 * 3600 * 1000
NOON = 1795435200000          # 2026-11-23 12:00 UTC

PFLEGE_TEXT = """Datum: 23.11.2026

## Themenfeld 3: Krankheitsbezogene Anforderungen
- Frau Kaiser braucht ab 15. Januar zwei Stunden mehr Betreuung am Tag.
**Maßnahmen:**
Vereinbarte Maßnahmen:
- Antrag beim Kostenträger durch Herrn Brandt bis Freitag.


## Offene Punkte
- Vertretung im März ist offen."""


def meeting() -> Meeting:
    m = base_meeting()
    m.summary.topics.append(Topic("Allgemein", ["Frau Kaiser ist nach dem Sturz wieder mit Rollator mobil.",
                                                "Die Tochter besucht sie täglich.", "Das Wetter war schön."], [0, 1, -1]))
    return m.copy(minute_taker="Anna Becker", versions=[
        MeetingVersion("v1", "pflegebericht", "", "de", "alt", 1795431700000, "q"),
        MeetingVersion("v2", "pflegebericht", "", "de", PFLEGE_TEXT, 1795431800000, "q"),
        MeetingVersion("v3", "hilfeplan", "", "de", "   ", 1795431800000, "q"),
    ])


PATIENT = F.Patient("4711", "Kaiser", "Erna", "3.2.1941")
IDS = ["b-1", "c-1", "p-1"]


def doc_json(d: F.Doc, tz) -> dict:
    return {"kind": d.kind.key, "title": d.title, "author": d.author, "organization": d.organization,
            "participants": d.participants, "fromVersion": d.from_version,
            "sections": [[s.title, s.text] for s in d.sections], "fields": [list(x) for x in F.fields(d, tz)],
            "plain": F.plain_text(d)}


def fachsystem_golden() -> dict:
    tz = ZoneInfo(TZ)
    m = meeting()
    docs = {k.key: F.build(m, k.key, "Sozialstation Nord") for k in F.KINDS}
    pflege, arzt = docs["pflegebericht"], docs["arztbrief"]
    gdt_a = F.GdtOptions("MEDI", "PROTOKI", "03.00", 3, "C:\\GDT\\Pflegebericht.pdf")
    gdt_b = F.GdtOptions("t2med!", "", "02.10", 2, "")
    return {
        "zone": TZ, "meeting": meeting_to_json(m), "organization": "Sozialstation Nord",
        "docs": {k: doc_json(d, tz) for k, d in docs.items()},
        "patient": {"id": PATIENT.id, "lastName": PATIENT.last_name, "firstName": PATIENT.first_name,
                    "birthDate": PATIENT.birth_date},
        "gdt": [
            {"doc": "pflegebericht", "patient": True, "options": vars(gdt_a), "file": F.gdt_file_name(gdt_a),
             "lines": F.gdt_lines(pflege, PATIENT, gdt_a, tz),
             "bytesHex": F.gdt_bytes(pflege, PATIENT, gdt_a, tz).hex()},
            {"doc": "arztbrief", "patient": False, "options": vars(gdt_b), "file": F.gdt_file_name(gdt_b),
             "lines": F.gdt_lines(arzt, F.Patient(), gdt_b, tz),
             "bytesHex": F.gdt_bytes(arzt, F.Patient(), gdt_b, tz).hex()},
        ],
        "ids": IDS,
        "fhir": {"withPatient": F.fhir(pflege, PATIENT, IDS, tz), "without": F.fhir(arzt, F.Patient(), IDS, tz)},
        "csv": F.csv(pflege, PATIENT, tz),
        "json": F.json(pflege, PATIENT, tz),
        "jsonNoPatient": F.json(arzt, F.Patient(), tz),
        "fileBase": {k: F.file_base(d) for k, d in docs.items()},
        "wrap": [[t, w, F.wrap(t, w)] for t, w in (
            ("Kurz", 60), ("Ein etwas längerer Satz, der umbrochen werden muss, weil er nicht passt.", 20),
            ("Donaudampfschifffahrtsgesellschaftskapitän sagt", 10), ("Zeile eins\n\n  Zeile   zwei  ", 60))],
        "normalize": [[t, F.normalize(t)] for t in ("„Zitat“ – ‚so‘ … 5 €\tTab", "Grüße, Straße — ok")],
        "sis": [[t, F.sis_field(t)] for t in ("Braucht Hilfe beim Waschen", "Schmerzen im Knie", "Sturz im Bad",
                                               "Ist zeitlich nicht orientiert", "Wetter", "Tochter kommt",
                                               "Hausnotruf fehlt")],
        "sectionsFromText": [[t, d, [[s.title, s.text] for s in F.sections_from_text(t, d)]] for t, d in (
            (PFLEGE_TEXT, "Pflegebericht"), ("Nur ein Absatz.\nZweite Zeile.", "Bericht"),
            ("# Titel #\nText\nBeurteilung:\nGut.\nDatum: 1.1.2027", "X"))],
        "defaultZiel": {b: F.default_ziel(b).key for b in ("MEDIZIN", "PFLEGE", "SOZIAL", "MITBESTIMMUNG", "ALLGEMEIN", "")},
    }


# ------------------------------------------------------------------ Beschlüsse

def _gremium(mid: str, title: str, when: int, decisions: list[str], refs: list[int] | None = None,
             template: str = "GREMIENSITZUNG", states=None, custom: str | None = None) -> Meeting:
    from pkpc.model import Segment
    return Meeting(id=mid, title=title, created_at=when, status="DONE", template=template, custom_template_id=custom,
                   segments=[Segment(0, 0, 5, "Eröffnung."), Segment(0, 65, 70, "Abstimmung."),
                             Segment(1, 3725, 3730, "Ende.")],
                   summary=Summary("", [], decisions, [], refs or [], []), decision_states=states or [])


def decision_meetings() -> list[Meeting]:
    return [
        _gremium("g1", "BR-Sitzung Oktober", NOON - 40 * DAY, [
            "Der Betriebsrat stimmt der Einstellung von Frau Lange zu (einstimmig, 7 Ja).",
            "Die Dienstvereinbarung Homeoffice wird bis 30.11. überarbeitet.",
            "Antrag auf Sonderurlaub abgelehnt: 2 Ja, 5 Nein, 0 Enthaltungen.",
            "  ",
        ], [1, 0, 2]),
        _gremium("g2", "BR-Sitzung November", NOON - 10 * DAY, [
            "Schulung zum Arbeitsschutz bis Ende Januar organisieren; mehrheitlich beschlossen.",
            "Die Überstundenregelung wird vertagt.",
            "Ja: 4, Nein: 3, Enthaltungen: 1 – Pausenraum wird renoviert.",
        ], [2], states=[DecisionState(B.key("Die Überstundenregelung wird vertagt."), "umgesetzt", "", "erledigt im Dez.", 5),
                        DecisionState(B.key("Ja: 4, Nein: 3, Enthaltungen: 1 – Pausenraum wird renoviert."), "offen",
                                      "2026-11-01", "", 6)]),
        _gremium("t1", "Teamsitzung", NOON - 5 * DAY, ["Neuer Dienstplan gilt ab 1.12.2026."], template="TEAMSITZUNG"),
        _gremium("c1", "Vorstand", NOON - 3 * DAY, ["Haushalt genehmigt."], template="ALLGEMEIN", custom="vorstand-1"),
        _gremium("g0", "BR-Sitzung alt", NOON - 500 * DAY, ["Alter Beschluss bleibt offen."]),
    ]


def entry_list(es) -> list[dict]:
    return [e.to_json() for e in es]


def beschluesse_golden() -> dict:
    today = date(2026, 11, 23)
    ms = decision_meetings()
    new = Meeting(id="neu", title="BR-Sitzung Dezember", created_at=NOON, template="GREMIENSITZUNG")
    m2 = B.with_state(ms[0], B.key(ms[0].summary.decisions[1]), "umgesetzt", None, "Unterschrieben", 99)
    return {
        "today": today.isoformat(), "meetings": [meeting_to_json(m) for m in ms], "new": meeting_to_json(new),
        "votes": [[t, *B.parse_vote(t)] for t in (
            "Einstimmig angenommen.", "Mit 5 Ja-Stimmen, 2 Nein-Stimmen und 1 Enthaltung angenommen.",
            "Ja: 3, Nein: 4 – der Antrag ist damit nicht angenommen.", "Ohne Gegenstimme beschlossen.",
            "3 dafür, 2 dagegen", "Der Punkt wird zurückgestellt.", "Frau Ja kommt morgen.", "12 Ja 0 Nein")],
        "dues": [[t, d, B.parse_due(t, date.fromisoformat(d))] for t, d in (
            ("Bis 31.01. umsetzen", "2026-11-23"), ("bis zum 5.3.27 erledigen", "2026-11-23"),
            ("Frist: 15.11.", "2026-11-23"), ("Spätestens Ende März 2027", "2026-11-23"),
            ("bis Oktober", "2026-11-23"), ("bis November", "2026-11-23"), ("am 31.02. prüfen", "2026-11-23"),
            ("Ohne Frist", "2026-11-23"), ("ab 1.12.2026 gültig", "2026-11-23"), ("Bis Ende Maerz", "2026-11-23"))],
        "keys": [[t, B.key(t)] for t in ("  Der Beschluss: „A“ – gilt!  ", "Straße 12_b", "x" * 130)],
        "register": {
            "all": entry_list(B.register(ms, today)),
            "gremium": entry_list(B.register(ms, today, art_filter="GREMIENSITZUNG")),
            "custom": entry_list(B.register(ms, today, art_filter="custom:vorstand-1")),
            "query": entry_list(B.register(ms, today, query="homeoffice  DIENST")),
            "overdue": entry_list(B.register(ms, today, status=B.OVERDUE)),
            "done": entry_list(B.register(ms, today, status=B.DONE)),
            "dropped": entry_list(B.register(ms, today, status=B.DROPPED)),
            "afterState": entry_list(B.entries(m2, today)),
        },
        "arts": [list(x) for x in B.arts(ms)],
        "openFor": entry_list(B.open_for(new, ms, today)),
        "prompt": [[B.prompt_text(e), B.prompt_text(e, True), B.prompt_owner(e), B.task_id(e)]
                   for e in B.open_for(new, ms, today)],
        "csv": B.csv(B.register(ms, today)),
    }


if __name__ == "__main__":
    RES.mkdir(parents=True, exist_ok=True)
    for name, data in (("fachsystem_paritaet.json", fachsystem_golden()), ("beschluesse_paritaet.json", beschluesse_golden())):
        (RES / name).write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", "utf-8")
        print(RES / name)
