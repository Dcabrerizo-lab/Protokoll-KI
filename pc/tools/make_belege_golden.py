"""Erzeugt app/src/test/resources/belege_paritaet.json: Satztrennung, Wörter und die Satz-zu-Segment-Ausrichtung
(belege.py / Belege.kt) auf den e2e-Szenarien (scripts/e2e/scenarios/out/*.json, Referenztranskript).

Je Szenario steht hier ein von Hand geschriebenes Protokoll mit den richtigen Belegen je Satz
(„expect“: Liste der richtigen Segmente, [] = erfundener Satz, der nicht belegt sein darf, None = nichts zu
belegen). „refs“ ist die Ausgabe des Verfahrens: beide Seiten (pc/tests/test_belege.py und
app/src/test/.../BelegeTest.kt) müssen sie genau treffen. Die Trefferquote („Anteil korrekt belegter Sätze“)
rechnet test_belege.py aus „expect“ aus. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_belege_golden.py
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import belege as B  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parent))
from belege_pruefsatz import PRUEF  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "app/src/test/resources/belege_paritaet.json"
SCEN = ROOT / "scripts/e2e/scenarios/out"
N = None

# (Schlüssel, Text, vorhandene Belege des Sprachmodells als Suchraum, richtige Belege je Satz)
LABELS = {
    "drei_personen": (["Thomas", "Frau Becker", "Herr Wagner"], [
        ("o", "In der Teambesprechung ging es um den Umzug des Pflegedienstes und die neue Tourenplanung. Der "
              "Mietvertrag für das neue Büro in der Hauptstraße ist unterschrieben, Einzug ist am 1. Februar. Ab März "
              "wird die Tour Nord in zwei Touren aufgeteilt. Ob eine zusätzliche Pflegekraft nötig ist, wird in der "
              "nächsten Sitzung am 15. Januar geklärt. Die Kosten für den Umzug betragen 4.500 Euro.",
         [], [[0], [1], [8], [9, 10], []]),
        ("t0.0", "Mietvertrag für das neue Büro in der Hauptstraße ist unterschrieben.", [1], [[1]]),
        ("t0.1", "Einzug am 1. Februar.", [1], [[1]]),
        ("t0.2", "Neue Möbel werden benötigt, die Telefonanlage muss umziehen.", [], [[2]]),
        ("t0.3", "Frau Becker holt bis Freitag drei Angebote für Möbel ein.", [], [[3, 4]]),
        ("t1.0", "Die Touren im Norden sind zu lang, täglich geht fast eine Stunde verloren.", [6], [[6]]),
        ("t1.1", "Vorschlag: Tour Nord teilen und einen zweiten Wagen einsetzen.", [], [[7]]),
        ("t1.2", "Herr Wagner erstellt bis zur nächsten Sitzung einen Entwurf.", [], [[8]]),
        ("t1.3", "Die Fahrzeuge werden geleast.", [], [[]]),
        ("d0", "Ab März wird die Tour Nord in zwei Touren aufgeteilt.", [8], [[8]]),
        ("p0", "Klären, ob eine zusätzliche Pflegekraft benötigt wird (nächste Sitzung am 15. Januar).", [], [[9, 10]]),
        ("a0", "Drei Angebote für Möbel einholen", [3], [[3, 4]]),
        ("a1", "Telefonanlage mit dem Anbieter klären", [], [[5, 6]]),
        ("a2", "Entwurf für die Aufteilung der Tour Nord erstellen", [], [[8]]),
        ("v:mail", "Betreff: Ergebnisse der Teambesprechung\n\nLiebe Kolleginnen und Kollegen,\n\nder Mietvertrag für "
                   "das neue Büro ist unterschrieben, der Einzug ist am 1. Februar. Frau Becker holt bis Freitag drei "
                   "Angebote für Möbel ein. Ab März wird die Tour Nord geteilt. Für den Umzug wird eine Spedition "
                   "beauftragt.\n\nViele Grüße",
         [], [[0], N, [1], [3, 4], [8], [], N]),
    ]),
    "vereinssitzung": (["Petra", "Ralf", "Klaus", "Eva", "Herr Schröder"], [
        ("o", "Der Förderverein war mit sieben Mitgliedern beschlussfähig. Das Sommerfest findet am 14. Juni im "
              "Stadtpark mit einem Budget von 2.000 Euro statt. Die Erhöhung des Mitgliedsbeitrags auf 40 Euro wurde "
              "abgelehnt. Der Vorstand wurde neu gewählt.",
         [], [[0], [1, 4], [6, 8], []]),
        ("t0.0", "Vorschlag: Fest am 14. Juni im Stadtpark, Budget 2.000 Euro.", [], [[1, 4]]),
        ("t0.1", "Einwand: 1.500 Euro sollten reichen.", [], [[2]]),
        ("t0.2", "Mit 1.500 Euro gibt es keine Bühne.", [], [[3]]),
        ("t0.3", "Abstimmung: 5 dafür, 1 dagegen, 1 Enthaltung – angenommen.", [], [[4]]),
        ("t0.4", "Herr Schröder kümmert sich bis Ende März um die Genehmigung beim Ordnungsamt.", [], [[5, 6]]),
        ("t1.0", "Der Kassenwart schlägt 40 Euro im Jahr vor.", [], [[6]]),
        ("t1.1", "Bedenken: Neue Mitglieder könnten abgeschreckt werden.", [], [[7]]),
        ("t1.2", "Abstimmung: 2 dafür, 4 dagegen, 1 Enthaltung – abgelehnt.", [], [[8]]),
        ("t1.3", "Für Familien wird ein ermäßigter Beitrag eingeführt.", [], [[]]),
        ("t2.0", "Artikel für die Vereinszeitung bis zum 10. Januar.", [], [[9]]),
        ("t2.1", "Die Sitzung endete um 20:30 Uhr.", [], [[10]]),
        ("d0", "Sommerfest am 14. Juni mit einem Budget von 2.000 Euro (angenommen: 5 Ja, 1 Nein, 1 Enthaltung).",
         [4], [[4]]),
        ("d1", "Erhöhung des Mitgliedsbeitrags auf 40 Euro (abgelehnt: 2 Ja, 4 Nein, 1 Enthaltung).", [8], [[8]]),
        ("a0", "Genehmigung beim Ordnungsamt einholen", [5], [[5]]),
        ("a1", "Artikel für die Vereinszeitung schreiben", [], [[9]]),
    ]),
    "fallbesprechung": (["Birgit", "Tom"], [
        ("o", "Besprochen wurde Herr Krüger, der seit einem Sturz im Oktober unsicher beim Gehen ist. Er benötigt "
              "einen Rollator und voraussichtlich einen höheren Pflegegrad. Die Tochter wünscht einen Hausbesuch. "
              "Ein Umzug ins Pflegeheim ist geplant.",
         [], [[0], [2], [1], []]),
        ("t0.0", "Herr Krüger, Lindenstraße 12, ist seit dem Sturz im Oktober gangunsicher.", [0], [[0]]),
        ("t0.1", "Die Tochter hat angerufen (Tel. 0170 1234567) und wünscht einen Hausbesuch.", [], [[1]]),
        ("t1.0", "Rollator nötig, höherer Pflegegrad wahrscheinlich.", [], [[2]]),
        ("t2.0", "Frau Schmidt beantragt bis 20.12. die Höherstufung bei der Pflegekasse.", [], [[3]]),
        ("t2.1", "Herr Yilmaz organisiert diese Woche den Rollator über das Sanitätshaus.", [], [[4]]),
        ("t2.2", "Überprüfung in 4 Wochen in der nächsten Fallbesprechung.", [], [[5]]),
        ("t2.3", "Der Hausarzt wird über den Sturz informiert.", [], [[]]),
        ("a0", "Höherstufung des Pflegegrads bei der Pflegekasse beantragen", [3], [[3]]),
        ("a1", "Rollator über das Sanitätshaus organisieren", [], [[4]]),
    ]),
    "uebergabe": (["Elke", "Rita"], [
        ("o", "Übergabe vom Frühdienst an den Spätdienst. Frau Lehmann hat wenig getrunken, Herr Becker hatte "
              "leichtes Fieber (38,1 °C). Die Medikamentenlieferung kommt morgen früh.",
         [], [[0], [0, 2], [4]]),
        ("t0.0", "Hat heute wenig getrunken, auf Flüssigkeit achten.", [0], [[0]]),
        ("t1.0", "Leichtes Fieber am Morgen: 38,1 °C.", [], [[2]]),
        ("t1.1", "Hausarzt kommt um 16 Uhr.", [], [[2]]),
        ("t1.2", "Fieber wird um 14 Uhr erneut gemessen, der Wert geht an den Arzt.", [], [[3]]),
        ("t1.3", "Herr Becker erhält ab heute Antibiotika.", [], [[]]),
        ("t2.0", "Medikamentenlieferung morgen früh annehmen.", [], [[4]]),
        ("a0", "Bei Frau Lehmann auf Flüssigkeit achten", [], [[0]]),
        ("a1", "Fieber bei Herrn Becker um 14 Uhr messen und dem Arzt mitteilen", [3], [[3]]),
        ("a2", "Medikamentenlieferung annehmen", [], [[4]]),
    ]),
    "zwei_personen": (["Thomas", "Frau Kaiser"], [
        ("o", "Abstimmung zum Dienstplan für Dezember. In der zweiten Woche fehlen zwei Nachtdienste, die die "
              "Leitung selbst übernimmt. Die Weihnachtsfeier ist am 18. Dezember im Gemeindesaal. Die "
              "Urlaubsplanung für Januar wird nachgereicht.",
         [], [[0], [1, 2], [3], []]),
        ("t0.0", "Zwei Nachtdienste in der zweiten Woche fehlen noch.", [], [[1]]),
        ("t0.1", "Diese übernimmt die Leitung selbst.", [], [[2]]),
        ("t0.2", "Dienstplan wird bis Mittwoch fertiggestellt und ausgehängt.", [], [[2, 3]]),
        ("t1.0", "Am 18. Dezember im Gemeindesaal.", [], [[3]]),
        ("t1.1", "Einladung an alle bis Ende der Woche.", [], [[4]]),
        ("a0", "Dienstplan fertigstellen und aushängen", [2], [[2, 3]]),
        ("a1", "Alle zur Weihnachtsfeier einladen", [], [[3, 4]]),
    ]),
    "folgesitzung": (["Thomas", "Frau Becker", "Herr Wagner"], [
        ("o", "In der Folgesitzung wurden die offenen Aufgaben geprüft. Die drei Angebote für die Möbel liegen vor, "
              "das günstigste kommt von Holzmann. Bei der Telefonanlage wird noch auf den Rückruf des Anbieters "
              "gewartet. Die Lieferung der Möbel ist für März geplant.",
         [], [[0], [1], [2, 3], []]),
        ("d0", "Die Möbel werden bei Holzmann bestellt.", [2], [[2, 4]]),
        ("p0", "Telefonanlage: Rückruf vom Anbieter steht aus.", [], [[3]]),
        ("a0", "Möbel bei Holzmann bestellen", [4], [[2, 4]]),
        ("a1", "Rückruf des Anbieters zur Telefonanlage abwarten", [], [[3]]),
    ]),
    "en_three_people": (["Robert", "Ms Becker", "Mr Walker"], [
        ("o", "The team discussed the office move and the new route planning. The lease for the new office on High "
              "Street is signed and the move is on 1 February. From March the north route will be split into two "
              "routes. The budget for new cars was approved.",
         [], [[0], [1], [8], []]),
        ("t0.0", "New furniture is needed and the phone system has to be moved.", [], [[2]]),
        ("t0.1", "Ms Becker will get three quotes for the furniture by Friday.", [], [[3, 4]]),
        ("t1.0", "The northern routes are too long; almost an hour is lost every day.", [], [[6]]),
        ("t1.1", "Mr Walker will prepare a draft by the next meeting.", [], [[8]]),
        ("d0", "From March the north route will be split into two routes.", [8], [[8]]),
        ("p0", "Whether an additional nurse is needed will be clarified on 15 January.", [], [[9, 10]]),
        ("a0", "Get three quotes for the furniture", [3], [[3, 4]]),
        ("a1", "Sort out the phone system with the provider", [], [[5, 6]]),
    ]),
    "en_two_people": (["Richard", "Ms Carter"], [
        ("o", "Quick check on the December rota. Two night shifts in the second week are still missing. The "
              "Christmas party is on 18 December in the community hall. Ms Carter will take two days of leave in "
              "January.",
         [], [[0], [1], [3], []]),
        ("a0", "Finish the rota and put it up by Wednesday", [2], [[2, 3]]),
        ("a1", "Invite everyone to the Christmas party by the end of the week", [], [[3, 4]]),
    ]),
    "lang": (["Thomas", "Frau Becker", "Herr Wagner", "Petra", "Herr Schröder", "Birgit", "Elke", "Rita"], [
        ("o", "Für das Sommerfest am 14. Juni wurden 2.000 Euro beschlossen. Herr Krüger braucht einen Rollator. "
              "Herr Becker hatte leichtes Fieber (38,1 °C). Der Rollator wurde bereits geliefert.",
         [], [[12, 15], [24], [41], []]),
        ("t0.0", "Ab März wird die Tour Nord in zwei Touren aufgeteilt.", [8, 36], [[8, 36]]),
        ("t0.1", "Frau Becker holt bis Freitag drei Angebote ein.", [], [[3, 4, 31, 32]]),
        ("t1.0", "Medikamentenlieferung morgen annehmen.", [39, 43], [[43]]),
        ("t1.1", "Frau Lehmann in Zimmer 3 hat wenig getrunken.", [39, 43], [[39]]),
        ("t2.0", "Frau Schmidt beantragt bis 20.12. die Höherstufung.", [], [[25]]),
        ("d0", "Erhöhung des Mitgliedsbeitrags auf 40 Euro abgelehnt.", [19], [[17, 19]]),
        ("a0", "Artikel für die Vereinszeitung bis 10. Januar schreiben", [], [[20]]),
    ]),
}

# Erst nach dem Festlegen der Schwellen geschrieben und nicht mehr nachgestellt (Kontrollmenge für die Messung)
HOLDOUT = {
    "drei_personen": [
        ("h0", "Das neue Büro liegt in der Hauptstraße.", [1]),
        ("h1", "Herr Wagner ruft morgen beim Anbieter der Telefonanlage an.", [5, 6]),
        ("h2", "Pro Tag gehen im Norden fast 60 Minuten verloren.", [6]),
        ("h3", "Ein zweiter Wagen soll eingesetzt werden.", [7]),
        ("h4", "Die Besprechung wurde von Thomas geschlossen.", [10]),
        ("h5", "Die Telefonanlage wird erneuert.", []),
        ("h6", "Frau Becker übernimmt die Leitung des Umzugs.", []),
    ],
    "vereinssitzung": [
        ("h0", "Sieben Mitglieder waren anwesend.", [0]),
        ("h1", "Das Budget für das Sommerfest beträgt 2.000 Euro.", [1, 4]),
        ("h2", "Ohne 2.000 Euro wäre keine Bühne möglich.", [3]),
        ("h3", "Der Mitgliedsbeitrag bleibt unverändert.", [6, 8]),
        ("h4", "Der Antrag zur Beitragserhöhung wurde mit 4 Gegenstimmen abgelehnt.", [8]),
        ("h5", "Das Sommerfest findet im Rathaus statt.", []),
    ],
    "fallbesprechung": [
        ("h0", "Die Pflegekasse soll den Pflegegrad erhöhen.", [3]),
        ("h1", "Ein Hausbesuch ist gewünscht.", [1]),
        ("h2", "Herr Krüger wohnt in der Lindenstraße 12.", [0]),
        ("h3", "Der Rollator wird über das Sanitätshaus beschafft.", [4]),
        ("h4", "Herr Krüger erhält Physiotherapie.", []),
    ],
    "uebergabe": [
        ("h0", "Herr Becker hat 38,1 Grad Fieber.", [2]),
        ("h1", "Um 14 Uhr wird erneut Fieber gemessen.", [3]),
        ("h2", "Bei Frau Lehmann auf ausreichendes Trinken achten.", [0]),
        ("h3", "Der Hausarzt wurde bereits informiert.", []),
    ],
    "zwei_personen": [
        ("h0", "Frau Kaiser hängt den Dienstplan bis Mittwoch aus.", [2, 3]),
        ("h1", "Die Feier findet am 18.12. im Gemeindesaal statt.", [3]),
        ("h2", "Die Weihnachtsfeier wird abgesagt.", []),
    ],
    "folgesitzung": [
        ("h0", "Das günstigste Angebot stammt von Holzmann.", [1]),
        ("h1", "Herr Wagner wartet noch auf den Rückruf.", [3]),
        ("h2", "Die Telefonanlage wurde bereits umgezogen.", []),
    ],
    "en_three_people": [
        ("h0", "The new office is on High Street.", [1]),
        ("h1", "Ms Becker will deliver the quotes by Friday.", [3, 4]),
        ("h2", "Mr Walker will call the provider tomorrow.", [5, 6]),
        ("h3", "A second car could be used for the north route.", [7]),
        ("h4", "The phone system will be replaced.", []),
    ],
    "en_two_people": [
        ("h0", "Two night shifts are missing in week two.", [1]),
        ("h1", "The rota must be up by Wednesday.", [2, 3]),
        ("h2", "The party was moved to January.", []),
    ],
}

SPLIT = [
    "Einzug ist am 1. Februar. Danach folgt der Umbau.",
    "Wir brauchen z. B. Möbel, Stühle usw. für das Büro. Frau Dr. Meier prüft das.",
    "- Erster Punkt\n- Zweiter Punkt. Mit Satz.\n1. Nummer eins",
    "Wer ist dafür? Fünf Stimmen! Damit angenommen…  Ende",
    "Betrag: 2.000 Euro. Frist bis 2026. Dann weiter.",
    "„Zitat.“ Und dann? nichts",
]
TOKENS = [
    "Das Sommerfest am vierzehnten Juni kostet zweitausend Euro.",
    "Fünfzehnhundert sollten reichen, achtunddreißig Komma eins.",
    "Frau Becker holt bis zum ersten Februar drei Angebote ein.",
    "We move in on the first of February; twenty-first, fifteenth, eighteenth.",
    "Die Sitzung endete um 20:30 Uhr, Budget 2.000 € und 1.500 Euro.",
    "Herr Schröder kümmert sich um die Genehmigungen beim Ordnungsamt.",
    "Ich sammle das Geld ein, der Kundendienst wurde angerufen und hängt den Plan aus.",
    "Der Gabelstapler ist defekt; Verzögerung beim Messdienst, bitte überprüfen und telefonieren.",
]


def own_of(key: str, prior: list[int]) -> list[int]:
    """Testfall: Belege an Punkten von Themen gelten als Themenbelege, sonst als eigener Beleg."""
    return [] if key.startswith("t") else list(prior)


def topic_of(key: str, prior: list[int]) -> list[int]:
    return list(prior) if key.startswith("t") else []


def prior_of(key: str, prior: list[int], n: int) -> dict[int, float]:
    return B.prior_for(own_of(key, prior), n, topic_of(key, prior))


def main() -> None:
    cases = []

    def case(name, names, segs, its):
        al = B.Aligner([s["t"] for s in segs], names, [s["n"] for s in segs])
        out_items = []
        for st, key, text, prior, expect in its:
            n = len(segs)
            pr = prior_of(key, prior, n)
            sents = B.sentences(text)
            assert len(sents) == len(expect), (name, key, sents)
            out_items.append({"key": key, "text": text, "own": own_of(key, prior), "topic": topic_of(key, prior),
                              "set": st, "sentences": sents, "expect": expect, "refs": al.align(text, pr)})
        cases.append({"name": name, "speakers": names, "segments": segs, "items": out_items})

    for name, (speakers, its) in LABELS.items():
        sc = json.loads((SCEN / f"{name}.json").read_text("utf-8"))
        # Sprechende in der Reihenfolge ihres ersten Beitrags; passt die Zahl nicht (lang: Dialoge
        # hintereinander, Kürzel mehrfach vergeben), ohne Sprechernamen
        order = list(dict.fromkeys(r["spk"] for r in sc["ref"]))
        who = (lambda c: speakers[order.index(c)]) if len(order) == len(speakers) else (lambda c: "")
        segs = [{"s": r["spk"], "n": who(r["spk"]), "a": r["start"], "b": r["end"], "t": r["text"]}
                for r in sc["ref"]]
        hold = [("holdout", k, x, [], [e]) for k, x, e in HOLDOUT.get(name, [])]
        case(name, speakers, segs, [("tuned", *it) for it in its] + hold)
    for name, d in PRUEF.items():
        segs = [{"s": str(x), "n": d["speakers"][x], "a": 10.0 * i, "b": 10.0 * i + 9, "t": t}
                for i, (x, t) in enumerate(zip(d["spk"], d["lines"]))]
        case(name, d["speakers"] + d.get("participants", []), segs, [(d["split"], *it) for it in d["items"]])
    golden = {
        "_info": "Parität App/PC für Belege je Satz (Belege.kt / pc/pkpc/belege.py). Erzeugt von "
                 "pc/tools/make_belege_golden.py; geprüft von pc/tests/test_belege.py und "
                 "app/src/test/java/de/protokollki/engine/BelegeTest.kt. expect = von Hand geprüfte Belege "
                 "(Messung), refs = Ausgabe des Verfahrens (Parität). set: tuned/holdout = e2e-Szenarien, "
                 "dev/kontrolle/final = pc/tools/belege_pruefsatz.py (final: blind gemessen).",
        "split": [{"text": t, "sentences": B.sentences(t)} for t in SPLIT],
        "tokens": [{"text": t, "tokens": B.token_strings(t)} for t in TOKENS],
        "hash": [{"text": t, "h": B.text_hash(t)} for t in ["", "Überblick mit Umlauten ä ö ü ß.", "abc"]],
        "align": cases,
    }
    OUT.write_text(json.dumps(golden, ensure_ascii=False, indent=1) + "\n", "utf-8")
    print("geschrieben:", OUT)


if __name__ == "__main__":
    main()
