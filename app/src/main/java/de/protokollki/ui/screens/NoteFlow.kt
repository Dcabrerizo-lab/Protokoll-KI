package de.protokollki.ui.screens

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.audio.Recorder
import de.protokollki.data.FolderStore
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.engine.LiveTranscriber
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.service.ProcessingService
import de.protokollki.ui.components.formatClock
import de.protokollki.ui.hasPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Sprachnotiz mit sofortiger Dokumentation (z. B. ambulante Pflege): Ordner wählen, einsprechen, „Fertig“ – die
 * Verarbeitung startet sofort ohne Sprechererkennung und zeigt danach den Dokumentationsvermerk der Branche
 * ([de.protokollki.engine.NoteDoc]) mit Aufgaben und Wiedervorlagen. Eigene Datei (Startseite und Aufnahme bleiben
 * unberührt); die Live-Mitschrift wird wie bei Besprechungen angezeigt und bei der Verarbeitung übernommen.
 */

/**
 * Ordnerwahl vor der Notiz: zuletzt genutzter Ordner vorausgewählt, „Ohne Ordner“ und „Neuer Ordner“ direkt hier.
 * [onStart] erhält die Ordner-Id ("" = ohne Ordner).
 */
@Composable
fun NoteFolderPicker(onStart: (String) -> Unit, onDismiss: () -> Unit) {
    val folders by FolderStore.folders.collectAsStateWithLifecycle()
    val active = remember(folders) { de.protokollki.data.Folders.sorted(folders.filter { !it.archived }) }
    var chosen by rememberSaveable { mutableStateOf(FolderStore.lastUsed()) }
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        FolderEditDialog(title = tr("Neuer Ordner"), onDismiss = { creating = false }) { name, type ->
            chosen = FolderStore.create(name, type).id
            creating = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.KeyboardVoice, contentDescription = null) },
        title = { Text(tr("Notiz einsprechen")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(tr("Ordner für die Notiz"), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                FolderChoiceRow(tr("Ohne Ordner"), null, chosen == "") { chosen = "" }
                active.forEach { f -> FolderChoiceRow(f.name, f.type, chosen == f.id) { chosen = f.id } }
                TextButton(onClick = { creating = true }, modifier = Modifier.testTag("noteNewFolder")) { Text(tr("+ Neuer Ordner")) }
            }
        },
        confirmButton = {
            Button(onClick = { onStart(chosen) }, modifier = Modifier.testTag("noteStart")) { Text(tr("Einsprechen")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

@Composable
private fun FolderChoiceRow(name: String, type: String?, selected: Boolean, onClick: () -> Unit) {
    val colors = if (selected) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.outlinedButtonColors()
    OutlinedButton(onClick = onClick, colors = colors, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Icon(if (type == null) Icons.Filled.Close else folderIcon(type), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(name, modifier = Modifier.weight(1f), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (selected) Icon(Icons.Filled.Check, contentDescription = tr("ausgewählt"), modifier = Modifier.size(18.dp))
    }
}

/**
 * Bildschirm der Sprachnotiz: Aufnahme mit Live-Mitschrift, nach „Fertig“ Verarbeitung und Vermerk.
 * [folderId]: Ordner der neuen Notiz ("" = ohne). Läuft schon eine Notiz-Aufnahme, wird sie angezeigt.
 */
@Composable
fun NoteScreen(
    folderId: String,
    onOpenMeeting: (String) -> Unit,
    onOpenFolder: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val rec by Recorder.state.collectAsStateWithLifecycle()
    val live by LiveTranscriber.state.collectAsStateWithLifecycle()
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    var noteId by rememberSaveable { mutableStateOf(rec.meetingId?.takeIf { MeetingRepository.get(it)?.isNote == true }) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val note: Meeting? = meetings.firstOrNull { it.id == noteId }
    val recording = rec.active && rec.meetingId == noteId && noteId != null

    fun start() {
        try {
            Recorder.requestNote = folderId
            val id = Recorder.start(context)
            noteId = id
            if (!Recorder.state.value.active) error = MeetingRepository.get(id)?.error ?: tr("Die Aufnahme konnte nicht gestartet werden.")
        } catch (e: Exception) {
            error = e.message ?: tr("Die Aufnahme konnte nicht gestartet werden.")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) start() else error = tr("Keine Berechtigung für das Mikrofon. Bitte den Zugriff erlauben.")
    }
    LaunchedEffect(Unit) {
        if (noteId != null) return@LaunchedEffect
        if (rec.active) { error = tr("Es läuft bereits eine Aufnahme."); return@LaunchedEffect }
        if (hasPermission(context, Manifest.permission.RECORD_AUDIO)) start() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    val discard: () -> Unit = {
        val id = noteId
        Recorder.discardRequested = true
        runCatching { Recorder.stop(context) }
        CoroutineScope(Dispatchers.Main).launch {
            var waited = 0
            while (id != null && waited < 6000 && MeetingRepository.get(id)?.status == MeetingStatus.RECORDING) { delay(100); waited += 100 }
            delay(300)
            if (id != null) runCatching { MeetingRepository.delete(id) }
            Recorder.discardRequested = false
        }
        onClose()
    }
    BackHandler { if (recording) confirmDiscard = true else onClose() }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(tr("Notiz verwerfen?")) },
            text = { Text(tr("Die Aufnahme wird gelöscht und nicht dokumentiert.")) },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; discard() }) { Text(tr("Verwerfen")) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(tr("Weiter aufnehmen")) } },
        )
    }

    val folder = FolderStore.get(note?.folderId ?: folderId)
    val dark = Color(0xFF14161A)
    Column(
        Modifier.fillMaxSize().background(if (recording) dark else MaterialTheme.colorScheme.background)
            .padding(top = 40.dp, bottom = 24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val fg = if (recording) Color.White else MaterialTheme.colorScheme.onBackground
        Text(tr("Sprachnotiz"), style = MaterialTheme.typography.titleLarge, color = fg, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Icon(Icons.Filled.Folder, contentDescription = null, tint = fg.copy(alpha = 0.7f), modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(folder?.name ?: tr("Ohne Ordner"), color = fg.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(16.dp))
        when {
            error != null -> {
                Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp))
                OutlinedButton(onClick = onClose) { Text(tr("Schließen")) }
            }
            recording || (note?.status == MeetingStatus.RECORDING) || note == null -> {
                Text(formatClock(rec.elapsedMs), style = MaterialTheme.typography.displayMedium, color = fg,
                    modifier = Modifier.testTag("noteClock"))
                Text(tr("Einfach sprechen: was beobachtet, was getan, was abgesprochen wurde."),
                    color = fg.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp))
                if (live.meetingId == noteId && (live.text.isNotEmpty() || live.running)) {
                    LiveTranscriptPanel(live)
                }
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    OutlinedButton(onClick = { confirmDiscard = true }, enabled = recording) {
                        Icon(Icons.Filled.Close, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Verwerfen"), color = fg)
                    }
                    Button(
                        onClick = { runCatching { Recorder.stop(context) } },
                        enabled = recording,
                        modifier = Modifier.testTag("noteStop"),
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Fertig – dokumentieren"))
                    }
                }
            }
            else -> NoteResult(note, onOpenMeeting, onOpenFolder, onClose)
        }
    }
}

/** Nach dem Stopp: Fortschritt, dann der Vermerk mit Aufgaben. */
@Composable
private fun NoteResult(note: Meeting, onOpenMeeting: (String) -> Unit, onOpenFolder: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when (note.status) {
            MeetingStatus.DONE -> {
                Card(Modifier.fillMaxWidth().testTag("noteResult")) {
                    Column(Modifier.padding(16.dp)) {
                        Text(note.templateChoice.documentTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(note.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        if (note.summary.overview.isNotBlank()) Text(note.summary.overview, style = MaterialTheme.typography.bodyMedium)
                        note.summary.topics.forEach { t ->
                            Spacer(Modifier.height(8.dp))
                            Text(t.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            t.points.forEach { p -> Text("• $p", style = MaterialTheme.typography.bodyMedium) }
                        }
                        if (note.tasks.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(tr("Aufgaben und Wiedervorlagen"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            note.tasks.forEach { t ->
                                val due = if (t.due.equals("offen", true)) "" else " – " + t.due
                                Text("☐ ${t.text}$due", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { onOpenMeeting(note.id) }) { Text(tr("Bearbeiten")) }
                    if (note.folderId.isNotEmpty()) FilledTonalButton(onClick = { onOpenFolder(note.folderId) },
                        modifier = Modifier.testTag("noteToFolder")) { Text(tr("Zum Ordner")) }
                    Button(onClick = onClose) { Text(tr("Fertig")) }
                }
            }
            MeetingStatus.ERROR -> {
                Text(note.error ?: tr("Die Verarbeitung ist fehlgeschlagen."), color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { onOpenMeeting(note.id) }) { Text(tr("Öffnen")) }
                    Button(onClick = { ProcessingService.process(context, note.id) }) { Text(tr("Erneut versuchen")) }
                }
                if (note.folderId.isNotEmpty()) TextButton(onClick = { onOpenFolder(note.folderId) },
                    modifier = Modifier.testTag("noteToFolder")) { Text(tr("Zum Ordner")) }
            }
            else -> {
                Text(if (note.status == MeetingStatus.RECORDED) tr("Notiz gespeichert. Verarbeitung startet …")
                    else note.progressText.ifBlank { tr("Wird dokumentiert …") },
                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("noteProgress"))
                Spacer(Modifier.height(12.dp))
                if (note.isBusy) LinearProgressIndicator(progress = { note.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Text(trf("Aufnahme {0} – Sie können die App weiter nutzen, die Notiz erscheint im Ordner.",
                    formatClock((note.durationSec * 1000).toLong())),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onClose) { Text(tr("Schließen")) }
                    if (note.folderId.isNotEmpty()) FilledTonalButton(onClick = { onOpenFolder(note.folderId) },
                        modifier = Modifier.testTag("noteToFolder")) { Text(tr("Zum Ordner")) }
                }
            }
        }
    }
}
