package de.protokollki.data

/**
 * Bearbeiten von Hand: Transkript (Text ändern, überall ersetzen, Absatz teilen, zusammenführen),
 * Protokoll (Überblick, Themen, Beschlüsse, offene Punkte) und Aufgaben. Reine Funktionen auf [Meeting].
 *
 * Geänderte Teile tragen den Merker `edited`, damit „Neu erstellen“ sie erhalten kann ([keepEdited]).
 * Quellenbelege (Index eines Redebeitrags) werden beim Teilen und Zusammenführen mitgeführt.
 *
 * Die PC-Version (pc/pkpc/edits.py) arbeitet gleich; gemeinsame Prüffälle in
 * app/src/test/resources/bearbeiten_faelle.json.
 */
object ManualEdit {

    /** Text eines Redebeitrags ersetzen (leer = unverändert). */
    fun editSegmentText(m: Meeting, index: Int, text: String): Meeting {
        val seg = m.segments.getOrNull(index) ?: return m
        val t = text.trim()
        if (t.isEmpty() || t == seg.text.trim()) return m
        return m.copy(segments = m.segments.mapIndexed { i, s -> if (i == index) s.copy(text = t, edited = true) else s })
    }

    // ------------------------------------------------------------ Überall ersetzen

    /** Fundstellen von „Überall ersetzen“: im Transkript und in Protokoll/Aufgaben. */
    data class Matches(val transcript: Int, val protocol: Int) {
        val total get() = transcript + protocol
    }

    /**
     * Suchmuster: Groß-/Kleinschreibung egal; [wholeWord] = nur ganze Wörter (kein Buchstabe oder
     * Ziffer direkt davor oder danach). Gleiche Regel wie edits.py (_pattern).
     */
    fun pattern(find: String, wholeWord: Boolean): Regex? {
        val f = find.trim()
        if (f.isEmpty()) return null
        val core = Regex.escape(f)
        return Regex(if (wholeWord) "(?<![\\p{L}\\p{N}])$core(?![\\p{L}\\p{N}])" else core, RegexOption.IGNORE_CASE)
    }

    /** Anzahl der Stellen, die sich ändern würden (genau gleich geschriebene zählen nicht). */
    private fun countIn(text: String, rx: Regex, repl: String): Int =
        rx.findAll(text).count { it.value != repl }

    fun count(m: Meeting, find: String, repl: String, wholeWord: Boolean = true): Matches {
        val rx = pattern(find, wholeWord) ?: return Matches(0, 0)
        val r = repl.trim()
        val tr = m.segments.sumOf { countIn(it.text, rx, r) }
        val pr = protocolTexts(m).sumOf { countIn(it, rx, r) }
        return Matches(tr, pr)
    }

    private fun protocolTexts(m: Meeting): List<String> {
        val s = m.summary
        return listOf(s.overview) + s.topics.flatMap { listOf(it.title) + it.points } + s.decisions + s.openPoints +
            m.tasks.flatMap { listOf(it.text, it.owner) }
    }

    /**
     * Alle Vorkommen von [find] in Transkript, Protokoll und Aufgaben durch [repl] ersetzen.
     * Geänderte Redebeiträge gelten als bearbeitet. Protokollstellen werden nur korrigiert, nicht als
     * bearbeitet markiert: ein neu erstelltes Protokoll übernimmt die Korrektur ohnehin aus dem Transkript.
     */
    fun replaceAll(m: Meeting, find: String, repl: String, wholeWord: Boolean = true): Meeting {
        val rx = pattern(find, wholeWord) ?: return m
        val r = repl.trim()
        fun f(t: String): String = rx.replace(t) { if (it.value == r) it.value else r }
        val s = m.summary
        return m.copy(
            segments = m.segments.map { seg ->
                val n = f(seg.text)
                if (n == seg.text) seg else seg.copy(text = n, edited = true)
            },
            summary = s.copy(
                overview = f(s.overview),
                topics = s.topics.map { it.copy(title = f(it.title), points = it.points.map(::f)) },
                decisions = s.decisions.map(::f),
                openPoints = s.openPoints.map(::f),
            ),
            tasks = m.tasks.map { it.copy(text = f(it.text), owner = f(it.owner)) },
        )
    }

