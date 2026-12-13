package de.protokollki.ui

import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import de.protokollki.audio.importAudio
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.engine.ModelManager
import de.protokollki.importdoc.ProtocolImporter
import de.protokollki.service.ProcessingService
import de.protokollki.ui.components.applyTemplate
import de.protokollki.ui.screens.AskScreen
import de.protokollki.ui.screens.HomeScreen
import de.protokollki.ui.screens.LegalDoc
import de.protokollki.ui.screens.LegalScreen
import de.protokollki.ui.screens.MeetingScreen
import de.protokollki.ui.screens.OnboardingScreen
import de.protokollki.ui.screens.RecordingScreen
import de.protokollki.ui.screens.SettingsScreen
import de.protokollki.ui.screens.VoiceProfilesScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val RECORDING = "recording"
    const val SETTINGS = "settings"
    const val VOICES = "voices"
    const val TEMPLATES = "templates"
    const val ASK = "ask"
    const val TEAM = "team"
    const val LEGAL = "legal/{doc}"
    const val FOLDERS = "folders"
    const val FOLDER = "folder/{id}"
    fun folder(id: String) = "folder/$id"
    /** Sprachnotiz; [folder] = Ordner-Id ("" = ohne Ordner). */
    const val NOTE = "note?folder={folder}"
    fun note(folder: String) = "note?folder=$folder"
    fun legal(doc: String) = "legal/$doc"
    const val MEETING = "meeting/{id}?tab={tab}&seg={seg}"
    /**
     * [tab]: optional „tasks“, „transcript“ oder „summary“ – öffnet direkt diesen Reiter.
     * [seg]: optional Index eines Redebeitrags – öffnet das Transkript an dieser Stelle und spielt ab.
     */
    fun meeting(id: String, tab: String? = null, seg: Int = -1): String {
        val params = buildList {
            if (tab != null) add("tab=$tab")
            if (seg >= 0) add("seg=$seg")
        }
        return if (params.isEmpty()) "meeting/$id" else "meeting/$id?" + params.joinToString("&")
    }
}

fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** Öffnet die App-Info in den Systemeinstellungen (z. B. nach verweigerter Berechtigung). */
fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

