"""Vergleichsfälle für die iPhone-Logik (ios/Core): das PC-Programm (pc/pkpc) rechnet die erwarteten Ergebnisse,
die Swift-Tests (ios/Core/Tests) müssen genau dasselbe herausbekommen.

    python scripts/ios/gen_fixtures.py           # schreibt ios/Core/Tests/ProtokollCoreTests/Fixtures/*.json
    python scripts/ios/gen_fixtures.py --check   # prüft, ob die Dateien aktuell sind (für pytest)
"""
from __future__ import annotations

import base64
import json
import random
import sys
from datetime import date, datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pc"))

import numpy as np  # noqa: E402

from pkpc import branchen, context, dates, generator as g, team, transcribe as tr, vocabulary as v  # noqa: E402
from pkpc.model import MeetingNote, Segment, Speaker, Summary, TaskItem, Topic  # noqa: E402

OUT = ROOT / "ios/Core/Tests/ProtokollCoreTests/Fixtures"


# ------------------------------------------------------------------ JSON wie Model.swift

def seg_j(s: Segment) -> dict:
    return {"s": s.speaker_id, "a": s.start, "b": s.end, "t": s.text}


def task_j(t: TaskItem) -> dict:
    return {"text": t.text, "owner": t.owner, "due": t.due, "done": t.done, "ref": t.ref, "doneNote": t.done_note}


def summary_j(s: Summary) -> dict:
    return {"overview": s.overview, "topics": [{"title": t.title, "points": t.points, "refs": t.refs} for t in s.topics],
            "decisions": s.decisions, "openPoints": s.open_points, "decisionRefs": s.decision_refs,
            "openPointRefs": s.open_point_refs}


def summary_from(d: dict) -> Summary:
    return Summary(d["overview"], [Topic(t["title"], list(t["points"]), list(t["refs"])) for t in d["topics"]],
                   list(d["decisions"]), list(d["openPoints"]), list(d["decisionRefs"]), list(d["openPointRefs"]))


def note_j(n: MeetingNote) -> dict:
    return {"id": n.id, "at": n.at_sec, "text": n.text, "image": n.image, "ocr": n.ocr, "createdAt": n.created_at}


# ------------------------------------------------------------------ Fristen

def fx_dates() -> list:
    raws = ["Freitag", "bis Freitag", "nächsten Freitag", "Montag nächste Woche", "übernächste Woche Dienstag",
            "nächste Woche", "bis zur nächsten Woche", "in der nächsten Woche", "morgen", "übermorgen", "heute",
            "Ende des Monats", "Monatsende", "Ende nächsten Monats", "Ende der Woche", "Ende nächster Woche",
            "Jahresende", "in zwei Wochen", "in 3 Tagen", "in einem Monat", "in vierzehn Tagen", "in sechs Monaten",
            "15.01.", "15.1.2027", "3.4.27", "31.02.", "1. März", "1 März 2027", "12. Dez", "Ende Januar",
            "Anfang Februar", "Mitte März", "spätestens Ende Juni", "Ende Feb", "offen", "", "  ", "asap",
            "Sonnabend", "Sonntag", "bis Mittwoch, 10 Uhr", "Donnerstag; spätestens", "28. Februar", "29.2.",
            "29.02.2028", "32.01.", "1.13.", "in acht Wochen", "in zehn Tagen", "Ende dieser Woche", "Wochenende",
            "ende des laufenden monats", "Ende dieses Monats", "zum 5. Mai", "am 7.11.", "Jänner 10", "10. Jänner",
            "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Samstag", "irgendwann", "nächste Woche Freitag"]
    meetings = [date(2026, 12, 3), date(2026, 12, 31), date(2027, 1, 1), date(2028, 2, 28), date(2026, 6, 15),
                date(2027, 3, 1), date(2026, 12, 7)]
    return [{"raw": r, "meeting": [m.year, m.month, m.day], "out": dates.resolve(r, m)} for m in meetings for r in raws]


# ------------------------------------------------------------------ Wörterbuch

OWN = ["Yilmaz", "Kowalczyk", "Schmitt", "Meyer", "Haus Sonnenschein", "Ordnungsamt", "Pflegegradmanagement",
       "Dr. Albers", "Nguyen", "Brandt-Özdemir", "SGB XI", "Quartiersbüro"]


