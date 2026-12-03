package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Weitere Fassungen derselben Besprechung: für Zielgruppen („Leitung“, „Team“, „Angehörige“,
 * „Kostenträger“ …), Kurzfassung, E-Mail-Entwurf, Aktenvermerk, Leichte Sprache, „Meine Aufgaben“
 * und Übersetzung. Grundlage ist das fertige Protokoll samt Transkript (mit Zeilennummern).
 *
 * Strenge Belegpflicht: [ground] entfernt Sätze mit Namen oder Zahlen, die nicht im Material stehen,
 * und verwirft die Fassung, wenn zu wenig übrig bleibt. Für externe Zielgruppen werden die sensiblen
 * Begriffe der Besprechung vorher anonymisiert. „Meine Aufgaben“ entsteht ohne Sprachmodell.
 *
 * Wortgleich mit pc/pkpc/versions.py (Prüfung: VersionsTest gegen versionen_paritaet.json).
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 */
object Versions {
    val KINDS = listOf("rolle", "kurzfassung", "email", "aktenvermerk", "leichte_sprache", "meine_aufgaben", "uebersetzung")

    /** ISO-Code → deutscher Name (Whisper kennt alle, Parakeet v3 die 25 europäischen). */
    val LANGUAGE_NAMES: Map<String, String> = linkedMapOf(
        "de" to "Deutsch", "en" to "Englisch", "fr" to "Französisch", "es" to "Spanisch", "it" to "Italienisch",
        "pt" to "Portugiesisch", "nl" to "Niederländisch", "pl" to "Polnisch", "cs" to "Tschechisch", "sk" to "Slowakisch",
        "sl" to "Slowenisch", "hr" to "Kroatisch", "sr" to "Serbisch", "bs" to "Bosnisch", "bg" to "Bulgarisch",
        "ro" to "Rumänisch", "hu" to "Ungarisch", "el" to "Griechisch", "da" to "Dänisch", "sv" to "Schwedisch",
        "no" to "Norwegisch", "fi" to "Finnisch", "et" to "Estnisch", "lv" to "Lettisch", "lt" to "Litauisch",
        "mt" to "Maltesisch", "ru" to "Russisch", "uk" to "Ukrainisch", "tr" to "Türkisch", "ar" to "Arabisch",
        "fa" to "Persisch", "ku" to "Kurdisch", "sq" to "Albanisch", "zh" to "Chinesisch", "ja" to "Japanisch",
        "ko" to "Koreanisch", "vi" to "Vietnamesisch", "hi" to "Hindi", "ur" to "Urdu", "he" to "Hebräisch",
    )

    const val SYSTEM = "Du bist eine sorgfältige Redakteurin für Besprechungsprotokolle. Du schreibst ausschließlich auf " +
        "Grundlage des gegebenen Protokolls und Transkripts. Du erfindest keine Namen, Zahlen, Termine oder " +
        "Tatsachen. Was nicht im Material steht, lässt du weg."

    const val GROUND_RULE = "Wichtig: Verwende nur Namen, Zahlen, Termine und Tatsachen, die im Material stehen. Erfinde nichts " +
        "dazu. Keine Zeilennummern in eckigen Klammern. Gib nur den fertigen Text aus, ohne Vorbemerkung."

    const val EXTERNAL_RULE = "Datenschutz: Die Zielgruppe ist extern. Nenne keine Namen, Diagnosen oder sonstigen Angaben " +
        "anderer Klienten, Patienten oder Bewohner. Mit [anonym] gekennzeichnete Stellen bleiben anonym und " +
        "werden nicht erraten. Keine internen Personalangelegenheiten."

    const val ANON = "[anonym]"

