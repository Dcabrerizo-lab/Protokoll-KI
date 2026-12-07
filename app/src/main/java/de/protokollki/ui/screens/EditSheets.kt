package de.protokollki.ui.screens

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.protokollki.data.AppSettings
import de.protokollki.data.ManualEdit
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.TaskItem
import de.protokollki.engine.Lang
import de.protokollki.service.ProcessingService
import de.protokollki.ui.components.formatDuration
import de.protokollki.ui.components.isOpenValue
import de.protokollki.ui.components.parseDueDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

// ================================================================ Anfragen

/** Was gerade bearbeitet wird (ein Dialog zur Zeit). */
sealed interface EditRequest {
    data class SegmentActions(val index: Int) : EditRequest
    data class SegmentText(val index: Int, val split: Boolean = false) : EditRequest
    data class Replace(val find: String = "") : EditRequest
    data object Overview : EditRequest
    data class TopicEdit(val index: Int) : EditRequest          // -1 = neues Thema
    data object Decisions : EditRequest
    data object OpenPoints : EditRequest
    data class TaskEdit(val id: String?) : EditRequest          // null = neue Aufgabe
    data object Regenerate : EditRequest
    data class Retranscribe(val onConfirm: () -> Unit) : EditRequest
}

// ================================================================ Ändern + Rückgängig

/**
 * Führt Handänderungen an einer Besprechung aus und bietet sie per Snackbar zum Rückgängigmachen an.
 * Gemerkt werden die letzten Stände (Transkript, Sprecher, Protokoll, Aufgaben) im Speicher.
 */
class EditController(
    private val meetingId: String,
    private val snackbar: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    private val history = ArrayDeque<Meeting>()

    /** Ändert die Besprechung; false, wenn sich nichts geändert hat oder gerade verarbeitet wird. */
    fun apply(message: String, change: (Meeting) -> Meeting): Boolean {
        val before = MeetingRepository.get(meetingId) ?: return false
        if (before.isBusy) {
            scope.launch { snackbar.showSnackbar(tr("Während der Verarbeitung kann nichts geändert werden.")) }
            return false
        }
        if (before.isLocked) {
            scope.launch { snackbar.showSnackbar(tr("Freigegeben – zum Bearbeiten erst die Freigabe zurücknehmen.")) }
            return false
        }
        if (change(before) == before) return false
        MeetingRepository.update(meetingId, note = message) { change(it) }
        history.addLast(before)
        while (history.size > 20) history.removeFirst()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar(
                message = message,
                actionLabel = tr("Rückgängig"),
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (r == SnackbarResult.ActionPerformed) undo()
        }
        return true
    }

    /** Letzte Änderung zurücknehmen. */
    fun undo() {
        val b = history.removeLastOrNull() ?: return
        MeetingRepository.update(meetingId, note = tr("Änderung rückgängig gemacht.")) {
            it.copy(segments = b.segments, speakers = b.speakers, summary = b.summary, tasks = b.tasks, followUps = b.followUps)
        }
        scope.launch { snackbar.showSnackbar(tr("Änderung rückgängig gemacht.")) }
    }
}

/** Ins eigene Wörterbuch übernehmen (Einstellungen > Eigene Begriffe). */
fun addToVocabulary(term: String) {
    val t = term.trim()
    if (t.length < 2) return
    AppSettings.update { s ->
        if (s.vocabulary.any { it.equals(t, ignoreCase = true) }) s else s.copy(vocabulary = s.vocabulary + t)
    }
}

/** Merker „von Hand geändert“ (Transkript, Protokoll, Aufgaben). */
@Composable
fun EditedMark(modifier: Modifier = Modifier) {
    Icon(
        Icons.Filled.EditNote,
        contentDescription = tr("Von Hand geändert"),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.size(16.dp),
    )
}

// ================================================================ Dialog-Verteiler

/**
 * Zeigt den Dialog zu [request]. [onReassign] öffnet die bisherige Sprecherauswahl eines Beitrags.
 */
