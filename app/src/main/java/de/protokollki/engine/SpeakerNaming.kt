package de.protokollki.engine

import de.protokollki.data.Segment

/**
 * Benennt Sprecher automatisch aus dem Gespräch, ohne dass jemand „Person 1“ von Hand umbenennen muss
 * (wortgleich mit pc/pkpc/sprechernamen.py, Prüfung über sprechernamen_paritaet.json):
 *  - Selbstvorstellung (stark): „Mein Name ist Anna Becker“, „Ich heiße …“, „Hier spricht Frau Schmidt“,
 *    „Ich bin Herr Yilmaz“, „Ich bin Anna Becker“ (Vor- und Nachname), „Ich bin die Anna“ (Duzen im Team),
 *  - Anrede (schwach): „Frau Schmidt, wie sehen Sie das?“ → die nächste andere Stimme ist vermutlich Frau Schmidt;
 *    „Danke, Herr Kaiser.“ → die vorige andere Stimme war vermutlich Herr Kaiser. Ohne Teilnehmerliste auch mit
 *    Vornamen („Anna, was meinst du?“), wenn derselbe Vorname mindestens zweimal so fällt und das Wort im
 *    Gespräch nie kleingeschrieben vorkommt („Also, …“ ist kein Name) und nie mit Artikel („das Ergebnis“).
 * Wer einen Namen ausspricht, ist selbst nicht diese Person. Ein Name wird nur vergeben, wenn die
 * Hinweise eindeutig sind (lieber „Person 2“ als ein falscher Name). Reine Logik, ohne android.*.
 */
object SpeakerNaming {
    private const val L = "A-Za-zÄÖÜäöüß"
    private const val B = "(?<![$L])"
    private const val NAME = "[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?"
    private val VERHOERT = Regex("(?<![\\p{L}\\d_])(Frau|Herr)\\s+([a-zäöüß]{3,})\\s*[.,?!]")
    private val KEIN_NAME = setOf("und", "oder", "aber", "auch", "doch", "noch", "schon", "nicht", "ist", "sind", "war",
        "hat", "wird", "kann", "soll", "muss", "bitte", "danke", "selbst", "dabei", "dazu", "dort", "hier", "da", "so")
    private val TITLED = Regex("$B(Frau|Herrn|Herr|Dr\\.|Doktor)\\s+(?:Dr\\.\\s+)?($NAME)")
    // „Herr T, bitte.“: Name bis auf den Anfangsbuchstaben verschluckt
    private val INITIAL = Regex("$B(Frau|Herr)\\s+([A-ZÄÖÜ])(?=\\s*[,?!.]|\\s*$)")

    /** „Herr T, bitte.“ → „Herr Thiel, bitte.“, wenn genau eine Person der Teilnehmerliste mit diesem Titel so anfängt. */
    internal fun initials(text: String, known: Map<String, String>): String = if (known.isEmpty()) text else
        INITIAL.replace(text) { m ->
            val c = known.filter { (k, p) -> k.take(1) == m.groupValues[2] && p.trim().split(Regex("\\s+"))[0] == m.groupValues[1] }.keys
            if (c.size == 1) "${m.groupValues[1]} ${c.first()}" else m.value
        }
    private val INTRO_STRONG = Regex(
        "$B(?:[Mm]ein Name ist|[Ii]ch heiße|[Hh]ier spricht)\\s+(?:(?:Frau|Herr|Dr\\.)\\s+)*($NAME(?:\\s+$NAME)?)")
    private val INTRO_BIN = Regex("$B[Ii]ch bin (?:(Frau|Herr|Dr\\.)\\s+)?(?:Dr\\.\\s+)?($NAME(?:\\s+$NAME)?)")
    private val INTRO_ARTIKEL = Regex("$B[Ii]ch bin (?:die|der) ($NAME)(?![$L])")
    private val THANKS = Regex("^[^$L]*(?:[Dd]anke(?: schön)?|[Vv]ielen Dank|[Gg]enau|[Rr]ichtig|[Ss]uper),?\\s+" +
        "(?:(Frau|Herrn|Herr)\\s+)?($NAME)(?![$L])")
    private val VOC_START = Regex("^[^$L]*(?:(?:[Uu]nd|[Jj]a|[Aa]lso|[Gg]ut|[Oo]kay)\\s+)?($NAME),")
    private val VOC_END = Regex(",\\s*(?:oder\\s+|und\\s+)?($NAME)\\s*\\?\\s*$")
    private val WORD = Regex("[$L]+")
    /** Nomen erkennt man am Artikel („das Ergebnis“, „ein Fakt“); „die Anna“ bleibt erlaubt (Umgangssprache). */
    private val ARTIKEL = Regex("$B(?:das|des|ein|eine|einen|einem|eines|einer|kein|keine|keinen|unser|unsere|unseren)\\s+" +
        "([A-ZÄÖÜ][a-zäöüß]+)")

