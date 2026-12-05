package de.protokollki.ui.screens

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Topic
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import de.protokollki.data.Meeting
import de.protokollki.data.Segment
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic as TopicData
import de.protokollki.data.MeetingRepository
import de.protokollki.ui.components.DueState
import de.protokollki.ui.components.EmptyState
import de.protokollki.ui.components.SourceChip
import de.protokollki.ui.components.EvidenceMarks
import de.protokollki.ui.components.numberedSentences
import de.protokollki.ui.components.dueState
import de.protokollki.ui.components.formatDateShort
import de.protokollki.ui.components.isOpenValue
import de.protokollki.ui.components.SectionHeader
import de.protokollki.ui.components.SpeakerAvatar
import de.protokollki.ui.components.formatDuration
import de.protokollki.ui.theme.WarningAmber
import de.protokollki.ui.theme.speakerColor
import de.protokollki.ui.theme.successColor

private val ItemPadding = Modifier.padding(horizontal = 16.dp)

// ================================================================ Zusammenfassung

fun LazyListScope.summaryItems(
    m: Meeting,
    canGenerate: Boolean,
    onGenerate: () -> Unit,
    onCite: (Int) -> Unit = {},
    onEditAgenda: (() -> Unit)? = null,
    onOpenMindmap: (() -> Unit)? = null,
    onEdit: ((EditRequest) -> Unit)? = null,
    evidence: Map<String, List<List<Int>?>> = emptyMap(),
) {
    val s = m.summary
    if (m.agenda.isNotEmpty()) {
        item(key = "agenda") { AgendaCard(m.agenda, onEditAgenda) }
    }
    if (s.isEmpty) {
        item(key = "sumEmpty") {
            EmptyState(
                icon = Icons.Filled.AutoAwesome,
                title = if (m.isBusy) tr("Protokoll wird erstellt …") else tr("Noch keine Zusammenfassung"),
                message = when {
                    m.isBusy -> tr("Die KI arbeitet gerade offline auf Ihrem Gerät. Das Ergebnis erscheint hier automatisch.")
                    m.segments.isEmpty() -> tr("Sobald das Transkript fertig ist, entsteht hier das Ergebnisprotokoll mit Themen, Beschlüssen und offenen Punkten.")
                    else -> tr("Für diese Besprechung gibt es noch kein Ergebnisprotokoll.")
                },
                action = if (canGenerate && m.segments.isNotEmpty() && !m.isBusy) {
                    {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            FilledTonalButton(onClick = onGenerate) {
                                Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(tr("Zusammenfassung erstellen"))
                            }
                            if (onEdit != null) {
                                TextButton(onClick = { onEdit(EditRequest.Overview) }) { Text(tr("Selbst schreiben")) }
                            }
                        }
                    }
                } else if (onEdit != null && !m.isBusy && m.segments.isNotEmpty()) {
                    { TextButton(onClick = { onEdit(EditRequest.Overview) }) { Text(tr("Selbst schreiben")) } }
                } else null,
            )
        }
        return
    }

    if (s.overview.isNotBlank()) {
        item(key = "overview") {
            OverviewCard(s.overview, s.overviewEdited, onEdit?.let { e -> { e(EditRequest.Overview) } }, evidence["o"]) {
                EvidenceMarks(m, "o", evidence["o"], -1, onCite, numbered = true, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
    if (onOpenMindmap != null && !de.protokollki.export.MindmapModel.from(m).isEmpty) {
        item(key = "mindmap") {
            Row(ItemPadding.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = onOpenMindmap) {
                    Icon(Icons.Filled.AccountTree, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Als Mindmap anzeigen"))
                }
            }
        }
    }
    if (s.topics.isNotEmpty()) {
        item(key = "topicsHeader") {
            SectionHeader(tr("Themen"), icon = Icons.Filled.Topic, modifier = ItemPadding.padding(top = 12.dp))
        }
        itemsIndexed(s.topics, key = { i, _ -> "topic_$i" }) { i, t ->
            TopicCard(i + 1, t, m, onCite, onEdit?.let { e -> { e(EditRequest.TopicEdit(i)) } }, evidence, "t$i.")
        }
    }
    if (s.decisions.isNotEmpty()) {
        item(key = "decHeader") {
            SectionHeader(
                tr("Beschlüsse"), icon = Icons.Filled.Gavel, modifier = ItemPadding.padding(top = 12.dp),
                trailing = sectionEdit(s.decisionsEdited, tr("Beschlüsse bearbeiten"), onEdit?.let { e -> { e(EditRequest.Decisions) } }),
            )
        }
        item(key = "decisions") {
            NumberedCard(s.decisions, MaterialTheme.colorScheme.primary, s.decisionRefs, m, onCite, evidence, "d")
        }
    }
    if (s.openPoints.isNotEmpty()) {
        item(key = "openHeader") {
            SectionHeader(
                tr("Offene Punkte"), icon = Icons.Filled.Flag, modifier = ItemPadding.padding(top = 12.dp),
                trailing = sectionEdit(s.openPointsEdited, tr("Offene Punkte bearbeiten"), onEdit?.let { e -> { e(EditRequest.OpenPoints) } }),
            )
        }
        item(key = "openPoints") {
            BulletCard(s.openPoints, MaterialTheme.colorScheme.tertiary, s.openPointRefs, m, onCite, evidence, "p")
        }
    }
    if (onEdit != null) {
        item(key = "protocolAdd") { ProtocolAddRow(s.decisions.isEmpty(), s.openPoints.isEmpty(), onEdit) }
    }
}

@Composable
private fun OverviewCard(
    text: String,
    edited: Boolean = false,
    onEdit: (() -> Unit)? = null,
    sentences: List<List<Int>?>? = null,
    marks: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = ItemPadding
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    listOf(cs.primaryContainer, cs.secondaryContainer.copy(alpha = 0.7f))
                )
            )
            .padding(20.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.AutoAwesome, contentDescription = null,
                    tint = cs.onPrimaryContainer, modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    tr("Überblick"),
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onPrimaryContainer,
                    modifier = Modifier.weight(1f),
                )
                if (edited) EditedMark()
                if (onEdit != null) EditIcon(tr("Überblick bearbeiten"), onEdit)
            }
            Spacer(Modifier.height(10.dp))
            // hochgestellte Satznummern passen zu den Belegmarken darunter
            Text(numberedSentences(text, sentences),
                style = MaterialTheme.typography.bodyLarge, color = cs.onPrimaryContainer)
            marks()
        }
    }
}

