package de.protokollki.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.AppSettings
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingVersion
import de.protokollki.data.VersionDefaults
import de.protokollki.engine.GuestSummary
import de.protokollki.engine.Lang
import de.protokollki.engine.ModelManager
import de.protokollki.engine.Versions
import de.protokollki.export.ExportFormat
import de.protokollki.export.Exporter
import de.protokollki.i18n.Tr
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.service.VersionJobs
import de.protokollki.transfer.PcTransfer
import de.protokollki.ui.components.SectionHeader
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Weitere Fassungen derselben Besprechung (engine/Versions.kt): Bereich in der Besprechung mit Anzeige,
 * Kopieren, Teilen/Exportieren, „Als E-Mail öffnen“ und Löschen, dazu das Blatt „Weitere Fassung erstellen“
 * (am Handy über den Verarbeitungsdienst oder am PC über die .protokoll-Datei) und die Einstellung
 * „Standard-Fassungen“.
 */

/** Nur für Tests: fängt Intents (Teilen, E-Mail) ab, statt eine fremde App zu öffnen. */
object VersionsTestHooks {
    @Volatile var startActivity: ((Intent) -> Unit)? = null
}

/** Kontext zum Starten fremder Apps (im Test über [VersionsTestHooks] abgefangen). */
internal fun launchContext(context: Context): Context {
    val capture = VersionsTestHooks.startActivity ?: return context
    return object : ContextWrapper(context) {
        override fun startActivity(intent: Intent) = capture(intent)
        override fun startActivity(intent: Intent, options: Bundle?) = capture(intent)
    }
}

private val english: Lang get() = Tr.ui

/** Bezeichnung einer Fassung in der Oberflächensprache (Gegenstück zu [Versions.label]). */
fun versionLabel(v: MeetingVersion): String = when (v.kind) {
    "rolle" -> trf("Fassung für {0}", v.role)
    "kurzfassung" -> tr("Kurzfassung")
    "email" -> tr("E-Mail-Entwurf")
    "aktenvermerk" -> tr("Aktenvermerk")
    "leichte_sprache" -> tr("Leichte Sprache")
    "meine_aufgaben" -> trf("Aufgaben von {0}", v.role)
    "uebersetzung" -> trf("Übersetzung: {0}", VersionsLogic.languageLabel(v.lang, english))
    GuestSummary.KIND -> guestVersionLabel(v)
    else -> branchenVersionLabel(v) ?: v.kind
}

private val ItemPad = Modifier.padding(horizontal = 16.dp)

/** Sprachen, die das Sprachmodell weniger sicher schreibt (mit „kompakt“: alle), sind als „ungenauer“ gekennzeichnet. */
private fun guestVersionLabel(v: MeetingVersion): String = VersionsLogic.languageLabel(v.lang, english).let {
    if (GuestSummary.accurate(v.lang, GuestSummary.compactModel(v.model))) trf("Kurzfassung auf {0}", it) else trf("Kurzfassung auf {0} (ungenauer)", it)
}

private fun guestButtonLabel(lang: String): String = VersionsLogic.languageLabel(lang, english).let {
    if (GuestSummary.accurate(lang, ModelManager.state.value.set.id == GuestSummary.COMPACT_SET)) trf("Kurzfassung in {0} erstellen", it) else trf("Kurzfassung in {0} erstellen (ungenauer)", it)
}

/**
 * Bereich „Weitere Fassungen“ unter dem Protokoll. [canCreate]: Protokoll fertig und keine Verarbeitung
 * dieser Besprechung läuft. [onCreate] öffnet [VersionCreateSheet].
 */