    /** Wörter, die kein Name sind (großgeschriebene Nomen nach „ich bin …“, Satzanfänge vor einem Komma usw.). */
    private val NOT_NAMES = setOf(
        "Meinung", "Ansicht", "Auffassung", "Überzeugung", "Pflegekraft", "Leitung", "Teamleitung", "Leiterin", "Leiter",
        "Mitglied", "Kassenwart", "Vorsitzende", "Vorsitzender", "Sozialarbeiterin", "Sozialarbeiter",
        "Ärztin", "Arzt", "Praktikantin", "Praktikant", "Ich", "Wir", "Sie", "Die", "Der", "Das", "Und",
        "Also", "Ja", "Nein", "Gut", "Danke", "Okay", "Hallo", "Morgen", "Tag", "Abend",
        "Neue", "Neuer", "Erste", "Erster", "Letzte", "Letzter", "Einzige", "Vertretung", "Ansprechpartnerin",
        "Ansprechpartner", "Kollegin", "Kollege", "Kollegen", "Chef", "Chefin", "Protokollantin", "Protokollant",
        "Genau", "Richtig", "Super", "Prima", "Klar", "Stimmt", "Moment", "Ach", "Achso", "Na", "Naja", "Tja", "Leute",
        "Alle", "Frage", "Schön", "Toll", "Sorry", "Entschuldigung", "Bitte", "Übrigens", "Dann", "Aber", "Oder",
        "Sonst", "Doch", "Eben", "Wobei", "Vielleicht", "Natürlich", "Sicher", "Perfekt", "Wunderbar", "Gerne",
        "Herzlich", "Willkommen", "Liebe", "Lieber", "Punkt", "Thema", "Erstens", "Zweitens", "Drittens", "Kurz",
        "Ehrlich", "Wirklich", "Insgesamt", "Zusammengefasst", "Jedenfalls", "Trotzdem", "Allerdings", "Außerdem",
        "Hm", "Äh", "Ähm", "Ok", "Oh", "Mensch", "Gott", "Hey", "Tschüss", "Station", "Team", "Gruppe",
        "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag", "Wochenende", "Urlaub",
        "Vormittag", "Nachmittag", "Mittag", "Heute", "Morgens", "Abends", "Hier", "Dort", "Da", "Noch", "Jetzt",
        "Kinder", "Freunde", "Mädels", "Jungs", "Zusammen", "Damen", "Herren", "Ihr", "Du", "Mama", "Papa", "Schatz",
    )
    private val NOUN_END = listOf("ung", "heit", "keit", "schaft", "ion", "tät", "nis", "ismus", "kraft", "leitung", "dienst")

    /** Wort kann ein Name sein (kein bekanntes Nomen/Füllwort, keine typische Nomen-Endung). */
    private fun plausible(w: String) = w !in NOT_NAMES && NOUN_END.none { w.lowercase().endsWith(it) }