    // ------------------------------------------------------------ Teilen / Zusammenführen

    /**
     * Schnittstelle in [text] an der Cursorposition [pos]: steht der Cursor mitten in einem Wort,
     * gilt der Wortanfang. Ergebnis: Index in [text].
     */
    fun splitPoint(text: String, pos: Int): Int {
        var p = pos.coerceIn(0, text.length)
        fun word(c: Char) = c.isLetterOrDigit()
        while (p > 0 && p < text.length && word(text[p - 1]) && word(text[p])) p--
        return p
    }

    /** Ob [text] an [pos] in zwei nicht leere Teile geteilt werden kann. */
    fun canSplit(text: String, pos: Int): Boolean {
        val p = splitPoint(text, pos)
        return text.substring(0, p).isNotBlank() && text.substring(p).isNotBlank()
    }

    /**
     * Redebeitrag [index] an Position [pos] seines (ggf. neuen) Texts [text] teilen, z. B. bei einem
     * übersehenen Sprecherwechsel. Der Zeitpunkt der Teilung wird anteilig nach Zeichen geschätzt
     * (Wortzeiten werden nicht gespeichert); der zweite Teil gehört [speakerId] (null = gleiche Person).
     * Quellenbelege auf spätere Beiträge rücken um eins weiter.
     */
    fun splitSegment(m: Meeting, index: Int, text: String, pos: Int, speakerId: Int? = null, newName: String? = null): Meeting {
        val seg = m.segments.getOrNull(index) ?: return m
        val p = splitPoint(text, pos)
        val a = text.substring(0, p).trim()
        val b = text.substring(p).trim()
        if (a.isEmpty() || b.isEmpty()) return m
        val t = splitTime(seg.start, seg.end, a.length, b.length)
        val sid = speakerId ?: seg.speakerId
        val first = seg.copy(end = t, text = a, edited = true)
        val second = seg.copy(start = t, text = b, speakerId = sid, edited = true)
        val segs = m.segments.take(index) + first + second + m.segments.drop(index + 1)
        var speakers = m.speakers
        if (speakers.none { it.id == sid } && sid != seg.speakerId) {
            speakers = speakers + Speaker(sid, newName?.trim()?.ifEmpty { null } ?: "Person ${sid + 1}")
        }
        return remapRefs(m.copy(segments = segs, speakers = speakers)) { r -> if (r > index) r + 1 else r }
    }

    /** Zeitpunkt der Teilung: anteilig nach Zeichenzahl, auf 1/100 s gerundet (wie edits.py). */
    fun splitTime(start: Float, end: Float, lenA: Int, lenB: Int): Float {
        val total = lenA + lenB
        if (total <= 0 || end <= start) return start
        val t = start + (end - start) * lenA / total
        return Math.round(t * 100.0) / 100f
    }

    /**
     * Redebeitrag [index] an den vorigen anhängen (gleiche Person wie der vorige). Belege auf den
     * angehängten Beitrag zeigen danach auf den zusammengeführten, spätere rücken um eins zurück.
     */
    fun mergeWithPrevious(m: Meeting, index: Int): Meeting {
        if (index <= 0 || index >= m.segments.size) return m
        val prev = m.segments[index - 1]
        val cur = m.segments[index]
        val merged = prev.copy(
            end = maxOf(prev.end, cur.end),
            text = listOf(prev.text.trim(), cur.text.trim()).filter { it.isNotEmpty() }.joinToString(" "),
            edited = true,
        )
        val segs = m.segments.take(index - 1) + merged + m.segments.drop(index + 1)
        val used = segs.map { it.speakerId }.toSet()
        val speakers = m.speakers.filter { it.id in used }
        return remapRefs(m.copy(segments = segs, speakers = speakers)) { r -> if (r >= index) r - 1 else r }
    }

