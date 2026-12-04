package de.protokollki.assistent

import de.protokollki.data.DecisionRegister
import de.protokollki.data.DueTasks
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import de.protokollki.data.ProtocolTemplate
import de.protokollki.engine.Lang
import de.protokollki.i18n.Texts
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Offene Aufgabe für Vorbereitung und Wochenübersicht. [dueDate] null = keine feste Frist. */
data class BriefTask(
    val meetingId: String,
    val taskId: String,
    val text: String,
    val owner: String,
    val due: String,
    val dueDate: LocalDate?,
    val overdue: Boolean,
    val meetingTitle: String,
    val meetingDate: LocalDate,
)

/** Eine Frist (Aufgabe oder Beschluss) für die Vorbereitung. */
data class Deadline(val date: LocalDate, val text: String, val decision: Boolean, val overdue: Boolean)

/**
 * Vorbereitung „Für die nächste Sitzung“: offene Punkte, Fristen und ein Vorschlag für die Tagesordnung, zusammengestellt
 * aus dem letzten Protokoll derselben Reihe (ähnlicher Titel oder gleiche Vorlage), den offenen Aufgaben
 * ([de.protokollki.data.TaskTracker]) und den offenen Beschlüssen ([DecisionRegister]) – und, wenn freigegeben, dem
 * Termin aus dem Gerätekalender (Titel und Tagesordnung aus der Beschreibung).
 */
data class Briefing(
    /** Titel des Termins bzw. der Reihe (leer, wenn nichts bekannt). */
    val title: String,
    /** Beginn des Kalendertermins (Epoch-Millis) oder null. */
    val eventBegin: Long?,
    /** Letztes Protokoll derselben Reihe oder null. */
    val last: Meeting?,
    /** Alle Besprechungen der Reihe, neueste zuerst. */
    val series: List<Meeting>,
    /** Offene Aufgaben aus der Reihe: überfällige zuerst. */
    val tasks: List<BriefTask>,
    /** Weitere überfällige oder in den nächsten Tagen fällige Aufgaben aus anderen Besprechungen. */
    val otherDue: List<BriefTask>,
    /** Offene Beschlüsse der Reihe: überfällige zuerst. */
    val decisions: List<DecisionRegister.Entry>,
    /** Offene Punkte aus dem letzten Protokoll. */
    val openPoints: List<String>,
    /** Fristen der nächsten zwei Wochen (und überfällige), früheste zuerst. */
    val deadlines: List<Deadline>,
    /** Vorschlag für die Tagesordnung. */
    val agenda: List<String>,
) {
    /** Nichts vorzubereiten (keine frühere Sitzung, keine offenen Aufgaben oder Beschlüsse). */
    val isEmpty: Boolean get() = last == null && tasks.isEmpty() && otherDue.isEmpty() && decisions.isEmpty()

    val overdueCount: Int get() = tasks.count { it.overdue } + otherDue.count { it.overdue } + decisions.count { it.overdue }
}

/** Regeln der Vorbereitung (rein, ohne Android; gleiche Regeln wie pc/pkpc/assistent.py). */
object BriefingRules {
    /** Wörter, die eine Reihe nicht kennzeichnen (Datum, Füllwörter, „Besprechung“ aus dem Standardtitel). */
    private val GENERIC = setOf(
        "besprechung", "aufnahme", "termin", "meeting", "neue", "neuer", "neues", "der", "die", "das", "und", "mit",
        "für", "zum", "zur", "von", "vom", "am", "im", "the", "and", "with", "for", "januar", "februar", "märz", "april",
        "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember", "uhr", "kw",
    )
    private val NON_WORD = Regex("[^\\p{L}]+")
    private val DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    const val SERIES_DAYS = 365L
    const val SOON_DAYS = 7L
    const val DEADLINE_DAYS = 14L
    const val MAX_OVERDUE_DAYS = 60L

