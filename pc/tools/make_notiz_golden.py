"""Erzeugt app/src/test/resources/notiz_paritaet.json: Sprachnotiz-Vorlagen, Titel und Regeln, Ordner (Bereinigung,
JSON), Verlauf eines Ordners und das Meeting-JSON mit kind/folderId (notiz.py / NoteDoc.kt, Folders.kt).

Beide Seiten (App-Unit-Test FoldersTest und pc/tests/test_notiz.py) vergleichen ihre Ausgabe mit dieser Datei,
so bleiben Handy und PC wortgleich. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_notiz_golden.py
"""
import json
import sys
from datetime import date
from pathlib import Path
from zoneinfo import ZoneInfo

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import generator as g, notiz as N, templates as T  # noqa: E402
from pkpc.model import Meeting, Summary, TaskItem, Topic, meeting_from_json, meeting_to_json  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/notiz_paritaet.json"
TZ = "Europe/Berlin"
AT = 1796477400000            # Sa., 05.12.2026 14:30 in Berlin
HEADER = "Besprechung: Notiz\nDatum: Samstag, 05.12.2026\nTeilnehmende: Anna Becker"
BRANCHEN = ["PFLEGE", "SOZIAL", "MEDIZIN", "ALLGEMEIN", "", "UNBEKANNT"]

FOLDERS_IN = [
    {"id": "f1", "name": "  Frau\tMeier \n", "type": "KLIENT", "parentId": "", "createdAt": 1796400000000, "archived": False},
    {"id": "f2", "name": "AG Qualität", "type": "gremium", "createdAt": -5},
    {"id": "f3", "name": "Herr\u0007 Brandt", "type": "zukunft", "parentId": " p1 ", "archived": True},
    {"id": "f1", "name": "doppelt", "type": "klient"},
    {"id": "", "name": "ohne Kennung"},
    {"id": "f4", "name": "   "},
    {"id": "f5", "name": "x" * 90, "type": "projekt", "createdAt": 1796400000001},
    {"id": "f6", "name": "Patient Wolf", "type": " Patient "},
]


def note(mid, at, folder, title, overview, topics, tasks=(), decisions=(), open_points=(), terms=()):
    return Meeting(id=mid, title=title, created_at=at, status="DONE", folder_id=folder, kind=N.KIND_NOTE,
                   expected_speakers=1, custom_template_id="notiz-pflege", template_chosen=True,
                   summary=Summary(overview=overview, topics=[Topic(t, p, [0] * len(p)) for t, p in topics],
                                   decisions=list(decisions), open_points=list(open_points)),
                   tasks=list(tasks), sensitive_terms=list(terms))


def meetings() -> list[Meeting]:
    return [
        note("n2", AT, "f1", "Pflegebericht Frau Meier 05.12.2026 14:30", "Frau Meier war heute unruhig.",
             [("Beobachtung", ["Unruhig am Vormittag.", "Keine Angaben."]), ("Maßnahme", ["Gespräch geführt."]),
              ("Absprachen", [])],
             tasks=[TaskItem("Hausarzt anrufen", "Anna Becker", "Montag", id="t1", ref=0),
                    TaskItem("Erledigtes", "offen", "offen", done=True, id="t2")],
             open_points=["Schlafmedikation klären"], terms=["Frau Meier", "Hausarzt Dr. Roth"]),
        note("n1", AT - 3 * 86400000, "f1", "Pflegebericht Frau Meier 02.12.2026 14:30", "  ",
             [("Beobachtung", ["Gut geschlafen."])], decisions=["Mobilisation zweimal täglich"],
             tasks=[TaskItem("Rollator bestellen", "offen", "Freitag", id="t3", ref=0)], terms=["frau meier"]),
        Meeting(id="m1", title="Teamsitzung", created_at=AT - 86400000, status="DONE", folder_id="f2",
                summary=Summary(overview="Dienstplan besprochen.")),
        Meeting(id="m2", title="Ohne Ordner", created_at=AT, status="DONE"),
    ]


