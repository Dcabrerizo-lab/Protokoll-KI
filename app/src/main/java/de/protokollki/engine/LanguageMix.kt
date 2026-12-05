package de.protokollki.engine

/**
 * Sprachwechsel in einer Besprechung (z. B. Gespräch mit Dolmetschen, Familie spricht Türkisch, Fachkraft
 * Deutsch): bei „Automatisch erkennen“ mit Sprachpaket wird die Sprache je Sprecher bestimmt (bis 30 s Sprache
 * vom Anfang und, bei viel Redezeit, vom Ende seiner Beiträge). Spricht ein Sprecher erkennbar zwei Sprachen
 * (Dolmetscherin), wird bei ihm je Abschnitt entschieden.
 *
 * Danach erkennt die Grundausstattung alle Abschnitte in ihren Sprachen ([Lang.whisper] = false; sie wechselt
 * die Sprache von selbst) und das Sprachpaket die übrigen, je Sprache mit vorgegebener Sprache.
 * Messung: scripts/bench/sprachen_bench.py (Modus mix, Aufnahmen de_tr_wechsel und de_pl_wechsel).
 */
object LanguageMix {
    /** Kürzere Abschnitte bekommen bei Sprechern mit zwei Sprachen die Sprache ihres Vorgängers. */
    const val MIN_CHUNK_SEC = 2f

    /** Redezeit, ab der zusätzlich das Ende der Beiträge eines Sprechers geprüft wird. */
    const val SECOND_SAMPLE_SEC = 60f

    data class Turn(val start: Float, val end: Float, val speaker: Int)

    /** Prüfstellen: je Sprecher eine oder zwei Gruppen von Ausschnitten (Anfang, ggf. Ende), je höchstens [maxSec]. */
    fun samples(turns: List<Turn>, maxSec: Float = 30f): Map<Int, List<List<Pair<Float, Float>>>> =
        turns.groupBy { it.speaker }.mapValues { (_, own) ->
            val sorted = own.sortedBy { it.start }.map { it.start to it.end }
            val total = sorted.sumOf { (a, b) -> (b - a).toDouble() }.toFloat()
            val first = LanguageId.speechPieces(sorted, maxSec)
            if (total < SECOND_SAMPLE_SEC) listOf(first)
            else {
                // vom Ende her: gespiegelt auswählen, dann wieder zeitlich ordnen
                val last = LanguageId.speechPieces(sorted.map { (a, b) -> -b to -a }, maxSec)
                    .map { (a, b) -> -b to -a }.sortedBy { it.first }
                listOf(first, last)
            }
        }.filterValues { groups -> groups.any { it.isNotEmpty() } }

    /**
     * Ergebnis der Prüfung: [bySpeaker] erkannte Sprache je Sprecher (erste Prüfstelle), [twoLanguages] Sprecher,
     * deren Prüfstellen verschiedene Sprachen ergaben. Gesprochene Sprachen nach Redezeit absteigend.
     */
    data class Plan(
        val bySpeaker: Map<Int, String>,
        val twoLanguages: Set<Int>,
        val languages: List<String>,
    ) {
        val mixed: Boolean get() = languages.size > 1
        val dominant: String? get() = languages.firstOrNull()
    }

    /**
     * Plan aus den erkannten Sprachen je Sprecher und Prüfstelle ([found], null = nichts erkannt). Nur Sprachen,
     * die auf dem Handy angeboten werden ([Lang.onPhone]); andere zählen als nicht erkannt.
     */
    fun plan(turns: List<Turn>, found: Map<Int, List<String?>>): Plan {
        val by = HashMap<Int, String>()
        val two = HashSet<Int>()
        for ((spk, list) in found) {
            val known = list.mapNotNull { code -> Lang.onPhone(code)?.code }
            if (known.isEmpty()) continue
            by[spk] = known.first()
            if (known.distinct().size > 1) two += spk
        }
        val seconds = HashMap<String, Float>()
        for (t in turns) {
            val l = by[t.speaker] ?: continue
            seconds[l] = (seconds[l] ?: 0f) + (t.end - t.start)
        }
        // Sprecher mit zwei Sprachen: beide Sprachen zählen
        for (spk in two) found[spk].orEmpty().mapNotNull { Lang.onPhone(it)?.code }.distinct()
            .forEach { seconds.putIfAbsent(it, 0f) }
        val langs = seconds.entries.sortedByDescending { it.value }.map { it.key }
        return Plan(by, two, langs)
    }

    /**
     * Sprache je Abschnitt: die des Sprechers; bei Sprechern mit zwei Sprachen aus [perChunk] (Erkennung je
     * Abschnitt, null = zu kurz oder nicht erkannt: Sprache des vorigen Abschnitts dieses Sprechers).
     * Sprecher ohne Ergebnis bekommen die häufigste Sprache.
     */
    fun chunkLanguages(chunks: List<Turn>, plan: Plan, perChunk: (Int) -> String? = { null }): List<String> {
        val fallback = plan.dominant ?: Lang.DE.code
        val previous = HashMap<Int, String>()
        return chunks.mapIndexed { i, c ->
            val own = plan.bySpeaker[c.speaker] ?: fallback
            val l = if (c.speaker in plan.twoLanguages) {
                Lang.onPhone(perChunk(i))?.code ?: previous[c.speaker] ?: own
            } else own
            previous[c.speaker] = l
            l
        }
    }

    /** Abschnitte, die bei Sprechern mit zwei Sprachen einzeln geprüft werden (lang genug). */
    fun needsCheck(chunks: List<Turn>, plan: Plan): List<Int> =
        chunks.indices.filter { chunks[it].speaker in plan.twoLanguages && chunks[it].end - chunks[it].start >= MIN_CHUNK_SEC }
}
