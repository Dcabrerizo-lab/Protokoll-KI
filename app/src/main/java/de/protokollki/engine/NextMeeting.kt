package de.protokollki.engine

import de.protokollki.data.Summary

/**
 * Nächster Termin aus dem Gespräch („Die nächste Teamsitzung ist am vierzehnten Dezember.“) ins Protokoll, wenn das
 * Sprachmodell ihn nicht übernommen hat (wie termin.py auf dem PC). Nur eindeutige Nennungen mit Datum.
 */
object NextMeeting {
    private val MONATE = listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September",
        "Oktober", "November", "Dezember")
    private val ORDINALE = listOf("erst", "zweit", "dritt", "viert", "fünft", "sechst", "siebt", "acht", "neunt", "zehnt",
        "elft", "zwölft", "dreizehnt", "vierzehnt", "fünfzehnt", "sechzehnt", "siebzehnt", "achtzehnt", "neunzehnt",
        "zwanzigst", "einundzwanzigst", "zweiundzwanzigst", "dreiundzwanzigst", "vierundzwanzigst", "fünfundzwanzigst",
        "sechsundzwanzigst", "siebenundzwanzigst", "achtundzwanzigst", "neunundzwanzigst", "dreißigst", "einunddreißigst")
    private const val L = "\\p{L}"
    private val M = MONATE.joinToString("|")
    private val O = ORDINALE.sortedByDescending { it.length }.joinToString("|")
    private const val ART = "(?:[Ss]itzung|[Rr]unde|[Bb]esprechung|[Tt]reffen|[Kk]onferenz|[Tt]ermin)"
    private val NAECHSTE = Regex(
        "(?<![$L\\d_])[Nn]ächste[nrs]?\\s+((?:[$L]+[\\s-])?[$L]*$ART)(?![$L\\d_])[^.?!]{0,30}?" +
            "(?<![$L\\d_])(?:am|zum|für den|auf den)\\s+(?:(?:Montag|Dienstag|Mittwoch|Donnerstag|Freitag|Samstag|Sonntag),?\\s+" +
            "(?:den\\s+)?)?(?:(\\d{1,2})\\.\\s*($M)|($O)(?:en|e)\\s+($M))(?![$L\\d_])")
    private val ART_WORT = Regex("[$L]*$ART$")
    // „Dann sprechen wir Frau Möller wieder … am einundzwanzigsten Dezember“, „Wir sehen uns am 3. Mai wieder“
    private val WIEDER = Regex(
        "(?<![$L\\d_])(?:(?:sprechen|sehen|treffen|besprechen|hören)\\s+wir\\s+(?:[^.?!]{0,40}?\\s)?(?:uns\\s+)?wieder" +
            "|[Ww]ir\\s+(?:sehen|treffen)\\s+uns(?:\\s+wieder)?)(?![$L\\d_])[^.?!]{0,30}?" +
            "(?<![$L\\d_])(?:am|zum)\\s+(?:(?:Montag|Dienstag|Mittwoch|Donnerstag|Freitag|Samstag|Sonntag),?\\s+" +
            "(?:den\\s+)?)?(?:(\\d{1,2})\\.\\s*($M)|($O)(?:en|e)\\s+($M))(?![$L\\d_])")

    data class Termin(val label: String, val day: Int, val month: Int)

    /** Zuletzt genannte nächste Sitzung/Runde/Besprechung mit Datum, sonst null. */
    fun find(texts: List<String>): Termin? {
        var found: Termin? = null
        for (t in texts) {
            val treffer = NAECHSTE.findAll(t).map { it to true } + WIEDER.findAll(t).map { it to false }
            for ((m, naechste) in treffer.sortedBy { it.first.range.first }) {
                val g = if (naechste) m.groupValues.drop(1) else m.groupValues
                val day = if (g[1].isNotEmpty()) g[1].toInt() else ORDINALE.indexOf(g[3].lowercase()) + 1
                val month = MONATE.indexOf(g[2].ifEmpty { g[4] }) + 1
                if (day !in 1..31) continue
                val label = if (naechste) {
                    val last = m.groupValues[1].split(Regex("\\s+")).last().split("-").last()
                    ART_WORT.find(last)?.value ?: "Sitzung"
                } else "Besprechung"
                found = Termin(label.replaceFirstChar { it.uppercase() }, day, month)
            }
        }
        return found
    }

    private fun mentioned(text: String, day: Int, month: Int): Boolean {
        val low = text.lowercase()
        return Regex("(?<!\\d)0?$day\\.\\s*(?:0?$month\\.|${MONATE[month - 1].lowercase()})").containsMatchIn(low) ||
            "${ORDINALE[day - 1]}en ${MONATE[month - 1].lowercase()}" in low
    }

    /** Summary mit „Nächster Termin: …“ am Ende der Zusammenfassung, wenn das Datum im Protokoll fehlt. */
    fun complete(summary: Summary, texts: List<String>): Summary {
        val t = find(texts) ?: return summary
        if (summary.isEmpty) return summary
        val all = (listOf(summary.overview) + summary.decisions + summary.openPoints +
            summary.topics.flatMap { listOf(it.title) + it.points }).joinToString(" ")
        if (mentioned(all, t.day, t.month)) return summary
        val line = "Nächster Termin: ${t.label} am ${t.day}. ${MONATE[t.month - 1]}."
        return summary.copy(overview = (summary.overview.trimEnd() + " " + line).trim())
    }
}
