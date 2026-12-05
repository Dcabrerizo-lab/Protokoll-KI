package de.protokollki.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.AppSettings
import de.protokollki.data.CustomTemplate
import de.protokollki.data.TemplatePacks
import de.protokollki.data.TemplateStore
import de.protokollki.export.Exporter
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import java.io.File

/** Übernimmt Vorlagen in die eigenen Vorlagen; Rückmeldung als kurzer Hinweis. */
internal fun addTemplates(context: android.content.Context, list: List<CustomTemplate>) {
    val m = TemplatePacks.merge(TemplateStore.templates.value, list)
    m.added.forEach { TemplateStore.save(it) }
    val msg = when {
        m.added.isEmpty() -> tr("Alle Vorlagen sind schon vorhanden.")
        m.added.size == 1 -> trf("Vorlage „{0}“ hinzugefügt.", m.added[0].name)
        else -> trf("{0} Vorlagen hinzugefügt.", m.added.size)
    }
    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}

/**
 * Vorlagenpakete: eingebaute Branchenpakete (Pflegevisite, Fallkonferenz § 8a SGB VIII, Mandantengespräch …) übernehmen,
 * Vorlagen aus einer Datei (.json, auch vom PC oder einer anderen Einrichtung) importieren und die eigenen Vorlagen als
 * Datei weitergeben. Übernommene Vorlagen sind eigene, änderbare Vorlagen. Verteilen an alle Geräte: über den Hausserver.
 */
@Composable
fun TemplatePacksDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val stored by TemplateStore.templates.collectAsStateWithLifecycle()
    val branche = AppSettings.state.collectAsStateWithLifecycle().value.branche
    val packs = remember(branche) {
        val text = runCatching { context.assets.open(TemplatePacks.ASSET).bufferedReader().use { it.readText() } }.getOrDefault("")
        TemplatePacks.ordered(TemplatePacks.parse(text), branche)
    }
    val known = stored.map { it.id }.toSet()
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val text = context.contentResolver.openInputStream(uri)?.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    require(out.size() <= 2_000_000) { "Die Datei ist zu groß." }
                }
                out.toString(Charsets.UTF_8.name())
            } ?: throw IllegalArgumentException("Die Datei konnte nicht gelesen werden.")
            addTemplates(context, TemplatePacks.fromFile(text))
        } catch (e: Exception) {
            Toast.makeText(context, tr(e.message ?: "Die Datei konnte nicht gelesen werden."), Toast.LENGTH_LONG).show()
        }
    }
    val own = stored.filterNot { it.isOrg }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("templatePacksDialog"),
        title = { Text(tr("Vorlagenpakete")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    tr("Fertige Vorlagen je Arbeitsfeld. Übernommene Vorlagen erscheinen unter „Eigene Vorlagen“ und lassen sich anpassen. Für alle Geräte der Einrichtung: Paket auf dem Hausserver importieren."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                packs.forEach { p ->
                    val all = p.templates.all { it.id in known }
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(p.branche?.let { tr(it.label) } ?: p.name, style = MaterialTheme.typography.titleSmall)
                            Text(p.templates.joinToString(", ") { it.name }, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Spacer(Modifier.weight(1f))
                                if (all) {
                                    Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr("Übernommen"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                } else {
                                    TextButton(onClick = { addTemplates(context, p.templates) }, modifier = Modifier.testTag("pack_${p.id}")) {
                                        Text(tr("Hinzufügen"))
                                    }
                                }
                            }
                        }
                    }
                }
                FilledTonalButton(
                    onClick = { runCatching { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) } },
                    modifier = Modifier.fillMaxWidth().testTag("packImport"),
                ) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Aus Datei importieren (.json)"))
                }
                if (own.isNotEmpty()) {
                    OutlinedButton(onClick = {
                        try {
                            val name = AppSettings.state.value.organization.ifBlank { tr("Eigene Vorlagen") }
                            val f = File(Exporter.exportDir(context), "Vorlagen.json")
                            f.writeText(TemplatePacks.toFile(name, own), Charsets.UTF_8)
                            Exporter.shareFile(context, f, "application/json", tr("Vorlagen"), tr("Teilen"))
                        } catch (e: Exception) {
                            Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
                        }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.IosShare, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(trf("Eigene Vorlagen als Datei teilen ({0})", own.size))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}
