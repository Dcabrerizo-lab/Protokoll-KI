package de.protokollki.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.protokollki.data.AppSettings
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingNote
import de.protokollki.data.MeetingNotes
import de.protokollki.engine.MeetingContext
import de.protokollki.engine.ocr.PhotoOcr
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.ui.components.SectionHeader
import de.protokollki.ui.components.formatClock
import de.protokollki.ui.theme.WarningAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Steuert die Dialoge für Notizen und Fotos. Der Zeitpunkt wird beim Antippen festgehalten (nicht erst beim
 * Speichern), damit die Notiz an der Stelle hängt, an der sie gemeint war.
 */
@Stable
class NoteController {
    internal var textAt by mutableStateOf<Float?>(null)
    internal var photoAt by mutableStateOf<Float?>(null)
    internal var markAt by mutableStateOf<Float?>(null)
    internal var editing by mutableStateOf<MeetingNote?>(null)

    fun addText(atSec: Float) { textAt = atSec }
    fun addPhoto(atSec: Float) { photoAt = atSec }
    /** Markierung mit kurzem Text (langes Drücken auf „Markieren“). */
    fun markWithText(atSec: Float) { markAt = atSec }
    fun edit(n: MeetingNote) { editing = n }
}

/** Dialoge und Auswahl (Kamera, Galerie) für Notizen und Fotos einer Besprechung. */
@Composable
fun NoteDialogs(ctrl: NoteController, meetingId: String?, onMark: ((Float) -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cameraFile by remember { mutableStateOf<File?>(null) }
    var pendingAt by remember { mutableStateOf(0f) }

    fun attach(at: Float, uri: Uri?, file: File?) {
        val id = meetingId ?: return
        scope.launch {
            val n = withContext(Dispatchers.IO) {
                if (file != null) MeetingNotes.addPhotoFile(context, id, at, file)
                else if (uri != null) MeetingNotes.addPhoto(context, id, at, uri) else null
            }
            Toast.makeText(context,
                if (n != null) tr("Foto angehängt – Text wird auf dem Gerät erkannt") else tr("Das Foto konnte nicht übernommen werden."),
                Toast.LENGTH_SHORT).show()
        }
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = cameraFile
        cameraFile = null
        if (ok && f != null) attach(pendingAt, null, f) else f?.delete()
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) attach(pendingAt, uri, null)
    }

    ctrl.textAt?.let { at ->
        TextNoteDialog(
            title = trf("Notiz bei {0}", formatClock((at * 1000).toLong())),
            initial = "",
            onDismiss = { ctrl.textAt = null },
            onSave = { t ->
                ctrl.textAt = null
                meetingId?.let { MeetingNotes.addText(it, at, t) }
            },
        )
    }
    ctrl.markAt?.let { at ->
        TextNoteDialog(
            title = trf("Markierung bei {0}", formatClock((at * 1000).toLong())),
            initial = "",
            hint = tr("Kurzer Hinweis, was hier wichtig ist (optional)"),
            allowEmpty = true,
            onDismiss = { ctrl.markAt = null },
            onSave = { t ->
                ctrl.markAt = null
                onMark?.invoke(at)
                if (t.isNotBlank()) meetingId?.let { MeetingNotes.addText(it, at, t) }
            },
        )
    }
    ctrl.editing?.let { n ->
        TextNoteDialog(
            title = if (n.isPhoto) tr("Beschriftung des Fotos") else tr("Notiz bearbeiten"),
            initial = n.text,
            allowEmpty = n.isPhoto,
            onDismiss = { ctrl.editing = null },
            onSave = { t ->
                ctrl.editing = null
                meetingId?.let { MeetingNotes.update(it, n.id, text = t) }
            },
        )
    }
    ctrl.photoAt?.let { at ->
        AlertDialog(
            onDismissRequest = { ctrl.photoAt = null },
            icon = { Icon(Icons.Filled.PhotoCamera, contentDescription = null) },
            title = { Text(tr("Foto anhängen")) },
            text = {
                Column {
                    Text(tr("Zum Beispiel Tafel, Flipchart oder ein Dokument. Der Text darauf wird auf dem Gerät erkannt und fließt ins Protokoll ein."))
                    Spacer(Modifier.padding(6.dp))
                    OutlinedButton(onClick = {
                        ctrl.photoAt = null
                        pendingAt = at
                        runCatching {
                            val (f, uri) = MeetingNotes.cameraTarget(context)
                            cameraFile = f
                            camera.launch(uri)
                        }.onFailure { Toast.makeText(context, tr("Keine Kamera-App gefunden."), Toast.LENGTH_SHORT).show() }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.PhotoCamera, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Kamera"))
                    }
                    OutlinedButton(onClick = {
                        ctrl.photoAt = null
                        pendingAt = at
                        gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Galerie"))
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { ctrl.photoAt = null }) { Text(tr("Abbrechen")) } },
        )
    }
}

@Composable
private fun TextNoteDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    hint: String = tr("Notiz"),
    allowEmpty: Boolean = false,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Filled.StickyNote2, contentDescription = null) },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(2000) },
                label = { Text(hint) },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().testTag("noteText"),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = allowEmpty || text.isNotBlank()) { Text(tr("Speichern")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

/** Verkleinertes Vorschaubild (im Hintergrund geladen). */
@Composable
fun NoteThumbnail(file: File?, size: Int = 56, onClick: (() -> Unit)? = null) {
    val bmp by produceState<Bitmap?>(null, file) {
        value = if (file == null) null else withContext(Dispatchers.IO) { runCatching { PhotoOcr.loadBitmap(file, 256) }.getOrNull() }
    }
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(cs.surfaceVariant)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), contentDescription = tr("Foto"), contentScale = ContentScale.Crop,
            modifier = Modifier.size(size.dp))
        else Icon(Icons.Filled.Image, contentDescription = null, tint = cs.onSurfaceVariant)
    }
}

