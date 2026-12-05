package de.protokollki

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import de.protokollki.engine.ProtocolGenerator
import de.protokollki.engine.ProtocolPreviews
import de.protokollki.ui.screens.PROTOCOL_PREVIEW_TAG
import de.protokollki.ui.screens.StatusSection
import de.protokollki.ui.theme.ProtokollTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Protokoll während des Schreibens: fertige Abschnitte erscheinen nacheinander mit dem Hinweis „wird noch
 * geschrieben“ (Zwischenstände aus der unvollständigen Antwort, [ProtocolGenerator.previewOf]); nach dem
 * Schreiben bzw. außerhalb der Verarbeitung keine Vorschau.
 */
@RunWith(AndroidJUnit4::class)
class ProtokollVorschauUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val id = "vorschau-test"

    @After
    fun tearDown() = ProtocolPreviews.clear(id)

    @Test
    fun sectionsAppearWhileWriting_andVanishAfterwards() {
        var meeting by mutableStateOf(Meeting(id = id, title = "Teamsitzung", createdAt = 0L, audioFile = "/a.wav",
            status = MeetingStatus.SUMMARIZING, progress = 0.6f, progressText = "Schreibe Protokoll und Aufgaben …"))
        compose.setContent {
            ProtokollTheme {
                StatusSection(meeting, modelsInstalled = true, recordingThis = false, onOpenRecording = {},
                    onProcess = {}, onCancel = {}, onRetry = {}, onOpenModels = {})
            }
        }
        // Noch nichts Fertiges: keine Vorschau
        compose.onNodeWithText("Wird verarbeitet …").assertIsDisplayed()
        compose.onNodeWithTag(PROTOCOL_PREVIEW_TAG).assertDoesNotExist()

        // Zusammenfassung fertig, erstes Thema noch mitten im Satz
        val part1 = """{"zusammenfassung": "Das Team plant den Umzug [1].", "themen": [{"titel": "Umzug", "punkte": ["Termin ist der 3. M"""
        ProtocolPreviews.set(id, ProtocolGenerator.previewOf(part1, 10)!!)
        compose.onNodeWithTag(PROTOCOL_PREVIEW_TAG).assertIsDisplayed()
        compose.onNodeWithText("Vorschau – wird noch geschrieben").assertIsDisplayed()
        compose.onNodeWithText("Das Team plant den Umzug.").assertIsDisplayed()
        compose.onNodeWithText("Termin ist der 3. M", substring = true).assertDoesNotExist()

        // Thema und erste Aufgabe fertig
        val part2 = part1 + """ärz [2]."]}], "beschluesse": [], "offene_punkte": [], "aufgaben": [{"aufgabe": "Kartons bestellen [3]", "verantwortlich": "Ben", "frist": "Freitag"}, {"aufgabe": "Schlüss"""
        ProtocolPreviews.set(id, ProtocolGenerator.previewOf(part2, 10)!!)
        compose.onNodeWithText("Umzug").assertIsDisplayed()
        compose.onNodeWithText("• Termin ist der 3. März.").assertIsDisplayed()
        compose.onNodeWithText("Aufgaben").assertIsDisplayed()
        compose.onNodeWithText("• Kartons bestellen (Ben, Freitag)").assertIsDisplayed()
        compose.onNodeWithText("Schlüss", substring = true).assertDoesNotExist()

        // Fertig: Verarbeitung entfernt die Vorschau, das gespeicherte Protokoll gilt
        ProtocolPreviews.clear(id)
        compose.waitForIdle()
        compose.onNodeWithTag(PROTOCOL_PREVIEW_TAG).assertDoesNotExist()

        // Nur beim Schreiben (nicht etwa bei der Spracherkennung) sichtbar
        ProtocolPreviews.set(id, ProtocolGenerator.previewOf(part2, 10)!!)
        meeting = meeting.copy(status = MeetingStatus.TRANSCRIBING, progressText = "Transkribiere … 40 %")
        compose.waitForIdle()
        compose.onNodeWithTag(PROTOCOL_PREVIEW_TAG).assertDoesNotExist()
    }
}
