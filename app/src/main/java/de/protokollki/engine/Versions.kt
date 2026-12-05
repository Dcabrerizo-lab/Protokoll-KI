package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Weitere Fassungen derselben Besprechung: für Zielgruppen („Leitung“, „Team“, „Angehörige“,
 * „Kostenträger“ …), Kurzfassung, E-Mail-Entwurf, Aktenvermerk, Leichte Sprache, „Meine Aufgaben“
 * und Übersetzung. Grundlage ist das fertige Protokoll samt Transkript (mit Zeilennummern).
 *
 * Strenge Belegpflicht: [ground] entfernt Sätze mit Namen oder Zahlen, die nicht im Material stehen,
 * und verwirft die Fassung, wenn zu wenig übrig bleibt. Für externe Zielgruppen werden die sensiblen
 * Begriffe der Besprechung vorher anonymisiert. „Meine Aufgaben“ entsteht ohne Sprachmodell.
 *
 * Dokumentationsentwürfe für Fachsysteme ([FACH_KINDS]: Pflegebericht, Hilfeplan-Fortschreibung,
 * Arztbrief-Entwurf, Dienstübergabe) sind intern. role grenzt optional auf eine Person („Frau M.“) oder
 * einen Bereich ein; bei einer Person entfernt [ground] Sätze und Abschnitte über andere Klienten
 * ([personFilter], Mitarbeitende ausgenommen). Pflegebericht und Arztbrief prüfen zusätzlich Medikamente,
 * Diagnosen und Mengen mit Einheit ([medicalProblems]). [toFachsystemText] und [fieldMap] machen daraus
 * Text ohne Markdown zum Einfügen in Pflege-, Praxis- oder Jugendhilfesoftware.
 *
 * Wortgleich mit pc/pkpc/versions.py (Prüfung: VersionsTest gegen versionen_paritaet.json).
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 */
object Versions {
    /** Dokumentationsentwürfe für Fachsysteme (intern; role = optionale Person oder Bereich). */
    val FACH_KINDS = listOf("pflegebericht", "hilfeplan", "arztbrief", "uebergabe_bericht")
    /** Besonders strenge Prüfung: keine Medikamente, Diagnosen oder Mengen mit Einheit, die nicht im Material stehen. */
    val STRICT_KINDS = listOf("pflegebericht", "arztbrief", "sis", "patientenbrief")
    /** Branchen-Fassungen ([Branchenarbeit]): mit Sprachmodell bzw. regelbasiert ohne Sprachmodell. */
    val BRANCH_LLM_KINDS = Branchenarbeit.LLM_KINDS
    val RULE_KINDS = Branchenarbeit.RULE_KINDS
    /** Intern, auf eine Person eingrenzbar (role = optionale Person oder Bereich), wie die Fachsystem-Entwürfe. */
    val PERSON_KINDS = FACH_KINDS + listOf("sis", "teilhabeplan", "verlaufsbericht", "patientenbrief")
    /** Für Leser außerhalb des Gremiums: sensible Begriffe werden anonymisiert. */
    val EXTERNAL_KINDS = listOf("mitgliederinfo")
    val KINDS = listOf("rolle", "kurzfassung", "email", "aktenvermerk", "leichte_sprache", "meine_aufgaben", "uebersetzung", GuestSummary.KIND) +
        FACH_KINDS + BRANCH_LLM_KINDS + RULE_KINDS

    /** ISO-Code → deutscher Name (Whisper kennt alle, Parakeet v3 die 25 europäischen). */
    val LANGUAGE_NAMES: Map<String, String> = linkedMapOf(
        "de" to "Deutsch", "en" to "Englisch", "fr" to "Französisch", "es" to "Spanisch", "it" to "Italienisch",
        "pt" to "Portugiesisch", "nl" to "Niederländisch", "pl" to "Polnisch", "cs" to "Tschechisch", "sk" to "Slowakisch",
        "sl" to "Slowenisch", "hr" to "Kroatisch", "sr" to "Serbisch", "bs" to "Bosnisch", "bg" to "Bulgarisch",
        "ro" to "Rumänisch", "hu" to "Ungarisch", "el" to "Griechisch", "da" to "Dänisch", "sv" to "Schwedisch",
        "no" to "Norwegisch", "fi" to "Finnisch", "et" to "Estnisch", "lv" to "Lettisch", "lt" to "Litauisch",
        "mt" to "Maltesisch", "ru" to "Russisch", "uk" to "Ukrainisch", "tr" to "Türkisch", "ar" to "Arabisch",
        "fa" to "Persisch", "ku" to "Kurdisch", "sq" to "Albanisch", "zh" to "Chinesisch", "ja" to "Japanisch",
        "ko" to "Koreanisch", "vi" to "Vietnamesisch", "hi" to "Hindi", "ur" to "Urdu", "he" to "Hebräisch",
        "id" to "Indonesisch", "ka" to "Georgisch", "kk" to "Kasachisch", "sw" to "Suaheli", "ne" to "Nepalesisch",
    )

    const val SYSTEM = "Du bist eine sorgfältige Redakteurin für Besprechungsprotokolle. Du schreibst ausschließlich auf " +
        "Grundlage des gegebenen Protokolls und Transkripts. Du erfindest keine Namen, Zahlen, Termine oder " +
        "Tatsachen. Was nicht im Material steht, lässt du weg."

    const val GROUND_RULE = "Wichtig: Verwende nur Namen, Zahlen, Termine und Tatsachen, die im Material stehen. Erfinde nichts " +
        "dazu. Keine Zeilennummern in eckigen Klammern. Gib nur den fertigen Text aus, ohne Vorbemerkung."

    const val EXTERNAL_RULE = "Datenschutz: Die Zielgruppe ist extern. Nenne keine Namen, Diagnosen oder sonstigen Angaben " +
        "anderer Klienten, Patienten oder Bewohner. Mit [anonym] gekennzeichnete Stellen bleiben anonym und " +
        "werden nicht erraten. Keine internen Personalangelegenheiten."

    const val ANON = "[anonym]"

    private val BASE_PROMPTS: Map<String, String> = mapOf(
        "rolle" to """Schreibe eine Fassung dieser Besprechung für folgende Zielgruppe: %s.
- Wähle aus, was für diese Zielgruppe wichtig ist, und lass weg, was sie nicht betrifft.
- Passe Ton und Fachsprache an die Zielgruppe an.
- Aufbau: ein kurzer Einleitungssatz, dann Abschnitte mit "## " als Überschrift und Stichpunkten mit "- ".
- Höchstens 250 Wörter.""",
        "kurzfassung" to """Fasse die Besprechung in genau 5 Sätzen zusammen: Anlass, wichtigste Ergebnisse, Beschlüsse, wichtigste Aufgaben mit Zuständigen und nächster Schritt.
- Fließtext ohne Überschrift und ohne Aufzählung.""",
        "email" to """Schreibe einen E-Mail-Entwurf an die Teilnehmenden mit den Ergebnissen der Besprechung.
- Erste Zeile: "Betreff: " und der Titel der Besprechung.
- Anrede an alle Teilnehmenden und ein Satz zum Anlass.
- Abschnitt "Beschlüsse:" mit Stichpunkten "- ".
- Abschnitt "Aufgaben:" mit Stichpunkten "- <Aufgabe> – <verantwortlich>, Frist: <Frist>".
- Offene Punkte nur, wenn es welche gibt.
- Kurzer Gruß am Ende ohne Namen.
- Sachlich und freundlich, höchstens 200 Wörter.""",
        "aktenvermerk" to """Schreibe einen förmlichen Aktenvermerk über die Besprechung.
- Erste Zeilen: "Aktenvermerk", "Datum: <Datum der Besprechung>", "Anwesend: <Teilnehmende>", "Betreff: <Titel>".
- Danach sachlicher Fließtext in der dritten Person und im Präteritum (z. B. „Es wurde berichtet, dass …“), nach Themen gegliedert.
- Beschlüsse und vereinbarte Aufgaben mit Zuständigen und Fristen am Ende ausdrücklich festhalten.
- Keine Wertungen und keine Vermutungen.""",
        "leichte_sprache" to """Schreibe eine Fassung der Besprechung in Leichter Sprache.
- Kurze Sätze. Jeder Satz hat nur eine Aussage.
- Einfache und bekannte Wörter. Ein schwieriges Wort oder Fachwort erklärst du direkt im nächsten Satz.
- Kein Passiv, kein Konjunktiv, keine Abkürzungen, keine Fremdwörter ohne Erklärung.
- Sprich die Leserin oder den Leser mit „Sie“ an. Zahlen als Ziffern.
- Jeder Satz steht in einer eigenen Zeile.
- Abschnitte mit "## " als Überschrift: "Worum ging es?", "Was wurde beschlossen?", "Wer macht was bis wann?".""",
        "pflegebericht" to """Schreibe einen Pflegebericht (Verlaufsbericht) für die Pflegedokumentation.
- Erste Zeile: "Datum: <Datum der Besprechung>".
- Sachlich, objektiv und beschreibend: Befinden, Beobachtungen, durchgeführte und vereinbarte Maßnahmen. Keine Wertungen, keine Vermutungen.
- Betrifft die Besprechung mehrere Klienten, Bewohner oder Patienten, schreibe für jede Person einen eigenen Abschnitt mit "## <Name>" als Überschrift.
- Gliedere nach den Themenfeldern des Strukturmodells (SIS), z. B. "Kognitive und kommunikative Fähigkeiten", "Mobilität und Beweglichkeit", "Selbstversorgung", nur wenn das Material dazu etwas enthält. Sonst Stichpunkte mit "- " ohne diese Gliederung.
- Keine Diagnosen, die nicht ausdrücklich im Material stehen.
- Höchstens 250 Wörter.""",
        "hilfeplan" to """Schreibe eine Fortschreibung des Hilfeplans nach § 36 SGB VIII.
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Ausgangslage", "Ziele", "Vereinbarte Hilfen", "Zuständigkeiten", "Nächster Termin".
- Unter jeder Überschrift Stichpunkte mit "- ".
- Ziele nur so konkret, messbar und terminiert, wie sie im Material stehen. Nichts ergänzen.
- Zuständigkeiten: wer was bis wann übernimmt, wie besprochen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Höchstens 300 Wörter.""",
        "arztbrief" to """Schreibe den Entwurf eines Arztbriefs bzw. Befundberichts.
- Erste Zeile: "Entwurf – ärztlich zu prüfen".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Anlass", "Anamnese und Verlauf", "Befunde", "Beurteilung", "Procedere".
- Anamnese, Verlauf und Befunde nur so, wie sie im Material genannt werden.
- "Beurteilung" nur, wenn im Material eine ärztliche Einschätzung genannt wird.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Sachlich, ohne Wertungen. Höchstens 300 Wörter.""",
        "uebergabe_bericht" to """Schreibe einen Bericht für die Schicht- bzw. Dienstübergabe.
- Für jede Person oder jeden Bereich ein Abschnitt mit "## <Name oder Bereich>" als Überschrift.
- Darunter Stichpunkte mit "- ": Besonderheiten (Befinden, Ereignisse, Änderungen) und offene Aufgaben mit Zuständigen und Zeitpunkt.
- Aufgaben ohne Person oder Bereich am Ende unter "## Offene Aufgaben", nur wenn es welche gibt.
- Knapp und stichwortartig. Höchstens 250 Wörter.""",
    )

