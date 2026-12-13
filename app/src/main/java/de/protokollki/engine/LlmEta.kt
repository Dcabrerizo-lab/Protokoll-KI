package de.protokollki.engine

/**
 * Ehrlicher Fortschritt und Restzeit, während das Sprachmodell das Protokoll schreibt (P2026-12-63).
 *
 * Bisher zählte der Balken beim Schreiben „erzeugte Tokens / Höchstlänge“ (2600): Protokolle sind meist viel kürzer,
 * der Balken blieb bei rund 60 % stehen und sprang am Ende auf 100 %. Jetzt:
 * - Lesen (Prompt): Tempo gemessen ab dem zweiten Block (vorberechnete Teile zählen nicht als Tempo).
 * - Schreiben: erwartete Antwortlänge [expected] aus der Transkriptlänge, Tempo gemessen; vor dem ersten Token
 *   das Schreibtempo des letzten Laufs ([writeRateHint]), sonst keine Restzeit (lieber keine als eine falsche).
 * - Anteil = verstrichene Zeit / (verstrichene + Restzeit), also zeitproportional; steigt nie rückwärts.
 * Ohne Android-Abhängigkeiten, per JVM-Test prüfbar ([now] einstellbar).
 */
class LlmEta(
    private val expected: Int,
    private val writeRateHint: Double? = lastWriteRate,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val start = now()
    private var readT0 = -1L
    private var readD0 = 0
    private var readRate = 0.0
    private var writeT0 = -1L
    private var writeRate = 0.0
    private var last = 0f

    /** Anteil 0..1 und Restzeit in Sekunden (null = unbekannt bzw. „gleich fertig“, siehe [almostDone]). */
    data class State(val fraction: Float, val remainingSec: Int?, val almostDone: Boolean)

    fun update(phase: Int, done: Int, total: Int): State {
        val t = now()
        val remaining: Double? = if (phase == 0) {
            if (readT0 < 0) { readT0 = t; readD0 = done }
            val dt = (t - readT0) / 1000.0
            if (dt >= 1.0 && done > readD0) readRate = (done - readD0) / dt
            val wr = writeRateHint ?: if (readRate > 0) readRate / DEFAULT_READ_WRITE_RATIO else 0.0
            if (readRate > 0 && wr > 0) (total - done).coerceAtLeast(0) / readRate + expected / wr else null
        } else {
            if (writeT0 < 0) writeT0 = t
            val dt = (t - writeT0) / 1000.0
            if (dt >= 2.0 && done >= 8) writeRate = done / dt
            val wr = if (writeRate > 0) writeRate else writeRateHint ?: 0.0
            if (wr > 0) (expected - done).coerceAtLeast(0) / wr else null
        }
        val elapsed = (t - start) / 1000.0
        val almost = phase != 0 && done >= expected
        var f = when {
            almost -> 0.97f + 0.02f * (1f - expected.toFloat() / done.coerceAtLeast(1))
            remaining != null && elapsed + remaining > 0 -> (elapsed / (elapsed + remaining)).toFloat()
            phase == 0 -> 0.3f * done / total.coerceAtLeast(1)          // Tempo noch unbekannt: vorsichtig
            else -> 0.3f + 0.6f * (done.toFloat() / expected.coerceAtLeast(1)).coerceAtMost(1f)
        }.coerceIn(0f, 0.99f)
        if (f < last) f = last
        last = f
        return State(f, remaining?.takeIf { !almost }?.let { Math.ceil(it).toInt() }, almost)
    }

    /** Am Ende des Schreibens aufrufen: Schreibtempo für die Schätzung des nächsten Laufs merken. */
    fun finish() {
        if (writeRate > 0) lastWriteRate = writeRate
    }

    companion object {
        /** Lesen ist auf dem Handy etwa 5–8-mal schneller als Schreiben (S23+, Qwen3 4B); nur bis zum ersten Token. */
        const val DEFAULT_READ_WRITE_RATIO = 6.0

        /** Schreibtempo (Tokens/s) des letzten Laufs; die App speichert es zwischen Starts. */
        @Volatile var lastWriteRate: Double? = null

        /**
         * Erwartete Länge der Antwort (Protokoll + Aufgaben als JSON) in Tokens: wächst mit dem Transkript,
         * höchstens [max] (die feste Obergrenze der Antwort).
         */
        fun expectedAnswer(transcriptTokens: Int, max: Int): Int =
            (350 + transcriptTokens / 4).coerceIn(minOf(400, max), max)

        /** Anzeige der Restzeit (deutscher Schlüssel der Übersetzungstabellen + Zahl), null = nichts anzeigen. */
        fun label(s: State): Pair<String, Int?>? = when {
            s.almostDone -> "gleich fertig" to null
            s.remainingSec == null -> null
            s.remainingSec < 60 -> "noch unter 1 Min." to null
            else -> "noch etwa {0} Min." to (s.remainingSec + 30) / 60
        }
    }
}
