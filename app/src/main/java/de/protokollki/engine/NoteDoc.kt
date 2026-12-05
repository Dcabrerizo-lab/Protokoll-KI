package de.protokollki.engine

import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateSection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Sprachnotiz mit sofortiger Dokumentation: Einsprechen, nach dem Stopp ohne Sprechererkennung verarbeiten und als
 * Dokumentationsvermerk passend zur Branche speichern (Pflegebericht/Verlaufseintrag, Verlaufsvermerk, Verlaufsnotiz,
 * Aktennotiz). Die Gliederung läuft über eine eingebaute Vorlage mit festen Abschnitten (gleicher Weg wie eigene
 * Vorlagen im [ProtocolGenerator]: Grammatik erzwingt die Abschnitte, Aufgaben und Wiedervorlagen wie im Protokoll,
 * der vorberechnete Prompt-Anfang bleibt nutzbar). Die Vorlage hat die feste Kennung „notiz-<branche>“ und wird nicht
 * gespeichert ([builtin]).
 *
 * Wortgleich mit pc/pkpc/notiz.py (Prüfung: FoldersTest gegen notiz_paritaet.json). Keine android.*-Abhängigkeiten.
 */
object NoteDoc {
    const val ID_PREFIX = "notiz-"

    /** Kurzname je Branche (Titel der Notiz) und Dokumenttitel im Export. */
    data class Kind(val short: String, val documentTitle: String, val sections: List<TemplateSection>,
                    val base: ProtocolTemplate)

    private val PFLEGE = Kind("Pflegebericht", "Pflegebericht – Verlaufseintrag", listOf(
        TemplateSection("Beobachtung", "Befinden, Beobachtungen und Besonderheiten bei der Person, sachlich und ohne Wertung"),
        TemplateSection("Maßnahme", "Durchgeführte Pflege, Behandlungspflege und sonstige Maßnahmen"),
        TemplateSection("Absprachen", "Absprachen mit der Person, Angehörigen, Arzt oder Team; Hinweise für den nächsten Einsatz"),
    ), ProtocolTemplate.UEBERGABE)

    private val SOZIAL = Kind("Verlaufsvermerk", "Verlaufsvermerk", listOf(
        TemplateSection("Anlass und Kontakt", "Art des Kontakts, Beteiligte, Anlass"),
        TemplateSection("Inhalt und Beobachtungen", "Was besprochen oder beobachtet wurde, sachlich und ohne Wertung"),
        TemplateSection("Vereinbarungen", "Absprachen und Vereinbarungen mit den Beteiligten"),
        TemplateSection("Nächste Schritte", "Weiteres Vorgehen und Wiedervorlage"),
    ), ProtocolTemplate.FALLBESPRECHUNG)

    private val MEDIZIN = Kind("Verlaufsnotiz", "Verlaufsnotiz", listOf(
        TemplateSection("Anlass", "Anlass bzw. Beschwerden, wie genannt"),
        TemplateSection("Befund und Verlauf", "Befunde, Werte und Verlauf nur wie genannt"),
        TemplateSection("Procedere", "Maßnahmen, Verordnungen, Absprachen und Kontrolltermine wie genannt"),
    ), ProtocolTemplate.UEBERGABE)

    private val ALLGEMEIN = Kind("Aktennotiz", "Aktennotiz", listOf(
        TemplateSection("Sachverhalt", "Worum es geht, sachlich"),
        TemplateSection("Ergebnis und Absprachen", "Ergebnisse, Absprachen und Entscheidungen"),
        TemplateSection("Nächste Schritte", "Weiteres Vorgehen und Wiedervorlage"),
    ), ProtocolTemplate.ALLGEMEIN)

    /** Art des Vermerks je Branche ([de.protokollki.data.Branche].name). */
    fun kindFor(branche: String): Kind = when (branche) {
        "PFLEGE" -> PFLEGE
        "SOZIAL" -> SOZIAL
        "MEDIZIN" -> MEDIZIN
        else -> ALLGEMEIN
    }

    private val KEYS = mapOf("PFLEGE" to "pflege", "SOZIAL" to "sozial", "MEDIZIN" to "medizin")

    fun templateId(branche: String): String = ID_PREFIX + (KEYS[branche] ?: "allgemein")

