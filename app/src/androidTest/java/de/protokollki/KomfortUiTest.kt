package de.protokollki

import android.Manifest
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.service.quicksettings.TileService
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import de.protokollki.audio.Recorder
import de.protokollki.ui.screens.ConsentNotice
import de.protokollki.data.AppSettings
import de.protokollki.data.ComfortSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.data.TaskItem
import de.protokollki.engine.ModelManager
import de.protokollki.quick.QuickRoute
import de.protokollki.quick.QuickStart
import de.protokollki.quick.RecordWidget
import de.protokollki.reminder.TaskReminders
import de.protokollki.testutil.Fixtures
import de.protokollki.testutil.Fixtures.UI_AUDIO_TITLE
import de.protokollki.testutil.Fixtures.UI_FORMAL_TITLE
import de.protokollki.testutil.TestEnv
import de.protokollki.testutil.TestEnv.context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Komfort-Funktionen im Emulator (ohne KI-Modelle): Filter der Besprechungsliste, Einwilligungs-Hinweis (erscheint, bis
 * „Nicht mehr anzeigen“ gewählt ist, und setzt den Vermerk), Schnellstart (Shortcuts, Kachel, Widget registriert) und
 * Erinnerungen an fällige Aufgaben (Benachrichtigung, „Erledigt“).
 */
@RunWith(AndroidJUnit4::class)
class KomfortUiTest {

    private var originalModelSet: String? = null
    private lateinit var seed: Fixtures.UiSeed

    private val appState = object : ExternalResource() {
        override fun before() {
            TestEnv.awaitNoBusyMeeting()
            originalModelSet = AppSettings.state.value.modelSetId
            TestEnv.resetAppState()
            ComfortSettings.reset()
            AppSettings.update { it.copy(liveTranscript = false, autoProcess = false) }
            ModelManager.selectSet(TestEnv.notInstalledSet().id)
            TestEnv.forceModelsInstalledFlag(true)
            seed = Fixtures.seedUiMeetings()
            MeetingRepository.update(seed.audio.id) { it.copy(tags = listOf("Fuhrpark", "Team")) }
            MeetingRepository.update(seed.formal.id) { it.copy(tags = listOf("Verein")) }
        }

        override fun after() {
            runCatching { if (Recorder.state.value.active) Recorder.stop(context) }
            Recorder.testSource = null
            Recorder.testSpeed = 1f
            QuickStart.pending.value = null
            ComfortSettings.reset()
            ModelManager.selectSet(originalModelSet)
            TestEnv.resetAppState()
        }
    }

