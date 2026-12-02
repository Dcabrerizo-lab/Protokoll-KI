package de.protokollki.audio

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Liest eine WAV-Datei (16 kHz / mono / PCM16), die gerade noch geschrieben wird ([WavWriter] während
 * der Aufnahme). [size] ist der Stand beim letzten [refresh]; nur ganze, bereits auf der Platte liegende
 * Samples zählen. Die Werte sind exakt dieselben wie über [MappedPcm16Audio] nach der Aufnahme (Sample / 32768).
 * Ohne android.*, damit per JVM-Unit-Test prüfbar.
 */
class GrowingWavAudio(private val file: File) : Audio16k, Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val dataOffset: Long
    private var bytes = ByteArray(0)

    @Volatile override var size: Int = 0
        private set

    init {
        val info = try {
            WavIO.checkedInfo(file)
        } catch (e: IOException) {
            raf.close(); throw e
        }
        if (info.format != 1 || info.channels != 1 || info.sampleRate != WavIO.SAMPLE_RATE || info.bitsPerSample != 16) {
            raf.close(); throw IOException("Nicht 16 kHz / mono / PCM16")
        }
        dataOffset = info.dataOffset
        refresh()
    }

    /** Liest die aktuelle Dateilänge; gibt die neue Sample-Anzahl zurück (wächst nur). */
    fun refresh(): Int {
        val samples = ((raf.length() - dataOffset).coerceAtLeast(0L) / 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (samples > size) size = samples
        return size
    }

    override fun floats(from: Int, to: Int): FloatArray {
        require(from in 0..to && to <= size) { "Bereich $from..$to außerhalb 0..$size" }
        val n = to - from
        val out = FloatArray(n)
        if (n == 0) return out
        synchronized(this) {
            if (bytes.size < n * 2) bytes = ByteArray(n * 2)
            raf.seek(dataOffset + from * 2L)
            raf.readFully(bytes, 0, n * 2)
            for (i in 0 until n) {
                val v = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
                out[i] = v / 32768f
            }
        }
        return out
    }

    /** Ansicht mit fester Länge [n] (≤ [size]): so sieht jede Rechnung genau denselben Stand. */
    fun limited(n: Int): Audio16k {
        val len = n.coerceIn(0, size)
        return object : Audio16k {
            override val size: Int = len
            override fun floats(from: Int, to: Int): FloatArray {
                require(to <= len) { "Bereich $from..$to außerhalb 0..$len" }
                return this@GrowingWavAudio.floats(from, to)
            }
        }
    }

    override fun close() {
        runCatching { raf.close() }
    }
}
