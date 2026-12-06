"""Beispieldaten für die Store-Bildschirmfotos (Android und iPhone, gleiche Inhalte).

Erfundene Personen und Einrichtungen, keine echten Daten. Format wie meeting.json der Android-App
(von ios/Core Model.swift ebenso gelesen). Aufruf: python3 scripts/store/demo_data.py → schreibt
  app/src/androidTest/assets/store-demo.json  und  ios/App/Resources/Demo/store-demo.json
"""
import json
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def ms(s: str) -> int:
    return int(datetime.strptime(s, "%d.%m.%Y %H:%M").timestamp() * 1000)


def seg(rows):
    out, t = [], 0.0
    for spk, dur, text in rows:
        out.append({"s": spk, "a": round(t, 1), "b": round(t + dur, 1), "t": text})
        t += dur + 0.6
    return out


def task(i, text, owner, due, done=False, ref=-1, note=None):
    d = {"text": text, "owner": owner, "due": due, "done": done, "id": f"demo-t{i}", "ref": ref}
    if note:
        d["doneNote"] = note
    return d


FOLDERS = [
    {"id": "f-meier", "name": "Frau Meier", "type": "klient", "parentId": "", "createdAt": ms("10.11.2026 09:00"), "archived": False},
    {"id": "f-wg", "name": "Wohngruppe Sonnenhof", "type": "projekt", "parentId": "", "createdAt": ms("10.11.2026 09:00"), "archived": False},
    {"id": "f-mav", "name": "MAV", "type": "gremium", "parentId": "", "createdAt": ms("10.11.2026 09:00"), "archived": False},
    {"id": "f-yusuf", "name": "Herr Yusuf", "type": "klient", "parentId": "", "createdAt": ms("10.11.2026 09:00"), "archived": False},
]

team_rows = [
    (0, 7.5, "Guten Morgen zusammen. Wir haben heute drei Punkte: den Dienstplan für Januar, die Weihnachtsfeier und die Neuaufnahme."),
    (1, 8.0, "Zum Dienstplan: Über die Feiertage fehlen uns noch zwei Nachtdienste, am 27. und am 30. Dezember."),
    (2, 5.5, "Den 27. kann ich übernehmen, wenn ich dafür am 2. Januar frei bekomme."),
    (0, 6.0, "Das passt. Mehmet, schaffst du den Plan bis zum 15. Dezember?"),
    (1, 3.5, "Ja, bis zum 15. steht der Plan."),
    (0, 7.0, "Gut. Zur Weihnachtsfeier: Wir feiern am 19. Dezember ab 17 Uhr im Gemeinschaftsraum, mit Bewohnern und Angehörigen."),
    (2, 6.5, "Ich kümmere mich um die Einladungen an die Angehörigen, die gehen bis Freitag raus."),
    (0, 9.0, "Zur Neuaufnahme: Herr Yusuf zieht am 8. Januar ein. Das Zimmer 4 muss vorher gestrichen werden, der Hausmeister ist informiert."),
    (1, 6.0, "Die Bezugsbetreuung würde ich gern übernehmen, ich spreche auch Arabisch."),
    (0, 5.0, "Sehr gut, dann ist das beschlossen. Offen ist noch, wer den Fahrdienst am Einzugstag macht."),
]

