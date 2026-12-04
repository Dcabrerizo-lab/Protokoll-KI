package de.protokollki.ui.screens

import android.content.Intent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import de.protokollki.assistent.BriefTask
import de.protokollki.assistent.Briefing
import de.protokollki.assistent.BriefingRules
import de.protokollki.assistent.WeeklyRules
import de.protokollki.calendar.CalEvent
import de.protokollki.calendar.CalendarPrefill
import de.protokollki.calendar.DeviceCalendar
import de.protokollki.data.AppSettings
import de.protokollki.data.DecisionRegister
import de.protokollki.data.DecisionTracker
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.TaskTracker
import de.protokollki.export.AssistantExport
import de.protokollki.export.Exporter
import de.protokollki.i18n.Tr
import de.protokollki.i18n.openValue
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * Oberfläche des Assistenten: Vorbereitung „Für die nächste Sitzung“ (Startseite, Aufnahme, Benachrichtigung vor dem
 * Termin) und Wochenübersicht „Diese Woche“. Logik in [BriefingRules] und [WeeklyRules]; alles bleibt auf dem Gerät.
 */
object AssistantUi {
    const val BRIEFING = "briefing"
    const val WEEKLY = "weekly"

    /** Von einer Benachrichtigung angeforderte Ansicht ([BRIEFING] oder [WEEKLY]), von der Startseite verbraucht. */
    val request = MutableStateFlow<String?>(null)

    /** Tagesordnung für die nächste Aufnahme („Aufnahme mit dieser Tagesordnung starten“), vom Aufnahmebildschirm verbraucht. */
    val pendingAgenda = MutableStateFlow<Pair<String, List<String>>?>(null)
}

private val DMY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

private fun dueText(t: BriefTask): String = t.dueDate?.format(DMY) ?: openValue(t.due)

/** Nächster Kalendertermin (nur mit „Kalender lesen“), in den nächsten [horizonMs]. */
@Composable
private fun rememberNextEvent(horizonMs: Long = 24L * 3600_000): CalEvent? {
    val context = LocalContext.current
    val calendarOn = de.protokollki.data.ComfortSettings.state.collectAsStateWithLifecycle().value.calendar
    var event by remember { mutableStateOf<CalEvent?>(null) }
    LaunchedEffect(calendarOn) {
        event = if (!calendarOn) null else withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            BriefingRules.nextEvent(DeviceCalendar.between(context, now - 15 * 60_000, now + horizonMs), now, horizonMs)
        }
    }
    return event
}

// ---------------------------------------------------------------- Einstiege

