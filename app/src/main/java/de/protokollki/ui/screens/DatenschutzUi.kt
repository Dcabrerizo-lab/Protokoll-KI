package de.protokollki.ui.screens

import androidx.compose.ui.semantics.selected

import androidx.compose.ui.semantics.semantics

import android.content.Context
import android.widget.Toast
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.HowToReg
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.audio.Recorder
import de.protokollki.data.AppSettings
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingConsent
import de.protokollki.data.MeetingRepository
import de.protokollki.export.ExportFormat
import de.protokollki.export.Exporter
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.privacy.Consent
import de.protokollki.privacy.DeletionLog
import de.protokollki.privacy.RedactionChoice
import de.protokollki.privacy.Redactor
import de.protokollki.privacy.Retention
import de.protokollki.ui.components.UiScope
import de.protokollki.ui.components.prepareShareUri
import de.protokollki.ui.components.startShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Datenschutz in der Besprechung: Einwilligung erfassen (abgehakt oder gesprochen), „Nicht automatisch
 * löschen“, „Geschwärzt exportieren“ mit Vorschau und das Löschprotokoll (Einstellungen). Gleiche Daten
 * und Regeln wie am PC (docs/datenschutz-pc.md, docs/freigabe.md).
 */

private fun shortStamp(ms: Long): String =
    if (ms <= 0L) "" else SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(ms))

/**
 * Einhängepunkt im Aufnahme-Hinweis ([ConsentNotice], RecordingComfort.kt): die Aktion „Einwilligung erfassen“
 * startet die Aufnahme und öffnet danach [ConsentSheet] (eine gesprochene Einwilligung braucht die laufende
 * Aufnahme). Die Einstellung „Einwilligung vor jeder Aufnahme abfragen“ sorgt nur dafür, dass dieser Hinweis
 * erscheint (auch wenn er sonst abgeschaltet ist) – es gibt keinen zweiten Dialog.
 */
object ConsentCapture {
    @Volatile private var pending = false
    @Volatile private var installed: ConsentAction? = null

    /** Aktion (einmal) in [ConsentNotice.actions] eintragen; Beschriftung in der aktuellen Oberflächensprache. */
    fun install() {
        val a = ConsentAction(tr("Einwilligung erfassen")) { proceed -> pending = true; proceed() }
        val old = installed
        ConsentNotice.actions = ConsentNotice.actions.filterNot { it === old } + a
        installed = a
    }

    /** Wurde im Hinweis „Einwilligung erfassen“ gewählt? Liefert true genau einmal. */
    fun takePending(): Boolean = pending.also { pending = false }
}

/** Text des Einwilligungs-Chips, z. B. „Einwilligung: 5 von 5, abgehakt 03.12. 14:02“. */
fun consentChipLabel(c: MeetingConsent?): String {
    if (c == null) return tr("Einwilligung erfassen")
    val stamp = shortStamp(c.at)
    return if (c.method == MeetingConsent.METHOD_SPOKEN) {
        trf("Einwilligung: gesprochen {0}, {1}", Consent.range(c), stamp).trimEnd(',', ' ')
    } else if (c.total > 0) {
        trf("Einwilligung: {0} von {1}, abgehakt {2}", c.participants.size, c.total, stamp).trimEnd()
    } else {
        trf("Einwilligung: {0}, abgehakt {1}", c.participants.size, stamp).trimEnd()
    }
}

/**
 * Zeile im Besprechungskopf: Einwilligung (antippen = erfassen/ändern) und, wenn Löschfristen gelten,
 * „Nicht automatisch löschen“.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MeetingPrivacyRow(m: Meeting, onConsent: () -> Unit, modifier: Modifier = Modifier) {
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val retention = settings.audioRetentionDays > 0 || settings.meetingRetentionDays > 0
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(
            onClick = onConsent,
            label = { Text(consentChipLabel(m.consent), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = {
                Icon(
                    if (m.consent == null) Icons.Filled.Add else Icons.Filled.HowToReg,
                    contentDescription = null, modifier = Modifier.size(18.dp),
                )
            },
            modifier = Modifier.testTag("consentChip"),
        )
        if (retention || m.keep) {
            FilterChip(
                selected = m.keep,
                onClick = { MeetingRepository.update(m.id) { it.copy(keep = !it.keep) } },
                label = { Text(tr("Nicht automatisch löschen")) },
                leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("keepChip"),
            )
        }
    }
}

/**
 * Einwilligung und „Nicht automatisch löschen“ als Etiketten in der Etikettenzeile des Besprechungskopfs
 * (gleiche Funktionen wie [MeetingPrivacyRow], im einheitlichen Etikett-Stil). Direkt in einer FlowRow aufrufen.
 */
