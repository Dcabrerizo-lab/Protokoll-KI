package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bearbeiten von Hand: Ersetzen, Teilen, Zusammenführen, Protokoll/Aufgaben, „Neu erstellen“ mit
 * Handänderungen und das Datenformat. Die gemeinsamen Fälle (bearbeiten_faelle.json) prüft auch die
 * PC-Version (pc/tests/test_edits.py), damit beide gleich arbeiten.
 */
class ManualEditTest {

    private val golden = JSONObject(javaClass.classLoader!!.getResource("bearbeiten_faelle.json")!!.readText())
    private val base = meetingFromJson(golden.getJSONObject("meeting"))

    // ------------------------------------------------------------ Vergleich mit den gemeinsamen Fällen

    private fun ints(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getInt(it) }
    private fun strs(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    private fun checkSegments(name: String, exp: JSONArray, got: List<Segment>) {
        assertEquals("$name: Anzahl Beiträge", exp.length(), got.size)
        for (i in 0 until exp.length()) {
            val e = exp.getJSONObject(i)
            val g = got[i]
            assertEquals("$name[$i].s", e.getInt("s"), g.speakerId)
            assertEquals("$name[$i].a", e.getDouble("a"), g.start.toDouble(), 0.011)
            assertEquals("$name[$i].b", e.getDouble("b"), g.end.toDouble(), 0.011)
            assertEquals("$name[$i].t", e.getString("t"), g.text)
            assertEquals("$name[$i].e", e.optBoolean("e", false), g.edited)
        }
    }

    private fun checkSummary(name: String, e: JSONObject, s: Summary) {
        assertEquals("$name overview", e.getString("overview"), s.overview)
        val topics = e.getJSONArray("topics")
        assertEquals("$name topics", topics.length(), s.topics.size)
        for (i in 0 until topics.length()) {
            val t = topics.getJSONObject(i)
            assertEquals("$name topic $i", t.getString("title"), s.topics[i].title)
            assertEquals("$name topic $i points", strs(t.getJSONArray("points")), s.topics[i].points)
            assertEquals("$name topic $i refs", ints(t.getJSONArray("refs")), s.topics[i].refs)
            assertEquals("$name topic $i edited", t.optBoolean("edited", false), s.topics[i].edited)
        }
        assertEquals("$name decisions", strs(e.getJSONArray("decisions")), s.decisions)
        assertEquals("$name decisionRefs", ints(e.getJSONArray("decisionRefs")), s.decisionRefs)
        assertEquals("$name openPoints", strs(e.getJSONArray("openPoints")), s.openPoints)
        assertEquals("$name openPointRefs", ints(e.getJSONArray("openPointRefs")), s.openPointRefs)
        assertEquals("$name overviewEdited", e.optBoolean("overviewEdited", false), s.overviewEdited)
        assertEquals("$name decisionsEdited", e.optBoolean("decisionsEdited", false), s.decisionsEdited)
        assertEquals("$name openPointsEdited", e.optBoolean("openPointsEdited", false), s.openPointsEdited)
    }

    private fun checkTasks(name: String, exp: JSONArray, got: List<TaskItem>) {
        assertEquals("$name: Anzahl Aufgaben", exp.length(), got.size)
        for (i in 0 until exp.length()) {
            val e = exp.getJSONObject(i)
            val g = got[i]
            assertEquals("$name task $i", e.getString("text"), g.text)
            assertEquals("$name task $i owner", e.getString("owner"), g.owner)
            assertEquals("$name task $i id", e.getString("id"), g.id)
            assertEquals("$name task $i ref", e.getInt("ref"), g.ref)
            assertEquals("$name task $i edited", e.optBoolean("edited", false), g.edited)
        }
    }

    @Test
    fun commonCasesMatchPcVersion() {
        val cases = golden.getJSONArray("faelle")
        assertTrue(cases.length() >= 10)
        for (c in 0 until cases.length()) {
            val f = cases.getJSONObject(c)
            val name = f.getString("name")
            val m = when (f.getString("op")) {
                "replace" -> ManualEdit.replaceAll(base, f.getString("find"), f.getString("repl"), f.getBoolean("wholeWord"))
                "split" -> ManualEdit.splitSegment(base, f.getInt("index"), f.getString("text"), f.getInt("pos"),
                    if (f.isNull("speaker")) null else f.getInt("speaker"))
                "merge" -> ManualEdit.mergeWithPrevious(base, f.getInt("index"))
                else -> ManualEdit.editSegmentText(base, f.getInt("index"), f.getString("text"))
            }
            val exp = f.getJSONObject("expect")
            checkSegments(name, exp.getJSONArray("segments"), m.segments)
            checkSummary(name, exp.getJSONObject("summary"), m.summary)
            checkTasks(name, exp.getJSONArray("tasks"), m.tasks)
            val sp = exp.getJSONArray("speakers")
            assertEquals("$name speakers", (0 until sp.length()).map { sp.getJSONObject(it).getInt("id") }, m.speakers.map { it.id })
            val fu = exp.getJSONArray("followUps")
            assertEquals("$name followUps", (0 until fu.length()).map { fu.getJSONObject(it).getInt("ref") }, m.followUps.map { it.ref })
            if (f.has("count")) {
                val n = ManualEdit.count(base, f.getString("find"), f.getString("repl"), f.getBoolean("wholeWord"))
                assertEquals("$name count", ints(f.getJSONArray("count")), listOf(n.transcript, n.protocol))
            }
        }
    }

    @Test
    fun regenerateKeepsManualEdits() {
        val k = golden.getJSONObject("neuErstellen")
        val old = meetingFromJson(k.getJSONObject("old"))
        val newJson = JSONObject(golden.getJSONObject("meeting").toString())
        val n = k.getJSONObject("new")
        newJson.put("summary", n.getJSONObject("summary")).put("tasks", n.getJSONArray("tasks"))
        val nm = meetingFromJson(newJson)
        val (s, t) = ManualEdit.keepEdited(old, nm.summary, nm.tasks)
        checkSummary("neu", k.getJSONObject("expect").getJSONObject("summary"), s)
        checkTasks("neu", k.getJSONObject("expect").getJSONArray("tasks"), t)
        // ohne Handänderungen: neues Protokoll unverändert
        assertEquals(nm.summary to nm.tasks, ManualEdit.keepEdited(base, nm.summary, nm.tasks))
        assertTrue(old.hasProtocolEdits)
        assertFalse(ManualEdit.clearProtocolEdits(old).hasProtocolEdits)
    }

    // ------------------------------------------------------------ Einzelregeln

    @Test
    fun replaceIgnoresCaseAndWholeWords() {
        val c = ManualEdit.count(base, "MAIER", "Meier", wholeWord = true)
        assertEquals(2, c.transcript)          // „Maierhofer“ zählt nicht
        assertEquals(3, c.protocol)
        assertEquals(ManualEdit.Matches(0, 0), ManualEdit.count(base, "  ", "x"))
        // Sonderzeichen im Suchtext werden wörtlich genommen, $ im Ersatz ebenso
        val m = ManualEdit.replaceAll(base, "Nord", "Nord ($1)")
        assertTrue(m.segments[3].text.contains("Nord ($1)"))
        assertTrue(m.segments[3].edited)
        assertFalse(m.summary.topics[1].edited)    // Protokoll nur korrigiert, nicht als bearbeitet markiert
    }

    @Test
    fun splitPointAndTime() {
        assertEquals(6, ManualEdit.splitPoint("Hallo Welt", 8))
        assertEquals(5, ManualEdit.splitPoint("Hallo Welt", 5))
        assertFalse(ManualEdit.canSplit("Hallo", 0))
        assertTrue(ManualEdit.canSplit("Hallo Welt", 6))
        assertEquals(12.5f, ManualEdit.splitTime(10f, 20f, 1, 3), 0.001f)
        assertEquals(5f, ManualEdit.splitTime(5f, 5f, 1, 1), 0.001f)
        // neuer Sprecher wird angelegt, Zeiten bleiben lückenlos
        val m = ManualEdit.splitSegment(base, 1, base.segments[1].text, 40, speakerId = 7, newName = "Dora")
        assertEquals("Dora", m.speakerName(7))
        assertEquals(m.segments[1].end, m.segments[2].start)
        assertEquals(base.segments[1].start, m.segments[1].start)
        assertEquals(base.segments[1].end, m.segments[2].end)
    }

    @Test
    fun protocolEditing() {
        var m = ManualEdit.setOverview(base, "Neuer Überblick")
        assertTrue(m.summary.overviewEdited)
        assertEquals(m, ManualEdit.setOverview(m, " Neuer Überblick "))     // unverändert
        val lines = ManualEdit.topicLines(m.summary.topics[0])
        m = ManualEdit.setTopic(m, 0, "Telefonanlage", listOf(lines[1], ManualEdit.Line("Neu"), ManualEdit.Line("  ")))
        assertEquals(listOf("Frau Maier ruft an", "Neu"), m.summary.topics[0].points)
        assertEquals(listOf(2, -1), m.summary.topics[0].refs)                // Beleg wandert mit
        assertTrue(m.summary.topics[0].edited)
        m = ManualEdit.setTopic(m, -1, "Eigenes", listOf(ManualEdit.Line("Punkt")))
        assertEquals(3, m.summary.topics.size)
        m = ManualEdit.moveTopic(m, 2, 0)
        assertEquals("Eigenes", m.summary.topics[0].title)
        m = ManualEdit.deleteTopic(m, 0)
        assertEquals(2, m.summary.topics.size)
        m = ManualEdit.setDecisions(m, listOf(ManualEdit.Line("B1", 3), ManualEdit.Line("B2")))
        assertEquals(listOf(3, -1), m.summary.decisionRefs)
        assertTrue(m.summary.decisionsEdited)
        m = ManualEdit.setOpenPoints(m, emptyList())
        assertTrue(m.summary.openPoints.isEmpty() && m.summary.openPointsEdited)
        assertTrue(m.hasProtocolEdits)
    }

    @Test
    fun taskEditing() {
        var m = ManualEdit.setTask(base, base.tasks[1].copy(done = true))
        assertTrue(m.tasks[1].done)
        assertFalse(m.tasks[1].edited)                         // nur abgehakt
        m = ManualEdit.setTask(m, m.tasks[1].copy(owner = "Ben", due = "12.01.2027"))
        assertTrue(m.tasks[1].edited)
        m = ManualEdit.setTask(m, TaskItem("Eigene Aufgabe", " ", ""))
        assertEquals("offen", m.tasks.last().owner)
        assertEquals("offen", m.tasks.last().due)
        assertTrue(m.tasks.last().edited)
        m = ManualEdit.setTask(m, m.tasks.last().copy(text = ""))   // leer = löschen
        assertEquals(3, m.tasks.size)
        assertEquals(listOf("Anna", "Ben", "Cem"), ManualEdit.ownerSuggestions(base).take(3))
    }

    // ------------------------------------------------------------ Datenformat

    @Test
    fun jsonIsBackwardCompatible() {
        // Ungeänderte Besprechung schreibt keine neuen Felder (ältere Versionen/PC lesen sie unverändert)
        val plain = base.toJson()
        assertFalse(plain.getJSONArray("segments").getJSONObject(0).has("e"))
        assertFalse(plain.getJSONArray("tasks").getJSONObject(0).has("edited"))
        assertFalse(plain.getJSONObject("summary").has("overviewEdited"))
        // Alte Datei ohne Merker: alles false
        val old = meetingFromJson(golden.getJSONObject("meeting"))
        assertFalse(old.hasProtocolEdits || old.hasTranscriptEdits)
        // Rundreise mit Merkern
        var m = ManualEdit.splitSegment(base, 0, base.segments[0].text, 13)
        m = ManualEdit.setOverview(m, "Ü")
        m = ManualEdit.setDecisions(m, listOf(ManualEdit.Line("B")))
        m = ManualEdit.setOpenPoints(m, listOf(ManualEdit.Line("O")))
        m = ManualEdit.setTopic(m, 0, "T", listOf(ManualEdit.Line("P", 1)))
        m = ManualEdit.setTask(m, TaskItem("A", "Anna", "01.02.2027"))
        val back = meetingFromJson(JSONObject(m.toJson().toString()))
        assertEquals(m.segments, back.segments)
        assertEquals(m.summary, back.summary)
        assertEquals(m.tasks, back.tasks)
        assertTrue(back.hasTranscriptEdits && back.hasProtocolEdits)
    }
}
