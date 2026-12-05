package de.protokollki.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.SaveOptions
import de.protokollki.i18n.tr

/** Einstellung „Belege im Export“: Fußnoten mit Zeitmarke und Sprecher hinter jedem Satz (PDF, Word, Text). */
@Composable
fun EvidenceExportRow() {
    val save by SaveOptions.state.collectAsStateWithLifecycle()
    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("Belege im Export"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("Hinter jedem Satz eine Fußnote mit Zeitmarke und Sprecher der Aufnahmestelle; „[?]“ = nicht im Transkript gefunden."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = save.exportEvidence,
            onCheckedChange = { v -> SaveOptions.update { it.copy(exportEvidence = v) } },
            modifier = Modifier.testTag("exportEvidence"),
        )
    }
}