@Composable
fun MeetingPrivacyPills(m: Meeting, onConsent: () -> Unit) {
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val retention = settings.audioRetentionDays > 0 || settings.meetingRetentionDays > 0
    de.protokollki.ui.components.HeaderPill(
        icon = if (m.consent == null) Icons.Filled.Add else Icons.Filled.HowToReg,
        label = consentChipLabel(m.consent),
        onClick = onConsent,
        selected = m.consent != null,
        modifier = Modifier.testTag("consentChip"),
    )
    if (retention || m.keep) {
        de.protokollki.ui.components.HeaderPill(
            icon = Icons.Filled.Lock,
            label = tr("Nicht automatisch löschen"),
            onClick = { MeetingRepository.update(m.id) { it.copy(keep = !it.keep) } },
            selected = m.keep,
            modifier = Modifier
                .testTag("keepChip")
                .semantics { this.selected = m.keep },
        )
    }
}

// ================================================================ Einwilligung

/**
 * „Einwilligung erfassen“: abhaken (Namen aus Teilnehmenden/Sprechern bestätigen) oder gesprochen
 * (während der Aufnahme Beginn und Ende der vorgelesenen Einwilligung markieren).
 *
 * Eigenständig aufrufbar, z. B. aus einem Hinweis- oder Startdialog vor der Aufnahme („Einwilligung jetzt
 * erfassen“): Es braucht nur die Besprechung; [onSaved] meldet die gespeicherte (oder entfernte) Einwilligung.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConsentSheet(meetingId: String, onDismiss: () -> Unit, onSaved: (MeetingConsent?) -> Unit = {}) {
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val rec by Recorder.state.collectAsStateWithLifecycle()
    val m = meetings.firstOrNull { it.id == meetingId }
    if (m == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val recordingThis = rec.active && rec.meetingId == meetingId
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val text = remember(m.consent?.text, m.lang) { m.consent?.text?.takeIf { it.isNotBlank() } ?: Consent.defaultText(m.lang) }
    var spoken by rememberSaveable(meetingId) { mutableStateOf(recordingThis && m.consent?.method != MeetingConsent.METHOD_CHECKED) }
    val names = remember(meetingId) { Consent.candidates(m).toMutableStateList() }
    val checked = remember(meetingId) {
        (m.consent?.takeIf { it.method == MeetingConsent.METHOD_CHECKED }?.participants ?: emptyList())
            .map { it.lowercase() }.toMutableStateList()
    }
    var newName by remember { mutableStateOf("") }
    var spokenStart by rememberSaveable(meetingId) { mutableStateOf(-1f) }

    fun save(c: MeetingConsent?) {
        MeetingRepository.update(meetingId) { it.copy(consent = c) }
        onSaved(c)
        onDismiss()
    }

    fun addName() {
        val n = newName.trim()
        if (n.length >= 2 && names.none { it.equals(n, ignoreCase = true) }) names += n
        if (n.isNotEmpty() && n.lowercase() !in checked) checked += n.lowercase()
        newName = ""
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.HowToReg, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(tr("Einwilligung erfassen"), style = MaterialTheme.typography.titleLarge)
            }
            m.consent?.let {
                Spacer(Modifier.height(4.dp))
                Text(consentChipLabel(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !spoken, onClick = { spoken = false },
                    label = { Text(tr("Abhaken")) },
                    leadingIcon = { Icon(Icons.Filled.HowToReg, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("consentModeChecked"),
                )
                FilterChip(
                    selected = spoken, onClick = { spoken = true },
                    label = { Text(tr("Gesprochen")) },
                    leadingIcon = { Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("consentModeSpoken"),
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                if (spoken) tr("Bitte zu Beginn vorlesen und die Zustimmung abwarten:") else tr("Text der Einwilligung"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(14.dp))
            }
            Spacer(Modifier.height(14.dp))

            if (!spoken) {
                Text(tr("Anwesende, die zugestimmt haben"), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                if (names.isEmpty()) {
                    Text(
                        tr("Noch keine Namen – unten hinzufügen."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                names.forEach { name ->
                    val on = name.lowercase() in checked
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { if (on) checked.remove(name.lowercase()) else checked.add(name.lowercase()) }
                            .testTag("consentName_$name"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                        Text(name, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        placeholder = { Text(tr("Name hinzufügen")) },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addName() }),
                        modifier = Modifier.weight(1f).testTag("consentNewName"),
                    )
                    IconButton(onClick = { addName() }, enabled = newName.isNotBlank()) {
                        Icon(Icons.Filled.Add, contentDescription = tr("Hinzufügen"))
                    }
                }
                Spacer(Modifier.height(14.dp))
                val confirmed = names.filter { it.lowercase() in checked }
                Button(
                    onClick = { save(Consent.checked(confirmed, names.size, System.currentTimeMillis(), text)) },
                    enabled = confirmed.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().testTag("consentSave"),
                ) {
                    Text(trf("Einwilligung speichern ({0} von {1})", confirmed.size, names.size))
                }
            } else if (!recordingThis) {
                Text(
                    tr("Eine gesprochene Einwilligung wird während der Aufnahme markiert. Für diese Besprechung bitte abhaken."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val nowSec = rec.elapsedMs / 1000f
                if (spokenStart < 0f) {
                    Button(
                        onClick = { spokenStart = nowSec },
                        modifier = Modifier.fillMaxWidth().testTag("consentSpokenStart"),
                    ) { Text(tr("Beginn markieren – jetzt vorlesen")) }
                } else {
                    Text(
                        trf("Beginn markiert bei {0}", Consent.mmss(spokenStart)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { save(Consent.spoken(spokenStart, nowSec, System.currentTimeMillis(), text)) },
                        modifier = Modifier.fillMaxWidth().testTag("consentSpokenEnd"),
                    ) { Text(tr("Ende markieren und speichern")) }
                }
            }
            if (m.consent != null) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { save(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Einwilligung entfernen"), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

// ================================================================ Geschwärzt exportieren

/**
 * „Geschwärzt exportieren“: Begriffe ab-/zuwählen (Vorschlag wie redact.suggested_terms am PC, dazu
 * „Immer schwärzen“), eigene ergänzen, jede Fundstelle mit Ersatz; abgewählte Fundstellen bleiben stehen.
 * Dann PDF, Word oder Text – ohne Fotos und Unterschriftsbilder.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RedactExportSheet(m: Meeting, onDismiss: () -> Unit, onShare: (ExportFormat, RedactionChoice) -> Unit) {
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // (Begriff, Herkunft) – Herkunft nur zur Anzeige
    val terms = remember(m.id) {
        val base = Redactor.suggestedTerms(m).toMutableList()
        settings.customTerms.forEach { t ->
            if (base.none { it.first.equals(t.trim(), ignoreCase = true) } && t.isNotBlank()) base += t.trim() to "Immer schwärzen"
        }
        base.toMutableStateList()
    }
    val off = remember(m.id) { mutableStateListOf<String>() }      // abgewählte Begriffe (klein)
    val keep = remember(m.id) { mutableStateListOf<String>() }     // abgewählte Fundstellen (normalisiert)
    var newTerm by remember { mutableStateOf("") }
    val selected = terms.map { it.first }.filter { it.lowercase() !in off }
    val previewChoice = RedactionChoice(terms = selected)
    val preview by produceState(emptyList<Pair<String, String>>(), m, selected) {
        value = withContext(Dispatchers.Default) {
            runCatching { Redactor.preview(m, previewChoice) }.getOrDefault(emptyList())
        }
    }

    fun addTerm() {
        val t = newTerm.trim()
        if (t.length >= 2 && terms.none { it.first.equals(t, ignoreCase = true) }) terms += t to "Ergänzt"
        off.remove(t.lowercase())
        newTerm = ""
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.VisibilityOff, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(tr("Geschwärzt exportieren"), style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                tr("Namen werden zu „Person A“, „Person B“ …, andere Begriffe zu „[geschwärzt]“. Telefonnummern, E-Mail-Adressen, IBAN, Geburtsdaten und Adressen werden immer ersetzt. Fotos und Unterschriften sind nicht enthalten."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(tr("Begriffe"), style = MaterialTheme.typography.titleSmall)
            terms.forEach { (term, source) ->
                val on = term.lowercase() !in off
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { if (on) off.add(term.lowercase()) else off.remove(term.lowercase()) }
                        .testTag("redactTerm_$term"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = null, modifier = Modifier.padding(10.dp))
                    Text(term, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(tr(source), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newTerm,
                    onValueChange = { newTerm = it },
                    singleLine = true,
                    placeholder = { Text(tr("Begriff hinzufügen")) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { addTerm() }),
                    modifier = Modifier.weight(1f).testTag("redactNewTerm"),
                )
                IconButton(onClick = { addTerm() }, enabled = newTerm.isNotBlank()) {
                    Icon(Icons.Filled.Add, contentDescription = tr("Hinzufügen"))
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(tr("Fundstellen"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("Haken entfernen, damit eine Fundstelle stehen bleibt (z. B. die Telefonnummer der eigenen Einrichtung)."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            if (preview.isEmpty()) {
                Text(tr("Im Moment würde nichts ersetzt."), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            preview.take(80).forEach { (orig, repl) ->
                val key = orig.replace(Regex("\\s+"), " ").trim().lowercase()
                val on = key !in keep
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { if (on) keep.add(key) else keep.remove(key) }
                        .testTag("redactHit_$orig"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                    Text(orig, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward, contentDescription = tr("wird zu"),
                        modifier = Modifier.padding(horizontal = 6.dp).size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(if (on) repl else orig, style = MaterialTheme.typography.labelLarge,
                        color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
            if (preview.size > 80) {
                Text(trf("… und {0} weitere", preview.size - 80), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                tr("Die Schwärzung arbeitet mit Listen und Mustern. Ergebnis vor der Weitergabe immer lesen."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            val choice = RedactionChoice(terms = selected, keep = keep.toSet())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(
                    Triple(ExportFormat.PDF, Icons.Filled.PictureAsPdf, "PDF"),
                    Triple(ExportFormat.DOCX, Icons.Filled.Description, "Word"),
                    Triple(ExportFormat.TEXT, Icons.Filled.TextFields, "Text"),
                ).forEach { (f, icon, label) ->
                    FilledTonalButton(
                        onClick = { onShare(f, choice) },
                        modifier = Modifier.weight(1f).testTag("redactShare_${f.name}"),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    ) {
                        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(label), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** Geschwärzten Export im Hintergrund schreiben und teilen (Fehler als Hinweis). */