    /** Prompts der Branchen-Fassungen (wortgleich mit pc/pkpc/versions.py BRANCH_PROMPTS). */
    val BRANCH_PROMPTS: Map<String, String> = linkedMapOf(
        "sis" to """Strukturiere die Informationen für die Strukturierte Informationssammlung (SIS) und einen Maßnahmenplan.
- Betrifft die Besprechung mehrere Personen, schreibe für jede Person einen eigenen Teil mit "# <Name>" als Überschrift.
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge, jeweils nur, wenn das Material dazu etwas enthält: "Sicht der pflegebedürftigen Person", "1. Kognitive und kommunikative Fähigkeiten", "2. Mobilität und Beweglichkeit", "3. Krankheitsbezogene Anforderungen und Belastungen", "4. Selbstversorgung", "5. Leben in sozialen Beziehungen", "6. Haushaltsführung bzw. Wohnen und Häuslichkeit".
- Unter jeder Überschrift Stichpunkte mit "- ": Beobachtungen, Ressourcen und Unterstützungsbedarf, wie besprochen.
- Danach "## Hinweise für die Risikomatrix": Stichpunkte zu Dekubitus, Sturz, Inkontinenz, Schmerz, Ernährung nur, wenn das Material dazu etwas sagt. Keine eigene Risikoeinschätzung.
- Zum Schluss "## Maßnahmenplan": Stichpunkte "- <Maßnahme> – <wann bzw. wie oft> – <wer>" nur so, wie es besprochen wurde.
- Keine Diagnosen, Medikamente oder Werte, die nicht im Material stehen. Höchstens 350 Wörter.""",
        "teilhabeplan" to """Schreibe einen Entwurf für den Teilhabe- bzw. Gesamtplan nach ICF (bio-psycho-soziales Modell).
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Wünsche und Ziele der leistungsberechtigten Person", "Gesundheitsproblem und Körperfunktionen", "Aktivitäten und Teilhabe", "Umweltfaktoren", "Personbezogene Faktoren", "Ziele", "Maßnahmen und Leistungen", "Zuständigkeiten und Überprüfung".
- Unter "Aktivitäten und Teilhabe" Stichpunkte nach den ICF-Lebensbereichen, nur wenn besprochen: Lernen und Wissensanwendung; Allgemeine Aufgaben und Anforderungen; Kommunikation; Mobilität; Selbstversorgung; Häusliches Leben; Interpersonelle Interaktionen und Beziehungen; Bedeutende Lebensbereiche (Bildung, Arbeit); Gemeinschafts-, soziales und staatsbürgerliches Leben. Format: "- <Lebensbereich>: <Inhalt>".
- Unter "Umweltfaktoren" Förderfaktoren und Barrieren getrennt benennen, wie besprochen.
- Ziele nur so konkret, messbar und terminiert, wie sie im Material stehen. Nichts ergänzen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Keine ICF-Kodes erfinden. Höchstens 350 Wörter.""",
        "verlaufsbericht" to """Schreibe einen Entwurf für einen Entwicklungs- bzw. Verlaufsbericht an den Kostenträger.
- Erste Zeile: "Berichtszeitraum: bis <Datum der Besprechung>".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Anlass und Auftrag", "Entwicklung seit dem letzten Bericht", "Stand der Ziele", "Erbrachte Hilfen", "Einschätzung und weiterer Bedarf", "Vorschlag zum weiteren Vorgehen".
- Unter "Stand der Ziele" je Ziel ein Stichpunkt: "- <Ziel>: erreicht, teilweise erreicht oder nicht erreicht – <Begründung>", nur wie besprochen.
- Sachlich, beschreibend und nachprüfbar. Keine Wertungen und keine Angaben über andere Personen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Höchstens 350 Wörter.""",
        "stellungnahme" to """Schreibe den Entwurf einer Stellungnahme der Mitarbeitervertretung bzw. des Betriebsrats an den Arbeitgeber bzw. die Dienststellenleitung.
- Erste Zeile: "Betreff: Stellungnahme zu <Maßnahme>".
- Dann: Bezug auf die Unterrichtung oder den Antrag, das Ergebnis der Beratung (Zustimmung, Zustimmungsverweigerung, Bedenken oder Einwendungen), wie im Gremium beschlossen, mit Abstimmungsergebnis, falls genannt.
- Gründe als Stichpunkte mit "- ", nur die im Gremium genannten. Keine Paragrafen nennen, die nicht im Material stehen.
- Bitten oder Forderungen an den Arbeitgeber, wenn besprochen.
- Wurde nichts beschlossen, schreibe nach dem Betreff den Satz "Ein Beschluss des Gremiums liegt laut Protokoll noch nicht vor." und fasse nur die Beratungspunkte zusammen.
- Sachlich und förmlich, ohne Gruß und ohne Unterschrift. Höchstens 250 Wörter.""",
        "patientenbrief" to """Schreibe einen Patientenbrief in einfacher Sprache für die Patientin bzw. den Patienten.
- Anrede mit "Sie".
- Abschnitte mit "## " als Überschrift: "Warum waren Sie bei uns?", "Was wurde festgestellt?", "Was wurde besprochen?", "Was sollen Sie jetzt tun?", "Wann kommen Sie wieder?".
- Kurze Sätze, jeder Satz mit einer Aussage. Fachwörter direkt in einfachen Worten erklären.
- Medikamente, Dosierungen, Diagnosen und Werte nur, wenn sie wörtlich im Material stehen.
- Steht zu einem Abschnitt nichts im Material, lass ihn weg.
- Höchstens 300 Wörter.""",
        "mandantenmemo" to """Schreibe eine Gesprächsnotiz mit Mandantenmemo zur internen Akte.
- Erste Zeilen: "Gesprächsnotiz", "Datum: <Datum der Besprechung>", "Teilnehmende: <Teilnehmende>".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Sachverhalt", "Anliegen und Ziel der Mandantschaft", "Rechtliche Fragen", "Besprochenes Vorgehen", "Fristen und Termine", "Fehlende Unterlagen und Aufgaben".
- Unter "Rechtliche Fragen" nur die im Gespräch genannten Fragen und Einschätzungen, keine eigene rechtliche Bewertung und keine Paragrafen, die nicht im Material stehen.
- Unter "Fristen und Termine" jede genannte Frist mit Datum bzw. Auslöser, wie besprochen.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Sachlich, Stichpunkte mit "- ". Höchstens 350 Wörter.""",
        "anhoerung" to """Schreibe ein Anhörungsprotokoll (Niederschrift über die Anhörung eines Beteiligten).
- Erste Zeilen: "Niederschrift über die Anhörung", "Datum: <Datum der Besprechung>", "Anwesend: <Teilnehmende>", "Gegenstand: <Titel>".
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Belehrung und Hinweise", "Erklärungen des Beteiligten", "Vorgelegte Unterlagen", "Weiteres Vorgehen".
- Unter "Erklärungen des Beteiligten" die Aussagen sachlich in indirekter Rede, ohne Wertung, in der Reihenfolge des Gesprächs.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Am Ende die Zeile "Die Niederschrift wurde nicht vorgelesen und nicht genehmigt." Höchstens 350 Wörter.""",
        "bescheid_bausteine" to """Schreibe Textbausteine als Vorlage für einen Bescheid.
- Abschnitte mit "## " als Überschrift in dieser Reihenfolge: "Sachverhalt", "Vorbringen des Beteiligten", "Entscheidungserhebliche Punkte", "Offene Prüfungen".
- "Sachverhalt" in ganzen Sätzen im Präteritum, nur mit Tatsachen aus dem Material.
- "Entscheidungserhebliche Punkte" als Stichpunkte mit "- ", nur wie besprochen. Keine Rechtsgrundlagen, Beträge oder Fristen, die nicht im Material stehen.
- Keine Entscheidung und keine Rechtsbehelfsbelehrung formulieren.
- Steht zu einem Abschnitt nichts im Material, schreibe darunter "- keine Angaben".
- Höchstens 350 Wörter.""",
        "mitgliederinfo" to """Schreibe eine kurze Information an die Vereinsmitglieder über die Ergebnisse der Sitzung.
- Erste Zeile: "Betreff: " und der Titel der Sitzung.
- Freundliche Anrede an die Mitglieder und ein Satz zum Anlass.
- Abschnitt "Beschlüsse:" mit Stichpunkten "- ", mit Abstimmungsergebnis, falls genannt.
- Abschnitt "Termine:" nur, wenn Termine genannt wurden.
- Keine internen Personalangelegenheiten und keine Angaben über einzelne Mitglieder.
- Kurzer Gruß am Ende "Der Vorstand". Höchstens 200 Wörter.""",
        "fortbildungsnachweis" to """Schreibe einen Nachweis über die Teilnahme an einer internen Fortbildung bzw. Teamsitzung mit Fortbildungsanteil.
- Erste Zeilen: "Teilnahmenachweis", "Datum: <Datum der Besprechung>", "Thema: <Titel>", "Teilnehmende: <Teilnehmende>", "Leitung: <Leitung, wenn genannt, sonst keine Angaben>".
- Abschnitt "## Inhalte" mit Stichpunkten "- ": die fachlichen Inhalte, die vermittelt oder besprochen wurden.
- Abschnitt "## Ergebnisse für die Praxis" nur, wenn besprochen.
- Keine Bewertung der Teilnehmenden. Höchstens 200 Wörter.""",
    )

