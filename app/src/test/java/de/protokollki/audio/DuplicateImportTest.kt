package de.protokollki.audio

import de.protokollki.data.Meeting
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Doppelter Import derselben Datei wird am Fingerabdruck erkannt (Vertriebsreife C). */
class DuplicateImportTest {
    private val base = Meeting(id = "m1", title = "Teamsitzung", createdAt = 1L, audioFile = "audio.wav")

    @Test fun `gleiche datei gleicher schluessel`() {
        val head = ByteArray(4096) { (it * 7).toByte() }
        assertEquals(fingerprintOf(123_456L, head), fingerprintOf(123_456L, head.copyOf()))
    }

    @Test fun `andere groesse oder anderer anfang anderer schluessel`() {
        val head = ByteArray(4096) { (it * 7).toByte() }
        val other = head.copyOf().also { it[100] = 1 }
        assertNotEquals(fingerprintOf(1L, head), fingerprintOf(2L, head))
        assertNotEquals(fingerprintOf(1L, head), fingerprintOf(1L, other))
    }

    @Test fun `nur gelesene bytes zaehlen`() {
        val buf = ByteArray(100) { 5 }
        val shorter = ByteArray(40) { 5 }
        assertEquals(fingerprintOf(40L, shorter), fingerprintOf(40L, buf, 40))
    }

    @Test fun `vorhandene besprechung wird gefunden`() {
        val key = fingerprintOf(10L, ByteArray(10) { 1 })
        val list = listOf(base.copy(id = "a"), base.copy(id = "b", sourceKey = key))
        assertEquals("b", findImportedDuplicate(key, list)?.id)
        assertNull(findImportedDuplicate(fingerprintOf(11L, ByteArray(10) { 1 }), list))
        assertNull(findImportedDuplicate(null, list))
        assertNull(findImportedDuplicate("", listOf(base)))
    }

    /** „Trotzdem importieren“ und Testläufe (erneut verarbeiten nach Abschuss) fragen nicht nach. */
    @Test fun `erzwungener import fragt nicht nach`() {
        val key = fingerprintOf(10L, ByteArray(10) { 1 })
        val list = listOf(base.copy(id = "b", sourceKey = key))
        assertEquals("b", duplicateToAsk(key, force = false, meetings = list)?.id)
        assertNull(duplicateToAsk(key, force = true, meetings = list))
        assertNull(duplicateToAsk("", force = false, meetings = list))
    }

    @Test fun `debug hook gilt nur fuer den naechsten import`() {
        de.protokollki.DebugHooks.allowDuplicateImport = true
        assertEquals(true, de.protokollki.DebugHooks.consumeAllowDuplicate())
        assertEquals(false, de.protokollki.DebugHooks.consumeAllowDuplicate())
    }

    @Test fun `schluessel uebersteht json, alte dateien ohne schluessel lesbar`() {
        val m = base.copy(sourceKey = "42:abc")
        assertEquals("42:abc", meetingFromJson(JSONObject(m.toJson().toString())).sourceKey)
        assertEquals("", meetingFromJson(base.toJson()).sourceKey)
    }
}
