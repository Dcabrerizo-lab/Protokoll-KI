package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingNotesJsonTest {
    private val base = Meeting(id = "m1", title = "Telefonat", createdAt = 1L, audioFile = "audio.wav")

    @Test fun `notizen und telefonat ueberstehen json`() {
        val notes = listOf(
            MeetingNote(id = "n1", atSec = 12.5f, text = "Rückruf Montag", createdAt = 99L),
            MeetingNote(id = "n2", atSec = 30f, text = "Flipchart", image = "notes/n2.jpg", ocr = "TOP 1\nUmzug"),
        )
        val m = base.copy(notes = notes, phoneCall = true)
        val back = meetingFromJson(JSONObject(m.toJson().toString()))
        assertEquals(notes, back.notes)
        assertTrue(back.phoneCall)
        assertTrue(back.notes[1].isPhoto)
        assertFalse(back.notes[0].isPhoto)
    }

    @Test fun `alte dateien ohne notizen bleiben lesbar`() {
        val o = base.toJson()
        o.remove("notes"); o.remove("phoneCall")
        val back = meetingFromJson(o)
        assertEquals(emptyList<MeetingNote>(), back.notes)
        assertFalse(back.phoneCall)
    }

    @Test fun `unsichere bildpfade werden verworfen`() {
        val a = JSONArray()
            .put(JSONObject().put("id", "a").put("at", 1.0).put("text", "x").put("image", "../../shared_prefs/settings.xml"))
            .put(JSONObject().put("id", "").put("at", -5.0).put("image", "notes/ok.png"))
            .put("kein Objekt")
        val notes = notesFromJson(a)
        assertEquals(2, notes.size)
        assertNull(notes[0].image)
        assertEquals("notes/ok.png", notes[1].image)
        assertEquals(0f, notes[1].atSec)
        assertEquals("note-1", notes[1].id)
    }

    @Test fun `erlaubte bildnamen`() {
        assertTrue(safeNoteImage("notes/3f2a-b.jpg"))
        assertTrue(safeNoteImage("notes/a.jpeg"))
        assertTrue(safeNoteImage("notes/a.png"))
        assertFalse(safeNoteImage(null))
        assertFalse(safeNoteImage("notes/../a.jpg"))
        assertFalse(safeNoteImage("notes/sub/a.jpg"))
        assertFalse(safeNoteImage("/notes/a.jpg"))
        assertFalse(safeNoteImage("audio.wav"))
        assertFalse(safeNoteImage("notes/a.exe"))
        assertFalse(safeNoteImage("notes/..jpg"))
    }
}