@Composable
private fun TopicCard(
    number: Int,
    topic: TopicData,
    m: Meeting,
    onCite: (Int) -> Unit,
    onEdit: (() -> Unit)? = null,
    evidence: Map<String, List<List<Int>?>> = emptyMap(),
    keyPrefix: String = "",
) {
    val cs = MaterialTheme.colorScheme
    Card(
        modifier = ItemPadding.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(cs.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "$number",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSecondaryContainer,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(topic.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (topic.edited) EditedMark()
                if (onEdit != null) EditIcon(tr("Thema bearbeiten"), onEdit)
            }
            if (topic.points.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                topic.points.forEachIndexed { i, p ->
                    BulletLine(p, cs.secondary) { EvidenceMarks(m, "$keyPrefix$i", evidence["$keyPrefix$i"], topic.refAt(i), onCite) }
                }
            }
        }
    }
}

@Composable
private fun BulletLine(text: String, dot: Color, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .padding(top = 9.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(dot)
        )
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Box(Modifier.padding(start = 6.dp, top = 1.dp)) { trailing() }
    }
}

@Composable
private fun NumberedCard(
    lines: List<String>,
    accent: Color,
    refs: List<Int> = emptyList(),
    m: Meeting? = null,
    onCite: (Int) -> Unit = {},
    evidence: Map<String, List<List<Int>?>> = emptyMap(),
    keyPrefix: String = "",
) {
    Card(
        modifier = ItemPadding.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            lines.forEachIndexed { i, line ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${i + 1}",
                            style = MaterialTheme.typography.labelMedium,
                            color = accent,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        line,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f).padding(top = 2.dp),
                    )
                    if (m != null) {
                        Box(Modifier.padding(start = 6.dp, top = 3.dp)) {
                            EvidenceMarks(m, "$keyPrefix$i", evidence["$keyPrefix$i"], refs.getOrElse(i) { -1 }, onCite)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BulletCard(
    lines: List<String>,
    accent: Color,
    refs: List<Int> = emptyList(),
    m: Meeting? = null,
    onCite: (Int) -> Unit = {},
    evidence: Map<String, List<List<Int>?>> = emptyMap(),
    keyPrefix: String = "",
) {
    Card(
        modifier = ItemPadding.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp)) {
            lines.forEachIndexed { i, line ->
                BulletLine(line, accent) {
                    if (m != null) EvidenceMarks(m, "$keyPrefix$i", evidence["$keyPrefix$i"], refs.getOrElse(i) { -1 }, onCite)
                }
            }
        }
    }
}

// ================================================================ Transkript

fun LazyListScope.transcriptItems(
    m: Meeting,
    activeIndex: Int,
    verbatim: Boolean,
    onSeek: (Segment) -> Unit,
    onLongPress: (Int) -> Unit,
    notes: Map<Int, List<de.protokollki.data.MeetingNote>> = emptyMap(),
    noteCtrl: NoteController? = null,
    onReplace: (() -> Unit)? = null,
) {
    if (m.segments.isEmpty()) {
        item(key = "trEmpty") {
            EmptyState(
                icon = Icons.Filled.Forum,
                title = if (m.isBusy) tr("Transkript entsteht …") else tr("Noch kein Transkript"),
                message = if (m.isBusy) tr("Die Sprache wird gerade offline in Text umgewandelt.")
                else tr("Verarbeiten Sie die Aufnahme, um ein Transkript mit Sprechern zu erhalten."),
            )
        }
        return
    }
    val imported = m.importedFrom != null
    val marked = m.highlightedSegmentIndices()
    item(key = "trHint") {
        Row(
            modifier = ItemPadding.padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.GraphicEq, contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (imported) trf("Originaltext · {0} Absätze · importiert aus {1}", m.segments.size, m.importedFrom)
                else (if (verbatim) tr("Wortprotokoll · ") else "") + trf("{0} Redebeiträge · ", m.segments.size) +
                    (when (marked.size) {
                        0 -> ""
                        1 -> tr("1 markierte Stelle · ")
                        else -> trf("{0} markierte Stellen · ", marked.size)
                    }) +
                    tr("Tippen zum Abspielen, lange drücken zum Bearbeiten"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (onReplace != null) EditIcon(tr("Überall ersetzen"), onReplace, Icons.Filled.FindReplace)
        }
    }
    itemsIndexed(m.segments, key = { i, _ -> "seg_$i" }) { i, seg ->
        val prev = m.segments.getOrNull(i - 1)
        val newSpeaker = prev == null || prev.speakerId != seg.speakerId
        // Notizen und Fotos stehen im selben Listenelement unter ihrem Beitrag (Sprungziele zählen Elemente)
        Column {
            if (imported) {
                PlainParagraphRow(text = seg.text, active = i == activeIndex, edited = seg.edited, onLongClick = { onLongPress(i) })
            } else {
                SegmentRow(
                    segment = seg,
                    name = m.speakerName(seg.speakerId),
                    showHeader = newSpeaker,
                    active = i == activeIndex,
                    verbatim = verbatim,
                    marked = i in marked,
                    edited = seg.edited,
                    onClick = { onSeek(seg) },
                    onLongClick = { onLongPress(i) },
                )
            }
            notes[i]?.forEach { n ->
                NoteRow(m, n, noteCtrl, onJump = null, modifier = Modifier.padding(start = 56.dp, end = 16.dp, top = 4.dp))
            }
        }
    }
}

/** Absatz eines importierten Protokolls: ohne Sprecher, Avatar und Zeitstempel. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlainParagraphRow(text: String, active: Boolean, edited: Boolean = false, onLongClick: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        if (active) cs.primary.copy(alpha = 0.10f) else Color.Transparent, label = "paraBg"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .combinedClickable(onClick = {}, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text.trim(),
            style = MaterialTheme.typography.bodyLarge,
            color = cs.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (edited) EditedMark(Modifier.padding(start = 6.dp, top = 2.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SegmentRow(
    segment: Segment,
    name: String,
    showHeader: Boolean,
    active: Boolean,
    verbatim: Boolean,
    marked: Boolean,
    edited: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val color = speakerColor(segment.speakerId)
    val bg by animateColorAsState(
        if (active) color.copy(alpha = 0.14f) else Color.Transparent, label = "segBg"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .padding(top = if (showHeader) 10.dp else 0.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(36.dp)) {
            if (showHeader) SpeakerAvatar(name = name, id = segment.speakerId, size = 34.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (showHeader) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleSmall,
                        color = color,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        formatDuration(segment.start),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(2.dp))
            }
            Text(
                segment.text.trim(),
                style = if (verbatim) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                color = if (active) cs.onSurface else cs.onSurface.copy(alpha = 0.92f),
            )
        }
        if (edited) {
            Spacer(Modifier.width(6.dp))
            EditedMark(Modifier.padding(top = 2.dp))
        }
        if (marked) {
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Filled.Bookmark,
                contentDescription = tr("Während der Aufnahme markiert"),
                tint = WarningAmber,
                modifier = Modifier.padding(top = 2.dp).size(18.dp),
            )
        }
    }
}

// ================================================================ Aufgaben

fun LazyListScope.taskItems(
    m: Meeting,
    onToggle: (Int) -> Unit,
    onCite: (Int) -> Unit = {},
    onOpenMeeting: (String) -> Unit = {},
    onEdit: ((EditRequest) -> Unit)? = null,
    evidence: Map<String, List<List<Int>?>> = emptyMap(),
) {
    if (m.followUps.isNotEmpty()) {
        item(key = "followUps") { FollowUpCard(m, onCite, onOpenMeeting) }
    }
    if (m.tasks.isEmpty() && m.followUps.isNotEmpty()) {
        item(key = "taskNone") {
            Text(
                if (m.isBusy) tr("Neue Aufgaben werden ermittelt …")
                else tr("In dieser Besprechung wurden keine neuen Aufgaben vereinbart."),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = ItemPadding.padding(top = 8.dp),
            )
        }
        if (onEdit != null) item(key = "taskAdd") { AddTaskButton(onEdit) }
        return
    }
    if (m.tasks.isEmpty()) {
        item(key = "taskEmpty") {
            EmptyState(
                icon = Icons.Filled.TaskAlt,
                title = if (m.isBusy) tr("Aufgaben werden ermittelt …") else tr("Keine Aufgaben erkannt"),
                message = if (m.isBusy) tr("Die KI sucht im Gespräch nach Vereinbarungen: wer macht was bis wann.")
                else tr("In dieser Besprechung wurden keine konkreten Aufgaben vereinbart."),
            )
        }
        if (onEdit != null) item(key = "taskAdd") { AddTaskButton(onEdit) }
        return
    }
    item(key = "taskProgress") {
        val done = m.tasks.count { it.done }
        val total = m.tasks.size
        Column(ItemPadding.padding(bottom = 4.dp, top = if (m.followUps.isNotEmpty()) 12.dp else 0.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    trf("{0} von {1} erledigt", done, total),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${if (total == 0) 0 else done * 100 / total} %",
                    style = MaterialTheme.typography.labelLarge,
                    color = successColor(),
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else done.toFloat() / total },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = successColor(),
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                strokeCap = StrokeCap.Round,
            )
        }
    }
    itemsIndexed(m.tasks, key = { i, _ -> "task_$i" }) { i, t ->
        TaskCard(task = t, onToggle = { onToggle(i) }, onEdit = onEdit?.let { e -> { e(EditRequest.TaskEdit(t.id)) } }) {
            EvidenceMarks(m, "a$i", evidence["a$i"], t.ref, onCite)
        }
    }
    if (onEdit != null) item(key = "taskAdd") { AddTaskButton(onEdit) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TaskCard(
    task: TaskItem,
    onToggle: () -> Unit,
    onEdit: (() -> Unit)? = null,
    source: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Card(
        onClick = onToggle,
        modifier = ItemPadding.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (task.done) cs.surfaceContainerLow else cs.surfaceContainerLowest
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (task.done) 0.dp else 1.dp),
    ) {
        Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 14.dp)) {
            Checkbox(checked = task.done, onCheckedChange = { onToggle() })
            Column(Modifier.weight(1f).padding(top = 12.dp)) {
                Text(
                    task.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (task.done) cs.onSurfaceVariant else cs.onSurface,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null,
                )
                val note = task.doneNote
                if (task.done && !note.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.CheckCircle, contentDescription = null,
                            tint = successColor(), modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            note,
                            style = MaterialTheme.typography.bodySmall,
                            color = successColor(),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MiniChip(
                        icon = Icons.Filled.Person,
                        text = if (isOpenValue(task.owner)) tr("Verantwortlich: offen") else task.owner,
                        muted = isOpenValue(task.owner),
                    )
                    DueChip(task.due, done = task.done)
                    Box(Modifier.align(Alignment.CenterVertically)) { source() }
                    if (task.edited) EditedMark(Modifier.align(Alignment.CenterVertically))
                }
            }
            if (onEdit != null) Box(Modifier.padding(top = 4.dp)) { EditIcon(tr("Aufgabe bearbeiten"), onEdit) }
        }
    }
}

@Composable
private fun MiniChip(icon: ImageVector, text: String, muted: Boolean) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(50),
        color = if (muted) cs.surfaceContainerHigh else cs.primaryContainer.copy(alpha = 0.7f),
        contentColor = if (muted) cs.onSurfaceVariant else cs.onPrimaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(4.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** Termin-Chip; überfällige Termine rot, bald fällige orange. */
@Composable
fun DueChip(due: String, done: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    if (isOpenValue(due)) {
        MiniChip(icon = Icons.Filled.CalendarToday, text = tr("Termin: offen"), muted = true)
        return
    }
    val state = if (done) DueState.NONE else dueState(due)
    val (bg, fg) = when (state) {
        DueState.OVERDUE -> cs.errorContainer to cs.onErrorContainer
        DueState.TODAY, DueState.SOON -> WarningAmber.copy(alpha = 0.16f) to WarningAmber
        else -> cs.primaryContainer.copy(alpha = 0.7f) to cs.onPrimaryContainer
    }
    val label = when (state) {
        DueState.OVERDUE -> trf("Überfällig · {0}", due)
        DueState.TODAY -> trf("Heute · {0}", due)
        else -> due
    }
    Surface(shape = RoundedCornerShape(50), color = bg, contentColor = fg) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (state == DueState.OVERDUE) Icons.Filled.Schedule else Icons.Filled.CalendarToday,
                contentDescription = null, modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

// ================================================================ Tagesordnung

@Composable
private fun AgendaCard(agenda: List<String>, onEdit: (() -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    Card(
        modifier = ItemPadding.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow),
    ) {
        Column(Modifier.padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.FormatListNumbered, contentDescription = null,
                    tint = cs.primary, modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    tr("Tagesordnung"),
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.primary,
                    modifier = Modifier.weight(1f),
                )
                if (onEdit != null) {
                    TextButton(onClick = onEdit) {
                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Bearbeiten"))
                    }
                } else {
                    Spacer(Modifier.height(40.dp))
                }
            }
            agenda.forEachIndexed { i, top ->
                Row(Modifier.padding(vertical = 3.dp, horizontal = 2.dp), verticalAlignment = Alignment.Top) {
                    Text(
                        "TOP ${i + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.width(52.dp).padding(top = 2.dp),
                    )
                    Text(top, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

// ================================================================ Aufgaben aus früheren Besprechungen

@Composable
private fun FollowUpCard(m: Meeting, onCite: (Int) -> Unit, onOpenMeeting: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val success = successColor()
    Card(
        modifier = ItemPadding.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(vertical = 12.dp)) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.History, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    tr("Aus früheren Besprechungen"),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                val doneCount = m.followUps.count { it.done }
                Text(
                    trf("{0} von {1} erledigt", doneCount, m.followUps.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            m.followUps.forEach { fu ->
                val origin = MeetingRepository.get(fu.meetingId)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = origin != null) { onOpenMeeting(fu.meetingId) }
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        if (fu.done) Icons.Filled.CheckCircle else Icons.Filled.Schedule,
                        contentDescription = if (fu.done) tr("erledigt") else tr("offen"),
                        tint = if (fu.done) success else WarningAmber,
                        modifier = Modifier.padding(top = 2.dp).size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            fu.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (fu.done) cs.onSurfaceVariant else cs.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        val owner = if (isOpenValue(fu.owner)) "" else "${fu.owner} · "
                        val from = if (origin != null) trf("aus „{0}“ vom {1}", origin.title, formatDateShort(origin.createdAt))
                        else tr("aus einer gelöschten Besprechung")
                        Text(
                            (if (fu.done) tr("✓ erledigt · ") else tr("offen · ")) + owner + from,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (fu.done) success else cs.onSurfaceVariant,
                        )
                    }
                    Box(Modifier.padding(start = 6.dp, top = 1.dp)) { SourceChip(m, fu.ref, onCite) }
                }
            }
        }
    }
}

// ================================================================ Bearbeiten (Knöpfe)

/** Kleiner Bearbeiten-Knopf in Kartenköpfen. */
@Composable
private fun EditIcon(description: String, onClick: () -> Unit, icon: ImageVector = Icons.Filled.Edit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Kopfzeilen-Ergänzung für Beschlüsse/offene Punkte: Merker und Bearbeiten-Knopf. */
private fun sectionEdit(edited: Boolean, description: String, onEdit: (() -> Unit)?): (@Composable () -> Unit)? {
    if (!edited && onEdit == null) return null
    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (edited) EditedMark()
            if (onEdit != null) EditIcon(description, onEdit)
        }
    }
    return content
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProtocolAddRow(noDecisions: Boolean, noOpenPoints: Boolean, onEdit: (EditRequest) -> Unit) {
    FlowRow(ItemPadding.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { onEdit(EditRequest.TopicEdit(-1)) }) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(tr("Thema hinzufügen"))
        }
        if (noDecisions) TextButton(onClick = { onEdit(EditRequest.Decisions) }) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(tr("Beschluss hinzufügen"))
        }
        if (noOpenPoints) TextButton(onClick = { onEdit(EditRequest.OpenPoints) }) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(tr("Offenen Punkt hinzufügen"))
        }
    }
}

@Composable
private fun AddTaskButton(onEdit: (EditRequest) -> Unit) {
    Row(ItemPadding.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        OutlinedButton(onClick = { onEdit(EditRequest.TaskEdit(null)) }) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Aufgabe hinzufügen"))
        }
    }
}