fun LazyListScope.versionsItems(
    m: Meeting,
    canCreate: Boolean,
    onCreate: () -> Unit,
    evidence: Map<String, List<List<Int>?>> = emptyMap(),
    onCite: (Int) -> Unit = {},
) {
    item(key = "versionsHeader") {
        val jobs by VersionJobs.jobs.collectAsStateWithLifecycle()
        SectionHeader(
            tr("Weitere Fassungen"),
            icon = Icons.Filled.Layers,
            modifier = ItemPad.padding(top = 12.dp),
            trailing = {
                TextButton(
                    onClick = onCreate,
                    enabled = canCreate && m.id !in jobs,
                    modifier = Modifier.testTag("createVersion"),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Erstellen"))
                }
            },
        )
    }
    item(key = "versionsStatus") { VersionJobStatus(m) }
    val guests = GuestSummary.missingLanguages(m)
    if (guests.isNotEmpty()) item(key = "guestSummaries") { GuestSummaryButtons(m, guests, canCreate) }
    if (m.versions.isEmpty()) {
        item(key = "versionsEmpty") {
            Text(
                tr("Kurzfassung, E-Mail-Entwurf, Aktenvermerk, Leichte Sprache, Fassung für eine Zielgruppe oder Übersetzung – aus diesem Protokoll, offline erstellt."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = ItemPad,
            )
        }
    }
    items(VersionsLogic.sorted(m.versions), key = { "version_${it.id}" }) { v -> VersionCard(m, v, evidence["v:${v.id}"], onCite) }
}

/**
 * „Kurzfassung in <Sprache> erstellen“ je Sprache der Gäste ohne Kurzfassung (mehrsprachige Besprechung mit
 * deutschem Protokoll, siehe [GuestSummary]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuestSummaryButtons(m: Meeting, langs: List<String>, canCreate: Boolean) {
    val context = LocalContext.current
    val jobs by VersionJobs.jobs.collectAsStateWithLifecycle()
    Column(ItemPad.fillMaxWidth().testTag("guestSummaries")) {
        Text(
            tr("In der Besprechung wurde auch in anderen Sprachen gesprochen. Kurzfassung für die Gäste in ihrer Sprache:"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            langs.forEach { l ->
                OutlinedButton(
                    onClick = { VersionJobs.start(context, m.id, listOf(Versions.Request(GuestSummary.KIND, "", l))) },
                    enabled = canCreate && m.id !in jobs,
                    modifier = Modifier.testTag("guestSummary_$l"),
                ) { Text(guestButtonLabel(l)) }
            }
        }
    }
}

/** Fortschritt eines laufenden Auftrags oder Ergebnis des letzten (mit Schließen). */
@Composable
private fun VersionJobStatus(m: Meeting) {
    val context = LocalContext.current
    val jobs by VersionJobs.jobs.collectAsStateWithLifecycle()
    val outcomes by VersionJobs.outcomes.collectAsStateWithLifecycle()
    val job = jobs[m.id]
    val outcome = outcomes[m.id]
    val cs = MaterialTheme.colorScheme
    if (job != null) {
        Surface(shape = RoundedCornerShape(18.dp), color = cs.secondaryContainer, modifier = ItemPad.fillMaxWidth()) {
            Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            !job.running -> tr("Wartet auf laufende Verarbeitung …")
                            job.total > 1 -> trf("Weitere Fassung {0} von {1} …", job.step.coerceAtLeast(1), job.total)
                            else -> tr("Weitere Fassung wird erstellt …")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { VersionJobs.cancel(context, m.id) }, modifier = Modifier.testTag("cancelVersion")) {
                        Text(tr("Abbrechen"))
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (job.running && job.progress > 0f) {
                    LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth().padding(end = 12.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(end = 12.dp))
                }
            }
        }
    } else if (outcome != null) {
        val ok = outcome.error == null && !outcome.cancelled && outcome.created == outcome.requested
        val text = when {
            outcome.cancelled -> tr("Abgebrochen.")
            outcome.error != null -> outcome.error
            outcome.created == 0 -> tr("Die Fassung bestand die Belegprüfung nicht (Namen oder Zahlen, die nicht im Protokoll stehen). Bitte erneut versuchen oder eine andere Art wählen.")
            !ok -> trf("{0} von {1} Fassungen erstellt. Die übrigen bestanden die Belegprüfung nicht.", outcome.created, outcome.requested)
            outcome.created == 1 -> tr("Fassung erstellt.")
            else -> trf("{0} Fassungen erstellt.", outcome.created)
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (ok) cs.surfaceContainerHigh else cs.errorContainer,
            modifier = ItemPad.fillMaxWidth(),
        ) {
            Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text, style = MaterialTheme.typography.bodySmall,
                    color = if (ok) cs.onSurface else cs.onErrorContainer,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                )
                IconButton(onClick = { VersionJobs.clearOutcome(m.id) }) {
                    Icon(Icons.Filled.Close, contentDescription = tr("Hinweis schließen"))
                }
            }
        }
    }
}