    val PROMPTS: Map<String, String> = mapOf(
        "rolle" to """Schreibe eine Fassung dieser Besprechung für folgende Zielgruppe: %s.
- Wähle aus, was für diese Zielgruppe wichtig ist, und lass weg, was sie nicht betrifft.
- Passe Ton und Fachsprache an die Zielgruppe an.
- Aufbau: ein kurzer Einleitungssatz, dann Abschnitte mit "## " als Überschrift und Stichpunkten mit "- ".
- Höchstens 250 Wörter.""",
        "kurzfassung" to """Fasse die Besprechung in genau 5 Sätzen zusammen: Anlass, wichtigste Ergebnisse, Beschlüsse, wichtigste Aufgaben mit Zuständigen und nächster Schritt.
- Fließtext ohne Überschrift und ohne Aufzählung.""",
        "email" to """Schreibe einen E-Mail-Entwurf an die Teilnehmenden mit den Ergebnissen der Besprechung.
- Erste Zeile: "Betreff: " und der Titel der Besprechung.
- Anrede an alle Teilnehmenden und ein Satz zum Anlass.
- Abschnitt "Beschlüsse:" mit Stichpunkten "- ".
- Abschnitt "Aufgaben:" mit Stichpunkten "- <Aufgabe> – <verantwortlich>, Frist: <Frist>".
- Offene Punkte nur, wenn es welche gibt.
- Kurzer Gruß am Ende ohne Namen.
- Sachlich und freundlich, höchstens 200 Wörter.""",
        "aktenvermerk" to """Schreibe einen förmlichen Aktenvermerk über die Besprechung.
- Erste Zeilen: "Aktenvermerk", "Datum: <Datum der Besprechung>", "Anwesend: <Teilnehmende>", "Betreff: <Titel>".
- Danach sachlicher Fließtext in der dritten Person und im Präteritum (z. B. „Es wurde berichtet, dass …“), nach Themen gegliedert.
- Beschlüsse und vereinbarte Aufgaben mit Zuständigen und Fristen am Ende ausdrücklich festhalten.
- Keine Wertungen und keine Vermutungen.""",
        "leichte_sprache" to """Schreibe eine Fassung der Besprechung in Leichter Sprache.
- Kurze Sätze. Jeder Satz hat nur eine Aussage.
- Einfache und bekannte Wörter. Ein schwieriges Wort oder Fachwort erklärst du direkt im nächsten Satz.
- Kein Passiv, kein Konjunktiv, keine Abkürzungen, keine Fremdwörter ohne Erklärung.
- Sprich die Leserin oder den Leser mit „Sie“ an. Zahlen als Ziffern.
- Jeder Satz steht in einer eigenen Zeile.
- Abschnitte mit "## " als Überschrift: "Worum ging es?", "Was wurde beschlossen?", "Wer macht was bis wann?".""",
    )

    val ROLE_HINTS: Map<String, String> = mapOf(
        "leitung" to "Schwerpunkt: Entscheidungen, Risiken, Ressourcen und Fristen sowie alles, was die Leitung entscheiden oder freigeben muss.",
        "team" to "Schwerpunkt: was sich für die tägliche Arbeit ändert, Absprachen und wer was bis wann erledigt.",
        "angehörige" to "Schwerpunkt: was für die betroffene Person vereinbart wurde und was als Nächstes passiert. Verständlich, ohne Fachsprache, wertschätzend. Keine internen Abläufe.",
        "kostenträger" to "Schwerpunkt: Bedarf, vereinbarte Hilfen und Maßnahmen mit Umfang, Ziele, Zeitraum und nächste Überprüfung. Sachlich und nachprüfbar.",
    )
    private val ROLE_ALIASES = mapOf(
        "leitung" to "leitung", "geschäftsführung" to "leitung", "vorstand" to "leitung", "bereichsleitung" to "leitung",
        "team" to "team", "mitarbeitende" to "team", "kollegium" to "team",
        "angehörige" to "angehörige", "angehoerige" to "angehörige", "familie" to "angehörige", "eltern" to "angehörige",
        "kostenträger" to "kostenträger", "kostentraeger" to "kostenträger",
    )
    /** Zielgruppen außerhalb der Einrichtung: sensible Begriffe anderer Personen werden anonymisiert. */
    val EXTERNAL = setOf("angehörige", "angehoerige", "familie", "eltern", "kostenträger", "kostentraeger", "extern", "externe",
        "klient", "klientin", "klienten", "betreuer", "betreuerin", "jugendamt", "gericht", "krankenkasse")

    val MAX_TOKENS = mapOf("rolle" to 700, "kurzfassung" to 350, "email" to 700, "aktenvermerk" to 900, "leichte_sprache" to 900)

    const val TRANSLATE_SYSTEM = "Du bist ein professioneller Übersetzer für Besprechungsprotokolle. Du übersetzt genau und " +
        "vollständig und fügst nichts hinzu."

