package de.protokollki.engine

/**
 * Live-Sprecher: ordnet schon während der Aufnahme jedem Satz der Live-Mitschrift einen Sprecher zu
 * (Stimmprofil mit Namen oder „Person N“). Vorläufig – maßgeblich bleibt die Sprechererkennung nach
 * „Fertig“. Gleiche Satzbildung wie das Nachclustering ([TokenAlign.refineSpeakers]): Satzzeichen
 * am Wortende oder Pause über 0,5 s.
 *
 *  1. Je Satz ab [Params.minEmb] Sekunden ein Stimm-Vektor mit dem Modell der Sprechererkennung
 *     ([ModelCatalog.EMBEDDING]); der Satz geht zum ähnlichsten laufenden Sprecher (Mittelwert), wenn ähnlich
 *     genug, sonst entsteht ein neuer. Kürzere Sätze erben den Sprecher des Satzes davor.
 *  2. Nach jedem Fenster werden sehr ähnliche Sprecher zusammengelegt (die Anzeige ändert sich rückwirkend).
 *  3. Namen: je Sprecher ab [Params.nameMin] Sekunden ein Stimmprofil-Vektor aus bis zu 20 s seiner längsten
 *     Sätze, zugeordnet mit derselben Regel wie nach „Fertig“ ([VoiceMath.assign]); neu geprüft, sobald der
 *     Sprecher um [Params.nameGrow] gewachsen ist.
 *
 * Gemessen mit scripts/bench/live_speaker_bench.py (Spiegel dieser Klasse), 18 Testszenarien am 03.12.: ohne
 * Stimmprofile 94,4 % der Sprechzeit richtig (Endergebnis 97,3 %), mit Stimmprofilen 84,6 % gleich dem Endergebnis
 * (Ziel 95 % verfehlt, daher nur experimentell, [de.protokollki.data.LIVE_SPEAKERS_DEFAULT]). Reine Logik.
 */
class LiveSpeakers(profiles: List<Profile>, private val p: Params = Params()) {

    /** Eingelerntes Stimmprofil (Vektor des Stimmprofil-Modells). */
    class Profile(val id: String, val name: String, embedding: FloatArray) {
        val v: FloatArray = VoiceMath.normalize(embedding)
    }

    /** Schwellen (Kosinus-Ähnlichkeit) und Längen (Sekunden), abgestimmt mit live_speaker_bench.py. */
    data class Params(
        val minEmb: Float = 1.0f,
        val assign: Float = 0.40f,
        val merge: Float = 0.60f,
        val nameMin: Float = 4f,
        val nameGrow: Float = 1.5f,
        val nameMaxSec: Float = 20f,
    )

    /** Ein Anzeigeabschnitt: aufeinanderfolgende Sätze desselben Sprechers. */
    data class Line(val speaker: String, val text: String, val start: Float, val end: Float)

    private val profiles = profiles.toList()

    /** Hat Stimmprofile (nur dann wird das Stimmprofil-Modell gebraucht). */
    val hasProfiles: Boolean get() = profiles.isNotEmpty()

    private class Cluster(val sum: FloatArray, var dur: Float) {
        var alias: Int? = null
        var profile: Int? = null
        val spans = ArrayList<Pair<Float, Float>>()
        var voice: FloatArray? = null
        var voiceDur = 0f
    }

    private val clusters = ArrayList<Cluster>()

    /** Satz [start, end) → Sprecher (Index in [clusters], vor Zusammenlegen). */
    private class Sent(val start: Float, val end: Float, val cluster: Int?)

    private val sents = ArrayList<Sent>()

    /** Laufende Sprecher (nach Zusammenlegen). */
    val speakerCount: Int get() = clusters.count { it.alias == null }

    /** Anzahl Sätze mit Stimm-Vektor und Stimmprofil-Vergleiche (für Bericht). */
    var embedded = 0
        private set
    var voiceChecks = 0
        private set

