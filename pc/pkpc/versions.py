"""Weitere Fassungen derselben Besprechung: für Zielgruppen, Kurzfassung, E-Mail, Aktenvermerk,
Leichte Sprache, „Meine Aufgaben“, Übersetzung und Dokumentationsentwürfe für Fachsysteme
(Pflegebericht, Hilfeplan-Fortschreibung, Arztbrief-Entwurf, Dienstübergabe).

Grundlage ist das fertige Protokoll samt Transkript (mit Zeilennummern). Strenge Belegpflicht:
Eine Fassung darf keine Namen, Zahlen oder Tatsachen enthalten, die nicht im Material stehen.
Nach dem Schreiben prüft `ground` jeden Satz; Sätze mit fremden Personennamen oder Zahlen fliegen
raus, bleibt zu wenig übrig, wird die Fassung verworfen. Für externe Zielgruppen (Angehörige,
Kostenträger …) werden die sensiblen Begriffe der Besprechung vorher anonymisiert.

Fachsystem-Entwürfe sind interne Dokumente. Mit `role` (z. B. „Frau M.“ oder „Wohnbereich 2“) wird
auf eine Person oder einen Bereich eingegrenzt; ist es eine Person, fliegen Sätze und Abschnitte mit
anderen Klienten heraus (sensible Begriffe und „Frau/Herr …“, Mitarbeitende ausgenommen). Pflegebericht
und Arztbrief prüfen zusätzlich Medikamente, Diagnosen und Mengen mit Einheit (mg, ml, IE …) gegen das
Material. `to_fachsystem_text` und `field_map` machen daraus Text zum Einfügen in Pflege-, Praxis- oder
Jugendhilfesoftware (ohne Markdown, auf Wunsch mit Zeichengrenze bzw. Feld für Feld).

Gleiche Prompts wie engine/Versions.kt der App (Prüfung: tests/test_versions.py und
app/src/test/resources/versionen_paritaet.json).
"""
from __future__ import annotations

import logging
import re
import time
import uuid
from dataclasses import dataclass
from datetime import datetime
from typing import Callable

from . import branchenarbeit, gaeste
from .generator import Cancelled
from .model import Meeting, MeetingVersion, Summary, TaskItem, Topic

log = logging.getLogger("pkpc.versions")

# Dokumentationsentwürfe für Fachsysteme (intern; role = optionale Person oder Bereich)
FACH_KINDS = ("pflegebericht", "hilfeplan", "arztbrief", "uebergabe_bericht")
# besonders strenge Prüfung: keine Medikamente, Diagnosen oder Mengen mit Einheit, die nicht im Material stehen
STRICT_KINDS = ("pflegebericht", "arztbrief", "sis", "patientenbrief")
# Branchen-Fassungen (branchenarbeit.py): mit Sprachmodell bzw. regelbasiert ohne Sprachmodell
BRANCH_LLM_KINDS = ("sis", "teilhabeplan", "verlaufsbericht", "stellungnahme", "patientenbrief", "mandantenmemo",
                    "anhoerung", "bescheid_bausteine", "mitgliederinfo", "fortbildungsnachweis")
RULE_KINDS = ("fristen", "risikohinweise", "icd_vorschlaege", "beschlusspruefung")
# intern, auf eine Person eingrenzbar (role = optionale Person oder Bereich), wie die Fachsystem-Entwürfe
PERSON_KINDS = FACH_KINDS + ("sis", "teilhabeplan", "verlaufsbericht", "patientenbrief")
# für Leser außerhalb des Gremiums: sensible Begriffe werden anonymisiert
EXTERNAL_KINDS = ("mitgliederinfo",)
KINDS = ("rolle", "kurzfassung", "email", "aktenvermerk", "leichte_sprache", "meine_aufgaben", "uebersetzung", "gaeste") + FACH_KINDS \
    + BRANCH_LLM_KINDS + RULE_KINDS

# ISO-Code -> deutscher Name (Whisper kennt alle, Parakeet v3 die 25 europäischen, siehe ASR_PARAKEET)
LANGUAGE_NAMES = {
    "de": "Deutsch", "en": "Englisch", "fr": "Französisch", "es": "Spanisch", "it": "Italienisch",
    "pt": "Portugiesisch", "nl": "Niederländisch", "pl": "Polnisch", "cs": "Tschechisch", "sk": "Slowakisch",
    "sl": "Slowenisch", "hr": "Kroatisch", "sr": "Serbisch", "bs": "Bosnisch", "bg": "Bulgarisch",
    "ro": "Rumänisch", "hu": "Ungarisch", "el": "Griechisch", "da": "Dänisch", "sv": "Schwedisch",
    "no": "Norwegisch", "fi": "Finnisch", "et": "Estnisch", "lv": "Lettisch", "lt": "Litauisch",
    "mt": "Maltesisch", "ru": "Russisch", "uk": "Ukrainisch", "tr": "Türkisch", "ar": "Arabisch",
    "fa": "Persisch", "ku": "Kurdisch", "sq": "Albanisch", "zh": "Chinesisch", "ja": "Japanisch",
    "ko": "Koreanisch", "vi": "Vietnamesisch", "hi": "Hindi", "ur": "Urdu", "he": "Hebräisch",
    "id": "Indonesisch", "ka": "Georgisch", "kk": "Kasachisch", "sw": "Suaheli", "ne": "Nepalesisch",
}
# Parakeet TDT 0.6B v3 (PC-Modelle): 25 europäische Sprachen, Sprache wird automatisch erkannt
ASR_PARAKEET = ("bg", "cs", "da", "de", "el", "en", "es", "et", "fi", "fr", "hr", "hu", "it", "lt", "lv",
                "mt", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "uk")
# Sprachen der Grundausstattung, die mit installiertem Sprachpaket deutlich besser erkannt werden (Messung
# scripts/bench/sprachen_bench.py): dann übernimmt das Sprachpaket
ASR_TURBO_BETTER = ("da", "el", "lv", "sk", "sv")
# Besprechungssprachen (Auswahl, automatische Erkennung): nur Sprachen mit ausreichender Erkennungsqualität
# (Messung scripts/bench/sprachen_bench.py); die übrigen Einträge oben dienen nur Übersetzungs-Fassungen.
MEETING_LANGUAGES = ("de", "en", "fr", "es", "it", "nl", "pt", "pl", "cs", "sk", "ro", "hu", "sv", "da", "fi", "lv", "el",
                     "ru", "uk", "tr", "ar", "id", "hi", "vi", "zh")

SYSTEM = ("Du bist eine sorgfältige Redakteurin für Besprechungsprotokolle. Du schreibst ausschließlich auf "
          "Grundlage des gegebenen Protokolls und Transkripts. Du erfindest keine Namen, Zahlen, Termine oder "
          "Tatsachen. Was nicht im Material steht, lässt du weg.")

GROUND_RULE = ("Wichtig: Verwende nur Namen, Zahlen, Termine und Tatsachen, die im Material stehen. Erfinde nichts "
               "dazu. Keine Zeilennummern in eckigen Klammern. Gib nur den fertigen Text aus, ohne Vorbemerkung.")

EXTERNAL_RULE = ("Datenschutz: Die Zielgruppe ist extern. Nenne keine Namen, Diagnosen oder sonstigen Angaben "
                 "anderer Klienten, Patienten oder Bewohner. Mit [anonym] gekennzeichnete Stellen bleiben anonym und "
                 "werden nicht erraten. Keine internen Personalangelegenheiten.")

ANON = "[anonym]"

