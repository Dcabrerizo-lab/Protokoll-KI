package de.protokollki.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.audio.MicChoice
import de.protokollki.data.ComfortSettings
import de.protokollki.data.DueTasks
import de.protokollki.data.MicPreference
import de.protokollki.export.CONSENT_SENTENCE
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.reminder.TaskReminders
import de.protokollki.ui.hasPermission
import de.protokollki.ui.openAppSettings

/**
 * Einstellungen „Komfort“: Erinnerungen an fällige Aufgaben (Uhrzeit), Kalender lesen, Einwilligungs-Hinweis und
 * -Vermerk, Mikrofon. Berechtigungen (Benachrichtigungen, Kalender) werden nur hier beim Einschalten erfragt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComfortSettingsGroup() {
    val context = LocalContext.current
    val s by ComfortSettings.state.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) }
    val notificationsOn = remember(refresh, s.reminders) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val calendarAllowed = remember(refresh, s.calendar) { hasPermission(context, Manifest.permission.READ_CALENDAR) }
    var calendarDenied by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    val calendarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        calendarDenied = !granted
        ComfortSettings.update { it.copy(calendar = granted) }
        refresh++
    }

    SettingsGroup(tr("Komfort")) {
        // ------------------------------------------------ Erinnerungen
        ComfortSwitchRow(
            title = tr("Erinnerung an fällige Aufgaben"),
            text = tr("Einmal am Tag eine Benachrichtigung mit heute fälligen und überfälligen Aufgaben – mit „Erledigt“, „Öffnen“ und „In Kalender“."),
            checked = s.reminders,
            tag = "switchReminders",
            onChange = { v ->
                ComfortSettings.update { it.copy(reminders = v) }
                if (v && Build.VERSION.SDK_INT >= 33 && !hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
        )
        if (s.reminders) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { pickTime = true }) { Text(trf("Uhrzeit: {0}", DueTasks.formatTime(s.reminderMinutes))) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { TaskReminders.notifyDue(context) }) { Text(tr("Jetzt anzeigen")) }
            }
            if (!notificationsOn) {
                ComfortHint(
                    text = tr("Benachrichtigungen sind für Protokoll KI ausgeschaltet. Ohne sie erscheinen keine Erinnerungen."),
                    action = tr("Erlauben"),
                    onAction = {
                        if (Build.VERSION.SDK_INT >= 33 && !hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else openAppSettings(context)
                    },
                )
            }
        }
        ComfortDivider()

        // ------------------------------------------------ Kalender
        ComfortSwitchRow(
            title = tr("Kalender lesen"),
            text = tr("Beim Start einer Aufnahme den laufenden oder nächsten Termin vorschlagen und Titel, Teilnehmende (nur Namen) und Tagesordnung übernehmen. Nichts verlässt das Gerät."),
            checked = s.calendar && calendarAllowed,
            tag = "switchCalendar",
            onChange = { v ->
                if (!v) ComfortSettings.update { it.copy(calendar = false) }
                else if (hasPermission(context, Manifest.permission.READ_CALENDAR)) ComfortSettings.update { it.copy(calendar = true) }
                else calendarLauncher.launch(Manifest.permission.READ_CALENDAR)
            },
        )
        if (calendarDenied) {
            ComfortHint(
                text = tr("Kein Zugriff auf den Kalender. Sie können ihn in den Android-Einstellungen erlauben."),
                action = tr("Einstellungen öffnen"),
                onAction = { openAppSettings(context) },
            )
        }
        ComfortDivider()

        // ------------------------------------------------ Einwilligung
        ComfortSwitchRow(
            title = tr("Einwilligungs-Hinweis vor der Aufnahme"),
            text = tr("Erinnert daran, alle Anwesenden zu informieren und ihre Zustimmung einzuholen (§ 201 StGB, DSGVO)."),
            checked = s.consentNotice,
            tag = "switchConsentNotice",
            onChange = { v -> ComfortSettings.update { it.copy(consentNotice = v) } },
        )
        ComfortSwitchRow(
            title = tr("Vermerk im Protokollkopf"),
            text = trf("Neue Aufnahmen erhalten den Satz „{0}“", tr(CONSENT_SENTENCE)),
            checked = s.consentSentence,
            tag = "switchConsentSentence",
            onChange = { v -> ComfortSettings.update { it.copy(consentSentence = v) } },
        )
        ComfortDivider()

        // ------------------------------------------------ Mikrofon
        MicRow(s.mic)
    }

    if (pickTime) {
        val state = rememberTimePickerState(initialHour = s.reminderMinutes / 60, initialMinute = s.reminderMinutes % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            title = { Text(tr("Uhrzeit der Erinnerung")) },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    ComfortSettings.update { it.copy(reminderMinutes = state.hour * 60 + state.minute) }
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text(tr("Abbrechen")) } },
        )
    }
}

@Composable
private fun MicRow(current: MicPreference) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val devices = remember(open) { MicChoice.available(context) }
    Box {
        Row(
            modifier = Modifier.fillMaxWidth().clickable { open = true }.padding(16.dp).testTag("micRow"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(trf("Mikrofon: {0}", tr(current.label)), style = MaterialTheme.typography.titleSmall)
                Text(
                    tr("Gilt ab der nächsten Aufnahme. Ist das gewählte Mikrofon nicht angeschlossen, nimmt Android das eingebaute."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Filled.ArrowDropDown, contentDescription = tr("Mikrofon wählen"))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MicPreference.entries.forEach { p ->
                val dev = devices.firstOrNull { it.kind == p }
                val connected = p == MicPreference.AUTO || dev != null
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(tr(p.label))
                            if (p != MicPreference.AUTO) {
                                Text(
                                    if (dev != null) dev.name.ifBlank { tr("angeschlossen") } else tr("nicht angeschlossen"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    leadingIcon = { if (p == current) Icon(Icons.Filled.Check, contentDescription = null) else Icon(micIcon(p), contentDescription = null) },
                    enabled = connected || p == current,
                    onClick = { open = false; ComfortSettings.update { it.copy(mic = p) } },
                )
            }
        }
    }
}

@Composable
private fun ComfortSwitchRow(title: String, text: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag(tag))
    }
}

@Composable
private fun ComfortHint(text: String, action: String, onAction: () -> Unit) {
    Row(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun ComfortDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
