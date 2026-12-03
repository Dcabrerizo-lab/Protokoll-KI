package de.protokollki.engine

import de.protokollki.audio.Audio16k
import de.protokollki.data.Segment
import kotlin.math.abs

/**
 * Verbindet die Wörter der Spracherkennung (mit Zeitstempeln) mit den Sprecherabschnitten der
 * Sprechererkennung. So kann die Spracherkennung lange Fenster am Stück verarbeiten (viel
 * schneller als jeden Redebeitrag einzeln), und jedes Wort landet trotzdem beim richtigen Sprecher.
 * Reine Logik, ohne android.*.
 */
object TokenAlign {
    data class Word(val text: String, val start: Float, val end: Float)

    /**
     * Setzt Teilwörter zu Wörtern zusammen. Ein Teilwort mit führendem Leerzeichen (oder „▁“)
     * beginnt ein neues Wort; Satzzeichen hängen am vorigen Wort. [offset] = Fensterbeginn in s.
     */
    fun words(tokens: Array<String>, timestamps: FloatArray, durations: FloatArray?, offset: Float): List<Word> {
        val out = mutableListOf<Word>()
        var text = StringBuilder()
        var start = 0f
        var end = 0f
        fun flush() {
            val t = text.toString().trim()
            if (t.isNotEmpty()) out += Word(t, start, end)
            text = StringBuilder()
        }
        // Parakeet gibt vor Ziffern ein eigenes Leerzeichen-Token aus („am“, „ “, „1“, „8“): als Wortgrenze merken
        var pendingSpace = false
        for (i in tokens.indices) {
            val raw = tokens[i].replace('▁', ' ')
            if (raw.isEmpty()) continue
            if (raw.isBlank()) { pendingSpace = true; continue }
            val ts = offset + (timestamps.getOrNull(i) ?: continue)
            val dur = durations?.getOrNull(i)?.takeIf { it > 0f } ?: 0.08f
            val newWord = raw.startsWith(" ") || pendingSpace || text.isEmpty()
            pendingSpace = false
            if (newWord) { flush(); start = ts }
            text.append(raw.trimStart().let { if (newWord) it else raw })
            end = ts + dur
        }
        flush()
        return out
    }

    /** Wortlose Lücke ab dieser Länge (s) prüft [Transcriber.recognizeWindow] einzeln nach … */
    const val GAP_MIN = 1.0f
    /** … wenn darin mindestens so viel Sprache (s) ist; der Ausschnitt bekommt [GAP_PAD] s Rand. */
    const val GAP_SPEECH = 0.5f
    const val GAP_PAD = 0.3f

    /** Lücken ohne Wort ab [minGap] s zwischen [start] und [end] (auch am Anfang und Ende). */
    fun silentGaps(words: List<Word>, start: Float, end: Float, minGap: Float = GAP_MIN): List<Pair<Float, Float>> {
        val out = mutableListOf<Pair<Float, Float>>()
        var prev = start
        for (w in words) {
            if (w.start - prev >= minGap) out += prev to w.start
            prev = maxOf(prev, w.end)
        }
        if (end - prev >= minGap) out += prev to end
        return out
    }

    /**
     * Fügt die in einer Lücke nachträglich erkannten Wörter [heard] ein: nur Wörter, deren Mitte in der Lücke
     * liegt; am Rand doppelt erkannte Wörter (gleich wie die Nachbarn davor/danach) fallen weg.
     */
    fun fillGap(words: List<Word>, gap: Pair<Float, Float>, heard: List<Word>): List<Word> {
        var add = heard.filter { (it.start + it.end) / 2 in gap.first..gap.second }
        if (add.isEmpty()) return words
        fun key(w: Word) = w.text.lowercase().filter { it.isLetterOrDigit() }
        val before = words.filter { it.end <= gap.first + 1e-3f }.takeLast(4).map(::key)
        val after = words.filter { it.start >= gap.second - 1e-3f }.take(4).map(::key)
        for (k in minOf(4, add.size, after.size) downTo 1) {
            if (add.takeLast(k).map(::key) == after.take(k)) { add = add.dropLast(k); break }
        }
        for (k in minOf(4, add.size, before.size) downTo 1) {
            if (add.take(k).map(::key) == before.takeLast(k)) { add = add.drop(k); break }
        }
        return (words + add).sortedBy { it.start }
    }

