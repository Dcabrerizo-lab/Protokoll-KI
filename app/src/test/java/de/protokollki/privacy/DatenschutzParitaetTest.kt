package de.protokollki.privacy

import de.protokollki.data.Meeting
import de.protokollki.data.meetingFromJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Parität mit der PC-Version: dieselbe Golden-Datei (app/src/test/resources/datenschutz_paritaet.json) prüft
 * pc/tests/test_datenschutz_paritaet.py gegen core.Retention und redact.py.
 */
class DatenschutzParitaetTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("datenschutz_paritaet.json")!!.readText())

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    /** Gleiche Reihenfolge wie _flat in test_datenschutz_paritaet.py. */
    private fun flat(m: Meeting): List<String> {
        val out = mutableListOf(m.title)
        out += m.agenda
        out += m.speakers.map { it.name }
        out += m.summary.overview
        m.summary.topics.forEach { out += it.title; out += it.points }
        out += m.summary.decisions
        out += m.summary.openPoints
        m.tasks.forEach { out += listOf(it.text, it.owner, it.due) }
        out += m.segments.map { it.text }
        out += listOf(m.location, m.chair, m.minuteTaker)
        out += m.consent?.participants.orEmpty()
        return out
    }

    @Test fun loeschfristenWieAmPc() {
        val now = golden.getLong("now")
        val cases = golden.getJSONArray("retention")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val m = meetingFromJson(c.getJSONObject("meeting"))
            val got = when (retentionAction(m, now, c.getInt("audioDays"), c.getInt("meetingDays"))) {
                RetentionAction.MEETING -> "meeting"
                RetentionAction.AUDIO -> "audio"
                RetentionAction.NONE -> "none"
            }
            assertEquals(c.getString("name"), c.getString("expect"), got)
        }
    }

    @Test fun schwaerzenWieAmPc() {
        val m = meetingFromJson(golden.getJSONObject("meeting"))
        val cases = golden.getJSONArray("redaction")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val choice = RedactionChoice(
                terms = if (c.isNull("terms")) null else c.getJSONArray("terms").strings(),
                extra = c.getJSONArray("extra").strings(),
                keep = c.getJSONArray("keep").strings().toSet(),
            )
            val name = c.getString("name")
            assertEquals(name, c.getJSONArray("expect").strings(), flat(Redactor.redact(m, choice)))
            val preview = c.getJSONArray("preview").let { a ->
                (0 until a.length()).map { a.getJSONArray(it).getString(0) to a.getJSONArray(it).getString(1) }
            }
            assertEquals("$name (Vorschau)", preview, Redactor.preview(m, choice))
        }
    }

    @Test fun vorschlaegeWieAmPc() {
        val m = meetingFromJson(golden.getJSONObject("meeting"))
        val expected = golden.getJSONArray("suggested").let { a ->
            (0 until a.length()).map { a.getJSONArray(it).getString(0) to a.getJSONArray(it).getString(1) }
        }
        assertEquals(expected, Redactor.suggestedTerms(m))
    }
}
