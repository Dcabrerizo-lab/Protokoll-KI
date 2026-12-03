package de.protokollki.engine

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Unsichere Fachbegriff-Stellen eines (schon korrigierten) Satzes und die Auswahlregel der akustischen
 * Nachprüfung, genau wie in der Messung (scripts/bench: fach_kandidaten.candidates, fach_llm.groups,
 * fach_rescore.decide, fach_llm.apply; Golden-Datei test/resources/fach_handy/stellen.json):
 *
 *  - Kandidaten: Branchenbegriffe, deren Schreibweise oder Klang einem Fenster aus 1–4 Wörtern ähnelt
 *    (streng: keine Füllwörter am Rand, Teile von Komposita abgewertet), höchstens [TOP] je Satz.
 *  - Offene Stelle: Kandidat, dessen Begriff noch nicht genau so im Satz steht; überlappende Kandidaten
 *    bilden eine Stelle mit höchstens 3 Vorschlägen.
 *  - Varianten: je Vorschlag ≥ [SCHWELLE] eine; keine, die einen schon richtig geschriebenen Begriff
 *    verliert oder ein einzelnes Wort nur zum längeren Kompositum ergänzt („Beratungen“ → Beratungsschein).
 *  - Entscheidung: Whisper bewertet Original und Varianten per Teacher Forcing auf derselben Audiostelle,
 *    mit den Vorschlägen als Kontext-Prompt ([prompt]). Je Stelle gewinnt der Vorschlag mit dem höchsten
 *    Gewinn gegenüber dem Original, wenn er positiv ist ([ABSTAND]) und auch ohne Prompt nicht deutlich
 *    unwahrscheinlicher ist (Gewinn + [GEWICHT_OHNE] × Gewinn ohne Prompt > 0). Sonst bleibt der Satz.
 *
 * Messung mit Prompt und Regeln (scripts/bench/fach_handy_mess.py, Prüfsatz, Whisper small, kurzes Fenster):
 * klar 93,8 → 96,3 %, Lärm 90,2 → 93,8 %, keine Verschlechterung, 0 von 600 normalen Sätzen geändert.
 *
 * Messung (Prüfsatz 2970 Begriffe, synthetische Stimmen, kurzes Encoder-Fenster): klar 88,4 → 93,9 %,
 * Lärm 81,9 → 90,2 %, Fernmikrofon 36,0 → 50,7 %, keine Verschlechterung; 1 von 825 geprüften normalen
 * Sätzen geändert. Diese Kotlin-Umsetzung (gleiche Stellen 2380/2380) erreicht auf demselben Prüfsatz
 * klar 93,6 %, Lärm 90,1 %, fern 50,5 %; 98,5 % der Einzelentscheidungen stimmen mit der Messung überein,
 * der Rest liegt im Rauschen des quantisierten Modells. Reine Logik, ohne android.*.
 */
object FachStellen {
    /** Mindest-Ähnlichkeit (gerundet auf 3 Stellen) eines Vorschlags, der gewinnen darf. */
    const val SCHWELLE = 0.72
    /** Kandidatensuche (wie die Messung; Vorschläge darunter werden nie bewertet). */
    const val SUCHE = 0.62
    const val TOP = 8
    const val MAX_VORSCHLAEGE = 3
    /** Abstand der Log-Wahrscheinlichkeit, um den ein Vorschlag das Original übertreffen muss. */
    const val ABSTAND = 0.0
    /** Gewicht des Gewinns ohne Prompt: Prompt-Gewinn + GEWICHT_OHNE × Gewinn ohne Prompt muss positiv sein. */
    const val GEWICHT_OHNE = 0.1

    private val WORD = Regex("[\\p{L}\\p{N}_]+(?:-[\\p{L}\\p{N}_]+)*")
    private val SPACE = Regex("\\s+")
    private val STOP = setOf("und", "oder", "aber", "die", "der", "das", "den", "dem", "des", "ein", "eine", "einen",
        "einem", "einer", "ist", "sind", "war", "wir", "sie", "ich", "es", "er", "zu", "in", "im", "an", "am", "auf",
        "mit", "von", "vor", "für", "um", "so", "wie", "wenn", "dass", "nicht", "auch", "noch", "nur", "uns",
        "sich", "hat", "haben", "wird", "werden", "kann", "muss", "müssen", "jetzt", "durch", "über", "bei")

    data class Kandidat(val term: String, val score: Double, val start: Int, val end: Int, val window: String)

    /** Ein Vorschlag einer Stelle: Begriff und Ähnlichkeit (auf 3 Stellen gerundet, wie in der Messung). */
    data class Vorschlag(val term: String, val score: Double)

    data class Stelle(val start: Int, val end: Int, val window: String, val vorschlaege: List<Vorschlag>)

    private class Prep(val term: String, val key: String, val code: String)

