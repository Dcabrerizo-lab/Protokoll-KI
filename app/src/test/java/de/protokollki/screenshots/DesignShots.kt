package de.protokollki.screenshots

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.protokollki.audio.RecState
import de.protokollki.audio.Recorder
import de.protokollki.ui.screens.AskScreen
import de.protokollki.ui.screens.HomeScreen
import de.protokollki.ui.screens.NoteFolderPicker
import de.protokollki.ui.screens.MeetingScreen
import de.protokollki.ui.screens.OnboardingScreen
import de.protokollki.ui.screens.RecordingScreen
import de.protokollki.ui.screens.SettingsScreen
import de.protokollki.ui.theme.ProtokollTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Design-Screenshots aller Hauptbildschirme auf mehreren Bildschirmgrößen, hell/dunkel und mit großer Schrift.
 * Nur mit `-Ppk.shots` (Workflow design-shots.yml); Ausgabe unter app/build/shots/<Gerät>/<Bildschirm>.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ShotApp::class)
class DesignShots(private val device: Device) {

    data class Device(val name: String, val qualifiers: String, val dark: Boolean, val fontScale: Float = 1f, val ui: String = "de") {
        override fun toString() = name
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun devices() = listOf(
            Device("1-klein-hell", "w360dp-h760dp-xhdpi", false),
            Device("2-klein-dunkel", "w360dp-h760dp-night-xhdpi", true),
            Device("3-s23plus-hell", "w384dp-h832dp-xxhdpi", false),
            Device("4-s23plus-dunkel", "w384dp-h832dp-night-xxhdpi", true),
            Device("5-grosse-schrift", "w384dp-h832dp-xxhdpi", false, 1.3f),
            Device("6-tablet-hell", "w800dp-h1280dp-xhdpi", false),
            Device("7-ganze-seite", "w384dp-h2600dp-xhdpi", false),
            // Vertriebsreife: größte Systemschrift auf schmalem Gerät, große Schrift dunkel, englische Oberfläche
            Device("8-schrift-200-schmal", "w320dp-h640dp-xhdpi", false, 2.0f),
            Device("9-schrift-150-dunkel", "w360dp-h760dp-night-xhdpi", true, 1.5f),
            Device("10-englisch", "w360dp-h760dp-xhdpi", false, 1f, "en"),
            Device("11-querformat", "w760dp-h360dp-xhdpi", false),
        ).map { arrayOf<Any>(it) }
    }

