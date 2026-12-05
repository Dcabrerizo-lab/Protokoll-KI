package de.protokollki.engine

import de.protokollki.data.Evidence
import de.protokollki.data.ItemEvidence
import de.protokollki.data.Meeting
import java.security.MessageDigest
import java.text.Normalizer
import kotlin.math.floor
import kotlin.math.ln

/**
 * Belege je Satz: jeder Satz des Protokolls wird nachträglich den Redebeiträgen zugeordnet, aus denen er stammt
 * (reine Logik, ohne android.*). Gleiche Regeln wie pc/pkpc/belege.py, Golden-Datei
 * app/src/test/resources/belege_paritaet.json.
 *
 * Das Sprachmodell gibt dafür nichts zusätzlich aus: lexikalische Ausrichtung (gewichtete Token-Überdeckung mit
 * BM25-IDF, Namen und Zahlen stärker, Zahlwörter → Ziffern, abgetrennte Verbteile, Ablaut/Endungen, wenige Synonyme,
 * sprechende Person, nur angesprochene Namen schwächer), vorhandene Belege (Topic.refs usw.) als bevorzugter
 * Suchraum. Je Satz: Segment-Indizes (bestes zuerst), leer = „nicht im Transkript gefunden“, null = nichts zu
 * belegen (Gruß, „Keine.“).
 */
object Belege {
    const val VERSION = 2

    // Schwellen (gleich in belege.py)
    private const val MIN_COVERAGE = 0.40
    private const val EXTRA_GAIN = 0.15
    private const val NEIGHBOURHOOD = 4
    private const val MAX_REFS = 3
    const val PRIOR_OWN = 1.15
    const val PRIOR_NEAR = 1.05
    const val PRIOR_TOPIC = 1.10
    private const val ABSENT_WEIGHT = 0.5
    private const val NAME_BOOST = 1.5
    private const val PAIR_COVERAGE = 0.6
    private const val PAIR_MIN_WORDS = 4
    private const val SPEAKER_MATCH = 0.6
    private const val PARTIAL = 0.7
    private const val FUZZY_MIN = 6
    private const val FUZZY_TWO = 8

    private val SPLIT_ABBREV = setOf(
        "bzw", "ca", "dr", "nr", "fr", "hr", "prof", "str", "tel", "usw", "vgl", "ggf", "evtl", "inkl", "etc",
        "abs", "std", "min", "mio", "mrd", "ms", "mr", "mrs", "st", "no", "vs", "jan", "feb", "aug", "sep",
        "sept", "okt", "nov", "dez", "bspw", "sog", "zzgl", "max", "co", "lt", "gem", "ff",
    )

    private val STOP: Set<String> = """
        aber alle allem allen aller alles als also am an ans auch auf aus bei beim bin bis bitte bzw da dabei dadurch
        dafuer dafür dagegen damit dann darauf darum das dass dein dem den denn der des dessen deshalb die dies diese
        diesem diesen dieser dieses doch dort du durch ein eine einem einen einer eines er es etwa euch euer für fuer
        gegen gibt hab habe haben hat hatte hätte ich ihm ihn ihnen ihr ihre im in ist ja jede jedem jeden jeder jedes
        jetzt kann kein keine können koennen könnte man mehr mein mich mir mit muss müssen nach nicht nichts noch nun nur
        ob oder ohne schon sehr sein seine seiner sich sie sind so soll sollen sollte sondern sowie über ueber um und
        uns unser unter vom von vor war waren warum was weil wenn wer werden wie wieder wir wird wo wurde wurden zu zum
        zur zwischen okay ok gut genau mal eben halt eigentlich ganz gerne prima danke vielen dank hallo guten liebe
        lieber kolleginnen kollegen grüße grüsse grussen grüssen viele herzliche herzlichen betreff frau herr herrn hr
        fr dr prof heute gestern bereits ebenfalls ggf etc sich selbst wer wurde worden sei seien beim einmal
        a an the and or but if of to in on at by for with from as is are was were be been being it its this that these
        those i you he she we they me him her us them my your our their will would shall should can could may might
        must do does did have has had not no yes so then than there here what which who whom when where why how all
        any each also just about into over under up down out more most very too only own same such thanks thank
        hello hi dear regards best please mr mrs ms today
        wegen aufgrund ausserdem zusätzlich zusaetzlich laut erst stattdessen because due erneut nochmals again
    """.trim().split(Regex("\\s+")).toSet()

