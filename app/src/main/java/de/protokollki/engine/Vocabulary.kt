package de.protokollki.engine

import de.protokollki.data.AppSettings

/**
 * Eigenes Wörterbuch: Namen und Fachbegriffe, die die Spracherkennung oft falsch schreibt
 * (z. B. "Meier-Lüdenscheidt", "SGB XI", "Pflegegrad"). Die Spracherkennung bietet in sherpa-onnx
 * keinen Prompt, daher wird das Transkript nachträglich phonetisch korrigiert (Kölner Phonetik +
 * Editierdistanz) und das Sprachmodell bekommt die richtige Schreibweise mitgeliefert.
 * Dazu kommt der Fachwortschatz der gewählten Branche ([Branchenwortschatz]).
 *
 * Die PC-Version (pc/pkpc/vocabulary.py) ist ein Port dieser Datei und muss gleich arbeiten.
 */
object Vocabulary {

    /** Eigenes Wörterbuch aus den Einstellungen plus Namen der Stimmprofile (gemerkte Hörfehler: richtige Schreibweise). */
    fun terms(): List<String> =
        (AppSettings.state.value.vocabulary.map { e -> FIX.matchEntire(e)?.groupValues?.get(2) ?: e } +
            VoiceProfiles.profiles.value.map { it.name })
            .map { it.trim() }.filter { it.length >= 2 }.distinctBy { it.lowercase() }

    /** Gemerkter Hörfehler im eigenen Wörterbuch: „Digitalzeichen → Vitalzeichen“ (aus „Ersetzen“, wie vocabulary.py). */
    private val FIX = Regex("^\\s*(\\S.*?)\\s*(?:→|->)\\s*(\\S.*?)\\s*$")

    fun fixEntry(wrong: String, right: String) = "${wrong.trim()} → ${right.trim()}"

    fun fixes(entries: List<String> = AppSettings.state.value.vocabulary): List<Pair<String, String>> =
        entries.mapNotNull { FIX.matchEntire(it) }.map { it.groupValues[1] to it.groupValues[2] }
            .filter { (w, r) -> !w.equals(r, ignoreCase = true) && w.length >= 3 }