PROMPTS = {
    "rolle": """Schreibe eine Fassung dieser Besprechung für folgende Zielgruppe: %s.
- Wähle aus, was für diese Zielgruppe wichtig ist, und lass weg, was sie nicht betrifft.
- Passe Ton und Fachsprache an die Zielgruppe an.
- Aufbau: ein kurzer Einleitungssatz, dann Abschnitte mit "## " als Überschrift und Stichpunkten mit "- ".
- Höchstens 250 Wörter.""",
    "kurzfassung": """Fasse die Besprechung in genau 5 Sätzen zusammen: Anlass, wichtigste Ergebnisse, Beschlüsse, wichtigste Aufgaben mit Zuständigen und nächster Schritt.
- Fließtext ohne Überschrift und ohne Aufzählung.""",
    "email": """Schreibe einen E-Mail-Entwurf an die Teilnehmenden mit den Ergebnissen der Besprechung.
- Erste Zeile: "Betreff: " und der Titel der Besprechung.
- Anrede an alle Teilnehmenden und ein Satz zum Anlass.
- Abschnitt "Beschlüsse:" mit Stichpunkten "- ".
- Abschnitt "Aufgaben:" mit Stichpunkten "- <Aufgabe> – <verantwortlich>, Frist: <Frist>".
- Offene Punkte nur, wenn es welche gibt.
- Kurzer Gruß am Ende ohne Namen.
- Sachlich und freundlich, höchstens 200 Wörter.""",
    "aktenvermerk": """Schreibe einen förmlichen Aktenvermerk über die Besprechung.
- Erste Zeilen: "Aktenvermerk", "Datum: <Datum der Besprechung>", "Anwesend: <Teilnehmende>", "Betreff: <Titel>".
- Danach sachlicher Fließtext in der dritten Person und im Präteritum (z. B. „Es wurde berichtet, dass …“), nach Themen gegliedert.
- Beschlüsse und vereinbarte Aufgaben mit Zuständigen und Fristen am Ende ausdrücklich festhalten.
- Keine Wertungen und keine Vermutungen.""",
    "leichte_sprache": """Schreibe eine Fassung der Besprechung in Leichter Sprache.
- Kurze Sätze. Jeder Satz hat nur eine Aussage.
- Einfache und bekannte Wörter. Ein schwieriges Wort oder Fachwort erklärst du direkt im nächsten Satz.
- Kein Passiv, kein Konjunktiv, keine Abkürzungen, keine Fremdwörter ohne Erklärung.
- Sprich die Leserin oder den Leser mit „Sie“ an. Zahlen als Ziffern.
- Jeder Satz steht in einer eigenen Zeile.
- Abschnitte mit "## " als Überschrift: "Worum ging es?", "Was wurde beschlossen?", "Wer macht was bis wann?".""",
    "pflegebericht": """Schreibe einen Pflegebericht (Verlaufsbericht) für die Pflegedokumentation.
- Erste Zeile: "Datum: <Datum der Besprechung>".
- Sachlich, objektiv und beschreibend: Befinden, Beobachtungen, durchgeführte und vereinbarte Maßnahmen. Keine Wertungen, keine Vermutungen.
- Betrifft die Besprechung mehrere Klienten, Bewohner oder Patienten, schreibe für jede Person einen eigenen Abschnitt mit "## <Name>" als Überschrift.
- Gliedere nach den Themenfeldern des Strukturmodells (SIS), z. B. "Kognitive und kommunikative Fähigkeiten", "Mobilität und Beweglichkeit", "Selbstversorgung", nur wenn das Material dazu etwas enthält. Sonst Stichpunkte mit "- " ohne diese Gliederung.
- Keine Diagnosen, die nicht ausdrücklich im Material stehen.
- Höchstens 250 Wörter.""",
    "hilfeplan": """Schreibe eine Fortschreibung des Hilfeplans nach § 36 SGB VIII.
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Ausgangslage", "Ziele", "Vereinbarte Hilfen", "Zuständigkeiten", "Nächster Termin".
- Unter jeder Überschrift Stichpunkte mit "- ".
- Ziele nur so konkret, messbar und terminiert, wie sie im Material stehen. Nichts ergänzen.
- Zuständigkeiten: wer was bis wann übernimmt, wie besprochen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Höchstens 300 Wörter.""",
    "arztbrief": """Schreibe den Entwurf eines Arztbriefs bzw. Befundberichts.
- Erste Zeile: "Entwurf – ärztlich zu prüfen".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Anlass", "Anamnese und Verlauf", "Befunde", "Beurteilung", "Procedere".
- Anamnese, Verlauf und Befunde nur so, wie sie im Material genannt werden.
- "Beurteilung" nur, wenn im Material eine ärztliche Einschätzung genannt wird.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Sachlich, ohne Wertungen. Höchstens 300 Wörter.""",
    "uebergabe_bericht": """Schreibe einen Bericht für die Schicht- bzw. Dienstübergabe.
- Für jede Person oder jeden Bereich ein Abschnitt mit "## <Name oder Bereich>" als Überschrift.
- Darunter Stichpunkte mit "- ": Besonderheiten (Befinden, Ereignisse, Änderungen) und offene Aufgaben mit Zuständigen und Zeitpunkt.
- Aufgaben ohne Person oder Bereich am Ende unter "## Offene Aufgaben", nur wenn es welche gibt.
- Knapp und stichwortartig. Höchstens 250 Wörter.""",
}

BRANCH_PROMPTS = {
    "sis": """Strukturiere die Informationen für die Strukturierte Informationssammlung (SIS) und einen Maßnahmenplan.
- Betrifft die Besprechung mehrere Personen, schreibe für jede Person einen eigenen Teil mit "# <Name>" als Überschrift.
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge, jeweils nur, wenn das Material dazu etwas enthält: "Sicht der pflegebedürftigen Person", "1. Kognitive und kommunikative Fähigkeiten", "2. Mobilität und Beweglichkeit", "3. Krankheitsbezogene Anforderungen und Belastungen", "4. Selbstversorgung", "5. Leben in sozialen Beziehungen", "6. Haushaltsführung bzw. Wohnen und Häuslichkeit".
- Unter jeder Überschrift Stichpunkte mit "- ": Beobachtungen, Ressourcen und Unterstützungsbedarf, wie besprochen.
- Danach "## Hinweise für die Risikomatrix": Stichpunkte zu Dekubitus, Sturz, Inkontinenz, Schmerz, Ernährung nur, wenn das Material dazu etwas sagt. Keine eigene Risikoeinschätzung.
- Zum Schluss "## Maßnahmenplan": Stichpunkte "- <Maßnahme> – <wann bzw. wie oft> – <wer>" nur so, wie es besprochen wurde.
- Keine Diagnosen, Medikamente oder Werte, die nicht im Material stehen. Höchstens 350 Wörter.""",
    "teilhabeplan": """Schreibe einen Entwurf für den Teilhabe- bzw. Gesamtplan nach ICF (bio-psycho-soziales Modell).
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Wünsche und Ziele der leistungsberechtigten Person", "Gesundheitsproblem und Körperfunktionen", "Aktivitäten und Teilhabe", "Umweltfaktoren", "Personbezogene Faktoren", "Ziele", "Maßnahmen und Leistungen", "Zuständigkeiten und Überprüfung".
- Unter "Aktivitäten und Teilhabe" Stichpunkte nach den ICF-Lebensbereichen, nur wenn besprochen: Lernen und Wissensanwendung; Allgemeine Aufgaben und Anforderungen; Kommunikation; Mobilität; Selbstversorgung; Häusliches Leben; Interpersonelle Interaktionen und Beziehungen; Bedeutende Lebensbereiche (Bildung, Arbeit); Gemeinschafts-, soziales und staatsbürgerliches Leben. Format: "- <Lebensbereich>: <Inhalt>".
- Unter "Umweltfaktoren" Förderfaktoren und Barrieren getrennt benennen, wie besprochen.
- Ziele nur so konkret, messbar und terminiert, wie sie im Material stehen. Nichts ergänzen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Keine ICF-Kodes erfinden. Höchstens 350 Wörter.""",
    "verlaufsbericht": """Schreibe einen Entwurf für einen Entwicklungs- bzw. Verlaufsbericht an den Kostenträger.
- Erste Zeile: "Berichtszeitraum: bis <Datum der Besprechung>".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Anlass und Auftrag", "Entwicklung seit dem letzten Bericht", "Stand der Ziele", "Erbrachte Hilfen", "Einschätzung und weiterer Bedarf", "Vorschlag zum weiteren Vorgehen".
- Unter "Stand der Ziele" je Ziel ein Stichpunkt: "- <Ziel>: erreicht, teilweise erreicht oder nicht erreicht – <Begründung>", nur wie besprochen.
- Sachlich, beschreibend und nachprüfbar. Keine Wertungen und keine Angaben über andere Personen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Höchstens 350 Wörter.""",
    "stellungnahme": """Schreibe den Entwurf einer Stellungnahme der Mitarbeitervertretung bzw. des Betriebsrats an den Arbeitgeber bzw. die Dienststellenleitung.
- Erste Zeile: "Betreff: Stellungnahme zu <Maßnahme>".
- Dann: Bezug auf die Unterrichtung oder den Antrag, das Ergebnis der Beratung (Zustimmung, Zustimmungsverweigerung, Bedenken oder Einwendungen), wie im Gremium beschlossen, mit Abstimmungsergebnis, falls genannt.
- Gründe als Stichpunkte mit "- ", nur die im Gremium genannten. Keine Paragrafen nennen, die nicht im Material stehen.
- Bitten oder Forderungen an den Arbeitgeber, wenn besprochen.
- Wurde nichts beschlossen, schreibe nach dem Betreff den Satz "Ein Beschluss des Gremiums liegt laut Protokoll noch nicht vor." und fasse nur die Beratungspunkte zusammen.
- Sachlich und förmlich, ohne Gruß und ohne Unterschrift. Höchstens 250 Wörter.""",
    "patientenbrief": """Schreibe einen Patientenbrief in einfacher Sprache für die Patientin bzw. den Patienten.
- Anrede mit "Sie".
- Abschnitte mit "## " als Überschrift: "Warum waren Sie bei uns?", "Was wurde festgestellt?", "Was wurde besprochen?", "Was sollen Sie jetzt tun?", "Wann kommen Sie wieder?".
- Kurze Sätze, jeder Satz mit einer Aussage. Fachwörter direkt in einfachen Worten erklären.
- Medikamente, Dosierungen, Diagnosen und Werte nur, wenn sie wörtlich im Material stehen.
- Steht zu einem Abschnitt nichts im Material, lass ihn weg.
- Höchstens 300 Wörter.""",
    "mandantenmemo": """Schreibe eine Gesprächsnotiz mit Mandantenmemo zur internen Akte.
- Erste Zeilen: "Gesprächsnotiz", "Datum: <Datum der Besprechung>", "Teilnehmende: <Teilnehmende>".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Sachverhalt", "Anliegen und Ziel der Mandantschaft", "Rechtliche Fragen", "Besprochenes Vorgehen", "Fristen und Termine", "Fehlende Unterlagen und Aufgaben".
- Unter "Rechtliche Fragen" nur die im Gespräch genannten Fragen und Einschätzungen, keine eigene rechtliche Bewertung und keine Paragrafen, die nicht im Material stehen.
- Unter "Fristen und Termine" jede genannte Frist mit Datum bzw. Auslöser, wie besprochen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Sachlich, Stichpunkte mit "- ". Höchstens 350 Wörter.""",
    "anhoerung": """Schreibe ein Anhörungsprotokoll (Niederschrift über die Anhörung eines Beteiligten).
- Erste Zeilen: "Niederschrift über die Anhörung", "Datum: <Datum der Besprechung>", "Anwesend: <Teilnehmende>", "Gegenstand: <Titel>".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Belehrung und Hinweise", "Erklärungen des Beteiligten", "Vorgelegte Unterlagen", "Weiteres Vorgehen".
- Unter "Erklärungen des Beteiligten" die Aussagen sachlich in indirekter Rede, ohne Wertung, in der Reihenfolge des Gesprächs.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Am Ende die Zeile "Die Niederschrift wurde nicht vorgelesen und nicht genehmigt." Höchstens 350 Wörter.""",
    "bescheid_bausteine": """Schreibe Textbausteine als Vorlage für einen Bescheid.
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Sachverhalt", "Vorbringen des Beteiligten", "Entscheidungserhebliche Punkte", "Offene Prüfungen".
- "Sachverhalt" in ganzen Sätzen im Präteritum, nur mit Tatsachen aus dem Material.
- "Entscheidungserhebliche Punkte" als Stichpunkte mit "- ", nur wie besprochen. Keine Rechtsgrundlagen, Beträge oder Fristen, die nicht im Material stehen.
- Keine Entscheidung und keine Rechtsbehelfsbelehrung formulieren.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Höchstens 350 Wörter.""",
    "mitgliederinfo": """Schreibe eine kurze Information an die Vereinsmitglieder über die Ergebnisse der Sitzung.
- Erste Zeile: "Betreff: " und der Titel der Sitzung.
- Freundliche Anrede an die Mitglieder und ein Satz zum Anlass.
- Abschnitt "Beschlüsse:" mit Stichpunkten "- ", mit Abstimmungsergebnis, falls genannt.
- Abschnitt "Termine:" nur, wenn Termine genannt wurden.
- Keine internen Personalangelegenheiten und keine Angaben über einzelne Mitglieder.
- Kurzer Gruß am Ende "Der Vorstand". Höchstens 200 Wörter.""",
    "fortbildungsnachweis": """Schreibe einen Nachweis über die Teilnahme an einer internen Fortbildung bzw. Teamsitzung mit Fortbildungsanteil.
- Erste Zeilen: "Teilnahmenachweis", "Datum: <Datum der Besprechung>", "Thema: <Titel>", "Teilnehmende: <Teilnehmende>", "Leitung: <Leitung, wenn genannt, sonst keine Angaben>".
- Abschnitt "## Inhalte" mit Stichpunkten "- ": die fachlichen Inhalte, die vermittelt oder besprochen wurden.
- Abschnitt "## Ergebnisse für die Praxis" nur, wenn besprochen.
- Keine Bewertung der Teilnehmenden. Höchstens 200 Wörter.""",
}
PROMPTS.update(BRANCH_PROMPTS)

