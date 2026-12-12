"""Erzeugt app/src/test/resources/aufgaben_paritaet.json (und die gleiche Datei für das iPhone): regelbasierte
Nachbearbeitung der Aufgaben des Sprachmodells (ProtocolGenerator.kt / generator.nachbearbeiten / Swift
ProtocolGenerator.nachbearbeiten): übersehene Zusagen ergänzen, Fristen nur aus dem Gespräch, Sprecherpräfix
entfernen, Ein-Wort- und inhaltsleere Aufgaben verwerfen. App-Unit-Test TaskRulesParityTest, pc/tests/test_aufgaben.py
und ParityTests.testTaskRules vergleichen ihre Ausgabe mit dieser Datei. Nur nach einer gewollten Änderung neu
erzeugen:
    cd pc && python3 tools/make_aufgaben_golden.py
"""
import json
import sys
from datetime import date
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import generator as G  # noqa: E402
from pkpc.model import Segment  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "app/src/test/resources/aufgaben_paritaet.json"
IOS = ROOT / "ios/Core/Tests/ProtokollCoreTests/Fixtures/aufgaben_paritaet.json"


def raw(*tasks: tuple[str, str, str]) -> str:
    return json.dumps({"aufgaben": [{"aufgabe": a, "verantwortlich": v, "frist": f} for a, v, f in tasks],
                       "erledigte_aufgaben": [], "sensible_daten": []}, ensure_ascii=False)