# Aufgaben aus echten Emulator-Läufen (e2e notiz_pflege) und Randfälle: (Text, Verantwortlich, Frist)
TASKS_IN = [
    ("Medikament für Frau Meier geben (mit Verantwortlich: Person 1)", "Person 1", "offen"),
    ("Frau Meyer in den Garten begleiten (mit Verantwortlich: Person 1)", "Person 1", "offen"),
    ("Hausarzt anrufen (mit Verantwortlich: Person 1)", "Person 1", "Montag"),
    ("Mit der Tochter über die Pflege besprechen (verantwortlich: Person 1)", "Person 1", "offen"),
    ("Abgesprochen werden, dass die Frau Meyer am Freitag zum Hausarzt begleitet (verantwortlich: Person 1)", "Person 1", "Freitag"),
    ("Abgesprochen werden, dass der Rollator bis Mittwoch repariert wird (verantwortlich: Person 1)", "Person 1", "Mittwoch"),
    ("Abgesprochen werden, dass die Inkontinenzmaterialien bis Donnerstag nachbestellt werden (verantwortlich: Person 1)",
     "Person 1", "Donnerstag"),
    ("Es wurde vereinbart, dass Herr Brandt den Antrag stellt", "Herr Brandt", "Freitag"),
    ("Es ist abgesprochen, dass die Patientin umgelagert wird", "offen", "offen"),
    ("Abgesprochen wurde, dass der Verband gewechselt wird", "offen", "morgen"),
    ("Blutdruck wurde gemessen", "Person 1", "offen"),
    ("Verband gewechselt (erledigt)", "offen", "offen"),
    ("Ich habe die Tochter bereits informiert", "offen", "offen"),
    ("Wiedervorlage in zwei Wochen", "Anna Becker", "in zwei Wochen"),
    ("hausarzt anrufen.", "offen", "Montag"),
    ("Wunde kontrollieren, verantwortlich: Person 1", "Person 1", "offen"),
    ("Vereinbart: Pflegekasse informieren", "Sprecher 2", "offen"),
    ("Hausarzt bitte bis Montag informieren", "  ", "Montag"),
    ("It was agreed that the GP is called (responsible: Person 1)", "Person 1", "Monday"),
    ("Erledigen", "offen", "offen"),
]
INFINITIVES = ["repariert", "nachbestellt", "begleitet", "umgelagert", "gewechselt", "gemacht", "angerufen", "informiert",
               "nachgeschaut", "abgeholt", "bestellt", "gegeben", "Termin", "ab"]


# Diktat-Sätze: Aufgabe oder keine (aus dem e2e-Szenario notiz_pflege und Grenzfällen)
DICTATION = [
    "Bitte bis Montag beim Hausarzt Doktor Roth wegen der Knieschmerzen anrufen.",
    "Außerdem muss der Rollator bis Mittwoch repariert werden.",
    "Die Inkontinenzmaterialien sind fast aufgebraucht, bitte bis Donnerstag nachbestellen.",
    "Mit der Tochter ist abgesprochen, dass sie Frau Meier am Freitag zum Hausarzt begleitet.",
    "Ich habe das Knie gekühlt und die Schmerzsalbe aufgetragen.",
    "Sie muss viel trinken.",
    "Frau Meier soll sich schonen.",
    "Der Verband muss nicht gewechselt werden.",
    "Ich muss morgen die Tochter anrufen.",
    "Wir müssen die Pflegekasse informieren.",
    "Am Freitag bitte den Pflegedienst Nord benachrichtigen.",
    "Das Rezept muss beim Arzt abgeholt werden.",
    "Morgen muss der Verband gewechselt werden.",
    "Wiedervorlage in zwei Wochen.",
    "Bitte schön.",
    "Danke, bitte.",
    "Der Arzt soll morgen kommen.",
]
DICTATION_DATE = "2026-12-05"
DICTATION_TEXTS = [" ".join(DICTATION[:5]), "Medikamente gegeben. " + DICTATION[8], DICTATION[13]]
MODEL_TASKS = [("Bis Donnerstag nachbestellen", "offen", "Do., 10.12.2026"), ("Tochter über Termin informieren", "offen", "offen"),
               ("Blutzucker kontrollieren", "Anna", "offen")]


