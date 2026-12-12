package de.protokollki.ui.screens

import android.content.Intent
import de.protokollki.i18n.openValue
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.Meeting
import de.protokollki.team.TeamInvite
import de.protokollki.team.TeamRepository
import de.protokollki.team.TeamSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Symbol auf der Startseite (mit Zahl ungelesener Nachrichten) */
@Composable
fun TeamHomeButton(onClick: () -> Unit) {
    val rev by TeamRepository.revision.collectAsStateWithLifecycle()
    val inbox by TeamRepository.inboxEnabled.collectAsStateWithLifecycle()
    val unread = remember(rev, inbox) { if (inbox) TeamRepository.teams.sumOf { TeamRepository.unread(it.teamId) } else 0 }
    IconButton(onClick = onClick) {
        BadgedBox(badge = { if (unread > 0) Badge { Text("$unread") } }) {
            Icon(Icons.Filled.Groups, contentDescription = if (unread > 0) trf("Team, {0} neue Nachrichten", unread) else tr("Team"))
        }
    }
}

/** Einstellungen → Team: Postfach an/aus (Standard aus) und Zugang zum Teambereich */
@Composable
fun TeamSettingsGroup(onOpenTeam: () -> Unit) {
    val context = LocalContext.current
    val inbox by TeamRepository.inboxEnabled.collectAsStateWithLifecycle()
    SettingsGroup(tr("Team")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Team-Postfach"), style = MaterialTheme.typography.titleSmall)
                    Text(
                        tr("Kurze Nachrichten, Protokolle und Aufgaben an Kolleginnen und Kollegen über den Hausserver, Ende-zu-Ende verschlüsselt. Standardmäßig aus; die Verwaltung des Hausservers kann es für alle abschalten."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = inbox, onCheckedChange = { TeamRepository.setInboxEnabled(context, it) })
            }
            OutlinedButton(onClick = onOpenTeam) { Text(tr("Teambereich öffnen")) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeamScreen(onBack: () -> Unit, initialTeam: String? = null, initialInbox: Boolean = false) {
    val rev by TeamRepository.revision.collectAsStateWithLifecycle()
    val pending by TeamRepository.pendingInvite.collectAsStateWithLifecycle()
    val damaged by TeamRepository.damaged.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(initialTeam) }
    var joining by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pending) { pending?.let { joining = it; TeamRepository.pendingInvite.value = null } }
    LaunchedEffect(Unit) { TeamRepository.openRequest.value = null }
    // im Vordergrund alle 30 s abgleichen (kein Push-Dienst)
    LaunchedEffect(Unit) {
        while (true) {
            TeamRepository.syncAll()
            delay(30_000)
        }
    }

    val current = open?.let { TeamRepository.entry(it) }
    BackHandler(enabled = current != null) { open = null }
    if (current != null) {
        TeamDetail(current.session, initialInbox, onBack = { open = null })
        return
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(tr("Team")) }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Zurück")) }
        })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val teams = TeamRepository.teams.also { rev }
            if (damaged) {
                item {
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(tr("Die gespeicherten Teams waren beschädigt und konnten nicht geladen werden. Bitte nehmen Sie die Einladungen erneut an."),
                            Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
            if (teams.isEmpty()) {
                item {
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(tr("Gemeinsam arbeiten, ohne fremde Cloud"), style = MaterialTheme.typography.titleMedium)
                            Text(tr("Aufgaben und Protokolle mit dem Team teilen: über den Hausserver Ihrer Einrichtung, Ende-zu-Ende verschlüsselt. Der Server kann nichts lesen."))
                            Text(tr("Lassen Sie sich von der Teamleitung eine Einladung geben und scannen Sie den QR-Code mit der Kamera oder fügen Sie den Link ein."),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            items(teams, key = { it.teamId }) { e ->
                val unread = if (TeamRepository.inboxActive(e.teamId)) TeamRepository.unread(e.teamId) else 0
                val openTasks = e.session.tasks().count { !it.second.optBoolean("done") }
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().clickable { open = e.teamId }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.session.teamName, style = MaterialTheme.typography.titleMedium)
                            Text(trf("{0} offene Aufgaben", openTasks), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (unread > 0) Badge { Text("$unread") }
                    }
                }
            }
            item { OutlinedButton(onClick = { joining = "" }) { Text(tr("Einladung annehmen")) } }
        }
    }
    joining?.let { link -> JoinDialog(link, onDone = { tid -> joining = null; if (tid != null) open = tid }) }
}

@Composable
private fun JoinDialog(initial: String, onDone: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf(initial) }
    var name by remember { mutableStateOf(ownName()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone(null) },
        title = { Text(tr("Einladung annehmen")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(link, { link = it }, label = { Text(tr("Einladungslink")) }, maxLines = 4)
                OutlinedTextField(name, { name = it }, label = { Text(tr("Ihr Name im Team")) }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (busy) CircularProgressIndicator(Modifier.size(24.dp)) else
                Button(enabled = link.isNotBlank() && name.isNotBlank(), onClick = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            onDone(TeamRepository.join(context, link.trim(), name.trim()))
                        } catch (e: Exception) {
                            error = e.message?.let { tr(it) } ?: tr("Beitritt fehlgeschlagen")
                        }
                        busy = false
                    }
                }) { Text(tr("Beitreten")) }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }, enabled = !busy) { Text(tr("Abbrechen")) } },
    )
}

private fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()

private fun fmtDate(ms: Long, withTime: Boolean = false): String =
    SimpleDateFormat(if (withTime) "dd.MM., HH:mm" else "dd.MM.yyyy", Locale.GERMANY).format(Date(ms))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeamDetail(s: TeamSession, initialInbox: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val rev by TeamRepository.revision.collectAsStateWithLifecycle()
    val inboxOn by TeamRepository.inboxEnabled.collectAsStateWithLifecycle()
    val errors by TeamRepository.errors.collectAsStateWithLifecycle()
    val tid = s.membership.teamId
    val inbox = remember(rev, inboxOn) { TeamRepository.inboxActive(tid) }
    val tabs = buildList { add("Aufgaben"); add("Protokolle"); if (inbox) add("Postfach"); add("Mitglieder") }
    var tab by remember { mutableIntStateOf(if (initialInbox && inbox) 2 else 0) }
    val name = tabs.getOrElse(tab) { "Aufgaben" }
    val canEdit = s.state.role != "read"
    var newTask by remember { mutableStateOf(false) }
    var openProto by remember { mutableStateOf<JSONObject?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(name, rev) { if (name == "Postfach") TeamRepository.markSeen(tid) }
    BackHandler(enabled = openProto != null) { openProto = null }

    Scaffold(topBar = {
        TopAppBar(title = { Text(s.teamName, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
            IconButton(onClick = { if (openProto != null) openProto = null else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Zurück"))
            }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            errors[tid]?.let { Text(tr(it), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
            val proto = openProto
            if (proto != null) {
                ProtocolView(proto)
                return@Column
            }
            TabRow(selectedTabIndex = tab.coerceIn(0, tabs.size - 1)) {
                tabs.forEachIndexed { i, t ->
                    val label = if (t == "Postfach" && TeamRepository.unread(tid) > 0) "${tr(t)} (${TeamRepository.unread(tid)})" else tr(t)
                    Tab(selected = i == tab, onClick = { tab = i }, text = { Text(label, maxLines = 1) })
                }
            }
            when (name) {
                "Aufgaben" -> {
                    val list = remember(rev) { s.tasks().sortedWith(compareBy({ it.second.optBoolean("done") }, { -it.second.optLong("createdAt") })) }
                    LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (list.isEmpty()) item { Text(tr("Noch keine Aufgaben im Team."), Modifier.padding(vertical = 16.dp)) }
                        items(list, key = { it.first }) { (rid, v) ->
                            val done = v.optBoolean("done")
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                                IconButton(enabled = canEdit, onClick = { TeamRepository.change(tid) { it.setDone(rid, !done, ownName()) } },
                                    modifier = Modifier.semantics { contentDescription = (if (done) trf("Erledigt: {0}", v.optString("text")) else trf("Offen: {0}", v.optString("text"))) }) {
                                    Icon(if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, contentDescription = null,
                                        tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Column(Modifier.weight(1f).padding(top = 10.dp)) {
                                    Text(v.optString("text"), style = MaterialTheme.typography.bodyLarge)
                                    Text("${openValue(v.optString("owner", "offen"))} · " + trf("bis {0}", openValue(v.optString("due", "offen"))) +
                                        (if (done && v.optString("doneBy").isNotEmpty()) " · " + trf("erledigt von {0}", v.optString("doneBy")) else ""),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    v.optString("meetingTitle").takeIf { it.isNotEmpty() }?.let {
                                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                    }
                                }
                            }
                        }
                    }
                    if (canEdit) Button(onClick = { newTask = true }, modifier = Modifier.padding(16.dp)) {
                        Icon(Icons.Filled.Add, contentDescription = null); Spacer(Modifier.width(6.dp)); Text(tr("Aufgabe"))
                    }
                }
                "Protokolle" -> {
                    val list = remember(rev) { s.records("protocol").sortedByDescending { it.second.optLong("date") } }
                    LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (list.isEmpty()) item { Text(tr("Noch keine Protokolle geteilt. Im Protokoll über „Teilen → Ins Team geben“."), Modifier.padding(vertical = 16.dp)) }
                        items(list, key = { it.first }) { (_, v) ->
                            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable { openProto = v }) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(v.optString("title"), style = MaterialTheme.typography.titleSmall)
                                    Text("${fmtDate(v.optLong("date"))} · " + trf("geteilt von {0}", v.optString("sharedBy").ifEmpty { "?" }),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                "Postfach" -> InboxTab(s, Modifier.weight(1f), canEdit)
                else -> MembersTab(s, canEdit, onLeave = {
                    scope.launch {
                        runCatching { TeamRepository.leave(tid) }
                            .onSuccess { onBack() }
                            .onFailure { e ->
                                // nur die eigene, übersetzte Meldung (letzte Teamleitung) zeigen, sonst allgemein
                                val text = if (e is de.protokollki.team.TeamException && e.code == 409) e.localizedMessage
                                    else null
                                android.widget.Toast.makeText(context, text ?: tr("Team verlassen fehlgeschlagen"), android.widget.Toast.LENGTH_LONG).show()
                            }
                    }
                })
            }
        }
    }
    if (newTask) {
        var text by remember { mutableStateOf("") }
        var owner by remember { mutableStateOf(ownName().ifEmpty { "offen" }) }
        var due by remember { mutableStateOf("offen") }
        AlertDialog(onDismissRequest = { newTask = false }, title = { Text(tr("Neue Aufgabe")) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, label = { Text(tr("Aufgabe")) })
                OutlinedTextField(owner, { owner = it }, label = { Text(tr("Wer")) }, singleLine = true)
                OutlinedTextField(due, { due = it }, label = { Text(tr("Bis wann")) }, singleLine = true)
            }
        }, confirmButton = {
            Button(enabled = text.isNotBlank(), onClick = {
                TeamRepository.change(tid) { it.addTask(text.trim(), owner.trim().ifEmpty { "offen" }, due.trim().ifEmpty { "offen" }) }
                newTask = false
            }) { Text(tr("Speichern")) }
        }, dismissButton = { TextButton(onClick = { newTask = false }) { Text(tr("Abbrechen")) } })
    }
}

/** Eigener Name: im Team hinterlegter Name dieses Geräts */
private fun ownName(): String = TeamRepository.teams.firstNotNullOfOrNull { e ->
    e.session.memberName(e.session.membership.memberId).takeIf { it.isNotEmpty() }
} ?: ""

@Composable
private fun ProtocolView(v: JSONObject) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(v.optString("title"), style = MaterialTheme.typography.titleLarge)
            Text(fmtDate(v.optLong("date")), color = MaterialTheme.colorScheme.onSurfaceVariant)
            v.strings("participants").takeIf { it.isNotEmpty() }?.let { Text(trf("Anwesend: {0}", it.joinToString(", "))) }
        }
        v.optString("overview").takeIf { it.isNotEmpty() }?.let { o ->
            item { Text(tr("Überblick"), style = MaterialTheme.typography.titleMedium); Text(o) }
        }
        val topics = v.optJSONArray("topics")
        if (topics != null) items(List(topics.length()) { topics.getJSONObject(it) }) { t ->
            Text(t.optString("title"), style = MaterialTheme.typography.titleSmall)
            t.strings("points").forEach { Text("• $it") }
        }
        listOf("Beschlüsse" to "decisions", "Offene Punkte" to "openPoints").forEach { (title, key) ->
            val list = v.strings(key)
            if (list.isNotEmpty()) item { Text(tr(title), style = MaterialTheme.typography.titleMedium); list.forEach { Text("• $it") } }
        }
    }
}

@Composable
private fun InboxTab(s: TeamSession, modifier: Modifier, canEdit: Boolean) {
    val rev by TeamRepository.revision.collectAsStateWithLifecycle()
    val tid = s.membership.teamId
    val me = s.membership.memberId
    val msgs = remember(rev) { s.messages() }
    var text by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(false) }
    Column(modifier) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (msgs.isEmpty()) item { Text(tr("Noch keine Nachrichten. Alles ist Ende-zu-Ende verschlüsselt."), Modifier.padding(vertical = 16.dp)) }
            items(msgs, key = { it.first }) { (_, v) ->
                val mine = v.optString("from") == me
                val rec = v.strings("to")
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                    Surface(shape = RoundedCornerShape(14.dp),
                        color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Text(v.optString("text"), Modifier.padding(10.dp))
                    }
                    Text((if (mine) tr("Ich") else s.memberName(v.optString("from")).ifEmpty { "?" }) + " · " +
                        (if (rec.isEmpty()) tr("an alle") else trf("an {0}", rec.joinToString(", ") { s.memberName(it) })) + " · " +
                        fmtDate(v.optLong("sentAt"), true),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    v.optJSONObject("ref")?.let { r ->
                        s.state.records[r.optString("id")]?.let { x ->
                            Text((if (r.optString("kind") == "protocol") trf("Protokoll: {0}", x.optString("title")) else trf("Aufgabe: {0}", x.optString("text"))),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        if (canEdit) Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TextButton(onClick = { pick = true }) { Text(if (to.isEmpty()) tr("An alle") else trf("An {0}", s.memberName(to))) }
                DropdownMenu(expanded = pick, onDismissRequest = { pick = false }) {
                    DropdownMenuItem(text = { Text(tr("Alle")) }, onClick = { to = ""; pick = false })
                    s.state.members.filter { !it.revoked && it.id != me }.forEach { m ->
                        DropdownMenuItem(text = { Text(s.memberName(m.id).ifEmpty { trf("Mitglied {0}", m.id.take(4)) }) }, onClick = { to = m.id; pick = false })
                    }
                }
                OutlinedTextField(text, { if (it.length <= 2000) text = it }, placeholder = { Text(tr("Kurze Nachricht")) }, maxLines = 4,
                    modifier = Modifier.fillMaxWidth())
            }
            IconButton(enabled = text.isNotBlank(), onClick = {
                TeamRepository.send(tid, text.trim(), if (to.isEmpty()) emptyList() else listOf(to)); text = ""
            }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = tr("Senden")) }
        }
    }
}

@Composable
private fun MembersTab(s: TeamSession, canEdit: Boolean, onLeave: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    val roles = mapOf("admin" to tr("Verwalten"), "edit" to tr("Bearbeiten"), "read" to tr("Nur lesen"))
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(s.state.members.filter { !it.revoked }, key = { it.id }) { m ->
            Row(Modifier.fillMaxWidth()) {
                Text(s.memberName(m.id).ifEmpty { trf("Mitglied {0}", m.id.take(4)) } + if (m.id == s.membership.memberId) " (" + tr("ich") + ")" else "", Modifier.weight(1f))
                Text(roles[m.role] ?: m.role, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (canEdit) item {
            // FlowRow: bei großer Schrift untereinander statt abgeschnitten nebeneinander
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("edit" to tr("Einladen (bearbeiten)"), "read" to tr("Einladen (nur lesen)")).forEach { (role, label) ->
                    OutlinedButton(onClick = {
                        scope.launch {
                            try { link = TeamRepository.invite(s.membership.teamId, role) } catch (e: Exception) { error = e.message?.let { tr(it) } ?: tr("Einladung fehlgeschlagen") }
                        }
                    }) { Text(label, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                }
            }
        }
        link?.let { l ->
            item {
                val web = remember(l) { runCatching { TeamInvite.parse(l) }.getOrNull()?.takeIf { it.urls.isNotEmpty() }?.webLink() }
                fun share(text: String) = context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), tr("Einladung teilen")))
                Text(tr("Einladung (72 Stunden, einmalig). Sicher weitergeben, nicht per offener E-Mail."), style = MaterialTheme.typography.bodySmall)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { share(l) }) { Icon(Icons.Filled.Share, contentDescription = null); Spacer(Modifier.width(6.dp)); Text(tr("Für die App")) }
                    if (web != null) OutlinedButton(onClick = { share(web) }) { Text(tr("Für den Browser")) }
                }
                if (web != null) Text(tr("Den Link für den Browser im Netz der Einrichtung öffnen. Beim ersten Öffnen warnt der Browser einmal vor dem eigenen Zertifikat des Hausservers."), style = MaterialTheme.typography.bodySmall)
            }
        }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        item { TextButton(onClick = { confirmLeave = true }) { Text(tr("Team auf diesem Handy verlassen"), color = MaterialTheme.colorScheme.error) } }
    }
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false }, title = { Text(tr("Team verlassen?")) },
        text = { Text(tr("Der Teambereich wird von diesem Handy entfernt. Für einen erneuten Beitritt brauchen Sie eine neue Einladung.")) },
        confirmButton = { TextButton(onClick = { confirmLeave = false; onLeave() }) { Text(tr("Verlassen")) } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(tr("Abbrechen")) } })
}

