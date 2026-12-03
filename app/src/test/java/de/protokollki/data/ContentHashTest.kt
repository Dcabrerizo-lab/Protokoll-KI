package de.protokollki.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Prüfsumme der Freigabe (gleich wie pc/pkpc/approval.py) und JSON der Einwilligung (wie pc/pkpc/model.py). */
class ContentHashTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("inhalt_pruefsumme.json")!!.readText())

    @Test fun `pruefsumme gleich wie am PC`() {
        val cases = golden.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val m = meetingFromJson(c.getJSONObject("meeting"))
            assertEquals(c.getString("name"), c.getString("canonical"), ContentHash.canonical(m))
            assertEquals(c.getString("name"), c.getString("contentHash"), ContentHash.of(m))
        }
    }

    @Test fun `erledigt haken aendert die pruefsumme nicht, text schon`() {
        val m = meetingFromJson(golden.getJSONArray("cases").getJSONObject(0).getJSONObject("meeting"))
        val h = ContentHash.of(m)
        assertEquals(h, ContentHash.of(m.copy(tasks = m.tasks.map { it.copy(done = !it.done) })))
        assertNotEquals(h, ContentHash.of(m.copy(title = m.title + " ")))
        assertNotEquals(h, ContentHash.of(m.copy(summary = m.summary.copy(decisions = m.summary.decisions + "X"))))
    }

    @Test fun `einwilligung json hin und zurueck`() {
        val m = Meeting(id = "m1", title = "T", createdAt = 1L, audioFile = "",
            consent = MeetingConsent(MeetingConsent.METHOD_SPOKEN, 1_796_302_800_000L, listOf("Anna", "Ben"),
                "Sind alle mit der Aufnahme einverstanden? – Ja.", 0f, 12.5f))
        val o = m.toJson()
        val c = o.getJSONObject("consent")
        assertEquals("gesprochen", c.getString("method"))
        assertEquals(1_796_302_800_000L, c.getLong("at"))
        assertEquals(12.5, c.getDouble("audioEnd"), 1e-9)
        assertEquals(m.consent, meetingFromJson(JSONObject(o.toString())).consent)
        // PC-Format (Zahlen als Ganzzahl, unbekannte Felder) wird gelesen
        val pc = JSONObject("""{"id":"x","consent":{"method":"abgehakt","at":5,"participants":["Cem"],"text":"","audioStart":0,"audioEnd":0,"neu":1}}""")
        assertEquals(MeetingConsent("abgehakt", 5L, listOf("Cem"), "", 0f, 0f), meetingFromJson(pc).consent)
    }

    @Test fun `ohne einwilligung kein feld`() {
        val m = Meeting(id = "m1", title = "T", createdAt = 1L, audioFile = "")
        assertFalse(m.toJson().has("consent"))
        assertNull(meetingFromJson(m.toJson()).consent)
    }
}
