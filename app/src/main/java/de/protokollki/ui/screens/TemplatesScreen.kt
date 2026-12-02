package de.protokollki.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.AppSettings
import de.protokollki.data.Branche
import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateSection
import de.protokollki.data.TemplateStore

/**
 * Einstellungen → Eigene Vorlagen: Liste (Bearbeiten, Duplizieren, Reihenfolge, Löschen, als Standard),
 * Anlegen leer oder als Kopie einer eingebauten Vorlage; Editor als Vollbild-Dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplatesScreen(onBack: () -> Unit) {
    val templates by TemplateStore.templates.collectAsStateWithLifecycle()
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var editing by remember { mutableStateOf<CustomTemplate?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var choosingStart by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CustomTemplate?>(null) }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LargeTopAppBar(
                title = { Text("Eigene Vorlagen") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { choosingStart = true },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Neue Vorlage") },
                modifier = Modifier.testTag("newTemplate"),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 96.dp,
                start = 16.dp, end = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "intro") {
                Text(
                    "Eigene Gliederung für Ihre Protokolle: Abschnitte mit Überschrift und kurzem Hinweis, was hinein soll. " +
                        "Eigene Vorlagen erscheinen bei der Vorlagenwahl unter den eingebauten.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            if (templates.isEmpty()) {
                item(key = "empty") {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Noch keine eigene Vorlage. Tippen Sie auf „Neue Vorlage“ – leer oder als Kopie einer eingebauten Vorlage.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
            itemsIndexed(templates, key = { _, t -> t.id }) { i, t ->
                TemplateRow(
                    template = t,
                    isDefault = settings.defaultCustomTemplateId == t.id,
                    canUp = i > 0,
                    canDown = i < templates.lastIndex,
                    onEdit = { isNew = false; editing = t },
                    onDuplicate = { TemplateStore.duplicate(t.id) },
                    onMove = { d -> TemplateStore.move(t.id, d) },
                    onDefault = { AppSettings.update { it.withDefault(de.protokollki.data.TemplateChoice.of(t)) } },
                    onDelete = { deleting = t },
                )
            }
        }
    }

    if (choosingStart) {
        AlertDialog(
            onDismissRequest = { choosingStart = false },
            title = { Text("Neue Vorlage") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TextButton(onClick = {
                        choosingStart = false; isNew = true
                        editing = CustomTemplate(name = "", sections = listOf(TemplateSection("")),
                            branche = settings.branche.takeIf { it != Branche.ALLGEMEIN })
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text("Leere Vorlage", modifier = Modifier.fillMaxWidth())
                    }
                    HorizontalDivider()
                    Text(
                        "Als Kopie übernehmen:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp, start = 12.dp),
                    )
                    ProtocolTemplate.entries.forEach { b ->
                        TextButton(onClick = {
                            choosingStart = false; isNew = true
                            editing = CustomTemplate.fromBuiltin(b)
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(b.label, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosingStart = false }) { Text("Abbrechen") } },
        )
    }

    deleting?.let { t ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Vorlage löschen?") },
            text = {
                Text("„${t.name}“ wird gelöscht. Besprechungen mit dieser Vorlage verwenden danach die Vorlage „Allgemein“.")
            },
            confirmButton = {
                TextButton(onClick = {
                    TemplateStore.delete(t.id)
                    if (AppSettings.state.value.defaultCustomTemplateId == t.id) {
                        AppSettings.update { it.copy(defaultCustomTemplateId = null) }
                    }
                    deleting = null
                }) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Abbrechen") } },
        )
    }

    editing?.let { t ->
        TemplateEditor(
            initial = t,
            isNew = isNew,
            onSave = { saved -> TemplateStore.save(saved); editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun TemplateRow(
    template: CustomTemplate,
    isDefault: Boolean,
    canUp: Boolean,
    canDown: Boolean,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onMove: (Int) -> Unit,
    onDefault: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Surface(
        onClick = onEdit,
        shape = RoundedCornerShape(18.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Tune, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(template.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    template.summaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                val n = template.usedSections.size
                val extra = listOfNotNull(
                    if (n == 1) "1 Abschnitt" else "$n Abschnitte",
                    template.branche?.label,
                    "Standard".takeIf { isDefault },
                )
                Text(extra.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = cs.primary)
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Aktionen für ${template.name}")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Bearbeiten") }, leadingIcon = { Icon(Icons.Filled.Edit, null) },
                        onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("Duplizieren") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                        onClick = { menu = false; onDuplicate() })
                    if (canUp) DropdownMenuItem(text = { Text("Nach oben") }, leadingIcon = { Icon(Icons.Filled.ArrowUpward, null) },
                        onClick = { menu = false; onMove(-1) })
                    if (canDown) DropdownMenuItem(text = { Text("Nach unten") }, leadingIcon = { Icon(Icons.Filled.ArrowDownward, null) },
                        onClick = { menu = false; onMove(1) })
                    if (!isDefault) DropdownMenuItem(text = { Text("Als Standardvorlage") }, leadingIcon = { Icon(Icons.Filled.Star, null) },
                        onClick = { menu = false; onDefault() })
                    DropdownMenuItem(text = { Text("Löschen") }, leadingIcon = { Icon(Icons.Filled.Delete, null) },
                        onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

/** Editor einer eigenen Vorlage als Vollbild-Dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TemplateEditor(
    initial: CustomTemplate,
    isNew: Boolean,
    onSave: (CustomTemplate) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var description by remember { mutableStateOf(initial.description) }
    var docTitle by remember { mutableStateOf(initial.documentTitle) }
    val titles = remember { mutableStateListOf<String>().apply { addAll(initial.sections.map { it.title }) } }
    val hints = remember { mutableStateListOf<String>().apply { addAll(initial.sections.map { it.hint }) } }
    var participants by remember { mutableStateOf(initial.showParticipants) }
    var withSignatures by remember { mutableStateOf(initial.signatures.isNotEmpty()) }
    var signatures by remember {
        mutableStateOf(initial.signatures.ifEmpty { listOf("Protokollführung", "Leitung") }.joinToString(", "))
    }
    var branche by remember { mutableStateOf(initial.branche) }
    var keywords by remember { mutableStateOf(initial.keywords.joinToString(", ")) }
    var brancheMenu by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    fun split(s: String) = s.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    fun build(): CustomTemplate = initial.copy(
        name = name.trim(),
        description = description.trim(),
        documentTitle = docTitle.trim(),
        sections = titles.indices.map { TemplateSection(CustomTemplate.cleanTitle(titles[it]), CustomTemplate.cleanHint(hints[it])) }
            .filter { it.title.isNotEmpty() },
        showParticipants = participants,
        signatures = if (withSignatures) split(signatures) else emptyList(),
        branche = branche,
        keywords = split(keywords),
    )
    val valid = name.isNotBlank() && titles.any { CustomTemplate.cleanTitle(it).isNotEmpty() }
    val dirty = build() != initial.copy(sections = initial.usedSections, signatures = initial.signatures,
        keywords = initial.keywords) || isNew
    fun close() { if (dirty && (name.isNotBlank() || !isNew)) confirmDiscard = true else onDismiss() }

    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            topBar = {
                TopAppBar(
                    title = { Text(if (isNew) "Neue Vorlage" else "Vorlage bearbeiten") },
                    navigationIcon = {
                        IconButton(onClick = { close() }) { Icon(Icons.Filled.Close, contentDescription = "Schließen") }
                    },
                    actions = {
                        TextButton(onClick = { onSave(build()) }, enabled = valid,
                            modifier = Modifier.testTag("templateSave")) { Text("Speichern") }
                    },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(60) },
                    label = { Text("Name") }, singleLine = true,
                    placeholder = { Text("z. B. Übergabe Wohngruppe") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().testTag("templateName"),
                )
                OutlinedTextField(
                    value = description, onValueChange = { description = it.take(120) },
                    label = { Text("Kurze Beschreibung (optional)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = docTitle, onValueChange = { docTitle = it.take(80) },
                    label = { Text("Protokolltitel (optional)") }, singleLine = true,
                    placeholder = { Text(name.ifBlank { "z. B. Übergabeprotokoll" }) },
                    supportingText = { Text("Überschrift des Dokuments beim Export") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("Abschnitte", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Das Protokoll wird genau in diese Abschnitte gegliedert. Der Hinweis sagt der KI, was hinein soll.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                titles.indices.forEach { i ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${i + 1}.", style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(28.dp))
                                OutlinedTextField(
                                    value = titles[i], onValueChange = { titles[i] = it.take(80) },
                                    label = { Text("Überschrift") }, singleLine = true,
                                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                    modifier = Modifier.weight(1f).testTag("sectionTitle$i"),
                                )
                            }
                            OutlinedTextField(
                                value = hints[i], onValueChange = { hints[i] = it.take(300) },
                                label = { Text("Was gehört hinein? (optional)") },
                                placeholder = { Text("z. B. Je Bewohner: Befinden, Maßnahmen") },
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                modifier = Modifier.fillMaxWidth().testTag("sectionHint$i"),
                            )
                            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                IconButton(onClick = {
                                    titles.add(i - 1, titles.removeAt(i)); hints.add(i - 1, hints.removeAt(i))
                                }, enabled = i > 0) { Icon(Icons.Filled.ArrowUpward, contentDescription = "Abschnitt nach oben") }
                                IconButton(onClick = {
                                    titles.add(i + 1, titles.removeAt(i)); hints.add(i + 1, hints.removeAt(i))
                                }, enabled = i < titles.lastIndex) { Icon(Icons.Filled.ArrowDownward, contentDescription = "Abschnitt nach unten") }
                                IconButton(onClick = { titles.removeAt(i); hints.removeAt(i) }, enabled = titles.size > 1) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Abschnitt entfernen")
                                }
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = { titles.add(""); hints.add("") },
                    enabled = titles.size < 20,
                    modifier = Modifier.testTag("addSection"),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Abschnitt hinzufügen")
                }

                HorizontalDivider()
                SwitchRow("Teilnehmerliste im Kopf", "Namen der Teilnehmenden unter Datum und Ort", participants) { participants = it }
                SwitchRow("Unterschriftsfeld", "Linien für Unterschriften am Ende des Protokolls", withSignatures) { withSignatures = it }
                if (withSignatures) {
                    OutlinedTextField(
                        value = signatures, onValueChange = { signatures = it.take(200) },
                        label = { Text("Unterschriften (durch Komma getrennt)") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                HorizontalDivider()
                Text("Branche (optional)", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(onClick = { brancheMenu = true }) {
                        Text(branche?.label ?: "Für alle Branchen")
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = brancheMenu, onDismissRequest = { brancheMenu = false }) {
                        DropdownMenuItem(text = { Text("Für alle Branchen") }, onClick = { branche = null; brancheMenu = false })
                        Branche.entries.filter { it != Branche.ALLGEMEIN }.forEach { b ->
                            DropdownMenuItem(text = { Text(b.label) }, onClick = { branche = b; brancheMenu = false })
                        }
                    }
                }
                OutlinedTextField(
                    value = keywords, onValueChange = { keywords = it.take(300) },
                    label = { Text("Stichwörter für die automatische Wahl (optional)") },
                    placeholder = { Text("z. B. Wohngruppe, Bewohner, Nachtdienst") },
                    supportingText = {
                        Text("Fallen mehrere davon im Gespräch, wird diese Vorlage automatisch gewählt (Einstellung „Vorlage automatisch wählen“).")
                    },
                    modifier = Modifier.fillMaxWidth().testTag("templateKeywords"),
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Änderungen verwerfen?") },
            text = { Text("Die Vorlage wurde noch nicht gespeichert.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDismiss() }) { Text("Verwerfen") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Weiter bearbeiten") } },
        )
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