@Composable
fun EditHost(
    m: Meeting,
    request: EditRequest?,
    edits: EditController,
    onClose: () -> Unit,
    onRequest: (EditRequest) -> Unit,
    onReassign: (Int) -> Unit,
) {
    val context = LocalContext.current
    when (val r = request) {
        null -> Unit
        is EditRequest.SegmentActions -> SegmentActionsDialog(
            m = m, index = r.index, onDismiss = onClose,
            onEdit = { onRequest(EditRequest.SegmentText(r.index)) },
            onSplit = { onRequest(EditRequest.SegmentText(r.index, split = true)) },
            onMerge = {
                onClose()
                edits.apply(tr("Mit vorigem Absatz zusammengeführt.")) { ManualEdit.mergeWithPrevious(it, r.index) }
            },
            onReplace = { onRequest(EditRequest.Replace()) },
            onSpeaker = { onClose(); onReassign(r.index) },
        )
        is EditRequest.SegmentText -> {
            val seg = m.segments.getOrNull(r.index)
            if (seg != null) SegmentTextDialog(
                m = m, index = r.index, split = r.split, onDismiss = onClose,
                onSave = { text ->
                    onClose()
                    edits.apply(tr("Absatz geändert.")) { ManualEdit.editSegmentText(it, r.index, text) }
                },
                onSplit = { text, pos, sid, name ->
                    onClose()
                    edits.apply(tr("Absatz geteilt.")) { ManualEdit.splitSegment(it, r.index, text, pos, sid, name) }
                },
                onReplace = { sel -> onRequest(EditRequest.Replace(sel)) },
            )
        }
        is EditRequest.Replace -> ReplaceDialog(
            m = m, initialFind = r.find, onDismiss = onClose,
            onApply = { find, repl, whole, vocab ->
                onClose()
                val n = ManualEdit.count(m, find, repl, whole).total
                edits.apply(if (n == 1) tr("1 Stelle ersetzt.") else trf("{0} Stellen ersetzt.", n)) {
                    ManualEdit.replaceAll(it, find, repl, whole)
                }
                if (vocab) {
                    // ganze Wörter: den Hörfehler selbst merken, dann wird er künftig automatisch korrigiert
                    if (whole && find.trim().length >= 3 && !find.trim().equals(repl.trim(), ignoreCase = true) && repl.isNotBlank())
                        addToVocabulary(de.protokollki.engine.Vocabulary.fixEntry(find, repl))
                    else addToVocabulary(repl)
                }
            },
        )
        EditRequest.Overview -> TextEditDialog(
            title = tr("Überblick bearbeiten"), initial = m.summary.overview, onDismiss = onClose,
            onSave = { t -> onClose(); edits.apply(tr("Überblick geändert.")) { ManualEdit.setOverview(it, t) } },
        )
        is EditRequest.TopicEdit -> {
            val topic = m.summary.topics.getOrNull(r.index)
            LinesEditDialog(
                m = m,
                heading = if (topic == null) tr("Thema hinzufügen") else tr("Thema bearbeiten"),
                title = topic?.title ?: "",
                lines = topic?.let { ManualEdit.topicLines(it) } ?: emptyList(),
                withTitle = true,
                onDismiss = onClose,
                onSave = { title, lines ->
                    onClose()
                    edits.apply(if (topic == null) tr("Thema hinzugefügt.") else tr("Thema geändert.")) {
                        ManualEdit.setTopic(it, r.index, title, lines)
                    }
                },
                onDelete = if (topic == null) null else ({
                    onClose()
                    edits.apply(tr("Thema gelöscht.")) { ManualEdit.deleteTopic(it, r.index) }
                }),
                onMoveUp = if (topic != null && r.index > 0) ({
                    onClose()
                    edits.apply(tr("Thema verschoben.")) { ManualEdit.moveTopic(it, r.index, r.index - 1) }
                }) else null,
                onMoveDown = if (topic != null && r.index < m.summary.topics.size - 1) ({
                    onClose()
                    edits.apply(tr("Thema verschoben.")) { ManualEdit.moveTopic(it, r.index, r.index + 1) }
                }) else null,
            )
        }
        EditRequest.Decisions -> LinesEditDialog(
            m = m, heading = tr("Beschlüsse bearbeiten"), title = "", lines = ManualEdit.decisionLines(m.summary),
            withTitle = false, onDismiss = onClose,
            onSave = { _, lines -> onClose(); edits.apply(tr("Beschlüsse geändert.")) { ManualEdit.setDecisions(it, lines) } },
        )
        EditRequest.OpenPoints -> LinesEditDialog(
            m = m, heading = tr("Offene Punkte bearbeiten"), title = "", lines = ManualEdit.openPointLines(m.summary),
            withTitle = false, onDismiss = onClose,
            onSave = { _, lines -> onClose(); edits.apply(tr("Offene Punkte geändert.")) { ManualEdit.setOpenPoints(it, lines) } },
        )
        is EditRequest.TaskEdit -> {
            val task = r.id?.let { id -> m.tasks.firstOrNull { it.id == id } }
            TaskEditDialog(
                m = m, task = task, onDismiss = onClose,
                onSave = { t ->
                    onClose()
                    edits.apply(if (task == null) tr("Aufgabe angelegt.") else tr("Aufgabe geändert.")) { ManualEdit.setTask(it, t) }
                },
                onDelete = if (task == null) null else ({
                    onClose()
                    edits.apply(tr("Aufgabe gelöscht.")) { ManualEdit.deleteTask(it, task.id) }
                }),
            )
        }
        EditRequest.Regenerate -> RegenerateWarningDialog(
            onDismiss = onClose,
            onKeep = { onClose(); ProcessingService.regenerate(context, m.id) },
            onAll = {
                onClose()
                MeetingRepository.update(m.id) { ManualEdit.clearProtocolEdits(it) }
                ProcessingService.regenerate(context, m.id)
            },
        )
        is EditRequest.Retranscribe -> AlertDialog(
            onDismissRequest = onClose,
            icon = { Icon(Icons.Filled.Warning, contentDescription = null) },
            title = { Text(tr("Änderungen gehen verloren")) },
            text = {
                Text(tr("Transkript und Protokoll enthalten Änderungen von Hand. Beim neuen Transkribieren werden beide neu erstellt und die Änderungen gehen verloren."))
            },
            confirmButton = { TextButton(onClick = { onClose(); r.onConfirm() }) { Text(tr("Trotzdem neu transkribieren")) } },
            dismissButton = { TextButton(onClick = onClose) { Text(tr("Abbrechen")) } },
        )
    }
}