    fun isBuiltin(id: String?): Boolean = id != null && id.startsWith(ID_PREFIX)

    /** Eingebaute Vorlage zur Kennung „notiz-…“ (für [de.protokollki.data.TemplateChoice]), sonst null. */
    fun builtin(id: String?): CustomTemplate? {
        if (!isBuiltin(id)) return null
        val branche = KEYS.entries.firstOrNull { ID_PREFIX + it.value == id }?.key ?: "ALLGEMEIN"
        if (branche == "ALLGEMEIN" && id != ID_PREFIX + "allgemein") return null
        return template(branche)
    }

    fun template(branche: String): CustomTemplate {
        val k = kindFor(branche)
        return CustomTemplate(id = templateId(branche), name = k.documentTitle, description = "Sprachnotiz",
            documentTitle = k.documentTitle, sections = k.sections, showParticipants = false, base = k.base)
    }

    /**
     * Zusatzregel für den Prompt (steht hinter dem vorberechneten Anfang, wie die Vorlagen-Regel). Bewusst kurz
     * gehaltene Ausgabe: die Antwortlänge bestimmt am Handy fast die ganze Rechenzeit.
     */
    const val RULE = "Sprachnotiz: Eine Fachkraft hat die Notiz allein eingesprochen (Diktat, keine Besprechung). " +
        "Schreibe einen sachlichen Dokumentationsvermerk ohne Ich-Form, ohne Wertungen und ohne Vermutungen. " +
        "\"zusammenfassung\": ein bis zwei Sätze. Je Abschnitt höchstens drei knappe Punkte. " +
        "Jede Bitte, jedes \"muss\" oder \"soll\" und jede Wiedervorlage im Diktat ist eine Aufgabe in \"aufgaben\" " +
        "(Beispiel: \"Bitte bis Montag den Hausarzt anrufen\" ergibt \"Hausarzt anrufen\", Frist \"Montag\"). " +
        "Bereits Erledigtes steht nur im Vermerk. Der Aufgabentext nennt nur die Tätigkeit, ohne Verantwortliche. " +
        "\"verantwortlich\": nur ein ausdrücklich genannter Name, sonst \"offen\". " +
        "\"beschluesse\" und \"offene_punkte\": leere Liste."

    const val RULE_EN = "Voice note: one professional dictated this note alone (not a meeting). " +
        "Write a factual documentation entry in the third person, without opinions or guesses. " +
        "\"summary\": one or two sentences. At most three brief points per section. " +
        "Every request, every \"must\" or \"should\" and every follow-up in the dictation is a task in \"tasks\" " +
        "(example: \"Please call the GP by Monday\" gives \"Call GP\", due \"Monday\"). " +
        "Things already done belong only in the entry. The task text names only the activity, without the owner. " +
        "Owner: only an explicitly named person, otherwise \"open\". " +
        "\"decisions\" and \"open_points\": empty lists."

    /** Höchstlänge der Antwort einer Notiz (Tokens); ein kurzer Vermerk braucht meist unter 400. */
    const val MAX_TOKENS = 1000

    /** Titel einer neuen Notiz: „Pflegebericht Frau Meier 05.12.2026 14:30“ (ohne Ordner ohne Namen). */
    fun title(branche: String, folderName: String, at: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val time = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).apply { timeZone = tz }.format(Date(at))
        val name = folderName.trim()
        return listOf(kindFor(branche).short, name, time).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Eine Notiz unter 2 Minuten gilt als kurz: am Handy schnell fertig (Live-Mitschrift, kurzer Prompt). */
    const val SHORT_SEC = 120f

    // ---------------------------------------------------------------- Nachbereinigung der Aufgaben

