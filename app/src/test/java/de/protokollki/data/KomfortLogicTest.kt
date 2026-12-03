package de.protokollki.data

import de.protokollki.export.CONSENT_SENTENCE
import de.protokollki.export.buildBlocks
import de.protokollki.export.Block
import de.protokollki.engine.Lang
import de.protokollki.i18n.Texts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/** Fälligkeitslogik (Erinnerungen, Widget), Filter/Sortierung der Liste, neue Felder im Datenformat, Einwilligungs-Vermerk. */
class KomfortLogicTest {

    private val day = 24L * 3600 * 1000
    private val now = 1_800_000_000_000L

    private fun meeting(
        id: String,
        ageDays: Int = 0,
        tasks: List<TaskItem> = emptyList(),
        tags: List<String> = emptyList(),
        template: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN,
        participants: List<String> = emptyList(),
        speakers: List<Speaker> = emptyList(),
        title: String = id,
        duration: Float = 60f,
    ) = Meeting(
        id = id, title = title, createdAt = now - ageDays * day, durationSec = duration, audioFile = "",
        tasks = tasks, tags = tags, template = template, participants = participants, speakers = speakers,
    )

    // ------------------------------------------------------------------ Fälligkeit

    @Test
    fun parsesDueDatesFromResolverAndEnglish() {
        assertEquals(LocalDate.of(2026, 12, 5), DueTasks.parse("Fr, 05.12.2026"))
        assertEquals(LocalDate.of(2026, 12, 5), DueTasks.parse("5.12.2026"))
        assertEquals(LocalDate.of(2026, 12, 5), DueTasks.parse("Fri, 5 Dec 2026"))
        assertNull(DueTasks.parse("offen"))
        assertNull(DueTasks.parse("bis Freitag"))
        assertNull(DueTasks.parse("31.02.2026"))
    }

    @Test
    fun dueByCollectsTodayAndOverdueOpenTasksOnly() {
        val today = LocalDate.of(2026, 12, 3)
        val m1 = meeting("m1", ageDays = 1, tasks = listOf(
            TaskItem("heute", due = "Do, 03.12.2026", id = "t1"),
            TaskItem("morgen", due = "Fr, 04.12.2026", id = "t2"),
            TaskItem("gestern", due = "Mi, 02.12.2026", id = "t3"),
            TaskItem("erledigt", due = "Do, 03.12.2026", done = true, id = "t4"),
            TaskItem("ohne Frist", due = "offen", id = "t5"),
            TaskItem("uralt", due = "01.01.2026", id = "t6"),
        ))
        val due = DueTasks.dueBy(listOf(m1), today)
        assertEquals(listOf("gestern", "heute"), due.map { it.task.text })
        assertTrue(due.first().isOverdue(today))
        assertFalse(due.last().isOverdue(today))
        assertEquals(listOf("heute"), DueTasks.dueOn(listOf(m1), today).map { it.task.text })
    }

    @Test
    fun nextTriggerTodayOrTomorrow() {
        val zone = ZoneId.of("Europe/Berlin")
        val before = LocalDateTime.of(2026, 12, 3, 7, 30)
        assertEquals(LocalDateTime.of(2026, 12, 3, 8, 0).atZone(zone).toInstant().toEpochMilli(),
            DueTasks.nextTrigger(before, 8 * 60, zone))
        val after = LocalDateTime.of(2026, 12, 3, 8, 0)
        assertEquals(LocalDateTime.of(2026, 12, 4, 8, 0).atZone(zone).toInstant().toEpochMilli(),
            DueTasks.nextTrigger(after, 8 * 60, zone))
        // Zeitumstellung: 29.03.2026 08:00 MESZ
        val dst = LocalDateTime.of(2026, 3, 28, 9, 0)
        assertEquals(LocalDateTime.of(2026, 3, 29, 8, 0).atZone(zone).toInstant().toEpochMilli(),
            DueTasks.nextTrigger(dst, 8 * 60, zone))
        assertEquals("07:05", DueTasks.formatTime(7 * 60 + 5))
    }

    // ------------------------------------------------------------------ Filter und Sortierung

    private val list = listOf(
        meeting("a", ageDays = 1, tags = listOf("Team"), template = ProtocolTemplate.DIENSTBESPRECHUNG,
            tasks = listOf(TaskItem("x", owner = "Frau Becker")), duration = 300f, title = "Zebra"),
        meeting("b", ageDays = 20, tags = listOf("Fall Müller", "team"), participants = listOf("Anna Schmidt"),
            tasks = listOf(TaskItem("y", done = true)), duration = 900f, title = "Alpha"),
        meeting("c", ageDays = 200, speakers = listOf(Speaker(0, "Person 1"), Speaker(1, "Ben Wagner")), title = "Mitte"),
    )

    private fun ids(f: MeetingFilter, s: MeetingSort = MeetingSort.NEWEST) = list.filterAndSort(f, s, now).map { it.id }

