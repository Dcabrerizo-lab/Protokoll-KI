package de.protokollki.ui.screens

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.engine.Branchenarbeit
import de.protokollki.engine.GuestSummary
import de.protokollki.engine.Versions
import java.util.Locale

/**
 * Reine Logik für die Oberfläche „Weitere Fassungen“ (Auswahl, Prüfung, E-Mail-Teile, Standard-Fassungen).
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 */
object VersionsLogic {
    /** Arten in der Reihenfolge der Auswahl. */
    val CREATE_KINDS = listOf("kurzfassung", "email", "aktenvermerk", "leichte_sprache", "rolle", "meine_aufgaben", "uebersetzung")

    /** Arten, die nach jeder Verarbeitung automatisch entstehen können (Einstellungen, Standard aus). */
    val AUTO_KINDS = listOf("kurzfassung", "email", "aktenvermerk", "leichte_sprache")

    /** Vorschläge für „Für Rolle/Zielgruppe“ (mit eigenem Schwerpunkt in [Versions.ROLE_HINTS]). */
    val ROLE_SUGGESTIONS = listOf("Leitung", "Team", "Angehörige", "Kostenträger")

    private val NO_PERSON = setOf("offen", "open", "", "–", "-") + Versions.COMMON_OWNERS

    /**
     * Branchen-Fassungen für die gewählte Branche (Branche.name und Unterbereiche), nur diese werden angeboten.
     * Der Fortbildungsnachweis steht in jeder Branche; bei „Allgemein“ ist er der einzige.
     */
    fun branchKinds(branche: String, subareas: Collection<String> = emptyList()): List<String> =
        Branchenarbeit.kindsFor(branche, subareas)

    /** Arten mit optionaler Person oder Bereich (Eingrenzung). */
    val PERSON_INPUT_KINDS = Versions.PERSON_KINDS + listOf("risikohinweise", "icd_vorschlaege")

    /** Deutsche Bezeichnung einer Art für die Auswahl (Übersetzung über tr()). */
    fun kindLabel(kind: String): String = when (kind) {
        "hilfeplan" -> "Hilfeplan-Fortschreibung (§ 36 SGB VIII)"
        "uebergabe_bericht" -> "Übergabe je Bewohnerin und Bewohner"
        "sis" -> "SIS und Maßnahmenplan"
        "teilhabeplan" -> "Teilhabeplan nach ICF"
        "verlaufsbericht" -> "Verlaufsbericht an den Kostenträger"
        "stellungnahme" -> "Stellungnahme an den Arbeitgeber"
        "patientenbrief" -> "Patientenbrief in einfacher Sprache"
        "mandantenmemo" -> "Gesprächsnotiz und Mandantenmemo"
        "anhoerung" -> "Anhörungsprotokoll"
        "bescheid_bausteine" -> "Bescheid-Bausteine"
        "mitgliederinfo" -> "Mitgliederinfo"
        "fortbildungsnachweis" -> "Fortbildungsnachweis"
        "fristen" -> "Fristen erkennen und berechnen"
        "risikohinweise" -> "Risikohinweise (Sturz, Haut, Ernährung …)"
        "icd_vorschlaege" -> "ICD-10-Vorschläge zum Bestätigen"
        "beschlusspruefung" -> "Beschlussfähigkeit und Mehrheiten prüfen"
        "kurzfassung" -> "Kurzfassung"
        "email" -> "E-Mail-Entwurf"
        "aktenvermerk" -> "Aktenvermerk"
        "leichte_sprache" -> "Leichte Sprache"
        "rolle" -> "Für Rolle oder Zielgruppe"
        "meine_aufgaben" -> "Nur meine Aufgaben"
        "uebersetzung" -> "Übersetzung"
        else -> kind
    }

