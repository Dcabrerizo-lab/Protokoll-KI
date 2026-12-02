package de.protokollki

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.protokollki.engine.LiveState
import de.protokollki.ui.screens.LiveTranscriptPanel
import de.protokollki.ui.theme.ProtokollTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Live-Mitschrift auf dem Aufnahmebildschirm: Platzhalter, laufender Text (scrollt mit), Pausenhinweis. */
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
}
