package de.protokollki.engine

/**
 * Namen einheitlich schreiben, auch ohne Teilnehmerliste (wortgleich mit pc/pkpc/namen.py, geprüft über
 * app/src/test/resources/namen_paritaet.json).
 *
 * Die Spracherkennung schreibt denselben Namen oft verschieden („Frau Haller“ … „Frau Maller“). Drei Schritte:
 * 1. Gelernte Namen ([learned]: frühere Besprechungen, Ordner für Personen, Stimmprofile, Schreibweisen-Liste)
 *    ersetzen nur einen genau gleich klingenden Namen nach „Frau/Herr“ und sind Vorbild bei mehreren
 *    Schreibweisen. Zusätzlich prüft das Paket „Fachbegriffe genauer“ sie akustisch nach.
 * 2. Schreibweisen im Gespräch ([unify]): Namen nach „Frau/Herr“ und aus Vorstellungen werden gezählt, ähnlich
 *    klingende Varianten auf die häufigste oder eine bekannte Schreibweise gebracht. Verschiedene Anrede
 *    (Frau/Herr) oder gleich häufige Schreibweisen bleiben getrennt (zwei Personen oder unentscheidbar).
 * 3. Protokoll ([fixNameText], [fixOwner]): ein Name nach „Frau/Herr“, der im Transkript nicht vorkommt, wird auf
 *    den klanglich nächsten Namen des Gesprächs gebracht; ein erfundener Zuständiger wird „offen“.
 */
object NameCanon {
    private const val L = "\\p{L}"
    val ADDRESS = Regex("(?<![$L])(Frau|Herrn?)\\s+(?:(?:Dr\\.|Doktor|Prof\\.|Professor)\\s+)?" +
        "([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)(?![$L])")
    private val INTRO = Regex("(?<![$L])(?:[Ii]ch bin|[Ii]ch heiße|[Mm]ein Name ist|[Hh]ier ist|[Hh]ier spricht)\\s+" +
        "(?:(?:die|der)\\s+)?(?:(Frau|Herr)\\s+)?([A-ZÄÖÜ][a-zäöüß]+)(?:\\s+([A-ZÄÖÜ][a-zäöüß]+))?(?![$L])")
    private val NOT_NAMES = setOf(
        "doktor", "professor", "kollegin", "kollege", "kollegen", "vorsitzende", "vorsitzender", "bürgermeister",
        "bürgermeisterin", "pfarrer", "pfarrerin", "direktor", "direktorin", "präsident", "präsidentin", "minister",
        "ministerin", "rechtsanwalt", "rechtsanwältin", "anwalt", "anwältin", "nachbar", "nachbarin", "kommissar",
        "oberarzt", "oberärztin", "chefarzt", "chefärztin", "geschäftsführer", "geschäftsführerin", "ober",
        "und", "oder", "bitte", "danke", "sie", "ihr", "ihre", "mit", "von", "aus", "die", "der", "das", "den",
        "person", "sprecher", "sprecherin", "teilnehmer", "teilnehmerin",
    )
    /** Verbreitete Nachnamen (normiert): entscheiden bei gleich häufigen Schreibweisen und werden nie überstimmt. */
    internal val COMMON = setOf(
        "müller", "schmidt", "schneider", "fischer", "weber", "meyer", "wagner", "becker", "schulz", "hoffmann",
        "schäfer", "koch", "bauer", "richter", "klein", "wolf", "schröder", "neumann", "schwarz", "zimmermann",
        "braun", "krüger", "hofmann", "hartmann", "lange", "schmitt", "werner", "schmitz", "krause", "meier",
        "lehmann", "schmid", "schulze", "maier", "köhler", "herrmann", "könig", "walter", "mayer", "huber", "kaiser",
        "fuchs", "peters", "lang", "scholz", "möller", "weiss", "jung", "hahn", "schubert", "vogel", "friedrich",
        "keller", "günther", "frank", "berger", "winkler", "roth", "beck", "lorenz", "baumann", "franke", "albrecht",
        "schuster", "simon", "ludwig", "böhm", "winter", "kraus", "martin", "schumacher", "krämer", "vogt", "stein",
        "jäger", "otto", "sommer", "gross", "seidel", "heinrich", "brandt", "haas", "schreiber", "graf", "schulte",
        "dietrich", "ziegler", "kuhn", "kühn", "pohl", "engel", "horn", "busch", "bergmann", "thomas", "voigt",
        "sauer", "arnold", "wolff", "pfeiffer", "lindner", "bauer", "ernst", "kaya", "yilmaz", "demir", "şahin",
        "sahin", "çelik", "celik", "yildiz", "yıldız", "öztürk", "ozturk", "aydin", "aydın", "özdemir", "ozdemir",
        "arslan", "doğan", "dogan", "kılıç", "kilic", "nowak", "kowalski", "wiśniewski", "wisniewski", "lewandowski",
        "kaminski", "kamiński", "jankowski", "petrović", "petrovic", "popović", "popovic", "jovanović", "jovanovic",
        "ivanov", "schwab", "peter", "hesse", "kremer",
        "nolte", "brinkmann", "böttcher", "kruse", "gerlach", "hansen",
        "petersen", "jensen", "nielsen", "fiedler", "marx", "funk", "dittrich", "mertens", "kern", "heinz", "heinze",
        "stephan", "busch", "hübner", "kunz", "kunze", "riedel", "behrens", "stahl", "hein", "michel", "bock",
        "ebert", "krug", "martens", "wendt", "seifert", "götz", "kirchner", "sander", "frey", "ritter", "wenzel",
        "schultz", "wegner", "naumann", "schröter", "kayser", "schaefer", "schäffer", "krauss",
        "paul", "lenz", "herzog", "heller", "beyer", "schütz", "kraft", "schreiner", "hermann",
    )
    private val PLACEHOLDER = Regex("^(offen|alle|team|niemand|unklar|person \\d+|sprecher(in)? \\d+|speaker \\d+|open|all)$",
        RegexOption.IGNORE_CASE)
    private val WORD = Regex("[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?")
    private val OWNER_SPLIT = Regex("\\s*(?:,|;| und | & | / )\\s*")

