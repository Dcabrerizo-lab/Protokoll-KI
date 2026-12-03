package de.protokollki.engine

import de.protokollki.audio.Audio16k
import de.protokollki.audio.WavWriter
import java.io.File
import kotlin.math.log10

/**
 * Sprachverbesserung bei Lärm vor der Spracherkennung (gleich in pc/pkpc/enhance.py).
 *
 * Nur bei Bedarf: [snrDb] schätzt aus den 25-ms-Rahmen, wie weit die lauten (Sprache) über den leisen
 * (Störgeräusch) liegen. Unter [SNR_LIMIT] dB (Café, Straße, Fernmikrofon mit Hall und Lärm) wird die
 * Aufnahme mit DPDFNet (Apache-2.0, 8,8 MB, über sherpa-onnx) in Blöcken entrauscht und die Spracherkennung
 * liest die entrauschte Fassung. Saubere Aufnahmen bleiben unverändert und kosten keine Zeit.
 * Die Sprechererkennung bleibt beim Original (Stimm-Vektoren leiden unter den Filterspuren).
 */
object SpeechEnhancer {
    /** Modelldatei unter models/ (optional: fehlt sie, wird nicht entrauscht). */
    const val MODEL = ModelCatalog.ENHANCER
    const val SNR_LIMIT = 18f
    const val BLOCK_SEC = 30f
    const val OVERLAP_SEC = 0.5f
    /** Höchste Dämpfung des Störgeräuschs (dB). Volle Dämpfung hinterließ Filterspuren, die die Erkennung störten. */
    const val ATTENUATION_LIMIT_DB = 12f
    private const val FRAME = AudioLevel.FRAME

    /**
     * Abstand (dB) der Rahmenenergie zwischen lauten (90. Perzentil) und leisen (10. Perzentil) 25-ms-Rahmen.
     * Liest das Audio abschnittsweise; Zusatzspeicher ein Float je Rahmen. Unter 20 Rahmen: 99 (nie entrauschen).
     */
    fun snrDb(audio: Audio16k): Float {
        val frames = audio.size / FRAME
        if (frames < 20) return 99f
        val e = DoubleArray(frames)
        val perBlock = 4096
        var f = 0
        while (f < frames) {
            val n = minOf(perBlock, frames - f)
            val block = audio.floats(f * FRAME, (f + n) * FRAME)
            for (k in 0 until n) {
                var s = 0.0
                for (i in k * FRAME until (k + 1) * FRAME) s += block[i].toDouble() * block[i]
                e[f + k] = s / FRAME
            }
            f += n
        }
        e.sort()
        val lo = e[(0.1 * (frames - 1)).toInt()] + 1e-12
        val hi = e[(0.9 * (frames - 1)).toInt()] + 1e-12
        return (10 * log10(hi / lo)).toFloat()
    }

    fun needed(snr: Float): Boolean = snr < SNR_LIMIT

    /** Modell liegt vor (ältere Installationen haben es nicht, dann bleibt alles wie bisher). */
    fun available(): Boolean = runCatching { ModelManager.file(MODEL).let { it.isFile && it.length() > 0 } }.getOrDefault(false)

    /**
     * Pegelangleich ([AudioLevel.gain]), dann blockweise [denoise] (Blöcke [BLOCK_SEC] s, [OVERLAP_SEC] s
     * Überblendung) und Ausgabe an [sink] (fortlaufend, jedes Sample genau einmal). Nie die ganze Aufnahme im
     * Speicher. false, wenn [onProgress] abbricht.
     */
    fun enhance(
        audio: Audio16k,
        denoise: (FloatArray) -> FloatArray,
        sink: (FloatArray) -> Unit,
        onProgress: (Float) -> Boolean = { true },
    ): Boolean {
        val gain = AudioLevel.gain(audio)
        val block = (BLOCK_SEC * 16000).toInt()
        val ov = (OVERLAP_SEC * 16000).toInt()
        var tail: FloatArray? = null     // letzte [ov] Samples des vorigen Blocks (noch nicht ausgegeben)
        var pos = 0
        while (pos < audio.size) {
            val a = maxOf(0, pos - ov)
            val b = minOf(audio.size, pos + block)
            val raw = AudioLevel.applyGain(audio.floats(a, b), gain)
            val got = denoise(raw)
            val y = if (got.size >= b - a) got else got.copyOf(b - a)
            var start = 0
            val prev = tail
            if (prev != null && a < pos) {
                val k = pos - a
                val mixed = FloatArray(k) { i ->
                    val w = (i + 0.5f) / k
                    prev[i] * (1 - w) + y[i] * w
                }
                sink(mixed)
                start = k
            }
            // Ende zurückhalten, damit der nächste Block darüber blenden kann
            val keep = if (b < audio.size) minOf(ov, b - a - start) else 0
            val end = b - a - keep
            if (end > start) sink(y.copyOfRange(start, end))
            tail = if (keep > 0) y.copyOfRange(end, b - a) else null
            pos = b
            if (!onProgress(pos.toFloat() / audio.size)) return false
        }
        return true
    }

    /**
     * Entrauscht [audio] in die WAV-Datei [out] (16 kHz, PCM16). Lädt das Modell nur für diese Dauer.
     * false bei Abbruch (Datei wird dann gelöscht).
     */
    fun enhanceToFile(audio: Audio16k, out: File, threads: Int, onProgress: (Float) -> Boolean): Boolean {
        val den = com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser(
            config = com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig(
                model = com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig(
                    dpdfnet = com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig(
                        model = ModelManager.file(MODEL).absolutePath,
                        attenuationLimitDb = ATTENUATION_LIMIT_DB,
                    ),
                    numThreads = threads,
                ),
            ),
        )
        var ok = false
        try {
            WavWriter(out).use { w ->
                var shorts = ShortArray(0)
                ok = enhance(audio, denoise = { x ->
                    val r = den.run(x, 16000)
                    if (r.sampleRate == 16000) r.samples else x   // anderes Modell: unverändert lassen
                }, sink = { y ->
                    if (shorts.size < y.size) shorts = ShortArray(y.size)
                    for (i in y.indices) shorts[i] = (y[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    w.write(shorts, y.size)
                }, onProgress = onProgress)
            }
        } finally {
            den.release()
            if (!ok) out.delete()
        }
        return ok
    }
}