/** Startseite, Reiter „Besprechungen“: Hinweis auf den nächsten Termin (nur mit Kalender und Termin in den nächsten 12 Stunden). */
@Composable
fun NextMeetingCard(onOpen: (CalEvent) -> Unit) {
    val e = rememberNextEvent(12L * 3600_000) ?: return
    val time = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(e.begin))
    Surface(
        onClick = { onOpen(e) },
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().testTag("nextMeetingCard"),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CalendarMonth, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(trf("Um {0}: {1}", time, e.title), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr("Vorbereitung ansehen: offene Punkte, Fristen, Tagesordnung"), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

/** Startseite, Reiter „Aufgaben“: Vorbereitung und Wochenübersicht (je eine kompakte Kachel). */
@Composable
fun AssistantEntries(onBriefing: () -> Unit, onWeekly: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AssistantTile(Icons.AutoMirrored.Filled.EventNote, tr("Für die nächste Sitzung"), tr("Offene Punkte, Fristen, Tagesordnung"),
            onBriefing, Modifier.weight(1f).testTag("briefingEntry"))
        AssistantTile(Icons.Filled.CalendarMonth, tr("Diese Woche"), tr("Besprechungen, Aufgaben, Beschlüsse"),
            onWeekly, Modifier.weight(1f).testTag("weeklyEntry"))
    }
}

@Composable
private fun AssistantTile(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, onClick: () -> Unit, modifier: Modifier) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(6.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Aufnahmebildschirm, Kopfzeile: Vorbereitung zur laufenden Aufnahme (nur wenn es etwas vorzubereiten gibt). */
@Composable
fun RecordingBriefingButton(meeting: Meeting?) {
    if (meeting == null) return
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val b = remember(meetings.size, meeting.id, meeting.template, meeting.customTemplateId, meeting.title) {
        runCatching {
            BriefingRules.build(meetings, LocalDate.now(), meeting.createdAt, title = meeting.title, art = DecisionRegister.art(meeting),
                excludeId = meeting.id, lang = Tr.ui, label = DecisionTracker.label)
        }.getOrNull()
    }
    if (b == null || b.last == null) return
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.testTag("recBriefing")) {
        Icon(Icons.AutoMirrored.Filled.EventNote, contentDescription = tr("Vorbereitung"), tint = Color.White)
    }
    if (open) {
        BriefingDialog(
            meeting = meeting,
            onDismiss = { open = false },
            onApplyAgenda = { agenda ->
                MeetingRepository.update(meeting.id) { m -> m.copy(agenda = (m.agenda + agenda).distinctBy { it.lowercase().trim() }.take(30)) }
                open = false
            },
        )
    }
}

// ---------------------------------------------------------------- Vorbereitung

/**
 * Seite „Für die nächste Sitzung“. [event]: Kalendertermin (Titel und Tagesordnung); [meeting]: laufende Aufnahme (Reihe nach
 * ihrem Titel und ihrer Vorlage). Ohne beides: nächster Termin aus dem Kalender, sonst die Reihe der neuesten Besprechung.
 * Die Reihe ist über „Reihe“ wählbar (Vorlage bzw. Gremium).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BriefingDialog(
    onDismiss: () -> Unit,
    event: CalEvent? = null,
    meeting: Meeting? = null,
    onApplyAgenda: ((List<String>) -> Unit)? = null,
    onStartRecording: (() -> Unit)? = null,
    onOpenMeeting: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val calendarEvent = if (event == null && meeting == null) rememberNextEvent() else null
    val ev = event ?: calendarEvent
    var art by rememberSaveable { mutableStateOf<String?>(null) }   // null = automatisch
    var artMenu by remember { mutableStateOf(false) }
    val arts = remember(meetings) {
        meetings.filter { it.status == de.protokollki.data.MeetingStatus.DONE }.groupBy { DecisionRegister.art(it) }
            .entries.sortedByDescending { e -> e.value.maxOf { it.createdAt } }
            .map { it.key to DecisionTracker.label(it.value.first()) }
    }
    val lang = Tr.ui
    val b: Briefing = remember(meetings, ev, meeting?.id, art, lang) {
        val now = meeting?.createdAt ?: System.currentTimeMillis()
        BriefingRules.build(
            meetings, LocalDate.now(), now,
            title = if (art != null) null else ev?.title ?: meeting?.title,
            art = art ?: meeting?.let { DecisionRegister.art(it) },
            eventBegin = ev?.begin,
            eventAgenda = ev?.let { CalendarPrefill.agenda(it.description) }.orEmpty(),
            excludeId = meeting?.id, lang = lang, label = DecisionTracker.label,
        )
    }

    fun share() {
        val text = BriefingRules.toText(b, lang)
        runCatching {
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, tr("Für die nächste Sitzung")).putExtra(Intent.EXTRA_TEXT, text), tr("Teilen")))
        }
    }

    fun pdf() {
        try {
            val f = AssistantExport.writeBriefing(context, b, AppSettings.state.value.organization, lang)
            Exporter.shareFile(context, f, "application/pdf", tr("Für die nächste Sitzung"), tr("Teilen"))
        } catch (e: Exception) {
            Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag("briefingDialog"),
            topBar = {
                TopAppBar(
                    title = { Text(tr("Für die nächste Sitzung")) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = tr("Schließen")) } },
                    actions = {
                        IconButton(onClick = ::share, enabled = !b.isEmpty) { Icon(Icons.Filled.IosShare, contentDescription = tr("Teilen")) }
                        IconButton(onClick = ::pdf, enabled = !b.isEmpty) { Icon(Icons.Filled.PictureAsPdf, contentDescription = tr("Als PDF")) }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "head") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (b.title.isNotBlank()) Text(b.title, style = MaterialTheme.typography.titleLarge)
                        ev?.let {
                            Text(trf("Termin: {0}", SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.GERMANY).format(Date(it.begin))),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        b.last?.let { last ->
                            Text(
                                trf("Letztes Protokoll: {0} vom {1}", last.title, DecisionRegister.localDate(last.createdAt).format(DMY)),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = if (onOpenMeeting != null) Modifier.clickable { onOpenMeeting(last.id) } else Modifier,
                            )
                        }
                        if (arts.size > 1 || art != null) {
                            Box {
                                FilterChip(
                                    selected = art != null, onClick = { artMenu = true },
                                    label = { Text(trf("Reihe: {0}", arts.firstOrNull { it.first == art }?.second?.let { tr(it) } ?: tr("automatisch"))) },
                                    modifier = Modifier.testTag("briefingSeries"),
                                )
                                DropdownMenu(expanded = artMenu, onDismissRequest = { artMenu = false }) {
                                    DropdownMenuItem(text = { Text(tr("automatisch")) }, onClick = { art = null; artMenu = false })
                                    arts.forEach { (k, l) -> DropdownMenuItem(text = { Text(tr(l)) }, onClick = { art = k; artMenu = false }) }
                                }
                            }
                        }
                        Text(tr("Zusammengestellt auf diesem Gerät aus dem letzten Protokoll der Reihe, offenen Aufgaben und Beschlüssen."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (b.isEmpty) {
                    item(key = "empty") {
                        Text(tr("Noch nichts vorzubereiten: keine frühere Sitzung dieser Reihe und keine offenen Aufgaben."),
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 24.dp))
                    }
                }
                if (b.agenda.isNotEmpty()) item(key = "agenda") {
                    BriefSection(tr("Vorschlag Tagesordnung")) {
                        b.agenda.forEachIndexed { i, s -> Text("${i + 1}. $s", style = MaterialTheme.typography.bodyMedium) }
                        if (onApplyAgenda != null) {
                            FilledTonalButton(onClick = { onApplyAgenda(b.agenda) }, modifier = Modifier.padding(top = 6.dp).testTag("briefingApply")) {
                                Text(tr("Als Tagesordnung übernehmen"))
                            }
                        } else if (onStartRecording != null) {
                            FilledTonalButton(onClick = {
                                AssistantUi.pendingAgenda.value = (ev?.title ?: "") to b.agenda
                                onStartRecording()
                            }, modifier = Modifier.padding(top = 6.dp).testTag("briefingRecord")) {
                                Text(tr("Aufnahme mit dieser Tagesordnung starten"))
                            }
                        }
                    }
                }
                if (b.openPoints.isNotEmpty()) item(key = "points") {
                    BriefSection(tr("Offene Punkte aus dem letzten Protokoll")) {
                        b.openPoints.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                    }
                }
                val tasks = b.tasks + b.otherDue
                if (tasks.isNotEmpty()) item(key = "tasks") {
                    BriefSection(trf("Offene Aufgaben ({0})", tasks.size)) {
                        tasks.forEach { t -> TaskLine(t) }
                    }
                }
                if (b.decisions.isNotEmpty()) item(key = "decisions") {
                    BriefSection(trf("Offene Beschlüsse ({0})", b.decisions.size)) {
                        b.decisions.forEach { e ->
                            Text(
                                (if (e.overdue) "⚠ " else "• ") + e.text + " (" + e.date +
                                    (if (e.due.isNotEmpty()) ", " + trf("Frist {0}", DecisionRegister.displayDate(e.due)) else "") + ")",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (e.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                if (b.deadlines.isNotEmpty()) item(key = "deadlines") {
                    BriefSection(tr("Fristen")) {
                        b.deadlines.forEach { d ->
                            Text(d.date.format(DMY) + ": " + d.text + if (d.overdue) " (" + tr("überfällig") + ")" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (d.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefSection(title: String, content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

/** Offene Aufgabe mit Haken zum Erledigen (wie in der Aufgabenübersicht). */
@Composable
private fun TaskLine(t: BriefTask) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Checkbox(checked = false, onCheckedChange = { TaskTracker.setDone(t.meetingId, t.taskId, true) })
        Column(Modifier.weight(1f)) {
            Text(t.text, style = MaterialTheme.typography.bodyMedium)
            Text(
                listOf(openValue(t.owner), dueText(t), t.meetingTitle).filter { it.isNotBlank() }.joinToString(" · ") +
                    if (t.overdue) " · " + tr("überfällig") else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (t.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------- Wochenübersicht

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeeklyDialog(onDismiss: () -> Unit, onOpenMeeting: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    var offset by rememberSaveable { mutableIntStateOf(0) }   // 0 = diese Woche, -1 = letzte Woche …
    val today = LocalDate.now()
    val r = remember(meetings, offset) {
        WeeklyRules.build(meetings, today.plusWeeks(offset.toLong()), today, label = DecisionTracker.label)
    }

    fun pdf() {
        try {
            val f = AssistantExport.writeWeekly(context, r, AppSettings.state.value.organization, Tr.ui, DecisionTracker.label)
            Exporter.shareFile(context, f, "application/pdf", tr("Wochenübersicht"), tr("Teilen"))
        } catch (e: Exception) {
            Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag("weeklyDialog"),
            topBar = {
                TopAppBar(
                    title = { Text(if (offset == 0) tr("Diese Woche") else tr("Wochenübersicht")) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = tr("Schließen")) } },
                    actions = {
                        IconButton(onClick = ::pdf, modifier = Modifier.testTag("weeklyPdf")) {
                            Icon(Icons.Filled.PictureAsPdf, contentDescription = tr("Als PDF"))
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
                item(key = "week") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { offset-- }) { Icon(Icons.Filled.ChevronLeft, contentDescription = tr("Vorherige Woche")) }
                        Text(trf("KW {0}: {1} bis {2}", r.week, r.from.format(DMY), r.to.format(DMY)),
                            style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { offset++ }, enabled = offset < 0) {
                            Icon(Icons.Filled.ChevronRight, contentDescription = tr("Nächste Woche"))
                        }
                    }
                }
                item(key = "chips") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatChip(trf("{0} Besprechungen", r.meetings.size))
                        StatChip(trf("{0} neue Aufgaben", r.newTasks.size))
                        StatChip(trf("{0} erledigt", r.doneTasks.size))
                        StatChip(trf("{0} überfällig", r.overdueTasks.size), warn = r.overdueTasks.isNotEmpty())
                        StatChip(trf("{0} Beschlüsse", r.decisions.size))
                    }
                }
                if (r.isEmpty) item(key = "empty") {
                    Text(tr("In dieser Woche gab es keine Besprechungen und nichts ist überfällig."),
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 24.dp))
                }
                if (r.meetings.isNotEmpty()) item(key = "meetings") {
                    BriefSection(tr("Besprechungen")) {
                        r.meetings.forEach { m ->
                            Text(
                                DecisionRegister.localDate(m.createdAt).format(DMY) + " · " + m.title,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .let { if (onOpenMeeting != null) it.clickable { onOpenMeeting(m.id) } else it }
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                }
                fun tasks(key: String, title: String, list: List<BriefTask>) {
                    if (list.isEmpty()) return
                    item(key = key) {
                        BriefSection("$title (${list.size})") {
                            list.take(30).forEach { t ->
                                Text("• " + t.text, style = MaterialTheme.typography.bodyMedium)
                                Text(listOf(openValue(t.owner), dueText(t), t.meetingTitle).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (t.overdue && key != "done") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    }
                }
                tasks("overdue", tr("Überfällige Aufgaben"), r.overdueTasks)
                tasks("new", tr("Neue Aufgaben"), r.newTasks)
                tasks("done", tr("Erledigte Aufgaben"), r.doneTasks)
                tasks("next", tr("In den nächsten 7 Tagen fällig"), r.dueNextWeek)
                val decisions = (r.decisions + r.overdueDecisions).distinctBy { it.meetingId + it.key }
                if (decisions.isNotEmpty()) item(key = "decisions") {
                    BriefSection(tr("Beschlüsse")) {
                        decisions.forEach { e ->
                            Text(
                                (if (e.overdue) "⚠ " else "• ") + e.text + " (" + e.date + ", " + decisionStatusLabel(e.status) +
                                    (if (e.due.isNotEmpty()) ", " + trf("Frist {0}", DecisionRegister.displayDate(e.due)) else "") + ")",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (e.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatChip(text: String, warn: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

// ---------------------------------------------------------------- Live-Hinweis zur Tagesordnung

/**
 * Aufnahmebildschirm: welche TOPs laut Live-Mitschrift schon besprochen wurden (dezent, abschaltbar). Zeigt die
 * noch offenen TOPs; [covered] aus [de.protokollki.assistent.AgendaCoverage].
 */
@Composable
fun LiveAgendaHint(agenda: List<String>, covered: Set<Int>) {
    if (agenda.isEmpty()) return
    val open = agenda.indices.filter { it !in covered }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 6.dp).testTag("liveAgenda")) {
        Text(
            if (open.isEmpty()) tr("Alle TOPs angesprochen")
            else trf("{0} von {1} TOPs angesprochen", covered.size, agenda.size),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.6f),
        )
        if (open.isNotEmpty()) {
            Text(
                trf("Noch offen: {0}", open.take(4).joinToString(", ") { "${it + 1}. ${agenda[it].take(28)}" } +
                    if (open.size > 4) " …" else ""),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.5f),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 40.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- Einstellungen

/** Einstellungen „Assistent“: Benachrichtigung vor Terminen, Wochenübersicht, Live-Hinweis zur Tagesordnung. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantSettingsGroup() {
    val context = LocalContext.current
    val s by de.protokollki.assistent.AssistantSettings.state.collectAsStateWithLifecycle()
    val calendarOn = de.protokollki.data.ComfortSettings.state.collectAsStateWithLifecycle().value.calendar
    var minutesMenu by remember { mutableStateOf(false) }
    var dayMenu by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    fun askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            !de.protokollki.ui.hasPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)) {
            notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val days = listOf(tr("Montag"), tr("Dienstag"), tr("Mittwoch"), tr("Donnerstag"), tr("Freitag"), tr("Samstag"), tr("Sonntag"))

    SettingsGroup(tr("Assistent")) {
        AssistantSwitch(
            title = tr("Vorbereitung vor Terminen"),
            text = if (calendarOn) tr("Vor dem nächsten Kalendertermin eine Benachrichtigung „Für die nächste Sitzung“: offene Punkte, Fristen und Vorschlag für die Tagesordnung.")
            else tr("Braucht „Kalender lesen“ (Komfort). Die Vorbereitung ist auch ohne Kalender im Reiter „Aufgaben“ erreichbar."),
            checked = s.briefingNotify,
            tag = "switchBriefing",
            onChange = { v -> de.protokollki.assistent.AssistantSettings.update { it.copy(briefingNotify = v) }; if (v) askNotifications() },
        )
        if (s.briefingNotify) {
            Box(Modifier.padding(start = 16.dp, bottom = 8.dp)) {
                TextButton(onClick = { minutesMenu = true }) { Text(trf("{0} Minuten vorher", s.briefingMinutes)) }
                DropdownMenu(expanded = minutesMenu, onDismissRequest = { minutesMenu = false }) {
                    de.protokollki.assistent.AssistantSettings.BRIEFING_MINUTES.forEach { m ->
                        DropdownMenuItem(text = { Text(trf("{0} Minuten vorher", m)) }, onClick = {
                            minutesMenu = false
                            de.protokollki.assistent.AssistantSettings.update { it.copy(briefingMinutes = m) }
                        })
                    }
                }
            }
        }
        AssistantSwitch(
            title = tr("Wochenübersicht"),
            text = tr("Einmal pro Woche eine Benachrichtigung „Diese Woche“: Besprechungen, erledigte, neue und überfällige Aufgaben, Beschlüsse."),
            checked = s.weekly,
            tag = "switchWeekly",
            onChange = { v -> de.protokollki.assistent.AssistantSettings.update { it.copy(weekly = v) }; if (v) askNotifications() },
        )
        if (s.weekly) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    TextButton(onClick = { dayMenu = true }) { Text(days[(s.weeklyDay - 1).coerceIn(0, 6)]) }
                    DropdownMenu(expanded = dayMenu, onDismissRequest = { dayMenu = false }) {
                        days.forEachIndexed { i, d ->
                            DropdownMenuItem(text = { Text(d) }, onClick = {
                                dayMenu = false
                                de.protokollki.assistent.AssistantSettings.update { it.copy(weeklyDay = i + 1) }
                            })
                        }
                    }
                }
                TextButton(onClick = { pickTime = true }) { Text(trf("Uhrzeit: {0}", de.protokollki.data.DueTasks.formatTime(s.weeklyMinutes))) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = {
                    if (!de.protokollki.assistent.AssistantReminders.notifyWeekly(context, force = true)) {
                        Toast.makeText(context, tr("Benachrichtigungen sind für Protokoll KI ausgeschaltet."), Toast.LENGTH_LONG).show()
                    }
                }) { Text(tr("Jetzt anzeigen")) }
            }
        }
        AssistantSwitch(
            title = tr("Live-Hinweis zur Tagesordnung"),
            text = tr("Während der Aufnahme mit Live-Mitschrift dezent zeigen, welche TOPs schon angesprochen wurden (Stichwort-Abgleich)."),
            checked = s.liveAgenda,
            tag = "switchLiveAgenda",
            onChange = { v -> de.protokollki.assistent.AssistantSettings.update { it.copy(liveAgenda = v) } },
        )
    }

    if (pickTime) {
        val state = androidx.compose.material3.rememberTimePickerState(initialHour = s.weeklyMinutes / 60, initialMinute = s.weeklyMinutes % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            title = { Text(tr("Uhrzeit der Wochenübersicht")) },
            text = { androidx.compose.material3.TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    de.protokollki.assistent.AssistantSettings.update { it.copy(weeklyMinutes = state.hour * 60 + state.minute) }
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text(tr("Abbrechen")) } },
        )
    }
}

@Composable
private fun AssistantSwitch(title: String, text: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag(tag))
    }
}
