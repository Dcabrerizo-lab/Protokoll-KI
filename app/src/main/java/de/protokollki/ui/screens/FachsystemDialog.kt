package de.protokollki.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.AppSettings
import de.protokollki.data.Meeting
import de.protokollki.engine.ModelManager
import de.protokollki.engine.Versions
import de.protokollki.export.Exporter
import de.protokollki.export.Fachsystem
import de.protokollki.export.PdfA
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.service.VersionJobs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/*
 * „Ins Fachsystem“: Pflegebericht, Verlauf/Aktenvermerk, Arztbrief-/Befundentwurf oder Hilfeplan-Fortschreibung
 * Feld für Feld kopieren oder als GDT, PDF/A, FHIR-JSON, CSV oder JSON ausgeben (export/Fachsystem.kt, PdfA.kt).
 * Nichts verlässt das Gerät ohne Tippen: Kopieren, Teilen oder Ablegen im selbst gewählten GDT-Ordner.
 */

/** Einstellungen „Ins Fachsystem“ (eigene SharedPreferences, damit AppSettings unberührt bleibt). */
data class FachSettings(
    val ziel: String = "",              // leer = nach Branche
    val gdtTree: String = "",           // SAF-Ordner (content://…) für GDT-Dateien
    val gdtReceiver: String = "PRAX",
    val gdtSender: String = "PROTOKI",
    val gdtVersion: String = "03.00",
    val gdtCharset: Int = 3,
    val gdtPdf: Boolean = true,
) {
    fun ziel(branche: String): Fachsystem.Ziel = Fachsystem.Ziel.of(ziel) ?: Fachsystem.defaultZiel(branche)
    fun gdt(pdfPath: String = "") = Fachsystem.GdtOptions(gdtReceiver, gdtSender, gdtVersion, gdtCharset, pdfPath)
}

object FachSettingsStore {
    private fun prefs(c: Context) = c.getSharedPreferences("fachsystem", Context.MODE_PRIVATE)

    fun load(c: Context): FachSettings = prefs(c).let { p ->
        FachSettings(
            ziel = p.getString("ziel", "") ?: "",
            gdtTree = p.getString("gdtTree", "") ?: "",
            gdtReceiver = p.getString("gdtReceiver", "PRAX") ?: "PRAX",
            gdtSender = p.getString("gdtSender", "PROTOKI") ?: "PROTOKI",
            gdtVersion = p.getString("gdtVersion", "03.00") ?: "03.00",
            gdtCharset = p.getInt("gdtCharset", 3),
            gdtPdf = p.getBoolean("gdtPdf", true),
        )
    }

    fun save(c: Context, s: FachSettings) {
        prefs(c).edit()
            .putString("ziel", s.ziel).putString("gdtTree", s.gdtTree)
            .putString("gdtReceiver", s.gdtReceiver).putString("gdtSender", s.gdtSender)
            .putString("gdtVersion", s.gdtVersion).putInt("gdtCharset", s.gdtCharset).putBoolean("gdtPdf", s.gdtPdf)
            .apply()
    }

    /** Datei im gewählten Ordner anlegen oder (gleicher Name, z. B. die feste GDT-Datei) überschreiben. */
    fun writeToTree(c: Context, tree: Uri, name: String, mime: String, bytes: ByteArray): Uri {
        val r = c.contentResolver
        val docId = DocumentsContract.getTreeDocumentId(tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        var target: Uri? = null
        r.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                if (cur.getString(1) == name) { target = DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0)); break }
            }
        }
        val uri = target ?: DocumentsContract.createDocument(r, parent, mime, name)
            ?: throw IllegalStateException(tr("Datei konnte im Ordner nicht angelegt werden"))
        (r.openOutputStream(uri, "wt") ?: throw IllegalStateException(tr("Ordner nicht beschreibbar"))).use { it.write(bytes) }
        return uri
    }
}

