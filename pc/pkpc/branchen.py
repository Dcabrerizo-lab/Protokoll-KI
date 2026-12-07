"""Branchen und Fachwortschatz (wie data/Branche.kt und engine/Branchenwortschatz.kt der App).

Die Listen müssen wortgleich mit der App sein; tests/test_parity.py prüft das.
Format: ein Begriff je Zeile, Zeilen mit # sind Kommentare."""
from __future__ import annotations

from dataclasses import dataclass
from functools import lru_cache


@dataclass(frozen=True)
class Branche:
    name: str
    label: str
    description: str
    template: str


@dataclass(frozen=True)
class Unterbereich:
    name: str
    label: str
    branche: str


BRANCHEN: dict[str, Branche] = {b.name: b for b in [
    Branche("ALLGEMEIN", "Allgemein", "Ohne Fachwortschatz", "ALLGEMEIN"),
    Branche("MEDIZIN", "Medizin / Praxis", "Arztpraxis, MVZ, Klinik", "DIENSTBESPRECHUNG"),
    Branche("PFLEGE", "Pflege", "Ambulant, stationär, Tagespflege", "UEBERGABE"),
    Branche("SOZIAL", "Wohlfahrtspflege und Soziale Arbeit", "Träger, Hilfeplanung, SGB I–XIV", "FALLBESPRECHUNG"),
    Branche("RECHT", "Recht / Kanzlei", "Mandate, Fristen, Verfahren", "ALLGEMEIN"),
    Branche("VERWALTUNG", "Behörde / Verwaltung", "Kommune, Amt, öffentlicher Dienst", "DIENSTBESPRECHUNG"),
    Branche("MITBESTIMMUNG", "Betriebsrat und Mitarbeitervertretung", "BetrVG, MVG-EKD, MAVO, AVR", "GREMIENSITZUNG"),
    Branche("VEREIN", "Verein", "Vorstand, Mitgliederversammlung", "VEREINSSITZUNG"),
]}

UNTERBEREICHE: dict[str, Unterbereich] = {u.name: u for u in [
    Unterbereich("JUGENDHILFE", "Jugendhilfe", "SOZIAL"),
    Unterbereich("EINGLIEDERUNGSHILFE", "Eingliederungshilfe", "SOZIAL"),
    Unterbereich("ALTENHILFE", "Altenhilfe", "SOZIAL"),
    Unterbereich("BERATUNG", "Beratung", "SOZIAL"),
    Unterbereich("MIGRATION", "Migration", "SOZIAL"),
]}


MEDIZIN = """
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
Paracetamol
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

PFLEGE = """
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
Brandschutzbeauftragte
Brandschutzbegehung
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
# Dienstalltag, Medikamente und Prophylaxen
Frühdienst
Spätdienst
Nachtdienst
Wohnbereich
Bereitschaftsarzt
Paracetamol
Ibuprofen
Metamizol
Novalgin
Trinknahrung
Mikrolagerung
Wundvisite
Einfuhrprotokoll
Ausfuhrprotokoll
Steißbein
"""

SOZIAL = """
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

JUGENDHILFE = """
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
Springerpool
Nachtbereitschaft
Nachtbereitschaften
Bezugsbetreuerin
Bezugsbetreuer
Gruppenbus
Neunsitzer
Leasingfahrzeug
"""

EINGLIEDERUNGSHILFE = """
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

ALTENHILFE = """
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
# Stationäre Altenhilfe: Leitung und Qualität
Wohnbereich
Wohnbereichsleitung
Pflegedienstleitung
Einrichtungsleitung
Pflegefachkraft
Pflegeplanung
Strukturierte Informationssammlung
Medizinischer Dienst
Qualitätsprüfung
Schmerzerfassung
Medikamentengabe
Hygienebeauftragte
Brandschutzbeauftragte
Brandschutzbegehung
"""

BERATUNG = """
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

MIGRATION = """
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

RECHT = """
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

VERWALTUNG = """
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

MITBESTIMMUNG = """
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