# Fachsystem-Entwürfe, auf eine Person oder einen Bereich eingegrenzt (%s = role)
FILTER_RULE = ("Eingrenzung: Schreibe nur über %s. Lass alles weg, was andere Klienten, Bewohner oder Patienten "
               "betrifft, und nenne deren Namen nicht. Mitarbeitende nur, soweit sie dafür zuständig sind.")

MEDICAL_RULE = ("Besonders streng: Nenne kein Medikament, keine Dosierung, keine Diagnose und keinen Messwert, die "
                "nicht wörtlich im Material stehen.")

FACH_RULE = "Interner Dokumentationsentwurf für das Fachsystem: wird vor der Übernahme fachlich geprüft."

ARZTBRIEF_MARK = "Entwurf – ärztlich zu prüfen"
# Prüfvermerk am Anfang je Art (finish)
DRAFT_MARKS = {"arztbrief": ARZTBRIEF_MARK, "patientenbrief": ARZTBRIEF_MARK,
               "bescheid_bausteine": "Entwurf – vor Erlass rechtlich zu prüfen",
               "stellungnahme": "Entwurf – vom Gremium zu beschließen"}

ROLE_HINTS = {
    "leitung": "Schwerpunkt: Entscheidungen, Risiken, Ressourcen und Fristen sowie alles, was die Leitung entscheiden oder freigeben muss.",
    "team": "Schwerpunkt: was sich für die tägliche Arbeit ändert, Absprachen und wer was bis wann erledigt.",
    "angehörige": "Schwerpunkt: was für die betroffene Person vereinbart wurde und was als Nächstes passiert. Verständlich, ohne Fachsprache, wertschätzend. Keine internen Abläufe.",
    "kostenträger": "Schwerpunkt: Bedarf, vereinbarte Hilfen und Maßnahmen mit Umfang, Ziele, Zeitraum und nächste Überprüfung. Sachlich und nachprüfbar.",
}
ROLE_ALIASES = {
    "leitung": "leitung", "geschäftsführung": "leitung", "vorstand": "leitung", "bereichsleitung": "leitung",
    "team": "team", "mitarbeitende": "team", "kollegium": "team",
    "angehörige": "angehörige", "angehoerige": "angehörige", "familie": "angehörige", "eltern": "angehörige",
    "kostenträger": "kostenträger", "kostentraeger": "kostenträger",
}
# Zielgruppen außerhalb der Einrichtung: sensible Begriffe anderer Personen werden anonymisiert
EXTERNAL = {"angehörige", "angehoerige", "familie", "eltern", "kostenträger", "kostentraeger", "extern", "externe",
            "klient", "klientin", "klienten", "betreuer", "betreuerin", "jugendamt", "gericht", "krankenkasse"}

MAX_TOKENS = {"rolle": 700, "kurzfassung": 350, "email": 700, "aktenvermerk": 900, "leichte_sprache": 900,
              "pflegebericht": 800, "hilfeplan": 900, "arztbrief": 900, "uebergabe_bericht": 800,
              "sis": 1000, "teilhabeplan": 1000, "verlaufsbericht": 1000, "stellungnahme": 700, "patientenbrief": 900,
              "mandantenmemo": 1000, "anhoerung": 1000, "bescheid_bausteine": 1000, "mitgliederinfo": 600,
              "fortbildungsnachweis": 600}

TRANSLATE_SYSTEM = ("Du bist ein professioneller Übersetzer für Besprechungsprotokolle. Du übersetzt genau und "
                    "vollständig und fügst nichts hinzu.")

TRANSLATE_PROMPT = """Übersetze jede Zeile. Ausgangssprache: %s. Zielsprache: %s.
- Jede Zeile beginnt mit einer Kennung wie "T1.2:". Gib jede Kennung genau einmal und unverändert zurück, danach die Übersetzung, eine Zeile je Kennung.
- Namen von Personen, Orten und Einrichtungen, Zahlen, Datumsangaben und Abkürzungen unverändert übernehmen.
- Nichts hinzufügen, nichts weglassen, keine Erklärungen.

Zeilen:
%s"""

# Überschriften der Übersetzung (werden mitübersetzt)
HEADINGS = (("H0", "Protokoll"), ("H1", "Zusammenfassung"), ("H2", "Besprochene Themen"), ("H3", "Beschlüsse"), ("H4", "Offene Punkte"),
            ("H5", "Aufgaben"), ("H6", "Verantwortlich"), ("H7", "Frist"), ("H8", "offen"))

