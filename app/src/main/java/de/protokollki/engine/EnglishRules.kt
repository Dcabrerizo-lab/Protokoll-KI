package de.protokollki.engine

import de.protokollki.data.Segment
import de.protokollki.engine.TranscriptRules.Commitment
import de.protokollki.engine.TranscriptRules.Kind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Regeln für englische Besprechungen, entsprechend [TranscriptRules] und [DateResolver] (die nur Deutsch
 * verstehen): Anrede und Zuständigkeit ("Mr Wagner, could you …", "I'll …"), Fristen ("by Friday",
 * "by the end of January"), Abstimmungen ("five in favour, one against … carried") und ausdrückliche
 * Beschlüsse ("We agree: …"). Grundsatz wie dort: nur übernehmen, was wörtlich im Gespräch steht.
 */
object EnglishRules {
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    /** Satzgrenze (wie [TranscriptRules.sentences], ohne deutsche Datumsausnahme). */
    fun sentences(text: String): List<String> = text.replace('’', '\'').split(Regex("(?<=[.?!])\\s+"))

    // ------------------------------------------------------------ Zahlen

    private val NUMBERS = mapOf(
        "zero" to 0, "none" to 0, "no" to 0, "nobody" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11,
        "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
        "eighteen" to 18, "nineteen" to 19, "twenty" to 20, "a" to 1, "an" to 1,
    )

    fun number(w: String): Int? = w.toIntOrNull()?.takeIf { it in 0..999 } ?: NUMBERS[w.lowercase(Locale.ROOT)]

    private val ORDINALS = mapOf(
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5, "sixth" to 6, "seventh" to 7,
        "eighth" to 8, "ninth" to 9, "tenth" to 10, "eleventh" to 11, "twelfth" to 12, "thirteenth" to 13,
        "fourteenth" to 14, "fifteenth" to 15, "sixteenth" to 16, "seventeenth" to 17, "eighteenth" to 18,
        "nineteenth" to 19, "twentieth" to 20, "twenty-first" to 21, "twenty first" to 21, "twenty-second" to 22,
        "twenty second" to 22, "twenty-third" to 23, "twenty third" to 23, "twenty-fourth" to 24,
        "twenty fourth" to 24, "twenty-fifth" to 25, "twenty fifth" to 25, "twenty-sixth" to 26,
        "twenty sixth" to 26, "twenty-seventh" to 27, "twenty seventh" to 27, "twenty-eighth" to 28,
        "twenty eighth" to 28, "twenty-ninth" to 29, "twenty ninth" to 29, "thirtieth" to 30,
        "thirty-first" to 31, "thirty first" to 31,
    )
    private val ORDINAL_WORD = ORDINALS.keys.sortedByDescending { it.length }.joinToString("|")

    // ------------------------------------------------------------ Namen und Anrede

    private const val TITLE = "(?:Mr|Mrs|Ms|Miss|Dr|Mister)\\.?"
    private const val NAME = "[A-Z][\\p{L}'-]{1,30}"
    private val ADDRESS = Regex("\\b($TITLE)\\s+(?:Dr\\.?\\s+)?($NAME)")

    /** Einheitliche Schreibweise der Anrede ("Mister Wagner" -> "Mr Wagner", "Mrs." -> "Mrs"). */
    fun formal(title: String, name: String): String {
        val t = when (title.trimEnd('.').lowercase(Locale.ROOT)) {
            "mister", "mr" -> "Mr"; "mrs" -> "Mrs"; "miss" -> "Miss"; "dr" -> "Dr"; else -> "Ms"
        }
        return "$t $name"
    }

    // ------------------------------------------------------------ verhörte Namen nach Anrede

