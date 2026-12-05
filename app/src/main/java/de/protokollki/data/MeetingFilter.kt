package de.protokollki.data

import java.util.Locale

/** Sortierung der Besprechungsliste. */
enum class MeetingSort(val label: String) {
    NEWEST("Neueste zuerst"),
    OLDEST("Älteste zuerst"),
    TITLE("Titel A–Z"),
    LONGEST("Längste zuerst"),
    OPEN_TASKS("Meiste offene Aufgaben");

    /** Nach Datum sortiert: Liste bleibt nach Tagen gegliedert. */
    val byDate: Boolean get() = this == NEWEST || this == OLDEST

    companion object {
        fun of(name: String?): MeetingSort = entries.firstOrNull { it.name == name } ?: NEWEST
    }
}

/** Zeitraum-Filter (rückwärts ab heute). */
enum class MeetingPeriod(val label: String, val days: Int) {
    ALL("Alle Zeiträume", 0),
    WEEK("Letzte 7 Tage", 7),
    MONTH("Letzte 30 Tage", 30),
    QUARTER("Letzte 3 Monate", 91),
    YEAR("Letztes Jahr", 365),
}

/**
 * Filter der Besprechungsliste. Alle gesetzten Bedingungen müssen zutreffen. Rein (ohne Android), damit
 * Unit-Tests ihn prüfen können; die Volltextsuche bleibt davon unberührt (eigener Bildschirm „Fragen“).
 */
data class MeetingFilter(
    val tag: String? = null,            // Schlagwort (Groß-/Kleinschreibung egal)
    val template: String? = null,       // Schlüssel aus [templateKey]
    val person: String? = null,         // Teilnehmende, benannte Sprecher oder Verantwortliche
    val period: MeetingPeriod = MeetingPeriod.ALL,
    val openTasks: Boolean = false,     // nur Besprechungen mit offenen Aufgaben
    val folderId: String? = null,       // Ordner (data/Folders.kt), "" = ohne Ordner, null = alle
) {
    val isActive: Boolean
        get() = tag != null || template != null || person != null || period != MeetingPeriod.ALL || openTasks || folderId != null

    fun matches(m: Meeting, now: Long = System.currentTimeMillis()): Boolean {
        if (tag != null && m.tags.none { it.equals(tag, ignoreCase = true) }) return false
        if (template != null && templateKey(m) != template) return false
        if (person != null) {
            val p = norm(person)
            if (peopleOf(m).none { norm(it) == p }) return false
        }
        if (period.days > 0 && m.createdAt < now - period.days * DAY_MS) return false
        if (openTasks && m.tasks.none { !it.done }) return false
        if (folderId != null && m.folderId != folderId) return false
        return true
    }

    companion object {
        private const val DAY_MS = 24L * 3600 * 1000
        private val DEFAULT_NAME = Regex("""^(Person|Sprecher(in)?|Speaker)\s*\d+$""", RegexOption.IGNORE_CASE)

        private fun norm(s: String) = s.trim().lowercase(Locale.GERMAN)

        /** Vorlagen-Schlüssel einer Besprechung: eigene Vorlage (ID) oder Name der eingebauten. */
        fun templateKey(m: Meeting): String = m.customTemplateId?.let { "custom:$it" } ?: m.template.name

        /**
         * Personen einer Besprechung: vorab eingetragene Teilnehmende, umbenannte Sprecher („Person 2“ zählt
         * nicht) und Verantwortliche von Aufgaben.
         */
        fun peopleOf(m: Meeting): List<String> {
            val out = LinkedHashMap<String, String>()
            fun add(name: String) {
                val n = name.trim()
                if (n.isEmpty() || n.equals("offen", ignoreCase = true) || DEFAULT_NAME.matches(n)) return
                out.putIfAbsent(norm(n), n)
            }
            m.participants.forEach(::add)
            m.speakers.forEach { add(it.name) }
            m.tasks.forEach { add(it.owner) }
            return out.values.toList()
        }

        /** Alle Schlagworte aller Besprechungen, nach Häufigkeit, dann alphabetisch. */
        fun allTags(meetings: List<Meeting>): List<String> = ranked(meetings.flatMap { it.tags })

        /** Alle Personen aller Besprechungen, nach Häufigkeit, dann alphabetisch. */
        fun allPeople(meetings: List<Meeting>): List<String> = ranked(meetings.flatMap { peopleOf(it) })

        /** Verwendete Vorlagen-Schlüssel (häufigste zuerst). */
        fun usedTemplates(meetings: List<Meeting>): List<String> =
            meetings.groupingBy { templateKey(it) }.eachCount().entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }

        private fun ranked(names: List<String>): List<String> {
            val counts = LinkedHashMap<String, Int>()
            val display = HashMap<String, String>()
            names.map { it.trim() }.filter { it.isNotEmpty() }.forEach {
                val k = norm(it)
                counts[k] = (counts[k] ?: 0) + 1
                display.putIfAbsent(k, it)
            }
            return counts.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { display.getValue(it.key) }
        }

        /** Schlagwort-Eingabe säubern: getrennt an Komma/Zeilenumbruch, ohne „#“, ohne Doppelte. */
        fun cleanTags(raw: List<String>): List<String> {
            val out = LinkedHashMap<String, String>()
            raw.flatMap { it.split(',', ';', '\n') }
                .map { it.trim().trimStart('#').trim().replace(Regex("\\s+"), " ").take(40) }
                .filter { it.isNotEmpty() }
                .forEach { out.putIfAbsent(norm(it), it) }
            return out.values.toList()
        }
    }
}

/** Filtert und sortiert die Liste. */
fun List<Meeting>.filterAndSort(filter: MeetingFilter, sort: MeetingSort, now: Long = System.currentTimeMillis()): List<Meeting> {
    val list = if (filter.isActive) filter { filter.matches(it, now) } else this
    return when (sort) {
        MeetingSort.NEWEST -> list.sortedByDescending { it.createdAt }
        MeetingSort.OLDEST -> list.sortedBy { it.createdAt }
        MeetingSort.TITLE -> list.sortedWith(compareBy<Meeting> { it.title.trim().lowercase(Locale.GERMAN) }.thenByDescending { it.createdAt })
        MeetingSort.LONGEST -> list.sortedWith(compareByDescending<Meeting> { it.durationSec }.thenByDescending { it.createdAt })
        MeetingSort.OPEN_TASKS -> list.sortedWith(compareByDescending<Meeting> { m -> m.tasks.count { !it.done } }.thenByDescending { it.createdAt })
    }
}