    /**
     * Ein Live-Fenster mit seinen Wörtern (Zeiten der ganzen Aufnahme). [embed] liefert den Stimm-Vektor
     * (Sprechererkennungs-Modell) für [von, bis) in Sekunden oder null; [voice] den Stimmprofil-Vektor aus
     * Abschnitten (nur mit Stimmprofilen gebraucht) oder null (zu wenig Audio).
     */
    fun addWindow(
        words: List<TokenAlign.Word>,
        embed: (Float, Float) -> FloatArray?,
        voice: ((List<Pair<Float, Float>>) -> FloatArray?)? = null,
    ) {
        if (words.isEmpty()) return
        val ranges = sentences(words)
        val labels = arrayOfNulls<Int>(ranges.size)
        for ((j, r) in ranges.withIndex()) {
            val a = words[r.first].start
            val b = words[r.last].end
            if (b - a < p.minEmb) continue
            val v = embed(a, b) ?: continue
            embedded++
            labels[j] = assign(VoiceMath.normalize(v), a, b)
        }
        // Kurze Sätze: Sprecher des Satzes davor, am Anfang der des nächsten
        var prev: Int? = sents.lastOrNull()?.cluster
        for (j in ranges.indices) {
            if (labels[j] == null) {
                labels[j] = prev ?: (j + 1 until ranges.size).firstNotNullOfOrNull { labels[it] }
            }
            if (labels[j] != null) prev = labels[j]
        }
        for ((j, r) in ranges.withIndex()) sents += Sent(words[r.first].start, words[r.last].end, labels[j])
        mergeSimilar()
        if (profiles.isNotEmpty() && voice != null) nameSpeakers(voice)
    }

    /** Anzeigename des Sprechers zur Zeit [t] (Sekunden) oder null, wenn dort kein Satz liegt. */
    fun speakerAt(t: Float): String? = speakerAt(t, names())

