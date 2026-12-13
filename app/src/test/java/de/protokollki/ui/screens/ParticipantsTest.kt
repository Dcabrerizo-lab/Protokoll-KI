package de.protokollki.ui.screens

import de.protokollki.data.Meeting
import de.protokollki.data.ProtocolTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S1 (Laienprüfung 13.12., P2026-12-63): „Wer ist dabei?“ auf dem Aufnahme-Bildschirm. Vorschläge kommen zuerst aus der
 * letzten Besprechung mit derselben Vorlage, dann aus Stimmprofilen und früheren Besprechungen, ohne Doppelte und ohne
 * Platzhalter wie „Person 2“; die Beschriftung des Etiketts bleibt kurz.
 */
class ParticipantsTest {
    private fun m(id: String, at: Long, t: ProtocolTemplate, vararg p: String) =
        Meeting(id = id, title = id, createdAt = at, audioFile = "", template = t, participants = p.toList())

    @Test
    fun suggestionsPreferSameTemplateThenVoicesThenHistory() {
        val cur = m("cur", 100, ProtocolTemplate.DIENSTBESPRECHUNG)
        val all = listOf(
            cur,
            m("a", 90, ProtocolTemplate.ALLGEMEIN, "Herr Weber"),
            m("b", 80, ProtocolTemplate.DIENSTBESPRECHUNG, "Anna Berger", "Jonas Keller"),
            m("c", 70, ProtocolTemplate.DIENSTBESPRECHUNG, "Alte Liste"),
        )
        val s = participantSuggestions(cur, all, listOf("Miriam Yilmaz", "anna berger", "Person 3"))
        assertEquals(listOf("Anna Berger", "Jonas Keller", "Miriam Yilmaz", "Herr Weber", "Alte Liste"), s)
    }

    @Test
    fun alreadyChosenAndPlaceholdersAreLeftOut() {
        val cur = m("cur", 100, ProtocolTemplate.ALLGEMEIN, "Anna Berger")
        val s = participantSuggestions(cur, listOf(cur, m("x", 1, ProtocolTemplate.ALLGEMEIN, "Anna Berger", "Sprecher 2", "B")),
            emptyList())
        assertTrue(s.isEmpty())
        assertFalse(participantSuggestions(null, emptyList(), listOf("Person 1")).contains("Person 1"))
    }

    @Test
    fun pillLabelStaysShort() {
        assertEquals("Wer ist dabei?", participantsPillLabel(emptyList()))
        assertEquals("Dabei: Anna", participantsPillLabel(listOf("Anna")))
        assertEquals("Dabei: Anna, Jonas", participantsPillLabel(listOf("Anna", "Jonas")))
        assertEquals("Dabei: Anna, Jonas und 2 weitere", participantsPillLabel(listOf("Anna", "Jonas", "Mia", "Tom")))
    }
}
