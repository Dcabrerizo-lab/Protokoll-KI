package de.protokollki.engine

import de.protokollki.data.Branche
import de.protokollki.data.Unterbereich

/**
 * Fachwortschatz je Branche: Begriffe, Gesetzesnamen und Abkürzungen, die die Spracherkennung
 * häufig falsch schreibt (Komposita, Abkürzungen, Eigennamen). Getrennt vom eigenen Wörterbuch;
 * eigene Begriffe haben Vorrang (siehe [Vocabulary.correct]).
 *
 * Die PC-Version (pc/pkpc/branchen.py) enthält dieselben Listen; pc/tests/test_parity.py prüft das.
 * Format: ein Begriff je Zeile, Zeilen mit # sind Kommentare.
 */
object Branchenwortschatz {

    fun terms(branche: Branche, subareas: Set<Unterbereich> = emptySet()): List<String> {
        val lists = mutableListOf(BRANCHEN[branche].orEmpty())
        subareas.filter { it.branche == branche }.sortedBy { it.ordinal }
            .forEach { lists += UNTERBEREICHE[it].orEmpty() }
        return lists.flatten().distinctBy { it.lowercase() }
    }

    /**
     * Häufige deutsche Wörter, die einem Fachbegriff ähneln, aber selbst richtig sind
     * ("Verletzung" ≠ "Versetzung"). Werden nie durch einen Branchenbegriff ersetzt.
     * Erzeugt mit scripts/bench/branchen_schutz.py (Wortfrequenzliste), normalisiert (klein, ß → ss).
     */
    val protectedNorms: Set<String> by lazy { words(GESCHUETZT).toSet() }

    internal fun words(block: String): List<String> =
        block.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    private val BRANCHEN: Map<Branche, List<String>> by lazy {
        mapOf(
            Branche.MEDIZIN to words(MEDIZIN),
            Branche.PFLEGE to words(PFLEGE),
            Branche.SOZIAL to words(SOZIAL),
            Branche.RECHT to words(RECHT),
            Branche.VERWALTUNG to words(VERWALTUNG),
            Branche.MITBESTIMMUNG to words(MITBESTIMMUNG),
            Branche.VEREIN to words(VEREIN),
        )
    }

    private val UNTERBEREICHE: Map<Unterbereich, List<String>> by lazy {
        mapOf(
            Unterbereich.JUGENDHILFE to words(JUGENDHILFE),
            Unterbereich.EINGLIEDERUNGSHILFE to words(EINGLIEDERUNGSHILFE),
            Unterbereich.ALTENHILFE to words(ALTENHILFE),
            Unterbereich.BERATUNG to words(BERATUNG),
            Unterbereich.MIGRATION to words(MIGRATION),
        )
    }

    // ------------------------------------------------------------------ Medizin / Praxis
    private const val MEDIZIN = """
# Praxisorganisation und Abrechnung
Praxisverwaltungssystem
Telematikinfrastruktur
TI-Konnektor
Konnektor
SMC-B
eHBA
KIM
E-Rezept
eAU
Arbeitsunfähigkeitsbescheinigung
elektronische Patientenakte
ePA
Kassenärztliche Vereinigung
Kassenärztliche Bundesvereinigung
EBM
GOÄ
Gebührenordnungsposition
Quartalsabrechnung
Wirtschaftlichkeitsprüfung
Regress
Budgetierung
Fallzahl
IGeL-Leistung
Überweisungsschein
Akutsprechstunde
Terminservicestelle
Disease-Management-Programm
DMP
Chronikerpauschale
Hausarztzentrierte Versorgung
Entlassmanagement
Entlassbrief
Arztbrief
Krankenhauseinweisung
Heilmittelverordnung
Hilfsmittelverordnung
Häusliche Krankenpflege
Betäubungsmittelrezept
BtM-Rezept
Privatrezept
Medizinische Fachangestellte
MFA
Praxisbegehung
QM-Handbuch
Qualitätsmanagement
Hygieneplan
Medizinproduktegesetz
Medizinprodukte-Betreiberverordnung
Infektionsschutzgesetz
IfSG
Meldepflicht
Gesundheitsamt
Schweigepflichtentbindung
# Untersuchung und Befund
Anamnese
Differenzialdiagnose
Verdachtsdiagnose
Befundbesprechung
Vorsorgeuntersuchung
Gesundheitsuntersuchung
Check-up
Blutentnahme
Blutbild
Differenzialblutbild
HbA1c
Kreatinin
eGFR
CRP
TSH
INR
Quick-Wert
Langzeit-EKG
Belastungs-EKG
Langzeitblutdruckmessung
Spirometrie
Lungenfunktion
Sonografie
Echokardiografie
Koloskopie
Gastroskopie
Mammografie
Computertomografie
Magnetresonanztomografie
Impfpass
Pneumokokken
Influenza
Auffrischimpfung
# Diagnosen und Medikation
Hypertonie
Diabetes mellitus
Herzinsuffizienz
Vorhofflimmern
Koronare Herzkrankheit
COPD
Asthma bronchiale
Niereninsuffizienz
Hypothyreose
Polyneuropathie
Polymedikation
Medikationsplan
Bundeseinheitlicher Medikationsplan
Wechselwirkung
Kontraindikation
Antikoagulation
Marcumar
Metformin
Metamizol
Ibuprofen
Ramipril
Bisoprolol
Amlodipin
Pantoprazol
Simvastatin
Atorvastatin
L-Thyroxin
Torasemid
Apixaban
Rivaroxaban
Amoxicillin
Kortison
Insulintherapie
Physiotherapie
Ergotherapie
Logopädie
Patientenverfügung
Vorsorgevollmacht
"""