    private val ADDRESS = setOf("herr", "herrn", "frau")
    private val TITLES = setOf("Herr", "Herrn", "Frau")
    private fun bare(t: String) = t.trim { !it.isLetterOrDigit() && it != '-' }

    /** Indizes der Wörter direkt nach „Herr“/„Frau“, die großgeschrieben sind und die [known] nicht kennt. */
    fun unknownAddressed(words: List<Word>, known: (String) -> Boolean): List<Int> =
        (0 until words.size - 1).filter { i ->
            bare(words[i].text).lowercase() in ADDRESS && words[i].text.last().isLetter() &&
                bare(words[i + 1].text).let { it.length >= 2 && it[0].isUpperCase() && !known(it) }
        }.map { it + 1 }

    /**
     * Ausschnitte (s) zum Nachhören des Worts an [idx]: sein Satz bis zum Ende des Folgesatzes, dazu mit dem
     * Satz davor, und der Satz davor bis zum eigenen Satzende; je höchstens [maxLen] s um das Wort.
     */
    fun contextPieces(words: List<Word>, idx: Int, maxLen: Float = 12f): List<Pair<Float, Float>> {
        fun ends(k: Int) = words[k].text.last() in ".?!"
        fun sentenceStart(k: Int): Int { var j = k; while (j > 0 && !ends(j - 1)) j--; return j }
        fun sentenceEnd(k: Int): Int { var j = k; while (j < words.size - 1 && !ends(j)) j++; return j }
        val s = sentenceStart(maxOf(0, idx - 1))
        val e = sentenceEnd(idx)
        val before = if (s > 0) sentenceStart(s - 1) else s
        val after = if (e < words.size - 1) sentenceEnd(e + 1) else e
        val t = words[idx]
        fun piece(a: Int, b: Int) =
            maxOf(0f, words[a].start - GAP_PAD, t.start - maxLen / 2) to minOf(words[b].end + GAP_PAD, t.end + maxLen / 2)
        return listOf(piece(s, after), piece(before, after), piece(before, e)).distinct()
    }

    /**
     * Zweites Hinhören: Hört die Erkennung im Ausschnitt [heard] an der Stelle des Worts [idx] „Herr/Frau <Wort>“
     * und macht [resolve] daraus einen bekannten Namen, ersetzt dieser das Wort (und Folgewörter, die in die Zeit
     * des gehörten Namens fallen). Sonst null.
     */
    fun nameFromSecondHearing(words: List<Word>, idx: Int, heard: List<Word>, resolve: (String) -> String?): List<Word>? {
        val t = words[idx]
        val mid = (t.start + t.end) / 2
        for (m in 0 until heard.size - 1) {
            if (bare(heard[m].text).lowercase() !in ADDRESS) continue
            val n = heard[m + 1]
            if (abs((n.start + n.end) / 2 - mid) > 0.7f) continue
            val b = bare(n.text)
            val name = resolve(b) ?: continue
            var last = idx
            while (last + 1 < words.size && words[last + 1].start < n.end - 0.05f) last++
            val word = Word(n.text.replace(b, name), t.start, maxOf(words[last].end, n.end))
            return words.subList(0, idx) + word + words.subList(last + 1, words.size)
        }
        return null
    }

    /** Sprecher zu einem Zeitpunkt: Abschnitt, der ihn enthält, sonst der nächstgelegene. */
    fun speakerAt(t: Float, turns: List<Transcriber.Turn>): Int {
        if (turns.isEmpty()) return 0
        turns.firstOrNull { t >= it.start && t <= it.end }?.let { return it.speaker }
        return turns.minByOrNull { minOf(abs(t - it.start), abs(t - it.end)) }!!.speaker
    }

