package de.protokollki.assistent

import de.protokollki.calendar.CalEvent
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.TaskTracker
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import de.protokollki.engine.Lang
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Vorbereitung und Wochenübersicht wortgleich mit dem PC (assistent_paritaet.json, erzeugt von
 * pc/tools/assistent_paritaet.py, geprüft auch in pc/tests/test_assistent.py).
 */
class AssistentParityTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("assistent_paritaet.json")!!.readText())
    private val today = LocalDate.parse(golden.getString("today"))
    private val now = golden.getLong("now")
    private val meetings = golden.getJSONArray("meetings").let { a -> (0 until a.length()).map { meetingFromJson(a.getJSONObject(it)) } }
    private val utc = ZoneOffset.UTC

    private fun plain(v: Any?): Any? = when (v) {
        is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
        is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }
        JSONObject.NULL -> null
        is Int -> v.toLong()
        else -> v
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    private fun briefJson(b: Briefing): Map<String, Any?> = mapOf(
        "title" to b.title,
        "last" to b.last?.id,
        "series" to b.series.map { it.id },
        "tasks" to b.tasks.map { listOf(it.taskId, it.overdue, it.dueDate?.toString() ?: "") },
        "otherDue" to b.otherDue.map { it.taskId },
        "decisions" to b.decisions.map { listOf(it.meetingId, it.number.toLong(), it.overdue) },
        "openPoints" to b.openPoints,
        "deadlines" to b.deadlines.map { listOf(it.date.toString(), it.text, it.decision, it.overdue) },
        "agenda" to b.agenda,
        "empty" to b.isEmpty,
        "text" to BriefingRules.toText(b, Lang.DE, utc),
    )

    private fun weeklyJson(r: WeeklyReview): Map<String, Any?> = mapOf(
        "from" to r.from.toString(), "to" to r.to.toString(), "week" to r.week.toLong(),
        "meetings" to r.meetings.map { it.id },
        "newTasks" to r.newTasks.map { it.taskId }, "doneTasks" to r.doneTasks.map { it.taskId },
        "overdueTasks" to r.overdueTasks.map { it.taskId }, "dueNextWeek" to r.dueNextWeek.map { it.taskId },
        "decisions" to r.decisions.map { listOf(it.meetingId, it.number.toLong()) },
        "overdueDecisions" to r.overdueDecisions.map { listOf(it.meetingId, it.number.toLong()) },
        "empty" to r.isEmpty,
    )

    @Test
    fun briefingsMatchPc() {
        val a = golden.getJSONArray("briefings")
        for (i in 0 until a.length()) {
            val s = a.getJSONObject(i)
            val b = BriefingRules.build(
                meetings, today, now,
                title = if (s.isNull("title")) null else s.getString("title"),
                art = if (s.isNull("art")) null else s.getString("art"),
                eventAgenda = strings(s.optJSONArray("agenda")),
                zone = utc,
            )
            val want = plain(s.getJSONObject("want")) as Map<*, *>
            val got = plain(JSONObject(briefJson(b))) as Map<*, *>
            for (k in want.keys) if (want[k] != got[k]) println("PARITÄT ${s.getString("name")}.$k\n  PC:  ${want[k]}\n  App: ${got[k]}")
            assertEquals(s.getString("name"), want, got)
        }
    }

    @Test
    fun weeksMatchPc() {
        val a = golden.getJSONArray("weeks")
        for (i in 0 until a.length()) {
            val w = a.getJSONObject(i)
            val r = WeeklyRules.build(meetings, LocalDate.parse(w.getString("day")), today, utc)
            assertEquals(w.getString("day"), plain(w.getJSONObject("want")), plain(JSONObject(weeklyJson(r))))
        }
    }

    @Test
    fun seriesAndAgendaRules() {
        assertEquals(setOf("teamsitzung", "nord"), BriefingRules.titleWords("Teamsitzung Nord 03.12.2026"))
        assertEquals(emptySet<String>(), BriefingRules.titleWords("Besprechung vom 3. Dezember"))
        assertTrue(BriefingRules.similar(setOf("teamsitzung", "nord"), setOf("teamsitzung")))
        assertFalse(BriefingRules.similar(setOf("teamsitzung", "nord", "süd"), setOf("teamsitzung")))
        assertEquals(listOf("Haushalt", "Dates and deadlines", "Any other business"),
            BriefingRules.agenda(null, listOf("Haushalt"), emptyList(), emptyList(), emptyList(), true, Lang.EN, utc))
        // laufende Aufnahme: sich selbst nicht als frühere Sitzung zählen
        val b = BriefingRules.build(meetings, today, now, title = "Teamsitzung Nord", excludeId = "m2", zone = utc)
        assertEquals("m1", b.last?.id)
        // ohne Besprechungen: leer, nur „Verschiedenes“ als Vorschlag
        val empty = BriefingRules.build(emptyList(), today, now, zone = utc)
        assertTrue(empty.isEmpty)
        assertNull(empty.last)
        assertEquals(listOf("Verschiedenes"), empty.agenda)
    }

    @Test
    fun calendarEventsForBriefing() {
        val t0 = 1_000_000_000_000L
        val events = listOf(
            CalEvent("Urlaub", t0, t0 + 86_400_000, allDay = true),
            CalEvent("Teamsitzung", t0 + 3_600_000, t0 + 7_200_000),
            CalEvent("Vorstand", t0 + 30 * 60_000, t0 + 90 * 60_000),
        )
        assertEquals("Vorstand", BriefingRules.nextEvent(events, t0)?.title)
        // 15 Minuten vorher: Vorstand (Beginn in 30 min) → Alarm in 15 min
        assertEquals("Vorstand" to t0 + 15 * 60_000, BriefingRules.nextAlarm(events, t0, 15).let { it!!.first.title to it.second })
        // 45 Minuten vorher: für den Vorstand zu spät, also die Teamsitzung
        assertEquals("Teamsitzung", BriefingRules.nextAlarm(events, t0, 45)?.first?.title)
        assertNull(BriefingRules.nextAlarm(events, t0 + 3 * 3_600_000, 15))
    }

    @Test
    fun weeklyTriggerAndDoneStamp() {
        val zone = ZoneOffset.UTC
        // Donnerstag 03.12.2026 10:00 → Freitag 04.12. 15:00
        val at = WeeklyRules.nextTrigger(LocalDateTime.of(2026, 12, 3, 10, 0), 5, 15 * 60, zone)
        assertEquals(LocalDateTime.of(2026, 12, 4, 15, 0).toInstant(zone).toEpochMilli(), at)
        // Freitag 16:00 → nächster Freitag
        val next = WeeklyRules.nextTrigger(LocalDateTime.of(2026, 12, 4, 16, 0), 5, 15 * 60, zone)
        assertEquals(LocalDateTime.of(2026, 12, 11, 15, 0).toInstant(zone).toEpochMilli(), next)
        assertEquals(LocalDate.of(2026, 11, 30), WeeklyRules.weekStart(LocalDate.of(2026, 12, 6)))

        val m = Meeting("x", "T", 1L, audioFile = "", tasks = listOf(TaskItem("a", id = "a"), TaskItem("b", id = "b", done = true)))
        val s = TaskTracker.stampDone(m, m.copy(tasks = listOf(TaskItem("a", id = "a", done = true), m.tasks[1])), 1000L)
        assertEquals(listOf(1000L, 0L), s.tasks.map { it.doneAt })
        assertEquals(1000L, meetingFromJson(s.toJson()).tasks[0].doneAt)
        assertFalse(m.toJson().getJSONArray("tasks").getJSONObject(0).has("doneAt"))   // ältere Dateien bleiben gleich
        val back = TaskTracker.stampDone(s, s.copy(tasks = listOf(TaskItem("a", id = "a"), s.tasks[1])), 2000L)
        assertEquals(0L, back.tasks[0].doneAt)
        // Kopie ohne Zeitpunkt (z. B. neu aufgebaut) behält den alten
        val kept = TaskTracker.stampDone(s, s.copy(tasks = listOf(TaskItem("a", id = "a", done = true), s.tasks[1])), 3000L)
        assertEquals(1000L, kept.tasks[0].doneAt)
    }

    @Test
    fun exportBlocks() {
        val r = WeeklyRules.build(meetings, today, today, utc)
        val blocks = de.protokollki.export.AssistantExport.weeklyBlocks(r, "Caritas", Lang.DE, utc)
        val text = blocks.joinToString("\n") { it.toString() }
        assertTrue(text.contains("Wochenübersicht") && text.contains("KW 49") && text.contains("Überfällige Aufgaben"))
        val b = BriefingRules.build(meetings, today, now, title = "Teamsitzung Nord", zone = utc)
        val bt = de.protokollki.export.AssistantExport.briefingBlocks(b, "", Lang.DE, utc).joinToString("\n") { it.toString() }
        assertTrue(bt.contains("Vorschlag Tagesordnung") && bt.contains("Fahrzeugwartung"))
        // unbenutzte Felder sinnvoll gesetzt
        assertEquals(MeetingStatus.RECORDING, meetings.first { it.id == "m5" }.status)
        assertEquals(ProtocolTemplate.TEAMSITZUNG, meetings.first { it.id == "m1" }.template)
        assertTrue(Summary().isEmpty)
    }
}