    /** Kennwörter eines Titels (klein, ohne Ziffern und Füllwörter, mindestens 3 Buchstaben). */
    fun titleWords(title: String): Set<String> =
        title.lowercase().split(NON_WORD).filter { it.length >= 3 && it !in GENERIC }.toSet()

    /** Gleiche Reihe: mindestens die Hälfte der Kennwörter gemeinsam (Jaccard ≥ 0,5). */
    fun similar(a: Set<String>, b: Set<String>): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        val inter = a.count { it in b }
        return inter * 2 >= (a + b).size
    }

    /** Hat ein Protokoll oder Aufgaben (zählt als frühere Sitzung). */
    private fun usable(m: Meeting) =
        m.status == MeetingStatus.DONE && (!m.summary.isEmpty || m.tasks.isNotEmpty() || m.summary.decisions.isNotEmpty())

    private fun formal(m: Meeting) = m.customTemplateId != null || m.template != ProtocolTemplate.ALLGEMEIN

    /**
     * Besprechungen derselben Reihe vor [now], neueste zuerst: zuerst nach ähnlichem Titel ([title]), sonst nach gleicher
     * Vorlage ([art] wie [DecisionRegister.art], „Allgemein“ zählt nicht). Ohne beides: die Reihe der neuesten Besprechung.
     */
    fun series(meetings: List<Meeting>, title: String?, art: String?, now: Long, excludeId: String? = null): List<Meeting> {
        val from = now - SERIES_DAYS * 24 * 3600 * 1000
        val done = meetings.filter { it.id != excludeId && it.createdAt < now && it.createdAt >= from && usable(it) }
            .sortedByDescending { it.createdAt }
        val words = titleWords(title.orEmpty())
        val byTitle = if (words.isEmpty()) emptyList() else done.filter { similar(titleWords(it.title), words) }
        if (byTitle.isNotEmpty()) return byTitle
        val byArt = if (art == null || art == ProtocolTemplate.ALLGEMEIN.name) emptyList() else done.filter { DecisionRegister.art(it) == art }
        if (byArt.isNotEmpty() || words.isNotEmpty() || art != null) return byArt
        val newest = done.firstOrNull() ?: return emptyList()
        val w = titleWords(newest.title)
        val a = DecisionRegister.art(newest)
        return done.filter { it.id == newest.id || similar(titleWords(it.title), w) || (a != ProtocolTemplate.ALLGEMEIN.name && DecisionRegister.art(it) == a) }
    }

    fun task(m: Meeting, t: de.protokollki.data.TaskItem, today: LocalDate, zone: ZoneId): BriefTask {
        val d = DueTasks.parse(t.due)
        return BriefTask(m.id, t.id, t.text, t.owner, t.due, d, d != null && d.isBefore(today), m.title,
            DecisionRegister.localDate(m.createdAt, zone))
    }

    /** Überfällige zuerst, dann nach Frist (ohne Frist zuletzt), dann neueste Besprechung. */
    val taskOrder: Comparator<BriefTask> = compareBy<BriefTask>({ !it.overdue }, { it.dueDate ?: LocalDate.MAX })
        .thenByDescending { it.meetingDate }

    fun build(
        meetings: List<Meeting>,
        today: LocalDate,
        now: Long,
        title: String? = null,
        art: String? = null,
        eventBegin: Long? = null,
        eventAgenda: List<String> = emptyList(),
        excludeId: String? = null,
        lang: Lang = Lang.DE,
        zone: ZoneId = ZoneId.systemDefault(),
        label: (Meeting) -> String = { it.template.label },
    ): Briefing {
        val series = series(meetings, title, art, now, excludeId)
        val last = series.firstOrNull()
        val ids = series.map { it.id }.toSet()
        val tasks = series.flatMap { m -> m.tasks.filter { !it.done }.map { task(m, it, today, zone) } }
            .sortedWith(taskOrder).take(15)
        val soon = today.plusDays(SOON_DAYS)
        val oldest = today.minusDays(MAX_OVERDUE_DAYS)
        val otherDue = meetings.filter { it.id !in ids && it.id != excludeId }
            .flatMap { m -> m.tasks.filter { !it.done }.map { task(m, it, today, zone) } }
            .filter { it.dueDate != null && !it.dueDate.isAfter(soon) && !it.dueDate.isBefore(oldest) }
            .sortedWith(taskOrder).take(10)
        val decisions = series.flatMap { DecisionRegister.entries(it, today, zone, label) }
            .filter { it.status == DecisionRegister.OPEN }
            .sortedWith(compareBy<DecisionRegister.Entry> { !it.overdue }.thenByDescending { it.createdAt }.thenBy { it.number })
            .take(10)
        val openPoints = last?.summary?.openPoints.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(8)
        val limit = today.plusDays(DEADLINE_DAYS)
        val deadlines = ((tasks + otherDue).mapNotNull { t ->
            t.dueDate?.takeIf { !it.isAfter(limit) && !it.isBefore(oldest) }?.let { Deadline(it, t.text, false, t.overdue) }
        } + decisions.mapNotNull { e ->
            runCatching { LocalDate.parse(e.due) }.getOrNull()?.takeIf { !it.isAfter(limit) && !it.isBefore(oldest) }
                ?.let { Deadline(it, e.text, true, e.overdue) }
        }).sortedBy { it.date }.take(10)
        val agenda = agenda(last, eventAgenda, openPoints, tasks, decisions, deadlines.isNotEmpty(), lang, zone)
        val shownTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: last?.title.orEmpty()
        return Briefing(shownTitle, eventBegin, last, series, tasks, otherDue, decisions, openPoints, deadlines, agenda)
    }

    private fun norm(s: String) = s.lowercase().replace(NON_WORD, " ").trim()

    /**
     * Vorschlag für die Tagesordnung: Eröffnung (bei formalen Vorlagen mit Genehmigung des letzten Protokolls), die
     * Tagesordnung aus dem Termin, offene Punkte des letzten Protokolls, Stand der Aufgaben und Beschlüsse, Termine und
     * Fristen, Verschiedenes. Doppelte entfallen; höchstens 15 Punkte.
     */
    fun agenda(
        last: Meeting?,
        eventAgenda: List<String>,
        openPoints: List<String>,
        tasks: List<BriefTask>,
        decisions: List<DecisionRegister.Entry>,
        hasDeadlines: Boolean,
        lang: Lang = Lang.DE,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<String> {
        val out = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        fun add(s: String) {
            val t = s.trim().replace(Regex("\\s+"), " ").take(140)
            if (t.isNotEmpty() && seen.add(norm(t))) out += t
        }
        if (last != null) {
            val day = DecisionRegister.localDate(last.createdAt, zone).format(DMY)
            add(if (formal(last)) Texts.f(lang, "Eröffnung und Genehmigung des Protokolls vom {0}", day)
                else Texts.f(lang, "Rückblick auf die Besprechung vom {0}", day))
        }
        val misc = Regex("verschiedenes|sonstiges|any other business|aob|miscellaneous")
        // „Verschiedenes“ aus dem Termin kommt ans Ende
        val (eventMisc, eventItems) = eventAgenda.partition { misc.containsMatchIn(it.lowercase()) }
        eventItems.forEach(::add)
        openPoints.take(5).forEach(::add)
        val overdue = tasks.count { it.overdue }
        if (tasks.isNotEmpty()) add(
            if (overdue > 0) Texts.f(lang, "Stand der offenen Aufgaben ({0}, davon {1} überfällig)", tasks.size, overdue)
            else Texts.f(lang, "Stand der offenen Aufgaben ({0})", tasks.size)
        )
        if (decisions.isNotEmpty()) add(Texts.f(lang, "Umsetzung offener Beschlüsse ({0})", decisions.size))
        if (hasDeadlines) add(Texts.t(lang, "Termine und Fristen"))
        eventMisc.forEach(::add)
        if (out.none { misc.containsMatchIn(it.lowercase()) }) add(Texts.t(lang, "Verschiedenes"))
        return out.take(15)
    }

    /** Nächster Termin für die Vorbereitung: beginnt frühestens vor 10 Minuten und spätestens in [horizonMs]. */
    fun nextEvent(events: List<de.protokollki.calendar.CalEvent>, now: Long, horizonMs: Long = 24L * 3600_000): de.protokollki.calendar.CalEvent? =
        events.filter { !it.allDay && it.title.isNotBlank() && it.begin >= now - 10 * 60_000 && it.begin <= now + horizonMs }
            .minByOrNull { it.begin }

    /** Nächste Benachrichtigung [leadMinutes] vor einem Termin: (Termin, Zeitpunkt), nur echt nach [now]. */
    fun nextAlarm(events: List<de.protokollki.calendar.CalEvent>, now: Long, leadMinutes: Int): Pair<de.protokollki.calendar.CalEvent, Long>? {
        val lead = leadMinutes * 60_000L
        return events.filter { !it.allDay && it.title.isNotBlank() && it.begin - lead > now }
            .minByOrNull { it.begin }?.let { it to it.begin - lead }
    }

    /** Text zum Teilen (Messenger, E-Mail-Entwurf): Überschrift, Tagesordnung, offene Punkte, Aufgaben, Beschlüsse, Fristen. */
    fun toText(b: Briefing, lang: Lang = Lang.DE, zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        fun d(x: LocalDate) = x.format(DMY)
        appendLine(Texts.t(lang, "Für die nächste Sitzung") + if (b.title.isNotBlank()) ": ${b.title}" else "")
        b.eventBegin?.let {
            val t = java.time.Instant.ofEpochMilli(it).atZone(zone)
            appendLine(Texts.f(lang, "Termin: {0}", t.format(DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm"))))
        }
        b.last?.let { appendLine(Texts.f(lang, "Letztes Protokoll: {0} vom {1}", it.title, d(DecisionRegister.localDate(it.createdAt, zone)))) }
        if (b.agenda.isNotEmpty()) {
            appendLine(); appendLine(Texts.t(lang, "Vorschlag Tagesordnung"))
            b.agenda.forEachIndexed { i, s -> appendLine("${i + 1}. $s") }
        }
        if (b.openPoints.isNotEmpty()) {
            appendLine(); appendLine(Texts.t(lang, "Offene Punkte aus dem letzten Protokoll"))
            b.openPoints.forEach { appendLine("• $it") }
        }
        val all = b.tasks + b.otherDue
        if (all.isNotEmpty()) {
            appendLine(); appendLine(Texts.t(lang, "Offene Aufgaben"))
            all.forEach { t ->
                val who = t.owner.takeUnless { it.isBlank() || it == "offen" }
                val due = t.dueDate?.let { d(it) } ?: t.due.takeUnless { it.isBlank() || it == "offen" }
                appendLine("• ${t.text}" + listOfNotNull(who, due?.let { Texts.f(lang, "bis {0}", it) },
                    if (t.overdue) Texts.t(lang, "überfällig") else null).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" })
            }
        }
        if (b.decisions.isNotEmpty()) {
            appendLine(); appendLine(Texts.t(lang, "Offene Beschlüsse"))
            b.decisions.forEach { e ->
                appendLine("• ${e.text} (${e.date}" + (if (e.due.isNotEmpty()) ", " + Texts.f(lang, "Frist {0}", DecisionRegister.displayDate(e.due)) else "") +
                    (if (e.overdue) ", " + Texts.t(lang, "überfällig") else "") + ")")
            }
        }
        if (b.deadlines.isNotEmpty()) {
            appendLine(); appendLine(Texts.t(lang, "Fristen"))
            b.deadlines.forEach { appendLine("• ${d(it.date)}: ${it.text}" + if (it.overdue) " (" + Texts.t(lang, "überfällig") + ")" else "") }
        }
    }.trimEnd()
}