    const val TRANSLATE_PROMPT = """Übersetze jede Zeile. Ausgangssprache: %s. Zielsprache: %s.
- Jede Zeile beginnt mit einer Kennung wie "T1.2:". Gib jede Kennung genau einmal und unverändert zurück, danach die Übersetzung, eine Zeile je Kennung.
- Namen von Personen, Orten und Einrichtungen, Zahlen, Datumsangaben und Abkürzungen unverändert übernehmen.
- Nichts hinzufügen, nichts weglassen, keine Erklärungen.

Zeilen:
%s"""

    /** Überschriften der Übersetzung (werden mitübersetzt). */
    val HEADINGS = listOf("H0" to "Protokoll", "H1" to "Zusammenfassung", "H2" to "Besprochene Themen", "H3" to "Beschlüsse",
        "H4" to "Offene Punkte", "H5" to "Aufgaben", "H6" to "Verantwortlich", "H7" to "Frist", "H8" to "offen")

    const val TRANSLATE_BATCH_CHARS = 2500

    data class Request(val kind: String, val role: String = "", val lang: String = "")

    // ------------------------------------------------------------------ Anfragen

    /** settings.versions aus dem Paket: [{kind, role, lang}]; Ungültiges und Doppeltes fällt weg. */
    fun requestsFromJson(items: JSONArray?, meetingLang: String = "de"): List<Request> {
        val out = mutableListOf<Request>()
        val seen = mutableSetOf<Triple<String, String, String>>()
        if (items == null) return out
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            var r = Request(o.optString("kind").trim(), o.optString("role").trim().take(80), o.optString("lang").trim().lowercase())
            if (r.kind !in KINDS) continue
            if ((r.kind == "rolle" || r.kind == "meine_aufgaben") && r.role.isEmpty()) continue
            if (r.kind == "uebersetzung" && (r.lang !in LANGUAGE_NAMES || r.lang == baseLang(meetingLang))) continue
            if (r.lang.isNotEmpty() && r.lang !in LANGUAGE_NAMES) r = r.copy(lang = "")
            val key = versionKey(r.kind, r.role, r.lang.ifEmpty { baseLang(meetingLang) })
            if (seen.add(key)) out += r
        }
        return out
    }

    fun requestToJson(r: Request): JSONObject = JSONObject().put("kind", r.kind).put("role", r.role).put("lang", r.lang)

    fun requestsToJson(rs: List<Request>): JSONArray = JSONArray().also { a -> rs.forEach { a.put(requestToJson(it)) } }

    fun versionKey(kind: String, role: String, lang: String) = Triple(kind, role.trim().lowercase(), lang)

    /** Neue Fassungen ersetzen ältere gleicher Art, Zielgruppe und Sprache. */
    fun merge(existing: List<MeetingVersion>, new: List<MeetingVersion>): List<MeetingVersion> {
        val keys = new.map { versionKey(it.kind, it.role, it.lang) }.toSet()
        return existing.filter { versionKey(it.kind, it.role, it.lang) !in keys } + new
    }

    fun baseLang(lang: String): String = if (lang in LANGUAGE_NAMES) lang else "de"

    fun languageName(code: String): String = LANGUAGE_NAMES[code] ?: code

    /** Bezeichnung für Oberfläche und Export. */
    fun label(v: MeetingVersion): String = when (v.kind) {
        "rolle" -> "Fassung für ${v.role}"
        "kurzfassung" -> "Kurzfassung"
        "email" -> "E-Mail-Entwurf"
        "aktenvermerk" -> "Aktenvermerk"
        "leichte_sprache" -> "Leichte Sprache"
        "meine_aufgaben" -> "Aufgaben von ${v.role}"
        "uebersetzung" -> languageName(v.lang)
        else -> v.kind
    }

    // ------------------------------------------------------------------ Material

    /** „Montag, 23.11.2026“ (wie das Datum im Protokoll-Prompt). */
    fun dateText(epochMs: Long, tz: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("EEEE, dd.MM.yyyy", Locale.GERMANY).apply { timeZone = tz }.format(Date(epochMs))

    fun participants(m: Meeting): List<String> {
        val ids = m.segments.map { it.speakerId }.distinct()
        val names = ids.map { m.speakerName(it) }.ifEmpty { m.speakers.map { it.name } }
        return names.filter { it.isNotBlank() }.distinct()
    }

    private val LETTERS = Regex("\\p{L}+")

    private fun wordsLower(s: String): List<String> = LETTERS.findAll(s.lowercase()).map { it.value }.toList()

    fun isExternal(role: String): Boolean = wordsLower(role).any { it in EXTERNAL }

    fun roleHint(role: String): String? {
        for (w in wordsLower(role)) ROLE_ALIASES[w]?.let { return ROLE_HINTS[it] }
        return null
    }

    /** Sensible Begriffe, die für eine externe Zielgruppe anonymisiert werden (nicht die in der Rolle genannten). */
    fun redactTerms(m: Meeting, role: String): List<String> {
        val roleL = role.lowercase()
        return m.sensitiveTerms.map { it.trim() }.filter { it.length >= 2 && it.lowercase() !in roleL }
            .distinct().sortedWith(compareBy<String>({ -it.length }, { it }))
    }

    fun redact(text: String, terms: List<String>): String {
        var t = text
        for (term in terms) t = Regex(Regex.escape(term), RegexOption.IGNORE_CASE).replace(t, Regex.escapeReplacement(ANON))
        return t
    }

    private fun ref(r: Int) = if (r >= 0) " [$r]" else ""

    /** Kopf und Protokoll mit Quellenangaben (ohne Transkript). */
    fun protocolText(m: Meeting, date: String): String {
        val s = m.summary
        val out = mutableListOf("Besprechung: ${m.title}", "Datum: $date",
            "Teilnehmende: ${participants(m).joinToString(", ").ifEmpty { "–" }}", "", "Protokoll:")
        if (s.overview.isNotBlank()) out += "Zusammenfassung: ${s.overview.trim()}"
        for (t in s.topics) {
            out += "Thema: ${t.title}"
            t.points.forEachIndexed { j, p -> if (p.isNotBlank()) out += "- $p${ref(t.refs.getOrElse(j) { -1 })}" }
        }
        if (s.decisions.isNotEmpty()) {
            out += "Beschlüsse:"
            s.decisions.forEachIndexed { j, d -> out += "- $d${ref(s.decisionRefs.getOrElse(j) { -1 })}" }
        }
        if (s.openPoints.isNotEmpty()) {
            out += "Offene Punkte:"
            s.openPoints.forEachIndexed { j, d -> out += "- $d${ref(s.openPointRefs.getOrElse(j) { -1 })}" }
        }
        if (m.tasks.isNotEmpty()) {
            out += "Aufgaben:"
            m.tasks.forEach { t ->
                out += "- ${t.text} (verantwortlich: ${t.owner}, Frist: ${t.due}${if (t.done) ", erledigt" else ""})${ref(t.ref)}"
            }
        }
        return out.joinToString("\n")
    }

    /** Transkript mit Zeilennummern, an Zeilengrenzen auf [maxChars] gekürzt; leer bei [maxChars] <= 0. */
    fun transcriptText(m: Meeting, maxChars: Int): String {
        if (maxChars <= 0 || m.segments.isEmpty()) return ""
        val lines = mutableListOf<String>()
        var used = 0
        for ((i, g) in m.segments.withIndex()) {
            val line = "[$i] ${m.speakerName(g.speakerId)}: ${g.text}"
            if (used + line.length + 1 > maxChars) {
                lines += "[…]"
                break
            }
            lines += line
            used += line.length + 1
        }
        return "Transkript (Zeilennummer, Sprecher: Text):\n" + lines.joinToString("\n")
    }

    /** Zeichen fürs Transkript (rund 3 Zeichen je Token); 0 = Transkript weglassen. */
    fun transcriptBudget(contextSize: Int, maxTokens: Int, baseChars: Int): Int {
        val chars = minOf(60000, (contextSize - maxTokens - 700) * 3 - baseChars)
        return if (chars >= 500) chars else 0
    }

    fun material(m: Meeting, date: String, contextSize: Int, maxTokens: Int, terms: List<String>): String {
        val base = protocolText(m, date)
        val tr = transcriptText(m, transcriptBudget(contextSize, maxTokens, base.length))
        val text = base + if (tr.isNotEmpty()) "\n\n" + tr else ""
        return if (terms.isNotEmpty()) redact(text, terms) else text
    }

    /** (Material, Anweisungen) einer Fassung. Das Material steht vorn: gleicher Anfang für alle Fassungen. */
    fun promptParts(m: Meeting, kind: String, role: String, lang: String, date: String, contextSize: Int): Pair<String, String> {
        val terms = if (isExternal(role)) redactTerms(m, role) else emptyList()
        val head = material(m, date, contextSize, MAX_TOKENS.getValue(kind), terms)
        val rules = mutableListOf(if (kind == "rolle") PROMPTS.getValue(kind).replace("%s", role) else PROMPTS.getValue(kind))
        if (kind == "rolle") roleHint(role)?.let { rules += it }
        if (isExternal(role)) rules += EXTERNAL_RULE
        rules += "Schreibe den Text auf ${languageName(lang)}."
        rules += GROUND_RULE
        return head to rules.joinToString("\n")
    }

    /** (System, Nutzer) für eine Fassung (nicht für meine_aufgaben und uebersetzung). */
    fun buildPrompt(m: Meeting, kind: String, role: String, lang: String, date: String, contextSize: Int): Pair<String, String> {
        val (head, rules) = promptParts(m, kind, role, lang, date, contextSize)
        return SYSTEM to head + "\n\n" + rules
    }

    // ------------------------------------------------------------------ Belegprüfung

    /** Großgeschriebene Satzanfänge, die nie zu einem Personennamen gehören. */
    val STARTERS = setOf("die", "der", "das", "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "alle", "auch",
        "am", "im", "in", "ab", "bis", "bei", "für", "mit", "nach", "von", "vor", "zur", "zum", "zu", "es", "er",
        "sie", "wir", "ich", "ihr", "man", "dies", "diese", "dieser", "dieses", "jede", "jeder", "jedes", "neue",
        "neuer", "neues", "nächste", "nächster", "wichtig", "wichtige", "weitere", "liebe", "lieber", "hallo",
        "guten", "viele", "beste", "the", "a", "an", "this", "these", "all", "our", "we", "it", "on", "at",
        "for", "from", "by", "next", "new", "dear")
    private val TITLE_NAME = Regex("(?<!\\p{L})(?:Frau|Herrn?|Mrs?\\.?|Ms\\.?|Dr\\.|Prof\\.)\\s+(?:Dr\\.\\s+)?([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)")
    private val CAP_PAIR = Regex("(?<![^\\s(„\"'])([A-ZÄÖÜ][a-zäöüß]+)\\s+([A-ZÄÖÜ][a-zäöüß]+)(?!\\p{L})")
    private val NUMBER = Regex("[0-9]+")
    /** Satzende, aber nicht nach Ordnungszahlen („15. Januar“) und Abkürzungen („z. B.“, „Dr.“). */
    private val SENTENCE = Regex("(?<=[.!?])(?<![0-9]\\.)(?<!\\s\\p{L}\\.)(?<!Dr\\.)(?<!Nr\\.)(?<!Prof\\.)(?<!bzw\\.)(?<!ca\\.)" +
        "(?<!vgl\\.)(?<!Mr\\.)(?<!Ms\\.)(?<!Mrs\\.)\\s+")
    private val LIST_MARK = Regex("^\\s*(?:#{1,6}\\s+|[-*•]\\s+|[0-9]{1,2}[.)]\\s+)")
    private val REF_OUT = Regex("\\s*\\[[0-9]{1,5}(?:\\s*[,;–-]\\s*[0-9]{1,5})*]")
    private val ALNUM = Regex("[\\p{L}\\p{N}]+")

    class SourceIndex(val words: Set<String>, val nums: Set<Long>)

    fun sourceIndex(source: String) = SourceIndex(
        ALNUM.findAll(source).map { it.value.lowercase() }.toSet(),
        NUMBER.findAll(source).map { it.value }.filter { it.length <= 9 }.map { it.toLong() }.toSet(),
    )

    private fun known(name: String, words: Set<String>): Boolean {
        val n = name.lowercase()
        return n in words || (n.endsWith("s") && n.dropLast(1) in words) || n.split("-").all { it in words }
    }

    /** Fremde Namen, Zahlen oder verbotene Begriffe in einem Satz (leer = in Ordnung). */
    fun sentenceProblems(sentence: String, idx: SourceIndex, forbidden: List<String>): List<String> {
        val out = mutableListOf<String>()
        for (mt in TITLE_NAME.findAll(sentence)) if (!known(mt.groupValues[1], idx.words)) out += mt.value
        val body = LIST_MARK.replaceFirst(sentence, "")
        for (mt in CAP_PAIR.findAll(body)) {
            val start = mt.range.first
            val initial = start == 0 || body.substring(0, start).trimEnd().endsWith(":")
            if (initial && mt.groupValues[1].lowercase() in STARTERS) continue   // Satzanfang mit Artikel usw.
            if (!known(mt.groupValues[1], idx.words) && !known(mt.groupValues[2], idx.words)) out += mt.value
        }
        for (n in NUMBER.findAll(body).map { it.value }) {
            if (n.length > 9 || (n.toLong() > 12 && n.toLong() !in idx.nums)) out += n
        }
        val low = sentence.lowercase()
        out += forbidden.filter { it.lowercase() in low }
        return out
    }

    data class Grounded(val text: String?, val dropped: List<String>)

    /** Entfernt Sätze mit Namen/Zahlen, die nicht im Material stehen. text == null: Fassung verwerfen. */
    fun ground(text: String, source: String, forbidden: List<String> = emptyList()): Grounded {
        val idx = sourceIndex(source)
        val kept = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        var total = 0
        for (line in text.split("\n")) {
            if (line.isBlank()) {
                kept += ""
                continue
            }
            val keep = mutableListOf<String>()
            for (p in line.split(SENTENCE)) {
                total++
                if (sentenceProblems(p, idx, forbidden).isNotEmpty()) dropped += p else keep += p
            }
            if (keep.isNotEmpty()) kept += keep.joinToString(" ")
        }
        val out = kept.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        return if (out.isEmpty() || dropped.size * 2 > total) Grounded(null, dropped) else Grounded(out, dropped)
    }

    fun cleanOutput(raw: String): String {
        var t = Regex("(?s)<think>.*?</think>").replace(raw, "")
        t = Regex("(?m)^\\s*```[a-zA-Z]*\\s*$").replace(t, "")
        t = REF_OUT.replace(t, "")
        t = Regex("[ \\t]+\n").replace(t, "\n")
        return Regex("\n{3,}").replace(t, "\n\n").trim()
    }

    // ------------------------------------------------------------------ Meine Aufgaben (ohne Sprachmodell)

    private val TITLES = setOf("frau", "herr", "herrn", "dr", "prof", "mr", "mrs", "ms")
    val COMMON_OWNERS = setOf("alle", "team", "gemeinsam", "all", "everyone", "everybody")

    private fun nameTokens(s: String) = wordsLower(s).filter { it.length >= 3 && it !in TITLES }.toSet()

    fun ownerMatches(owner: String, person: String): Boolean {
        val a = nameTokens(owner)
        val b = nameTokens(person)
        return a.isNotEmpty() && b.isNotEmpty() && a.intersect(b).isNotEmpty()
    }

    fun myTasksText(m: Meeting, person: String, date: String): String {
        val mine = m.tasks.filter { ownerMatches(it.owner, person) }
        val common = m.tasks.filter { it.owner.trim().lowercase() in COMMON_OWNERS }
        fun line(t: TaskItem): String {
            val due = if (t.due.trim().lowercase() in setOf("", "offen")) "ohne Frist" else "Frist: ${t.due}"
            return "- ${t.text} – $due" + if (t.done) " (erledigt)" else ""
        }
        val out = mutableListOf("Aufgaben von $person aus der Besprechung „${m.title}“ vom $date:")
        out += mine.map { line(it) }.ifEmpty { listOf("Für $person wurden in dieser Besprechung keine Aufgaben vereinbart.") }
        if (common.isNotEmpty()) out += listOf("", "Gemeinsame Aufgaben:") + common.map { line(it) }
        return out.joinToString("\n")
    }

    // ------------------------------------------------------------------ Übersetzung

    private val WS = Regex("\\s+")

    private fun oneLine(s: String) = s.split(WS).filter { it.isNotEmpty() }.joinToString(" ")

    fun translationLines(m: Meeting): List<Pair<String, String>> {
        val s = m.summary
        val out = HEADINGS.toMutableList()
        out += "TITEL" to m.title.trim().ifEmpty { "Besprechung" }
        if (s.overview.isNotBlank()) out += "U" to s.overview.trim()
        s.topics.forEachIndexed { i, t ->
            out += "T${i + 1}" to t.title
            t.points.forEachIndexed { j, p -> out += "T${i + 1}.${j + 1}" to p }
        }
        s.decisions.forEachIndexed { i, d -> out += "B${i + 1}" to d }
        s.openPoints.forEachIndexed { i, d -> out += "O${i + 1}" to d }
        m.tasks.forEachIndexed { i, t -> out += "A${i + 1}" to t.text }
        return out.map { (k, v) -> k to oneLine(v) }
    }

    fun translationBatches(lines: List<Pair<String, String>>, maxChars: Int = TRANSLATE_BATCH_CHARS): List<List<Pair<String, String>>> {
        val batches = mutableListOf<List<Pair<String, String>>>()
        var cur = mutableListOf<Pair<String, String>>()
        var used = 0
        for ((k, v) in lines) {
            val n = k.length + v.length + 3
            if (cur.isNotEmpty() && used + n > maxChars) {
                batches += cur
                cur = mutableListOf()
                used = 0
            }
            cur += k to v
            used += n
        }
        if (cur.isNotEmpty()) batches += cur
        return batches
    }

    fun translatePrompt(batch: List<Pair<String, String>>, sourceLang: String, targetLang: String): Pair<String, String> {
        val text = batch.joinToString("\n") { (k, v) -> "$k: $v" }
        return TRANSLATE_SYSTEM to TRANSLATE_PROMPT.replaceFirst("%s", languageName(sourceLang))
            .replaceFirst("%s", languageName(targetLang)).replaceFirst("%s", text)
    }

    private val LINE_ID = Regex("^\\s*[*_]{0,2}\\s*([A-Z]+[0-9]*(?:\\.[0-9]+)?)\\s*[*_]{0,2}\\s*[:：]\\s*(.*)$")

    fun parseTranslation(raw: String, expected: List<String>): Map<String, String> {
        val want = expected.toSet()
        val out = linkedMapOf<String, String>()
        for (line in raw.split("\n")) {
            val mt = LINE_ID.find(line) ?: continue
            val id = mt.groupValues[1]
            val text = mt.groupValues[2].trim()
            if (id in want && id !in out && text.isNotEmpty()) out[id] = text
        }
        return out
    }

    /** Übersetzte Zeile: keine neuen Namen mit Anrede, keine neuen Zahlen. */
    fun checkTranslatedLine(src: String, dst: String): Boolean {
        val idx = sourceIndex(src)
        if (TITLE_NAME.findAll(dst).any { !known(it.groupValues[1], idx.words) }) return false
        return NUMBER.findAll(dst).map { it.value }.filter { it.length <= 9 }.all { it.toLong() in idx.nums || it.toLong() <= 12 }
    }

    data class Translated(val summary: Summary, val tasks: List<TaskItem>, val text: String)

    /** Übersetztes Protokoll (Belege, Kennungen, Zuständige und Fristen unverändert) und Markdown-Text. */
    fun applyTranslation(m: Meeting, tr: Map<String, String>): Translated {
        fun t(k: String, default: String) = tr[k]?.ifEmpty { null } ?: default
        val s = m.summary
        val topics = s.topics.mapIndexed { i, tp ->
            Topic(t("T${i + 1}", tp.title), tp.points.mapIndexed { j, p -> t("T${i + 1}.${j + 1}", p) }, tp.refs.toList())
        }
        val summary = Summary(t("U", s.overview.trim()), topics, s.decisions.mapIndexed { i, d -> t("B${i + 1}", d) },
            s.openPoints.mapIndexed { i, d -> t("O${i + 1}", d) }, s.decisionRefs.toList(), s.openPointRefs.toList())
        val openWord = t("H8", "offen")
        fun keep(v: String) = if (v.trim().lowercase() == "offen") openWord else v
        val tasks = m.tasks.mapIndexed { i, x ->
            TaskItem(t("A${i + 1}", x.text), keep(x.owner), keep(x.due), x.done, id = x.id, ref = x.ref, doneNote = x.doneNote)
        }
        val md = mutableListOf("# ${t("H0", "Protokoll")}: ${t("TITEL", m.title.trim().ifEmpty { "Besprechung" })}", "")
        if (summary.overview.isNotEmpty()) md += listOf("## ${t("H1", "Zusammenfassung")}", "", summary.overview, "")
        if (topics.isNotEmpty()) {
            md += listOf("## ${t("H2", "Besprochene Themen")}", "")
            for (tp in topics) md += listOf("### ${tp.title}", "") + tp.points.filter { it.isNotBlank() }.map { "- $it" } + ""
        }
        if (summary.decisions.isNotEmpty()) {
            md += listOf("## ${t("H3", "Beschlüsse")}", "") + summary.decisions.mapIndexed { i, d -> "${i + 1}. $d" } + ""
        }
        if (summary.openPoints.isNotEmpty()) md += listOf("## ${t("H4", "Offene Punkte")}", "") + summary.openPoints.map { "- $it" } + ""
        if (tasks.isNotEmpty()) {
            md += listOf("## ${t("H5", "Aufgaben")}", "")
            md += tasks.map { x -> "- ${x.text} – ${t("H6", "Verantwortlich")}: ${x.owner}, ${t("H7", "Frist")}: ${x.due}" }
        }
        return Translated(summary, tasks, md.joinToString("\n").trim())
    }

    // ------------------------------------------------------------------ Erzeugen

    private fun newVersion(r: Request, lang: String, text: String, model: String, summary: Summary? = null,
                           tasks: List<TaskItem> = emptyList()) =
        MeetingVersion(UUID.randomUUID().toString(), r.kind, r.role, lang, text, System.currentTimeMillis(), model, summary, tasks)

    /** Eine Fassung erzeugen. null, wenn sie die Belegprüfung nicht besteht. */
    fun generate(m: Meeting, r: Request, model: TextModel, modelName: String = "", date: String = dateText(m.createdAt),
                 progress: LlmProgress? = null): MeetingVersion? {
        val lang = r.lang.ifEmpty { baseLang(m.language) }
        if (r.kind == "meine_aufgaben") return newVersion(r, lang, myTasksText(m, r.role, date), "")
        if (r.kind == "uebersetzung") return translate(m, r, model, modelName, progress)
        val (head, rules) = promptParts(m, r.kind, r.role, lang, date, model.contextSize)
        val user = head + "\n\n" + rules
        val source = head + "\n" + r.role
        val forbidden = if (isExternal(r.role)) redactTerms(m, r.role) else emptyList()
        for (temp in listOf(0.2f, 0.0f)) {
            // Material vorn: das Handy rechnet es für mehrere Fassungen nur einmal vor
            val raw = model.completeCached(SYSTEM, user, MAX_TOKENS.getValue(r.kind), temp, null, progress, head)
            val g = ground(cleanOutput(raw), source, forbidden)
            if (g.text != null) return newVersion(r, lang, g.text, modelName)
        }
        return null
    }

    fun translate(m: Meeting, r: Request, model: TextModel, modelName: String = "", progress: LlmProgress? = null): MeetingVersion? {
        val lines = translationLines(m)
        val src = lines.toMap()
        val tr = mutableMapOf<String, String>()
        for (b in translationBatches(lines)) {
            val (system, user) = translatePrompt(b, baseLang(m.language), r.lang)
            val chars = b.sumOf { it.second.length }
            val raw = model.complete(system, user, minOf(maxOf(256, model.contextSize / 2), chars / 2 + 300), 0.1f, null, progress)
            parseTranslation(raw, b.map { it.first }).forEach { (k, v) -> if (checkTranslatedLine(src.getValue(k), v)) tr[k] = v }
        }
        val headings = HEADINGS.map { it.first }.toSet()
        val content = lines.map { it.first }.filter { it !in headings }
        if (content.isNotEmpty() && content.count { it in tr } * 2 < content.size) return null
        val t = applyTranslation(m, tr)
        return newVersion(r, r.lang, t.text, modelName, t.summary, t.tasks)
    }

    /** Alle gewünschten Fassungen; eine fehlgeschlagene hält die anderen nicht auf. [progress] false = abbrechen. */
    fun generateAll(m: Meeting, reqs: List<Request>, model: TextModel, modelName: String = "",
                    date: String = dateText(m.createdAt), progress: (Float, String) -> Boolean = { _, _ -> true }): List<MeetingVersion> {
        val out = mutableListOf<MeetingVersion>()
        for ((i, r) in reqs.withIndex()) {
            val text = "Weitere Fassung ${i + 1} von ${reqs.size} …"
            if (!progress(i.toFloat() / reqs.size, text)) break
            val v = runCatching {
                generate(m, r, model, modelName, date, LlmProgress { _, done, total ->
                    progress((i + if (total > 0) done.toFloat() / total else 0f) / reqs.size, text)
                })
            }.getOrNull()
            if (v != null) out += v
        }
        return out
    }
}