meetings = [
    {
        "id": "demo-team", "title": "Teamsitzung Wohngruppe Sonnenhof", "createdAt": ms("03.12.2026 09:00"),
        "durationSec": 2834.0, "audioFile": "", "status": "DONE", "mode": "ERGEBNIS", "template": "TEAMSITZUNG",
        "folderId": "f-wg", "location": "Gemeinschaftsraum", "chair": "Anna Berger", "minuteTaker": "Julia Krause",
        "participants": ["Anna Berger", "Mehmet Yılmaz", "Julia Krause"],
        "agenda": ["Dienstplan Januar", "Weihnachtsfeier", "Neuaufnahme Herr Yusuf"],
        "speakers": [{"id": 0, "name": "Anna Berger"}, {"id": 1, "name": "Mehmet Yılmaz"}, {"id": 2, "name": "Julia Krause"}],
        "segments": seg(team_rows),
        "summary": {
            "overview": "Das Team hat den Dienstplan für Januar, die Weihnachtsfeier am 19. Dezember und die Neuaufnahme von Herrn Yusuf am 8. Januar besprochen. Die offenen Nachtdienste über die Feiertage sind zum Teil besetzt.",
            "topics": [
                {"title": "Dienstplan Januar", "points": ["Zwei Nachtdienste über die Feiertage waren offen (27. und 30.12.).", "Julia Krause übernimmt den 27.12., dafür frei am 02.01.", "Der Plan steht bis zum 15.12."], "refs": [1, 2, 4]},
                {"title": "Weihnachtsfeier", "points": ["19.12. ab 17 Uhr im Gemeinschaftsraum, mit Bewohnern und Angehörigen.", "Einladungen gehen bis Freitag an die Angehörigen."], "refs": [5, 6]},
                {"title": "Neuaufnahme Herr Yusuf", "points": ["Einzug am 08.01., Zimmer 4 wird vorher gestrichen.", "Mehmet Yılmaz übernimmt die Bezugsbetreuung."], "refs": [7, 8]},
            ],
            "decisions": ["Weihnachtsfeier am 19.12. ab 17 Uhr.", "Mehmet Yılmaz wird Bezugsbetreuer von Herrn Yusuf."],
            "openPoints": ["Fahrdienst am Einzugstag (08.01.) noch offen.", "Nachtdienst am 30.12. noch nicht besetzt."],
            "decisionRefs": [5, 9], "openPointRefs": [9, 1],
        },
        "tasks": [
            task(1, "Dienstplan Januar erstellen", "Mehmet Yılmaz", "15.12.2026", ref=4),
            task(2, "Einladungen an die Angehörigen verschicken", "Julia Krause", "04.12.2026", ref=6),
            task(3, "Zimmer 4 streichen lassen", "Hausmeister", "05.01.2027", ref=7),
            task(4, "Fahrdienst für den Einzug klären", "offen", "offen", ref=9),
        ],
        "followUps": [{"taskId": "old-1", "meetingId": "old", "text": "Rauchmelder in allen Zimmern prüfen", "owner": "Hausmeister", "done": True, "ref": 0}],
    },
    {
        "id": "demo-fall", "title": "Fallbesprechung Herr K.", "createdAt": ms("02.12.2026 14:00"),
        "durationSec": 1712.0, "audioFile": "", "status": "DONE", "mode": "ERGEBNIS", "template": "FALLBESPRECHUNG",
        "speakers": [{"id": 0, "name": "Sabine Roth"}, {"id": 1, "name": "Dr. Lena Vogt"}, {"id": 2, "name": "Tom Fischer"}],
        "segments": seg([
            (0, 6.0, "Herr K. ist seit drei Wochen bei uns. Er nimmt die Termine zuverlässig wahr."),
            (1, 7.0, "Medizinisch ist er stabil. Die Einstellung der Medikation ist abgeschlossen."),
            (2, 6.5, "Schwierig ist die Wohnungssuche. Wir sollten den Antrag auf Wohnberechtigungsschein jetzt stellen."),
            (0, 4.5, "Das übernehme ich bis zum 10. Dezember."),
        ]),
        "summary": {
            "overview": "Herr K. hat sich gut eingelebt und ist medizinisch stabil. Schwerpunkt ist jetzt die Wohnungssuche.",
            "topics": [
                {"title": "Aktuelle Lage", "points": ["Termine werden zuverlässig wahrgenommen.", "Medikation ist eingestellt."], "refs": [0, 1]},
                {"title": "Wohnen", "points": ["Antrag auf Wohnberechtigungsschein wird gestellt."], "refs": [2]},
            ],
            "decisions": ["Antrag auf Wohnberechtigungsschein wird gestellt."], "openPoints": [],
            "decisionRefs": [2], "openPointRefs": [],
        },
        "tasks": [task(5, "Antrag auf Wohnberechtigungsschein stellen", "Sabine Roth", "10.12.2026", ref=3)],
        "sensitiveTerms": ["Herr K."],
    },
    {
        "id": "demo-uebergabe", "title": "Dienstübergabe Frühdienst", "createdAt": ms("02.12.2026 06:30"),
        "durationSec": 612.0, "audioFile": "", "status": "DONE", "mode": "ERGEBNIS", "template": "UEBERGABE",
        "speakers": [{"id": 0, "name": "Petra Lang"}, {"id": 1, "name": "Jonas Weber"}],
        "segments": seg([
            (0, 6.0, "Die Nacht war ruhig. Frau Albrecht hat gegen drei Uhr nach Wasser geklingelt."),
            (1, 4.0, "Hat sie ihre Abendmedikation genommen?"),
            (0, 5.5, "Ja, vollständig. Bitte heute den Blutdruck um zehn Uhr kontrollieren."),
        ]),
        "summary": {
            "overview": "Ruhige Nacht. Blutdruckkontrolle bei Frau Albrecht um 10 Uhr.",
            "topics": [{"title": "Frau Albrecht", "points": ["Hat um 3 Uhr nach Wasser geklingelt.", "Abendmedikation vollständig genommen."], "refs": [0, 2]}],
            "decisions": [], "openPoints": [], "decisionRefs": [], "openPointRefs": [],
        },
        "tasks": [task(6, "Blutdruck bei Frau Albrecht kontrollieren", "Jonas Weber", "02.12.2026", done=True, ref=2)],
    },
    {
        "id": "demo-mav", "title": "MAV-Sitzung Dezember", "createdAt": ms("01.12.2026 15:00"),
        "durationSec": 3920.0, "audioFile": "", "status": "DONE", "mode": "ERGEBNIS", "template": "GREMIENSITZUNG",
        "folderId": "f-mav",
        "speakers": [{"id": 0, "name": "Vorsitz"}, {"id": 1, "name": "Schriftführung"}],
        "segments": seg([(0, 6.0, "Ich eröffne die Sitzung, wir sind mit sieben von neun Mitgliedern beschlussfähig."),
                         (1, 6.0, "Zur Dienstvereinbarung mobiles Arbeiten liegt der neue Entwurf vor.")]),
        "summary": {
            "overview": "Die MAV ist beschlussfähig und hat dem Entwurf der Dienstvereinbarung zum mobilen Arbeiten zugestimmt.",
            "topics": [{"title": "Dienstvereinbarung mobiles Arbeiten", "points": ["Neuer Entwurf liegt vor.", "Zustimmung mit 7 Ja-Stimmen."], "refs": [1]}],
            "decisions": ["Zustimmung zum Entwurf (7 Ja, 0 Nein, 0 Enthaltungen)."], "openPoints": [],
            "decisionRefs": [1], "openPointRefs": [],
        },
        "tasks": [task(7, "Stellungnahme an die Dienststellenleitung senden", "Vorsitz", "08.12.2026")],
    },
    {
        "id": "demo-note-meier", "title": "Hausbesuch Frau Meier", "createdAt": ms("03.12.2026 11:40"), "kind": "note",
        "durationSec": 74.0, "audioFile": "", "status": "DONE", "mode": "ERGEBNIS", "template": "ALLGEMEIN", "expectedSpeakers": 1,
        "folderId": "f-meier",
        "speakers": [{"id": 0, "name": "Ich"}],
        "segments": seg([(0, 14.0, "Notiz für Frau Meier: Hausbesuch heute um elf. Die Wohnung ist aufgeräumt, der Kühlschrank gut gefüllt. Frau Meier wünscht Unterstützung beim Antrag auf Pflegegrad. Termin mit dem Pflegestützpunkt bis nächste Woche vereinbaren.")]),
        "summary": {
            "overview": "Hausbesuch am 03.12. Die Versorgung ist gesichert. Frau Meier wünscht Unterstützung beim Antrag auf einen Pflegegrad.",
            "topics": [], "decisions": [], "openPoints": [], "decisionRefs": [], "openPointRefs": [],
        },
        "tasks": [task(8, "Termin beim Pflegestützpunkt vereinbaren", "Ich", "10.12.2026", ref=0)],
    },
    {
        "id": "demo-note-pflegekasse", "title": "Rückruf Pflegekasse", "createdAt": ms("02.12.2026 16:15"), "kind": "note",
        "durationSec": 41.0, "audioFile": "", "status": "DONE", "mode": "ERGEBNIS", "template": "ALLGEMEIN", "expectedSpeakers": 1,
        "folderId": "f-meier",
        "speakers": [{"id": 0, "name": "Ich"}],
        "segments": seg([(0, 9.0, "Pflegekasse hat zurückgerufen: Der Gutachter kommt am 12. Dezember um neun Uhr zu Frau Meier.")]),
        "summary": {"overview": "Begutachtung bei Frau Meier am 12.12. um 9 Uhr.", "topics": [], "decisions": [], "openPoints": [],
                    "decisionRefs": [], "openPointRefs": []},
        "tasks": [task(9, "Frau Meier über den Gutachtertermin informieren", "Ich", "05.12.2026", ref=0)],
    },
]