def _mutate(rng: random.Random, term: str) -> str:
    w = list(term)
    op = rng.randrange(7)
    if op == 0 and len(w) > 5:                      # Buchstabe weg
        del w[rng.randrange(1, len(w) - 1)]
    elif op == 1 and len(w) > 4:                    # Buchstabe vertauscht
        i = rng.randrange(1, len(w) - 1)
        w[i] = rng.choice("aeinrstlmdkbgpfvwz")
    elif op == 2 and len(w) > 9:                    # getrennt
        i = rng.randrange(4, len(w) - 4)
        return term[:i] + " " + term[i].upper() + term[i + 1:]
    elif op == 3:                                   # klein
        return term.lower()
    elif op == 4:                                   # Genitiv
        return term + "s"
    elif op == 5 and len(w) > 10:                   # abgeschnitten
        return term[:-rng.randrange(1, 4)]
    return "".join(w)


SENTENCES = ["Wir haben über {x} gesprochen.", "Frau {n} kümmert sich um {x} bis Freitag.",
             "{x} ist noch offen, sagt Herr {n}.", "Laut {x} müssen wir das klären, die {y} auch.",
             "Die {x} und die {y} besprechen wir morgen.", "Herr {n}, bitte {x} prüfen!",
             "Das betrifft {x}; außerdem {y}.", "{x}"]
HEARD = ["Jemats", "Kowalschik", "Schmidt", "Maier", "Nujen", "Brand-Össdemir", "Albers", "Müller", "Yilmas"]


def fx_vocabulary() -> dict:
    out = []
    domains: dict[str, list[str]] = {"": []}
    faelle = json.loads((ROOT / "app/src/test/resources/fachkorrektur_faelle.json").read_text("utf-8"))
    for f in faelle:
        dom = branchen.terms(f["branche"], list(branchen.UNTERBEREICHE))
        domains["ALL:" + f["branche"]] = dom
        out.append({"text": f["text"], "own": [], "domain": "ALL:" + f["branche"], "out": v.correct(f["text"], [], dom)})
    rng = random.Random(7)
    for b in branchen.BRANCHEN:
        dom = branchen.terms(b, [u.name for u in branchen.subareas_of(b)])
        pool = dom or OWN
        for _ in range(40 if dom else 15):
            x, y = _mutate(rng, rng.choice(pool)), _mutate(rng, rng.choice(pool))
            text = rng.choice(SENTENCES).format(x=x, y=y, n=rng.choice(HEARD))
            own = rng.sample(OWN, rng.randrange(0, 6))
            domains["SUB:" + b] = dom
            out.append({"text": text, "own": own, "domain": "SUB:" + b, "out": v.correct(text, own, dom),
                        "first": v.correct(text, own, dom, second=False)})
    for text, own in [("Das Ordnungs Amt kommt.", ["Ordnungsamt"]), ("SGB 11", ["Schmitt"]),
                      ("Frau Schmidt übernimmt das.", ["Schmitt"]), ("Herr Maier ruft an.", ["Meyer"]),
                      ("Der Antrag nach sgb xi läuft.", ["SGB XI"]),
                      ("Das Haus Sonnenschain meldet sich.", ["Haus Sonnenschein"]),
                      ("Schmidts Antrag, Schmidt!", ["Schmitt"]), ("Herr Meyer und Herr Maier", ["Maier", "Meyer"]),
                      ("Herr Jemats und Frau Kowalschik kommen.", ["Yilmaz", "Kowalczyk"]),
                      ("Marchen Mogen Termine Wache", ["Marchen", "Mogen", "Termine", "Wache"])]:
        out.append({"text": text, "own": own, "domain": "", "out": v.correct(text, own, [])})
    return {"domains": domains, "cases": out}


