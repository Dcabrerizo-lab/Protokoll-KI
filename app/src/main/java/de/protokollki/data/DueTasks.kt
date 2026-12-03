package de.protokollki.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Eine offene Aufgabe mit festem Fälligkeitstag. */
data class DueTask(val meeting: Meeting, val task: TaskItem, val due: LocalDate) {
    fun isOverdue(today: LocalDate) = due.isBefore(today)
}

/**
 * Fälligkeitslogik für Erinnerungen und Widget (rein, ohne Android). Frist-Texte stammen aus [de.protokollki.engine.DateResolver]
 * („Fr, 05.12.2026“) oder englischen Besprechungen („5 Dec 2026“); „offen“ oder unklare Angaben haben keinen Tag.
 */
object DueTasks {
    private val DE = Regex("""(\d{1,2})\.(\d{1,2})\.(\d{4})""")
    private val EN = Regex("""(\d{1,2}) (Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\w* (\d{4})""")
    private val EN_MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** Fälligkeitstag aus dem Frist-Text oder null. */
    fun parse(due: String): LocalDate? {
        val en = EN.find(due)
        val m = en ?: DE.find(due) ?: return null
        val d = m.groupValues[1].toIntOrNull() ?: return null
        val mo = if (en != null) EN_MONTHS.indexOf(en.groupValues[2]) + 1 else m.groupValues[2].toIntOrNull() ?: return null
        val y = m.groupValues[3].toIntOrNull() ?: return null
        if (y < 2000) return null
        return runCatching { LocalDate.of(y, mo, d) }.getOrNull()
    }

    /**
     * Offene Aufgaben, die bis einschließlich [today] fällig sind (überfällige bis [maxOverdueDays] zurück, damit uralte
     * Aufgaben nicht jeden Morgen erinnern). Früheste Frist zuerst, dann neueste Besprechung.
     */
    fun dueBy(meetings: List<Meeting>, today: LocalDate, maxOverdueDays: Long = 30): List<DueTask> {
        val oldest = today.minusDays(maxOverdueDays)
        return meetings.flatMap { m ->
            m.tasks.filter { !it.done }.mapNotNull { t ->
                val d = parse(t.due) ?: return@mapNotNull null
                if (d.isAfter(today) || d.isBefore(oldest)) null else DueTask(m, t, d)
            }
        }.sortedWith(compareBy<DueTask> { it.due }.thenByDescending { it.meeting.createdAt })
    }

    /** Nur genau heute fällige offene Aufgaben (Widget „heute fällig“). */
    fun dueOn(meetings: List<Meeting>, day: LocalDate): List<DueTask> =
        dueBy(meetings, day, maxOverdueDays = 0)

    /**
     * Nächster Erinnerungszeitpunkt (Epoch-Millis) zur Uhrzeit [minutesOfDay] nach [now]: heute, wenn die Uhrzeit noch
     * nicht vorbei ist, sonst morgen. Sommer-/Winterzeit über [zone].
     */
    fun nextTrigger(now: LocalDateTime, minutesOfDay: Int, zone: ZoneId): Long {
        val time = LocalTime.of((minutesOfDay / 60).coerceIn(0, 23), (minutesOfDay % 60).coerceIn(0, 59))
        var at = now.toLocalDate().atTime(time)
        if (!at.isAfter(now)) at = at.plusDays(1)
        return at.atZone(zone).toInstant().toEpochMilli()
    }

    /** „08:00“ */
    fun formatTime(minutesOfDay: Int): String = String.format(java.util.Locale.ROOT, "%02d:%02d", minutesOfDay / 60, minutesOfDay % 60)
}
