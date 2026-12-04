package de.protokollki.assistent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live-Hinweis „TOP noch offen“: Abgleich der Tagesordnung mit der Live-Mitschrift über Stichwörter. Ein TOP gilt als
 * besprochen, wenn genug seiner Kennwörter (Wortanfang, damit „Dienstplan“ auch „Dienstplans“ trifft) in der Mitschrift
 * vorkommen oder er mit Nummer genannt wird („TOP 3“, „Tagesordnungspunkt drei“). Nur ein Hinweis: grob, aber ohne
 * Sprachmodell und sofort. Rein, ohne Android (JVM-Unit-Test).
 */
object AgendaCoverage {
    private val STOP = setOf(
        "und", "oder", "der", "die", "das", "den", "dem", "des", "ein", "eine", "einer", "eines", "für", "mit", "von",
        "vom", "zum", "zur", "bei", "aus", "über", "unter", "nach", "sowie", "neue", "neuer", "neues", "allgemeines",
        "bericht", "berichte", "stand", "thema", "themen", "punkt", "punkte", "frage", "fragen", "the", "and", "for",
        "with", "from", "update", "item", "items", "aktuelles", "info", "infos", "information", "informationen",
    )
    private val NUMBER_WORDS = listOf("eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun", "zehn",
        "elf", "zwölf", "dreizehn", "vierzehn", "fünfzehn")
    private val EN_NUMBERS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen")
    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val LEADING_NUMBER = Regex("^\\s*(?:top\\s*)?\\d{1,2}[.:)]?\\s+", RegexOption.IGNORE_CASE)

    /** Wortanfang, der zählt: lange Wörter ohne ihre letzten zwei Buchstaben (Endungen), mindestens 5 Buchstaben. */
    fun stem(w: String): String = if (w.length <= 5) w else w.take(maxOf(5, w.length - 2))

    /** Kennwörter eines TOPs (höchstens 6). */
    fun keywords(top: String): List<String> =
        WORD.findAll(LEADING_NUMBER.replace(top.lowercase(), " ")).map { it.value }
            .filter { it.length >= 4 && it.any(Char::isLetter) && it !in STOP }
            .map(::stem).distinct().take(6).toList()

    /** Wie viele Kennwörter treffen müssen: 1 bei bis zu 2, 2 bei 3–4, sonst 3. */
    fun needed(n: Int): Int = when {
        n <= 0 -> Int.MAX_VALUE
        n <= 2 -> 1
        n <= 4 -> 2
        else -> 3
    }

    private fun numbered(index: Int, words: List<String>): Boolean {
        val n = index + 1
        val names = setOf(n.toString()) + listOfNotNull(NUMBER_WORDS.getOrNull(index), EN_NUMBERS.getOrNull(index))
        for (i in 0 until words.size - 1) {
            val w = words[i]
            val isTop = w == "top" || w == "tagesordnungspunkt" || w == "tagesordnungspunkte" || w == "item"
            if (isTop && words[i + 1] in names) return true
        }
        return false
    }

    /** Indizes der TOPs aus [agenda], die in [text] besprochen wurden. */
    fun covered(agenda: List<String>, text: String): Set<Int> {
        if (agenda.isEmpty() || text.isBlank()) return emptySet()
        val words = WORD.findAll(text.lowercase()).map { it.value }.toList()
        val stems = words.filter { it.length >= 4 }.toHashSet()
        fun hit(k: String) = stems.any { it.startsWith(k) }
        return agenda.indices.filter { i ->
            val kws = keywords(agenda[i])
            numbered(i, words) || kws.count(::hit) >= needed(kws.size)
        }.toSet()
    }

    // ---------------------------------------------------------------- Stand während der Aufnahme

    /** [tops]: Wortlaut der bisher besprochenen TOPs (bleibt beim Ergänzen oder Umsortieren der Tagesordnung erhalten). */
    data class State(val meetingId: String? = null, val tops: Set<String> = emptySet()) {
        /** Indizes der besprochenen TOPs in [agenda]. */
        fun indices(meetingId: String?, agenda: List<String>): Set<Int> =
            if (meetingId == null || meetingId != this.meetingId) emptySet() else agenda.indices.filter { agenda[it] in tops }.toSet()
    }

    private val _state = MutableStateFlow(State())
    /** Bisher besprochene TOPs der laufenden Aufnahme (die Live-Mitschrift hält nur das Ende des Textes vor). */
    val state: StateFlow<State> = _state.asStateFlow()

    /** Neuer Live-Text: besprochene TOPs ergänzen (einmal besprochen bleibt besprochen). */
    @Synchronized
    fun update(meetingId: String, agenda: List<String>, text: String): State {
        val cur = _state.value
        val base = if (cur.meetingId == meetingId) cur.tops else emptySet()
        val next = State(meetingId, base + covered(agenda, text).map { agenda[it] })
        if (next != cur) _state.value = next
        return next
    }
}
