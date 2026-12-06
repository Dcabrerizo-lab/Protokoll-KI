package de.protokollki.engine

import de.protokollki.audio.Audio16k
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Zu viele Sprecher in halligen Räumen: Nachhall schätzen und Sprecher gezielt zusammenlegen (wortgleich mit
 * pc/pkpc/sprecher.py, geprüft über app/src/test/resources/namen_paritaet.json).
 *
 * Hall verschmiert die Stimme; die Sprechererkennung teilt eine Person dann auf mehrere Sprecher auf
 * (Testbesprechung mit Raumhall: 7–10 statt 5 Sprecher). Globale Clusterschwellen brachten früher keinen
 * gleichbleibenden Gewinn, darum gezielt:
 * 1. [hall]: steilste Abklingflanken nach Sprachende (5-%-Quantil der Steigung über 100 ms im 10-ms-
 *    Energieverlauf) → Nachhallzeit ≈ 60 dB / Steigung; daraus die Hallstärke [strength] 0 (bis 0,45 s) … 1 (ab 0,8 s).
 * 2. [mergePlan]: Sprecher mit Stimm-Mittelwerten ähnlicher als 0,80 − 0,25·h werden eins, Kleinstsprecher
 *    (unter 3 % der Redezeit, höchstens 15 s) gehen zum ähnlichsten Sprecher ab 0,45.
 * Messung (asr_diar_bench.py --consolidate, 33 Szenarien): Abweichung der Sprecherzahl 0,33 → 0,12, DER 6,7 → 5,6 %,
 * kein Szenario schlechter.
 */
object SpeakerMerge {
    const val RATE = 16000
    private const val FRAME = 320
    private const val HOP = 160
    private const val WIN = 10
    private const val QUANTIL = 0.05
    private const val MIN_FLANKEN = 200
    private const val HALL_AB = 0.45
    private const val HALL_BREITE = 0.35
    const val SCHWELLE = 0.80
    const val SCHWELLE_HALL = 0.25
    private const val KLEIN_ANTEIL = 0.03
    private const val KLEIN_MAX = 15.0
    private const val KLEIN_AEHNLICH = 0.45
    private const val MIN_EMB_SEC = 1.0
    private const val MAX_EMB_SEC = 20.0

    data class Turn(val start: Double, val end: Double, val speaker: Int)