    // ------------------------------------------------------------------ Pflege
    private const val PFLEGE = """
# Pflegeversicherung und Begutachtung
Pflegegrad
Pflegekasse
Pflegeversicherung
Medizinischer Dienst
MDK
Begutachtung
Pflegegutachten
Höherstufung
Höherstufungsantrag
Neues Begutachtungsassessment
NBA
Pflegesachleistung
Pflegegeld
Kombinationsleistung
Verhinderungspflege
Kurzzeitpflege
Tagespflege
Nachtpflege
Entlastungsbetrag
Beratungseinsatz
Pflegeberatung
Pflegestützpunkt
Wohngruppenzuschlag
Pflegehilfsmittel
Wohnumfeldverbessernde Maßnahmen
Einrichtungseinheitlicher Eigenanteil
Investitionskosten
Pflegesatz
Pflegesatzverhandlung
Personalbemessungsverfahren
Fachkraftquote
Heimaufsicht
Qualitätsprüfung
Qualitätsindikatoren
Wohn- und Betreuungsvertragsgesetz
WBVG
Pflegeberufegesetz
Pflegestärkungsgesetz
SGB V
SGB XI
# Leistungen und Dokumentation
Häusliche Krankenpflege
HKP
Behandlungspflege
Grundpflege
Leistungskomplex
Leistungsnachweis
Pflegedokumentation
Strukturmodell
Strukturierte Informationssammlung
SIS
Maßnahmenplan
Pflegeplanung
Pflegebericht
Pflegevisite
Pflegeanamnese
Risikoeinschätzung
Expertenstandard
Biografiearbeit
Tourenplanung
Tourenplan
Dienstplan
Schichtübergabe
Rufbereitschaft
Bereitschaftsdienst
# Pflegefachliche Begriffe
Dekubitus
Dekubitusprophylaxe
Dekubitusrisiko
Braden-Skala
Sturzprophylaxe
Sturzrisiko
Sturzprotokoll
Kontrakturenprophylaxe
Pneumonieprophylaxe
Thromboseprophylaxe
Intertrigoprophylaxe
Mobilisation
Lagerungsplan
Wechseldruckmatratze
Inkontinenz
Inkontinenzversorgung
Dauerkatheter
Suprapubischer Katheter
PEG-Sonde
Sondenkost
Trinkprotokoll
Flüssigkeitsbilanz
Ernährungsprotokoll
Mangelernährung
Schmerzerfassung
Schmerzskala
Vitalzeichen
Blutzuckermessung
Insulingabe
Korrekturschema
Bedarfsmedikation
Medikamentengabe
Betäubungsmittelbuch
Wundmanagement
Wunddokumentation
Verbandswechsel
Hydrokolloidverband
Wundexperte
MRSA
Händedesinfektion
Hygienebeauftragte
Demenz
Validation
Herausforderndes Verhalten
Freiheitsentziehende Maßnahmen
Palliativversorgung
SAPV
Sterbebegleitung
Hospiz
# Personal und Organisation
Pflegefachkraft
Pflegefachfrau
Pflegefachmann
Pflegehilfskraft
Pflegeassistenz
Pflegedienstleitung
PDL
Wohnbereichsleitung
Praxisanleitung
Praxisanleiterin
Praxisanleiter
Generalistische Pflegeausbildung
Anerkennungsverfahren
Einarbeitungsplan
Betreuungskraft
Alltagsbegleitung
Folgeverordnung
Verordnung häuslicher Krankenpflege
Sanitätshaus
Betreuungsgericht
Patientenverfügung
Vorsorgevollmacht
"""

