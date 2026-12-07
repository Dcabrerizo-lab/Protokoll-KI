package de.protokollki.engine

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Unsichere Fachbegriff-Stellen eines (schon korrigierten) Satzes und die Auswahlregel der akustischen
 * Nachprüfung, genau wie im PC-Programm und in der Messung (pc/pkpc/fach_zweitdurchgang.kandidaten und
 * .stellen, scripts/bench/fach_handy_mess.app_rule; Golden-Datei test/resources/fach_handy/stellen.json):
 *
 *  - Kandidaten: Branchenbegriffe, deren Schreibweise oder Klang einem Fenster ähnelt (bis zur Wortzahl des
 *    Begriffs + 1, mindestens 4 Wörter; auch Teile von Bindestrich-Wörtern; Abkürzungen auch über ihre
 *    Buchstabennamen; Füllwörter am Rand nur als Erweiterung; Teile von Komposita abgewertet), höchstens
 *    [TOP] je Satz.
 *  - Offene Stelle: Kandidat, dessen Begriff noch nicht genau so im Satz steht; überlappende Kandidaten
 *    bilden eine Stelle mit höchstens 3 Vorschlägen.
 *  - Varianten: je Vorschlag ≥ [SCHWELLE] eine; keine, die einen schon richtig geschriebenen Begriff
 *    verliert. Gleiche Schreibung bis auf Leerzeichen/Bindestriche/Punkte gewinnt ohne Akustik.
 *  - Entscheidung: Whisper bewertet Original und Varianten per Teacher Forcing auf derselben Audiostelle,
 *    mit den Vorschlägen als Kontext-Prompt ([prompt]). Je Stelle gewinnt der Vorschlag mit dem höchsten
 *    Gewinn gegenüber dem Original, wenn er positiv ist ([ABSTAND]; sehr ähnliche Vorschläge mit Spielraum
 *    [HOCH_ABSTAND]) und auch ohne Prompt nicht deutlich unwahrscheinlicher ist (Gewinn + Spielraum +
 *    [GEWICHT_OHNE] × Gewinn ohne Prompt > 0). Sonst bleibt der Satz.
 *
 * Messung (scripts/bench/fach_handy_mess.py: Prüfsatz 2970 Begriffe, synthetische Stimmen, kurzes
 * Encoder-Fenster; Python-Nachbau dieser Regel): klar 88,2 → 97,4 %, Lärm 82,4 → 94,4 %, kein richtiger
 * Begriff verloren, 3 von 600 normalen Sätzen geändert (frühere Kandidatensuche und Regel auf denselben
 * Audios: 96,4 / 93,9 %).
 * Reine Logik, ohne android.*.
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
    const val GEWICHT_OHNE = 0.15
    /** Sehr ähnliche Vorschläge (ab [HOCH_AEHNLICH]) dürfen mit Prompt bis zu [HOCH_ABSTAND] schlechter sein. */
    const val HOCH_AEHNLICH = 0.85
    const val HOCH_ABSTAND = 2.0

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

    private val LETTERS = Regex("[\\p{L}\\p{N}_]+")
    private val BUCHSTABE = mapOf('a' to "a", 'b' to "be", 'c' to "ze", 'd' to "de", 'e' to "e", 'f' to "ef",
        'g' to "ge", 'h' to "ha", 'i' to "i", 'j' to "jot", 'k' to "ka", 'l' to "el", 'm' to "em", 'n' to "en",
        'o' to "o", 'p' to "pe", 'q' to "ku", 'r' to "er", 's' to "es", 't' to "te", 'u' to "u", 'v' to "fau",
        'w' to "we", 'x' to "ix", 'y' to "ypsilon", 'z' to "zet")

    /** Abkürzung: höchstens 5 Buchstaben, ein Großbuchstabe nach dem ersten Zeichen (SAPV, VOB, beA). */
    internal fun abkuerzung(term: String): Boolean =
        Fachkorrektur.key(term).length <= 5 && term.drop(1).any { it.isUpperCase() }

    /** Gesprochene Form: Einzelbuchstaben und Großbuchstaben-Wörter (bis 5) als Buchstabennamen. */
    internal fun buchstabiert(w: String): String = buildString {
        for (m in LETTERS.findAll(w)) {
            val tok = m.value
            val upper = tok.any { it.isUpperCase() } && tok.none { it.isLowerCase() }
            if (tok.length == 1 || (upper && tok.length <= 5)) {
                for (c in Fachkorrektur.key(tok)) append(BUCHSTABE[c] ?: c.toString())
            } else append(Fachkorrektur.key(tok))
        }
    }

    private fun wortzahl(t: String) = WORD.findAll(t).count()

    /**
     * Kandidaten (streng), beste zuerst; je Begriff das ähnlichste Fenster. Fenster bis zur Wortzahl des
     * Begriffs + 1 (mindestens 4 Wörter), auch Teile von Bindestrich-Wörtern; Abkürzungen auch über ihre
     * Buchstabennamen („A P V“ → SAPV). Fenster mit Füllwort am Rand nur als Erweiterung eines Kandidaten
     * („noch frisst“ statt „frisst“ → Notfrist).
     */
    fun kandidaten(text: String, domain: List<String>, top: Int = TOP, minScore: Double = SUCHE): List<Kandidat> {
        val toks = WORD.findAll(text).toList()
        val terms = prep(domain)
        val kmax = maxOf(4, terms.maxOfOrNull { wortzahl(it.term) + 1 } ?: 4)
        class Win(val s: Int, val e: Int, val w: String, val n: Int) {
            val key = Fachkorrektur.key(w)
            val code = Vocabulary.colognePhonetic(w)
            val spelled = buchstabiert(w)
            val parts = w.split(SPACE)
            val stop = w.lowercase() in STOP || parts.first().lowercase() in STOP || parts.last().lowercase() in STOP
            val core: Pair<Int, Int>? = if (!stop || w.lowercase() in STOP) null else {
                val ts = WORD.findAll(w).toList()
                var a = 0
                var b = ts.size
                while (a < b && ts[a].value.lowercase() in STOP) a++
                while (b > a && ts[b - 1].value.lowercase() in STOP) b--
                if (a < b) (s + ts[a].range.first) to (s + ts[b - 1].range.last + 1) else null
            }
        }
        val wins = ArrayList<Win>()
        for (i in toks.indices) {
            for (k in 1..minOf(kmax, toks.size - i)) {
                val s = toks[i].range.first
                val e = toks[i + k - 1].range.last + 1
                val w = Win(s, e, text.substring(s, e), k)
                if (w.key.isNotEmpty()) wins += w
            }
            if ('-' in toks[i].value) {
                var pos = toks[i].range.first
                for (part in toks[i].value.split('-')) {
                    if (part.isNotEmpty()) {
                        val w = Win(pos, pos + part.length, part, 1)
                        if (w.key.isNotEmpty()) wins += w
                    }
                    pos += part.length + 1
                }
            }
        }
        val best = LinkedHashMap<String, Kandidat>()
        val ext = HashMap<Triple<String, Int, Int>, Kandidat>()
        for (t in terms) {
            val kt = t.key
            val short = kt.length <= 5
            val abk = abkuerzung(t.term)
            val bt = if (abk) buchstabiert(t.term) else ""
            val nmax = maxOf(4, wortzahl(t.term) + 1)
            for (w in wins) {
                if (w.n > nmax) continue
                if (abk) {
                    if (Math.abs(w.spelled.length - bt.length) > maxOf(3, bt.length / 2) || w.stop) continue
                    val sc = maxOf(sim(w.key, kt), sim(w.spelled, bt)) - 0.1
                    val old = best[t.term]
                    if (sc >= minScore && (old == null || sc > old.score)) best[t.term] = Kandidat(t.term, sc, w.s, w.e, w.w)
                    continue
                }
                if (Math.abs(w.key.length - kt.length) > maxOf(3, kt.length / 2)) continue
                if (w.key.length < 4 || (w.stop && w.core == null)) continue
                var sc = sim(w.key, kt)
                if (t.code.isNotEmpty() && w.code.isNotEmpty() && kt.length >= 7 && t.code.length >= 4 && sc >= 0.6) {
                    sc = maxOf(sc, 0.95 * sim(w.code, t.code))
                }
                if (short) sc -= 0.1   // Abkürzungen: nur sehr nahe Fenster
                if (w.key.length < kt.length && (kt.endsWith(w.key) || kt.startsWith(w.key)) && ' ' !in w.w) {
                    sc -= 0.1   // Teil eines Kompositums ("Beratung" in Fallberatung) ist meist richtig
                }
                if (w.stop) {   // nur als Erweiterung desselben Kandidaten ohne Füllwort am Rand
                    val c = w.core!!
                    val k3 = Triple(t.term, c.first, c.second)
                    val old = ext[k3]
                    if (old == null || sc > old.score) ext[k3] = Kandidat(t.term, sc, w.s, w.e, w.w)
                    continue
                }
                val old = best[t.term]
                if (sc >= minScore && (old == null || sc > old.score)) best[t.term] = Kandidat(t.term, sc, w.s, w.e, w.w)
            }
        }
        for ((term, c) in best.entries.toList()) {
            val x = ext[Triple(term, c.start, c.end)]
            if (x != null && x.score > c.score) best[term] = x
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
    /**
     * Parakeet (mehrsprachig, Sprache nicht festlegbar) rutscht bei Hall/leisen Stellen manchmal ins Englische
     * („I got for Dienst“, „How 1000 Euro“). Eindeutig englische Wörter (keine Lehnwörter wie Team, Software,
     * okay; keine Wörter, die es auch im Deutschen gibt) – wortgleich mit fach_zweitdurchgang.ENGLISCH am PC.
     */
    val ENGLISCH: Set<String> = ("the to of and for you your i i'm i'll it's got get how what is are were with this " +
        "that these those there they them we our my me be been being have has had does did would could should please " +
        "thanks thank exactly yes yeah well right because about which who where when why from into just very really " +
        "documentation").split(' ').toSet()
    private val EN_WORT = Regex("[A-Za-z']+")

    /** Anzahl eindeutig englischer Wörter (für deutsche Besprechungen). */
    fun englisch(text: String): Int = EN_WORT.findAll(text).count { it.value.lowercase() in ENGLISCH }

    /**
     * Englisch-Ausrutscher: die deutsche Neuerkennung [frei] ersetzt den Satz, wenn sie weniger englische Wörter
     * hat, etwa gleich lang ist und kein Branchenbegriff des Satzes verloren geht.
     */
    private val ANREDE = Regex("(?<![\\p{L}\\p{N}_])(?:Frau|Herrn?)\\s+(?:Dr\\.\\s+)?[A-ZÄÖÜ]")
    private val KUERZEL = Regex("(?<![\\p{L}\\p{N}_])[A-ZÄÖÜ]{2,}(?![\\p{L}\\p{N}_])")

    /** Abkürzungen, die nur die freie Erkennung schreibt und die kein Branchenbegriff sind („Them Sitzung“ → „TM-Sitzung“). */
    fun neueKuerzel(korr: String, frei: String, domain: List<String>): Set<String> =
        KUERZEL.findAll(frei).map { it.value }.toSet() - KUERZEL.findAll(korr).map { it.value }.toSet() - domain.toSet()

    fun waehleDrift(korr: String, frei: String, domain: List<String>): Boolean {
        if (frei.isBlank() || englisch(frei) >= englisch(korr) || neueKuerzel(korr, frei, domain).isNotEmpty()) return false
        // eine Anrede („…, Frau Lorenz?“) darf nicht verloren gehen
        if (ANREDE.findAll(frei).count() < ANREDE.findAll(korr).count()) return false
        val nw = WORD.findAll(frei).count(); val np = WORD.findAll(korr).count()
        if (nw == 0 || nw < np / 2 - 1 || nw > 2 * np + 3) return false
        return domain.filter { gefunden(it, korr) }.all { gefunden(it, frei) }
    }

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

    /** Variante zulässig: kein Begriff aus [vorher] (richtig im Original) geht verloren. */
    internal fun zulaessig(window: String, term: String, neu: String, vorher: List<String>): Boolean =
        vorher.all { gefunden(it, neu) }

    /**
     * Vorschlag unterscheidet sich vom Fenster nur in Leerzeichen, Bindestrichen, Punkten oder Groß-/Klein-
     * schreibung (gleicher Schlüssel, „schwer behinderten“ → schwerbehinderten): gewinnt ohne Akustik.
     */
    internal fun gleicheSchreibung(stellen: List<Stelle>, v: Variante): Boolean =
        Fachkorrektur.key(stellen[v.stelle].window) == Fachkorrektur.key(stellen[v.stelle].vorschlaege[v.vorschlag].term)

    /** Kontext-Prompt der Nachprüfung: alle Vorschläge der offenen Stellen als Komma-Liste („A, B, C.“). */
    fun prompt(stellen: List<Stelle>): String {
        val terms = stellen.flatMap { s -> s.vorschlaege.map { it.term } }.distinct()
        return if (terms.isEmpty()) "" else terms.joinToString(", ") + "."
    }

    /** Spielraum einer Variante: [HOCH_ABSTAND] für Vorschläge ab [HOCH_AEHNLICH], sonst 0. */
    internal fun spielraum(stellen: List<Stelle>, v: Variante): Double =
        if (stellen[v.stelle].vorschlaege[v.vorschlag].score >= HOCH_AEHNLICH) HOCH_ABSTAND else 0.0

    /** Varianten (Indizes), deren Bewertung mit Prompt das Original übertrifft: nur sie brauchen die zweite Bewertung. */
    fun anwaerter(original: Double, varianten: List<Variante>, scores: DoubleArray, stellen: List<Stelle>): List<Int> =
        varianten.indices.filter {
            scores[it] - original > ABSTAND - spielraum(stellen, varianten[it]) &&
                stellen[varianten[it].stelle].vorschlaege[varianten[it].vorschlag].score >= SCHWELLE
        }

    /**
     * Auswahlregel: je Stelle der Vorschlag mit der höchsten Bewertung, wenn er das Original um mehr als
     * [ABSTAND] − [spielraum] übertrifft (Gleichstand: der zuerst bewertete). [ohne]: wenn angegeben (Bewertung mit Prompt),
     * je Variante der Gewinn ohne Prompt; fehlt er, gewinnt die Variante nicht. Gleiche Schreibung
     * ([gleicheSchreibung]) gewinnt immer (die erste). Ergebnis: Stelle → Vorschlag.
     */
    fun entscheide(original: Double, varianten: List<Variante>, scores: DoubleArray, stellen: List<Stelle>,
                   ohne: Map<Int, Double>? = null): Map<Int, Int> {
        val best = HashMap<Int, Pair<Int, Double>>()
        for ((i, v) in varianten.withIndex()) {
            val s = scores[i]
            if (stellen[v.stelle].vorschlaege[v.vorschlag].score >= SCHWELLE && gleicheSchreibung(stellen, v)) {
                val b = best[v.stelle]
                if (b == null || b.second < Double.POSITIVE_INFINITY) best[v.stelle] = v.vorschlag to Double.POSITIVE_INFINITY
                continue
            }
            val m = spielraum(stellen, v)
            if (ohne != null) {
                val o = ohne[i] ?: continue
                if (s - original + m + GEWICHT_OHNE * o <= 0) continue
            }
            if (s - original > ABSTAND - m && stellen[v.stelle].vorschlaege[v.vorschlag].score >= SCHWELLE) {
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