TRANSLATE_BATCH_CHARS = 2500

_WEEKDAY_LONG = ["Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"]


@dataclass
class VersionRequest:
    kind: str
    role: str = ""
    lang: str = ""


# ------------------------------------------------------------------ Anfragen

def requests_from_json(items, meeting_lang: str = "de") -> list[VersionRequest]:
    """settings.versions aus dem Paket: [{kind, role, lang}]; Ungültiges und Doppeltes fällt weg."""
    out: list[VersionRequest] = []
    seen = set()
    for o in items or []:
        if not isinstance(o, dict):
            continue
        r = VersionRequest(str(o.get("kind") or "").strip(), str(o.get("role") or "").strip()[:80],
                           str(o.get("lang") or "").strip().lower())
        if r.kind not in KINDS:
            continue
        if r.kind in ("rolle", "meine_aufgaben") and not r.role:
            continue
        if r.kind == "uebersetzung" and (r.lang not in LANGUAGE_NAMES or r.lang == _base_lang(meeting_lang)):
            continue
        # Kurzfassung für Gäste: Sprache der Gäste, die das Modell schreibt (auch die Besprechungssprache)
        if r.kind == "gaeste" and not gaeste.offered(r.lang):
            continue
        if r.lang and r.lang not in LANGUAGE_NAMES:
            r.lang = ""
        key = version_key(r.kind, r.role, r.lang or _base_lang(meeting_lang))
        if key not in seen:
            seen.add(key)
            out.append(r)
    return out


def request_to_json(r: VersionRequest) -> dict:
    return {"kind": r.kind, "role": r.role, "lang": r.lang}


def version_key(kind: str, role: str, lang: str) -> tuple[str, str, str]:
    return kind, role.strip().lower(), lang


def merge(existing: list[MeetingVersion], new: list[MeetingVersion]) -> list[MeetingVersion]:
    """Neue Fassungen ersetzen ältere gleicher Art, Zielgruppe und Sprache."""
    keys = {version_key(v.kind, v.role, v.lang) for v in new}
    return [v for v in existing if version_key(v.kind, v.role, v.lang) not in keys] + list(new)


def _base_lang(lang: str) -> str:
    return lang if lang in LANGUAGE_NAMES else "de"


def language_name(code: str) -> str:
    return LANGUAGE_NAMES.get(code, code)


def label(v: MeetingVersion) -> str:
    """Bezeichnung für Oberfläche und Export."""
    if v.kind in FACH_LABELS:
        return FACH_LABELS[v.kind] + (f" für {v.role.strip()}" if v.role.strip() else "")
    if v.kind in BRANCH_LABELS:
        r = v.role.strip()
        if v.kind == "fristen":
            law = branchenarbeit.normalize_law(r)
            return BRANCH_LABELS[v.kind] + (f" ({law})" if law else "")
        if v.kind == "beschlusspruefung" or not r:
            return BRANCH_LABELS[v.kind]
        return f"{BRANCH_LABELS[v.kind]} für {r}"
    return {
        "rolle": f"Fassung für {v.role}",
        "kurzfassung": "Kurzfassung",
        "email": "E-Mail-Entwurf",
        "aktenvermerk": "Aktenvermerk",
        "leichte_sprache": "Leichte Sprache",
        "meine_aufgaben": f"Aufgaben von {v.role}",
        "uebersetzung": language_name(v.lang),
        "gaeste": f"Kurzfassung auf {language_name(v.lang)}",
    }.get(v.kind, v.kind)


FACH_LABELS = {"pflegebericht": "Pflegebericht", "hilfeplan": "Hilfeplan-Fortschreibung", "arztbrief": "Arztbrief-Entwurf",
               "uebergabe_bericht": "Dienstübergabe"}

BRANCH_LABELS = {"sis": "SIS und Maßnahmenplan", "teilhabeplan": "Teilhabeplan (ICF)", "verlaufsbericht": "Verlaufsbericht",
                 "stellungnahme": "Stellungnahme an den Arbeitgeber", "patientenbrief": "Patientenbrief",
                 "mandantenmemo": "Mandantenmemo", "anhoerung": "Anhörungsprotokoll", "bescheid_bausteine": "Bescheid-Bausteine",
                 "mitgliederinfo": "Mitgliederinfo", "fortbildungsnachweis": "Fortbildungsnachweis", "fristen": "Fristen",
                 "risikohinweise": "Risikohinweise", "icd_vorschlaege": "ICD-10-Vorschläge",
                 "beschlusspruefung": "Beschlussprüfung"}


# ------------------------------------------------------------------ Material

def date_text(ms: int) -> str:
    dt = datetime.fromtimestamp(ms / 1000)
    return f"{_WEEKDAY_LONG[dt.weekday()]}, {dt:%d.%m.%Y}"


def participants(m: Meeting) -> list[str]:
    ids = list(dict.fromkeys(s.speaker_id for s in m.segments))
    names = [m.speaker_name(i) for i in ids] or [s.name for s in m.speakers]
    return list(dict.fromkeys(n for n in names if n.strip()))


def is_external(role: str) -> bool:
    return any(w in EXTERNAL for w in _words_lower(role))


def role_hint(role: str) -> str | None:
    for w in _words_lower(role):
        if w in ROLE_ALIASES:
            return ROLE_HINTS[ROLE_ALIASES[w]]
    return None


def _words_lower(s: str) -> list[str]:
    return re.findall(r"[^\W\d_]+", s.lower())


def redact_terms(m: Meeting, role: str) -> list[str]:
    """Sensible Begriffe, die für eine externe Zielgruppe anonymisiert werden (nicht die in der Rolle genannten)."""
    role_l = role.lower()
    terms = [t.strip() for t in m.sensitive_terms if len(t.strip()) >= 2 and t.strip().lower() not in role_l]
    return sorted(dict.fromkeys(terms), key=lambda t: (-len(t), t))


def redact(text: str, terms: list[str]) -> str:
    for t in terms:
        text = re.sub(re.escape(t), ANON, text, flags=re.IGNORECASE)
    return text


def _ref(r: int) -> str:
    return f" [{r}]" if r >= 0 else ""


def protocol_text(m: Meeting, date: str) -> str:
    """Kopf und Protokoll mit Quellenangaben (ohne Transkript)."""
    s = m.summary
    out = [f"Besprechung: {m.title}", f"Datum: {date}", f"Teilnehmende: {', '.join(participants(m)) or '–'}", "",
           "Protokoll:"]
    if s.overview.strip():
        out.append(f"Zusammenfassung: {s.overview.strip()}")
    for t in s.topics:
        out.append(f"Thema: {t.title}")
        out += [f"- {p}{_ref(t.refs[j] if j < len(t.refs) else -1)}" for j, p in enumerate(t.points) if p.strip()]
    if s.decisions:
        out.append("Beschlüsse:")
        out += [f"- {d}{_ref(s.decision_refs[j] if j < len(s.decision_refs) else -1)}"
                for j, d in enumerate(s.decisions)]
    if s.open_points:
        out.append("Offene Punkte:")
        out += [f"- {d}{_ref(s.open_point_refs[j] if j < len(s.open_point_refs) else -1)}"
                for j, d in enumerate(s.open_points)]
    if m.tasks:
        out.append("Aufgaben:")
        out += [f"- {t.text} (verantwortlich: {t.owner}, Frist: {t.due}{', erledigt' if t.done else ''}){_ref(t.ref)}"
                for t in m.tasks]
    return "\n".join(out)


def transcript_text(m: Meeting, max_chars: int) -> str:
    """Transkript mit Zeilennummern, an Zeilengrenzen auf max_chars gekürzt; leer bei max_chars <= 0."""
    if max_chars <= 0 or not m.segments:
        return ""
    lines, used = [], 0
    for i, g in enumerate(m.segments):
        line = f"[{i}] {m.speaker_name(g.speaker_id)}: {g.text}"
        if used + len(line) + 1 > max_chars:
            lines.append("[…]")
            break
        lines.append(line)
        used += len(line) + 1
    return "Transkript (Zeilennummer, Sprecher: Text):\n" + "\n".join(lines)


def transcript_budget(context_size: int, max_tokens: int, base_chars: int) -> int:
    """Zeichen fürs Transkript (rund 3 Zeichen je Token); 0 = Transkript weglassen."""
    chars = min(60000, (context_size - max_tokens - 700) * 3 - base_chars)
    return chars if chars >= 500 else 0


