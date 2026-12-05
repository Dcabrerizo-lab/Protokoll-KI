package de.protokollki.engine

import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateSection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Sprachnotiz mit sofortiger Dokumentation: Einsprechen, nach dem Stopp ohne Sprechererkennung verarbeiten und als
 * Dokumentationsvermerk passend zur Branche speichern (Pflegebericht/Verlaufseintrag, Verlaufsvermerk, Verlaufsnotiz,
 * Aktennotiz). Die Gliederung läuft über eine eingebaute Vorlage mit festen Abschnitten (gleicher Weg wie eigene
 * Vorlagen im [ProtocolGenerator]: Grammatik erzwingt die Abschnitte, Aufgaben und Wiedervorlagen wie im Protokoll,
 * der vorberechnete Prompt-Anfang bleibt nutzbar). Die Vorlage hat die feste Kennung „notiz-<branche>“ und wird nicht
 * gespeichert ([builtin]).
 *
 * Wortgleich mit pc/pkpc/notiz.py (Prüfung: FoldersTest gegen notiz_paritaet.json). Keine android.*-Abhängigkeiten.
 */
object NoteDoc {
    const val ID_PREFIX = "notiz-"

    /** Kurzname je Branche (Titel der Notiz) und Dokumenttitel im Export. */
    data class Kind(val short: String, val documentTitle: String, val sections: List<TemplateSection>,
                    val base: ProtocolTemplate)

    private val PFLEGE = Kind("Pflegebericht", "Pflegebericht – Verlaufseintrag", listOf(
        TemplateSection("Beobachtung", "Befinden, Beobachtungen und Besonderheiten bei der Person, sachlich und ohne Wertung"),
        TemplateSection("Maßnahme", "Durchgeführte Pflege, Behandlungspflege und sonstige Maßnahmen"),
        TemplateSection("Absprachen", "Absprachen mit der Person, Angehörigen, Arzt oder Team; Hinweise für den nächsten Einsatz"),
    ), ProtocolTemplate.UEBERGABE)

    private val SOZIAL = Kind("Verlaufsvermerk", "Verlaufsvermerk", listOf(
        TemplateSection("Anlass und Kontakt", "Art des Kontakts, Beteiligte, Anlass"),
        TemplateSection("Inhalt und Beobachtungen", "Was besprochen oder beobachtet wurde, sachlich und ohne Wertung"),
        TemplateSection("Vereinbarungen", "Absprachen und Vereinbarungen mit den Beteiligten"),
        TemplateSection("Nächste Schritte", "Weiteres Vorgehen und Wiedervorlage"),
    ), ProtocolTemplate.FALLBESPRECHUNG)

    private val MEDIZIN = Kind("Verlaufsnotiz", "Verlaufsnotiz", listOf(
        TemplateSection("Anlass", "Anlass bzw. Beschwerden, wie genannt"),
        TemplateSection("Befund und Verlauf", "Befunde, Werte und Verlauf nur wie genannt"),
        TemplateSection("Procedere", "Maßnahmen, Verordnungen, Absprachen und Kontrolltermine wie genannt"),
    ), ProtocolTemplate.UEBERGABE)

    private val ALLGEMEIN = Kind("Aktennotiz", "Aktennotiz", listOf(
        TemplateSection("Sachverhalt", "Worum es geht, sachlich"),
        TemplateSection("Ergebnis und Absprachen", "Ergebnisse, Absprachen und Entscheidungen"),
        TemplateSection("Nächste Schritte", "Weiteres Vorgehen und Wiedervorlage"),
    ), ProtocolTemplate.ALLGEMEIN)

    /** Art des Vermerks je Branche ([de.protokollki.data.Branche].name). */
    fun kindFor(branche: String): Kind = when (branche) {
        "PFLEGE" -> PFLEGE
        "SOZIAL" -> SOZIAL
        "MEDIZIN" -> MEDIZIN
        else -> ALLGEMEIN
    }

    private val KEYS = mapOf("PFLEGE" to "pflege", "SOZIAL" to "sozial", "MEDIZIN" to "medizin")

    fun templateId(branche: String): String = ID_PREFIX + (KEYS[branche] ?: "allgemein")

    fun isBuiltin(id: String?): Boolean = id != null && id.startsWith(ID_PREFIX)

    /** Eingebaute Vorlage zur Kennung „notiz-…“ (für [de.protokollki.data.TemplateChoice]), sonst null. */
    fun builtin(id: String?): CustomTemplate? {
        if (!isBuiltin(id)) return null
        val branche = KEYS.entries.firstOrNull { ID_PREFIX + it.value == id }?.key ?: "ALLGEMEIN"
        if (branche == "ALLGEMEIN" && id != ID_PREFIX + "allgemein") return null
        return template(branche)
    }

    fun template(branche: String): CustomTemplate {
        val k = kindFor(branche)
        return CustomTemplate(id = templateId(branche), name = k.documentTitle, description = "Sprachnotiz",
            documentTitle = k.documentTitle, sections = k.sections, showParticipants = false, base = k.base)
    }

    /** Zusatzregel für den Prompt (steht hinter dem vorberechneten Anfang, wie die Vorlagen-Regel). */
    const val RULE = "Sprachnotiz: Eine Fachkraft hat die Notiz allein eingesprochen (Diktat, keine Besprechung). " +
        "Schreibe einen sachlichen Dokumentationsvermerk in der dritten Person bzw. ohne Ich-Form, ohne Wertungen und " +
        "ohne Vermutungen. \"zusammenfassung\": ein bis zwei Sätze. Aufgaben und Wiedervorlagen (\"Ich rufe morgen den " +
        "Hausarzt an\", \"Wiedervorlage in zwei Wochen\") gehören in \"aufgaben\", verantwortlich ist die sprechende " +
        "Person, wenn niemand anderes genannt wird. Nur was noch zu tun ist; bereits Erledigtes steht im Vermerk, nicht " +
        "in \"aufgaben\". Der Aufgabentext nennt nur die Tätigkeit, ohne Verantwortliche. " +
        "\"beschluesse\" und \"offene_punkte\": meist leere Liste."

    const val RULE_EN = "Voice note: one professional dictated this note alone (not a meeting). Write a factual " +
        "documentation entry in the third person, without opinions or guesses. \"summary\": one or two sentences. Tasks " +
        "and follow-ups go into \"tasks\"; the owner is the speaker unless someone else is named. \"decisions\" and " +
        "\"open_points\": usually empty lists."

    /** Titel einer neuen Notiz: „Pflegebericht Frau Meier 05.12.2026 14:30“ (ohne Ordner ohne Namen). */
    fun title(branche: String, folderName: String, at: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val time = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).apply { timeZone = tz }.format(Date(at))
        val name = folderName.trim()
        return listOf(kindFor(branche).short, name, time).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Eine Notiz unter 2 Minuten gilt als kurz: am Handy schnell fertig (Live-Mitschrift, kurzer Prompt). */
    const val SHORT_SEC = 120f
}
