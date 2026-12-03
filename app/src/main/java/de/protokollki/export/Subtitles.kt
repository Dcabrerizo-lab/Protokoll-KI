package de.protokollki.export

import de.protokollki.data.Meeting
import java.util.Locale

/*
 * Untertitel (SubRip .srt und WebVTT .vtt) aus dem Transkript.
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 */

/** Ein Untertitel: Zeitraum in Sekunden und höchstens [Subtitles.MAX_LINES] Zeilen. */
internal data class Cue(val start: Double, val end: Double, val lines: List<String>)

object Subtitles {
    /** Übliche Grenze für gut lesbare Untertitel (Netflix/EBU: 42 Zeichen je Zeile). */
    const val MAX_LINE = 42
    const val MAX_LINES = 2

    /** Nach einem Satzende ab dieser Länge einen neuen Untertitel beginnen. */
    private const val SENTENCE_BREAK_MIN = 30

    /** Lesegeschwindigkeit für Beiträge ohne Ende-Zeitstempel (Zeichen je Sekunde). */
    private const val CHARS_PER_SEC = 15.0

    /**
     * Untertitel sind nur sinnvoll, wenn das Transkript echte Zeitstempel hat – importierte
     * Protokolle (PDF/Word/Text) haben keine.
     */
    fun available(m: Meeting): Boolean =
        m.importedFrom == null && m.segments.any { it.text.isNotBlank() && it.end > 0f }

    /** SubRip: nummerierte Blöcke, Zeit „HH:MM:SS,mmm“, Zeilenende CRLF (wie das Original-Programm). */
    fun srt(m: Meeting): String {
        val sb = StringBuilder()
        cues(m).forEachIndexed { i, c ->
            sb.append(i + 1).append(CRLF)
            sb.append(time(c.start, ',')).append(" --> ").append(time(c.end, ',')).append(CRLF)
            c.lines.forEach { sb.append(it.replace("-->", "->")).append(CRLF) }
            sb.append(CRLF)
        }
        return sb.toString()
    }

    /** WebVTT (W3C): Kopf „WEBVTT“, Zeit „HH:MM:SS.mmm“, &, < und > als Entitäten. */
    fun vtt(m: Meeting): String {
        val sb = StringBuilder("WEBVTT\n\n")
        cues(m).forEachIndexed { i, c ->
            sb.append(i + 1).append('\n')
            sb.append(time(c.start, '.')).append(" --> ").append(time(c.end, '.')).append('\n')
            c.lines.forEach { sb.append(vttEscape(it)).append('\n') }
            sb.append('\n')
        }
        return sb.toString()
    }

    internal fun vttEscape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** „01:02:03,450“ (SRT) bzw. „01:02:03.450“ (VTT). */
    internal fun time(sec: Double, sep: Char): String {
        val ms = if (sec.isNaN() || sec < 0) 0L else Math.round(sec * 1000.0)
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        val milli = ms % 1000
        return String.format(Locale.ROOT, "%02d:%02d:%02d%c%03d", h, m, s, sep, milli)
    }

    /**
     * Zerlegt die Redebeiträge in Untertitel: Sprechername vorn („Herr Wagner: …“), höchstens
     * zwei Zeilen à 42 Zeichen, lange Beiträge auf mehrere Untertitel verteilt (Zeit anteilig
     * nach Zeichenzahl). Überschneidet ein Beitrag den nächsten, endet er mit dessen Beginn.
     */
    internal fun cues(m: Meeting): List<Cue> {
        val segs = m.segments.filter { it.text.isNotBlank() }
        val out = mutableListOf<Cue>()
        for ((i, seg) in segs.withIndex()) {
            val text = seg.text.replace(WS, " ").trim()
            val speaker = m.speakerName(seg.speakerId).replace(WS, " ").trim()
            val full = if (speaker.isEmpty()) text else "$speaker: $text"
            val chunks = chunk(full)
            if (chunks.isEmpty()) continue

            val start = seg.start.toDouble().coerceAtLeast(0.0)
            var end = seg.end.toDouble()
            if (end <= start) end = start + maxOf(1.5, full.length / CHARS_PER_SEC)
            val next = segs.getOrNull(i + 1)?.start?.toDouble()
            if (next != null && next > start && end > next) end = next
            if (end - start < 0.001) end = start + 0.001

            val weights = chunks.map { c -> c.sumOf { it.length }.coerceAtLeast(1) }
            val total = weights.sum().toDouble()
            var t = start
            var acc = 0
            chunks.forEachIndexed { k, lines ->
                acc += weights[k]
                val cEnd = if (k == chunks.lastIndex) end else start + (end - start) * acc / total
                out += Cue(t, cEnd, lines)
                t = cEnd
            }
        }
        return out
    }

    /** Teilt einen Text in Untertitel (je höchstens zwei ausgewogene Zeilen). */
    internal fun chunk(text: String): List<List<String>> {
        val words = text.split(' ').filter { it.isNotEmpty() }.flatMap { splitLongWord(it) }
        val result = mutableListOf<List<String>>()
        val cur = mutableListOf<String>()
        for (w in words) {
            if (cur.isNotEmpty() && !fits(cur + w)) {
                result += balance(cur)
                cur.clear()
            }
            cur += w
            // Satzende: lieber dort trennen als mitten im nächsten Satz
            if (w.last() in ".!?" && cur.joinToString(" ").length >= SENTENCE_BREAK_MIN) {
                result += balance(cur)
                cur.clear()
            }
        }
        if (cur.isNotEmpty()) result += balance(cur)
        return result
    }

    private fun splitLongWord(w: String): List<String> =
        if (w.length <= MAX_LINE) listOf(w) else w.chunked(MAX_LINE)

    /** Passen die Wörter (gierig umbrochen) in höchstens zwei Zeilen? */
    private fun fits(words: List<String>): Boolean {
        var lines = 1
        var len = 0
        for (w in words) {
            len = when {
                len == 0 -> w.length
                len + 1 + w.length <= MAX_LINE -> len + 1 + w.length
                else -> { lines++; w.length }
            }
        }
        return lines <= MAX_LINES
    }

    /** Eine Zeile, wenn möglich; sonst zwei etwa gleich lange Zeilen (Umbruch bevorzugt nach Satzzeichen). */
    private fun balance(words: List<String>): List<String> {
        val one = words.joinToString(" ")
        if (one.length <= MAX_LINE) return listOf(one)
        var best: List<String>? = null
        var bestScore = Double.MAX_VALUE
        for (k in 1 until words.size) {
            val a = words.subList(0, k).joinToString(" ")
            val b = words.subList(k, words.size).joinToString(" ")
            if (a.length > MAX_LINE || b.length > MAX_LINE) continue
            var score = maxOf(a.length, b.length).toDouble()
            if (a.last() in ",;:.!?") score -= 4.0
            if (score < bestScore) { bestScore = score; best = listOf(a, b) }
        }
        return best ?: listOf(one)
    }

    private val WS = Regex("\\s+")
    private const val CRLF = "\r\n"
}