    private val configRule = TestRule { base, _: Description ->
        object : Statement() {
            override fun evaluate() {
                RuntimeEnvironment.setQualifiers(device.qualifiers)
                RuntimeEnvironment.setFontScale(device.fontScale)
                de.protokollki.data.AppSettings.update { it.copy(uiLanguage = device.ui) }
                base.evaluate()
            }
        }
    }
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(configRule).around(compose)

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { ProtokollTheme(darkTheme = device.dark) { content() } }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/shots/${device.name}/$name.png")
    }

    /** Wie [shot], tippt danach [tap] an (Menü, Blatt) und nimmt alle Fenster auf (auch Menüs und Blätter). */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun shotAfter(name: String, tap: () -> Unit, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { ProtokollTheme(darkTheme = device.dark) { content() } }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = true
        if (runCatching { tap() }.onFailure { println("SHOT-TAP $name: $it") }.isFailure) return
        runCatching { compose.waitForIdle() }.onFailure { println("SHOT-IDLE $name: $it") }
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(1_000)
        println("SHOT-ROOTS $name: " + compose.onAllNodes(isRoot()).fetchSemanticsNodes().size +
            " Titel=" + compose.onAllNodes(androidx.compose.ui.test.hasText("Aufnahme & Protokoll")).fetchSemanticsNodes().size)
        // Blätter und Menüs liegen in eigenen Fenstern: das oberste Fenster aufnehmen
        val roots = compose.onAllNodes(isRoot())
        val n = roots.fetchSemanticsNodes().size
        if (n > 1) roots[n - 1].captureRoboImage("build/shots/${device.name}/$name.png")
        else captureScreenRoboImage("build/shots/${device.name}/$name.png")
    }

    @Test fun a_onboarding() {
        SampleData.clear()
        shot("01-einfuehrung") { OnboardingScreen(onFinished = {}) }
    }

    @Test fun b_homeEmpty() {
        SampleData.clear()
        shot("02-start-leer") { HomeScreen(onOpenMeeting = {}, onStartRecording = {}, onOpenSettings = {}, onImport = {}) }
    }

    @Test fun c_home() {
        SampleData.fill()
        shot("03-start-liste") { HomeScreen(onOpenMeeting = {}, onStartRecording = {}, onOpenSettings = {}, onImport = {}) }
    }

    @Test fun d_homeTasks() {
        SampleData.fill()
        de.protokollki.quick.QuickStart.homeTab.value = 1
        shot("04-start-aufgaben") { HomeScreen(onOpenMeeting = {}, onStartRecording = {}, onOpenSettings = {}, onImport = {}) }
    }

    @Test fun e_recording() {
        SampleData.fill()
        val ok = runCatching {
            val f = Recorder::class.java.getDeclaredField("_state").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (f.get(null) as MutableStateFlow<RecState>).value = RecState(
                meetingId = SampleData.MAIN, active = true, elapsedMs = 754_000,
                levels = List(120) { i -> (0.15f + 0.6f * kotlin.math.abs(kotlin.math.sin(i * 0.37f))) },
            )
        }.isSuccess
        if (!ok) return
        try {
            shot("05-aufnahme") { RecordingScreen(onFinished = {}, onBack = {}) }
        } finally {
            runCatching {
                val f = Recorder::class.java.getDeclaredField("_state").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (f.get(null) as MutableStateFlow<RecState>).value = RecState()
            }
        }
    }

    @Test fun f_meetingSummary() {
        SampleData.fill()
        shot("06-protokoll") { MeetingScreen(meetingId = SampleData.MAIN, onBack = {}, onOpenRecording = {}, initialTab = "summary") }
    }

    @Test fun g_meetingTasks() {
        SampleData.fill()
        shot("07-protokoll-aufgaben") { MeetingScreen(meetingId = SampleData.MAIN, onBack = {}, onOpenRecording = {}, initialTab = "tasks") }
    }

    @Test fun h_meetingTranscript() {
        SampleData.fill()
        shot("08-protokoll-transkript") { MeetingScreen(meetingId = SampleData.MAIN, onBack = {}, onOpenRecording = {}, initialTab = "transcript") }
    }

    @Test fun i_meetingBusy() {
        SampleData.fill()
        shot("09-verarbeitung") { MeetingScreen(meetingId = SampleData.BUSY, onBack = {}, onOpenRecording = {}) }
    }

    @Test fun j_settings() {
        SampleData.fill()
        shot("10-einstellungen") { SettingsScreen(onBack = {}) }
    }

    @Test fun k_ask() {
        SampleData.fill()
        shot("11-fragen") { AskScreen(onBack = {}, onOpenHit = { _, _ -> }) }
    }

    @Test fun l_meetingMore() {
        if (device.name.startsWith("7")) return
        SampleData.fill()
        shotAfter("12-menue-mehr", { compose.onNodeWithContentDescription("Mehr").performClick() }) {
            MeetingScreen(meetingId = SampleData.MAIN, onBack = {}, onOpenRecording = {}, initialTab = "summary")
        }
    }

    @Test fun m_meetingShare() {
        if (device.name.startsWith("7")) return
        SampleData.fill()
        shotAfter("13-teilen", { compose.onNodeWithContentDescription("Teilen").performClick() }) {
            MeetingScreen(meetingId = SampleData.MAIN, onBack = {}, onOpenRecording = {}, initialTab = "summary")
        }
    }

    @Test fun o_team() {
        SampleData.clear()
        shot("15-team-leer") { de.protokollki.ui.screens.TeamScreen(onBack = {}) }
    }

    @Test fun p_settingsServer() {
        SampleData.fill()
        shotAfter("16-einstellungen-hausserver", { compose.onNode(hasTestTag("settingsSection_server")).performClick() }) {
            SettingsScreen(onBack = {})
        }
    }

    @Test fun n_settingsSection() {
        SampleData.fill()
        shotAfter("14-einstellungen-aufnahme", { compose.onNode(hasTestTag("settingsSection_aufnahme")).performClick() }) {
            SettingsScreen(onBack = {})
        }
    }

    private fun sampleFolders() {
        val store = de.protokollki.data.FolderStore
        if (store.folders.value.isEmpty()) {
            store.create("Mitarbeitervertretung", de.protokollki.data.Folder.TYPE_GREMIUM)
            store.create("Frau Beispiel", de.protokollki.data.Folder.TYPE_KLIENT)
        }
    }

    /** Fund David 13.12.: Ordnerwahl der Notiz und „Neuer Ordner“ (Ordnerarten, „Gremium“ war gequetscht). */
    @Test fun q_noteFolderPicker() {
        SampleData.fill(); sampleFolders()
        shotAfter("17-notiz-ordnerwahl", { }) { NoteFolderPicker(onStart = {}, onDismiss = {}) }
    }

    @Test fun r_newFolder() {
        SampleData.fill(); sampleFolders()
        shotAfter("18-neuer-ordner", { }) {
            de.protokollki.ui.screens.FolderEditDialog(title = "Neuer Ordner", onDismiss = {}, onSave = { _, _ -> })
        }
    }

    @Test fun s_settingsBackup() {
        SampleData.fill()
        // K15 (Fable 20.12.): bei 200 % Schrift lag der Eintrag unter dem Bildschirm, das Bild zeigte die Übersicht
        shotAfter("19-einstellungen-sichern", {
            compose.onNode(hasTestTag("settingsSection_sichern")).performScrollTo().performClick()
        }) {
            SettingsScreen(onBack = {})
        }
    }
}