@Composable
fun AppNavigation(
    sharedUri: Uri?,
    onSharedUriHandled: () -> Unit,
) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val startDestination = remember {
        // M1 (Laienprüfung 13.12.): Einführung nur einmal. Fehlen die Modelle noch (Download läuft oder „Später einrichten“),
        // öffnet die App die Startseite mit Download-Hinweis statt wieder alle Einführungsseiten.
        if (!AppSettings.state.value.onboardingDone) {
            Routes.ONBOARDING
        } else {
            Routes.HOME
        }
    }

    // Einführung nie unter der Startseite liegen lassen: Ist sie erledigt und sind die Modelle da
    // (z. B. nach einem Test-Start per Intent oder nach Prozessende mit wiederhergestelltem Verlauf),
    // führt „Zurück“ bzw. der Neustart sonst wieder auf die Einführung statt zur Startseite.
    val onboardingDone = AppSettings.state.collectAsState().value.onboardingDone
    val modelsInstalled = ModelManager.state.collectAsState().value.installed
    val currentRoute = nav.currentBackStackEntryAsState().value?.destination?.route
    LaunchedEffect(currentRoute, onboardingDone, modelsInstalled) {
        if (currentRoute == Routes.ONBOARDING && onboardingDone && modelsInstalled) {
            nav.navigate(Routes.HOME) {
                popUpTo(nav.graph.id) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    // Doppelter Import: dieselbe Datei wurde schon einmal importiert → nachfragen
    var duplicateAsk by remember { mutableStateOf<Triple<Uri, Boolean, de.protokollki.data.Meeting>?>(null) }

    val importFileFull: (Uri, Boolean, Boolean) -> Unit = importFile@{ uri, asCall, force ->
        if (importing) return@importFile
        importing = true
        scope.launch {
            try {
                // Austauschdatei vom PC-Programm (fertiges Protokoll oder Aufnahme vom PC)
                if (de.protokollki.transfer.PcTransfer.isPackage(context, uri)) {
                    val meeting = de.protokollki.transfer.PcTransfer.import(context, uri)
                    nav.navigate(Routes.meeting(meeting.id)) { launchSingleTop = true }
                    return@launch
                }
                val isDoc = runCatching { ProtocolImporter.isDocument(context, uri) }.getOrDefault(false)
                val defaultTemplate = AppSettings.state.value.defaultChoice
                if (isDoc) {
                    // Altes Protokoll (PDF/Word/Text): Text übernehmen, KI erstellt Zusammenfassung + Aufgaben
                    val meeting = ProtocolImporter.import(context, uri, startProcessing = false)
                    runCatching { applyTemplate(context, meeting.id, defaultTemplate, chosen = false) }
                    if (ModelManager.state.value.installed) ProcessingService.regenerate(context, meeting.id)
                    // Löschfrist aktiv: sagen, dass sie ab heute zählt (nicht ab dem alten Sitzungsdatum)
                    val days = AppSettings.state.value.meetingRetentionDays
                    if (days > 0) android.widget.Toast.makeText(context, trf("Löschfrist aktiv: Dieses importierte Protokoll wird {0} Tage nach dem Import automatisch gelöscht. Behalten: in der Besprechung „Nicht automatisch löschen“ wählen.", days), android.widget.Toast.LENGTH_LONG).show()
                    nav.navigate(Routes.meeting(meeting.id)) { launchSingleTop = true }
                    return@launch
                }
                val key = de.protokollki.audio.sourceFingerprint(context, uri)
                val dup = de.protokollki.audio.duplicateToAsk(key, force || de.protokollki.DebugHooks.consumeAllowDuplicate())
                if (dup != null) {
                    duplicateAsk = Triple(uri, asCall, dup)
                    return@launch
                }
                val meeting = withContext(Dispatchers.Default) { importAudio(context, uri, key) }
                // Anrufaufnahme (ausdrücklich gewählt oder am Dateinamen erkannt): zwei Sprecher, Vorlage Telefonat
                val call = asCall || de.protokollki.audio.CallRecording.looksLikeCall(meeting.title)
                if (call) {
                    MeetingRepository.update(meeting.id) { it.copy(phoneCall = true, expectedSpeakers = 2) }
                    runCatching { applyTemplate(context, meeting.id, de.protokollki.data.TemplateChoice(
                        de.protokollki.data.ProtocolTemplate.TELEFONAT), chosen = asCall) }
                } else {
                    // Standardvorlage auch für importierte Dateien
                    runCatching { applyTemplate(context, meeting.id, defaultTemplate, chosen = false) }
                }
                de.protokollki.DebugHooks.consumeAgenda()?.let { agenda ->
                    MeetingRepository.update(meeting.id) { it.copy(agenda = agenda) }
                }
                if (AppSettings.state.value.autoProcess && ModelManager.state.value.installed) {
                    ProcessingService.process(context, meeting.id)
                }
                nav.navigate(Routes.meeting(meeting.id)) { launchSingleTop = true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                importError = e.message ?: tr("Die Datei konnte nicht gelesen werden.")
            } catch (e: OutOfMemoryError) {
                // sehr große Datei (z. B. eingescanntes PDF): Meldung statt Absturz der App
                importError = tr("Die Datei konnte nicht gelesen werden.")
            } finally {
                importing = false
            }
        }
    }

    val importFileAs: (Uri, Boolean) -> Unit = { u, c -> importFileFull(u, c, false) }
    val importFile: (Uri) -> Unit = { importFileAs(it, false) }

    LaunchedEffect(sharedUri) {
        val uri = sharedUri ?: return@LaunchedEffect
        onSharedUriHandled()
        importFile(uri)
    }

    // Schnellstart: App-Shortcut, Schnelleinstellungs-Kachel, Widget, Erinnerung
    QuickStartEffect(nav, currentRoute, importFile)

    // Team-Einladung oder Mitteilung des Team-Postfachs geöffnet
    val teamOpen by de.protokollki.team.TeamRepository.openRequest.collectAsStateWithLifecycle()
    LaunchedEffect(teamOpen) {
        if (teamOpen != null && currentRoute != Routes.ONBOARDING) {
            nav.navigate(Routes.TEAM) { launchSingleTop = true }
        }
    }

    NavHost(
        navController = nav,
        startDestination = startDestination,
        enterTransition = { slideInHorizontally(initialOffsetX = { it / 6 }) + fadeIn() },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { it / 6 }) + fadeOut() },
    ) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(
                onFinished = {
                    nav.navigate(Routes.HOME) {
                        popUpTo(nav.graph.id) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable(Routes.HOME) {
            HomeScreen(
                onOpenMeeting = { id -> nav.navigate(Routes.meeting(id)) { launchSingleTop = true } },
                onOpenTask = { id -> nav.navigate(Routes.meeting(id, "tasks")) { launchSingleTop = true } },
                onStartRecording = { nav.navigate(Routes.RECORDING) { launchSingleTop = true } },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                onImport = importFile,
                onImportCall = { importFileAs(it, true) },
                onOpenAsk = { nav.navigate(Routes.ASK) { launchSingleTop = true } },
                onStartNote = { folder -> nav.navigate(Routes.note(folder)) { launchSingleTop = true } },
                onOpenFolders = { nav.navigate(Routes.FOLDERS) { launchSingleTop = true } },
                onOpenTeam = { nav.navigate(Routes.TEAM) { launchSingleTop = true } },
            )
        }
        composable(Routes.FOLDERS) {
            de.protokollki.ui.screens.FoldersScreen(
                onBack = { nav.popBackStack() },
                onOpenFolder = { id -> nav.navigate(Routes.folder(id)) { launchSingleTop = true } },
            )
        }
        composable(Routes.FOLDER, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            de.protokollki.ui.screens.FolderDetailScreen(
                folderId = entry.arguments?.getString("id").orEmpty(),
                onBack = { nav.popBackStack() },
                onOpenMeeting = { id -> nav.navigate(Routes.meeting(id)) { launchSingleTop = true } },
                onStartNote = { folder -> nav.navigate(Routes.note(folder)) { launchSingleTop = true } },
            )
        }
        composable(Routes.NOTE, arguments = listOf(navArgument("folder") {
            type = NavType.StringType
            defaultValue = ""
        })) { entry ->
            de.protokollki.ui.screens.NoteScreen(
                folderId = entry.arguments?.getString("folder").orEmpty(),
                onOpenMeeting = { id -> nav.navigate(Routes.meeting(id)) { popUpTo(Routes.NOTE) { inclusive = true } } },
                onOpenFolder = { id ->
                    nav.navigate(Routes.folder(id)) {
                        popUpTo(Routes.NOTE) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onClose = { nav.popBackStack() },
            )
        }
        composable(Routes.ASK) {
            AskScreen(
                onBack = { nav.popBackStack() },
                onOpenHit = { id, seg ->
                    if (seg >= 0) nav.navigate(Routes.meeting(id, "transcript", seg))
                    else nav.navigate(Routes.meeting(id, "summary"))
                },
            )
        }
        composable(Routes.RECORDING) {
            RecordingScreen(
                onFinished = { id ->
                    nav.navigate(Routes.meeting(id)) {
                        popUpTo(Routes.RECORDING) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onBack = { nav.popBackStack() },
            )
        }
        composable(
            route = Routes.MEETING,
            arguments = listOf(
                navArgument("id") { type = NavType.StringType },
                navArgument("tab") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("seg") {
                    type = NavType.IntType
                    defaultValue = -1
                },
            ),
        ) { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            val tab = entry.arguments?.getString("tab")
            val seg = entry.arguments?.getInt("seg", -1) ?: -1
            MeetingScreen(
                meetingId = id,
                initialTab = tab,
                initialSegment = seg,
                onBack = { nav.popBackStack() },
                // Sprung zu einer anderen (früheren) Besprechung: Zurück führt hierher zurück
                onOpenMeeting = { other -> if (other != id) nav.navigate(Routes.meeting(other, "tasks")) },
                onOpenRecording = { nav.navigate(Routes.RECORDING) { launchSingleTop = true } },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) { launchSingleTop = true } },
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { nav.popBackStack() },
                onOpenVoices = { nav.navigate(Routes.VOICES) { launchSingleTop = true } },
                onOpenTemplates = { nav.navigate(Routes.TEMPLATES) { launchSingleTop = true } },
                onOpenLegal = { doc -> nav.navigate(Routes.legal(doc.id)) { launchSingleTop = true } },
                onOpenTeam = { nav.navigate(Routes.TEAM) { launchSingleTop = true } },
            )
        }
        composable(Routes.TEAM) {
            val req = de.protokollki.team.TeamRepository.openRequest.value
            de.protokollki.ui.screens.TeamScreen(onBack = { nav.popBackStack() }, initialTeam = req?.first, initialInbox = req?.second == true)
        }
        composable(
            route = Routes.LEGAL,
            arguments = listOf(navArgument("doc") { type = NavType.StringType }),
        ) { entry ->
            LegalScreen(
                doc = LegalDoc.of(entry.arguments?.getString("doc")),
                onBack = { nav.popBackStack() },
            )
        }
        composable(Routes.VOICES) {
            VoiceProfilesScreen(onBack = { nav.popBackStack() })
        }
        composable(Routes.TEMPLATES) {
            de.protokollki.ui.screens.TemplatesScreen(onBack = { nav.popBackStack() })
        }
    }

    if (importing) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(40.dp))
                    Text(tr("Datei wird importiert …"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr("Die Datei wird für die Offline-Verarbeitung vorbereitet."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    duplicateAsk?.let { (uri, asCall, dup) ->
        AlertDialog(
            onDismissRequest = { duplicateAsk = null },
            title = { Text(tr("Schon vorhanden – trotzdem importieren?")) },
            text = { Text(trf("Diese Datei wurde bereits als „{0}“ importiert.", dup.title)) },
            confirmButton = {
                TextButton(onClick = { duplicateAsk = null; importFileFull(uri, asCall, true) }) {
                    Text(tr("Trotzdem importieren"))
                }
            },
            dismissButton = {
                androidx.compose.foundation.layout.FlowRow {
                    TextButton(onClick = { duplicateAsk = null }) { Text(tr("Abbrechen")) }
                    TextButton(onClick = {
                        duplicateAsk = null
                        nav.navigate(Routes.meeting(dup.id)) { launchSingleTop = true }
                    }) { Text(tr("Vorhandene öffnen")) }
                }
            },
        )
    }

    importError?.let { msg ->
        AlertDialog(
            onDismissRequest = { importError = null },
            icon = { Icon(Icons.Filled.ErrorOutline, contentDescription = null) },
            title = { Text(tr("Import fehlgeschlagen")) },
            text = { Text(tr(msg)) },
            confirmButton = { TextButton(onClick = { importError = null }) { Text("OK") } },
        )
    }
}