    /**
     * Gruppiert Wörter nach Sprecher zu Redebeiträgen. Neuer Beitrag bei Sprecherwechsel oder bei
     * einer Pause über [maxGap] s nach Satzende. Sprecher-IDs werden nach erstem Auftreten neu
     * nummeriert (0, 1, 2 …), wie bei der bisherigen Transkription.
     */
    fun segments(words: List<Word>, turns: List<Transcriber.Turn>, maxGap: Float = 2.0f,
                 renumber: Boolean = true, speakers: IntArray? = null): List<Segment> {
        val remap = LinkedHashMap<Int, Int>()
        val out = mutableListOf<Segment>()
        var cur: MutableList<Word> = mutableListOf()
        var curSpk = -1
        fun flush() {
            if (cur.isEmpty()) return
            val id = if (renumber) remap.getOrPut(curSpk) { remap.size } else curSpk
            out += Segment(id, cur.first().start, cur.last().end, join(cur))
            cur = mutableListOf()
        }
        // Lange Aufnahmen (2–3 h): Tausende Abschnitte – bei sortierten Abschnitten binär suchen
        val lookup = SortedTurns.of(turns)
        for ((idx, w) in words.withIndex()) {
            val mid = (w.start + w.end) / 2
            val spk = speakers?.getOrNull(idx) ?: lookup?.speakerAt(mid) ?: speakerAt(mid, turns)
            val last = cur.lastOrNull()
            val sentenceEnd = last != null && last.text.last() in ".?!"
            if (last != null && (spk != curSpk || (w.start - last.end > maxGap && sentenceEnd))) {
                // „Herr“/„Frau“ beendet keinen Beitrag: bei Sprecherwechsel direkt danach (Grenzfehler der
                // Sprechererkennung) mit dem Namen in den nächsten Beitrag
                val carry = if (spk != curSpk && cur.size > 1 && last.text in TITLES) cur.removeAt(cur.lastIndex) else null
                flush()
                if (carry != null) { cur += carry; curSpk = spk }
            }
            if (cur.isEmpty()) curSpk = spk
            cur += w
        }
        flush()
        return mergeTiny(out)
    }

    /**
     * Schnelle Variante von [speakerAt] für nach Beginn sortierte, nicht überlappende Abschnitte
     * (so liefert sie [Transcriber.planChunks]); gleiches Ergebnis in O(log n).
     */
    internal class SortedTurns private constructor(private val turns: List<Transcriber.Turn>) {
        fun speakerAt(t: Float): Int {
            // letzter Abschnitt mit start <= t
            var lo = 0
            var hi = turns.size - 1
            var idx = -1
            while (lo <= hi) {
                val m = (lo + hi) ushr 1
                if (turns[m].start <= t) { idx = m; lo = m + 1 } else hi = m - 1
            }
            // Enthaltender Abschnitt (bei t genau auf einer Grenze gewinnt wie bei speakerAt der frühere)
            if (idx > 0 && t <= turns[idx - 1].end) return turns[idx - 1].speaker
            if (idx >= 0 && t <= turns[idx].end) return turns[idx].speaker
            // sonst der nächstgelegene Nachbar (bei Gleichstand der frühere)
            var best = -1
            var bestDist = Float.MAX_VALUE
            for (c in intArrayOf(idx, idx + 1)) {
                if (c < 0 || c >= turns.size) continue
                val d = minOf(abs(t - turns[c].start), abs(t - turns[c].end))
                if (d < bestDist) { bestDist = d; best = c }
            }
            return turns[best].speaker
        }

        companion object {
            fun of(turns: List<Transcriber.Turn>): SortedTurns? {
                if (turns.size < 2) return null
                for (i in 1 until turns.size) {
                    if (turns[i].start < turns[i - 1].end || turns[i].start < turns[i - 1].start) return null
                }
                return SortedTurns(turns)
            }
        }
    }

    /**
     * Nachclustering auf Satzebene: je Satz (gleicher Sprecher, bis Satzende oder Pause > 0,5 s,
     * mind. 1 s) ein Stimmabdruck über [embed]; jeder Satz wird bis zu [iters]-mal dem ähnlichsten
     * Sprecher-Mittelwert zugeordnet. Die Sprecherzahl steigt nie. Auf 18 Testszenarien sank der
     * Anteil falsch zugeordneter Wörter von 5,6 % auf 2,0 % (ähnliche Stimmen: 24 % → 0 %).
     * Liefert den Sprecher je Wort.
     */
    /**
     * Stimmen, deren Mittelwerte sich ähnlicher sind als [MERGE_ABOVE] (Kosinus), gelten als dieselbe
     * Person. Bench 01.12. (scripts/bench, PK_MERGE): 1-h-Sitzung mit 11 Personen 26 → 16 erkannte Sprecher,
     * falsch zugeordnete Wörter 9,3 → 3,5 %. Seit 02.12. wird vor dem Zusammenlegen einmal zugeordnet: vorher fielen
     * kurze Stimmen weg (Folgesitzung 3 → 2 Sprecher, Lange Besprechung 6 → 5); jetzt alle Szenarien mit richtiger
     * Sprecherzahl, 1-h-Sitzung 17 Sprecher bei 3,6 % falsch zugeordneten Wörtern.
     */
    const val MERGE_ABOVE = 0.55f

