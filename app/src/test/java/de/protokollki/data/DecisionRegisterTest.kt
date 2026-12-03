package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Beschlussregister: Abstimmung, Fristen, Status, Suche, offene Beschlüsse für die nächste Sitzung und CSV
 * wortgleich mit dem PC (beschluesse_paritaet.json, pc/tests/test_beschluesse.py); JSON abwärtskompatibel.
 */
class DecisionRegisterTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("beschluesse_paritaet.json")!!.readText())
    private val today = LocalDate.parse(golden.getString("today"))
    private val meetings = golden.getJSONArray("meetings").let { a -> (0 until a.length()).map { meetingFromJson(a.getJSONObject(it)) } }
    private val new = meetingFromJson(golden.getJSONObject("new"))

    private fun json(e: DecisionRegister.Entry): Map<String, Any?> = mapOf(
        "meetingId" to e.meetingId, "meetingTitle" to e.meetingTitle, "createdAt" to e.createdAt, "date" to e.date,
        "art" to e.art, "artLabel" to e.artLabel, "number" to e.number, "text" to e.text, "key" to e.key, "ref" to e.ref,
        "source" to e.source, "vote" to e.vote, "result" to e.result, "due" to e.due, "status" to e.status,
        "note" to e.note, "overdue" to e.overdue,
    )

    private fun want(a: JSONArray): List<Map<String, Any?>> = (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        o.keys().asSequence().associateWith { k -> if (k == "createdAt") o.getLong(k) else o.get(k) }
    }

    private fun check(name: String, got: List<DecisionRegister.Entry>) =
        assertEquals(name, want(golden.getJSONObject("register").getJSONArray(name)), got.map { json(it) })

    @Test
    fun votesDuesKeysMatchPc() {
        val votes = golden.getJSONArray("votes")
        for (i in 0 until votes.length()) {
            val v = votes.getJSONArray(i)
            assertEquals(v.getString(0), DecisionRegister.Vote(v.getString(1), v.getString(2)), DecisionRegister.parseVote(v.getString(0)))
        }
        val dues = golden.getJSONArray("dues")
        for (i in 0 until dues.length()) {
            val d = dues.getJSONArray(i)
            assertEquals(d.getString(0), d.getString(2), DecisionRegister.parseDue(d.getString(0), LocalDate.parse(d.getString(1))))
        }
        val keys = golden.getJSONArray("keys")
        for (i in 0 until keys.length()) assertEquals(keys.getJSONArray(i).getString(1), DecisionRegister.key(keys.getJSONArray(i).getString(0)))
    }

    @Test
    fun registerFiltersMatchPc() {
        check("all", DecisionRegister.register(meetings, today))
        check("gremium", DecisionRegister.register(meetings, today, art = "GREMIENSITZUNG"))
        check("custom", DecisionRegister.register(meetings, today, art = "custom:vorstand-1"))
        check("query", DecisionRegister.register(meetings, today, query = "homeoffice  DIENST"))
        check("overdue", DecisionRegister.register(meetings, today, status = DecisionRegister.OVERDUE))
        check("done", DecisionRegister.register(meetings, today, status = DecisionRegister.DONE))
        check("dropped", DecisionRegister.register(meetings, today, status = DecisionRegister.DROPPED))
        val m0 = meetings[0]
        val m2 = DecisionRegister.withState(m0, DecisionRegister.key(m0.summary.decisions[1]), DecisionRegister.DONE, null, "Unterschrieben", 99)
        check("afterState", DecisionRegister.entries(m2, today))
        val arts = golden.getJSONArray("arts")
        assertEquals((0 until arts.length()).map { arts.getJSONArray(it).let { a -> a.getString(0) to a.getString(1) } },
            DecisionRegister.arts(meetings))
        assertEquals(golden.getString("csv"), DecisionRegister.csv(DecisionRegister.register(meetings, today)))
    }

    @Test
    fun openDecisionsForNextMeetingMatchPc() {
        val open = DecisionRegister.openFor(new, meetings, today)
        assertEquals(want(golden.getJSONArray("openFor")), open.map { json(it) })
        val prompt = golden.getJSONArray("prompt")
        open.forEachIndexed { i, e ->
            val p = prompt.getJSONArray(i)
            assertEquals(p.getString(0), DecisionRegister.promptText(e))
            assertEquals(p.getString(1), DecisionRegister.promptText(e, english = true))
            assertEquals(p.getString(2), DecisionRegister.promptOwner(e))
            assertEquals(p.getString(3), DecisionRegister.taskId(e))
            assertEquals(e.key, DecisionRegister.keyOfTaskId(DecisionRegister.taskId(e)))
        }
        // nur dieselbe Art, nur offene, überfällige zuerst; ältere als ein Jahr fallen weg
        assertTrue(open.all { it.art == "GREMIENSITZUNG" && it.status == DecisionRegister.OPEN })
        assertTrue(open.first().overdue)
        assertFalse(open.any { it.meetingId == "g0" })
        assertEquals(null, DecisionRegister.keyOfTaskId("t1"))
    }

    @Test
    fun jsonUnchangedWithoutStatesAndRoundTrip() {
        val m = meetings[0]
        assertFalse(m.toJson().has("decisionStates"))
        val m2 = DecisionRegister.withState(m, "abc", DecisionRegister.DONE, "2027-01-31", "Notiz", 42)
        val back = meetingFromJson(JSONObject(m2.toJson().toString()))
        assertEquals(m2.decisionStates, back.decisionStates)
        assertEquals(listOf(DecisionState("abc", DecisionRegister.DONE, "2027-01-31", "Notiz", 42)), back.decisionStates)
        // Format wie am PC
        assertEquals(golden.getJSONArray("meetings").getJSONObject(1).getJSONArray("decisionStates").toString().length > 0, true)
        val pcStates = meetings[1].decisionStates
        assertEquals(2, pcStates.size)
        assertEquals("erledigt im Dez.", pcStates[0].note)
        // zusammenführen: jüngere Änderung gewinnt
        val a = DecisionState("k", DecisionRegister.OPEN, changedAt = 1)
        val b = DecisionState("k", DecisionRegister.DONE, changedAt = 2)
        assertEquals(listOf(b), DecisionRegister.mergeStates(listOf(a), listOf(b)))
        assertEquals(listOf(b), DecisionRegister.mergeStates(listOf(b), listOf(a)))
    }

    @Test
    fun csvQuotesSemicolonsAndNewlines() {
        assertEquals("﻿a;\"b;c\";\"d\"\"e\";\"x\ny\"\r\n", Csv.table(listOf(listOf("a", "b;c", "d\"e", "x\ny"))))
    }
}
