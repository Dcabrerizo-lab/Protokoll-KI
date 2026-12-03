package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** Weitere Fassungen als eigenes Dokument (Dateiname und Aufbau wie pc/pkpc/export.py). */
class VersionExportTest {
    private val m = Meeting(id = "m", title = "Teamsitzung: Dezember", createdAt = 1795431600000L, audioFile = "")
    private val tz = TimeZone.getTimeZone("Europe/Berlin")

    @Test
    fun fileNames() {
        assertEquals("Teamsitzung_ Dezember (Englisch)", versionFileBase(m, MeetingVersion("1", "uebersetzung", lang = "en")))
        assertEquals("Teamsitzung_ Dezember (Kurzfassung)", versionFileBase(m, MeetingVersion("2", "kurzfassung")))
        assertEquals("Teamsitzung_ Dezember (Fassung für Leitung)", versionFileBase(m, MeetingVersion("3", "rolle", "Leitung")))
    }

    @Test
    fun translationUsesTranslatedTitle() {
        val v = MeetingVersion("1", "uebersetzung", lang = "en",
            text = "# Minutes: Team meeting\n\n## Summary\n\nShort.\n\n## Decisions\n\n1. Split route.\n\n## Tasks\n\n- Do it – Responsible: Anna")
        val md = renderMarkdown(versionBlocks(m, v, tz))
        assertTrue(md, md.startsWith("# Minutes: Team meeting\n\n**Datum:** 23.11.2026"))
        assertTrue(md.contains("## Summary\n\nShort.\n\n## Decisions\n\n1. Split route.\n"))
        assertTrue(md.contains("- Do it – Responsible: Anna\n"))
    }

    @Test
    fun otherVersionsGetLabelAsKind() {
        val v = MeetingVersion("2", "email", text = "Betreff: Teamsitzung\n\nHallo zusammen,\n- Punkt")
        val txt = renderPlainText(versionBlocks(m, v, tz))
        assertTrue(txt, txt.startsWith("E-MAIL-ENTWURF\nTeamsitzung: Dezember\n"))
        assertTrue(txt.contains("Betreff: Teamsitzung\nHallo zusammen,\n• Punkt"))
    }
}