    /** Alle Quellenbelege (Themenpunkte, Beschlüsse, offene Punkte, Aufgaben, Folgeaufgaben) umrechnen. */
    private fun remapRefs(m: Meeting, f: (Int) -> Int): Meeting {
        fun g(r: Int) = if (r < 0) r else f(r)
        val s = m.summary
        return m.copy(
            summary = s.copy(
                topics = s.topics.map { it.copy(refs = it.refs.map(::g)) },
                decisionRefs = s.decisionRefs.map(::g),
                openPointRefs = s.openPointRefs.map(::g),
            ),
            tasks = m.tasks.map { it.copy(ref = g(it.ref)) },
            followUps = m.followUps.map { it.copy(ref = g(it.ref)) },
        )
    }

    // ------------------------------------------------------------ Protokoll

    /** Eine bearbeitbare Zeile mit ihrem Quellenbeleg (-1 = keiner). */
    data class Line(val text: String, val ref: Int = -1)

    private fun lines(texts: List<String>, refs: List<Int>) = texts.mapIndexed { i, t -> Line(t, refs.getOrElse(i) { -1 }) }
    private fun List<Line>.clean() = map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() }

    fun topicLines(t: Topic): List<Line> = lines(t.points, t.refs)
    fun decisionLines(s: Summary): List<Line> = lines(s.decisions, s.decisionRefs)
    fun openPointLines(s: Summary): List<Line> = lines(s.openPoints, s.openPointRefs)

    fun setOverview(m: Meeting, text: String): Meeting {
        val t = text.trim()
        if (t == m.summary.overview.trim()) return m
        return m.copy(summary = m.summary.copy(overview = t, overviewEdited = true))
    }

    /** Thema [index] ändern; index außerhalb = neues Thema am Ende. Leerer Titel und keine Punkte = löschen. */
    fun setTopic(m: Meeting, index: Int, title: String, points: List<Line>): Meeting {
        val p = points.clean()
        val t = title.trim()
        val topics = m.summary.topics.toMutableList()
        if (t.isEmpty() && p.isEmpty()) return deleteTopic(m, index)
        val topic = Topic(t, p.map { it.text }, p.map { it.ref }, edited = true)
        if (index in topics.indices) {
            val old = topics[index]
            if (old.title == topic.title && old.points == topic.points && old.refs.take(old.points.size) == topic.refs) return m
            topics[index] = topic
        } else topics += topic
        return m.copy(summary = m.summary.copy(topics = topics))
    }

    fun deleteTopic(m: Meeting, index: Int): Meeting {
        if (index !in m.summary.topics.indices) return m
        return m.copy(summary = m.summary.copy(topics = m.summary.topics.filterIndexed { i, _ -> i != index }))
    }

    /** Thema [from] an die Stelle [to] verschieben (Reihenfolge = Gliederung im Export). */
    fun moveTopic(m: Meeting, from: Int, to: Int): Meeting {
        val topics = m.summary.topics
        if (from !in topics.indices || to !in topics.indices || from == to) return m
        val list = topics.toMutableList()
        val t = list.removeAt(from)
        list.add(to, t.copy(edited = true))
        return m.copy(summary = m.summary.copy(topics = list))
    }

    fun setDecisions(m: Meeting, lines: List<Line>): Meeting {
        val l = lines.clean()
        val s = m.summary
        if (l == decisionLines(s)) return m
        return m.copy(summary = s.copy(decisions = l.map { it.text }, decisionRefs = l.map { it.ref }, decisionsEdited = true))
    }

    fun setOpenPoints(m: Meeting, lines: List<Line>): Meeting {
        val l = lines.clean()
        val s = m.summary
        if (l == openPointLines(s)) return m
        return m.copy(summary = s.copy(openPoints = l.map { it.text }, openPointRefs = l.map { it.ref }, openPointsEdited = true))
    }

    // ------------------------------------------------------------ Aufgaben

    /** Aufgabe mit [task].id ersetzen oder (unbekannte id) am Ende anlegen. Leerer Text = löschen. */
    fun setTask(m: Meeting, task: TaskItem): Meeting {
        val text = task.text.trim()
        if (text.isEmpty()) return deleteTask(m, task.id)
        val t = task.copy(
            text = text,
            owner = task.owner.trim().ifEmpty { "offen" },
            due = task.due.trim().ifEmpty { "offen" },
        )
        val i = m.tasks.indexOfFirst { it.id == t.id }
        if (i < 0) return m.copy(tasks = m.tasks + t.copy(edited = true))
        val old = m.tasks[i]
        if (old.copy(edited = false) == t.copy(edited = false)) return m
        // Nur der Status geändert: kein Inhalt von Hand bearbeitet
        val contentChanged = old.text != t.text || old.owner != t.owner || old.due != t.due
        val n = t.copy(edited = old.edited || contentChanged, doneNote = if (t.done) t.doneNote else null)
        return m.copy(tasks = m.tasks.mapIndexed { j, x -> if (j == i) n else x })
    }

    fun deleteTask(m: Meeting, id: String): Meeting = m.copy(tasks = m.tasks.filterNot { it.id == id })

    /**
     * Vorschläge für „Verantwortlich“: Namen der Sprecher (ohne „Person n“), Teilnehmende,
     * Leitung und Protokollführung, Verantwortliche bisheriger Aufgaben.
     */
    fun ownerSuggestions(m: Meeting): List<String> {
        val generic = Regex("^(Person|Speaker) \\d+$")
        return (m.speakers.map { it.name } + m.participants + listOf(m.chair, m.minuteTaker) + m.tasks.map { it.owner })
            .map { it.trim() }
            .filter { it.isNotEmpty() && !generic.matches(it) && it.lowercase() !in setOf("offen", "open") }
            .distinctBy { it.lowercase() }
    }

    // ------------------------------------------------------------ Neu erstellen

    /** Alle Merker für Handänderungen im Protokoll entfernen („Alles neu erstellen“). */
    fun clearProtocolEdits(m: Meeting): Meeting {
        val s = m.summary
        return m.copy(
            summary = s.copy(
                topics = s.topics.map { it.copy(edited = false) },
                overviewEdited = false, decisionsEdited = false, openPointsEdited = false,
            ),
            tasks = m.tasks.map { it.copy(edited = false) },
        )
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * Neues Protokoll ([summary], [tasks]) mit den von Hand geänderten Teilen aus [old] zusammenführen:
     * geänderter Überblick, geänderte Beschluss-/Punktlisten und geänderte Themen und Aufgaben bleiben,
     * alles andere kommt neu. Ein geändertes Thema ersetzt ein neues mit gleichem Titel, sonst steht es
     * an seiner bisherigen Stelle. Gleiche Regel wie edits.py (keep_edited).
     */
    fun keepEdited(old: Meeting, summary: Summary, tasks: List<TaskItem>): Pair<Summary, List<TaskItem>> {
        val o = old.summary
        var s = summary
        if (o.overviewEdited) s = s.copy(overview = o.overview, overviewEdited = true)
        if (o.decisionsEdited) s = s.copy(decisions = o.decisions, decisionRefs = o.decisionRefs, decisionsEdited = true)
        if (o.openPointsEdited) s = s.copy(openPoints = o.openPoints, openPointRefs = o.openPointRefs, openPointsEdited = true)
        if (o.topics.any { it.edited }) {
            val topics = s.topics.toMutableList()
            o.topics.forEachIndexed { i, t ->
                if (!t.edited) return@forEachIndexed
                val j = topics.indexOfFirst { !it.edited && norm(it.title) == norm(t.title) }
                if (j >= 0) topics[j] = t else topics.add(minOf(i, topics.size), t)
            }
            s = s.copy(topics = topics)
        }
        val kept = old.tasks.withIndex().filter { it.value.edited }
        if (kept.isEmpty()) return s to tasks
        val keptTexts = kept.map { norm(it.value.text) }.toSet()
        val out = tasks.filterNot { norm(it.text) in keptTexts }.toMutableList()
        kept.forEach { (i, t) -> out.add(minOf(i, out.size), t) }
        return s to out
    }
}
