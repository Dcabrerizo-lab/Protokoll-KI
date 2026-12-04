package de.protokollki.assistent

import de.protokollki.data.DecisionRegister
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters

/**
 * Wochenübersicht „Diese Woche“: Besprechungen, neue, erledigte und überfällige Aufgaben, Beschlüsse der Woche und
 * überfällige Beschlüsse. Woche = Montag bis Sonntag. Erledigt zählt nach [de.protokollki.data.TaskItem.doneAt]
 * (ältere Aufgaben ohne Zeitpunkt: erledigte Aufgaben aus Besprechungen dieser Woche).
 */
data class WeeklyReview(
    val from: LocalDate,
    val to: LocalDate,
    val week: Int,
    val meetings: List<Meeting>,
    val newTasks: List<BriefTask>,
    val doneTasks: List<BriefTask>,
    val overdueTasks: List<BriefTask>,
    val dueNextWeek: List<BriefTask>,
    val decisions: List<DecisionRegister.Entry>,
    val overdueDecisions: List<DecisionRegister.Entry>,
) {
    val isEmpty: Boolean
        get() = meetings.isEmpty() && newTasks.isEmpty() && doneTasks.isEmpty() && overdueTasks.isEmpty() &&
            decisions.isEmpty() && overdueDecisions.isEmpty()
}

/** Regeln der Wochenübersicht (rein, ohne Android; gleiche Regeln wie pc/pkpc/assistent.py). */
object WeeklyRules {
    /** Montag der Woche von [day]. */
    fun weekStart(day: LocalDate): LocalDate = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /**
     * Übersicht der Woche, in der [day] liegt; [today] bestimmt „überfällig“ (bei einer früheren Woche: Stand heute).
     * Abgebrochene Aufnahmen (ohne Protokoll und ohne Transkript) zählen nicht als Besprechung.
     */
    fun build(
        meetings: List<Meeting>,
        day: LocalDate,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        label: (Meeting) -> String = { it.template.label },
    ): WeeklyReview {
        val from = weekStart(day)
        val to = from.plusDays(6)
        fun inWeek(ms: Long) = DecisionRegister.localDate(ms, zone).let { !it.isBefore(from) && !it.isAfter(to) }
        val week = meetings.filter { inWeek(it.createdAt) && it.status != MeetingStatus.RECORDING }
            .filter { it.status != MeetingStatus.ERROR || it.segments.isNotEmpty() }
            .sortedBy { it.createdAt }
        val weekIds = week.map { it.id }.toSet()
        val all = meetings.flatMap { m -> m.tasks.map { m to it } }
        val newTasks = all.filter { (m, _) -> m.id in weekIds }.map { (m, t) -> BriefingRules.task(m, t, today, zone) }
        val doneTasks = all.filter { (m, t) ->
            t.done && if (t.doneAt > 0L) inWeek(t.doneAt) else m.id in weekIds
        }.map { (m, t) -> BriefingRules.task(m, t, today, zone) }
        val open = all.filter { !it.second.done }.map { (m, t) -> BriefingRules.task(m, t, today, zone) }
        val overdue = open.filter { it.overdue }.sortedWith(BriefingRules.taskOrder)
        val nextEnd = today.plusDays(7)
        val dueNext = open.filter { it.dueDate != null && !it.dueDate.isBefore(today) && !it.dueDate.isAfter(nextEnd) }
            .sortedBy { it.dueDate }
        val decisions = week.flatMap { DecisionRegister.entries(it, today, zone, label) }
        val overdueDecisions = meetings.sortedByDescending { it.createdAt }
            .flatMap { DecisionRegister.entries(it, today, zone, label) }.filter { it.overdue }
        return WeeklyReview(from, to, from.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), week, newTasks, doneTasks,
            overdue, dueNext, decisions, overdueDecisions)
    }

    /**
     * Nächster Zeitpunkt der wöchentlichen Benachrichtigung (Epoch-Millis): Wochentag [dayOfWeek] (1 = Montag … 7 = Sonntag)
     * zur Uhrzeit [minutesOfDay], echt nach [now].
     */
    fun nextTrigger(now: java.time.LocalDateTime, dayOfWeek: Int, minutesOfDay: Int, zone: ZoneId): Long {
        val dow = DayOfWeek.of(dayOfWeek.coerceIn(1, 7))
        val time = java.time.LocalTime.of((minutesOfDay / 60).coerceIn(0, 23), (minutesOfDay % 60).coerceIn(0, 59))
        var at = now.toLocalDate().with(TemporalAdjusters.nextOrSame(dow)).atTime(time)
        if (!at.isAfter(now)) at = at.plusWeeks(1)
        return at.atZone(zone).toInstant().toEpochMilli()
    }
}
