package de.protokollki.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavHostController
import de.protokollki.importdoc.ProtocolImporter
import de.protokollki.quick.QuickRoute
import de.protokollki.quick.QuickStart

/** Dateitypen für „Datei importieren“ (Audio/Video, alte Protokolle, .protokoll vom PC). */
val IMPORT_MIME_TYPES: Array<String>
    get() = arrayOf("audio/*", "video/*") + ProtocolImporter.MIME_TYPES + arrayOf("application/octet-stream", "application/zip")

/**
 * Führt Schnellstarts aus ([QuickStart.pending]: App-Shortcut, Schnelleinstellungs-Kachel, Widget, Erinnerung),
 * sobald die Einrichtung erledigt ist; bis dahin bleiben sie vorgemerkt.
 */
@Composable
fun QuickStartEffect(nav: NavHostController, currentRoute: String?, onImport: (Uri) -> Unit) {
    val quick by QuickStart.pending.collectAsState()
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImport(uri)
    }
    LaunchedEffect(quick, currentRoute) {
        val q = quick ?: return@LaunchedEffect
        if (currentRoute == null || currentRoute == Routes.ONBOARDING) return@LaunchedEffect
        QuickStart.pending.value = null
        when (q) {
            QuickRoute.Record -> nav.navigate(Routes.RECORDING) { launchSingleTop = true }
            QuickRoute.Ask -> nav.navigate(Routes.ASK) { launchSingleTop = true }
            QuickRoute.Import -> runCatching { importLauncher.launch(IMPORT_MIME_TYPES) }
            QuickRoute.Tasks -> {
                QuickStart.homeTab.value = 1
                nav.navigate(Routes.HOME) {
                    popUpTo(Routes.HOME) { inclusive = false }
                    launchSingleTop = true
                }
            }
            QuickRoute.Briefing, QuickRoute.Weekly -> {
                // Startseite öffnet die Vorbereitung bzw. Wochenübersicht (AssistantUi.kt)
                de.protokollki.ui.screens.AssistantUi.request.value =
                    if (q == QuickRoute.Briefing) de.protokollki.ui.screens.AssistantUi.BRIEFING else de.protokollki.ui.screens.AssistantUi.WEEKLY
                nav.navigate(Routes.HOME) {
                    popUpTo(Routes.HOME) { inclusive = false }
                    launchSingleTop = true
                }
            }
            is QuickRoute.Meeting -> nav.navigate(Routes.meeting(q.id, "tasks")) { launchSingleTop = true }
        }
    }
}
