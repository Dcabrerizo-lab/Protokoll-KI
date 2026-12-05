package de.protokollki.export

import de.protokollki.data.Approval
import de.protokollki.data.ApprovalStatus
import de.protokollki.data.Freigabe
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** „Belege im Export“: Fußnoten je Satz und Abschnitt „Belege“ (wie export_evidence am PC). */
class EvidenceExportTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private val m = Meeting(
        id = "e1", title = "Umzug", createdAt = 0L, audioFile = "", status = MeetingStatus.DONE,
        segments = listOf(
            Segment(0, 0f, 5f, "Guten Morgen, heute geht es um den Umzug des Büros."),
            Segment(1, 65f, 70f, "Der Mietvertrag für das neue Büro ist unterschrieben, Einzug am ersten Februar."),
            Segment(0, 70f, 75f, "Frau Becker, holen Sie bitte bis Freitag drei Angebote für Möbel ein?"),
        ),
        speakers = listOf(Speaker(0, "Thomas"), Speaker(1, "Anna")),
        summary = Summary("Der Mietvertrag ist unterschrieben, Einzug am 1. Februar. Die Kantine wird renoviert.",
            listOf(Topic("Umzug", listOf("Frau Becker holt drei Angebote für Möbel ein."), listOf(2)))),
        tasks = listOf(TaskItem("Drei Angebote für Möbel einholen", "Frau Becker", "Freitag", ref = 2)),
    )

    @Test fun fussnotenUndBelegabschnitt() {
        val text = renderPlainText(buildBlocks(m, utc, evidence = true))
        assertTrue(text, text.contains("Einzug am 1. Februar.[1] Die Kantine wird renoviert.[?]"))
        assertTrue(text, text.contains("Frau Becker holt drei Angebote für Möbel ein.[2]"))
        assertTrue(text, text.contains("[1] 01:05 Anna: „Der Mietvertrag"))
        assertTrue(text, text.contains("[?] = nicht im Transkript gefunden"))
        // ohne Einstellung unverändert
        val plain = renderPlainText(buildBlocks(m, utc))
        assertFalse(plain.contains("[1]"))
        assertEquals(renderPlainText(buildBlocks(m.copy(segments = emptyList()), utc, evidence = true)),
            renderPlainText(buildBlocks(m.copy(segments = emptyList()), utc)))
    }

    @Test fun freigabevermerkBleibtGueltig() {
        val approved = m.copy(approval = Approval(ApprovalStatus.FREIGEGEBEN, "Anna", 1L, Freigabe.contentHash(m)))
        val ap = buildBlocks(approved, utc, evidence = true).filterIsInstance<Block.Approval>().single()
        assertFalse(ap.footer.contains("Entwurf"))
    }
}