    /** Quantil wie numpy (linear zwischen den Nachbarn) auf einem sortierten Feld. */
    fun percentile(sorted: DoubleArray, q: Double): Double {
        val n = sorted.size
        if (n == 0) return 0.0
        val pos = (n - 1) * q
        val lo = floor(pos).toInt()
        val hi = minOf(lo + 1, n - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    /** Energie (dB) je 20-ms-Rahmen im 10-ms-Raster nach Hochpass (Differenz benachbarter Werte), blockweise gelesen. */
    fun frameEnergies(audio: Audio16k): DoubleArray {
        val n = (audio.size - FRAME) / HOP
        if (n <= 0) return DoubleArray(0)
        val hops = DoubleArray(n + 1)          // Summe der Quadrate je 10-ms-Stück
        var prev = 0.0
        val block = HOP * 1000
        var pos = 0
        val limit = (n + 1) * HOP
        while (pos < limit) {
            val end = minOf(limit, pos + block, audio.size)
            if (end <= pos) break
            val x = audio.floats(pos, end)
            for (i in x.indices) {
                val v = x[i].toDouble()
                val d = v - prev
                prev = v
                hops[(pos + i) / HOP] += d * d
            }
            pos = end
        }
        return DoubleArray(n) { 10.0 * log10((hops[it] + hops[it + 1]) / FRAME + 1e-10) }
    }

    /** (Nachhallschätzung in s, Zahl der Flanken) aus dem Energieverlauf; 0 bei zu wenig Daten. */
    fun hallFromEnergies(e: DoubleArray): Pair<Double, Int> {
        val n = e.size
        if (n < 100) return 0.0 to 0
        val s = e.sortedArray()
        val top = percentile(s, 0.95)
        val floorDb = percentile(s, 0.05)
        val t = DoubleArray(WIN) { (it - (WIN - 1) / 2.0) * HOP / RATE }
        val tt = t.sumOf { it * it }
        val slopes = ArrayList<Double>()
        for (i in 0 until n - WIN) {
            if (e[i] < top - 20 || e[i + WIN - 1] < floorDb + 6) continue
            var mean = 0.0
            for (k in 0 until WIN) mean += e[i + k]
            mean /= WIN
            var sl = 0.0
            for (k in 0 until WIN) sl += t[k] * (e[i + k] - mean)
            sl /= tt
            if (sl < 0) slopes += sl
        }
        if (slopes.size < 20) return 0.0 to slopes.size
        val q = percentile(slopes.toDoubleArray().also { it.sort() }, QUANTIL)
        return (if (q < 0) -60.0 / q else 0.0) to slopes.size
    }

    fun hall(audio: Audio16k): Pair<Double, Int> = hallFromEnergies(frameEnergies(audio))

    /** Hallstärke 0 … 1. */
    fun strength(rt: Double, flanks: Int): Double =
        if (flanks < MIN_FLANKEN) 0.0 else ((rt - HALL_AB) / HALL_BREITE).coerceIn(0.0, 1.0)

    private fun unit(v: DoubleArray): DoubleArray {
        val n = sqrt(v.sumOf { it * it })
        return if (n > 1e-9) DoubleArray(v.size) { v[it] / n } else DoubleArray(v.size)
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var s = 0.0
        for (i in 0 until minOf(a.size, b.size)) s += a[i] * b[i]
        return s
    }

    /** Abschnitte, deren Stimm-Vektor gebraucht wird: je Sprecher die längsten ab 1 s, zusammen bis 20 s. */
    fun pick(turns: List<Turn>): List<Int> {
        val by = LinkedHashMap<Int, MutableList<Int>>()
        for ((i, t) in turns.withIndex()) if (t.end - t.start >= MIN_EMB_SEC) by.getOrPut(t.speaker) { mutableListOf() } += i
        val out = mutableListOf<Int>()
        for (idx in by.values) {
            val sorted = idx.sortedWith(compareBy({ -(turns[it].end - turns[it].start) }, { it }))
            var tot = 0.0
            for (i in sorted) {
                if (tot >= MAX_EMB_SEC) break
                out += i
                tot += turns[i].end - turns[i].start
            }
        }
        return out.sorted()
    }

    /** Sprecher → Ziel-Sprecher. [embs]: Stimm-Vektor je Abschnittsindex (aus [pick]). */
    fun mergePlan(turns: List<Turn>, embs: Map<Int, DoubleArray>, h: Double, minSpeakers: Int = 0): Map<Int, Int> {
        val talkAll = LinkedHashMap<Int, Double>()
        for (t in turns) talkAll[t.speaker] = (talkAll[t.speaker] ?: 0.0) + (t.end - t.start)
        val total = talkAll.values.sum()
        val units = embs.mapValues { unit(it.value) }
        val mapping = HashMap<Int, Int>()
        fun target(k0: Int): Int { var k = k0; while (k in mapping) k = mapping.getValue(k); return k }
        while (true) {
            val cent = HashMap<Int, DoubleArray>()
            val talk = HashMap<Int, Double>()
            for ((i, t) in turns.withIndex()) {
                val k = target(t.speaker)
                talk[k] = (talk[k] ?: 0.0) + (t.end - t.start)
                val u = units[i] ?: continue
                val w = t.end - t.start
                val c = cent.getOrPut(k) { DoubleArray(u.size) }
                for (j in u.indices) c[j] += u[j] * w
            }
            val keys = talk.keys.sorted().filter { it in cent }
            if (keys.size < 2 || talk.size <= maxOf(1, minSpeakers)) break
            val uc = keys.associateWith { unit(cent.getValue(it)) }
            var best = -2.0
            var pa = -1
            var pb = -1
            for (a in keys.indices) for (b in a + 1 until keys.size) {
                val sim = dot(uc.getValue(keys[a]), uc.getValue(keys[b]))
                if (sim > best + 1e-12) { best = sim; pa = keys[a]; pb = keys[b] }
            }
            val keep: Int
            val gone: Int
            if (best >= SCHWELLE - SCHWELLE_HALL * h) {
                if (talk.getValue(pa) >= talk.getValue(pb)) { keep = pa; gone = pb } else { keep = pb; gone = pa }
            } else {
                val limit = minOf(KLEIN_MAX, KLEIN_ANTEIL * total)
                val small = keys.filter { talk.getValue(it) < limit }
                if (small.isEmpty()) break
                gone = small.minWith(compareBy({ talk.getValue(it) }, { it }))
                keep = keys.filter { it != gone }.maxWith(compareBy({ dot(uc.getValue(it), uc.getValue(gone)) }, { -it }))
                if (dot(uc.getValue(keep), uc.getValue(gone)) < KLEIN_AEHNLICH) break
            }
            mapping[gone] = keep
        }
        return talkAll.keys.associateWith { target(it) }.filter { (k, v) -> k != v }
    }

    /** Sprecher umbenennen und nach erstem Auftreten neu nummerieren. */
    fun apply(turns: List<Turn>, mapping: Map<Int, Int>): List<Turn> {
        val remap = LinkedHashMap<Int, Int>()
        return turns.map { t ->
            val k = mapping[t.speaker] ?: t.speaker
            t.copy(speaker = remap.getOrPut(k) { remap.size })
        }
    }

    /** Zusammengelegte Abschnitte und die Zuordnung; [embed] liefert den Stimm-Vektor eines Zeitraums (oder null). */
    fun consolidate(turns: List<Turn>, embed: (Double, Double) -> FloatArray?, h: Double, minSpeakers: Int = 0): Pair<List<Turn>, Map<Int, Int>> {
        if (turns.map { it.speaker }.distinct().size < 2) return turns to emptyMap()
        val embs = HashMap<Int, DoubleArray>()
        for (i in pick(turns)) {
            val v = embed(turns[i].start, turns[i].end) ?: continue
            if (v.isNotEmpty()) embs[i] = DoubleArray(v.size) { v[it].toDouble() }
        }
        val plan = mergePlan(turns, embs, h, minSpeakers)
        return (if (plan.isEmpty()) turns else apply(turns, plan)) to plan
    }
}
