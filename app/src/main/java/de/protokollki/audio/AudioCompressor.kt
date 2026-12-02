package de.protokollki.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Komprimiert die Aufnahme (16 kHz mono PCM16 WAV) für das Senden an den Hausserver:
 * AAC-LC mit 32 kbit/s in einer .m4a-Datei. Das sind rund 15 MB statt 115 MB je Stunde
 * (wichtig unterwegs über 4G/5G) – die Spracherkennung wird dadurch nicht messbar schlechter
 * (gemessen mit Parakeet, siehe pc/tests/test_compressed_audio.py).
 *
 * AAC über MediaCodec + MediaMuxer läuft auf allen unterstützten Android-Versionen (Opus/Ogg
 * bräuchte Android 10). Die WAV-Datei wird stückweise gelesen, nie ganz in den Speicher.
 * Gegenstück: pc/pkpc/package.py liest audio.m4a und macht wieder 16-kHz-WAV daraus.
 */
object AudioCompressor {
    private const val TAG = "AudioCompressor"
    const val BIT_RATE = 32_000
    const val EXT = ".m4a"
    private const val TIMEOUT_US = 10_000L
    /** So lange darf der Encoder nichts tun, bevor abgebrochen wird (WAV wird dann gesendet). */
    private const val MAX_IDLE_LOOPS = 1_000   // ~10 s bei 10 ms je Versuch

    /** Abbruch durch den Nutzer (nicht mit „Encoder kaputt“ verwechseln: dann wird WAV gesendet). */
    class Cancelled : Exception("Abgebrochen")

    /**
     * Schreibt [src] als AAC nach [dst]. false: Quelle ist nicht 16 kHz mono PCM16 (Aufrufer sendet WAV).
     * [onProgress] (Anteil 0..1) -> false bricht ab ([Cancelled]). Andere Fehler werfen eine Exception;
     * [dst] ist dann gelöscht.
     */
    fun compress(src: File, dst: File, onProgress: (Float) -> Boolean = { true }): Boolean {
        if (!WavIO.isPcm16Mono16k(src.path)) return false
        val info = WavIO.checkedInfo(src)
        val total = (minOf(info.dataSize, src.length() - info.dataOffset) and 1L.inv()).coerceAtLeast(0L)
        if (total <= 0L) return false
        dst.parentFile?.mkdirs()
        dst.delete()
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var ok = false
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, WavIO.SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec = enc
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            val mux = MediaMuxer(dst.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var track = -1

            val bufInfo = MediaCodec.BufferInfo()
            val chunk = ByteArray(8 * 1024)        // 4096 Samples = 256 ms
            var queued = 0L                         // gelesene PCM-Bytes
            var inputDone = false
            var outputDone = false
            var idle = 0
            var lastReport = -1

            BufferedInputStream(FileInputStream(src), 64 * 1024).use { input ->
                skipFully(input, info.dataOffset)
                while (!outputDone) {
                    var progressed = false
                    if (!inputDone) {
                        val inIdx = enc.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            progressed = true
                            val inBuf = enc.getInputBuffer(inIdx) ?: throw IOException("Kein Eingabepuffer")
                            inBuf.clear()
                            val want = minOf(chunk.size.toLong(), inBuf.remaining().toLong(), total - queued).toInt() and 1.inv()
                            val n = if (want > 0) readFully(input, chunk, want) else 0
                            val pts = (queued / 2) * 1_000_000L / WavIO.SAMPLE_RATE
                            if (n <= 0) {
                                enc.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.put(chunk, 0, n)
                                enc.queueInputBuffer(inIdx, 0, n, pts, 0)
                                queued += n
                                val pct = (queued * 100 / total).toInt()
                                if (pct != lastReport) {
                                    lastReport = pct
                                    if (!onProgress(queued.toFloat() / total)) throw Cancelled()
                                }
                            }
                        }
                    }

                    val outIdx = enc.dequeueOutputBuffer(bufInfo, TIMEOUT_US)
                    when {
                        outIdx >= 0 -> {
                            progressed = true
                            val isConfig = bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (!isConfig && bufInfo.size > 0) {
                                if (!muxerStarted) throw IOException("Encoder liefert Daten vor dem Format")
                                val out = enc.getOutputBuffer(outIdx) ?: throw IOException("Kein Ausgabepuffer")
                                out.position(bufInfo.offset)
                                out.limit(bufInfo.offset + bufInfo.size)
                                mux.writeSampleData(track, out, bufInfo)
                            }
                            enc.releaseOutputBuffer(outIdx, false)
                            if (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            progressed = true
                            if (muxerStarted) throw IOException("Format des Encoders hat sich geändert")
                            track = mux.addTrack(enc.outputFormat)
                            mux.start()
                            muxerStarted = true
                        }
                        // INFO_TRY_AGAIN_LATER bzw. veraltetes OUTPUT_BUFFERS_CHANGED
                    }
                    idle = if (progressed) 0 else idle + 1
                    if (idle > MAX_IDLE_LOOPS) throw IOException("Encoder reagiert nicht")
                }
            }
            if (!muxerStarted) throw IOException("Encoder hat nichts geliefert")
            mux.stop()
            muxerStarted = false
            if (dst.length() <= 0L) throw IOException("Komprimierte Datei ist leer")
            ok = true
            Log.i(TAG, "Aufnahme komprimiert: ${src.length() / 1024} KB -> ${dst.length() / 1024} KB")
            return true
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            if (!ok) dst.delete()
        }
    }

    private fun skipFully(input: java.io.InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = input.skip(left)
            if (s <= 0) {
                if (input.read() < 0) throw IOException("WAV-Datei endet zu früh")
                left--
            } else {
                left -= s
            }
        }
    }

    /** Liest bis zu [len] Bytes (weniger nur am Dateiende). */
    private fun readFully(input: java.io.InputStream, buf: ByteArray, len: Int): Int {
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) break
            off += n
        }
        return off and 1.inv()
    }
}
