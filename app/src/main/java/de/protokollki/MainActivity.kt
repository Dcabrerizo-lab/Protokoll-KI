package de.protokollki

import de.protokollki.i18n.tr
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import de.protokollki.data.AppSettings
import de.protokollki.privacy.AppLock
import de.protokollki.privacy.Retention
import de.protokollki.ui.AppNavigation
import de.protokollki.ui.components.CrashDialog
import de.protokollki.ui.components.LockOverlay
import de.protokollki.ui.theme.ProtokollTheme
import kotlinx.coroutines.delay

/**
 * Einziger Einstieg der App. Berechtigungen werden dort angefragt, wo sie gebraucht werden:
 * Mikrofon (+ Benachrichtigungen ab Android 13) beim ersten Tippen auf „Aufnehmen“,
 * Benachrichtigungen außerdem vor dem Modell-Download im Onboarding.
 *
 * Datenschutz: FLAG_SECURE folgt der Einstellung „Screenshots blockieren“; die App-Sperre legt
 * eine vollflächige Sperre über alle Inhalte, solange [AppLock.locked] gilt.
 */
class MainActivity : ComponentActivity() {

    /** Per „Teilen“ empfangene Audio-/Videodatei, die importiert werden soll. */
    private val sharedUri = mutableStateOf<Uri?>(null)

    /** Bericht vom letzten Absturz, falls einer vorliegt. */
    private val crashReport = mutableStateOf<String?>(null)