    /** Kurze Erklärung je Art (Übersetzung über tr()). */
    fun kindHint(kind: String): String = when (kind) {
        "kurzfassung" -> "Fünf Sätze: Anlass, Ergebnisse, Beschlüsse, Aufgaben, nächster Schritt."
        "email" -> "Entwurf an die Teilnehmenden mit Beschlüssen und Aufgaben."
        "aktenvermerk" -> "Förmlich, in der dritten Person, nach Themen gegliedert."
        "leichte_sprache" -> "Kurze Sätze, einfache Wörter, schwierige Wörter erklärt."
        "rolle" -> "Auswahl und Ton passend zur Zielgruppe, z. B. Leitung oder Angehörige."
        "meine_aufgaben" -> "Aufgaben einer Person, ohne Sprachmodell, sofort fertig."
        "uebersetzung" -> "Zusammenfassung und Aufgaben in einer anderen Sprache."
        "hilfeplan" -> "Ausgangslage, Ziele, Hilfen, Zuständigkeiten, nächster Termin."
        "uebergabe_bericht" -> "Besonderheiten und offene Aufgaben je Person für den Schichtwechsel."
        "sis" -> "Themenfelder 1–6, Hinweise zur Risikomatrix und Maßnahmenplan, wie besprochen."
        "teilhabeplan" -> "Wünsche, ICF-Lebensbereiche, Förderfaktoren und Barrieren, Ziele und Maßnahmen."
        "verlaufsbericht" -> "Entwicklung, Stand der Ziele und weiterer Bedarf, mit Erinnerung an den nächsten Bericht."
        "stellungnahme" -> "Entwurf mit Beschluss und Gründen des Gremiums."
        "patientenbrief" -> "Kurze Sätze, Fachwörter erklärt, immer ärztlich zu prüfen."
        "mandantenmemo" -> "Sachverhalt, Ziel, Fragen, Vorgehen, Fristen, fehlende Unterlagen."
        "anhoerung" -> "Niederschrift mit Belehrung, Erklärungen und weiterem Vorgehen."
        "bescheid_bausteine" -> "Sachverhalt und entscheidungserhebliche Punkte, ohne Entscheidung."
        "mitgliederinfo" -> "Kurze Info an die Mitglieder, ohne interne Angelegenheiten."
        "fortbildungsnachweis" -> "Teilnahmenachweis mit Thema, Teilnehmenden und Inhalten."
        "fristen" -> "Ohne KI: fristgebundene Vorgänge mit Fristende, als Erinnerung übernehmbar."
        "risikohinweise" -> "Ohne KI: Fundstellen im Gespräch je Person, fachlich zu prüfen."
        "icd_vorschlaege" -> "Ohne KI: nur im Gespräch genannte Diagnosen als ICD-10-Kategorie."
        "beschlusspruefung" -> "Ohne KI: Beschlussfähigkeit und Mehrheit je Beschluss nach BGB und Satzung."
        else -> ""
    }

    /** Braucht die Art das Sprachmodell? („Meine Aufgaben“ entsteht ohne.) */
    fun needsModel(kind: String): Boolean = kind != "meine_aufgaben" && kind !in Versions.RULE_KINDS

    /** Personen für „Nur meine Aufgaben“: Verantwortliche der Aufgaben zuerst, dann Sprecher und Teilnehmende. */
    fun people(m: Meeting): List<String> {
        val out = linkedMapOf<String, String>()
        fun add(n: String) {
            val t = n.trim()
            if (t.lowercase() in NO_PERSON || t.startsWith("Person ")) return
            out.putIfAbsent(t.lowercase(), t)
        }
        m.tasks.forEach { add(it.owner) }
        m.speakers.forEach { add(it.name) }
        m.participants.forEach { add(it) }
        return out.values.toList()
    }

    /** Zielsprachen der Übersetzung: alle bekannten außer der Besprechungssprache. */
    fun languages(meetingLang: String): List<String> =
        Versions.LANGUAGE_NAMES.keys.filter { it != Versions.baseLang(meetingLang) }

    /** Name einer Sprache in der Oberflächensprache (Deutsch aus [Versions.LANGUAGE_NAMES]). */
    fun languageLabel(code: String, english: Boolean): String =
        languageLabel(code, if (english) de.protokollki.engine.Lang.EN else de.protokollki.engine.Lang.DE)

    /** Name der Sprache [code] in der Oberflächensprache [ui] (Deutsch: eigene Liste, sonst vom System). */
    fun languageLabel(code: String, ui: de.protokollki.engine.Lang): String =
        if (ui == de.protokollki.engine.Lang.DE) Versions.languageName(code)
        else Locale.forLanguageTag(code).getDisplayLanguage(if (ui == de.protokollki.engine.Lang.EN) Locale.ENGLISH else ui.locale)
            .takeIf { it.isNotBlank() && it != code }?.replaceFirstChar { it.titlecase(ui.locale) } ?: Versions.languageName(code)

