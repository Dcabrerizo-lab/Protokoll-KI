package de.protokollki.engine

import de.protokollki.data.Meeting
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Prompt-Aufbau und Nachbearbeitung (rein, testbar). */
object AskPrompt {
    const val MAX_SOURCES = 8
    const val NOTHING_FOUND = "Dazu habe ich in Ihren Besprechungen nichts gefunden."

    const val SYSTEM = "Du beantwortest Fragen zu früheren Besprechungen. Du nutzt ausschließlich die " +
        "nummerierten Fundstellen und erfindest nichts. Du antwortest auf Deutsch, sachlich und knapp."

    const val NOTHING_FOUND_EN = "I found nothing about this in your meetings."

    const val SYSTEM_EN = "You answer questions about past meetings. You use only the numbered sources " +
        "and invent nothing. You answer in English, factually and briefly."

    fun nothingFound(en: Boolean) = if (en) NOTHING_FOUND_EN else NOTHING_FOUND

    fun system(en: Boolean) = if (en) SYSTEM_EN else SYSTEM

    /** Systemprompt für die Oberflächensprache [lang]: Deutsch, Englisch, sonst englisch mit Antwortsprache. */
    fun system(lang: Lang): String = when (lang) {
        Lang.DE -> SYSTEM
        Lang.EN -> SYSTEM_EN
        else -> SYSTEM_EN.replace("in English", "in ${lang.promptName}")
    }

    private val MARKER = Regex("\\[(\\d{1,2})(?:\\s*[,;]\\s*(\\d{1,2}))*]")

    /**
     * [strict] = false: zweiter Versuch ohne "nichts gefunden"-Ausweg. Kleine Modelle wählen den
     * Ausweg oft, obwohl die Fundstellen die Antwort enthalten.
     */
    fun build(question: String, hits: List<SearchHit>, meetings: List<Meeting>, strict: Boolean = true, en: Boolean = false): String {
        if (en) return buildEn(question, hits, meetings, strict)
        val byId = meetings.associateBy { it.id }
        val fmt = SimpleDateFormat("EEEE, dd.MM.yyyy", Locale.GERMAN)
        val sources = hits.mapIndexed { i, h ->
            val m = byId[h.meetingId]
            val excerpt = if (m != null && h.segment >= 0) {
                // Satz davor und danach als Kontext
                (h.segment - 1..h.segment + 1).mapNotNull { j ->
                    m.segments.getOrNull(j)?.let { s -> "${m.speakerName(s.speakerId)}: ${s.text}" }
                }.joinToString(" / ")
            } else h.text
            "[${i + 1}] Besprechung „${h.title}“ vom ${fmt.format(Date(h.createdAt))}: $excerpt"
        }.joinToString("\n")
        return """
Frage: $question

Fundstellen:
$sources

Beantworte die Frage in 1 bis 4 Sätzen nur anhand der Fundstellen. Setze hinter jede Aussage die Nummer der belegenden Fundstelle in eckigen Klammern, z. B. [2]. Nenne bei Bedarf Datum oder Besprechung. ${if (strict) "Wenn die Fundstellen die Frage nicht beantworten, antworte genau: \"$NOTHING_FOUND\"" else "Die Fundstellen enthalten Begriffe aus der Frage: Gib wieder, was dort dazu gesagt wurde."}
""".trim()
    }

    /** Englische Fassung für die englische Oberfläche. */
    private fun buildEn(question: String, hits: List<SearchHit>, meetings: List<Meeting>, strict: Boolean): String {
        val byId = meetings.associateBy { it.id }
        val fmt = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.ENGLISH)
        val sources = hits.mapIndexed { i, h ->
            val m = byId[h.meetingId]
            val excerpt = if (m != null && h.segment >= 0) {
                (h.segment - 1..h.segment + 1).mapNotNull { j ->
                    m.segments.getOrNull(j)?.let { s -> "${m.speakerName(s.speakerId)}: ${s.text}" }
                }.joinToString(" / ")
            } else h.text
            "[${i + 1}] Meeting “${h.title}” on ${fmt.format(Date(h.createdAt))}: $excerpt"
        }.joinToString("\n")
        return """
Question: $question

Sources:
$sources

Answer the question in 1 to 4 sentences using only the sources. After each statement put the number of the supporting source in square brackets, e.g. [2]. Mention the date or meeting if helpful. ${if (strict) "If the sources do not answer the question, reply exactly: \"$NOTHING_FOUND_EN\"" else "The sources contain terms from the question: report what was said about it there."}
""".trim()
    }

    /** Entfernt Denk-Tags, Vorreden und ungültige Quellenmarker. */
    fun clean(raw: String, sourceCount: Int, en: Boolean = false): String {
        var s = raw.replace(Regex("(?s)<think>.*?</think>"), "").trim()
        s = s.removePrefix("Antwort:").removePrefix("Answer:").trim()
        s = MARKER.replace(s) { m ->
            val nums = Regex("\\d{1,2}").findAll(m.value).map { it.value.toInt() }
                .filter { it in 1..sourceCount }.distinct().toList()
            nums.joinToString("") { "[$it]" }
        }
        s = s.replace(Regex(" +([.,;:!?])"), "$1").replace(Regex(" {2,}"), " ").trim()
        return s.ifEmpty { nothingFound(en) }
    }

    fun citations(answer: String): List<Int> =
        Regex("\\[(\\d{1,2})]").findAll(answer).map { it.groupValues[1].toInt() }.distinct().toList()
}
