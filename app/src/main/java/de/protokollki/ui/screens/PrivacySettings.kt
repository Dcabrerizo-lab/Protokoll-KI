package de.protokollki.ui.screens

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.HowToReg
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.audio.Recorder
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.privacy.AppLock
import de.protokollki.privacy.PrivacyReport
import de.protokollki.privacy.Consent
import de.protokollki.privacy.Retention
import de.protokollki.privacy.RetentionImpact
import de.protokollki.privacy.retentionImpact
import de.protokollki.service.ProcessingService
import de.protokollki.tts.ReadAloud
import de.protokollki.ui.components.UiScope
import de.protokollki.ui.components.findActivity
import de.protokollki.ui.components.prepareShareUri
import de.protokollki.ui.components.startShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val RetentionOptions get() = listOf(0 to tr("Nie"), 7 to tr("7 Tage"), 30 to tr("30 Tage"), 90 to tr("90 Tage"), 365 to tr("1 Jahr"))

/** „Ganze Besprechung löschen nach“ (wie am PC: aus, 90 Tage, 1 Jahr, 10 Jahre). */
private val MeetingRetentionOptions get() = listOf(0 to tr("Nie"), 90 to tr("90 Tage"), 365 to tr("1 Jahr"), 3650 to tr("10 Jahre"))

private fun toastMain(context: Context, text: String) {
    Handler(Looper.getMainLooper()).post {
        Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()
    }
}