    private const val LETTERS = "A-Za-zÄÖÜäöüß"
    private val RESP = Regex("\\s*\\((?:mit\\s+)?(?:verantwortlich|zuständig|responsible|owner)\\s*:[^)]*(?:\\)|$)",
        RegexOption.IGNORE_CASE)
    private val RESP_TAIL = Regex("\\s*[,;]\\s*(?:verantwortlich|zuständig|responsible|owner)\\s*:.*$", RegexOption.IGNORE_CASE)
    private val FILLER = Regex("^(?:es\\s+(?:wurde|ist)\\s+(?:vereinbart|abgesprochen|besprochen|festgelegt)|" +
        "(?:abgesprochen|vereinbart|festgelegt)\\s+(?:werden|wurde|wird|ist)|it\\s+was\\s+agreed)\\s*,?\\s*(?:dass|that)\\s+",
        RegexOption.IGNORE_CASE)
    private val FILLER_LABEL = Regex("^(?:absprache|vereinbarung|vereinbart|abgesprochen)\\s*:\\s*", RegexOption.IGNORE_CASE)
    private val BITTE = Regex("(?:^|(?<=\\s))bitte\\s+", RegexOption.IGNORE_CASE)
    private val PASSIVE_END = Regex("\\s+(?:wird|werden)$", RegexOption.IGNORE_CASE)
    private val ARTICLE = Regex("^(?:der|die|das|den|dem)\\s+(?=[A-ZÄÖÜ])")
    private val GENERIC_OWNER = Regex("^(?:person|sprecher|sprecherin|speaker)\\s*\\d+$", RegexOption.IGNORE_CASE)
    private val NON_LETTERS = Regex("[^$LETTERS]+")
    private val DONE_WORDS = setOf("erledigt", "durchgeführt", "gegeben", "verabreicht", "gemacht", "erfolgt", "gewechselt",
        "kontrolliert", "gemessen", "aufgetragen", "gekühlt", "umgelagert", "eingecremt", "informiert", "angerufen",
        "done", "completed")
    private val PAST_AUX = setOf("wurde", "wurden", "ist", "sind", "habe", "hat", "haben", "bereits", "schon",
        "was", "were", "has", "have", "already")
    private val OPEN_WORDS = setOf("wird", "werden", "soll", "sollen", "muss", "müssen", "bitte", "bis", "will", "should", "must")
    private val SEPARABLE = listOf("zurück", "weiter", "nach", "fest", "auf", "aus", "bei", "ein", "mit", "vor", "her",
        "hin", "ab", "an", "um", "zu")

    private fun words(s: String) = s.lowercase().split(NON_LETTERS).filter { it.isNotEmpty() }

    /** Berichtet der Text Erledigtes („Blutdruck wurde gemessen“, „… (erledigt)“)? */
    internal fun reportsDone(text: String): Boolean {
        if ("(erledigt)" in text.lowercase()) return true
        val w = words(text)
        if (w.any { it in OPEN_WORDS }) return false
        return w.any { it in PAST_AUX } && w.any { it in DONE_WORDS }
    }

    /** Partizip am Satzende in den Infinitiv („repariert“ → „reparieren“, „nachbestellt“ → „nachbestellen“). */
    internal fun infinitive(word: String): String {
        if (word.length < 4) return word
        if (word.endsWith("iert")) return word.dropLast(1) + "en"
        fun dropGe(b: String): String {
            if (b.startsWith("ge") && b.length > 5) return b.substring(2)
            val pre = SEPARABLE.firstOrNull { b.startsWith(it + "ge") && b.length > it.length + 4 } ?: return b
            return pre + b.substring(pre.length + 2)
        }
        if (word.endsWith("en")) return dropGe(word)
        val base = dropGe(if (word.endsWith("et")) word.dropLast(2) else if (word.endsWith("t")) word.dropLast(1) else return word)
        return if (base.endsWith("er") || base.endsWith("el")) base + "n" else base + "en"
    }

    /** Eine Aufgabe bereinigen; null = keine Aufgabe (Erledigtes, zu kurz). */
    internal fun cleanTask(t: de.protokollki.data.TaskItem): de.protokollki.data.TaskItem? {
        var s = RESP.replace(t.text.trim(), "")
        s = RESP_TAIL.replace(s, "").trim().trimEnd('.').trim()
        var clause = false
        val f = FILLER.find(s)
        if (f != null) { s = s.substring(f.range.last + 1); clause = true }
        else s = FILLER_LABEL.replace(s, "")
        if (!clause && reportsDone(s)) return null
        s = BITTE.replace(s, "")
        if (clause) {
            s = ARTICLE.replace(PASSIVE_END.replace(s.trim(), ""), "")
            val i = s.lastIndexOf(' ')
            val last = s.substring(i + 1)
            if (i > 0 && last.isNotEmpty() && last.all { it.isLowerCase() }) s = s.substring(0, i + 1) + infinitive(last)
        }
        s = s.trim()
        if (s.split(' ').filter { it.isNotEmpty() }.size < 2) return null
        s = s.substring(0, 1).uppercase() + s.substring(1)
        val owner = t.owner.trim().let { if (it.isEmpty() || GENERIC_OWNER.matches(it)) "offen" else it }
        return t.copy(text = s, owner = owner)
    }