    private val TITLED = Regex("\\b($TITLE)\\s+($NAME)(?:\\s+($NAME))?")
    private val TITLE_WORDS = setOf("mr", "mrs", "ms", "miss", "dr", "mister")

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]
            d[0] = i
            for (j in 1..b.length) {
                val t = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = t
            }
        }
        return d[b.length]
    }

    /** Grobe englische Lautform: "Shore" und "Shaw", "Smyth" und "Smith" klingen gleich. */
    internal fun sound(w: String): String = w.lowercase(Locale.ROOT)
        .replace(Regex("(?<=.)e$"), "").replace(Regex("(?<=.)er$"), "a").replace(Regex("aw|ore|or|our|au|oor|oa"), "o")
        .replace("ck", "k").replace("ph", "f").replace('y', 'i').replace(Regex("(.)\\1"), "$1")

    /** Gleicher Name, nur verhört: gleicher Anfangsbuchstabe und fast gleich geschrieben oder gleich klingend. */
    internal fun sameName(heard: String, name: String): Boolean {
        val a = heard.lowercase(Locale.ROOT)
        val b = name.lowercase(Locale.ROOT)
        if (a == b) return true
        // Anlaut verhört ("Ms Becker" als "Ms Specker"): Rest gleich
        if (a[0] != b[0]) return b.length >= 5 && a.length - b.length in 0..1 && a.endsWith(b.substring(1))
        if (sound(a) == sound(b)) return true
        val d = lev(a, b)
        val min = minOf(a.length, b.length)
        return (d == 1 && min >= 4) || (d == 2 && min >= 5 && a.last() == b.last())
    }

    /**
     * Verhörte Namen nach einer Anrede ("Mr Wacker", "Mr Pat Hell") an die Schreibweise aus Teilnehmerliste
     * und eigenem Wörterbuch ([terms]) angleichen ("Mr Walker", "Mr Patel"). Nur eindeutige Treffer.
     */
    fun snapNames(text: String, terms: List<String>): String {
        val names = terms.flatMap { it.split(Regex("\\s+")) }.map { it.trim(',', '.', ';') }
            .filter { it.length >= 3 && it[0].isUpperCase() && it.lowercase(Locale.ROOT) !in TITLE_WORDS }.distinct()
        if (names.isEmpty()) return text
        val exact = names.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        fun best(heard: String): String? = names.filter { sameName(heard, it) }.takeIf { it.size == 1 }?.first()
        return TITLED.replace(text) { m ->
            val (title, first, second) = m.destructured
            if (first.lowercase(Locale.ROOT) in exact) return@replace m.value
            val joined = if (second.isNotEmpty() && second.lowercase(Locale.ROOT) !in exact) best(first + second.lowercase(Locale.ROOT)) else null
            when {
                joined != null -> "$title $joined"
                else -> best(first)?.let { "$title $it" + if (second.isNotEmpty()) " $second" else "" } ?: m.value
            }
        }
    }

    /** Nachname ohne Anrede ("Walker"): mit der Anrede aus dem Gespräch ("Mr Walker"), wenn sie eindeutig ist. */
    fun withTitle(owner: String, transcript: String): String {
        if (!Regex("[A-Z][\\p{L}'-]{1,30}").matches(owner)) return owner
        val titles = Regex("\\b($TITLE)\\s+${Regex.escape(owner)}\\b").findAll(transcript)
            .map { formal(it.groupValues[1], owner) }.distinct().toList()
        return titles.singleOrNull() ?: owner
    }

    fun snapNames(segments: List<Segment>, terms: List<String>): List<Segment> =
        segments.map { s -> normalizeTitles(s.text).let { t -> if (terms.isEmpty()) t else snapNames(t, terms) } }
            .let { texts -> segments.mapIndexed { i, s -> if (texts[i] == s.text) s else s.copy(text = texts[i]) } }

    private val SPELLED_TITLE = Regex("\\b(?:M\\.?\\s?S\\.?|MS|Miz)(?=\\s+[A-Z][\\p{L}'-])")
    private val SPELLED_MR = Regex("\\bM\\.?\\s?R\\.?(?=\\s+[A-Z][\\p{L}'-])")

    /** Die Spracherkennung buchstabiert die Anrede mitunter ("M S Carter", "M R Shaw"): als "Ms"/"Mr" schreiben. */
    fun normalizeTitles(text: String): String = SPELLED_MR.replace(SPELLED_TITLE.replace(text, "Ms"), "Mr")

    // ------------------------------------------------------------ sensible Daten

    private const val NUM_WORDS = "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|" +
        "fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred"
    private const val STREET_TYPES = "Road|Street|Lane|Avenue|Close|Way|Drive|Place|Court|Crescent|Gardens|Terrace|" +
        "Square|Grove|Row|Walk|Rd|St|Ave"
    private val STREET = Regex("\\b((?:\\d{1,4}[a-z]?|(?i:$NUM_WORDS)(?:[ -](?i:one|two|three|four|five|six|seven|eight|nine))?)" +
        "\\s+(?:[A-Z][\\p{L}'-]+\\s+){1,2}(?:$STREET_TYPES|(?i:road|street|avenue|lane|crescent|terrace)))\\b")
    private const val DIGIT = "(?:zero|oh|nought|one|two|three|four|five|six|seven|eight|nine|double|triple|\\d)"
    private val PHONE = rx("\\b(?:number|phone|telephone|mobile|landline|reach (?:her|him|them|me) on|reachable (?:on|at))" +
        "\\s+(?:is\\s+)?((?:$DIGIT\\b[\\s,/-]*){6,})")
    private val CARE_CONTEXT = rx("\\broom\\s+(?:\\d+|$NUM_WORDS)\\b|\\b(?:fever|temperature|fall|fell|care level|GP|doctor|" +
        "medication|diagnos\\w*|hospital|blood pressure|fluids|wound|dementia|diabetes|unsteady|walking frame|client|patient|resident)\\b")

    /** Adressen ("twelve Linden Road") und Telefonnummern ("her number is oh seven seven …") im Transkript. */
    fun addressesAndPhones(segments: List<Segment>): List<String> = segments.flatMap { seg ->
        STREET.findAll(seg.text).map { it.value.trim() }.toList() +
            PHONE.findAll(seg.text).map { it.groupValues[1].trim().trimEnd(',', ' ') }.toList()
    }.distinctBy { it.lowercase(Locale.ROOT) }

    /** Mitarbeitende laut Gespräch: übernehmen Aufgaben ("Ms Smith will …"), werden angesprochen oder bedankt. */
    fun staffNames(segments: List<Segment>): Set<String> = segments.flatMap { seg ->
        sentences(seg.text).flatMap { s -> listOfNotNull(assignedName(s), vocative(s)) + THANKS.findAll(s).map { it.groupValues[1] } }
    }.flatMap { it.lowercase(Locale.ROOT).split(' ') }.filter { it.length >= 3 && it !in TITLE_WORDS }.toSet()

    /**
     * Personen, über die gesprochen wird: mit Anrede genannt in einem Satz mit Adresse oder Pflege-/Gesundheitsbezug
     * ("Mr Baker had a slight fever"); bei Fallbesprechung und Übergabe ([allTitled]) jede mit Anrede genannte
     * Person. Mitarbeitende ([staff], klein geschrieben) nie.
     */
    fun clients(segments: List<Segment>, staff: Set<String>, allTitled: Boolean): List<String> = segments.flatMap { seg ->
        sentences(seg.text).filter { allTitled || STREET.containsMatchIn(it) || CARE_CONTEXT.containsMatchIn(it) }
            .flatMap { sen -> ADDRESS.findAll(sen).map { formal(it.groupValues[1], it.groupValues[2]) }.toList() }
    }.filter { it.substringAfter(' ').lowercase(Locale.ROOT) !in staff }.distinctBy { it.lowercase(Locale.ROOT) }

    private val SECOND_PERSON_AFTER = rx("^\\s*,?\\s*(?:could|can|would|will|please|do|are|have|what|how)\\b")
    private val NOT_NAME = setOf("Okay", "Ok", "Yes", "No", "Thanks", "Thank", "Right", "Good", "Great", "So", "Well",
        "Then", "And", "But", "Also", "Now", "Please", "Hello", "Hi", "Morning", "Sure", "Fine", "Perfect", "Agreed",
        "Everyone", "All", "Team", "Next", "First", "Finally", "Item", "Point", "Sorry", "Excellent", "Alright", "I", "We")

    /** Anrede im Satz: "Mr Wagner, …", "…, Ms Becker?" oder "Sarah, could you …" (Vorname vor einer Bitte). */
    fun vocative(sentence: String): String? {
        for (m in ADDRESS.findAll(sentence)) {
            val after = sentence.substring(m.range.last + 1)
            if (after.isEmpty() || after[0] in ",?!" || SECOND_PERSON_AFTER.containsMatchIn(after))
                return formal(m.groupValues[1], m.groupValues[2])
        }
        Regex("^\\W*(?:(?i:okay|ok|so|right|then|and|good|great|thanks|well),?\\s+)*($NAME),\\s+(?i:could|can|would|will|please|you)\\b")
            .find(sentence)?.groupValues?.get(1)?.takeIf { it !in NOT_NAME }?.let { return it }
        return null
    }

    private val THANKS = Regex("^\\W*(?i:thanks|thank you|cheers|great|perfect)\\s*,?\\s+((?:$TITLE\\s+)?$NAME)\\s*[.!,]")

    /** Ausdrückliche Zuweisung in dritter Person ("Mr Wagner will prepare …", "Sarah is going to …"). */
    private val ASSIGN = Regex("(?:^|[,:;]\\s*|\\b(?i:and|so|then)\\s+)((?:$TITLE\\s+)?$NAME)\\s+(?i:will|is going to|takes care of|agreed to|is to)\\s+([\\p{L}].*)$")

    fun assignedName(sentence: String): String? {
        ASSIGN.find(sentence)?.let { m ->
            val n = m.groupValues[1]
            if (n.split(' ').last() !in NOT_NAME && n !in setOf("It", "This", "That", "There", "He", "She", "They", "Everyone"))
                return ADDRESS.find(n)?.let { formal(it.groupValues[1], it.groupValues[2]) } ?: n
        }
        return vocative(sentence)
    }

    /**
     * Sprecherbezeichnung -> Name aus der Anrede: wer mit "Mr Wagner, …" oder "Sarah, could you …" angesprochen
     * wird, ist die nächste andere Stimme. Nur eindeutige Zuordnungen (ein Name je Stimme, eine Stimme je Name).
     */
    fun speakerNames(segments: List<Segment>): Map<Int, String> {
        val votes = HashMap<Int, HashMap<String, Int>>()
        for ((i, s) in segments.withIndex()) {
            // "Thank you, Mr Shaw." am Anfang: gemeint ist die vorige andere Stimme
            THANKS.find(s.text)?.let { m ->
                val name = ADDRESS.find(m.groupValues[1])?.let { formal(it.groupValues[1], it.groupValues[2]) } ?: m.groupValues[1]
                val prev = segments.take(i).lastOrNull { it.speakerId != s.speakerId }
                if (prev != null && name.split(' ').last() !in NOT_NAME) votes.getOrPut(prev.speakerId) { HashMap() }.merge(name, 1, Int::plus)
            }
            for (sen in sentences(s.text)) {
                val name = vocative(sen) ?: continue
                val next = segments.drop(i + 1).firstOrNull { it.speakerId != s.speakerId } ?: continue
                votes.getOrPut(next.speakerId) { HashMap() }.merge(name, 1, Int::plus)
            }
        }
        val best = votes.mapValues { (_, m) -> m.maxByOrNull { it.value }!!.key }
        // Wer einen Namen selbst ausspricht, ist nicht diese Person; doppelt vergebene Namen fallen weg
        return best.filter { (id, name) ->
            best.count { it.value == name } == 1 &&
                segments.none { it.speakerId == id && vocative(it.text)?.equals(name, true) == true }
        }
    }

    // ------------------------------------------------------------ Zusagen und Aufträge

    private val SELF = rx("\\b(?:i'll|i will|i can do that|i'm going to|i am going to|i'll take care of|i'll handle|leave it with me|i'll do it|i'll do that|i'll get|i can take that|i'll take that)\\b")
    private val SELF_BARE = rx("^\\W*(?:(?:yes|sure|okay|ok|fine|of course|no problem|will do)\\W*)*(?:i'll do (?:it|that)|i can do (?:it|that)|will do|i'll take care of (?:it|that)|i'll handle (?:it|that)|leave it with me)\\W*(?:by\\b.*)?$")
    private val REQUEST = rx("\\b(?:can|could|would|will) you\\b|(?:^|[,.;:]\\s*|\\b(?:okay|so|then|and)\\s+)please\\s+\\p{L}+|\\bplease\\s+(?:send|prepare|draft|book|order|check|call|contact|organi[sz]e|write|update|invite|get|collect|ask|make|set up|schedule|arrange|share|circulate|review)\\b")
    private val CONFIRM = rx("^\\W*(?:yes|yeah|sure|of course|okay|ok|will do|no problem|fine|certainly|absolutely|consider it done|i'll do (?:it|that)|i can do that)\\b")

    fun isConfirmation(text: String): Boolean = CONFIRM.containsMatchIn(text)

    /** Sätze, die eine Aufgabe vergeben oder zusagen (wie [TranscriptRules.commitments]). */
    fun commitments(segments: List<Segment>): List<Commitment> = segments.flatMapIndexed { i, seg ->
        sentences(seg.text).map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { sen ->
            val content = contentWords(sen.replace(SELF, " ")).size
            val kind = when {
                SELF_BARE.containsMatchIn(sen) -> null    // "Sure, I'll do that." – Inhalt steht davor
                REQUEST.containsMatchIn(sen) -> Kind.REQUEST
                ASSIGN.containsMatchIn(sen) && assignedName(sen) != null -> Kind.ASSIGN
                SELF.containsMatchIn(sen) && content >= 2 -> Kind.SELF
                else -> null
            }
            kind?.takeUnless { PROCEDURAL.containsMatchIn(sen) || QUESTION_ONLY.containsMatchIn(sen) }?.let { Commitment(i, sen, it) }
        }
    }

    /** Rückfragen ohne Auftrag ("Can you hear me?", "Could you repeat that?") */
    private val QUESTION_ONLY = rx("\\b(?:can|could) you (?:hear|see|repeat|say that|explain|tell me|imagine|believe)\\b|\\bwhat do you think\\b|\\bcan you all\\b")
    private val PROCEDURAL = rx("\\b(?:open|close|end|start)\\s+(?:the|this|our)\\s+(?:meeting|session)\\b")

    /** Wer ist zuständig, laut Beleg? Anrede/Zuweisung, sonst Zusage (Sprecher) oder Bitte (Gegenüber). */
    fun ownerFromRef(ref: Int, segments: List<Segment>, names: Map<Int, String>, label: (Int) -> String,
                     taskText: String = ""): String? {
        val seg = segments.getOrNull(ref) ?: return null
        fun who(spk: Int) = names[spk] ?: label(spk)
        val sentence = sentenceFor(taskText, seg.text)
        assignedName(sentence)?.let { n ->
            if (!n.equals(names[seg.speakerId], true)) return n
        }
        val selfAt = SELF.find(sentence)?.range?.first
        val reqAt = REQUEST.find(sentence)?.range?.first
        if (selfAt != null && (reqAt == null || selfAt < reqAt)) {
            if (SELF_BARE.containsMatchIn(sentence)) {
                val prev = segments.getOrNull(ref - 1)
                if (prev != null && prev.speakerId != seg.speakerId) vocative(prev.text)?.let { return it }
            }
            return who(seg.speakerId)
        }
        if (reqAt != null) {
            val other = listOfNotNull(segments.getOrNull(ref + 1), segments.getOrNull(ref - 1))
                .firstOrNull { it.speakerId != seg.speakerId } ?: return null
            return who(other.speakerId)
        }
        return null
    }

    /** Satz des Beitrags mit den meisten gemeinsamen Wörtern mit der Aufgabe. */
    fun sentenceFor(taskText: String, text: String): String {
        val list = sentences(text).filter { it.isNotBlank() }
        if (list.size <= 1 || taskText.isBlank()) return text
        val w = contentWords(taskText)
        val best = list.maxByOrNull { (contentWords(it) intersect w).size } ?: return text
        return if ((contentWords(best) intersect w).isEmpty()) text else best
    }

    private val STOP = setOf("will", "would", "could", "should", "please", "that", "this", "with", "from", "have",
        "they", "them", "their", "there", "then", "than", "what", "when", "your", "about", "also", "just", "into",
        "next", "make", "sure", "okay", "thanks", "thank", "right", "good", "great", "take", "care", "going")

    /** Inhaltswörter (Wortanfänge, ab 4 Buchstaben, ohne Füllwörter). */
    fun contentWords(t: String): Set<String> = Regex("[\\p{L}\\d]{4,}").findAll(t.lowercase(Locale.ROOT))
        .map { it.value }.filter { it !in STOP }.map { it.take(5) }.toSet()

    private val LEAD = rx("^\\W*(?:(?:okay|ok|so|right|then|and|good|great|yes|yeah|sure|fine|also|well|thanks|thank you|perfect|alright|of course|no problem)\\b[,.!]?\\s*)+")
    private val VOC_START = Regex("^\\s*(?:$TITLE\\s+)?$NAME\\s*,\\s*")

    /** Aufgabe aus einer Zusage oder Bitte formulieren ("I'll send the minutes by Friday." -> "Send the minutes by Friday"). */
    fun phraseTask(sentence: String): String {
        var t = sentence.trim().trimEnd('.', '!', '?', ' ')
        repeat(2) { t = LEAD.replace(t, ""); t = VOC_START.replace(t, "") }
        val patterns = listOf(
            rx("^(?:.*?\\b)?(?:can|could|would|will) you\\s+(?:please\\s+)?(?:also\\s+)?(.+)$"),
            rx("^(?:.*?\\b)?(?:i'll|i will|i'm going to|i am going to)\\s+(?:also\\s+)?(.+)$"),
            Regex("^(?:.*?\\b)?(?:$TITLE\\s+)?$NAME\\s+(?i:will|is going to|agreed to|is to)\\s+(?:also\\s+)?(.+)$"),
            rx("^(?:.*?\\b)?please\\s+(.+)$"),
        )
        for ((pi, p) in patterns.withIndex()) {
            val m = p.find(t) ?: continue
            var body = m.groupValues[1].trim()
            body = body.replace(rx("\\s+for (?:me|us)\\s*$"), "").replace(rx(",?\\s*please$"), "")
            // Frist steht in der eigenen Spalte: "… by Friday" am Ende weglassen
            DEADLINE.findAll(body).lastOrNull()?.takeIf { it.range.last >= body.trimEnd().length - 1 && it.range.first > 8 }
                ?.let { body = body.substring(0, it.range.first).trimEnd(' ', ',') }
            if (body.split(' ').size < 2) continue
            // "please accept it": Bezug aus dem Satzteil davor ("the medication delivery arrives tomorrow")
            val prefix = t.substring(0, m.range.first + m.value.indexOf(m.groupValues[1])).let { pre ->
                LEAD_COLON.replace(pre.replace(rx("(?:,?\\s*please|(?:can|could|would|will) you)\\s*$"), "").trim().trimEnd(',', ':', ' '), "")
            }
            if (pi == patterns.lastIndex && PRONOUN_END.containsMatchIn(body) && prefix.split(' ').size >= 2) body = "$body ($prefix)"
            return body.replaceFirstChar { it.uppercase() }
        }
        return t.replaceFirstChar { it.uppercase() }
    }

    private val PRONOUN_END = rx("\\b(?:it|them)$")
    private val LEAD_COLON = rx("^(?:in general|generally|general|also|and|one more thing)\\s*[:,]\\s*")

    /** Hat [spk] um [ref] herum selbst zugesagt? */
    fun selfCommittedNear(spk: Int, ref: Int, segments: List<Segment>): Boolean =
        (ref - 1..ref + 1).any { i -> segments.getOrNull(i)?.let { it.speakerId == spk && SELF.containsMatchIn(it.text) } == true }

    // ------------------------------------------------------------ Fristen

    private const val DAYS = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    private const val MONTHS = "january|february|march|april|may|june|july|august|september|october|november|december"
    private val DEADLINE = rx("\\b(?:by|until|till|no later than|before)\\s+((?:the\\s+)?(?:end of (?:the |this |next )?(?:week|month|year|$MONTHS)|next (?:week|meeting|session|month)|(?:the\\s+)?(?:next|following) (?:meeting|session)|our next meeting|tomorrow|today|tonight|(?:next |this )?(?:$DAYS)|(?:the\\s+)?(?:\\d{1,2}(?:st|nd|rd|th)?|$ORDINAL_WORD)(?:\\s+of)?\\s+(?:$MONTHS)|(?:$MONTHS)\\s+(?:the\\s+)?(?:\\d{1,2}(?:st|nd|rd|th)?|$ORDINAL_WORD)|(?:early|mid|late|the middle of|the beginning of)\\s+(?:$MONTHS)|(?:$MONTHS)))\\b")
    private const val HOURS = "\\d{1,2}(?::\\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve"
    private val SOFT = rx("\\b(in (?:a|one|two|three|four|five|six|\\d+) (?:days?|weeks?|months?)|tomorrow(?: morning)?|next week|this week|today|daily|every day|on (?:$DAYS)|at (?:$HOURS)\\s*(?:o'clock|am|pm|a\\.m\\.|p\\.m\\.))(?![\\p{L}])")

    /** Eindeutige Frist aus dem Satz ("by Friday", "by the end of January"), sonst null. */
    fun deadlinesIn(text: String): List<String> = DEADLINE.findAll(text).map { it.groupValues[1].trim() }.toList()

    fun deadlineFromRef(text: String): String? =
        DEADLINE.findAll(text).map { it.groupValues[1].trim() }.distinctBy { it.lowercase() }.toList().singleOrNull()

    fun softDeadline(text: String): String? =
        SOFT.findAll(text).map { it.groupValues[1].trim() }.distinctBy { it.lowercase() }.toList().singleOrNull()

    private val TIME_WORD = rx("\\d|\\b(?:$DAYS|$MONTHS|today|tomorrow|tonight|week|weeks|month|months|day|days|year|meeting|session|end|beginning|mid|middle|early|late|asap|soon|immediately|daily|weekly|monthly|next|christmas|easter)\\b")
    private val DUE_FILLER = setOf("by", "the", "of", "on", "at", "in", "until", "till", "before", "no", "later", "than", "end", "this")

    /** Steht die Frist des Modells so im Gespräch? (wie [TranscriptRules.dueSupported]) */
    fun dueSupported(due: String, context: String): Boolean {
        if (!TIME_WORD.containsMatchIn(due)) return false
        val norm = { s: String -> ordinalsToDigits(s.lowercase(Locale.ROOT)) }
        val words = Regex("[\\p{L}\\d]+").findAll(norm(due)).map { it.value.removeSuffix("st").removeSuffix("nd")
            .removeSuffix("rd").removeSuffix("th").ifEmpty { it.value } }
            .filter { it !in DUE_FILLER }.toList()
        if (words.isEmpty()) return true
        val ctx = norm(context)
        val ctxNumbers = Regex("\\d+").findAll(ctx).map { it.value.trimStart('0') }.toSet()
        if (words.filter { w -> w.all { it.isDigit() } }.map { it.trimStart('0') }.any { it.isNotEmpty() && it !in ctxNumbers })
            return false
        val ctxWords = Regex("[\\p{L}\\d]+").findAll(ctx).map { it.value }.toSet()
        return words.any { w -> ctxWords.any { x -> x == w || (minOf(x.length, w.length) >= 4 && (x.startsWith(w) || w.startsWith(x))) } }
    }

    private fun ordinalsToDigits(t: String): String {
        var s = t
        for ((w, n) in ORDINALS.entries.sortedByDescending { it.key.length })
            s = s.replace(Regex("\\b${Regex.escape(w)}\\b"), n.toString())
        return s.replace(Regex("\\b(\\d{1,2})(?:st|nd|rd|th)\\b"), "$1")
    }

    // ------------------------------------------------------------ Datum

    private val OUT = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)
    private val WEEKDAYS = mapOf("monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY,
        "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY)
    private val MONTH_NUM = MONTHS.split('|').withIndex().associate { (i, m) -> m to i + 1 } +
        mapOf("jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "jun" to 6, "jul" to 7, "aug" to 8, "sep" to 9,
            "sept" to 9, "oct" to 10, "nov" to 11, "dec" to 12)
    private val MONTH_RX = MONTH_NUM.keys.sortedByDescending { it.length }.joinToString("|")

    /** Frist als festes Datum ("Fri, 27 Nov 2026"); nicht erkennbare Angaben bleiben, leer -> "offen". */
    fun resolveDate(raw: String, meeting: LocalDate): String {
        val d = parseDate(raw, meeting) ?: return raw.trim().ifEmpty { "offen" }
        return OUT.format(d)
    }

    private fun yearFor(month: Int, day: Int, meeting: LocalDate): Int {
        val c = runCatching { LocalDate.of(meeting.year, month, day) }.getOrNull()
        return if (c != null && c.isBefore(meeting.minusDays(14))) meeting.year + 1 else meeting.year
    }

    fun parseDate(raw: String, d: LocalDate): LocalDate? {
        val t = ordinalsToDigits(raw.lowercase(Locale.ROOT)).replace(Regex("[,;]"), " ").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty() || t == "offen" || t == "open") return null
        // ISO 2026-11-27
        Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").find(t)?.let { m ->
            return runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
        }
        // 15 January (2027) / the 15 of January
        Regex("\\b(\\d{1,2})\\s+(?:of\\s+)?($MONTH_RX)\\b(?:\\s+(\\d{4}))?").find(t)?.let { m ->
            val day = m.groupValues[1].toInt(); val mon = MONTH_NUM.getValue(m.groupValues[2])
            val y = m.groupValues[3].toIntOrNull() ?: yearFor(mon, day, d)
            return runCatching { LocalDate.of(y, mon, day) }.getOrNull()
        }
        // January 15 (2027)
        Regex("\\b($MONTH_RX)\\s+(?:the\\s+)?(\\d{1,2})\\b(?:\\s+(\\d{4}))?").find(t)?.let { m ->
            val day = m.groupValues[2].toInt(); val mon = MONTH_NUM.getValue(m.groupValues[1])
            val y = m.groupValues[3].toIntOrNull() ?: yearFor(mon, day, d)
            return runCatching { LocalDate.of(y, mon, day) }.getOrNull()
        }
        // end / beginning / middle of <month>
        Regex("\\b(end|beginning|start|middle|mid|early|late)(?:\\s+of)?\\s+($MONTH_RX)\\b").find(t)?.let { m ->
            val mon = MONTH_NUM.getValue(m.groupValues[2])
            val first = LocalDate.of(yearFor(mon, 28, d), mon, 1)
            return when (m.groupValues[1]) {
                "end", "late" -> first.with(TemporalAdjusters.lastDayOfMonth())
                "middle", "mid" -> first.withDayOfMonth(15)
                else -> first
            }
        }
        if (Regex("\\b(today|tonight)\\b").containsMatchIn(t)) return d
        if (Regex("day after tomorrow").containsMatchIn(t)) return d.plusDays(2)
        if (Regex("\\btomorrow\\b").containsMatchIn(t)) return d.plusDays(1)
        if (Regex("end of (?:the |this )?month").containsMatchIn(t)) return d.with(TemporalAdjusters.lastDayOfMonth())
        if (Regex("end of next month").containsMatchIn(t)) return d.plusMonths(1).with(TemporalAdjusters.lastDayOfMonth())
        if (Regex("end of next week").containsMatchIn(t)) return d.with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY)).plusWeeks(1)
        if (Regex("end of (?:the |this )?week|\\bthis week\\b").containsMatchIn(t)) return d.with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY))
        if (Regex("end of (?:the |this )?year").containsMatchIn(t)) return LocalDate.of(d.year, 12, 31)
        Regex("\\bin (\\w+) (day|days|week|weeks|month|months)\\b").find(t)?.let { m ->
            val n = number(m.groupValues[1]) ?: return@let
            return when {
                m.groupValues[2].startsWith("day") -> d.plusDays(n.toLong())
                m.groupValues[2].startsWith("week") -> d.plusWeeks(n.toLong())
                else -> d.plusMonths(n.toLong())
            }
        }
        for ((name, dow) in WEEKDAYS) {
            if (Regex("\\b$name\\b").containsMatchIn(t)) {
                var date = d.with(TemporalAdjusters.next(dow))
                if (Regex("next week|week after next").containsMatchIn(t) &&
                    date.isBefore(d.with(TemporalAdjusters.next(DayOfWeek.MONDAY)))) date = date.plusWeeks(1)
                return date
            }
        }
        if (Regex("^(by )?next week$").containsMatchIn(t)) return d.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
        return null
    }

    // ------------------------------------------------------------ Abstimmungen

    private const val W = "([\\p{L}\\d]+)"
    private val RESULT = rx("\\b(unanimously\\s+|by majority\\s+)?(carried|passed|approved|adopted|accepted|rejected|defeated|not carried|fails|failed)\\b")
    private val VOTE_CONTEXT = rx("\\bvote|in favou?r|against|abstention|abstain|the motion|show of hands|all those")
    private val YES = listOf(rx("(?:in favou?r[^?.!]{0,90}|for it)\\s*[?:]\\s*$W"), rx("\\b$W\\s+(?:votes?\\s+)?(?:in favou?r|for)\\b"))
    private val NO = listOf(rx("(?:against|opposed)\\s*[?:]\\s*$W"), rx("\\b$W\\s+(?:votes?\\s+)?(?:against|opposed)\\b"))
    private val ABSTAIN = listOf(rx("abstentions?\\s*[?:.]?\\s*$W"), rx("\\b$W\\s+abstentions?\\b"))
    private val SUBJECT = listOf(
        rx("(?:let's|we will|we'll|we now|now we|let us)\\s+vote\\s*(?:on\\s+)?(?:the (?:motion|proposal)\\s*)?[:,]\\s*([^.?!]{3,160})"),
        rx("(?:let's|we will|we'll|we now|now we|let us)\\s+vote\\s+on\\s+(?:the (?:motion|proposal)\\s*)?([^.?!]{3,160})"),
        rx("(?:the motion (?:is|reads)\\s*[:,]|motion to)\\s*([^.?!]{3,140})"),
        rx("(?:all (?:those )?|who is |who's |is everyone )in favou?r of\\s+([^?.!]{3,120})\\?"),
    )

    private val AGENDA_ITEM = rx("(?:next item|next point|next topic|moving on to|item \\d+)\\s*[:,]?\\s*(?:is\\s+)?(?:the\\s+)?([\\p{L}-]{3,}(?:\\s+(?!is\\b|was\\b)[\\p{L}-]{3,})?)")

    fun detectVotes(segments: List<Segment>): List<TranscriptRules.Vote> {
        val votes = mutableListOf<TranscriptRules.Vote>()
        var lastEnd = -1
        for ((i, seg) in segments.withIndex()) {
            val m = RESULT.findAll(seg.text).lastOrNull() ?: continue
            val from = maxOf(lastEnd + 1, i - 2)
            val window = segments.subList(from, i + 1).joinToString(" ") { it.text }
            if (!VOTE_CONTEXT.containsMatchIn(window)) continue
            val cut = window.length - (seg.text.length - m.range.last - 1)
            val w = window.substring(0, cut.coerceIn(0, window.length))
            var subject = SUBJECT.firstNotNullOfOrNull { p -> p.findAll(w).lastOrNull()?.groupValues?.get(1) }
                ?.trim()?.trimEnd(',', ';', ':')?.replace(rx("^(?:the|a|an)\\s+"), "")
                ?.replaceFirstChar { it.uppercase() }?.takeIf { it.length >= 3 }
            // Gegenstand ohne Thema ("raising it to forty pounds"): Tagesordnungspunkt davor ergänzen
            if (subject != null) {
                val ctx = segments.subList(maxOf(0, i - 3), i + 1).joinToString(" ") { it.text }
                AGENDA_ITEM.findAll(ctx).lastOrNull()?.groupValues?.get(1)?.trim()?.let { item ->
                    if (!subject!!.lowercase().contains(item.lowercase().take(5))) subject = "${item.replaceFirstChar { it.uppercase() }}: $subject"
                }
            }
            val unanimous = m.groupValues[1].trim().equals("unanimously", true) || rx("\\bunanimous").containsMatchIn(w)
            val accepted = m.groupValues[2].lowercase(Locale.ROOT) !in setOf("rejected", "defeated", "not carried", "fails", "failed")
            fun first(ps: List<Regex>): Int? {
                for (p in ps) for (x in p.findAll(w)) number(x.groupValues[1])?.let { return it }
                return null
            }
            votes += TranscriptRules.Vote(subject, accepted, unanimous,
                if (unanimous) null else first(YES), if (unanimous) null else first(NO),
                if (unanimous) null else first(ABSTAIN), i)
            lastEnd = i
        }
        return votes
    }

    /** "Vote: 5 in favour, 1 against, 1 abstention, carried." bzw. "carried unanimously." */
    fun voteSuffix(v: TranscriptRules.Vote): String {
        val result = if (v.accepted) "carried" else "rejected"
        if (v.unanimous) return "$result unanimously."
        val counts = listOfNotNull(v.yes?.let { "$it in favour" }, v.no?.let { "$it against" },
            v.abstain?.let { "$it abstention" + if (it == 1) "" else "s" })
        return if (counts.isEmpty()) "$result." else "Vote: ${counts.joinToString(", ")}, $result."
    }

    private val OLD_RESULT = rx("\\s*(?:[–—-]\\s*)?(?:vote\\s*:.*|\\(?(?:the motion )?(?:is |was )?(?:unanimously )?(?:carried|passed|approved|adopted|rejected|defeated)(?: unanimously)?\\)?\\.?)$")

    /** Ergänzt Beschlüsse um erkannte Abstimmungen (wie [TranscriptRules.mergeVotes]). */
    fun mergeVotes(decisions: List<String>, refs: List<Int>, votes: List<TranscriptRules.Vote>): Pair<List<String>, List<Int>> {
        val d = decisions.toMutableList()
        val r = decisions.indices.map { refs.getOrElse(it) { -1 } }.toMutableList()
        val used = mutableSetOf<Int>()
        for (v in votes) {
            val vs = v.subject?.let(::contentWords) ?: emptySet()
            val j = d.indices.filter { it !in used }.map { k ->
                val overlap = (contentWords(d[k]) intersect vs).size
                val near = r[k] in (v.ref - 2)..v.ref
                k to when {
                    vs.isNotEmpty() && overlap >= minOf(2, vs.size) -> 10 + overlap + (if (near) 1 else 0)
                    near && vs.isEmpty() -> 5
                    near && overlap >= 1 -> 4
                    else -> -1
                }
            }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            val result = if (v.accepted) "carried" else "rejected"
            if (j != null) {
                used += j
                val text = d[j]
                val correct = rx("\\b$result\\b").containsMatchIn(text) &&
                    !rx("\\b${if (v.accepted) "rejected" else "carried"}\\b").containsMatchIn(text)
                val hasCounts = Regex("\\d").containsMatchIn(text.substringAfter("Vote", ""))
                if (!correct || (!hasCounts && !v.unanimous && (v.yes != null || v.no != null))) {
                    d[j] = text.replace(OLD_RESULT, "").trim().trimEnd('.', ',', ';', ' ') + " – " + voteSuffix(v)
                }
                if (r[j] < 0) r[j] = v.ref
            } else {
                val s = v.subject ?: continue
                d += "$s – ${voteSuffix(v)}"; r += v.ref; used += d.size - 1
            }
        }
        return d to r
    }

    // ------------------------------------------------------------ Beschlüsse und Erledigtes

    private val DECIDED = rx("\\b(?:we (?:have )?(?:decided|agreed|resolved)|we decide|we agree|it is (?:decided|agreed)|it's (?:decided|agreed)|so (?:it's|it is) agreed|the decision is)(?:\\s+(?:that|to|on))?\\s*[:,]?\\s*(.{8,})$")

    /** "Then we order from Hollis." – Festlegung der Runde (keine Verfahrensschritte wie "then we move on") */
    private val AGREED_ONLY = rx("^\\W*(?:(?:so|okay|ok|then|right|good)\\s*,?\\s+)*(?:we (?:have )?(?:agreed|decided)|we agree|we decide|(?:it's|it is) (?:agreed|decided)|agreed)\\s*[.:!]?$")
    private val WE_DECIDE = rx("^(?:(?:thanks|thank you|okay|ok|good|great|right|fine|perfect)\\s*[,.!]?\\s*)?(?:then|so)\\s*,?\\s+we\\s+(\\p{L}+)\\s+(.{4,})$")
    private val PROCEDURE = setOf("look", "come", "talk", "discuss", "go", "start", "begin", "see", "hear", "vote", "close",
        "wait", "think", "check", "do", "meet", "need", "have", "can", "could", "should", "must", "will", "would", "are",
        "were", "move", "continue", "get", "take", "turn", "skip", "hope", "want", "may", "might", "shall", "agree",
        "decide", "decided", "agreed", "still", "also", "just", "all", "both", "already", "only")

    /** Ausdrücklich gefasste Beschlüsse ("So we agree: from March the north round is split.", "Then we order from X.") */
    fun explicitDecisions(segments: List<Segment>): List<Pair<String, Int>> = segments.flatMapIndexed { i, seg ->
        val all = sentences(seg.text)
        all.mapIndexedNotNull { k, sen ->
            // Doppelpunkt als Punkt erkannt ("So we agree. From March …"): Inhalt ist der nächste Satz
            if (AGREED_ONLY.matches(sen.trim())) {
                val next = all.getOrNull(k + 1)?.trim()?.trimEnd('.', '!')
                return@mapIndexedNotNull if (next == null || next.endsWith("?") || next.split(' ').size < 3) null
                else "${next.replaceFirstChar { it.uppercase() }}." to i
            }
            val m = DECIDED.find(sen.trim())
            if (m == null) {
                val we = WE_DECIDE.find(sen.trim().trimEnd('.', '!')) ?: return@mapIndexedNotNull null
                val verb = we.groupValues[1].lowercase(Locale.ROOT)
                val rest = we.groupValues[2].trim()
                return@mapIndexedNotNull if (verb in PROCEDURE || rest.contains("?") || rest.startsWith("to ") ||
                    contentWords(rest).isEmpty()) null else "We $verb $rest." to i
            }
            val text = m.groupValues[1].trim().trimEnd('.', '!').replaceFirstChar { it.uppercase() }
            if (text.split(' ').size < 3 || text.endsWith("?")) null else "$text." to i
        }
    }

    private val DONE = rx("\\b(?:done|finished|completed|sorted|is ready|are ready|are in|is in|have been|has been|received|arrived|taken care of)\\b")
    private val NOT_DONE = rx("\\b(?:not yet|still open|still waiting|waiting for|haven't|hasn't|not done|not finished|still pending|outstanding)\\b")

    /** Offene Aufgaben, die laut Gespräch erledigt sind (Wortgleichheit mit einem Satz, der Erledigung meldet). */
    fun completedFromTranscript(open: Map<String, String>, segments: List<Segment>): Map<String, Int> {
        val out = linkedMapOf<String, Int>()
        for ((k, text) in open) {
            val w = contentWords(text)
            for ((i, seg) in segments.withIndex()) {
                if (sentences(seg.text).any { s -> DONE.containsMatchIn(s) && !NOT_DONE.containsMatchIn(s) &&
                        (contentWords(s) intersect w).size >= 2 }) { out[k] = i; break }
            }
        }
        return out
    }

    /** Im Gespräch ausdrücklich noch offen ("still waiting for the call back")? */
    fun stillOpen(taskText: String, segments: List<Segment>): Boolean {
        val w = contentWords(taskText)
        return segments.any { seg -> sentences(seg.text).any { s ->
            NOT_DONE.containsMatchIn(s) && (contentWords(s) intersect w).isNotEmpty() } }
    }
}
