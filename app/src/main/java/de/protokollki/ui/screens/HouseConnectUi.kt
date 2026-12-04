package de.protokollki.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.Meeting
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.transfer.HouseConnect
import de.protokollki.transfer.HouseServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Einstellungen → Hausserver-Zusatzfunktionen (nur sichtbar, wenn ein Hausserver gekoppelt ist):
 * Meeting-Bot und „Teilen an …“. Beides standardmäßig aus; die Verwaltung des Servers muss es außerdem
 * freigeben. Daten verlassen das Haus nur beim Teilen, und nur auf ausdrückliches Tippen.
 */
@Composable
fun HouseConnectGroup() {
    val cfg by HouseServer.config.collectAsStateWithLifecycle()
    if (cfg == null) return
    val context = LocalContext.current
    LaunchedEffect(Unit) { HouseConnect.init(context) }
    val shareOn by HouseConnect.shareEnabled.collectAsStateWithLifecycle()
    val botOn by HouseConnect.botEnabled.collectAsStateWithLifecycle()
    var showBot by remember { mutableStateOf(false) }

    SettingsGroup(tr("Hausserver-Zusatzfunktionen")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Meeting-Bot"), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        tr("Der Hausserver tritt Teams-, Zoom- oder Meet-Besprechungen als erkennbarer Gast bei und schreibt mit. Ton und Protokoll bleiben im Haus. Alle Teilnehmenden vorher informieren."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = botOn, onCheckedChange = { HouseConnect.setBotEnabled(it) },
                    modifier = Modifier.testTag("botSwitch"))
            }
            if (botOn) {
                OutlinedButton(onClick = { showBot = true }, modifier = Modifier.fillMaxWidth().testTag("botOpen")) {
                    Icon(Icons.Filled.SmartToy, contentDescription = null)
                    Text(tr("Bot in eine Besprechung schicken"), Modifier.padding(start = 8.dp))
                }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Teilen an Outlook, Planner, Teams, Notion, Slack …"), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        tr("Zeigt im Teilen-Menü „Teilen an …“ mit den Zielen, die die Verwaltung des Hausservers eingerichtet hat. Achtung: Dabei verlassen Inhalte das Haus. Gesendet wird nur, wenn Sie es ausdrücklich bestätigen."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = shareOn, onCheckedChange = { HouseConnect.setShareEnabled(it) },
                    modifier = Modifier.testTag("shareServicesSwitch"))
            }
        }
    }
    if (showBot) BotDialog(onDismiss = { showBot = false })
}

private fun fmt(ms: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(ms))

