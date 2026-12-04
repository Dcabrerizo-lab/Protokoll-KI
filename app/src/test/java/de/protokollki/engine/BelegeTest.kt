package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Belege je Satz: Parität mit der PC-Version über app/src/test/resources/belege_paritaet.json
 * (auch von pc/tests/test_belege.py geprüft, erzeugt von pc/tools/make_belege_golden.py).
 */
class BelegeTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("belege_paritaet.json")!!.readText())

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun JSONArray.ints() = (0 until length()).map { getInt(it) }
    private fun refs(a: JSONArray): List<List<Int>?> = (0 until a.length()).map { if (a.isNull(it)) null else a.getJSONArray(it).ints() }

    @Test fun satztrennungWieAmPc() {
        val cases = golden.getJSONArray("split")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("text"), c.getJSONArray("sentences").strings(), Belege.sentences(c.getString("text")))
        }
    }

    @Test fun woerterWieAmPc() {
        val cases = golden.getJSONArray("tokens")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("text"), c.getJSONArray("tokens").strings(), Belege.tokenStrings(c.getString("text")))
        }
        val h = golden.getJSONArray("hash")
        for (i in 0 until h.length()) {
            val c = h.getJSONObject(i)
            assertEquals(c.getString("h"), Belege.textHash(c.getString("text")))
        }
    }

    @Test fun ausrichtungWieAmPc() {
        val cases = golden.getJSONArray("align")
        var ok = 0; var tot = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val segs = c.getJSONArray("segments")
            val texts = (0 until segs.length()).map { segs.getJSONObject(it).getString("t") }
            val speakers = (0 until segs.length()).map { segs.getJSONObject(it).getString("n") }
            val al = Belege.Aligner(texts, c.getJSONArray("speakers").strings(), speakers)
            val items = c.getJSONArray("items")
            for (k in 0 until items.length()) {
                val it = items.getJSONObject(k)
                val text = it.getString("text")
                assertEquals(it.getJSONArray("sentences").strings(), Belege.sentences(text))
                val prior = Belege.priorFor(it.getJSONArray("own").ints(), texts.size, it.getJSONArray("topic").ints())
                val got = al.align(text, prior)
                assertEquals("${c.getString("name")} ${it.getString("key")}", refs(it.getJSONArray("refs")), got)
                if (it.getString("set") == "tuned") {
                    refs(it.getJSONArray("expect")).zip(got).forEach { (e, g) ->
                        if (e != null) { tot++; if (if (e.isEmpty()) g?.isEmpty() == true else g?.firstOrNull()?.let { r -> r in e } == true) ok++ }
                    }
                }
            }
        }
        assertTrue("Trefferquote $ok/$tot", ok * 100 >= tot * 95)
    }

    private fun meeting() = Meeting(
        id = "b1", title = "Umzug", createdAt = 1L, audioFile = "",
        segments = listOf(
            Segment(0, 0f, 5f, "Guten Morgen, heute geht es um den Umzug des Büros."),
            Segment(1, 5f, 9f, "Der Mietvertrag für das neue Büro ist unterschrieben, Einzug am ersten Februar."),
            Segment(0, 9f, 14f, "Frau Becker, holen Sie bitte bis Freitag drei Angebote für Möbel ein?"),
            Segment(1, 14f, 18f, "Ja, die Angebote habe ich bis Freitag."),
        ),
        speakers = listOf(Speaker(0, "Thomas"), Speaker(1, "Anna Becker")),
        summary = Summary("Der Mietvertrag ist unterschrieben, Einzug am 1. Februar. Die Kantine wird renoviert.",
            listOf(Topic("Umzug", listOf("Frau Becker holt drei Angebote für Möbel ein."), listOf(2)))),
        tasks = listOf(TaskItem("Drei Angebote für Möbel einholen", "Frau Becker", "Freitag", id = "t1", ref = 2)),
        versions = listOf(
            MeetingVersion("v1", "kurzfassung", text = "Einzug am 1. Februar.\n\nViele Grüße"),
            MeetingVersion("v2", "uebersetzung", lang = "en", summary = Summary("Move on 1 February.")),
        ),
    )

    @Test fun besprechungBelegenUndSpeichern() {
        val m = meeting()
        val ev = Belege.compute(m)!!
        assertEquals(setOf("o", "t0.0", "a0", "v:v1"), ev.items.keys)
        assertEquals(listOf(1), ev.items.getValue("o").sentences[0])
        assertEquals(emptyList<Int>(), ev.items.getValue("o").sentences[1])   // erfunden
        assertEquals(2, ev.items.getValue("t0.0").sentences[0]!!.first())
        assertEquals(listOf(listOf(1), null), ev.items.getValue("v:v1").sentences)
        val back = meetingFromJson(JSONObject(m.copy(evidence = ev).toJson().toString()))
        assertEquals(ev, back.evidence)
        // ohne Belege kein neues Feld (ältere Dateien bleiben gleich)
        assertFalse(m.toJson().has("belege"))
        assertFalse(m.toJson().has("redacted"))
        assertNull(meetingFromJson(m.toJson()).evidence)
    }

    @Test fun geaenderteTexteWerdenNeuBerechnet() {
        val m = meeting()
        val ev = Belege.compute(m)!!
        val stored = m.copy(evidence = ev.copy(items = ev.items + ("o" to ev.items.getValue("o").copy(sentences = listOf(listOf(3), listOf(3))))))
        assertEquals(listOf(listOf(3), listOf(3)), Belege.resolve(stored).getValue("o"))
        val changed = stored.copy(summary = stored.summary.copy(overview = "Einzug am 1. Februar."))
        assertEquals(listOf(listOf(1)), Belege.resolve(changed).getValue("o"))
    }

    @Test fun fussnoten() {
        val out = Belege.footnoted("Einzug am 1. Februar. Die Kantine wird renoviert.", listOf(listOf(1), emptyList())) {
            if (it.isNullOrEmpty()) "[?]" else "[1]"
        }
        assertEquals("Einzug am 1. Februar.[1] Die Kantine wird renoviert.[?]", out)
    }
}