def fx_names() -> dict:
    names = ["Yilmaz", "Kowalczyk", "Schmitt", "Meyer", "Nguyen", "Brandt-Özdemir", "Anna Berg", "lisa", "Maier"]
    heard = HEARD + ["Yilmaz", "yilmaz", "Meier", "Mayer", "Schmid", "X", "Kowaltschik", "Brandt", "Nguyen.", "Bitte"]
    sounds = names + heard + ["Thomas", "Philipp", "Schwarz", "Vogt", "Yvonne", "Jana", "Lehmann", "Mohr", "Sophie"]
    texts = ["nach dem SGB 11 und SGB elf", "Sozialgesetzbuch zwölf, SGB-2, SGB 15, sgb drei", "SGB dreizehn",
             "XSGB 5", "SGB 5a"]
    tprompt = ("Wir sprechen über die Hilfeplanung und den Hilfeplänen sowie die Eingliederungshilfe. "
               "Der Pflegegrad wird beantragt; die Pflegekasse zahlt. Kurzzeitpflege und Verhinderungspflege.\n"
               # wohl verhörte Begriffe (nahe_begriffe) und Wörter, die keine Hinweise auslösen dürfen
               "Zwei Angebote für einen gebrauchten neuen Sitzer. Die Tochter fragt nach dem Pflegekart.\n"
               "Die Einstellung ist eigentlich gut, die Eingruppierung auch.")
    return {
        "nameFor": [{"heard": h, "names": names, "out": v.name_for(h, names)} for h in heard],
        "sound": [{"name": s, "out": v.sound(s)} for s in sounds],
        "cologne": [{"text": s, "out": v.cologne_phonetic(s)} for s in sounds + ["Chemnitz", "Xaver", "Pflegegrad",
                                                                                   "Zugewinnausgleich", "Cäcilie"]],
        "sgb": [{"text": t, "out": v.sgb_numerals(t)} for t in texts],
        "forPrompt": [{"text": tprompt, "own": ["Meyer", "  ", "meyer"], "branche": b,
                       "out": v.for_prompt(tprompt, ["Meyer", "  ", "meyer"],
                                           branchen.terms(b, [u.name for u in branchen.subareas_of(b)]))}
                      for b in branchen.BRANCHEN],
        "terms": [{"branche": b, "subareas": [u.name for u in branchen.subareas_of(b)][:2],
                   "out": branchen.terms(b, [u.name for u in branchen.subareas_of(b)][:2])} for b in branchen.BRANCHEN],
    }


# ------------------------------------------------------------------ Generator: Einzelteile