    /** Gemerkte Hörfehler als ganze Wörter ersetzen (Groß-/Kleinschreibung egal). */
    fun applyFixes(text: String, pairs: List<Pair<String, String>>): String = pairs.fold(text) { t, (w, r) ->
        t.replace(Regex("(?<![\\p{L}\\p{N}_])${Regex.escape(w)}(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE), Regex.escapeReplacement(r))
    }

    fun applyFixes(segs: List<de.protokollki.data.Segment>, pairs: List<Pair<String, String>>): List<de.protokollki.data.Segment> =
        if (pairs.isEmpty()) segs else segs.map { it.copy(text = applyFixes(it.text, pairs)) }

    /** Fachwortschatz der gewählten Branche samt Unterbereichen (Einstellungen). */
    fun domainTerms(): List<String> =
        AppSettings.state.value.let { Branchenwortschatz.terms(it.branche, it.subareas) }

    internal val WORD = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’-]*")

    /** Häufige Wörter, die nie ersetzt werden (Schutz vor Fehlkorrekturen). */
    internal val PROTECTED = setOf(
        "aber", "alle", "also", "auch", "dann", "dass", "denn", "dies", "diese", "dieser", "doch",
        "eine", "einen", "einer", "haben", "heute", "hier", "jetzt", "kann", "können", "machen",
        "mehr", "noch", "oder", "schon", "sein", "sind", "unser", "wenn", "werden", "wieder", "wird",
        "woche", "morgen", "gerne", "genau", "danke", "bitte", "termin", "frage", "fragen", "gut",
        "mache", "habe", "hatte", "würde", "sollte", "müssen", "nicht", "nichts", "etwas", "ganz",
    )

    /**
     * Wörter, die nie Teil eines getrennt erkannten Kompositums sind: "auf Sicht" und "mehr Arbeit"
     * bleiben, "Pflege Kasse" wird zu "Pflegekasse".
     */
    internal val NO_JOIN = setOf(
        "ab", "alle", "am", "an", "ans", "auch", "auf", "aus", "bei", "beim", "bis", "da", "das", "dem", "den",
        "der", "des", "die", "dort", "durch", "ein", "eine", "einen", "frei", "für", "ganz", "gegen", "gleich",
        "gut", "her", "hier", "hin", "hinter", "im", "in", "ins", "jetzt", "kein", "mehr", "mit", "nach", "neben",
        "neu", "nicht", "noch", "nur", "oder", "ohne", "schon", "sehr", "selbst", "so", "teil", "über", "um",
        "und", "unter", "viel", "voll", "vom", "von", "vor", "weiter", "wenig", "wie", "wieder", "zu", "zum",
        "zur", "zwischen",
    )

    /** Endungen gebeugter Formen ("Hilfepläne", "Streitwerten", "medizinische"): kein Schreibfehler. */
    private val INFLECTION = listOf("innen", "ern", "nen", "en", "er", "es", "em", "in", "e", "n", "s")

    /** Nur eigene Begriffe (siehe [correct] mit Branchen-Wortschatz). */
    fun correct(text: String, terms: List<String>): String = correct(text, terms, emptyList())

    /**
     * Ersetzt Wörter bzw. Wortgruppen, die wie ein Wörterbucheintrag klingen und fast gleich
     * geschrieben sind, durch die richtige Schreibweise. Satzzeichen bleiben erhalten.
     *
     * [own]: eigene Begriffe und Namen (Vorrang). [domain]: Branchen-Wortschatz; dafür gelten strengere
     * Regeln, damit richtige Wörter nie zu Fachbegriffen werden: keine gebeugten Formen ersetzen, keine
     * reine Großschreibung am Wortanfang ändern, häufige ähnliche Wörter ([Branchenwortschatz.protectedNorms])
     * schützen. Getrennt erkannte Komposita ("Pflege Kasse") werden zusammengesetzt. Mit Branchen-Wortschatz
     * folgt der zweite Schritt [Fachkorrektur.correct] (buchstabierte Abkürzungen, stärker verhörte Fachwörter).
     */
    fun correct(text: String, own: List<String>, domain: List<String>): String {
        val first = firstPass(text, own, domain)
        return if (domain.isEmpty()) first else Fachkorrektur.correct(first, domain, own)
    }

    private val AFTER_TITLE = Regex("(?<![\\p{L}\\p{N}_])(?:Frau|Herrn?)\\s+(?:Dr\\.\\s+)?$")

    private val NAME_PART = Regex("[A-ZÄÖÜ][a-zäöüß]")

    /** Kann [term] ein Name sein (ein Wortteil groß-klein wie „Graf“, „de Vries“, „McDonald“; nicht „GMAV“)? */
    private fun nameLike(term: String): Boolean = NAME_PART.containsMatchIn(term)

    private fun firstPass(text: String, own: List<String>, domain: List<String>): String {
        if (text.isBlank() || (own.isEmpty() && domain.isEmpty())) return text
        val src = if (domain.isEmpty()) text else sgbNumerals(text)
        val ownEntries = entries(own, domain = false)
        val ownNorms = ownEntries.mapTo(HashSet()) { it.norm }
        // stabil sortiert: bei gleicher Wortzahl gehen eigene Begriffe vor
        val entries = (ownEntries + entries(domain, domain = true).filter { it.norm !in ownNorms })
            .sortedByDescending { it.words }
        if (entries.isEmpty()) return src
        // nach „Frau/Herr“ nur Namen einsetzen: kein Fachbegriff, auch nicht aus dem eigenen Wörterbuch („GMAV“)
        val domainNorms = domain.mapTo(HashSet()) { norm(it) }
        val noName = entries.filterTo(HashSet()) { it.domain || it.norm in domainNorms || !nameLike(it.term) }
        val known = entries.mapTo(HashSet()) { it.norm }
        // Formen bekannter Begriffe ("Mandanten" zu "Mandant"): nie durch einen anderen Branchenbegriff ersetzen
        val forms = if (domain.isEmpty()) emptySet<String>() else entries.flatMapTo(HashSet()) { stems(flat(it.norm)) }

        val tokens = WORD.findAll(src).toList()
        val spans = HashMap<Long, Span?>()
        fun span(i: Int, n: Int): Span? = spans.getOrPut(i.toLong() * 8 + n) {
            val first = tokens[i]
            val last = tokens[i + n - 1]
            val t = src.substring(first.range.first, last.range.last + 1)
            // Nur Wörter dazwischen, keine Satzzeichen über die Gruppe hinweg
            if (n > 1 && t.any { it in ".,;:!?" }) null
            else Span(t, first.range.first, last.range.last + 1, tokens.subList(i, i + n).map { it.value },
                sentenceInitial(src, first.range.first))
        }
        // Kandidaten nach Wortzahl und Länge vorsortiert: nur Einträge mit ähnlicher Länge werden geprüft
        val byLen = HashMap<Long, MutableList<Int>>()
        entries.forEachIndexed { idx, e -> byLen.getOrPut(lenKey(e.words, e.norm.length)) { mutableListOf() }.add(idx) }
        val wordCounts = entries.map { it.words }.distinct()
        fun candidates(words: Int, len: Int, tol: Int, offset: Int, out: MutableList<Int>) {
            for (l in len - tol..len + tol) byLen[lenKey(words, l)]?.forEach { idx ->
                if (offset == 0 || entries[idx].joinable) out += idx * 4 + offset
            }
        }
        val out = StringBuilder()
        var pos = 0
        var i = 0
        val pairs = ArrayList<Int>()
        while (i < tokens.size) {
            var used = 0
            var replacement = ""
            // Reihenfolge wie Liste: mehr Wörter zuerst, je Eintrag erst gleiche Wortzahl, dann zusammengesetzt
            pairs.clear()
            for (k in wordCounts) {
                if (i + k > tokens.size) continue
                val s = span(i, k) ?: continue   // Satzzeichen innerhalb der Gruppe
                candidates(k, s.norm.length, 5, 0, pairs)
                if (k == 1) for (extra in 1..2) {
                    if (i + 1 + extra > tokens.size) break
                    val sj = span(i, 1 + extra) ?: break   // breitere Gruppen enthielten dasselbe Satzzeichen
                    candidates(1, sj.norm.length, 4, extra, pairs)
                }
            }
            pairs.sort()
            val titled = tokens[i].range.first.let { st -> AFTER_TITLE.containsMatchIn(src.subSequence(maxOf(0, st - 16), st)) }
            for (p in pairs) {
                val e = entries[p / 4]
                if (titled && e in noName) continue   // nach „Frau/Herr“ steht ein Name, kein Fachbegriff („Frau Gmav“ ≠ GMAV)
                val w = e.words + p % 4
                val s = span(i, w)!!
                val r = if (w == e.words) {
                    when (match(s, e, known, forms)) {
                        PLAIN -> e.term
                        GENITIVE -> e.term + "s"   // "Schmidts" -> "Schmitts"
                        else -> null
                    }
                } else joined(s, e, forms)
                if (r != null) {
                    used = w
                    replacement = r
                    break
                }
            }
            if (used > 0) {
                val s = span(i, used)!!
                out.append(src, pos, s.start).append(replacement)
                pos = s.end
                i += used
            } else i++
        }
        out.append(src, pos, src.length)
        val names = ownEntries.filter { it !in noName }
        return addressedNames(garbledAddress(out.toString(), names), names, known)
    }

    /** Verstümmelte Anrede: „Rau“/„Fau“/„Frao“ (Frau), „Her“/„Hehr“ (Herr), auch mit angehängtem Namensanfang. */
    private val GARBLED = Regex("(?<![\\p{L}])(Rau|Fau|Frao|Hehr|Her)(\\p{Ll}*)(?:\\s+(\\p{L}[\\p{L}-]*))?(?![\\p{L}])")

    /**
     * Bei Lärm und Hall verschluckt die Erkennung oft den Anlaut von „Frau“ vor einem Namen (Stress-Szenarien:
     * „Rau Wolf fordert …“, „vereinbaren wir Rausch mit beantragt“ für „Frau Schmidt“). Steht nach der verstümmelten
     * Anrede ein eigener Name (gleich geschrieben oder gleich klingend, [sound]), wird daraus „Frau/Herr <Name>“.
     * Angehängter Namensanfang („Rausch mit“) nur bei „Rau“; ohne bekannten Namen bleibt alles, wie es ist.
     */
    private fun garbledAddress(text: String, own: List<Entry>): String {
        val names = own.filter { it.words == 1 && it.term.first().isUpperCase() && it.norm.length >= 4 }
        if (names.isEmpty()) return text
        fun nameOf(rest: String): String? {
            val n = norm(rest)
            if (n.length < 4) return null
            val s = sound(rest)
            return names.firstOrNull { it.norm == n }?.term ?: names.filter { sound(it.term) == s }.singleOrNull()?.term
        }
        return GARBLED.replace(text) { m ->
            val (head, tail, next) = m.destructured
            val title = if (head.startsWith("H")) "Herr" else "Frau"
            val name = when {
                tail.isEmpty() && next.isNotEmpty() && next.first().isUpperCase() -> nameOf(next)?.let { "$title $it" }
                tail.isNotEmpty() && head == "Rau" -> nameOf(tail + next)?.let { "Frau $it" }
                    ?: nameOf(tail)?.let { n -> "Frau $n" + if (next.isEmpty()) "" else " $next" }
                else -> null
            }
            name ?: m.value
        }
    }

    private val ADDRESSED = Regex("(?<![\\p{L}])(Frau|Herrn?)\\s+([A-ZÄÖÜ][\\p{L}-]{2,30})(?![\\p{L}])")

    /**
     * Name nach "Frau"/"Herr", der in keiner Liste steht: Ist es klanglich eindeutig ein eigener Name
     * ([sound], höchstens 2 Abweichungen und 30 %), wird er ersetzt. Fremdsprachige Namen hört die Erkennung oft
     * nach deutscher Aussprache ("Herr Jemats" für Yilmaz, "Frau Böcker" für Becker). Nur in dieser Stellung:
     * dort steht sicher ein Nachname, sonst wäre der Abstand zu groß für eine Korrektur.
     */
    private fun addressedNames(text: String, own: List<Entry>, known: Set<String>): String {
        val names = own.filter { it.words == 1 && it.term.first().isUpperCase() && it.norm.length >= 4 }
        if (names.isEmpty()) return text
        return ADDRESSED.replace(text) { m ->
            val heard = m.groupValues[2]
            val n = norm(heard)
            if (n in known || n in PROTECTED) return@replace m.value
            soundMatch(heard, names)?.let { "${m.groupValues[1]} ${it.term}" } ?: m.value
        }
    }

    /** Klanglich eindeutig nächster Name (höchstens 2 Abweichungen und 30 %, kein Gleichstand) oder null. */
    private fun soundMatch(heard: String, names: List<Entry>): Entry? {
        if (names.isEmpty()) return null
        val n = norm(heard)
        val h = sound(heard)
        val scored = names.map { it to levenshtein(h, sound(it.term)) }.sortedBy { it.second }
        val (best, dist) = scored.first()
        val second = scored.getOrNull(1)?.second ?: Int.MAX_VALUE
        val ok = dist <= 2 && best.norm != n && dist.toDouble() / maxOf(h.length, sound(best.term).length) <= 0.3 && second > dist
        return if (ok) best else null
    }

    /**
     * Ein nach "Herr"/"Frau" gehörtes Wort als Name aus [names] (eigenes Wörterbuch, Teilnehmer): gleich
     * geschrieben (ohne Groß/Klein) oder klanglich eindeutig wie bei [correct]. Sonst null.
     */
    fun nameFor(heard: String, names: List<String>): String? {
        val n = norm(heard)
        if (n.length < 2) return null
        val single = names.filter { ' ' !in it.trim() && nameLike(it.trim()) }.map { it.trim() }
        single.firstOrNull { norm(it) == n }?.let { return it }
        if (heard.length !in 3..31 || n in PROTECTED) return null
        return soundMatch(heard, entries(single.filter { norm(it).length >= 4 }, false))?.term
    }

    /** Lautschrift für Namen: y/j, z/ts, dt/t, ph/f, v/f, ck/k, Dehnungs-h und Doppelbuchstaben angeglichen. */
    internal fun sound(name: String): String {
        var s = flat(name)
        s = s.replace("sch", "S").replace("ph", "f").replace("th", "t").replace("dt", "t").replace("tz", "z")
            .replace("ck", "k").replace("v", "f").replace("w", "v").replace("z", "ts").replace("ie", "i")
        s = s.replace(Regex("^y(?=[aeiou])"), "j").replace("y", "i").replace(Regex("(?<=[aeiou])h(?![aeiou])"), "")
        val out = StringBuilder()
        for (c in s) if (out.isEmpty() || out.last() != c) out.append(c)
        return out.toString()
    }

    private fun lenKey(words: Int, len: Int): Long = words.toLong() * 10_000 + len

    /** [initial]: am Satzanfang. */
    private class Span(val text: String, val start: Int, val end: Int, val words: List<String>, val initial: Boolean) {
        val norm = norm(text)
        val code by lazy { colognePhonetic(text) }
        val stemSet by lazy { stems(flat(norm)) }
    }

    private class Entry(val term: String, val words: Int, val norm: String, val code: String, val domain: Boolean) {
        /** Einwortbegriffe ab 6 Buchstaben dürfen aus 2–3 getrennt erkannten Wörtern zusammengesetzt werden. */
        val joinable = words == 1 && norm.length >= 6
        val termWords: List<String> = WORD.findAll(term).map { it.value }.toList()
        /** Enthält eine Abkürzung ("MVG-EKD", "HbA1c", "E-Akte"): Teil mit Ziffer, einem Buchstaben oder Großbuchstaben innen. */
        val abbreviation = term.split(NON_ALNUM).filter { it.isNotEmpty() }
            .any { p -> p.length == 1 || p.any { it.isDigit() } || p.drop(1).any { it.isUpperCase() } }
    }

    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")

    private fun entries(terms: List<String>, domain: Boolean): List<Entry> = terms.mapNotNull { t ->
        val words = WORD.findAll(t).count()
        if (words == 0 || t.length < 4) null
        else Entry(t, words, norm(t), colognePhonetic(t), domain)
    }

    private const val NO = 0
    private const val PLAIN = 1
    private const val GENITIVE = 2

    private fun match(s: Span, e: Entry, known: Set<String>, forms: Set<String>): Int {
        val n = s.norm
        if (n == e.norm) {
            if (s.text == e.term) return NO
            // Branchenbegriff: nur Groß-/Kleinschreibung des ersten Buchstabens ("einstimmig" am Satzanfang)
            if (e.domain && s.text.length == e.term.length && s.text.substring(1) == e.term.substring(1)) return NO
            return PLAIN   // nur Schreibweise
        }
        if (kotlin.math.abs(n.length - e.norm.length) > 5) return NO   // schneller Ausschluss (Abstand > 4)
        if (e.words == 1 && n in PROTECTED) return NO
        if (n in known) return NO   // selbst ein Begriff der Liste ("Meyer" neben "Maier")
        if (e.domain && (n in Branchenwortschatz.protectedNorms || inflected(s.words, e.termWords))) return NO
        if (e.domain && s.words.size == 1 && s.stemSet.any { it in forms }) return NO
        // anderes Kompositum mit dem Begriff darin ("Absturzprotokoll" ≠ "Sturzprotokoll"); einzelne
        // angehängte Laute ("Bradenskalar") sind dagegen Erkennungsfehler
        if (e.domain && (otherCompound(n, e.norm) || otherCompound(e.norm, n))) return NO
        // klein geschriebenes Adjektiv ("sozialgerechtes") wird kein Fachbegriff
        if (e.domain && s.words.size == 1 && e.term.first().isUpperCase() && adjectiveLike(s.text, false)) return NO
        if (e.domain && s.words.size > 1) {
            val tw = e.termWords
            // Artikel gehört zum Begriff ("Der Paritätische"), "die Paritätische …" bleibt
            if (s.words.zip(tw).any { (a, b) -> norm(b) in NO_JOIN && norm(a) != norm(b) }) return NO
            // gebeugtes Adjektiv vor anderem Wort ("sozialen Gegebenheiten") bleibt
            val a0 = flat(s.words[0])
            val b0 = flat(tw[0])
            if (a0 != b0 && stems(a0).any { it in stems(b0) } &&
                restFar(flat(s.words.drop(1).joinToString("")), flat(tw.drop(1).joinToString("")))) return NO
        }
        if (fuzzy(s.code, n, e)) return PLAIN
        // Genitiv-s: "Schmidts" ~ "Schmitt" + s
        if (n.endsWith("s") && !e.norm.endsWith("s") && n.length > 4) {
            val base = n.dropLast(1)
            if (base == e.norm) return if (s.text.dropLast(1) != e.term) GENITIVE else NO
            if (fuzzy(colognePhonetic(s.text.dropLast(1)), base, e)) return GENITIVE
        }
        return NO
    }

    /**
     * Getrennt erkanntes Kompositum ("Pflege Kasse", "hilfplang sprech") als Einwortbegriff: gleiche
     * Buchstabenfolge, bei Branchenbegriffen ab 10 Buchstaben auch gleicher Klang mit kleinen Abweichungen.
     * Gebeugte Formen bleiben getrennt ("die Hilfe planen" ist kein "Hilfeplan").
     */
    private fun joined(s: Span, e: Entry, forms: Set<String>): String? {
        val n = s.norm
        if (kotlin.math.abs(n.length - e.norm.length) > 4) return null
        if (s.words.any { norm(it) in NO_JOIN }) return null   // "Mitarbeit der Vertretung" bleibt
        // "volle Verantwortung", "Erste Gespräche" bleiben
        if (e.domain && adjectiveLike(s.words[0], s.initial) && !exactJoin(s.words, flat(e.norm))) return null
        if (n == e.norm) return e.term
        if (!e.domain || e.norm.length < 10 || s.code != e.code) return null
        if (n in Branchenwortschatz.protectedNorms || inflected(listOf(n), listOf(e.norm))) return null
        // ein Teil ist selbst ein Begriff: richtig getrennt ("die gesamte Mitarbeitervertretung")
        if (s.words.any { w -> stems(flat(w)).any { it in forms } }) return null
        val dist = levenshtein(n, e.norm)
        return if (dist <= 4 && dist.toDouble() / maxOf(n.length, e.norm.length) <= 0.2) e.term else null
    }

    /** Endungen, an denen ein Adjektiv zu erkennen ist ("erste", "volle", "sozialgerechtes"). */
    private val ADJ_END = listOf("e", "en", "es", "em")

    /** Wort sieht aus wie ein Adjektiv: klein geschrieben (oder am Satzanfang) mit Adjektivendung. */
    internal fun adjectiveLike(w: String, initial: Boolean): Boolean =
        w.length >= 3 && (w[0].isLowerCase() || initial) && ADJ_END.any { w.lowercase().endsWith(it) }

    /**
     * Die Wörter ergeben den Begriff genau, auch ohne Adjektivendung vorn ("kommunale Aufsicht" →
     * Kommunalaufsicht, "klage Schrift" → Klageschrift); "volle Verantwortung" ≠ Fallverantwortung.
     */
    internal fun exactJoin(words: List<String>, target: String): Boolean {
        val rest = words.drop(1).joinToString("") { flat(it) }
        val first = flat(words[0])
        if (first + rest == target) return true
        return ADJ_END.any { first.endsWith(it) && first.dropLast(it.length) + rest == target }
    }

    /** Ob an [start] ein Satz beginnt (davor nichts oder Satzzeichen). */
    internal fun sentenceInitial(text: String, start: Int): Boolean {
        val before = text.substring(0, start).trimEnd()
        return before.isEmpty() || before.last() in ".!?:"
    }

    /** Rest nach dem Adjektiv weicht mehr als einen Laut je 8 Buchstaben ab ("Gegebenheiten" ≠ Angelegenheiten). */
    private fun restFar(a: String, b: String): Boolean {
        val lim = maxOf(1, b.length / 8)
        return Fachkorrektur.boundedLevenshtein(a, b, lim) > lim
    }

    /** [long] enthält [short] als Teil eines anderen Kompositums (vorn ergänzt oder mindestens 3 Buchstaben hinten). */
    internal fun otherCompound(long: String, short: String): Boolean {
        if (long.length <= short.length || !long.contains(short)) return false
        return !long.startsWith(short) || long.length - short.length >= 3
    }

    /** Ob die Wörter eine gebeugte Form des Begriffs sind (jedes Wort gleich oder mit anderer Beugungsendung). */
    internal fun inflected(words: List<String>, termWords: List<String>): Boolean {
        if (termWords.size != words.size) return false
        var any = false
        for ((a, b) in words.zip(termWords)) {
            val fa = flat(a)
            val fb = flat(b)
            if (fa == fb) continue
            // gleicher Stamm, andere Endung ("betreuten" ~ "Betreutes", "Hilfepläne" ~ "Hilfeplan")
            val sb = stems(fb)
            if (stems(fa).none { it in sb }) return false
            any = true
        }
        return any
    }

    private fun fuzzy(code: String, n: String, e: Entry): Boolean {
        if (kotlin.math.abs(n.length - e.norm.length) > 4) return false
        val dist = levenshtein(n, e.norm)
        val maxLen = maxOf(n.length, e.norm.length)
        val ratio = dist.toDouble() / maxLen
        val sameSound = code == e.code
        if (dist > 4) return false
        if (e.domain) {
            // Branchenbegriffe strenger: Abkürzungen ("BetrVG", "E-Akte") nie unscharf, sonst kleine Abweichungen
            if (e.abbreviation) return false
            val len = e.norm.length
            return if (sameSound) (len >= 5 && dist <= 1) || (len >= 10 && ratio <= 0.25)
            else (len >= 9 && dist <= 1) || (len >= 14 && ratio <= 0.15)
        }
        return if (sameSound) {
            // gleicher Klang: kurze Wörter max. 2 Abweichungen (Maier/Meyer), sonst bis ein Drittel
            if (e.norm.length < 5) dist <= 1 else ratio <= 0.4
        } else {
            // anderer Klang nur bei sehr ähnlicher Schreibung langer Wörter (Tippfehler)
            e.norm.length >= 8 && ratio <= 0.15
        }
    }

    private val NUMBER_WORDS = listOf("eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun",
        "zehn", "elf", "zwölf", "dreizehn", "vierzehn")
    private val ROMAN = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII", "XIII", "XIV")
    private val SGB = Regex(
        "(?<![\\p{L}\\p{N}])(SGB|Sozialgesetzbuch)[ -]+(1[0-4]|[1-9]|" + NUMBER_WORDS.joinToString("|") +
            ")(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    /** "SGB 11", "SGB elf" → "SGB XI" (Sozialgesetzbücher werden mit römischen Zahlen geschrieben). */
    internal fun sgbNumerals(text: String): String = SGB.replace(text) { m ->
        val v = m.groupValues[2].lowercase()
        val n = v.toIntOrNull() ?: (NUMBER_WORDS.indexOf(v) + 1)
        val book = if (m.groupValues[1].equals("sgb", ignoreCase = true)) "SGB" else "Sozialgesetzbuch"
        "$book ${ROMAN[n - 1]}"
    }

    /**
     * Begriffe für den Prompt des Sprachmodells: alle eigenen Begriffe, dazu nur die Branchenbegriffe,
     * die im (bereits korrigierten) Transkript vorkommen, auch gebeugt. Höchstens [limit] Einträge.
     * Steht im Prompt hinter den vorberechneten Regeln (variabler Teil), siehe ProtocolGenerator.
     */
    fun forPrompt(text: String, own: List<String>, domain: List<String>, limit: Int = 60): List<String> {
        val ownClean = own.map { it.trim() }.filter { it.length >= 2 }.distinctBy { it.lowercase() }
        if (domain.isEmpty()) return ownClean.take(limit)
        val ownNorms = ownClean.mapTo(HashSet()) { norm(it) }
        val tokens = WORD.findAll(text).map { flat(it.value) }.toList()
        val tokenStems = tokens.map { stems(it) }
        val index = HashMap<String, MutableSet<Int>>()
        tokenStems.forEachIndexed { i, st -> st.forEach { index.getOrPut(it) { HashSet() }.add(i) } }
        fun at(i: Int, w: String): Boolean =
            i < tokens.size && (tokens[i] == w || (w.length > 3 && stems(w).any { it in tokenStems[i] }))
        val hits = domain.filter { term ->
            val words = WORD.findAll(term).map { flat(it.value) }.toList()
            if (words.isEmpty() || norm(term) in ownNorms) return@filter false
            val first = words[0]
            val starts = if (first.length > 3) stems(first).flatMap { index[it].orEmpty() }.toSet()
            else index[first].orEmpty().filter { tokens[it] == first }.toSet()
            starts.any { s -> words.indices.all { j -> at(s + j, words[j]) } }
        }.distinctBy { it.lowercase() }
        val nah = naheBegriffe(text, domain, hits + ownClean)
        return (ownClean + hits + nah).take(limit)
    }

    /** Wie FachStellen.HOCH_AEHNLICH: so ähnlich, dass ein Hörfehler naheliegt. */
    const val NAH_SCHWELLE = 0.85
    const val NAH_MAX = 8

    /**
     * Branchenbegriffe, die im Transkript wohl verhört wurden („neuen Sitzer“ → Neunsitzer, „Pflegekart“ →
     * Pflegegrad): beste Vorschläge der offenen Fachbegriff-Stellen ([FachStellen.stellen], Zeile für Zeile) ab
     * [NAH_SCHWELLE]. Sie gehen nur als richtige Schreibweise an das Sprachmodell, das sie im Protokoll verwendet,
     * wenn sie zum Zusammenhang passen; das Transkript bleibt unverändert. Nicht vorgeschlagen: gebeugte Formen
     * eines Branchenbegriffs und Stellen, die selbst einen (Ein-Wort-)Begriff enthalten, einzelne kleingeschriebene Wörter
     * („eigentlich“ ≠ Eigenmittel) und Stellen mit anderem Anlaut („Einstellung“ ≠ Freistellung).
     * Gleich in pc/pkpc/vocabulary.nahe_begriffe und Vocabulary.swift.
     */
    fun naheBegriffe(text: String, domain: List<String>, schon: List<String> = emptyList()): List<String> {
        if (domain.isEmpty()) return emptyList()
        val domStems = HashSet<String>()
        for (t in domain) {   // nur Ein-Wort-Begriffe („Neues Begutachtungsassessment“ sperrt nicht „neuen“)
            val ws = WORD.findAll(t).toList()
            if (ws.size == 1) domStems += stems(flat(ws[0].value))
        }
        val seen = schon.mapTo(HashSet()) { it.lowercase() }
        // schon erkannte Begriffe als Wortfolgen: eine Stelle, die einen davon enthält, ist kein Hörfehler („SGB XI“ ≠ SGB XII)
        val da = schon.map { x -> WORD.findAll(x).map { flat(it.value) }.toList() }.filter { it.isNotEmpty() }
            .map { " ${it.joinToString(" ")} " }
        val out = ArrayList<String>()
        for (line in text.split("\n")) {
            if (out.size >= NAH_MAX) break
            for (st in FachStellen.stellen(line, domain)) {
                val best = st.vorschlaege.firstOrNull() ?: continue
                val ws = WORD.findAll(st.window).map { it.value }.toList()
                if (best.score < NAH_SCHWELLE || best.term.lowercase() in seen || ws.isEmpty()) continue
                if (ws.any { w -> stems(flat(w)).any { it in domStems } }) continue
                val fenster = " ${ws.joinToString(" ") { flat(it) }} "
                if (da.any { it in fenster }) continue
                if (ws.size == 1 && !ws[0].first().isUpperCase()) continue
                if (flat(ws[0]).take(1) != flat(best.term).take(1)) continue   // Hörfehler behalten fast immer den Anlaut
                seen += best.term.lowercase()
                out += best.term
            }
        }
        return out.take(NAH_MAX)
    }

    /** Wort und seine Formen ohne Beugungsendung (Stamm mindestens 4 Buchstaben). */
    internal fun stems(w: String): Set<String> {
        val out = HashSet<String>()
        out += w
        for (suf in INFLECTION) if (w.endsWith(suf) && w.length - suf.length >= 4) out += w.dropLast(suf.length)
        return out
    }

    /** Normalform ohne Umlaute: "Hilfepläne" und "Hilfeplane" gleich. */
    internal fun flat(s: String): String =
        norm(s).replace("ä", "a").replace("ö", "o").replace("ü", "u")

    internal fun norm(s: String): String =
        s.lowercase().replace("ß", "ss").filter { it.isLetterOrDigit() }

    internal fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /** Kölner Phonetik (Postel 1969) für deutsche Wörter; mehrere Wörter werden verbunden. */
    internal fun colognePhonetic(input: String): String {
        val s = input.lowercase()
            .replace("ä", "a").replace("ö", "o").replace("ü", "u").replace("ß", "s")
            .filter { it in 'a'..'z' }
        if (s.isEmpty()) return ""
        val codes = StringBuilder()
        for (i in s.indices) {
            val c = s[i]
            val prev = if (i > 0) s[i - 1] else ' '
            val next = if (i < s.length - 1) s[i + 1] else ' '
            val code = when (c) {
                'a', 'e', 'i', 'j', 'o', 'u', 'y' -> "0"
                'h' -> ""
                'b' -> "1"
                'p' -> if (next == 'h') "3" else "1"
                'd', 't' -> if (next in "csz") "8" else "2"
                'f', 'v', 'w' -> "3"
                'g', 'k', 'q' -> "4"
                'c' -> when {
                    i == 0 -> if (next in "ahkloqrux") "4" else "8"
                    prev in "sz" -> "8"
                    next in "ahkoqux" -> "4"
                    else -> "8"
                }
                'x' -> if (prev in "ckq") "8" else "48"
                'l' -> "5"
                'm', 'n' -> "6"
                'r' -> "7"
                's', 'z' -> "8"
                else -> ""
            }
            codes.append(code)
        }
        // Doppelte entfernen, dann alle "0" außer am Anfang
        val dedup = StringBuilder()
        for (ch in codes) if (dedup.isEmpty() || dedup.last() != ch) dedup.append(ch)
        val first = dedup.firstOrNull() ?: return ""
        return first.toString() + dedup.drop(1).filter { it != '0' }
    }
}