    /**
     * Aufgaben einer Notiz nach dem Sprachmodell bereinigen (wortgleich mit notiz.clean_tasks): Zusätze wie
     * „(verantwortlich: Person 1)“ und Füllphrasen („Abgesprochen werden, dass …“) entfernen, Erledigtes verwerfen,
     * Verantwortliche ohne Namen („Person 1“) → „offen“. Fristen bleiben, doppelte Texte fallen weg.
     */
    fun cleanTasks(tasks: List<de.protokollki.data.TaskItem>): List<de.protokollki.data.TaskItem> =
        tasks.mapNotNull { cleanTask(it) }.distinctBy { it.text.lowercase() }

    // ---------------------------------------------------------------- Ausgabeform der Notiz

    /**
     * Grammatik einer Notiz begrenzen (wortgleich mit notiz.limit_grammar): nur die Vorlagenabschnitte (keine
     * weiteren Themen), je Abschnitt höchstens drei Punkte, höchstens sechs Aufgaben, übrige Listen höchstens
     * vier Einträge, Beschlüsse und offene Punkte leer. Kleine Modelle halten sich sonst nicht an „kurz“ und
     * wiederholen Punkte bis zur Längengrenze, dann fehlen die
     * Aufgaben. Eingabe: Grammatik vor [ProtocolGenerator.compact].
     */
    fun limitGrammar(grammar: String): String = grammar.lines().joinToString("\n") { l ->
        when {
            l.startsWith("themen ::=") -> l.replace(""" (",\n    " thema)*""", "")
            l.startsWith("punktliste ::=") -> l.replace(")* ", "){0,2} ")
            l.startsWith("tasks ::=") -> l.replace(")* ", "){0,5} ")
            l.startsWith("strlist ::=") -> l.replace(")* ", "){0,3} ")
            l.startsWith("root ::=") -> l.replace("""\"beschluesse\": " strlist""", """\"beschluesse\": " "[]"""")
                .replace("""\"offene_punkte\": " strlist""", """\"offene_punkte\": " "[]"""")
            else -> l
        }
    }

    // ---------------------------------------------------------------- Aufgaben aus dem Diktat

    private val SENTENCE_END = Regex("(?<=[.!?])\\s+")
    private val MODALS = setOf("muss", "müssen", "soll", "sollen", "sollte", "sollten")
    private val LEAD = setOf("ich", "wir", "man", "sie", "er", "es", "noch", "auch", "unbedingt", "dringend",
        "außerdem", "bitte", "dann", "und")
    private val NEGATION = setOf("nicht", "kein", "keine", "keinen", "nichts")
    private val AUX = setOf("sind", "ist", "war", "waren", "wird", "werden", "hat", "haben")
    private val DUE_WORDS = setOf("montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag", "sonntag",
        "morgen", "übermorgen")
    private val DUE_LEAD = setOf("bis", "spätestens", "am", "zum", "kommenden", "nächsten")
    private val ARTICLES = setOf("der", "die", "das", "den", "dem")
    private val FILLER_WORDS = setOf("außerdem", "dann", "und", "noch", "auch", "also", "heute")
    private val SELF = setOf("ich", "wir", "man")
    private val COMMON = setOf("bitte", "werden", "sollen", "müssen", "wiedervorlage")

    private fun verbLike(w: String) = w.isNotEmpty() && w.all { it.isLetter() && it.isLowerCase() } &&
        (w.endsWith("en") || w.endsWith("ern") || w.endsWith("eln"))

    private fun stripArticle(ws: List<String>) =
        if (ws.size >= 2 && ws[0].lowercase() in ARTICLES && ws[1].first().isUpperCase()) ws.drop(1) else ws

    /** Eine Aufgabe aus einem Satz des Diktats („Bitte bis Montag den Hausarzt anrufen.“), sonst null. */
    internal fun dictatedTask(sentence: String): Pair<String, String>? {
        val clauses = sentence.trim().trimEnd('.', '!', '?').split(',').map { c -> c.split(' ').filter { it.isNotEmpty() } }
        for ((ci, ws) in clauses.withIndex()) {
            if (ws.isEmpty()) continue
            if (ws[0].lowercase() == "wiedervorlage") {
                if (ws.size < 2) return null
                return ws.joinToString(" ").let { it.substring(0, 1).uppercase() + it.substring(1) } to ws.drop(1).joinToString(" ")
            }
            val k = ws.indexOfFirst { it.lowercase() == "bitte" || it.lowercase() in MODALS }
            if (k < 0) continue
            var body = ws.drop(k + 1)
            if (body.isEmpty() || !verbLike(body.last()) || body.any { it.lowercase() in NEGATION }) return null
            // „muss/soll“: nur Passiv („… muss repariert werden“) oder eigene Aufgabe („ich muss …“), nicht über
            // die Klientin („Sie muss viel trinken“)
            val subject = ws.subList(0, k).filter { it.lowercase() !in FILLER_WORDS && it.lowercase() !in DUE_WORDS && it.lowercase() !in DUE_LEAD }
            if (ws[k].lowercase() != "bitte" && body.last() != "werden" && subject.any { it.lowercase() !in SELF }) return null
            // Passiv mit Gegenstand vor dem Modalverb („Das Rezept muss … abgeholt werden“): Gegenstand voranstellen
            if (ws[k].lowercase() != "bitte" && body.last() == "werden") body = stripArticle(subject) + body
            body = body.dropWhile { it.lowercase() in LEAD }
            if (body.size >= 2 && body.last() == "werden") {
                body = body.dropLast(1)
                if (body.last().all { it.isLowerCase() }) body = body.dropLast(1) + infinitive(body.last())
            }
            var due = ws.subList(0, k).firstOrNull { it.lowercase() in DUE_WORDS } ?: "offen"
            val d = body.indexOfFirst { it.lowercase() in DUE_WORDS }
            if (d >= 0) {
                due = body[d]
                var from = d
                while (from > 0 && body[from - 1].lowercase() in DUE_LEAD) from--
                body = body.subList(0, from) + body.subList(d + 1, body.size)
            }
            body = stripArticle(body)
            if (body.size < 2 && ci > 0) {
                val prev = clauses[ci - 1]
                val j = prev.indexOfFirst { it.lowercase() in AUX }
                if (j > 0) body = stripArticle(prev.subList(0, j)) + body
            }
            if (body.size < 2) return null
            val text = body.joinToString(" ")
            return text.substring(0, 1).uppercase() + text.substring(1) to due
        }
        return null
    }

    /**
     * Aufgaben, die im Diktat ausdrücklich stehen (wortgleich mit notiz.dictated_tasks): Sätze mit „bitte“, „muss“,
     * „soll“ oder „Wiedervorlage“. Kleine Modelle lassen solche Aufgaben bei Notizen oft weg; sie werden hier fest
     * übernommen, Frist aufgelöst wie im Protokoll ([DateResolver]), verantwortlich „offen“.
     */
    fun dictatedTasks(texts: List<String>, meetingDate: java.time.LocalDate): List<de.protokollki.data.TaskItem> =
        texts.flatMapIndexed { ref, text ->
            text.split(SENTENCE_END).mapNotNull { s ->
                dictatedTask(s)?.let { (t, due) ->
                    de.protokollki.data.TaskItem(t, "offen", DateResolver.resolve(due, meetingDate), ref = ref)
                }
            }
        }

    /**
     * Aufgaben aus dem Diktat zuerst; eine Aufgabe des Modells fällt weg, wenn eine Diktat-Aufgabe sie abdeckt (alle
     * ihre Stichwörter oder mindestens zwei davon gleich).
     */
    fun withDictated(tasks: List<de.protokollki.data.TaskItem>, dictated: List<de.protokollki.data.TaskItem>):
        List<de.protokollki.data.TaskItem> {
        fun keys(s: String) = words(s).filter { it.length >= 5 && it !in DUE_WORDS && it !in COMMON }.toSet()
        val dk = dictated.map { keys(it.text) }
        fun covered(k: Set<String>) = k.isNotEmpty() && dk.any { d -> d.containsAll(k) || (d intersect k).size >= 2 }
        return dictated + tasks.filterNot { covered(keys(it.text)) }
    }
}