    private fun norm(s: String) = Vocabulary.norm(s)
    private fun sound(s: String) = Vocabulary.sound(s)
    private fun lev(a: String, b: String) = Vocabulary.levenshtein(a, b)

    private fun ok(name: String): Boolean {
        val n = norm(name)
        return n.length >= 3 && n !in NOT_NAMES && n !in Vocabulary.PROTECTED
    }

    /** (Anrede "F"/"H"/"", Nachname) je Nennung: nach „Frau/Herr“ und aus Vorstellungen, in Textreihenfolge. */
    fun mentions(text: String): List<Pair<String, String>> {
        val out = mutableListOf<Triple<String, String, Int>>()
        for (m in ADDRESS.findAll(text)) {
            val g = m.groups[2]!!
            if (ok(g.value)) out += Triple(if (m.groupValues[1] == "Frau") "F" else "H", g.value, g.range.first)
        }
        val taken = out.map { it.third }.toSet()
        for (m in INTRO.findAll(text)) {
            val g = m.groups[3] ?: m.groups[2]!!
            if (g.range.first in taken || !ok(g.value)) continue
            val title = m.groupValues[1]
            out += Triple(if (title == "Frau") "F" else if (title == "Herr") "H" else "", g.value, g.range.first)
        }
        return out.sortedBy { it.third }.map { it.first to it.second }
    }

    /** Zwei Schreibweisen desselben Namens? Gleicher Klang oder 1 Laut Unterschied ab 5 Lauten, 2 ab 8. */
    fun similar(a: String, b: String): Boolean {
        if (norm(a) == norm(b)) return false
        val sa = sound(a)
        val sb = sound(b)
        if (sa == sb) return true
        val n = maxOf(sa.length, sb.length)
        if (kotlin.math.abs(sa.length - sb.length) > 2) return false
        val d = lev(sa, sb)
        if ((d == 1 && n >= 5) || (d == 2 && n >= 8)) return true
        // zwei Laute ab 5 nur bei gleichem Anlaut und gleicher Kölner Phonetik („Barand“/„Brandt“, nicht „Sommer“/„Sauer“)
        return d == 2 && n >= 5 && sa[0] == sb[0] && Vocabulary.colognePhonetic(a) == Vocabulary.colognePhonetic(b)
    }

    /** Nachname aus „Frau Dr. Anna Becker“, „Becker, Anna“, „Herr Wagner (Leitung)“; "" wenn keiner. */
    fun surname(entry: String): String {
        var e = entry.replace(Regex("\\(.*?\\)"), " ").trim()
        if (',' in e) e = e.substringBefore(',')
        val words = WORD.findAll(e).map { it.value }.filter { norm(it) !in setOf("frau", "herr", "herrn", "dr", "prof") }.toList()
        val last = words.lastOrNull() ?: return ""
        return if (ok(last) && !PLACEHOLDER.matches(e.trim())) last else ""
    }