def fx_parse() -> dict:
    sums = [
        '{"zusammenfassung":"Z.","themen":[{"titel":"Umzug","punkte":["Möbel kommen Montag. [1]","Kisten [2, 3]"]}],'
        '"beschluesse":["Wir ziehen um [0]"],"offene_punkte":["Termin? [9]"],"aufgaben":[],"erledigte_aufgaben":[],'
        '"sensible_daten":[]}',
        '```json\n{"zusammenfassung": "A", "themen": [{"titel": "T", "punkte": "einzeln [4]"}], "beschluesse": null}\n```',
        '{"zusammenfassung":"Abgeschnitten","themen":[{"titel":"X","punkte":["a [1]","b',
        '{"zusammenfassung": 5, "themen": [], "beschluesse": [1, true, null, "ok"]}',
        'Antwort: {"zusammenfassung":"Mit Text davor","themen":[]} und danach',
        '{"zusammenfassung":"Zeilen\\nUmbruch","themen":[{"titel":"","punkte":["leer"]},{"titel":"B","punkte":[]}]}',
        '{"zusammenfassung":"Refs","themen":[{"titel":"R","punkte":["[12] vorn","hinten [3]","mitte [5] text"]}]}',
        'kein json',
        '{"zusammenfassung":"Ä Ö Ü ß \\u00e4 \\ud83d\\ude00","themen":[]}',
    ]
    tasks = [
        '{"aufgaben":[{"aufgabe":"Telefonanlage klären [2]","verantwortlich":"Person 1","frist":"Ende Januar"},'
        '{"aufgabe":"Telefonanlage klären","verantwortlich":"Anna","frist":"offen"},'
        '{"aufgabe":"","verantwortlich":"x"},{"aufgabe":"Neu [7]","verantwortlich":"","frist":""}],'
        '"erledigte_aufgaben":[{"aufgabe":"A1","beleg":"[3]"}],"sensible_daten":["Frau Meier","Diagnose F32"]}',
        '{"aufgaben":[{"aufgabe":"Kurz","verantwortlich":"unbekannt","frist":"k.A."},'
        '{"aufgabe":"Lang [1, 2]","verantwortlich":"n/a","frist":"-"}]}',
        '{"aufgaben":[{"aufgabe":"Abgeschnitten","verantwortlich":"Ben"',
        '{"aufgaben": "kein array"}',
    ]
    refs = ["Text [3]", "Text [3, 5]", "[2] vorn", "Text [99]", "Text", "Text [x]", "Satz. [4]", "Mitte [1] hier",
            "Doppelt [1] [2]", "Klammer (3)", "Leer []", "Neg [-1]",
            "Prämie eingeführt. [3]. [4]. [5].", "Audit. [3] [7].", "Prüfen... [3]", "Ende..... [2]"]
    segs = [Segment(0, 0, 3, "Anna, kannst du bitte die Telefonanlage klären?"),
            Segment(1, 3, 6, "Ja, mache ich bis Ende Januar."),
            Segment(0, 6, 9, "Frau Meier braucht noch den Antrag."),
            Segment(2, 9, 12, "Herr Schulz schickt die Unterlagen an Frau Meier."),
            Segment(1, 12, 15, "Ich kümmere mich um die Einladung.")]
    names = {0: "Anna", 1: "Ben"}
    owners = [("Person 1", 0), ("Person 2", 1), ("Anna", 1), ("ich", 4), ("offen", 0), ("Sprecher 3", 3),
              ("Frau Meier", 2), ("Ben", -1), ("", 1), ("Person 9", 2), ("Herr Schulz", 3)]
    dd = [[TaskItem("Telefonanlage klären", "Anna", ref=0), TaskItem("Die Telefonanlage klären", "Ben", ref=1),
           TaskItem("Einladung verschicken", ref=4), TaskItem("einladung verschicken bis Freitag", ref=4),
           TaskItem("Antrag für Frau Meier stellen", ref=2), TaskItem("Unterlagen schicken", "Herr Schulz", ref=3)],
          [TaskItem("Temperatur messen bei Erhöhung über 38,5 Grad", "Person 2", ref=3),
           TaskItem("Temperatur messen um 16 Uhr", "Person 2", "um 16 Uhr", ref=3),
           TaskItem("Bericht für Herrn Hoffmann schreiben", "Frau Lenz", ref=4),
           TaskItem("Bericht für Herrn Schneider schreiben", "Frau Lenz", ref=4)],
          [TaskItem("Herr Barand klärt mit dem Springerpool die verbleibenden zwei Nachtbereitschaften ab und informiert "
                    "Frau Albers bis Mittwoch.", "Herr Barand", "Mi., 09.12.2026", ref=5),
           TaskItem("Zwei Nachtbereitschaften im Januar mit dem Springerpool klären", "Herr Barand", "Mi., 09.12.2026",
                    ref=9),
           TaskItem("Hilfeplan für Lukas schreiben", "Frau Zelig", "Do., 07.01.2027", ref=2),
           TaskItem("Bericht für Lukas schreiben", "Frau Zelig", "Do., 07.01.2027", ref=3)],
          [TaskItem("Drei Möbelangebote einholen bis Freitag", "Frau Becker", "Fr., 11.12.2026", ref=1),
           TaskItem("Telefonanlage mit Anbieter klären bis Ende Januar", "Herr Wagner", "So., 31.01.2027", ref=2),
           TaskItem("Entwurf erstellen bis zur nächsten Sitzung.", "Herr Wagner", "nächste Sitzung", ref=3),
           TaskItem("Antrag stellen, spätestens bis 20.12.2026!", "Frau Schmidt", "So., 20.12.2026", ref=4),
           TaskItem("Kapitel 1 bis 3 lesen bis KW 3", "Anna", "KW 3", ref=5),
           TaskItem("Dienst von Montag bis Freitag", "Ben", "Fr., 11.12.2026", ref=6),
           TaskItem("Genehmigung beantragen bis Ende März", ref=7),
           TaskItem("Bis Freitag melden", "Ben", "Fr., 11.12.2026", ref=8),
           TaskItem("Unterlagen bis 14 Uhr abgeben", "Ben", "um 14 Uhr", ref=9)]]
    return {
        "summary": [{"raw": r, "n": 10, "ok": True, "out": summary_j(g.parse_summary(r, 10))} if _ok(g.parse_summary, r)
                    else {"raw": r, "n": 10, "ok": False} for r in sums],
        "tasks": [{"raw": r, "n": 10, "ok": True, "out": [task_j(t) for t in g.parse_tasks(r, 10)]}
                  if _ok(g.parse_tasks, r) else {"raw": r, "n": 10, "ok": False} for r in tasks],
        "completed": [{"raw": r, "n": 10, "out": [list(x) for x in g.parse_completed(r, 10)]} for r in tasks + sums],
        "sensitive": [{"raw": r, "participants": ["Anna", "Ben"], "out": g.parse_sensitive(r, ["Anna", "Ben"])}
                      for r in tasks + sums],
        "repair": [{"raw": r, "out": g.repair_json(r)} for r in sums + tasks + ['{"a":"b\\', '{"a":[1,2', '"x"', '{}',
                                                                               '{"a":"x","b":{"c":[{"d":"']],
        "splitRef": [{"raw": r, "n": 10, "out": list(g.split_ref(r, 10))} for r in refs],
        "resolveOwner": [{"owner": o, "ref": r, "task": "Antrag stellen",
                          "out": g.resolve_owner(o, r, segs, lambda i: names.get(i, f"Person {i + 1}"), "Antrag stellen")}
                         for o, r in owners],
        "locateRef": [{"task": t, "out": g.locate_ref(t, segs)} for t in
                      ["Telefonanlage klären", "Einladung", "Unterlagen an Frau Meier schicken", "nichts passt", ""]],
        "shorten": [{"text": t, "factor": f, "out": g.shorten_evenly(t, f)} for t in
                    ["\n".join(f"[{i}] Person 1: " + "Wort " * (i % 7 + 3) for i in range(30))] for f in (0.3, 0.5, 0.9, 1.0)],
        "dedupe": [{"tasks": [task_j(t) for t in d], "out": [task_j(t) for t in g.dedupe(d)]} for d in dd],
        "segments": [seg_j(s) for s in segs],
        "names": {str(k): x for k, x in names.items()},
    }


