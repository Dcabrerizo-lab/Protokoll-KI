package de.protokollki.ui.screens

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.Folder
import de.protokollki.data.FolderStore
import de.protokollki.data.Folders
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.TaskTracker
import de.protokollki.data.folderTypeLabel
import de.protokollki.export.ExportFormat
import de.protokollki.export.Exporter
import de.protokollki.i18n.Tr
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.transfer.PcTransfer
import de.protokollki.ui.components.StatusChip
import de.protokollki.ui.components.exportFailedText
import de.protokollki.ui.components.formatDate
import de.protokollki.ui.components.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Ordner je Klient, Patient, Gremium oder Projekt ([Folders]): Liste mit Art und Anzahl, im Ordner die Einträge
 * (Sprachnotizen und Besprechungen), offene Aufgaben, Export als Verlauf (PDF/Word) und als .protokoll-Sammlung,
 * Umbenennen, Archivieren und Löschen (Inhalte in den Papierkorb). Eigene Datei, damit Startseite und Besprechung
 * nur einen Einstieg brauchen.
 */

fun folderIcon(type: String): ImageVector = when (Folder.cleanType(type)) {
    Folder.TYPE_KLIENT -> Icons.Filled.Person
    Folder.TYPE_PATIENT -> Icons.Filled.LocalHospital
    Folder.TYPE_GREMIUM -> Icons.Filled.Groups
    Folder.TYPE_PROJEKT -> Icons.Filled.Work
    else -> Icons.Filled.Folder
}

