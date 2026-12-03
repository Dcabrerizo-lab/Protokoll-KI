package de.protokollki

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.protokollki.engine.LiveState
import de.protokollki.ui.screens.LiveTranscriptPanel
import de.protokollki.ui.screens.CaptionsView
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import de.protokollki.ui.theme.ProtokollTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Live-Mitschrift auf dem Aufnahmebildschirm (Platzhalter, laufender Text, Pausenhinweis) und Vollbild-Untertitel. */
@RunWith(AndroidJUnit4::class)
class LiveTranscriptUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun panel_showsPlaceholder_thenGrowingText_andPauseReason() {
        val state = mutableStateOf(LiveState(meetingId = "m", running = true))
        compose.setContent { ProtokollTheme { LiveTranscriptPanel(state.value) } }
        compose.onNodeWithText("Live-Mitschrift · vorläufig, ohne Sprecher").assertIsDisplayed()
        compose.onNodeWithText("Der Text erscheint", substring = true).assertIsDisplayed()

        // Viel Text: das Neueste muss sichtbar sein (automatisch ans Ende gescrollt)
        val long = (1..60).joinToString(" ") { "Satz Nummer $it wird gesprochen." } + " Das ist das Ende."
        state.value = state.value.copy(text = long, windows = 3)
        compose.waitForIdle()
        // Der Textbereich ist ans Ende gescrollt
        val scrollable = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.waitUntil(5_000) {
            val r = compose.onNode(scrollable).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            r.maxValue() > 0f && r.value() >= r.maxValue() - 1f
        }

        state.value = state.value.copy(pausedReason = "Akku unter 20 %")
        compose.onNodeWithText("pausiert: Akku unter 20 %").assertIsDisplayed()
    }

    @Test
    fun captions_fullScreen_showTextAndPreview_hint_andFontSize() {
        val state = mutableStateOf(LiveState(meetingId = "m", running = true))
        var closed = false
        compose.setContent { ProtokollTheme { CaptionsView(state.value, onClose = { closed = true }) } }
        compose.onNodeWithTag("captionsView").assertIsDisplayed()
        compose.onNodeWithText("Warte auf Sprache …").assertIsDisplayed()
        compose.onNodeWithTag("captionsHint").assertTextContains("Verzögerung", substring = true)

        // endgültiger Text + vorläufige Vorschau des laufenden Fensters
        state.value = state.value.copy(text = "Guten Morgen zusammen.", preview = "Wir beginnen mit")
        compose.waitForIdle()
        compose.onNodeWithTag("captionsText").assertTextContains("Guten Morgen zusammen. Wir beginnen mit")

        // Schrift größer: bleibt gespeichert
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val before = ctx.getSharedPreferences("untertitel", android.content.Context.MODE_PRIVATE).getFloat("size", 40f)
        compose.onNodeWithContentDescription("Schrift größer").performClick()
        compose.waitUntil(5_000) {
            ctx.getSharedPreferences("untertitel", android.content.Context.MODE_PRIVATE).getFloat("size", 0f) != before
        }
        compose.onNodeWithContentDescription("Farben wechseln").performClick()

        state.value = state.value.copy(pausedReason = "Gerät ist warm")
        compose.onNodeWithTag("captionsHint").assertTextContains("pausiert", substring = true)
        compose.onNodeWithContentDescription("Untertitel schließen").performClick()
        compose.runOnIdle { assertTrue(closed) }
        ctx.getSharedPreferences("untertitel", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun liveSpeakers_panelAndCaptions_showSpeakerNames() {
        val lines = listOf(
            de.protokollki.engine.LiveSpeakers.Line("Anna", "Guten Morgen zusammen.", 0f, 2f),
            de.protokollki.engine.LiveSpeakers.Line("Person 2", "Ich habe eine Frage.", 2.5f, 4f),
        )
        val state = mutableStateOf(LiveState(meetingId = "m", running = true, speakersOn = true,
            text = "Guten Morgen zusammen. Ich habe eine Frage.", windows = 1, lines = lines))
        var captions by mutableStateOf(false)
        compose.setContent {
            ProtokollTheme { if (captions) CaptionsView(state.value, onClose = {}) else LiveTranscriptPanel(state.value) }
        }
        compose.onNodeWithText("Live-Mitschrift · vorläufig, Sprecher geschätzt").assertIsDisplayed()
        compose.onNodeWithTag("liveText").assertTextContains("Anna: Guten Morgen zusammen.", substring = true)
        compose.onNodeWithTag("liveText").assertTextContains("Person 2: Ich habe eine Frage.", substring = true)

        captions = true
        compose.waitForIdle()
        compose.onNodeWithTag("captionsHint").assertTextContains("Sprecher geschätzt", substring = true)
        compose.onNodeWithTag("captionsText").assertTextContains("Anna: Guten Morgen zusammen.", substring = true)
        state.value = state.value.copy(preview = "Wir beginnen")
        compose.waitForIdle()
        compose.onNodeWithTag("captionsText").assertTextContains("Person 2: Ich habe eine Frage. Wir beginnen", substring = true)
    }
}
