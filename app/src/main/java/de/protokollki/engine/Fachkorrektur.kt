package de.protokollki.engine

import java.text.Normalizer

/**
 * Zweiter Korrekturschritt für den Branchen-Wortschatz (nach der vorsichtigen Korrektur in [Vocabulary.correct]).
 * Danach bleiben vor allem drei Fehlerarten übrig, die dieser Schritt behebt:
 *  1. buchstabierte Abkürzungen ("be te ha ge", "B T H G", "WFBN" für WfbM),
 *  2. lange Fachwörter mit mehreren Lautfehlern oder zerlegt ("Zugebinn Ausgleich", "Kostenträge"),
 *  3. abgeschnittene Endungen ("Blutentnah", "Quartalsabrechn").
 * Abgleich über Fenster aus 1–4 Wörtern: Schreibweise (Editierdistanz) UND Klang (Kölner Phonetik als Folge)
 * müssen nah sein; häufige richtige Wörter ([Branchenwortschatz.protectedNorms]), gebeugte Formen,
 * Funktionswörter und eigene Begriffe werden nie ersetzt.
 *
 * Die PC-Version (pc/pkpc/fachkorrektur.py) ist ein Port dieser Datei und muss gleich arbeiten.
 */
object Fachkorrektur {
    private val AFTER_TITLE = Regex("(?<![\\p{L}\\p{N}_])(?:Frau|Herrn?)\\s+(?:Dr\\.\\s+)?$")


    /** Deutsche Buchstabennamen, wie die Spracherkennung sie schreibt. */
    internal val LETTERS = mapOf(
        "a" to 'a', "ah" to 'a', "be" to 'b', "beh" to 'b', "ce" to 'c', "ze" to 'c', "zeh" to 'c', "tse" to 'c',
        "de" to 'd', "deh" to 'd', "e" to 'e', "eh" to 'e', "ef" to 'f', "eff" to 'f', "ge" to 'g', "geh" to 'g',
        "ha" to 'h', "hah" to 'h', "i" to 'i', "ih" to 'i', "jot" to 'j', "ka" to 'k', "kah" to 'k', "el" to 'l',
        "ell" to 'l', "em" to 'm', "emm" to 'm', "en" to 'n', "enn" to 'n', "o" to 'o', "oh" to 'o', "pe" to 'p',
        "peh" to 'p', "ku" to 'q', "kuh" to 'q', "er" to 'r', "err" to 'r', "es" to 's', "ess" to 's', "te" to 't',
        "teh" to 't', "u" to 'u', "uh" to 'u', "vau" to 'v', "fau" to 'v', "we" to 'w', "weh" to 'w', "ix" to 'x',
        "zett" to 'z', "ä" to 'a', "ö" to 'o', "ü" to 'u',
    )

    /** Buchstaben, die beim Buchstabieren leicht verwechselt werden (m/n, b/p, d/t, f/v/w, g/k/c, s/z/c). */
    internal val CONFUSABLE = listOf("mn", "bp", "dt", "fvw", "gkc", "scz")

    /**
     * Präpositionen, die die Erkennung in zerlegte Komposita einschiebt ("Folge für Ordnung", "Zustimmung zur
     * Weigerung"); innen erlaubt, Artikel und Konjunktionen nie ("die Mitarbeit der Vertretung" bleibt).
     */
    internal val INNER = setOf("an", "auf", "aus", "bei", "für", "im", "in", "mit", "nach", "um", "unter", "über",
        "vom", "von", "vor", "zu", "zum", "zur")

    private val SEP = Regex("^[\\s\\-–./]*$")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")

    private class Term(
        val term: String,
        /** Buchstabenfolge ohne Umlaute/Akzente/Trennzeichen ("mvgekd", "pflegegrad"). */
        val key: String,
        val code: String,
        /** Buchstaben der Abkürzungsteile ("ti" bei TI-Konnektor), leer ohne Abkürzung. */
        val abbrev: String,
        /** Abkürzung plus Wort ab 5 Buchstaben ("TI-Konnektor", "Langzeit-EKG"). */
        val mixed: Boolean,
        /** Reine Abkürzung buchstabiert ("btrvg" für BetrVG), sonst leer. */
        val spelled: String,
        val words: List<String>,
    )

