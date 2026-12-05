"""Größerer Prüfsatz für Belege je Satz (belege.py / Belege.kt), unabhängig von den e2e-Szenarien in
make_belege_golden.py: Transkripte aus den Stress-Szenarien (scripts/e2e/scenarios/scenarios.py), den
Kontroll-Szenarien der Host-Bewertung (scripts/quality/holdout.py) und neu geschriebene Dialoge (Deutsch, Englisch).

Die Protokolltexte sind wie von einem Sprachmodell formuliert (umschrieben, mit Zahlen als Ziffern, trennbaren
Verben, Anrede-Namen) und von Hand belegt, bevor das Verfahren darauf lief.
- "dev": zum Abstimmen des Verfahrens angesehen;
- "kontrolle": vor dem Abstimmen blind gemessen (94,6 %), danach ebenfalls zum Abstimmen benutzt;
- "final": erst nach dem Abstimmen geschrieben und ohne weitere Änderung am Verfahren gemessen.

speakers: Namen der Sprechenden, spk: sprechende Person je Zeile (Index in speakers), participants: weitere Namen.
Item: (Schlüssel, Text, Belege des Sprachmodells, richtige Belege je Satz) wie in make_belege_golden.py;
[] = erfundener Satz (muss unbelegt bleiben), None = nichts zu belegen.
"""

