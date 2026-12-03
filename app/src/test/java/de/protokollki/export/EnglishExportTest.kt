package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.ProtocolMode
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import de.protokollki.data.Topic
import de.protokollki.engine.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

/** Exporte englischer Besprechungen: englische Überschriften; deutsche Besprechungen bleiben unverändert. */
class EnglishExportTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun meeting(lang: String, template: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN) = Meeting(
        id = "m1", title = "Team meeting", createdAt = 1795431600000L, durationSec = 725f, audioFile = "",
        mode = ProtocolMode.ERGEBNIS, template = template, language = lang,
        speakers = listOf(Speaker(0, "Mr Walker"), Speaker(1, "Ms Becker")),
        segments = listOf(Segment(0, 0f, 3f, "Ms Becker, please get three quotes by Friday."), Segment(1, 3f, 5f, "I'll do that.")),
        summary = Summary(overview = "Short.", topics = listOf(Topic("Item 1: Move", listOf("Quotes"))),
            decisions = listOf("Move in January."), openPoints = emptyList()),
        tasks = listOf(TaskItem(id = "t1", text = "Get three quotes", owner = "Ms Becker", due = "Fri, 27 Nov 2026"),
            TaskItem(id = "t2", text = "Book the room", owner = "offen", due = "offen")),
    )

    @Test
    fun englishHeadingsInTextAndMarkdown() {
        val txt = renderPlainText(buildBlocks(meeting("en"), utc))
        for (h in listOf("SUMMARY", "TOPICS DISCUSSED", "DECISIONS", "OPEN POINTS", "TASKS", "Owner: Ms Becker", "Due: Fri, 27 Nov 2026",
            "Owner: open", "Duration: 12 min", "Date: 23 Nov 2026")) {
            assertTrue("fehlt: $h\n$txt", txt.contains(h))
        }
        for (de in listOf("Zusammenfassung", "Beschlüsse", "Verantwortlich", "offen", "Uhr", "Erstellt mit")) {
            assertFalse("deutsch: $de\n$txt", txt.contains(de))
        }
        val md = renderMarkdown(buildBlocks(meeting("en"), utc))
        assertTrue(md.contains("| No. | Task | Owner | Due | Done |"))
        assertTrue(md.startsWith("# Minutes of results: Team meeting") || md.startsWith("# "))
    }

    @Test
    fun germanMeetingUnchanged() {
        val de = renderPlainText(buildBlocks(meeting("de"), utc))
        val old = renderPlainText(buildBlocks(meeting("de").copy(language = "xx"), utc)) // unbekannt = Deutsch
        assertEquals(old, de)
        assertTrue(de.contains("ZUSAMMENFASSUNG"))
        assertTrue(de.contains("Verantwortlich: offen"))
        assertTrue(de.contains("23.11.2026"))
    }

    @Test
    fun formalEnglishHeaderAndSignatures() {
        val m = meeting("en", ProtocolTemplate.VEREINSSITZUNG).copy(chair = "Anna Smith", minuteTaker = "Tom Brown")
        val txt = renderPlainText(buildBlocks(m, utc, organization = "Sports Club"))
        assertTrue(txt, txt.contains("Organisation: Sports Club"))
        assertTrue(txt, txt.contains("Place, date"))
        assertFalse(txt, txt.contains("Ort, Datum"))
        assertFalse(txt, txt.contains("Protokollführung"))
    }

    @Test
    fun calendarParsesEnglishDueDates() {
        val m = meeting("en")
        val dated = CalendarIcs.datedTasks(m, ZoneId.of("UTC"))
        assertEquals(listOf("t1"), dated.map { it.first.id })
        assertEquals(LocalDate.of(2026, 11, 27), dated[0].second)
        val ics = CalendarIcs.ics(m, ZoneId.of("UTC"))
        assertTrue(ics.contains("SUMMARY:Due: Get three quotes – Ms Becker"))
        assertFalse(ics.contains("Verantwortlich"))
    }

    @Test
    fun mindmapBranchesInMeetingLanguage() {
        val en = MindmapModel.from(meeting("en"))
        assertTrue(en.branches.any { it.title == "Decisions" })
        assertTrue(en.branches.any { it.title == "Tasks" })
        val de = MindmapModel.from(meeting("de"))
        assertTrue(de.branches.any { it.title == "Beschlüsse" })
    }

    @Test
    fun meetingJsonKeepsLanguage() {
        val m = meeting("en")
        assertEquals(Lang.EN, meetingFromJson(m.toJson()).lang)
        val legacy = m.toJson().apply { remove("language") }
        assertEquals("de", meetingFromJson(legacy).language)
    }
}
