"""Erzeugt app/src/test/resources/sprechernamen_paritaet.json: Sprecher automatisch benennen
(sprechernamen.py / SpeakerNaming.kt). App-Unit-Test SpeakerNamingParityTest und pc/tests/test_sprechernamen.py
vergleichen ihre Ausgabe mit dieser Datei. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_sprechernamen_golden.py
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import sprechernamen as SN  # noqa: E402
from pkpc.model import Segment  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/sprechernamen_paritaet.json"

CASES = [
    # verhörte Anrede in Kleinschrift („Frau übrig“ = Frau Ulrich): wer sie ausspricht, ist die andere Person
    ([(0, "Guten Morgen. Herr Thiel, bitte."), (2, "Der Plan ist fertig."), (0, "Danke. Frau übrig, wie ist der Stand?"),
      (1, "Die Prüfung ist im Februar."), (0, "Gut, dann machen wir das so.")],
     ["Herr Richter", "Frau Ulrich", "Herr Thiel"]),
    ([(0, "Guten Morgen, mein Name ist Anna Becker, ich leite heute die Runde."),
      (0, "Frau Schmidt, wie war das Wochenende auf Station?"), (1, "Ruhig, bis auf den Sturz am Sonntag."),
      (0, "Danke. Herr Yilmaz, haben Sie den Arzt erreicht?"), (2, "Ja, der kommt morgen."),
      (1, "Danke, Herr Yilmaz.")], []),
    ([(0, "Frau Schmidt, wie sehen Sie das?"), (1, "Ich bin dafür."),
      (0, "Gut. Und Sie, Frau Schmidt? Noch Einwände?"), (1, "Nein.")], []),
    ([(0, "Frau Schmidt, wie sehen Sie das?"), (1, "Ich bin dafür.")], []),
    ([(0, "Schmidt, wie sehen Sie das?"), (1, "Ich bin dafür."), (0, "Danke, Schmidt.")], ["Petra Schmidt"]),
    ([(0, "Ich bin Herr Kaiser."), (1, "Herr Kaiser, schön, dass Sie da sind."), (0, "Danke.")], []),
    ([(0, "Ich bin Meinung, dass wir warten."), (0, "Ich bin Pflegekraft hier."),
      (0, "Ich bin der Meinung, dass wir warten."), (0, "Ich bin die Teamleitung."), (0, "Ich bin die Neue.")], []),
    ([(0, "Hat Frau Krüger ihre Tabletten genommen?"), (1, "Ja, heute früh."),
      (0, "Hat Frau Krüger auch gegessen?"), (1, "Ja.")], []),
    # Duzen im Team, ohne Teilnehmerliste
    ([(0, "Hallo zusammen, ich bin die Sabine und moderiere heute."),
      (0, "Tobias, wie war die Woche in der Wohngruppe?"), (1, "Ruhig, also gut."),
      (0, "Und Merve, wie sieht es bei dir aus?"), (2, "Wir hatten einen Ausraster."),
      (0, "Danke, Merve. Was meinst du, Tobias?"), (1, "Ich würde das Jugendamt informieren."),
      (2, "Also, ich finde das gut, Tobias.")], []),
    ([(0, "Ich bin Anna Becker von der Station."), (1, "Anna, kannst du den Plan machen?"), (0, "Ja."),
      (1, "Und Anna, wer macht die Liste?"), (0, "Ich.")], []),
    # Satzanfänge mit Komma sind keine Namen, auch wenn sie oft fallen
    ([(0, "Also, wir fangen an."), (1, "Genau, also los."), (0, "Gut, dann weiter."), (1, "Okay, mach."),
      (0, "Prima, danke."), (1, "Prima, gerne.")], []),
    ([(0, "Moin, wie geht's?"), (1, "Gut."), (0, "Moin, alles klar?"), (1, "Ja."), (0, "Ach so, moin.")], []),
    # ein Vorname nur einmal als Anrede: zu wenig Hinweise
    ([(0, "Jonas, wie siehst du das?"), (1, "Passt.")], []),
    # wer den Vornamen anspricht, ist es nicht
    ([(0, "Lena, machst du das?"), (1, "Ja."), (2, "Lena, und die Liste?"), (1, "Auch.")], []),
    ([(0, "Hier spricht Frau Dr. Nowak aus der Klinik."), (1, "Herrn Dr. Brandt, haben Sie Fragen?"),
      (2, "Nein."), (1, "Danke, Herr Brandt.")], []),
    ([(0, "Ich bin Herr Öztürk."), (1, "Vielen Dank, Herr Öztürk.")], []),
    ([(0, "Ich bin Montag Urlaub, ich bin Dienstag Vormittag da."), (1, "Ich bin Frau Dr. Lorenz."),
      (2, "Danke, Frau Lorenz.")], []),
    ([(0, "Ich bin Pia Kunz."), (1, "Ich bin Pia Kunz.")], []),
    # Nomen mit Artikel und typische Sammelanreden sind keine Namen
    ([(0, "Ergebnis, wir machen weiter?"), (1, "Ja."), (0, "Ergebnis, so bleibt das?"), (1, "Ja."),
      (0, "Das ist ein Ergebnis."), (0, "Kinder, wer räumt auf?"), (1, "Ich."), (0, "Kinder, und wer spült?"),
      (1, "Auch ich.")], []),
    # Dank am Satzende gilt der vorigen Stimme
    ([(0, "Herr Quast, zuerst Herr Schuster in Zimmer vier."), (1, "Soll ich messen?"),
      (0, "Ja, bitte um sechzehn Uhr."), (1, "Alles klar. Danke für die Übergabe, Frau Peters.")], []),
    # „Herrn“ ist keine Anrede; nur die zuletzt genannte Person antwortet
    ([(0, "Antrag von Herrn Engel, dass alle eine Schulung besuchen."), (1, "Finde ich gut."),
      (0, "Frau Sommer, Sie schreiben die Mail. Herr Vogt können Sie den Stand machen?"), (2, "Ja, mache ich."),
      (0, "Herr Vogt, und das Material?"), (2, "Auch."), (0, "Danke, Frau Zelig. Herr Brandt, klären Sie das?"),
      (3, "Ja.")], []),
    # Anrede am Anfang einer Antwort gilt der vorigen Stimme, Bitte/Frage der nächsten
    ([(0, "Der alte Bus ist kaputt."), (1, "Frau Albers, ich habe zwei Angebote eingeholt."),
      (0, "Herr Brandt, schicken Sie mir bitte beide."), (1, "Mache ich.")], []),
    # verhörte Namen werden auf die Teilnehmerliste gebracht
    ([(0, "Herr Tini, bitte."), (1, "Der Plan ist fertig."), (0, "Danke. Frau Zelig, und bei Ihnen?"), (2, "Alles gut.")],
     ["Herr Thiel", "Frau Celik", "Frau Albers"]),
    # Anrede im letzten Beitrag (danach spricht niemand mehr) gilt der vorigen Stimme, auch ohne erkanntes „Danke“
    ([(0, "Ja, bitte um sechzehn Uhr messen."), (1, "Soll ich?"), (0, "Ja."), (1, "Alles klar, Anke für die Übergabe, Frau Peters.")],
     ["Frau Peters", "Herr Quast"]),
    ([(0, "Wir sind fertig."), (1, "Gut, dann bis morgen, Frau Peters.")], []),
    # zwei Stimmen, zwei Personen auf der Liste: wer einen Namen nennt, ist die andere Person
    ([(0, "Er hat heute Fieber."), (1, "Soll ich messen?"), (0, "Ja, um sechzehn Uhr."),
      (1, "Alles klar, danke für die Übergabe von Peters.")], ["Frau Peters", "Herr Quast"]),
    ([(0, "Peters hier, kurz zur Übergabe."), (1, "Gut."), (0, "Danke.")], ["Frau Peters", "Herr Quast"]),
    ([(0, "Herr Quast hat heute frei."), (1, "Und Frau Peters?")], ["Frau Peters", "Herr Quast"]),
    # Vorstellung mit Doktortitel oder Doppelvornamen: der eigene Name zählt nicht als „genannt“
    ([(0, "Guten Tag, ich bin Frau Dr. Müller."), (1, "Ich bin Herr Schmidt."), (2, "Gut.")],
     ["Frau Müller", "Herr Schmidt", "Herr Wolf"]),
    ([(0, "Hallo, ich bin Anna-Lena Müller."), (1, "Ich bin Herr Schmidt."), (2, "Gut.")],
     ["Frau Müller", "Herr Schmidt", "Herr Wolf"]),
    # Gleichstand: verhörte Anrede trifft Herrn Vogt („Frau Sommer, Sie schreiben …“), Frau Sommer hat nur ihren Namen
    ([(0, "Frau Sommer, Sie schreiben die Rundmail."), (2, "Ich melde uns an."), (1, "Noch ein Punkt."),
      (0, "Herr Vogt, erstellen Sie den Plan."), (2, "Mache ich."), (0, "Frau Sommer, wie ist der Stand?"),
      (1, "Die Feier ist am Freitag.")], []),
    # Anrede, danach spricht erst dieselbe Stimme weiter: keine Stimme für die übernächste; zwei offene Plätze und
    # zwei Stimmen per Ausschluss (wer „Herr Thiel“ sagt, ist nicht Herr Thiel)
    ([(0, "Herr Thiel, Sie legen mir den Plan vor."), (0, "Das schaffe ich. Frau Sommer, bitte."), (1, "Gerne."),
      (2, "Der Plan steht."), (0, "Gut.")], ["Herr Richter", "Frau Sommer", "Herr Thiel"]),
    # verhörter Name außerhalb der Liste belegt den offenen Platz mit gleichem Titel, die Moderation bleibt übrig
    ([(0, "Drittes Thema. Frau Rührig, bitte."), (1, "Das Audit ist im Januar."), (0, "Danke. Herr Vogt?"),
      (2, "Der Plan steht."), (0, "Gut.")], ["Herr Richter", "Frau Ulrich", "Herr Vogt"]),
    ([(0, "Drittes Thema. Frau Rührig, bitte."), (1, "Das Audit ist im Januar."), (0, "Danke. Herr Vogt?"),
      (2, "Der Plan steht."), (0, "Gut.")], ["Herr Richter", "Frau Ulrich", "Frau Lang", "Herr Vogt"]),
    # Name bis auf den Anfangsbuchstaben verschluckt („Herr T, bitte.“): eindeutig auf der Liste → Thiel;
    # zwei mögliche Personen oder Liste ohne Titel → kein Name
    ([(0, "Zum Wirtschaftsplan. Herr T, bitte."), (1, "Der Entwurf ist fertig."), (0, "Danke.")],
     ["Herr Richter", "Herr Thiel", "Frau Tauber"]),
    ([(0, "Zum Wirtschaftsplan. Herr T, bitte."), (1, "Der Entwurf ist fertig."), (0, "Danke.")],
     ["Herr Richter", "Herr Thiel", "Herr Treu"]),
    ([(0, "Zum Wirtschaftsplan. Herr T, bitte."), (1, "Der Entwurf ist fertig."), (0, "Danke.")],
     ["Richter", "Thiel"]),
    ([(0, "Herr Tini, bitte."), (1, "Der Plan ist fertig.")], []),
    # Fälle aus TranscriptRulesTest: Erwähnung am Satzanfang ist keine Anrede
    ([(0, "Wir besprechen heute Herrn Krüger aus der Lindenstraße."), (1, "Frau Schmidt beantragt die Höherstufung."),
      (0, "Danke. Frau Lange, holen Sie bitte Angebote ein."), (2, "Ja, das übernehme ich.")], []),
    ([(0, "Frau Kaiser, übernehmen Sie das?"), (1, "Ja."), (0, "Frau Becker, können Sie das prüfen?"), (1, "Ja.")], []),
    # Teilnehmerliste: Name ohne Titel vor einer Frage; die übrige Person ist die Moderation
    ([(0, "Wir besprechen Frau Möller aus Zimmer zwei. Kraus, wie ist der Stand?"), (1, "Der Dekubitus heilt."),
      (2, "Ich habe die Wunde dokumentiert."), (0, "Frau Lorenz, bestellen Sie bitte die Matratze."),
      (2, "Ja, mache ich.")], ["Frau Jansen", "Herr Kraus", "Frau Lorenz"]),
    # übrige Stimme hat den übrigen Namen selbst gesagt: keine Zuordnung
    ([(0, "Frau Lorenz, bestellen Sie bitte die Matratze."), (1, "Ja, mache ich."), (2, "Frau Jansen kommt später.")],
     ["Frau Jansen", "Frau Lorenz"]),
    # zweite Runde: Frau Sommer ist schon vergeben, ihr verhörter Hinweis bei Stimme 2 zählt nicht mehr
    ([(0, "Frau Sommer, wie ist der Stand?"), (1, "Sechs Stellen sind offen."),
      (0, "Danke, Frau Sommer. Frau Sommer, Sie schreiben die Rundmail."), (2, "Ich melde uns an."),
      (1, "Mache ich."), (0, "Herr Vogt, erstellen Sie bitte den Schulungsplan."), (2, "Mache ich bis Januar.")], []),
    ([], []),
]


def golden() -> list:
    out = []
    for segs, parts in CASES:
        res = SN.guess([Segment(s, 0.0, 1.0, t) for s, t in segs], parts)
        out.append({"segments": [[s, t] for s, t in segs], "participants": parts,
                    "out": {str(k): v for k, v in sorted(res.items())}})
    return out


if __name__ == "__main__":
    text = json.dumps(golden(), ensure_ascii=False, indent=1) + "\n"
    # dieselben Fälle auch für die iPhone-Fassung (ios/Core, ParityTests.testSpeakerNaming)
    for out in (OUT, OUT.parents[4] / "ios/Core/Tests/ProtokollCoreTests/Fixtures/sprechernamen_paritaet.json"):
        out.write_text(text, "utf-8")
        print(out)