    // ------------------------------------------------------------------ Wohlfahrtspflege und Soziale Arbeit (Grundwortschatz)
    private const val SOZIAL = """
# Sozialgesetzbücher
Sozialgesetzbuch
SGB I
SGB II
SGB III
SGB IV
SGB V
SGB VI
SGB VII
SGB VIII
SGB IX
SGB X
SGB XI
SGB XII
SGB XIV
Bürgergeld
Grundsicherung
Hilfe zum Lebensunterhalt
Hilfe zur Pflege
Bildung und Teilhabe
Wohngeld
Kinderzuschlag
Sozialhilfe
Jobcenter
Agentur für Arbeit
Sozialamt
# Träger, Leistungen, Finanzierung
Träger
freier Träger
öffentlicher Träger
Kostenträger
Leistungsträger
Leistungserbringer
Leistungsberechtigte
Leistungsberechtigter
Leistungsvereinbarung
Vergütungsvereinbarung
Entgeltvereinbarung
Rahmenvertrag
Fachleistungsstunde
FLS
Kostenübernahme
Kostenzusage
Bewilligung
Bewilligungsbescheid
Bewilligungszeitraum
Folgeantrag
Widerspruchsfrist
Mitwirkungspflicht
Zuwendungsbescheid
Verwendungsnachweis
Sachbericht
Fördermittel
Eigenmittel
Subsidiaritätsprinzip
# Wohlfahrtsverbände
Freie Wohlfahrtspflege
Wohlfahrtsverband
Spitzenverband
Diakonie
Diakonisches Werk
Caritas
Caritasverband
Paritätischer Wohlfahrtsverband
Der Paritätische
Arbeiterwohlfahrt
AWO
Deutsches Rotes Kreuz
DRK
Zentralwohlfahrtsstelle der Juden in Deutschland
# Hilfeplanung und Fallarbeit
Hilfeplan
Hilfeplangespräch
Hilfeplanung
Hilfeplanfortschreibung
Fallverantwortung
Fallführung
Fallberatung
Kollegiale Beratung
Supervision
Intervision
Ressourcenorientierung
Sozialraumorientierung
Sozialraum
Netzwerkarbeit
Teilhabe
Inklusion
Partizipation
Krisenintervention
Deeskalation
Gewaltschutz
Schutzkonzept
Präventionskonzept
Erweitertes Führungszeugnis
Sozialdatenschutz
Schweigepflichtentbindung
Einverständniserklärung
Verlaufsdokumentation
Aktenvermerk
Entwicklungsbericht
Qualitätsentwicklung
Clearing
Clearingverfahren
Gemeinwesenarbeit
Quartiersmanagement
Streetwork
Niedrigschwellig
Wohnungslosenhilfe
Suchthilfe
Straffälligenhilfe
Rechtliche Betreuung
Betreuungsgericht
Familiengericht
Sozialgericht
Sozialarbeiterin
Sozialarbeiter
Sozialpädagogin
Sozialpädagoge
Heilpädagogin
Ehrenamtskoordination
"""

