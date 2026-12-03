"""Testsätze für die Fachbegriff-Messung (scripts/bench/fach_bench.py).

ENTWICKLUNG: die Sätze aus branchen_bench.SAETZE – daran darf die Korrektur abgestimmt werden.
PRUEF: neue Sätze mit überwiegend anderen Begriffen – nur messen, nie darauf abstimmen.

[[…]] markiert einen Fachbegriff, der genau so im Text stehen soll. SPOKEN sagt, wie Menschen
Abkürzungen aussprechen (buchstabiert oder als Wort); die Sprachausgabe bekommt diese Form.
"""
import re

from branchen_bench import SAETZE as ENTWICKLUNG  # noqa: F401

PRUEF = {
    "MEDIZIN": [
        "Das [[Praxisverwaltungssystem]] stürzt ab, seit die [[Telematikinfrastruktur]] umgestellt wurde.",
        "Frau Neumann hat [[Hypertonie]], wir erhöhen [[Ramipril]] und messen mit der [[Langzeitblutdruckmessung]] nach.",
        "Die [[Arbeitsunfähigkeitsbescheinigung]] geht ab Januar nur noch elektronisch an die Kasse.",
        "Für Herrn Schulte bitte eine [[Koloskopie]] und eine [[Gastroskopie]] anmelden, die [[Überweisungsschein]] liegt vor.",
        "Bei der [[Polymedikation]] von Frau Brandt sehe ich eine [[Wechselwirkung]] zwischen [[Simvastatin]] und dem neuen Mittel.",
        "Das [[Gesundheitsamt]] erinnert an die [[Meldepflicht]] nach dem [[Infektionsschutzgesetz]].",
        "Ihr [[Kreatinin]] ist erhöht, wir kontrollieren das [[Blutbild]] in zwei Wochen.",
        "Die [[Terminservicestelle]] schickt uns viele Patienten in die [[Akutsprechstunde]].",
        "Herr Kaya braucht eine [[Spirometrie]], die [[Lungenfunktion]] war zuletzt schlecht.",
        "Wir stellen [[Pantoprazol]] auf Bedarf um, [[Ibuprofen]] soll er nicht mehr nehmen.",
        "Die [[Vorsorgeuntersuchung]] und die [[Auffrischimpfung]] gegen [[Pneumokokken]] stehen an.",
        "Für die [[Physiotherapie]] und die [[Ergotherapie]] reicht das Budget in diesem Quartal nicht.",
        "Bei [[Herzinsuffizienz]] machen wir eine [[Echokardiografie]] und prüfen die [[Kontraindikation]] für Betablocker.",
        "Das [[Entlassmanagement]] der Klinik hat den [[Entlassbrief]] noch nicht geschickt.",
        "Die [[Patientenverfügung]] und die [[Vorsorgevollmacht]] liegen in der Akte.",
        "Seine [[Hypothyreose]] ist gut eingestellt, er nimmt weiter [[L-Thyroxin]].",
    ],
    "PFLEGE": [
        "Der [[Höherstufungsantrag]] für Herrn Lehmann ist raus, das [[Pflegegutachten]] kommt nächsten Monat.",
        "Frau Albrecht bekommt [[Pflegegeld]] und zusätzlich [[Kurzzeitpflege]] im Sommer.",
        "Die [[Tourenplanung]] für Samstag fehlt noch, der [[Dienstplan]] ist dafür fertig.",
        "Bei der [[Schichtübergabe]] wurde vergessen, die [[Vitalzeichen]] und die [[Blutzuckermessung]] einzutragen.",
        "Herr Engel hat einen [[Dauerkatheter]], wir achten auf die [[Inkontinenzversorgung]] und die [[Händedesinfektion]].",
        "Die [[Heimaufsicht]] kündigt eine [[Qualitätsprüfung]] an, die [[Fachkraftquote]] muss stimmen.",
        "Nach dem Sturz machen wir ein [[Sturzprotokoll]] und eine neue [[Risikoeinschätzung]].",
        "Frau Krüger hat [[Mangelernährung]], bitte ein [[Ernährungsprotokoll]] anlegen.",
        "Die [[Wohnbereichsleitung]] bespricht die [[Kontrakturenprophylaxe]] und die [[Thromboseprophylaxe]].",
        "Für die [[Palliativversorgung]] von Herrn Vogel ist das [[SAPV]] Team eingebunden.",
        "Die [[Bedarfsmedikation]] und die [[Insulingabe]] nach [[Korrekturschema]] müssen gegengezeichnet werden.",
        "Bei [[Demenz]] arbeiten wir mit [[Validation]] und [[Biografiearbeit]].",
        "Der [[Pflegestützpunkt]] berät die Angehörigen zum [[Entlastungsbetrag]] und zur [[Tagespflege]].",
        "Die [[Wunddokumentation]] zeigt, dass der [[Wundexperte]] diese Woche nicht da war.",
        "Unsere neue [[Pflegehilfskraft]] beginnt mit der [[Praxisanleitung]] am Montag.",
        "Im [[Lagerungsplan]] steht alle zwei Stunden, wegen [[Dekubitusrisiko]] am Gesäß.",
    ],
    "SOZIAL": [
        "Das [[Jobcenter]] hat den [[Folgeantrag]] abgelehnt, wir prüfen die [[Mitwirkungspflicht]].",
        "Die [[Grundsicherung]] reicht nicht, wir beantragen zusätzlich [[Wohngeld]] und [[Kinderzuschlag]].",
        "Der [[Leistungserbringer]] muss mit dem [[Leistungsträger]] eine neue [[Entgeltvereinbarung]] schließen.",
        "Die [[Kostenzusage]] gilt nur für den aktuellen [[Bewilligungszeitraum]].",
        "Unser [[Spitzenverband]] ist die [[Diakonie]], die [[Caritas]] macht beim Projekt mit.",
        "Für die [[Hilfeplanfortschreibung]] brauchen wir den [[Entwicklungsbericht]] bis Ende März.",
        "In der [[Fallberatung]] geht es um [[Krisenintervention]] und [[Deeskalation]].",
        "Das [[Präventionskonzept]] und der [[Sozialdatenschutz]] werden im Team neu besprochen.",
        "Die [[Wohnungslosenhilfe]] und die [[Suchthilfe]] arbeiten im [[Sozialraum]] eng zusammen.",
        "Der [[Aktenvermerk]] gehört in die [[Verlaufsdokumentation]], nicht in die E-Mail.",
        "Die [[Sozialpädagogin]] übernimmt die [[Fallverantwortung]] für die Familie Weber.",
        "Wegen der [[Kindeswohlgefährdung]] wurde eine [[Gefährdungseinschätzung]] mit dem [[Jugendamt]] gemacht.",
        "Der [[Vormund]] stimmt der [[Heimerziehung]] zu, die [[Wohngruppe]] hat einen Platz frei.",
        "Die [[Schulbegleitung]] wird über die [[Eingliederungshilfe]] beantragt, die [[Bedarfsermittlung]] läuft.",
        "In der [[Werkstatt für behinderte Menschen]] hat der [[Werkstattrat]] eine neue [[Frauenbeauftragte]] gewählt.",
        "Sein [[Schwerbehindertenausweis]] hat den [[Grad der Behinderung]] fünfzig mit [[Merkzeichen]] G.",
        "In der [[Begegnungsstätte]] startet ein [[Seniorentreff]], der [[Hausnotruf]] wird dort vorgestellt.",
        "Die [[Betreuungsverfügung]] und die [[Wohnraumanpassung]] besprechen wir beim Hausbesuch.",
        "Die [[Erziehungsberatung]] und die [[Suchtberatung]] teilen sich die [[Beratungsstelle]].",
        "Nach der [[Entgiftung]] folgt die [[Entwöhnungsbehandlung]], die [[Selbsthilfegruppe]] trifft sich dienstags.",
        "Die [[Aufenthaltserlaubnis]] läuft aus, die [[Niederlassungserlaubnis]] ist beantragt.",
        "Für den [[Familiennachzug]] fehlt noch der Nachweis, die [[Wohnsitzauflage]] wurde aufgehoben.",
    ],
    "RECHT": [
        "Die [[Mandatsvereinbarung]] und die [[Prozessvollmacht]] sind unterschrieben zurück.",
        "Bitte das [[Aktenzeichen]] prüfen, die [[Notfrist]] endet am Donnerstag.",
        "Wir reichen die [[Klageschrift]] ein und stellen einen [[Beweisantrag]] auf [[Zeugenvernehmung]].",
        "Das [[Sachverständigengutachten]] widerspricht dem [[Tatbestand]] im Urteil.",
        "Die [[Zwangsvollstreckung]] läuft, der [[Pfändungs- und Überweisungsbeschluss]] ist beantragt.",
        "Gegen die [[Einstweilige Verfügung]] legen wir Widerspruch ein.",
        "Der [[Aufhebungsvertrag]] sieht eine [[Abfindung]] und ein gutes [[Arbeitszeugnis]] vor.",
        "Die [[Eigenbedarfskündigung]] ist unwirksam, zur [[Nebenkostenabrechnung]] machen wir eine [[Mietminderung]] geltend.",
        "Beim [[Pflichtteilsanspruch]] brauchen wir den [[Erbschein]] vom [[Nachlassgericht]].",
        "Die [[Verjährung]] tritt Ende des Jahres ein, der [[Schadensersatz]] muss vorher eingeklagt werden.",
        "Das [[Landgericht]] hat die [[Berufung]] zugelassen, die [[Revisionsfrist]] notieren wir trotzdem.",
        "Die [[Rechtsanwaltsfachangestellte]] schickt den [[Schriftsatz]] über das [[beA]].",
        "Für den [[Strafbefehl]] beantragen wir einen [[Pflichtverteidiger]] vor der [[Hauptverhandlung]].",
        "Der [[Trennungsunterhalt]] und der [[Kindesunterhalt]] werden im [[Scheidungsantrag]] beziffert.",
        "Die [[Vorschussrechnung]] richtet sich nach dem [[Gegenstandswert]].",
        "Wir prüfen die [[Anspruchsgrundlage]] im [[Bürgerliches Gesetzbuch]] und die [[Beweislast]].",
    ],
    "VERWALTUNG": [
        "Vor dem Bescheid ist eine [[Anhörung]] nach dem [[Verwaltungsverfahrensgesetz]] nötig.",
        "Der [[Gebührenbescheid]] braucht eine [[Rechtsgrundlage]] im [[Kommunalabgabengesetz]].",
        "Die [[Dienstanweisung]] zum [[Aktenplan]] gilt ab Oktober für die [[Registratur]].",
        "Die [[Sitzungsvorlage]] geht als [[Drucksache]] an den [[Finanzausschuss]].",
        "Der [[Jugendhilfeausschuss]] tagt vor dem [[Gemeinderat]], die [[Oberbürgermeisterin]] ist eingeladen.",
        "Die [[Kommunalaufsicht]] hat die [[Haushaltssatzung]] noch nicht genehmigt.",
        "Wegen der [[Haushaltssperre]] gibt es keine [[Überplanmäßige Ausgabe]] mehr.",
        "Das [[Rechnungsprüfungsamt]] prüft den [[Mittelabfluss]] bei der [[Förderrichtlinie]].",
        "Die [[Stellenausschreibung]] richtet sich nach der [[Stellenbewertung]] und der [[Entgeltgruppe]].",
        "Die [[Gleichstellungsbeauftragte]] und die [[Schwerbehindertenvertretung]] sind im Verfahren beteiligt.",
        "Für [[Mobiles Arbeiten]] gibt es eine neue [[Dienstvereinbarung]] mit dem [[Personalrat]].",
        "Das [[Bürgeramt]] und das [[Standesamt]] ziehen ins neue Gebäude.",
        "Die [[Baugenehmigung]] hängt am [[Bauamt]], die [[Bauordnung]] wurde geändert.",
        "Die [[Fachbereichsleitung]] hat den [[Dienstweg]] eingehalten und die [[Dezernentin]] informiert.",
        "Die [[Aufbewahrungsfrist]] für die Akten im [[Einwohnermeldeamt]] beträgt zehn Jahre.",
        "Der [[Zuschlag]] in der [[Ausschreibung]] geht an den günstigsten Bieter nach [[VOB]].",
    ],
    "MITBESTIMMUNG": [
        "Die [[Betriebsratssitzung]] beginnt mit dem [[Monatsgespräch]] mit der Geschäftsführung.",
        "Der [[Wirtschaftsausschuss]] hat Unterlagen zur [[Betriebsänderung]] angefordert.",
        "Zur [[Ordentliche Kündigung]] von Herrn Arslan läuft das [[Anhörungsverfahren]].",
        "Die [[Abmahnung]] kommt in die Akte, eine [[Änderungskündigung]] lehnen wir ab.",
        "Die [[Urlaubsplanung]] und das [[Arbeitszeitkonto]] regeln wir in einer [[Gesamtbetriebsvereinbarung]].",
        "Der [[Wahlvorstand]] bereitet die [[Betriebsratswahl]] vor, ein [[Ersatzmitglied]] rückt nach.",
        "Für die [[Psychische Gefährdungsbeurteilung]] holen wir einen [[Sachverständiger]] dazu.",
        "Der [[Arbeitsschutzausschuss]] tagt mit dem [[Betriebsarzt]] und der [[Fachkraft für Arbeitssicherheit]].",
        "Beim [[Betriebliches Gesundheitsmanagement]] ist ver.di nicht beteiligt, das [[Tarifvertrag]] Thema schon.",
        "Die [[Leiharbeit]] und die [[Befristung]] sind Thema der nächsten [[Betriebsversammlung]].",
        "Die [[Mitarbeitervertretung]] beruft sich auf die [[Mitarbeitervertretungsordnung]] und die [[Grundordnung des kirchlichen Dienstes]].",
        "Der [[Dienstgeber]] will die [[Dienstgemeinschaft]] stärken, die [[Dienststelle]] lädt zur [[Erörterung]] ein.",
        "Die [[AVR Caritas]] gelten, die [[Kirchliche Zusatzversorgungskasse]] zahlt die [[Zusatzversorgung]].",
        "Die [[Vertrauensperson der schwerbehinderten Menschen]] wird zum [[Umlaufverfahren]] gehört.",
        "Die [[Ladungsfrist]] wurde eingehalten, die [[Beschlussfassung]] erfolgt einstimmig.",
        "Im [[Dritter Weg]] entscheidet die [[Arbeitsrechtliche Kommission]] über die [[Arbeitsvertragsrichtlinien]].",
    ],
    "VEREIN": [
        "Die [[Jahreshauptversammlung]] findet im März statt, die [[Tagesordnungspunkt]] Liste ist verschickt.",
        "Der [[Kassenwart]] legt den [[Kassenprüfbericht]] und den [[Rechenschaftsbericht]] vor.",
        "Die [[Schriftführerin]] und die [[Beisitzerin]] werden per [[Einfache Mehrheit]] gewählt.",
        "Wir brauchen eine [[Spendenbescheinigung]] für die Firma und klären die [[Körperschaftsteuer]].",
        "Der [[Mitgliedsbeitrag]] steigt, die [[Aufnahmegebühr]] bleibt gleich.",
        "Die [[Aufwandsentschädigung]] für den [[Jugendwart]] und den [[Sportwart]] wird erhöht.",
        "Die [[Vorstandssitzung]] hat einen [[Vorstandsbeschluss]] zum [[Vereinsheim]] gefasst.",
        "Unser [[Ehrenvorsitzender]] wird zum [[Ehrenmitglied]] ernannt.",
        "Die [[Vereinshaftpflicht]] deckt auch Schäden im [[Ideeller Bereich]] ab.",
        "Der [[Wirtschaftlicher Geschäftsbetrieb]] und die [[Vermögensverwaltung]] werden getrennt gebucht.",
        "Über den [[Vereinsausschluss]] entscheidet der [[Erweiterter Vorstand]], eine [[Austrittserklärung]] liegt vor.",
        "Die [[Versammlungsleiterin]] stellt die [[Beschlussfähigkeit]] fest, die [[Protokollführerin]] schreibt mit.",
        "Die [[Delegiertenversammlung]] des [[Landessportbund]] ist im November.",
        "Wir planen eine [[Hybride Mitgliederversammlung]], die [[Satzung]] muss das erlauben.",
        "Die [[Mittelverwendung]] muss zum [[Satzungszweck]] passen, sonst ist die [[Gemeinnützigkeit]] in Gefahr.",
        "Die [[Abteilungsleiterin]] Fußball und die [[Übungsleiterin]] bekommen die [[Ehrenamtspauschale]].",
    ],
}