    /** Vergleichsform: klein, ohne Umlaute, Akzente und Trennzeichen ("Demenzcafé" → "demenzcafe"). */
    fun key(s: String): String =
        Normalizer.normalize(Vocabulary.flat(s), Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }

    /** Abkürzung buchstabiert: kleine Selbstlaute im Inneren fallen weg ("BetrVG" → "btrvg"). */
    private fun spelled(t: String): String =
        key(t.filterIndexed { i, c -> c.isLetterOrDigit() && !(i > 0 && c in "aeiouäöü") })

    private fun isAbbrevPart(p: String): Boolean =
        p.length == 1 || p.any { it.isDigit() } || p.drop(1).any { it.isUpperCase() }

    private val termCache = object : LinkedHashMap<List<String>, List<Term>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<String>, List<Term>>?) = size > 8
    }

    private fun terms(list: List<String>): List<Term> = synchronized(termCache) {
        termCache.getOrPut(list) {
            list.mapNotNull { t ->
                val parts = t.split(NON_ALNUM).filter { it.isNotEmpty() }
                val k = key(t)
                if (k.length < 2) return@mapNotNull null
                val ab = parts.filter { isAbbrevPart(it) }.joinToString("") { key(it) }
                val mixed = ab.isNotEmpty() && parts.any { !isAbbrevPart(it) && it.length >= 5 }
                val sp = if (ab.isNotEmpty() && !mixed) spelled(t) else ""
                Term(t, k, Vocabulary.colognePhonetic(t), ab, mixed, if (sp != k) sp else "",
                    Vocabulary.WORD.findAll(t).map { it.value }.toList())
            }
        }
    }

    private fun loose(s: String): String = s.lowercase().replace(NON_ALNUM, " ").trim()

    private fun confusable(a: Char, b: Char): Boolean = CONFUSABLE.any { a in it && b in it }

    /** Wie eine Abkürzung geschrieben: mind. 2 Großbuchstaben oder Ziffer mit Buchstaben ("WFBN", "A1K", "TfÖD"). */
    private fun capsToken(w: String): Boolean =
        w.count { it.isUpperCase() } >= 2 || (w.any { it.isDigit() } && w.any { it.isLetter() })

    private class LetterForm(val form: String, val names: Int, val caps: Int)

    /** Fenster als Buchstabenfolge: Buchstabennamen → Buchstabe, sonst Wort in Vergleichsform. */
    private fun letterForm(words: List<String>): LetterForm {
        val sb = StringBuilder()
        var names = 0
        var caps = 0
        for (w in words) {
            val l = LETTERS[w.lowercase()]
            if (l != null && words.size > 1) {
                sb.append(l)
                names++
            } else {
                sb.append(key(w))
                if (capsToken(w)) caps++
            }
        }
        return LetterForm(sb.toString(), names, caps)
    }

    /** Buchstabierte oder ähnlich geschriebene Abkürzung; [prefixes]: wie viele Begriffe so beginnen. */
    private fun abbrevMatch(f: LetterForm, t: Term, prefixes: Map<String, Int>): Boolean {
        val form = f.form
        if (form == t.key || (form == t.spelled && f.caps >= 1)) return f.names >= 2 || f.caps >= 1
        // letzter Buchstabe verschluckt, als Abkürzung geschrieben ("BTH" → BTHG); nur eindeutig ("SGB" bleibt)
        if (f.caps >= 1 && f.names == 0 && form.length >= 3 && t.key.length == form.length + 1 && t.key.startsWith(form)) {
            return prefixes[form] == 1
        }
        // ein verwechselbarer Buchstabe bei längeren, groß geschriebenen Abkürzungen ("WFBN" → WfbM)
        if (form.length == t.key.length && form.length >= 4 && f.caps >= 1 && f.names == 0) {
            val diff = form.indices.filter { form[it] != t.key[it] }
            return diff.size == 1 && confusable(form[diff[0]], t.key[diff[0]])
        }
        return false
    }

    /** Anlaut ("pf" klingt wie "f": "Fliegekasse" ~ Pflegekasse). */
    private fun head(s: String): String = if (s.startsWith("pf")) "f" else s.take(1)

    /** Schreibweise und Klang nah genug: (Distanz, Klangdistanz) oder null. Strenger für mehrere Wörter. */
    private fun close(n: String, code: String, t: Term, k: Int): IntArray? {
        val ln = t.key.length
        // abgeschnittenes Ende ("Blutentnah", "Quartalsabrechn"): höchstens 3 Buchstaben fehlen
        val trunc = k == 1 && ln >= 10 && ln - n.length <= 3 && t.key.startsWith(n)
        if (kotlin.math.abs(n.length - ln) > maxOf(2, ln / 6) && !trunc) return null
        if (head(n) != head(t.key) && code.take(1) != t.code.take(1)) return null
        val d = boundedLevenshtein(n, t.key, 6)
        if (d > 6) {
            // gleicher Klang, nur Schreibvarianten ("Tromboseprofylachse"): höchstens 15 % nach Angleichung
            return if (k == 1 && ln >= 10 && code == t.code && orthoClose(n, t.key)) intArrayOf(d, 0) else null
        }
        val dc = boundedLevenshtein(code, t.code, 3)
        val r = d.toDouble() / maxOf(n.length, ln)
        val ok = if (k == 1) {
            trunc || if (ln < 10) d <= 1 && dc <= 1   // kurze Begriffe (7–9 Buchstaben): nur ein Fehler
            else (r <= 0.25 && dc <= 1) || (r <= 0.3 && dc == 0) ||   // längere bis ein Viertel, gleicher Klang 30 %
                (dc == 0 && orthoClose(n, t.key))   // gleicher Klang, nur Schreibvarianten ("Tromboseprofylachse")
        } else {
            d <= 1 || (r <= 0.15 && dc == 0) || (r <= 0.25 && dc == 0 && ln >= 12)
        }
        return if (ok) intArrayOf(d, dc) else null
    }

    private val ORTHO = listOf("chs" to "x", "cks" to "x", "ks" to "x", "th" to "t", "ph" to "f", "dt" to "t", "y" to "i")
    private val DOUBLE = Regex("(.)\\1+")

    /** Schreibvarianten gleichen Klangs angeglichen (th/t, ph/f, chs/x, y/i, Doppelbuchstaben). Wie fachkorrektur.ortho. */
    internal fun ortho(s: String): String {
        var r = s
        for ((a, b) in ORTHO) r = r.replace(a, b)
        return r.replace(DOUBLE, "$1")
    }

    /** Nach Angleichung der Schreibvarianten höchstens 15 % verschieden. */
    private fun orthoClose(n: String, key: String): Boolean {
        val o = ortho(n)
        val ot = ortho(key)
        return boundedLevenshtein(o, ot, 3).toDouble() / maxOf(o.length, ot.length) <= 0.15
    }

    /** Kurze Wörter des Fensters gehören zum Begriff ("Jugend und Auszubildendenvertretung"). */
    private fun partOf(words: List<String>, t: Term): Boolean {
        val own = t.words.map { it.lowercase() }.toSet()
        return words.all { key(it).length >= 4 || it.lowercase() in INNER || it.lowercase() in own }
    }

    /**
     * Zweiter Korrekturschritt mit dem Branchen-Wortschatz [domain]. Eigene Begriffe und Namen ([own])
     * werden nie ersetzt. Satzzeichen und alles außerhalb ersetzter Fenster bleiben unverändert.
     */
    fun correct(text: String, domain: List<String>, own: List<String> = emptyList()): String {
        if (text.isBlank() || domain.isEmpty()) return text
        val terms = terms(domain)
        val mine = terms(own)
        val exact = HashSet<String>().apply { terms.forEach { add(it.term) }; mine.forEach { add(it.term) } }
        val keys = HashSet<String>().apply { terms.forEach { add(it.key) }; mine.forEach { add(it.key) } }
        val forms = HashSet<String>().apply { (terms + mine).forEach { addAll(Vocabulary.stems(it.key)) } }
        val byLen = HashMap<Int, MutableList<Term>>()
        for (t in terms) byLen.getOrPut(t.key.length) { mutableListOf() }.add(t)
        val abbrevs = terms.filter { it.abbrev.isNotEmpty() && !it.mixed }
        val prefixes = HashMap<String, Int>()
        for (t in terms) for (j in 3 until t.key.length) prefixes.merge(t.key.substring(0, j), 1, Int::plus)
        val protected = Branchenwortschatz.protectedNorms

        val tokens = Vocabulary.WORD.findAll(text).toList()
        val out = StringBuilder()
        var pos = 0
        var i = 0
        while (i < tokens.size) {
            val st = tokens[i].range.first
            if (AFTER_TITLE.containsMatchIn(text.subSequence(maxOf(0, st - 16), st))) {
                i++   // nach „Frau/Herr“ steht ein Name, kein Fachbegriff („Frau G-Maf“ ≠ GMAV)
                continue
            }
            var best: IntArray? = null   // Distanz, Klangdistanz, -Wörter
            var bestK = 0
            var bestTerm = ""
            fun offer(d: Int, dc: Int, k: Int, term: String) {
                val b = best
                if (b == null || d < b[0] || (d == b[0] && (dc < b[1] || (dc == b[1] && -k < b[2])))) {
                    best = intArrayOf(d, dc, -k)
                    bestK = k
                    bestTerm = term
                }
            }
            var skip = 0
            for (k in 1..minOf(6, tokens.size - i)) {
                if (k > 1 && !SEP.matches(text.substring(tokens[i + k - 2].range.last + 1, tokens[i + k - 1].range.first))) break
                val words = tokens.subList(i, i + k).map { it.value }
                val span = text.substring(tokens[i].range.first, tokens[i + k - 1].range.last + 1)
                if (span in exact) skip = k
                val n = key(span)
                if (n.isEmpty()) continue
                val lf = letterForm(words)
                if (lf.names + lf.caps > 0) {
                    for (t in abbrevs) {
                        if (kotlin.math.abs(lf.form.length - t.key.length) <= 1 && abbrevMatch(lf, t, prefixes)) {
                            offer(0, 0, k, t.term)
                        }
                    }
                }
                // Funktionswörter nie am Rand, innen nur eingeschobene Präpositionen (oder Teil des Begriffs, s. u.)
                val lows = words.map { it.lowercase() }
                if (k > 4 || (k > 1 && (lows.first() in Vocabulary.NO_JOIN || lows.last() in Vocabulary.NO_JOIN))) continue
                val inner = lows.subList(1, maxOf(1, lows.size - 1)).filter { it in Vocabulary.NO_JOIN }.toSet()
                var part = false   // enthält ein Wort, das selbst ein Begriff ist
                val initial = Vocabulary.sentenceInitial(text, tokens[i].range.first)
                // Abkürzung mit Bindestrich davor ("EU-Haushaltsmittel", "GATT-Verhandlungen")
                val hyphen = words.any { w -> '-' in w && w.split('-').any { capsToken(it) } }
                // zerlegt erkannte Teile sind Inhaltswörter ("man dann" ≠ Mandant, "Personal hat" ≠ Personalrat)
                val short = k > 1 && words.any { key(it).length < 4 && it.lowercase() !in INNER }
                if (k == 1) {
                    // gebeugte Form eines Begriffs bleibt, abgeschnittene ("Kostenträge") nicht
                    if (Vocabulary.norm(span) in protected || n in keys ||
                        (Vocabulary.stems(n).any { it in forms } && keys.none { it.length > n.length && it.startsWith(n) })
                    ) continue
                } else if (Vocabulary.stems(n).any { it in forms } && n !in keys) {
                    continue   // gebeugte Form eines Begriffs, getrennt geschrieben
                } else {
                    part = words.any { w ->
                        val kw = key(w)
                        kw in keys || (kw.length >= 6 && Vocabulary.stems(kw).any { it in forms })
                    }
                }
                var code: String? = null
                val tol = maxOf(2, n.length / 3)
                for (ln in n.length - tol..n.length + tol) {
                    for (t in byLen[ln].orEmpty()) {
                        if (t.key.length < 7 || (t.abbrev.isNotEmpty() && !t.mixed)) continue
                        // nur Groß-/Kleinschreibung ("die medizinische Fachangestellte")
                        if (n == t.key && loose(span) == loose(t.term)) continue
                        if (k > 1) {
                            // Artikel/Konjunktion innen, die nicht zum Begriff gehört
                            if ((inner - INNER - t.words.map { it.lowercase() }.toSet()).isNotEmpty()) continue
                            // gebeugt ("der medizinische Dienst")
                            if (Vocabulary.inflected(words, t.words)) continue
                            // gebeugtes Adjektiv ("der eingeschränkten Mitbestimmung") bleibt
                            if (t.words.size > 1 && key(words[0]) != key(t.words[0]) &&
                                Vocabulary.stems(key(words[0])).any { it in Vocabulary.stems(key(t.words[0])) }
                            ) continue
                            // Teil ist selbst ein Begriff ("die gesamte Mitarbeitervertretung"): nur ein vertauschter
                            // Laut ("Differential Blutbild"), keine angehängte Endung
                            if (part && (n.length != t.key.length || boundedLevenshtein(n, t.key, 1) > 1)) continue
                        }
                        if (!t.mixed) {
                            // "EU-Haushaltsmittel", "GATT-Verhandlungen" bleiben
                            if (hyphen && '-' !in t.term) continue
                            // anderes Kompositum ("Initiativbericht" ≠ Initiativrecht)
                            if ((n.startsWith(t.key) && n.length > t.key.length) || Vocabulary.otherCompound(n, t.key)) continue
                            // klein geschriebenes Adjektiv
                            if (k == 1 && t.term.first().isUpperCase() && Vocabulary.adjectiveLike(span, false)) continue
                            // "volle Verantwortung", "Erste Gespräche" bleiben
                            if (k > 1 && (t.key.length < 10 || (short && !partOf(words, t)) ||
                                    (t.words.size == 1 && Vocabulary.adjectiveLike(words[0], initial) &&
                                        !Vocabulary.exactJoin(words, t.key)))) continue
                        }
                        val m = if (t.mixed) {
                            // Abkürzungsteil muss stimmen ("TI-Connector", "Landzeit EKG")
                            if (!(lf.form.startsWith(t.abbrev) || lf.form.endsWith(t.abbrev))) continue
                            close(lf.form, Vocabulary.colognePhonetic(lf.form), t, 1)
                        } else {
                            val c = code ?: Vocabulary.colognePhonetic(span).also { code = it }
                            close(n, c, t, k)
                        }
                        if (m != null) offer(m[0], m[1], k, t.term)
                    }
                }
            }
            if (skip > 0) {   // schon richtig geschrieben: nie in ein längeres Fenster ziehen
                i += skip
            } else if (best != null) {
                out.append(text, pos, tokens[i].range.first).append(bestTerm)
                pos = tokens[i + bestK - 1].range.last + 1
                i += bestK
            } else {
                i++
            }
        }
        out.append(text, pos, text.length)
        return out.toString()
    }

    /** Editierdistanz, aber höchstens [limit] + 1 (bricht ab, sobald sie sicher größer ist). */
    internal fun boundedLevenshtein(a: String, b: String, limit: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        if (a == b) return 0
        if (a.isEmpty() || b.isEmpty()) return maxOf(a.length, b.length)
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > limit) return limit + 1
            val t = prev; prev = cur; cur = t
        }
        return minOf(prev[b.length], limit + 1)
    }
}