TEAM = {
    "name": "Wohngruppe Sonnenhof",
    "members": [["a1", "admin", "Anna Berger"], ["m2", "edit", "Mehmet Yılmaz"], ["j3", "edit", "Julia Krause"], ["me", "edit", "Ich"]],
    "me": "me",
    "tasks": [
        ["Dienstplan Januar erstellen", "Mehmet Yılmaz", "15.12.2026", False, "Teamsitzung Wohngruppe Sonnenhof"],
        ["Einladungen an die Angehörigen verschicken", "Julia Krause", "04.12.2026", True, "Teamsitzung Wohngruppe Sonnenhof"],
        ["Fahrdienst für den Einzug klären", "offen", "offen", False, "Teamsitzung Wohngruppe Sonnenhof"],
        ["Getränke für die Weihnachtsfeier bestellen", "Ich", "17.12.2026", False, ""],
    ],
    "messages": [
        ["a1", "Das Protokoll der Teamsitzung ist im Teambereich. Bitte bis Freitag die Aufgaben ansehen.", ms("03.12.2026 10:05")],
        ["m2", "Dienstplan ist in Arbeit, den 30.12. übernehme ich.", ms("03.12.2026 10:21")],
        ["me", "Danke! Ich bestelle die Getränke für die Feier.", ms("03.12.2026 10:24")],
    ],
}


def main():
    data = {"meetings": meetings, "folders": FOLDERS, "team": TEAM}
    text = json.dumps(data, ensure_ascii=False, indent=1)
    for p in [ROOT / "app/src/androidTest/assets/store-demo.json", ROOT / "ios/App/Resources/Demo/store-demo.json"]:
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")
        print(p, len(text))


if __name__ == "__main__":
    main()