def _ok(fn, r) -> bool:
    try:
        fn(r, 10)
        return True
    except Exception:  # noqa: BLE001
        return False


# ------------------------------------------------------------------ Generator: kompletter Lauf mit Attrappe

class Fake:
    def __init__(self, ctx: int, answers: dict):
        self.context_size = ctx
        self.answers = answers
        self.calls = []

    def count_tokens(self, text):
        return len(text) // 4 + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append({"system": system, "user": user, "maxTokens": max_tokens,
                           "temperature": round(float(temperature), 4), "grammar": grammar})
        if progress:
            progress(0.5)
        return self.answers.get(grammar or "", self.answers.get("*", "- Notiz [0]"))


def _meeting(n: int, seed: int) -> tuple[list[Segment], list[Speaker]]:
    rng = random.Random(seed)
    phrases = ["Wir müssen die Telefonanlage bis Ende Januar klären.", "Frau Meier ruft morgen beim Amt an.",
               "Das Budget für die Renovierung ist beschlossen.", "Kannst du bitte die Einladung verschicken?",
               "Die Pflegekasse hat den Antrag abgelehnt, wir legen Widerspruch ein.", "Ja, das mache ich.",
               "Herr Schulz übernimmt die Abrechnung bis Freitag.", "Offen ist noch der Termin mit dem Träger.",
               "Ich habe die Unterlagen gestern geschickt, das ist erledigt.", "Gut, dann machen wir das so."]
    segs, t = [], 0.0
    for i in range(n):
        d = 2.0 + rng.random() * 6
        segs.append(Segment(rng.randrange(3), round(t, 2), round(t + d, 2), rng.choice(phrases)))
        t += d + 0.3
    return segs, [Speaker(0, "Anna"), Speaker(1, "Ben"), Speaker(2, "Person 3")]


SUM_A = ('{"zusammenfassung":"Die Runde klärt Telefonanlage und Budget.","themen":[{"titel":"Technik",'
         '"punkte":["Telefonanlage bis Ende Januar klären. [0]","Einladung verschicken [3]"]},{"titel":"Finanzen",'
         '"punkte":["Budget beschlossen [2]"]}],"beschluesse":["Budget für Renovierung beschlossen [2]"],'
         '"offene_punkte":["Termin mit dem Träger [7]"],"aufgaben":[],"erledigte_aufgaben":[{"aufgabe":"Unterlagen",'
         '"beleg":"[8]"}],"sensible_daten":["Frau Meier"]}')
TASKS_A = ('{"aufgaben":[{"aufgabe":"Telefonanlage klären [0]","verantwortlich":"Person 1","frist":"Ende Januar"},'
           '{"aufgabe":"Beim Amt anrufen [1]","verantwortlich":"Frau Meier","frist":"morgen"},'
           '{"aufgabe":"Abrechnung übernehmen [6]","verantwortlich":"Herr Schulz","frist":"bis Freitag"},'
           '{"aufgabe":"Einladung verschicken","verantwortlich":"ich","frist":"offen"}],'
           '"erledigte_aufgaben":[{"aufgabe":"Unterlagen schicken","beleg":"[8]"}],"sensible_daten":["Widerspruch"]}')