// ================================================================ Transkript

@Composable
private fun ActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, sub: String? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = if (sub != null) ({ Text(sub, style = MaterialTheme.typography.bodySmall) }) else null,
        leadingContent = { Icon(icon, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    )
}

@Composable
private fun SegmentActionsDialog(
    m: Meeting,
    index: Int,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onSplit: () -> Unit,
    onMerge: () -> Unit,
    onReplace: () -> Unit,
    onSpeaker: () -> Unit,
) {
    val seg = m.segments.getOrNull(index) ?: return
    val imported = m.importedFrom != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (imported) tr("Absatz") else trf("Beitrag von {0}", m.speakerName(seg.speakerId))) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "„${seg.text.trim()}“",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                ActionRow(Icons.Filled.Edit, tr("Text bearbeiten"), onClick = onEdit)
                ActionRow(Icons.Filled.FindReplace, tr("Überall ersetzen"), tr("Ein Wort in der ganzen Besprechung korrigieren"), onReplace)
                ActionRow(Icons.Filled.ContentCut, tr("Absatz teilen"), tr("Für einen übersehenen Sprecherwechsel"), onSplit)
                if (index > 0) ActionRow(Icons.AutoMirrored.Filled.MergeType, tr("Mit vorigem zusammenführen"), onClick = onMerge)
                if (!imported) ActionRow(Icons.Filled.Person, tr("Sprecher ändern"), onClick = onSpeaker)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}

