package de.protokollki.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Log-Mel-Merkmale für Whisper, genau wie faster-whisper/pc/pkpc/whisper_prompt.py (geprüft mit
 * Golden-Dateien, WhisperMelTest): 30-s-Fenster (Rest Stille), Hann-Fenster 400, Schritt 160,
 * Slaney-Mel-Filter (80 Bänder bei small, 128 bei large-v3/turbo), log10, Dynamik 8, (x + 4) / 4.
 * Reine Logik, ohne android.*.
 */
object WhisperMel {
    const val RATE = 16000
    const val N_FFT = 400
    const val HOP = 160
    const val MAX_FRAMES = 3000
    private const val CHUNK = MAX_FRAMES * HOP
    private const val BINS = N_FFT / 2 + 1

    /**
     * Kurzes Encoder-Fenster wie in der Messung (fach_rescore.py --short): nur so viele Rahmen wie der
     * Ausschnitt plus 1 s, gerade Zahl. Der Encoder rechnet dann 3–6-mal schneller als über 30 s.
     */
    fun shortFrames(samples: Int): Int = min(MAX_FRAMES, (samples / HOP + 100) / 2 * 2)

    private val filterCache = HashMap<Int, Array<FloatArray>>()

    /** Mel-Filterbank [nMels][201] (Slaney, wie librosa/Whisper), als float32 wie in der Referenz. */
    fun filters(nMels: Int): Array<FloatArray> = synchronized(filterCache) {
        filterCache.getOrPut(nMels) { makeFilters(nMels) }
    }

    private fun makeFilters(nMels: Int): Array<FloatArray> {
        val binHz = 1.0 / (N_FFT * (1.0 / RATE))   // wie numpy.fft.rfftfreq
        val fftFreqs = DoubleArray(BINS) { it * binHz }
        val maxMel = 45.245640471924965
        val step = maxMel / (nMels + 1)
        val mels = DoubleArray(nMels + 2) { if (it == nMels + 1) maxMel else it * step }   // wie numpy.linspace
        val fSp = 200.0 / 3
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        val freqs = DoubleArray(nMels + 2) { i ->
            if (mels[i] >= minLogMel) minLogHz * exp(logStep * (mels[i] - minLogMel)) else fSp * mels[i]
        }
        return Array(nMels) { m ->
            val fdLow = freqs[m + 1] - freqs[m]
            val fdHigh = freqs[m + 2] - freqs[m + 1]
            val enorm = 2.0 / (freqs[m + 2] - freqs[m])
            FloatArray(BINS) { k ->
                val lower = -(freqs[m] - fftFreqs[k]) / fdLow
                val upper = (freqs[m + 2] - fftFreqs[k]) / fdHigh
                (max(0.0, min(lower, upper)) * enorm).toFloat()
            }
        }
    }

    private val window = DoubleArray(N_FFT) { (0.5 - 0.5 * cos(2.0 * PI * it / N_FFT)).toFloat().toDouble() }

    /**
     * Log-Mel über die ersten [frames] Rahmen des auf 30 s aufgefüllten Signals [x] (höchstens 30 s
     * werden verwendet). Ergebnis zeilenweise [nMels, frames] (wie der Encoder-Eingang „mel“).
     */
    fun logMel(x: FloatArray, nMels: Int, frames: Int = MAX_FRAMES): FloatArray {
        require(frames in 1..MAX_FRAMES)
        val n = min(x.size, CHUNK)
        val fb = filters(nMels)
        val fft = Fft400.get()
        val re = DoubleArray(N_FFT)
        val power = DoubleArray(BINS)
        val out = FloatArray(nMels * frames)
        var maxLog = Double.NEGATIVE_INFINITY
        val logs = DoubleArray(nMels * frames)
        for (f in 0 until frames) {
            val start = f * HOP - N_FFT / 2
            for (i in 0 until N_FFT) re[i] = sample(x, n, start + i) * window[i]
            fft.powerSpectrum(re, power)
            for (m in 0 until nMels) {
                val w = fb[m]
                var s = 0.0
                for (k in 0 until BINS) s += w[k] * power[k]
                val lg = log10(max(s, 1e-10))
                logs[m * frames + f] = lg
                if (lg > maxLog) maxLog = lg
            }
        }
        // Rahmen außerhalb des berechneten Bereichs sind Stille (log10(1e-10) = -10) und ändern das Maximum nicht
        if (frames < MAX_FRAMES) maxLog = max(maxLog, -10.0)
        val floor = maxLog - 8.0
        for (i in logs.indices) out[i] = ((max(logs[i], floor) + 4.0) / 4.0).toFloat()
        return out
    }

    /** Signal auf 30 s mit Nullen aufgefüllt, an beiden Enden gespiegelt (numpy „reflect“, Rand 200). */
    private fun sample(x: FloatArray, n: Int, idx: Int): Double {
        var i = idx
        if (i < 0) i = -i
        if (i >= CHUNK) i = 2 * (CHUNK - 1) - i
        return if (i < n) x[i].toDouble() else 0.0
    }

    /** Schnelle Fourier-Transformation der Länge 400 (gemischte Basis 2·2·2·2·5·5), reelles Eingangssignal. */
    private class Fft400 {
        private val cosT = DoubleArray(N_FFT) { cos(2.0 * PI * it / N_FFT) }
        private val sinT = DoubleArray(N_FFT) { -sin(2.0 * PI * it / N_FFT) }
        private val factors = intArrayOf(2, 2, 2, 2, 5, 5)
        private val bufRe = Array(factors.size + 1) { DoubleArray(N_FFT) }
        private val bufIm = Array(factors.size + 1) { DoubleArray(N_FFT) }
        private val outRe = DoubleArray(N_FFT)
        private val outIm = DoubleArray(N_FFT)
        private val zero = DoubleArray(N_FFT)

        fun powerSpectrum(x: DoubleArray, power: DoubleArray) {
            rec(x, zero, 0, 1, N_FFT, outRe, outIm, 0, 0)
            for (k in 0 until BINS) power[k] = outRe[k] * outRe[k] + outIm[k] * outIm[k]
        }

        /** DFT der Länge [n] über inRe/inIm[off + j·stride] nach outRe/outIm[outOff …]. */
        private fun rec(inRe: DoubleArray, inIm: DoubleArray, off: Int, stride: Int, n: Int,
                        oRe: DoubleArray, oIm: DoubleArray, outOff: Int, depth: Int) {
            if (n == 1) {
                oRe[outOff] = inRe[off]; oIm[outOff] = inIm[off]
                return
            }
            val p = factors[depth]
            val m = n / p
            val tRe = bufRe[depth]
            val tIm = bufIm[depth]
            // Teil-DFTs der Länge m (jedes p-te Element) nach t[outOff + r·m …]
            for (r in 0 until p) rec(inRe, inIm, off + r * stride, stride * p, m, tRe, tIm, outOff + r * m, depth + 1)
            val step = N_FFT / n
            for (k in 0 until n) {
                var sRe = 0.0
                var sIm = 0.0
                val km = k % m
                for (r in 0 until p) {
                    val a = tRe[outOff + r * m + km]
                    val b = tIm[outOff + r * m + km]
                    val t = (r * k % n) * step
                    val c = cosT[t]
                    val s = sinT[t]
                    sRe += a * c - b * s
                    sIm += a * s + b * c
                }
                oRe[outOff + k] = sRe
                oIm[outOff + k] = sIm
            }
        }

        companion object {
            private val local = ThreadLocal.withInitial { Fft400() }
            fun get(): Fft400 = local.get()!!
        }
    }
}