    fun refineSpeakers(words: List<Word>, turns: List<Transcriber.Turn>,
                       embed: (Float, Float) -> FloatArray?, iters: Int = 3,
                       mergeAbove: Float = MERGE_ABOVE, minSpeakers: Int = 0): IntArray {
        val lookup = SortedTurns.of(turns)
        val spk = IntArray(words.size) {
            val mid = (words[it].start + words[it].end) / 2
            lookup?.speakerAt(mid) ?: speakerAt(mid, turns)
        }
        val sents = mutableListOf<IntRange>()
        var from = 0
        for (i in words.indices) {
            if (i > from && (spk[i] != spk[i - 1] || words[i].start - words[i - 1].end > 0.5f)) {
                sents += from until i; from = i
            }
            if (words[i].text.last() in ".?!") { sents += from..i; from = i + 1 }
        }
        if (from < words.size) sents += from until words.size
        val lab = IntArray(sents.size) { spk[sents[it].first] }
        if (lab.distinct().size < 2) return spk
        val embs = HashMap<Int, Pair<FloatArray, Float>>()
        for ((j, r) in sents.withIndex()) {
            val a = words[r.first].start; val b = words[r.last].end
            if (b - a < 1.0f) continue
            val v = embed(a, b) ?: continue
            val n = kotlin.math.sqrt(v.fold(0.0) { acc, x -> acc + x * x }).toFloat().coerceAtLeast(1e-9f)
            embs[j] = FloatArray(v.size) { v[it] / n } to (b - a)
        }
        // Jeden Satz dem ähnlichsten Sprecher-Mittelwert zuordnen (bis zu [iters]-mal)
        fun reassign() {
            for (round in 0 until iters) {
                val cent = LinkedHashMap<Int, FloatArray>()
                for ((j, e) in embs) {
                    val c = cent.getOrPut(lab[j]) { FloatArray(e.first.size) }
                    for (k in c.indices) c[k] += e.first[k] * e.second
                }
                if (cent.size < 2) return
                cent.values.forEach { c ->
                    val n = kotlin.math.sqrt(c.fold(0.0) { acc, x -> acc + x * x }).toFloat().coerceAtLeast(1e-9f)
                    for (k in c.indices) c[k] /= n
                }
                var changed = false
                for ((j, e) in embs) {
                    val best = cent.maxByOrNull { (_, c) -> c.indices.sumOf { (c[it] * e.first[it]).toDouble() } }!!.key
                    if (best != lab[j]) { lab[j] = best; changed = true }
                }
                if (!changed) return
            }
        }
        // Erst zuordnen: Sätze, die die Diarisierung an einer Sprechergrenze dem Falschen gibt ("… wie sieht es
        // mit der | Telefonanlage aus?"), verfälschen sonst den Mittelwert einer kurzen Stimme so sehr, dass sie
        // mit der Person davor zusammengelegt wird (Folgesitzung: 3 → 2 Sprecher).
        if (mergeAbove > 0f) reassign()
        // Sehr ähnliche Stimmen zusammenlegen (jeweils das ähnlichste Paar, die kleinere in die größere),
        // nie unter die vorgegebene Teilnehmerzahl
        while (mergeAbove > 0f) {
            val cent = LinkedHashMap<Int, FloatArray>()
            val dur = HashMap<Int, Float>()
            for ((j, e) in embs) {
                val c = cent.getOrPut(lab[j]) { FloatArray(e.first.size) }
                for (k in c.indices) c[k] += e.first[k] * e.second
                dur[lab[j]] = (dur[lab[j]] ?: 0f) + e.second
            }
            if (cent.size < 2 || cent.size <= minSpeakers) break
            cent.values.forEach { c ->
                val n = kotlin.math.sqrt(c.fold(0.0) { acc, x -> acc + x * x }).toFloat().coerceAtLeast(1e-9f)
                for (k in c.indices) c[k] /= n
            }
            val keys = cent.keys.toList()
            var best = -2f; var bi = -1; var bk = -1
            for (i in keys.indices) for (k in i + 1 until keys.size) {
                val a = cent[keys[i]]!!; val b = cent[keys[k]]!!
                var d = 0f
                for (x in a.indices) d += a[x] * b[x]
                if (d > best) { best = d; bi = i; bk = k }
            }
            if (best < mergeAbove) break
            val (keep, gone) = if ((dur[keys[bi]] ?: 0f) >= (dur[keys[bk]] ?: 0f)) keys[bi] to keys[bk] else keys[bk] to keys[bi]
            for (j in lab.indices) if (lab[j] == gone) lab[j] = keep
        }
        reassign()
        val out = spk.copyOf()
        for ((j, r) in sents.withIndex()) for (i in r) out[i] = lab[j]
        return out
    }

