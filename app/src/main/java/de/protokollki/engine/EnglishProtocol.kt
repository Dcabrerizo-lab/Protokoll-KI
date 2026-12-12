package de.protokollki.engine

import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.TemplateSection
import de.protokollki.data.Topic
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Protokoll für englische Besprechungen: gleicher Ablauf wie [ProtocolGenerator] (ein Durchgang für Protokoll
 * und Aufgaben, Map-Reduce bei langen Besprechungen, Grammatik für gültiges JSON), aber englische Anweisungen,
 * englische JSON-Schlüssel und die Regeln aus [EnglishRules]. Die deutschen Prompts bleiben davon unberührt.
 *
 * Intern gelten dieselben Platzhalter wie im Deutschen ("offen" für fehlende Verantwortliche und Fristen); die
 * Oberfläche und der Export zeigen sie in der Besprechungssprache an.
 */
class EnglishProtocol(private val model: TextModel, private val compactJson: Boolean = false,
                      private val outLang: Lang = Lang.EN, private val tasksOn: Boolean = true) {
    /**
     * Protokoll in einer Sprache ohne eigene Prompts ([outLang], z. B. Türkisch): englische Anweisungen und
     * JSON-Schlüssel, Texte in der Originalsprache ([languageRule]); Fristen bleiben wie vom Modell geschrieben.
     */
    private val system = systemFor(outLang)

    fun generate(
        title: String,
        dateMillis: Long,
        heard: List<Segment>,
        speakers: List<Speaker>,
        wantSummary: Boolean,
        agenda: List<String>,
        openTasks: List<ProtocolGenerator.OpenTask>,
        template: ProtocolTemplate,
        vocabulary: List<String>,
        participants: List<String>,
        custom: CustomTemplate?,
        progress: ProtocolGenerator.Progress,
        highlights: List<Float> = emptyList(),
        notes: List<de.protokollki.data.MeetingNote> = emptyList(),
        noteRule: String? = null,
    ): ProtocolGenerator.Result {
        val sections = custom?.usedSections.orEmpty()
        val base = custom?.base ?: template
        // Verhörte Namen nach Anrede an Teilnehmerliste und Wörterbuch angleichen
        val segments = EnglishRules.snapNames(heard, participants + vocabulary)
        val names = speakers.associate { it.id to it.name }
        val known = EnglishRules.speakerNames(segments)
            .filterKeys { id -> names[id]?.let { DEFAULT_LABEL.matches(it) } ?: true }
        fun nameOf(id: Int) = known[id] ?: names[id] ?: "Person ${id + 1}"
        val lines = segments.mapIndexed { i, s -> "[$i] ${nameOf(s.speakerId)}: ${s.text}" }
        val marked = de.protokollki.data.highlightedSegments(segments, highlights)
        val invited = participants.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val voices = segments.map { nameOf(it.speakerId) }.distinct()
        val meetingDate = Instant.ofEpochMilli(dateMillis).atZone(ZoneId.systemDefault()).toLocalDate()
        val date = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH).format(meetingDate)
        val header = buildString {
            append("Meeting: $title\nDate: $date\nParticipants: ${voices.joinToString(", ")}")
            if (invited.isNotEmpty()) append("\nParticipants per invitation: ${invited.joinToString(", ")}")
            if (custom != null) append("\nType: ${CustomTemplate.cleanTitle(custom.name)}")
            else if (template != ProtocolTemplate.ALLGEMEIN) append("\nType: ${templateLabel(template)}")
            if (vocabulary.isNotEmpty()) append("\nCorrect spelling of names and terms: ${vocabulary.take(60).joinToString(", ")}")
            if (agenda.isNotEmpty()) {
                append("\nAgenda:\n")
                agenda.forEachIndexed { i, t -> append("Item ${i + 1}: $t\n") }
            }
            if (openTasks.isNotEmpty()) {
                append("\nOpen tasks from earlier meetings:\n")
                openTasks.forEach { append("${it.key}: ${it.text} (${it.owner})\n") }
            }
            // Während der Aufnahme markierte Stellen und Notizen/Fotos (hinter dem vorberechneten Anfang)
            if (marked.isNotEmpty()) append("\n").append(MARKED_RULE.format(marked.sorted().joinToString(", ") { "[$it]" }))
            MeetingContext.promptBlock(notes, segments, Lang.EN).takeIf { it.isNotEmpty() }?.let { append("\n").append(it) }
            languageRule(outLang)?.let { append("\n").append(it) }
        }.trimEnd()
        val head = ProtocolGenerator.templateHead(listOfNotNull(custom?.let { customRule(it) }, noteRule)
            .joinToString("\n\n").ifEmpty { null }, header)

        val ctx = model.contextSize
        val summaryMax = minOf(if (noteRule != null) NoteDoc.MAX_TOKENS else 2600, ctx / 3)
        val notesMax = minOf(1000, ctx / 5)
        val tasksMax = minOf(1400, ctx / 4)
        val reserve = summaryMax + 900 + model.countTokens(head)
        val budget = (ctx - reserve).coerceAtLeast(1500)
        val chunks = ProtocolGenerator(model).chunk(lines, budget)

        val steps = (if (chunks.size > 1 && wantSummary) chunks.size else 0) + (if (wantSummary) 1 else chunks.size)
        var step = 0
        fun prog(text: String, inner: Float = 0f): Boolean =
            progress.update(((step + inner) / steps).coerceIn(0f, 1f), text)
        fun llm(onFraction: (Float) -> Boolean) = LlmProgress { phase, done, total ->
            val f = if (phase == 0) 0.4f * done / total.coerceAtLeast(1)
            else 0.4f + 0.6f * (done.toFloat() / total.coerceAtLeast(1)).coerceAtMost(1f)
            onFraction(f)
        }

        val extras = if (custom == null) extraRules(agenda.isNotEmpty(), openTasks.isNotEmpty(), template)
        else extraRules(agenda.isNotEmpty() && sections.isEmpty(), openTasks.isNotEmpty(), ProtocolTemplate.ALLGEMEIN)
        val sGrammar = (if (sections.isEmpty()) SUMMARY_GRAMMAR
            else if (noteRule != null) englishKeys(NoteDoc.limitGrammar(ProtocolGenerator.sectionsGrammar(sections)))
            else sectionsGrammar(sections)).let { if (compactJson) ProtocolGenerator.compact(it) else it }
            .let { if (tasksOn) it else ProtocolGenerator.withoutTasks(it) }
        val tGrammar = if (compactJson) ProtocolGenerator.compact(TASKS_GRAMMAR) else TASKS_GRAMMAR
        val raws = mutableListOf<String>()
        if (wantSummary) {
            val material = if (chunks.size == 1) "Transcript:\n" + chunks[0] else {
                chunks.mapIndexed { i, c ->
                    val label = "Fasse Abschnitt ${i + 1} von ${chunks.size} zusammen …"
                    if (!prog(label)) throw LlmException("Abgebrochen")
                    val n = model.complete(system, NOTES_PROMPT.format(header, i + 1, chunks.size, c),
                        notesMax, 0.2f, null, llm { prog(label, it) })
                    step++
                    "Notes on part ${i + 1}:\n$n"
                }.joinToString("\n\n")
            }
            val label = "Schreibe Protokoll und Aufgaben …"
            if (!prog(label)) throw LlmException("Abgebrochen")
            var fitted = material
            for (attempt in 0 until 12) {
                val tokens = model.countTokens(system) + model.countTokens(SUMMARY_PROMPT.format(extras, head, fitted))
                if (tokens + summaryMax + 64 <= ctx) break
                fitted = ProtocolGenerator.shortenEvenly(fitted, 0.8)
            }
            raws += model.completeCached(system, SUMMARY_PROMPT.format(extras, head, fitted),
                summaryMax, 0.2f, sGrammar, ProtocolGenerator.previewProgress(llm { prog(label, it) }, segments.size, progress, english = true),
                ProtocolGenerator.fixedPart(SUMMARY_PROMPT, extras))
            step++
        } else {
            for ((i, c) in chunks.withIndex()) {
                val label = if (chunks.size > 1) "Ermittle Aufgaben (${i + 1}/${chunks.size}) …" else "Ermittle Aufgaben …"
                if (!prog(label)) throw LlmException("Abgebrochen")
                raws += model.completeCached(system, TASKS_PROMPT.format(extras, header, c),
                    tasksMax, 0.0f, tGrammar, llm { prog(label, it) }, ProtocolGenerator.fixedPart(TASKS_PROMPT, extras))
                step++
            }
        }

        val n = segments.size
        val mentioned = (segments.joinToString(" ") { it.text } + " " + (invited + vocabulary).joinToString(" ")).lowercase()
        var summary = if (wantSummary) runCatching { parseSummary(raws.first(), n) }.getOrElse { Summary() } else Summary()
        val commitments = EnglishRules.commitments(segments)
        fun refine(list: List<TaskItem>) = list
            .map { it.copy(ref = ProtocolGenerator.checkRef(it.text, it.ref, segments, commitments)) }
            .map { t -> t.copy(due = if (outLang == Lang.EN) checkDue(t, segments) else t.due.trim().ifEmpty { "offen" }) }
            .map { it.copy(due = EnglishRules.resolveDate(it.due, meetingDate)) }
            .map { it.copy(owner = resolveOwner(it.owner, it.ref, segments, ::nameOf, it.text, known, mentioned)) }
        // Abschrift einer offenen Aufgabe ohne Grundlage im Transkript (auch beim gezielten Nachfassen unten)
        fun copied(t: TaskItem) = openTasks.any { (EnglishRules.contentWords(it.text) intersect EnglishRules.contentWords(t.text)).size >= 2 } &&
            (t.ref !in segments.indices || (EnglishRules.contentWords(t.text) intersect EnglishRules.contentWords(segments[t.ref].text)).size < 2)
        var tasks = refine(raws.flatMap { r -> runCatching { parseTasks(r, n) }.getOrDefault(emptyList()) }
            .filter { it.text.trim().contains(' ') && !PROCEDURAL.containsMatchIn(it.text) })
            .filterNot(::copied)
            .takeIf { tasksOn }.orEmpty()

        // Zusagen und Aufträge, die keine Aufgabe abdeckt, regelbasiert ergänzen (wie im Deutschen)
        val pending = commitments.filter { c -> tasksOn && tasks.none { covers(it, c) } }
            .filterNot { c -> c.kind == TranscriptRules.Kind.SELF && commitments.any { o ->
                o.kind == TranscriptRules.Kind.REQUEST && o.ref == c.ref - 1 &&
                    segments[o.ref].speakerId != segments[c.ref].speakerId } }
            .distinctBy { it.ref to it.sentence }
            // Wiederholte Zusage zum selben Gegenstand ("I'll have the quotes by Friday" nach der Bitte): nur einmal
            .fold(listOf<TranscriptRules.Commitment>()) { kept, c ->
                if (kept.any { k -> (EnglishRules.contentWords(k.sentence) intersect EnglishRules.contentWords(c.sentence)).size >= 2 &&
                        c.ref - k.ref in 0..2 }) kept else kept + c
            }
        if (pending.isNotEmpty()) {
            tasks = tasks + refine(pending.map { c -> TaskItem(EnglishRules.phraseTask(c.sentence), "offen", "offen", ref = c.ref) }
                .filter { it.text.split(' ').size >= 2 })
        } else if (wantSummary && tasksOn && tasks.isEmpty()) {
            for (c in chunks) {
                if (!progress.update(0.97f, "Prüfe Aufgaben …")) throw LlmException("Abgebrochen")
                val r = model.completeCached(system, TASKS_PROMPT.format(extras, header, c), tasksMax, 0.0f, tGrammar, null,
                    ProtocolGenerator.fixedPart(TASKS_PROMPT, extras))
                raws += r
                tasks = tasks + refine(runCatching { parseTasks(r, n) }.getOrDefault(emptyList())).filterNot(::copied)
            }
        }
        val doneKeys = mutableMapOf<String, Int>()
        raws.forEach { r -> runCatching { parseCompleted(r, n) }.getOrDefault(emptyList()).forEach { (k, ref) -> doneKeys.putIfAbsent(k, ref) } }
        if (openTasks.isNotEmpty()) {
            val open = openTasks.associate { it.key to it.text }
            doneKeys.keys.removeAll { k -> EnglishRules.stillOpen(open[k] ?: "", segments) }
            EnglishRules.completedFromTranscript(open, segments).forEach { (k, ref) -> doneKeys.putIfAbsent(k, ref) }
        }
        val completed = openTasks.filter { it.key in doneKeys }
        val finalTasks = ProtocolGenerator.dedupe(tasks)
        val staff = (known.values + invited + finalTasks.map { it.owner }.filter { o -> known.values.any { it.equals(o, true) } } +
            commitments.mapNotNull { EnglishRules.assignedName(it.sentence) })
            .flatMap { it.lowercase().split(' ') }.filter { it.length >= 3 && it !in TITLES }.toSet() +
            EnglishRules.staffNames(segments)
        if (wantSummary) {
            summary = if (sections.isEmpty()) refineSummary(summary, segments, agenda)
            else alignSections(refineSummary(summary, segments, emptyList()), sections)
            summary = MeetingContext.ensureHighlights(summary, segments, marked, finalTasks, Lang.EN)
        }
        val caseTemplate = base == ProtocolTemplate.FALLBESPRECHUNG || base == ProtocolTemplate.UEBERGABE
        val sensitive = (raws.flatMap { parseSensitive(it, voices + invited) } +
            EnglishRules.addressesAndPhones(segments) + EnglishRules.clients(segments, staff, caseTemplate))
            .filterNot { term -> term.lowercase().split(' ').filter { it.length >= 3 }.let { w -> w.isNotEmpty() && w.all { it in staff || it in TITLES } } }
            .distinctBy { it.lowercase() }
            .let { all -> all.filterNot { t -> all.any { u -> u != t && u.length > t.length &&
                Regex("(?<![\\p{L}])${Regex.escape(t.lowercase())}(?![\\p{L}])").containsMatchIn(u.lowercase()) } } }
        progress.update(1f, "Done")
        // Vorlagen mit Fällen/Personen (Fallbesprechung, Übergabe): Klientinnen und Klienten nie als Verantwortliche
        val clientNames = if (caseTemplate)
            sensitive.flatMap { it.lowercase().split(' ') }.filter { it.length >= 3 && it !in staff }.toSet() else emptySet()
        val owned = finalTasks.map { t ->
            if (!GENERIC.matches(t.owner) && t.owner.substringAfterLast(' ').lowercase() in clientNames)
                t.copy(owner = resolveOwner("offen", t.ref, segments, ::nameOf, t.text, known, mentioned)
                    .takeIf { it.substringAfterLast(' ').lowercase() !in clientNames } ?: "offen")
            else t
        }
        // Auch im Modelltext: verhörte Namen nach Anrede angleichen (das Modell schreibt sie mitunter ab)
        val terms = participants + vocabulary
        if (terms.isNotEmpty()) {
            fun fix(t: String) = EnglishRules.snapNames(t, terms)
            summary = summary.copy(overview = fix(summary.overview), decisions = summary.decisions.map(::fix),
                openPoints = summary.openPoints.map(::fix),
                topics = summary.topics.map { t -> t.copy(title = fix(t.title), points = t.points.map(::fix)) })
        }
        val allText = segments.joinToString(" ") { it.text }
        return ProtocolGenerator.Result(summary, owned.map { t ->
            if (terms.isEmpty()) t else t.copy(text = EnglishRules.snapNames(t.text, terms), owner = EnglishRules.snapNames(t.owner, terms))
        }.map { t -> t.copy(owner = EnglishRules.withTitle(t.owner, allText)) }, completed,
            completed.associate { it.taskId to (doneKeys[it.key] ?: -1) },
            if (terms.isEmpty()) sensitive else sensitive.map { EnglishRules.snapNames(it, terms) }.distinctBy { it.lowercase() })
    }

    /** Deckt die Aufgabe die Zusage ab? (wie [ProtocolGenerator.covers]) */
    private fun covers(t: TaskItem, c: TranscriptRules.Commitment): Boolean {
        val shared = (EnglishRules.contentWords(t.text) intersect EnglishRules.contentWords(c.sentence)).size
        if (t.ref != c.ref && c.kind == TranscriptRules.Kind.ASSIGN) {
            val who = EnglishRules.assignedName(c.sentence)?.substringAfterLast(' ')?.lowercase()
            if (who != null && who !in t.owner.lowercase()) return false
        }
        return shared >= 2 || (shared >= 1 && t.ref in (c.ref - 1)..(c.ref + 1))
    }

    /** Frist: Angabe des Modells, wenn sie um den Beleg herum vorkommt, sonst "by …" aus dem Beleg, sonst "offen". */
    private fun checkDue(t: TaskItem, segments: List<Segment>): String {
        val due = t.due
        val seg = segments.getOrNull(t.ref)
            ?: return due.takeIf { it == "offen" || EnglishRules.dueSupported(it, segments.joinToString(" ") { s -> s.text }) } ?: "offen"
        val context = (t.ref - 1..t.ref + 1).mapNotNull { segments.getOrNull(it)?.text }.joinToString(" ")
        // Frist steht in der Aufgabe ("… by January 31st") und gleichbedeutend im Gespräch ("by the end of January"):
        // sie gilt, nicht eine andere Zeitangabe aus dem Nachbarsatz
        EnglishRules.deadlineFromRef(t.text)?.let { x ->
            val ref = LocalDate.now()
            val want = EnglishRules.parseDate(x, ref)
            if (want != null)
                EnglishRules.deadlinesIn(context).firstOrNull { EnglishRules.parseDate(it, ref) == want }?.let { return it }
        }
        if (due != "offen" && !PAST_DUE.containsMatchIn(due) && EnglishRules.dueSupported(due, context)) return due
        val sentence = EnglishRules.sentenceFor(t.text, seg.text)
        // Zeitangaben ohne "by" nur aus dem Teil mit der Aufgabe ("… drank little today, please keep an eye on …")
        val own = sentence.substringAfterLast(" please ", sentence)
        val answer = segments.getOrNull(t.ref + 1)?.takeIf {
            it.speakerId != seg.speakerId && it.text.length < 80 && EnglishRules.isConfirmation(it.text)
        }
        return EnglishRules.deadlineFromRef(sentence)
            ?: EnglishRules.deadlineFromRef(seg.text)
            ?: answer?.let { EnglishRules.deadlineFromRef(it.text) }
            ?: EnglishRules.softDeadline(t.text)
            ?: EnglishRules.softDeadline(own)
            ?: answer?.let { EnglishRules.softDeadline(it.text) }
            ?: "offen"
    }

    companion object {
        /** Hinweis auf während der Aufnahme markierte Zeilen (Kopfdaten, %s = "[3], [17]"). */
        const val MARKED_RULE = "Marked as important by the user during the recording: lines %s. Their content must appear in the minutes, without inventing anything."

        const val SYSTEM = "You are an experienced, meticulous minute-taker for companies and organisations. " +
            "You write in clear, precise and correct English. You stick strictly to the transcript and invent " +
            "nothing. You silently correct obvious errors of the automatic speech recognition."

        /** Systemprompt für die Protokollsprache [lang] (Englisch unverändert). */
        fun systemFor(lang: Lang): String =
            if (lang == Lang.EN) SYSTEM else SYSTEM.replace("correct English", "correct ${lang.promptName}")

        /** Kopfdaten-Zeile für ein Protokoll in der Originalsprache (null bei Englisch). */
        fun languageRule(lang: Lang): String? = if (lang == Lang.EN) null else
            "Language: the transcript is in ${lang.promptName}. Write all texts of the minutes (summary, titles, " +
                "points, decisions, open points, tasks) in ${lang.promptName}. Keep the JSON keys in English and " +
                "write \"open\" for a missing owner or deadline."

        val NOTES_PROMPT = """
%s

Here is part %d of %d of the transcript. Note briefly in bullet points:
- topics discussed with the key statements (who holds which position),
- decisions and resolutions,
- open questions,
- agreed tasks (who, what, by when),
- statements that earlier tasks are done,
- names of clients, patients or residents as well as addresses and diagnoses.
Keep the transcript line number in square brackets after each bullet point, e.g. [12]. No introduction.

Transcript:
%s
""".trimIndent()

        private const val CITE_RULE = """Sources: put the number of the transcript line that supports it in square brackets at the end of EVERY point, decision, open point and task, pattern: "<statement>. [8]"."""

        internal const val TASK_RULES = """Rules for "tasks" (everything someone is to do or has agreed to do):
- "task": short and concrete, starting with the verb, pattern: "<verb> <object> [line number]".
- "owner": name of the person taking on the task, as it is used in the conversation. If someone is addressed or mentioned as "Mr …", "Ms …" or by first name, use that name. If someone says "I'll do it" or "I'll take care of it", it is the speaker (name before the colon). Unclear: "open".
- "due": the time EXACTLY as said in the conversation (e.g. "Friday", "end of January", "15 January", "next meeting"). Do NOT convert it into a date yourself. No time given: "open".
- Only real tasks, invent nothing.
Rules for "sensitive_data": names of clients, patients, residents or other people being talked about (NOT the participants), as well as addresses, phone numbers, dates of birth and diagnoses, each written exactly as in the transcript. Empty list if none."""

        private const val AGENDA_RULE = """Agenda: structure "topics" by the agenda, titles "Item 1: …", "Item 2: …". List items that were not discussed anyway with the single point "Not discussed.". Additional topics afterwards under "Other business"."""

        private const val FOLLOWUP_RULE = """Rules for "completed_tasks": identifiers (e.g. "A2 [14]") of the open tasks from earlier meetings that are said to be done in the conversation, each with the supporting line number. Only if clearly stated. Empty list if none."""

        internal fun templateRule(t: ProtocolTemplate): String? = when (t) {
            ProtocolTemplate.ALLGEMEIN -> null
            ProtocolTemplate.DIENSTBESPRECHUNG -> """Template team meeting: structure "topics" by areas such as "Information", "Organisation and rota", "Dates", "Other business" (only areas that came up; suitable own titles allowed). Always state dates with the date or time."""
            ProtocolTemplate.FALLBESPRECHUNG -> """Template case review: one topic per case discussed (client, patient, resident) with the title "Case: <name or initials as in the conversation>". Points, as far as discussed, in this order and with these beginnings: "Situation: …", "Assessment: …", "Agreed measures: …", "Next review: …". Professional and respectful wording, no speculation."""
            ProtocolTemplate.UEBERGABE -> """Template handover: one topic per person (client, patient, resident) with the name as title. Points, as far as mentioned: "Condition: …", "Particulars: …", "Care/medication: …", "For the next shift: …". General information under the title "General". Short and unambiguous."""
            ProtocolTemplate.VEREINSSITZUNG -> """Template association meeting: formal minutes. First topic "Opening and formalities" (welcome, quorum, approval of the agenda and of the last minutes), as far as mentioned. Every vote belongs in "decisions" in the format "<resolution> – Vote: X in favour, Y against, Z abstentions, carried." or "… carried unanimously." or "… rejected.". Numbers only if they were stated."""
            ProtocolTemplate.GREMIENSITZUNG -> """Template works council meeting: formal minutes. First topic "Opening and formalities" (proper notice, attendance, quorum, approval of the agenda and of the last minutes), as far as mentioned. Then one topic per agenda item. Every resolution belongs in "decisions" in the format "<resolution> – Vote: X in favour, Y against, Z abstentions, carried." or "… carried unanimously." or "… rejected.". For measures requiring co-determination (e.g. hiring, transfer, dismissal, works agreement) state the body's decision: consent, refusal of consent with reason, or objections. Numbers and reasons only if they were stated."""
            ProtocolTemplate.HILFEPLANGESPRAECH -> """Template care planning meeting (§ 36 SGB VIII): topics with these titles, as far as discussed: "Background and progress", "Views of those involved", "Goals", "Agreed support", "Responsibilities", "Next appointment". Goals concrete and verifiable, support with type and extent, responsibilities with name or office, the next appointment with date or time. Name the child or young person only by first name or initials as in the conversation. Professional and respectful wording, no speculation."""
            ProtocolTemplate.TEAMSITZUNG -> """Template team meeting: one topic per item discussed, in chronological order, with a short factual title. Agreements that apply to everyone belong in "decisions". Always state dates with date or time."""
            ProtocolTemplate.ELTERNGESPRAECH -> """Template parent meeting: topics with these titles, as far as discussed: "Occasion", "Staff perspective", "Parents' perspective", "Agreements", "Next appointment". Report perspectives separately and neutrally. Every agreement also in "decisions". Respectful wording, no judgement of parents or child."""
            ProtocolTemplate.TELEFONAT -> """Template phone call/call note: conversation between two people. Topics with these titles, as far as discussed: "Reason for the call", "Points discussed", "Agreements", "Call-back and next steps". For every statement and commitment state clearly which of the two people makes it. Take over phone numbers, dates and deadlines exactly as stated."""
            ProtocolTemplate.SUPERVISION -> """Template supervision: one topic per case or concern with the title "Case: <initials>" or "Concern: <short title>". Points, as far as discussed: "Question: …", "Insights: …", "Next steps: …". Never full names of clients, patients or residents, only initials (e.g. "Ms M."). Personal matters within the team only in substance and without judgement."""
        }

        /** Englische Bezeichnung der eingebauten Vorlagen (Kopfdaten des Prompts). */
        fun templateLabel(t: ProtocolTemplate): String = when (t) {
            ProtocolTemplate.ALLGEMEIN -> "General"
            ProtocolTemplate.DIENSTBESPRECHUNG -> "Team meeting"
            ProtocolTemplate.FALLBESPRECHUNG -> "Case review"
            ProtocolTemplate.UEBERGABE -> "Handover"
            ProtocolTemplate.VEREINSSITZUNG -> "Association meeting"
            ProtocolTemplate.GREMIENSITZUNG -> "Works council meeting"
            ProtocolTemplate.HILFEPLANGESPRAECH -> "Care planning meeting"
            ProtocolTemplate.TEAMSITZUNG -> "Team meeting"
            ProtocolTemplate.ELTERNGESPRAECH -> "Parent meeting"
            ProtocolTemplate.SUPERVISION -> "Supervision"
            ProtocolTemplate.TELEFONAT -> "Phone call"
        }

        private const val CUSTOM_RULE_HEAD = """Structure "topics" exactly into these sections, in this order and with exactly these titles:"""
        private const val CUSTOM_RULE_TAIL = """For each section all matching points from the conversation as complete, concise sentences. If nothing was said about a section: "points": []. Anything that fits no section goes afterwards as a further topic with its own title."""

        const val FALLBACK_TOPIC = "Meeting"
        const val NO_ENTRY = "No entries."

        internal fun customRule(t: CustomTemplate): String? {
            val secs = t.usedSections
            if (secs.isEmpty()) return null
            return buildString {
                append("Template \"").append(CustomTemplate.cleanTitle(t.name)).append("\": ").append(CUSTOM_RULE_HEAD)
                secs.forEachIndexed { i, sec ->
                    append('\n').append(i + 1).append(". \"").append(sec.title).append('"')
                    if (sec.hint.isNotEmpty()) append(": ").append(sec.hint)
                }
                append('\n').append(CUSTOM_RULE_TAIL)
            }
        }

        internal fun extraRules(hasAgenda: Boolean, hasOpenTasks: Boolean, template: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN): String = buildString {
            append(TASK_RULES)
            templateRule(template)?.let { append("\n").append(it) }
            if (hasAgenda) append("\n").append(AGENDA_RULE)
            append("\n").append(if (hasOpenTasks) FOLLOWUP_RULE else "\"completed_tasks\": always an empty list.")
            append("\n").append(CITE_RULE)
        }

        val SUMMARY_PROMPT = """
Create professional minutes as JSON from the material at the end:
- "summary": 3 to 5 sentences on what the meeting was about and what came out of it (without sources).
- "topics": the topics discussed in chronological order. For each topic a short "title" and 2 to 6 "points" with results, arguments and figures (complete, concise sentences).
- "decisions": decisions made by the group and every vote with its result (carried/rejected). Mere task assignments do NOT belong here but under "tasks". Empty list if none.
- "open_points": unresolved questions and postponed topics. Empty list if none.
- "tasks", "completed_tasks", "sensitive_data": see rules.

%s

%s

%s
""".trimIndent()

        val TASKS_PROMPT = """
Extract all tasks that were agreed, promised or assigned to someone in the conversation at the end as JSON. No tasks: "tasks": []

%s

%s

Transcript:
%s
""".trimIndent()

        /** Deutsche JSON-Schlüssel der Grammatik -> englische (gleiche Struktur). */
        private val KEYS = listOf("zusammenfassung" to "summary", "themen" to "topics", "titel" to "title",
            "punkte" to "points", "beschluesse" to "decisions", "offene_punkte" to "open_points",
            "aufgaben" to "tasks", "aufgabe" to "task", "verantwortlich" to "owner", "frist" to "due",
            "erledigte_aufgaben" to "completed_tasks", "sensible_daten" to "sensitive_data")

        private fun englishKeys(grammar: String): String =
            KEYS.fold(grammar) { g, (de, en) -> g.replace("\\\"$de\\\"", "\\\"$en\\\"") }

        val SUMMARY_GRAMMAR = englishKeys(ProtocolGenerator.SUMMARY_GRAMMAR)
        val TASKS_GRAMMAR = englishKeys(ProtocolGenerator.TASKS_GRAMMAR)

        internal fun sectionsGrammar(sections: List<TemplateSection>): String =
            englishKeys(ProtocolGenerator.sectionsGrammar(sections))

        // ------------------------------------------------------------ Antwort lesen

        private val OPEN_WORDS = setOf("open", "unknown", "unclear", "none", "n/a", "na", "-", "tbd", "tba",
            "not specified", "not stated", "unassigned", "nobody", "no one")

        /** Englische Antwort in die deutschen Schlüssel übersetzen, dann wie im Deutschen lesen. */
        internal fun toGermanKeys(text: String): String {
            // Vom Muster abgeschrieben statt ausgefüllt ("… by Friday [line number]")
            val raw = text.replace(Regex("\\s*\\[(?i:line number|line no\\.?|line|no\\.?|number|source)]"), "")
            val s = raw.indexOf('{'); val e = raw.lastIndexOf('}')
            val o = (if (s >= 0 && e > s) runCatching { JSONObject(raw.substring(s, e + 1)) }.getOrNull() else null)
                ?: (if (s >= 0) ProtocolGenerator.repairJson(raw.substring(s))?.let { runCatching { JSONObject(it) }.getOrNull() } else null)
                ?: throw LlmException("Ungültige Antwort des Sprachmodells")
            fun conv(v: Any?): Any? = when (v) {
                is JSONObject -> JSONObject().also { out ->
                    for (k in v.keys()) out.put(KEYS.firstOrNull { it.second == k }?.first ?: k, conv(v.get(k)))
                }
                is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) a.put(conv(v.get(i))) }
                else -> v
            }
            val g = conv(o) as JSONObject
            g.optJSONArray("aufgaben")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { t ->
                    for (k in listOf("verantwortlich", "frist")) {
                        val v = t.optString(k).trim()
                        if (v.lowercase(Locale.ROOT).trimEnd('.') in OPEN_WORDS) t.put(k, "offen")
                    }
                }
            }
            return g.toString()
        }

        fun parseSummary(raw: String, n: Int = Int.MAX_VALUE): Summary = ProtocolGenerator.parseSummary(toGermanKeys(raw), n)
        fun parseTasks(raw: String, n: Int = Int.MAX_VALUE): List<TaskItem> =
            ProtocolGenerator.parseTasks(toGermanKeys(raw), n).map { it.copy(text = it.text.replace(SPEAKER_PREFIX, "")) }
        fun parseCompleted(raw: String, n: Int = Int.MAX_VALUE) = ProtocolGenerator.parseCompleted(toGermanKeys(raw), n)
        fun parseSensitive(raw: String, participants: List<String>) =
            runCatching { ProtocolGenerator.parseSensitive(toGermanKeys(raw), participants) }.getOrDefault(emptyList())

        // ------------------------------------------------------------ Nacharbeit

        private val DEFAULT_LABEL = Regex("^(Person|Speaker|Sprecher(in)?) \\d+$")
        private val GENERIC = Regex("^(Person \\d+|Speaker \\d+|offen|open|unclear|unknown|nobody|no one|everyone|all|the team|team|i|you|we|he|she|they|-|n/?a|)$", RegexOption.IGNORE_CASE)
        private val TITLES = setOf("mr", "mrs", "ms", "miss", "dr", "mister", "person")
        private val PROCEDURAL = Regex("^(?:open|close|end|start)\\s+(?:the\\s+)?(?:meeting|session)\\b", RegexOption.IGNORE_CASE)
        private val PAST_DUE = Regex("\\b(?:yesterday|last (?:week|month)|ago)\\b", RegexOption.IGNORE_CASE)
        private val SPEAKER_PREFIX = Regex("^\\s*(?:Person \\d+|Speaker \\d+|(?:Mr|Mrs|Ms|Dr)\\.?\\s+[A-Z][\\p{L}-]{1,30})\\s*:\\s*")
        private val TASK_NAME = Regex("^((?:Mr|Mrs|Ms|Miss|Dr)\\.?\\s+[A-Z][\\p{L}'-]{1,30})\\s+(?:will|to|should|is to)\\b")

        /** Zuständige Person (wie [ProtocolGenerator.resolveOwner], mit englischer Anrede "Mr/Ms/Mrs"). */
        internal fun resolveOwner(owner: String, ref: Int, segments: List<Segment>, nameOf: (Int) -> String,
                                  taskText: String = "", known: Map<Int, String> = emptyMap(), mentioned: String? = null): String {
            val o = owner.trim()
            val invented = !GENERIC.matches(o) && mentioned != null &&
                o.split(' ').filter { it.length >= 3 && it.lowercase().trimEnd('.') !in TITLES }
                    .let { w -> w.isNotEmpty() && w.none { mentioned.contains(it.lowercase()) } }
            if (!GENERIC.matches(o) && !invented) {
                // Belegsatz weist ausdrücklich jemand anderem zu: der Beleg gewinnt
                val seg = segments.getOrNull(ref)
                val explicit = seg?.let { s ->
                    val sen = EnglishRules.sentenceFor(taskText, s.text)
                    if ((EnglishRules.contentWords(sen) intersect EnglishRules.contentWords(taskText)).isEmpty()) null
                    else EnglishRules.assignedName(sen)?.takeIf { !it.equals(known[s.speakerId], true) && !it.equals(nameOf(s.speakerId), true) }
                }
                return if (explicit != null && explicit.substringAfterLast(' ').lowercase() !in o.lowercase()) explicit else owner
            }
            TASK_NAME.find(taskText)?.let { return EnglishRules.formal(it.groupValues[1].substringBefore(' '), it.groupValues[1].substringAfter(' ')) }
            val labelId = Regex("^(?:Person|Speaker) (\\d+)$").find(o)?.groupValues?.get(1)?.toInt()?.minus(1)
            if (ref in segments.indices) {
                EnglishRules.ownerFromRef(ref, segments, known, nameOf, taskText)?.let { return it }
                if (labelId != null && EnglishRules.selfCommittedNear(labelId, ref, segments)) return known[labelId] ?: owner
                for (i in listOf(ref, ref - 1)) {
                    val seg = segments.getOrNull(i) ?: continue
                    val name = EnglishRules.vocative(seg.text) ?: continue
                    if (nameOf(seg.speakerId).equals(name, true) || known[seg.speakerId].equals(name, true)) continue
                    return name
                }
            }
            labelId?.let { id -> known[id]?.let { return it } }
            return owner
        }

        /** Ersatzthema, Abstimmungen, ausdrückliche Beschlüsse, Gliederung nach Tagesordnung. */
        internal fun refineSummary(summary: Summary, segments: List<Segment>, agenda: List<String>): Summary {
            var s = summary
            if (s.topics.isEmpty() && s.overview.isNotBlank()) {
                val points = EnglishRules.sentences(s.overview.trim()).map { it.trim() }.filter { it.isNotEmpty() }
                s = s.copy(topics = listOf(Topic(FALLBACK_TOPIC, points, points.map { -1 })))
            }
            val votes = EnglishRules.detectVotes(segments)
            if (votes.isNotEmpty()) {
                val (d, r) = EnglishRules.mergeVotes(s.decisions, s.decisionRefs, votes)
                s = s.copy(decisions = d, decisionRefs = r)
            }
            EnglishRules.explicitDecisions(segments).forEach { (text, ref) ->
                val st = EnglishRules.contentWords(text)
                if (s.decisions.none { (EnglishRules.contentWords(it) intersect st).size >= 2 })
                    s = s.copy(decisions = s.decisions + text, decisionRefs = s.decisions.indices.map { s.decisionRefs.getOrElse(it) { -1 } } + ref)
            }
            if (agenda.isNotEmpty()) s = s.copy(topics = TranscriptRules.alignAgenda(s.topics, agenda, "Item"))
            return s
        }

        internal fun alignSections(s: Summary, sections: List<TemplateSection>): Summary =
            ProtocolGenerator.alignSections(s, sections).let { a ->
                a.copy(topics = a.topics.map { t -> if (t.points == listOf(ProtocolGenerator.NO_ENTRY)) t.copy(points = listOf(NO_ENTRY)) else t })
            }
    }
}