    private val permissions: GrantPermissionRule =
        if (android.os.Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        else GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(permissions).around(appState).around(composeRule)

    private fun exists(m: SemanticsMatcher): Boolean =
        runCatching { composeRule.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun waitFor(m: SemanticsMatcher, timeoutMs: Long = 10_000) = composeRule.waitUntil(timeoutMs) { exists(m) }

    // ================================================================ Liste: Filter

    @Test
    fun listFilter_byTag_showsCount_andResetRestores() {
        waitFor(hasTestTag("meetingListControls"))
        waitFor(hasText(UI_AUDIO_TITLE))
        composeRule.onNode(hasText("Schlagwort") and hasClickAction()).performClick()
        waitFor(hasText("Fuhrpark"))
        composeRule.onNode(hasText("Fuhrpark") and hasClickAction()).performClick()
        waitFor(hasText("1 von 3 Besprechungen"))
        assertTrue(exists(hasText(UI_AUDIO_TITLE)))
        assertFalse("Gefilterte Besprechung noch sichtbar", exists(hasText(UI_FORMAL_TITLE)))
        // Schlagworte erscheinen auf der Karte
        assertTrue(exists(hasText("# Team")))

        composeRule.onNode(hasText("Filter zurücksetzen") and hasClickAction()).performClick()
        composeRule.waitUntil(10_000) { !exists(hasText("1 von 3 Besprechungen")) }

        // „Offene Aufgaben“: importiertes Protokoll ohne offene Aufgaben fällt weg
        composeRule.onNode(hasText("Offene Aufgaben") and hasClickAction()).performScrollTo().performClick()
        val expected = MeetingRepository.meetings.value.count { m -> m.tasks.any { !it.done } }
        waitFor(hasText("$expected von 3 Besprechungen"))
    }

    // ================================================================ Einwilligungs-Hinweis

    /** Zustand für Fehlermeldungen: Hinweis sichtbar?, Recorder, neueste Besprechung, Oberfläche. */
    private fun diag(): String {
        val newest = MeetingRepository.meetings.value.maxByOrNull { it.createdAt }
        val tree = runCatching { composeRule.onAllNodes(isRoot()).printToString(maxDepth = 12) }.getOrDefault("–")
        return "hinweis=${exists(hasText("Alle Anwesenden informieren"))} consentNotice=${ComfortSettings.state.value.consentNotice} " +
            "rec=${Recorder.state.value} neueste=${newest?.title}/${newest?.status}/${newest?.error}\n$tree"
    }

    private fun startViaShortcut() {
        composeRule.runOnUiThread { QuickStart.pending.value = QuickRoute.Record }
    }

    private fun stopAndWait() {
        val id = Recorder.state.value.meetingId
        Recorder.stop(context)
        TestEnv.waitUntil("Aufnahme beendet", 20_000) {
            !Recorder.state.value.active && (id == null || MeetingRepository.get(id)?.status != MeetingStatus.RECORDING)
        }
        // Aufnahme-Thread und Dienst vollständig beenden lassen (ein sofortiger Neustart überschneidet sich sonst damit)
        Thread.sleep(2_000)
    }

    @Test
    fun consentNotice_blocksStart_untilAccepted_setsNote_andDontShowAgainWorks() {
        val src = File(context.cacheDir, "komfort-ton.wav")
        TestEnv.writeWav(src, TestEnv.tone(30f, hz = 300.0))
        Recorder.testSource = src
        ComfortSettings.update { it.copy(consentNotice = true, consentSentence = true) }
        waitFor(hasText(UI_AUDIO_TITLE))

        startViaShortcut()
        waitFor(hasText("Alle Anwesenden informieren"))
        Thread.sleep(500)
        assertFalse("Aufnahme darf vor der Bestätigung nicht laufen", Recorder.state.value.active)
        composeRule.onNodeWithText("Nicht mehr anzeigen").performClick()
        composeRule.onNodeWithText("Alle sind informiert").performClick()
        composeRule.waitForIdle()
        // läuft wirklich (Aufnahme-Thread liefert Ton), nicht nur gestartet
        TestEnv.waitUntil("Aufnahme läuft", 15_000, describe = ::diag) { Recorder.state.value.active && Recorder.state.value.elapsedMs > 1_000 }
        val first = Recorder.state.value.meetingId!!
        assertTrue("Vermerk im Protokollkopf fehlt", MeetingRepository.get(first)!!.consentNoted)
        assertFalse(ComfortSettings.state.value.consentNotice)
        stopAndWait()

        // Zweiter Start: kein Hinweis mehr (geprüft wird nur das Tor, nicht der Neustart der Aufnahme selbst)
        assertFalse("Hinweis wäre erneut nötig", ConsentNotice.needed(recordingActive = false))
        composeRule.waitForIdle()
        startViaShortcut()
        composeRule.waitForIdle()
        Thread.sleep(3_000)
        assertFalse("Hinweis erneut gezeigt", exists(hasText("Alle Anwesenden informieren")))
        if (Recorder.state.value.active) stopAndWait()
    }

    // ================================================================ Schnellstart registriert

    @Test
    fun shortcutsTileAndWidget_areRegistered() {
        // App-Shortcuts: Meta-Daten an der Start-Activity, vier Einträge mit eigenen Aktionen
        val ai = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), PackageManager.GET_META_DATA)
        val res = ai.metaData.getInt("android.app.shortcuts")
        assertTrue("Shortcut-Meta-Daten fehlen", res != 0)
        val actions = mutableListOf<String>()
        context.resources.getXml(res).use { p ->
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "intent") {
                    actions += p.getAttributeValue("http://schemas.android.com/apk/res/android", "action")
                }
            }
        }
        assertEquals(listOf(QuickStart.ACTION_RECORD, QuickStart.ACTION_IMPORT, QuickStart.ACTION_ASK, QuickStart.ACTION_TASKS), actions)
        actions.forEach { assertNotNull("Aktion ohne Ziel: $it", QuickStart.routeOf(Intent(it))) }

        // Schnelleinstellungs-Kachel
        val tiles = context.packageManager.queryIntentServices(Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName), 0)
        assertEquals(1, tiles.size)
        assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, tiles[0].serviceInfo.permission)

        // Widget
        val providers = AppWidgetManager.getInstance(context).getInstalledProvidersForPackage(context.packageName, null)
        assertTrue("Widget nicht registriert", providers.any { it.provider.className == RecordWidget::class.java.name })
        assertNotNull(RecordWidget.views(context))
    }

    // ================================================================ Erinnerungen

    @Test
    fun reminder_postsGroupedNotification_andDoneChecksOffTask() {
        val today = SimpleDateFormat("EE, dd.MM.yyyy", Locale.GERMAN).format(Date())
        MeetingRepository.update(seed.audio.id) { m ->
            m.copy(tasks = m.tasks + TaskItem("Heute fällige Testaufgabe", "Frau Becker", today, id = "due-today"))
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancelAll()
        TaskReminders.notifyDue(context)
        TestEnv.waitUntil("Erinnerung sichtbar", 5_000) {
            nm.activeNotifications.any { it.notification.extras.getCharSequence("android.title")?.toString() == "Heute fällige Testaufgabe" }
        }
        val child = nm.activeNotifications.first { it.notification.extras.getCharSequence("android.title")?.toString() == "Heute fällige Testaufgabe" }
        val labels = child.notification.actions.map { it.title.toString() }
        assertEquals(listOf("Erledigt", "Öffnen", "In Kalender"), labels)
        assertEquals(TaskReminders.CHANNEL, child.notification.channelId)

        TaskReminders.markDone(context, seed.audio.id, "due-today")
        assertTrue(MeetingRepository.get(seed.audio.id)!!.tasks.first { it.id == "due-today" }.done)
        TestEnv.waitUntil("Erinnerung entfernt", 5_000) {
            nm.activeNotifications.none { it.notification.extras.getCharSequence("android.title")?.toString() == "Heute fällige Testaufgabe" }
        }
        nm.cancelAll()
    }
}
