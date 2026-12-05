package de.protokollki.ui.components

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import de.protokollki.engine.ModelState
import de.protokollki.ui.theme.WarningAmber
import de.protokollki.ui.theme.successColor

/**
 * Download-Bereich für das gewählte Modellpaket: Knopf, Fortschritt, Fehler mit Wiederholen
 * und Erfolgsmeldung. Daten kommen aus [ModelState].
 */
@Composable
fun ModelDownloadPanel(
    state: ModelState,
    freeBytes: Long,
    missingBytes: Long,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val progress by animateFloatAsState(state.progress.coerceIn(0f, 1f), label = "dl")
    // Mehrere GB über mobile Daten: erst nachfragen (Datenvolumen, Kosten)
    val wifiGuard = rememberWifiGuard(missingBytes)
    val start: () -> Unit = { wifiGuard(onStart) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            state.installed && !state.downloading -> {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = successColor().copy(alpha = 0.12f),
                    contentColor = successColor(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            tr("Modelle installiert – die App arbeitet komplett offline."),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            state.downloading -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        state.status.ifBlank { tr("Download wird vorbereitet …") },
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(progress * 100).toInt()} %",
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(10.dp),
                    strokeCap = StrokeCap.Round,
                    trackColor = cs.surfaceContainerHighest,
                )
                Text(
                    tr("Sie können die App währenddessen verlassen – der Download läuft im Hintergrund weiter."),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Download abbrechen"))
                }
            }

            else -> {
                AnimatedVisibility(visible = state.error != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cs.errorContainer,
                        contentColor = cs.onErrorContainer,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(Icons.Filled.ErrorOutline, contentDescription = null)
                            Spacer(Modifier.width(10.dp))
                            Text(state.error.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (missingBytes > 0 && freeBytes < missingBytes * 1.3) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Warning, contentDescription = null,
                            tint = WarningAmber, modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            trf("Wenig freier Speicher: {0} frei, benötigt ca. {1}.", formatGb(freeBytes), formatGb((missingBytes * 1.3).toLong())),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
                Button(
                    onClick = start,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Icon(
                        if (state.error != null) Icons.Filled.Refresh else Icons.Filled.CloudDownload,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (state.error != null) tr("Erneut versuchen")
                        else tr("Modelle herunterladen (einmalig, WLAN empfohlen)"),
                    )
                }
                if (missingBytes > 0) {
                    Text(
                        trf("Download: ca. {0} · danach nie wieder Internet nötig", formatGb(missingBytes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Kostenpflichtige Verbindung (meist mobile Daten)? Bei Fehlern: nein, damit der Download nie blockiert wird. */
internal fun isMeteredNetwork(context: android.content.Context): Boolean = runCatching {
    context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == true
}.getOrDefault(false)

/**
 * Rückfrage vor großen Downloads über mobile Daten: liefert eine Funktion, die die Aktion sofort ausführt
 * (WLAN) oder erst nach „Trotzdem laden“ (kostenpflichtige Verbindung).
 */
@Composable
fun rememberWifiGuard(bytes: Long): (() -> Unit) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    var pending by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<(() -> Unit)?>(null) }
    pending?.let { action ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(tr("Kein WLAN")) },
            text = {
                Text(trf("Sie sind nicht mit einem WLAN verbunden. Der Download (ca. {0}) verbraucht mobiles Datenvolumen und kann Kosten verursachen.", formatGb(bytes)))
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { pending = null; action() }) { Text(tr("Trotzdem laden")) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { pending = null }) { Text(tr("Später im WLAN")) } },
        )
    }
    return { action -> if (isMeteredNetwork(context)) { pending = action } else { action() } }
}