/** Text eines Beitrags ändern oder ([split]) an der Cursorstelle teilen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SegmentTextDialog(
    m: Meeting,
    index: Int,
    split: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onSplit: (String, Int, Int?, String?) -> Unit,
    onReplace: (String) -> Unit,
) {
    val seg = m.segments[index]
    val initial = seg.text.trim()
    var value by remember {
        val start = if (split) initial.length / 2 else initial.length
        mutableStateOf(TextFieldValue(initial, TextRange(start)))
    }
    var splitMode by remember { mutableStateOf(split) }
    val speakers = remember(m.speakers, m.segments) { completeSpeakers(m) }
    var target by remember { mutableStateOf(seg.speakerId) }
    val newId = (speakers.maxOfOrNull { it.id } ?: -1) + 1
    val imported = m.importedFrom != null
    val pos = value.selection.start
    val canSplit = ManualEdit.canSplit(value.text, pos)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (splitMode) tr("Absatz teilen") else tr("Text bearbeiten")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (splitMode) {
                    Text(
                        tr("Setzen Sie den Cursor an die Stelle, an der ein neuer Absatz beginnen soll."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).testTag("segmentTextField"),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                if (splitMode) {
                    Spacer(Modifier.height(10.dp))
                    if (canSplit) {
                        val p = ManualEdit.splitPoint(value.text, pos)
                        val a = value.text.substring(0, p).trim()
                        val b = value.text.substring(p).trim()
                        val t = ManualEdit.splitTime(seg.start, seg.end, a.length, b.length)
                        Text(
                          (if (imported) "" else trf("Neuer Absatz ab {0}: ", formatDuration(t))) + "„${b.take(60)}${if (b.length > 60) " …" else ""}“",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text(
                            tr("An dieser Stelle kann nicht geteilt werden."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (!imported) {
                        Spacer(Modifier.height(10.dp))
                        Text(tr("Wer spricht im neuen Absatz?"), style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            speakers.forEach { s ->
                                FilterChip(selected = target == s.id, onClick = { target = s.id }, label = { Text(s.name) })
                            }
                            FilterChip(
                                selected = target == newId, onClick = { target = newId },
                                label = { Text(trf("Neue Person ({0})", "Person ${newId + 1}")) },
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.height(4.dp))
                    Row {
                        TextButton(onClick = { splitMode = true }) {
                            Icon(Icons.Filled.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("Hier teilen"))
                        }
                        TextButton(onClick = {
                            val sel = value.selection
                            val word = if (!sel.collapsed) value.text.substring(sel.min, sel.max) else wordAt(value.text, sel.start)
                            onReplace(word.trim())
                        }) {
                            Icon(Icons.Filled.FindReplace, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("Überall ersetzen"))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (splitMode) {
                TextButton(
                    onClick = { onSplit(value.text, pos, target.takeIf { it != seg.speakerId }, null) },
                    enabled = canSplit,
                ) { Text(tr("Absatz teilen")) }
            } else {
                TextButton(onClick = { onSave(value.text) }, enabled = value.text.isNotBlank()) { Text(tr("Speichern")) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

/** Wort an der Cursorposition (für „Überall ersetzen“ aus dem Textfeld). */
internal fun wordAt(text: String, pos: Int): String {
    if (text.isEmpty()) return ""
    var a = pos.coerceIn(0, text.length)
    var b = a
    while (a > 0 && text[a - 1].isLetterOrDigit()) a--
    while (b < text.length && text[b].isLetterOrDigit()) b++
    return text.substring(a, b)
}

