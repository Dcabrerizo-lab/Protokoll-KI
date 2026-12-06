package de.protokollki.privacy

import de.protokollki.data.Approval
import de.protokollki.data.ApprovalStatus
import de.protokollki.data.HistoryEntry
import de.protokollki.data.Meeting
import de.protokollki.data.meetingFromJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * „Beim Speichern schwärzen“: Parität mit pc/pkpc/saveredact.py über app/src/test/resources/schwaerzen_speichern.json
 * (zwei Sitzungen mit derselben Zuordnungstabelle, erzeugt von pc/tools/make_schwaerzen_golden.py).
 */
class SaveRedactionTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("schwaerzen_speichern.json")!!.readText())

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    /** Gleiche Reihenfolge wie flat() in make_schwaerzen_golden.py. */
    private fun flat(m: Meeting): List<String> {
        val out = mutableListOf(m.title)
        out += m.speakers.map { it.name }
        out += m.summary.overview
        m.summary.topics.forEach { out += it.title; out += it.points }
        out += m.summary.decisions
        m.tasks.forEach { out += listOf(it.text, it.owner) }
        out += m.segments.map { it.text }
        out += m.participants
        return out
    }

    @Test fun zweiSitzungenWieAmPc() {
        val table = PseudonymTable(golden.getString("salt"))
        val always = golden.getJSONArray("always").strings()
        val cases = golden.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val out = SaveRedaction.apply(meetingFromJson(c.getJSONObject("meeting")), always, table)
            assertEquals("Sitzung ${i + 1}", c.getJSONArray("expect").strings(), flat(out))
            assertEquals(c.getInt("next"), table.next)
            assertTrue(out.redacted)
            assertTrue(out.sensitiveTerms.isEmpty())
        }
        val lookup = golden.getJSONObject("lookup")
        lookup.keys().forEach { k ->
            assertEquals(k, if (lookup.isNull(k)) null else lookup.getString(k), table.lookup(k))
        }
    }

    @Test fun tabelleOhneNamenUndWiederLesbar() {
        val table = PseudonymTable()
        val label = table.session()
        assertEquals("Person A", label("anna becker"))
        assertEquals("Person B", label("müller"))
        val json = table.toJson().toString()
        assertFalse(json.lowercase().contains("becker"))
        assertFalse(json.lowercase().contains("müller"))
        val again = PseudonymTable.fromJson(JSONObject(json))
        assertEquals("Person A", again.lookup("Frau Becker"))
        assertEquals("Person C", again.session()("hans meier"))
        assertNull(again.lookup("Niemand"))
    }

    @Test fun gleicherNachnameZweiPersonenEinerSitzung() {
        val table = PseudonymTable("x")
        table.session()("anna müller")
        val label = table.session()
        assertEquals("Person A", label("anna müller"))
        assertEquals("Person B", label("hans müller"))
    }

    @Test fun freigegebenesBleibtUndVerlaufOhneKlartext() {
        val m = meetingFromJson(golden.getJSONArray("cases").getJSONObject(0).getJSONObject("meeting"))
        val locked = m.copy(approval = Approval(status = ApprovalStatus.FREIGEGEBEN))
        assertSame(locked, SaveRedaction.apply(locked, emptyList(), PseudonymTable("x")))
        val withHistory = m.copy(history = listOf(HistoryEntry(1L, "", "freigegeben", "h", "", "H4sI…")))
        assertEquals("", SaveRedaction.apply(withHistory, emptyList(), PseudonymTable("x")).history[0].snapshot)
        assertTrue(SaveRedaction.isPlaceholder("Person AB"))
        assertFalse(SaveRedaction.isPlaceholder("Person 2"))
    }
}
