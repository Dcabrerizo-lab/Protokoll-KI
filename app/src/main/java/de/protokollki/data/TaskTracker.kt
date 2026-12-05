package de.protokollki.data

/** Aufgaben über alle Besprechungen hinweg. */
object TaskTracker {

    /** Alle offenen Aufgaben aller Besprechungen, neueste Besprechung zuerst. */
    fun openTasks(): List<Pair<Meeting, TaskItem>> =
        allTasks().filter { !it.second.done }

    /** Alle Aufgaben (auch erledigte), neueste Besprechung zuerst. */
    fun allTasks(): List<Pair<Meeting, TaskItem>> =
        MeetingRepository.meetings.value
            .sortedByDescending { it.createdAt }
            .flatMap { m -> m.tasks.map { m to it } }

    /**
     * Zeitpunkt des Abhakens setzen ([TaskItem.doneAt], für die Wochenübersicht): neu erledigte Aufgaben bekommen [now],
     * wieder geöffnete verlieren ihn. Schon vorher erledigte Aufgaben ohne Zeitpunkt (ältere Dateien) bleiben ohne.
     */
    fun stampDone(old: Meeting?, new: Meeting, now: Long): Meeting {
        val before = old?.tasks?.associateBy { it.id }.orEmpty()
        var changed = false
        val tasks = new.tasks.map { t ->
            val prev = before[t.id]
            when {
                t.done && t.doneAt == 0L && (prev == null || !prev.done) -> { changed = true; t.copy(doneAt = now) }
                t.done && t.doneAt == 0L && prev != null && prev.doneAt > 0L -> { changed = true; t.copy(doneAt = prev.doneAt) }
                !t.done && t.doneAt != 0L -> { changed = true; t.copy(doneAt = 0L) }
                else -> t
            }
        }
        return if (changed) new.copy(tasks = tasks) else new
    }

    fun setDone(meetingId: String, taskId: String, done: Boolean, note: String? = null) {
        MeetingRepository.update(meetingId) { m ->
            m.copy(tasks = m.tasks.map {
                if (it.id == taskId) it.copy(done = done, doneNote = if (done) note else null) else it
            })
        }
    }

    /**
     * Offene Aufgaben aus früheren Besprechungen, die in einer neuen Besprechung
     * abgeglichen werden sollen (max. [limit], aus den letzten [days] Tagen).
     */
    /** Gleiche Besprechungssprache (bei Sprachwechsel: gleiche Hauptsprache; „automatisch“ zählt als Deutsch). */
    internal fun sameLanguage(a: Meeting, b: Meeting): Boolean =
        de.protokollki.engine.Lang.of(a.language) == de.protokollki.engine.Lang.of(b.language)

    fun candidatesFor(meeting: Meeting, limit: Int = 20, days: Int = 90): List<Pair<Meeting, TaskItem>> {
        val from = meeting.createdAt - days * 24L * 3600 * 1000
        return openTasks()
            .filter { (m, _) -> m.id != meeting.id && m.createdAt < meeting.createdAt && m.createdAt >= from }
            // Nur Besprechungen in derselben Sprache: Aufgaben einer polnischen Besprechung gehören nicht in eine
            // türkische (kleine Modelle schreiben angebotene offene Aufgaben sonst einfach ab)
            .filter { (m, _) -> sameLanguage(m, meeting) }
            .take(limit)
    }
}
