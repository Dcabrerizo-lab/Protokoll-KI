package de.protokollki.engine

import de.protokollki.audio.Audio16k
import de.protokollki.data.Segment
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * Akustische Nachprüfung unsicherer Fachbegriffe (optionales Modellpaket „Fachbegriffe genauer“).
 *
 * Jeder Satz (Parakeet-Wörter bis . ? !) wird wie bisher korrigiert ([Vocabulary.correct]). Hat er offene
 * Stellen ([FachStellen.stellen], Vorschlag ≥ 0,72), hört Whisper den Satz noch einmal (Audio von kurz vor
 * dem ersten bis kurz nach dem letzten Wort) und bewertet per Teacher Forcing das Original und jede Variante
 * mit genau einem eingesetzten Vorschlag, mit den Vorschlägen als Kontext-Prompt; Gewinner werden ohne Prompt
 * gegengeprüft. Ein Vorschlag ersetzt die Stelle nur nach [FachStellen.entscheide]; nichts wird frei geschrieben.
 *
 * Zeitplan: Ein Vorlauf ([vorlauf]) prüft die Sätze der Live-Mitschrift schon während der Sprechererkennung;
 * [anwenden] prüft nach der Texterkennung nur noch, was der Vorlauf nicht hatte (gleiche Wörter und gleiche
 * Audiostelle → gleiches Ergebnis aus dem Zwischenspeicher), und setzt die Ergebnisse in die Beiträge ein.
 * Ein Objekt je Verarbeitung; [modell] wird erst beim ersten zu prüfenden Satz geladen.
 */