def golden() -> dict:
    tz = ZoneInfo(TZ)
    notes = []
    for b in BRANCHEN:
        t = N.template(b)
        rule = g.custom_rule(t)
        notes.append({"branche": b, "templateId": N.template_id(b), "template": T.to_json(t),
                      "title": N.note_title(b, "Frau Meier", AT, tz), "titleNoFolder": N.note_title(b, "  ", AT, tz),
                      "head": g.template_head("\n\n".join([rule, N.RULE]), HEADER),
                      "grammar": g.compact(g.sections_grammar(t.used_sections)),
                      "noteGrammar": g.compact(N.limit_grammar(g.sections_grammar(t.used_sections)))})
    folders = N.folders_from_json(FOLDERS_IN)
    ms = meetings()
    f1 = next(f for f in folders if f.id == "f1")
    empty = N.Folder("leer", "Leerer Ordner", N.TYPE_PROJEKT)
    old = {"id": "alt-1", "title": "Alte Besprechung", "createdAt": 1700000000000, "audioFile": "", "status": "DONE"}
    return {
        "tz": TZ, "at": AT, "header": HEADER, "rule": N.RULE, "ruleEn": N.RULE_EN, "shortSec": N.SHORT_SEC,
        "notes": notes,
        "builtinUnknown": [x for x in ("notiz-", "notiz-xyz", "eigen-1", "") if N.builtin(x) is None],
        "foldersIn": FOLDERS_IN,
        "folders": [N.folder_to_json(f) for f in folders],
        "sorted": [f.id for f in N.sorted_folders(folders)],
        "typeLabels": {t: N.type_label(t) for t in list(N.TYPES) + ["quatsch"]},
        "folderRef": N.folder_ref(f1),
        "meetings": [meeting_to_json(m) for m in ms],
        "entries": [m.id for m in N.entries("f1", ms)],
        "openTasks": [[m.id, t.id] for m, t in N.open_tasks("f1", ms)],
        "counts": N.counts(ms),
        "verlauf": meeting_to_json(N.verlauf(f1, ms, AT + 60000, en=False, tz=tz)),
        "verlaufEn": meeting_to_json(N.verlauf(f1, ms, AT + 60000, en=True, tz=tz)),
        "verlaufOne": meeting_to_json(N.verlauf(next(f for f in folders if f.id == "f2"), ms, AT, tz=tz)),
        "verlaufEmpty": meeting_to_json(N.verlauf(empty, ms, AT, tz=tz)),
        "tasksIn": [{"text": t, "owner": o, "due": d, "id": f"t{i}", "ref": i % 3 - 1} for i, (t, o, d) in enumerate(TASKS_IN)],
        "tasksOut": [{"text": t.text, "owner": t.owner, "due": t.due, "id": t.id, "ref": t.ref}
                     for t in N.clean_tasks([TaskItem(t, o, d, id=f"t{i}", ref=i % 3 - 1) for i, (t, o, d) in enumerate(TASKS_IN)])],
        "infinitives": {w: N.infinitive(w) for w in INFINITIVES},
        "maxTokens": N.MAX_TOKENS,
        "dictation": [{"sentence": s, "task": list(r) if (r := N.dictated_task(s)) else None} for s in DICTATION],
        "dictationDate": DICTATION_DATE,
        "dictationTexts": DICTATION_TEXTS,
        "modelTasks": [{"text": t, "owner": o, "due": d} for t, o, d in MODEL_TASKS],
        "dictatedOut": [{"text": t.text, "owner": t.owner, "due": t.due, "ref": t.ref} for t in N.clean_tasks(N.with_dictated(
            [TaskItem(t, o, d, ref=0) for t, o, d in MODEL_TASKS],
            N.dictated_tasks(DICTATION_TEXTS, date.fromisoformat(DICTATION_DATE))))],
        "oldMeeting": old,
        "oldMeetingOut": meeting_to_json(meeting_from_json(old)),
    }


if __name__ == "__main__":
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print(OUT)
