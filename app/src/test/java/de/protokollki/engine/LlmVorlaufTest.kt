package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regeln des Vorlaufs während der Aufnahme ([LlmVorlauf]), ohne Gerät. */
class LlmVorlaufTest {
    private val meeting = Meeting(id = "m1", title = "T", createdAt = 0L, audioFile = "/a.wav", language = "de")

    @Test
    fun firstRunAndGrowth() {
        assertFalse(LlmVorlauf.due(25f, 0f, note = false))
        assertTrue(LlmVorlauf.due(30f, 0f, note = false))
        // mindestens 20 s und 40 % mehr als beim letzten Lauf
        assertFalse(LlmVorlauf.due(45f, 30f, note = false))
        assertTrue(LlmVorlauf.due(50f, 30f, note = false))
        assertFalse(LlmVorlauf.due(130f, 100f, note = false))
        assertTrue(LlmVorlauf.due(140f, 100f, note = false))
    }

    @Test
    fun noteStartsWithFirstLiveWindow() {
        assertTrue(LlmVorlauf.due(15f, 0f, note = true))
        assertFalse(LlmVorlauf.due(10f, 0f, note = true))
        assertTrue(LlmVorlauf.due(27f, 15f, note = true))
    }

    @Test
    fun skipsWhereProcessingBuildsAnotherTranscript() {
        assertNull(LlmVorlauf.mismatch(meeting, noisy = false, houseServer = false))
        assertEquals("Sprachpaket", LlmVorlauf.mismatch(meeting.copy(language = "pl"), noisy = false, houseServer = false))
        assertTrue(LlmVorlauf.mismatch(meeting, noisy = true, houseServer = false)!!.startsWith("Lärm"))
        assertEquals("Hausserver", LlmVorlauf.mismatch(meeting, noisy = false, houseServer = true))
        // Sprachnotizen rechnet immer das Handy
        assertNull(LlmVorlauf.mismatch(meeting.copy(kind = Meeting.KIND_NOTE), noisy = false, houseServer = true))
    }

    @Test
    fun meetingAsProcessingSeesIt() {
        val segs = listOf(Segment(0, 0f, 2f, "Hello"))
        val sp = listOf(Speaker(0, "Person 1"))
        val auto = meeting.copy(language = Lang.AUTO, spokenLanguages = listOf("de", "tr"))
        val m = LlmVorlauf.vorlaufMeeting(auto, Lang.EN, segs, sp, protocolOriginal = false)
        assertEquals("en", m.language)
        assertEquals(Lang.EN, m.lang)
        assertEquals(segs, m.segments)
        assertEquals(sp, m.speakers)
        assertTrue(m.spokenLanguages.isEmpty())
        assertEquals(ProtocolLanguage.decide(Lang.EN, false), m.protocolLanguage)
    }
}