# Aussprache für die Sprachausgabe: Abkürzungen so, wie Menschen sie sagen (deutsche Buchstabennamen)
SPOKEN = {
    "SGB XI": "es ge be elf", "SGB VIII": "es ge be acht", "SGB XII": "es ge be zwölf",
    "eAU": "e a u", "TI-Konnektor": "te i Konnektor", "HbA1c": "ha be a eins ce", "QM-Handbuch": "ku em Handbuch",
    "Langzeit-EKG": "Langzeit e ka ge", "COPD": "ce o pe de", "E-Rezept": "e Rezept", "E-Akte": "e Akte",
    "ASD": "a es de", "BTHG": "be te ha ge", "WfbM": "we ef be em", "BAMF": "Bamf", "RVG": "er fau ge",
    "UVgO": "u fau ge o", "TVöD": "te fau ö de", "BetrVG": "be te er fau ge", "MVG-EKD": "em fau ge e ka de",
    "MAV": "em a fau", "AVR Diakonie": "a fau er Diakonie", "AVR Caritas": "a fau er Caritas", "MAVO": "Mavo",
    "PEG-Sonde": "Peg Sonde", "SAPV": "es a pe fau", "beA": "be e a", "VOB": "fau o be", "L-Thyroxin": "el Thyroxin",
}

MARK = re.compile(r"\[\[(.+?)\]\]")


def plain(s):
    return MARK.sub(lambda m: m.group(1), s)


def spoken(s):
    """Text für die Sprachausgabe: markierte Abkürzungen in gesprochener Form."""
    return MARK.sub(lambda m: SPOKEN.get(m.group(1), m.group(1)), s)


def terms(s):
    return MARK.findall(s)