    private const val JUGENDHILFE = """
Jugendamt
Allgemeiner Sozialer Dienst
ASD
Hilfen zur Erziehung
HzE
Sozialpädagogische Familienhilfe
SPFH
Erziehungsbeistandschaft
Erziehungsbeistand
Heimerziehung
Inobhutnahme
Kindeswohl
Kindeswohlgefährdung
Gefährdungseinschätzung
Gefährdungsmeldung
insoweit erfahrene Fachkraft
ISEF
Schutzauftrag
Schutzplan
Vormundschaft
Amtsvormund
Vormund
Ergänzungspflegschaft
Pflegefamilie
Bereitschaftspflege
Personensorgeberechtigte
Sorgerecht
Umgangsrecht
Umgangskontakt
begleiteter Umgang
Verfahrensbeistand
Jugendhilfe im Strafverfahren
Jugendgerichtshilfe
Schulsozialarbeit
Schulbegleitung
Integrationshilfe
Offene Kinder- und Jugendarbeit
Kindertagesstätte
Kindertagespflege
Frühe Hilfen
Kinder- und Jugendhilfegesetz
KJHG
Kinder- und Jugendstärkungsgesetz
KJSG
Seelische Behinderung
Careleaver
Verselbstständigung
Betreutes Jugendwohnen
Intensivpädagogik
Wohngruppe
Elternarbeit
Hilfeplankonferenz
Genogramm
Sozialpädagogische Diagnose
"""

    private const val EINGLIEDERUNGSHILFE = """
Eingliederungshilfe
Bundesteilhabegesetz
BTHG
Gesamtplanverfahren
Gesamtplan
Gesamtplankonferenz
Teilhabeplan
Teilhabeplanverfahren
Teilhabeplankonferenz
Integrierter Teilhabeplan
ITP
Bedarfsermittlung
Bedarfsermittlungsinstrument
ICF
Assistenzleistungen
Qualifizierte Assistenz
Fachleistung
Existenzsichernde Leistungen
Besondere Wohnform
Ambulant Betreutes Wohnen
BeWo
Werkstatt für behinderte Menschen
WfbM
Werkstattrat
Frauenbeauftragte
Budget für Arbeit
Budget für Ausbildung
Persönliches Budget
Tagesförderstätte
Förderbereich
Schwerbehindertenausweis
Grad der Behinderung
GdB
Merkzeichen
Ergänzende unabhängige Teilhabeberatung
EUTB
Leistungen zur Teilhabe
Soziale Teilhabe
Teilhabe am Arbeitsleben
Rehabilitationsträger
Eingliederungshilfeträger
Landschaftsverband
Heilerziehungspflege
Heilerziehungspfleger
Unterstützte Kommunikation
Leichte Sprache
Inklusionsbetrieb
Integrationsfachdienst
Wunsch- und Wahlrecht
Mehrbedarf
Teilhabeassistenz
"""

    private const val ALTENHILFE = """
Altenhilfe
Seniorenberatung
Quartiersarbeit
Begegnungsstätte
Seniorentreff
Betreutes Wohnen
Service-Wohnen
Pflegestützpunkt
Pflegeberatung
Pflegegrad
Demenzcafé
Angehörigenarbeit
Angehörigengruppe
Alltagsbegleitung
Betreuungskraft
Entlastungsbetrag
Nachbarschaftshilfe
Essen auf Rädern
Hausnotruf
Tagespflege
Kurzzeitpflege
Verhinderungspflege
Heimbeirat
Bewohnervertretung
Hospizarbeit
Palliativversorgung
Betreuungsverfügung
Vorsorgevollmacht
Patientenverfügung
Grundsicherung im Alter
Altersarmut
Vereinsamung
Wohnraumanpassung
Biografiearbeit
Seniorenvertretung
"""

    private const val BERATUNG = """
Beratungsstelle
Erstgespräch
Erstberatung
Beratungsprozess
Schuldnerberatung
Insolvenzberatung
Verbraucherinsolvenz
Restschuldbefreiung
Pfändungsschutzkonto
P-Konto
Erziehungsberatung
Familienberatung
Paarberatung
Schwangerschaftskonfliktberatung
Schwangerschaftsberatung
Beratungsschein
Suchtberatung
Abstinenz
Substitution
Entgiftung
Entwöhnungsbehandlung
Rückfallprophylaxe
Selbsthilfegruppe
Lebensberatung
Online-Beratung
Systemische Beratung
Zielvereinbarung
Ressourcenanalyse
Zeugnisverweigerungsrecht
Beratungsdokumentation
Gewaltschutzgesetz
Frauenhaus
Interventionsstelle
Täterarbeit
Trennungs- und Scheidungsberatung
Mediation
Opferberatung
"""