/** Name und Art eines Ordners eingeben (neu oder umbenennen). */
@Composable
fun FolderEditDialog(
    title: String,
    initialName: String = "",
    initialType: String = Folder.TYPE_KLIENT,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var type by rememberSaveable { mutableStateOf(initialType) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text(tr("Name")) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("folderName"))
                Spacer(Modifier.size(8.dp))
                // Feste Dreierreihen quetschten „Gremium“ auf schmalen Handys/großer Schrift (Fund David 13.12.):
                // Etiketten brechen jetzt um, sobald eine Zeile voll ist
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().testTag("folderTypes"),
                ) {
                    Folder.TYPES.forEach { t ->
                        FilterChip(selected = type == t, onClick = { type = t },
                            label = { Text(tr(folderTypeLabel(t)), maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(folderIcon(t), contentDescription = null, modifier = Modifier.size(16.dp)) })
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name, type) }, enabled = Folder.cleanName(name).isNotEmpty(),
                modifier = Modifier.testTag("folderSave")) { Text(tr("Speichern")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

/** Übersicht aller Ordner. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoldersScreen(onBack: () -> Unit, onOpenFolder: (String) -> Unit) {
    val folders by FolderStore.folders.collectAsStateWithLifecycle()
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val trash by MeetingRepository.trash.collectAsStateWithLifecycle()
    val counts = remember(meetings) { Folders.counts(meetings) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    val list = remember(folders, showArchived) { Folders.sorted(folders.filter { showArchived || !it.archived }) }
    if (creating) FolderEditDialog(tr("Neuer Ordner"), onDismiss = { creating = false }) { n, t ->
        creating = false
        onOpenFolder(FolderStore.create(n, t).id)
    }
    if (showTrash) TrashDialog(onDismiss = { showTrash = false })
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tr("Ordner")) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Zurück")) } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(tr("Neuer Ordner")) }, modifier = Modifier.testTag("folderCreate"))
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (list.isEmpty()) item {
                Text(tr("Noch keine Ordner. Legen Sie je Klient, Patient, Gremium oder Projekt einen Ordner an – Notizen und Besprechungen landen dann chronologisch darin."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
            }
            items(list, key = { it.id }) { f ->
                val open = Folders.openTasks(f.id, meetings).size
                Card(Modifier.fillMaxWidth().combinedClickableCompat { onOpenFolder(f.id) }.testTag("folder_${f.name}")) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(folderIcon(f.type), contentDescription = tr(folderTypeLabel(f.type)))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(tr(folderTypeLabel(f.type)), trf("{0} Einträge", counts[f.id] ?: 0),
                                if (open > 0) trf("{0} offen", open) else null, if (f.archived) tr("archiviert") else null).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (folders.any { it.archived }) FilterChip(selected = showArchived, onClick = { showArchived = !showArchived },
                        label = { Text(tr("Archivierte zeigen")) })
                    if (trash.isNotEmpty()) TextButton(onClick = { showTrash = true }) {
                        Icon(Icons.Filled.Delete, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(trf("Papierkorb ({0})", trash.size))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onLong: (() -> Unit)? = null, onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLong)

/** Ein Ordner: Einträge, offene Aufgaben, Export, Verwaltung. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderDetailScreen(
    folderId: String,
    onBack: () -> Unit,
    onOpenMeeting: (String) -> Unit,
    onStartNote: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folders by FolderStore.folders.collectAsStateWithLifecycle()
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val folder = folders.firstOrNull { it.id == folderId }
    if (folder == null) {
        Column(Modifier.fillMaxSize().padding(24.dp)) {
            Text(tr("Der Ordner wurde gelöscht."))
            TextButton(onClick = onBack) { Text(tr("Zurück")) }
        }
        return
    }
    val entries = remember(meetings, folderId) { Folders.entries(folderId, meetings).reversed() }   // neueste zuerst
    val openTasks = remember(meetings, folderId) { Folders.openTasks(folderId, meetings) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<Meeting?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun exportVerlauf(f: ExportFormat) {
        if (busy) return
        busy = true
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val v = Folders.verlauf(folder, MeetingRepository.meetings.value, System.currentTimeMillis(), en = Tr.ui == de.protokollki.engine.Lang.EN)
                    val file = Exporter.export(context, v, f)
                    file to v.title
                }
            }.onSuccess { (file, title) -> Exporter.shareFile(context, file, f.mime, title, tr("Verlauf teilen")) }
                .onFailure { Toast.makeText(context, exportFailedText(it), Toast.LENGTH_LONG).show() }
            busy = false
        }
    }
    fun exportSammlung() {
        if (busy || entries.isEmpty()) return
        busy = true
        scope.launch {
            runCatching {
                entries.map { m -> PcTransfer.createPackage(context, m) }
            }.onSuccess { files -> shareMany(context, files, trf("Ordner {0}", folder.name)) }
                .onFailure { Toast.makeText(context, exportFailedText(it), Toast.LENGTH_LONG).show() }
            busy = false
        }
    }

    if (renaming) FolderEditDialog(tr("Ordner bearbeiten"), folder.name, folder.type, onDismiss = { renaming = false }) { n, t ->
        FolderStore.update(folder.id) { it.copy(name = n, type = t) }
        renaming = false
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(trf("Ordner „{0}“ löschen?", folder.name)) },
        text = { Text(if (entries.isEmpty()) tr("Der Ordner ist leer.")
            else trf("{0} Einträge kommen in den Papierkorb und werden nach 30 Tagen endgültig gelöscht. Bis dahin lassen sie sich wiederherstellen.", entries.size)) },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                val failed = entries.count { !MeetingRepository.moveToTrash(it.id) }
                // Nicht verschiebbare Einträge (laufende Verarbeitung) bleiben ohne Ordner erhalten
                MeetingRepository.meetings.value.filter { it.folderId == folder.id }.forEach { m ->
                    MeetingRepository.update(m.id) { it.copy(folderId = "") }
                }
                FolderStore.remove(folder.id)
                if (failed > 0) Toast.makeText(context, trf("{0} Einträge werden gerade verarbeitet und bleiben ohne Ordner erhalten.", failed), Toast.LENGTH_LONG).show()
                onBack()
            }, modifier = Modifier.testTag("folderDeleteConfirm")) { Text(tr("Löschen")) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Abbrechen")) } },
    )
    if (adding) AssignMeetingsDialog(folder, meetings, onDismiss = { adding = false })
    moving?.let { m -> MoveToFolderDialog(m, onDismiss = { moving = null }) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(tr(folderTypeLabel(folder.type)) + if (folder.archived) " · " + tr("archiviert") else "",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Zurück")) } },
                actions = {
                    IconButton(onClick = { menu = true }, modifier = Modifier.testTag("folderMenu")) { Icon(Icons.Filled.MoreVert, tr("Mehr")) }
                    if (menu) de.protokollki.ui.components.ActionSheet(title = folder.name, onDismiss = { menu = false },
                        subtitle = tr(folderTypeLabel(folder.type))) {
                        de.protokollki.ui.components.SheetSection(tr("Teilen"))
                        de.protokollki.ui.components.SheetItem(text = { Text(tr("Verlauf als PDF")) }, onClick = { menu = false; exportVerlauf(ExportFormat.PDF) })
                        de.protokollki.ui.components.SheetItem(text = { Text(tr("Verlauf als Word")) }, onClick = { menu = false; exportVerlauf(ExportFormat.DOCX) })
                        de.protokollki.ui.components.SheetItem(text = { Text(tr("Alle Einträge als .protokoll")) }, enabled = entries.isNotEmpty(),
                            onClick = { menu = false; exportSammlung() })
                        de.protokollki.ui.components.SheetSection(tr("Ordner"))
                        de.protokollki.ui.components.SheetItem(text = { Text(tr("Besprechungen hinzufügen")) }, onClick = { menu = false; adding = true })
                        de.protokollki.ui.components.SheetItem(text = { Text(tr("Umbenennen")) }, onClick = { menu = false; renaming = true })
                        de.protokollki.ui.components.SheetItem(text = { Text(if (folder.archived) tr("Aus dem Archiv holen") else tr("Archivieren")) },
                            onClick = { menu = false; FolderStore.update(folder.id) { it.copy(archived = !it.archived) } })
                        de.protokollki.ui.components.SheetItem(text = { Text(tr("Ordner löschen")) }, onClick = { menu = false; confirmDelete = true },
                            modifier = Modifier.testTag("folderDeleteItem"))
                    }
                },
            )
        },
        floatingActionButton = {
            if (!folder.archived) ExtendedFloatingActionButton(onClick = { onStartNote(folder.id) },
                icon = { Icon(Icons.Filled.KeyboardVoice, null) }, text = { Text(tr("Notiz einsprechen")) },
                modifier = Modifier.testTag("folderNote"))
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().testTag("folderEntries"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (openTasks.isNotEmpty()) {
                item { Text(trf("Offene Aufgaben ({0})", openTasks.size), style = MaterialTheme.typography.titleSmall) }
                items(openTasks, key = { "t_" + it.second.id }) { (m, t) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = false, onCheckedChange = { TaskTracker.setDone(m.id, t.id, true) })
                        Column(Modifier.weight(1f)) {
                            Text(t.text, style = MaterialTheme.typography.bodyMedium)
                            Text(listOfNotNull(t.due.takeUnless { it.equals("offen", true) }, formatDate(m.createdAt)).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item { Text(trf("Einträge ({0})", entries.size), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            if (entries.isEmpty()) item {
                Text(tr("Noch keine Einträge. „Notiz einsprechen“ legt den ersten Vermerk an."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(entries, key = { it.id }) { m ->
                Card(Modifier.fillMaxWidth().combinedClickableCompat(onLong = { moving = m }) { onOpenMeeting(m.id) }.testTag("entry_${m.id}")) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                        Icon(if (m.isNote) Icons.Filled.RecordVoiceOver else Icons.Filled.Business, contentDescription =
                            if (m.isNote) tr("Notiz") else tr("Besprechung"), modifier = Modifier.padding(top = 2.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2)
                            Text("${formatDate(m.createdAt)} ${formatTime(m.createdAt)}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val first = m.summary.overview.ifBlank { m.summary.topics.firstOrNull()?.points?.firstOrNull().orEmpty() }
                            if (first.isNotBlank()) Text(first, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        if (m.status != de.protokollki.data.MeetingStatus.DONE) StatusChip(m)
                    }
                }
            }
        }
    }
}

/** Eintrag in einen anderen Ordner verschieben (oder aus dem Ordner nehmen). */
@Composable
fun MoveToFolderDialog(meeting: Meeting, onDismiss: () -> Unit) {
    val folders by FolderStore.folders.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    if (creating) FolderEditDialog(tr("Neuer Ordner"), onDismiss = { creating = false }) { n, t ->
        val f = FolderStore.create(n, t)
        MeetingRepository.update(meeting.id) { it.copy(folderId = f.id) }
        creating = false
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("In Ordner verschieben")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                TextButton(onClick = { MeetingRepository.update(meeting.id) { it.copy(folderId = "") }; onDismiss() }) {
                    Text(tr("Ohne Ordner") + if (meeting.folderId.isEmpty()) " ✓" else "")
                }
                Folders.sorted(folders.filter { !it.archived || it.id == meeting.folderId }).forEach { f ->
                    TextButton(onClick = { MeetingRepository.update(meeting.id) { it.copy(folderId = f.id) }; onDismiss() }) {
                        Icon(folderIcon(f.type), null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(f.name + if (meeting.folderId == f.id) " ✓" else "")
                    }
                }
                TextButton(onClick = { creating = true }) { Text(tr("+ Neuer Ordner")) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}

/** Vorhandene Besprechungen ohne Ordner in diesen Ordner übernehmen. */
@Composable
private fun AssignMeetingsDialog(folder: Folder, meetings: List<Meeting>, onDismiss: () -> Unit) {
    val candidates = remember(meetings) { meetings.filter { it.folderId.isEmpty() }.take(100) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Besprechungen hinzufügen")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (candidates.isEmpty()) Text(tr("Alle Besprechungen sind schon einem Ordner zugeordnet."))
                candidates.forEach { m ->
                    TextButton(onClick = { MeetingRepository.update(m.id) { it.copy(folderId = folder.id) } }) {
                        Text("${formatDate(m.createdAt)} – ${m.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Fertig")) } },
    )
}

/** Papierkorb: Inhalte gelöschter Ordner, 30 Tage wiederherstellbar. */
@Composable
fun TrashDialog(onDismiss: () -> Unit) {
    val trash by MeetingRepository.trash.collectAsStateWithLifecycle()
    var confirmEmpty by remember { mutableStateOf(false) }
    if (confirmEmpty) AlertDialog(
        onDismissRequest = { confirmEmpty = false },
        title = { Text(tr("Papierkorb leeren?")) },
        text = { Text(tr("Alle Einträge im Papierkorb werden endgültig gelöscht.")) },
        confirmButton = { TextButton(onClick = { MeetingRepository.purgeTrash(System.currentTimeMillis(), all = true); confirmEmpty = false }) { Text(tr("Löschen")) } },
        dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text(tr("Abbrechen")) } },
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Papierkorb")) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text(tr("Wird nach 30 Tagen automatisch geleert."), style = MaterialTheme.typography.bodySmall)
                if (trash.isEmpty()) Text(tr("Der Papierkorb ist leer."))
                trash.forEach { t ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(t.meeting.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                        Row {
                            TextButton(onClick = { MeetingRepository.restoreFromTrash(t.meeting.id) }) { Text(tr("Wiederherstellen")) }
                            TextButton(onClick = { MeetingRepository.deleteFromTrash(t.meeting.id) }) { Text(tr("Endgültig löschen")) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
        dismissButton = { if (trash.isNotEmpty()) TextButton(onClick = { confirmEmpty = true }) { Text(tr("Papierkorb leeren")) } },
    )
}

/** Mehrere Dateien aus dem Export-Ordner auf einmal teilen (z. B. alle Einträge eines Ordners als .protokoll). */
private fun shareMany(context: Context, files: List<java.io.File>, subject: String) {
    if (files.isEmpty()) return
    val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) })
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = de.protokollki.transfer.PcPackage.MIME
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        clipData = ClipData.newUri(context.contentResolver, files.first().name, uris.first()).also { c ->
            uris.drop(1).forEach { c.addItem(ClipData.Item(it)) }
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, tr("Teilen")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * Einstieg auf der Startseite im Stil der Design-Runde (Karte wie die Suche, [HeaderPill] für „Ordner“):
 * große Fläche „Notiz einsprechen“ neben der Aufnahme, rechts der Weg zu den Ordnern.
 */
@Composable
fun NoteHomeEntry(onNote: () -> Unit, onFolders: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    // Ab 150 % Schrift: „Ordner“ unter den Text, Titel und Erklärung dürfen umbrechen (vorher „Noti…“ / „Einfach sprec…“)
    val big = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
    val folders: @Composable () -> Unit = {
        de.protokollki.ui.components.HeaderPill(Icons.Filled.Folder, tr("Ordner"), onClick = onFolders,
            modifier = Modifier.testTag("homeFolders"))
    }
    Surface(
        onClick = onNote,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        // M2 (Laienprüfung 13.12.): dezenter als der Aufnahme-Knopf und mit anderem Symbol, damit niemand eine
        // Besprechung versehentlich als Notiz startet
        color = cs.surfaceContainerLow,
        modifier = modifier.fillMaxWidth().testTag("homeNote"),
    ) {
        Column(Modifier.padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape).background(cs.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.EditNote, contentDescription = null, tint = cs.onSecondaryContainer) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Notiz einsprechen"), style = MaterialTheme.typography.titleMedium, color = cs.onSurface,
                        fontWeight = FontWeight.SemiBold, maxLines = if (big) 3 else 1, overflow = TextOverflow.Ellipsis)
                    Text(tr("Kurzer Vermerk ohne Besprechung"),
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                        maxLines = if (big) 6 else 2, overflow = TextOverflow.Ellipsis)
                }
                if (!big) {
                    Spacer(Modifier.width(8.dp))
                    folders()
                }
            }
            if (big) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { folders() }
            }
        }
    }
}