/** Foto groß mit erkanntem Text. */
@Composable
fun PhotoViewer(file: File, note: MeetingNote, onDismiss: () -> Unit) {
    val bmp by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { PhotoOcr.loadBitmap(file, 1600) }.getOrNull() }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            bmp?.let {
                Image(it.asImageBitmap(), contentDescription = tr("Foto"), contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp))
            }
            if (note.text.isNotBlank()) Text(note.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            if (note.ocr.isNotBlank()) {
                Text(tr("Erkannter Text"), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                Text(note.ocr, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(tr("Schließen")) }
        }
    }
}

/** Eine Notiz bzw. ein Foto mit Zeitpunkt; antippen springt zur Stelle. */
@Composable
fun NoteRow(
    m: Meeting,
    n: MeetingNote,
    ctrl: NoteController?,
    onJump: ((MeetingNote) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val recognizing by MeetingNotes.recognizing.collectAsState()
    var viewing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val file = remember(n.image, m.id) { MeetingNotes.imageFile(m.id, n) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cs.secondaryContainer.copy(alpha = 0.45f))
            .let { if (onJump != null) it.clickable { onJump(n) } else it }
            .padding(10.dp)
            .testTag("note_${n.id}"),
        verticalAlignment = Alignment.Top,
    ) {
        if (n.isPhoto) NoteThumbnail(file) { viewing = true }
        else Icon(Icons.AutoMirrored.Filled.StickyNote2, contentDescription = null, tint = cs.secondary, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                (if (n.isPhoto) tr("Foto") else tr("Notiz")) + " · " + formatClock((n.atSec * 1000).toLong()),
                style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
            )
            if (n.text.isNotBlank()) Text(n.text, style = MaterialTheme.typography.bodyMedium)
            when {
                n.id in recognizing -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Text wird erkannt …"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                n.ocr.isNotBlank() -> Text(n.ocr.replace('\n', ' '), style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                n.isPhoto -> Text(tr("Kein Text erkannt"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
        if (onJump != null && m.segments.isNotEmpty()) {
            IconButton(onClick = { onJump(n) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.PlayArrow, contentDescription = tr("Zur Stelle"))
            }
        }
        if (ctrl != null) {
            IconButton(onClick = { ctrl.edit(n) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = tr("Bearbeiten"))
            }
            IconButton(onClick = { confirmDelete = true }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Delete, contentDescription = tr("Löschen"))
            }
        }
    }
    if (viewing && file != null) PhotoViewer(file, n) { viewing = false }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (n.isPhoto) tr("Foto löschen?") else tr("Notiz löschen?")) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; MeetingNotes.delete(m.id, n.id) }) { Text(tr("Löschen")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Abbrechen")) } },
        )
    }
}