    /** Gelernte Nachnamen (eindeutig, zuerst genannt = Vorrang) aus beliebigen Einträgen. */
    fun learned(entries: List<String>, limit: Int = 400): List<String> {
        val out = mutableListOf<String>()
        val seen = HashSet<String>()
        for (e in entries) {
            val s = surname(e)
            if (s.isNotEmpty() && seen.add(norm(s))) {
                out += s
                if (out.size >= limit) break
            }
        }
        return out
    }

    /** Schreibweise → einheitliche Schreibweise für die Namen im Gespräch; [known] = Teilnehmende und gelernte Namen. */
    fun canonMap(texts: List<String>, known: List<String> = emptyList()): Map<String, String> {
        val knownByNorm = LinkedHashMap<String, String>()
        for (k in known) if (ok(k)) knownByNorm[norm(k)] = k
        val knownBySound = LinkedHashMap<String, MutableList<String>>()
        for (k in knownByNorm.values) knownBySound.getOrPut(sound(k)) { mutableListOf() } += k
        val count = HashMap<String, Int>()
        val titles = HashMap<String, MutableSet<String>>()
        val order = mutableListOf<String>()
        for (t in texts) for ((title, name) in mentions(t)) {
            if (name !in count) order += name
            count[name] = (count[name] ?: 0) + 1
            if (title.isNotEmpty()) titles.getOrPut(name) { mutableSetOf() } += title
        }
        // Genitiv („Herrn Wageners Auto“) zählt zum Namen ohne -s
        for (name in order.toList()) {
            if (name.endsWith("s") && name.dropLast(1).lastOrNull() !in setOf('s', 'ß', 'z', 'x') && name.dropLast(1) in count) {
                val stem = name.dropLast(1)
                count[stem] = count.getValue(stem) + (count.remove(name) ?: 0)
                titles.remove(name)?.let { titles.getOrPut(stem) { mutableSetOf() } += it }
                order.remove(name)
            }
        }
        val out = LinkedHashMap<String, String>()
        for (name in order) {
            if (norm(name) in knownByNorm) {
                val k = knownByNorm.getValue(norm(name))
                if (k != name) out[name] = k      // „Krauss“ → bekannte Schreibweise „Krauß“
                continue
            }
            val same = knownBySound[sound(name)].orEmpty()
            if (same.size == 1) out[name] = same[0]
        }
        val names = order.filter { it !in out }
        val weight = compareBy<String>({ if (norm(it) in knownByNorm) 1 else 0 }, { count[it] ?: 0 },
            { if (norm(it) in COMMON) 1 else 0 }, { -order.indexOf(it) })
        for (v in names.sortedWith(weight)) {
            val cands = names.filter { c ->
                c != v && c !in out && similar(c, v) &&
                    !(titles[c] != null && titles[v] != null && titles[c]!!.intersect(titles[v]!!).isEmpty())
            }
            if (cands.isEmpty()) continue
            var best = cands[0]
            for (c in cands) if (weight.compare(c, best) > 0) best = c
            val vKnown = norm(v) in knownByNorm
            val bKnown = norm(best) in knownByNorm
            if (vKnown) continue
            val cb = count[best] ?: 0
            val cv = count[v] ?: 0
            // deutlich seltener (mind. halb so oft); gleich häufig nur zu einem verbreiteten Nachnamen
            // („Barand“ → „Brandt“); ein verbreiteter Nachname bleibt stehen (Meier/Meyer: nur bekannte Namen)
            val more = cb >= 2 * cv || (cb == cv && norm(best) in COMMON && norm(v) !in COMMON)
            if (!bKnown && (norm(v) in COMMON || !(more && cv <= 2))) continue
            out[v] = best
        }
        for (k in out.keys.toList()) {
            val seen = mutableSetOf(k)
            while (out[k] in out && out[k] !in seen) {
                seen += out[k]!!
                out[k] = out[out[k]]!!
            }
        }
        return out.filter { (k, v) -> k != v }
    }

    /** Ersetzt jede Schreibweise aus [mapping] als ganzes Wort (auch mit Genitiv-s). */
    fun apply(text: String, mapping: Map<String, String>): String {
        if (mapping.isEmpty() || text.isEmpty()) return text
        val alt = mapping.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        return Regex("(?<![$L])($alt)(s?)(?![$L])").replace(text) { m ->
            val k = m.groupValues[1]
            val s = m.groupValues[2]
            if (s.isNotEmpty() && k.endsWith("s")) m.value else mapping.getValue(k) + s
        }
    }

    /** Redebeiträge mit einheitlich geschriebenen Namen und die angewandte Zuordnung. */
    fun unify(texts: List<String>, known: List<String> = emptyList()): Pair<List<String>, Map<String, String>> {
        val mapping = canonMap(texts, known)
        return texts.map { apply(it, mapping) } to mapping
    }