def fx_generate() -> list:
    from pkpc.generator import OpenTask
    noon = int(datetime(2026, 12, 3, 12, tzinfo=timezone.utc).timestamp() * 1000)
    out = []
    scen = [
        dict(name="kurz", n=12, ctx=16384, want=True),
        dict(name="nur_aufgaben", n=12, ctx=16384, want=False),
        dict(name="lang_map_reduce", n=160, ctx=4096, want=True),
        dict(name="mit_allem", n=40, ctx=8192, want=True, agenda=["Technik", "Finanzen", "Verschiedenes"],
             open_tasks=[OpenTask("k1", "t1", "m0", "Unterlagen schicken", "Ben")], template="TEAM",
             vocabulary=["Telefonanlage", "Pflegekasse"], highlights=[5.0, 40.0], compact=True,
             notes=[MeetingNote("n1", 3.0, "Budget 12.000 €", None, "", 0),
                    MeetingNote("n2", 20.0, "", "notes/a.jpg", "Tafel: Termin 15.1.", 0),
                    MeetingNote("n3", 30.0, "", "notes/b.jpg", "", 0)]),
        dict(name="kaputte_antwort", n=10, ctx=16384, want=True, answers={"sum": '{"zusammenfassung":"Halb',
                                                                         "tasks": "kein json"}),
    ]
    for sc in scen:
        segs, spk = _meeting(sc["n"], len(out) + 1)
        compact = sc.get("compact", False)
        sg = g.compact(g.SUMMARY_GRAMMAR) if compact else g.SUMMARY_GRAMMAR
        tg = g.compact(g.TASKS_GRAMMAR) if compact else g.TASKS_GRAMMAR
        ans = sc.get("answers", {})
        answers = {sg: ans.get("sum", SUM_A), tg: ans.get("tasks", TASKS_A), "*": "- Notiz zu Technik [0]\n- Budget [2]"}
        model = Fake(sc["ctx"], answers)
        gen = g.ProtocolGenerator(model, compact_json=compact)
        steps = []
        try:
            r = gen.generate("Teamrunde Dezember", noon, segs, spk, sc["want"], sc.get("agenda"), sc.get("open_tasks"),
                             sc.get("template", "ALLGEMEIN"), sc.get("vocabulary"), None, sc.get("highlights"),
                             lambda f, t: steps.append([round(f, 4), t]) or True, sc.get("notes"))
            res = {"summary": summary_j(r.summary), "tasks": [task_j(t) for t in r.tasks],
                   "completed": [t.key for t in r.completed], "completedRefs": r.completed_refs,
                   "sensitive": r.sensitive_terms}
            err = None
        except Exception as e:  # noqa: BLE001
            res, err = None, type(e).__name__
        out.append({
            "name": sc["name"], "dateMillis": noon, "ctx": sc["ctx"], "compact": compact, "want": sc["want"],
            "segments": [seg_j(s) for s in segs], "speakers": [{"id": s.id, "name": s.name} for s in spk],
            "agenda": sc.get("agenda") or [], "template": sc.get("template", "ALLGEMEIN"),
            "openTasks": [{"key": t.key, "taskId": t.task_id, "meetingId": t.meeting_id, "text": t.text, "owner": t.owner}
                          for t in sc.get("open_tasks") or []],
            "vocabulary": sc.get("vocabulary") or [], "highlights": sc.get("highlights") or [],
            "notes": [note_j(n) for n in sc.get("notes") or []],
            "answers": answers, "calls": model.calls, "steps": steps, "result": res, "error": err,
        })
    return out


# ------------------------------------------------------------------ Kontext, Markierungen, Vorlagen

def fx_context() -> dict:
    segs, _ = _meeting(20, 99)
    notes = [MeetingNote("a", 0.5, "Erste Notiz\nmit Umbruch", None, "", 0),
             MeetingNote("b", 30.0, "", "notes/x.jpg", "OCR " + "Text " * 200, 0),
             MeetingNote("c", 9999.0, "Ganz am Ende " + "lang " * 150, None, "", 0),
             MeetingNote("d", 12.0, "Foto-Titel", "notes/y.jpg", "", 0),
             MeetingNote("e", 12.0, "", "notes/z.jpg", "", 0),
             MeetingNote("f", 5.0, "  ", None, "", 0)]
    many = [MeetingNote(f"m{i}", i * 3.0, f"Notiz {i}: " + "inhalt " * 30, None, "", 0) for i in range(30)]
    s = summary_from(json.loads(json.dumps(summary_j(g.parse_summary(SUM_A, 20)))))
    tasks = [TaskItem("X", ref=6)]
    marks = [set(), {1}, {0, 5, 19}, {7, 8, 15}, {50}, {2, 3, 4}]
    empty = Summary()
    return {
        "segments": [seg_j(x) for x in segs],
        "promptBlock": [{"notes": [note_j(n) for n in ns], "out": context.prompt_block(ns, segs)} for ns in
                        [notes, many, [], notes[4:5]]],
        "clip": [{"text": t, "limit": n, "out": context.clip(t, n)} for t in
                 ["kurz", "a b c d e f g h i j k l m n o p", "x" * 50, "Wort\n  zwei\n\ndrei  vier, fünf; sechs / sieben"]
                 for n in (5, 12, 30)],
        "highlights": [{"summary": summary_j(base), "marked": sorted(m), "tasks": [task_j(t) for t in tasks],
                        "out": summary_j(context.ensure_highlights(base, segs, m, tasks))}
                       for base in (s, empty) for m in marks],
        "highlighted": [{"highlights": h, "out": sorted(__import__("pkpc.model", fromlist=["x"]).highlighted_segments(segs, h))}
                        for h in [[], [0.1], [5.0, 40.0], [1000.0], [segs[3].end + 2.0], [segs[3].start - 1.0]]],
    }


