package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.data.TaskItem
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import de.protokollki.data.versionFromJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Branchen-Fassungen wortgleich mit dem PC (dieselbe Datei prüft pc/tests/test_branchenarbeit.py):
 * Arten je Branche, Prompts, Fristberechnung, Fristen, Risikohinweise, ICD-Vorschläge, Beschlussprüfung.
 */
class BranchenarbeitTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("branchen_paritaet.json")!!.readText())
    private val meetings: Map<String, Meeting> = golden.getJSONArray("meetings").let { a ->
        (0 until a.length()).map { meetingFromJson(a.getJSONObject(it)) }.associateBy { it.id }
    }
    private val date = golden.getString("date")

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun rows(key: String): List<JSONArray> = golden.getJSONArray(key).let { a -> (0 until a.length()).map { a.getJSONArray(it) } }

    private fun taskJson(t: TaskItem) = mapOf("text" to t.text, "owner" to t.owner, "due" to t.due, "id" to t.id,
        "ref" to t.ref, "edited" to t.edited)

    private fun tasksFrom(a: JSONArray) = (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        mapOf("text" to o.getString("text"), "owner" to o.getString("owner"), "due" to o.getString("due"),
            "id" to o.getString("id"), "ref" to o.getInt("ref"), "edited" to o.getBoolean("edited"))
    }

    @Test
    fun kindsAndPromptsMatchPc() {
        for (r in rows("kinds")) assertEquals(r.toString(), r.getJSONArray(2).strings(), Branchenarbeit.kindsFor(r.getString(0), r.getJSONArray(1).strings()))
        assertEquals(golden.getJSONArray("allKinds").strings(), Versions.KINDS)
        val prompts = golden.getJSONArray("prompts")
        for (i in 0 until prompts.length()) {
            val c = prompts.getJSONObject(i)
            val (system, user) = Versions.buildPrompt(meetings.getValue(c.getString("meeting")), c.getString("kind"),
                c.getString("role"), "de", date, c.getInt("context"))
            val what = "${c.getString("meeting")}/${c.getString("kind")}/${c.getString("role")}/${c.getInt("context")}"
            assertEquals(what, c.getString("system"), system)
            assertEquals(what, c.getString("user"), user)
        }
        for (r in rows("labels")) assertEquals(r.getString(2), Versions.label(MeetingVersion("x", r.getString(0), r.getString(1))))
        val req = golden.getJSONObject("requests")
        val out = req.getJSONArray("output")
        val expected = (0 until out.length()).map { out.getJSONObject(it).let { o -> Versions.Request(o.getString("kind"), o.getString("role"), o.getString("lang")) } }
        assertEquals(expected, Versions.requestsFromJson(req.getJSONArray("input")))
        for (r in rows("finish")) assertEquals(r.getString(2), Versions.finish(r.getString(0), r.getString(1)))
        for (r in rows("external")) assertEquals(r.toString(), r.getBoolean(2), Versions.isExternalFor(r.getString(0), r.getString(1)))
    }

    @Test
    fun calendarMatchesPc() {
        for (r in rows("easter")) assertEquals(LocalDate.parse(r.getString(1)), Branchenarbeit.easter(r.getInt(0)))
        for (r in rows("holidays")) {
            assertEquals(r.getJSONArray(1).strings(), Branchenarbeit.holidays(r.getInt(0)).keys.map { it.toString() }.sorted())
        }
        for (r in rows("periods")) {
            assertEquals(r.toString(), r.getString(3), Branchenarbeit.addPeriod(LocalDate.parse(r.getString(0)), r.getInt(1), r.getString(2)).toString())
        }
        val regeln = Branchenarbeit.REGELN.associateBy { it.id }
        for (r in rows("computes")) {
            val (end, safe, note) = Branchenarbeit.compute(regeln.getValue(r.getString(0)), LocalDate.parse(r.getString(1)))
            assertEquals(r.toString(), listOf(r.getString(2), r.getString(3), r.getString(4)), listOf(end.toString(), safe.toString(), note))
        }
    }

    @Test
    fun fristenMatchPc() {
        for (r in rows("detectLaw")) assertEquals(r.getString(0), r.getString(1), Branchenarbeit.detectLaw(meetings.getValue(r.getString(0))))
        for (r in rows("normalizeLaw")) assertEquals(r.getString(1), Branchenarbeit.normalizeLaw(r.getString(0)))
        val fs = golden.getJSONArray("fristen")
        for (i in 0 until fs.length()) {
            val c = fs.getJSONObject(i)
            val (text, tasks) = Branchenarbeit.fristenText(meetings.getValue(c.getString("meeting")), c.getString("branche"),
                c.getString("role"), LocalDate.parse(c.getString("start")))
            val what = "${c.getString("meeting")}/${c.getString("role")}/${c.getString("start")}"
            assertEquals(what, c.getString("text"), text)
            assertEquals(what, tasksFrom(c.getJSONArray("tasks")), tasks.map { taskJson(it) })
        }
    }

    @Test
    fun rulesMatchPc() {
        for (r in rows("risiko")) assertEquals(r.getString(2), Branchenarbeit.risikohinweiseText(meetings.getValue(r.getString(0)), r.getString(1)))
        for (r in rows("icd")) assertEquals(r.getString(2), Branchenarbeit.icdText(meetings.getValue(r.getString(0)), r.getString(1)))
        for (r in rows("votes")) assertEquals(r.getString(0), r.getString(1), Branchenarbeit.checkVote(r.getString(0)))
        for (r in rows("quorums")) {
            val q = Branchenarbeit.parseQuorum(r.getString(0))
            val e = r.getJSONArray(1)
            assertEquals(r.getString(0), listOf(e.getInt(0), e.getInt(1), e.getString(2)), listOf(q.present, q.members, q.required))
        }
        val verein = meetings.getValue("golden-verein")
        for (r in rows("verein")) assertEquals(r.getString(0), r.getString(1), Branchenarbeit.beschlusspruefungText(verein, r.getString(0)))
        for (r in rows("generate")) {
            val (text, tasks) = Branchenarbeit.generateText(meetings.getValue(r.getString(0)), r.getString(1), r.getString(2))
            assertEquals(r.getString(3), text)
            assertEquals(tasksFrom(r.getJSONArray(4)), tasks.map { taskJson(it) })
        }
    }

    @Test
    fun ruleKindsNeedNoModelAndTasksSurviveJson() {
        val noModel = object : TextModel {
            override val contextSize = 8192
            override fun countTokens(text: String) = 1
            override fun complete(system: String, user: String, maxTokens: Int, temperature: Float, grammar: String?,
                                  progress: LlmProgress?): String = throw AssertionError("kein Sprachmodell erwartet")
        }
        val m = meetings.getValue("golden-mav")
        val v = Versions.generate(m, Versions.Request("fristen", "MAVO"), noModel)!!
        assertEquals("", v.model)
        assertTrue(v.tasks.isNotEmpty())
        assertEquals("Fristen (MAVO)", Versions.label(v))
        val back = versionFromJson(JSONObject(v.toJson().toString()))!!
        assertEquals(v.tasks.map { it.due }, back.tasks.map { it.due })
        // übernehmen: gleiche Kennung ersetzt, keine Doppelten
        val once = Branchenarbeit.adoptTasks(m, v.tasks)
        val twice = Branchenarbeit.adoptTasks(once, v.tasks)
        assertEquals(once.tasks.size, twice.tasks.size)
        assertEquals(m.tasks.size + v.tasks.size, twice.tasks.size)
        assertTrue(twice.tasks.filter { it.id.startsWith("frist-") }.all { it.edited })
    }

    @Test
    fun patientLetterIsGroundedAndMarked() {
        val model = object : TextModel {
            override val contextSize = 8192
            override fun countTokens(text: String) = text.length / 3 + 1
            override fun complete(system: String, user: String, maxTokens: Int, temperature: Float, grammar: String?,
                                  progress: LlmProgress?): String =
                "## Warum waren Sie bei uns?\n- Sie haben Bluthochdruck.\n- Frau Müller bekommt 50 mg Metoprolol."
        }
        val v = Versions.generate(meetings.getValue("golden-med"), Versions.Request("patientenbrief", "Herr Yilmaz"), model)!!
        assertTrue(v.text.startsWith(Versions.ARZTBRIEF_MARK))
        assertFalse(v.text.contains("Metoprolol"))
        assertTrue(v.text.contains("Bluthochdruck"))
    }
}
