package de.protokollki.engine

import de.protokollki.data.Summary
import de.protokollki.data.Topic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextMeetingTest {
    @Test fun `naechster termin wie termin py`() {
        assertEquals(NextMeeting.Termin("Sitzung", 14, 12), NextMeeting.find(listOf("Die nächste Them Sitzung ist am vierzehnten Dezember.")))
        assertEquals(NextMeeting.Termin("Leitungsrunde", 11, 1), NextMeeting.find(listOf("Die nächste Leitungsrunde ist am 11. Januar. Vielen Dank.")))
        assertEquals(NextMeeting.Termin("Sitzung", 8, 1), NextMeeting.find(listOf("Die nächsten Sitzung ist auf den 8. Januar festgelegt.")))
        assertEquals(NextMeeting.Termin("Fallbesprechung", 21, 12), NextMeeting.find(listOf("Die nächste Fallbesprechung machen wir am Montag, den 21. Dezember.")))
        assertNull(NextMeeting.find(listOf("Nächste Woche am 3. März treffen wir uns.")))
    }

    @Test fun `ergaenzt nur wenn es fehlt`() {
        val s = Summary(overview = "Drei Themen.", topics = listOf(Topic("Dienstplan", listOf("Vier Nachtdienste fehlen."))))
        val t = listOf("Die nächste Teamsitzung ist am vierzehnten Dezember.")
        assertEquals("Drei Themen. Nächster Termin: Teamsitzung am 14. Dezember.", NextMeeting.complete(s, t).overview)
        val s2 = s.copy(overview = "Nächste Sitzung am 14.12.2026.")
        assertEquals(s2, NextMeeting.complete(s2, t))
    }
}
