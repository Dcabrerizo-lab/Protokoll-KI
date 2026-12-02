package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class CalendarIcsTest {

    private val berlin = ZoneId.of("Europe/Berlin")
    // Montag, 23.11.2026, 10:00 Uhr in Berlin
    private val created = LocalDate.of(2026, 11, 23).atTime(10, 0).atZone(berlin).toInstant().toEpochMilli()
    private val now = Instant.parse("2026-11-23T12:34:56Z")

    private fun meeting(
        tasks: List<TaskItem> = emptyList(),
        summary: Summary = Summary(),
        segments: List<Segment> = emptyList(),
        createdAt: Long = created,
    ) = Meeting(
        id = "m-1",
        title = "Teamsitzung; Fuhrpark, Ü-Wagen",
        createdAt = createdAt,
        audioFile = "",
        tasks = tasks,
        summary = summary,
        segments = segments,
        speakers = listOf(Speaker(0, "Anna")),
        location = "Raum 1",
    )

    /** Entfaltet die Zeilen wieder (RFC 5545 3.1). */
    private fun unfold(ics: String) = ics.replace("\r\n ", "")

    @Test
    fun ics_structure_crlf_allDayEvents_onlyOpenTasksWithDate() {
        val m = meeting(
            tasks = listOf(
                TaskItem("Angebote einholen", "Frau Becker", "Fr, 27.11.2026", id = "t1"),
                TaskItem("Erledigtes", "Ben", "01.12.2026", done = true, id = "t2"),
                TaskItem("Ohne Frist", "Ben", "offen", id = "t3"),
                TaskItem("Relativ", "offen", "bis Freitag", id = "t4"),
            ),
        )
        val ics = CalendarIcs.ics(m, berlin, now)
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"))
        assertTrue(ics.endsWith("END:VCALENDAR\r\n"))
        assertFalse("nur CRLF", Regex("(?<!\r)\n").containsMatchIn(ics))
        val u = unfold(ics)
        assertEquals("zwei offene Aufgaben mit Datum", 2, Regex("BEGIN:VEVENT").findAll(u).count())
        assertTrue(u.contains("UID:t1@protokoll-ki\r\n"))
        assertTrue(u.contains("DTSTAMP:20261123T123456Z\r\n"))
        assertTrue(u.contains("DTSTART;VALUE=DATE:20261127\r\nDTEND;VALUE=DATE:20261128\r\n"))
        assertTrue(u.contains("SUMMARY:Frist: Angebote einholen – Frau Becker\r\n"))
        assertFalse(u.contains("Erledigtes"))
        assertFalse(u.contains("Ohne Frist"))
        // „bis Freitag“ ab Montag, 23.11. → 27.11.
        assertTrue(u.contains("UID:t4@protokoll-ki"))
        assertEquals(2, Regex("DTSTART;VALUE=DATE:20261127").findAll(u).count())
        assertFalse(u.contains("VTODO"))
        assertTrue("Titel maskiert", u.contains("X-WR-CALNAME:Teamsitzung\\; Fuhrpark\\, Ü-Wagen\r\n"))
    }

    @Test
    fun escape_specialCharacters() {
        assertEquals("a\\\\b\\;c\\,d\\ne\\nf", CalendarIcs.escape("a\\b;c,d\ne\r\nf"))
        assertEquals("Umlaute äöüß € bleiben", CalendarIcs.escape("Umlaute äöüß € bleiben"))
    }

    @Test
    fun fold_at75Octets_neverSplitsMultibyte() {
        val line = "DESCRIPTION:" + "Ärger über Größe – ✓ 😀 ".repeat(12)
        val folded = CalendarIcs.fold(line)
        val parts = folded.split("\r\n")
        assertTrue(parts.size > 1)
        parts.forEachIndexed { i, p ->
            assertTrue("Zeile $i hat ${p.toByteArray(Charsets.UTF_8).size} Byte", p.toByteArray(Charsets.UTF_8).size <= 75)
            if (i > 0) assertTrue(p.startsWith(" "))
            // Kein halbes Surrogat-Paar
            assertFalse(p.isNotEmpty() && Character.isHighSurrogate(p.last()))
        }
        assertEquals(line, folded.replace("\r\n ", ""))
        assertEquals(CalendarIcs.fold("kurz"), "kurz")
    }

    @Test
    fun nextMeeting_withTime_isConvertedToUtc_respectingDst() {
        // Winterzeit: 14:00 Berlin = 13:00 UTC
        val m = meeting(summary = Summary(decisions = listOf("Die nächste Sitzung findet am 15.01.2027 um 14 Uhr statt.")))
        val n = NextMeetingDetector.detect(m, berlin)
        assertNotNull(n)
        assertEquals(LocalDate.of(2027, 1, 15), n!!.date)
        assertEquals(LocalTime.of(14, 0), n.time)
        val u = unfold(CalendarIcs.ics(m, berlin, now))
        assertTrue(u, u.contains("DTSTART:20270115T130000Z\r\nDTEND:20270115T140000Z\r\n"))
        assertTrue(u.contains("SUMMARY:Folgetermin: Teamsitzung\\; Fuhrpark\\, Ü-Wagen"))
        assertTrue(u.contains("LOCATION:Raum 1"))
        assertTrue(u.contains("UID:m-1-folgetermin@protokoll-ki"))

        // Sommerzeit: 9:30 Berlin = 7:30 UTC
        val summer = meeting(summary = Summary(openPoints = listOf("Nächster Termin: 10.06.2027, 9:30 Uhr")))
        assertTrue(unfold(CalendarIcs.ics(summer, berlin, now)).contains("DTSTART:20270610T073000Z"))
        // Andere Zeitzone, gleiche Ortszeit
        val ny = ZoneId.of("America/New_York")
        val nyMeeting = meeting(summary = Summary(decisions = listOf("Die nächste Sitzung findet am 15.01.2027 um 14 Uhr statt.")),
            createdAt = LocalDate.of(2026, 11, 23).atTime(10, 0).atZone(ny).toInstant().toEpochMilli())
        assertTrue(unfold(CalendarIcs.ics(nyMeeting, ny, now)).contains("DTSTART:20270115T190000Z"))
    }

    @Test
    fun nextMeeting_variants() {
        val day = LocalDate.of(2026, 11, 23)  // Montag
        fun f(s: String) = NextMeetingDetector.find(s, day)
        assertEquals(LocalDate.of(2026, 12, 7), f("Wir treffen uns wieder in zwei Wochen.")?.date)
        assertEquals(LocalDate.of(2027, 1, 15), f("Die nächste Dienstbesprechung ist am 15. Januar.")?.date)
        assertEquals(LocalDate.of(2026, 11, 24), f("Folgetermin: Dienstag, 10:00 Uhr")?.date)
        assertEquals(LocalTime.of(10, 0), f("Folgetermin: Dienstag, 10:00 Uhr")?.time)
        assertNull(f("Die nächste Sitzung ist heute."))                    // nicht nach dem Besprechungstag
        assertNull(f("Herr Wagner holt bis Freitag Angebote ein."))       // Frist, kein Termin
        assertNull(f("Die nächste Sitzung wird noch festgelegt."))
        // Satzgrenze: Frist im nächsten Satz zählt nicht
        assertNull(f("Die nächste Sitzung wird noch abgestimmt. Bis Ende Januar läuft die Anlage."))
        val noTime = f("Nächste Teamsitzung am 04.12.")
        assertEquals(LocalDate.of(2026, 12, 4), noTime?.date)
        assertNull(noTime?.time)
    }

    @Test
    fun nextMeeting_withoutTime_isAllDay_andTranscriptIsUsed() {
        val m = meeting(segments = listOf(
            Segment(0, 0f, 3f, "Gut, dann sehen wir uns wieder am 04.12.2026."),
        ))
        val u = unfold(CalendarIcs.ics(m, berlin, now))
        assertTrue(u, u.contains("DTSTART;VALUE=DATE:20261204\r\nDTEND;VALUE=DATE:20261205"))
        assertTrue(CalendarIcs.available(m, berlin))
        assertFalse(CalendarIcs.available(meeting(), berlin))
    }
}