class FachNachpruefung(
    private val domain: List<String>,
    private val own: List<String>,
    private val audio: Audio16k,
    private val gain: Float,
    /** Freie Neuerkennung auf Deutsch (Whisper) für Sätze mit englischen Ausrutschern; null = aus. */
    private val frei: (() -> FreiErkenner)? = null,
    private val modell: () -> AkustikModell,
) : Closeable {

    /** Whisper ohne Vorgabe, Sprache fest Deutsch: Text eines Ausschnitts (schon angeglichen). */
    interface FreiErkenner : Closeable {
        fun text(clip: FloatArray): String
    }

    private var freiModel: FreiErkenner? = null

    /** Englisch-Ausrutscher: deutsche Neuerkennung, wenn sie gewinnt ([FachStellen.waehleDrift]), sonst null. */
    private fun drift(korr: String, a: Int, b: Int): String? {
        val f = frei ?: return null
        if (FachStellen.englisch(korr) == 0) return null
        val clip = AudioLevel.applyGain(audio.floats(a, b), gain)
        val w = runCatching {
            synchronized(lock) { (freiModel ?: f().also { freiModel = it }).text(clip) }
        }.getOrElse { return null }
        val wk = Vocabulary.correct(w, own, domain)
        return if (FachStellen.waehleDrift(korr, wk, domain)) wk else null
    }

    /** Ein Satz: Zeitspanne seiner Wörter, Rohtext und Index des ersten/letzten Worts. */
    data class Satz(val start: Float, val end: Float, val text: String, val first: Int, val last: Int)

    data class Ergebnis(
        val segments: List<Segment>,
        val saetze: Int,
        /** Sätze mit offenen Stellen, die Whisper bewertet hat (auch aus dem Vorlauf). */
        val geprueft: Int,
        val geaendert: Int,
        /** davon schon im Vorlauf bewertet */
        val ausVorlauf: Int,
        val sekunden: Double,
        val beispiele: List<Pair<String, String>> = emptyList(),
    ) {
        fun bericht() = "$geprueft Sätze, $geaendert geändert, ${"%.1f".format(java.util.Locale.ROOT, sekunden)} s" +
            " (davon $ausVorlauf aus dem Vorlauf, $saetze Sätze insgesamt)"
    }

    private var model: AkustikModell? = null
    private val lock = Any()
    private val cache = ConcurrentHashMap<String, String>()
    @Volatile private var stopVorlauf = false
    private var vorlaufThread: Thread? = null

    /** Im Vorlauf bewertete Sätze und Rechenzeit (für den Bericht). */
    @Volatile var vorlaufSaetze = 0
        private set
    @Volatile var vorlaufSekunden = 0.0
        private set

    /** Prüft einen korrigierten Satz auf seiner Audiostelle [a, b) (Samples); Ergebnis: Text danach. */
    private fun pruefe(korr: String, a: Int, b: Int): String? {
        val key = "$a:$b:$korr"
        cache[key]?.let { return it }
        val st = FachStellen.stellen(korr, domain)
        if (!FachStellen.zuPruefen(st)) return null
        val vars = FachStellen.varianten(korr, st, domain = domain)
        if (vars.isEmpty()) return null
        val clip = AudioLevel.applyGain(audio.floats(a, b), gain)
        val prompt = FachStellen.prompt(st)
        val wahl = synchronized(lock) {
            val m = model ?: modell().also { model = it }
            val s = m.score(clip, listOf(korr) + vars.map { it.text }, prompt)
            val v = s.copyOfRange(1, s.size)
            // Gegenprobe ohne Prompt nur für Varianten, die mit Prompt gewinnen (gleicher Ausschnitt, Encoder gemerkt)
            val anw = FachStellen.anwaerter(s[0], vars, v, st)
            val o = if (anw.isEmpty()) DoubleArray(1) else m.score(clip, listOf(korr) + anw.map { vars[it].text })
            FachStellen.entscheide(s[0], vars, v, st, anw.withIndex().associate { (j, k) -> k to o[j + 1] - o[0] })
        }
        val neu = FachStellen.anwenden(korr, st, wahl)
        cache[key] = neu
        return neu
    }

    private fun bounds(sl: List<Satz>, i: Int): IntRange? {
        val s = sl[i]
        if (s.end - s.start > MAX_SATZ || s.end - s.start < 0.2f) return null
        val prevEnd = if (i > 0) sl[i - 1].end else 0f
        val nextStart = if (i + 1 < sl.size) sl[i + 1].start else audio.size / RATE
        // Rand höchstens bis zur Mitte der Pause zum Nachbarsatz (weniger Mithören)
        val a = ((s.start - minOf(RAND_VOR, maxOf(0.08f, (s.start - prevEnd) / 2))) * RATE).toInt().coerceIn(0, audio.size)
        val b = ((s.end + minOf(RAND_NACH, maxOf(0.08f, (nextStart - s.end) / 2))) * RATE).toInt().coerceIn(a, audio.size)
        return if (b - a < RATE / 4) null else a until b
    }

    /**
     * Vorlauf im Hintergrund (niedrige Priorität): prüft die Sätze aus [words] (Live-Mitschrift), bis alle
     * geprüft sind oder [anwenden] beginnt. Fehler beenden nur den Vorlauf.
     */
    fun vorlauf(words: List<TokenAlign.Word>, threadName: String = "ProtokollKI-Fach") {
        if (words.isEmpty()) return
        val t = Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            val t0 = System.nanoTime()
            try {
                val sl = saetze(words)
                for (i in sl.indices) {
                    if (stopVorlauf) break
                    val r = bounds(sl, i) ?: continue
                    if (pruefe(Vocabulary.correct(sl[i].text, own, domain), r.first, r.last + 1) != null) vorlaufSaetze++
                }
            } catch (t: Throwable) {
                runCatching { android.util.Log.w("ProtokollKI", "Fachbegriff-Vorlauf beendet: $t") }
            } finally {
                vorlaufSekunden = (System.nanoTime() - t0) / 1e9
            }
        }, threadName)
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        vorlaufThread = t
        t.start()
    }

    /**
     * Nach der Texterkennung: Sätze aus den endgültigen [words] prüfen (Vorlauf-Ergebnisse übernehmen) und
     * geänderte Sätze in die korrigierten [segments] einsetzen. [onProgress] (erledigt, gesamt) → weiter?
     */
    fun anwenden(
        words: List<TokenAlign.Word>,
        segments: List<Segment>,
        onProgress: (Int, Int) -> Boolean = { _, _ -> true },
    ): Ergebnis {
        val t0 = System.nanoTime()
        stopVorlauf = true
        vorlaufThread?.join()
        val fromCache = cache.size
        val sl = saetze(words)
        val segOf = IntArray(sl.size) { i -> segmentOf(sl[i], segments) }
        val todo = sl.indices.filter { segOf[it] >= 0 }
        val neu = HashMap<Int, Pair<String, String>>()   // Satz → (korrigiert, neu)
        var geprueft = 0
        var cached = 0
        for ((n, i) in todo.withIndex()) {
            if (!onProgress(n, todo.size)) break
            val r = bounds(sl, i) ?: continue
            val korr = Vocabulary.correct(sl[i].text, own, domain)
            val d = drift(korr, r.first, r.last + 1)
            if (d != null) {
                geprueft++
                neu[i] = korr to d
                continue
            }
            val hit = cache.containsKey("${r.first}:${r.last + 1}:$korr")
            val res = pruefe(korr, r.first, r.last + 1) ?: continue
            geprueft++
            if (hit) cached++
            if (res != korr) neu[i] = korr to res
        }
        // Änderungen in die Beiträge einsetzen (Satztext im korrigierten Beitrag suchen)
        val out = segments.toMutableList()
        val beispiele = ArrayList<Pair<String, String>>()
        var geaendert = 0
        for ((i, change) in neu.toSortedMap()) {
            val si = segOf[i]
            val seg = out[si]
            val pos = seg.text.indexOf(change.first)
            if (pos < 0) continue
            out[si] = seg.copy(text = seg.text.substring(0, pos) + change.second + seg.text.substring(pos + change.first.length))
            geaendert++
            if (beispiele.size < 20) beispiele += change
        }
        val sec = (System.nanoTime() - t0) / 1e9
        return Ergebnis(out, sl.size, geprueft, geaendert, cached, sec, beispiele).also { last = it }
    }

    override fun close() {
        stopVorlauf = true
        runCatching { vorlaufThread?.join(60_000) }
        synchronized(lock) {
            model?.close()
            model = null
            runCatching { freiModel?.close() }
            freiModel = null
        }
    }

    companion object {
        private const val RATE = 16000f
        const val RAND_VOR = 0.25f
        const val RAND_NACH = 0.35f
        /** Längere Sätze passen nicht in ein Whisper-Fenster (30 s). */
        const val MAX_SATZ = 28f

        /** Letztes Ergebnis (Gerätetests und Bericht). */
        @Volatile var last: Ergebnis? = null

        private val spaceBeforePunct = Regex(" ([.,!?;:])")
        private val whitespace = Regex("\\s+")

        /** Sätze aus Parakeet-Wörtern: bis zu einem Wort mit . ? ! am Ende. */
        fun saetze(words: List<TokenAlign.Word>): List<Satz> {
            val out = ArrayList<Satz>()
            var first = 0
            for (i in words.indices) {
                val endsSentence = words[i].text.lastOrNull() in setOf('.', '?', '!')
                if (endsSentence || i == words.size - 1) {
                    val ws = words.subList(first, i + 1)
                    val text = ws.joinToString(" ") { it.text }.replace(spaceBeforePunct, "$1")
                        .replace(whitespace, " ").trim()
                    if (text.isNotEmpty()) out += Satz(ws.first().start, ws.last().end, text, first, i)
                    first = i + 1
                }
            }
            return out
        }

        /** Beitrag, in dem der ganze Satz liegt (nach Zeit), sonst -1 (Satz über einen Sprecherwechsel). */
        internal fun segmentOf(s: Satz, segments: List<Segment>): Int {
            val eps = 1e-3f
            val i = segments.indexOfFirst { s.start >= it.start - eps && s.start <= it.end + eps }
            if (i < 0) return -1
            return if (s.end <= segments[i].end + eps) i else -1
        }
    }
}