    /** Letzte Fehlermeldung beim Entsperren (wird auf der Sperre angezeigt). */
    private val unlockError = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        applySecureFlag(AppSettings.state.value.let { it.blockScreenshots || it.appLock })
        // Von Android beendete Verarbeitung einmal von selbst am Zwischenstand fortsetzen (V1). Auch wenn Android
        // die Ansicht nach dem Beenden aus dem gespeicherten Zustand wiederherstellt (savedInstanceState != null);
        // jede Unterbrechung wird nur einmal geliefert (MeetingRepository.takeInterrupted).
        runCatching { de.protokollki.service.AutoResume.run(applicationContext) }
        if (savedInstanceState == null) {
            handleIntent(intent)
            // Löschfristen anwenden (abseits des Main-Threads)
            val app = applicationContext
            Thread({
                runCatching { Retention.apply(app) }
                // zum Teilen erzeugte Kopien bleiben höchstens einen Tag liegen
                runCatching { de.protokollki.export.Exporter.clearExports(app, 24L * 60 * 60 * 1000) }
            }, "retention").apply {
                isDaemon = true
                start()
            }
            // Fehlt der vorberechnete Prompt-Anfang (neue App-Version, Cache geleert), ihn bald nachholen, solange
            // die App offen ist. Nicht in Test-Builds: dort soll kein Hintergrundauftrag die Abläufe stören.
            val testBuild = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            if (!testBuild) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                    de.protokollki.engine.LlmPrewarm.maybeStart(app)
            }, 15_000L)
        }
        // Bericht vom letzten Absturz (nur lokal gespeichert); in Test-Builds nicht anzeigen,
        // damit automatische Oberflächentests nicht an einem Dialog hängen bleiben.
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (savedInstanceState == null && !debuggable) {
            crashReport.value = runCatching { CrashReporter.takePending(this) }.getOrNull()
        }
        setContent {
            val settings by AppSettings.state.collectAsState()
            val locked by AppLock.locked.collectAsState()
            // App-Sperre: sonst zeigt die Übersicht der letzten Apps das Protokoll trotz Sperre
            LaunchedEffect(settings.blockScreenshots, settings.appLock) { applySecureFlag(settings.blockScreenshots || settings.appLock) }

            val lockAvailable = remember(settings.appLock, locked) {
                runCatching { AppLock.isAvailable(this@MainActivity) }.getOrDefault(false)
            }
            val showLock = settings.appLock && locked && lockAvailable

            ProtokollTheme {
                Box(Modifier.fillMaxSize()) {
                    AppNavigation(
                        sharedUri = sharedUri.value,
                        onSharedUriHandled = { sharedUri.value = null },
                    )
                    if (showLock) {
                        // Zurück verlässt die App, statt an der Sperre vorbei zu navigieren
                        BackHandler { moveTaskToBack(true) }
                        LaunchedEffect(Unit) {
                            unlockError.value = null
                            delay(350)
                            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) unlock()
                        }
                        LockOverlay(onUnlock = { unlock() }, error = unlockError.value)
                        // Offene Blätter und Dialoge (z. B. „Bearbeiten“) sind eigene Fenster über der App: die Sperre
                        // deshalb zusätzlich als eigenes, später geöffnetes Vollbild-Fenster darüberlegen
                        // (Abschlussprüfung 12.12., P2026-12-18). Zurück verlässt die App.
                        Dialog(
                            onDismissRequest = { moveTaskToBack(true) },
                            properties = DialogProperties(
                                dismissOnClickOutside = false,
                                usePlatformDefaultWidth = false,
                                decorFitsSystemWindows = false,
                            ),
                        ) {
                            LockOverlay(onUnlock = { unlock() }, error = unlockError.value)
                        }
                    }
                    crashReport.value?.takeIf { !showLock }?.let { report ->
                        CrashDialog(
                            onSend = {
                                crashReport.value = null
                                CrashReporter.share(this@MainActivity, report)
                            },
                            onDismiss = { crashReport.value = null },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching { AppLock.onAppForegrounded() }
        // Löschfristen auch bei langer Laufzeit prüfen (höchstens stündlich, wie am PC)
        val app = applicationContext
        Thread({ runCatching { Retention.applyIfDue(app) } }, "retention-due").apply { isDaemon = true; start() }
    }

    override fun onStop() {
        super.onStop()
        runCatching { AppLock.onAppBackgrounded() }
    }

    private fun unlock() {
        unlockError.value = null
        runCatching {
            AppLock.authenticate(
                this,
                { runOnUiThread { unlockError.value = null } },
                { msg -> runOnUiThread { unlockError.value = msg } },
            )
        }.onFailure { e ->
            unlockError.value = e.message ?: tr("Entsperren nicht möglich.")
        }
    }

    private fun applySecureFlag(block: Boolean) {
        if (block) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        // Schnellstart (App-Shortcut, Kachel, Widget, Erinnerung): Navigation führt ihn aus
        if (de.protokollki.quick.QuickStart.handle(intent)) return
        // Nur in Test-Builds (debuggable): automatischer Ende-zu-Ende-Test im Emulator
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // Härtetest im Emulator (scripts/e2e/stress.sh): Aufnahme per adb starten/beenden
        if (debuggable && intent.action == "de.protokollki.DEBUG_RECORD") {
            intent.getStringExtra("model_set")?.let { de.protokollki.engine.ModelManager.selectSet(it) }
            de.protokollki.data.AppSettings.update {
                it.copy(onboardingDone = true, autoProcess = intent.getBooleanExtra("auto_process", false),
                    liveTranscript = intent.getBooleanExtra("live", it.liveTranscript),
                    liveSpeakers = intent.getBooleanExtra("live_speakers", it.liveSpeakers),
                    autoTemplate = intent.getBooleanExtra("auto_template", false),
                    branche = intent.getStringExtra("branche")?.let { b -> de.protokollki.data.Branche.of(b) } ?: it.branche)
            }
            when (intent.getStringExtra("cmd")) {
                "start" -> {
                    // Optional: Datei statt Mikrofon einspielen (Live-Mitschrift im Emulator testen)
                    de.protokollki.audio.Recorder.testSource = intent.getStringExtra("source")?.let { java.io.File(it) }
                    de.protokollki.audio.Recorder.testSpeed = intent.getFloatExtra("speed", 1f)
                    // Optional: als Sprachnotiz in den Ordner „note“ (scripts/e2e/notiz.sh; "" = ohne Ordner)
                    intent.getStringExtra("note")?.let { name ->
                        de.protokollki.audio.Recorder.requestNote = if (name.isBlank()) "" else
                            (de.protokollki.data.FolderStore.folders.value.firstOrNull { f -> f.name == name }
                                ?: de.protokollki.data.FolderStore.create(name, intent.getStringExtra("folder_type") ?: "klient")).id
                    }
                    de.protokollki.audio.Recorder.start(this)
                }
                "stop" -> de.protokollki.audio.Recorder.stop(this)
                // Vorhandene Besprechung verarbeiten (z. B. nach Abschuss während der Aufnahme)
                "process" -> intent.getStringExtra("id")?.let { de.protokollki.service.ProcessingService.process(this, it) }
                // Knopf „Kurzfassung in <Sprache> erstellen“ (mit dem kompakten Paket entsteht sie nicht automatisch)
                "guest" -> intent.getStringExtra("id")?.let { id ->
                    de.protokollki.service.VersionJobs.start(this, id, listOf(de.protokollki.engine.Versions.Request(
                        de.protokollki.engine.GuestSummary.KIND, "", intent.getStringExtra("lang") ?: "")))
                }
            }
            return
        }
        if (debuggable && intent.action == "de.protokollki.DEBUG_IMPORT") {
            intent.getStringExtra("model_set")?.let { de.protokollki.engine.ModelManager.selectSet(it) }
            val template = de.protokollki.data.ProtocolTemplate.of(intent.getStringExtra("template"))
            de.protokollki.data.AppSettings.update {
                val vocab = intent.getStringExtra("vocabulary")
                    ?.split("|")?.map { v -> v.trim() }?.filter { v -> v.isNotEmpty() }
                // optional Branche und Unterbereiche (Fachwortschatz), z. B. branche=SOZIAL, subareas=JUGENDHILFE|MIGRATION
                val branche = intent.getStringExtra("branche")?.let { b -> de.protokollki.data.Branche.of(b) } ?: it.branche
                val subs = intent.getStringExtra("subareas")?.split("|")
                    ?.mapNotNull { u -> de.protokollki.data.Unterbereich.of(u.trim()) }?.toSet() ?: it.subareas
                it.copy(onboardingDone = true, autoProcess = intent.getBooleanExtra("auto_process", true),
                    defaultTemplate = template, defaultCustomTemplateId = null, vocabulary = vocab ?: it.vocabulary,
                    // Szenarien prüfen die angegebene Vorlage: automatische Wahl nur auf ausdrücklichen Wunsch
                    autoTemplate = intent.getBooleanExtra("auto_template", false),
                    branche = branche, subareas = subs.filter { u -> u.branche == branche }.toSet(),
                    // Besprechungssprache (de/en/auto) und Sprache der Oberfläche
                    language = intent.getStringExtra("language") ?: "de",
                    uiLanguage = intent.getStringExtra("ui_language") ?: it.uiLanguage)
            }
            // optional Zusatzpaket „Fachbegriffe genauer“ erzwingen (Emulator: Arbeitsspeicher-Grenze übergehen)
            if (intent.hasExtra("fach")) {
                val on = intent.getBooleanExtra("fach", false)
                de.protokollki.engine.ModelManager.ignoreFachRamForTests = on
                de.protokollki.data.AppSettings.update { it.copy(fachGenauer = on) }
            }
            DebugHooks.allowDuplicateImport = !intent.getBooleanExtra("check_duplicate", false)
            DebugHooks.pendingAgenda = intent.getStringExtra("agenda")
                ?.split("|")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
            intent.getStringExtra("path")?.let { sharedUri.value = Uri.fromFile(java.io.File(it)) }
            return
        }
        val type = intent.type.orEmpty()
        // .protokoll-Datei vom PC geöffnet (Dateimanager) oder geteilt
        val isPcFile = type == "application/octet-stream" || type == "application/zip"
        // Team-Einladung oder Mitteilung des Team-Postfachs
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "protokollki" &&
            intent.data?.host in setOf("team", "teaminbox")) {
            de.protokollki.team.TeamRepository.openLink(intent.data.toString())
            return
        }
        // Kopplungslink des Hausservers (QR-Code auf dessen Verwaltungsseite)
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "protokollki") {
            de.protokollki.transfer.HouseServer.pendingLink.value = intent.data.toString()
            android.widget.Toast.makeText(this, de.protokollki.i18n.tr("Hausserver erkannt: Einstellungen → Hausserver öffnen"), android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            intent.data?.let { sharedUri.value = it }
            return
        }
        if (intent.action != Intent.ACTION_SEND) return
        if (isPcFile) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { sharedUri.value = it }
            return
        }
        val isDoc = runCatching { de.protokollki.importdoc.ProtocolImporter.isDocument(type, null) }
            .getOrDefault(false)
        if (!type.startsWith("audio/") && !type.startsWith("video/") && !isDoc) return
        val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (uri != null) sharedUri.value = uri
    }
}