/** Einstellungen „Datenschutz & Sicherheit“. */
@Composable
fun PrivacySecurityGroup() {
    val context = LocalContext.current
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val lockAvailable = remember { runCatching { AppLock.isAvailable(context) }.getOrDefault(false) }

    var pendingRetention by remember { mutableStateOf<Pair<Int, Int>?>(null) }   // (Audio, Besprechung) in Tagen
    var showDeletionLog by remember { mutableStateOf(false) }
    var creatingReport by remember { mutableStateOf(false) }
    var deleteStep by remember { mutableStateOf(0) }   // 0 = kein Dialog, 1 = erste, 2 = zweite Bestätigung
    var deleting by remember { mutableStateOf(false) }
    // Fortschritt Sichern/Übernehmen (null = nichts läuft); außerhalb der Ansicht, damit Drehen keinen zweiten Lauf
    // zulässt (P2026-12-57)
    val bulk by de.protokollki.transfer.PcTransfer.bulkProgress.collectAsStateWithLifecycle()

    // Handywechsel (P2026-12-48): Die App ist von Cloud-Sicherung und Geräteumzug ausgeschlossen. Deshalb hier
    // ausdrücklich: alles in einen Ordner sichern und auf dem neuen Handy aus dem Ordner übernehmen.
    fun runBulk(backup: Boolean, tree: android.net.Uri) {
        val app = context.applicationContext
        val progress = de.protokollki.transfer.PcTransfer.bulkProgress
        if (!progress.compareAndSet(null, tr("Bitte warten …"))) return
        UiScope.launch {
            val r = runCatching {
                if (backup) de.protokollki.transfer.PcTransfer.backupAll(app, tree) { i, n -> progress.value = trf("{0} von {1}", i, n) }
                else de.protokollki.transfer.PcTransfer.restoreAll(app, tree) { i, n -> progress.value = trf("{0} von {1}", i, n) }
            }
            progress.value = null
            val res = r.getOrNull()
            toastMain(app, when {
                res == null -> tr("Der Ordner konnte nicht gelesen oder beschrieben werden.")
                backup && res.failed == 0 -> trf("{0} Besprechungen gesichert.", res.ok)
                backup -> trf("{0} Besprechungen gesichert, {1} nicht (gerade in Arbeit oder Speicher voll).", res.ok, res.failed)
                res.ok == 0 && res.failed == 0 && res.settings -> tr("Einstellungen übernommen.")
                res.ok == 0 && res.failed == 0 -> tr("In diesem Ordner liegen keine gesicherten Besprechungen.")
                res.failed == 0 -> trf("{0} Besprechungen übernommen.", res.ok)
                else -> trf("{0} Besprechungen übernommen, {1} Dateien nicht lesbar.", res.ok, res.failed)
            })
        }
    }
    val backupTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runBulk(true, uri)
    }
    val restoreTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runBulk(false, uri)
    }

    fun applyRetention(audioDays: Int, meetingDays: Int) {
        AppSettings.update { it.copy(audioRetentionDays = audioDays, meetingRetentionDays = meetingDays) }
        val app = context.applicationContext
        UiScope.launch {
            withContext(Dispatchers.IO) { runCatching { Retention.apply(app) } }
        }
    }

    /** Was neue Fristen sofort löschen würden (gleiche Regeln wie beim Anwenden). */
    fun impactOf(audioDays: Int, meetingDays: Int): RetentionImpact =
        retentionImpact(meetings, System.currentTimeMillis(), audioDays, meetingDays)

    fun changeRetention(audioDays: Int, meetingDays: Int) {
        if (impactOf(audioDays, meetingDays).isEmpty) applyRetention(audioDays, meetingDays)
        else pendingRetention = audioDays to meetingDays
    }

    SettingsGroup(tr("Datenschutz & Sicherheit")) {
        // ------------------------------------------------ App-Sperre
        SwitchRow(
            icon = Icons.Filled.Fingerprint,
            title = tr("App-Sperre"),
            subtitle = if (lockAvailable || settings.appLock) {
                tr("Beim Öffnen per Fingerabdruck, Gesicht oder Geräte-PIN entsperren (nach 1 Minute im Hintergrund).")
            } else {
                tr("Richten Sie zuerst eine Displaysperre (PIN, Muster oder Fingerabdruck) auf dem Gerät ein.")
            },
            checked = settings.appLock,
            enabled = lockAvailable || settings.appLock,
            onChange = { on ->
                if (!on) {
                    AppSettings.update { it.copy(appLock = false) }
                } else {
                    val activity = context.findActivity()
                    if (activity == null) {
                        toastMain(context, tr("App-Sperre konnte nicht aktiviert werden."))
                    } else {
                        runCatching {
                            AppLock.authenticate(
                                activity,
                                {
                                    AppSettings.update { it.copy(appLock = true) }
                                    toastMain(context, tr("App-Sperre ist aktiv."))
                                },
                                { msg -> toastMain(context, msg.ifBlank { tr("Bestätigung abgebrochen.") }) },
                            )
                        }.onFailure { e ->
                            toastMain(context, e.message ?: tr("App-Sperre konnte nicht aktiviert werden."))
                        }
                    }
                }
            },
        )
        GroupDivider()
        // ------------------------------------------------ Screenshots
        SwitchRow(
            icon = Icons.Filled.VisibilityOff,
            title = tr("Screenshots blockieren"),
            subtitle = tr("Verhindert Bildschirmfotos und verbirgt Inhalte in der Übersicht der zuletzt genutzten Apps."),
            checked = settings.blockScreenshots,
            onChange = { v -> AppSettings.update { it.copy(blockScreenshots = v) } },
        )
        GroupDivider()
        // ------------------------------------------------ Löschfrist
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RowIcon(Icons.Filled.DeleteSweep)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Audio automatisch löschen nach"), style = MaterialTheme.typography.titleSmall)
                    Text(
                        tr("Transkript und Protokoll bleiben erhalten."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RetentionOptions.forEach { (days, label) ->
                    FilterChip(
                        selected = settings.audioRetentionDays == days,
                        onClick = {
                            if (settings.audioRetentionDays != days) changeRetention(days, settings.meetingRetentionDays)
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
        GroupDivider()
        // ------------------------------------------------ Ganze Besprechung
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RowIcon(Icons.Filled.DeleteSweep)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Ganze Besprechung löschen nach"), style = MaterialTheme.typography.titleSmall)
                    Text(
                        tr("Gezählt ab dem Tag der Besprechung. Ausgenommen: freigegebene Protokolle, „Nicht automatisch löschen“ und laufende Aufnahmen."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MeetingRetentionOptions.forEach { (days, label) ->
                    FilterChip(
                        selected = settings.meetingRetentionDays == days,
                        onClick = {
                            if (settings.meetingRetentionDays != days) changeRetention(settings.audioRetentionDays, days)
                        },
                        label = { Text(label) },
                        modifier = Modifier.testTag("meetingRetention_$days"),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { showDeletionLog = true }, modifier = Modifier.testTag("deletionLog")) {
                Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Löschprotokoll"))
            }
        }
        GroupDivider()
        // ------------------------------------------------ Einwilligung
        SwitchRow(
            icon = Icons.Filled.HowToReg,
            title = tr("Einwilligung vor jeder Aufnahme abfragen"),
            subtitle = if (!settings.askConsent && Consent.recommendedFor(settings.branche)) {
                trf("Empfohlen für {0}: vor der Aufnahme erscheint der Hinweis mit „Einwilligung erfassen“ (abhaken oder gesprochen).", tr(settings.branche.label))
            } else {
                tr("Vor der Aufnahme erscheint der Hinweis mit „Einwilligung erfassen“ (abhaken oder gesprochen); steht im Protokoll.")
            },
            checked = settings.askConsent,
            onChange = { v -> AppSettings.update { it.copy(askConsent = v) } },
        )
        GroupDivider()
        // ------------------------------------------------ Immer schwärzen
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RowIcon(Icons.Filled.VisibilityOff)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Immer schwärzen"), style = MaterialTheme.typography.titleSmall)
                    Text(
                        tr("Namen oder Begriffe, die in anonymisierten Exporten immer ersetzt werden – zusätzlich zu den automatisch erkannten."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            TermChipsEditor(
                terms = settings.customTerms,
                onChange = { list -> AppSettings.update { it.copy(customTerms = list) } },
                placeholder = tr("z. B. Name eines Klienten"),
            )
        }
        GroupDivider()
        // ------------------------------------------------ Beim Speichern schwärzen
        val save by de.protokollki.data.SaveOptions.state.collectAsStateWithLifecycle()
        Box(Modifier.testTag("redactOnSave")) {
            SwitchRow(
                icon = Icons.Filled.VisibilityOff,
                title = tr("Beim Speichern schwärzen"),
                subtitle = tr("Nach der Verarbeitung werden Transkript, Protokoll, Aufgaben und Fassungen nur geschwärzt gespeichert: Namen werden zu „Person A“ (dieselbe Person bleibt über Sitzungen gleich), dazu „Immer schwärzen“, Telefonnummern, Adressen. Ein Original wird nicht aufbewahrt."),
                checked = save.redactOnSave,
                onChange = { v -> de.protokollki.data.SaveOptions.update { it.copy(redactOnSave = v) } },
            )
        }
        Box(Modifier.testTag("redactDeleteAudio")) {
            SwitchRow(
                icon = Icons.Filled.DeleteSweep,
                title = tr("Aufnahme danach löschen"),
                subtitle = tr("Die Aufnahme enthält die Namen weiterhin. Ohne Aufnahme lassen sich Belege nur lesen, nicht abspielen."),
                checked = save.deleteAudio && save.redactOnSave,
                enabled = save.redactOnSave,
                onChange = { v -> de.protokollki.data.SaveOptions.update { it.copy(deleteAudio = v) } },
            )
        }
        GroupDivider()
        // ------------------------------------------------ Nachweis & Löschen
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = !creatingReport,
                onClick = {
                    creatingReport = true
                    val app = context.applicationContext
                    UiScope.launch {
                        try {
                            val uri = withContext(Dispatchers.IO) {
                                prepareShareUri(app, PrivacyReport.create(app))
                            }
                            startShare(context, uri, "application/pdf", tr("Datenschutz-Nachweis"))
                        } catch (e: Exception) {
                            toastMain(context, trf("Nachweis konnte nicht erstellt werden: {0}", e.message ?: tr("unbekannter Fehler")))
                        } finally {
                            creatingReport = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (creatingReport) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.VerifiedUser, contentDescription = null)
                }
                Spacer(Modifier.width(8.dp))
                Text(if (creatingReport) tr("Nachweis wird erstellt …") else tr("Datenschutz-Nachweis erstellen"))
            }
            Text(
                tr("PDF für Datenschutzbeauftragte: Verarbeitung nur auf dem Gerät, Netzwerknutzung, Speicherort, Löschfrist."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            // ------------------------------------------------ Handywechsel
            Text(tr("Handywechsel"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("Aus Datenschutzgründen sichert die App nichts in der Cloud und zieht nicht automatisch mit auf ein neues Handy um. Vor dem Wechsel: „Alles sichern“ in einen Ordner (z. B. USB-Stick oder PC), den Ordner auf das neue Handy kopieren und dort „Sicherung übernehmen“ wählen."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // P2026-12-51: was mitkommt, was neu einzurichten ist, und dass die Sicherung unverschlüsselt ist
            Text(
                tr("Gesichert werden alle Besprechungen mit Aufnahmen und Fotos, Einstellungen, eigenes Wörterbuch, Stimmprofile, eigene Vorlagen und Ordner. Neu einrichten müssen Sie: Verbindung zum Hausserver, Teams und App-Sperre. Die Sicherung ist nicht verschlüsselt – bewahren Sie den Ordner sicher auf und löschen Sie ihn nach dem Wechsel."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("backupHint"),
            )
            OutlinedButton(
                onClick = { backupTree.launch(null) },
                enabled = bulk == null,
                modifier = Modifier.fillMaxWidth().testTag("backupAll"),
            ) {
                Icon(Icons.Filled.Backup, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(bulk ?: tr("Alles sichern"))
            }
            OutlinedButton(
                onClick = { restoreTree.launch(null) },
                enabled = bulk == null,
                modifier = Modifier.fillMaxWidth().testTag("restoreAll"),
            ) {
                Icon(Icons.Filled.Restore, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Sicherung übernehmen"))
            }
            Spacer(Modifier.height(4.dp))
            OutlinedButton(
                onClick = { deleteStep = 1 },
                enabled = !deleting,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                if (deleting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.DeleteForever, contentDescription = null)
                }
                Spacer(Modifier.width(8.dp))
                Text(tr("Alle Daten löschen"))
            }
        }
    }

    // ---------------------------------------------------------------- Dialoge

    pendingRetention?.let { (audioDays, meetingDays) ->
        val impact = impactOf(audioDays, meetingDays)
        AlertDialog(
            onDismissRequest = { pendingRetention = null },
            icon = { Icon(Icons.Filled.DeleteSweep, contentDescription = null) },
            title = { Text(tr("Löschfrist verkürzen?")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("Würde sofort löschen:"))
                    if (impact.meetings > 0) Text(trf("• {0} Besprechungen vollständig", impact.meetings))
                    if (impact.audio > 0) Text(trf("• {0} Aufnahmen (Transkript und Protokoll bleiben)", impact.audio))
                    Text(
                        tr("Das kann nicht rückgängig gemacht werden. Jede Löschung steht im Löschprotokoll."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { pendingRetention = null; applyRetention(audioDays, meetingDays) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("retentionConfirm"),
                ) { Text(tr("Übernehmen")) }
            },
            dismissButton = { TextButton(onClick = { pendingRetention = null }) { Text(tr("Abbrechen")) } },
        )
    }

    if (showDeletionLog) DeletionLogDialog(onDismiss = { showDeletionLog = false })

    if (deleteStep == 1) {
        val recording = Recorder.state.value.active
        AlertDialog(
            onDismissRequest = { deleteStep = 0 },
            icon = { Icon(Icons.Filled.DeleteForever, contentDescription = null) },
            title = { Text(tr("Alle Daten löschen?")) },
            text = {
                Text(
                    if (recording) tr("Gerade läuft eine Aufnahme. Beenden Sie diese zuerst.")
                    else trf("Alle {0} Besprechungen mit Aufnahmen, Transkripten und Protokollen sowie alle Stimmprofile werden von diesem Gerät gelöscht. KI-Modelle und Einstellungen bleiben erhalten.", meetings.size)
                )
            },
            confirmButton = {
                if (!recording) {
                    TextButton(
                        onClick = { deleteStep = 2 },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(tr("Weiter")) }
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteStep = 0 }) { Text(if (recording) "OK" else tr("Abbrechen")) }
            },
        )
    }

    if (deleteStep == 2) {
        AlertDialog(
            onDismissRequest = { deleteStep = 0 },
            icon = { Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(tr("Wirklich endgültig löschen?")) },
            text = { Text(tr("Das kann nicht rückgängig gemacht werden.")) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteStep = 0
                        deleting = true
                        val app = context.applicationContext
                        runCatching { ReadAloud.stop() }
                        runCatching { ProcessingService.cancel(app) }
                        UiScope.launch {
                            // Das Abbrechen der Verarbeitung braucht einen Moment; vorher gälte die Besprechung noch als
                            // „in Arbeit“ und bliebe stehen, obwohl „alles gelöscht“ gemeldet wird
                            val ok = withContext(Dispatchers.IO) {
                                kotlinx.coroutines.withTimeoutOrNull(15_000) {
                                    while (de.protokollki.data.MeetingRepository.meetings.value.any { it.isBusy }) kotlinx.coroutines.delay(200)
                                }
                                runCatching { Retention.deleteAll(app) }.isSuccess
                            }
                            val left = de.protokollki.data.MeetingRepository.meetings.value.size
                            deleting = false
                            toastMain(app, when {
                                !ok -> tr("Löschen fehlgeschlagen.")
                                left > 0 -> tr("Eine laufende Aufnahme oder Verarbeitung wurde nicht gelöscht. Bitte erst beenden, dann erneut löschen.")
                                else -> tr("Alle Besprechungen wurden gelöscht.")
                            })
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(tr("Endgültig löschen")) }
            },
            dismissButton = { TextButton(onClick = { deleteStep = 0 }) { Text(tr("Abbrechen")) } },
        )
    }
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

@Composable
private fun RowIcon(icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