fun shareRedactedAsync(context: Context, m: Meeting, f: ExportFormat, choice: RedactionChoice) {
    val launch = launchContext(context)
    UiScope.launch {
        try {
            val file = withContext(Dispatchers.IO) { Exporter.exportRedacted(context.applicationContext, m, f, choice) }
            val title = file.nameWithoutExtension
            Exporter.shareFile(launch, file, f.mime, title, tr("Protokoll teilen"))
        } catch (e: Exception) {
            Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
        }
    }
}

// ================================================================ Löschprotokoll

/** Löschprotokoll ansehen (neueste zuerst) und als CSV teilen. */
@Composable
fun DeletionLogDialog(onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val entries = remember { Retention.log(context).entries().asReversed() }
    val fmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.DeleteSweep, contentDescription = null) },
        title = { Text(tr("Löschprotokoll")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    tr("Nur Datum, Kennung der Besprechung, was gelöscht wurde und der Grund – keine Titel oder Namen."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (entries.isEmpty()) Text(tr("Noch nichts gelöscht."))
                entries.take(200).forEach { e ->
                    HorizontalDivider()
                    Column(Modifier.padding(vertical = 6.dp).testTag("deletionEntry")) {
                        Text("${fmt.format(Date(e.time))} · ${tr(e.what)}", style = MaterialTheme.typography.bodyMedium)
                        Text("${e.meeting.take(8)} · ${tr(e.reason)}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = entries.isNotEmpty(),
                onClick = {
                    val app = context.applicationContext
                    UiScope.launch {
                        try {
                            val uri = withContext(Dispatchers.IO) {
                                val f = File(File(app.cacheDir, "exports").apply { mkdirs() }, "Löschprotokoll.csv")
                                // BOM: Excel erkennt so die Umlaute
                                f.writeText("﻿" + Retention.log(app).csv(), Charsets.UTF_8)
                                prepareShareUri(app, f)
                            }
                            startShare(launchContext(context), uri, "text/csv", tr("Löschprotokoll"))
                        } catch (e: Exception) {
                            Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
                        }
                    }
                },
            ) {
                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Als CSV teilen"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}