@Composable
private fun VersionCard(m: Meeting, v: MeetingVersion, sentences: List<List<Int>?>? = null, onCite: (Int) -> Unit = {}) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var expanded by remember(v.id) { mutableStateOf(false) }
    var shareMenu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val label = versionLabel(v)
    val lines = remember(v.text) { v.text.trim().lines() }
    val long = lines.size > COLLAPSED_LINES
    Card(
        modifier = ItemPad.fillMaxWidth().testTag("version_${v.kind}"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 4.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(end = 8.dp))
            val meta = listOfNotNull(
                if (v.createdAt > 0) SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.GERMANY).format(Date(v.createdAt)) else null,
                if (v.kind != "uebersetzung" && v.lang != Versions.baseLang(m.lang.code)) VersionsLogic.languageLabel(v.lang, english) else null,
                if (!VersionsLogic.needsModel(v.kind)) tr("ohne KI") else null,
            )
            if (meta.isNotEmpty()) {
                Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
            if (v.kind == "rolle" && Versions.isExternal(v.role)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(Icons.Filled.VisibilityOff, contentDescription = null, tint = cs.primary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr("Externe Zielgruppe: sensible Angaben anonymisiert"), style = MaterialTheme.typography.labelSmall, color = cs.primary)
                }
            }
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier.padding(end = 8.dp)
                    .then(if (long) Modifier.clickable { expanded = !expanded } else Modifier),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                MarkdownLines(if (expanded || !long) lines else lines.take(COLLAPSED_LINES))
            }
            // Belege je Satz der Fassung (Satz 1, 2, …), nur ausgeklappt
            if (sentences != null && (expanded || !long)) {
                de.protokollki.ui.components.EvidenceMarks(m, "v:${v.id}", sentences, -1, onCite, numbered = true,
                    modifier = Modifier.padding(top = 6.dp, end = 8.dp))
            }
            if (long) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) tr("Weniger anzeigen") else tr("Mehr anzeigen"))
                }
            }
            BranchenVersionActions(m, v)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (v.kind == "email") {
                    TextButton(onClick = { openEmail(context, m, v) }, modifier = Modifier.testTag("versionEmail")) {
                        Icon(Icons.Filled.Email, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Als E-Mail öffnen"))
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { copyVersion(context, m, v) }) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = trf("{0} kopieren", label))
                }
                Box {
                    IconButton(onClick = { shareMenu = true }) {
                        Icon(Icons.Filled.Share, contentDescription = trf("{0} teilen", label))
                    }
                    DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                        Text(
                            tr("Exportieren & teilen"),
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        ExportFormat.entries.forEach { f ->
                            DropdownMenuItem(
                                text = { Text(tr(f.label)) },
                                onClick = { shareMenu = false; shareVersion(context, m, v, f) },
                                modifier = Modifier.testTag("versionShare_${f.name}"),
                            )
                        }
                    }
                }
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.Delete, contentDescription = trf("{0} löschen", label))
                }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("Fassung löschen?")) },
            text = { Text(trf("„{0}“ wird von diesem Gerät gelöscht. Das Protokoll bleibt unverändert.", label)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    MeetingRepository.update(m.id) { cur -> cur.copy(versions = cur.versions.filterNot { it.id == v.id }) }
                }) { Text(tr("Löschen")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Abbrechen")) } },
        )
    }
}

private const val COLLAPSED_LINES = 10