# ------------------------------------------------------------------ Spracherkennung (Nachbearbeitung)

def fx_align() -> dict:
    rng = random.Random(3)
    toks = ["▁Hallo", "▁zu", "sammen", ".", "▁Wir", "▁treffen", "▁uns", "▁am", " ", "1", "8", ".", "▁Mai", "", "▁",
            "▁ok"]
    ts = [0.1 * i for i in range(len(toks) - 2)]
    words, t = [], 0.0
    vocab = ["Hallo", "Frau", "Herr", "Meier", "das", "ist", "gut.", "Termin", "am", "Freitag?", "Ja.", "Nein!",
             "ok", ",", "Antrag", "Herrn", "Jemats", "bitte"]
    for i in range(160):
        d = 0.15 + rng.random() * 0.4
        gap = rng.choice([0.05, 0.1, 0.2, 0.6, 2.5]) if i else 0.0
        t += gap
        words.append(tr.Word(rng.choice(vocab), round(t, 3), round(t + d, 3)))
        t += d
    turns = []
    s = 0.0
    while s < t:
        e = s + 2 + rng.random() * 8
        turns.append(tr.Turn(round(s, 3), round(min(e, t), 3), rng.randrange(4)))
        s = e + rng.choice([0.0, 0.3, 1.0])
    base = {k: np.array([np.cos(k * 1.3), np.sin(k * 1.3), 0.3 * k, 1.0]) for k in range(4)}

    def embed(a, b):
        if b - a > 9:
            return None
        k = tr.speaker_at((a + b) / 2, turns)
        noise = np.array([np.sin(a * 7.1), np.cos(b * 3.3), np.sin(a + b), np.cos(a * b)]) * 0.35
        # auf 12 Stellen gerundet: cos/sin unterscheiden sich je nach System in der letzten Stelle (Windows)
        return [round(x, 12) for x in (base[k if (int(a * 10) % 5) else (k + 1) % 4] + noise).tolist()]
    emb_log = {}

    def embed_logged(a, b):
        v_ = embed(a, b)
        emb_log[f"{a:.6f}|{b:.6f}"] = v_
        return v_
    refined = {f"{m}|{ms}": tr.refine_speakers(words, turns, embed_logged, merge_above=m, min_speakers=ms)
               for m, ms in [(0.55, 0), (0.0, 0), (0.9, 0), (0.3, 3)]}
    gaps = tr.silent_gaps(words[:40], 0.0, words[39].end + 3)
    heard = [tr.Word("ok", gaps[0][0] + 0.1, gaps[0][0] + 0.3), tr.Word("neu", gaps[0][0] + 0.4, gaps[0][0] + 0.6)] \
        if gaps else []
    W = lambda ws: [[w.text, w.start, w.end] for w in ws]  # noqa: E731
    addr = [tr.Word(x, i * 0.5, i * 0.5 + 0.4) for i, x in enumerate(
        "Guten Tag. Herr Jemats kommt gleich, sagt Frau Meier. Herrn Kowalschik fragen wir. Frau , bitte.".split())]
    names = ["Yilmaz", "Meier", "Kowalczyk"]
    second = [tr.Word("Herr", 0.9, 1.0), tr.Word("Yilmaz", 1.1, 1.6), tr.Word("kommt", 1.7, 2.0)]
    return {
        "tokens": {"tokens": toks, "timestamps": ts, "durations": [0.05] * len(ts), "offset": 10.0,
                   "out": W(tr.tokens_to_words(toks, ts, [0.05] * len(ts), 10.0)),
                   "outNoDur": W(tr.tokens_to_words(toks, ts, None, 10.0))},
        "words": W(words),
        "turns": [[x.start, x.end, x.speaker] for x in turns],
        "segments": [seg_j(x) for x in tr.words_to_segments(words, turns)],
        "segmentsRaw": [seg_j(x) for x in tr.words_to_segments(words, turns, renumber=False)],
        "embeddings": emb_log,
        "refined": refined,
        "gaps": [list(x) for x in gaps],
        "fill": {"gap": list(gaps[0]) if gaps else [0, 0], "heard": W(heard),
                 "out": W(tr.fill_gap(words[:40], gaps[0], heard)) if gaps else []},
        "addressed": {"words": W(addr), "names": names,
                      "unknown": tr.unknown_addressed(addr, lambda w: v.name_for(w, names) is not None),
                      "pieces": [[list(p) for p in tr.context_pieces(addr, i)] for i in range(len(addr))],
                      "second": W(second),
                      "fixed": W(tr.name_from_second_hearing(addr, 1, second, lambda w: v.name_for(w, names)) or [])},
        "windows": [{"total": tot, "out": [list(x) for x in tr.windows(tot, lambda a, b: (a + b) / 2 + 1.7)]}
                    for tot in (10.0, 25.0, 25.04, 26.0, 61.3, 300.0)],
        "turnWindows": [{"turns": [list(x) for x in tw], "total": tot,
                         "out": [list(x) for x in tr.turn_windows(tw, tot)],
                         "outQ": [list(x) for x in tr.turn_windows(tw, tot, quietest=lambda a, b: a + 3.3)]}
                        for tw, tot in [([(0.0, 5.0), (5.1, 70.0), (69.0, 80.0), (90.0, 90.02)], 100.0),
                                        ([(3.0, 4.0)], 4.1), ([], 10.0)]],
        "joinOverlapping": [list(x) for x in tr.join_overlapping(turns[:20])],
        "clean": [{"text": x, "out": tr.clean(x)} for x in
                  ["  Hallo  [Musik]  Welt ", "(Applaus) gut (Lachen hier) ja", "a\n\nb", "[x] (y)"]],
        "hallucination": [{"text": x, "n": n, "out": tr.is_hallucination(x, n)} for x, n in
                          [("Untertitel im Auftrag des ZDF", 16000 * 10), ("Vielen Dank fürs Zuschauen", 16000 * 2),
                           ("ja ja ja ja ja ja ja ja", 16000), ("ja nein ja nein ja nein ja nein", 16000),
                           ("Das ist ein ganz normaler Satz über Musik und Kultur in der Stadt und im Land "
                            "mit vielen Worten", 16000 * 10), ("ok", 100)]
                          # P2026-12-32: dieselben Fälle wie „halluzination“ in regression_paritaet.json
                          + [(c["text"], c["n"]) for c in json.loads((ROOT / "app/src/test/resources/"
                                                                       "regression_paritaet.json").read_text("utf-8"))["halluzination"]]],
    }


