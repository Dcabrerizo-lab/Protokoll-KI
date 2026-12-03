package de.protokollki.export

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import de.protokollki.audio.WavIO
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.CancellationException

/** Formate zum Teilen der Aufnahme. */
enum class AudioFormat(val label: String, val hint: String, val ext: String, val mime: String) {
    M4A("M4A (komprimiert)", "AAC, ca. 15 MB je Stunde", "m4a", "audio/mp4"),
    WAV("WAV (Original)", "unkomprimiert, ca. 115 MB je Stunde", "wav", "audio/wav"),
}

/**
 * Aufnahme als M4A (AAC-LC über MediaCodec/MediaMuxer, offline) oder als WAV-Kopie nach
 * cacheDir/exports/. Blockierend – nur aus einem Hintergrund-Thread aufrufen.
 */
object AudioExport {

    /** Bitrate für Sprache in 16 kHz mono: klar verständlich bei ~15 MB je Stunde. */
    const val BIT_RATE = 32_000

    /** Teilbar, wenn die Aufnahme abgeschlossen ist und die Datei noch existiert. */
    fun available(m: Meeting): Boolean =
        !m.audioDeleted && m.importedFrom == null && m.status != MeetingStatus.RECORDING &&
            m.audioFile.isNotBlank() && File(m.audioFile).let { it.isFile && it.length() > 44 }

    /**
     * Schreibt [src] (WAV) im Format [f] nach [dst]. [progress] erhält 0..1, [cancelled] wird
     * regelmäßig abgefragt (dann [CancellationException], die Zieldatei wird entfernt).
     */
    fun write(
        src: File,
        dst: File,
        f: AudioFormat,
        tmpDir: File,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ) {
        try {
            when (f) {
                AudioFormat.WAV -> copy(src, dst, progress, cancelled)
                AudioFormat.M4A -> encodeM4a(src, dst, tmpDir, progress, cancelled)
            }
        } catch (e: Throwable) {
            dst.delete()
            throw e
        }
    }

    private fun copy(src: File, dst: File, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val total = src.length().coerceAtLeast(1)
        var done = 0L
        FileInputStream(src).use { input ->
            dst.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    if (cancelled()) throw CancellationException()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    progress(done.toFloat() / total)
                }
            }
        }
    }

    private fun encodeM4a(src: File, dst: File, tmpDir: File, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        // Eingabe als 16 kHz / mono / PCM16 (Aufnahmen der App sind das bereits)
        var converted: File? = null
        val pcmFile = if (WavIO.isPcm16Mono16k(src.path)) src else {
            File(tmpDir, "audio-export-${System.nanoTime()}.wav").also {
                converted = it
                WavIO.convertToPcm16Mono16k(src, it)
            }
        }
        try {
            val info = WavIO.readInfo(pcmFile)
            encodePcm16(pcmFile, info.dataOffset, info.dataSize, dst, progress, cancelled)
        } finally {
            converted?.delete()
        }
    }

    private fun encodePcm16(
        file: File, offset: Long, size: Long, dst: File,
        progress: (Float) -> Unit, cancelled: () -> Boolean,
    ) {
        val rate = WavIO.SAMPLE_RATE
        if (size < 2) throw IOException("Die Aufnahme ist leer.")
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val mux = MediaMuxer(dst.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var track = -1
            val bufInfo = MediaCodec.BufferInfo()
            val input = BufferedInputStream(FileInputStream(file), 64 * 1024)
            input.use { inp ->
                var toSkip = offset
                while (toSkip > 0) {
                    val s = inp.skip(toSkip)
                    if (s <= 0) throw IOException("WAV-Datei ist beschädigt")
                    toSkip -= s
                }
                val total = size - (size and 1L)
                var fed = 0L
                var inputDone = false
                var outputDone = false
                val chunk = ByteArray(8 * 1024)
                while (!outputDone) {
                    if (cancelled()) throw CancellationException()
                    if (!inputDone) {
                        val idx = codec.dequeueInputBuffer(10_000)
                        if (idx >= 0) {
                            val buf = codec.getInputBuffer(idx)!!
                            buf.clear()
                            val want = minOf(minOf(chunk.size, buf.remaining()).toLong(), total - fed).toInt() and 1.inv()
                            var n = 0
                            while (n < want) {
                                val r = inp.read(chunk, n, want - n)
                                if (r < 0) break
                                n += r
                            }
                            n = n and 1.inv()
                            val ptsUs = fed / 2 * 1_000_000L / rate
                            if (n <= 0) {
                                codec.queueInputBuffer(idx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                buf.put(chunk, 0, n)
                                fed += n
                                codec.queueInputBuffer(idx, 0, n, ptsUs, 0)
                                progress((fed.toFloat() / total).coerceAtMost(0.99f))
                            }
                        }
                    }
                    var out = codec.dequeueOutputBuffer(bufInfo, 10_000)
                    while (out != MediaCodec.INFO_TRY_AGAIN_LATER) {
                        when {
                            out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                if (muxerStarted) throw IOException("Audioformat hat sich unerwartet geändert")
                                track = mux.addTrack(codec.outputFormat)
                                mux.start()
                                muxerStarted = true
                            }
                            out >= 0 -> {
                                val ob = codec.getOutputBuffer(out)!!
                                val isConfig = bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                                if (bufInfo.size > 0 && !isConfig && muxerStarted) {
                                    ob.position(bufInfo.offset)
                                    ob.limit(bufInfo.offset + bufInfo.size)
                                    mux.writeSampleData(track, ob, bufInfo)
                                }
                                codec.releaseOutputBuffer(out, false)
                                if (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                    outputDone = true
                                    break
                                }
                            }
                        }
                        out = codec.dequeueOutputBuffer(bufInfo, 0)
                    }
                }
            }
            if (!muxerStarted) throw IOException("Kodierer hat keine Daten geliefert")
            mux.stop()
            muxerStarted = false
            progress(1f)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            muxer?.let { runCatching { it.release() } }
        }
    }
}