    private const val MIGRATION = """
Migrationsberatung
Migrationsberatung für erwachsene Zuwanderer
MBE
Jugendmigrationsdienst
JMD
Flüchtlingsberatung
Asylverfahren
Asylantrag
Asylbewerberleistungsgesetz
AsylbLG
Aufenthaltsgesetz
AufenthG
Aufenthaltstitel
Aufenthaltserlaubnis
Niederlassungserlaubnis
Aufenthaltsgestattung
Duldung
Ausbildungsduldung
Beschäftigungsduldung
Chancen-Aufenthaltsrecht
Fiktionsbescheinigung
Ausländerbehörde
Bundesamt für Migration und Flüchtlinge
BAMF
Integrationskurs
Berufssprachkurs
Sprachmittlung
Sprachmittler
Anerkennungsverfahren
Anerkennungsberatung
Familiennachzug
Einbürgerung
Gemeinschaftsunterkunft
Erstaufnahmeeinrichtung
unbegleitete minderjährige Ausländer
umA
Altersfeststellung
Dublin-Verfahren
subsidiärer Schutz
Flüchtlingsschutz
Abschiebungsverbot
Härtefallkommission
Wohnsitzauflage
Beschäftigungserlaubnis
Westbalkanregelung
Blaue Karte EU
"""

    // ------------------------------------------------------------------ Recht / Kanzlei
    private const val RECHT = """
# Mandat und Kanzlei
Mandant
Mandantin
Mandatsvereinbarung
Vergütungsvereinbarung
Prozessvollmacht
Aktenzeichen
Fristenkalender
Wiedervorlage
Notfrist
Berufungsfrist
Revisionsfrist
Begründungsfrist
Interessenkollision
Rechtsanwaltsfachangestellte
beA
Rechtsanwaltskammer
BRAO
Rechtsschutzversicherung
Deckungszusage
Kostennote
Vorschussrechnung
Rechtsanwaltsvergütungsgesetz
RVG
Gerichtskostengesetz
Streitwert
Gegenstandswert
Kostenfestsetzungsbeschluss
Prozesskostenhilfe
Verfahrenskostenhilfe
Beratungshilfe
# Verfahren
Klageschrift
Klageerwiderung
Klageerhebung
Klagerücknahme
Schriftsatz
Replik
Duplik
Beweisantrag
Beweisaufnahme
Beweislast
Zeugenvernehmung
Sachverständigengutachten
Mündliche Verhandlung
Güteverhandlung
Gütetermin
Kammertermin
Vergleichsvorschlag
Widerrufsvergleich
Versäumnisurteil
Anerkenntnisurteil
Mahnbescheid
Mahnverfahren
Vollstreckungsbescheid
Zwangsvollstreckung
Gerichtsvollzieher
Pfändungs- und Überweisungsbeschluss
Einstweilige Verfügung
Einstweiliger Rechtsschutz
Berufung
Revision
Nichtzulassungsbeschwerde
Rechtsmittel
Rechtskraft
Akteneinsicht
Ermittlungsverfahren
Staatsanwaltschaft
Strafbefehl
Hauptverhandlung
Pflichtverteidiger
Nebenklage
# Gerichte
Amtsgericht
Landgericht
Oberlandesgericht
Bundesgerichtshof
BGH
Arbeitsgericht
Landesarbeitsgericht
Bundesarbeitsgericht
BAG
Sozialgericht
Landessozialgericht
Verwaltungsgericht
Oberverwaltungsgericht
Finanzgericht
Bundesverfassungsgericht
# Gesetze und Rechtsgebiete
Bürgerliches Gesetzbuch
BGB
Zivilprozessordnung
ZPO
Strafgesetzbuch
StGB
Strafprozessordnung
StPO
Handelsgesetzbuch
HGB
GmbHG
FamFG
Kündigungsschutzgesetz
KSchG
Kündigungsschutzklage
Aufhebungsvertrag
Abfindung
Arbeitszeugnis
Eigenbedarfskündigung
Nebenkostenabrechnung
Mietminderung
Scheidungsantrag
Versorgungsausgleich
Zugewinnausgleich
Trennungsunterhalt
Kindesunterhalt
Düsseldorfer Tabelle
Pflichtteil
Pflichtteilsanspruch
Erbschein
Nachlassgericht
Testamentsvollstreckung
Schadensersatz
Schmerzensgeld
Gewährleistung
Verjährung
Anspruchsgrundlage
Tatbestand
Rechtsfolge
Grundbuch
Handelsregister
Beurkundung
Notar
Datenschutz-Grundverordnung
DSGVO
"""

