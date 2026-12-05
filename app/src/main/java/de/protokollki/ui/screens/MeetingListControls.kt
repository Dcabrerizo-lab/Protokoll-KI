package de.protokollki.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.filled.Folder
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.protokollki.data.ComfortSettings
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingFilter
import de.protokollki.data.MeetingPeriod
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingSort
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateStore
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import kotlinx.coroutines.flow.MutableStateFlow

/** Filter der Besprechungsliste (bleibt beim Wechsel zwischen Bildschirmen erhalten, nicht über einen Neustart). */
object MeetingListState {
    val filter = MutableStateFlow(MeetingFilter())
}

/** Anzeigename eines Vorlagen-Schlüssels ([MeetingFilter.templateKey]). */
internal fun templateKeyLabel(key: String): String =
    if (key.startsWith("custom:")) TemplateStore.find(key.removePrefix("custom:"))?.name ?: tr("Eigene Vorlage")
    else tr(ProtocolTemplate.of(key).label)

/**
 * Sortierung und Filterchips über der Besprechungsliste: Schlagwort, Vorlage, Person/Sprecher, Zeitraum,
 * „Offene Aufgaben“. Chips ohne Auswahlmöglichkeit (z. B. noch keine Schlagworte) werden ausgeblendet.
 */
@Composable
fun MeetingListControls(meetings: List<Meeting>, filter: MeetingFilter, sort: MeetingSort, shown: Int) {
    val tags = remember(meetings) { MeetingFilter.allTags(meetings) }
    val people = remember(meetings) { MeetingFilter.allPeople(meetings) }
    val templates = remember(meetings) { MeetingFilter.usedTemplates(meetings) }
    fun set(f: MeetingFilter) { MeetingListState.filter.value = f }

    Column(Modifier.fillMaxWidth().testTag("meetingListControls")) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChoiceChip(
                icon = Icons.AutoMirrored.Filled.Sort,
                label = tr(sort.label),
                selected = sort != MeetingSort.NEWEST,
                options = MeetingSort.entries.map { it.name to tr(it.label) },
                current = sort.name,
                allLabel = null,
                onPick = { v -> ComfortSettings.update { it.copy(listSort = MeetingSort.of(v)) } },
            )
            if (tags.isNotEmpty() || filter.tag != null) {
                ChoiceChip(
                    icon = Icons.AutoMirrored.Filled.Label,
                    label = filter.tag ?: tr("Schlagwort"),
                    selected = filter.tag != null,
                    options = tags.map { it to it },
                    current = filter.tag,
                    allLabel = tr("Alle Schlagworte"),
                    onPick = { set(filter.copy(tag = it)) },
                )
            }
            if (templates.size > 1 || filter.template != null) {
                ChoiceChip(
                    icon = Icons.Filled.Description,
                    label = filter.template?.let { templateKeyLabel(it) } ?: tr("Vorlage"),
                    selected = filter.template != null,
                    options = templates.map { it to templateKeyLabel(it) },
                    current = filter.template,
                    allLabel = tr("Alle Vorlagen"),
                    onPick = { set(filter.copy(template = it)) },
                )
            }
            if (people.isNotEmpty() || filter.person != null) {
                ChoiceChip(
                    icon = Icons.Filled.Person,
                    label = filter.person ?: tr("Person"),
                    selected = filter.person != null,
                    options = people.take(40).map { it to it },
                    current = filter.person,
                    allLabel = tr("Alle Personen"),
                    onPick = { set(filter.copy(person = it)) },
                )
            }
            val folders = de.protokollki.data.FolderStore.folders.collectAsState().value
            if (folders.isNotEmpty() || filter.folderId != null) {
                ChoiceChip(
                    icon = Icons.Filled.Folder,
                    label = filter.folderId?.let { id -> if (id.isEmpty()) tr("Ohne Ordner") else folders.firstOrNull { it.id == id }?.name } ?: tr("Ordner"),
                    selected = filter.folderId != null,
                    options = listOf("" to tr("Ohne Ordner")) + de.protokollki.data.Folders.sorted(folders).map { it.id to it.name },
                    current = filter.folderId,
                    allLabel = tr("Alle Ordner"),
                    onPick = { set(filter.copy(folderId = it)) },
                )
            }
            ChoiceChip(
                icon = Icons.Filled.DateRange,
                label = if (filter.period == MeetingPeriod.ALL) tr("Zeitraum") else tr(filter.period.label),
                selected = filter.period != MeetingPeriod.ALL,
                options = MeetingPeriod.entries.filter { it != MeetingPeriod.ALL }.map { it.name to tr(it.label) },
                current = filter.period.name.takeIf { filter.period != MeetingPeriod.ALL },
                allLabel = tr(MeetingPeriod.ALL.label),
                onPick = { v -> set(filter.copy(period = MeetingPeriod.entries.firstOrNull { it.name == v } ?: MeetingPeriod.ALL)) },
            )
            FilterChip(
                selected = filter.openTasks,
                onClick = { set(filter.copy(openTasks = !filter.openTasks)) },
                label = { Text(tr("Offene Aufgaben")) },
                leadingIcon = {
                    Icon(
                        if (filter.openTasks) Icons.Filled.Check else Icons.Filled.TaskAlt,
                        contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize),
                    )
                },
            )
        }
        if (filter.isActive) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                Text(
                    trf("{0} von {1} Besprechungen", shown, meetings.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { set(MeetingFilter()) }) {
                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr("Filter zurücksetzen"))
                }
            }
        }
    }
}