# (Name, Besprechungsdatum, Segmente [(Sprecher, Text)], Antwort des Sprachmodells)
CASES = [
    ("Zusagen vergessen: Bitte mit Antwort, Selbstverpflichtung, Zuweisung in dritter Person", "2026-11-23",
     [(0, "Guten Morgen zusammen, wir beginnen mit dem Umzug der Wohngruppe."),
      (0, "Herr Wolf, können Sie bitte bis Freitag drei Angebote für den Umzug einholen?"),
      (1, "Ja, mache ich."),
      (2, "Ich kümmere mich um die Raumbuchung für den Workshop im Januar."),
      (0, "Frau Albers organisiert die Einweisung der neuen Kolleginnen und bestellt die Dienstkleidung."),
      (0, "Gut, dann machen wir das so.")],
     raw(("Drei Angebote für den Umzug einholen [1]", "Herr Wolf", "Freitag"))),
    ("Frist erfunden, Frist im Beleg, Monat ergänzt, Vergangenes", "2026-11-23",
     [(0, "Frau Kaiser, schreiben Sie bitte den Elternbrief bis zum zwanzigsten Dezember."),
      (1, "In Ordnung."),
      (0, "Die Telefonanlage müssen wir bis Ende Januar klären, das übernimmt Herr Brandt."),
      (0, "Den Hausmeister rufe ich in zwei Wochen noch einmal an."),
      (1, "Gut."),
      (2, "Den Dienstplan hänge ich aus.")],
     raw(("Elternbrief schreiben [0]", "Frau Kaiser", "offen"),
         ("Telefonanlage klären [2]", "Herr Brandt", "Januar"),
         ("Hausmeister anrufen [3]", "Person 1", "letzte Woche"),
         ("Dienstplan aushängen [5]", "Person 3", "Ende Januar"))),
    ("Sprecherpräfix aus dem Transkript übernommen", "2026-12-03",
     [(0, "Frau Kaiser, laden Sie bitte alle Eltern bis Freitag zum Elternabend ein."),
      (1, "Ja, gerne."),
      (1, "Ich bereite die Präsentation über das Sommerfest vor."),
      (2, "Ich schreibe das Protokoll und verschicke es bis Montag.")],
     raw(("Frau Kaiser: Alle Eltern zum Elternabend einladen [0]", "Frau Kaiser", "Freitag"),
         ("Person 2: Präsentation über das Sommerfest vorbereiten [2]", "Person 2", "offen"),
         ("Sprecherin 3: protokoll schreiben und verschicken [3]", "Person 3", "Montag"))),
    ("Ein-Wort-Aufgaben, Sitzungsablauf („Eröffnen der Sitzung“) und Stichpunkte verwerfen", "2026-11-23",
     [(0, "Ich eröffne die Sitzung und begrüße alle."),
      (0, "Zur Insulintherapie: Basalinsulin abends, Korrektur nach Schema."),
      (1, "Den Blutzucker messe ich ab morgen täglich um sieben Uhr."),
      (0, "Unter Verschiedenes haben wir heute nichts.")],
     raw(("Verschiedenes [3]", "offen", "offen"),
         ("Eröffnen der Sitzung [0]", "Person 1", "offen"),
         ("Sitzung eröffnen [0]", "Person 1", "offen"),
         ("Insulintherapie - Basalinsulin abends [1]", "offen", "offen"),
         ("Blutzucker messen [2]", "Person 2", "täglich"))),
    ("Nur Erledigtes berichtet, Zusage ohne Inhalt, Auftrag an jemand anderen", "2026-11-23",
     [(0, "Die Unterlagen für die Pflegekasse habe ich gestern verschickt."),
      (1, "Frau Meier, können Sie die Folgeverordnung beim Hausarzt anfordern?"),
      (2, "Das kann ich machen."),
      (1, "Herr Schulz übernimmt die Abrechnung bis Freitag."),
      (0, "Danke.")],
     raw(("Unterlagen an die Pflegekasse verschicken [0]", "Person 1", "gestern"),
         ("Folgeverordnung anfordern [2]", "Person 3", "offen"),
         ("Abrechnung erledigen [1]", "Frau Meier", "offen"))),
    ("Beleg fehlt oder vertauscht, Frist aus der Antwort", "2026-12-07",
     [(0, "Können Sie den Bericht für den Träger schreiben, Frau Yilmaz?"),
      (1, "Ja, bis Mittwoch."),
      (0, "Und wer kümmert sich um die Getränke für die Weihnachtsfeier?"),
      (2, "Die Getränke besorge ich, das erledige ich morgen früh."),
      (0, "Prima.")],
     raw(("Bericht für den Träger schreiben", "Frau Yilmaz", "offen"),
         ("Getränke für die Weihnachtsfeier besorgen [2]", "Person 3", "offen"))),
    ("Kein Aufgabenvorschlag des Modells, Aufträge mit Uhrzeit und Bitte ohne Person", "2026-11-23",
     [(0, "Der Arzt kommt morgen früh, bitte die Unterlagen von Herrn Krüger bereitlegen."),
      (1, "Ich rufe um vierzehn Uhr beim Pflegedienst an."),
      (0, "Bitte auf ausreichende Flüssigkeit achten."),
      (1, "Muss der Antrag noch unterschrieben werden, das mache ich.")],
     raw()),
    ("Mehrere Sätze im Beleg, Frist nur aus dem eigenen Satz", "2026-11-23",
     [(0, "Bis Freitag brauchen wir die Zahlen für das Budget. Frau Becker, bitte prüfen Sie die Rechnungen."),
      (1, "Mache ich."),
      (0, "Den Mietvertrag unterschreibt Herr Wagner nach der Sitzung."),
      (2, "Herr Wagner, bitte vergessen Sie den Mietvertrag nicht.")],
     raw(("Rechnungen prüfen [0]", "Frau Becker", "Freitag"),
         ("Zahlen für das Budget zusammenstellen [0]", "offen", "Freitag"),
         ("Mietvertrag unterschreiben [2]", "Herr Wagner", "nach der Sitzung"))),
]


def golden() -> list:
    out = []
    for name, day, segs, answer in CASES:
        segments = [Segment(s, 0.0, 1.0, t) for s, t in segs]
        tasks, _ = G.nachbearbeiten(G.parse_tasks(answer, len(segments)), segments, date.fromisoformat(day))
        out.append({"name": name, "meeting": day, "segments": [[s, t] for s, t in segs], "raw": answer,
                    "out": [[t.text, t.due, t.ref] for t in tasks]})
    return out


if __name__ == "__main__":
    text = json.dumps(golden(), ensure_ascii=False, indent=1) + "\n"
    for path in (OUT, IOS):
        path.write_text(text, "utf-8")
    print("geschrieben:", OUT, IOS)