/** Einfache Darstellung der Fassung: Überschriften „#“, Stichpunkte „-“, sonst Absätze. */
@Composable
private fun MarkdownLines(lines: List<String>) {
    val cs = MaterialTheme.colorScheme
    for (raw in lines) {
        val line = raw.trim()
        when {
            line.isEmpty() -> Spacer(Modifier.height(4.dp))
            line.startsWith("#") -> Text(
                line.trimStart('#').trim(),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = cs.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
            line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> Row {
                Text("•", style = MaterialTheme.typography.bodyMedium, color = cs.primary, modifier = Modifier.width(14.dp))
                Text(line.substring(2).trim(), style = MaterialTheme.typography.bodyMedium)
            }
            else -> Text(line, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun copyVersion(context: Context, m: Meeting, v: MeetingVersion) {
    try {
        val text = if (v.kind == "email") v.text.trim() else Exporter.versionPlainText(m, v)
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(versionLabel(v), text))
        Toast.makeText(context, tr("In die Zwischenablage kopiert"), Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(context, tr("Kopieren fehlgeschlagen"), Toast.LENGTH_SHORT).show()
    }
}

private fun shareVersion(context: Context, m: Meeting, v: MeetingVersion, f: ExportFormat) {
    try {
        Exporter.shareVersion(launchContext(context), m, v, f)
    } catch (e: Exception) {
        Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
    }
}

/** E-Mail-App mit Betreff und Text öffnen (keine Adresse vorbelegt). */
private fun openEmail(context: Context, m: Meeting, v: MeetingVersion) {
    val (subject, body) = VersionsLogic.emailParts(v.text, m.title.ifBlank { tr("Besprechung") })
    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
    }
    try {
        launchContext(context).startActivity(intent)
    } catch (e: android.content.ActivityNotFoundException) {
        Toast.makeText(context, tr("Keine E-Mail-App gefunden. Der Text wurde kopiert."), Toast.LENGTH_LONG).show()
        runCatching {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(subject, "$subject\n\n$body"))
        }
    }
}

// ================================================================ Erstellen

/**
 * Blatt „Weitere Fassung erstellen“: Art wählen (mit Zielgruppe, Person oder Sprache), dann am Handy über
 * das Sprachmodell (Verarbeitungsdienst, nie parallel zu einer Verarbeitung) oder am PC über die
 * .protokoll-Datei. [onMessage]: Rückmeldung als Snackbar.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VersionCreateSheet(m: Meeting, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ms by remember { ModelManager.state }.collectAsStateWithLifecycle()
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val people = remember(m.tasks, m.speakers, m.participants) { VersionsLogic.people(m) }
    val languages = remember(m.lang) { VersionsLogic.languages(m.lang.code) }
    var kind by remember { mutableStateOf("kurzfassung") }
    var role by remember { mutableStateOf("") }
    var person by remember { mutableStateOf(people.firstOrNull().orEmpty()) }
    var lang by remember { mutableStateOf(if ("en" in languages) "en" else languages.first()) }
    var langMenu by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }

    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val request = VersionsLogic.request(m, kind, if (kind == "meine_aufgaben") person else role, lang)
    val modelReady = !VersionsLogic.needsModel(kind) || VersionJobs.testModel != null || ms.installed
    val othersBusy = meetings.any { it.isBusy } || VersionJobs.active

    ModalBottomSheet(onDismissRequest = { if (!working) onDismiss() }, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(tr("Weitere Fassung erstellen"), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                tr("Entsteht aus diesem Protokoll. Namen und Zahlen, die nicht im Material stehen, werden entfernt."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            val branchKinds = remember(settings.branche, settings.subareas) {
                VersionsLogic.branchKinds(settings.branche.name, settings.subareas.map { it.name })
            }
            @Composable
            fun KindRow(k: String) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = kind == k, onClick = {
                            kind = k
                            role = VersionsLogic.defaultRole(m, k, settings.branche.name)
                        }, role = Role.RadioButton)
                        .padding(vertical = 4.dp)
                        .testTag("kind_$k"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = kind == k, onClick = null)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr(VersionsLogic.kindLabel(k)), style = MaterialTheme.typography.titleSmall)
                        Text(
                            tr(VersionsLogic.kindHint(k)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val ownBranch = branchKinds.size > 1
            if (ownBranch) {
                Text(trf("Für {0}", tr(settings.branche.label)), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
                branchKinds.forEach { KindRow(it) }
                Text(tr("Allgemein"), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            }
            VersionsLogic.CREATE_KINDS.forEach { KindRow(it) }
            if (!ownBranch) branchKinds.forEach { KindRow(it) }
            Spacer(Modifier.height(8.dp))
            when (kind) {
                "rolle" -> {
                    OutlinedTextField(
                        value = role,
                        onValueChange = { role = it.take(80) },
                        label = { Text(tr("Zielgruppe")) },
                        placeholder = { Text(tr("z. B. Leitung, Team, Angehörige")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("versionRole"),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VersionsLogic.ROLE_SUGGESTIONS.forEach { s ->
                            FilterChip(selected = role.trim().equals(s, ignoreCase = true), onClick = { role = s },
                                label = { Text(tr(s)) })
                        }
                    }
                    if (Versions.isExternal(role)) {
                        Text(
                            tr("Externe Zielgruppe: Namen anderer Klienten und sensible Begriffe werden anonymisiert."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                "meine_aufgaben" -> {
                    if (people.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            people.forEach { p ->
                                FilterChip(selected = person == p, onClick = { person = p }, label = { Text(p) },
                                    modifier = Modifier.testTag("person_$p"))
                            }
                        }
                    }
                    OutlinedTextField(
                        value = person,
                        onValueChange = { person = it.take(80) },
                        label = { Text(tr("Name")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("versionPerson"),
                    )
                }
                "uebersetzung" -> {
                    Box {
                        OutlinedButton(onClick = { langMenu = true }, modifier = Modifier.fillMaxWidth().testTag("versionLang")) {
                            Text(trf("Zielsprache: {0}", VersionsLogic.languageLabel(lang, english)), modifier = Modifier.weight(1f))
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                        }
                        DropdownMenu(expanded = langMenu, onDismissRequest = { langMenu = false },
                            modifier = Modifier.heightIn(max = 360.dp)) {
                            languages.forEach { code ->
                                DropdownMenuItem(
                                    text = { Text(VersionsLogic.languageLabel(code, english)) },
                                    onClick = { lang = code; langMenu = false },
                                    modifier = Modifier.testTag("lang_$code"),
                                )
                            }
                        }
                    }
                    Text(
                        tr("Namen, Zahlen und Fristen bleiben unverändert; Quellenbelege bleiben erhalten."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                else -> BranchenKindInput(m, kind, settings.branche.name, people, role) { role = it }
            }
            Spacer(Modifier.height(14.dp))
            if (!modelReady) {
                Text(
                    tr("Für diese Fassung bitte zuerst die KI-Modelle herunterladen – oder am PC erstellen."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
            } else if (othersBusy && VersionsLogic.needsModel(kind)) {
                Text(
                    tr("Startet, sobald die laufende Verarbeitung fertig ist."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
            }
            Button(
                onClick = {
                    val r = request ?: return@Button
                    if (VersionJobs.start(context, m.id, listOf(r))) onDismiss()
                    else onMessage(tr("Für diese Besprechung wird gerade schon eine Fassung erstellt."))
                },
                enabled = request != null && modelReady && !working,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("createOnPhone"),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Filled.PhoneAndroid, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Am Handy erstellen"))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    val r = request ?: return@OutlinedButton
                    working = true
                    scope.launch {
                        try {
                            val f = PcTransfer.createPackage(context, m, versions = listOf(r))
                            PcTransfer.share(launchContext(context), f, m)
                            onDismiss()
                        } catch (e: Exception) {
                            onMessage(e.message ?: tr("Die Datei konnte nicht erstellt werden."))
                        } finally {
                            working = false
                        }
                    }
                },
                enabled = request != null && !working,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("createOnPc"),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Filled.Computer, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Am PC erstellen"))
            }
            Text(
                tr("Am PC: Die Datei geht mit diesem Wunsch an „Protokoll KI für Windows“; die Fassung kommt mit dem Protokoll zurück in die App."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

// ================================================================ Einstellungen

/** Einstellungen → Protokoll: „Standard-Fassungen“ (nach jeder Verarbeitung automatisch, Standard aus). */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AutoVersionsSetting() {
    val context = LocalContext.current
    remember { VersionDefaults.init(context) }
    val kinds by VersionDefaults.kinds.collectAsStateWithLifecycle()
    Column(Modifier.padding(16.dp)) {
        Text(tr("Standard-Fassungen"), style = MaterialTheme.typography.titleSmall)
        Text(
            tr("Entstehen nach jeder Verarbeitung automatisch zusätzlich zum Protokoll (dauert etwas länger). Einzeln jederzeit in der Besprechung unter „Weitere Fassungen“."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VersionsLogic.AUTO_KINDS.forEach { k ->
                val on = k in kinds
                FilterChip(
                    selected = on,
                    onClick = { VersionDefaults.set(context, k, !on) },
                    label = { Text(tr(VersionsLogic.kindLabel(k))) },
                    modifier = Modifier.testTag("autoVersion_$k"),
                )
            }
        }
    }
}
