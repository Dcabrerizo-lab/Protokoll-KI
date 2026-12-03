package de.protokollki.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.protokollki.data.Freigabe
import de.protokollki.data.History
import de.protokollki.data.HistoryEntry
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf

/*
 * Versionsverlauf (Logik: data/History.kt): Stände mit Zeit, Art und Autor, Vergleich mit dem
 * aktuellen Stand (Unterschiede farbig) und Wiederherstellen.
 */

/** Art eines Eintrags in Worten. */
fun historyActionLabel(action: String): String = when (action) {
    "erstellt" -> tr("Protokoll erstellt")
    "neu_erstellt" -> tr("Protokoll neu erstellt")
    "bearbeitet" -> tr("Von Hand bearbeitet")
    "wiederhergestellt" -> tr("Älteren Stand wiederhergestellt")
    "ausgangsstand" -> tr("Bisheriger Stand")
    "fassung" -> tr("Weitere Fassung erstellt")
    "zur_freigabe" -> tr("Zur Freigabe vorgelegt")
    "unterschrieben" -> tr("Unterschrieben")
    "freigegeben" -> tr("Freigegeben")
    "freigabe_zurueckgenommen" -> tr("Freigabe zurückgenommen")
    "zurueck_entwurf" -> tr("Zurück in den Entwurf")
    "geändert" -> tr("Nach Freigabe geändert")   // vom PC
    else -> action
}

@Composable
fun HistoryDialog(m: Meeting, onDismiss: () -> Unit) {
    var selected by remember { mutableStateOf<HistoryEntry?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val sel = selected
            if (sel == null) HistoryList(m, onDismiss, onSelect = { selected = it })
            else HistoryCompare(m, sel, onBack = { selected = null }, onRestored = { selected = null })
        }
    }
}

@Composable
private fun HistoryList(m: Meeting, onDismiss: () -> Unit, onSelect: (HistoryEntry) -> Unit) {
    val entries = m.history.reversed()
    val current = remember(m) { Freigabe.contentHash(m) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = tr("Schließen")) }
            Text(tr("Verlauf"), style = MaterialTheme.typography.titleLarge)
        }
        if (entries.isEmpty()) {
            Text(
                tr("Noch keine Stände. Jede Änderung am Protokoll (Erstellen, Bearbeiten, Freigabe) wird hier festgehalten."),
                modifier = Modifier.padding(20.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("historyList"),
        ) {
            items(entries) { e ->
                val canOpen = e.snapshot.isNotEmpty()
                Card(
                    onClick = { if (canOpen) onSelect(e) },
                    enabled = canOpen,
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(historyActionLabel(e.action), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            if (e.contentHash == current && History.CONTENT_ACTIONS.contains(e.action)) {
                                Text(tr("aktuell"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text("${formatStamp(e.at)} · ${e.by}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (e.note.isNotBlank()) Text(tr(e.note), style = MaterialTheme.typography.bodySmall)
                        Text("SHA-256 ${Freigabe.shortHash(e.contentHash)}", style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                Text(trf("Höchstens {0} Stände; ältere Stände ohne Vergleich (Speicher sparen).", History.MAX_ENTRIES),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun HistoryCompare(m: Meeting, e: HistoryEntry, onBack: () -> Unit, onRestored: () -> Unit) {
    val then = remember(e, m) { History.stateOf(m, e) }
    val diff = remember(then, m) { then?.let { History.diff(History.lines(it), History.lines(m)) } ?: emptyList() }
    val (added, removed) = History.stats(diff)
    var confirm by remember { mutableStateOf(false) }
    val same = then != null && Freigabe.contentHash(then) == Freigabe.contentHash(m)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Zurück")) }
            Column(Modifier.weight(1f)) {
                Text(historyActionLabel(e.action), style = MaterialTheme.typography.titleMedium)
                Text("${formatStamp(e.at)} · ${e.by}", style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(
            if (same) tr("Gleicher Inhalt wie der aktuelle Stand.")
            else trf("Vergleich mit dem aktuellen Stand: {0} Zeilen neu, {1} Zeilen entfallen", added, removed),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).testTag("diffSummary"),
        )
        Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Legend(tr("damals"), REMOVED_BG)
            Legend(tr("jetzt"), ADDED_BG)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            itemsIndexed(diff) { _, d ->
                val (bg, prefix) = when (d.change) {
                    History.Change.ADDED -> ADDED_BG to "+ "
                    History.Change.REMOVED -> REMOVED_BG to "− "
                    History.Change.SAME -> Color.Transparent to "  "
                }
                Text(
                    prefix + d.text,
                    style = MaterialTheme.typography.bodySmall,
                    textDecoration = if (d.change == History.Change.REMOVED) TextDecoration.LineThrough else null,
                    color = if (d.change == History.Change.SAME) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF111827),
                    modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Column(Modifier.padding(16.dp)) {
            if (m.isLocked) {
                Text(tr("Freigegeben: Wiederherstellen erst nach „Freigabe zurücknehmen“."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
            }
            FilledTonalButton(
                onClick = { confirm = true },
                enabled = then != null && !same && !m.isLocked && !m.isBusy,
                modifier = Modifier.fillMaxWidth().testTag("restoreButton"),
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Diesen Stand wiederherstellen"))
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("Stand wiederherstellen?")) },
            text = { Text(tr("Protokoll und Aufgaben werden auf diesen Stand zurückgesetzt. Der jetzige Stand bleibt im Verlauf erhalten.")) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    MeetingRepository.update(m.id, action = "wiederhergestellt", note = trf("Stand vom {0}", formatStamp(e.at))) {
                        History.restore(it, e)
                    }
                    onRestored()
                }) { Text(tr("Wiederherstellen")) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("Abbrechen")) } },
        )
    }
}

private val ADDED_BG = Color(0xFFD1FAE5)
private val REMOVED_BG = Color(0xFFFEE2E2)

@Composable
private fun Legend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(14.dp).height(14.dp).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}