/** Chip mit Auswahlmenü; [allLabel] = Eintrag „alle“ (setzt den Filter zurück), null = keiner. */
@Composable
private fun ChoiceChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    options: List<Pair<String, String>>,
    current: String?,
    allLabel: String?,
    onPick: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected,
            onClick = { open = true },
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (allLabel != null) {
                DropdownMenuItem(
                    text = { Text(allLabel) },
                    leadingIcon = { if (current == null) Icon(Icons.Filled.Check, contentDescription = null) },
                    onClick = { open = false; onPick(null) },
                )
                HorizontalDivider()
            }
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { if (value == current) Icon(Icons.Filled.Check, contentDescription = null) },
                    onClick = { open = false; onPick(value) },
                )
            }
        }
    }
}

/** Leere Liste wegen Filter. */
@Composable
fun FilteredEmpty(onReset: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(tr("Keine Besprechung passt zum Filter"), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onReset) { Text(tr("Filter zurücksetzen")) }
    }
}

/** Schlagworte einer Besprechung als kleine Marken (Karte in der Liste). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagMarks(tags: List<String>, modifier: Modifier = Modifier) {
    if (tags.isEmpty()) return
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        tags.take(4).forEach { t ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text("# $t", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), maxLines = 1)
            }
        }
        if (tags.size > 4) Text("+${tags.size - 4}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Langer Druck auf eine Besprechung: Schlagworte bearbeiten (Vorschläge aus anderen Besprechungen) oder löschen.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MeetingActionsSheet(meeting: Meeting, allMeetings: List<Meeting>, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = allMeetings.firstOrNull { it.id == meeting.id } ?: meeting
    val suggestions = remember(allMeetings, current.tags) {
        MeetingFilter.allTags(allMeetings).filter { s -> current.tags.none { it.equals(s, true) } }.take(12)
    }
    fun setTags(list: List<String>) {
        MeetingRepository.update(meeting.id) { it.copy(tags = MeetingFilter.cleanTags(list)) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
        ) {
            Text(
                current.title.ifBlank { tr("Besprechung") },
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(tr("Schlagworte"), style = MaterialTheme.typography.titleSmall)
            }
            Text(
                tr("Zum Ordnen und Filtern, z. B. Fall, Team, Projekt oder Gremium. Bleibt auf diesem Gerät."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            TermChipsEditor(
                terms = current.tags,
                onChange = { setTags(it) },
                placeholder = tr("Schlagwort hinzufügen (mehrere mit Komma)"),
            )
            if (suggestions.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    suggestions.forEach { s ->
                        SuggestionChip(onClick = { setTags(current.tags + s) }, label = { Text("+ $s") })
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            // Ordner (Klient, Patient, Gremium, Projekt): verschieben (FolderScreen.kt)
            var moveFolder by remember { mutableStateOf(false) }
            if (moveFolder) MoveToFolderDialog(current, onDismiss = { moveFolder = false })
            TextButton(onClick = { moveFolder = true }) {
                Icon(Icons.Filled.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(de.protokollki.data.FolderStore.get(current.folderId)?.let { trf("Ordner: {0}", it.name) } ?: tr("In Ordner verschieben"))
            }
            Spacer(Modifier.height(4.dp))
            HorizontalDivider()
            TextButton(
                onClick = onDelete,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text(tr("Besprechung löschen"), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