    fun guess(segments: List<Segment>, participants: List<String> = emptyList()): Map<Int, String> {
        val known = participants.filter { surname(it).isNotEmpty() }.associateBy { surname(it) }
        val score = LinkedHashMap<Int, LinkedHashMap<String, Int>>()
        val sayers = LinkedHashMap<String, MutableSet<Int>>()   // wer welchen Namen ausspricht
        val titles = HashMap<String, String>()
        val fullNames = HashMap<String, String>()   // „Anna Becker“ aus einer Selbstvorstellung
        fun vote(spk: Int, raw: String, w: Int) {
            val key0 = surname(raw)
            if (key0.isEmpty() || key0 in NOT_NAMES) return
            val key = snap(key0, known)
            score.getOrPut(spk) { LinkedHashMap() }.merge(key, w, Int::plus)
        }
        fun say(key: String, spk: Int) { sayers.getOrPut(snap(key, known)) { mutableSetOf() } += spk }
        fun nextOther(i: Int, spk: Int) = segments.drop(i + 1).firstOrNull { it.speakerId != spk }
        fun prevOther(i: Int, spk: Int) = segments.take(i).lastOrNull { it.speakerId != spk }

        // Vornamen als Anrede nur, wenn das Wort nie kleingeschrieben vorkommt und mind. zweimal als Anrede fällt
        val lowerWords = segments.flatMap { s -> WORD.findAll(s.text).map { it.value }.filter { it[0].isLowerCase() }.toList() }.toSet() +
            segments.flatMap { s -> ARTIKEL.findAll(s.text).map { it.groupValues[1].lowercase() }.toList() }
        fun firstOk(w: String) = plausible(w) && w.lowercase() !in lowerWords
        val firstToFull = HashMap<String, String>()   // „Anna“ → „Becker“ aus „Ich bin Anna Becker“
        for (s in segments) {
            val names = INTRO_STRONG.findAll(s.text).map { it.groupValues[1] } + INTRO_BIN.findAll(s.text).map { it.groupValues[2] }
            for (name in names) {
                val parts = name.split(Regex("\\s+"))
                if (parts.size == 2 && parts.all { plausible(it) }) firstToFull.putIfAbsent(parts[0], parts[1])
            }
        }
        val vocCount = HashMap<String, Int>()
        for (s in segments) {
            val t = THANKS.find(s.text)
            val names = listOfNotNull(VOC_START.find(s.text)?.groupValues?.get(1), VOC_END.find(s.text)?.groupValues?.get(1)) +
                listOfNotNull(t?.takeIf { it.groupValues[1].isEmpty() }?.groupValues?.get(2))
            for (w in names) if (firstOk(w) && w !in known) vocCount.merge(w, 1, Int::plus)
        }
        /** Vorname → Schlüssel: Nachname aus einer Vorstellung mit vollem Namen, sonst der Vorname selbst. */
        fun firstKey(w: String) = firstToFull[w] ?: w

        for ((i, s) in segments.withIndex()) {
            val text = initials(s.text, known); val spk = s.speakerId
            INTRO_STRONG.findAll(text).forEach { m ->
                vote(spk, m.groupValues[1], 3)
                if (' ' in m.groupValues[1]) fullNames[surname(m.groupValues[1])] = m.groupValues[1]
            }
            INTRO_BIN.findAll(text).forEach { m ->
                val name = m.groupValues[2]; val title = m.groupValues[1].ifEmpty { null }
                val parts = name.split(Regex("\\s+"))
                // „Ich bin Becker“ nur mit Titel, mit Vor- und Nachnamen oder wenn der Name auf der Teilnehmerliste steht
                if (title != null || surname(name) in known || (parts.size == 2 && parts.all { firstOk(it) })) {
                    vote(spk, name, 3)
                    if (title != null) titles[surname(name)] = title
                    if (' ' in name) fullNames[surname(name)] = name
                }
            }
            INTRO_ARTIKEL.findAll(text).forEach { m ->   // „Ich bin die Anna“
                if (firstOk(m.groupValues[1])) vote(spk, firstKey(m.groupValues[1]), 3)
            }
            val titled = TITLED.findAll(text).toList()
            for ((j, m) in titled.withIndex()) {
                val key = surname(m.groupValues[2])
                titles.putIfAbsent(key, m.groupValues[1])
                // Selbstvorstellung mit Titel nicht als Anrede werten
                val before = text.substring(0, m.range.first).lowercase()
                if (before.endsWith("ich bin ") || before.endsWith("hier spricht ") || before.endsWith("name ist ")) continue
                say(key, spk)
                if (m.groupValues[1] == "Herrn") continue   // „Antrag von Herrn Engel, dass …“: Herrn ist nie eine Anrede
                val sentence = before.split(Regex("[.?!]")).last()   // nur der eigene Satz („Danke, Frau X. Herr Y, …“)
                if ((m.range.first >= 3 && "dank" in sentence || m.range.first < 3 && isReply(text) && i > 0) && isVocative(text, m.range)) {
                    // „Danke, Frau X“ zählt schon unten (nicht doppelt)
                    if (THANKS.find(text)?.groups?.get(2)?.range?.first == m.groups[2]!!.range.first) continue
                    // „Danke für die Übergabe, Frau Peters.“ / „Frau Albers, ich habe …“ → die vorige andere Stimme
                    prevOther(i, spk)?.let { vote(it.speakerId, key, 1) }
                    continue
                }
                // Anrede: die nächste andere Stimme antwortet, außer in einem späteren Satz wird noch jemand genannt
                // („Frau Sommer, Sie schreiben die Mail. Herr Vogt können Sie …“)
                val endAt = Regex("[.?!]").find(text, m.range.last + 1)?.range?.first ?: text.length
                val later = titled.drop(j + 1).any { it.range.first > endAt }
                val next = if (later) null else nextOther(i, spk)
                // nur echte Anrede (Komma/Fragezeichen danach): „Frau Schmidt beantragt …“ spricht über sie, nicht mit ihr
                // spricht danach erst dieselbe Stimme weiter, ist die Antwort unsicher (oft falsch zugeordneter Beitrag
                // der angesprochenen Person bei der Moderation): keine Stimme
                val ownNext = i + 1 < segments.size && segments[i + 1].speakerId == spk
                if (next != null && isVocative(text, m.range)) { if (!ownNext) vote(next.speakerId, key, 1) }
                // Anrede am Ende, danach spricht niemand mehr („…, (D)anke für die Übergabe, Frau Peters.“): vorige Stimme
                else if (next == null && !later && m.range.first >= 3 && isVocative(text, m.range))
                    prevOther(i, spk)?.let { vote(it.speakerId, key, 1) }
            }
            // „Danke, Frau Schmidt“ am Anfang → bezieht sich auf die vorige andere Stimme
            THANKS.find(text)?.let { m ->
                var key = surname(m.groupValues[2])
                val ok: Boolean
                if (m.groupValues[1].isEmpty() && key !in known && (vocCount[key] ?: 0) >= 2) {
                    key = firstKey(key)   // „Danke, Anna.“
                    ok = true
                } else ok = m.groupValues[1].isNotEmpty() || key in known
                say(key, spk)
                val prev = prevOther(i, spk)
                if (prev != null && ok) vote(prev.speakerId, key, 1)
            }
            // Namen von der Teilnehmerliste ohne Titel als Anrede am Satzanfang/-ende
            for (key in known.keys) {
                val k = Regex.escape(key)
                // wer einen Namen der Liste nennt (ohne sich damit vorzustellen), ist nicht diese Person
                val nAll = Regex("$B$k(?![$L])").findAll(text).count()
                val nSelf = Regex("(?:$SELBST)\\s+(?:(?:Frau|Herr|Dr\\.)\\s+)*(?:[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?\\s+)?$k(?![$L])|$B$k\\s+hier(?![$L])")
                    .findAll(text).count()
                if (nAll > nSelf) say(key, spk)
                if (Regex("(^[^$L]*$k,|,\\s*$k\\s*[?!.]?\\s*$|$OHNE_TITEL$B$k,\\s*$FRAGE)").containsMatchIn(text)) {
                    say(key, spk)
                    nextOther(i, spk)?.let { vote(it.speakerId, key, 1) }
                }
            }
            // Vorname als Anrede (ohne Teilnehmerliste)
            for (rx in listOf(VOC_START, VOC_END)) {
                val m = rx.find(text) ?: continue
                if ((vocCount[m.groupValues[1]] ?: 0) >= 2) {
                    val key = firstKey(m.groupValues[1])
                    say(key, spk)
                    nextOther(i, spk)?.let { vote(it.speakerId, key, 1) }
                }
            }
        }
        // Wer einen Namen anspricht, ist nicht diese Person
        for ((key, spks) in sayers) for (spk in spks) score[spk]?.remove(key)

        fun display(key: String): String {
            known[key]?.let { return it }
            fullNames[key]?.let { return it }
            val t = titles[key]?.removeSuffix("n") ?: return key
            return "${if (t == "Doktor") "Dr." else t} $key"
        }
        // Eindeutig vergeben: höchste Punktzahl zuerst, klarer Abstand zum Zweitbesten. Ein einzelner Hinweis reicht,
        // wenn kein anderer Sprecher denselben Namen als Hinweis hat (Vergleichsaufnahmen: 4 Namen richtig, keiner falsch;
        // mit „mind. 2 Hinweise“ nur einer). Umstrittene Namen brauchen mind. 2 Punkte.
        // Mehrere Runden: ist ein Name vergeben, zählen seine Hinweise bei den übrigen Stimmen nicht mehr
        // („Frau Sommer, Sie schreiben …“ traf eine verhörte Anrede an Herrn Vogt; Frau Sommer ist schon klar).
        val out = LinkedHashMap<Int, String>()
        val used = mutableSetOf<String>()
        while (true) {
            val rest = score.filterKeys { it !in out }.mapValues { (_, m) -> m.filterKeys { it !in used } }
            val holders = HashMap<String, Int>()
            for (m in rest.values) for (k in m.keys) holders.merge(k, 1, Int::plus)
            val candidates = rest.flatMap { (spk, m) ->
                val sorted = m.entries.sortedByDescending { it.value }
                val best = sorted.firstOrNull() ?: return@flatMap emptyList()
                val second = sorted.getOrNull(1)?.value ?: 0
                if (best.value >= (if (holders[best.key] == 1) 1 else 2) && best.value >= 2 * second) listOf(Triple(spk, best.key, best.value)) else emptyList()
            }.sortedWith(compareBy({ -it.third }, { it.first }))
            var added = false
            for ((spk, key, _) in candidates) {
                if (spk in out || key in used) continue
                out[spk] = display(key)
                used += key
                added = true
            }
            if (!added) {
                // Gleichstand auflösen: genau eine Stimme hat den umstrittenen Namen als einzigen Hinweis, alle anderen
                // mit diesem Namen haben einen ebenso starken anderen (wie sprechernamen.py)
                for (k in holders.keys.sorted()) {
                    if ((holders[k] ?: 0) < 2) continue
                    val own = rest.filter { (_, m) -> m.keys == setOf(k) }.keys.toList()
                    val others = rest.values.filter { k in it && it.keys != setOf(k) }
                    if (own.size == 1 && others.size == (holders[k] ?: 0) - 1 &&
                        others.all { m -> m.any { (x, v) -> x != k && v >= m.getValue(k) } }) {
                        out[own[0]] = display(k)
                        used += k
                        added = true
                        break
                    }
                }
            }
            if (!added) break
        }
        // Teilnehmerliste: bleibt genau eine Person und genau eine Stimme übrig (oft die Moderation, die alle anderen
        // anspricht), gehören sie zusammen, außer diese Stimme hat den Namen selbst ausgesprochen
        val restNames = known.keys.filter { it !in used }.toMutableList()
        // eine Stimme mit verhörtem Namen außerhalb der Liste („Frau Rührig“) belegt den einzigen offenen Platz mit
        // gleichem Titel („Frau Ulrich“): übrig bleibt die Moderation („Herr Richter“)
        for (k in used.sorted()) {
            val t = (titles[k] ?: "").removeSuffix("n")
            val same = restNames.filter { known.getValue(it).trim().split(Regex("\\s+"))[0].removeSuffix("n") == t }
            if (k !in known && (t == "Frau" || t == "Herr") && same.size == 1) {
                restNames.remove(same[0])
                // die Liste sagt, wer da ist: die Stimme heißt dann so wie dieser Platz
                val shown = display(k)
                for (s in out.keys.toList()) if (out[s] == shown) out[s] = known.getValue(same[0])
            }
        }
        val restSpk = segments.map { it.speakerId }.toSet().minus(out.keys).sorted()
        if (known.size >= 2 && out.isNotEmpty() && restNames.size == 1 && restSpk.size == 1 &&
            restSpk[0] !in (sayers[restNames[0]] ?: emptySet<Int>())) {
            out[restSpk[0]] = known.getValue(restNames[0])
        } else if (known.size >= 2 && restSpk.size == 2 && restNames.size == 2) {
            val (a, b) = restNames
            // genau zwei Stimmen und zwei Personen auf der Liste, keine benannt: wer den einen Namen nennt
            // („Danke für die Übergabe, (Frau) Peters“), ist die andere Person
            // verhörte Anrede in Kleinschrift („Frau übrig.“ für Frau Ulrich) zählt für den einzigen offenen Platz mit
            // diesem Titel: wer sie ausspricht, ist nicht diese Person (wie sprechernamen.py)
            val ext = restNames.associateWith { (sayers[it] ?: emptySet<Int>()).toMutableSet() }
            for (g in segments) for (m in VERHOERT.findAll(g.text)) {
                val same = restNames.filter { known.getValue(it).split(" ")[0].removeSuffix("n") == m.groupValues[1] }
                if (same.size == 1 && m.groupValues[2] !in KEIN_NAME) ext.getValue(same[0]).add(g.speakerId)
            }
            for ((x, y) in listOf(a to b, b to a)) {
                val sx = ext.getValue(x).intersect(restSpk.toSet())
                val sy = ext.getValue(y).intersect(restSpk.toSet())
                if (sx.size == 1 && sy.intersect(sx).isEmpty() && (sy - sx).isEmpty()) {
                    val s1 = sx.first()
                    val s2 = restSpk.first { it != s1 }
                    out[s1] = known.getValue(y); out[s2] = known.getValue(x)
                    break
                }
            }
        }
        return out
    }