/** Feldinhalt in die Zwischenablage; Personen-/Gesundheitsdaten als vertraulich markiert (Android 13+). */
private fun copyField(context: Context, label: String, text: String) {
    try {
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        Toast.makeText(context, trf("„{0}“ kopiert", label), Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(context, tr("Kopieren fehlgeschlagen"), Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FachsystemDialog(m: Meeting, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val fs = remember { FachSettingsStore.load(context) }
    val ziel = fs.ziel(settings.branche.name)
    var kind by rememberSaveable { mutableStateOf(ziel.kinds.firstOrNull { Fachsystem.versionFor(m, it) != null } ?: ziel.kinds.first()) }
    var pid by rememberSaveable { mutableStateOf("") }
    var last by rememberSaveable { mutableStateOf("") }
    var first by rememberSaveable { mutableStateOf("") }
    var birth by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val doc = remember(m, kind, settings.organization) { Fachsystem.build(m, kind, settings.organization) }
    val fields = remember(doc) { Fachsystem.fields(doc) }
    val patient = Fachsystem.Patient(pid.trim(), last.trim(), first.trim(), birth.trim())
    val ms by remember { ModelManager.state }.collectAsStateWithLifecycle()
    val jobs by VersionJobs.jobs.collectAsStateWithLifecycle()
    val generating = m.id in jobs

    fun output(f: Fachsystem.Format) {
        if (busy) return
        busy = true
        scope.launch {
            val msg = try {
                withContext(Dispatchers.IO) { produce(context, doc, patient, f, fs) }
            } catch (e: Exception) {
                trf("Ausgabe fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler"))
            }
            busy = false
            msg?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding().testTag("fachsystemDialog"),
            topBar = {
                TopAppBar(
                    title = { Text(tr("Ins Fachsystem")) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = tr("Schließen")) } },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(trf("Zielsystem: {0}", tr(ziel.label)), style = MaterialTheme.typography.titleSmall)
                Text(tr(ziel.hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Text(tr("Dokumentart"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                val kinds = ziel.kinds + Fachsystem.KINDS.map { it.key }.filter { it !in ziel.kinds }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    kinds.forEach { k ->
                        FilterChip(
                            selected = kind == k, onClick = { kind = k },
                            label = { Text(tr(Fachsystem.kind(k).label) + if (Fachsystem.versionFor(m, k) != null) " ✓" else "") },
                            modifier = Modifier.testTag("fachKind_$k"),
                        )
                    }
                }
                Text(
                    if (doc.fromVersion) tr("Ausformulierte Fassung vorhanden – bitte vor der Übernahme prüfen.")
                    else if (kind == "protokoll") tr("Inhalt aus dem Protokoll.")
                    else tr("Noch keine ausformulierte Fassung dieser Art: Der Inhalt ist aus dem Protokoll zusammengestellt. Ausformulieren lässt sie sich hier am Handy oder am PC."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Entwurf am Handy über die Fassungen (Versions.FACH_KINDS, Erzeugung in VersionJobs)
                if (kind in Versions.FACH_KINDS && !doc.fromVersion) {
                    if (generating) {
                        Text(tr("Entwurf wird erstellt …"), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { jobs[m.id]?.progress ?: 0f }, modifier = Modifier.fillMaxWidth())
                    } else {
                        val ready = ms.installed || VersionJobs.testModel != null
                        OutlinedButton(
                            onClick = {
                                val person = listOf(first.trim(), last.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                                if (!VersionJobs.start(context, m.id, listOf(Versions.Request(kind, role = person)))) {
                                    Toast.makeText(context, tr("Für diese Besprechung wird gerade schon eine Fassung erstellt."), Toast.LENGTH_LONG).show()
                                }
                            },
                            enabled = ready,
                            modifier = Modifier.fillMaxWidth().testTag("fachGenerate"),
                        ) { Text(tr("Entwurf am Handy ausformulieren")) }
                        if (!ready) {
                            Text(tr("Für diese Fassung bitte zuerst die KI-Modelle herunterladen – oder am PC erstellen."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        } else {
                            Text(tr("Name der Person unten eintragen, damit der Entwurf nur sie betrifft."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                Text(tr("Felder zum Kopieren"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column {
                        fields.forEachIndexed { i, (label, value) ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Row(
                                Modifier.fillMaxWidth().clickable { copyField(context, tr(label), value) }.padding(start = 14.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(tr(label), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    Text(value, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { copyField(context, tr(label), value) }) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = trf("{0} kopieren", tr(label)))
                                }
                            }
                        }
                    }
                }

                Text(tr("Patient/Klient (optional, wird nicht gespeichert)"), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(pid, { pid = it.take(40) }, label = { Text(tr("Nummer")) }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(birth, { birth = it.take(10) }, label = { Text(tr("Geburtsdatum")) }, singleLine = true,
                        placeholder = { Text(tr("TT.MM.JJJJ")) }, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(last, { last = it.take(80) }, label = { Text(tr("Nachname")) }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(first, { first = it.take(80) }, label = { Text(tr("Vorname")) }, singleLine = true, modifier = Modifier.weight(1f))
                }

                Text(tr("Ausgabe"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                val formats = ziel.formats.filter { it != Fachsystem.Format.CLIPBOARD } +
                    Fachsystem.Format.entries.filter { it != Fachsystem.Format.CLIPBOARD && it !in ziel.formats }
                formats.forEachIndexed { i, f ->
                    val label = tr(f.label) + if (f == Fachsystem.Format.GDT && fs.gdtTree.isNotEmpty()) " → " + tr("GDT-Ordner") else ""
                    if (i == 0) {
                        FilledTonalButton(onClick = { output(f) }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("fachOut_${f.key}")) { Text(label) }
                    } else {
                        OutlinedButton(onClick = { output(f) }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("fachOut_${f.key}")) { Text(label) }
                    }
                }
                Text(
                    tr("Entwurf aus einer KI-gestützten Auswertung – vor der Übernahme ins Fachsystem fachlich prüfen."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

/** Datei erzeugen und teilen bzw. in den GDT-Ordner legen; Rückgabe: Meldung für den Toast (null = Teilen-Dialog). */
private fun produce(context: Context, doc: Fachsystem.Doc, p: Fachsystem.Patient, f: Fachsystem.Format, fs: FachSettings): String? {
    val base = Fachsystem.fileBase(doc)
    fun pdf(): ByteArray? = PdfA.systemFont()?.let { PdfA.document(doc, p, it) }
    when (f) {
        Fachsystem.Format.GDT -> {
            val tree = fs.gdtTree.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
            if (tree != null) {
                var pdfName = ""
                if (fs.gdtPdf) pdf()?.let { bytes ->
                    pdfName = "$base.pdf"
                    FachSettingsStore.writeToTree(context, tree, pdfName, "application/pdf", bytes)
                }
                val name = Fachsystem.gdtFileName(fs.gdt())
                FachSettingsStore.writeToTree(context, tree, name, "application/octet-stream", Fachsystem.gdtBytes(doc, p, fs.gdt(pdfName)))
                return trf("{0} im GDT-Ordner abgelegt", name)
            }
            val file = File(Exporter.exportDir(context), Fachsystem.gdtFileName(fs.gdt()))
            file.writeBytes(Fachsystem.gdtBytes(doc, p, fs.gdt()))
            share(context, file, f.mime, doc)
        }
        Fachsystem.Format.PDFA -> {
            val bytes = pdf() ?: return tr("Keine passende Schrift auf dem Gerät gefunden – PDF/A nicht möglich.")
            share(context, File(Exporter.exportDir(context), "$base.pdf").apply { writeBytes(bytes) }, f.mime, doc)
        }
        Fachsystem.Format.FHIR -> {
            val ids = List(3) { UUID.randomUUID().toString() }
            share(context, File(Exporter.exportDir(context), "$base (FHIR).json").apply {
                writeText(Fachsystem.fhir(doc, p, ids).toString(2), Charsets.UTF_8)
            }, f.mime, doc)
        }
        Fachsystem.Format.CSV -> share(context, File(Exporter.exportDir(context), "$base.csv").apply {
            writeText(Fachsystem.csv(doc, p), Charsets.UTF_8)
        }, f.mime, doc)
        Fachsystem.Format.JSON -> share(context, File(Exporter.exportDir(context), "$base.json").apply {
            writeText(Fachsystem.json(doc, p).toString(2), Charsets.UTF_8)
        }, f.mime, doc)
        Fachsystem.Format.CLIPBOARD -> Unit
    }
    return null
}

private fun share(context: Context, file: File, mime: String, doc: Fachsystem.Doc) {
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        Exporter.shareFile(context, file, mime, "${doc.kind.label}: ${doc.title}", tr("Teilen"))
    }
}

/** Einstellungsgruppe „Ins Fachsystem“ (Einstellungen): Zielsystem und GDT-Ausgabe. */
@Composable
fun FachsystemSettingsGroup() {
    val context = LocalContext.current
    val app by AppSettings.state.collectAsStateWithLifecycle()
    var s by remember { mutableStateOf(FachSettingsStore.load(context)) }
    var pickZiel by remember { mutableStateOf(false) }
    fun save(n: FachSettings) { s = n; FachSettingsStore.save(context, n) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            save(s.copy(gdtTree = uri.toString()))
        }
    }
    val ziel = s.ziel(app.branche.name)
    SettingsGroup(tr("Ins Fachsystem")) {
        Row(
            Modifier.fillMaxWidth().clickable { pickZiel = true }.padding(horizontal = 16.dp, vertical = 12.dp).testTag("fachZiel"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(tr("Zielsystem"), style = MaterialTheme.typography.bodyMedium)
                Text(
                    tr(ziel.label) + if (s.ziel.isEmpty()) " · " + tr("nach Arbeitsfeld") else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (ziel == Fachsystem.Ziel.PRAXIS || s.gdtTree.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("GDT-Ausgabe"), style = MaterialTheme.typography.titleSmall)
                Text(
                    tr("Ordner, den die Praxissoftware überwacht (z. B. ein synchronisierter Austauschordner). Ohne Ordner wird die GDT-Datei geteilt."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { folder.launch(null) }) {
                        Icon(Icons.Filled.Folder, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (s.gdtTree.isEmpty()) tr("Ordner wählen") else tr("Ordner ändern"))
                    }
                    if (s.gdtTree.isNotEmpty()) {
                        TextButton(onClick = { save(s.copy(gdtTree = "")) }) { Text(tr("Kein Ordner")) }
                    }
                }
                if (s.gdtTree.isNotEmpty()) {
                    Text(Uri.decode(Uri.parse(s.gdtTree).lastPathSegment ?: s.gdtTree), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(s.gdtReceiver, { save(s.copy(gdtReceiver = it.take(8))) }, singleLine = true,
                        label = { Text(tr("Empfänger-Kürzel")) }, modifier = Modifier.weight(1f))
                    OutlinedTextField(s.gdtSender, { save(s.copy(gdtSender = it.take(8))) }, singleLine = true,
                        label = { Text(tr("Sender-Kürzel")) }, modifier = Modifier.weight(1f))
                }
                Text(trf("Dateiname: {0}", Fachsystem.gdtFileName(s.gdt())), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("03.00" to "GDT 3.0", "02.10" to "GDT 2.1").forEach { (v, l) ->
                        FilterChip(selected = s.gdtVersion == v, onClick = { save(s.copy(gdtVersion = v)) }, label = { Text(l) })
                    }
                    listOf(3 to "ISO 8859-1", 2 to "CP 437").forEach { (v, l) ->
                        FilterChip(selected = s.gdtCharset == v, onClick = { save(s.copy(gdtCharset = v)) }, label = { Text(l) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("PDF/A daneben ablegen und verweisen"), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = s.gdtPdf, onCheckedChange = { save(s.copy(gdtPdf = it)) })
                }
            }
        }
    }
    if (pickZiel) {
        AlertDialog(
            onDismissRequest = { pickZiel = false },
            title = { Text(tr("Zielsystem")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val options = listOf("" to trf("Nach Arbeitsfeld ({0})", tr(Fachsystem.defaultZiel(app.branche.name).label))) +
                        Fachsystem.Ziel.entries.map { it.key to tr(it.label) }
                    options.forEach { (k, label) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { save(s.copy(ziel = k)); pickZiel = false }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = s.ziel == k, onClick = { save(s.copy(ziel = k)); pickZiel = false })
                            Column {
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                                Fachsystem.Ziel.of(k)?.let {
                                    Text(tr(it.hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickZiel = false }) { Text(tr("Schließen")) } },
        )
    }
}