    /** Einzelne Wörter, die die Sprechererkennung einem anderen Sprecher zuschlägt, dem Umfeld zuordnen. */
    private fun mergeTiny(segs: List<Segment>): List<Segment> {
        if (segs.size < 3) return segs
        val out = mutableListOf<Segment>()
        var i = 0
        while (i < segs.size) {
            val s = segs[i]
            val prev = out.lastOrNull()
            val next = segs.getOrNull(i + 1)
            val words = s.text.split(' ').size
            if (prev != null && next != null && words <= 1 && prev.speakerId == next.speakerId &&
                s.end - s.start < 1.0f) {
                out[out.size - 1] = prev.copy(end = next.end, text = prev.text + " " + s.text + " " + next.text)
                i += 2
                continue
            }
            out += s
            i++
        }
        return out
    }

    private val spaceBeforePunct = Regex(" ([.,!?;:])")

    internal fun join(ws: List<Word>) = ws.joinToString(" ") { it.text }
        .replace(spaceBeforePunct, "$1").trim()

    /**
     * Teilt die Aufnahme in Fenster von höchstens [maxLen] s, geschnitten an leisen Stellen
     * (zwischen [minLen] und [maxLen]). [quietest] liefert den leisesten Zeitpunkt in einem Bereich.
     */
    fun windows(totalSec: Float, minLen: Float = WINDOW_MIN, maxLen: Float = WINDOW_MAX,
                quietest: (Float, Float) -> Float): List<Pair<Float, Float>> {
        val out = mutableListOf<Pair<Float, Float>>()
        var start = 0f
        while (totalSec - start > maxLen) {
            val cut = nextCut(start, minLen, maxLen, quietest)
            out += start to cut
            start = cut
        }
        if (totalSec - start > 0.05f) out += start to totalSec
        return out
    }

    /**
     * Fenster je Sprecherabschnitt (für nicht deutsche Besprechungen): jeder Abschnitt der Sprechererkennung
     * einzeln, um [pad] Sekunden in die Pausen erweitert (ohne Überlappung). Lange Abschnitte (Monologe) werden
     * in Stücke bis [maxLen] geteilt, mit [quietest] an der leisesten Stelle zwischen [maxLen] - 10 s und
     * [maxLen] (wie die festen Fenster, nicht mitten im Wort), ohne [quietest] hart. Messung englische
     * Szenarien: Wortfehler 17,9 % (feste Fenster 15–25 s, ganze Sätze anderer Stimmen fehlten) → 3,8 %; mit
     * Nachprüfung wortloser Lücken ([Transcriber.recognizeWindow], 03.12.) 5,5 % → 3,1 %.
     */
    fun turnWindows(turns: List<Pair<Float, Float>>, totalSec: Float, pad: Float = 0.2f,
                    maxLen: Float = WINDOW_MAX, quietest: ((Float, Float) -> Float)? = null): List<Pair<Float, Float>> {
        val sorted = turns.filter { it.second > it.first }.sortedBy { it.first }
        val out = mutableListOf<Pair<Float, Float>>()
        for ((i, t) in sorted.withIndex()) {
            val prevEnd = if (i > 0) maxOf(out.lastOrNull()?.second ?: 0f, sorted[i - 1].second) else 0f
            val nextStart = sorted.getOrNull(i + 1)?.first ?: totalSec
            var s = maxOf(t.first - pad, prevEnd, 0f)
            val e = minOf(t.second + pad, maxOf(t.second, (t.second + nextStart) / 2f), totalSec)
            if (e - s <= 0.05f) continue
            while (e - s > maxLen) {
                val cut = quietest?.invoke(s + maxLen - 10f, s + maxLen)?.coerceIn(s + maxLen - 10f, s + maxLen) ?: (s + maxLen)
                out += s to cut
                s = cut
            }
            out += s to e
        }
        return out
    }

