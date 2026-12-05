package de.protokollki.engine

import de.protokollki.data.Segment

/**
 * Namen aus direkter Anrede in fremdsprachigen Transkripten („Dzień dobry, Pani Nowak“, „Günaydın Yılmaz Bey“,
 * „Thank you, Mrs Brown“). Sprachunabhängig über Anredewörter vieler Sprachen; deutsche Anrede regelt
 * [TranscriptRules.speakerNames]. Gleiche Regeln am PC (pc/pkpc/fremdnamen.py).
 */
object ForeignNames {
    // Anredewort vor dem Namen (pl, en, fr, es, it, pt, nl, cs/sk, ro, tr, uk, ru, de)
    private const val BEFORE = "Pani|Panie|Pana|Panu|Pan|Mr|Mrs|Ms|Miss|Madame|Monsieur|Mme|Señora|Señor|Sra|Sr|" +
        "Signora|Signor|Sig\\.ra|Sig|Senhora|Senhor|Meneer|Mevrouw|Paní|Pane|Pán|Domnul|Doamna|Doamnă|Bay|Bayan|" +
        "Пані|Пане|Пан|Господин|Госпожа|Frau|Herr"
    // Anredewort nach dem Namen (tr)
    private const val AFTER = "Bey|Hanım|Hanim"
    private const val NAME = "\\p{Lu}[\\p{L}'’-]{1,30}"
    private val TITLE_FIRST = Regex("(?<![\\p{L}])(?i:$BEFORE)\\.?\\s+(?:Dr\\.?\\s+)?($NAME)")
    private val TITLE_AFTER = Regex("(?<![\\p{L}])($NAME)\\s+(?i:$AFTER)(?![\\p{L}])")

    /** Angeredete Namen in [text], wie gesprochen („Pani Nowak“, „Yılmaz Bey“). */
    fun addressed(text: String): List<String> {
        val out = mutableListOf<Pair<Int, String>>()
        TITLE_FIRST.findAll(text).forEach { m -> out += m.range.first to m.value.trim() }
        TITLE_AFTER.findAll(text).forEach { m -> out += m.range.first to m.value.trim() }
        return out.sortedBy { it.first }.map { it.second }.distinctBy { it.lowercase() }
    }

    /** Alle angeredeten Namen des Transkripts (ohne Doppelte). */
    fun addressedAll(segments: List<Segment>): List<String> =
        segments.flatMap { addressed(it.text) }.distinctBy { it.lowercase() }

    /**
     * Sprecherbezeichnung -> Name aus direkter Anrede: Wen ein Beitrag anredet, der spricht als Nächstes (erster
     * folgender Beitrag eines anderen Sprechers). Niemand redet sich selbst an; nur eindeutige Zuordnungen.
     */
    fun speakerNames(segments: List<Segment>): Map<Int, String> {
        val votes = mutableMapOf<Int, MutableMap<String, Int>>()
        val notMe = mutableMapOf<Int, MutableSet<String>>()
        for ((i, seg) in segments.withIndex()) {
            val names = addressed(seg.text)
            if (names.isEmpty()) continue
            notMe.getOrPut(seg.speakerId) { mutableSetOf() } += names.map { it.lowercase() }
            val next = segments.drop(i + 1).firstOrNull { it.speakerId != seg.speakerId } ?: continue
            names.forEach { votes.getOrPut(next.speakerId) { mutableMapOf() }.merge(it, 1, Int::plus) }
        }
        val best = votes.mapNotNull { (spk, names) ->
            val ranked = names.filterKeys { it.lowercase() !in notMe[spk].orEmpty() }.entries.sortedByDescending { it.value }
            if (ranked.isEmpty() || (ranked.size > 1 && ranked[0].value == ranked[1].value)) null else spk to ranked[0].key
        }
        val dup = best.groupBy { it.second.lowercase() }.filter { it.value.size > 1 }.keys
        return best.filter { it.second.lowercase() !in dup }.toMap()
    }

    private val LABEL = Regex("^Person (\\d+)$")

    /**
     * Verantwortliche bei fremdsprachigem Transkript nachschärfen: Sprecherbezeichnung mit bekanntem Namen
     * ([known]) wird der Name; eine Bezeichnung, die es im Transkript gar nicht gibt (Sprecher zusammengelegt),
     * wird der einzige angeredete Name, wenn es genau einen gibt. Ein angeredeter Name im Aufgabentext gewinnt.
     */
    fun owner(owner: String, taskText: String, segments: List<Segment>, known: Map<Int, String>, ref: Int = -1): String {
        val all = addressedAll(segments)
        all.firstOrNull { n -> taskText.contains(n, ignoreCase = true) ||
            taskText.contains(surname(n), ignoreCase = true) }?.let { return it }
        val id = LABEL.find(owner.trim())?.groupValues?.get(1)?.toInt()?.minus(1)
        // Frage an eine angeredete Person ("… asabilir misiniz?"): gefragt ist die angeredete, nicht wer spricht
        if (id == null || segments.getOrNull(ref)?.speakerId == id) askedPerson(taskText, segments, ref, known)?.let { return it }
        if (id == null) return owner
        known[id]?.let { return it }
        if (segments.none { it.speakerId == id }) {
            val free = all.filter { n -> known.values.none { it.equals(n, true) } }
            free.singleOrNull()?.let { return it }
        }
        return owner
    }

    private val SENTENCE = Regex("[^.!?]+[.!?]?")
    private val WORD = Regex("[\\p{L}\\d]{4,}")
    private fun stems(t: String) = WORD.findAll(t.lowercase()).map { it.value.take(5) }.toSet()

    /**
     * Satz des Belegs, der am besten zur Aufgabe passt (mindestens zwei gemeinsame Wortanfänge), ist eine Frage, und
     * der Beleg redet genau eine Person an, die nicht die sprechende ist: diese Person.
     */
    internal fun askedPerson(taskText: String, segments: List<Segment>, ref: Int, known: Map<Int, String>): String? {
        val seg = segments.getOrNull(ref) ?: return null
        val w = stems(taskText)
        val best = SENTENCE.findAll(seg.text).map { it.value.trim() }
            .maxByOrNull { (stems(it) intersect w).size } ?: return null
        if ((stems(best) intersect w).size < 2 || !best.endsWith("?")) return null
        val me = known[seg.speakerId]
        return addressed(seg.text).filterNot { me != null && it.equals(me, true) }.singleOrNull()
    }

    /** Eigentlicher Name ohne Anredewort („Pani Nowak“ -> „Nowak“, „Yılmaz Bey“ -> „Yılmaz“). */
    fun surname(n: String): String =
        TITLE_FIRST.matchEntire(n)?.groupValues?.get(1) ?: TITLE_AFTER.matchEntire(n)?.groupValues?.get(1) ?: n
}