    val PROMPTS: Map<String, String> get() = ALL_PROMPTS
    private val ALL_PROMPTS: Map<String, String> by lazy { BASE_PROMPTS + BRANCH_PROMPTS }

    /** Fachsystem-Entwürfe, auf eine Person oder einen Bereich eingegrenzt (%s = role). */
    const val FILTER_RULE = "Eingrenzung: Schreibe nur über %s. Lass alles weg, was andere Klienten, Bewohner oder Patienten " +
        "betrifft, und nenne deren Namen nicht. Mitarbeitende nur, soweit sie dafür zuständig sind."

    const val MEDICAL_RULE = "Besonders streng: Nenne kein Medikament, keine Dosierung, keine Diagnose und keinen Messwert, die " +
        "nicht wörtlich im Material stehen."

    const val FACH_RULE = "Interner Dokumentationsentwurf für das Fachsystem: wird vor der Übernahme fachlich geprüft."

    const val ARZTBRIEF_MARK = "Entwurf – ärztlich zu prüfen"

    /** Prüfvermerk am Anfang je Art ([finish]). */
    val DRAFT_MARKS = mapOf("arztbrief" to ARZTBRIEF_MARK, "patientenbrief" to ARZTBRIEF_MARK,
        "bescheid_bausteine" to "Entwurf – vor Erlass rechtlich zu prüfen",
        "stellungnahme" to "Entwurf – vom Gremium zu beschließen")

    val ROLE_HINTS: Map<String, String> = mapOf(
        "leitung" to "Schwerpunkt: Entscheidungen, Risiken, Ressourcen und Fristen sowie alles, was die Leitung entscheiden oder freigeben muss.",
        "team" to "Schwerpunkt: was sich für die tägliche Arbeit ändert, Absprachen und wer was bis wann erledigt.",
        "angehörige" to "Schwerpunkt: was für die betroffene Person vereinbart wurde und was als Nächstes passiert. Verständlich, ohne Fachsprache, wertschätzend. Keine internen Abläufe.",
        "kostenträger" to "Schwerpunkt: Bedarf, vereinbarte Hilfen und Maßnahmen mit Umfang, Ziele, Zeitraum und nächste Überprüfung. Sachlich und nachprüfbar.",
    )
    private val ROLE_ALIASES = mapOf(
        "leitung" to "leitung", "geschäftsführung" to "leitung", "vorstand" to "leitung", "bereichsleitung" to "leitung",
        "team" to "team", "mitarbeitende" to "team", "kollegium" to "team",
        "angehörige" to "angehörige", "angehoerige" to "angehörige", "familie" to "angehörige", "eltern" to "angehörige",
        "kostenträger" to "kostenträger", "kostentraeger" to "kostenträger",
    )
    /** Zielgruppen außerhalb der Einrichtung: sensible Begriffe anderer Personen werden anonymisiert. */
    val EXTERNAL = setOf("angehörige", "angehoerige", "familie", "eltern", "kostenträger", "kostentraeger", "extern", "externe",
        "klient", "klientin", "klienten", "betreuer", "betreuerin", "jugendamt", "gericht", "krankenkasse")

    val MAX_TOKENS = mapOf("rolle" to 700, "kurzfassung" to 350, "email" to 700, "aktenvermerk" to 900, "leichte_sprache" to 900,
        "pflegebericht" to 800, "hilfeplan" to 900, "arztbrief" to 900, "uebergabe_bericht" to 800,
        "sis" to 1000, "teilhabeplan" to 1000, "verlaufsbericht" to 1000, "stellungnahme" to 700, "patientenbrief" to 900,
        "mandantenmemo" to 1000, "anhoerung" to 1000, "bescheid_bausteine" to 1000, "mitgliederinfo" to 600,
        "fortbildungsnachweis" to 600)

    const val TRANSLATE_SYSTEM = "Du bist ein professioneller Übersetzer für Besprechungsprotokolle. Du übersetzt genau und " +
        "vollständig und fügst nichts hinzu."

    const val TRANSLATE_PROMPT = """Übersetze jede Zeile. Ausgangssprache: %s. Zielsprache: %s.
- Jede Zeile beginnt mit einer Kennung wie "T1.2:". Gib jede Kennung genau einmal und unverändert zurück, danach die Übersetzung, eine Zeile je Kennung.
- Namen von Personen, Orten und Einrichtungen, Zahlen, Datumsangaben und Abkürzungen unverändert übernehmen.
- Nichts hinzufügen, nichts weglassen, keine Erklärungen.

Zeilen:
%s"""

    /** Überschriften der Übersetzung (werden mitübersetzt). */
    val HEADINGS = listOf("H0" to "Protokoll", "H1" to "Zusammenfassung", "H2" to "Besprochene Themen", "H3" to "Beschlüsse",
        "H4" to "Offene Punkte", "H5" to "Aufgaben", "H6" to "Verantwortlich", "H7" to "Frist", "H8" to "offen")

    const val TRANSLATE_BATCH_CHARS = 2500

    data class Request(val kind: String, val role: String = "", val lang: String = "")

    // ------------------------------------------------------------------ Anfragen

