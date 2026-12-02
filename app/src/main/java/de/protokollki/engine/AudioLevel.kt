package de.protokollki.engine

import de.protokollki.audio.Audio16k
import de.protokollki.audio.FloatAudio
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pegelangleich vor der Sprechererkennung. Sehr leise Aufnahmen (Handy weit weg) führten sonst
 * zu zu vielen erkannten Sprechern. Gemessen wird der Pegel der lauteren Hälfte der Abschnitte
 * (also der Sprache, nicht der Pausen); er wird auf etwa -20 dBFS gebracht, höchstens 100-fach
 * verstärkt, Spitzen werden begrenzt. Auf Testaufnahmen (2 bis 6 Sprecher, laut, leise, Lärm)
 * sank der Fehler der Sprecherzahl damit von 7 auf 6, bei leisen Aufnahmen von 5/3 auf 3/3.
 */
object AudioLevel {
    const val FRAME = 400               // 25 ms bei 16 kHz
    private const val TARGET_RMS = 0.1f
    private const val MAX_GAIN = 100f

    fun gain(samples: FloatArray): Float = gain(FloatAudio(samples))

    /**
     * Wie [gain], liest das Audio aber abschnittsweise (für lange Aufnahmen direkt aus der Datei).
     * Zusatzspeicher: ein Float je 25-ms-Rahmen (2 h ≈ 1,2 MB).
     */
    fun gain(audio: Audio16k): Float {
        val frames = audio.size / FRAME
        if (frames == 0) return 1f
        val rms = FloatArray(frames)
        val framesPerBlock = 4096
        var f = 0
        while (f < frames) {
            val n = minOf(framesPerBlock, frames - f)
            val block = audio.floats(f * FRAME, (f + n) * FRAME)
            for (k in 0 until n) rms[f + k] = frameRms(block, k * FRAME)
            f += n
        }
        return gainFromFrameRms(rms, frames)
    }

    /** Pegel (RMS) eines 25-ms-Rahmens ab [offset]. Gemeinsam mit der Live-Mitschrift, damit beide exakt gleich rechnen. */
    fun frameRms(block: FloatArray, offset: Int): Float {
        var e = 0.0
        for (i in offset until offset + FRAME) e += block[i] * block[i]
        return sqrt(e / FRAME).toFloat()
    }

    /** Verstärkung aus den ersten [count] Rahmen-Pegeln (lautere Hälfte auf [TARGET_RMS]). */
    fun gainFromFrameRms(rms: FloatArray, count: Int): Float {
        if (count <= 0) return 1f
        val sorted = rms.copyOf(count).also { it.sort() }
        val median = sorted[count / 2]
        var sum = 0.0
        var n = 0
        for (i in 0 until count) { val v = rms[i]; if (v >= median) { sum += v; n++ } }
        if (n == 0) return 1f
        val level = (sum / n).toFloat().coerceAtLeast(1e-5f)
        return (TARGET_RMS / level).coerceAtMost(MAX_GAIN)
    }

    /** Rasterweite für [rasterGain] in dB. */
    const val GAIN_STEP_DB = 2f

    /**
     * Verstärkung für die Spracherkennung, auf [GAIN_STEP_DB] gerastert (höchstens 1 dB neben [gain]). So
     * kommt die Live-Mitschrift, die die Verstärkung während der Aufnahme nur schätzen kann, fast immer auf
     * denselben Wert wie die Verarbeitung der fertigen Aufnahme, und ihre Fenster lassen sich unverändert
     * übernehmen (60-min-Testsitzung: 178 von 182 Fenstern schon beim ersten Mal). Wortfehler auf 18
     * Testszenarien: exakt 23,3 %, gerastert 23,1 % (Messung 02.12.); um 0 dB (Normalpegel) bleibt es unverstärkt.
     */
    fun rasterGain(g: Float): Float {
        if (g <= 0f) return 1f
        val steps = Math.round(20.0 * log10(g.toDouble()) / GAIN_STEP_DB)
        if (steps == 0L) return 1f
        return Math.pow(10.0, steps * GAIN_STEP_DB / 20.0).toFloat().coerceAtMost(MAX_GAIN)
    }

    /** Verstärkt [samples] an Ort und Stelle (kein zweites Array). Gibt [samples] zurück. */
    fun applyGain(samples: FloatArray, g: Float): FloatArray {
        if (g in 0.9f..1.1f) return samples
        for (i in samples.indices) samples[i] = (samples[i] * g).coerceIn(-1f, 1f)
        return samples
    }

    /** Pegel, ab dem ein Rahmen als Sprache zählt (-42 dBFS, nach der Verstärkung). */
    private const val SPEECH_RMS = 0.0079f

    /** Sekunden mit Sprache (Rahmen über [SPEECH_RMS]) in [samples] von Index [from] bis [to]. */
    fun speechSeconds(samples: FloatArray, from: Int, to: Int): Float {
        var n = 0
        var i = from.coerceAtLeast(0)
        val end = to.coerceAtMost(samples.size)
        while (i + FRAME <= end) { if (frameRms(samples, i) > SPEECH_RMS) n++; i += FRAME }
        return n * FRAME / 16000f
    }

    fun normalize(samples: FloatArray): FloatArray {
        val g = gain(samples)
        if (g in 0.9f..1.1f) return samples
        return FloatArray(samples.size) { (samples[it] * g).coerceIn(-1f, 1f) }
    }
}