/** Bot schicken (Link, Titel, sofort oder später) und eigene Bot-Besuche verfolgen. */
@Composable
fun BotDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<HouseConnect.BotInfo?>(null) }
    var link by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var laterMin by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val imported by HouseConnect.imported.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        while (true) {
            info = withContext(Dispatchers.IO) {
                runCatching { HouseConnect.collectBotResults() }
                HouseConnect.botInfo()
            }
            delay(10_000)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Meeting-Bot")) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val i = info
                when {
                    i == null -> Text(tr("Frage den Hausserver …"))
                    !i.available -> Text(tr("Der Hausserver ist nicht erreichbar oder kennt den Meeting-Bot noch nicht (Server aktualisieren)."))
                    !i.enabled -> Text(tr("Die Verwaltung des Hausservers hat den Meeting-Bot nicht eingeschaltet."))
                    !i.browser -> Text(tr("Auf dem Hausserver fehlt noch der Browser für den Bot (siehe Anleitung des Servers)."))
                    else -> {
                        Text(trf("Der Bot erscheint als „{0}“. Das Protokoll kommt danach automatisch auf dieses Handy.", i.name),
                            style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(value = link, onValueChange = { link = it }, singleLine = true,
                            label = { Text(tr("Einladungslink (Teams, Zoom, Meet)")) },
                            modifier = Modifier.fillMaxWidth().testTag("botLink"))
                        OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true,
                            label = { Text(tr("Titel (optional)")) }, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf(0 to tr("sofort"), 15 to tr("in 15 min"), 60 to tr("in 1 h")).forEach { (v, l) ->
                                Row(Modifier.selectable(laterMin == v, role = Role.RadioButton) { laterMin = v },
                                    verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = laterMin == v, onClick = null)
                                    Text(l, Modifier.padding(end = 6.dp))
                                }
                            }
                        }
                        Button(
                            enabled = !busy && link.isNotBlank(),
                            onClick = {
                                busy = true; message = null
                                scope.launch {
                                    message = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val start = if (laterMin == 0) 0L else System.currentTimeMillis() + laterMin * 60_000L
                                            HouseConnect.sendBot(link, title, start, "de")
                                            link = ""; title = ""
                                            info = HouseConnect.botInfo()
                                            tr("Bot ist unterwegs.")
                                        }.getOrElse { it.message ?: tr("Bot nicht möglich") }
                                    }
                                    busy = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("botSend"),
                        ) { Text(if (busy) tr("Sende …") else tr("Bot schicken")) }
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                if (imported > 0) Text(trf("{0} Protokoll(e) vom Bot übernommen – in der Liste der Besprechungen.", imported),
                    color = MaterialTheme.colorScheme.primary)
                i?.sessions?.takeIf { it.isNotEmpty() }?.let { list ->
                    HorizontalDivider()
                    list.forEach { s ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(s.title, style = MaterialTheme.typography.titleSmall)
                            Text("${s.platformLabel} · ${fmt(s.startAt)} · ${s.statusText}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            s.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                            Row {
                                if (s.active && s.status != "auswertung") TextButton(onClick = {
                                    scope.launch { withContext(Dispatchers.IO) { runCatching { HouseConnect.stopBot(s.id) }; info = HouseConnect.botInfo() } }
                                }) { Text(if (s.status == "geplant") tr("Absagen") else tr("Stoppen")) }
                                if (!s.active) TextButton(onClick = {
                                    scope.launch { withContext(Dispatchers.IO) { runCatching { HouseConnect.removeBot(s.id) }; info = HouseConnect.botInfo() } }
                                }) { Text(tr("Entfernen")) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}

// ------------------------------------------------------------------ Teilen an …

/** Welche Besprechung gerade geteilt werden soll (Dialog unabhängig vom Teilen-Menü). */
private val shareRequest = MutableStateFlow<String?>(null)

/** Eintrag im Teilen-Menü der Besprechung; unsichtbar, solange „Teilen an …“ aus ist oder kein Server gekoppelt. */
@Composable
fun ServiceShareMenuItem(m: Meeting, onClose: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { HouseConnect.init(context) }
    val on by HouseConnect.shareEnabled.collectAsStateWithLifecycle()
    val cfg by HouseServer.config.collectAsStateWithLifecycle()
    if (!on || cfg?.enabled != true || (m.tasks.isEmpty() && m.summary.isEmpty)) return
    HorizontalDivider()
    DropdownMenuItem(
        text = {
            Column {
                Text(tr("Teilen an … (über Hausserver)"))
                Text(tr("Outlook, Planner, Teams, Notion, Slack – verlässt das Haus"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null) },
        onClick = { onClose(); shareRequest.value = m.id },
        modifier = Modifier.testTag("shareServices"),
    )
}

/** Dialog „Teilen an …“; einmal in der Besprechungsansicht platzieren. */
@Composable
fun ServiceShareHost(m: Meeting) {
    val req by shareRequest.collectAsStateWithLifecycle()
    if (req == m.id) ServiceShareDialog(m, onDismiss = { shareRequest.value = null })
}

@Composable
private fun ServiceShareDialog(m: Meeting, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var targets by remember { mutableStateOf<HouseConnect.Targets?>(null) }
    val chosen = remember { mutableStateListOf<String>() }
    var level by remember { mutableStateOf(HouseConnect.LEVEL_RESULT) }
    val openTasks = remember(m.id) { m.tasks.filter { !it.done && it.text.isNotBlank() } }
    val tasks = remember(m.id) { mutableStateListOf<String>().apply { addAll(openTasks.map { it.id }) } }
    var recipients by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<List<HouseConnect.ShareLine>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { targets = withContext(Dispatchers.IO) { HouseConnect.targets() } }

    val sel = targets?.targets.orEmpty().filter { it.id in chosen }
    // Umfang: was alle gewählten Ziele erlauben (Aufgaben-Ziele nehmen ohnehin nur Aufgaben)
    val full = sel.filter { !it.tasksOnly }
    val allowed = listOf(HouseConnect.LEVEL_TASKS, HouseConnect.LEVEL_RESULT, HouseConnect.LEVEL_VERBATIM)
        .filter { l -> full.all { l in it.levels } }
    val effLevel = when {
        level in allowed -> level
        HouseConnect.LEVEL_RESULT in allowed -> HouseConnect.LEVEL_RESULT
        else -> allowed.lastOrNull() ?: HouseConnect.LEVEL_TASKS
    }
    val needsMail = sel.any { it.email }
    LaunchedEffect(needsMail) {
        if (needsMail && recipients.isBlank()) recipients = sel.filter { it.email }.flatMap { it.defaultRecipients }.distinct().joinToString(", ")
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(tr("Teilen an …")) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val t = targets
                val r = result
                when {
                    r != null -> r.forEach { line ->
                        Text("${if (line.status == "ok") "✓" else if (line.status == "fehler") "✗" else "…"} ${line.label}: ${line.text}",
                            color = if (line.status == "fehler") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    }
                    t == null -> Text(tr("Frage den Hausserver …"))
                    !t.enabled || t.targets.isEmpty() -> Text(tr("Auf dem Hausserver sind keine Ziele eingerichtet oder Anbindungen sind ausgeschaltet."))
                    else -> {
                        Text(tr("Inhalte verlassen dabei das Haus und liegen danach beim gewählten Dienst. Bitte vorher prüfen, ob das Protokoll stimmt und das Teilen zulässig ist."),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        Text(tr("Ziele"), style = MaterialTheme.typography.titleSmall)
                        t.targets.forEach { x ->
                            Row(Modifier.fillMaxWidth().toggleable(x.id in chosen, role = Role.Checkbox) {
                                if (it) chosen.add(x.id) else chosen.remove(x.id)
                            }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = x.id in chosen, onCheckedChange = null)
                                Column(Modifier.padding(start = 8.dp)) {
                                    Text(x.label)
                                    Text(if (x.tasksOnly) trf("{0} · nur Aufgaben", x.service) else x.service,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (full.isNotEmpty()) {
                            Text(tr("Umfang"), style = MaterialTheme.typography.titleSmall)
                            allowed.forEach { l ->
                                Row(Modifier.fillMaxWidth().selectable(effLevel == l, role = Role.RadioButton) { level = l },
                                    verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = effLevel == l, onClick = null)
                                    Text(tr(t.levelLabels[l] ?: l), Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                        if (openTasks.isNotEmpty()) {
                            Text(tr("Aufgaben"), style = MaterialTheme.typography.titleSmall)
                            openTasks.forEach { task ->
                                Row(Modifier.fillMaxWidth().toggleable(task.id in tasks, role = Role.Checkbox) {
                                    if (it) tasks.add(task.id) else tasks.remove(task.id)
                                }, verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = task.id in tasks, onCheckedChange = null)
                                    Text(task.text, Modifier.padding(start = 8.dp), maxLines = 2)
                                }
                            }
                        }
                        if (needsMail) {
                            OutlinedTextField(value = recipients, onValueChange = { recipients = it },
                                label = { Text(tr("E-Mail an (mehrere mit Komma)")) }, modifier = Modifier.fillMaxWidth())
                            if (t.mailDomains.isNotEmpty()) Text(trf("Erlaubt: {0}", t.mailDomains.joinToString(", ")),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(value = note, onValueChange = { note = it.take(500) },
                            label = { Text(tr("Kurze Nachricht (optional)")) }, modifier = Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth().toggleable(confirmed, role = Role.Checkbox) { confirmed = it },
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = confirmed, onCheckedChange = null)
                            Text(tr("Ich habe den Inhalt geprüft und darf ihn teilen."), Modifier.padding(start = 8.dp))
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (result == null) {
                Button(
                    enabled = !busy && confirmed && chosen.isNotEmpty() && (!needsMail || recipients.isNotBlank()),
                    onClick = {
                        busy = true; error = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    HouseConnect.share(m, chosen.toList(), effLevel,
                                        tasks.toList(), recipients.split(',', ';', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() },
                                        note) { lines -> result = lines }
                                }.onSuccess { result = it }.onFailure { error = it.message }
                            }
                            busy = false
                        }
                    },
                    modifier = Modifier.testTag("shareServicesSend"),
                ) { Text(if (busy) tr("Sende …") else tr("Jetzt senden")) }
            } else {
                TextButton(onClick = onDismiss) { Text(tr("Fertig")) }
            }
        },
        dismissButton = { if (result == null) TextButton(onClick = onDismiss, enabled = !busy) { Text(tr("Abbrechen")) } },
    )
}