/** Abschnitt „Notizen und Fotos“ mit Knöpfen zum Ergänzen. */
@Composable
fun NotesSection(
    m: Meeting,
    ctrl: NoteController,
    atSec: () -> Float,
    onJump: ((MeetingNote) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(tr("Notizen und Fotos"), icon = Icons.AutoMirrored.Filled.StickyNote2, modifier = Modifier.padding(top = 12.dp))
        if (m.notes.isEmpty()) {
            Text(tr("Ergänzen Sie Notizen oder Fotos (z. B. Tafel, Flipchart). Sie fließen beim Erstellen ins Protokoll ein."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        m.notes.sortedBy { it.atSec }.forEach { n -> NoteRow(m, n, ctrl, onJump) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { ctrl.addText(atSec()) }, modifier = Modifier.testTag("addNote")) {
                Icon(Icons.AutoMirrored.Filled.StickyNote2, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Notiz"))
            }
            OutlinedButton(onClick = { ctrl.addPhoto(atSec()) }, modifier = Modifier.testTag("addPhoto")) {
                Icon(Icons.Filled.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Foto"))
            }
        }
    }
}

/** Während der Aufnahme markierte Stellen mit Auszug; antippen springt zur Stelle. */
@Composable
fun MarkedSection(m: Meeting, onCite: (Int) -> Unit, modifier: Modifier = Modifier) {
    val marked = remember(m.segments, m.highlights) { m.highlightedSegmentIndices().sorted() }
    if (marked.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(tr("Markierte Stellen"), icon = Icons.Filled.Bookmark, modifier = Modifier.padding(top = 12.dp))
        marked.forEach { i ->
            val seg = m.segments[i]
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(WarningAmber.copy(alpha = 0.10f))
                    .clickable { onCite(i) }
                    .padding(10.dp)
                    .testTag("marked_$i"),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(Icons.Filled.Bookmark, contentDescription = null, tint = WarningAmber, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.speakerName(seg.speakerId) + " · " + formatClock((seg.start * 1000).toLong()),
                        style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    Text(MeetingContext.clip(seg.text, 220), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/**
 * Hinweis vor dem ersten Telefonat (Aufnahme oder Import): Mitschnitt nur mit Einwilligung (§ 201 StGB) und
 * was Android technisch erlaubt.
 */
@Composable
fun PhoneConsentDialog(onAccept: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Gavel, contentDescription = null) },
        title = { Text(tr("Telefonate aufzeichnen")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(tr("Rechtlicher Hinweis: Das nichtöffentlich gesprochene Wort darf nur mit Einwilligung aller Beteiligten aufgenommen werden (§ 201 StGB). Bitte fragen Sie Ihr Gegenüber zu Beginn des Gesprächs und halten Sie die Zustimmung fest."))
                Spacer(Modifier.padding(4.dp))
                Text(tr("Technisch: Android erlaubt normalen Apps keinen direkten Mitschnitt des Gesprächstons. Zwei Wege funktionieren:"))
                Text(tr("• Lautsprecher: Führen Sie das Gespräch auf einem anderen Gerät (Festnetz, Zweithandy, Laptop) über Lautsprecher und nehmen Sie hier auf. Auf diesem Handy selbst liefert Android während eines Anrufs nur Stille."))
                Text(tr("• Anrufaufnahme importieren: Viele Telefon-Apps (z. B. Samsung, Google Pixel) können Anrufe selbst aufnehmen. Teilen Sie die Aufnahme an Protokoll KI oder wählen Sie sie über „Anrufaufnahme importieren“."))
            }
        },
        confirmButton = { TextButton(onClick = onAccept) { Text(tr("Verstanden")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

/** Hinweis nur beim ersten Mal; danach direkt [action]. */
@Composable
fun rememberPhoneConsent(): (action: () -> Unit) -> Unit {
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    pending?.let { act ->
        PhoneConsentDialog(
            onAccept = {
                pending = null
                AppSettings.update { it.copy(phoneConsentShown = true) }
                act()
            },
            onDismiss = { pending = null },
        )
    }
    return { action -> if (AppSettings.state.value.phoneConsentShown) action() else pending = action }
}

/** Notizen eines Redebeitrags (im Transkript unter dem Beitrag). */
fun notesBySegment(m: Meeting): Map<Int, List<MeetingNote>> =
    m.notes.sortedBy { it.atSec }.groupBy { MeetingContext.segmentAt(m.segments, it.atSec) }