def material(m: Meeting, date: str, context_size: int, max_tokens: int, terms: list[str]) -> str:
    base = protocol_text(m, date)
    tr = transcript_text(m, transcript_budget(context_size, max_tokens, len(base)))
    text = base + ("\n\n" + tr if tr else "")
    return redact(text, terms) if terms else text


def prompt_parts(m: Meeting, kind: str, role: str, lang: str, date: str, context_size: int) -> tuple[str, str]:
    """(Material, Anweisungen) einer Fassung. Das Material steht vorn: gleicher Anfang für alle Fassungen."""
    external = is_external_for(kind, role)
    terms = redact_terms(m, role) if external else []
    head = material(m, date, context_size, MAX_TOKENS[kind], terms)
    rules = [PROMPTS[kind] % role if kind == "rolle" else PROMPTS[kind]]
    hint = role_hint(role) if kind == "rolle" else None
    if hint:
        rules.append(hint)
    if external:
        rules.append(EXTERNAL_RULE)
    if kind in PERSON_KINDS:
        if role.strip():
            rules.append(FILTER_RULE.replace("%s", role.strip()))
        if kind in STRICT_KINDS:
            rules.append(MEDICAL_RULE)
        rules.append(FACH_RULE)
    rules.append(f"Schreibe den Text auf {language_name(lang)}.")
    rules.append(GROUND_RULE)
    return head, "\n".join(rules)


def is_external_for(kind: str, role: str) -> bool:
    """Externe Zielgruppe? Fachsystem-Entwürfe sind intern (role ist dort eine Person oder ein Bereich)."""
    return kind in EXTERNAL_KINDS or (kind not in PERSON_KINDS and is_external(role))


def build_prompt(m: Meeting, kind: str, role: str, lang: str, date: str, context_size: int) -> tuple[str, str]:
    """(System, Nutzer) für eine Fassung (nicht für meine_aufgaben und uebersetzung)."""
    head, rules = prompt_parts(m, kind, role, lang, date, context_size)
    return SYSTEM, head + "\n\n" + rules


# ------------------------------------------------------------------ Belegprüfung

# Großgeschriebene Satzanfänge, die nie zu einem Personennamen gehören
STARTERS = {"die", "der", "das", "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "alle", "auch",
            "am", "im", "in", "ab", "bis", "bei", "für", "mit", "nach", "von", "vor", "zur", "zum", "zu", "es", "er",
            "sie", "wir", "ich", "ihr", "man", "dies", "diese", "dieser", "dieses", "jede", "jeder", "jedes", "neue",
            "neuer", "neues", "nächste", "nächster", "wichtig", "wichtige", "weitere", "liebe", "lieber", "hallo",
            "guten", "viele", "beste", "the", "a", "an", "this", "these", "all", "our", "we", "it", "on", "at",
            "for", "from", "by", "next", "new", "dear"}
_TITLE_NAME = re.compile(r"(?<![^\W\d_])(?:Frau|Herrn?|Mrs?\.?|Ms\.?|Dr\.|Prof\.)\s+(?:Dr\.\s+)?([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)")
_CAP_PAIR = re.compile(r"(?<![^\s(„\"'])([A-ZÄÖÜ][a-zäöüß]+)\s+([A-ZÄÖÜ][a-zäöüß]+)(?![^\W\d_])")
_NUMBER = re.compile(r"[0-9]+")
# Satzende, aber nicht nach Ordnungszahlen („15. Januar“) und Abkürzungen („z. B.“, „Dr.“)
_SENTENCE = re.compile(r"(?<=[.!?])(?<![0-9]\.)(?<!\s[^\W\d_]\.)(?<!Dr\.)(?<!Nr\.)(?<!Prof\.)(?<!bzw\.)(?<!ca\.)"
                       r"(?<!vgl\.)(?<!Mr\.)(?<!Ms\.)(?<!Mrs\.)(?<!Tbl\.)(?<!Hr\.)(?<!Fr\.)\s+")
_LIST_MARK = re.compile(r"^\s*(?:#{1,6}\s+|[-*•]\s+|[0-9]{1,2}[.)]\s+)")
_REF_OUT = re.compile(r"\s*\[[0-9]{1,5}(?:\s*[,;–-]\s*[0-9]{1,5})*]")


def source_index(source: str) -> tuple[set[str], set[int]]:
    words = {w.lower() for w in re.findall(r"[^\W_]+", source)}
    nums = {int(n) for n in _NUMBER.findall(source) if len(n) <= 9}
    return words, nums


def _known(name: str, words: set[str]) -> bool:
    n = name.lower()
    return n in words or (n.endswith("s") and n[:-1] in words) or all(p in words for p in n.split("-"))


def sentence_problems(sentence: str, words: set[str], nums: set[int], forbidden: list[str]) -> list[str]:
    """Fremde Namen, Zahlen oder verbotene Begriffe in einem Satz (leer = in Ordnung)."""
    out = []
    for mt in _TITLE_NAME.finditer(sentence):
        if not _known(mt.group(1), words):
            out.append(mt.group(0))
    body = _LIST_MARK.sub("", sentence)
    for mt in _CAP_PAIR.finditer(body):
        initial = mt.start() == 0 or body[:mt.start()].rstrip().endswith(":")
        if initial and mt.group(1).lower() in STARTERS:
            continue                    # Satzanfang mit Artikel, Pronomen usw.: kein Name
        if not _known(mt.group(1), words) and not _known(mt.group(2), words):
            out.append(mt.group(0))
    for n in _NUMBER.findall(body):
        if len(n) > 9 or (int(n) > 12 and int(n) not in nums):
            out.append(n)
    low = sentence.lower()
    out += [t for t in forbidden if t.lower() in low]
    return out


# ---- Medizinische Angaben (Pflegebericht, Arztbrief): nur, was im Material steht

# Medikamente, Wirkstoffgruppen und Diagnosen. Unter 5 Zeichen: ganzes Wort; 5 Zeichen: Wortanfang;
# ab 6 Zeichen: auch im zusammengesetzten Wort („Insulingabe“). Erlaubt, wenn der Begriff im Material steht.
MEDICAL_TERMS = (
    "ibuprofen", "paracetamol", "metamizol", "novalgin", "diclofenac", "aspirin", "ass", "insulin", "marcumar",
    "phenprocoumon", "heparin", "clexane", "metformin", "thyroxin", "cortison", "kortison", "prednisolon", "morphin",
    "fentanyl", "oxycodon", "tilidin", "tramadol", "haloperidol", "risperidon", "quetiapin", "olanzapin", "melperon",
    "pipamperon", "lorazepam", "tavor", "diazepam", "citalopram", "sertralin", "mirtazapin", "furosemid", "torasemid",
    "digitoxin", "levodopa", "methylphenidat", "ritalin", "antibiotik", "schmerzmittel", "beruhigungsmittel",
    "neuroleptik", "antidepressiv", "psychopharmak", "diabetes", "demenz", "alzheimer", "parkinson", "depression",
    "schizophrenie", "psychose", "epilepsie", "apoplex", "schlaganfall", "herzinfarkt", "herzinsuffizienz",
    "niereninsuffizienz", "copd", "asthma", "pneumonie", "dekubitus", "harnwegsinfekt", "sepsis", "thrombose",
    "embolie", "hypertonie", "hypotonie", "hypoglykämie", "hyperglykämie", "delir", "adhs", "autismus", "karzinom",
    "krebs", "tumor", "fraktur", "covid", "influenza", "hepatitis", "hiv", "mrsa", "inkontinenz", "dysphagie",
    "exsikkose", "anämie", "arthrose", "osteoporose", "borderline", "suizidal",
)
# Wirkstoff- und Diagnose-Endungen (Wörter ab 7 Zeichen, die so nicht im Material stehen)
MEDICAL_SUFFIXES = ("prazol", "olol", "pril", "sartan", "statin", "mycin", "cillin", "azepam", "oxacin", "cyclin",
                    "dipin", "setron", "parin", "xaban", "gliptin", "semid", "thiazid", "itis")
# Zahl mit Einheit (auf kleingeschriebenem Text)
_DOSE = re.compile(r"(?<![0-9.,])([0-9]+(?:[.,][0-9]+)?)\s*(mg/dl|mmol/l|mmhg|mg|µg|mcg|ml|i\.\s?e\.|ie|einheiten|"
                   r"kg|g|liter|l|tbl\.?|tabletten|tablette|tropfen|hübe|hub|°c|%)(?![^\W\d_])")
_UNIT_NORM = {"i.e.": "ie", "i. e.": "ie", "einheiten": "ie", "tbl.": "tbl", "tabletten": "tbl", "tablette": "tbl",
              "hübe": "hub", "liter": "l"}
_WORD = re.compile(r"[^\W\d_]+")


def _dose_key(mt: re.Match) -> tuple[str, str]:
    unit = mt.group(2)
    return mt.group(1).replace(",", "."), _UNIT_NORM.get(unit, unit)