    private const val GENERIC_WORDS = "durchführen durchgeführt durchführt erledigen erledigt machen macht gemacht " +
        "kümmern kümmert übernehmen übernimmt übernommen handle handled carry"
    private val HONORIFIC = setOf("frau", "herr", "herrn", "ms", "mr", "mrs", "dr")

    /** Abtrennbare Verbteile am Satzende: „ich sammle das Geld ein“ ~ „einsammeln“. */
    private val PARTICLES = setOf("ab", "an", "auf", "aus", "bei", "durch", "ein", "fest", "fort", "her", "hin", "los",
        "mit", "nach", "um", "vor", "weg", "weiter", "zu", "zurück", "zusammen")
    private val PARTICLE_ORDER = PARTICLES.sortedWith(compareBy({ -it.length }, { it }))

    /** Gleichbedeutende Wörter (erstes = Grundwort), wie _SYNONYMS in belege.py. */
    private val SYNONYMS = listOf(
        "kaputt defekt beschädigt", "verspätung verzug verzögerung verzögert verspätet", "anrufen telefonieren",
        "beginnen anfangen starten begin start", "prüfen überprüfen kontrollieren checken check verify",
        "informieren benachrichtigen inform notify", "bestellen ordern order", "broken faulty damaged",
        "delay delayed", "finish complete",
    )
    private val DE_UNITS = mapOf("null" to 0, "eins" to 1, "ein" to 1, "zwei" to 2, "zwo" to 2, "drei" to 3, "vier" to 4,
        "fuenf" to 5, "fünf" to 5, "sechs" to 6, "sieben" to 7, "acht" to 8, "neun" to 9)
    private val DE_TEENS = mapOf("zehn" to 10, "elf" to 11, "zwölf" to 12, "zwoelf" to 12, "dreizehn" to 13,
        "vierzehn" to 14, "fünfzehn" to 15, "fuenfzehn" to 15, "sechzehn" to 16, "siebzehn" to 17, "achtzehn" to 18,
        "neunzehn" to 19)
    private val DE_TENS = mapOf("zwanzig" to 20, "dreissig" to 30, "vierzig" to 40, "fünfzig" to 50, "fuenfzig" to 50,
        "sechzig" to 60, "siebzig" to 70, "achtzig" to 80, "neunzig" to 90)
    private val EN_ONES = mapOf("zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
        "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70, "eighty" to 80,
        "ninety" to 90, "hundred" to 100, "thousand" to 1000)
    private val EN_ORD = mapOf("first" to 1, "second" to 2, "third" to 3, "fifth" to 5, "eighth" to 8, "ninth" to 9,
        "twelfth" to 12)
    private val ORD_SPECIAL = mapOf("er" to 1, "ers" to 1, "drit" to 3, "sieb" to 7, "ach" to 8)
    private val ORD_SUFFIXES = listOf("sten", "ster", "stes", "stem", "ste", "ten", "ter", "tes", "tem", "te")
    private val MONTHS = mapOf(
        "januar" to 1, "jänner" to 1, "februar" to 2, "märz" to 3, "maerz" to 3, "april" to 4, "mai" to 5, "juni" to 6,
        "juli" to 7, "august" to 8, "september" to 9, "oktober" to 10, "november" to 11, "dezember" to 12,
        "january" to 1, "february" to 2, "march" to 3, "may" to 5, "june" to 6, "july" to 7, "october" to 10,
        "december" to 12,
    )
    private val STEM_SUFFIXES = listOf("ing", "ed", "ern", "em", "en", "er", "es", "e", "n", "s", "t")
    private val ARTICLES = setOf("ein", "eine", "einen", "einem", "einer", "eines")

