package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingConsent
import de.protokollki.transfer.PcPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.TimeZone

/** Einwilligungsvermerk im Export (Wortlaut wie pc/pkpc/approval.py) und Einwilligung im PC-Paket. */
class ConsentNoteTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val base = Meeting(id = "m1", title = "Teamsitzung", createdAt = 1_796_302_800_000L, audioFile = "")

    @Test fun `gesprochen mit zeitraum`() {
        val m = base.copy(consent = MeetingConsent("gesprochen", 1_796_302_800_000L, audioStart = 0f, audioEnd = 12.7f))
        assertEquals("Einwilligung der Anwesenden eingeholt am 03.12.2026 13:00 (gesprochen, 0:00–0:12)", consentNote(m, utc))
        val text = renderPlainText(buildBlocks(m, utc))
        assertTrue(text.contains("Einwilligung der Anwesenden eingeholt am 03.12.2026 13:00 (gesprochen, 0:00–0:12)"))
        assertTrue(text.indexOf("Einwilligung der Anwesenden") < text.indexOf(FOOTER_NOTE))
    }

    @Test fun `abgehakt mit namen`() {
        val m = base.copy(consent = MeetingConsent("abgehakt", 0L, listOf("Anna", " ", "Ben")))
        assertEquals("Einwilligung der Anwesenden eingeholt (abgehakt: Anna, Ben)", consentNote(m, utc))
    }

    @Test fun `ohne einwilligung unveraendert`() {
        assertNull(consentNote(base, utc))
        assertFalse(renderMarkdown(buildBlocks(base, utc)).contains("Einwilligung"))
    }

    @Test fun `einwilligung reist im pc paket mit`() {
        val c = MeetingConsent("abgehakt", 5L, listOf("Cem"), "", 0f, 0f)
        val out = ByteArrayOutputStream()
        PcPackage.write(out, PcPackage.infoJson(base.copy(consent = c), "de", emptyList(), "", emptyList()), null)
        val got = PcPackage.read(ByteArrayInputStream(out.toByteArray())) {}
        assertEquals(c, got.meeting.consent)
        assertEquals(c, PcPackage.merge(base, got.meeting).consent)
    }
}