    /** Namen, die im Gespräch genannt werden, dazu die Nachnamen aus [extra] (Teilnehmende, Sprecher). */
    fun transcriptNames(texts: List<String>, extra: List<String> = emptyList()): List<String> {
        val out = mutableListOf<String>()
        for (t in texts) for ((_, n) in mentions(t)) if (n !in out) out += n
        for (e in extra) {
            val s = surname(e)
            if (s.isNotEmpty() && s !in out) out += s
        }
        return out
    }

    internal fun closest(name: String, names: List<String>): String? {
        val h = sound(name)
        val scored = names.map { lev(h, sound(it)) to it }.sortedBy { it.first }
        val (d, best) = scored.firstOrNull() ?: return null
        if (d == 0) return best
        val second = scored.getOrNull(1)?.first ?: (1 shl 30)
        return if (d <= 2 && d.toDouble() / maxOf(h.length, sound(best).length) <= 0.35 && second > d) best else null
    }

    private fun present(name: String, transcriptLow: String): Boolean =
        Regex("(?<![$L])" + Regex.escape(name.lowercase())).containsMatchIn(transcriptLow)

    /** Protokolltext: „Frau/Herr X“ mit X nicht im Transkript → klanglich nächster Name aus [names]. */
    fun fixNameText(text: String, names: List<String>, transcriptLow: String): String {
        if (text.isEmpty() || names.isEmpty()) return text
        return ADDRESS.replace(text) { m ->
            val g = m.groups[2]!!
            val x = g.value
            if (!ok(x) || present(x, transcriptLow)) return@replace m.value
            val best = closest(x, names) ?: return@replace m.value
            m.value.substring(0, g.range.first - m.range.first) + best
        }
    }

    /**
     * Zuständige(r): Platzhalter, Sprechernamen, Rollen und im Transkript vorkommende Namen bleiben; ein
     * verschriebener Name mit Anrede wird auf den klanglich nächsten Namen gebracht, ein erfundener weggelassen
     * (bleibt niemand: „offen“).
     */
    fun fixOwner(owner: String, names: List<String>, transcriptLow: String, speakers: List<String> = emptyList()): String {
        val o = owner.trim()
        if (o.isEmpty() || PLACEHOLDER.matches(o)) return owner
        if (speakers.any { o.equals(it.trim(), ignoreCase = true) }) return owner
        val parts = o.split(OWNER_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }
        val fixed = mutableListOf<String>()
        for (p in parts) {
            if (PLACEHOLDER.matches(p) || speakers.any { p.equals(it.trim(), ignoreCase = true) }) { fixed += p; continue }
            val last = if (ADDRESS.matches(p)) surname(p) else ""
            if (last.isEmpty() || present(last, transcriptLow)) { fixed += p; continue }
            val best = closest(last, names) ?: continue
            val at = p.lastIndexOf(last)
            fixed += p.substring(0, at) + best + p.substring(at + last.length)
        }
        if (fixed.isEmpty()) return "offen"
        return if (fixed.size > 1) fixed.joinToString(", ") else fixed[0]
    }
    data class Fixed(val summary: de.protokollki.data.Summary, val tasks: List<de.protokollki.data.TaskItem>,
                     val sensitive: List<String>, val changed: Int)

    /** Protokoll gegen die Namen des Transkripts prüfen (Schritt 3, wie namen.fix_protocol auf dem PC). */
    fun fixProtocol(summary: de.protokollki.data.Summary, tasks: List<de.protokollki.data.TaskItem>, texts: List<String>,
                    extra: List<String> = emptyList(), speakers: List<String> = emptyList(),
                    sensitive: List<String> = emptyList()): Fixed {
        val names = transcriptNames(texts, extra + speakers)
        val low = (texts + extra + speakers).joinToString("\n").lowercase()
        var changed = 0
        fun fx(t: String): String = fixNameText(t, names, low).also { if (it != t) changed++ }
        val topics = summary.topics.map { it.copy(title = fx(it.title), points = it.points.map(::fx)) }
        val sum = summary.copy(overview = fx(summary.overview), topics = topics,
            decisions = summary.decisions.map(::fx), openPoints = summary.openPoints.map(::fx))
        val outTasks = tasks.map { t ->
            val owner = fixOwner(t.owner, names, low, speakers)
            val text = fx(t.text)
            if (owner != t.owner) changed++
            t.copy(owner = owner, text = text)
        }
        val sens = sensitive.map(::fx)
        return Fixed(sum, outTasks, sens, changed)
    }
}