    /** „… Zimmer zwei. Kraus, wie ist der Stand?“: bekannter Name ohne Titel mitten im Beitrag vor einer Frage/Bitte. */
    private const val SELBST = "[Ii]ch bin|[Hh]ier spricht|[Nn]ame ist|[Ii]ch heiße"
    private const val OHNE_TITEL = "(?<!Frau )(?<!Herr )(?<!Herrn )(?<!Dr\\. )"
    private const val FRAGE = "(?:wie|was|wann|wer|wo|können|könnten|würden|haben|hast|sind|bist|bitte|machen|übernehmen)(?![$L])"
    private val ICH = Regex("$B(?:ich|wir)(?![$L])")
    private val AN_JEMAND = Regex("$B(?:[Bb]itte|Sie|du|dir|dich|euch|ihr|Ihr)(?![$L])")

    /** Beitrag ist eine Antwort/Feststellung in der Ich-Form (keine Frage, keine Bitte, niemand mit Sie/du angesprochen):
     *  „Frau Albers, ich habe zwei Angebote eingeholt.“ richtet sich an die vorige Stimme. */
    private fun isReply(text: String) = '?' !in text && !AN_JEMAND.containsMatchIn(text) && ICH.containsMatchIn(text)

    /** Verhörter Name auf die Teilnehmerliste bringen („Zelig“ → „Celik“, „Tini“/„Team“ → „Thiel“): klanglich
     *  nächster Name oder eindeutig gleicher bzw. um einen Laut abweichender Kölner Code. */
    private fun snap(key: String, known: Map<String, String>): String {
        if (known.isEmpty() || key in known) return key
        NameCanon.closest(key, known.keys.toList())?.let { return it }
        val code = Vocabulary.colognePhonetic(key)
        val cands = known.keys.filter { k ->
            val ck = Vocabulary.colognePhonetic(k)
            code.isNotEmpty() && (ck == code || (code.length >= 2 && ck.take(1) == code.take(1) && Vocabulary.levenshtein(ck, code) <= 1))
        }
        return if (cands.size == 1) cands[0] else key
    }

    /** Name steht als Anrede: direkt gefolgt von Komma/Fragezeichen oder am Ende des Beitrags. */
    private fun isVocative(text: String, range: IntRange): Boolean {
        val after = text.substring(range.last + 1).trimStart()
        return after.isEmpty() || after.first() in ",?!" || after.startsWith(".") && after.length <= 1
    }

    /** „Frau Dr. Anna Becker“ → „Becker“ (Schlüssel zum Vergleichen). */
    internal fun surname(name: String): String =
        name.split(' ', ' ').map { it.trim().trimEnd('.', ',') }
            .filterNot { it.isEmpty() || it.lowercase() in setOf("frau", "herr", "herrn", "dr", "prof", "doktor") }
            .lastOrNull().orEmpty()
}