    @Test
    fun filterByTagTemplatePersonPeriodAndOpenTasks() {
        assertEquals(listOf("a", "b", "c"), ids(MeetingFilter()))
        assertEquals(listOf("a", "b"), ids(MeetingFilter(tag = "TEAM")))
        assertEquals(listOf("b"), ids(MeetingFilter(tag = "fall müller")))
        assertEquals(listOf("a"), ids(MeetingFilter(template = "DIENSTBESPRECHUNG")))
        assertEquals(listOf("b"), ids(MeetingFilter(person = "anna schmidt")))
        assertEquals(listOf("c"), ids(MeetingFilter(person = "Ben Wagner")))
        assertEquals(emptyList<String>(), ids(MeetingFilter(person = "Person 1")))   // Standardname zählt nicht
        assertEquals(listOf("a"), ids(MeetingFilter(person = "Frau Becker")))      // Verantwortliche zählen
        assertEquals(listOf("a"), ids(MeetingFilter(period = MeetingPeriod.WEEK)))
        assertEquals(listOf("a", "b"), ids(MeetingFilter(period = MeetingPeriod.QUARTER)))
        assertEquals(listOf("a"), ids(MeetingFilter(openTasks = true)))
        assertEquals(listOf("a"), ids(MeetingFilter(tag = "team", openTasks = true)))
        assertFalse(MeetingFilter().isActive)
        assertTrue(MeetingFilter(openTasks = true).isActive)
    }

    @Test
    fun sortOrders() {
        assertEquals(listOf("c", "b", "a"), ids(MeetingFilter(), MeetingSort.OLDEST))
        assertEquals(listOf("b", "c", "a"), ids(MeetingFilter(), MeetingSort.TITLE))
        assertEquals(listOf("b", "a", "c"), ids(MeetingFilter(), MeetingSort.LONGEST))
        assertEquals("a", ids(MeetingFilter(), MeetingSort.OPEN_TASKS).first())
        assertTrue(MeetingSort.NEWEST.byDate && !MeetingSort.TITLE.byDate)
    }

    @Test
    fun optionListsAndTagCleaning() {
        assertEquals(listOf("Team", "Fall Müller"), MeetingFilter.allTags(list))
        assertEquals(setOf("Frau Becker", "Anna Schmidt", "Ben Wagner"), MeetingFilter.allPeople(list).toSet())
        assertEquals("DIENSTBESPRECHUNG", MeetingFilter.templateKey(list[0]))
        assertEquals("custom:abc", MeetingFilter.templateKey(list[0].copy(customTemplateId = "abc")))
        assertEquals(listOf("Team", "Fall Müller", "Projekt X"), MeetingFilter.cleanTags(listOf("#Team, team", " Fall  Müller ;Projekt X", "")))
    }

    // ------------------------------------------------------------------ Datenformat und Einwilligung

    @Test
    fun newFieldsRoundTripAndDefaultForOldFiles() {
        val m = meeting("j", tags = listOf("Team", "Fall")).copy(consentNoted = true)
        val back = meetingFromJson(JSONObject(m.toJson().toString()))
        assertEquals(listOf("Team", "Fall"), back.tags)
        assertTrue(back.consentNoted)
        val old = meetingFromJson(JSONObject("""{"id":"o","title":"Alt","createdAt":1,"audioFile":""}"""))
        assertEquals(emptyList<String>(), old.tags)
        assertFalse(old.consentNoted)
    }

    @Test
    fun consentSentenceOnlyWhenNoted_andRecordedConsentWins() {
        val utc = TimeZone.getTimeZone("UTC")
        fun paragraphs(m: Meeting) = buildBlocks(m, utc).filterIsInstance<Block.Paragraph>().map { it.text }
            .filter { it == CONSENT_SENTENCE || it.startsWith("All attendees") || it.startsWith("Einwilligung der Anwesenden") }
        val m = meeting("k")
        assertEquals(emptyList<String>(), paragraphs(m))
        assertEquals(listOf(CONSENT_SENTENCE), paragraphs(m.copy(consentNoted = true)))
        assertEquals(listOf(CONSENT_SENTENCE), paragraphs(m.copy(consentNoted = true, template = ProtocolTemplate.VEREINSSITZUNG)))
        assertEquals(listOf("All attendees were informed about the recording."), paragraphs(m.copy(consentNoted = true, language = "en")))
        assertTrue(Texts.has(Lang.EN, CONSENT_SENTENCE))
        // erfasste Einwilligung ersetzt den Hinweis-Vermerk, nichts doppelt
        val withConsent = m.copy(consentNoted = true, consent = MeetingConsent(participants = listOf("Anna")))
        val ps = paragraphs(withConsent)
        assertEquals(1, ps.size)
        assertTrue(ps[0], ps[0].startsWith("Einwilligung der Anwesenden eingeholt"))
        // Labels der Auswahllisten sind übersetzt
        (MeetingSort.entries.map { it.label } + MeetingPeriod.entries.map { it.label } + MicPreference.entries.map { it.label })
            .forEach { assertTrue("ohne Übersetzung: $it", Texts.has(Lang.EN, it)) }
    }
}
