package de.protokollki.engine

import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.MeetingNote
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.TemplateSection
import de.protokollki.data.Topic
import de.protokollki.data.highlightedSegments
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Abstraktion des Sprachmodells (für Tests austauschbar). */
interface TextModel {
    val contextSize: Int
    fun countTokens(text: String): Int
    fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                 grammar: String?, progress: LlmProgress?): String
    /** Wie [complete]; [cachePrefix] ist der gleichbleibende Anfang von [user], den das Modell vorberechnet laden darf. */
    fun completeCached(system: String, user: String, maxTokens: Int, temperature: Float,
                       grammar: String?, progress: LlmProgress?, cachePrefix: String): String =
        complete(system, user, maxTokens, temperature, grammar, progress)
}

/**
 * Zwischenstand des Protokolls, während das Sprachmodell noch schreibt: fertige Abschnitte (Zusammenfassung,
 * Themen, Beschlüsse, Aufgaben). Nur zur Anzeige – Namen, Fristen und Belege werden erst im fertigen Protokoll
 * geprüft, und gespeichert wird allein das fertige Ergebnis.
 */
data class ProtocolPreview(val summary: Summary, val tasks: List<TaskItem>)

/** [draft]: während der Aufnahme eingelesener Prompt ([LlmVorlauf]); genutzt, soweit er mit dem Prompt übereinstimmt. */
class LocalLlmModel(private val llm: LocalLlm, private val draft: String? = null) : TextModel {
    override val contextSize get() = llm.contextSize
    override fun countTokens(text: String) = llm.countTokens(text)
    override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                          grammar: String?, progress: LlmProgress?) =
        llm.complete(system, user, maxTokens, temperature, grammar, progress = progress, draft = draft)
    override fun completeCached(system: String, user: String, maxTokens: Int, temperature: Float,
                                grammar: String?, progress: LlmProgress?, cachePrefix: String) =
        llm.complete(system, user, maxTokens, temperature, grammar, ProtocolGenerator.cacheLevels(cachePrefix), draft, progress)
}

/**
 * Nimmt den ersten Modellaufruf eines Ablaufs auf, ohne zu rechnen: [run] liefert Systemtext, Nutzertext und
 * Cache-Stufen genau so, wie der Ablauf sie dem Modell geben würde (für den Vorlauf während der Aufnahme).
 * [contextSize] = Kontext, mit dem später wirklich gerechnet wird (bestimmt die Aufteilung langer Besprechungen).
 */
class PromptCapture(private val tokens: (String) -> Int, override val contextSize: Int) : TextModel {
    data class Call(val system: String, val user: String, val cacheLevels: String?, val maxTokens: Int)

    private class Captured(val call: Call) : RuntimeException(null, null, false, false)

    override fun countTokens(text: String) = tokens(text)
    override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                          grammar: String?, progress: LlmProgress?): String =
        throw Captured(Call(system, user, null, maxTokens))
    override fun completeCached(system: String, user: String, maxTokens: Int, temperature: Float,
                                grammar: String?, progress: LlmProgress?, cachePrefix: String): String =
        throw Captured(Call(system, user, ProtocolGenerator.cacheLevels(cachePrefix), maxTokens))

    /** Erster Modellaufruf in [block] (null, wenn [block] keinen macht). */
    fun run(block: (TextModel) -> Unit): Call? = try {
        block(this); null
    } catch (c: Captured) {
        c.call
    }
}

/**
 * Erzeugt Ergebnisprotokoll, Aufgaben, Quellenbelege, Aufgaben-Abgleich und
 * sensible Begriffe aus dem Transkript. Lange Besprechungen werden abschnittsweise
 * verdichtet (Map-Reduce). Ausgaben sind per Grammatik auf gültiges JSON beschränkt.
 */
/**
 * [compactJson]: JSON ohne Einrückungen schreiben lassen. Bewertung 26.11. (je zwei Läufe): beim kleinen
 * Modell (Kompakt) 35 % weniger Tokens und weniger Fehler; bei Standard/Premium nur 7–10 % weniger Tokens,
 * aber zusätzliche erfundene Aufgaben. Daher nur für Kompakt.
 */
/**
 * [language]: Besprechungssprache. Englisch läuft über [EnglishProtocol] (eigene Prompts und Regeln); der
 * deutsche Ablauf und seine Prompts bleiben unverändert (Paritätstests, vorberechneter Prompt-Anfang).
 */