@dataclass
class MedicalIndex:
    low: str
    doses: set


def medical_index(source: str) -> MedicalIndex:
    low = source.lower()
    return MedicalIndex(low, {_dose_key(mt) for mt in _DOSE.finditer(low)})


def _medical_term(word: str) -> str | None:
    for t in MEDICAL_TERMS:
        if (len(t) < 5 and word == t) or (len(t) == 5 and word.startswith(t)) or (len(t) > 5 and t in word):
            return t
    return None


def medical_problems(sentence: str, words: set[str], med: MedicalIndex) -> list[str]:
    """Medikamente, Diagnosen und Mengen mit Einheit, die nicht im Material stehen."""
    low = sentence.lower()
    out = [mt.group(0) for mt in _DOSE.finditer(low) if _dose_key(mt) not in med.doses]
    for w in _WORD.findall(low):
        t = _medical_term(w)
        if t is not None:
            if t not in med.low:
                out.append(w)
        elif len(w) >= 7 and w.endswith(MEDICAL_SUFFIXES) and w not in words:
            out.append(w)
    return out


# ---- Eingrenzung auf eine Person: keine Angaben über andere Klienten

CLIENT_TITLES = {"frau", "herr", "herrn", "fr", "hr"}
# „Frau Kaiser“, „Herrn Yilmaz“, „Fr. M.“ (Anrede für Klienten; Dr./Prof. gelten als Fachleute)
_CLIENT_NAME = re.compile(r"(?<![^\W\d_])(?:Frau|Herrn?|Fr\.|Hr\.)\s+([A-ZÄÖÜ](?:[a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?|\.))")


@dataclass
class PersonFilter:
    allowed: set          # Namensteile der Person aus role und der Mitarbeitenden (kleingeschrieben)
    others: list          # sensible Begriffe, die andere Personen bezeichnen


def _role_tokens(role: str) -> set[str]:
    return {w for w in _words_lower(role) if w not in _TITLES and w not in CLIENT_TITLES}


def staff_tokens(m: Meeting) -> set[str]:
    """Namensteile der Mitarbeitenden: Sprecher und Zuständige (ohne „alle“)."""
    names = participants(m) + [s.name for s in m.speakers] + [t.owner for t in m.tasks]
    return {w for n in names for w in _words_lower(n)
            if len(w) >= 2 and w not in _TITLES and w not in CLIENT_TITLES and w not in COMMON_OWNERS}


def person_terms(m: Meeting, source: str) -> list[str]:
    """Sensible Begriffe, die Personen bezeichnen: mit Anrede („Frau …“) oder im Material mit Anrede genannt."""
    titled = {mt.group(1).rstrip(".").lower() for mt in _CLIENT_NAME.finditer(source)}
    out = []
    for t in (x.strip() for x in m.sensitive_terms):
        ws = _words_lower(t)
        if len(t) >= 2 and ws and (ws[0] in CLIENT_TITLES or any(w in titled for w in ws)):
            out.append(t)
    return sorted(dict.fromkeys(out), key=lambda t: (-len(t), t))


def person_filter(m: Meeting, role: str, source: str) -> PersonFilter | None:
    """Filter für einen Entwurf über eine Person; None bei leerer role oder einem Bereich („Wohnbereich 2“)."""
    if not role.strip():
        return None
    mine = _role_tokens(role)
    terms = person_terms(m, source)
    term_tokens = {w for t in terms for w in _words_lower(t) if w not in CLIENT_TITLES}
    if not (CLIENT_TITLES & set(_words_lower(role))) and not (mine & term_tokens):
        return None
    allowed = mine | staff_tokens(m)
    role_l = role.lower()
    others = [t for t in terms if t.lower() not in role_l
              and not ({w for w in _words_lower(t) if w not in CLIENT_TITLES} & allowed)]
    return PersonFilter(allowed, others)


def _has_term(low: str, term: str) -> bool:
    return re.search(r"(?<![^\W_])" + re.escape(term) + r"(?![^\W_])", low) is not None


def person_problems(sentence: str, pf: PersonFilter) -> list[str]:
    """Andere Personen in einem Satz (leer = in Ordnung)."""
    low = sentence.lower()
    out = [t for t in pf.others if _has_term(low, t.lower())]
    for mt in _CLIENT_NAME.finditer(sentence):
        name = mt.group(1)
        if name.endswith("."):
            ok = any(a.startswith(name[0].lower()) for a in pf.allowed)
        else:
            ok = _known(name, pf.allowed)
        if not ok:
            out.append(mt.group(0))
    return out


def ground(text: str, source: str, forbidden: list[str] | None = None, medical: bool = False,
           persons: PersonFilter | None = None) -> tuple[str | None, list[str]]:
    """Entfernt Sätze mit Namen/Zahlen, die nicht im Material stehen. None = Fassung verwerfen.

    medical: zusätzlich Medikamente, Diagnosen und Mengen mit Einheit prüfen (Pflegebericht, Arztbrief).
    persons: Eingrenzung auf eine Person; Sätze und ganze Abschnitte („## Herr Y.“) über andere Personen
    fallen weg, zählen aber nicht als Erfundenes."""
    words, nums = source_index(source)
    med = medical_index(source) if medical else None
    forbidden = forbidden or []
    kept_lines, dropped, total, invented = [], [], 0, 0
    skip = False
    for line in text.split("\n"):
        if not line.strip():
            kept_lines.append("")
            continue
        if persons is not None:
            if line.lstrip().startswith("#"):
                skip = bool(person_problems(line, persons))
            if skip:
                dropped.append(line)
                log.info("Fassung: Abschnitt über andere Person entfernt")
                continue
        parts = _SENTENCE.split(line)
        keep = []
        for p in parts:
            bad = sentence_problems(p, words, nums, forbidden)
            if med is not None:
                bad += medical_problems(p, words, med)
            if bad:
                total += 1
                invented += 1
                dropped.append(p)
                log.info("Fassung: Satz ohne Beleg entfernt (%s)", ", ".join(bad))
            elif persons is not None and person_problems(p, persons):
                dropped.append(p)
                log.info("Fassung: Satz über andere Person entfernt")
            else:
                total += 1
                keep.append(p)
        if keep:
            kept_lines.append(" ".join(keep))
    out = re.sub(r"\n{3,}", "\n\n", "\n".join(kept_lines)).strip()
    if not out or invented * 2 > total:
        return None, dropped
    return out, dropped


def finish(kind: str, text: str) -> str:
    """Nachbearbeitung je Art: Arztbrief-Entwurf beginnt immer mit dem Prüfvermerk."""
    mark = DRAFT_MARKS.get(kind)
    if mark and not text.startswith(mark):
        return mark + "\n\n" + text
    return text


def clean_output(raw: str) -> str:
    t = re.sub(r"(?s)<think>.*?</think>", "", raw)
    t = re.sub(r"(?m)^\s*```[a-zA-Z]*\s*$", "", t)
    t = _REF_OUT.sub("", t)
    t = re.sub(r"[ \t]+\n", "\n", t)
    return re.sub(r"\n{3,}", "\n\n", t).strip()


# ------------------------------------------------------------------ Meine Aufgaben (ohne Sprachmodell)

_TITLES = {"frau", "herr", "herrn", "dr", "prof", "mr", "mrs", "ms"}
COMMON_OWNERS = {"alle", "team", "gemeinsam", "all", "everyone", "everybody"}


def _name_tokens(s: str) -> set[str]:
    return {w for w in _words_lower(s) if len(w) >= 3 and w not in _TITLES}


def owner_matches(owner: str, person: str) -> bool:
    a, b = _name_tokens(owner), _name_tokens(person)
    return bool(a and b and a & b)


def my_tasks_text(m: Meeting, person: str, date: str) -> str:
    mine = [t for t in m.tasks if owner_matches(t.owner, person)]
    common = [t for t in m.tasks if t.owner.strip().lower() in COMMON_OWNERS]

    def line(t: TaskItem) -> str:
        due = "ohne Frist" if t.due.strip().lower() in ("", "offen") else f"Frist: {t.due}"
        return f"- {t.text} – {due}" + (" (erledigt)" if t.done else "")

    out = [f"Aufgaben von {person} aus der Besprechung „{m.title}“ vom {date}:"]
    out += [line(t) for t in mine] or [f"Für {person} wurden in dieser Besprechung keine Aufgaben vereinbart."]
    if common:
        out += ["", "Gemeinsame Aufgaben:"] + [line(t) for t in common]
    return "\n".join(out)


# ------------------------------------------------------------------ Übersetzung