# ------------------------------------------------------------------ Team

def fx_team() -> dict:
    k = bytes(range(32))
    tid = "0123456789abcdef"
    ck = team.content_key(k, tid)
    blob = base64.b64encode(bytes(range(100, 112)) + __import__(
        "cryptography.hazmat.primitives.ciphers.aead", fromlist=["AESGCM"]).AESGCM(ck).encrypt(
        bytes(range(100, 112)), json.dumps({"kind": "task", "text": "Äpfel kaufen"}, ensure_ascii=False,
                                           separators=(",", ":")).encode(), f"{tid}/t-1".encode())).decode()
    inv = team.Invite(["https://192.168.1.5:8443", "https://haus.local:8443"], "ab" * 32, tid, "ABCD2345EFGH",
                      team._b64u(k), "Team Pflege & Co ü")
    return {"key": team._b64u(k), "teamId": tid, "contentKey": ck.hex(), "blob": blob,
            "plain": {"kind": "task", "text": "Äpfel kaufen"},
            "invite": {"urls": inv.urls, "fingerprint": inv.fingerprint, "teamId": tid, "code": inv.code,
                       "key": inv.key, "name": inv.name},
            "appLink": team.invite_uri(inv), "webLink": team.web_link("https://haus.local:8443/", inv)}


FIXTURES = {"dates": fx_dates, "vocabulary": fx_vocabulary, "names": fx_names, "parse": fx_parse,
            "generate": fx_generate, "context": fx_context, "align": fx_align, "team": fx_team}


def render() -> dict[str, str]:
    return {f"{k}.json": json.dumps(fn(), ensure_ascii=False, indent=1, sort_keys=True) + "\n" for k, fn in FIXTURES.items()}


def main() -> int:
    files = render()
    if "--check" in sys.argv:
        bad = [n for n, t in files.items() if not (OUT / n).exists() or (OUT / n).read_text("utf-8") != t]
        if bad:
            print("Veraltet:", ", ".join(bad))
            return 1
        return 0
    OUT.mkdir(parents=True, exist_ok=True)
    for n, t in files.items():
        (OUT / n).write_text(t, "utf-8")
    print("geschrieben:", ", ".join(files))
    return 0


if __name__ == "__main__":
    sys.exit(main())