    // ------------------------------------------------------------------ Behörde / Verwaltung
    private const val VERWALTUNG = """
# Verwaltungsverfahren
Verwaltungsakt
Verwaltungsverfahrensgesetz
VwVfG
Anhörung
Widerspruchsbescheid
Rechtsbehelfsbelehrung
Rechtsbehelf
Ermessensentscheidung
Ermessensspielraum
Rechtsgrundlage
Allgemeinverfügung
Gebührenbescheid
Gebührensatzung
Kommunalabgabengesetz
Fristsetzung
Informationsfreiheitsgesetz
# Organisation
Federführung
Mitzeichnung
Zeichnungsbefugnis
Vier-Augen-Prinzip
Geschäftsverteilungsplan
Organigramm
Dezernat
Dezernentin
Dezernent
Fachbereichsleitung
Sachgebiet
Sachgebietsleitung
Amtsleitung
Dienstweg
Dienstanweisung
Aktenplan
Registratur
Schriftgutverwaltung
Aufbewahrungsfrist
E-Akte
Onlinezugangsgesetz
OZG
Datenschutzbeauftragte
# Gremien
Beschlussvorlage
Sitzungsvorlage
Drucksache
Ratsbeschluss
Gemeinderat
Stadtrat
Kreistag
Hauptausschuss
Finanzausschuss
Bauausschuss
Jugendhilfeausschuss
Sozialausschuss
Oberbürgermeisterin
Oberbürgermeister
Bürgermeisterin
Landrätin
Landratsamt
Kreisverwaltung
Kommunalaufsicht
Gemeindeordnung
Landkreisordnung
Amtsblatt
# Haushalt und Vergabe
Haushaltsplan
Haushaltssatzung
Haushaltsmittel
Haushaltsstelle
Haushaltssperre
Doppik
Kameralistik
Mittelabfluss
Verpflichtungsermächtigung
Überplanmäßige Ausgabe
Außerplanmäßige Ausgabe
Kämmerei
Kämmerer
Rechnungsprüfungsamt
Landesrechnungshof
Vergabeverfahren
Vergabeordnung
Ausschreibung
VgV
UVgO
VOB
Leistungsverzeichnis
Zuschlag
Zuwendungsbescheid
Verwendungsnachweis
Förderrichtlinie
# Personal
Personalrat
Personalvertretungsgesetz
Gleichstellungsbeauftragte
Schwerbehindertenvertretung
TVöD
TV-L
Beamtenrecht
Entgeltgruppe
Erfahrungsstufe
Stellenplan
Stellenbewertung
Stellenausschreibung
Eingruppierung
Dienstvereinbarung
Personalentwicklung
Mitarbeitergespräch
Mobiles Arbeiten
Telearbeit
# Ämter
Bürgeramt
Bürgerbüro
Ordnungsamt
Bauamt
Baugenehmigung
Bebauungsplan
Flächennutzungsplan
Bauordnung
Sozialamt
Jugendamt
Gesundheitsamt
Standesamt
Einwohnermeldeamt
Ausländerbehörde
Straßenverkehrsbehörde
"""

