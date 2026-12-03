package de.protokollki.calendar

/** Teilnehmende eines Kalendertermins (wie im Kalender gespeichert). */
data class CalAttendee(val name: String, val email: String = "", val organizer: Boolean = false)

/** Ein Kalendertermin (nur die Felder, die für das Vorbefüllen gebraucht werden). */
data class CalEvent(
    val title: String,
    val begin: Long,                    // Epoch-Millis
    val end: Long,
    val location: String = "",
    val description: String = "",
    val attendees: List<CalAttendee> = emptyList(),
    val allDay: Boolean = false,
)

/** Was aus einem Termin in die Besprechung übernommen wird. E-Mail-Adressen werden nie übernommen. */
data class Prefill(
    val title: String,
    val participants: List<String>,
    val agenda: List<String>,
    val location: String,
)

/**
 * Vorbefüllen einer Aufnahme aus dem Gerätekalender (rein, ohne Android; Abfrage in [DeviceCalendar]).
 * Wählt den laufenden oder in Kürze beginnenden Termin und liest Titel, Teilnehmende (nur Namen) und eine
 * Tagesordnung aus der Beschreibung.
 */
object CalendarPrefill {
    /** Termine, die höchstens so weit in der Zukunft beginnen, werden noch vorgeschlagen. */
    const val LOOKAHEAD_MS = 60L * 60 * 1000
    /** Termine, die vor höchstens so langer Zeit endeten, werden noch vorgeschlagen (Aufnahme etwas zu spät gestartet). */
    const val GRACE_MS = 5L * 60 * 1000

    private val EMAIL = Regex("""[\w.+-]+@[\w-]+(\.[\w-]+)+""")
    private val HTML_TAG = Regex("""<[^>]+>""")
    private val BREAK_TAG = Regex("""<\s*(br|/p|/div|/h\d)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val LI_TAG = Regex("""<\s*li\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val AGENDA_HEAD = Regex("""^\s*(tagesordnung|agenda|themen|tops?|ablauf|programm)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val AGENDA_INLINE = Regex("""^\s*(tagesordnung|agenda)\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val ITEM = Regex("""^\s*(?:top\s*\d+[.:)]?\s*|\d{1,2}[.)]\s+|[-–•*·▪]\s*)(.+)$""", RegexOption.IGNORE_CASE)
    private val MEETING_LINK = Regex("""https?://\S+|meet\.google|zoom\.us|teams\.microsoft|webex""", RegexOption.IGNORE_CASE)

    /**
     * Bester Termin für eine Aufnahme, die jetzt ([now]) beginnt: zuerst ein laufender (der zuletzt begonnene),
     * sonst der nächste, der innerhalb von [LOOKAHEAD_MS] beginnt. Ganztägige Termine (Urlaub, Feiertage) nie.
     */
    fun pick(events: List<CalEvent>, now: Long): CalEvent? {
        val usable = events.filter { !it.allDay && it.title.isNotBlank() && it.end > it.begin }
        val running = usable.filter { it.begin <= now && now < it.end + GRACE_MS }
            .maxByOrNull { it.begin }
        if (running != null) return running
        return usable.filter { it.begin > now && it.begin - now <= LOOKAHEAD_MS }.minByOrNull { it.begin }
    }

    fun prefill(e: CalEvent): Prefill = Prefill(
        title = e.title.trim().replace(Regex("\\s+"), " ").take(120),
        participants = names(e.attendees),
        agenda = agenda(e.description),
        location = e.location.trim().takeUnless { MEETING_LINK.containsMatchIn(it) }.orEmpty().take(120),
    )

    /**
     * Namen der Teilnehmenden ohne E-Mail-Adressen: Einträge ohne Namen (nur Adresse) entfallen, Namen der Form
     * „Nachname, Vorname“ bleiben, wie sie sind. Doppelte (Groß-/Kleinschreibung egal) entfallen.
     */
    fun names(attendees: List<CalAttendee>): List<String> {
        val out = LinkedHashMap<String, String>()
        for (a in attendees) {
            val n = a.name.replace(EMAIL, "").replace(Regex("""[<>()"]"""), " ")
                .replace(Regex("\\s+"), " ").trim().trim(',', ';')
            if (n.length < 2 || n.contains('@')) continue
            out.putIfAbsent(n.lowercase(), n)
        }
        return out.values.toList()
    }

    /**
     * Tagesordnung aus der Terminbeschreibung: nummerierte oder mit Spiegelstrich versehene Zeilen, bevorzugt
     * unter einer Überschrift „Tagesordnung“/„Agenda“/„TOPs“; auch „Agenda: A; B; C“ in einer Zeile. Ohne
     * erkennbare Liste bleibt die Tagesordnung leer (Fließtext wird nicht geraten). Höchstens 15 Punkte.
     */
    fun agenda(description: String): List<String> {
        if (description.isBlank()) return emptyList()
        val text = description.replace(LI_TAG, "\n- ").replace(BREAK_TAG, "\n").replace(HTML_TAG, "")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("\r", "")
        val lines = text.split('\n')
        fun clean(s: String) = s.replace(EMAIL, "").replace(Regex("\\s+"), " ").trim().trimEnd(';', ',').take(140)

        lines.firstNotNullOfOrNull { AGENDA_INLINE.find(it) }?.let { m ->
            val parts = m.groupValues[2].split(';', '|').map(::clean).filter { it.length > 1 }
            if (parts.size >= 2) return parts.take(15)
        }
        val head = lines.indexOfFirst { AGENDA_HEAD.matches(it) }
        val scope = if (head >= 0) lines.drop(head + 1) else lines
        val items = mutableListOf<String>()
        for (line in scope) {
            val m = ITEM.find(line)
            if (m != null) {
                val item = clean(m.groupValues[1])
                if (item.any { it.isLetter() } && !MEETING_LINK.containsMatchIn(item)) items += item
            } else if (head >= 0 && items.isNotEmpty() && line.isBlank()) {
                break   // Liste unter der Überschrift endet an der ersten Leerzeile
            }
        }
        return items.distinct().take(15)
    }
}