class ProtocolGenerator(private val model: TextModel, private val compactJson: Boolean = false,
                        private val language: Lang = Lang.DE, private val spoken: Lang = language,
                        private val alsoSpoken: List<Lang> = emptyList(),
                        /** Einstellung „Aufgaben erkennen“: aus = keine Aufgabenliste, das Modell schreibt sie nicht mit. */
                        private val tasksOn: Boolean = true) {
    /**
     * Deutsches Protokoll aus einem (ganz oder teilweise, [alsoSpoken]: Sprachwechsel) fremdsprachigen Transkript:
     * deutsche Regeln greifen nicht am Wortlaut.
     */
    private val crossLingual get() = language == Lang.DE && (spoken != Lang.DE || alsoSpoken.any { it != Lang.DE })
    private val summaryGrammar get() = if (compactJson) compact(SUMMARY_GRAMMAR) else SUMMARY_GRAMMAR
    private val tasksGrammar get() = if (compactJson) compact(TASKS_GRAMMAR) else TASKS_GRAMMAR


    /** progress(fraction 0..1, text) -> false = abbrechen */
    fun interface Progress {
        fun update(fraction: Float, text: String): Boolean

        /**
         * Zwischenstand des Protokolls während des Schreibens (fertige Abschnitte, nur zur Anzeige; das
         * Ergebnis von [generate] ist dasselbe wie ohne). Wird nur gerufen, wenn sich etwas geändert hat.
         */
        fun preview(p: ProtocolPreview) {}

        /** Restzeit des laufenden Schreibens ([LlmEta]); null = keine Angabe (vor dem Schreiben, mehrere Abschnitte). */
        fun eta(s: LlmEta.State?) {}
    }

    /** Offene Aufgabe aus einer früheren Besprechung, die abgeglichen werden soll. */
    data class OpenTask(val key: String, val taskId: String, val meetingId: String,
                        val text: String, val owner: String)

    data class Result(
        val summary: Summary,
        val tasks: List<TaskItem>,
        val completed: List<OpenTask> = emptyList(),   // laut Gespräch erledigt
        val completedRefs: Map<String, Int> = emptyMap(),
        val sensitiveTerms: List<String> = emptyList(),
    )

    fun generate(
        title: String,
        dateMillis: Long,
        segments: List<Segment>,
        speakers: List<Speaker>,
        wantSummary: Boolean,
        agenda: List<String> = emptyList(),
        openTasks: List<OpenTask> = emptyList(),
        template: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN,
        vocabulary: List<String> = emptyList(),
        participants: List<String> = emptyList(),
        custom: CustomTemplate? = null,
        highlights: List<Float> = emptyList(),
        notes: List<MeetingNote> = emptyList(),
        /** Zusatzregel hinter dem vorberechneten Anfang (Sprachnotiz: [NoteDoc.RULE]), null = keine. */
        noteRule: String? = null,
        progress: Progress,
    ): Result {
        // Englisch und Protokolle in der Originalsprache (Türkisch, Polnisch …): englische Prompts und Regeln
        // Aufgaben aus und Wortprotokoll: nichts zu schreiben
        if (!tasksOn && !wantSummary) return Result(Summary(), emptyList())
        if (language != Lang.DE) return EnglishProtocol(model, compactJson, language, tasksOn).generate(title, dateMillis, segments, speakers,
            wantSummary, agenda, openTasks, template, vocabulary, participants, custom, progress, highlights, notes,
            noteRule?.let { NoteDoc.RULE_EN })
        // Eigene Vorlage: Abschnitte stehen hinter dem vorberechneten Prompt-Anfang (der bleibt der von
        // „Allgemein“) und werden per Grammatik als feste Themen erzwungen. Eingebaute Vorlagen: wie bisher.
        val sections = custom?.usedSections.orEmpty()
        val base = custom?.base ?: template
        val names = speakers.associate { it.id to it.name }
        // Sprecherbezeichnungen ("Person 2"), deren Name aus direkter Anrede eindeutig folgt, mit Namen zeigen:
        // das Modell ordnet Aufgaben dann richtig zu ("[4] Frau Becker: Ja, das mache ich.")
        // Fremdsprachiges Transkript: zusätzlich Anrede in anderen Sprachen ("Pani Nowak", "Yılmaz Bey")
        val known = (if (crossLingual) ForeignNames.speakerNames(segments) + TranscriptRules.speakerNames(segments)
        else TranscriptRules.speakerNames(segments))
            .filterKeys { id -> names[id]?.let { DEFAULT_LABEL.matches(it) } ?: true }
        fun nameOf(id: Int) = known[id] ?: names[id] ?: "Person ${id + 1}"
        // Während der Aufnahme markierte Stellen kennzeichnen (ohne Markierungen bleibt der Prompt unverändert)
        val marked = highlightedSegments(segments, highlights)
        val lines = segments.mapIndexed { i, s -> "[$i] ${if (i in marked) MARK else ""}${nameOf(s.speakerId)}: ${s.text}" }
        val invited = participants.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val voices = segments.map { nameOf(it.speakerId) }.distinct()
        val date = SimpleDateFormat("EEEE, dd.MM.yyyy", Locale.GERMAN).format(Date(dateMillis))
        val notesBlock = MeetingContext.promptBlock(notes, segments, Lang.DE)
        val lateBlock = buildString {
            append(notesBlock)
            if (crossLingual) {
                append("\n").append(crossLingualRule(spoken, alsoSpoken))
                // Angeredete Personen ohne eigene Sprecherbezeichnung (z. B. Sprecher zusammengelegt): als mögliche Verantwortliche
                ForeignNames.addressedAll(segments).filter { n -> known.values.none { it.equals(n, true) } }
                    .takeIf { it.isNotEmpty() }?.let { append("\nIm Gespräch angeredet: ").append(it.joinToString(", ")) }
            }
        }.trim()
        val header = buildString {
            append("Besprechung: $title\nDatum: $date\nTeilnehmende: ${voices.joinToString(", ")}")
            if (invited.isNotEmpty()) append("\nTeilnehmende laut Einladung: ${invited.joinToString(", ")}")
            if (custom != null) append("\nArt: ${CustomTemplate.cleanTitle(custom.name)}")
            else if (template != ProtocolTemplate.ALLGEMEIN) append("\nArt: ${template.label}")
            if (vocabulary.isNotEmpty()) {
                append("\nRichtige Schreibweise von Namen und Fachbegriffen: ")
                append(vocabulary.take(60).joinToString(", "))
            }
            if (agenda.isNotEmpty()) {
                append("\nTagesordnung:\n")
                agenda.forEachIndexed { i, t -> append("TOP ${i + 1}: $t\n") }
            }
            if (openTasks.isNotEmpty()) {
                append("\nOffene Aufgaben aus früheren Besprechungen:\n")
                openTasks.forEach { append("${it.key}: ${it.text} (${it.owner})\n") }
            }
            // Notizen und Fotos (erkannter Text): begrenzt, hinter dem vorberechneten Anfang
            // Notizen, Fotos und Sprachwechsel-Hinweise: hängen vom Transkript ab, stehen hinter dem vorberechneten Anfang
            lateBlock.takeIf { it.isNotEmpty() }?.let { append("\n").append(it) }
        }.trimEnd()
        val rules = listOfNotNull(custom?.let { customRule(it) }, noteRule).joinToString("\n\n").ifEmpty { null }
        val head = templateHead(rules, header)
        // Protokoll in einem Durchgang: was sich bis zum Ende der Aufnahme noch ändern kann (Stimmen, Schreibweisen
        // aus dem Transkript, Notizen, Sprachwechsel), steht HINTER dem Transkript. So bleibt der Prompt-Anfang bis
        // tief ins Transkript gleich und kann schon während der Aufnahme eingelesen werden ([LlmVorlauf]).
        val split = splitHeader(title, date, voices, invited, custom, template, vocabulary, agenda, openTasks, lateBlock)
        val stableHead = templateHead(rules, split.first)

        // Platz für Systemprompt, Anweisungen und Antwort freihalten
        // Antwortlängen passend zum Kontext (bei 4k-Kontext sonst "Text zu lang")
        val ctx = model.contextSize
        // Sprachnotiz: kurzer Vermerk, Antwortlänge begrenzt (bestimmt am Handy fast die ganze Rechenzeit)
        val summaryMax = minOf(if (noteRule != null) NoteDoc.MAX_TOKENS else 2600, ctx / 3)
        val notesMax = minOf(1000, ctx / 5)
        val tasksMax = minOf(1400, ctx / 4)
        val reserve = summaryMax + 900 + model.countTokens(head)
        val budget = (model.contextSize - reserve).coerceAtLeast(1500)
        val chunks = chunk(lines, budget)

        val steps = (if (chunks.size > 1 && wantSummary) chunks.size else 0) +
            (if (wantSummary) 1 else chunks.size)
        var step = 0
        fun prog(text: String, inner: Float = 0f): Boolean =
            progress.update(((step + inner) / steps).coerceIn(0f, 1f), text)

        val extras = if (custom == null) extraRules(agenda.isNotEmpty(), openTasks.isNotEmpty(), template, marked.isNotEmpty())
        else extraRules(agenda.isNotEmpty() && sections.isEmpty(), openTasks.isNotEmpty(), ProtocolTemplate.ALLGEMEIN, marked.isNotEmpty())
        val sGrammar = (if (sections.isEmpty()) summaryGrammar
        else sectionsGrammar(sections).let { if (noteRule != null) NoteDoc.limitGrammar(it) else it })
            .let { if (tasksOn) it else withoutTasks(it) }
            .let { if (compactJson) compact(it) else it }
        val notesHeader = if (marked.isNotEmpty()) header + "\n" + HIGHLIGHT_NOTES_RULE else header
        val raws = mutableListOf<String>()
        if (wantSummary) {
            val single = chunks.size == 1
            val material = if (single) "Transkript:\n" + chunks[0] + split.second.let { if (it.isEmpty()) "" else "\n\n$it" } else {
                chunks.mapIndexed { i, c ->
                    val label = "Fasse Abschnitt ${i + 1} von ${chunks.size} zusammen …"
                    if (!prog(label)) throw LlmException("Abgebrochen")
                    val n = model.complete(SYSTEM, NOTES_PROMPT.format(notesHeader, i + 1, chunks.size, c),
                        notesMax, 0.2f, null, llmProgress { prog(label, it) })
                    step++
                    "Notizen zu Teil ${i + 1}:\n$n"
                }.joinToString("\n\n")
            }
            // Ein Durchgang für Protokoll UND Aufgaben (halbiert die Rechenzeit)
            val label = "Schreibe Protokoll und Aufgaben …"
            if (!prog(label)) throw LlmException("Abgebrochen")
            // Notizen vieler Abschnitte können zusammen zu lang werden: dann gleichmäßig kürzen
            var fitted = material
            val sHead = if (single) stableHead else head
            for (attempt in 0 until 12) {
                val tokens = model.countTokens(SYSTEM) + model.countTokens(SUMMARY_PROMPT.format(extras, sHead, fitted))
                if (tokens + summaryMax + 64 <= ctx) break
                fitted = shortenEvenly(fitted, 0.8)
            }
            // Messwerte für Sprachnotizen: Lesen (Prompt) und Schreiben (Antwort) getrennt, nur Zahlen
            val t0 = System.currentTimeMillis()
            var tWrite = 0L
            // Zeitproportionaler Fortschritt mit Restzeit (P2026-12-63) statt „Tokens / Höchstlänge“
            val eta = LlmEta(LlmEta.expectedAnswer(model.countTokens(fitted), summaryMax), max = summaryMax)
            val inner = LlmProgress { phase, done, total ->
                val st = eta.update(phase, done, total)
                progress.eta(st)
                prog(label, st.fraction)
            }
            // Zwischenstand fürs Anzeigen während des Schreibens umschließt alles (sonst ginge onText verloren)
            raws += model.completeCached(SYSTEM, SUMMARY_PROMPT.format(extras, sHead, fitted),
                summaryMax, 0.2f, sGrammar, previewProgress(LlmProgress { phase, done, total ->
                    if (phase != 0 && tWrite == 0L) tWrite = System.currentTimeMillis()
                    inner.onProgress(phase, done, total)
                }, segments.size, progress),
                fixedPart(SUMMARY_PROMPT, extras).let { if (noteRule != null && rules != null) noteCachePrefix(it, rules) else it })
            eta.finish()
            progress.eta(null)
            if (noteRule != null) runCatching {
                val end = System.currentTimeMillis()
                val w = if (tWrite == 0L) end else tWrite
                Timing.report("notiz_llm", "Prompt ${model.countTokens(SYSTEM) + model.countTokens(SUMMARY_PROMPT.format(extras, sHead, fitted))} " +
                    "Tokens, lesen ${(w - t0) / 1000.0} s, Antwort ${model.countTokens(raws.last())} Tokens, schreiben ${(end - w) / 1000.0} s")
            }
            step++
        } else {
            for ((i, c) in chunks.withIndex()) {
                val label = if (chunks.size > 1) "Ermittle Aufgaben (${i + 1}/${chunks.size}) …"
                else "Ermittle Aufgaben …"
                if (!prog(label)) throw LlmException("Abgebrochen")
                raws += model.completeCached(SYSTEM, TASKS_PROMPT.format(extras, header, c),
                    tasksMax, 0.0f, tasksGrammar, llmProgress { prog(label, it) }, fixedPart(TASKS_PROMPT, extras))
                step++
            }
        }

        val meetingDate = java.time.Instant.ofEpochMilli(dateMillis)
            .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val n = segments.size
        val mentioned = (segments.joinToString(" ") { it.text } + " " + (invited + vocabulary).joinToString(" ")).lowercase()
        var summary = if (wantSummary) runCatching { parseSummary(raws.first(), n) }.getOrElse { Summary() } else Summary()
        val commitments = TranscriptRules.commitments(segments)
        fun refine(list: List<TaskItem>) = list
            .map { it.copy(ref = checkRef(it.text, it.ref, segments, commitments)) }
            // Fremdsprachiges Transkript: die deutsche Frist steht so nicht darin, die Angabe des Modells gilt
            .map { t -> t.copy(due = if (crossLingual) crossLingualDue(t.due) else checkDue(t, segments, meetingDate)) }
            .map { it.copy(due = DateResolver.resolve(it.due, meetingDate)) }
            .map { it.copy(owner = resolveOwner(it.owner, it.ref, segments, ::nameOf, it.text, known, mentioned)) }
            .map { if (crossLingual) it.copy(owner = ForeignNames.owner(it.owner, it.text, segments, known, it.ref)) else it }
        // Abschrift einer bekannten offenen Aufgabe ohne Beleg im Gespräch: wird schon als offen geführt. Kleine
        // Modelle schreiben offene Aufgaben früherer Besprechungen auch mit fremdem Beleg ab ("Alle bis Ende der
        // Woche einladen [4]" in einer Fallbesprechung): Beleg ohne zwei gemeinsame Wörter zählt nicht. Gilt auch
        // für das gezielte Nachfassen unten (dort wurden Abschriften früher nicht verworfen).
        fun copied(t: TaskItem) = isCopiedOpenTask(t, openTasks, segments)
        // Einzelne Wörter ("Verschiedenes") sind keine Aufgaben
        var tasks = refine(raws.flatMap { r -> runCatching { parseTasks(r, n) }.getOrDefault(emptyList()) }
            .filter { it.text.trim().contains(' ') && !TranscriptRules.procedural(it.text) && !TOPIC_LIKE(it.text) })
            // Beleg berichtet nur Erledigtes ("habe ich organisiert") und enthält keine Zusage: keine Aufgabe
            .filterNot { t -> t.ref in segments.indices && commitments.none { it.ref == t.ref } &&
                TranscriptRules.reportedDone(t.text, segments[t.ref].text) }
            .filterNot(::copied)
            .takeIf { tasksOn }.orEmpty()

        // Aufgaben-Nachfassen ohne zusätzliche Modellrunde: Zusagen und Aufträge im Transkript, die keine
        // Aufgabe abdeckt (kleine Modelle übersehen sie oft), werden regelbasiert als Aufgabe formuliert.
        val pending = commitments.filter { c -> tasksOn && tasks.none { covers(it, c, segments) } }
            // Zusage als Antwort auf eine Bitte direkt davor: gehört zu dieser Bitte
            .filterNot { c -> c.kind == TranscriptRules.Kind.SELF && commitments.any { o ->
                o.kind == TranscriptRules.Kind.REQUEST && o.ref == c.ref - 1 &&
                    segments[o.ref].speakerId != segments[c.ref].speakerId } }
            .distinctBy { it.ref to it.sentence }
        if (pending.isNotEmpty()) {
            val extra = pending.map { c -> TaskItem(TranscriptRules.phraseTask(c.sentence), "offen", "offen", ref = c.ref) }
                .filter { it.text.split(' ').size >= 2 }
            // Erst nach der Zuständigen: "mir" in einer Bitte = wer bat ("Mir bitte die Angebote schicken" -> "Frau Albers
            // die Angebote schicken"), sonst hielte die Namensregel den Empfänger für zuständig
            tasks = tasks + refine(extra).map { t ->
                segments.getOrNull(t.ref)?.let { t.copy(text = TranscriptRules.ichBezug(t.text, nameOf(it.speakerId))) } ?: t
            }
        } else if (wantSummary && tasksOn && tasks.isEmpty()) {
            // Keine Aufgaben und keine erkennbaren Zusagen: zur Sicherheit gezielt nachfassen (nur Aufgaben, je Abschnitt)
            for (c in chunks) {
                if (!progress.update(0.97f, "Prüfe Aufgaben …")) throw LlmException("Abgebrochen")
                val r = model.completeCached(SYSTEM, TASKS_PROMPT.format(extras, header, c), tasksMax, 0.0f, tasksGrammar, null,
                    fixedPart(TASKS_PROMPT, extras))
                raws += r
                tasks = tasks + refine(runCatching { parseTasks(r, n) }.getOrDefault(emptyList())).filterNot(::copied)
            }
        }
        val doneKeys = mutableMapOf<String, Int>()
        raws.forEach { r -> runCatching { parseCompleted(r, n) }.getOrDefault(emptyList()).forEach { (k, ref) -> doneKeys.putIfAbsent(k, ref) } }
        if (openTasks.isNotEmpty()) {
            val open = openTasks.associate { it.key to it.text }
            // Vom Modell gemeldet, im Gespräch aber ausdrücklich noch offen: verwerfen
            doneKeys.keys.removeAll { k -> TranscriptRules.stillOpen(open[k] ?: "", segments) }
            TranscriptRules.completedFromTranscript(open, segments).forEach { (k, ref) -> doneKeys.putIfAbsent(k, ref) }
        }
        val completed = openTasks.filter { it.key in doneKeys }
        val finalTasks = dedupe(tasks).let { all ->
            // Gleiche Person, gleicher Gegenstand: die Aufgabe mit Zusage im Beleg ersetzt die ohne
            fun committed(t: TaskItem) = commitments.any { it.ref == t.ref }
            fun grounded(t: TaskItem) = segments.getOrNull(t.ref)?.let { (contentWords(t.text) intersect contentWords(it.text)).size } ?: 0
            all.filterNot { t -> !GENERIC.matches(t.owner) && !committed(t) && all.any { u -> u !== t &&
                u.owner.equals(t.owner, true) && committed(u) && TranscriptRules.sharedNouns(t.text, u.text).isNotEmpty() } }
                // Gleicher Beleg, gleiche Person: eine Formulierung ohne jeden Bezug zum Beleg weicht der passenden
                .let { kept -> kept.filterNot { t -> grounded(t) == 0 && kept.any { u -> u !== t && u.ref == t.ref &&
                    u.owner.equals(t.owner, true) && grounded(u) >= 2 } } }
        }
        // Team = Sprechende, Eingeladene und ausdrücklich Beauftragte. Verantwortliche aus der Modellausgabe zählen
        // nicht automatisch dazu: kleine Modelle tragen dort auch Klientinnen und Klienten ein.
        val assigned = TranscriptRules.staffNames(segments)
        val staff = (known.values + invited + assigned + finalTasks.map { it.owner }.filter { o -> known.values.any { it.equals(o, true) } })
            .flatMap { it.lowercase().split(' ') }.filter { it.length >= 3 && it !in setOf("frau", "herr", "person") }.toSet()
        if (wantSummary) {
            summary = if (sections.isEmpty()) refineSummary(summary, segments, agenda, base, finalTasks, staff)
            else alignSections(refineSummary(summary, segments, emptyList(), ProtocolTemplate.ALLGEMEIN, finalTasks, staff), sections)
            summary = MeetingContext.ensureHighlights(summary, segments, marked, finalTasks, Lang.DE)
        }
        val sensitive = (raws.flatMap { parseSensitive(it, voices + invited) } +
            (if (base.concernsClients)
                addressedClients(segments, finalTasks) else emptyList()) +
            TranscriptRules.addressesAndPhones(segments) +
            TranscriptRules.clientsByContext(segments, staff + doers(segments)) +
            (if (base.concernsClients)
                TranscriptRules.healthData(segments) else emptyList()))
            .filterNot { term -> term.lowercase().split(' ').filter { it.length >= 3 }.let { w -> w.isNotEmpty() && w.all { it in staff || it in setOf("frau", "herr", "herrn") } } }
            .distinctBy { it.lowercase() }
            .let { all -> all.filterNot { t -> all.any { u -> u != t && u.length > t.length &&
                Regex("(?<![\\p{L}])${Regex.escape(t.lowercase())}(?![\\p{L}])").containsMatchIn(u.lowercase()) } } }  // "Schulz" neben "Frau Schulz"
        // Klientin/Klient als Verantwortliche (kleine Modelle verwechseln Fall und Zuständige): neu ableiten
        val clientNames = sensitive.flatMap { it.lowercase().split(' ') }.filter { it.length >= 3 && it !in staff }.toSet()
        val ownedTasks = finalTasks.map { t ->
            val surname = t.owner.substringAfterLast(' ').lowercase()
            if (!GENERIC.matches(t.owner) && surname in clientNames)
                t.copy(owner = resolveOwner("offen", t.ref, segments, ::nameOf, t.text, known, mentioned)
                    .takeIf { it.substringAfterLast(' ').lowercase() !in clientNames } ?: "offen")
            else t
        }
        progress.update(1f, "Fertig")
        summary = ohneAufgabenBeschluesse(summary, ownedTasks)
        return Result(summary, ownedTasks, completed,
            completed.associate { it.taskId to (doneKeys[it.key] ?: -1) }, sensitive)
    }

    private fun llmProgress(onFraction: (Float) -> Boolean) = LlmProgress { phase, done, total ->
        // Lesen ~40 %, Schreiben ~60 % (grobe Schätzung)
        val f = if (phase == 0) 0.4f * done / total.coerceAtLeast(1)
        else 0.4f + 0.6f * (done.toFloat() / total.coerceAtLeast(1)).coerceAtMost(1f)
        onFraction(f)
    }

    /** Teilt Zeilen so auf, dass jeder Teil höchstens [budget] Tokens hat. */
    internal fun chunk(lines: List<String>, budget: Int): List<String> {
        val all = lines.joinToString("\n")
        if (model.countTokens(all) <= budget) return listOf(all)
        val chunks = mutableListOf<String>()
        val cur = StringBuilder()
        var curTokens = 0
        for (line in lines) {
            val t = model.countTokens(line) + 1
            if (curTokens + t > budget && cur.isNotEmpty()) {
                chunks += cur.toString().trim(); cur.clear(); curTokens = 0
            }
            cur.append(line).append('\n'); curTokens += t
        }
        if (cur.isNotEmpty()) chunks += cur.toString().trim()
        return chunks
    }

    companion object {
        const val SYSTEM = "Du bist ein erfahrener, sorgfältiger Protokollführer in deutschen " +
            "Unternehmen und Einrichtungen. Du schreibst sachlich, präzise und in korrektem " +
            "Deutsch. Du hältst dich strikt an das Transkript und erfindest nichts. Erkennbare " +
            "Fehler der automatischen Spracherkennung korrigierst du stillschweigend sinngemäß."

        val NOTES_PROMPT = """
%s

Hier ist Teil %d von %d des Transkripts. Notiere knapp in Stichpunkten:
- besprochene Themen mit den wesentlichen Aussagen (wer vertritt welche Position),
- Entscheidungen und Beschlüsse,
- offene Fragen,
- vereinbarte Aufgaben (wer, was, bis wann),
- Aussagen, dass frühere Aufgaben erledigt sind,
- Namen von Klienten, Patienten oder Bewohnern sowie Adressen und Diagnosen.
Behalte hinter jedem Stichpunkt die Zeilennummer aus dem Transkript in eckigen Klammern bei, z. B. [12]. Keine Einleitung.

Transkript:
%s
""".trimIndent()

        private const val CITE_RULE = """Quellenangabe: Setze an das Ende JEDES Punkts, Beschlusses, offenen Punkts und jeder Aufgabe die Nummer der Transkriptzeile, die ihn belegt, in eckigen Klammern, Muster: "<Aussage>. [8]"."""

        internal const val TASK_RULES = """Regeln für "aufgaben" (alles, was jemand erledigen soll oder zugesagt hat):
- "aufgabe": kurz und konkret, mit dem Verb am Ende, Muster: "<Gegenstand> <Verb> [Zeilennummer]".
- "verantwortlich": Name der Person, die die Aufgabe übernimmt, wie er im Gespräch fällt. Wird jemand mit "Frau …" oder "Herr …" angesprochen oder genannt, diesen Namen verwenden. Sagt jemand "mache ich" oder "ich kümmere mich", ist es die sprechende Person (Name vor dem Doppelpunkt). Unklar: "offen".
- "frist": die Zeitangabe GENAU so, wie sie im Gespräch genannt wurde (z. B. "Freitag", "Ende Januar", "15. Januar", "nächste Sitzung"). NICHT selbst in ein Datum umrechnen. Keine Angabe: "offen".
- Nur echte Aufgaben, nichts erfinden.
Regeln für "sensible_daten": Namen von Klienten, Patienten, Bewohnern oder anderen Personen, über die gesprochen wird (NICHT die Teilnehmenden), sowie Adressen, Telefonnummern, Geburtsdaten und Diagnosen, jeweils genau so geschrieben wie im Transkript. Leere Liste, wenn keine."""

        private const val AGENDA_RULE = """Tagesordnung: Gliedere "themen" nach der Tagesordnung, Titel jeweils "TOP 1: …", "TOP 2: …". Nicht besprochene TOPs trotzdem aufführen mit dem einzigen Punkt "Nicht besprochen.". Zusätzliche Themen danach unter "Sonstiges"."""

        /** Kennzeichnung einer während der Aufnahme markierten Transkriptzeile. */
        const val MARK = "[MARKIERT] "
        private val MARK_TAG = Regex("\\s*\\[MARKIERT]")

        private const val HIGHLIGHT_RULE = """Markierte Stellen: Mit "[MARKIERT]" gekennzeichnete Stellen hat die Nutzerin oder der Nutzer während der Aufnahme als besonders wichtig markiert. Ihr Inhalt muss im Protokoll berücksichtigt werden, ohne etwas hinzuzuerfinden."""

        private const val HIGHLIGHT_NOTES_RULE = """Mit "[MARKIERT]" gekennzeichnete Zeilen wurden als besonders wichtig markiert: Beginne Stichpunkte, die darauf beruhen, ebenfalls mit "[MARKIERT]"."""

        private const val FOLLOWUP_RULE = """Regeln für "erledigte_aufgaben": Kennungen (z. B. "A2 [14]") der offenen Aufgaben aus früheren Besprechungen, von denen im Gespräch gesagt wird, dass sie erledigt sind, jeweils mit der belegenden Zeilennummer. Nur bei klarer Aussage. Leere Liste, wenn keine."""

        internal fun templateRule(t: ProtocolTemplate): String? = when (t) {
            ProtocolTemplate.ALLGEMEIN -> null
            ProtocolTemplate.DIENSTBESPRECHUNG -> """Vorlage Dienstbesprechung: Gliedere "themen" nach Bereichen wie "Informationen", "Organisation und Dienstplan", "Termine", "Sonstiges" (nur Bereiche, die vorkamen; passende eigene Titel erlaubt). Termine immer mit Datum bzw. Zeitangabe nennen."""
            ProtocolTemplate.FALLBESPRECHUNG -> """Vorlage Fallbesprechung: Je besprochenem Fall (Klient, Patient, Bewohner) ein Thema mit dem Titel "Fall: <Name oder Kürzel wie im Gespräch>". Punkte, soweit besprochen, in dieser Reihenfolge und mit diesen Anfängen: "Ausgangslage: …", "Einschätzung: …", "Vereinbarte Maßnahmen: …", "Nächste Überprüfung: …". Fachlich und wertschätzend formulieren, keine Vermutungen."""
            ProtocolTemplate.UEBERGABE -> """Vorlage Übergabe: Je Person (Klient, Patient, Bewohner) ein Thema mit dem Namen als Titel. Punkte, soweit genannt: "Befinden: …", "Besonderheiten: …", "Pflege/Medikation: …", "Für den nächsten Dienst: …". Allgemeine Informationen unter dem Titel "Allgemein". Kurz und eindeutig."""
            ProtocolTemplate.VEREINSSITZUNG -> """Vorlage Vereinssitzung: Formales Sitzungsprotokoll. Erstes Thema "Eröffnung und Formalien" (Begrüßung, Beschlussfähigkeit, Genehmigung der Tagesordnung und des letzten Protokolls), soweit erwähnt. Jede Abstimmung gehört in "beschluesse" im Format "<Beschlusstext> – Abstimmung: X Ja, Y Nein, Z Enthaltungen, angenommen." bzw. "… einstimmig angenommen." oder "… abgelehnt.". Zahlen nur, wenn sie genannt wurden."""
            ProtocolTemplate.GREMIENSITZUNG -> """Vorlage Betriebsrats-/MAV-Sitzung: Formale Sitzungsniederschrift. Erstes Thema "Eröffnung und Formalien" (ordnungsgemäße Ladung, Anwesenheit, Beschlussfähigkeit, Genehmigung der Tagesordnung und der letzten Niederschrift), soweit erwähnt. Danach je Tagesordnungspunkt ein Thema. Jeder Beschluss gehört in "beschluesse" im Format "<Beschlusstext> – Abstimmung: X Ja, Y Nein, Z Enthaltungen, angenommen." bzw. "… einstimmig angenommen." oder "… abgelehnt.". Bei beteiligungspflichtigen Maßnahmen (z. B. Einstellung, Versetzung, Kündigung, Betriebs- oder Dienstvereinbarung) die Entscheidung des Gremiums nennen: Zustimmung, Zustimmungsverweigerung mit Grund oder Einwendungen. Zahlen und Gründe nur, wenn sie genannt wurden."""
            ProtocolTemplate.HILFEPLANGESPRAECH -> """Vorlage Hilfeplangespräch (§ 36 SGB VIII): Themen mit diesen Titeln, soweit besprochen: "Ausgangslage und Verlauf", "Sichtweisen der Beteiligten", "Ziele", "Vereinbarte Hilfen", "Zuständigkeiten", "Nächster Termin". Ziele konkret und überprüfbar, Hilfen mit Art und Umfang, Zuständigkeiten mit Name oder Stelle, den nächsten Termin mit Datum bzw. Zeitangabe. Das Kind bzw. die jugendliche Person nur mit Vornamen oder Kürzel wie im Gespräch nennen. Fachlich und wertschätzend formulieren, keine Vermutungen."""
            ProtocolTemplate.TEAMSITZUNG -> """Vorlage Teamsitzung: Ein Thema je besprochenem Punkt, in zeitlicher Reihenfolge, mit kurzem sachlichem Titel. Absprachen, die für alle gelten, gehören in "beschluesse". Termine immer mit Datum bzw. Zeitangabe nennen."""
            ProtocolTemplate.ELTERNGESPRAECH -> """Vorlage Elterngespräch: Themen mit diesen Titeln, soweit besprochen: "Anlass", "Sichtweise der Fachkräfte", "Sichtweise der Eltern", "Vereinbarungen", "Nächster Termin". Sichtweisen getrennt und neutral wiedergeben. Jede Vereinbarung auch in "beschluesse". Wertschätzend formulieren, keine Bewertung von Eltern oder Kind."""
            ProtocolTemplate.TELEFONAT -> """Vorlage Telefonat/Gesprächsnotiz: Gespräch zwischen zwei Personen. Themen mit diesen Titeln, soweit besprochen: "Anlass und Anliegen", "Besprochene Punkte", "Absprachen", "Rückruf und nächste Schritte". Bei jeder Aussage und Zusage klar angeben, welche der beiden Personen sie macht. Telefonnummern, Termine und Fristen genau so übernehmen, wie sie genannt wurden."""
            ProtocolTemplate.SUPERVISION -> """Vorlage Supervision: Je Fall oder Anliegen ein Thema mit dem Titel "Fall: <Kürzel>" bzw. "Anliegen: <kurzer Titel>". Punkte, soweit besprochen: "Fragestellung: …", "Erkenntnisse: …", "Nächste Schritte: …". Klienten, Patienten und Bewohner nie mit vollem Namen, nur mit Kürzel (z. B. "Frau M."). Persönliches aus dem Team nur sinngemäß und ohne Wertung."""
        }

        private const val CUSTOM_RULE_HEAD = """Gliedere "themen" genau in diese Abschnitte, in dieser Reihenfolge und mit genau diesen Titeln:"""

        private const val CUSTOM_RULE_TAIL = """Je Abschnitt alle passenden Punkte aus dem Gespräch als vollständige, knappe Sätze. Wurde zu einem Abschnitt nichts gesagt: "punkte": []. Was in keinen Abschnitt passt, danach als weiteres Thema mit eigenem Titel."""

        /** Titel des Ersatzthemas, wenn das Modell keine Themen liefert ([refineSummary]). */
        const val FALLBACK_TOPIC = "Besprechung"

        /** Punkt eines Vorlagen-Abschnitts, zu dem im Gespräch nichts gesagt wurde. */
        const val NO_ENTRY = "Keine Angaben."

        /**
         * Regel einer eigenen Vorlage (null ohne Abschnitte). Steht im Prompt vor den Kopfdaten, also hinter dem
         * vorberechneten Anfang ([fixedPart]): eigene Vorlagen erzeugen keinen eigenen Prompt-Cache.
         */
        internal fun customRule(t: CustomTemplate): String? {
            val secs = t.usedSections
            if (secs.isEmpty()) return null
            return buildString {
                append("Vorlage „").append(CustomTemplate.cleanTitle(t.name)).append("“: ").append(CUSTOM_RULE_HEAD)
                secs.forEachIndexed { i, sec ->
                    append('\n').append(i + 1).append(". \"").append(sec.title).append('"')
                    if (sec.hint.isNotEmpty()) append(": ").append(sec.hint)
                }
                append('\n').append(CUSTOM_RULE_TAIL)
            }
        }

        /**
         * Kopfdaten getrennt nach Beständigkeit: (vor dem Transkript, steht schon zu Beginn der Aufnahme fest;
         * hinter dem Transkript, kann sich bis zum Ende noch ändern: Stimmen, Schreibweisen, Notizen).
         */
        internal fun splitHeader(title: String, date: String, voices: List<String>, invited: List<String>,
                                 custom: CustomTemplate?, template: ProtocolTemplate, vocabulary: List<String>,
                                 agenda: List<String>, openTasks: List<OpenTask>, notesBlock: String): Pair<String, String> {
            val stable = buildString {
                append("Besprechung: $title\nDatum: $date")
                if (invited.isNotEmpty()) append("\nTeilnehmende laut Einladung: ${invited.joinToString(", ")}")
                if (custom != null) append("\nArt: ${CustomTemplate.cleanTitle(custom.name)}")
                else if (template != ProtocolTemplate.ALLGEMEIN) append("\nArt: ${template.label}")
                if (agenda.isNotEmpty()) {
                    append("\nTagesordnung:\n")
                    agenda.forEachIndexed { i, t -> append("TOP ${i + 1}: $t\n") }
                }
                if (openTasks.isNotEmpty()) {
                    append("\nOffene Aufgaben aus früheren Besprechungen:\n")
                    openTasks.forEach { append("${it.key}: ${it.text} (${it.owner})\n") }
                }
            }.trimEnd()
            val late = buildString {
                append("Teilnehmende: ${voices.joinToString(", ")}")
                if (vocabulary.isNotEmpty()) {
                    append("\nRichtige Schreibweise von Namen und Fachbegriffen: ")
                    append(vocabulary.take(60).joinToString(", "))
                }
                if (notesBlock.isNotEmpty()) append("\n").append(notesBlock)
            }.trimEnd()
            return stable to late
        }

        /**
         * Zwischenstand aus einer noch unvollständigen Antwort: nur fertig geschriebene Teile (abgeschnitten hinter
         * dem letzten vollständigen Element, [repairJson]). Aufgaben mit festen Kennungen (stabile Anzeige).
         * null, wenn noch nichts Fertiges da ist. [english]: englische Schlüssel ([EnglishProtocol]).
         */
        fun previewOf(raw: String, segmentCount: Int = Int.MAX_VALUE, english: Boolean = false): ProtocolPreview? {
            val summary = runCatching {
                if (english) EnglishProtocol.parseSummary(raw, segmentCount) else parseSummary(raw, segmentCount)
            }.getOrDefault(Summary())
            val tasks = runCatching {
                if (english) EnglishProtocol.parseTasks(raw, segmentCount) else parseTasks(raw, segmentCount)
            }.getOrDefault(emptyList()).mapIndexed { i, t -> t.copy(id = "vorschau-$i") }
            if (summary.isEmpty && summary.decisions.isEmpty() && tasks.isEmpty()) return null
            return ProtocolPreview(summary, tasks)
        }

        /** Rückruf fürs Schreiben, der zusätzlich den Zwischenstand an [sink] meldet (nur bei Änderungen). */
        internal fun previewProgress(inner: LlmProgress, segmentCount: Int, sink: Progress, english: Boolean = false): LlmProgress {
            var last: ProtocolPreview? = null
            return LlmTextProgress(inner) { raw ->
                val p = previewOf(raw, segmentCount, english)
                if (p != null && p != last) {
                    last = p
                    sink.preview(p)
                }
            }
        }

        /** Vorlagen-Regel vor den Kopfdaten (ohne Regel: nur die Kopfdaten, wie bei eingebauten Vorlagen). */
        internal fun templateHead(rule: String?, header: String): String = if (rule == null) header else "$rule\n\n$header"

        /**
         * Protokoll-Grammatik einer eigenen Vorlage: zuerst die Abschnitte mit festem Titel in fester
         * Reihenfolge (Punkte dürfen leer sein), danach beliebig viele weitere Themen.
         */
        internal fun sectionsGrammar(sections: List<TemplateSection>): String {
            val themen = SUMMARY_GRAMMAR.lines().first { it.startsWith("themen ::=") }
            val fixed = sections.indices.joinToString(" \",\\n    \" ") { "abschnitt${it + 1}" }
            val rule = buildString {
                append("themen ::= \"[\\n    \" ").append(fixed).append(" (\",\\n    \" thema)* \"\\n  ]\"")
                sections.forEachIndexed { i, sec ->
                    append("\nabschnitt").append(i + 1)
                    append(" ::= \"{\\n      \\\"titel\\\": \\\"").append(sec.title)
                    append("\\\",\\n      \\\"punkte\\\": \" punktliste \"\\n    }\"")
                }
            }
            return SUMMARY_GRAMMAR.replace(themen, rule)
        }

        /**
         * Protokoll in die Abschnitte der Vorlage bringen: Themen mit Abschnittstitel (auch doppelte) dort
         * zusammenführen, fehlende oder leere Abschnitte mit [NO_ENTRY], weitere Themen danach.
         */
        internal fun alignSections(s: Summary, sections: List<TemplateSection>): Summary {
            fun key(t: String) = t.lowercase().trim().trimEnd(':', '.').trim()
            val points = sections.map { mutableListOf<String>() }
            val refs = sections.map { mutableListOf<Int>() }
            val rest = mutableListOf<Topic>()
            for (t in s.topics) {
                val i = sections.indexOfFirst { key(it.title) == key(t.title) }
                if (i < 0) { if (t.points.isNotEmpty()) rest += t; continue }
                t.points.forEachIndexed { j, p -> if (p.isNotBlank()) { points[i] += p; refs[i] += t.refAt(j) } }
            }
            val fixed = sections.mapIndexed { i, sec ->
                if (points[i].isEmpty()) Topic(sec.title, listOf(NO_ENTRY), listOf(-1)) else Topic(sec.title, points[i], refs[i])
            }
            return s.copy(topics = fixed + rest)
        }

        /** Gleichbleibender Anfang eines Prompts: Vorlagentext vor dem ersten %s plus Regeln (alles vor den Kopfdaten). */
        internal fun fixedPart(template: String, extras: String): String =
            template.substringBefore("%s") + extras

        /**
         * Stufen für den Prompt-Cache (durch \u001f getrennt): der Anfang bis zum Ende der Aufgabenregeln ist bei
         * allen Vorlagen, Tagesordnungen und Folgesitzungen gleich und wird vorab berechnet ([LlmPrewarm]);
         * dahinter die volle Variante. Das Modell lädt die längste vorhandene Stufe.
         */
        fun cacheLevels(fixed: String): String {
            // Bereits gestuft (Sprachnotiz, [noteCachePrefix]): gemeinsamen Anfang davorsetzen, Rest behalten
            if ('\u001f' in fixed) return cacheLevels(fixed.substringBefore('\u001f')).substringBefore('\u001f')
                .let { if (it.length < fixed.substringBefore('\u001f').length) it + "\u001f" + fixed else fixed }
            for (rules in listOf(TASK_RULES, EnglishProtocol.TASK_RULES)) {
                val i = fixed.indexOf(rules)
                if (i >= 0 && i + rules.length < fixed.length) return fixed.substring(0, i + rules.length) + "\u001f" + fixed
            }
            return fixed
        }

        /**
         * Cache-Stufen einer Sprachnotiz: der Anfang wie bei jedem Protokoll, dazu eine Stufe mit Vorlagen- und
         * Notiz-Regel (je Arbeitsfeld gleich, ca. 300 Tokens). Sie steht im Prompt direkt hinter dem Anfang
         * ([templateHead]) und wird nach der ersten Notiz bzw. der Vorberechnung nur noch geladen.
         */
        fun noteCachePrefix(fixed: String, rules: String): String = "$fixed\u001f$fixed\n\n$rules"

        /**
         * „Aufgaben erkennen“ aus: die Grammatik gibt "aufgaben": [] fest vor (wird vorgespult, nicht geschrieben).
         * Der Prompt bleibt gleich, damit Vorberechnung und Vorlauf weiter passen.
         */
        fun withoutTasks(grammar: String): String = grammar.replace("\" tasks tail", "[]\" tail")

        internal fun extraRules(hasAgenda: Boolean, hasOpenTasks: Boolean,
                                template: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN,
                                hasHighlights: Boolean = false): String = buildString {
            append(TASK_RULES)
            templateRule(template)?.let { append("\n").append(it) }
            if (hasAgenda) append("\n").append(AGENDA_RULE)
            append("\n").append(if (hasOpenTasks) FOLLOWUP_RULE else "\"erledigte_aufgaben\": immer leere Liste.")
            if (hasHighlights) append("\n").append(HIGHLIGHT_RULE)
            append("\n").append(CITE_RULE)
        }

        // Reihenfolge: gleichbleibende Anweisungen zuerst (werden vorberechnet geladen), dann Kopfdaten und Material
        val SUMMARY_PROMPT = """
Erstelle aus dem Material am Ende ein professionelles Ergebnisprotokoll als JSON:
- "zusammenfassung": 3 bis 5 Sätze, worum es ging und was herauskam (ohne Quellenangabe).
- "themen": die besprochenen Themen in zeitlicher Reihenfolge. Je Thema ein kurzer "titel" und 2 bis 6 "punkte" mit Ergebnissen, Argumenten und Zahlen (vollständige, knappe Sätze).
- "beschluesse": Entscheidungen, die die Runde getroffen hat, und jede Abstimmung mit ihrem Ergebnis (angenommen/abgelehnt). Reine Aufgabenverteilungen gehören NICHT hierher, sondern zu "aufgaben". Leere Liste, wenn keine.
- "offene_punkte": ungeklärte Fragen und vertagte Themen. Leere Liste, wenn keine.
- "aufgaben", "erledigte_aufgaben", "sensible_daten": siehe Regeln.

%s

%s

%s
""".trimIndent()

        val TASKS_PROMPT = """
Extrahiere alle Aufgaben, die im Gespräch am Ende vereinbart, zugesagt oder jemandem zugewiesen wurden, als JSON. Keine Aufgaben: "aufgaben": []

%s

%s

Transkript:
%s
""".trimIndent()

        /*
         * Grammatiken mit fester Form (Einrückung zwei Leerzeichen, wie das Modell sie von sich aus meist
         * schreibt). Feste Form heißt: Schlüssel, Einrückung und Klammern sind an fast jeder Stelle eindeutig
         * vorgegeben, und llm_jni.cpp spult sie vor, statt sie Token für Token erzeugen zu lassen
         * (etwa 30 % weniger Rechendurchgänge beim Schreiben). Kompakt: [compact] (eine Zeile).
         */
        private val JSON_STRING = """
string ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4}) )* "\""
strlist ::= "[]" | "[\n    " string (",\n    " string)* "\n  ]"
punktliste ::= "[]" | "[\n        " string (",\n        " string)* "\n      ]"
tasks ::= "[]" | "[\n    " task (",\n    " task)* "\n  ]"
task ::= "{\n      \"aufgabe\": " string ",\n      \"verantwortlich\": " string ",\n      \"frist\": " string "\n    }"
tail ::= ",\n  \"erledigte_aufgaben\": " strlist ",\n  \"sensible_daten\": " strlist
""".trimIndent()

        /** Dieselbe Grammatik in einer Zeile: Komma bzw. Doppelpunkt mit einem Leerzeichen als Trenner. */
        internal fun compact(grammar: String) = grammar.replace(Regex("""(,?)\\n *""")) { if (it.groupValues[1].isEmpty()) "" else ", " }

        val SUMMARY_GRAMMAR = """
root ::= "{\n  \"zusammenfassung\": " string ",\n  \"themen\": " themen ",\n  \"beschluesse\": " strlist ",\n  \"offene_punkte\": " strlist ",\n  \"aufgaben\": " tasks tail "\n}"
themen ::= "[\n    " thema (",\n    " thema)* "\n  ]"
thema ::= "{\n      \"titel\": " string ",\n      \"punkte\": " punktliste "\n    }"
""".trimIndent() + "\n" + JSON_STRING

        val TASKS_GRAMMAR = """
root ::= "{\n  \"aufgaben\": " tasks tail "\n}"
""".trimIndent() + "\n" + JSON_STRING

        private val ADDRESS = Regex("\\b(Frau|Herr|Herrn)\\s+(?:Dr\\.\\s+)?([A-ZÄÖÜ][\\p{L}-]{1,30})")
        private val TASK_NAME = Regex("(?<!für |mit |von |bei |an |zu |über |um |gegen |ohne |und )\\b(Frau|Herr)\\s+(?:Dr\\.\\s+)?([A-ZÄÖÜ][\\p{L}-]{1,30})")
        private val STAFF_ACTION = Regex("\\b(?:Frau|Herr)\\s+(?:Dr\\.\\s+)?([A-ZÄÖÜ][\\p{L}-]{1,30})\\s+(?:übernimmt|organisiert|beantragt|kümmert sich|klärt|erstellt|bestellt|fordert|ruft|schreibt|meldet|prüft|kontaktiert|informiert|vereinbart|besorgt|holt|plant|dokumentiert|trägt)(?![\\p{L}])")
        /** Stichpunkt statt Aufgabe ("Insulintherapie - Basalinsulin abends …"): Gliederungszeichen, kein Verb im Infinitiv */
        internal fun TOPIC_LIKE(text: String): Boolean = Regex("\\s[-–+]\\s").containsMatchIn(text) &&
            !Regex("(?:^|\\s)\\p{Ll}\\p{L}+(?:en|ern|eln)\\b").containsMatchIn(text) &&
            !Regex("^\\p{L}+(?:en|ern|eln)\\b").containsMatchIn(text.trim())

        /** "Person 2: …", "Frau Kaiser: …" – Sprecherzeile aus dem Transkript übernommen */
        private val SPEAKER_PREFIX = Regex("^\\s*(?:Person \\d+|Sprecher(?:in)? \\d+|(?:Frau|Herr)\\s+(?:Dr\\.\\s+)?[A-ZÄÖÜ][\\p{L}-]{1,30})\\s*:\\s*")
        private val DEFAULT_LABEL = Regex("^(Person|Sprecher(in)?) \\d+$")
        private val GENERIC = Regex("^(Person \\d+|Sprecher(in)? \\d+|offen|unklar|unbekannt|keine angabe|niemand|alle|alle beteiligten|alle mitarbeitenden|das team|team|ich|sie|du|wir|er|ihr|-|n/?a|)$", RegexOption.IGNORE_CASE)

        /**
         * Fall- und Übergabebesprechungen: angesprochene Personen ("Herr Krüger", "Frau Lehmann"), die
         * keine Aufgabe übernehmen, sind in der Regel Klientinnen und Klienten. Sie werden als sensibel
         * vorgeschlagen, auch wenn das Sprachmodell sie nicht meldet (kleine Modelle tun das selten).
         */
        private fun doers(segments: List<Segment>): Set<String> =
            segments.flatMap { seg -> STAFF_ACTION.findAll(seg.text).map { it.groupValues[1].lowercase() }.toList() }.toSet()

        internal fun addressedClients(segments: List<Segment>, tasks: List<TaskItem>): List<String> {
            val staff = tasks.flatMap { t -> ADDRESS.findAll(t.owner).map { it.groupValues[2].lowercase() }.toList() +
                t.owner.split(' ').map { it.lowercase() } }.toSet()
            // Wer eine Aufgabe übernimmt ("Frau Schmidt beantragt …", "Herr Neumann übernimmt …"), gehört zum Team
            val doers = segments.flatMap { seg -> STAFF_ACTION.findAll(seg.text).map { it.groupValues[1].lowercase() }.toList() }.toSet()
            return segments.flatMap { seg -> ADDRESS.findAll(seg.text).map { it.groupValues[2] }.toList() }
                .filter { it.lowercase() !in staff && it.lowercase() !in doers }
                .distinctBy { it.lowercase() }
        }

        /**
         * Kleine Modelle setzen als Verantwortliche oft die Sprecherbezeichnung ("Person 2") statt des
         * gemeinten Namens. Ist die Angabe unbestimmt (oder ein Name, der im Gespräch nicht vorkommt), wird
         * die zuständige Person aus dem Beleg abgeleitet: Name in der Aufgabe, Selbstverpflichtung oder Bitte
         * im passenden Satz ([TranscriptRules.ownerFromRef]), Anrede im Beleg oder im Beitrag davor, zuletzt
         * die per Anrede erkannte Sprecherbezeichnung ([known]). Findet sich nichts, bleibt die Angabe.
         */
        /** „Frau Fuchs, ich“: „ich“ in einer Aufzählung ist die sprechende Person des Belegs (wie ich_ersetzen). */
        internal fun ichErsetzen(owner: String, ref: Int, segments: List<Segment>, nameOf: (Int) -> String): String {
            val ich = setOf("ich", "mir", "mich")
            val parts = owner.split(Regex(",|\\bund\\b")).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size < 2 || parts.none { it.lowercase() in ich }) return owner
            val me = segments.getOrNull(ref)?.let { nameOf(it.speakerId) } ?: ""
            val out = mutableListOf<String>()
            for (p in parts) {
                val q = if (p.lowercase() in ich) me else p
                if (q.isNotEmpty() && out.none { it.equals(q, true) }) out += q
            }
            return out.joinToString(", ").ifEmpty { owner }
        }

        internal fun resolveOwner(owner: String, ref: Int, segments: List<Segment>,
                                  nameOf: (Int) -> String, taskText: String = "",
                                  known: Map<Int, String> = emptyMap(), mentioned: String? = null): String {
            val o = ichErsetzen(owner.trim(), ref, segments, nameOf)
            val invented = !GENERIC.matches(o) && mentioned != null &&
                o.split(' ').filter { it.length >= 3 && it.lowercase() !in setOf("frau", "herr", "herrn", "dr.") }
                    .let { w -> w.isNotEmpty() && w.none { mentioned.contains(it.lowercase()) } }
            if (!GENERIC.matches(o) && !invented) {
                // Belegsatz weist ausdrücklich jemand anderem zu: der Beleg gewinnt
                val explicit = TranscriptRules.explicitOwner(ref, segments, known, taskText)
                return if (explicit != null && !explicit.equals(o, true) &&
                    explicit.substringAfterLast(' ').lowercase() !in o.lowercase()) explicit else o
            }
            // Name steht in der Aufgabe selbst ("Herr Wagner klärt die Telefonanlage"), nicht als Empfänger ("für Herrn X")
            TASK_NAME.find(taskText.substringBefore("("))?.takeIf { m ->
                m.range.first == 0 || TranscriptRules.assignedName(taskText.substring(m.range.first)) != null
            }?.let { m -> return "${m.groupValues[1]} ${m.groupValues[2]}" }
            val labelId = Regex("^Person (\\d+)$").find(o)?.groupValues?.get(1)?.toInt()?.minus(1)
            if (ref in segments.indices) {
                // Beleg: Anrede/Zuweisung, Selbstverpflichtung oder Bitte im passenden Satz
                TranscriptRules.ownerFromRef(ref, segments, known, nameOf, taskText)?.let { return it }
                // Genannte Sprecherbezeichnung hat selbst zugesagt: beibehalten
                if (labelId != null && TranscriptRules.selfCommittedNear(labelId, ref, segments))
                    return known[labelId] ?: o
                for (i in listOf(ref, ref - 1)) {
                    val seg = segments.getOrNull(i) ?: continue
                    val m = ADDRESS.find(seg.text) ?: continue
                    val name = (if (m.groupValues[1] == "Herrn") "Herr" else m.groupValues[1]) + " " + m.groupValues[2]
                    // Wer spricht, meint mit der Anrede jemand anderen
                    if (nameOf(seg.speakerId).equals(name, ignoreCase = true) ||
                        known[seg.speakerId].equals(name, ignoreCase = true)) continue
                    return name
                }
            }
            // Sprecherbezeichnung, deren Name aus der Anrede bekannt ist
            labelId?.let { id -> known[id]?.let { return it } }
            return o
        }

        /**
         * Beleg einer Aufgabe prüfen: fehlt er oder teilt er kein Wort mit der Aufgabe, den passendsten Beitrag
         * nehmen. Passt eine Zusage/ein Auftrag deutlich (zwei Wörter) und der Beleg enthält keinen, die Zusage.
         */
        /**
         * Aufgabe ist (fast) wortgleich mit einer offenen Aufgabe früherer Besprechungen (zwei gemeinsame Wörter) und
         * hat im aktuellen Transkript keine Grundlage: kein Beleg, oder der Beleg teilt keine zwei Wörter (auch Namen,
         * Zahlen) mit ihr. Sprachunabhängig: eine abgeschriebene deutsche Aufgabe passt nicht zu einem fremdsprachigen
         * Beleg.
         */
        internal fun isCopiedOpenTask(t: TaskItem, openTasks: List<OpenTask>, segments: List<Segment>): Boolean =
            openTasks.any { (words(it.text) intersect words(t.text)).size >= 2 } &&
                (t.ref !in segments.indices || (contentWords(t.text) intersect contentWords(segments[t.ref].text)).size < 2)

        internal fun checkRef(taskText: String, ref: Int, segments: List<Segment>,
                              commitments: List<TranscriptRules.Commitment> = emptyList()): Int {
            val own = if (ref in segments.indices) (words(taskText) intersect words(segments[ref].text)).size else 0
            val best = locateRef(taskText, segments)
            val bestScore = if (best >= 0) (words(taskText) intersect words(segments[best].text)).size else 0
            var r = if (ref !in segments.indices) best
            // Nachbarzeile vertauscht: ein anderer Beitrag passt deutlich besser (zwei Wörter mehr)
            else if (own > 0 && bestScore < own + 2) ref
            else best.takeIf { it >= 0 } ?: ref
            val w = words(taskText)
            fun shared(c: TranscriptRules.Commitment) = w.count { c.sentence.lowercase().contains(it) }
            if (commitments.none { it.ref == r && shared(it) >= 1 }) {
                commitments.filter { shared(it) >= 2 }.maxByOrNull { shared(it) }?.let { r = it.ref }
                    // Ohne Beleg: genau eine Zusage mit einem gemeinsamen Wort ("Kundendienst")
                    ?: if (r !in segments.indices) commitments.filter { shared(it) >= 1 }.map { it.ref }.distinct()
                        .singleOrNull()?.let { r = it }
                    // Beleg ist die Frage davor ("Gibt es einen Zuschuss?"), der Auftrag folgt direkt danach
                    else commitments.firstOrNull { it.ref == r + 1 && shared(it) >= 1 }?.let { r = it.ref }
            }
            return r
        }

        /**
         * Frist einer Aufgabe: Angabe des Modells, wenn sie im Beleg (oder direkt davor/danach) vorkommt,
         * sonst eine eindeutige "bis …"-Angabe aus dem Beleg, sonst "offen". Zahlwörter werden zu Ziffern.
         */
        private val PAST_DUE = Regex("\\b(?:vorgestern|gestern|letzte[nrs]?\\s+(?:woche|monat)|vergangene[nrs]?)\\b", RegexOption.IGNORE_CASE)

        /** Kopfdaten-Zeile: Transkript in [spoken] (bei Sprachwechsel auch in [also]), Protokoll auf Deutsch. */
        fun crossLingualRule(spoken: Lang, also: List<Lang> = emptyList()): String {
            val all = (listOf(spoken) + also).distinct()
            val names = if (all.size == 1) "Sprache des Transkripts: ${spoken.german}"
            else "Sprachen des Transkripts: " + all.dropLast(1).joinToString(", ") { it.german } + " und " + all.last().german
            return "$names. Schreibe das gesamte Protokoll auf Deutsch; Namen bleiben, wie sie im Gespräch genannt werden."
        }

        /** Frist eines deutschen Protokolls aus fremdsprachigem Transkript: Vergangenes und Leeres werden „offen“. */
        internal fun crossLingualDue(due: String): String {
            val d = due.trim()
            return if (d.isEmpty() || PAST_DUE.containsMatchIn(d)) "offen" else TranscriptRules.normalizeDue(d)
        }

        internal fun checkDue(t: TaskItem, segments: List<Segment>, meeting: java.time.LocalDate): String {
            // Vergangenes ist keine Frist
            if (PAST_DUE.containsMatchIn(t.due)) return checkDue(t.copy(due = "offen"), segments, meeting)
            val seg = segments.getOrNull(t.ref) ?: return t.due.takeIf { d -> d == "offen" ||
                TranscriptRules.dueSupported(d, segments.joinToString(" ") { it.text }) }
                ?.let { TranscriptRules.normalizeDue(it) } ?: "offen"
            val context = (t.ref - 1..t.ref + 1).mapNotNull { segments.getOrNull(it)?.text }.joinToString(" ")
            if (t.due != "offen" && TranscriptRules.dueSupported(t.due, context))
                return TranscriptRules.normalizeDue(TranscriptRules.expandMonth(t.due, context))
            val sentence = sentenceFor(t.text, seg.text)
            // Kurze Antwort direkt danach ("Mache ich bis Mittwoch.")
            val answer = segments.getOrNull(t.ref + 1)?.takeIf {
                it.speakerId != seg.speakerId && it.text.length < 60 && TranscriptRules.isConfirmation(it.text)
            }
            // Zeitangaben ohne "bis" nur aus dem Teil, der die Aufgabe enthält ("…, bitte auf X achten")
            val own = sentence.substringAfterLast(" bitte ", sentence)
            return TranscriptRules.deadlineFromRef(sentence, meeting)
                ?: TranscriptRules.deadlineFromRef(seg.text, meeting)
                ?: answer?.let { TranscriptRules.deadlineFromRef(it.text, meeting) }
                ?: TranscriptRules.softDeadline(t.text.substringBefore("("))
                ?: TranscriptRules.softDeadline(own)
                ?: answer?.let { TranscriptRules.softDeadline(it.text) }
                ?: TranscriptRules.eventDeadline(sentence)
                ?: "offen"
        }

        /** Deckt die Aufgabe die Zusage ab? Beleg daneben und ein gemeinsames Wort, oder zwei gemeinsame Wörter. */
        internal fun covers(t: TaskItem, c: TranscriptRules.Commitment, segments: List<Segment>): Boolean {
            // Wortanfänge auch innerhalb von Zusammensetzungen ("reserv" in "Busreservierung")
            val sentence = c.sentence.lowercase()
            // Ausdrücklich jemand anderem zugewiesen ("Frau Albers übernimmt …"): eigene Aufgabe
            // Auftrag mit eigener Frist, die die Aufgabe nicht trägt: nur bei deutlicher Übereinstimmung abgedeckt
            val strict = t.due == "offen" && TranscriptRules.deadlineFromRef(c.sentence, java.time.LocalDate.of(2000, 1, 3)) != null
            if (t.ref != c.ref && TranscriptRules.assignee(c.sentence)?.substringAfterLast(' ')?.lowercase()
                    ?.let { it !in t.owner.lowercase() } == true) return false
            val shared = contentWords(t.text).count { sentence.contains(it) }
            return shared >= 2 || (!strict && shared >= 1 && t.ref in (c.ref - 1)..(c.ref + 1))
        }

        /** Der Satz eines Beitrags, der die meisten Wörter mit der Aufgabe teilt (sonst der ganze Beitrag). */
        internal fun sentenceFor(taskText: String, segText: String): String {
            val sentences = TranscriptRules.sentences(segText).filter { it.isNotBlank() }
            if (sentences.size <= 1) return segText
            val w = words(taskText)
            val best = sentences.maxByOrNull { (words(it) intersect w).size } ?: return segText
            return if ((words(best) intersect w).isEmpty()) segText else best
        }

        /**
         * Regelbasierte Nacharbeit am Protokoll: Abstimmungsergebnisse in die Beschlüsse, Themen nach
         * Tagesordnung, Fall-Gliederung bei Fallbesprechungen mit genau einer besprochenen Person.
         */
        internal fun refineSummary(summary: Summary, segments: List<Segment>, agenda: List<String>,
                                   template: ProtocolTemplate, tasks: List<TaskItem> = emptyList(),
                                   staff: Set<String> = emptySet()): Summary {
            var s = summary
            // Kein Thema geliefert (kleine Modelle bei kurzen Gesprächen): die Zusammenfassung als einziges Thema,
            // damit das Protokoll nie ohne Gliederung bleibt
            if (s.topics.isEmpty() && s.overview.isNotBlank()) {
                val points = TranscriptRules.sentences(s.overview.trim()).map { it.trim() }.filter { it.isNotEmpty() }
                s = s.copy(topics = listOf(Topic(FALLBACK_TOPIC, points, points.map { -1 })))
            }
            val votes = TranscriptRules.detectVotes(segments)
            if (votes.isNotEmpty()) {
                val (d, r) = TranscriptRules.mergeVotes(s.decisions, s.decisionRefs, votes)
                s = s.copy(decisions = d, decisionRefs = r)
            }
            // Ausdrücklich gefasste Beschlüsse ("Dann beschließen wir: …"), die im Protokoll fehlen
            TranscriptRules.explicitDecisions(segments).forEach { (text, ref) ->
                val st = TranscriptRules.stems(text)
                if (s.decisions.none { (TranscriptRules.stems(it) intersect st).size >= 2 })
                    s = s.copy(decisions = s.decisions + text, decisionRefs = s.decisions.indices.map { s.decisionRefs.getOrElse(it) { -1 } } + ref)
            }
            if (agenda.isNotEmpty()) s = s.copy(topics = TranscriptRules.alignAgenda(s.topics, agenda))
            if (template == ProtocolTemplate.FALLBESPRECHUNG && s.topics.isNotEmpty() && s.topics.none { it.title.startsWith("Fall") }) {
                // Nur eindeutig: genau eine angesprochene Person, die keine Aufgabe übernimmt und nicht teilnimmt
                val client = addressedClients(segments, tasks).filter { c -> staff.none { it.contains(c.lowercase()) } }.singleOrNull()
                if (client != null) {
                    val m = segments.firstNotNullOfOrNull { Regex("\\b(Herrn?|Frau)\\s+$client\\b").find(it.text) }
                    val who = m?.let { "${if (it.groupValues[1] == "Herrn") "Herr" else it.groupValues[1]} $client" } ?: client
                    s = s.copy(topics = s.topics.map { t ->
                        t.copy(title = if (t.title.contains(client)) "Fall: ${t.title}" else "Fall: $who – ${t.title}") })
                }
            }
            return s
        }

        /** Kürzt jeden Absatz (durch Leerzeile getrennt) auf [factor] seiner Länge, an Zeilengrenzen. */
        internal fun shortenEvenly(text: String, factor: Double): String =
            text.split("\n\n").joinToString("\n\n") { part ->
                val keep = (part.length * factor).toInt()
                if (part.length <= keep) part
                else part.take(keep).let { t -> t.substring(0, t.lastIndexOf('\n').takeIf { it > keep / 2 } ?: t.length) }
            }

        /** Wörter ohne Personennamen ("Frau Becker" verbindet keine Aufgabe mit einer Zusage) */
        private fun contentWords(t: String) = words(ADDRESS.replace(t, " "))
        private val WORD = Regex("[\\p{L}\\d]{4,}")
        private val STOP = setOf("bitte", "sich", "sind", "wird", "werden", "noch", "dann", "auch", "eine",
            "einen", "einer", "dass", "diese", "dieser", "nicht", "habe", "haben", "kann", "können", "sollen")

        private fun words(t: String) = WORD.findAll(t.lowercase()).map { it.value.take(6) }
            .filter { it !in STOP }.toSet()

        /**
         * Fehlt die Quellenangabe einer Aufgabe, wird der Redebeitrag mit den meisten gemeinsamen
         * Wörtern als Beleg gesetzt (mindestens zwei, Wortanfänge verglichen). Sonst -1.
         */
        internal fun locateRef(taskText: String, segments: List<Segment>): Int {
            val w = words(taskText)
            if (w.size < 2) return -1
            var best = -1; var bestScore = 1
            segments.forEachIndexed { i, s ->
                val score = words(s.text).count { it in w }
                if (score > bestScore) { best = i; bestScore = score }
            }
            return best
        }

        // ------------------------------------------------------------ Parsing

        private val REF = Regex("\\s*\\[(\\d{1,5})(?:\\s*[,;–-]\\s*\\d{1,5})*]")
        // Vom Muster im Prompt abgeschrieben statt ausgefüllt (kleines Modell: "… bis Freitag [Zeilennummer]")
        private val PLACEHOLDER = Regex("\\s*\\[(?i:zeilennummer|zeilen-nr\\.?|zeile|nr\\.?|nummer|quelle)]")

        /** Trennt Quellenangaben "[12]" vom Text. Rückgabe: (Text ohne Angaben, erster gültiger Index). */
        fun splitRef(raw: String, segmentCount: Int): Pair<String, Int> {
            var ref = -1
            REF.findAll(raw).forEach { m ->
                val idx = m.groupValues[1].toInt()
                if (ref < 0 && idx in 0 until segmentCount) ref = idx
            }
            // Kennzeichnung markierter Stellen übernimmt das Modell manchmal in die Antwort: entfernen
            val text = raw.replace(REF_NACH_PUNKT, "").replace(MARK_TAG, "").replace(REF, "").replace(PLACEHOLDER, "").replace(Regex("\\s+([.,;:!?])"), "$1").trim()
                // „… beschlossen. [3].“ → nach dem Entfernen der Zeilennummer kein doppelter Punkt („..“, aber „…“ bleibt)
                .replace(Regex("(?<!\\.)\\.\\.(?!\\.)|\\.{4,}"), ".")
            return text to ref
        }

        /** „eingeführt. [3]. [4].“ → „eingeführt.“ (wie generator.py) */
        private val REF_NACH_PUNKT = Regex("(?<=\\.)(?:\\s*\\[\\d{1,5}(?:\\s*[,;–-]\\s*\\d{1,5})*]\\s*\\.)+")

        private fun JSONArray?.strings(): List<String> =
            if (this == null) emptyList()
            else (0 until length()).map { optString(it).trim() }.filter { it.isNotEmpty() }

        private fun jsonObject(raw: String): JSONObject {
            val s = raw.indexOf('{'); val e = raw.lastIndexOf('}')
            if (s >= 0 && e > s) runCatching { return JSONObject(raw.substring(s, e + 1)) }
            // Abgeschnittene Antwort (Token-Grenze erreicht, Modell hat sich wiederholt): reparieren
            if (s >= 0) repairJson(raw.substring(s))?.let { r -> runCatching { return JSONObject(r) } }
            throw LlmException("Ungültige Antwort des Sprachmodells")
        }

        /**
         * Schneidet eine abgebrochene JSON-Antwort hinter dem letzten vollständigen Element ab und
         * schließt alle offenen Klammern. null, wenn nichts Brauchbares übrig bleibt.
         */
        internal fun repairJson(raw: String): String? {
            val stack = ArrayDeque<Char>()
            var inString = false; var escape = false
            var cut = -1; var cutStack: List<Char> = emptyList()
            for ((i, c) in raw.withIndex()) {
                if (inString) {
                    if (escape) escape = false
                    else if (c == '\\') escape = true
                    else if (c == '"') inString = false
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> stack.addLast(c)
                    '}', ']' -> {
                        if (stack.isEmpty()) break
                        stack.removeLast()
                        if (stack.isEmpty()) return raw.substring(0, i + 1)
                        cut = i; cutStack = stack.toList()
                    }
                    ',' -> if (stack.isNotEmpty()) { cut = i - 1; cutStack = stack.toList() }
                }
            }
            if (cut < 0) return null
            val sb = StringBuilder(raw.substring(0, cut + 1).trimEnd().trimEnd(','))
            for (open in cutStack.reversed()) sb.append(if (open == '{') '}' else ']')
            return sb.toString()
        }

        fun parseSummary(raw: String, segmentCount: Int = Int.MAX_VALUE): Summary {
            val o = jsonObject(raw)
            val themen = o.optJSONArray("themen") ?: JSONArray()
            fun split(list: List<String>) = list.map { splitRef(it, segmentCount) }
            val decisions = split(o.optJSONArray("beschluesse").strings())
            val open = split(o.optJSONArray("offene_punkte").strings())
            return Summary(
                overview = splitRef(o.optString("zusammenfassung"), 0).first,
                topics = (0 until themen.length()).mapNotNull {
                    val t = themen.optJSONObject(it) ?: return@mapNotNull null
                    val pts = split(t.optJSONArray("punkte").strings())
                    Topic(splitRef(t.optString("titel"), 0).first, pts.map { p -> p.first },
                        pts.map { p -> p.second })
                }.filter { it.title.isNotEmpty() },
                decisions = decisions.map { it.first },
                openPoints = open.map { it.first },
                decisionRefs = decisions.map { it.second },
                openPointRefs = open.map { it.second },
            )
        }

        fun parseTasks(raw: String, segmentCount: Int = Int.MAX_VALUE): List<TaskItem> {
            val arr = jsonObject(raw).optJSONArray("aufgaben") ?: return emptyList()
            return (0 until arr.length()).mapNotNull {
                val t = arr.optJSONObject(it) ?: return@mapNotNull null
                val (text, ref) = splitRef(t.optString("aufgabe"), segmentCount)
                    .let { (x, r) -> x.replace(SPEAKER_PREFIX, "").replaceFirstChar { c -> c.uppercase() } to r }
                if (text.isEmpty()) return@mapNotNull null
                fun norm(v: String) = splitRef(v, 0).first.ifEmpty { "offen" }.let {
                    if (it.equals("unbekannt", true) || it == "-" || it.equals("n/a", true) ||
                        it.equals("keine", true)) "offen" else it
                }
                TaskItem(text, norm(t.optString("verantwortlich")), norm(t.optString("frist")), ref = ref)
            }
        }

        /** "A2 [14]" -> ("A2", 14) */
        fun parseCompleted(raw: String, segmentCount: Int = Int.MAX_VALUE): List<Pair<String, Int>> =
            runCatching { jsonObject(raw).optJSONArray("erledigte_aufgaben").strings() }
                .getOrDefault(emptyList())
                .mapNotNull { s ->
                    val key = Regex("\\bA\\d{1,3}\\b").find(s)?.value ?: return@mapNotNull null
                    key to splitRef(s.replace(key, ""), segmentCount).second
                }

        fun parseSensitive(raw: String, participants: List<String> = emptyList()): List<String> {
            val people = participants.map { it.lowercase() }.toSet()
            return runCatching { jsonObject(raw).optJSONArray("sensible_daten").strings() }
                .getOrDefault(emptyList())
                .map { splitRef(it, 0).first.trim().trim('"', '„', '“') }
                .filter { it.length >= 3 && it.lowercase() !in people }
                .filterNot { it.lowercase().startsWith("person ") }
        }

        /** Entfernt doppelte Aufgaben (gleicher Kern-Text). */
        private val LANGES_NOMEN = Regex("(?<![\\p{L}])[A-ZÄÖÜ][a-zäöüß]{7,}")

        /** Beschluss, der nur eine erfasste Aufgabe wiederholt („Herr Brandt sendet die Angebote bis morgen“ neben der
         *  Aufgabe „Angebote übermitteln – Herr Brandt“): steht schon bei den Aufgaben (Abstimmungen bleiben). */
        internal fun ohneAufgabenBeschluesse(summary: Summary, tasks: List<TaskItem>): Summary {
            if (summary.decisions.isEmpty() || tasks.isEmpty()) return summary
            val keep = mutableListOf<String>(); val refs = mutableListOf<Int>()
            summary.decisions.forEachIndexed { i, d ->
                val low = d.lowercase()
                val nouns = LANGES_NOMEN.findAll(d).map { it.value.lowercase() }.toSet()
                val dup = "abstimmung" !in low && tasks.any { t ->
                    val last = t.owner.trim().split(Regex("\\s+")).last().lowercase()
                    !GENERIC.matches(t.owner.trim()) && last.length >= 3 &&
                        Regex("(?<![\\p{L}])${Regex.escape(last)}(?![\\p{L}])").containsMatchIn(low) &&
                        (nouns intersect LANGES_NOMEN.findAll(t.text).map { it.value.lowercase() }.toSet()).isNotEmpty()
                }
                if (!dup) { keep += d; refs += summary.decisionRefs.getOrElse(i) { -1 } }
            }
            return if (keep.size == summary.decisions.size) summary else summary.copy(decisions = keep, decisionRefs = refs)
        }

        private val FRIST_ENDE = Regex(",?\\s+(?:spätestens\\s+)?bis\\s+((?:(?!bis(?![\\p{L}\\d_]))[^\\s,;:]+\\s*){1,5}?)[.!]?$",
            RegexOption.IGNORE_CASE)
        private val FRIST_WORT = Regex(
            "(?:(?<![\\p{L}\\d_])(?:montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag|januar|februar|märz|april|" +
                "mai|juni|juli|august|september|oktober|november|dezember|woche|wochenende|monats?|monatsende|jahresende|" +
                "quartals?|sitzung|besprechung|termin|treffen|morgen|übermorgen|heute|früh|mittag|abend|vormittag|" +
                "nachmittag|uhr)|(?<![\\p{L}\\d_])\\d{1,2}\\.(?:\\d{1,2}\\.(?:\\d{2,4})?)?|(?<![\\p{L}\\d_])kw\\s*\\d{1,2})$")
        private val VON = Regex("(?<![\\p{L}\\d_])(?:von|vom|zwischen)\\s+\\S+$", RegexOption.IGNORE_CASE)

        /** „Möbelangebote einholen bis Freitag“ mit Frist Fr., 11.12.: die Frist steht schon daneben, der Titel endet
         *  vor „bis …“. Nur bei erkannter Frist und einer Zeitangabe nach „bis“ („Seite 1 bis 3“ bleibt). Wie Python. */
        fun ohneFristImTitel(t: TaskItem): TaskItem {
            if (t.due.trim().lowercase() in setOf("", "offen")) return t
            val m = FRIST_ENDE.find(t.text) ?: return t
            val f = m.groupValues[1].trim().replace(Regex("(?:(?<=\\p{L})\\.|!)$"), "").lowercase()
            if (!FRIST_WORT.containsMatchIn(f)) return t
            val rest = t.text.substring(0, m.range.first).trimEnd(' ', ',')
            if (rest.trim().split(Regex("\\s+")).size < 2 || VON.containsMatchIn(rest)) return t
            return t.copy(text = rest)
        }

        fun dedupe(tasks: List<TaskItem>): List<TaskItem> {
            fun key(t: TaskItem) = t.text.lowercase().replace(Regex("[^a-zäöüß0-9 ]"), "")
                .split(" ").filter { it.length > 3 }.toSet()
            val out = mutableListOf<TaskItem>()
            for (t in tasks.map(::ohneFristImTitel)) {
                val k = key(t)
                val dup = out.indexOfFirst {
                    if (andere(t, it)) return@indexOfFirst false
                    val o = key(it)
                    val inter = (k intersect o).size
                    val union = (k union o).size.coerceAtLeast(1)
                    val j = inter.toFloat() / union
                    // gleiche Person und gleiche Frist: schon die Hälfte gleicher Wörter ist dieselbe Aufgabe
                    val same = t.owner.equals(it.owner, true) && t.due == it.due && t.due != "offen" &&
                        !GENERIC.matches(t.owner.trim())
                    // … oder drei gleiche Kernwörter außer dem Namen (wie generator.py)
                    val kern = (k intersect o) - t.owner.lowercase().split(" ").toSet()
                    j >= 0.6f || (same && (j >= 0.4f && union >= 5 || kern.size >= 3)) || gleicherBeleg(t, it, k, o)
                }
                if (dup < 0) out += t
                else if (out[dup].owner == "offen" && t.owner != "offen") out[dup] = t
                else if (out[dup].due == "offen" && t.due != "offen" && out[dup].owner.equals(t.owner, true)) out[dup] = t
            }
            return out
        }

        private val ANREDE_NAME = Regex("\\b(?:Frau|Herrn?)\\s+([A-ZÄÖÜ][\\p{L}]+)")

        /** „Bericht für Herrn Alt schreiben“ / „… für Herrn Berg …“: verschiedene Personen, zwei Aufgaben (wie generator.py). */
        private fun andere(t: TaskItem, o: TaskItem): Boolean {
            val a = ANREDE_NAME.findAll(t.text).map { it.groupValues[1].lowercase() }.toSet()
            val b = ANREDE_NAME.findAll(o.text).map { it.groupValues[1].lowercase() }.toSet()
            return a.isNotEmpty() && b.isNotEmpty() && a != b
        }

        /** Zwei Aufgaben aus demselben Satz für dieselbe Person mit demselben Kern sind eine. */
        private fun gleicherBeleg(t: TaskItem, o: TaskItem, k: Set<String>, ok: Set<String>): Boolean {
            if (t.ref < 0 || t.ref != o.ref || !t.owner.trim().equals(o.owner.trim(), true)) return false
            if (t.owner.trim().lowercase() in setOf("offen", "alle", "team", "unklar", "unbekannt", "")) return false
            return ((k intersect ok) - setOf("frau", "herr", "herrn")).size >= 2
        }
    }
}