    // ------------------------------------------------------------------ Betriebsrat und Mitarbeitervertretung
    private const val MITBESTIMMUNG = """
# Betriebsverfassung (BetrVG)
Betriebsverfassungsgesetz
BetrVG
Betriebsrat
Betriebsratssitzung
Betriebsratsbeschluss
Betriebsratsvorsitzende
Betriebsratswahl
Gesamtbetriebsrat
Konzernbetriebsrat
Betriebsausschuss
Wirtschaftsausschuss
Jugend- und Auszubildendenvertretung
JAV
Schwerbehindertenvertretung
SBV
Betriebsvereinbarung
Gesamtbetriebsvereinbarung
Regelungsabrede
Arbeitgeber
Arbeitnehmervertretung
Betriebsversammlung
Abteilungsversammlung
Einigungsstelle
Einigungsstellenverfahren
Beschlussverfahren
Arbeitsgericht
Monatsgespräch
Vertrauensvolle Zusammenarbeit
Interessenausgleich
Sozialplan
Betriebsänderung
Personelle Einzelmaßnahme
Soziale Angelegenheiten
Zustimmungsverweigerung
Zustimmungsersetzungsverfahren
Anhörung
Anhörungsverfahren
Mitbestimmung
Mitbestimmungsrecht
Mitbestimmungstatbestand
Mitwirkungsrecht
Informationsrecht
Initiativrecht
Eingruppierung
Umgruppierung
Versetzung
Ordentliche Kündigung
Außerordentliche Kündigung
Änderungskündigung
Abmahnung
Leistungs- und Verhaltenskontrolle
Beschäftigtendatenschutz
Wahlvorstand
Ersatzmitglied
Freistellung
Schulungsanspruch
Sachverständiger
ver.di
Tarifvertrag
Tarifbindung
# Arbeitszeit, Gesundheit, Arbeitsschutz
Arbeitszeitgesetz
ArbZG
Dienstplan
Schichtplan
Mehrarbeit
Rufbereitschaft
Bereitschaftsdienst
Arbeitszeitkonto
Urlaubsgrundsätze
Urlaubsplanung
Gefährdungsbeurteilung
Psychische Gefährdungsbeurteilung
Arbeitsschutzgesetz
Arbeitsschutzausschuss
Fachkraft für Arbeitssicherheit
Betriebsarzt
Betriebliches Eingliederungsmanagement
BEM
Betriebliches Gesundheitsmanagement
BGM
Mobile Arbeit
Arbeitnehmerüberlassung
Leiharbeit
Befristung
Teilzeit- und Befristungsgesetz
TzBfG
Kündigungsschutzgesetz
KSchG
Allgemeines Gleichbehandlungsgesetz
AGG
# Sitzung und Niederschrift
Sitzungsniederschrift
Niederschrift
Anwesenheitsliste
Beschlussfähigkeit
Beschlussfassung
Geschäftsordnung
Ladungsfrist
Umlaufverfahren
# Kirchliches Arbeitsrecht (MVG-EKD, MAVO)
Mitarbeitervertretung
MAV
Mitarbeitervertretungsgesetz
MVG-EKD
Mitarbeitervertretungsordnung
MAVO
Gesamtmitarbeitervertretung
GMAV
Arbeitsgemeinschaft der Mitarbeitervertretungen
AGMAV
Diözesane Arbeitsgemeinschaft
DiAG
Mitarbeiterversammlung
Dienstgeber
Dienstnehmer
Dienstgemeinschaft
Dienststelle
Dienststellenleitung
Dienstvereinbarung
Arbeitsvertragsrichtlinien
AVR
AVR Diakonie
AVR Caritas
KAVO
Kirchliche Arbeitsrechtsregelung
Arbeitsrechtliche Kommission
Dritter Weg
Eingeschränkte Mitbestimmung
Mitberatung
Anhörung und Mitberatung
Zustimmungsfiktion
Erörterung
Schlichtungsstelle
Kirchengericht
Kirchengerichtshof
Kirchliches Arbeitsgericht
Kirchlicher Arbeitsgerichtshof
Grundordnung des kirchlichen Dienstes
Loyalitätsrichtlinie
Vertrauensperson der schwerbehinderten Menschen
Vertrauensperson der Jugendlichen und Auszubildenden
Kirchliche Zusatzversorgungskasse
KZVK
Zusatzversorgung
Diakonisches Werk
Caritasverband
Landeskirche
Diözese
Bistum
EKD
"""

    // ------------------------------------------------------------------ Verein
    private const val VEREIN = """
Mitgliederversammlung
Jahreshauptversammlung
Außerordentliche Mitgliederversammlung
Vorstandssitzung
Vorstandsbeschluss
Geschäftsführender Vorstand
Erweiterter Vorstand
Vorsitzende
Vorsitzender
Stellvertretende Vorsitzende
Schatzmeisterin
Schatzmeister
Kassenwart
Kassenwartin
Schriftführerin
Schriftführer
Beisitzerin
Beisitzer
Kassenprüferin
Kassenprüfer
Kassenprüfung
Kassenbericht
Kassenprüfbericht
Rechenschaftsbericht
Tätigkeitsbericht
Entlastung des Vorstands
Satzung
Satzungsänderung
Vereinsregister
Registergericht
Eingetragener Verein
Gemeinnützigkeit
Freistellungsbescheid
Körperschaftsteuer
Zuwendungsbestätigung
Spendenbescheinigung
Mitgliedsbeitrag
Beitragsordnung
Beitragserhöhung
Aufnahmegebühr
Mitgliederverwaltung
Ehrenamtspauschale
Übungsleiterpauschale
Übungsleiterin
Übungsleiter
Aufwandsentschädigung
Neuwahl
Wahlleiterin
Wahlleiter
Wahlgang
Stimmenthaltung
Einfache Mehrheit
Zweidrittelmehrheit
Beschlussfähigkeit
Tagesordnungspunkt
Einladungsfrist
Geschäftsordnung
Vereinsordnung
Jahresabschluss
Rücklagen
Förderverein
Dachverband
Landessportbund
Vereinsheim
Ehrenmitglied
Vereinshaftpflicht
Vereinsrecht
Umlaufverfahren
Abteilungsleiterin
Abteilungsleiter
Jugendwart
Sportwart
Ordnungsamt
Ehrenvorsitzender
Satzungszweck
Mittelverwendung
Zweckbetrieb
Wirtschaftlicher Geschäftsbetrieb
Ideeller Bereich
Vermögensverwaltung
Vereinsausschluss
Austrittserklärung
Protokollführerin
Protokollführer
Versammlungsleiterin
Versammlungsleiter
Delegiertenversammlung
Online-Mitgliederversammlung
Hybride Mitgliederversammlung
"""