def translation_lines(m: Meeting) -> list[tuple[str, str]]:
    s = m.summary
    out: list[tuple[str, str]] = list(HEADINGS)
    out.append(("TITEL", m.title.strip() or "Besprechung"))
    if s.overview.strip():
        out.append(("U", s.overview.strip()))
    for i, t in enumerate(s.topics):
        out.append((f"T{i + 1}", t.title))
        out += [(f"T{i + 1}.{j + 1}", p) for j, p in enumerate(t.points)]
    out += [(f"B{i + 1}", d) for i, d in enumerate(s.decisions)]
    out += [(f"O{i + 1}", d) for i, d in enumerate(s.open_points)]
    out += [(f"A{i + 1}", t.text) for i, t in enumerate(m.tasks)]
    return [(k, " ".join(v.split())) for k, v in out]


def translation_batches(lines: list[tuple[str, str]], max_chars: int = TRANSLATE_BATCH_CHARS) -> list[list[tuple[str, str]]]:
    batches: list[list[tuple[str, str]]] = []
    cur, used = [], 0
    for k, v in lines:
        n = len(k) + len(v) + 3
        if cur and used + n > max_chars:
            batches.append(cur)
            cur, used = [], 0
        cur.append((k, v))
        used += n
    if cur:
        batches.append(cur)
    return batches


def translate_prompt(batch: list[tuple[str, str]], source_lang: str, target_lang: str) -> tuple[str, str]:
    text = "\n".join(f"{k}: {v}" for k, v in batch)
    return TRANSLATE_SYSTEM, TRANSLATE_PROMPT % (language_name(source_lang), language_name(target_lang), text)


_LINE_ID = re.compile(r"^\s*[*_]{0,2}\s*([A-Z]+[0-9]*(?:\.[0-9]+)?)\s*[*_]{0,2}\s*[:：]\s*(.*)$")


def parse_translation(raw: str, expected: list[str]) -> dict[str, str]:
    want, out = set(expected), {}
    for line in raw.split("\n"):
        mt = _LINE_ID.match(line)
        if mt and mt.group(1) in want and mt.group(1) not in out and mt.group(2).strip():
            out[mt.group(1)] = mt.group(2).strip()
    return out


def check_translated_line(src: str, dst: str) -> bool:
    """Übersetzte Zeile: keine neuen Namen mit Anrede, keine neuen Zahlen."""
    words, nums = source_index(src)
    for mt in _TITLE_NAME.finditer(dst):
        if not _known(mt.group(1), words):
            return False
    return all(int(n) in nums or int(n) <= 12 for n in _NUMBER.findall(dst) if len(n) <= 9)


def apply_translation(m: Meeting, tr: dict[str, str]) -> tuple[Summary, list[TaskItem], str]:
    """Übersetztes Protokoll (Belege, Kennungen, Zuständige und Fristen unverändert) und Markdown-Text."""
    def t(k: str, default: str) -> str:
        return tr.get(k) or default
    s = m.summary
    topics = [Topic(t(f"T{i + 1}", tp.title), [t(f"T{i + 1}.{j + 1}", p) for j, p in enumerate(tp.points)],
                    list(tp.refs)) for i, tp in enumerate(s.topics)]
    summary = Summary(t("U", s.overview.strip()), topics, [t(f"B{i + 1}", d) for i, d in enumerate(s.decisions)],
                      [t(f"O{i + 1}", d) for i, d in enumerate(s.open_points)], list(s.decision_refs),
                      list(s.open_point_refs))
    open_word = t("H8", "offen")

    def keep(v: str) -> str:
        return open_word if v.strip().lower() == "offen" else v
    tasks = [TaskItem(t(f"A{i + 1}", x.text), keep(x.owner), keep(x.due), x.done, id=x.id, ref=x.ref,
                      done_note=x.done_note) for i, x in enumerate(m.tasks)]
    md = [f"# {t('H0', 'Protokoll')}: {t('TITEL', m.title.strip() or 'Besprechung')}", ""]
    if summary.overview:
        md += [f"## {t('H1', 'Zusammenfassung')}", "", summary.overview, ""]
    if topics:
        md += [f"## {t('H2', 'Besprochene Themen')}", ""]
        for tp in topics:
            md += [f"### {tp.title}", ""] + [f"- {p}" for p in tp.points if p.strip()] + [""]
    if summary.decisions:
        md += [f"## {t('H3', 'Beschlüsse')}", ""] + [f"{i + 1}. {d}" for i, d in enumerate(summary.decisions)] + [""]
    if summary.open_points:
        md += [f"## {t('H4', 'Offene Punkte')}", ""] + [f"- {d}" for d in summary.open_points] + [""]
    if tasks:
        md += [f"## {t('H5', 'Aufgaben')}", ""]
        md += [f"- {x.text} – {t('H6', 'Verantwortlich')}: {x.owner}, {t('H7', 'Frist')}: {x.due}" for x in tasks]
    return summary, tasks, "\n".join(md).strip()


# ------------------------------------------------------------------ Erzeugen

def _new(m: Meeting, r: VersionRequest, lang: str, text: str, model: str, **kw) -> MeetingVersion:
    return MeetingVersion(str(uuid.uuid4()), r.kind, r.role, lang, text, int(time.time() * 1000), model, **kw)


def generate(m: Meeting, r: VersionRequest, llm, model_name: str = "", date: str | None = None,
             progress: Callable[[float], bool] | None = None) -> MeetingVersion | None:
    """Eine Fassung erzeugen. None, wenn sie die Belegprüfung nicht besteht."""
    date = date or date_text(m.created_at)
    meeting_lang = _base_lang(m.language)
    lang = r.lang or meeting_lang
    if r.kind == "meine_aufgaben":
        return _new(m, r, lang, my_tasks_text(m, r.role, date), "")
    if r.kind == "uebersetzung":
        return translate(m, r, llm, model_name, progress)
    if r.kind == "gaeste":
        return gaeste.generate(m, r.lang, llm, model_name, date, progress)
    if r.kind in RULE_KINDS:
        text, tasks = branchenarbeit.generate_text(m, r.kind, r.role)
        return _new(m, r, lang, text, "", tasks=tasks)
    head, rules = prompt_parts(m, r.kind, r.role, lang, date, llm.context_size)
    system, user = SYSTEM, head + "\n\n" + rules
    source = head + "\n" + r.role
    forbidden = redact_terms(m, r.role) if is_external_for(r.kind, r.role) else []
    persons = person_filter(m, r.role, head) if r.kind in PERSON_KINDS else None
    for temp in (0.2, 0.0):
        raw = llm.complete(system, user, MAX_TOKENS[r.kind], temp, None, progress)
        text, dropped = ground(clean_output(raw), source, forbidden, r.kind in STRICT_KINDS, persons)
        if text is not None:
            return _new(m, r, lang, finish(r.kind, text), model_name)
        log.info("Fassung %s verworfen (%d Sätze ohne Beleg)", r.kind, len(dropped))
    return None