@Composable
private fun ReplaceDialog(
    m: Meeting,
    initialFind: String,
    onDismiss: () -> Unit,
    onApply: (String, String, Boolean, Boolean) -> Unit,
) {
    var find by remember { mutableStateOf(initialFind) }
    var repl by remember { mutableStateOf(initialFind) }
    var whole by remember { mutableStateOf(true) }
    var vocab by remember { mutableStateOf(false) }
    val matches = remember(m, find, repl, whole) { ManualEdit.count(m, find, repl, whole) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.FindReplace, contentDescription = null) },
        title = { Text(tr("Überall ersetzen")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = find, onValueChange = { find = it.take(200) },
                    label = { Text(tr("Suchen")) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("replaceFind"),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = repl, onValueChange = { repl = it.take(200) },
                    label = { Text(tr("Ersetzen durch")) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("replaceWith"),
                )
                Spacer(Modifier.height(6.dp))
                CheckRow(tr("Nur ganze Wörter"), whole) { whole = it }
                CheckRow(tr("Ins Wörterbuch übernehmen"), vocab) { vocab = it }
                Text(
                    tr("Künftig wird automatisch so korrigiert."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 48.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    when {
                        find.isBlank() -> tr("Suchbegriff eingeben.")
                        matches.total == 0 -> tr("Keine Stelle gefunden.")
                        else -> trf("{0} Stellen: {1} im Transkript, {2} in Protokoll und Aufgaben", matches.total, matches.transcript, matches.protocol)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (matches.total > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("replaceCount"),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onApply(find, repl, whole, vocab) },
                enabled = matches.total > 0 && repl.isNotBlank(),
            ) { Text(tr("Alle ersetzen")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

// ================================================================ Protokoll

@Composable
private fun TextEditDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).testTag("editTextField"),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(tr("Speichern")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

/** Liste von Punkten (mit Quellenbeleg) bearbeiten, löschen, hinzufügen, verschieben; optional mit Titel. */
@Composable
private fun LinesEditDialog(
    m: Meeting,
    heading: String,
    title: String,
    lines: List<ManualEdit.Line>,
    withTitle: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, List<ManualEdit.Line>) -> Unit,
    onDelete: (() -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    var t by remember { mutableStateOf(title) }
    val items = remember { mutableStateListOf<ManualEdit.Line>().apply { addAll(lines.ifEmpty { listOf(ManualEdit.Line("")) }) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (withTitle) {
                    OutlinedTextField(
                        value = t, onValueChange = { t = it }, singleLine = true,
                        label = { Text(tr("Titel")) },
                        modifier = Modifier.fillMaxWidth().testTag("topicTitleField"),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                items.forEachIndexed { i, line ->
                    val seg = m.segments.getOrNull(line.ref)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = line.text,
                            onValueChange = { items[i] = line.copy(text = it) },
                            modifier = Modifier.weight(1f).testTag("lineField$i"),
                            label = { Text(trf("Punkt {0}", i + 1)) },
                            supportingText = if (seg != null) ({ Text(trf("Beleg bei {0}", formatDuration(seg.start))) }) else null,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        )
                        Column {
                            IconButton(onClick = { if (i > 0) { val x = items.removeAt(i); items.add(i - 1, x) } }, enabled = i > 0, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.ArrowUpward, contentDescription = tr("Nach oben"), modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { items.removeAt(i) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.Delete, contentDescription = tr("Punkt löschen"), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                TextButton(onClick = { items.add(ManualEdit.Line("")) }) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Punkt hinzufügen"))
                }
                if (onDelete != null || onMoveUp != null || onMoveDown != null) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onMoveUp != null) IconButton(onClick = onMoveUp) {
                            Icon(Icons.Filled.ArrowUpward, contentDescription = tr("Thema nach oben"))
                        }
                        if (onMoveDown != null) IconButton(onClick = onMoveDown) {
                            Icon(Icons.Filled.ArrowDownward, contentDescription = tr("Thema nach unten"))
                        }
                        Spacer(Modifier.weight(1f))
                        if (onDelete != null) TextButton(onClick = onDelete) {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("Thema löschen"), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(t, items.toList()) },
                enabled = !withTitle || t.isNotBlank(),
            ) { Text(tr("Speichern")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

// ================================================================ Aufgaben

/** Fälligkeit aus der Datumsauswahl (UTC-Mitternacht) im Format der Besprechungssprache. */
internal fun formatPickedDue(utcMillis: Long, english: Boolean): String {
    val f = if (english) SimpleDateFormat("d MMM yyyy", Locale.ENGLISH) else SimpleDateFormat("dd.MM.yyyy", Locale.GERMAN)
    f.timeZone = TimeZone.getTimeZone("UTC")
    return f.format(java.util.Date(utcMillis))
}

/** Lokaler Tagesbeginn → UTC-Mitternacht desselben Kalendertags (für die Datumsauswahl). */
private fun localDayToUtc(local: Long): Long {
    val c = Calendar.getInstance().apply { timeInMillis = local }
    return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TaskEditDialog(
    m: Meeting,
    task: TaskItem?,
    onDismiss: () -> Unit,
    onSave: (TaskItem) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val base = remember(task) { task ?: TaskItem("") }
    var text by remember { mutableStateOf(base.text) }
    var owner by remember { mutableStateOf(if (isOpenValue(base.owner)) "" else base.owner) }
    var due by remember { mutableStateOf(if (isOpenValue(base.due)) "" else base.due) }
    var done by remember { mutableStateOf(base.done) }
    var pickDate by remember { mutableStateOf(false) }
    val suggestions = remember(m) { ManualEdit.ownerSuggestions(m) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (task == null) tr("Aufgabe hinzufügen") else tr("Aufgabe bearbeiten")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    label = { Text(tr("Aufgabe")) },
                    modifier = Modifier.fillMaxWidth().testTag("taskTextField"),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = owner, onValueChange = { owner = it }, singleLine = true,
                    label = { Text(tr("Verantwortlich")) },
                    placeholder = { Text(tr("offen")) },
                    modifier = Modifier.fillMaxWidth().testTag("taskOwnerField"),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
                if (suggestions.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        suggestions.take(10).forEach { n ->
                            SuggestionChip(onClick = { owner = n }, label = { Text(n) })
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = due, onValueChange = { due = it }, singleLine = true,
                        label = { Text(tr("Frist")) },
                        placeholder = { Text(tr("offen")) },
                        modifier = Modifier.weight(1f).testTag("taskDueField"),
                    )
                    IconButton(onClick = { pickDate = true }) {
                        Icon(Icons.Filled.CalendarToday, contentDescription = tr("Datum wählen"))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().toggleable(value = done, role = Role.Switch, onValueChange = { done = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Erledigt"), modifier = Modifier.weight(1f))
                    Switch(checked = done, onCheckedChange = null)
                }
                if (onDelete != null) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    TextButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Aufgabe löschen"), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(base.copy(text = text, owner = owner.ifBlank { "offen" }, due = due.ifBlank { "offen" }, done = done))
                },
                enabled = text.isNotBlank(),
            ) { Text(tr("Speichern")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
    if (pickDate) {
        val initial = parseDueDate(due)?.let { localDayToUtc(it) }
        val st = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    st.selectedDateMillis?.let { due = formatPickedDue(it, m.lang == Lang.EN) }
                    pickDate = false
                }) { Text(tr("Übernehmen")) }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text(tr("Abbrechen")) } },
        ) { DatePicker(state = st) }
    }
}

// ================================================================ Neu erstellen

@Composable
private fun RegenerateWarningDialog(onDismiss: () -> Unit, onKeep: () -> Unit, onAll: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Warning, contentDescription = null) },
        title = { Text(tr("Protokoll enthält Änderungen von Hand")) },
        text = {
            Text(tr("Sie haben Teile des Protokolls oder Aufgaben selbst geändert. Sollen diese erhalten bleiben? Dann wird nur der unveränderte Rest neu erstellt."))
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onKeep) { Text(tr("Nur Unverändertes neu erstellen")) }
                TextButton(onClick = onAll) { Text(tr("Alles neu erstellen (Änderungen verwerfen)"), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) }
            }
        },
    )
}