    // ------------------------------------------------------------------ Schutzliste (erzeugt)
    private const val GESCHUETZT = """
abbindung
abstinent
anamnesis
anschlussfähigkeit
antikoagulantien
arbeitnehmervertreter
arbeitnehmervertretern
arbeitsbericht
arbeitsberichte
arbeitsgeber
arbeitsgebers
arbeitszeitkonten
arbeitszeugnisse
arztgespräch
ausschreitung
ballführung
beiordnung
beitragserhebung
berufungsprozess
beschlussunfähigkeit
besitzer
besitzerin
besitzern
besitzers
betriebsart
betäubungsmittelrecht
bisthums
bundesrechnungshof
bundesrechnungshofs
bundessozialgericht
bundessozialgerichts
bundesverwaltungsgericht
bundesverwaltungsgerichts
bürgermeisterei
bürgermeistereien
cartas
charitas
computertomographie
cortison
deichverband
diakone
diakonia
dienstnummer
dienststellenleiter
differentialdiagnose
differentialdiagnosen
diöcese
dräger
echokardiographie
entwicklungsbereich
erschein
fachbericht
fachgebiet
fachgebiets
fachverband
fachverbands
familienbericht
familiengerechte
feststellungsbescheid
feuerstellung
finanzbericht
flüchtlingsbetreuung
fortsetzung
frauenhass
freinsheim
freisetzung
gemindert
gesundheitsakte
gewährleisten
grenzsicherung
heilpädagogik
hilfsmittelversorgung
inclusion
influenz
inkontinent
integrationshelfer
interessensausgleich
jahresschluss
jugendwort
kaufbereitschaft
kemmerer
konrektor
konrektors
körperschaftssteuer
kümmerer
landesverfassungsgericht
landkriegsordnung
laufbereitschaft
lebensbejahung
leistungsstarker
leistungsstärker
logopäde
lohngruppe
magnetresonanztomographie
mammographie
medication
medikation
meditation
meditations
mobilisten
monografie
nachbericht
nodar
nutzungsänderung
onlinebefragung
participation
pflegeassistent
phytotherapie
polymerisation
rechenschaftspflicht
rechtschutzversicherung
registrator
regrets
replika
ressourcenorientierte
sachleistung
schadenersatz
schadenersatzes
schigebiet
schmerzengeld
schuldenberatung
schützenmeister
setzung
sitzung
sitzungs
sonographie
sozialbericht
sozialpädagogik
sportart
stadtrad
stellenbeschreibung
suchgebiet
szenografie
testamentsvollstrecker
theaterarbeit
troger
tröger
tätigkeitsbereich
tätigkeitsbereiche
umerziehung
umlageverfahren
verbandwechsel
verehrung
vereinsausschuss
vereinsmeister
verhetzung
verletzung
verletzungs
vernehmungsprotokoll
vernetzung
verrohrung
verselbstständigen
verselbständigung
verstellung
vertragsordnung
verwaltungsamt
verwaltungsbericht
verwaltungsrat
verwaltungsrats
verwaltungstrakt
verwaltungsvereinbarung
wechselwirken
weiterführung
wetterführung
widerspruchsgeist
zahlungsanspruch
zersetzung
zuschlug
"""
}