    /**
     * Sprecherabschnitte für [turnWindows]: Abschnitte, zwischen denen keine Pause von mindestens [minGap] s liegt
     * (Durcheinanderreden; [Transcriber.planChunks] schneidet Überlappungen auf null Abstand), bleiben in einem
     * Fenster. Ein Schnitt mitten in überlappender Sprache schneidet Wörter an: Testszenario Durcheinander
     * (deutsch) 24,9 % Wortfehler je Abschnitt, 19,2 % zusammengefasst, englische Szenarien 3,1 % → 2,9 %.
     */
    fun joinOverlapping(turns: List<Transcriber.Turn>, minGap: Float = 0.1f): List<Pair<Float, Float>> {
        val out = mutableListOf<Pair<Float, Float>>()
        for (t in turns.sortedBy { it.start }) {
            val last = out.lastOrNull()
            if (last != null && t.start - last.second < minGap) out[out.size - 1] = last.first to maxOf(last.second, t.end)
            else out += t.start to t.end
        }
        return out
    }

    const val WINDOW_MIN = 15f
    const val WINDOW_MAX = 25f
    private const val SAMPLE_RATE = 16000
    private const val QUIET_WIN = SAMPLE_RATE / 10   // 100 ms

    /** Ende des Fensters, das bei [start] beginnt (wie in [windows]). */
    fun nextCut(start: Float, minLen: Float = WINDOW_MIN, maxLen: Float = WINDOW_MAX,
                quietest: (Float, Float) -> Float): Float =
        quietest(start + minLen, start + maxLen).coerceIn(start + minLen, start + maxLen)

    /**
     * true, wenn von einer noch wachsenden Aufnahme genug vorliegt ([availableSamples]), um das Fenster ab
     * [start] endgültig zu bestimmen: [quietestPoint] liest dann genau dieselben Samples wie später bei der
     * fertigen Aufnahme, und [windows] schneidet dort auf jeden Fall (die Aufnahme ist länger als [start] + [maxLen]).
     * Grundlage der Live-Mitschrift: so entstehen während der Aufnahme exakt die späteren Fenster.
     */
    fun cutReady(start: Float, availableSamples: Int, maxLen: Float = WINDOW_MAX): Boolean =
        availableSamples.toLong() >= ((start + maxLen) * SAMPLE_RATE).toInt().toLong() + QUIET_WIN + 1

    /** Leisester 100-ms-Abschnitt zwischen [fromSec] und [toSec] (Mitte, in s); liest nur diesen Ausschnitt. */
    fun quietestPoint(samples: Audio16k, fromSec: Float, toSec: Float): Float {
        val win = QUIET_WIN
        var best = toSec
        var bestEnergy = Double.MAX_VALUE
        val from = (fromSec * SAMPLE_RATE).toInt().coerceAtLeast(0)
        val end = minOf((toSec * SAMPLE_RATE).toInt(), samples.size - win)
        if (from >= end) return best
        // Nur den betrachteten Ausschnitt lesen (8 s), nicht die ganze Aufnahme
        val part = samples.floats(from, end + win)
        var pos = from
        while (pos < end) {
            var e = 0.0
            for (i in pos - from until pos - from + win) e += part[i] * part[i]
            if (e < bestEnergy) { bestEnergy = e; best = (pos + win / 2) / SAMPLE_RATE.toFloat() }
            pos += win / 2
        }
        return best
    }
}
