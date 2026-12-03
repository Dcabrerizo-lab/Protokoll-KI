package de.protokollki.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.export.ExportFormat
import de.protokollki.export.Exporter
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Knopf „In Leichter Sprache“ im Teilen-Menü: teilt die Fassung „leichte_sprache“ (engine/Versions.kt)
 * als PDF. Fehlt sie, wird sie über [creator] wie jede weitere Fassung in Auftrag gegeben
 * ([de.protokollki.service.VersionJobs]); ohne [creator] erklärt ein Hinweis, wo man sie erstellt.
 * Kein eigener Generator.
 */
object LeichteSprache {
    const val KIND = "leichte_sprache"

    /** Erstellt die Fassung im Hintergrund; true, wenn der Auftrag angenommen wurde. */
    @Volatile var creator: ((Context, String) -> Boolean)? = { c, id ->
        de.protokollki.service.VersionJobs.start(c, id, listOf(de.protokollki.engine.Versions.Request(KIND)))
    }

    fun version(m: Meeting): MeetingVersion? = m.versions.lastOrNull { it.kind == KIND && it.text.isNotBlank() }

    fun share(context: Context, scope: CoroutineScope, m: Meeting, v: MeetingVersion) {
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { Exporter.exportVersion(context, m, v, ExportFormat.PDF) }
                Exporter.shareFile(context, file, ExportFormat.PDF.mime, file.nameWithoutExtension, tr("Teilen"))
            } catch (e: Exception) {
                Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** Hinweis, wenn es noch keine Fassung in Leichter Sprache gibt. [onCreate] null = Erstellen hier nicht möglich. */
@Composable
fun LeichteSpracheMissingDialog(onCreate: (() -> Unit)?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Noch keine Fassung in Leichter Sprache")) },
        text = {
            Text(
                if (onCreate != null) tr("Die Fassung wird auf dem Gerät erstellt (einige Minuten). Danach können Sie sie hier teilen.")
                else tr("Bitte zuerst unter „Weitere Fassungen“ die Fassung „Leichte Sprache“ erstellen. Danach können Sie sie hier teilen.")
            )
        },
        confirmButton = {
            if (onCreate != null) TextButton(onClick = onCreate) { Text(tr("Jetzt erstellen")) }
            else TextButton(onClick = onDismiss) { Text(tr("OK")) }
        },
        dismissButton = { if (onCreate != null) TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}
