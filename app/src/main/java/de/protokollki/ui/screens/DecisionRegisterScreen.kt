package de.protokollki.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.AppSettings
import de.protokollki.data.DecisionRegister
import de.protokollki.data.DecisionTracker
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.export.DecisionExport
import de.protokollki.export.Exporter
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import java.time.LocalDate

/*
 * Beschlussregister: alle Beschlüsse aller Besprechungen mit Abstimmung, Frist und Stand (DecisionRegister),
 * Einstieg im Aufgaben-Reiter der Startseite; offene Beschlüsse derselben Art zeigt die Aufnahme an.
 */

/** Status in der Oberflächensprache. */
internal fun decisionStatusLabel(s: String): String = when (s) {
    DecisionRegister.OPEN -> tr("offen")
    DecisionRegister.DONE -> tr("umgesetzt")
    DecisionRegister.DROPPED -> tr("entfällt")
    DecisionRegister.OVERDUE -> tr("überfällig")
    else -> s
}

/** Karte im Aufgaben-Reiter: Zahl offener/überfälliger Beschlüsse, öffnet das Register. */
@Composable
fun DecisionRegisterEntry(modifier: Modifier = Modifier) {
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val all = remember(meetings) { runCatching { DecisionTracker.register() }.getOrDefault(emptyList()) }
    if (all.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    val openCount = all.count { it.status == DecisionRegister.OPEN }
    val overdue = all.count { it.overdue }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable { open = true }
            .testTag("decisionRegisterEntry"),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Gavel, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(tr("Beschlussregister"), style = MaterialTheme.typography.titleSmall)
                Text(
                    trf("{0} Beschlüsse · {1} offen · {2} überfällig", all.size, openCount, overdue),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (overdue > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (open) DecisionRegisterDialog(onDismiss = { open = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DecisionRegisterDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    var art by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var artMenu by remember { mutableStateOf(false) }
    var exportMenu by remember { mutableStateOf(false) }
    val arts = remember(meetings) { DecisionTracker.arts() }
    val entries = remember(meetings, art, status, query) { DecisionTracker.register(art, query, status) }

    fun export(f: DecisionExport.Format) {
        exportMenu = false
        try {
            val file = DecisionExport.write(context, entries, f, AppSettings.state.value.organization)
            Exporter.shareFile(context, file, f.mime, tr("Beschlussregister"), tr("Teilen"))
        } catch (e: Exception) {
            Toast.makeText(context, de.protokollki.ui.components.exportFailedText(e), Toast.LENGTH_LONG).show()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding().testTag("decisionRegister"),
            topBar = {
                TopAppBar(
                    title = { Text(tr("Beschlussregister")) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = tr("Schließen")) }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { exportMenu = true }, enabled = entries.isNotEmpty()) {
                                Icon(Icons.Filled.IosShare, contentDescription = tr("Exportieren"))
                            }
                            DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                                DropdownMenuItem(text = { Text(tr("Als PDF")) }, onClick = { export(DecisionExport.Format.PDF) })
                                DropdownMenuItem(text = { Text(tr("Als Word-Datei")) }, onClick = { export(DecisionExport.Format.DOCX) })
                                DropdownMenuItem(text = { Text(tr("Als CSV (Excel)")) }, onClick = { export(DecisionExport.Format.CSV) })
                            }
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "filter") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it.take(80) }, singleLine = true,
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            placeholder = { Text(tr("Beschlüsse durchsuchen")) },
                            modifier = Modifier.fillMaxWidth().testTag("decisionSearch"),
                        )
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box {
                                FilterChip(
                                    selected = art != null, onClick = { artMenu = true },
                                    label = { Text(arts.firstOrNull { it.first == art }?.second?.let { tr(it) } ?: tr("Alle Gremien/Arten")) },
                                )
                                DropdownMenu(expanded = artMenu, onDismissRequest = { artMenu = false }) {
                                    DropdownMenuItem(text = { Text(tr("Alle Gremien/Arten")) }, onClick = { art = null; artMenu = false })
                                    arts.forEach { (k, label) ->
                                        DropdownMenuItem(text = { Text(tr(label)) }, onClick = { art = k; artMenu = false })
                                    }
                                }
                            }
                            (DecisionRegister.STATUSES + DecisionRegister.OVERDUE).forEach { s ->
                                FilterChip(
                                    selected = status == s, onClick = { status = if (status == s) null else s },
                                    label = { Text(decisionStatusLabel(s)) },
                                )
                            }
                        }
                        Text(
                            trf("{0} Beschlüsse", entries.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (entries.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            tr("Keine Beschlüsse gefunden. Beschlüsse stammen aus den Protokollen (Abschnitt „Beschlüsse“)."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                }
                items(entries, key = { "${it.meetingId}/${it.key}/${it.number}" }) { e -> DecisionCard(e) }
            }
        }
    }
}

@Composable
private fun DecisionCard(e: DecisionRegister.Entry) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                listOf(e.date, tr(e.artLabel), e.meetingTitle).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text("${e.number}. ${e.text}", style = MaterialTheme.typography.bodyMedium)
            val details = buildList {
                if (e.vote.isNotEmpty() || e.result.isNotEmpty()) add(listOf(e.vote, tr(e.result)).filter { it.isNotEmpty() }.joinToString(" – "))
                if (e.source.isNotEmpty()) add(trf("Stelle {0}", e.source))
            }
            if (details.isNotEmpty()) {
                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (e.due.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (e.overdue) {
                        Icon(Icons.Filled.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        if (e.overdue) trf("Frist {0} – überfällig", DecisionRegister.displayDate(e.due))
                        else trf("Frist {0}", DecisionRegister.displayDate(e.due)),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (e.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (e.note.isNotEmpty()) {
                Text(trf("Notiz: {0}", e.note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(2.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DecisionRegister.STATUSES.forEach { s ->
                    FilterChip(
                        selected = e.status == s,
                        onClick = { if (e.status != s) DecisionTracker.setState(e.meetingId, e.key, s) },
                        label = { Text(decisionStatusLabel(s)) },
                        modifier = Modifier.testTag("decisionState_$s"),
                    )
                }
            }
        }
    }
}

/**
 * Aufnahme: offene und überfällige Beschlüsse früherer Sitzungen derselben Art (sie gehen als offene Punkte
 * in den Protokoll-Prompt, wenn „Aufgaben nachverfolgen“ an ist).
 */
@Composable
internal fun OpenDecisionsPill(meeting: Meeting?) {
    if (meeting == null) return
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val open = remember(meetings, meeting.id, meeting.template, meeting.customTemplateId) { DecisionTracker.openFor(meeting) }
    if (open.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val overdue = open.count { it.overdue }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 10.dp)) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (overdue > 0) Color(0x33FF5252) else Color.White.copy(alpha = 0.10f))
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 9.dp)
                .testTag("openDecisions"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Gavel, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (overdue > 0) trf("{0} offene Beschlüsse, {1} überfällig", open.size, overdue)
                else trf("{0} offene Beschlüsse", open.size),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
            )
        }
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            open.take(5).forEach { e ->
                Text(
                    (if (e.overdue) "⚠ " else "• ") + e.text +
                        (if (e.due.isNotEmpty()) " (" + trf("Frist {0}", DecisionRegister.displayDate(e.due)) + ")" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 40.dp, vertical = 1.dp),
                )
            }
        }
    }
}