/** Protokoll ins Team geben (aus dem Teilen-Menü eines Protokolls) */
@Composable
fun SendToTeamDialog(m: Meeting, onDismiss: () -> Unit) {
    val rev by TeamRepository.revision.collectAsStateWithLifecycle()
    val teams = remember(rev) { TeamRepository.teams }
    var tid by remember { mutableStateOf(teams.firstOrNull()?.teamId ?: "") }
    var note by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(tr("Ins Team geben")) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (teams.isEmpty()) {
                Text(tr("Noch kein Team auf diesem Handy. Einladung annehmen unter Einstellungen → Team."))
            } else {
                TextButton(onClick = { pick = true }) { Text(TeamRepository.entry(tid)?.session?.teamName ?: tr("Team wählen")) }
                DropdownMenu(expanded = pick, onDismissRequest = { pick = false }) {
                    teams.forEach { e -> DropdownMenuItem(text = { Text(e.session.teamName) }, onClick = { tid = e.teamId; pick = false }) }
                }
                Text(trf("Geteilt werden Überblick, Themen, Beschlüsse, offene Punkte und {0} offene Aufgaben. Kein Transkript, keine Aufnahme.", m.tasks.count { !it.done }),
                    style = MaterialTheme.typography.bodySmall)
                if (TeamRepository.inboxActive(tid)) OutlinedTextField(note, { if (it.length <= 2000) note = it }, label = { Text(tr("Nachricht dazu (optional)")) })
            }
        }
    }, confirmButton = {
        Button(enabled = tid.isNotEmpty(), onClick = {
            TeamRepository.shareProtocol(m, tid, ownName(), if (TeamRepository.inboxActive(tid)) note else "")
            onDismiss()
        }) { Text(tr("Teilen")) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } })
}