    private val TOKEN = Regex("[\\p{L}\\p{N}]+")
    private val THOUSANDS = Regex("(?<=[0-9])[.'’](?=[0-9]{3}(?![0-9]))")
    private val DATE = Regex("(?<![0-9])([0-9]{1,2})\\. ?([0-9]{1,2})\\.(?![0-9])")
    private val LIST_MARK = Regex("^[ \\t]*(?:[-*•–][ \\t]+|[0-9]{1,2}[.)][ \\t]+|#+[ \\t]*)")
    private val END = Regex("[.!?…]+[\"'”“’)\\]]*")
    private const val WS = " \t\r\u000C\u000B   "
    private const val OPENERS = "„\"'(«‚"

    // ------------------------------------------------------------------ Sätze

    /** Sätze als Bereiche im Text (wie split_sentences in belege.py). */
    fun splitSentences(text: String): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var pos = 0
        for (line in text.split("\n")) {
            val start = pos
            pos += line.length + 1
            var s = LIST_MARK.find(line)?.range?.let { it.last + 1 } ?: 0
            var i = s
            while (true) {
                val m = END.find(line, i) ?: break
                val end = m.range.last + 1
                i = end
                if (end < line.length && line[end] !in WS) continue
                var j = end
                while (j < line.length && line[j] in WS) j++
                if (j >= line.length) break
                val nxt = line[j]
                if (!(nxt.isUpperCase() || isDecimalChar(nxt) || nxt in OPENERS)) continue
                if (line[m.range.first] == '.' && noBreakBefore(line, m.range.first)) continue
                add(out, line, start, s, end)
                s = j
            }
            add(out, line, start, s, line.length)
        }
        return out
    }

    fun sentences(text: String): List<String> = splitSentences(text).map { text.substring(it.first, it.last + 1) }

    private fun noBreakBefore(line: String, dot: Int): Boolean {
        var k = dot
        while (k > 0 && line[k - 1].isLetterOrDigit()) k--
        val word = line.substring(k, dot)
        if (word.isEmpty()) return false
        if (isDecimal(word)) return word.length <= 2
        return word.length == 1 || word.lowercase() in SPLIT_ABBREV
    }

    private fun add(out: MutableList<IntRange>, line: String, offset: Int, a0: Int, b0: Int) {
        var a = a0
        var b = b0
        while (a < b && line[a] in WS) a++
        while (b > a && line[b - 1] in WS) b--
        if (b > a) out += (offset + a) until (offset + b)
    }

    // ------------------------------------------------------------------ Wörter

    private fun isDecimalChar(c: Char) = Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER.toInt()
    private fun isDecimal(s: String) = s.isNotEmpty() && s.all(::isDecimalChar)

    private fun deNumber(w: String): Int? {
        if (w.isEmpty()) return null
        for ((word, mul, maxRest) in listOf(Triple("tausend", 1000, 1000), Triple("hundert", 100, 100))) {
            if (w.contains(word)) {
                val left = w.substringBefore(word)
                val right = w.substringAfter(word)
                val lv = if (left == "" || left == "ein" || left == "eins") 1 else deNumber(left)
                val rv = if (right == "") 0 else deNumber(right.removePrefix("und"))
                if (lv == null || rv == null || rv >= maxRest) return null
                if (mul == 100 && lv >= 100) return null
                return lv * mul + rv
            }
        }
        DE_UNITS[w]?.let { return it }
        DE_TEENS[w]?.let { return it }
        DE_TENS[w]?.let { return it }
        if (w.contains("und")) {
            val left = w.substringBefore("und")
            val right = w.substringAfter("und")
            if (left in DE_UNITS && left != "null" && left != "eins" && right in DE_TENS) {
                return DE_UNITS.getValue(left) + DE_TENS.getValue(right)
            }
        }
        return null
    }

    private fun number(w: String): Int? {
        if (w in ARTICLES) return null
        EN_ONES[w]?.let { return it }
        EN_ORD[w]?.let { return it }
        if (w.endsWith("ieth")) EN_ONES[w.dropLast(4) + "y"]?.let { return it }
        if (w.endsWith("th")) EN_ONES[w.dropLast(2)]?.let { return it }
        deNumber(w)?.let { return it }
        for (suf in ORD_SUFFIXES) {
            if (w.endsWith(suf) && w.length > suf.length) {
                val base = w.dropLast(suf.length)
                ORD_SPECIAL[base]?.let { return it }
                val v = deNumber(base)
                if (v != null && base != "ein" && base != "eins") return v
            }
        }
        return null
    }

    /** Grobe Grundform (wie stem in belege.py). [lowerCase]: Wort stand klein im Text. */
    fun stem(word: String, lowerCase: Boolean = false): String {
        var w = word
        if (isDecimal(w) || (w.startsWith("m") && isDecimal(w.substring(1)))) return w
        if (lowerCase && w.length >= 7 && w.startsWith("ge") && (w.endsWith("t") || w.endsWith("en"))) {
            w = w.substring(2)
        } else if (lowerCase && w.length >= 8 && (w.endsWith("t") || w.endsWith("en"))) {
            // Partizip trennbarer Verben: angerufen → anrufen, ausgehängt → aushängt
            for (p in PARTICLE_ORDER) {
                if (w.startsWith(p + "ge") && w.length - p.length >= 7) {
                    w = p + w.substring(p.length + 2)
                    break
                }
            }
        }
        repeat(2) {
            val suf = STEM_SUFFIXES.firstOrNull { w.endsWith(it) && w.length - it.length >= 4 } ?: return w
            w = w.dropLast(suf.length)
        }
        return w
    }

    private val GENERIC: Set<String> by lazy { GENERIC_WORDS.split(" ").map { stem(it.replace("ß", "ss"), true) }.toSet() }

    private val SYN: Map<String, String> by lazy {
        val out = LinkedHashMap<String, String>()
        for (group in SYNONYMS) {
            val ws = group.split(" ")
            val base = stem(ws[0].replace("ß", "ss"), true)
            for (w0 in ws) {
                val w = w0.replace("ß", "ss")
                for (low in listOf(true, false)) out.putIfAbsent(stem(w, low), base)
            }
        }
        out
    }

    class Token(val stem: String, val number: Boolean, val name: Boolean)

    private fun norm(text: String): String {
        val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
        return DATE.replace(THOUSANDS.replace(nfc, "")) { mr -> "${mr.groupValues[1]} m${mr.groupValues[2].toInt()} " }
    }

    private fun wordsOf(t: String): List<Pair<String, Boolean>> =
        TOKEN.findAll(t).map { it.value.lowercase().replace("ß", "ss") to it.value[0].isLowerCase() }.toList()

    private fun words(text: String): List<Pair<String, Boolean>> = wordsOf(norm(text))

    private val CLAUSE = Regex("[,;:.!?…()\\[\\]\"„“”–—\n]")

    /** Zusammengesetzte Verben aus Teilsätzen, die mit einem Verbteil enden (lade … ein → einlade). */
    private fun separable(text: String): List<String> {
        val out = mutableListOf<String>()
        for (clause in norm(text).split(CLAUSE)) {
            val ws = wordsOf(clause)
            if (ws.size < 2 || ws.last().first !in PARTICLES) continue
            val part = ws.last().first
            for ((w, low) in ws.dropLast(1)) {
                if (low && w.length >= 3 && w !in STOP && w !in PARTICLES && !isDecimal(w)) out += part + w
            }
        }
        return out
    }

    fun rawTokens(text: String): List<String> = words(text).map { it.first }

    /** Inhaltswörter (wie tokens in belege.py). */
    fun tokens(text: String, names: Set<String> = emptySet()): List<Token> {
        val out = mutableListOf<Token>()
        var prev = ""
        for ((w, low) in words(text)) {
            val afterHonorific = prev in HONORIFIC
            prev = w
            if (isDecimal(w)) {
                out += Token(if (w.length <= 9) w.toInt().toString() else w, true, false)
                continue
            }
            if (w in STOP || w.length < 2) continue
            if (w in MONTHS || (w[0] == 'm' && isDecimal(w.substring(1)) && w.length <= 3)) {
                out += Token(MONTHS[w]?.let { "m$it" } ?: w, true, false)
                continue
            }
            val n = number(w)
            if (n != null) {
                out += Token(n.toString(), true, false)
                continue
            }
            val st = stem(w, low)
            out += Token(SYN[st] ?: st, false, afterHonorific || w in names)
        }
        for (w in separable(text)) {
            val st = stem(w, true)
            out += Token(SYN[st] ?: st, false, false)
        }
        return out
    }

    /** Für die Golden-Datei: Stämme, Zahlen mit „#“, Namen mit „@“. */
    fun tokenStrings(text: String): List<String> =
        tokens(text).map { (if (it.number) "#" else if (it.name) "@" else "") + it.stem }

    /** Levenshtein-Abstand, abgebrochen über [limit] (dann limit + 1). */
    private fun edits(a: String, b: String, limit: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var low = cur[0]
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] != b[j - 1]) 1 else 0)
                low = minOf(low, cur[j])
            }
            if (low > limit) return limit + 1
            prev = cur
        }
        return prev[b.length]
    }

    private fun match(q: String, d: String): Double {
        if (q == d) return 1.0
        if (q.length >= 5 && d.length >= 5 && !isDecimal(q) && !isDecimal(d)) {
            if (d.startsWith(q) || q.startsWith(d) || d.endsWith(q) || q.endsWith(d)) return PARTIAL
            val short = minOf(q.length, d.length)
            val limit = if (short >= FUZZY_TWO) 2 else 1
            if (short >= FUZZY_MIN && edits(q, d, limit) <= limit) return PARTIAL
        }
        return 0.0
    }

    /** Auf 1e-6 gerundet (gleiche Vergleiche wie in Python). */
    private fun quant(x: Double): Long = floor(x * 1_000_000 + 0.5).toLong()

    // ------------------------------------------------------------------ Ausrichtung

    private val ADDRESS = Regex(
        "(?:^|[,.!?:;] *)(?:danke|vielen dank|thanks|thank you)?[, ]*(?:frau|herr|herrn|ms|mr|mrs|dr)\\.? +" +
            "([\\p{L}\\p{N}]+)(?= *[,?!.])", RegexOption.IGNORE_CASE,
    )

    private fun nameStems(name: String): Set<String> =
        rawTokens(name).filter { it.length >= 2 && it !in STOP && !isDecimal(it) && it != "person" }.map { stem(it) }.toSet()

    /** Stämme der Namen, die im Beitrag nur angesprochen werden (Anrede am Satzanfang, danach Satzzeichen). */
    private fun addressed(segment: String): Set<String> {
        val found = ADDRESS.findAll(norm(segment)).map { stem(it.groupValues[1].lowercase().replace("ß", "ss")) }.toSet()
        if (found.isEmpty()) return emptySet()
        val count = HashMap<String, Int>()
        for ((w, _) in words(segment)) {
            val st = stem(w)
            if (st in found) count[st] = (count[st] ?: 0) + 1
        }
        return found.filter { (count[it] ?: 0) == 1 }.toSet()
    }

    /**
     * Index über die Redebeiträge einer Besprechung (wie Aligner in belege.py).
     * [speakers]: Name der sprechenden Person je Beitrag („ich mache das“ belegt einen Satz über sie).
     */
    class Aligner(segments: List<String>, names: List<String> = emptyList(), speakers: List<String>? = null) {
        val names: Set<String>
        private val docs: List<List<String>>
        private val addressedNames: List<Set<String>>
        private val speakerNames: List<Set<String>>
        private val n = segments.size
        private val dfCache = HashMap<String, Int>()

        init {
            val set = HashSet<String>()
            for (nm in names + speakers.orEmpty()) for (w in rawTokens(nm)) {
                if (w.length >= 2 && w !in STOP && !isDecimal(w) && w != "person") set += w
            }
            for (s in segments) {
                val raw = rawTokens(s)
                for (k in 0 until raw.size - 1) {
                    if (raw[k] in HONORIFIC && raw[k + 1] !in STOP && !isDecimal(raw[k + 1])) set += raw[k + 1]
                }
            }
            this.names = set
            docs = segments.map { s -> tokens(s, set).map { it.stem }.toSortedSet().toList() }
            addressedNames = segments.map { addressed(it) }
            speakerNames = segments.indices.map { i -> speakers?.getOrNull(i)?.let { nameStems(it) } ?: emptySet() }
        }

        private fun df(q: String): Int = dfCache.getOrPut(q) { docs.count { d -> d.any { match(q, it) > 0 } } }
        private fun idf(df: Int): Double = ln(1.0 + (n - df + 0.5) / (df + 0.5))

        private fun segMatch(q: String, i: Int, name: Boolean): Double {
            var best = 0.0
            for (x in docs[i]) {
                val m = match(q, x)
                if (m > best) {
                    best = m
                    if (best >= 1.0) break
                }
            }
            if (best >= 1.0 && q in addressedNames[i]) return PARTIAL
            if (name && best < SPEAKER_MATCH && q in speakerNames[i]) return SPEAKER_MATCH
            return best
        }

        /** Belege eines Satzes; [prior]: bevorzugte Redebeiträge mit Faktor. */
        fun sentence(text: String, prior: Map<Int, Double> = emptyMap()): List<Int>? {
            val seen = LinkedHashMap<String, Token>()
            for (t in tokens(text, names)) {
                val old = seen[t.stem]
                if (old == null || (t.name && !old.name)) seen[t.stem] = t
            }
            val q = seen.values.toList()
            if (q.size < 2 && q.none { it.number || it.name }) return null
            if (n == 0) return emptyList()
            val weights = q.map { t ->
                val df = df(t.stem)
                if (df == 0) (if (t.number || t.name) idf(0) else ABSENT_WEIGHT)
                else idf(df) * (if (t.number || t.name) NAME_BOOST else 1.0)
            }
            val total = weights.sum()
            // allgemeine Tätigkeitswörter („durchführen“) zählen nicht als eigener Treffer
            val need = maxOf(1, minOf(q.count { it.stem !in GENERIC }, 2))
            val matches = (0 until n).map { i -> q.map { segMatch(it.stem, i, it.name) } }

            fun score(i: Int, mask: List<Boolean>? = null): Pair<Long, Int> {
                var got = 0.0
                var hits = 0
                matches[i].forEachIndexed { k, m ->
                    if (m > 0 && (mask == null || !mask[k])) {
                        got += weights[k] * m
                        if (m >= PARTIAL) hits++
                    }
                }
                return quant(got / total) to hits
            }

            var best = -1
            var bestS = -1L
            for (i in 0 until n) {
                var (s, h) = score(i)
                if (h < need) continue
                val boost = prior[i]
                if (boost != null && boost > 0) s = minOf(quant(1.0), quant(s / 1_000_000.0 * boost))
                if (s > bestS) { best = i; bestS = s }
            }
            val refs = mutableListOf<Int>()
            if (best >= 0 && bestS >= quant(MIN_COVERAGE)) {
                refs += best
            } else {
                if (q.size >= PAIR_MIN_WORDS) refs += pair(matches, weights, total)
                if (refs.isEmpty()) return emptyList()
                best = refs[0]
            }
            var covered = q.indices.map { k -> refs.any { r -> matches[r][k] >= PARTIAL } }
            while (refs.size < MAX_REFS) {
                var cand = -1
                var candS = -1L
                for (i in maxOf(0, best - NEIGHBOURHOOD) until minOf(n, best + NEIGHBOURHOOD + 1)) {
                    if (i in refs) continue
                    val (s, h) = score(i, covered)
                    if (h >= 1 && s > candS) { cand = i; candS = s }
                }
                if (cand < 0 || candS < quant(EXTRA_GAIN)) break
                refs += cand
                covered = covered.zip(matches[cand]) { c, m -> c || m >= PARTIAL }
            }
            return refs
        }

        /** Zwei nahe Beiträge, die den Satz erst zusammen decken (je mindestens ein eigener Treffer). */
        private fun pair(matches: List<List<Double>>, weights: List<Double>, total: Double): List<Int> {
            var best = emptyList<Int>()
            var bestS = -1L
            for (i in 0 until n) {
                for (j in i + 1 until minOf(n, i + NEIGHBOURHOOD + 1)) {
                    var got = 0.0
                    var hits = 0
                    var ownI = 0
                    var ownJ = 0
                    for (k in weights.indices) {
                        val a = matches[i][k]
                        val b = matches[j][k]
                        val m = maxOf(a, b)
                        if (m > 0) got += weights[k] * m
                        if (m >= PARTIAL) {
                            hits++
                            if (a >= PARTIAL && b < PARTIAL) ownI++
                            if (b >= PARTIAL && a < PARTIAL) ownJ++
                        }
                    }
                    val s = quant(got / total)
                    if (hits < maxOf(3, (weights.size + 1) / 2) || ownI == 0 || ownJ == 0 || s < quant(PAIR_COVERAGE)) continue
                    if (s > bestS) {
                        var si = 0.0
                        var sj = 0.0
                        for (k in weights.indices) { si += weights[k] * matches[i][k]; sj += weights[k] * matches[j][k] }
                        best = if (quant(si) >= quant(sj)) listOf(i, j) else listOf(j, i)
                        bestS = s
                    }
                }
            }
            return best
        }

        fun align(text: String, prior: Map<Int, Double> = emptyMap()): List<List<Int>?> =
            splitSentences(text).map { sentence(text.substring(it.first, it.last + 1), prior) }
    }

    // ------------------------------------------------------------------ Besprechung

    fun textHash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }.substring(0, 8)

    /** Bevorzugter Suchraum: eigener Beleg ×1,15, Nachbarn ×1,05, Bereich der Themenbelege (±3) ×1,10. */
    fun priorFor(own: List<Int>, n: Int, topic: List<Int> = emptyList()): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        val tv = topic.filter { it in 0 until n }
        if (tv.isNotEmpty()) for (x in maxOf(0, tv.min() - 3) until minOf(n, tv.max() + 4)) out[x] = PRIOR_TOPIC
        for (r in own) if (r in 0 until n) for (x in listOf(r - 1, r + 1)) {
            if (x in 0 until n) out[x] = maxOf(out[x] ?: 0.0, PRIOR_NEAR)
        }
        for (r in own) if (r in 0 until n) out[r] = PRIOR_OWN
        return out
    }

    private fun baseLang(code: String) = if (code.lowercase().startsWith("en")) "en" else "de"

    /** Ein zu belegender Text: Schlüssel (wie items in belege.py), Text, bevorzugter Suchraum. */
    data class Item(val key: String, val text: String, val prior: Map<Int, Double>)

    /**
     * o = Überblick, tI.J = Punkt J von Thema I, dI = Beschluss, pI = offener Punkt, aI = Aufgabe,
     * v:<id> = Text einer weiteren Fassung in der Besprechungssprache (Übersetzungen erben die Belege).
     */
    fun items(m: Meeting): List<Item> {
        val n = m.segments.size
        val s = m.summary
        val out = mutableListOf<Item>()
        if (s.overview.isNotBlank()) out += Item("o", s.overview, emptyMap())
        s.topics.forEachIndexed { i, t ->
            t.points.forEachIndexed { j, p ->
                if (p.isNotBlank()) out += Item("t$i.$j", p, priorFor(listOf(t.refAt(j)), n, t.refs))
            }
        }
        s.decisions.forEachIndexed { i, d ->
            if (d.isNotBlank()) out += Item("d$i", d, priorFor(listOf(s.decisionRefs.getOrElse(i) { -1 }), n))
        }
        s.openPoints.forEachIndexed { i, d ->
            if (d.isNotBlank()) out += Item("p$i", d, priorFor(listOf(s.openPointRefs.getOrElse(i) { -1 }), n))
        }
        m.tasks.forEachIndexed { i, t -> if (t.text.isNotBlank()) out += Item("a$i", t.text, priorFor(listOf(t.ref), n)) }
        val lang = baseLang(m.language)
        for (v in m.versions) {
            if (v.kind != "uebersetzung" && v.text.isNotBlank() && baseLang(v.lang) == lang) out += Item("v:${v.id}", v.text, emptyMap())
        }
        return out
    }

    fun namesOf(m: Meeting): List<String> = m.speakers.map { it.name } + m.participants + listOf(m.chair, m.minuteTaker)

    /** Belege für alle Texte der Besprechung; null ohne Transkript oder Texte. */
    fun compute(m: Meeting): Evidence? {
        val its = items(m)
        if (m.segments.isEmpty() || its.isEmpty()) return null
        val al = Aligner(m.segments.map { it.text }, namesOf(m), m.segments.map { m.speakerName(it.speakerId) })
        return Evidence(its.associate { it.key to ItemEvidence(textHash(it.text), al.align(it.text, it.prior)) })
    }

    /** Besprechung mit frisch berechneten Belegen (nach Verarbeitung, Schwärzen, neuen Fassungen). */
    fun attach(m: Meeting): Meeting = m.copy(evidence = compute(m))

    /** Belege je Schlüssel: gespeicherte, solange der Text gleich ist, sonst frisch berechnet. */
    fun resolve(m: Meeting): Map<String, List<List<Int>?>> {
        val have = m.evidence?.items.orEmpty()
        val n = m.segments.size
        var al: Aligner? = null
        val out = LinkedHashMap<String, List<List<Int>?>>()
        for (it in items(m)) {
            val e = have[it.key]
            if (e != null && e.hash == textHash(it.text)) {
                out[it.key] = e.sentences.map { s -> s?.filter { r -> r in 0 until n } }
                continue
            }
            val a = al ?: Aligner(m.segments.map { s -> s.text }, namesOf(m), m.segments.map { s -> m.speakerName(s.speakerId) }).also { a -> al = a }
            out[it.key] = a.align(it.text, it.prior)
        }
        return out
    }

    /** Zählung (belegt, unbelegt, neutral) für Anzeige und Messung. */
    fun stats(ev: Map<String, List<List<Int>?>>): Triple<Int, Int, Int> {
        var ok = 0; var miss = 0; var neutral = 0
        ev.values.forEach { l -> l.forEach { s -> if (s == null) neutral++ else if (s.isEmpty()) miss++ else ok++ } }
        return Triple(ok, miss, neutral)
    }

    /** Text mit Marken hinter jedem Satz (Export): [marker] liefert z. B. „[1]“, „[?]“ oder „“. */
    fun footnoted(text: String, refs: List<List<Int>?>, marker: (List<Int>?) -> String): String {
        val spans = splitSentences(text)
        if (spans.isEmpty() || spans.size != refs.size) return text
        val sb = StringBuilder()
        var last = 0
        spans.forEachIndexed { i, r ->
            sb.append(text, last, r.last + 1).append(marker(refs[i]))
            last = r.last + 1
        }
        sb.append(text, last, text.length)
        return sb.toString()
    }
}
