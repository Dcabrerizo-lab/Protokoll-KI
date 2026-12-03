package de.protokollki.engine

import java.io.Closeable
import java.io.File

/**
 * Bewertet Texte akustisch: Log-Wahrscheinlichkeit je Text auf derselben Audiostelle (16 kHz, verstärkt).
 * [prompt]: Kontext vor dem Text (Whisper: „<|startofprev|> prompt“), leer = ohne.
 */
interface AkustikModell : Closeable {
    fun score(clip: FloatArray, texts: List<String>, prompt: String = ""): DoubleArray
}

/**
 * JNI zu ort_whisper.cpp (Bibliothek pkfach). Nutzt die ONNX Runtime, die sherpa-onnx mitbringt.
 * Auf dem Host (Messung) zeigt `pk.fach.lib` auf eine selbst gebaute libpkfach.so und
 * `pk.fach.ort` auf eine libonnxruntime.so.
 */
object OrtWhisperNative {
    @Volatile private var ready = false

    @Synchronized
    fun init() {
        if (ready) return
        val hostLib = System.getProperty("pk.fach.lib")
        if (hostLib != null) {
            System.load(hostLib)
        } else {
            System.loadLibrary("onnxruntime")   // aus dem sherpa-onnx-Paket (meist schon geladen)
            System.loadLibrary("pkfach")
        }
        nativeInit(System.getProperty("pk.fach.ort").orEmpty())?.let { throw IllegalStateException(it) }
        ready = true
    }

    external fun nativeInit(libPath: String): String?
    external fun nativeVersion(): String?
    external fun nativeOpen(path: String, threads: Int): Long
    external fun nativeClose(handle: Long)
    external fun nativeMeta(handle: Long, key: String): String?
    external fun nativeEncode(handle: Long, mel: FloatArray, nMels: Int, frames: Int): Long
    external fun nativeFreeKv(kv: Long)
    external fun nativeScore(handle: Long, kv: Long, tokens: IntArray, batch: Int, len: Int, lengths: IntArray, from: Int): DoubleArray
}

/**
 * Whisper (sherpa-onnx-Export, int8) als [AkustikModell]: Log-Mel und Tokenizer in Kotlin, Encoder und
 * Decoder über [OrtWhisperNative]. Wie die Messung (fach_rescore.py): kurzes Encoder-Fenster, Präfix
 * „<|sot|> de transcribe notimestamps“, Text mit führendem Leerzeichen, Summe über Text-Tokens und
 * Ende-Token. Ein Objekt hält beide Modelle (~400 MB); nicht von mehreren Threads gleichzeitig nutzen.
 */
class OrtWhisper(dir: File, prefix: String, threads: Int, language: String = "de") : AkustikModell {
    private val enc: Long
    private val dec: Long
    val nMels: Int
    private val tokenizer: WhisperTokenizer
    private val prefixTokens: IntArray
    private val eot: Int
    private val sotPrev: Int

    /** Varianten je Decoder-Lauf. 1: am schnellsten (Host-Messung 0,43 statt 0,49 s je Satz), wenigsten Speicher
     *  (~65 MB Caches je Zeile bei small) und jede Bewertung unabhängig von den anderen Varianten. */
    var batch = 1

    init {
        OrtWhisperNative.init()
        enc = OrtWhisperNative.nativeOpen(File(dir, "$prefix-encoder.int8.onnx").absolutePath, threads)
        try {
            dec = OrtWhisperNative.nativeOpen(File(dir, "$prefix-decoder.int8.onnx").absolutePath, threads)
        } catch (t: Throwable) {
            OrtWhisperNative.nativeClose(enc)
            throw t
        }
        fun meta(k: String) = OrtWhisperNative.nativeMeta(enc, k) ?: error("Metadaten „$k“ fehlen")
        nMels = meta("n_mels").toInt()
        val codes = meta("all_language_codes").split(",")
        val langs = meta("all_language_tokens").split(",").map { it.trim().toInt() }
        val lang = langs[codes.indexOf(if (language in codes) language else "de")]
        prefixTokens = intArrayOf(meta("sot").toInt(), lang, meta("transcribe").toInt(), meta("no_timestamps").toInt())
        eot = meta("eot").toInt()
        sotPrev = meta("sot_prev").toInt()
        tokenizer = WhisperTokenizer.load(File(dir, "$prefix-tokens.txt"))
    }

    /** Präfix vor dem Text: ohne Prompt „<|sot|> de transcribe notimestamps“, sonst „<|startofprev|> prompt“ davor. */
    fun prefix(prompt: String = ""): IntArray {
        if (prompt.isBlank()) return prefixTokens
        val p = tokenizer.encode(" " + prompt.trim())
        return intArrayOf(sotPrev) + p.copyOfRange(maxOf(0, p.size - MAX_PROMPT), p.size) + prefixTokens
    }

    /** Token-Folge eines Textes wie beim Bewerten (Präfix + Text + Ende). */
    fun sequence(text: String, prompt: String = ""): IntArray = prefix(prompt) + tokenizer.encode(" " + text.trim()) + eot

    /** Encoder-Ergebnis des zuletzt bewerteten Ausschnitts (dasselbe Array noch einmal: ohne neuen Encoder-Lauf). */
    private var lastClip: FloatArray? = null
    private var lastKv = 0L

    private fun encode(clip: FloatArray): Long {
        if (clip === lastClip && lastKv != 0L) return lastKv
        freeKv()
        val x = if (clip.size > WhisperMel.MAX_FRAMES * WhisperMel.HOP) clip.copyOf(WhisperMel.MAX_FRAMES * WhisperMel.HOP) else clip
        val frames = WhisperMel.shortFrames(x.size)
        val mel = WhisperMel.logMel(x, nMels, frames)
        lastKv = OrtWhisperNative.nativeEncode(enc, mel, nMels, frames)
        lastClip = clip
        return lastKv
    }

    private fun freeKv() {
        if (lastKv != 0L) OrtWhisperNative.nativeFreeKv(lastKv)
        lastKv = 0L
        lastClip = null
    }

    override fun score(clip: FloatArray, texts: List<String>, prompt: String): DoubleArray {
        val kv = encode(clip)
        try {
            val pre = prefix(prompt).size
            val seqs = texts.map { sequence(it, prompt) }
            val out = DoubleArray(texts.size)
            var i = 0
            while (i < seqs.size) {
                val part = seqs.subList(i, minOf(seqs.size, i + batch.coerceAtLeast(1)))
                val len = part.maxOf { it.size }
                val toks = IntArray(part.size * len) { eot }
                for ((b, s) in part.withIndex()) s.copyInto(toks, b * len)
                val r = OrtWhisperNative.nativeScore(dec, kv, toks, part.size, len,
                    IntArray(part.size) { part[it].size }, pre)
                r.copyInto(out, i)
                i += part.size
            }
            return out
        } catch (t: Throwable) {
            freeKv()
            throw t
        }
    }

    companion object {
        /** Höchstens so viele Prompt-Tokens (Whisper: halber Kontext von 448). */
        const val MAX_PROMPT = 223
    }

    override fun close() {
        freeKv()
        OrtWhisperNative.nativeClose(dec)
        OrtWhisperNative.nativeClose(enc)
    }
}