    private val prepCache = object : LinkedHashMap<List<String>, List<Prep>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<String>, List<Prep>>?) = size > 4
    }

    private fun prep(domain: List<String>): List<Prep> = synchronized(prepCache) {
        prepCache.getOrPut(domain) {
            val seen = HashSet<String>()
            domain.mapNotNull { t ->
                val k = Fachkorrektur.key(t)
                if (k.isEmpty() || !seen.add(t)) null else Prep(t, k, Vocabulary.colognePhonetic(t))
            }
        }
    }

    /** Ähnlichkeit 0…1 über die längste gemeinsame Teilfolge (wie rapidfuzz Indel.normalized_similarity). */
    internal fun sim(a: String, b: String): Double {
        val total = a.length + b.length
        if (total == 0) return 1.0
        var prev = IntArray(b.length + 1)
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else maxOf(prev[j], cur[j - 1])
            }
            val t = prev; prev = cur; cur = t
        }
        val dist = total - 2 * prev[b.length]
        return 1.0 - dist.toDouble() / total
    }

    /** Kandidaten (streng), beste zuerst; je Begriff das ähnlichste Fenster. */
    fun kandidaten(text: String, domain: List<String>, top: Int = TOP, minScore: Double = SUCHE): List<Kandidat> {
        val toks = WORD.findAll(text).toList()
        class Win(val s: Int, val e: Int, val w: String, val key: String, val code: String, val skip: Boolean)
        val wins = ArrayList<Win>()
        for (i in toks.indices) {
            for (k in 1..minOf(4, toks.size - i)) {
                val s = toks[i].range.first
                val e = toks[i + k - 1].range.last + 1
                val w = text.substring(s, e)
                val kw = Fachkorrektur.key(w)
                if (kw.isEmpty()) continue
                val parts = w.split(SPACE)
                val skip = kw.length < 4 || w.lowercase() in STOP || parts.first().lowercase() in STOP ||
                    parts.last().lowercase() in STOP
                wins += Win(s, e, w, kw, Vocabulary.colognePhonetic(w), skip)
            }
        }
        val best = LinkedHashMap<String, Kandidat>()
        for (t in prep(domain)) {
            val kt = t.key
            val short = kt.length <= 5
            for (w in wins) {
                if (Math.abs(w.key.length - kt.length) > maxOf(3, kt.length / 2)) continue
                if (w.skip) continue
                var sc = sim(w.key, kt)
                if (t.code.isNotEmpty() && w.code.isNotEmpty() && kt.length >= 7 && t.code.length >= 4 && sc >= 0.6) {
                    sc = maxOf(sc, 0.95 * sim(w.code, t.code))
                }
                if (short) sc -= 0.1   // Abkürzungen: nur sehr nahe Fenster
                if (w.key.length < kt.length && (kt.endsWith(w.key) || kt.startsWith(w.key)) && ' ' !in w.w) {
                    sc -= 0.1   // Teil eines Kompositums ("Beratung" in Fallberatung) ist meist richtig
                }
                val old = best[t.term]
                if (sc >= minScore && (old == null || sc > old.score)) best[t.term] = Kandidat(t.term, sc, w.s, w.e, w.w)
            }
        }
        return best.values.sortedByDescending { it.score }.take(top)
    }

    /** Offene Stellen des Satzes (Kandidaten, deren Begriff noch nicht genau so dasteht), nach Position. */
    fun stellen(text: String, domain: List<String>): List<Stelle> {
        if (domain.isEmpty() || text.isBlank()) return emptyList()
        class G(val start: Int, val end: Int, val win: String, val c: MutableList<Vorschlag>)
        val out = ArrayList<G>()
        for (c in kandidaten(text, domain).filter { !gefunden(it.term, text) }) {
            val g = out.firstOrNull { c.start < it.end && c.end > it.start }
            if (g == null) out += G(c.start, c.end, c.window, mutableListOf(Vorschlag(c.term, round3(c.score))))
            else if (g.c.size < MAX_VORSCHLAEGE) g.c += Vorschlag(c.term, round3(c.score))
        }
        return out.sortedBy { it.start }.map { Stelle(it.start, it.end, it.win, it.c) }
    }

    /** Wie Pythons round(x, 3) (exakter Binärwert, halbe auf gerade). */
    internal fun round3(x: Double): Double = BigDecimal(x).setScale(3, RoundingMode.HALF_EVEN).toDouble()

    /** Nur Stellen mit mindestens einem Vorschlag ≥ [SCHWELLE] lohnen die Nachprüfung. */
    fun zuPruefen(stellen: List<Stelle>): Boolean = stellen.any { s -> s.vorschlaege.any { it.score >= SCHWELLE } }

    /** Eine Variante: Stelle [stelle] durch Vorschlag [vorschlag] ersetzt, alles andere wie im Original. */
    data class Variante(val stelle: Int, val vorschlag: Int, val text: String)

    /**
     * Varianten zum Bewerten (nur Vorschläge ≥ [SCHWELLE]; schwächere könnten ohnehin nicht gewinnen). Mit
     * [domain] ohne Varianten, die einen schon richtig geschriebenen Begriff verlieren ([zulaessig]).
     */
    fun varianten(text: String, stellen: List<Stelle>, min: Double = SCHWELLE, domain: List<String>? = null): List<Variante> {
        val vorher = domain?.filter { gefunden(it, text) }.orEmpty()
        val out = ArrayList<Variante>()
        for ((gi, g) in stellen.withIndex()) for ((ci, v) in g.vorschlaege.withIndex()) {
            if (v.score < min) continue
            val neu = anwenden(text, stellen, mapOf(gi to ci))
            if (domain != null && !zulaessig(g.window, v.term, neu, vorher)) continue
            out += Variante(gi, ci, neu)
        }
        return out
    }

    /**
     * Variante zulässig: kein Begriff aus [vorher] (richtig im Original) geht verloren, und ein einzelnes Wort
     * wird nicht nur zum längeren Kompositum ergänzt (Stamm des Worts ab 5 Buchstaben ist Anfang des Begriffs).
     */
    internal fun zulaessig(window: String, term: String, neu: String, vorher: List<String>): Boolean {
        if (vorher.any { !gefunden(it, neu) }) return false
        if (window.any { it.isWhitespace() }) return true
        val kt = Fachkorrektur.key(term)
        return Vocabulary.stems(Fachkorrektur.key(window)).none { it.length >= 5 && kt.startsWith(it) && kt.length > it.length + 2 }
    }

    /** Kontext-Prompt der Nachprüfung: alle Vorschläge der offenen Stellen als Komma-Liste („A, B, C.“). */
    fun prompt(stellen: List<Stelle>): String {
        val terms = stellen.flatMap { s -> s.vorschlaege.map { it.term } }.distinct()
        return if (terms.isEmpty()) "" else terms.joinToString(", ") + "."
    }

    /** Varianten (Indizes), deren Bewertung mit Prompt das Original übertrifft: nur sie brauchen die zweite Bewertung. */
    fun anwaerter(original: Double, varianten: List<Variante>, scores: DoubleArray, stellen: List<Stelle>): List<Int> =
        varianten.indices.filter { scores[it] - original > ABSTAND && stellen[varianten[it].stelle].vorschlaege[varianten[it].vorschlag].score >= SCHWELLE }

    /**
     * Auswahlregel: je Stelle der Vorschlag mit der höchsten Bewertung, wenn er das Original um mehr als
     * [ABSTAND] übertrifft (Gleichstand: der zuerst bewertete). [ohne]: wenn angegeben (Bewertung mit Prompt),
     * je Variante der Gewinn ohne Prompt; fehlt er, gewinnt die Variante nicht. Ergebnis: Stelle → Vorschlag.
     */
    fun entscheide(original: Double, varianten: List<Variante>, scores: DoubleArray, stellen: List<Stelle>,
                   ohne: Map<Int, Double>? = null): Map<Int, Int> {
        val best = HashMap<Int, Pair<Int, Double>>()
        for ((i, v) in varianten.withIndex()) {
            val s = scores[i]
            if (ohne != null) {
                val o = ohne[i] ?: continue
                if (s - original + GEWICHT_OHNE * o <= 0) continue
            }
            if (s - original > ABSTAND && stellen[v.stelle].vorschlaege[v.vorschlag].score >= SCHWELLE) {
                val b = best[v.stelle]
                if (b == null || s > b.second) best[v.stelle] = v.vorschlag to s
            }
        }
        return best.mapValues { it.value.first }
    }

    /** Gewählte Vorschläge (Stelle → Vorschlag) einsetzen. */
    fun anwenden(text: String, stellen: List<Stelle>, wahl: Map<Int, Int>): String {
        val sb = StringBuilder(text)
        var shift = 0
        for ((i, g) in stellen.withIndex()) {
            val ci = wahl[i] ?: continue
            val term = g.vorschlaege[ci].term
            sb.replace(g.start + shift, g.end + shift, term)
            shift += term.length - (g.end - g.start)
        }
        return sb.toString()
    }

    private fun same(a: String, b: String): Boolean =
        a == b || (a.drop(1) == b.drop(1) && a.take(1).lowercase() == b.take(1).lowercase())

    /**
     * Fachbegriff genau im Text. Das letzte Wort (Kern) muss genau stimmen, vorangehende Adjektive dürfen
     * gebeugt sein („der besonderen Wohnform“ für „Besondere Wohnform“).
     */
    fun gefunden(term: String, text: String): Boolean {
        val tw = Vocabulary.WORD.findAll(term).map { it.value.trimEnd('-') }.toList()
        if (tw.isEmpty()) return false
        val keepDash = term.endsWith("-")
        val tt = Vocabulary.WORD.findAll(text).map { if (keepDash) it.value else it.value.trimEnd('-') }.toList()
        for (i in 0..tt.size - tw.size) {
            var ok = true
            for ((j, w) in tw.withIndex()) {
                val t = tt[i + j]
                ok = if (j == tw.size - 1 || w == "und") same(t, w)
                else same(t, w) || Vocabulary.stems(Vocabulary.flat(t)).any { it in Vocabulary.stems(Vocabulary.flat(w)) }
                if (!ok) break
            }
            if (ok) return true
        }
        return false
    }
}