    /** Anfrage aus der Auswahl; null, wenn etwas fehlt (Zielgruppe, Name, Sprache). Geprüft wie im Paket. */
    fun request(m: Meeting, kind: String, role: String = "", lang: String = ""): Versions.Request? {
        val keepRole = kind == "rolle" || kind == "meine_aufgaben" || kind in PERSON_INPUT_KINDS || kind == "stellungnahme" ||
            kind == "fristen" || kind == "beschlusspruefung"
        val r = Versions.Request(kind, if (keepRole) role.trim() else "", if (kind == "uebersetzung" || kind == GuestSummary.KIND) lang else "")
        return Versions.requestsFromJson(Versions.requestsToJson(listOf(r)), m.lang.code).firstOrNull()
    }

    /** Schlüssel einer Fassung bzw. Anfrage (Art, Zielgruppe, Sprache) wie in [Versions.merge]. */
    fun key(m: Meeting, r: Versions.Request) = Versions.versionKey(r.kind, r.role, r.lang.ifEmpty { Versions.baseLang(m.lang.code) })

    /** Anfragen, für die es noch keine Fassung gibt (Standard-Fassungen nicht doppelt erzeugen). */
    fun missing(m: Meeting, reqs: List<Versions.Request>): List<Versions.Request> {
        val have = m.versions.map { Versions.versionKey(it.kind, it.role, it.lang) }.toSet()
        return reqs.filter { key(m, it) !in have }.distinctBy { key(m, it) }
    }

    /** Kurzfassungen für Gäste, die noch fehlen (je Sprache der Gäste, siehe [GuestSummary.languages]). */
    fun guestRequests(m: Meeting): List<Versions.Request> =
        GuestSummary.missingLanguages(m).map { Versions.Request(GuestSummary.KIND, "", it) }

    /** Standard-Fassungen aus der Einstellung (Reihenfolge wie [AUTO_KINDS], Unbekanntes fällt weg). */
    fun autoRequests(kinds: Set<String>): List<Versions.Request> =
        AUTO_KINDS.filter { it in kinds }.map { Versions.Request(it) }

    /** Gespeicherte Einstellung „kurzfassung,email“ → Menge bekannter Arten. */
    fun parseKinds(raw: String?): Set<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { it in AUTO_KINDS }.toSet()

    fun formatKinds(kinds: Set<String>): String = AUTO_KINDS.filter { it in kinds }.joinToString(",")

    /** Anzeige: neueste Fassung zuerst. */
    fun sorted(versions: List<MeetingVersion>): List<MeetingVersion> = versions.sortedByDescending { it.createdAt }

    /**
     * E-Mail-Fassung → (Betreff, Text). Erste Zeile „Betreff: …“ wird zum Betreff (auch „Subject:“),
     * sonst gilt [fallbackSubject]. Leere Zeilen am Anfang des Textes fallen weg.
     */
    fun emailParts(text: String, fallbackSubject: String): Pair<String, String> {
        val lines = text.trim().lines()
        val first = lines.firstOrNull().orEmpty().trim()
        val m = Regex("^(?:\\*\\*)?(?:Betreff|Subject)\\s*:\\s*(?:\\*\\*)?\\s*(.*?)(?:\\*\\*)?$", RegexOption.IGNORE_CASE).find(first)
        if (m == null) return fallbackSubject to text.trim()
        val subject = m.groupValues[1].trim().ifEmpty { fallbackSubject }
        return subject to lines.drop(1).joinToString("\n").trim()
    }

    /** Vorbelegung der Zielgruppe einer Branchen-Fassung: bei Mitbestimmungsfristen die erkannte Rechtsgrundlage. */
    fun defaultRole(m: Meeting, kind: String, branche: String): String = when {
        kind == "fristen" && branche == "MITBESTIMMUNG" -> Branchenarbeit.detectLaw(m).ifEmpty { "BetrVG" }
        else -> ""
    }

    /** „anwesend/Mitglieder/erforderlich“ für die Beschlussprüfung; leere Felder bleiben leer. */
    fun quorumRole(present: String, members: String, required: String): String {
        fun clean(s: String) = s.filter { it.isDigit() }.take(6)
        val req = clean(required) + if (required.trim().endsWith("%") && clean(required).isNotEmpty()) "%" else ""
        return listOf(clean(present), clean(members), req).joinToString("/").trimEnd('/')
    }

    private val STEP = Regex("^Weitere Fassung (\\d+) von (\\d+)")

    /** „Weitere Fassung 2 von 3 …“ aus [Versions.generateAll] → (2, 3); sonst null. */
    fun step(text: String): Pair<Int, Int>? =
        STEP.find(text)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
}