    /** settings.versions aus dem Paket: [{kind, role, lang}]; Ungültiges und Doppeltes fällt weg. */
    fun requestsFromJson(items: JSONArray?, meetingLang: String = "de"): List<Request> {
        val out = mutableListOf<Request>()
        val seen = mutableSetOf<Triple<String, String, String>>()
        if (items == null) return out
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            var r = Request(o.optString("kind").trim(), o.optString("role").trim().take(80), o.optString("lang").trim().lowercase())
            if (r.kind !in KINDS) continue
            if ((r.kind == "rolle" || r.kind == "meine_aufgaben") && r.role.isEmpty()) continue
            if (r.kind == "uebersetzung" && (r.lang !in LANGUAGE_NAMES || r.lang == baseLang(meetingLang))) continue
            // Kurzfassung für Gäste: Sprache der Gäste, die das Modell schreibt (auch die Besprechungssprache)
            if (r.kind == GuestSummary.KIND && !GuestSummary.offered(r.lang)) continue
            if (r.lang.isNotEmpty() && r.lang !in LANGUAGE_NAMES) r = r.copy(lang = "")
            val key = versionKey(r.kind, r.role, r.lang.ifEmpty { baseLang(meetingLang) })
            if (seen.add(key)) out += r
        }
        return out
    }

    fun requestToJson(r: Request): JSONObject = JSONObject().put("kind", r.kind).put("role", r.role).put("lang", r.lang)

    fun requestsToJson(rs: List<Request>): JSONArray = JSONArray().also { a -> rs.forEach { a.put(requestToJson(it)) } }

    fun versionKey(kind: String, role: String, lang: String) = Triple(kind, role.trim().lowercase(), lang)

    /** Neue Fassungen ersetzen ältere gleicher Art, Zielgruppe und Sprache. */
    fun merge(existing: List<MeetingVersion>, new: List<MeetingVersion>): List<MeetingVersion> {
        val keys = new.map { versionKey(it.kind, it.role, it.lang) }.toSet()
        return existing.filter { versionKey(it.kind, it.role, it.lang) !in keys } + new
    }

    fun baseLang(lang: String): String = if (lang in LANGUAGE_NAMES) lang else "de"

    fun languageName(code: String): String = LANGUAGE_NAMES[code] ?: code

    /** Bezeichnung für Oberfläche und Export. */
    fun label(v: MeetingVersion): String = when (v.kind) {
        in FACH_LABELS -> FACH_LABELS.getValue(v.kind) + if (v.role.isNotBlank()) " für ${v.role.trim()}" else ""
        "fristen" -> BRANCH_LABELS.getValue(v.kind) + Branchenarbeit.normalizeLaw(v.role).let { if (it.isNotEmpty()) " ($it)" else "" }
        "beschlusspruefung" -> BRANCH_LABELS.getValue(v.kind)
        in BRANCH_LABELS -> BRANCH_LABELS.getValue(v.kind) + if (v.role.isNotBlank()) " für ${v.role.trim()}" else ""
        "rolle" -> "Fassung für ${v.role}"
        "kurzfassung" -> "Kurzfassung"
        "email" -> "E-Mail-Entwurf"
        "aktenvermerk" -> "Aktenvermerk"
        "leichte_sprache" -> "Leichte Sprache"
        "meine_aufgaben" -> "Aufgaben von ${v.role}"
        "uebersetzung" -> languageName(v.lang)
        GuestSummary.KIND -> "Kurzfassung auf ${languageName(v.lang)}"
        else -> v.kind
    }

    val FACH_LABELS = mapOf("pflegebericht" to "Pflegebericht", "hilfeplan" to "Hilfeplan-Fortschreibung",
        "arztbrief" to "Arztbrief-Entwurf", "uebergabe_bericht" to "Dienstübergabe")

    val BRANCH_LABELS = mapOf("sis" to "SIS und Maßnahmenplan", "teilhabeplan" to "Teilhabeplan (ICF)",
        "verlaufsbericht" to "Verlaufsbericht", "stellungnahme" to "Stellungnahme an den Arbeitgeber",
        "patientenbrief" to "Patientenbrief", "mandantenmemo" to "Mandantenmemo", "anhoerung" to "Anhörungsprotokoll",
        "bescheid_bausteine" to "Bescheid-Bausteine", "mitgliederinfo" to "Mitgliederinfo",
        "fortbildungsnachweis" to "Fortbildungsnachweis", "fristen" to "Fristen", "risikohinweise" to "Risikohinweise",
        "icd_vorschlaege" to "ICD-10-Vorschläge", "beschlusspruefung" to "Beschlussprüfung")

    // ------------------------------------------------------------------ Material

    /** „Montag, 23.11.2026“ (wie das Datum im Protokoll-Prompt). */
    fun dateText(epochMs: Long, tz: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("EEEE, dd.MM.yyyy", Locale.GERMANY).apply { timeZone = tz }.format(Date(epochMs))

    fun participants(m: Meeting): List<String> {
        val ids = m.segments.map { it.speakerId }.distinct()
        val names = ids.map { m.speakerName(it) }.ifEmpty { m.speakers.map { it.name } }
        return names.filter { it.isNotBlank() }.distinct()
    }

    private val LETTERS = Regex("\\p{L}+")

    private fun wordsLower(s: String): List<String> = LETTERS.findAll(s.lowercase()).map { it.value }.toList()

    fun isExternal(role: String): Boolean = wordsLower(role).any { it in EXTERNAL }

    fun roleHint(role: String): String? {
        for (w in wordsLower(role)) ROLE_ALIASES[w]?.let { return ROLE_HINTS[it] }
        return null
    }

    /** Sensible Begriffe, die für eine externe Zielgruppe anonymisiert werden (nicht die in der Rolle genannten). */
    fun redactTerms(m: Meeting, role: String): List<String> {
        val roleL = role.lowercase()
        return m.sensitiveTerms.map { it.trim() }.filter { it.length >= 2 && it.lowercase() !in roleL }
            .distinct().sortedWith(compareBy<String>({ -it.length }, { it }))
    }

    fun redact(text: String, terms: List<String>): String {
        var t = text
        for (term in terms) t = Regex(Regex.escape(term), RegexOption.IGNORE_CASE).replace(t, Regex.escapeReplacement(ANON))
        return t
    }

    private fun ref(r: Int) = if (r >= 0) " [$r]" else ""

    /** Kopf und Protokoll mit Quellenangaben (ohne Transkript). */
    fun protocolText(m: Meeting, date: String): String {
        val s = m.summary
        val out = mutableListOf("Besprechung: ${m.title}", "Datum: $date",
            "Teilnehmende: ${participants(m).joinToString(", ").ifEmpty { "–" }}", "", "Protokoll:")
        if (s.overview.isNotBlank()) out += "Zusammenfassung: ${s.overview.trim()}"
        for (t in s.topics) {
            out += "Thema: ${t.title}"
            t.points.forEachIndexed { j, p -> if (p.isNotBlank()) out += "- $p${ref(t.refs.getOrElse(j) { -1 })}" }
        }
        if (s.decisions.isNotEmpty()) {
            out += "Beschlüsse:"
            s.decisions.forEachIndexed { j, d -> out += "- $d${ref(s.decisionRefs.getOrElse(j) { -1 })}" }
        }
        if (s.openPoints.isNotEmpty()) {
            out += "Offene Punkte:"
            s.openPoints.forEachIndexed { j, d -> out += "- $d${ref(s.openPointRefs.getOrElse(j) { -1 })}" }
        }
        if (m.tasks.isNotEmpty()) {
            out += "Aufgaben:"
            m.tasks.forEach { t ->
                out += "- ${t.text} (verantwortlich: ${t.owner}, Frist: ${t.due}${if (t.done) ", erledigt" else ""})${ref(t.ref)}"
            }
        }
        return out.joinToString("\n")
    }

    /** Transkript mit Zeilennummern, an Zeilengrenzen auf [maxChars] gekürzt; leer bei [maxChars] <= 0. */
    fun transcriptText(m: Meeting, maxChars: Int): String {
        if (maxChars <= 0 || m.segments.isEmpty()) return ""
        val lines = mutableListOf<String>()
        var used = 0
        for ((i, g) in m.segments.withIndex()) {
            val line = "[$i] ${m.speakerName(g.speakerId)}: ${g.text}"
            if (used + line.length + 1 > maxChars) {
                lines += "[…]"
                break
            }
            lines += line
            used += line.length + 1
        }
        return "Transkript (Zeilennummer, Sprecher: Text):\n" + lines.joinToString("\n")
    }

    /** Zeichen fürs Transkript (rund 3 Zeichen je Token); 0 = Transkript weglassen. */
    fun transcriptBudget(contextSize: Int, maxTokens: Int, baseChars: Int): Int {
        val chars = minOf(60000, (contextSize - maxTokens - 700) * 3 - baseChars)
        return if (chars >= 500) chars else 0
    }

    fun material(m: Meeting, date: String, contextSize: Int, maxTokens: Int, terms: List<String>): String {
        val base = protocolText(m, date)
        val tr = transcriptText(m, transcriptBudget(contextSize, maxTokens, base.length))
        val text = base + if (tr.isNotEmpty()) "\n\n" + tr else ""
        return if (terms.isNotEmpty()) redact(text, terms) else text
    }

    /** (Material, Anweisungen) einer Fassung. Das Material steht vorn: gleicher Anfang für alle Fassungen. */
    fun promptParts(m: Meeting, kind: String, role: String, lang: String, date: String, contextSize: Int): Pair<String, String> {
        val external = isExternalFor(kind, role)
        val terms = if (external) redactTerms(m, role) else emptyList()
        val head = material(m, date, contextSize, MAX_TOKENS.getValue(kind), terms)
        val rules = mutableListOf(if (kind == "rolle") PROMPTS.getValue(kind).replace("%s", role) else PROMPTS.getValue(kind))
        if (kind == "rolle") roleHint(role)?.let { rules += it }
        if (external) rules += EXTERNAL_RULE
        if (kind in PERSON_KINDS) {
            if (role.isNotBlank()) rules += FILTER_RULE.replace("%s", role.trim())
            if (kind in STRICT_KINDS) rules += MEDICAL_RULE
            rules += FACH_RULE
        }
        rules += "Schreibe den Text auf ${languageName(lang)}."
        rules += GROUND_RULE
        return head to rules.joinToString("\n")
    }

    /** Externe Zielgruppe? Fachsystem-Entwürfe sind intern (role ist dort eine Person oder ein Bereich). */
    fun isExternalFor(kind: String, role: String): Boolean = kind in EXTERNAL_KINDS || (kind !in PERSON_KINDS && isExternal(role))

    /** (System, Nutzer) für eine Fassung (nicht für meine_aufgaben und uebersetzung). */
    fun buildPrompt(m: Meeting, kind: String, role: String, lang: String, date: String, contextSize: Int): Pair<String, String> {
        val (head, rules) = promptParts(m, kind, role, lang, date, contextSize)
        return SYSTEM to head + "\n\n" + rules
    }

    // ------------------------------------------------------------------ Belegprüfung

    /** Großgeschriebene Satzanfänge, die nie zu einem Personennamen gehören. */
    val STARTERS = setOf("die", "der", "das", "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "alle", "auch",
        "am", "im", "in", "ab", "bis", "bei", "für", "mit", "nach", "von", "vor", "zur", "zum", "zu", "es", "er",
        "sie", "wir", "ich", "ihr", "man", "dies", "diese", "dieser", "dieses", "jede", "jeder", "jedes", "neue",
        "neuer", "neues", "nächste", "nächster", "wichtig", "wichtige", "weitere", "liebe", "lieber", "hallo",
        "guten", "viele", "beste", "the", "a", "an", "this", "these", "all", "our", "we", "it", "on", "at",
        "for", "from", "by", "next", "new", "dear")
    private val TITLE_NAME = Regex("(?<!\\p{L})(?:Frau|Herrn?|Mrs?\\.?|Ms\\.?|Dr\\.|Prof\\.)\\s+(?:Dr\\.\\s+)?([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)")
    private val CAP_PAIR = Regex("(?<![^\\s(„\"'])([A-ZÄÖÜ][a-zäöüß]+)\\s+([A-ZÄÖÜ][a-zäöüß]+)(?!\\p{L})")
    private val NUMBER = Regex("[0-9]+")
    /** Satzende, aber nicht nach Ordnungszahlen („15. Januar“) und Abkürzungen („z. B.“, „Dr.“). */
    private val SENTENCE = Regex("(?<=[.!?])(?<![0-9]\\.)(?<!\\s\\p{L}\\.)(?<!Dr\\.)(?<!Nr\\.)(?<!Prof\\.)(?<!bzw\\.)(?<!ca\\.)" +
        "(?<!vgl\\.)(?<!Mr\\.)(?<!Ms\\.)(?<!Mrs\\.)(?<!Tbl\\.)(?<!Hr\\.)(?<!Fr\\.)\\s+")
    private val LIST_MARK = Regex("^\\s*(?:#{1,6}\\s+|[-*•]\\s+|[0-9]{1,2}[.)]\\s+)")
    private val REF_OUT = Regex("\\s*\\[[0-9]{1,5}(?:\\s*[,;–-]\\s*[0-9]{1,5})*]")
    private val ALNUM = Regex("[\\p{L}\\p{N}]+")

    class SourceIndex(val words: Set<String>, val nums: Set<Long>)

    fun sourceIndex(source: String) = SourceIndex(
        ALNUM.findAll(source).map { it.value.lowercase() }.toSet(),
        NUMBER.findAll(source).map { it.value }.filter { it.length <= 9 }.map { it.toLong() }.toSet(),
    )

    private fun known(name: String, words: Set<String>): Boolean {
        val n = name.lowercase()
        return n in words || (n.endsWith("s") && n.dropLast(1) in words) || n.split("-").all { it in words }
    }

    /** Fremde Namen, Zahlen oder verbotene Begriffe in einem Satz (leer = in Ordnung). */
    fun sentenceProblems(sentence: String, idx: SourceIndex, forbidden: List<String>): List<String> {
        val out = mutableListOf<String>()
        for (mt in TITLE_NAME.findAll(sentence)) if (!known(mt.groupValues[1], idx.words)) out += mt.value
        val body = LIST_MARK.replaceFirst(sentence, "")
        for (mt in CAP_PAIR.findAll(body)) {
            val start = mt.range.first
            val initial = start == 0 || body.substring(0, start).trimEnd().endsWith(":")
            if (initial && mt.groupValues[1].lowercase() in STARTERS) continue   // Satzanfang mit Artikel usw.
            if (!known(mt.groupValues[1], idx.words) && !known(mt.groupValues[2], idx.words)) out += mt.value
        }
        for (n in NUMBER.findAll(body).map { it.value }) {
            if (n.length > 9 || (n.toLong() > 12 && n.toLong() !in idx.nums)) out += n
        }
        val low = sentence.lowercase()
        out += forbidden.filter { it.lowercase() in low }
        return out
    }

    data class Grounded(val text: String?, val dropped: List<String>)

    // ---- Medizinische Angaben (Pflegebericht, Arztbrief): nur, was im Material steht

    /**
     * Medikamente, Wirkstoffgruppen und Diagnosen. Unter 5 Zeichen: ganzes Wort; 5 Zeichen: Wortanfang;
     * ab 6 Zeichen: auch im zusammengesetzten Wort („Insulingabe“). Erlaubt, wenn der Begriff im Material steht.
     */
    val MEDICAL_TERMS = listOf(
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
    /** Wirkstoff- und Diagnose-Endungen (Wörter ab 7 Zeichen, die so nicht im Material stehen). */
    val MEDICAL_SUFFIXES = listOf("prazol", "olol", "pril", "sartan", "statin", "mycin", "cillin", "azepam", "oxacin", "cyclin",
        "dipin", "setron", "parin", "xaban", "gliptin", "semid", "thiazid", "itis")
    /** Zahl mit Einheit (auf kleingeschriebenem Text). */
    private val DOSE = Regex("(?<![0-9.,])([0-9]+(?:[.,][0-9]+)?)\\s*(mg/dl|mmol/l|mmhg|mg|µg|mcg|ml|i\\.\\s?e\\.|ie|einheiten|" +
        "kg|g|liter|l|tbl\\.?|tabletten|tablette|tropfen|hübe|hub|°c|%)(?!\\p{L})")
    private val UNIT_NORM = mapOf("i.e." to "ie", "i. e." to "ie", "einheiten" to "ie", "tbl." to "tbl", "tabletten" to "tbl",
        "tablette" to "tbl", "hübe" to "hub", "liter" to "l")

    private fun doseKey(mt: MatchResult): Pair<String, String> {
        val unit = mt.groupValues[2]
        return mt.groupValues[1].replace(",", ".") to (UNIT_NORM[unit] ?: unit)
    }

    class MedicalIndex(val low: String, val doses: Set<Pair<String, String>>)

    fun medicalIndex(source: String): MedicalIndex {
        val low = source.lowercase()
        return MedicalIndex(low, DOSE.findAll(low).map { doseKey(it) }.toSet())
    }

    private fun medicalTerm(word: String): String? = MEDICAL_TERMS.firstOrNull { t ->
        (t.length < 5 && word == t) || (t.length == 5 && word.startsWith(t)) || (t.length > 5 && t in word)
    }

    /** Medikamente, Diagnosen und Mengen mit Einheit, die nicht im Material stehen. */
    fun medicalProblems(sentence: String, words: Set<String>, med: MedicalIndex): List<String> {
        val low = sentence.lowercase()
        val out = DOSE.findAll(low).filter { doseKey(it) !in med.doses }.map { it.value }.toMutableList()
        for (w in LETTERS.findAll(low).map { it.value }) {
            val t = medicalTerm(w)
            if (t != null) {
                if (t !in med.low) out += w
            } else if (w.length >= 7 && MEDICAL_SUFFIXES.any { w.endsWith(it) } && w !in words) {
                out += w
            }
        }
        return out
    }

    // ---- Eingrenzung auf eine Person: keine Angaben über andere Klienten

    val CLIENT_TITLES = setOf("frau", "herr", "herrn", "fr", "hr")
    /** „Frau Kaiser“, „Herrn Yilmaz“, „Fr. M.“ (Anrede für Klienten; Dr./Prof. gelten als Fachleute). */
    private val CLIENT_NAME = Regex("(?<!\\p{L})(?:Frau|Herrn?|Fr\\.|Hr\\.)\\s+([A-ZÄÖÜ](?:[a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?|\\.))")

    /** [allowed]: Namensteile der Person aus role und der Mitarbeitenden; [others]: sensible Begriffe anderer Personen. */
    data class PersonFilter(val allowed: Set<String>, val others: List<String>)

    private fun roleTokens(role: String) = wordsLower(role).filter { it !in TITLES && it !in CLIENT_TITLES }.toSet()

    /** Namensteile der Mitarbeitenden: Sprecher und Zuständige (ohne „alle“). */
    fun staffTokens(m: Meeting): Set<String> {
        val names = participants(m) + m.speakers.map { it.name } + m.tasks.map { it.owner }
        return names.flatMap { wordsLower(it) }
            .filter { it.length >= 2 && it !in TITLES && it !in CLIENT_TITLES && it !in COMMON_OWNERS }.toSet()
    }

    /** Sensible Begriffe, die Personen bezeichnen: mit Anrede („Frau …“) oder im Material mit Anrede genannt. */
    fun personTerms(m: Meeting, source: String): List<String> {
        val titled = CLIENT_NAME.findAll(source).map { it.groupValues[1].trimEnd('.').lowercase() }.toSet()
        return m.sensitiveTerms.map { it.trim() }.filter { t ->
            val ws = wordsLower(t)
            t.length >= 2 && ws.isNotEmpty() && (ws[0] in CLIENT_TITLES || ws.any { it in titled })
        }.distinct().sortedWith(compareBy<String>({ -it.length }, { it }))
    }

    /** Filter für einen Entwurf über eine Person; null bei leerer role oder einem Bereich („Wohnbereich 2“). */
    fun personFilter(m: Meeting, role: String, source: String): PersonFilter? {
        if (role.isBlank()) return null
        val mine = roleTokens(role)
        val terms = personTerms(m, source)
        val termTokens = terms.flatMap { wordsLower(it) }.filter { it !in CLIENT_TITLES }.toSet()
        if (wordsLower(role).none { it in CLIENT_TITLES } && mine.intersect(termTokens).isEmpty()) return null
        val allowed = mine + staffTokens(m)
        val roleL = role.lowercase()
        val others = terms.filter { t ->
            t.lowercase() !in roleL && wordsLower(t).filter { it !in CLIENT_TITLES }.none { it in allowed }
        }
        return PersonFilter(allowed, others)
    }

    private fun hasTerm(low: String, term: String): Boolean =
        Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(term) + "(?![\\p{L}\\p{N}])").containsMatchIn(low)

    /** Andere Personen in einem Satz (leer = in Ordnung). */
    fun personProblems(sentence: String, pf: PersonFilter): List<String> {
        val low = sentence.lowercase()
        val out = pf.others.filter { hasTerm(low, it.lowercase()) }.toMutableList()
        for (mt in CLIENT_NAME.findAll(sentence)) {
            val name = mt.groupValues[1]
            val ok = if (name.endsWith(".")) pf.allowed.any { it.startsWith(name[0].lowercase()) } else known(name, pf.allowed)
            if (!ok) out += mt.value
        }
        return out
    }

    /**
     * Entfernt Sätze mit Namen/Zahlen, die nicht im Material stehen. text == null: Fassung verwerfen.
     * [medical]: zusätzlich Medikamente, Diagnosen und Mengen mit Einheit prüfen (Pflegebericht, Arztbrief).
     * [persons]: Eingrenzung auf eine Person; Sätze und ganze Abschnitte („## Herr Y.“) über andere Personen
     * fallen weg, zählen aber nicht als Erfundenes.
     */
    fun ground(text: String, source: String, forbidden: List<String> = emptyList(), medical: Boolean = false,
               persons: PersonFilter? = null): Grounded {
        val idx = sourceIndex(source)
        val med = if (medical) medicalIndex(source) else null
        val kept = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        var total = 0
        var invented = 0
        var skip = false
        for (line in text.split("\n")) {
            if (line.isBlank()) {
                kept += ""
                continue
            }
            if (persons != null) {
                if (line.trimStart().startsWith("#")) skip = personProblems(line, persons).isNotEmpty()
                if (skip) {
                    dropped += line
                    continue
                }
            }
            val keep = mutableListOf<String>()
            for (p in line.split(SENTENCE)) {
                val bad = sentenceProblems(p, idx, forbidden) + (med?.let { medicalProblems(p, idx.words, it) } ?: emptyList())
                if (bad.isNotEmpty()) {
                    total++
                    invented++
                    dropped += p
                } else if (persons != null && personProblems(p, persons).isNotEmpty()) {
                    dropped += p
                } else {
                    total++
                    keep += p
                }
            }
            if (keep.isNotEmpty()) kept += keep.joinToString(" ")
        }
        val out = kept.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        return if (out.isEmpty() || invented * 2 > total) Grounded(null, dropped) else Grounded(out, dropped)
    }

    /** Nachbearbeitung je Art: Arztbrief-Entwurf beginnt immer mit dem Prüfvermerk. */
    fun finish(kind: String, text: String): String {
        val mark = DRAFT_MARKS[kind] ?: return text
        return if (text.startsWith(mark)) text else mark + "\n\n" + text
    }

    fun cleanOutput(raw: String): String {
        var t = Regex("(?s)<think>.*?</think>").replace(raw, "")
        t = Regex("(?m)^\\s*```[a-zA-Z]*\\s*$").replace(t, "")
        t = REF_OUT.replace(t, "")
        t = Regex("[ \\t]+\n").replace(t, "\n")
        return Regex("\n{3,}").replace(t, "\n\n").trim()
    }

    // ------------------------------------------------------------------ Meine Aufgaben (ohne Sprachmodell)

    private val TITLES = setOf("frau", "herr", "herrn", "dr", "prof", "mr", "mrs", "ms")
    val COMMON_OWNERS = setOf("alle", "team", "gemeinsam", "all", "everyone", "everybody")

    private fun nameTokens(s: String) = wordsLower(s).filter { it.length >= 3 && it !in TITLES }.toSet()

    fun ownerMatches(owner: String, person: String): Boolean {
        val a = nameTokens(owner)
        val b = nameTokens(person)
        return a.isNotEmpty() && b.isNotEmpty() && a.intersect(b).isNotEmpty()
    }

    fun myTasksText(m: Meeting, person: String, date: String): String {
        val mine = m.tasks.filter { ownerMatches(it.owner, person) }
        val common = m.tasks.filter { it.owner.trim().lowercase() in COMMON_OWNERS }
        fun line(t: TaskItem): String {
            val due = if (t.due.trim().lowercase() in setOf("", "offen")) "ohne Frist" else "Frist: ${t.due}"
            return "- ${t.text} – $due" + if (t.done) " (erledigt)" else ""
        }
        val out = mutableListOf("Aufgaben von $person aus der Besprechung „${m.title}“ vom $date:")
        out += mine.map { line(it) }.ifEmpty { listOf("Für $person wurden in dieser Besprechung keine Aufgaben vereinbart.") }
        if (common.isNotEmpty()) out += listOf("", "Gemeinsame Aufgaben:") + common.map { line(it) }
        return out.joinToString("\n")
    }

    // ------------------------------------------------------------------ Übersetzung

    private val WS = Regex("\\s+")

    private fun oneLine(s: String) = s.split(WS).filter { it.isNotEmpty() }.joinToString(" ")

    fun translationLines(m: Meeting): List<Pair<String, String>> {
        val s = m.summary
        val out = HEADINGS.toMutableList()
        out += "TITEL" to m.title.trim().ifEmpty { "Besprechung" }
        if (s.overview.isNotBlank()) out += "U" to s.overview.trim()
        s.topics.forEachIndexed { i, t ->
            out += "T${i + 1}" to t.title
            t.points.forEachIndexed { j, p -> out += "T${i + 1}.${j + 1}" to p }
        }
        s.decisions.forEachIndexed { i, d -> out += "B${i + 1}" to d }
        s.openPoints.forEachIndexed { i, d -> out += "O${i + 1}" to d }
        m.tasks.forEachIndexed { i, t -> out += "A${i + 1}" to t.text }
        return out.map { (k, v) -> k to oneLine(v) }
    }

    fun translationBatches(lines: List<Pair<String, String>>, maxChars: Int = TRANSLATE_BATCH_CHARS): List<List<Pair<String, String>>> {
        val batches = mutableListOf<List<Pair<String, String>>>()
        var cur = mutableListOf<Pair<String, String>>()
        var used = 0
        for ((k, v) in lines) {
            val n = k.length + v.length + 3
            if (cur.isNotEmpty() && used + n > maxChars) {
                batches += cur
                cur = mutableListOf()
                used = 0
            }
            cur += k to v
            used += n
        }
        if (cur.isNotEmpty()) batches += cur
        return batches
    }

    fun translatePrompt(batch: List<Pair<String, String>>, sourceLang: String, targetLang: String): Pair<String, String> {
        val text = batch.joinToString("\n") { (k, v) -> "$k: $v" }
        return TRANSLATE_SYSTEM to TRANSLATE_PROMPT.replaceFirst("%s", languageName(sourceLang))
            .replaceFirst("%s", languageName(targetLang)).replaceFirst("%s", text)
    }

    private val LINE_ID = Regex("^\\s*[*_]{0,2}\\s*([A-Z]+[0-9]*(?:\\.[0-9]+)?)\\s*[*_]{0,2}\\s*[:：]\\s*(.*)$")

    fun parseTranslation(raw: String, expected: List<String>): Map<String, String> {
        val want = expected.toSet()
        val out = linkedMapOf<String, String>()
        for (line in raw.split("\n")) {
            val mt = LINE_ID.find(line) ?: continue
            val id = mt.groupValues[1]
            val text = mt.groupValues[2].trim()
            if (id in want && id !in out && text.isNotEmpty()) out[id] = text
        }
        return out
    }

    /** Übersetzte Zeile: keine neuen Namen mit Anrede, keine neuen Zahlen. */
    fun checkTranslatedLine(src: String, dst: String): Boolean {
        val idx = sourceIndex(src)
        if (TITLE_NAME.findAll(dst).any { !known(it.groupValues[1], idx.words) }) return false
        return NUMBER.findAll(dst).map { it.value }.filter { it.length <= 9 }.all { it.toLong() in idx.nums || it.toLong() <= 12 }
    }

    data class Translated(val summary: Summary, val tasks: List<TaskItem>, val text: String)

    /** Übersetztes Protokoll (Belege, Kennungen, Zuständige und Fristen unverändert) und Markdown-Text. */
    fun applyTranslation(m: Meeting, tr: Map<String, String>): Translated {
        fun t(k: String, default: String) = tr[k]?.ifEmpty { null } ?: default
        val s = m.summary
        val topics = s.topics.mapIndexed { i, tp ->
            Topic(t("T${i + 1}", tp.title), tp.points.mapIndexed { j, p -> t("T${i + 1}.${j + 1}", p) }, tp.refs.toList())
        }
        val summary = Summary(t("U", s.overview.trim()), topics, s.decisions.mapIndexed { i, d -> t("B${i + 1}", d) },
            s.openPoints.mapIndexed { i, d -> t("O${i + 1}", d) }, s.decisionRefs.toList(), s.openPointRefs.toList())
        val openWord = t("H8", "offen")
        fun keep(v: String) = if (v.trim().lowercase() == "offen") openWord else v
        val tasks = m.tasks.mapIndexed { i, x ->
            TaskItem(t("A${i + 1}", x.text), keep(x.owner), keep(x.due), x.done, id = x.id, ref = x.ref, doneNote = x.doneNote)
        }
        val md = mutableListOf("# ${t("H0", "Protokoll")}: ${t("TITEL", m.title.trim().ifEmpty { "Besprechung" })}", "")
        if (summary.overview.isNotEmpty()) md += listOf("## ${t("H1", "Zusammenfassung")}", "", summary.overview, "")
        if (topics.isNotEmpty()) {
            md += listOf("## ${t("H2", "Besprochene Themen")}", "")
            for (tp in topics) md += listOf("### ${tp.title}", "") + tp.points.filter { it.isNotBlank() }.map { "- $it" } + ""
        }
        if (summary.decisions.isNotEmpty()) {
            md += listOf("## ${t("H3", "Beschlüsse")}", "") + summary.decisions.mapIndexed { i, d -> "${i + 1}. $d" } + ""
        }
        if (summary.openPoints.isNotEmpty()) md += listOf("## ${t("H4", "Offene Punkte")}", "") + summary.openPoints.map { "- $it" } + ""
        if (tasks.isNotEmpty()) {
            md += listOf("## ${t("H5", "Aufgaben")}", "")
            md += tasks.map { x -> "- ${x.text} – ${t("H6", "Verantwortlich")}: ${x.owner}, ${t("H7", "Frist")}: ${x.due}" }
        }
        return Translated(summary, tasks, md.joinToString("\n").trim())
    }

    // ------------------------------------------------------------------ Erzeugen

    private fun newVersion(r: Request, lang: String, text: String, model: String, summary: Summary? = null,
                           tasks: List<TaskItem> = emptyList()) =
        MeetingVersion(UUID.randomUUID().toString(), r.kind, r.role, lang, text, System.currentTimeMillis(), model, summary, tasks)

    /** Eine Fassung erzeugen. null, wenn sie die Belegprüfung nicht besteht. */
    fun generate(m: Meeting, r: Request, model: TextModel, modelName: String = "", date: String = dateText(m.createdAt),
                 progress: LlmProgress? = null): MeetingVersion? {
        val lang = r.lang.ifEmpty { baseLang(m.lang.code) }
        if (r.kind == "meine_aufgaben") return newVersion(r, lang, myTasksText(m, r.role, date), "")
        if (r.kind == "uebersetzung") return translate(m, r, model, modelName, progress)
        if (r.kind == GuestSummary.KIND) return GuestSummary.generate(m, r.lang, model, modelName, date, progress)
        if (r.kind in RULE_KINDS) {
            val (text, tasks) = Branchenarbeit.generateText(m, r.kind, r.role)
            return newVersion(r, lang, text, "", tasks = tasks)
        }
        val (head, rules) = promptParts(m, r.kind, r.role, lang, date, model.contextSize)
        val user = head + "\n\n" + rules
        val source = head + "\n" + r.role
        val forbidden = if (isExternalFor(r.kind, r.role)) redactTerms(m, r.role) else emptyList()
        val persons = if (r.kind in PERSON_KINDS) personFilter(m, r.role, head) else null
        for (temp in listOf(0.2f, 0.0f)) {
            // Material vorn: das Handy rechnet es für mehrere Fassungen nur einmal vor
            val raw = model.completeCached(SYSTEM, user, MAX_TOKENS.getValue(r.kind), temp, null, progress, head)
            val g = ground(cleanOutput(raw), source, forbidden, r.kind in STRICT_KINDS, persons)
            if (g.text != null) return newVersion(r, lang, finish(r.kind, g.text), modelName)
        }
        return null
    }

    fun translate(m: Meeting, r: Request, model: TextModel, modelName: String = "", progress: LlmProgress? = null): MeetingVersion? {
        val lines = translationLines(m)
        val src = lines.toMap()
        val tr = mutableMapOf<String, String>()
        for (b in translationBatches(lines)) {
            val (system, user) = translatePrompt(b, baseLang(m.lang.code), r.lang)
            val chars = b.sumOf { it.second.length }
            val raw = model.complete(system, user, minOf(maxOf(256, model.contextSize / 2), chars / 2 + 300), 0.1f, null, progress)
            parseTranslation(raw, b.map { it.first }).forEach { (k, v) -> if (checkTranslatedLine(src.getValue(k), v)) tr[k] = v }
        }
        val headings = HEADINGS.map { it.first }.toSet()
        val content = lines.map { it.first }.filter { it !in headings }
        if (content.isNotEmpty() && content.count { it in tr } * 2 < content.size) return null
        val t = applyTranslation(m, tr)
        return newVersion(r, r.lang, t.text, modelName, t.summary, t.tasks)
    }

    /** Alle gewünschten Fassungen; eine fehlgeschlagene hält die anderen nicht auf. [progress] false = abbrechen. */
    fun generateAll(m: Meeting, reqs: List<Request>, model: TextModel, modelName: String = "",
                    date: String = dateText(m.createdAt), progress: (Float, String) -> Boolean = { _, _ -> true }): List<MeetingVersion> {
        val out = mutableListOf<MeetingVersion>()
        for ((i, r) in reqs.withIndex()) {
            val text = "Weitere Fassung ${i + 1} von ${reqs.size} …"
            if (!progress(i.toFloat() / reqs.size, text)) break
            val v = runCatching {
                generate(m, r, model, modelName, date, LlmProgress { _, done, total ->
                    progress((i + if (total > 0) done.toFloat() / total else 0f) / reqs.size, text)
                })
            }.getOrNull()
            if (v != null) out += v
        }
        return out
    }

    // ------------------------------------------------------------------ Text fürs Fachsystem

    const val FACH_CUT = "(gekürzt)"
    private val MD_BOLD = Regex("\\*\\*(.+?)\\*\\*|__(.+?)__")
    private val MD_ITALIC = Regex("(?<![\\p{L}\\p{N}_*])\\*(?![\\s*])(.+?)(?<![\\s*])\\*(?![\\p{L}\\p{N}_*])")
    private val MD_CODE = Regex("`([^`]*)`")
    private val MD_LINK = Regex("\\[([^\\]]+)\\]\\(([^)\\s]+)\\)")
    private val MD_HEADING = Regex("^\\s*(#{1,6})\\s+(.*)$")
    private val MD_BULLET = Regex("^(\\s*)[-*•]\\s+(.*)$")
    private val MD_RULE = Regex("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val MD_QUOTE = Regex("^\\s*>\\s?")

    private fun inlinePlain(s: String): String {
        var t = MD_LINK.replace(s) { "${it.groupValues[1]} (${it.groupValues[2]})" }
        t = REF_OUT.replace(t, "")
        t = MD_BOLD.replace(t) { it.groups[1]?.value ?: it.groupValues[2] }
        t = MD_ITALIC.replace(t) { it.groupValues[1] }
        return MD_CODE.replace(t) { it.groupValues[1] }.trimEnd()
    }

    /** Höchstens [budget] Zeichen, an Satz- oder Zeilenende abgeschnitten (sonst am Wortende). */
    private fun cutAtSentence(text: String, budget: Int): String {
        val head = text.take(budget)
        var best = -1
        for (i in head.indices) {
            val c = head[i]
            val nxt = if (i + 1 < text.length) text[i + 1].toString() else ""
            if (c == '\n') {
                best = i
            } else if (c in ".!?" && (nxt == "" || nxt == " " || nxt == "\n") && !(i > 0 && head[i - 1] in '0'..'9' && nxt == " ")) {
                best = i + 1
            }
        }
        if (best <= 0) best = head.lastIndexOf(' ')
        if (best <= 0) best = budget
        return head.take(best).trimEnd()
    }

    /**
     * Text einer Fassung ohne Markdown, zum Einfügen in Felder von Pflege-, Praxis- oder Jugendhilfesoftware.
     * Überschriften werden zu „ÜBERSCHRIFT:“-Zeilen ([sectionsStyle] "plain") bzw. „Überschrift:“ ("label"),
     * Stichpunkte zu „– “, Belegnummern [n] und Hervorhebungen fallen weg. [crlf]: Windows-Zeilenenden.
     * [maxChars]: harte Grenze (CRLF zählt zwei Zeichen); gekürzt wird am Satzende, mit Vermerk „(gekürzt)“.
     */
    fun toFachsystemText(versionText: String, maxChars: Int? = null, sectionsStyle: String = "plain", crlf: Boolean = false): String {
        require(sectionsStyle == "plain" || sectionsStyle == "label") { "sectionsStyle: $sectionsStyle" }
        val out = mutableListOf<String>()
        for (raw in versionText.replace("\r\n", "\n").replace("\r", "\n").split("\n")) {
            var line = raw.trimEnd()
            if (line.trimStart().startsWith("```") || MD_RULE.matches(line)) continue
            line = MD_QUOTE.replaceFirst(line, "")
            val h = MD_HEADING.matchEntire(line)
            val b = MD_BULLET.matchEntire(line)
            if (h != null) {
                val title = inlinePlain(h.groupValues[2]).trim().trimEnd(':').trim()
                if (title.isEmpty()) continue
                if (out.isNotEmpty() && out.last() != "") out += ""
                out += (if (sectionsStyle == "plain") title.uppercase() else title) + ":"
            } else if (b != null) {
                out += "${b.groupValues[1]}– ${inlinePlain(b.groupValues[2]).trim()}"
            } else {
                out += inlinePlain(line)
            }
        }
        var text = out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        fun size(t: String) = t.length + if (crlf) t.count { it == '\n' } else 0
        if (maxChars != null && size(text) > maxChars) {
            val budget = maxChars - size("\n" + FACH_CUT)
            var cut = if (budget > 0) cutAtSentence(text, budget) else ""
            while (cut.isNotEmpty() && size(cut) > budget) cut = cutAtSentence(cut, cut.length - 1)   // CRLF zählt doppelt
            val lines = cut.split("\n").toMutableList()
            while (lines.isNotEmpty() && lines.last().endsWith(":")) lines.removeAt(lines.size - 1)   // keine Überschrift ohne Text
            cut = lines.joinToString("\n").trimEnd()
            text = if (cut.isNotEmpty()) cut + "\n" + FACH_CUT else FACH_CUT.take(maxOf(0, maxChars))
        }
        return text.replace("\n", if (crlf) "\r\n" else "\n")
    }

    /** Felder je Art für „Feld für Feld kopieren“: Bezeichnung → Überschriften im Text (kleingeschrieben). */
    val FIELDS: Map<String, List<Pair<String, List<String>>>> = mapOf(
        "hilfeplan" to listOf("Ausgangslage" to listOf("ausgangslage"), "Ziele" to listOf("ziele", "ziel"),
            "Hilfen" to listOf("vereinbarte hilfen", "hilfen"),
            "Zuständigkeiten" to listOf("zuständigkeiten", "zuständigkeit"),
            "Nächster Termin" to listOf("nächster termin", "termin")),
        "arztbrief" to listOf("Anlass" to listOf("anlass"),
            "Anamnese/Verlauf" to listOf("anamnese und verlauf", "anamnese/verlauf", "anamnese", "verlauf"),
            "Befunde" to listOf("befunde", "befund"), "Beurteilung" to listOf("beurteilung"),
            "Procedere" to listOf("procedere", "prozedere", "weiteres vorgehen")),
    )
    /** Text vor der ersten Überschrift. */
    val PREAMBLE_LABEL = mapOf("pflegebericht" to "Verlauf", "hilfeplan" to "Vorbemerkung", "arztbrief" to "Hinweis",
        "uebergabe_bericht" to "Allgemein")
    /** Kopfzeilen „Schlüssel: Wert“ am Anfang, die eigene Felder werden. */
    val HEADER_FIELDS = mapOf("pflegebericht" to listOf("Datum"), "email" to listOf("Betreff"),
        "aktenvermerk" to listOf("Datum", "Anwesend", "Betreff"))
    private val HEADER_LINE = Regex("^\\s*([^:]{1,30}):\\s*(.*)$")
    private val SECTION = Regex("^\\s*#{1,2}\\s+(.*)$")

    /**
     * Fassung als geordnete Felder (Bezeichnung, Text ohne Markdown) zum Kopieren ins Fachsystem.
     * Hilfeplan und Arztbrief haben feste Felder (immer alle, leer wenn nichts dasteht, unbekannte
     * Abschnitte dahinter); sonst wird jeder Abschnitt „## …“ ein Feld. Kopfzeilen wie „Datum: …“
     * (Pflegebericht) werden eigene Felder, Text vor der ersten Überschrift ein Feld davor.
     */
    fun fieldMap(v: MeetingVersion): List<Pair<String, String>> {
        val pre = mutableListOf<String>()
        val secs = mutableListOf<Pair<String, MutableList<String>>>()
        for (line in v.text.replace("\r\n", "\n").split("\n")) {
            val h = SECTION.matchEntire(line)
            when {
                h != null -> secs += inlinePlain(h.groupValues[1]).trim().trimEnd(':').trim() to mutableListOf()
                secs.isNotEmpty() -> secs.last().second += line
                else -> pre += line
            }
        }
        val out = mutableListOf<Pair<String, String>>()
        val keys = HEADER_FIELDS[v.kind] ?: emptyList()
        while (pre.isNotEmpty() && pre[0].isBlank()) pre.removeAt(0)
        while (pre.isNotEmpty() && keys.isNotEmpty()) {
            val mt = HEADER_LINE.matchEntire(pre[0]) ?: break
            if (mt.groupValues[1].trim() !in keys) break
            out += mt.groupValues[1].trim() to inlinePlain(mt.groupValues[2]).trim()
            pre.removeAt(0)
        }
        val body = toFachsystemText(pre.joinToString("\n"))
        if (body.isNotEmpty()) out += (PREAMBLE_LABEL[v.kind] ?: label(v)) to body
        val fixed = FIELDS[v.kind] ?: return out + secs.map { (h, ls) -> h.ifEmpty { label(v) } to toFachsystemText(ls.joinToString("\n")) }
        val texts = fixed.associate { it.first to mutableListOf<String>() }
        val extra = mutableListOf<Pair<String, String>>()
        for ((h, ls) in secs) {
            val hl = h.lowercase()
            val name = fixed.firstOrNull { (_, aliases) -> aliases.any { hl == it || hl.startsWith(it) } }?.first
            val t = toFachsystemText(ls.joinToString("\n"))
            if (name == null) extra += h to t else if (t.isNotEmpty()) texts.getValue(name) += t
        }
        return out + fixed.map { (name, _) -> name to texts.getValue(name).joinToString("\n") } + extra
    }
}