    private fun speakerAt(t: Float, names: Map<Int, String>): String? {
        // Binäre Suche: letzter Satz, der vor t beginnt
        var lo = 0; var hi = sents.size - 1; var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sents[mid].start - 0.05f <= t) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        val s = sents.getOrNull(idx) ?: return null
        if (t > s.end + 0.5f) return null
        return s.cluster?.let { names[find(it)] }
    }

    /**
     * Die Wörter [words] (Live-Fenster, auch neu erkannte) als Abschnitte je Sprecher. Wörter ohne
     * zugeordneten Satz (z. B. noch nicht verarbeitet) gehören zum Abschnitt davor.
     */
    fun lines(words: List<TokenAlign.Word>): List<Line> {
        if (words.isEmpty()) return emptyList()
        val names = names()
        val out = ArrayList<Line>()
        var cur: String? = null
        val buf = ArrayList<TokenAlign.Word>()
        fun flush() {
            if (buf.isNotEmpty()) out += Line(cur ?: "", TokenAlign.join(buf), buf.first().start, buf.last().end)
            buf.clear()
        }
        for (w in words) {
            val n = speakerAt((w.start + w.end) / 2, names) ?: cur
            if (n != cur && buf.isNotEmpty()) flush()
            cur = n
            buf += w
        }
        flush()
        return out
    }

    /**
     * Übereinstimmung mit dem Endergebnis nach „Fertig“ ([final]: Abschnitte von, bis, Sprechername), alle 0,25 s
     * abgetastet, nur wo die Live-Sprecher etwas zugeordnet haben. [Agreement.exact]: gleicher Name wörtlich;
     * [Agreement.mapped]: Profilnamen wörtlich, „Person N“ nach bester Zuordnung (Nummern und automatisch
     * vergebene Namen dürfen abweichen). [Agreement.coverage]: Anteil der Zeit mit Live-Sprecher.
     */
    data class Agreement(val exact: Float, val mapped: Float, val coverage: Float)

    fun agreement(final: List<Triple<Float, Float, String>>): Agreement {
        val fixed = profiles.map { it.name }.toSet()
        val names = names()
        val pairs = ArrayList<Pair<String, String>>()
        var all = 0
        for ((a, b, name) in final) {
            var t = a + 0.125f
            while (t < b) {
                all++
                speakerAt(t, names)?.let { pairs += it to name }
                t += 0.25f
            }
        }
        if (pairs.isEmpty()) return Agreement(0f, 0f, 0f)
        val exact = pairs.count { it.first == it.second }
        // „Person N“ gierig zuordnen: häufigste Paare zuerst, jede Seite höchstens einmal
        val counts = pairs.filter { it.first !in fixed && it.second !in fixed }.groupingBy { it }.eachCount()
        val map = HashMap<String, String>()
        val used = HashSet<String>()
        for ((pair, _) in counts.entries.sortedByDescending { it.value }) {
            if (pair.first in map || pair.second in used) continue
            map[pair.first] = pair.second; used += pair.second
        }
        val mapped = pairs.count { (l, f) -> if (l in fixed) l == f else map[l] == f }
        return Agreement(exact / pairs.size.toFloat(), mapped / pairs.size.toFloat(), pairs.size / all.toFloat())
    }

    // ------------------------------------------------------------------ intern

    private fun find(c: Int): Int {
        var x = c
        while (true) x = clusters[x].alias ?: return x
    }

    private fun live(): List<Int> = clusters.indices.filter { clusters[it].alias == null }

    /** Anzeige je laufendem Sprecher: Profilname oder „Person N“ (N nach erstem Auftreten, wie nach „Fertig“). */
    private fun names(): Map<Int, String> {
        val order = LinkedHashMap<Int, Int>()
        for (s in sents) {
            val c = s.cluster?.let { find(it) } ?: continue
            if (c !in order) order[c] = order.size
        }
        return order.mapValues { (c, i) ->
            clusters[c].profile?.let { profiles[it].name } ?: "Person ${i + 1}"
        }
    }

    private fun centroid(c: Int): FloatArray = VoiceMath.normalize(clusters[c].sum)

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    private fun assign(v: FloatArray, a: Float, b: Float): Int {
        var best = -2f; var bc = -1
        for (c in live()) {
            val s = dot(centroid(c), v)
            if (s > best) { best = s; bc = c }
        }
        val c = if (bc >= 0 && best >= p.assign) bc
        else { clusters += Cluster(FloatArray(v.size), 0f); clusters.size - 1 }
        val k = clusters[c]
        val d = b - a
        for (i in v.indices) k.sum[i] += v[i] * d
        k.dur += d
        k.spans += a to b
        return c
    }

    private fun merge(keep: Int, gone: Int) {
        val a = clusters[keep]; val b = clusters[gone]
        for (i in a.sum.indices) a.sum[i] += b.sum[i]
        a.dur += b.dur
        a.spans += b.spans
        a.voice = null
        b.alias = keep
    }

    /** Sehr ähnliche Sprecher zusammenlegen, der kleinere in den größeren (zwei mit Namen nie). */
    private fun mergeSimilar() {
        while (true) {
            val cs = live()
            var best = -2f; var bi = -1; var bk = -1
            for (i in cs.indices) for (k in i + 1 until cs.size) {
                if (clusters[cs[i]].profile != null && clusters[cs[k]].profile != null) continue
                val s = dot(centroid(cs[i]), centroid(cs[k]))
                if (s > best) { best = s; bi = cs[i]; bk = cs[k] }
            }
            if (bi < 0 || best < p.merge) break
            val a = clusters[bi]; val b = clusters[bk]
            val keepB = b.profile != null || (a.profile == null && b.dur > a.dur)
            if (keepB) merge(bk, bi) else merge(bi, bk)
        }
    }

    /** Namen aus den Stimmprofilen (siehe Klassenbeschreibung, Punkt 3). */
    private fun nameSpeakers(voice: (List<Pair<Float, Float>>) -> FloatArray?) {
        val embs = HashMap<Int, FloatArray>()
        for (c in live()) {
            val k = clusters[c]
            if (k.dur < p.nameMin) continue
            if (k.voice == null || k.dur >= k.voiceDur * p.nameGrow) {
                k.voice = voice(longest(k.spans, p.nameMaxSec))?.let { VoiceMath.normalize(it) }
                k.voiceDur = k.dur
                voiceChecks++
            }
            k.voice?.let { embs[c] = it }
        }
        val match = VoiceMath.assign(embs, profiles.map { it.id to it.v })
        for (c in live()) {
            clusters[c].profile = match[c]?.let { id -> profiles.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        }
    }

    companion object {
        /** Sätze: Satzzeichen am Wortende oder Pause über 0,5 s (wie [TokenAlign.refineSpeakers] ohne Diarisierung). */
        fun sentences(words: List<TokenAlign.Word>): List<IntRange> {
            val out = ArrayList<IntRange>()
            var from = 0
            for (i in words.indices) {
                if (i > from && words[i].start - words[i - 1].end > 0.5f) { out += from until i; from = i }
                if (words[i].text.isNotEmpty() && words[i].text.last() in ".?!") { out += from..i; from = i + 1 }
            }
            if (from < words.size) out += from until words.size
            return out
        }

        /** Die längsten Abschnitte bis zusammen [maxSec] Sekunden (der letzte gekürzt), wie [VoiceMath.collectAudio]. */
        fun longest(spans: List<Pair<Float, Float>>, maxSec: Float): List<Pair<Float, Float>> {
            val out = ArrayList<Pair<Float, Float>>()
            var total = 0f
            for ((a, b) in spans.sortedByDescending { it.second - it.first }) {
                if (total >= maxSec) break
                val e = minOf(b, a + maxSec - total)
                out += a to e
                total += e - a
            }
            return out
        }
    }
}
