package de.protokollki.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kalender-Vorbefüllung mit Testterminen: Terminwahl, Namen ohne E-Mail-Adressen, Tagesordnung aus der Beschreibung. */
class CalendarPrefillTest {
    private val min = 60_000L
    private val now = 1_800_000_000_000L

    private fun ev(title: String, beginMin: Long, endMin: Long, allDay: Boolean = false, description: String = "") =
        CalEvent(title, now + beginMin * min, now + endMin * min, description = description, allDay = allDay)

    @Test
    fun picksRunningEventOverUpcoming() {
        val events = listOf(
            ev("Urlaub", -600, 900, allDay = true),
            ev("Lange Klausur", -120, 120),
            ev("Teamsitzung", -5, 55),
            ev("Danach", 30, 60),
        )
        assertEquals("Teamsitzung", CalendarPrefill.pick(events, now)?.title)
    }

    @Test
    fun picksNextWithinAnHourOrNothing() {
        assertEquals("Gleich", CalendarPrefill.pick(listOf(ev("Später", 50, 80), ev("Gleich", 10, 40)), now)?.title)
        assertNull(CalendarPrefill.pick(listOf(ev("Morgen", 600, 660)), now))
        assertNull(CalendarPrefill.pick(listOf(ev("Ganztägig", -60, 600, allDay = true)), now))
        // gerade zu Ende gegangen: noch 5 Minuten Kulanz
        assertEquals("Eben", CalendarPrefill.pick(listOf(ev("Eben", -60, -3)), now)?.title)
        assertNull(CalendarPrefill.pick(listOf(ev("Lange her", -60, -20)), now))
    }

    @Test
    fun namesWithoutEmails() {
        val names = CalendarPrefill.names(listOf(
            CalAttendee("Anna Schmidt", "anna@example.org", organizer = true),
            CalAttendee("", "nur.adresse@example.org"),
            CalAttendee("ben.wagner@example.org", "ben.wagner@example.org"),
            CalAttendee("Müller, Petra (petra@traeger.de)", "petra@traeger.de"),
            CalAttendee("anna schmidt", "anna2@example.org"),
        ))
        assertEquals(listOf("Anna Schmidt", "Müller, Petra"), names)
        assertTrue(names.none { it.contains('@') })
    }

    @Test
    fun agendaFromNumberedListUnderHeading() {
        val desc = """
            Liebe Kolleginnen und Kollegen,
            hier die Einladung.

            Tagesordnung:
            1. Begrüßung
            2. Dienstplan Januar
            3) Fortbildungen – Anmeldung bis 05.12.
            - Verschiedenes

            Zoom-Link: https://zoom.us/j/123
        """.trimIndent()
        assertEquals(listOf("Begrüßung", "Dienstplan Januar", "Fortbildungen – Anmeldung bis 05.12.", "Verschiedenes"),
            CalendarPrefill.agenda(desc))
    }

    @Test
    fun agendaFromHtmlAndTopsAndInline() {
        val html = "<p>Agenda</p><ul><li>Haushalt 2027</li><li>Wahl des Vorstands</li></ul><br>Gruß"
        assertEquals(listOf("Haushalt 2027", "Wahl des Vorstands"), CalendarPrefill.agenda(html))
        assertEquals(listOf("Bericht", "Kasse"), CalendarPrefill.agenda("TOP 1: Bericht\nTOP 2: Kasse"))
        assertEquals(listOf("Budget", "Personal", "Sonstiges"), CalendarPrefill.agenda("Agenda: Budget; Personal; Sonstiges"))
    }

    @Test
    fun noAgendaFromProseOrSeparators() {
        assertEquals(emptyList<String>(), CalendarPrefill.agenda("Wir treffen uns um 10.30 Uhr im Raum 2."))
        assertEquals(emptyList<String>(), CalendarPrefill.agenda("-----\n05.12.2026 Treffen\n"))
        assertEquals(emptyList<String>(), CalendarPrefill.agenda(""))
    }

    @Test
    fun prefillDropsMeetingLinksAsLocation() {
        val e = CalEvent(
            "  Fallbesprechung   Familie K. ", now, now + 60 * min, location = "https://teams.microsoft.com/l/meetup",
            attendees = listOf(CalAttendee("Anna Schmidt", "a@b.de")), description = "1. Lage\n2. Maßnahmen",
        )
        val p = CalendarPrefill.prefill(e)
        assertEquals("Fallbesprechung Familie K.", p.title)
        assertEquals("", p.location)
        assertEquals(listOf("Anna Schmidt"), p.participants)
        assertEquals(listOf("Lage", "Maßnahmen"), p.agenda)
        assertEquals("Raum 2.14", CalendarPrefill.prefill(e.copy(location = "Raum 2.14")).location)
        assertFalse(p.participants.any { it.contains("@") })
    }
}
