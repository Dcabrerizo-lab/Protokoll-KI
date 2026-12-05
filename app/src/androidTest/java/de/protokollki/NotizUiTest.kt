package de.protokollki

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.protokollki.audio.Recorder
import de.protokollki.data.AppSettings
import de.protokollki.data.Branche
import de.protokollki.data.FolderStore
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.engine.ModelManager
import de.protokollki.engine.NoteDoc
import de.protokollki.testutil.Fixtures
import de.protokollki.testutil.TestEnv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * Sprachnotiz und Ordner über die Oberfläche (ohne KI-Modelle, Testquelle statt Mikrofon):
 * Ordner anlegen → im Ordner „Notiz einsprechen“ → Eintrag erscheint im Ordner; Notiz von der Startseite mit
 * neuem Ordner (Vorauswahl beim nächsten Mal); Ordner löschen nur mit Bestätigung, Eintrag im Papierkorb.
 */
@RunWith(AndroidJUnit4::class)
class NotizUiTest {

    private var originalModelSet: String? = null

    private val appState = object : ExternalResource() {
        override fun before() {
            TestEnv.awaitNoBusyMeeting()
            originalModelSet = AppSettings.state.value.modelSetId
            TestEnv.resetAppState()
            ModelManager.selectSet(TestEnv.notInstalledSet().id)
            TestEnv.forceModelsInstalledFlag(true)
            Fixtures.seedUiMeetings()
            AppSettings.update { it.copy(branche = Branche.PFLEGE, liveTranscript = false) }
        }

        override fun after() {
            Recorder.testSource = null
            ModelManager.selectSet(originalModelSet)
            TestEnv.resetAppState()
        }
    }

    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(appState).around(composeRule)

    private fun exists(m: SemanticsMatcher) =
        runCatching { composeRule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun waitForOrDump(m: SemanticsMatcher, timeoutMs: Long = 15_000) {
        try {
            composeRule.waitUntil(timeoutMs) { exists(m) }
        } catch (e: Throwable) {
            val tree = runCatching { composeRule.onAllNodes(isRoot()).printToString(maxDepth = 30) }.getOrDefault("–")
            throw AssertionError("Nicht gefunden: ${m.description}\n$tree", e)
        }
    }

    private fun click(m: SemanticsMatcher) {
        waitForOrDump(m)
        composeRule.onNode(m).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun source(seconds: Float): File {
        val ctx = composeRule.activity
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(ctx.packageName, android.Manifest.permission.RECORD_AUDIO)
        val src = File(ctx.cacheDir, "ui-notiz.wav")
        TestEnv.writeWav(src, TestEnv.tone(seconds, hz = 330.0))
        Recorder.testSource = src
        Recorder.testSpeed = 1f
        return src
    }

    private fun newFolder(name: String) {
        waitForOrDump(hasTestTag("folderName"))
        composeRule.onNode(hasTestTag("folderName")).performTextInput(name)
        click(hasTestTag("folderSave"))
    }

    private fun noteIn(folderId: String): Meeting? =
        MeetingRepository.meetings.value.firstOrNull { it.isNote && it.folderId == folderId }

    /** Wartet, bis die Notiz im Ordner aufgenommen ist; sonst Fehler mit Bildschirm, Besprechungen und Rekorder. */
    private fun awaitNote(folderId: String, timeoutMs: Long = 45_000): Meeting {
        try {
            composeRule.waitUntil(timeoutMs) { noteIn(folderId)?.let { it.status != MeetingStatus.RECORDING } == true }
        } catch (e: Throwable) {
            val tree = runCatching { composeRule.onAllNodes(isRoot()).printToString(maxDepth = 30) }.getOrDefault("–")
            val ms = MeetingRepository.meetings.value.joinToString { "${it.title}/${it.kind}/${it.folderId}/${it.status}/${it.error}" }
            throw AssertionError("Keine Notiz im Ordner $folderId. Rekorder ${Recorder.state.value}. Besprechungen: $ms\n$tree", e)
        }
        return noteIn(folderId)!!
    }

    @Test
    fun noteFromFolder_entryAppearsInFolder() {
        source(60f)
        click(hasTestTag("homeFolders"))
        click(hasTestTag("folderCreate"))
        newFolder("Frau Meier")
        val folder = FolderStore.folders.value.single { it.name == "Frau Meier" }
        // im Ordner einsprechen, nach gut 3 s „Fertig – dokumentieren“
        click(hasTestTag("folderNote"))
        waitForOrDump(hasTestTag("noteStop"))
        composeRule.waitUntil(20_000) { Recorder.state.value.active && Recorder.state.value.elapsedMs > 3_500 }
        click(hasTestTag("noteStop"))
        val note = awaitNote(folder.id)
        assertEquals(Meeting.KIND_NOTE, note.kind)
        assertEquals(1, note.expectedSpeakers)
        assertEquals(NoteDoc.templateId(Branche.PFLEGE.name), note.customTemplateId)
        assertTrue(note.title, note.title.startsWith("Pflegebericht Frau Meier "))
        assertEquals("Pflegebericht – Verlaufseintrag", note.templateChoice.documentTitle)
        assertTrue("Dauer ${note.durationSec}", note.durationSec in 3f..15f)
        // ohne Modelle bleibt die Verarbeitung stehen; der Eintrag steht trotzdem im Ordner
        click(hasTestTag("noteToFolder"))
        waitForOrDump(hasTestTag("entry_${note.id}"), 20_000)
        assertEquals(folder.id, FolderStore.lastUsed())
    }

    @Test
    fun noteFromHome_newFolder_thenPreselected_andDeleteNeedsConfirmation() {
        source(60f)
        click(hasTestTag("homeNote"))
        click(hasTestTag("noteNewFolder"))
        newFolder("AG Qualität")
        val folder = FolderStore.folders.value.single { it.name == "AG Qualität" }
        click(hasTestTag("noteStart"))
        composeRule.waitUntil(15_000) { Recorder.state.value.active && Recorder.state.value.elapsedMs > 1_500 }
        click(hasTestTag("noteStop"))
        val note = awaitNote(folder.id)
        assertEquals(folder.id, FolderStore.lastUsed())
        click(hasTestTag("noteToFolder"))
        waitForOrDump(hasTestTag("entry_${note.id}"), 20_000)

        // Ordner löschen: erst nach Bestätigung, Eintrag kommt in den Papierkorb
        TestEnv.waitUntil("Verarbeitung beendet", 60_000, describe = { "${MeetingRepository.get(note.id)?.status}" }) {
            MeetingRepository.get(note.id)?.isBusy != true
        }
        click(hasTestTag("folderMenu"))
        click(hasText("Ordner löschen") and hasClickAction())
        waitForOrDump(hasTestTag("folderDeleteConfirm"))
        assertNotNull("vor der Bestätigung noch da", FolderStore.get(folder.id))
        composeRule.onNode(hasTestTag("folderDeleteConfirm") and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(10_000) { FolderStore.get(folder.id) == null }
        assertNull(MeetingRepository.get(note.id))
        assertTrue(MeetingRepository.trash.value.any { it.meeting.id == note.id })
        // wiederherstellen: ohne Ordner zurück
        val back = MeetingRepository.restoreFromTrash(note.id)
        assertNotNull(back)
        assertEquals("", back!!.folderId)
        assertTrue(back.isNote)
    }
}
