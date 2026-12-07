package de.protokollki.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Erkennt eine dauerhaft zu leise Aufnahme (Handy zu weit weg), ohne bei Gesprächspausen Alarm zu geben.
 * Je 100-ms-Block wird der Pegel in dBFS gesammelt. Über die letzten 20 s zählt der laute Anteil (90. Perzentil,
 * also die Sprache) und der Abstand zum leisen Anteil (10. Perzentil, Raumrauschen): Nur wenn gesprochen wird
 * (Abstand mindestens [MIN_RANGE_DB]) und die Sprache trotzdem unter [QUIET_DB] bleibt, gilt die Aufnahme als
 * zu leise. Erst bei [LOUD_DB] verschwindet der Hinweis wieder (kein Flackern).
 * Testaufnahmen: normale Besprechungen −27 bis −19 dBFS, die leise, hallige Übergabe −37 bis −35 dBFS.
 */
class QuietDetector(private val blocksPerWindow: Int = 200) {
    private val window = ArrayDeque<Double>(blocksPerWindow + 1)
    private var sinceCheck = 0
    var tooQuiet = false
        private set

    /** Nimmt einen Block auf; true, wenn sich [tooQuiet] geändert hat. */
    fun add(buf: ShortArray, n: Int): Boolean = addDb(blockDb(buf, n))

    fun addDb(db: Double): Boolean {
        window.addLast(db)
        while (window.size > blocksPerWindow) window.removeFirst()
        if (window.size < blocksPerWindow || ++sinceCheck < 10) return false   // einmal je Sekunde prüfen
        sinceCheck = 0
        val sorted = window.sorted()
        val p90 = sorted[(sorted.size * 9) / 10]
        val p10 = sorted[sorted.size / 10]
        val speech = p90 - p10 >= MIN_RANGE_DB
        val next = when {
            tooQuiet -> p90 < LOUD_DB
            else -> speech && p90 < QUIET_DB
        }
        if (next == tooQuiet) return false
        tooQuiet = next
        return true
    }

    companion object {
        const val QUIET_DB = -36.0
        const val LOUD_DB = -32.0
        const val MIN_RANGE_DB = 12.0

        fun blockDb(buf: ShortArray, n: Int): Double {
            if (n <= 0) return -120.0
            var sum = 0.0
            for (i in 0 until n) { val s = buf[i].toDouble(); sum += s * s }
            val rms = sqrt(sum / n) / 32768.0
            return if (rms <= 1e-6) -120.0 else 20.0 * log10(rms)
        }
    }
}
