package de.protokollki

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.WindowManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import de.protokollki.data.ManualEdit
import de.protokollki.data.ApprovalStatus
import de.protokollki.data.Freigabe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.protokollki.data.AppSettings
import de.protokollki.engine.Branchenarbeit
import de.protokollki.data.Branche
import de.protokollki.data.Unterbereich
import de.protokollki.engine.Vocabulary
import de.protokollki.engine.Lang
import de.protokollki.i18n.Texts
import de.protokollki.data.MeetingRepository
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateStore
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import de.protokollki.engine.MeetingSearch
import de.protokollki.engine.ModelManager
import de.protokollki.testutil.Fixtures
import de.protokollki.testutil.Fixtures.UI_AUDIO_TITLE
import de.protokollki.testutil.Fixtures.UI_FORMAL_TITLE
import de.protokollki.testutil.Fixtures.UI_IMPORTED_FILE
import de.protokollki.testutil.Fixtures.UI_IMPORTED_TITLE
import de.protokollki.testutil.Fixtures.UI_OPEN_TASKS
import de.protokollki.testutil.Fixtures.UI_TASK_BECKER
import de.protokollki.testutil.TestEnv
import de.protokollki.data.CustomTemplate
import de.protokollki.data.MeetingVersion
import de.protokollki.data.MeetingStatus
import de.protokollki.data.TemplateSection
import de.protokollki.engine.LlmProgress
import de.protokollki.engine.TextModel
import de.protokollki.service.VersionJobs
import de.protokollki.ui.screens.VersionsTestHooks
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Oberflächentests (Compose) ohne KI-Modelle: Startseite, Suche/Fragen, Besprechung mit Reitern,
 * Quellenbelegen und Vorlagen, Aufgabenübersicht, Einstellungen, importierte Protokolle und
 * Neuaufbau der Activity (Drehen). Laufzeit ≈ 1–3 min.
 *
 * Vor dem Start der Activity werden drei fertige Besprechungen angelegt. Damit die App ohne
 * Modelle die Startseite (statt der Einrichtung) zeigt, wird ein Modellpaket ohne Dateien gewählt
 * und nur dessen Anzeige-Flag „installiert“ gesetzt – so lädt garantiert kein Sprachmodell.
 */
@RunWith(AndroidJUnit4::class)
class UiFlowTest {

    private var originalModelSet: String? = null
    private lateinit var seed: Fixtures.UiSeed

    /** Läuft VOR dem Start der Activity (äußere Regel der Kette). */
    private val appState = object : ExternalResource() {
        override fun before() {
            TestEnv.awaitNoBusyMeeting()
            originalModelSet = AppSettings.state.value.modelSetId
            TestEnv.resetAppState()
            ModelManager.selectSet(TestEnv.notInstalledSet().id)
            TestEnv.forceModelsInstalledFlag(true)
            seed = Fixtures.seedUiMeetings()
        }

        override fun after() {
            ModelManager.selectSet(originalModelSet)   // berechnet „installiert“ wieder aus den Dateien
            TestEnv.resetAppState()
        }
    }

    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(appState).around(composeRule)

    // ================================================================ Hilfen

