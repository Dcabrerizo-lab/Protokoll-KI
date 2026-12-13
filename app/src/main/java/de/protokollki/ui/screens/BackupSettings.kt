package de.protokollki.ui.screens

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.ui.components.UiScope
import kotlinx.coroutines.launch

/**
 * M5 (Laienprüfung 13.12.): Handywechsel als eigener Bereich „Sichern & Handywechsel“ mit Schritt-für-Schritt-Anleitung.
 * Vorher stand er ganz unten unter „Datenschutz & Sicherheit“ in einem langen Text.
 * Die App ist von Cloud-Sicherung und Geräteumzug ausgeschlossen (P2026-12-48), deshalb sichert sie selbst in einen Ordner.
 */
@Composable
fun BackupGroup() {
    val context = LocalContext.current
    // Fortschritt Sichern/Übernehmen (null = nichts läuft); außerhalb der Ansicht, damit Drehen keinen zweiten Lauf
    // zulässt (P2026-12-57)
    val bulk by de.protokollki.transfer.PcTransfer.bulkProgress.collectAsStateWithLifecycle()

    fun toast(text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show() }
    }

    fun runBulk(backup: Boolean, tree: android.net.Uri) {
        val app = context.applicationContext
        val progress = de.protokollki.transfer.PcTransfer.bulkProgress
        if (!progress.compareAndSet(null, tr("Bitte warten …"))) return
        UiScope.launch {
            val r = runCatching {
                if (backup) de.protokollki.transfer.PcTransfer.backupAll(app, tree) { i, n -> progress.value = trf("{0} von {1}", i, n) }
                else de.protokollki.transfer.PcTransfer.restoreAll(app, tree) { i, n -> progress.value = trf("{0} von {1}", i, n) }
            }
            progress.value = null
            val res = r.getOrNull()
            toast(when {
                res == null -> tr("Der Ordner konnte nicht gelesen oder beschrieben werden.")
                backup && res.failed == 0 -> trf("{0} Besprechungen gesichert.", res.ok)
                backup -> trf("{0} Besprechungen gesichert, {1} nicht (gerade in Arbeit oder Speicher voll).", res.ok, res.failed)
                res.ok == 0 && res.failed == 0 && res.settings -> tr("Einstellungen übernommen.")
                res.ok == 0 && res.failed == 0 -> tr("In diesem Ordner liegen keine gesicherten Besprechungen.")
                res.failed == 0 -> trf("{0} Besprechungen übernommen.", res.ok)
                else -> trf("{0} Besprechungen übernommen, {1} Dateien nicht lesbar.", res.ok, res.failed)
            })
        }
    }
    val backupTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runBulk(true, uri)
    }
    val restoreTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runBulk(false, uri)
    }

    SettingsGroup(tr("Auf dem alten Handy")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Step(1, tr("„Alles sichern“ tippen und einen Ordner wählen, z. B. auf einem USB-Stick oder einen neuen Ordner „Protokoll KI Sicherung“."))
            Step(2, tr("Den Ordner auf das neue Handy bringen: per USB-Kabel über den PC, mit dem USB-Stick oder mit der Übertragung des Handy-Herstellers."))
            Button(
                onClick = { backupTree.launch(null) },
                enabled = bulk == null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("backupAll"),
            ) {
                Icon(Icons.Filled.Backup, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(bulk ?: tr("Alles sichern"))
            }
        }
    }
    SettingsGroup(tr("Auf dem neuen Handy")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Step(3, tr("Protokoll KI installieren und die KI-Modelle einmal laden (die Sicherung enthält sie nicht, sie sind zu groß)."))
            Step(4, tr("„Sicherung übernehmen“ tippen und den kopierten Ordner wählen."))
            OutlinedButton(
                onClick = { restoreTree.launch(null) },
                enabled = bulk == null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("restoreAll"),
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Sicherung übernehmen"))
            }
        }
    }
    SettingsGroup(tr("Gut zu wissen")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // P2026-12-51: was mitkommt, was neu einzurichten ist, und dass die Sicherung unverschlüsselt ist
            Text(
                tr("Gesichert werden alle Besprechungen mit Aufnahmen und Fotos, Einstellungen, eigenes Wörterbuch, Stimmprofile, eigene Vorlagen und Ordner. Neu einrichten müssen Sie: Verbindung zum Hausserver, Teams und App-Sperre. Die Sicherung ist nicht verschlüsselt – bewahren Sie den Ordner sicher auf und löschen Sie ihn nach dem Wechsel."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("backupHint"),
            )
            Text(
                tr("Aus Datenschutzgründen sichert die App nichts in der Cloud und zieht nicht automatisch mit auf ein neues Handy um."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text("$n", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}