PRUEF = {
    # ------------------------------------------------------------------ dev
    "stress_durcheinander": dict(
        split="dev",
        speakers=["Thomas", "Frau Becker", "Herr Wagner", "Frau Kaiser"],
        spk=[0, 1, 2, 3, 0, 2, 1, 2, 3, 0, 1, 0, 3],
        lines=[
            "Also, wir müssen heute dringend über die Urlaubsplanung für den Sommer sprechen.",
            "Ja, aber vorher noch kurz: Der Dienstwagen mit dem Kennzeichen für Tour Süd ist schon wieder kaputt.",
            "Schon wieder? Das ist jetzt das dritte Mal in diesem Monat.",
            "Ich habe die Werkstatt gestern angerufen, die können erst am Donnerstag.",
            "Moment, Moment, eins nach dem anderen. Erst der Wagen, dann der Urlaub.",
            "Dann nehmen wir bis Donnerstag den Ersatzwagen vom Nachbardienst.",
            "Genau, Herr Wagner, können Sie das heute noch mit dem Nachbardienst klären?",
            "Ja, mache ich heute Nachmittag.",
            "Und zur Urlaubsplanung: Ich brauche die ersten zwei Augustwochen frei, das ist schon lange angemeldet.",
            "Das geht nicht, da sind schon drei Kolleginnen im Urlaub.",
            "Vielleicht können wir tauschen, ich nehme stattdessen den Juli.",
            "Gut, dann beschließen wir: Frau Becker hat Urlaub im Juli, Frau Kaiser im August. Frau Kaiser trägt das "
            "bis Freitag in die Urlaubsliste ein.",
            "Mache ich, danke euch.",
        ],
        items=[
            ("o", "Besprochen wurden der defekte Dienstwagen und die Urlaubsplanung für den Sommer. Der Wagen der Tour "
                  "Süd ist zum dritten Mal in diesem Monat kaputt, die Werkstatt hat erst am Donnerstag Zeit. Bis dahin "
                  "wird der Ersatzwagen des Nachbardienstes genutzt. Frau Becker nimmt Urlaub im Juli, Frau Kaiser im "
                  "August.", [], [[0, 1], [1, 2, 3], [5], [11]]),
            ("t0.0", "Der Dienstwagen für Tour Süd ist wieder defekt.", [1, 3], [[1]]),
            ("t0.1", "Die Werkstatt kann erst am Donnerstag.", [1, 3], [[3]]),
            ("t0.2", "Herr Wagner klärt heute Nachmittag den Ersatzwagen mit dem Nachbardienst ab.", [1, 3], [[6, 7, 5]]),
            ("t1.0", "Frau Kaiser wünscht sich die ersten beiden Augustwochen frei.", [8, 11], [[8]]),
            ("t1.1", "Im August sind bereits drei Kolleginnen im Urlaub.", [8, 11], [[9]]),
            ("t1.2", "Frau Becker tauscht und nimmt den Juli.", [8, 11], [[10, 11]]),
            ("t1.3", "Die Urlaubssperre gilt ab Juni.", [8, 11], [[]]),
            ("d0", "Frau Becker hat im Juli Urlaub, Frau Kaiser im August.", [11], [[11]]),
            ("d1", "Ein neuer Dienstwagen wird angeschafft.", [], [[]]),
            ("a0", "Ersatzwagen mit dem Nachbardienst klären", [6], [[6, 5, 7]]),
            ("a1", "Urlaub in die Urlaubsliste eintragen", [11], [[11]]),
        ],
    ),
    "stress_fachvokabular": dict(
        split="dev",
        speakers=["Birgit", "Tom", "Rita"],
        participants=["Frau Wolf", "Herr Neumann"],
        spk=[0, 1, 0, 2, 1, 2, 0, 1, 2, 0],
        lines=[
            "Fallbesprechung Frau Hoffmann, vierundachtzig Jahre, Pflegegrad drei, Diagnosen Diabetes mellitus Typ "
            "zwei, Herzinsuffizienz und beginnende Demenz.",
            "Am Sakrum hat sich ein Dekubitus Kategorie zwei entwickelt. Die Wundversorgung erfolgt mit "
            "Hydrokolloidverband, Verbandswechsel alle drei Tage.",
            "Laut Braden-Skala besteht ein hohes Dekubitusrisiko. Wir brauchen eine Wechseldruckmatratze und einen "
            "Lagerungsplan.",
            "Die Insulintherapie ist umgestellt: Basalinsulin abends sechzehn Einheiten, dazu Korrekturschema nach "
            "Blutzuckermessung.",
            "Der Medikationsplan muss aktualisiert werden, Metformin wurde wegen der Niereninsuffizienz abgesetzt. Neu "
            "ist ein Diuretikum, Torasemid morgens zehn Milligramm.",
            "Achtung Sturzrisiko durch das Diuretikum, nächtliche Toilettengänge. Wir sollten ein Sturzprotokoll führen.",
            "Für die Verwaltung: Der Antrag auf Höherstufung beim Medizinischen Dienst ist gestellt, die Begutachtung "
            "ist am dritten März. Die Verordnung häuslicher Krankenpflege läuft Ende Februar aus.",
            "Dann beschließen wir: Frau Wolf fordert beim Hausarzt eine Folgeverordnung an und bestellt die "
            "Wechseldruckmatratze über das Sanitätshaus.",
            "In Ordnung. Ich dokumentiere außerdem die Vitalzeichen und die Flüssigkeitsbilanz täglich im Pflegebericht.",
            "Evaluation der Pflegeplanung in zwei Wochen, Herr Neumann übernimmt das Assessment.",
        ],
        items=[
            ("o", "Frau Hoffmann (84 Jahre, Pflegegrad 3) hat einen Dekubitus Kategorie 2 am Sakrum entwickelt. Die "
                  "Insulintherapie wurde umgestellt, Metformin wurde abgesetzt. Wegen des Diuretikums besteht ein "
                  "erhöhtes Sturzrisiko. Die Höherstufung ist beantragt, die Begutachtung findet am 3. März statt.",
             [], [[1, 0], [3, 4], [5], [6]]),
            ("t0.0", "Wundversorgung mit Hydrokolloidverband, Wechsel alle drei Tage.", [1, 2], [[1]]),
            ("t0.1", "Hohes Dekubitusrisiko nach Braden-Skala, daher Wechseldruckmatratze und Lagerungsplan.", [1, 2],
             [[2]]),
            ("t1.0", "Abends 16 Einheiten Basalinsulin, zusätzlich Korrekturschema nach BZ-Messung.", [3, 4, 5], [[3]]),
            ("t1.1", "Neu: Torasemid 10 mg morgens.", [3, 4, 5], [[4]]),
            ("t1.2", "Ein Sturzprotokoll wird geführt.", [3, 4, 5], [[5]]),
            ("t1.3", "Die Ernährung wird auf Diabeteskost umgestellt.", [3, 4, 5], [[]]),
            ("t2.0", "Die Verordnung häuslicher Krankenpflege endet Ende Februar.", [6, 8], [[6]]),
            ("t2.1", "Vitalzeichen und Flüssigkeitsbilanz werden täglich dokumentiert.", [6, 8], [[8]]),
            ("d0", "Frau Wolf fordert eine Folgeverordnung beim Hausarzt an.", [7], [[7]]),
            ("p0", "Evaluation der Pflegeplanung in zwei Wochen.", [], [[9]]),
            ("a0", "Wechseldruckmatratze über das Sanitätshaus bestellen", [7], [[7, 2]]),
            ("a1", "Assessment durchführen", [9], [[9]]),
            ("a2", "Angehörige über den Dekubitus informieren", [], [[]]),
        ],
    ),
    "neu_elternabend": dict(
        split="dev",
        speakers=["Frau Seidel", "Herr Kurz", "Herr Demir"],
        participants=["Frau Albers"],
        spk=[0, 1, 2, 0, 2, 0, 1, 0],
        lines=[
            "Guten Abend, ich eröffne den Elternabend der Klasse vier b. Erstes Thema ist die Klassenfahrt.",
            "Die Jugendherberge in Bad Harzburg hätte im Mai noch Plätze, die Kosten liegen bei etwa hundertachtzig "
            "Euro pro Kind.",
            "Das ist für manche Familien viel. Gibt es einen Zuschuss vom Förderverein?",
            "Herr Demir, könnten Sie beim Förderverein nachfragen?",
            "Klar, das kläre ich bis nächsten Donnerstag.",
            "Wer ist für die Fahrt nach Bad Harzburg? Das ist die große Mehrheit, dagegen niemand. Damit ist die "
            "Klassenfahrt beschlossen.",
            "Ich sammle das Geld ein, bitte bis Ende März überweisen.",
            "Frau Albers übernimmt die Elternbriefe. Vielen Dank für Ihr Kommen.",
        ],
        items=[
            ("o", "Beim Elternabend der Klasse 4b ging es um die Klassenfahrt. Die Fahrt geht im Mai in die "
                  "Jugendherberge Bad Harzburg und kostet etwa 180 Euro pro Kind. Herr Demir fragt beim Förderverein "
                  "nach einem Zuschuss. Die Elternbriefe schreibt Frau Albers.", [], [[0], [1, 5], [3, 2, 4], [7]]),
            ("t0.0", "Für einige Familien sind die Kosten hoch.", [1, 2, 5], [[2]]),
            ("t0.1", "Die Eltern stimmten mit großer Mehrheit für Bad Harzburg.", [1, 2, 5], [[5]]),
            ("t0.2", "Das Geld wird bis Ende März überwiesen.", [1, 2, 5], [[6]]),
            ("t0.3", "Die Busfahrt wird vom Schulträger bezahlt.", [1, 2, 5], [[]]),
            ("d0", "Die Klassenfahrt nach Bad Harzburg ist beschlossen.", [5], [[5]]),
            ("a0", "Beim Förderverein wegen eines Zuschusses nachfragen", [3], [[3, 4, 2]]),
            ("a1", "Geld für die Klassenfahrt einsammeln", [6], [[6]]),
            ("a2", "Elternbriefe übernehmen", [7], [[7]]),
        ],
    ),
    "en_budget": dict(
        split="dev",
        speakers=["Anna", "Sarah", "Tom"],
        spk=[0, 1, 2, 0, 1, 2, 0, 1, 0],
        lines=[
            "Good morning everyone, let's start with the budget review for the first quarter.",
            "Our marketing spend was twelve thousand pounds, which is about ten percent over plan.",
            "Most of that came from the trade fair in Birmingham, the stand cost more than expected.",
            "Sarah, could you prepare a breakdown of the trade fair costs by next Tuesday?",
            "Sure, I'll send it round on Monday evening.",
            "We should also cancel the print adverts, they bring in almost no leads.",
            "Agreed, we stop the print adverts from April and move that money to online campaigns.",
            "Then I need access to the new analytics tool.",
            "Tom will set up your account this week. Thanks, that's all for today.",
        ],
        items=[
            ("o", "The meeting reviewed the first-quarter budget. Marketing spending reached twelve thousand pounds, "
                  "roughly ten percent above plan. The overspend was mainly caused by the trade fair in Birmingham. "
                  "Print adverts will be stopped from April.", [], [[0], [1], [2], [6, 5]]),
            ("t0.0", "The stand at the Birmingham fair was more expensive than expected.", [1, 2, 3], [[2]]),
            ("t0.1", "Sarah will prepare a breakdown of the fair costs.", [1, 2, 3], [[3, 4]]),
            ("t1.0", "Print adverts generate hardly any leads.", [5, 6], [[5]]),
            ("t1.1", "The money moves to online campaigns.", [5, 6], [[6]]),
            ("t1.2", "The website will be redesigned in summer.", [5, 6], [[]]),
            ("d0", "Print adverts stop in April; the budget goes to online campaigns.", [6], [[6]]),
            ("a0", "Send the breakdown of trade fair costs", [3], [[3, 4]]),
            ("a1", "Set up an account for the analytics tool", [8], [[8, 7]]),
            ("a2", "Book the stand for next year's fair", [], [[]]),
        ],
    ),
    # ------------------------------------------------------------------ kontrolle
    "stress_grossteam": dict(
        split="kontrolle",
        speakers=["Frau Pohl", "Herr Roth", "Herr Brandt", "Frau Graf", "Herr Kuhn", "Frau Lange", "Frau Busch",
                  "Herr Klein"],
        spk=[0, 1, 2, 3, 4, 5, 6, 7, 0, 5, 0, 2, 3, 1, 3, 0],
        lines=[
            "Guten Tag allerseits, ich begrüße Sie zum Qualitätszirkel. Heute sind alle acht Teamleitungen dabei.",
            "Ich fange mit der Tagespflege an: Die Auslastung liegt bei neunzig Prozent, wir haben eine Warteliste.",
            "Im ambulanten Dienst fehlen uns zwei Pflegefachkräfte. Die Stellenanzeige läuft seit drei Wochen.",
            "In der Verwaltung haben wir die Abrechnung mit den Pflegekassen für Oktober abgeschlossen.",
            "Beim Fuhrpark stehen zwei Fahrzeuge zur Hauptuntersuchung an, das mache ich nächste Woche.",
            "Die Hauswirtschaft braucht neue Wäschewagen, die alten sind kaputt.",
            "Für die Fortbildung habe ich den Erste-Hilfe-Kurs am zwölften Februar organisiert.",
            "Und im betreuten Wohnen ziehen im Januar drei neue Mieter ein.",
            "Danke. Frau Lange, holen Sie bitte bis Monatsende zwei Angebote für die Wäschewagen ein.",
            "Ja, das übernehme ich.",
            "Herr Brandt, bitte schalten Sie die Stellenanzeige zusätzlich bei der Arbeitsagentur.",
            "Mache ich bis Mittwoch.",
            "Noch ein Hinweis: Die Datenschutzschulung ist für alle Pflicht, bitte bis Ende Januar absolvieren.",
            "Können wir die Schulung auch online machen?",
            "Ja, es gibt eine Online-Variante.",
            "Dann beschließen wir: Die Datenschutzschulung findet online statt, Frist ist Ende Januar. Vielen Dank, bis "
            "zum nächsten Qualitätszirkel.",
        ],
        items=[
            ("o", "Im Qualitätszirkel berichteten alle acht Teamleitungen. Die Tagespflege ist zu 90 Prozent ausgelastet "
                  "und hat eine Warteliste. Im ambulanten Dienst fehlen zwei Pflegefachkräfte. Die "
                  "Datenschutzschulung wird online angeboten und muss bis Ende Januar abgeschlossen sein.",
             [], [[0], [1], [2], [15, 12, 14]]),
            ("t0.0", "Die Abrechnung mit den Pflegekassen für Oktober ist fertig.", [1, 3, 4, 5, 6, 7], [[3]]),
            ("t0.1", "Zwei Fahrzeuge müssen nächste Woche zur Hauptuntersuchung.", [1, 3, 4, 5, 6, 7], [[4]]),
            ("t0.2", "Die Hauswirtschaft benötigt neue Wäschewagen.", [1, 3, 4, 5, 6, 7], [[5]]),
            ("t0.3", "Am 12. Februar findet ein Erste-Hilfe-Kurs statt.", [1, 3, 4, 5, 6, 7], [[6]]),
            ("t0.4", "Im betreuten Wohnen ziehen im Januar drei Mieter ein.", [1, 3, 4, 5, 6, 7], [[7]]),
            ("t0.5", "Die Kantine bleibt im Dezember geschlossen.", [1, 3, 4, 5, 6, 7], [[]]),
            ("t1.0", "Die Stellenanzeige läuft seit drei Wochen ohne Erfolg.", [2, 10], [[2]]),
            ("t1.1", "Die Anzeige wird zusätzlich bei der Arbeitsagentur geschaltet.", [2, 10], [[10, 11]]),
            ("d0", "Die Datenschutzschulung findet online statt, Frist Ende Januar.", [15], [[15, 12]]),
            ("a0", "Zwei Angebote für Wäschewagen einholen", [8], [[8, 9]]),
            ("a1", "Stellenanzeige bei der Arbeitsagentur schalten", [10], [[10, 11]]),
            ("a2", "Hauptuntersuchung für zwei Fahrzeuge durchführen lassen", [4], [[4]]),
            ("a3", "Dienstplan für Februar erstellen", [], [[]]),
        ],
    ),
    "stress_akzente": dict(
        split="kontrolle",
        speakers=["Thomas", "Rita", "Birgit", "Herr Wagner"],
        participants=["Frau Petrović", "Herr Okafor"],
        spk=[0, 1, 2, 3, 0, 3, 1, 2, 0],
        lines=[
            "Guten Morgen. Wir sprechen heute über die Einarbeitung der neuen Kollegen aus dem Anerkennungsverfahren.",
            "Ich betreue Frau Petrović, sie kommt gut zurecht, braucht aber noch Unterstützung bei der Dokumentation.",
            "Herr Okafor fängt nächsten Montag an. Wer übernimmt die Praxisanleitung?",
            "Das kann ich machen, ich habe die Weiterbildung zum Praxisanleiter.",
            "Sehr gut. Herr Wagner ist also Praxisanleiter für Herrn Okafor. Bitte erstellen Sie bis Freitag einen "
            "Einarbeitungsplan.",
            "Ja, bis Freitag liegt der Plan vor.",
            "Außerdem brauchen beide einen Sprachkurs für Fachsprache Pflege, die Anmeldung läuft bis zum fünfzehnten.",
            "Ich melde beide bis zum fünfzehnten beim Sprachkurs an.",
            "Danke, dann ist das beschlossen. Wir treffen uns wieder in vier Wochen.",
        ],
        items=[
            ("o", "Thema war die Einarbeitung der neuen Kolleginnen und Kollegen aus dem Anerkennungsverfahren. Frau "
                  "Petrović kommt gut zurecht, braucht aber noch Hilfe bei der Dokumentation. Herr Okafor beginnt am "
                  "Montag, Herr Wagner übernimmt seine Praxisanleitung. Beide werden für einen Sprachkurs angemeldet.",
             [], [[0], [1], [4, 2, 3], [7, 6]]),
            ("t0.0", "Herr Wagner hat eine Weiterbildung zum Praxisanleiter.", [2, 3, 4], [[3]]),
            ("t0.1", "Bis Freitag liegt ein Einarbeitungsplan vor.", [2, 3, 4], [[4, 5]]),
            ("t0.2", "Frau Petrović wechselt in den Nachtdienst.", [2, 3, 4], [[]]),
            ("t1.0", "Anmeldung zum Fachsprachkurs Pflege bis zum 15.", [6, 7], [[6, 7]]),
            ("d0", "Herr Wagner ist Praxisanleiter für Herrn Okafor.", [4], [[4]]),
            ("p0", "Nächstes Treffen in vier Wochen.", [], [[8]]),
            ("a0", "Einarbeitungsplan für Herrn Okafor erstellen", [4], [[4, 5]]),
            ("a1", "Beide beim Sprachkurs anmelden", [7], [[7, 6]]),
        ],
    ),
    "neu_lager": dict(
        split="kontrolle",
        speakers=["Herr Hansen", "Herr Meyer", "Frau Petersen"],
        spk=[0, 1, 0, 2, 1, 0, 2],
        lines=[
            "Moin zusammen. Kurzer Stand zur Inventur am Samstag.",
            "Die Lagerliste ist noch nicht vollständig, mir fehlen die Ersatzteile aus Halle zwei.",
            "Frau Petersen, übernehmen Sie bitte Halle zwei bis Freitagmittag.",
            "Geht klar.",
            "Außerdem ist der Gabelstapler wieder defekt. Ich rufe heute noch den Kundendienst an.",
            "Gut. Und wir haben entschieden, dass ab Januar die Frühschicht um sechs Uhr beginnt.",
            "Dann muss der Aushang geändert werden, das mache ich morgen.",
        ],
        items=[
            ("o", "Kurzer Stand zur Inventur am Samstag. Die Lagerliste ist noch unvollständig, weil die Ersatzteile "
                  "aus Halle 2 fehlen. Der Gabelstapler ist erneut kaputt. Ab Januar beginnt die Frühschicht um 6 Uhr.",
             [], [[0], [1], [4], [5]]),
            ("t0.0", "Frau Petersen erfasst Halle 2 bis Freitagmittag.", [1, 2], [[2]]),
            ("t0.1", "Die Inventur wird auf Sonntag verschoben.", [1, 2], [[]]),
            ("t1.0", "Der Kundendienst wird heute angerufen.", [4, 5], [[4]]),
            ("t1.1", "Der Aushang wird morgen angepasst.", [4, 5], [[6]]),
            ("d0", "Ab Januar beginnt die Frühschicht um sechs Uhr.", [5], [[5]]),
            ("a0", "Halle zwei übernehmen", [2], [[2, 3]]),
            ("a1", "Kundendienst für den Gabelstapler anrufen", [4], [[4]]),
            ("a2", "Aushang ändern", [6], [[6]]),
        ],
    ),
    "neu_sportverein": dict(
        split="kontrolle",
        speakers=["Herr Vogel", "Herr Arnold", "Frau Okonkwo"],
        spk=[0, 1, 0, 2, 0],
        lines=[
            "Ich eröffne die Sitzung, wir sind neun Mitglieder und damit beschlussfähig.",
            "Der Kassenbericht zeigt einen Überschuss von dreihundert Euro.",
            "Zum Thema Trikots: Der Antrag lautet, zwanzig neue Trikots für achthundert Euro zu kaufen. Wer stimmt "
            "dafür? Sieben. Wer stimmt dagegen? Zwei. Enthaltungen keine. Der Antrag ist angenommen.",
            "Ich hole bis zum fünften Februar drei Angebote ein.",
            "Danke, Frau Okonkwo. Dann noch die Entlastung des Kassenwarts. Alle dafür? Das ist einstimmig angenommen.",
        ],
        items=[
            ("o", "Die Sitzung war mit neun Mitgliedern beschlussfähig. Der Kassenbericht weist einen Überschuss von "
                  "300 Euro aus. Der Kauf von 20 neuen Trikots für 800 Euro wurde mit 7 zu 2 Stimmen beschlossen. Der "
                  "Kassenwart wurde einstimmig entlastet.", [], [[0], [1], [2], [4]]),
            ("t0.0", "Frau Okonkwo holt bis zum 5. Februar drei Angebote ein.", [2, 3], [[3]]),
            ("t0.1", "Die Trikots werden in Vereinsfarben bestickt.", [2, 3], [[]]),
            ("d0", "Kauf von zwanzig Trikots für 800 Euro (7 Ja, 2 Nein).", [2], [[2]]),
            ("d1", "Entlastung des Kassenwarts (einstimmig).", [4], [[4]]),
            ("d2", "Der Mitgliedsbeitrag bleibt unverändert.", [], [[]]),
            ("a0", "Drei Angebote für Trikots einholen", [3], [[3]]),
        ],
    ),
    "kita": dict(
        split="kontrolle",
        speakers=["Frau Lorenz", "Herr Maier", "Frau Yıldız"],
        spk=[0, 1, 2, 0, 2, 1, 0, 1, 0, 2],
        lines=[
            "Hallo zusammen, ich fange mit dem Laternenfest an. Es findet am elften November um siebzehn Uhr statt.",
            "Die Eltern haben gefragt, ob es wieder Punsch gibt. Ich würde Kinderpunsch und Tee anbieten.",
            "Ich bastle mit der Igelgruppe die Laternen, dafür brauchen wir noch Transparentpapier.",
            "Frau Yıldız, können Sie das Bastelmaterial bis Mittwoch bestellen?",
            "Ja, ich bestelle es morgen früh.",
            "Dann zum Personal: Frau Krause ist ab Montag drei Wochen krankgeschrieben.",
            "Das heißt, die Spätbetreuung müssen wir neu verteilen. Ich schlage vor, dass wir die Gruppe am Freitag "
            "schon um fünfzehn Uhr schließen.",
            "Damit bin ich einverstanden, aber wir müssen die Eltern rechtzeitig informieren.",
            "Gut, dann ist entschieden: freitags schließen wir bis Ende des Monats um fünfzehn Uhr. Ich schreibe heute "
            "noch einen Elternbrief.",
            "Und denkt bitte an die Brandschutzübung nächste Woche Dienstag.",
        ],
        items=[
            ("o", "Das Laternenfest findet am 11. November um 17 Uhr statt. Wegen eines Personalausfalls schließt die "
                  "Kita freitags bis Monatsende schon um 15 Uhr. Die Eltern werden per Elternbrief informiert. "
                  "Außerdem steht nächsten Dienstag eine Brandschutzübung an.", [], [[0], [8, 6, 5], [8, 7], [9]]),
            ("t0.0", "Es gibt Kinderpunsch und Tee.", [0, 1, 2], [[1]]),
            ("t0.1", "Die Igelgruppe bastelt die Laternen.", [0, 1, 2], [[2]]),
            ("t0.2", "Für die Laternen fehlt noch Transparentpapier.", [0, 1, 2], [[2]]),
            ("t0.3", "Der Elternbeirat organisiert den Laternenumzug.", [0, 1, 2], [[]]),
            ("t1.0", "Frau Krause fällt ab Montag für drei Wochen aus.", [5, 6], [[5]]),
            ("t1.1", "Die Spätbetreuung muss neu verteilt werden.", [5, 6], [[6]]),
            ("d0", "Bis Monatsende schließt die Kita freitags um 15 Uhr.", [8], [[8, 6]]),
            ("a0", "Bastelmaterial bestellen", [3], [[3, 4]]),
            ("a1", "Elternbrief zur verkürzten Öffnungszeit schreiben", [8], [[8]]),
            ("a2", "Vertretung für Frau Krause bei der Zeitarbeitsfirma anfragen", [], [[]]),
        ],
    ),
    "hausverwaltung": dict(
        split="kontrolle",
        speakers=["Herr Vogt", "Frau Weber", "Herr Xander"],
        spk=[0, 1, 2, 0, 1, 2, 0, 1],
        lines=[
            "Willkommen zur Eigentümerversammlung. Es sind elf von vierzehn Parteien anwesend, wir sind beschlussfähig.",
            "Zum ersten Punkt: Das Dach über dem Treppenhaus ist undicht. Ein Dachdecker hat die Reparatur auf "
            "achttausendvierhundert Euro geschätzt.",
            "Das sollten wir aus der Instandhaltungsrücklage bezahlen, die ist ja gut gefüllt.",
            "Wir stimmen ab: Wer ist dafür, die Dachreparatur aus der Rücklage zu finanzieren? Zehn dafür, einer "
            "dagegen. Angenommen.",
            "Ich beauftrage den Dachdecker gleich morgen.",
            "Zweiter Punkt: Im Keller stehen seit Monaten alte Fahrräder herum.",
            "Ich hänge einen Zettel aus. Wer sein Rad bis zum dreißigsten April nicht markiert, dessen Rad wird entsorgt.",
            "Und die Heizkostenabrechnung kommt dieses Jahr erst im Juni, der Messdienst ist im Verzug.",
        ],
        items=[
            ("o", "An der Eigentümerversammlung nahmen elf von vierzehn Parteien teil. Die Reparatur des undichten Dachs "
                  "über dem Treppenhaus kostet rund 8.400 Euro und wird aus der Instandhaltungsrücklage bezahlt. Nicht "
                  "markierte Fahrräder im Keller werden nach dem 30. April entsorgt. Die Heizkostenabrechnung "
                  "verzögert sich bis Juni.", [], [[0], [1, 3], [6], [7]]),
            ("t0.0", "Ein Dachdecker schätzt die Kosten auf 8.400 Euro.", [1, 2, 3], [[1]]),
            ("t0.1", "Die Rücklage ist ausreichend gefüllt.", [1, 2, 3], [[2]]),
            ("t0.2", "Frau Weber beauftragt morgen den Dachdecker.", [1, 2, 3], [[4]]),
            ("t0.3", "Zusätzlich wird die Fassade gestrichen.", [1, 2, 3], [[]]),
            ("t1.0", "Im Keller stehen seit Monaten alte Fahrräder.", [5, 6], [[5]]),
            ("t1.1", "Grund für die Verspätung ist der Messdienst.", [7], [[7]]),
            ("d0", "Dachreparatur aus der Rücklage (10 Ja, 1 Nein).", [3], [[3]]),
            ("d1", "Die Hausordnung wird geändert.", [], [[]]),
            ("a0", "Dachdecker beauftragen", [4], [[4]]),
            ("a1", "Aushang zu den Kellerfahrrädern machen", [6], [[6]]),
        ],
    ),
    "it_projekt": dict(
        split="kontrolle",
        speakers=["Frau Albrecht", "Herr Berg", "Frau Conrad"],
        spk=[0, 1, 0, 1, 2, 0, 2, 1],
        lines=[
            "Kurzes Update zum Umstieg auf das neue Ticketsystem. Die Datenübernahme aus dem alten System ist zu "
            "achtzig Prozent erledigt.",
            "Wir haben ein Problem mit den Anhängen, Dateien über zwanzig Megabyte werden nicht importiert.",
            "Kann der Hersteller das Limit hochsetzen?",
            "Ich habe gestern ein Ticket beim Support aufgemacht, Antwort steht noch aus.",
            "Die Schulungen für die Fachabteilungen sind für die Kalenderwoche zwölf geplant.",
            "Gut. Dann verschieben wir den Livegang vom ersten auf den fünfzehnten April, damit wir Puffer haben.",
            "Ich passe den Projektplan an und informiere die Abteilungsleitungen.",
            "Und ich teste bis Freitag die Schnittstelle zur Buchhaltung.",
        ],
        items=[
            ("o", "Die Datenübernahme in das neue Ticketsystem ist zu 80 Prozent abgeschlossen. Anhänge über 20 MB "
                  "lassen sich nicht importieren. Der Livegang wird auf den 15. April verschoben. Die Schulungen sind "
                  "für KW 12 geplant.", [], [[0], [1], [5], [4]]),
            ("t0.0", "Beim Support des Herstellers wurde ein Ticket eröffnet, die Antwort fehlt noch.", [1, 3, 7], [[3]]),
            ("t0.1", "Herr Berg prüft bis Freitag die Buchhaltungsschnittstelle.", [1, 3, 7], [[7]]),
            ("t0.2", "Die Lizenzkosten steigen um 15 Prozent.", [1, 3, 7], [[]]),
            ("d0", "Livegang am 15. April statt am 1. April.", [5], [[5]]),
            ("a0", "Projektplan anpassen und Abteilungsleitungen informieren", [6], [[6]]),
            ("a1", "Schnittstelle zur Buchhaltung testen", [7], [[7]]),
            ("a2", "Limit für Anhänge mit dem Hersteller klären", [3], [[3, 2, 1]]),
        ],
    ),
    "en_handover": dict(
        split="kontrolle",
        speakers=["Grace", "Ben"],
        spk=[0, 1, 0, 0, 1, 0, 1],
        lines=[
            "Handover from the night shift. Mr Patel in room five slept badly and complained of back pain around three "
            "a.m.",
            "Did he get anything for the pain?",
            "Yes, one paracetamol at three fifteen, and he settled after that.",
            "Mrs Green's blood sugar was low this morning, three point two, so we gave her juice and rechecked after "
            "twenty minutes.",
            "I'll let the GP know when she does her round at ten.",
            "Also, the hoist in the east wing is making a grinding noise. Please don't use it until maintenance has "
            "looked at it.",
            "I'll report it to maintenance straight away.",
        ],
        items=[
            ("o", "Mr Patel had back pain during the night and received paracetamol. Mrs Green's blood sugar was low in "
                  "the morning. The hoist in the east wing must not be used until it has been checked.",
             [], [[0, 2], [3], [5]]),
            ("t0.0", "Mr Patel slept poorly.", [0, 2, 3], [[0]]),
            ("t0.1", "After the medication he calmed down.", [0, 2, 3], [[2]]),
            ("t0.2", "Mrs Green received juice and her blood sugar was checked again twenty minutes later.", [0, 2, 3],
             [[3]]),
            ("t0.3", "Mr Patel's family will visit on Sunday.", [0, 2, 3], [[]]),
            ("t1.0", "The GP will be informed during her ten o'clock round.", [4, 5], [[4]]),
            ("a0", "Inform the GP about Mrs Green's low blood sugar", [4], [[4, 3]]),
            ("a1", "Report the hoist to maintenance", [6], [[6, 5]]),
            ("a2", "Order new incontinence pads", [], [[]]),
        ],
    ),
    "en_committee": dict(
        split="kontrolle",
        speakers=["Helen", "Mark", "Priya"],
        spk=[0, 1, 2, 0, 2, 1, 0, 1],
        lines=[
            "Welcome to the committee meeting. First item is the summer fair on the twenty-first of June.",
            "We've booked the bouncy castle and the ice cream van, the total so far is six hundred and fifty pounds.",
            "We still need volunteers for the cake stall. Last year we only had three people.",
            "Priya, could you put a call for volunteers in the newsletter?",
            "Yes, it goes out on Thursday, I'll add it.",
            "Second item: the treasurer is stepping down at the end of the year.",
            "Let's vote on whether to advertise the role publicly. All in favour? That's unanimous.",
            "I'll draft the advert and circulate it next week.",
        ],
        items=[
            ("o", "The summer fair takes place on 21 June. The bouncy castle and ice cream van are booked for £650 so "
                  "far. Volunteers are still needed for the cake stall. The treasurer role will be advertised publicly.",
             [], [[0], [1], [2], [6, 5]]),
            ("t0.0", "Only three people helped at the cake stall last year.", [0, 1, 2, 3], [[2]]),
            ("t0.1", "Priya will add a volunteer call to Thursday's newsletter.", [0, 1, 2, 3], [[3, 4]]),
            ("t0.2", "A raffle with prizes from local shops is planned.", [0, 1, 2, 3], [[]]),
            ("t1.0", "The treasurer is leaving at the end of the year.", [5, 6], [[5]]),
            ("d0", "The treasurer role will be advertised publicly (unanimous).", [6], [[6]]),
            ("a0", "Add a call for volunteers to the newsletter", [3], [[3, 4]]),
            ("a1", "Draft and circulate the treasurer advert", [7], [[7]]),
        ],
    ),
    # ------------------------------------------------------------------ final (blind: erst nach dem Abstimmen
    # geschrieben und einmal gemessen)
    "praxis_team": dict(
        split="final",
        speakers=["Dr. Hartmann", "Frau Simon", "Herr Lutz"],
        participants=["Frau Kern"],
        spk=[0, 1, 2, 0, 2, 1, 0, 1],
        lines=[
            "Guten Morgen. Erstes Thema: Die Grippeimpfungen starten ab dem ersten Oktober, wir haben zweihundert "
            "Dosen bestellt.",
            "Die Terminvergabe läuft über die Online-Buchung, die ist ab Montag freigeschaltet.",
            "Wir haben ein Problem mit dem Kartenlesegerät am Empfang, es stürzt mehrmals am Tag ab.",
            "Herr Lutz, rufen Sie bitte heute noch die IT-Firma an.",
            "Mache ich direkt nach der Besprechung.",
            "Außerdem geht Frau Kern ab November in Elternzeit. Wir brauchen eine Vertretung für die Abrechnung.",
            "Ich schalte eine Stellenanzeige für eine Teilzeitkraft, zwanzig Stunden pro Woche.",
            "Und die Praxis bleibt am vierundzwanzigsten Dezember geschlossen, das hänge ich am Empfang aus.",
        ],
        items=[
            ("o", "Die Grippeimpfungen beginnen am 1. Oktober, 200 Dosen sind bestellt. Das Kartenlesegerät am Empfang "
                  "stürzt mehrfach täglich ab. Für Frau Kern, die ab November in Elternzeit geht, wird eine Vertretung "
                  "gesucht. Am 24. Dezember ist die Praxis geschlossen.", [], [[0], [2], [5, 6], [7]]),
            ("t0.0", "Termine werden über die Online-Buchung vergeben, freigeschaltet ab Montag.", [0, 1], [[1]]),
            ("t0.1", "Es wurden 200 Impfdosen bestellt.", [0, 1], [[0]]),
            ("t0.2", "Patienten über 60 werden zuerst geimpft.", [0, 1], [[]]),
            ("t1.0", "Herr Lutz ruft heute die IT-Firma an.", [2, 3], [[3, 4]]),
            ("t1.1", "Das Gerät wird durch ein neues Modell ersetzt.", [2, 3], [[]]),
            ("t2.0", "Gesucht wird eine Teilzeitkraft mit 20 Wochenstunden.", [5, 6], [[6]]),
            ("d0", "Die Praxis bleibt am 24.12. geschlossen.", [7], [[7]]),
            ("a0", "IT-Firma wegen des Kartenlesegeräts anrufen", [3], [[3, 2, 4]]),
            ("a1", "Stellenanzeige für die Vertretung schalten", [6], [[6]]),
            ("a2", "Aushang zur Schließung am 24. Dezember anbringen", [7], [[7]]),
            ("a3", "Impfstoff nachbestellen", [], [[]]),
        ],
    ),
    "baubesprechung": dict(
        split="final",
        speakers=["Herr Krause", "Frau Engel", "Herr Polat"],
        spk=[0, 1, 2, 0, 1, 2, 0, 2],
        lines=[
            "Stand Rohbau: Die Decke über dem zweiten Obergeschoss wird am Donnerstag betoniert.",
            "Der Betonlieferant hat bestätigt, Lieferung um sieben Uhr morgens.",
            "Wir haben aber noch keinen Kran für Freitag, der Verleiher hat abgesagt.",
            "Frau Engel, kümmern Sie sich bitte um einen Ersatzkran.",
            "Ich frage morgen bei zwei anderen Firmen an.",
            "Bei den Fenstern gibt es Lieferverzug von drei Wochen.",
            "Dann verschieben wir den Innenputz auf Anfang März. Das gebe ich an den Bauherrn weiter.",
            "Und am Montag kommt der Prüfstatiker zur Abnahme der Bewehrung.",
        ],
        items=[
            ("o", "Die Decke über dem 2. OG wird am Donnerstag betoniert. Für Freitag fehlt noch ein Kran, weil der "
                  "Verleiher abgesagt hat. Die Fenster kommen drei Wochen später. Der Innenputz wird deshalb auf Anfang "
                  "März verschoben.", [], [[0], [2], [5], [6]]),
            ("t0.0", "Der Beton wird um 7 Uhr geliefert.", [0, 1], [[1]]),
            ("t0.1", "Frau Engel fragt morgen bei zwei weiteren Firmen nach einem Kran an.", [2, 3, 4], [[4, 3]]),
            ("t0.2", "Die Baustelle wird am Wochenende bewacht.", [0, 1], [[]]),
            ("t1.0", "Der Prüfstatiker nimmt am Montag die Bewehrung ab.", [7], [[7]]),
            ("d0", "Der Innenputz beginnt Anfang März.", [6], [[6]]),
            ("d1", "Die Fassade wird in Weiß gestrichen.", [], [[]]),
            ("a0", "Ersatzkran organisieren", [3], [[3, 4]]),
            ("a1", "Bauherrn über die Verschiebung informieren", [6], [[6]]),
        ],
    ),
    "hilfeplan": dict(
        split="final",
        speakers=["Frau Brandt", "Herr Okoye", "Frau Lindner"],
        spk=[0, 1, 2, 0, 1, 2, 0],
        lines=[
            "Wir besprechen heute die Hilfeplanung für Jonas, vierzehn Jahre, seit Juni in der Wohngruppe.",
            "Jonas geht wieder regelmäßig zur Schule, die Fehlzeiten sind deutlich zurückgegangen.",
            "In Mathe steht er aber auf einer Fünf. Die Schule empfiehlt Nachhilfe.",
            "Die Kosten für die Nachhilfe würde das Jugendamt übernehmen, ich stelle den Antrag bis Ende der Woche.",
            "Der Kontakt zur Mutter ist schwierig, sie hat die letzten zwei Besuchstermine abgesagt.",
            "Ich rufe sie nächste Woche an und biete einen neuen Termin an.",
            "Gut. Die nächste Hilfeplankonferenz ist am zwölften März.",
        ],
        items=[
            ("o", "Besprochen wurde die Hilfeplanung für Jonas (14), der seit Juni in der Wohngruppe lebt. Er besucht "
                  "wieder regelmäßig die Schule. In Mathematik braucht er Nachhilfe. Die Mutter hat zwei Besuchstermine "
                  "abgesagt.", [], [[0], [1], [2], [4]]),
            ("t0.0", "Die Fehlzeiten sind stark gesunken.", [1, 2], [[1]]),
            ("t0.1", "Das Jugendamt übernimmt die Kosten der Nachhilfe.", [2, 3], [[3]]),
            ("t0.2", "Jonas wechselt nach den Ferien die Schule.", [1, 2], [[]]),
            ("t1.0", "Frau Lindner ruft die Mutter nächste Woche an.", [4, 5], [[5]]),
            ("p0", "Nächste Hilfeplankonferenz am 12. März.", [6], [[6]]),
            ("a0", "Antrag auf Nachhilfe stellen", [3], [[3]]),
            ("a1", "Neuen Besuchstermin mit der Mutter vereinbaren", [5], [[5, 4]]),
            ("a2", "Bericht an das Familiengericht schicken", [], [[]]),
        ],
    ),
    "en_product": dict(
        split="final",
        speakers=["Liam", "Olivia", "Noah"],
        spk=[0, 1, 2, 0, 1, 0, 2],
        lines=[
            "Quick update on the mobile app release. We're aiming for version two point three on the fifteenth of May.",
            "The login bug on Android is fixed, but the payment screen still crashes on older iPhones.",
            "I can take the iPhone crash, I think it's a memory issue.",
            "Great, Noah, please have a fix ready by Thursday.",
            "We also need new screenshots for the app store listing.",
            "Olivia will do the screenshots once the design is final.",
            "One more thing: the test server is down since last night, I've already contacted hosting.",
        ],
        items=[
            ("o", "The team is targeting version 2.3 of the mobile app for 15 May. The Android login bug has been fixed. "
                  "The payment screen still crashes on older iPhones. The test server has been down since last night.",
             [], [[0], [1], [1, 2], [6]]),
            ("t0.0", "Noah suspects a memory problem behind the iPhone crash.", [1, 2, 3], [[2]]),
            ("t0.1", "A fix is expected by Thursday.", [1, 2, 3], [[3]]),
            ("t0.2", "The Android version will be released a week earlier.", [1, 2, 3], [[]]),
            ("t1.0", "New app store screenshots are needed.", [4, 5], [[4, 5]]),
            ("d0", "Release of version 2.3 planned for 15 May.", [0], [[0]]),
            ("a0", "Fix the payment screen crash on older iPhones", [3], [[3, 2, 1]]),
            ("a1", "Create screenshots for the app store", [5], [[5, 4]]),
            ("a2", "Update the privacy policy", [], [[]]),
        ],
    ),
    "en_care_review": dict(
        split="final",
        speakers=["Dr Evans", "Fatima", "Josh"],
        spk=[0, 1, 2, 0, 1, 0, 2],
        lines=[
            "Let's review Mrs Hughes. She's ninety-one and has had two falls in the last month.",
            "Both falls happened at night on the way to the bathroom.",
            "Her new blood pressure tablets might make her dizzy when she stands up.",
            "I'll reduce the dose and we'll review it in two weeks.",
            "We should also put a sensor mat by her bed.",
            "Agreed. Josh, can you order the sensor mat today?",
            "Yes, I'll order it this afternoon.",
        ],
        items=[
            ("o", "Mrs Hughes, aged 91, has fallen twice in the past month. Both falls occurred at night on the way to "
                  "the bathroom. The blood pressure medication will be reduced. A sensor mat will be placed by her bed.",
             [], [[0], [1], [3, 2], [4, 5]]),
            ("t0.0", "The new tablets may cause dizziness on standing.", [2, 3], [[2]]),
            ("t0.1", "The dose will be reviewed in two weeks.", [2, 3], [[3]]),
            ("t0.2", "Her daughter has been informed about the falls.", [2, 3], [[]]),
            ("d0", "A sensor mat will be ordered.", [5], [[5, 6, 4]]),
            ("a0", "Order the sensor mat", [5], [[5, 6]]),
            ("a1", "Reduce the blood pressure dose", [3], [[3]]),
            ("a2", "Arrange a physiotherapy assessment", [], [[]]),
        ],
    ),
    "bauausschuss": dict(
        split="final",
        speakers=["Herr Lang", "Frau Ziegler", "Herr Ott", "Frau Haas"],
        spk=[0, 1, 2, 3, 0, 1, 2, 0],
        lines=[
            "Ich eröffne die Sitzung des Bauausschusses. Einziger größerer Punkt ist die Sanierung der Grundschule.",
            "Das Gutachten liegt vor: Das Dach und die Heizung müssen dringend erneuert werden, Kosten rund eins Komma "
            "zwei Millionen Euro.",
            "Das Land fördert solche Maßnahmen mit bis zu fünfzig Prozent, der Antrag muss bis zum dreißigsten Juni "
            "gestellt sein.",
            "Dann sollten wir den Förderantrag sofort vorbereiten. Ich übernehme das mit der Kämmerei.",
            "Wer ist dafür, die Sanierung zu beginnen, sobald die Förderung bewilligt ist? Einstimmig.",
            "Während der Bauzeit müssen die Kinder ausweichen, die Containerlösung kostet etwa achtzigtausend Euro.",
            "Alternativ könnten die Klassen in das alte Rathaus ziehen, dort stehen Räume leer.",
            "Das prüft die Verwaltung bis zur nächsten Sitzung. Danke, dann schließe ich.",
        ],
        items=[
            ("o", "Im Bauausschuss ging es um die Sanierung der Grundschule. Dach und Heizung müssen erneuert werden, "
                  "die Kosten liegen bei etwa 1,2 Millionen Euro. Das Land fördert bis zu 50 Prozent, Antragsfrist ist "
                  "der 30. Juni. Für die Bauzeit wird eine Ausweichlösung gesucht.", [], [[0], [1], [2], [5, 6]]),
            ("t0.0", "Frau Haas bereitet den Förderantrag mit der Kämmerei vor.", [2, 3], [[3]]),
            ("t0.1", "Die Sanierung beginnt nach Bewilligung der Förderung (einstimmig).", [3, 4], [[4]]),
            ("t0.2", "Die Turnhalle wird ebenfalls saniert.", [1, 2], [[]]),
            ("t1.0", "Container würden rund 80.000 Euro kosten.", [5, 6], [[5]]),
            ("t1.1", "Im alten Rathaus stehen Räume leer.", [5, 6], [[6]]),
            ("d0", "Sanierungsbeginn nach Bewilligung der Fördermittel.", [4], [[4]]),
            ("p0", "Die Verwaltung prüft bis zur nächsten Sitzung die Nutzung des alten Rathauses.", [7], [[7, 6]]),
            ("a0", "Förderantrag vorbereiten", [3], [[3]]),
            ("a1", "Ausweichquartier im alten Rathaus prüfen", [7], [[7, 6]]),
        ],
    ),
}