    private fun tab(label: String): SemanticsMatcher =
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun exists(matcher: SemanticsMatcher, unmerged: Boolean = false): Boolean =
        runCatching {
            composeRule.onAllNodes(matcher, unmerged).fetchSemanticsNodes().isNotEmpty()
        }.getOrDefault(false)

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 10_000, unmerged: Boolean = false) {
        composeRule.waitUntil(timeoutMs) { exists(matcher, unmerged) }
    }

    /**
     * Activity neu erzeugen; hängt das länger als 60 s, scheitert der Test mit den Stacks aller
     * Threads (statt den ganzen Lauf bis zum Abbruch zu blockieren).
     */
    private fun recreateOrDumpThreads() {
        val err = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val t = Thread({ runCatching { composeRule.activityRule.scenario.recreate() }.onFailure { err.set(it) } },
            "pk-test-recreate")
        t.start()
        t.join(60_000)
        if (t.isAlive) {
            val dump = Thread.getAllStackTraces().entries.joinToString("\n\n") { (th, st) ->
                "\"${th.name}\" ${th.state}\n" + st.take(25).joinToString("\n") { "    at $it" }
            }
            android.util.Log.e("PK-TEST", "recreate hängt:\n$dump")
            throw AssertionError("Neuerstellen der Activity hängt > 60 s. Threads:\n$dump")
        }
        err.get()?.let { throw it }
    }

    /** Wie [waitFor], scheitert aber mit dem Semantik-Baum aller Fenster (zur Fehlersuche im CI-Protokoll). */
    private fun waitForOrDump(matcher: SemanticsMatcher, timeoutMs: Long = 10_000) {
        try {
            waitFor(matcher, timeoutMs)
        } catch (e: Throwable) {
            val tree = runCatching { composeRule.onAllNodes(isRoot()).printToString(maxDepth = 30) }.getOrDefault("–")
            throw AssertionError("Nicht gefunden: ${matcher.description}\n$tree", e)
        }
    }

    /** Scrollt die (einzige) Liste des Bildschirms, bis [matcher] sichtbar ist. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
    }

    private fun scrollToTop() {
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
    }

    /** Öffnet eine Besprechung über ihre Karte auf der Startseite. */
    private fun openMeeting(title: String) {
        waitFor(hasScrollToIndexAction())
        scrollTo(hasText(title))
        waitFor(hasText(title))
        composeRule.onNode(hasText(title) and hasClickAction()).performClick()
        waitFor(tab("Aufgaben"))
    }

    /**
     * Öffnet eine weiter unten stehende Besprechung: die Karte kann auf 320x640 unter der Schaltfläche
     * „Neue Aufnahme“ liegen (ein Tipp startet dann eine Aufnahme), daher Klick über die Semantik.
     * Bei langen Kopfbereichen ist die Tab-Leiste noch nicht komponiert, daher Warten auf „Mehr“.
     */
    private fun openMeetingBelow(title: String) {
        waitFor(hasScrollToIndexAction())
        scrollTo(hasText(title))
        waitFor(hasText(title))
        composeRule.onNode(hasText(title) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitForOrDump(hasContentDescription("Mehr"))
    }

    /** Einstellungen öffnen (Leiste unten) und einen Bereich der Übersicht wählen. */
    private fun openSettings(section: String) {
        waitFor(hasContentDescription("Einstellungen"))
        composeRule.onNodeWithContentDescription("Einstellungen").performClick()
        openSettingsSection(section)
    }

    /** In der Übersicht der Einstellungen einen Bereich öffnen (aufnahme, sprache, fach, komfort, datenschutz …). */
    private fun openSettingsSection(section: String) {
        waitForOrDump(hasTestTag("settingsSection_$section"))
        composeRule.onNode(hasTestTag("settingsSection_$section")).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    /** Eintrag im Menü „Mehr“ antippen; das Menü ist auf 320x640 länger als der Bildschirm. */
    private fun clickMenuItem(label: String) {
        expandMoreActionsFor(hasText(label))
        waitFor(hasText(label))
        composeRule.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
    }

    /** Seltene Einträge im Mehr-Blatt liegen seit der Laienprüfung (13.12.) unter „Weitere Aktionen“: bei Bedarf aufklappen. */
    private fun expandMoreActionsFor(item: androidx.compose.ui.test.SemanticsMatcher) {
        composeRule.waitUntil(5_000) { exists(item) || exists(hasTestTag("moreActions")) }
        if (!exists(item)) {
            composeRule.onNode(hasTestTag("moreActions")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        }
    }

    private fun secureFlagSet(): Boolean = composeRule.runOnUiThread {
        composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    }

    // ================================================================ Startseite + Fragen

    @Test
    fun home_listsMeetings_searchOpensAsk_hitOpensMeetingAtTranscript() {
        waitFor(hasText(UI_AUDIO_TITLE))
        composeRule.onNodeWithText(UI_AUDIO_TITLE).assertIsDisplayed()
        for (title in listOf(UI_FORMAL_TITLE, UI_IMPORTED_TITLE)) {
            scrollTo(hasText(title))
            composeRule.onNodeWithText(title).assertIsDisplayed()
        }
        scrollToTop()

        composeRule.onNodeWithText("Suchen oder fragen …").performClick()
        waitFor(hasText("Fragen an alle Besprechungen"))

        val query = "Fahrer"
        val expected = MeetingSearch.search(MeetingRepository.meetings.value, query)
        assertTrue("Testdaten: keine Treffer für $query", expected.isNotEmpty())
        assertTrue("Testdaten: Treffer außerhalb der Audio-Besprechung",
            expected.all { it.meetingId == seed.audio.id && it.segment >= 0 })

        composeRule.onNode(hasSetTextAction()).performTextInput(query)
        waitFor(hasText("Sofort-Treffer · ${expected.size}"))
        composeRule.onAllNodes(hasText(UI_AUDIO_TITLE) and hasClickAction())[0].performClick()

        waitFor(tab("Transkript") and isSelected())
        composeRule.onNode(tab("Transkript")).assertIsSelected()
        waitFor(hasText("Redebeiträge", substring = true))
        composeRule.onAllNodesWithText(UI_AUDIO_TITLE)[0].assertExists()
    }

    // ================================================================ Besprechung

    @Test
    fun meeting_tabsSwitch_andSourceChipShowsQuote() {
        openMeeting(UI_AUDIO_TITLE)
        composeRule.onNode(tab("Protokoll")).assertIsSelected()
        waitFor(hasText("Überblick"))

        composeRule.onNode(tab("Transkript")).performClick()
        composeRule.onNode(tab("Transkript")).assertIsSelected()
        waitFor(hasText("${seed.audio.segments.size} Redebeiträge", substring = true))

        composeRule.onNode(tab("Aufgaben")).performClick()
        composeRule.onNode(tab("Aufgaben")).assertIsSelected()
        waitFor(hasText("0 von ${seed.audio.tasks.size} erledigt"))

        composeRule.onNode(tab("Protokoll")).performClick()
        composeRule.onNode(tab("Protokoll")).assertIsSelected()

        val chip = hasContentDescription("Quelle abspielen") and hasClickAction()
        scrollTo(chip)
        // Nur einen tatsächlich sichtbaren Beleg antippen (die Liste hält auch Elemente außerhalb vor)
        val all = composeRule.onAllNodes(chip)
        val visible = (0 until all.fetchSemanticsNodes().size).first { i ->
            runCatching { all[i].assertIsDisplayed() }.isSuccess
        }
        // Die Zitatkarte blendet sich nach 9 s aus. Mit automatisch vorlaufender Testuhr kann sie
        // verschwinden, bevor sie geprüft wird – daher die Uhr hier von Hand weiterstellen.
        composeRule.mainClock.autoAdvance = false
        try {
            // Klick als Semantik-Aktion: ein Fingertipp auf die Mitte kann den angehefteten Reiterkopf
            // treffen, wenn der Beleg knapp darunter liegt
            all[visible].performSemanticsAction(SemanticsActions.OnClick)
            composeRule.mainClock.advanceTimeBy(1_500)
            assertTrue("Zitatkarte erscheint nicht", exists(hasText("Im Transkript zeigen"), unmerged = true))
            composeRule.onNodeWithText("Zitat", substring = true).assertExists()
            assertTrue("Zitatkarte zeigt keinen Redebeitrag der Besprechung",
                seed.audio.segments.any { exists(hasText("„${it.text}“")) })
            composeRule.onNodeWithText("Im Transkript zeigen").performClick()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.onNode(tab("Transkript")).assertIsSelected()
    }

    @Test
    fun meeting_templateChipAndMenu_showAllTemplates_andApply() {
        openMeeting(UI_AUDIO_TITLE)

        // 1) über das Etikett unter dem Titel
        composeRule.onNode(hasContentDescription("Vorlage ändern") and hasClickAction()).performClick()
        waitFor(hasText("Vorlage wählen"))
        ProtocolTemplate.entries.forEach { composeRule.onNodeWithText(it.description).assertExists() }
        composeRule.onNodeWithText(ProtocolTemplate.DIENSTBESPRECHUNG.description).performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            MeetingRepository.get(seed.audio.id)?.template == ProtocolTemplate.DIENSTBESPRECHUNG
        }
        waitFor(hasTestTag("headerDetails"))   // Etikett „Ort & Leitung“ (Laienprüfung 13.12.)

        // 2) über das Menü „Mehr“ → „Vorlage ändern“
        scrollToTop()
        composeRule.onNodeWithContentDescription("Mehr").performClick()
        clickMenuItem("Vorlage ändern")
        waitFor(hasText("Vorlage wählen"))
        assertEquals(11, ProtocolTemplate.entries.size)   // inkl. Betriebsrats-/MAV-Sitzung, Fachvorlagen und Telefonat
        ProtocolTemplate.entries.forEach {
            composeRule.onNodeWithText(it.description).assertExists()
            composeRule.onAllNodesWithText(it.label).fetchSemanticsNodes().let { nodes ->
                assertTrue("Vorlage „${it.label}“ fehlt", nodes.isNotEmpty())
            }
        }
        composeRule.onNodeWithText(ProtocolTemplate.VEREINSSITZUNG.description).performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            MeetingRepository.get(seed.audio.id)?.template == ProtocolTemplate.VEREINSSITZUNG
        }
    }

    // ================================================================ Mindmap + weitere Exporte

    @Test
    fun meeting_mindmapOpensFromSummaryAndMenu_shareMenuOffersExtraFormatsAndAudioHint() {
        openMeeting(UI_AUDIO_TITLE)
        val mindmap = hasContentDescription("Mindmap „$UI_AUDIO_TITLE“", substring = true)

        // 1) Schaltfläche in der Zusammenfassung
        scrollTo(hasText("Als Mindmap anzeigen"))
        // Klick per Semantik: nach dem Scrollen kann die Schaltfläche unter der Player-Leiste liegen
        composeRule.onNode(hasText("Als Mindmap anzeigen") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        waitFor(mindmap)
        val desc = composeRule.onNode(mindmap).fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription].joinToString()
        assertTrue(desc, desc.contains("Telefonanlage") && desc.contains("Beschlüsse") && desc.contains("Aufgaben"))
        composeRule.onNodeWithContentDescription("Vergrößern").performClick()
        composeRule.onNodeWithContentDescription("Verkleinern").performClick()
        composeRule.onNodeWithContentDescription("Einpassen").performClick()
        composeRule.onNodeWithContentDescription("Mindmap teilen").assertExists()
        composeRule.onNodeWithContentDescription("Schließen").performClick()
        composeRule.waitUntil(5_000) { !exists(mindmap) }

        // 2) Menü „Mehr“ → „Mindmap anzeigen“
        scrollToTop()
        composeRule.onNodeWithContentDescription("Mehr").performClick()
        expandMoreActionsFor(hasText("Mindmap anzeigen"))
        waitFor(hasText("Mindmap anzeigen"))
        composeRule.onNode(hasText("Mindmap anzeigen") and hasClickAction()).performScrollTo().performClick()
        waitFor(mindmap)
        composeRule.onNodeWithContentDescription("Schließen").performClick()
        composeRule.waitUntil(5_000) { !exists(mindmap) }

        // 3) Teilen-Menü: Untertitel, Kalender, Mindmap, Aufnahme mit Datenschutz-Hinweis
        composeRule.onNode(hasContentDescription("Teilen") and hasClickAction()).performClick()
        // Fachformate sind seit der Laienprüfung (13.12.) eingeklappt
        waitFor(hasTestTag("shareTechFormats"))
        composeRule.onNode(hasTestTag("shareTechFormats")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("Untertitel (SRT)"))
        for (label in listOf("Untertitel (WebVTT)", "Fristen & Termine (Kalender)", "Mindmap (Bild, PNG)",
            "Mindmap (SVG)", "Aufnahme (Audio)")) {
            composeRule.onNodeWithText(label).assertExists()
        }
        composeRule.onNodeWithText("Aufnahme (Audio)").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("Aufnahme teilen"))
        composeRule.onNodeWithText(de.protokollki.ui.screens.AUDIO_PRIVACY_HINT).assertExists()
        composeRule.onNodeWithText("M4A (komprimiert)").assertExists()
        composeRule.onNodeWithText("WAV (Original)").assertExists()
        composeRule.onNodeWithText("Abbrechen").performClick()
        composeRule.waitUntil(5_000) { !exists(hasText("Aufnahme teilen")) }
    }

    // ================================================================ Bearbeiten von Hand

    @Test
    fun transcript_editParagraph_replaceEverywhere_andUndo() {
        val id = seed.audio.id
        val original = seed.audio.segments[2].text
        openMeeting(UI_AUDIO_TITLE)
        composeRule.onNode(tab("Transkript")).performClick()
        waitFor(hasText("lange drücken zum Bearbeiten", substring = true))

        // 1) Absatz lange drücken → Text bearbeiten → speichern
        scrollTo(hasText(original))
        composeRule.onNode(hasText(original) and hasClickAction()).performTouchInput { longClick() }
        waitForOrDump(hasText("Text bearbeiten"))
        composeRule.onNodeWithText("Absatz teilen").assertExists()
        composeRule.onNodeWithText("Mit vorigem zusammenführen").assertExists()
        composeRule.onNodeWithText("Text bearbeiten").performClick()
        waitFor(hasTestTag("segmentTextField"))
        composeRule.onNode(hasTestTag("segmentTextField")).performTextReplacement("Die Anlage muss bis Ende Februar laufen.")
        composeRule.onNodeWithText("Speichern").performClick()
        composeRule.waitUntil(5_000) { MeetingRepository.get(id)!!.segments[2].text == "Die Anlage muss bis Ende Februar laufen." }
        assertTrue("Absatz nicht als bearbeitet markiert", MeetingRepository.get(id)!!.segments[2].edited)
        assertEquals("Absatzzahl/Zeiten dürfen sich nicht ändern", seed.audio.segments.map { it.start },
            MeetingRepository.get(id)!!.segments.map { it.start })

        // 2) Überall ersetzen mit Vorschau der Anzahl, dann Rückgängig
        val before = MeetingRepository.get(id)!!
        val n = ManualEdit.count(before, "Tour Nord", "Nordtour")
        assertTrue("Testdaten: zu wenige Fundstellen", n.transcript >= 2 && n.protocol >= 1)
        scrollToTop()
        composeRule.onNode(tab("Transkript")).performClick()
        waitFor(hasContentDescription("Überall ersetzen") and hasClickAction())
        composeRule.onNode(hasContentDescription("Überall ersetzen") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasTestTag("replaceFind"))
        composeRule.onNode(hasTestTag("replaceFind")).performTextReplacement("tour nord")
        composeRule.onNode(hasTestTag("replaceWith")).performTextReplacement("Nordtour")
        waitFor(hasText("${n.total} Stellen: ${n.transcript} im Transkript, ${n.protocol} in Protokoll und Aufgaben"))
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithText("Alle ersetzen").performClick()
            composeRule.mainClock.advanceTimeBy(1_000)
            val after = MeetingRepository.get(id)!!
            assertTrue("Transkript nicht ersetzt", after.segments.none { it.text.contains("Tour Nord") })
            assertTrue("Protokoll nicht ersetzt", after.summary.topics.any { it.title == "Nordtour" })
            assertTrue("Aufgabe nicht ersetzt", after.tasks.any { it.text.contains("Nordtour") })
            composeRule.onNodeWithText("${n.total} Stellen ersetzt.").assertExists()
            composeRule.onNodeWithText("Rückgängig").performClick()
            composeRule.mainClock.advanceTimeBy(1_000)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitUntil(5_000) { MeetingRepository.get(id)!!.segments == before.segments }
        assertEquals(before.summary, MeetingRepository.get(id)!!.summary)
        assertEquals(before.tasks, MeetingRepository.get(id)!!.tasks)
    }

    @Test
    fun tasks_editOwnerAndDue_andCreateOwnTask() {
        val id = seed.audio.id
        openMeeting(UI_AUDIO_TITLE)
        composeRule.onNode(tab("Aufgaben")).performClick()
        waitFor(hasText("0 von ${seed.audio.tasks.size} erledigt"))

        // 1) vorhandene Aufgabe: Verantwortliche aus den Vorschlägen wählen, Frist eintragen
        scrollTo(hasText(UI_TASK_BECKER))
        composeRule.onAllNodes(hasContentDescription("Aufgabe bearbeiten") and hasClickAction())[0]
            .performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasTestTag("taskOwnerField"))
        composeRule.onNode(hasTestTag("taskOwnerField")).performTextReplacement("Herr Wagner")
        composeRule.onNode(hasTestTag("taskDueField")).performTextReplacement("15.01.2027")
        composeRule.onNodeWithContentDescription("Datum wählen").assertExists()
        composeRule.onNodeWithText("Speichern").performClick()
        composeRule.waitUntil(5_000) { MeetingRepository.get(id)!!.tasks.first { it.id == "ui-t1" }.owner == "Herr Wagner" }
        val t = MeetingRepository.get(id)!!.tasks.first { it.id == "ui-t1" }
        assertEquals("15.01.2027", t.due)
        assertEquals(UI_TASK_BECKER, t.text)
        assertTrue("Aufgabe nicht als bearbeitet markiert", t.edited)
        assertEquals("Quellenbeleg muss erhalten bleiben", 1, t.ref)

        // 2) eigene Aufgabe anlegen
        scrollTo(hasText("Aufgabe hinzufügen") and hasClickAction())
        composeRule.onNode(hasText("Aufgabe hinzufügen") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasTestTag("taskTextField"))
        composeRule.onNode(hasTestTag("taskTextField")).performTextReplacement("Kaffeemaschine entkalken")
        composeRule.onNode(hasTestTag("taskOwnerField")).performTextReplacement("Frau Becker")
        composeRule.onNodeWithText("Speichern").performClick()
        composeRule.waitUntil(5_000) { MeetingRepository.get(id)!!.tasks.any { it.text == "Kaffeemaschine entkalken" } }
        val own = MeetingRepository.get(id)!!.tasks.last()
        assertEquals("Frau Becker", own.owner)
        assertEquals("offen", own.due)
        assertTrue(own.edited)
        scrollTo(hasText("0 von ${seed.audio.tasks.size + 1} erledigt"))
    }

    @Test
    fun regenerate_warnsAboutManualEdits() {
        val id = seed.audio.id
        MeetingRepository.update(id) { m -> m.copy(tasks = m.tasks.map { if (it.id == "ui-t3") it.copy(edited = true) else it }) }
        openMeeting(UI_AUDIO_TITLE)
        composeRule.onNodeWithContentDescription("Mehr").performClick()
        clickMenuItem("Protokoll neu erstellen")
        waitForOrDump(hasText("Protokoll enthält Änderungen von Hand"))
        composeRule.onNodeWithText("Nur Unverändertes neu erstellen").assertExists()
        composeRule.onNodeWithText("Alles neu erstellen (Änderungen verwerfen)").assertExists()
        composeRule.onNodeWithText("Abbrechen").performClick()
        composeRule.waitUntil(5_000) { !exists(hasText("Protokoll enthält Änderungen von Hand")) }
        val m = MeetingRepository.get(id)!!
        assertFalse("Abbrechen darf nichts neu erstellen", m.isBusy)
        assertTrue("Merker darf beim Abbrechen nicht verloren gehen", m.tasks.first { it.id == "ui-t3" }.edited)
    }

    @Test
    fun settings_customTemplate_createInEditor_andApplyToMeeting() {
        openSettings("aufnahme")
        assertFalse(AppSettings.state.value.autoTemplate)      // in Tests aus (TestEnv.resetAppState)
        scrollTo(hasText("Vorlage automatisch wählen"))
        composeRule.onNode(hasTestTag("autoTemplateSwitch")).assertIsOff().performClick()
        composeRule.waitUntil(5_000) { AppSettings.state.value.autoTemplate }

        // Einstellungen → Eigene Vorlagen → Neue Vorlage → Leere Vorlage
        scrollTo(hasText("Eigene Vorlagen"))
        composeRule.onNodeWithText("Eigene Vorlagen").performClick()
        waitForOrDump(hasText("Noch keine eigene Vorlage", substring = true))
        waitForOrDump(hasTestTag("newTemplate"))
        composeRule.onNode(hasTestTag("newTemplate")).performClick()
        waitForOrDump(hasText("Leere Vorlage"))
        composeRule.onNodeWithText("Leere Vorlage").performClick()
        waitFor(hasTestTag("templateName"))
        composeRule.onNode(hasTestTag("templateName")).performTextInput("Übergabe Wohngruppe")
        composeRule.onNode(hasTestTag("sectionTitle0")).performTextInput("Bewohner")
        composeRule.onNode(hasTestTag("sectionHint0")).performTextInput("Je Bewohner: Befinden, Maßnahmen")
        composeRule.onNode(hasTestTag("addSection")).performScrollTo().performClick()
        waitFor(hasTestTag("sectionTitle1"))
        composeRule.onNode(hasTestTag("sectionTitle1")).performScrollTo().performTextInput("Für den nächsten Dienst")
        composeRule.onNode(hasTestTag("templateKeywords")).performScrollTo().performTextInput("Wohngruppe, Nachtdienst")
        composeRule.onNode(hasTestTag("templateSave")).performClick()
        composeRule.waitUntil(5_000) { TemplateStore.templates.value.size == 1 }
        val t = TemplateStore.templates.value.single()
        assertEquals("Übergabe Wohngruppe", t.name)
        assertEquals(listOf("Bewohner", "Für den nächsten Dienst"), t.sections.map { it.title })
        assertEquals("Je Bewohner: Befinden, Maßnahmen", t.sections[0].hint)
        assertEquals(listOf("Wohngruppe", "Nachtdienst"), t.keywords)
        waitFor(hasText("Übergabe Wohngruppe"))

        // Duplizieren über das Menü der Vorlage
        composeRule.onNodeWithContentDescription("Aktionen für Übergabe Wohngruppe").performClick()
        waitFor(hasText("Duplizieren"))
        composeRule.onNodeWithText("Duplizieren").performClick()
        composeRule.waitUntil(5_000) { TemplateStore.templates.value.size == 2 }
        assertEquals("Übergabe Wohngruppe (Kopie)", TemplateStore.templates.value[1].name)

        // zurück zur Startseite, Besprechung öffnen, eigene Vorlage im Vorlagen-Blatt wählen
        composeRule.onNodeWithContentDescription("Zurück").performClick()
        waitFor(hasText("Standard-Protokollart"))
        composeRule.onNodeWithContentDescription("Zurück").performClick()   // Bereich → Übersicht
        waitFor(hasTestTag("settingsSection_aufnahme"))
        composeRule.onNodeWithContentDescription("Zurück").performClick()   // Übersicht → Startseite
        openMeeting(UI_AUDIO_TITLE)
        composeRule.onNode(hasContentDescription("Vorlage ändern") and hasClickAction()).performClick()
        waitFor(hasText("Vorlage wählen"))
        waitFor(hasText("Eigene Vorlagen"))
        composeRule.onNodeWithText("Übergabe Wohngruppe").performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            MeetingRepository.get(seed.audio.id)?.customTemplateId == t.id
        }
        val m = MeetingRepository.get(seed.audio.id)!!
        assertTrue(m.templateChosen)
        assertEquals("Übergabe Wohngruppe", m.templateChoice.label)
        assertTrue(m.templateChoice.isFormal)
        waitFor(hasText("Übergabe Wohngruppe"))
    }

    // ================================================================ Vorlagen der Einrichtung

    @Test
    fun templates_orgTemplateIsLocked_duplicateGivesOwnEditableTemplate() {
        TemplateStore.applyOrgTemplates(listOf(CustomTemplate(
            id = "org-fall", name = "Fallbesprechung Träger", sections = listOf(TemplateSection("Fälle", "Je Fall")),
            origin = CustomTemplate.ORIGIN_ORG, locked = true, orgName = "Caritas Musterstadt",
        )))
        openSettings("aufnahme")
        scrollTo(hasText("Eigene Vorlagen"))
        composeRule.onNodeWithText("Eigene Vorlagen").performClick()
        waitForOrDump(hasText("Fallbesprechung Träger"))
        // Herkunft, Schloss und Hinweis auf den Abgleich mit dem Hausserver
        composeRule.onNodeWithText("von Caritas Musterstadt").assertExists()
        composeRule.onNodeWithContentDescription("Gesperrt").assertExists()
        composeRule.onNodeWithText("Vorlagen von Caritas Musterstadt").assertExists()
        assertTrue(exists(hasTestTag("orgTemplatesStatus") and hasText("Gerade vom Hausserver aktualisiert", substring = true)))

        // Menü: weder Bearbeiten noch Löschen, nur Duplizieren (Klicks per Semantik: auf kleinen
        // Bildschirmen kann die Schaltfläche „Neue Vorlage“ über der Zeile liegen)
        composeRule.onNodeWithContentDescription("Aktionen für Fallbesprechung Träger")
            .performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("Duplizieren"))
        assertFalse(exists(hasText("Bearbeiten")))
        assertFalse(exists(hasText("Löschen")))
        composeRule.onNodeWithText("Duplizieren").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { TemplateStore.templates.value.size == 2 }
        val copy = TemplateStore.templates.value.single { !it.isOrg }
        assertEquals("Fallbesprechung Träger (Kopie)", copy.name)
        assertFalse(copy.locked)
        assertEquals("", copy.orgName)
        assertTrue(TemplateStore.find("org-fall")!!.locked)

        // Antippen der gesperrten Vorlage: Hinweis statt Editor
        composeRule.onNode(hasText("Fallbesprechung Träger") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("verwaltet", substring = true))
        assertFalse(exists(hasTestTag("templateName")))
        composeRule.onNodeWithText("Schließen").performClick()
        composeRule.waitUntil(5_000) { !exists(hasText("verwaltet", substring = true)) }

        // Die Kopie ist eine eigene Vorlage und lässt sich bearbeiten
        scrollTo(hasText("Fallbesprechung Träger (Kopie)"))
        composeRule.onNode(hasText("Fallbesprechung Träger (Kopie)") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasTestTag("templateName"))
    }

    // ================================================================ Weitere Fassungen

    /** Testmodell: antwortet mit dem Überblick aus dem Material (besteht damit die Belegprüfung). */
    private class OverviewModel : TextModel {
        override val contextSize = 4096
        override fun countTokens(text: String) = text.length / 3
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: LlmProgress?): String =
            user.lines().first { it.startsWith("Zusammenfassung: ") }.removePrefix("Zusammenfassung: ")
    }

    @Test
    fun meeting_createShortSummaryOnPhone_shareAndOpenEmail() {
        val captured = java.util.concurrent.CopyOnWriteArrayList<Intent>()
        VersionJobs.testModel = OverviewModel()
        VersionsTestHooks.startActivity = { captured += it }
        try {
            openMeeting(UI_AUDIO_TITLE)
            composeRule.onNodeWithContentDescription("Mehr").performClick()
            waitFor(hasTestTag("versionsMenu"))
            composeRule.onNode(hasTestTag("versionsMenu")).performScrollTo().performClick()
            waitFor(hasTestTag("kind_kurzfassung"))
            for (k in listOf("email", "aktenvermerk", "leichte_sprache", "rolle", "meine_aufgaben", "uebersetzung")) {
                assertTrue("Art $k fehlt", exists(hasTestTag("kind_$k")))
            }
            composeRule.onNode(hasTestTag("kind_kurzfassung")).performClick()
            composeRule.onNode(hasTestTag("createOnPhone")).performScrollTo().performClick()

            // am Handy über den Verarbeitungsdienst (Testmodell statt Sprachmodell)
            composeRule.waitUntil(30_000) {
                MeetingRepository.get(seed.audio.id)!!.versions.any { it.kind == "kurzfassung" } && !VersionJobs.active
            }
            val v = MeetingRepository.get(seed.audio.id)!!.versions.single { it.kind == "kurzfassung" }
            assertEquals(seed.audio.summary.overview, v.text)
            assertEquals(MeetingStatus.DONE, MeetingRepository.get(seed.audio.id)!!.status)   // Protokoll bleibt fertig

            // Anzeige unter der Zusammenfassung, Teilen als Text
            scrollTo(hasTestTag("version_kurzfassung"))
            waitFor(hasContentDescription("Kurzfassung teilen"))
            composeRule.onNode(hasContentDescription("Kurzfassung teilen")).performSemanticsAction(SemanticsActions.OnClick)
            waitFor(hasTestTag("versionShare_TEXT"))
            composeRule.onNode(hasTestTag("versionShare_TEXT")).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { captured.isNotEmpty() }
            val chooser = captured.last()
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("text/plain", send.type)
            @Suppress("DEPRECATION")
            val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            assertTrue(uri.toString(), Uri.decode(uri.toString()).contains("(Kurzfassung).txt"))
            val file = java.io.File(TestEnv.context.cacheDir, "exports").listFiles()!!
                .first { it.name.endsWith("(Kurzfassung).txt") }
            assertTrue(file.readText().contains(v.text))

            // E-Mail-Fassung: „Als E-Mail öffnen“ mit Betreff und Text, ohne Adresse
            MeetingRepository.update(seed.audio.id) {
                it.copy(versions = it.versions + MeetingVersion("v-mail", "email", lang = "de",
                    text = "Betreff: Teamsitzung Fuhrpark\n\nHallo zusammen,\n- Tour Nord ab März geteilt",
                    createdAt = System.currentTimeMillis()))
            }
            scrollTo(hasTestTag("versionEmail"))
            composeRule.onNode(hasTestTag("versionEmail")).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { captured.any { it.action == Intent.ACTION_SENDTO } }
            val mail = captured.last { it.action == Intent.ACTION_SENDTO }
            assertEquals("mailto:", mail.data.toString())
            assertEquals("Teamsitzung Fuhrpark", mail.getStringExtra(Intent.EXTRA_SUBJECT))
            assertEquals("Hallo zusammen,\n- Tour Nord ab März geteilt", mail.getStringExtra(Intent.EXTRA_TEXT))

            // Löschen mit Rückfrage
            composeRule.onNode(hasContentDescription("Kurzfassung löschen")).performSemanticsAction(SemanticsActions.OnClick)
            waitFor(hasText("Fassung löschen?"))
            composeRule.onNode(hasText("Löschen") and hasClickAction()).performClick()
            composeRule.waitUntil(5_000) { MeetingRepository.get(seed.audio.id)!!.versions.none { it.kind == "kurzfassung" } }
        } finally {
            VersionJobs.testModel = null
            VersionsTestHooks.startActivity = null
        }
    }

    /** Branchen-Fassungen: nur die der gewählten Branche, Fristen ohne KI und als Erinnerung übernehmen. */
    @Test
    fun meeting_branchDeadlines_onlyForChosenBranche_adoptAsReminder() {
        val before = AppSettings.state.value
        composeRule.runOnUiThread { AppSettings.update { it.withBranche(de.protokollki.data.Branche.MITBESTIMMUNG) } }
        MeetingRepository.update(seed.audio.id) {
            it.copy(segments = it.segments + de.protokollki.data.Segment(0, 60f, 66f,
                "Der Arbeitgeber hat uns die Einstellung von Frau Demir zur Zustimmung vorgelegt."))
        }
        try {
            openMeeting(UI_AUDIO_TITLE)
            composeRule.onNodeWithContentDescription("Mehr").performClick()
            waitFor(hasTestTag("versionsMenu"))
            composeRule.onNode(hasTestTag("versionsMenu")).performScrollTo().performClick()
            waitFor(hasTestTag("kind_fristen"))
            assertTrue(exists(hasTestTag("kind_stellungnahme")))
            assertFalse("Pflege-Fassung bei Mitbestimmung", exists(hasTestTag("kind_sis")))
            assertFalse("Medizin-Fassung bei Mitbestimmung", exists(hasTestTag("kind_icd_vorschlaege")))
            composeRule.onNode(hasTestTag("kind_fristen")).performScrollTo().performClick()
            waitFor(hasTestTag("law_MAVO"))
            composeRule.onNode(hasTestTag("law_BetrVG")).performScrollTo().performClick()
            composeRule.onNode(hasTestTag("createOnPhone")).performScrollTo().performClick()

            // ohne Sprachmodell: entsteht sofort, Frist nach § 99 BetrVG als Aufgabe in der Fassung
            composeRule.waitUntil(30_000) {
                MeetingRepository.get(seed.audio.id)!!.versions.any { it.kind == "fristen" } && !VersionJobs.active
            }
            val v = MeetingRepository.get(seed.audio.id)!!.versions.single { it.kind == "fristen" }
            assertEquals("BetrVG", v.role)
            assertTrue(v.text, v.text.contains("§ 99 Abs. 3 BetrVG"))
            assertEquals("", v.model)
            val frist = v.tasks.single()
            assertTrue(frist.id.startsWith("frist-betrvg_99-"))

            scrollTo(hasTestTag("version_fristen"))
            waitFor(hasText("Fristen (BetrVG)"))
            scrollTo(hasTestTag("fristenAdopt"))
            composeRule.onNode(hasTestTag("fristenAdopt")).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { MeetingRepository.get(seed.audio.id)!!.tasks.any { it.id == frist.id } }
            val t = MeetingRepository.get(seed.audio.id)!!.tasks.single { it.id == frist.id }
            assertEquals(frist.due, t.due)
            assertTrue(t.edited)
            assertTrue(de.protokollki.data.DueTasks.parse(t.due) != null)
            waitFor(hasText("In den Aufgaben"))
            // zweimal übernehmen verdoppelt nicht
            Branchenarbeit.adoptTasks(MeetingRepository.get(seed.audio.id)!!, v.tasks).let { m ->
                assertEquals(1, m.tasks.count { it.id == frist.id })
            }
        } finally {
            composeRule.runOnUiThread { AppSettings.update { before } }
        }
    }

    // ================================================================ Datenschutz (DatenschutzUi.kt)

    @Test
    fun meeting_consentCheckedShowsChip_redactedExportIsShared() {
        val captured = java.util.concurrent.CopyOnWriteArrayList<Intent>()
        VersionsTestHooks.startActivity = { captured += it }
        try {
            openMeeting(UI_AUDIO_TITLE)
            // Einwilligung abhaken: alle drei Sprecher bestätigen
            scrollTo(hasTestTag("consentChip"))
            composeRule.onNode(hasTestTag("consentChip")).performSemanticsAction(SemanticsActions.OnClick)
            waitFor(hasTestTag("consentName_Herr Wagner"))
            for (name in listOf("Herr Wagner", "Frau Becker", "Herr Okafor")) {
                composeRule.onNode(hasTestTag("consentName_$name")).performScrollTo()
                    .performSemanticsAction(SemanticsActions.OnClick)
            }
            composeRule.onNode(hasTestTag("consentSave")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { MeetingRepository.get(seed.audio.id)!!.consent != null }
            val consent = MeetingRepository.get(seed.audio.id)!!.consent!!
            assertEquals("abgehakt", consent.method)
            assertEquals(listOf("Herr Wagner", "Frau Becker", "Herr Okafor"), consent.participants)
            assertEquals(3, consent.total)
            scrollTo(hasTestTag("consentChip"))
            waitFor(hasText("Einwilligung: 3 von 3, abgehakt", substring = true))

            // Geschwärzt exportieren: Herrn Okafor abwählen, als Text teilen
            composeRule.onNodeWithContentDescription("Teilen").performClick()
            waitFor(hasTestTag("shareRedacted"))
            composeRule.onNode(hasTestTag("shareRedacted")).performScrollTo().performClick()
            waitFor(hasTestTag("redactTerm_Herr Okafor"))
            composeRule.onNode(hasTestTag("redactTerm_Herr Okafor")).performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.onNode(hasTestTag("redactShare_TEXT")).performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(10_000) { captured.isNotEmpty() }
            val chooser = captured.last()
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals("text/plain", send.type)
            val file = java.io.File(TestEnv.context.cacheDir, "exports").listFiles()!!
                .first { it.name == "$UI_AUDIO_TITLE (geschwärzt).txt" }
            val text = file.readText()
            assertFalse(text, text.contains("Becker") || text.contains("Wagner"))
            assertTrue(text, text.contains("Person A") && text.contains("Person B"))
            assertTrue("abgewählt bleibt stehen: $text", text.contains("Herr Okafor"))
            assertTrue(text, text.contains("abgehakt: Person A, Person B, Herr Okafor"))
        } finally {
            VersionsTestHooks.startActivity = null
        }
    }

    // ================================================================ Aufgaben

    @Test
    fun tasksOverview_groupsByPerson_checkOffAndUndo() {
        waitFor(hasText("Aufgaben · $UI_OPEN_TASKS"))
        composeRule.onNodeWithText("Aufgaben · $UI_OPEN_TASKS").performClick()
        waitFor(hasText("$UI_OPEN_TASKS offene Aufgaben"))
        for (owner in listOf("Frau Becker", "Herr Wagner", "Ohne Zuständigkeit")) {
            scrollTo(hasText(owner))
            composeRule.onNodeWithText(owner).assertExists()
        }

        fun taskDone() = MeetingRepository.get(seed.audio.id)!!.tasks.first { it.text == UI_TASK_BECKER }.done
        val checkbox = isToggleable() and hasAnySibling(hasText(UI_TASK_BECKER))
        scrollTo(hasText(UI_TASK_BECKER))
        composeRule.onNode(checkbox, useUnmergedTree = true).assertIsOff()

        // Uhr anhalten, damit die Snackbar mit „Rückgängig“ sicher sichtbar bleibt
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNode(checkbox, useUnmergedTree = true).performClick()
            composeRule.mainClock.advanceTimeBy(1_000)
            assertTrue("Abhaken nicht gespeichert", taskDone())
            composeRule.onNodeWithText("Erledigt: ", substring = true).assertExists()
            composeRule.onNodeWithText("Rückgängig").performClick()
            composeRule.mainClock.advanceTimeBy(1_000)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitUntil(5_000) { !taskDone() }
        waitFor(hasText("$UI_OPEN_TASKS offene Aufgaben"))
        scrollTo(hasText(UI_TASK_BECKER))
        composeRule.onNode(checkbox, useUnmergedTree = true).assertIsOff()
    }

    // ================================================================ Belege und Schwärzen beim Speichern

    @Test
    fun meeting_evidenceMarkPerSentence_jumpsToAlignedSegment() {
        val m = seed.audio
        val overview = de.protokollki.engine.Belege.resolve(m)["o"].orEmpty()
        val i = overview.indexOfFirst { !it.isNullOrEmpty() }
        assertTrue("Überblick ohne Beleg: ${m.summary.overview}", i >= 0)
        val segment = m.segments[overview[i]!!.first()]
        openMeeting(UI_AUDIO_TITLE)
        val mark = hasTestTag("evidence_o_$i")
        scrollTo(mark)
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNode(mark).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.mainClock.advanceTimeBy(1_500)
            assertTrue("Zitatkarte erscheint nicht", exists(hasText("Im Transkript zeigen"), unmerged = true))
            assertTrue("Zitatkarte zeigt nicht den belegten Redebeitrag „${segment.text}“",
                exists(hasText("„${segment.text}“")))
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    /** P2026-12-71: Handywechsel hat einen eigenen Bereich mit beiden Knöpfen (vorher in „Datenschutz“ versteckt). */
    @Test
    fun settings_backupSection_hasBothSteps() {
        openSettings("sichern")
        scrollTo(hasTestTag("backupAll"))
        composeRule.onNode(hasTestTag("backupAll")).assertExists()
        scrollTo(hasTestTag("restoreAll"))
        composeRule.onNode(hasTestTag("restoreAll")).assertExists()
    }

    @Test
    fun settings_redactOnSave_storesOnlyPlaceholders() {
        openSettings("datenschutz")
        val toggle = hasAnyAncestor(hasTestTag("redactOnSave")) and isToggleable()
        scrollTo(hasTestTag("redactOnSave"))
        composeRule.onNode(toggle).assertIsOff().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { de.protokollki.data.SaveOptions.state.value.redactOnSave }
        assertTrue(TestEnv.context.getSharedPreferences("speichern", Context.MODE_PRIVATE)
            .getBoolean("redactOnSave", false))
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }   // Bereich → Übersicht
        waitFor(hasTestTag("settingsSection_datenschutz"))
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }   // Übersicht → Startseite

        // Abschluss der Verarbeitung wie im Dienst: danach nur noch Platzhalter gespeichert
        val out = de.protokollki.service.AfterProcessing.finish(TestEnv.context, seed.audio.id)!!
        assertTrue(out.redacted)
        val stored = MeetingRepository.dirFor(seed.audio.id).walkTopDown()
            .filter { it.isFile && it.extension == "json" }.joinToString("\n") { it.readText() }
        assertFalse("Klarname auf dem Speicher", stored.contains("Becker") || stored.contains("Wagner"))
        assertTrue(out.speakers.joinToString { it.name }, out.speakers.any { it.name.startsWith("Person ") })
        out.history.filter { it.snapshot.isNotEmpty() }.forEach {
            val text = de.protokollki.data.History.decompress(it.snapshot).orEmpty()
            assertFalse("Klarname im Verlauf (${it.action})", text.contains("Becker"))
        }
        val table = java.io.File(TestEnv.context.filesDir, de.protokollki.privacy.PseudonymTable.FILE_NAME).readText()
        assertFalse("Zuordnungstabelle enthält Namen", table.contains("Becker", ignoreCase = true))

        openMeeting(UI_AUDIO_TITLE)
        scrollToTop()
        waitFor(hasText("Geschwärzt gespeichert"))
        composeRule.onNode(tab("Transkript")).performClick()
        waitFor(hasText("Person A", substring = true))
        assertFalse(exists(hasText("Becker", substring = true)))
    }

    // ================================================================ Einstellungen

    @Test
    fun settings_vocabularyChipEditor_andScreenshotBlocking_persist() {
        val prefs = TestEnv.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        openSettings("fach")

        val placeholder = "Begriff hinzufügen (mehrere mit Komma)"
        scrollTo(hasText(placeholder))
        composeRule.onNode(hasSetTextAction() and hasText(placeholder)).performTextInput("Kolbenfresser")
        composeRule.onNode(hasSetTextAction() and hasText("Kolbenfresser")).performImeAction()
        composeRule.waitUntil(5_000) { AppSettings.state.value.vocabulary == listOf("Kolbenfresser") }
        composeRule.onNodeWithContentDescription("„Kolbenfresser“ entfernen").assertExists()
        assertEquals("Kolbenfresser", prefs.getString("vocabulary", null))

        // mehrere mit Komma, Duplikat wird ignoriert
        composeRule.onNode(hasSetTextAction() and hasText(placeholder))
            .performTextInput("Pflegegrad, SGB XI, kolbenfresser")
        composeRule.onNode(hasSetTextAction() and hasText("Pflegegrad", substring = true)).performImeAction()
        composeRule.waitUntil(5_000) {
            AppSettings.state.value.vocabulary == listOf("Kolbenfresser", "Pflegegrad", "SGB XI")
        }
        // Chip antippen entfernt den Begriff
        composeRule.onNodeWithContentDescription("„Pflegegrad“ entfernen").performClick()
        composeRule.waitUntil(5_000) { AppSettings.state.value.vocabulary == listOf("Kolbenfresser", "SGB XI") }
        assertEquals("Kolbenfresser\nSGB XI", prefs.getString("vocabulary", null))

        // Screenshots blockieren liegt im Bereich „Datenschutz & Sicherheit“
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        openSettingsSection("datenschutz")
        val toggle = hasText("Screenshots blockieren") and isToggleable()
        scrollTo(toggle)
        assertFalse(secureFlagSet())
        composeRule.onNode(toggle).assertIsOff().performClick()
        composeRule.onNode(toggle).assertIsOn()
        assertTrue(AppSettings.state.value.blockScreenshots)
        assertTrue(prefs.getBoolean("blockScreenshots", false))
        composeRule.waitUntil(5_000) { secureFlagSet() }

        composeRule.onNode(toggle).performClick()
        composeRule.onNode(toggle).assertIsOff()
        assertFalse(AppSettings.state.value.blockScreenshots)
        composeRule.waitUntil(5_000) { !secureFlagSet() }
    }

    @Test
    fun settings_brancheSheet_setsVocabulary_andSuggestsTemplate() {
        val prefs = TestEnv.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        openSettings("fach")
        assertEquals(Branche.ALLGEMEIN, AppSettings.state.value.branche)

        scrollTo(hasText("Branche: Allgemein"))
        composeRule.onNodeWithText("Branche: Allgemein").performClick()
        waitFor(hasText("Ihr Arbeitsfeld"))
        Branche.entries.forEach { b ->
            assertTrue("Branche „${b.label}“ fehlt", composeRule.onAllNodesWithText(b.label).fetchSemanticsNodes().isNotEmpty())
        }

        // Soziale Arbeit: Vorlage Fallbesprechung, Unterbereich ankreuzbar
        composeRule.onNodeWithText(Branche.SOZIAL.label).performScrollTo().performClick()
        composeRule.waitUntil(5_000) { AppSettings.state.value.branche == Branche.SOZIAL }
        assertEquals(ProtocolTemplate.FALLBESPRECHUNG, AppSettings.state.value.defaultTemplate)
        waitFor(hasText(Unterbereich.JUGENDHILFE.label))
        composeRule.onNodeWithText(Unterbereich.JUGENDHILFE.label).performScrollTo().performClick()
        composeRule.waitUntil(5_000) { AppSettings.state.value.subareas == setOf(Unterbereich.JUGENDHILFE) }
        assertEquals("SOZIAL", prefs.getString("branche", null))
        assertEquals("JUGENDHILFE", prefs.getString("subareas", null))
        assertTrue(Vocabulary.domainTerms().containsAll(listOf("Hilfeplan", "Inobhutnahme")))

        // Wechsel zu Pflege: Unterbereiche fallen weg, Vorlage folgt der Branche
        composeRule.onNodeWithText(Branche.PFLEGE.label).performScrollTo().performClick()
        composeRule.waitUntil(5_000) { AppSettings.state.value.branche == Branche.PFLEGE }
        assertEquals(ProtocolTemplate.UEBERGABE, AppSettings.state.value.defaultTemplate)
        assertTrue(AppSettings.state.value.subareas.isEmpty())

        // selbst gewählte Vorlage bleibt beim nächsten Wechsel
        composeRule.runOnUiThread { AppSettings.update { it.copy(defaultTemplate = ProtocolTemplate.DIENSTBESPRECHUNG) } }
        composeRule.onNodeWithText(Branche.MITBESTIMMUNG.label).performScrollTo().performClick()
        composeRule.waitUntil(5_000) { AppSettings.state.value.branche == Branche.MITBESTIMMUNG }
        assertEquals(ProtocolTemplate.DIENSTBESPRECHUNG, AppSettings.state.value.defaultTemplate)
        assertTrue(Vocabulary.domainTerms().containsAll(listOf("BetrVG", "MVG-EKD", "Dienstgeber")))
    }

    // ================================================================ Freigabe und Verlauf

    /** Schließt den obersten Vollbild-Dialog über sein „Schließen“ (der Dialog liegt im neuesten Fenster). */
    private fun closeTopDialog() {
        val nodes = composeRule.onAllNodes(hasContentDescription("Schließen") and hasClickAction())
        val n = nodes.fetchSemanticsNodes().size
        nodes[n - 1].performClick()
        composeRule.waitForIdle()
    }

    /** Unterschreibt die offene Rolle [role] im Freigabe-Dialog (Name eintragen, Strich ins Feld). */
    private fun signRole(role: String, name: String) {
        waitForOrDump(hasTestTag("sign_$role"))
        composeRule.onNode(hasTestTag("sign_$role")).performScrollTo().performClick()
        waitFor(hasTestTag("signaturePad"))
        composeRule.onNode(hasTestTag("signName")).performTextReplacement(name)
        composeRule.onNode(hasTestTag("signaturePad")).performTouchInput {
            swipe(start = Offset(width * 0.15f, height * 0.6f), end = Offset(width * 0.8f, height * 0.4f), durationMillis = 400)
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasTestTag("signSave")).assertIsEnabled().performClick()
    }

    @Test
    fun approval_signAndApprove_locks_revoke_andRestoreFromHistory() {
        val id = seed.formal.id
        openMeetingBelow(UI_FORMAL_TITLE)
        composeRule.onNodeWithContentDescription("Mehr").performClick()
        clickMenuItem("Freigabe & Unterschrift")
        waitForOrDump(hasText("Zur Freigabe vorlegen"))

        // 1) alle Rollen der Vorlage unterschreiben, dann freigeben
        val roles = Freigabe.roles(MeetingRepository.get(id)!!.templateChoice.signatures)
        roles.forEach { role ->
            signRole(role, "Anna Test")
            composeRule.waitUntil(5_000) { MeetingRepository.get(id)!!.approval.signatureFor(role) != null }
        }
        val signed = MeetingRepository.get(id)!!
        assertEquals(ApprovalStatus.ZUR_FREIGABE, signed.approval.status)
        assertTrue("Unterschrift als PNG gespeichert", signed.approval.signatures.all { it.image.length > 100 })
        assertEquals("Anna Test", signed.approval.signatures[0].name)
        composeRule.onNode(hasTestTag("approveButton")).performScrollTo().assertIsEnabled().performClick()
        composeRule.waitUntil(5_000) { MeetingRepository.get(id)!!.isLocked }
        val approved = MeetingRepository.get(id)!!
        assertEquals(Freigabe.contentHash(approved), approved.approval.contentHash)
        waitFor(hasTestTag("hashCheck") and hasText("Inhalt unverändert seit der Freigabe."))

        // 2) gesperrt: Inhaltsänderungen werden verworfen, Bearbeiten ist aus
        MeetingRepository.update(id) { it.copy(title = "Heimlich geändert", summary = it.summary.copy(overview = "anders")) }
        assertEquals(approved.title, MeetingRepository.get(id)!!.title)
        assertEquals(approved.summary, MeetingRepository.get(id)!!.summary)
        closeTopDialog()
        waitFor(hasTestTag("approvalBanner"))
        composeRule.onNodeWithContentDescription("Mehr").performClick()
        waitFor(hasText("Titel ändern"))
        composeRule.onNode(hasText("Titel ändern") and hasClickAction()).assertIsNotEnabled()

        // 3) Freigabe ausdrücklich zurücknehmen (mit Grund im Verlauf)
        clickMenuItem("Freigabe & Unterschrift")
        waitFor(hasText("Freigabe zurücknehmen"))
        composeRule.onNode(hasText("Freigabe zurücknehmen") and hasClickAction()).performScrollTo().performClick()
        waitFor(hasTestTag("revokeReason"))
        composeRule.onNode(hasTestTag("revokeReason")).performTextInput("Tippfehler")
        composeRule.onNodeWithText("Zurücknehmen").performClick()
        composeRule.waitUntil(5_000) { !MeetingRepository.get(id)!!.isLocked }
        val revoked = MeetingRepository.get(id)!!.history.last()
        assertEquals("freigabe_zurueckgenommen", revoked.action)
        assertEquals("Tippfehler", revoked.note)
        closeTopDialog()

        // 4) ändern, dann im Verlauf vergleichen und den früheren Stand wiederherstellen
        val before = MeetingRepository.get(id)!!.summary.overview
        MeetingRepository.update(id) { ManualEdit.setOverview(it, "Ganz neuer Überblick") }
        assertEquals("bearbeitet", MeetingRepository.get(id)!!.history.last().action)
        composeRule.onNodeWithContentDescription("Mehr").performClick()
        clickMenuItem("Verlauf")
        waitForOrDump(hasText("Zur Freigabe vorgelegt"))
        composeRule.onNode(hasText("Zur Freigabe vorgelegt") and hasClickAction()).performClick()
        waitFor(hasTestTag("diffSummary"))
        composeRule.onNode(hasTestTag("diffSummary")).assertTextContains("1 Zeilen neu", substring = true)
        composeRule.onNode(hasText("Überblick: Ganz neuer Überblick", substring = true)).assertExists()
        composeRule.onNode(hasTestTag("restoreButton")).assertIsEnabled().performClick()
        composeRule.onNodeWithText("Wiederherstellen").performClick()
        composeRule.waitUntil(5_000) { MeetingRepository.get(id)!!.summary.overview == before }
        assertEquals("wiederhergestellt", MeetingRepository.get(id)!!.history.last().action)
    }

    // ================================================================ Importiertes Protokoll

    @Test
    fun importedProtocol_showsImportedLabel_andNoAudioPlayer() {
        // Das importierte Protokoll ist älter und steht weiter unten: erst scrollen, dann prüfen
        waitFor(hasText(UI_AUDIO_TITLE))
        scrollTo(hasText(UI_IMPORTED_TITLE))
        waitFor(hasText(UI_IMPORTED_TITLE))
        composeRule.onNode(hasText(UI_IMPORTED_TITLE) and hasText("Importiert")).assertExists()
        composeRule.onAllNodes(hasText(UI_AUDIO_TITLE) and hasText("Importiert")).assertCountEquals(0)

        openMeeting(UI_IMPORTED_TITLE)
        waitFor(hasText("Importiert · $UI_IMPORTED_FILE"))
        composeRule.onNode(tab("Originaltext")).assertExists()
        composeRule.onAllNodes(tab("Transkript")).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Abspielen").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("10 Sekunden zurück").assertCountEquals(0)
        composeRule.onAllNodesWithText("Teilnehmende · zum Umbenennen antippen").assertCountEquals(0)

        // Gegenprobe: die Besprechung mit Aufnahme hat den Player (sonst wäre der Test wertlos)
        composeRule.onNodeWithContentDescription("Zurück").performClick()
        openMeeting(UI_AUDIO_TITLE)
        waitFor(hasContentDescription("Abspielen"))
        composeRule.onNodeWithContentDescription("10 Sekunden zurück").assertExists()
    }

    // ================================================================ Drehen / Neuaufbau

    @Test
    fun meetingScreen_survivesRecreationAndRotation_keepingSelectedTab() {
        openMeeting(UI_AUDIO_TITLE)
        composeRule.onNode(tab("Aufgaben")).performClick()
        composeRule.onNode(tab("Aufgaben")).assertIsSelected()

        recreateOrDumpThreads()
        waitFor(tab("Aufgaben") and isSelected(), timeoutMs = 15_000)
        waitFor(hasText("0 von ${seed.audio.tasks.size} erledigt"))

        val scenario = composeRule.activityRule.scenario
        try {
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            composeRule.waitUntil(15_000) {
                TestEnv.context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            // Im Querformat können die Reiter unterhalb des sichtbaren Bereichs liegen
            scrollTo(tab("Aufgaben"))
            waitFor(tab("Aufgaben") and isSelected(), timeoutMs = 15_000)
            composeRule.onNode(tab("Aufgaben")).assertIsSelected()
        } finally {
            runCatching {
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            }
        }
        waitFor(tab("Aufgaben") and isSelected(), timeoutMs = 15_000)
    }

    // ================================================================ Englische Oberfläche

    @Test
    fun englishUi_switchInSettings_translatesScreens_andMeetingLanguage() {
        val prefs = TestEnv.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        openSettings("sprache")

        // Kurzfassung für Gäste: Schalter im Bereich Sprache, Standard an, bleibt gespeichert
        scrollTo(hasTestTag("guestSummary"))
        assertTrue(AppSettings.state.value.guestSummary)
        composeRule.onNode(hasTestTag("guestSummary")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { !AppSettings.state.value.guestSummary }
        assertFalse(prefs.getBoolean("guestSummary", true))
        composeRule.onNode(hasTestTag("guestSummary")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { AppSettings.state.value.guestSummary }

        // Einstellungen > Sprache > English
        scrollToTop()
        scrollTo(hasText("Sprache der App"))
        scrollTo(hasTestTag("uiLang_en"))
        composeRule.onNode(hasTestTag("uiLang_en")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { AppSettings.state.value.uiLanguage == "en" }
        assertEquals("en", prefs.getString("uiLanguage", null))
        waitFor(hasText("App language"))
        assertTrue(exists(hasText("Language")))   // Kopfzeile des Bereichs
        assertTrue(exists(hasText("Default meeting language")))
        assertFalse(exists(hasText("Einstellungen")))

        // Standard-Besprechungssprache Englisch: neue Besprechungen übernehmen sie
        scrollTo(hasTestTag("meetLang_en"))
        composeRule.onNode(hasTestTag("meetLang_en")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { AppSettings.state.value.language == "en" }

        // Startseite und Besprechung auf Englisch (Bereich → Übersicht → Startseite)
        composeRule.onAllNodesWithContentDescription("Back")[0].performClick()
        waitFor(hasText("Settings"))
        composeRule.onAllNodesWithContentDescription("Back")[0].performClick()
        waitFor(hasText("Search or ask about meetings …"))
        openMeetingEn(UI_AUDIO_TITLE)
        assertTrue(exists(tab("Transcript")))

        // Besprechungssprache der Besprechung ändern (Menü)
        composeRule.onAllNodesWithContentDescription("More")[0].performClick()
        expandMoreActionsFor(hasTestTag("meetingLanguageMenu"))
        waitFor(hasTestTag("meetingLanguageMenu"))
        composeRule.onNode(hasTestTag("meetingLanguageMenu")).performScrollTo().performClick()
        waitFor(hasTestTag("meetLang_en"))
        composeRule.onNode(hasTestTag("meetLang_en")).performClick()
        composeRule.waitUntil(5_000) { MeetingRepository.get(seed.audio.id)?.language == "en" }

        // zurück auf Deutsch: alles wieder wie vorher
        AppSettings.update { it.copy(uiLanguage = "de", language = "de") }
        waitFor(tab("Aufgaben"))
        assertFalse(exists(tab("Tasks")))
    }

    // ================================================================ Weitere Oberflächensprachen

    @Test
    fun otherUiLanguages_turkishTranslates_arabicRunsRightToLeft() {
        fun t(l: Lang, de: String) = Texts.t(l, de)
        openSettings("sprache")
        try {
            // Türkisch: Einstellungen übersetzt, deutsche Texte weg
            scrollTo(hasText("Sprache der App"))
            composeRule.onNode(hasTestTag("uiLang_tr")).performScrollTo().performClick()
            composeRule.waitUntil(5_000) { AppSettings.state.value.uiLanguage == "tr" }
            waitFor(hasText(t(Lang.TR, "Sprache der App")))
            assertTrue(exists(hasText(t(Lang.TR, "Sprache"))))   // Kopfzeile des Bereichs übersetzt
            assertFalse(exists(hasText("Sprache der App")))

            // Arabisch: von rechts nach links (Zurück-Knopf rechts), Startseite öffnet ohne Absturz
            composeRule.onNode(hasTestTag("uiLang_ar")).performScrollTo().performClick()
            composeRule.waitUntil(5_000) { AppSettings.state.value.uiLanguage == "ar" }
            waitFor(hasText(t(Lang.AR, "Sprache der App")))
            val back = composeRule.onAllNodesWithContentDescription(t(Lang.AR, "Zurück"))[0]
            val x = back.fetchSemanticsNode().boundsInRoot.center.x
            val width = composeRule.onAllNodes(isRoot())[0].fetchSemanticsNode().boundsInRoot.width
            assertTrue("Zurück-Knopf bei x=$x von $width", x > width / 2)
            back.performClick()   // Bereich → Übersicht
            waitFor(hasText(t(Lang.AR, "Einstellungen")))
            composeRule.onAllNodesWithContentDescription(t(Lang.AR, "Zurück"))[0].performClick()
            waitFor(hasText(t(Lang.AR, "Suchen oder fragen …")))
            openMeetingIn(Lang.AR, UI_AUDIO_TITLE)
            assertTrue(exists(tab(t(Lang.AR, "Transkript"))))
        } finally {
            composeRule.runOnUiThread { AppSettings.update { it.copy(uiLanguage = "de") } }
        }
        waitFor(tab("Aufgaben"))
    }

    // ================================================================ Ins Fachsystem, Beschlussregister

    @Test
    fun fachsystem_dialogShowsKindsAndFields_registerChangesStatus() {
        openMeeting(UI_AUDIO_TITLE)
        composeRule.onNodeWithContentDescription("Mehr").performClick()
        waitFor(hasTestTag("menuFachsystem"))
        composeRule.onNode(hasTestTag("menuFachsystem")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasTestTag("fachsystemDialog"))
        composeRule.onNodeWithText("Felder zum Kopieren").assertExists()
        composeRule.onNode(hasTestTag("fachKind_aktenvermerk")).performClick()
        waitFor(hasText("Verlaufsdokumentation / Aktenvermerk"))
        composeRule.onNode(hasTestTag("fachOut_csv")).performScrollTo().assertExists()
        composeRule.onNodeWithContentDescription("Schließen").performClick()
        composeRule.waitUntil(5_000) { !exists(hasTestTag("fachsystemDialog")) }

        // Beschlussregister über den Aufgaben-Reiter der Startseite
        composeRule.onNodeWithContentDescription("Zurück").performClick()
        waitFor(hasText("Aufgaben · $UI_OPEN_TASKS"))
        composeRule.onNodeWithText("Aufgaben · $UI_OPEN_TASKS").performClick()
        waitFor(hasTestTag("decisionRegisterEntry"))
        composeRule.onNode(hasTestTag("decisionRegisterEntry")).performClick()
        waitFor(hasTestTag("decisionRegister"))
        val text = "Die Tour Nord wird ab März geteilt."
        waitFor(hasText(text, substring = true))
        composeRule.onAllNodes(hasTestTag("decisionState_entfällt"))[0].performClick()
        composeRule.waitUntil(5_000) {
            MeetingRepository.meetings.value.any { m -> m.decisionStates.any { it.status == "entfällt" } }
        }
        composeRule.onNodeWithContentDescription("Schließen").performClick()
        composeRule.waitUntil(5_000) { !exists(hasTestTag("decisionRegister")) }
    }

    @Test
    fun assistant_briefingAndWeekly_fromTasksTab_packAddsTemplates() {
        waitFor(hasText("Aufgaben · $UI_OPEN_TASKS"))
        composeRule.onNodeWithText("Aufgaben · $UI_OPEN_TASKS").performClick()
        waitFor(hasText("$UI_OPEN_TASKS offene Aufgaben"))
        scrollTo(hasTestTag("briefingEntry"))
        waitForOrDump(hasTestTag("briefingEntry"))
        composeRule.onNode(hasTestTag("briefingEntry")).performSemanticsAction(SemanticsActions.OnClick)
        waitForOrDump(hasTestTag("briefingDialog"))
        waitFor(hasText("Zusammengestellt auf diesem Gerät", substring = true))
        composeRule.onNodeWithContentDescription("Schließen").performClick()
        composeRule.waitUntil(5_000) { !exists(hasTestTag("briefingDialog")) }

        scrollTo(hasTestTag("weeklyEntry"))
        composeRule.onNode(hasTestTag("weeklyEntry")).performSemanticsAction(SemanticsActions.OnClick)
        waitForOrDump(hasTestTag("weeklyDialog"))
        waitFor(hasContentDescription("Vorherige Woche"))
        composeRule.onNodeWithContentDescription("Schließen").performClick()
        composeRule.waitUntil(5_000) { !exists(hasTestTag("weeklyDialog")) }

        // Vorlagenpaket „Verein“ über Einstellungen → Eigene Vorlagen
        openSettings("aufnahme")
        scrollTo(hasText("Eigene Vorlagen"))
        composeRule.onNodeWithText("Eigene Vorlagen").performClick()
        waitForOrDump(hasTestTag("templatePacks"))
        composeRule.onNode(hasTestTag("templatePacks")).performSemanticsAction(SemanticsActions.OnClick)
        waitForOrDump(hasTestTag("pack_verein"))
        composeRule.onNode(hasTestTag("pack_verein")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { TemplateStore.templates.value.any { it.name == "Vorstandssitzung" } }
        assertTrue(TemplateStore.templates.value.any { it.name == "Mitgliederversammlung" && !it.locked })
    }

    /** Wie [openMeeting], wartet aber auf den englischen Reiter. */
    private fun openMeetingEn(title: String) {
        waitFor(hasScrollToIndexAction())
        scrollTo(hasText(title))
        composeRule.onNode(hasText(title) and hasClickAction()).performClick()
        waitFor(tab("Tasks"))
    }

    private fun openMeetingIn(lang: Lang, title: String) {
        waitFor(hasScrollToIndexAction())
        scrollTo(hasText(title))
        composeRule.onNode(hasText(title) and hasClickAction()).performClick()
        waitFor(tab(Texts.t(lang, "Aufgaben")))
    }

    // ================================================================ Markieren, Notizen und Fotos

    /**
     * Während einer Aufnahme (Testquelle statt Mikrofon): Stelle markieren und Notiz anlegen; beides landet
     * mit Zeitpunkt in der Besprechung.
     */
    @Test
    fun recording_markAndNote_duringRecording_endUpInMeeting() {
        val ctx = composeRule.activity
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(ctx.packageName, android.Manifest.permission.RECORD_AUDIO)
        AppSettings.update { it.copy(autoProcess = false, liveTranscript = false) }
        val src = java.io.File(ctx.cacheDir, "ui-aufnahme.wav")
        TestEnv.writeWav(src, TestEnv.tone(120f, hz = 330.0))
        de.protokollki.audio.Recorder.testSource = src
        de.protokollki.audio.Recorder.testSpeed = 1f
        try {
            val id = composeRule.runOnUiThread { de.protokollki.audio.Recorder.start(ctx) }
            waitForOrDump(hasText("Tippen, um zur Aufnahme zurückzukehren") and hasClickAction(), 15_000)
            composeRule.onNode(hasText("Tippen, um zur Aufnahme zurückzukehren") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
            waitForOrDump(hasTestTag("markButton"), 15_000)
            composeRule.waitUntil(15_000) { de.protokollki.audio.Recorder.state.value.elapsedMs > 2_000 }

            composeRule.onNode(hasTestTag("markButton")).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { MeetingRepository.get(id)?.highlights?.size == 1 }

            composeRule.onNode(hasTestTag("recNote")).performSemanticsAction(SemanticsActions.OnClick)
            waitForOrDump(hasTestTag("noteText"))
            composeRule.onNode(hasTestTag("noteText")).performTextInput("Beamer defekt")
            composeRule.onNode(hasText("Speichern") and hasClickAction() and hasAnyAncestor(isDialog())).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000) { MeetingRepository.get(id)?.notes?.any { it.text == "Beamer defekt" } == true }

            // Beenden wie über die Benachrichtigung (der rote Knopf hat keine eigene Beschriftung)
            composeRule.runOnUiThread { de.protokollki.audio.Recorder.stop(ctx) }
            TestEnv.waitUntil("Aufnahme beendet", 30_000, describe = { "${MeetingRepository.get(id)?.status}" }) {
                MeetingRepository.get(id)?.status == de.protokollki.data.MeetingStatus.RECORDED
            }
            val m = MeetingRepository.get(id)!!
            assertEquals(1, m.highlights.size)
            assertTrue(m.highlights[0] >= 2f)
            val note = m.notes.single()
            assertTrue("Notiz mit Aufnahmezeit: ${note.atSec}", note.atSec >= 2f && !note.isPhoto)
            // Besprechung zeigt die Notiz schon vor der Auswertung (unterhalb der Einstellungen zur Verarbeitung)
            waitForOrDump(hasText("Jetzt verarbeiten"), 15_000)
            scrollTo(hasText("Beamer defekt", substring = true))
            waitForOrDump(hasText("Beamer defekt", substring = true))
        } finally {
            de.protokollki.audio.Recorder.testSource = null
            if (de.protokollki.audio.Recorder.state.value.active) de.protokollki.audio.Recorder.stop(ctx)
        }
    }

    /**
     * Notiz über die Oberfläche, Foto (Tafel mit Text) über [de.protokollki.data.MeetingNotes]: der Text des
     * Fotos wird auf dem Gerät erkannt, Notiz und Foto erscheinen in der Besprechung, das Foto steckt im
     * Word-Export (nicht im anonymisierten).
     */
    @Test
    fun meeting_noteAndPhoto_textRecognisedOnDevice_photoInExport() {
        val ctx = composeRule.activity
        openMeeting(UI_AUDIO_TITLE)
        scrollTo(hasTestTag("addNote"))
        composeRule.onNode(hasTestTag("addNote")).performSemanticsAction(SemanticsActions.OnClick)
        waitForOrDump(hasTestTag("noteText"))
        composeRule.onNode(hasTestTag("noteText")).performTextInput("Raum 2 ist reserviert")
        composeRule.onNode(hasText("Speichern") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        composeRule.waitUntil(5_000) {
            MeetingRepository.get(seed.audio.id)?.notes?.any { it.text == "Raum 2 ist reserviert" } == true
        }

        // Foto einer „Tafel“ mit gut lesbarem Text
        val bmp = android.graphics.Bitmap.createBitmap(1000, 360, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).apply {
            drawColor(android.graphics.Color.WHITE)
            val p = android.graphics.Paint().apply {
                color = android.graphics.Color.BLACK; textSize = 96f; isAntiAlias = true
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            drawText("PROTOKOLL 2026", 60f, 210f, p)
        }
        val jpg = java.io.File(ctx.cacheDir, "tafel.jpg")
        jpg.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
        val photo = de.protokollki.data.MeetingNotes.addPhotoFile(ctx, seed.audio.id, 20f, jpg, "Tafel")
        assertTrue("Foto übernommen", photo != null)
        TestEnv.waitUntil("Text auf dem Foto erkannt", 90_000,
            describe = { MeetingRepository.get(seed.audio.id)?.notes?.joinToString { "${it.id}:${it.ocr}" }.orEmpty() }) {
            MeetingRepository.get(seed.audio.id)!!.notes.first { it.id == photo!!.id }.ocr.isNotBlank()
        }
        val ocr = MeetingRepository.get(seed.audio.id)!!.notes.first { it.id == photo!!.id }.ocr
        assertTrue("erkannt: $ocr", ocr.uppercase().contains("PROTOKOLL") || ocr.contains("2026"))
        scrollTo(hasTestTag("note_${photo!!.id}"))
        waitForOrDump(hasTestTag("note_${photo.id}"))

        // Export: Foto eingebettet, anonymisiert nicht
        val m = MeetingRepository.get(seed.audio.id)!!
        fun mediaIn(f: java.io.File): List<String> = java.util.zip.ZipFile(f).use { z ->
            z.entries().toList().map { it.name }.filter { it.startsWith("word/media/") }
        }
        val docx = de.protokollki.export.Exporter.export(ctx, m, de.protokollki.export.ExportFormat.DOCX)
        assertEquals(listOf("word/media/image1.jpeg"), mediaIn(docx))
        val xml = java.util.zip.ZipFile(docx).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        assertTrue(xml.contains("Tafel") && xml.contains("Raum 2 ist reserviert"))
        val anon = de.protokollki.export.Exporter.export(ctx, m, de.protokollki.export.ExportFormat.DOCX, anonymized = true)
        assertEquals(emptyList<String>(), mediaIn(anon))
        val pdf = de.protokollki.export.Exporter.export(ctx, m, de.protokollki.export.ExportFormat.PDF)
        assertTrue(pdf.length() > 5_000)
    }

    /** Markierte Stellen erscheinen in der Zusammenfassung (mit dem Wortlaut des Beitrags). */
    @Test
    fun meeting_markedPassagesShownInSummary() {
        MeetingRepository.update(seed.audio.id) { it.copy(highlights = listOf(30f)) }
        openMeeting(UI_AUDIO_TITLE)
        scrollTo(hasTestTag("marked_3"))
        waitForOrDump(hasTestTag("marked_3"))
        assertTrue(exists(hasTestTag("marked_3") and hasText("Die Tour Nord ist zu lang", substring = true)))
        assertFalse(exists(hasTestTag("marked_2")))
    }
}
