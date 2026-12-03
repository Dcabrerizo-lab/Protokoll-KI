package de.protokollki.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.selection.toggleable
import de.protokollki.audio.MicChoice
import de.protokollki.audio.Recorder
import de.protokollki.calendar.CalEvent
import de.protokollki.calendar.CalendarPrefill
import de.protokollki.calendar.DeviceCalendar
import de.protokollki.data.ComfortSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MicPreference
import de.protokollki.export.CONSENT_SENTENCE
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zusätzliche Wahl im Aufnahme-Hinweis, z. B. „Einwilligung erfassen“ (abgehakt oder gesprochen, Meeting.consent).
 * [run] bekommt `proceed`: aufrufen, wenn die Aufnahme danach starten darf.
 */
data class ConsentAction(val label: String, val run: (proceed: () -> Unit) -> Unit)

/**
 * Einwilligungs-Hinweis und -Vermerk rund um den Aufnahmestart. Eigenständig gehalten: weitere Wege
 * (etwa das Erfassen der Einwilligung) werden über [actions] in den Dialog eingehängt, ohne ihn zu ändern.
 */
object ConsentNotice {
    /** Zusatz-Aktionen im Hinweis-Dialog (leer = nur „Alle sind informiert“ / „Abbrechen“). */
    @Volatile var actions: List<ConsentAction> = emptyList()

    /**
     * Hinweis vor dem Start nötig? Einstellung an, keine Aufnahme läuft schon, und kein Telefonat
     * (dafür gibt es den eigenen § 201-Hinweis beim Start des Telefonats).
     */
    fun needed(recordingActive: Boolean, phoneCall: Boolean = Recorder.requestPhoneCall): Boolean =
        !recordingActive && !phoneCall &&
            // „Einwilligung vor jeder Aufnahme abfragen“ (Datenschutz) zeigt den Hinweis auch, wenn er abgeschaltet ist
            (ComfortSettings.state.value.consentNotice || de.protokollki.data.AppSettings.state.value.askConsent)

    /** Nach dem Start: Einwilligungsvermerk im Protokoll setzen, wenn eingestellt. */
    fun onRecordingStarted(meetingId: String) {
        if (ComfortSettings.state.value.consentSentence) {
            MeetingRepository.update(meetingId) { it.copy(consentNoted = true) }
        }
    }
}

/**
 * Hinweis vor der Aufnahme: alle Anwesenden informieren und zustimmen lassen (§ 201 StGB, DSGVO).
 * „Nicht mehr anzeigen“ schaltet den Hinweis ab (in den Einstellungen wieder einschaltbar).
 */
@Composable
fun ConsentDialog(onAccept: () -> Unit, onCancel: () -> Unit, actions: List<ConsentAction> = ConsentNotice.actions) {
    var dontShow by rememberSaveable { mutableStateOf(false) }
    val sentence = ComfortSettings.state.collectAsStateWithLifecycle().value.consentSentence
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.testTag("consentDialog"),
        icon = { Icon(Icons.Filled.Gavel, contentDescription = null) },
        title = { Text(tr("Alle Anwesenden informieren")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(tr("Bitte sagen Sie vor dem Start allen Anwesenden, dass aufgenommen wird, und holen Sie ihre Zustimmung ein."))
                Spacer(Modifier.height(8.dp))
                Text(
                    tr("Wer das nichtöffentlich gesprochene Wort ohne Einverständnis aufnimmt, macht sich strafbar (§ 201 StGB). Nach der DSGVO braucht die Aufnahme eine Rechtsgrundlage, in der Regel die Einwilligung. Protokoll KI verarbeitet alles nur auf diesem Gerät."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (sentence) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        trf("Im Protokoll wird vermerkt: „{0}“", tr(CONSENT_SENTENCE)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(value = dontShow, role = Role.Checkbox, onValueChange = { dontShow = it })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = dontShow, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Nicht mehr anzeigen"))
                }
                actions.forEach { a ->
                    TextButton(onClick = {
                        if (dontShow) ComfortSettings.update { it.copy(consentNotice = false) }
                        a.run(onAccept)
                    }) { Text(a.label) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (dontShow) ComfortSettings.update { it.copy(consentNotice = false) }
                onAccept()
            }) { Text(tr("Alle sind informiert")) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(tr("Abbrechen")) } },
    )
}

/**
 * Zusatzzeile im Aufnahmebildschirm: tatsächlich genutztes Mikrofon (nur wenn nicht das eingebaute) und
 * Vorschlag aus dem Kalender (nur wenn eingeschaltet und erlaubt; fragt nie selbst nach der Berechtigung).
 */
@Composable
fun RecordingComfortRow(meetingId: String?) {
    val routed by MicChoice.routed.collectAsStateWithLifecycle()
    val pref = ComfortSettings.state.collectAsStateWithLifecycle().value.mic
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val r = routed
        if (r != null && (r.kind != MicPreference.BUILTIN || pref != MicPreference.AUTO)) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.10f))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(micIcon(r.kind), contentDescription = null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    trf("Mikrofon: {0}", r.name.ifBlank { tr(r.kind.label) }),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (meetingId != null) CalendarSuggestion(meetingId)
    }
}

internal fun micIcon(kind: MicPreference) = when (kind) {
    MicPreference.BLUETOOTH -> Icons.Filled.Bluetooth
    MicPreference.WIRED -> Icons.Filled.Usb
    MicPreference.BUILTIN -> Icons.Filled.Mic
    MicPreference.AUTO -> Icons.Filled.Headset
}

@Composable
private fun CalendarSuggestion(meetingId: String) {
    val context = LocalContext.current
    var event by remember(meetingId) { mutableStateOf<CalEvent?>(null) }
    var handled by rememberSaveable(meetingId) { mutableStateOf(false) }
    LaunchedEffect(meetingId) {
        if (handled) return@LaunchedEffect
        event = withContext(Dispatchers.IO) { DeviceCalendar.suggestion(context) }
    }
    val e = event ?: return
    if (handled) return
    val time = SimpleDateFormat("HH:mm", Locale.GERMANY)
    Row(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .clickable {
                applyPrefill(meetingId, e)
                handled = true
            }
            .padding(start = 12.dp, top = 4.dp, bottom = 4.dp)
            .testTag("calendarSuggestion"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Event, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(
                trf("Termin übernehmen: {0}", e.title),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val pre = CalendarPrefill.prefill(e)
            val details = buildList {
                add("${time.format(Date(e.begin))}–${time.format(Date(e.end))}")
                if (pre.participants.isNotEmpty()) add(trf("{0} Teilnehmende", pre.participants.size))
                if (pre.agenda.isNotEmpty()) add(trf("{0} TOPs", pre.agenda.size))
            }
            Text(
                details.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
                maxLines = 1,
            )
        }
        IconButton(onClick = { handled = true }) {
            Icon(Icons.Filled.Close, contentDescription = tr("Vorschlag ausblenden"), tint = Color.White.copy(alpha = 0.7f))
        }
    }
}

/** Titel, Teilnehmende (nur Namen), Ort und – falls noch leer – Tagesordnung aus dem Termin übernehmen. */
internal fun applyPrefill(meetingId: String, e: CalEvent) {
    val p = CalendarPrefill.prefill(e)
    MeetingRepository.update(meetingId) { m ->
        m.copy(
            title = p.title.ifBlank { m.title },
            participants = (m.participants + p.participants).distinctBy { it.lowercase() },
            agenda = m.agenda.ifEmpty { p.agenda },
            location = m.location.ifBlank { p.location },
        )
    }
}