def translate(m: Meeting, r: VersionRequest, llm, model_name: str = "",
              progress: Callable[[float], bool] | None = None) -> MeetingVersion | None:
    lines = translation_lines(m)
    src = dict(lines)
    tr: dict[str, str] = {}
    batches = translation_batches(lines)
    for i, b in enumerate(batches):
        system, user = translate_prompt(b, _base_lang(m.language), r.lang)
        chars = sum(len(v) for _, v in b)
        raw = llm.complete(system, user, min(max(256, llm.context_size // 2), chars // 2 + 300), 0.1, None,
                           (lambda f, i=i: progress((i + f) / len(batches))) if progress else None)
        got = parse_translation(raw, [k for k, _ in b])
        tr.update({k: v for k, v in got.items() if check_translated_line(src[k], v)})
    content = [k for k, _ in lines if k not in dict(HEADINGS)]
    if content and sum(1 for k in content if k in tr) * 2 < len(content):
        log.info("Übersetzung verworfen: nur %d von %d Zeilen übersetzt", sum(1 for k in content if k in tr), len(content))
        return None
    summary, tasks, text = apply_translation(m, tr)
    return _new(m, r, r.lang, text, model_name, summary=summary, tasks=tasks)


def generate_all(m: Meeting, reqs: list[VersionRequest], llm, model_name: str = "",
                 progress: Callable[[float, str], bool] = lambda f, t: True) -> tuple[list[MeetingVersion], dict]:
    """Alle gewünschten Fassungen; eine fehlgeschlagene hält die anderen nicht auf."""
    out: list[MeetingVersion] = []
    stats = {"erbeten": len(reqs), "erstellt": 0, "verworfen": 0}
    for i, r in enumerate(reqs):
        text = f"Weitere Fassung {i + 1} von {len(reqs)} …"
        if not progress(i / max(1, len(reqs)), text):
            raise Cancelled()
        try:
            v = generate(m, r, llm, model_name,
                         progress=lambda f, i=i: progress((i + f) / max(1, len(reqs)), text))
        except Cancelled:
            raise
        except Exception:  # noqa: BLE001
            log.warning("Fassung %s fehlgeschlagen", r.kind, exc_info=True)
            v = None
        if v is None:
            stats["verworfen"] += 1
        else:
            stats["erstellt"] += 1
            out.append(v)
    return out, stats


# ------------------------------------------------------------------ Text fürs Fachsystem

FACH_CUT = "(gekürzt)"
_MD_BOLD = re.compile(r"\*\*(.+?)\*\*|__(.+?)__")
_MD_ITALIC = re.compile(r"(?<![\w*])\*(?![\s*])(.+?)(?<![\s*])\*(?![\w*])")
_MD_CODE = re.compile(r"`([^`]*)`")
_MD_LINK = re.compile(r"\[([^\]]+)\]\(([^)\s]+)\)")
_MD_HEADING = re.compile(r"^\s*(#{1,6})\s+(.*)$")
_MD_BULLET = re.compile(r"^(\s*)[-*•]\s+(.*)$")
_MD_RULE = re.compile(r"^\s*(?:-{3,}|\*{3,}|_{3,})\s*$")


def _inline_plain(s: str) -> str:
    s = _MD_LINK.sub(lambda mt: f"{mt.group(1)} ({mt.group(2)})", s)
    s = _REF_OUT.sub("", s)
    s = _MD_BOLD.sub(lambda mt: mt.group(1) if mt.group(1) is not None else mt.group(2), s)
    s = _MD_ITALIC.sub(lambda mt: mt.group(1), s)
    return _MD_CODE.sub(lambda mt: mt.group(1), s).rstrip()


def _cut_at_sentence(text: str, budget: int) -> str:
    """Höchstens budget Zeichen, an Satz- oder Zeilenende abgeschnitten (sonst am Wortende)."""
    head = text[:budget]
    best = -1
    for i, c in enumerate(head):
        nxt = text[i + 1] if i + 1 < len(text) else ""
        if c == "\n":
            best = i
        elif c in ".!?" and (nxt == "" or nxt in " \n") and not (i > 0 and head[i - 1] in "0123456789" and nxt == " "):
            best = i + 1
    if best <= 0:
        best = head.rfind(" ")
    if best <= 0:
        best = budget
    return head[:best].rstrip()


def to_fachsystem_text(version_text: str, max_chars: int | None = None, sections_style: str = "plain",
                       crlf: bool = False) -> str:
    """Text einer Fassung ohne Markdown, zum Einfügen in Felder von Pflege-, Praxis- oder Jugendhilfesoftware.

    Überschriften werden zu „ÜBERSCHRIFT:“-Zeilen (sections_style "plain") bzw. „Überschrift:“ ("label"),
    Stichpunkte zu „– “, Belegnummern [n] und Hervorhebungen fallen weg. crlf: Windows-Zeilenenden.
    max_chars: harte Grenze (CRLF zählt zwei Zeichen); gekürzt wird am Satzende, mit Vermerk „(gekürzt)“."""
    if sections_style not in ("plain", "label"):
        raise ValueError(f"sections_style: {sections_style}")
    out: list[str] = []
    for raw in version_text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        line = raw.rstrip()
        if line.lstrip().startswith("```") or _MD_RULE.match(line):
            continue
        line = re.sub(r"^\s*>\s?", "", line)
        h = _MD_HEADING.match(line)
        b = _MD_BULLET.match(line)
        if h:
            title = _inline_plain(h.group(2)).strip().rstrip(":").strip()
            if not title:
                continue
            if out and out[-1] != "":
                out.append("")
            out.append((title.upper() if sections_style == "plain" else title) + ":")
        elif b:
            out.append(f"{b.group(1)}– {_inline_plain(b.group(2)).strip()}")
        else:
            out.append(_inline_plain(line))
    text = re.sub(r"\n{3,}", "\n\n", "\n".join(out)).strip()
    nl = "\r\n" if crlf else "\n"

    def size(t: str) -> int:
        return len(t) + (t.count("\n") if crlf else 0)
    if max_chars is not None and size(text) > max_chars:
        budget = max_chars - size("\n" + FACH_CUT)
        cut = _cut_at_sentence(text, budget) if budget > 0 else ""
        while cut and size(cut) > budget:            # CRLF zählt doppelt: weiter kürzen
            cut = _cut_at_sentence(cut, len(cut) - 1)
        lines = cut.split("\n")
        while lines and lines[-1].endswith(":"):     # keine Überschrift ohne Text am Ende
            lines.pop()
        cut = "\n".join(lines).rstrip()
        text = cut + "\n" + FACH_CUT if cut else FACH_CUT[:max(0, max_chars)]
    return text.replace("\n", nl)


# Felder je Art für „Feld für Feld kopieren“: (Bezeichnung, Überschriften im Text, kleingeschrieben)
FIELDS: dict[str, list[tuple[str, tuple[str, ...]]]] = {
    "hilfeplan": [("Ausgangslage", ("ausgangslage",)), ("Ziele", ("ziele", "ziel")),
                  ("Hilfen", ("vereinbarte hilfen", "hilfen")),
                  ("Zuständigkeiten", ("zuständigkeiten", "zuständigkeit")),
                  ("Nächster Termin", ("nächster termin", "termin"))],
    "arztbrief": [("Anlass", ("anlass",)),
                  ("Anamnese/Verlauf", ("anamnese und verlauf", "anamnese/verlauf", "anamnese", "verlauf")),
                  ("Befunde", ("befunde", "befund")), ("Beurteilung", ("beurteilung",)),
                  ("Procedere", ("procedere", "prozedere", "weiteres vorgehen"))],
}
# Text vor der ersten Überschrift
PREAMBLE_LABEL = {"pflegebericht": "Verlauf", "hilfeplan": "Vorbemerkung", "arztbrief": "Hinweis",
                  "uebergabe_bericht": "Allgemein"}
# Kopfzeilen „Schlüssel: Wert“ am Anfang, die eigene Felder werden
HEADER_FIELDS = {"pflegebericht": ("Datum",), "email": ("Betreff",), "aktenvermerk": ("Datum", "Anwesend", "Betreff")}
_HEADER_LINE = re.compile(r"^\s*([^:]{1,30}):\s*(.*)$")
_SECTION = re.compile(r"^\s*#{1,2}\s+(.*)$")


def _sections(text: str) -> tuple[list[str], list[tuple[str, list[str]]]]:
    pre: list[str] = []
    secs: list[tuple[str, list[str]]] = []
    for line in text.replace("\r\n", "\n").split("\n"):
        h = _SECTION.match(line)
        if h:
            secs.append((_inline_plain(h.group(1)).strip().rstrip(":").strip(), []))
        elif secs:
            secs[-1][1].append(line)
        else:
            pre.append(line)
    return pre, secs


def field_map(v: MeetingVersion) -> list[tuple[str, str]]:
    """Fassung als geordnete Felder (Bezeichnung, Text ohne Markdown) zum Kopieren ins Fachsystem.

    Hilfeplan und Arztbrief haben feste Felder (immer alle, leer wenn nichts dasteht, unbekannte
    Abschnitte dahinter); sonst wird jeder Abschnitt „## …“ ein Feld. Kopfzeilen wie „Datum: …“
    (Pflegebericht) werden eigene Felder, Text vor der ersten Überschrift ein Feld davor."""
    pre, secs = _sections(v.text)
    out: list[tuple[str, str]] = []
    keys = HEADER_FIELDS.get(v.kind, ())
    while pre and not pre[0].strip():
        pre.pop(0)
    while pre and keys:
        mt = _HEADER_LINE.match(pre[0])
        if not mt or mt.group(1).strip() not in keys:
            break
        out.append((mt.group(1).strip(), _inline_plain(mt.group(2)).strip()))
        pre.pop(0)
    body = to_fachsystem_text("\n".join(pre))
    if body:
        out.append((PREAMBLE_LABEL.get(v.kind, label(v)), body))
    fixed = FIELDS.get(v.kind)
    if fixed is None:
        return out + [(h or label(v), to_fachsystem_text("\n".join(ls))) for h, ls in secs]
    texts: dict[str, list[str]] = {name: [] for name, _ in fixed}
    extra: list[tuple[str, str]] = []
    for h, ls in secs:
        hl = h.lower()
        name = next((n for n, aliases in fixed if any(hl == a or hl.startswith(a) for a in aliases)), None)
        t = to_fachsystem_text("\n".join(ls))
        if name is None:
            extra.append((h, t))
        elif t:
            texts[name].append(t)
    return out + [(name, "\n".join(texts[name])) for name, _ in fixed] + extra