VEREIN = """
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

GESCHUETZT = """
abbindung
abhörung
abrechnungsverfahren
abschreibung
abstinent
alltagskleidung
altenarbeit
anamnesis
anlageberatung
anschlussfähigkeit
antikoagulantien
arbeitnehmervertreter
arbeitnehmervertretern
arbeitsbericht
arbeitsberichte
arbeitsgeber
arbeitsgebers
arbeitsgerät
arbeitsrecht
arbeitszeitkonten
arbeitszeugnisse
armutszeugnis
arztgespräch
atomaufsicht
aufenthaltsstatus
ausbürgerung
ausleitung
ausschabung
ausschreiben
ausschreitung
austreibung
badeordnung
ballführung
bauberatung
bauchschuss
befriedung
befristen
begutachten
behandlungserfolge
beiordnung
beitragserhebung
beitragszahlung
bekundung
beratungspraxis
berufungs
berufungsprozess
besatzern
beschlussunfähigkeit
beschlussvorschlag
besetzern
besitzer
besitzerin
besitzern
besitzers
betreuungsrecht
betriebsamt
betriebsart
betriebsfest
betriebsintern
betriebsinterne
betriebsjahr
betriebsrats
betriebsratschef
betriebsraum
betriebsrente
betriebsräume
betriebsschluss
betriebsstörung
betriebstätte
betriebswirt
betriebszeit
betäubungsmittelrecht
beurkunden
bewilligen
bewältigung
bildungsprozess
billigung
bisthums
blütenträume
budgetieren
buergermeister
bundesgerichts
bundesrechnungshof
bundesrechnungshofs
bundessozialgericht
bundessozialgerichts
bundesverwaltungsgericht
bundesverwaltungsgerichts
burgermeister
bürgerbräu
bürgerbuch
bürgerbus
bürgermeister
bürgermeisteramt
bürgermeisterei
bürgermeistereien
bürgerwald
carita
cartas
charitas
cleaning
computertomographen
computertomographie
cortison
datenbestand
deichverband
desolation
diakone
diakonia
dienstnummer
dienststellen
dienststellenleiter
differentialdiagnose
differentialdiagnosen
diocese
diöcese
drecksack
drecksäcke
druckverband
dräger
echokardiographie
ehrenvorsitzende
eilverfahren
einbürgern
einkerkerung
einschreibung
entgiften
entlüftung
entwicklungsbereich
ergotherapeut
erschein
erörtern
fachberatung
fachbericht
fachgebiet
fachgebiets
fachverband
fachverbands
fachzeitung
fahrhilfen
fahrleistung
falschberatung
familienbericht
familienbildung
familiengerechte
familienrecht
fangruppe
federführend
federführende
fehlleistung
fehlstellung
ferienhaus
festsetzung
festsitzung
feststellung
feststellungsbescheid
feuerstellung
filmdokumentation
finanzbericht
finanzberichte
finanzrecht
flugleistung
flüchtlingsbetreuung
flüchtlingsschiff
flüchtlingsschiffe
folgeauftrag
folgeaufträge
fondsmanagement
fortsetzung
fotodokumentation
fragestellung
frauenau
frauenhaar
frauenhass
frauenhasser
frauentausch
freinsheim
freisetzung
freistellen
freudenhaus
freundschaft
frontstellung
fussstellung
futtermittel
gebührensatz
geleitschutz
gemeindeamt
gemeindearzt
gemeinderaum
gemeinderecht
gemeinderäume
gemeinnützigen
gemeinnütziger
gemeinnütziges
gemindert
geminderte
gesamtbilanz
gesamtplatz
geschäftseröffnung
gesundheits
gesundheitsakte
gewährleisten
grenzsicherung
grundsanierung
grünbuch
grünpflege
heilpädagogik
heilverfahren
herstellungsverfahren
hilfsmittelversorgung
hinterziehung
hochstufung
hyperthyreose
hypotonie
inclusion
influenz
informationsarbeit
informationsdichte
informationspaket
inklusions
inkontinent
innenrevision
integrationshelfer
integrationspreis
interessensausgleich
intermission
interventionistische
jahresschluss
jugendhaft
jugendpartei
jugendrat
jugendwerk
jugendwort
jugendwörter
kaemmerer
kassenbereich
kaufbereitschaft
kemmerer
kirchenrecht
klassenfahrt
konrektor
konrektors
kortisol
kostenmiete
kostenquote
kostentreiber
körperschaftssteuer
kümmerer
landesgericht
landeskarte
landesschiedsgericht
landessprache
landesverfassungsgericht
landkriegsordnung
laufbereitschaft
lebensbejahung
lebensrettung
leistungsgerechtigkeit
leistungsstarker
leistungsstärker
leistungsstärkere
logopäde
lohngruppe
magnetresonanztomographie
mammographie
mandat
markenzeichen
medication
medikation
meditation
meditations
meldepflichtig
merklichen
messverfahren
mitbestimmen
mitgliedsantrag
mitgliedsanträge
mobilisten
monografie
morsezeichen
nachbericht
nachtflüge
nebenklasse
neubestimmung
niederschreibt
niederschwellig
niederschwellige
nodar
nutzungsänderung
onlinebefragung
ordnungshaft
ordnungsmacht
ortsgericht
ortsgespräch
ortsvorsitzender
participation
partizipativ
partizipative
partizipativen
partizipien
personalakte
personalamt
personalerin
personalität
personalnot
pflegeassistent
pflegebereich
pflegefälle
pflegeplan
pflegerat
pflegeset
pflichtteils
pflichttreue
pflichtversicherung
physiotherapeut
phytotherapie
pneumologen
polymerisation
qualitätssprung
rechenkraft
rechenschaftspflicht
rechtsbehelfs
rechtschutzversicherung
rechtsfrage
rechtsfähige
rechtsfälle
rechtsfällen
rechtskräftig
rechtspflege
rechtstitel
registrar
registration
registrator
regrets
reisebereitschaft
replika
ressourcenorientierte
revisions
risikoabschätzung
rücklage
saargebiet
sachbereich
sachgebiets
sachgerecht
sachgerechte
sachleistung
sachverständig
sachverständige
sachverständigen
satzungs
schachmeister
schadenersatz
schadenersatzes
schafmeister
scheckübergabe
schigebiet
schirrmeister
schlachtplan
schmerzengeld
schriftsetzer
schulangelegenheiten
schuldenberatung
schulkonzept
schulmeister
schulplan
schutzbekleidung
schutzgeister
schutzvertrag
schützenmeister
seegebiet
setzung
sitzplan
sitzung
sitzungs
sonographie
sozialarbeit
sozialbericht
sozialpädagogik
sozialpädagogisch
sozialrat
sozialrecht
spielausschuss
sportart
staatsmeister
staatsmeisterin
stadtrad
standest
startwert
stellenbeschreibung
stenografie
sterberisiko
ständestaat
substitut
substitute
suchgebiet
supervisor
supervisoren
supervisorin
szenografie
teamarbeit
testamentsvollstrecker
theaterarbeit
tourplan
trauerarbeit
troger
tröger
tätigkeitsbereich
tätigkeitsbereiche
tätigkeitsbereichen
umerziehung
umlageverfahren
umschreibung
valuation
verbandwechsel
verehrung
vereinnahmung
vereinsamen
vereinsausschuss
vereinsmeister
vereinsnamen
vereinsring
vereinssatzung
vereinsseite
vereinswechsel
vereinzelung
vererzung
verfuhrung
verführung
vergärung
verheerung
verhetzung
verirrung
verjähren
verkehrung
verletzender
verletzung
verletzungs
vermehrung
vernehmungsprotokoll
vernetzung
verpaarung
verrohrung
versalzung
verseifung
verselbstständigen
verselbständigen
verselbständigung
versetzen
verstellung
vertragsordnung
verwahrung
verwaltungs
verwaltungsamt
verwaltungsbericht
verwaltungsgeschichte
verwaltungsrat
verwaltungsrats
verwaltungsrecht
verwaltungsräte
verwaltungstrakt
verwaltungsvereinbarung
verwandschaft
verätzung
vokalzeichen
vollstreckungsbeamte
vollstreckungsbehörde
voreinstellung
vormunds
vorsitzen
vorstehender
wanderverein
warenhaus
wechselwirken
wehrleiter
weiterführung
werkstatt
wertmanagement
wetterführung
widerspruchsbehörde
widerspruchsgeist
wiederauflage
wohngruppen
wundermittel
zahlungsanspruch
zahlungsansprüche
zersetzung
zivilgesetzbuch
zuschlug
zuschlägt
übungsblätter
"""


def words(block: str) -> list[str]:
    return [x.strip() for x in block.split("\n") if x.strip() and not x.strip().startswith("#")]


_LISTS = {"MEDIZIN": MEDIZIN, "PFLEGE": PFLEGE, "SOZIAL": SOZIAL, "RECHT": RECHT, "VERWALTUNG": VERWALTUNG,
          "MITBESTIMMUNG": MITBESTIMMUNG, "VEREIN": VEREIN, "JUGENDHILFE": JUGENDHILFE,
          "EINGLIEDERUNGSHILFE": EINGLIEDERUNGSHILFE, "ALTENHILFE": ALTENHILFE, "BERATUNG": BERATUNG,
          "MIGRATION": MIGRATION}


def branche_of(name: str | None) -> Branche:
    return BRANCHEN.get(name or "", BRANCHEN["ALLGEMEIN"])


def subareas_of(branche: str) -> list[Unterbereich]:
    return [u for u in UNTERBEREICHE.values() if u.branche == branche]


def terms(branche: str, subareas: list[str] | set[str] | None = None) -> list[str]:
    """Fachwortschatz der Branche samt gewählter Unterbereiche (Reihenfolge wie in der App)."""
    b = branche_of(branche).name
    lists = [words(_LISTS[b])] if b in _LISTS else []
    chosen = set(subareas or [])
    for u in UNTERBEREICHE.values():           # Reihenfolge der Aufzählung
        if u.name in chosen and u.branche == b:
            lists.append(words(_LISTS[u.name]))
    seen, out = set(), []
    for t in (x for lst in lists for x in lst):
        if t.lower() not in seen:
            seen.add(t.lower())
            out.append(t)
    return out


@lru_cache(maxsize=1)
def protected_norms() -> frozenset[str]:
    """Häufige Wörter, die einem Fachbegriff ähneln, aber selbst richtig sind (nie ersetzen)."""
    return frozenset(words(GESCHUETZT))


def next_template(current: str, old: str, new: str) -> str:
    """Standardvorlage nach Branchenwechsel: eigene Wahl bleibt, sonst Vorlage der neuen Branche."""
    return branche_of(new).template if current == branche_of(old).template else current
