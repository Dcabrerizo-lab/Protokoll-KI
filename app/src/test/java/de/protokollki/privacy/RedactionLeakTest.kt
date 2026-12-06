package de.protokollki.privacy

import de.protokollki.data.FollowUp
import de.protokollki.data.HistoryEntry
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingConsent
import de.protokollki.data.MeetingNote
import de.protokollki.data.MeetingVersion
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import de.protokollki.data.toJson
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Abnahme „Schwärzen leakt nichts“: Ein Klientenname steht in JEDEM Textfeld einer Besprechung (Titel,
 * Transkript, Protokoll, Aufgaben, Folgeaufgaben, Tagesordnung, Kopf, Teilnehmende, Fassungen, Einwilligung,
 * Notizen/Fototext, Verlauf). Nach dem geschwärzten Export bzw. „Beim Speichern schwärzen“ darf er in der
 * gespeicherten bzw. weitergegebenen Besprechung (meeting.json) nirgends mehr vorkommen.
 * Kommt ein neues Textfeld dazu, das der Redactor nicht kennt, schlägt dieser Test fehl.
 */
class RedactionLeakTest {
    private val first = "Annegret"
    private val last = "Kowalczyk"
    private val name = "$first $last"

    private fun leaky(): Meeting {
        fun t(prefix: String) = "$prefix Frau $last und $name"
        val summary = Summary(
            overview = t("Überblick:"),
            topics = listOf(Topic(t("Thema"), listOf(t("Punkt")))),
            decisions = listOf(t("Beschluss")),
            openPoints = listOf(t("Offen")),
        )
        val task = TaskItem(t("Aufgabe"), owner = name, due = "Freitag", id = "t1", doneNote = t("Erledigt laut"))
        return Meeting(
            id = "m1",
            title = t("Fallbesprechung"),
            createdAt = 1_000L,
            audioFile = "",
            speakers = listOf(Speaker(0, "Sabine Roth"), Speaker(1, name)),
            segments = listOf(Segment(0, 0f, 2f, t("Wir sprechen über")), Segment(1, 2f, 4f, t("Ich bin"))),
            summary = summary,
            tasks = listOf(task),
            followUps = listOf(FollowUp("t0", "m0", t("Antrag"), name, done = false)),
            agenda = listOf(t("TOP 1")),
            participants = listOf(name, "Sabine Roth"),
            sensitiveTerms = listOf(name),
            location = t("Hausbesuch bei"),
            chair = "Sabine Roth",
            minuteTaker = name,
            error = t("Hinweis"),
            versions = listOf(MeetingVersion(id = "v1", kind = "leicht", role = t("für"), text = t("Fassung"),
                summary = summary, tasks = listOf(task))),
            consent = MeetingConsent(participants = listOf(name, "Sabine Roth"), text = t("Einwilligung")),
            notes = listOf(MeetingNote(id = "n1", atSec = 1f, text = t("Notiz"), ocr = t("Fototext"))),
            history = listOf(HistoryEntry(at = 1L, by = "Sabine Roth", action = "geändert", contentHash = "x",
                snapshot = t("Alter Stand"))),
        )
    }

    private fun assertNoName(where: String, json: String) {
        for (w in listOf(last, first)) {
            val i = json.indexOf(w, ignoreCase = true)
            if (i >= 0) fail("$where: „$w“ steht noch im Klartext: …${json.substring((i - 80).coerceAtLeast(0), (i + 40).coerceAtMost(json.length))}…")
        }
    }

    @Test fun saveRedaction_leavesNoNameInStoredJson() {
        val out = SaveRedaction.apply(leaky(), emptyList(), PseudonymTable("salz"))
        assertTrue(out.redacted)
        assertNoName("Beim Speichern schwärzen", out.toJson().toString())
    }

    @Test fun redactedExport_leavesNoNameOutsideTheHistory() {
        // Der Verlauf geht nicht in Export-Dateien (nur in die Ansicht in der App); alles andere schon
        val out = Redactor.redact(leaky(), RedactionChoice()).copy(history = emptyList())
        assertNoName("geschwärzter Export", out.toJson().toString())
    }

    @Test fun alwaysRedactList_alsoCoversNamesTheModelMissed() {
        // Nicht als sensibel erkannt und kein Sprecher: nur über „Immer schwärzen“
        val m = leaky().copy(sensitiveTerms = emptyList(), speakers = listOf(Speaker(0, "Sabine Roth")),
            participants = listOf("Sabine Roth"), minuteTaker = "Sabine Roth",
            consent = null, followUps = emptyList(), tasks = emptyList(), versions = emptyList())
        val out = SaveRedaction.apply(m, listOf(name), PseudonymTable("salz"))
        assertNoName("„Immer schwärzen“", out.toJson().toString())
    }
}
