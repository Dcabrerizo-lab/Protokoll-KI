package de.protokollki.engine

import java.io.File
import java.util.Base64

/**
 * Byte-BPE-Tokenizer von Whisper aus `<name>-tokens.txt` (Zeilen „base64 rang“, sherpa-onnx-Export),
 * genau wie tiktoken in der Messung (fach_rescore.py) und pc/pkpc/whisper_prompt.py: Vorzerlegung mit
 * dem GPT-2-Muster, dann je Stück wiederholt das benachbarte Paar mit dem kleinsten Rang verbinden
 * (bei Gleichstand das linke). Geprüft mit Golden-Dateien (WhisperTokenizerTest). Reine Logik.
 */
class WhisperTokenizer(lines: Sequence<String>) {
    /** Bytefolge (als ISO-8859-1-Zeichenkette, also ein Zeichen je Byte) → Rang = Token-ID. */
    private val ranks = HashMap<String, Int>(70_000)

    init {
        val dec = Base64.getDecoder()
        for (ln in lines) {
            val p = ln.trim().split(SPACE)
            if (p.size != 2) continue
            val id = p[1].toIntOrNull() ?: continue
            // Eine Zeile lautet „= 50256“ (leere Bytefolge, wird nie gebraucht)
            val bytes = runCatching { dec.decode(p[0]) }.getOrNull() ?: continue
            ranks[String(bytes, Charsets.ISO_8859_1)] = id
        }
    }

    val size: Int get() = ranks.size

    fun encode(text: String): IntArray {
        val out = ArrayList<Int>()
        val m = PRE.matcher(text)
        while (m.find()) bpe(String(m.group().toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1), out)
        return out.toIntArray()
    }

    private fun bpe(piece: String, out: MutableList<Int>) {
        ranks[piece]?.let { out += it; return }
        val parts = ArrayList<String>(piece.length)
        for (c in piece) parts += c.toString()
        while (parts.size > 1) {
            var best = Int.MAX_VALUE
            var idx = -1
            for (i in 0 until parts.size - 1) {
                val r = ranks[parts[i] + parts[i + 1]] ?: continue
                if (r < best) { best = r; idx = i }
            }
            if (idx < 0) break
            parts[idx] = parts[idx] + parts[idx + 1]
            parts.removeAt(idx + 1)
        }
        for (p in parts) out += ranks[p] ?: error("Byte ohne Token: ${p.map { it.code }}")
    }

    companion object {
        private val SPACE = Regex("\\s+")

        /** Unicode-Leerraum (White_Space), ausgeschrieben: Android kennt UNICODE_CHARACTER_CLASS nicht. */
        private const val WS = "\\t\\n\\u000B\\f\\r \\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"

        /** Vorzerlegung wie tiktoken/GPT-2 (\s, \p{L}, \p{N} nach Unicode). */
        private val PRE = java.util.regex.Pattern.compile(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^$WS\\p{L}\\p{N}]+|[$WS]+(?![^$WS])|[$WS]+",
        )

        fun load(file: File): WhisperTokenizer = file.useLines { WhisperTokenizer(it.toList().asSequence()) }
    }
}
