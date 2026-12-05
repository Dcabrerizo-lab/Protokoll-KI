package de.protokollki.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlarmAdd
import androidx.compose.material.icons.filled.EditCalendar
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingVersion
import de.protokollki.data.TaskItem
import de.protokollki.engine.Branchenarbeit
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.reminder.TaskReminders
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Oberfläche der Branchen-Fassungen ([Branchenarbeit]): Eingaben im Blatt „Weitere Fassung erstellen“
 * und Aktionen auf der Karte (Fristen als Erinnerung übernehmen, Eingangsdatum ändern, Erinnerung an den
 * nächsten Verlaufsbericht). In VersionsSection nur eingehängt.
 */

/** Bezeichnung einer Branchen-Fassung in der Oberflächensprache; null = keine Branchen-Fassung. */
fun branchenVersionLabel(v: MeetingVersion): String? {
    val base = when (v.kind) {
        "sis" -> tr("SIS und Maßnahmenplan")
        "teilhabeplan" -> tr("Teilhabeplan (ICF)")
        "verlaufsbericht" -> tr("Verlaufsbericht")
        "stellungnahme" -> tr("Stellungnahme an den Arbeitgeber")
        "patientenbrief" -> tr("Patientenbrief")
        "mandantenmemo" -> tr("Mandantenmemo")
        "anhoerung" -> tr("Anhörungsprotokoll")
        "bescheid_bausteine" -> tr("Bescheid-Bausteine")
        "mitgliederinfo" -> tr("Mitgliederinfo")
        "fortbildungsnachweis" -> tr("Fortbildungsnachweis")
        "fristen" -> tr("Fristen")
        "risikohinweise" -> tr("Risikohinweise")
        "icd_vorschlaege" -> tr("ICD-10-Vorschläge")
        "beschlusspruefung" -> tr("Beschlussprüfung")
        "pflegebericht" -> tr("Pflegebericht")
        "hilfeplan" -> tr("Hilfeplan-Fortschreibung")
        "arztbrief" -> tr("Arztbrief-Entwurf")
        "uebergabe_bericht" -> tr("Dienstübergabe")
        else -> return null
    }
    val role = v.role.trim()
    return when {
        v.kind == "fristen" -> Branchenarbeit.normalizeLaw(role).let { if (it.isNotEmpty()) "$base ($it)" else base }
        v.kind == "beschlusspruefung" || role.isEmpty() -> base
        else -> trf("{0} für {1}", base, role)
    }
}

/** Eingaben einer Branchen-Fassung im Blatt „Weitere Fassung erstellen“. [role] trägt Person, Rechtsgrundlage oder Zahlen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BranchenKindInput(m: Meeting, kind: String, branche: String, people: List<String>, role: String, onRole: (String) -> Unit) {
    when {
        kind == "fristen" && branche == "MITBESTIMMUNG" -> {
            Text(tr("Rechtsgrundlage"), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Branchenarbeit.LAWS.forEach { law ->
                    FilterChip(selected = role == law, onClick = { onRole(law) }, label = { Text(law) },
                        modifier = Modifier.testTag("law_$law"))
                }
            }
            val detected = remember(m.segments) { Branchenarbeit.detectLaw(m) }
            Text(
                if (detected.isNotEmpty()) trf("Im Gespräch erkannt: {0}. Bitte prüfen.", detected)
                else tr("Nicht erkannt: bitte die Rechtsgrundlage Ihres Gremiums wählen."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FristenHint()
        }
        kind == "fristen" -> FristenHint()
        kind == "beschlusspruefung" -> {
            val q = remember(role) { Branchenarbeit.parseQuorum(role) }
            var present by remember { mutableStateOf(if (q.present > 0) q.present.toString() else "") }
            var members by remember { mutableStateOf(if (q.members > 0) q.members.toString() else "") }
            var required by remember { mutableStateOf(q.required) }
            fun push() = onRole(VersionsLogic.quorumRole(present, members, required))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(present, { present = it.take(6); push() }, label = { Text(tr("Anwesend")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("quorumPresent"))
                OutlinedTextField(members, { members = it.take(6); push() }, label = { Text(tr("Mitglieder")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("quorumMembers"))
            }
            OutlinedTextField(required, { required = it.take(7); push() }, singleLine = true,
                label = { Text(tr("Beschlussfähig ab (Anzahl oder %)")) },
                placeholder = { Text(tr("laut Satzung, z. B. 10 oder 50%")) },
                modifier = Modifier.fillMaxWidth().testTag("quorumRequired"))
            Text(
                tr("Leer lassen, was Sie nicht wissen. Ohne Anwesende zählt die App die Teilnehmenden der Aufnahme."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        kind in VersionsLogic.PERSON_INPUT_KINDS || kind == "stellungnahme" -> {
            if (kind != "stellungnahme" && people.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    people.forEach { p ->
                        FilterChip(selected = role == p, onClick = { onRole(if (role == p) "" else p) }, label = { Text(p) })
                    }
                }
            }
            OutlinedTextField(
                value = role,
                onValueChange = { onRole(it.take(80)) },
                label = { Text(if (kind == "stellungnahme") tr("Maßnahme (optional)") else tr("Person oder Bereich (optional)")) },
                placeholder = { Text(if (kind == "stellungnahme") tr("z. B. Einstellung Frau M.") else tr("z. B. Frau Kaiser")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("versionBranchRole"),
            )
            if (kind != "stellungnahme") {
                Text(
                    tr("Mit Person: Angaben zu anderen Klienten, Bewohnern oder Patienten werden weggelassen."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (kind in listOf("patientenbrief", "icd_vorschlaege")) {
                Text(
                    tr("Nur ein Vorschlag: immer ärztlich zu prüfen. Kein Medizinprodukt."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun FristenHint() {
    Text(
        tr("Ohne KI, nachrechenbar. Fristende ab dem Besprechungstag; das Eingangsdatum lässt sich danach ändern. Keine Rechtsberatung."),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

private fun utcMillis(d: LocalDate): Long = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun utcDay(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()

/** Aktionen auf der Karte einer Branchen-Fassung (nur Fristen und Verlaufsbericht haben welche). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BranchenVersionActions(m: Meeting, v: MeetingVersion) {
    val context = LocalContext.current
    when (v.kind) {
        "fristen" -> {
            var pick by remember { mutableStateOf(false) }
            val adopted = v.tasks.isNotEmpty() && v.tasks.all { t -> m.tasks.any { it.id == t.id && it.due == t.due } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (v.tasks.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            MeetingRepository.update(m.id) { Branchenarbeit.adoptTasks(it, v.tasks) }
                            runCatching { TaskReminders.schedule(context) }
                        },
                        enabled = !adopted,
                        modifier = Modifier.testTag("fristenAdopt"),
                    ) {
                        Icon(Icons.Filled.AlarmAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (adopted) tr("In den Aufgaben") else tr("Als Erinnerung übernehmen"))
                    }
                }
                TextButton(onClick = { pick = true }, modifier = Modifier.testTag("fristenStart")) {
                    Icon(Icons.Filled.EditCalendar, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Eingangsdatum ändern"))
                }
            }
            if (pick) {
                val st = rememberDatePickerState(initialSelectedDateMillis = utcMillis(Branchenarbeit.meetingDate(m)))
                DatePickerDialog(
                    onDismissRequest = { pick = false },
                    confirmButton = {
                        TextButton(onClick = {
                            st.selectedDateMillis?.let { ms ->
                                val start = utcDay(ms)
                                MeetingRepository.update(m.id) { cur ->
                                    val law = Branchenarbeit.normalizeLaw(v.role)
                                    val (text, tasks) = Branchenarbeit.fristenText(cur, Branchenarbeit.fristenBranche(v.role), law, start)
                                    cur.copy(versions = cur.versions.map {
                                        if (it.id == v.id) it.copy(text = text, tasks = tasks, createdAt = System.currentTimeMillis()) else it
                                    })
                                }
                            }
                            pick = false
                        }) { Text(tr("Übernehmen")) }
                    },
                    dismissButton = { TextButton(onClick = { pick = false }) { Text(tr("Abbrechen")) } },
                ) { DatePicker(state = st) }
            }
        }
        "verlaufsbericht" -> {
            var menu by remember { mutableStateOf(false) }
            val id = "bericht-${v.id}"
            val existing = m.tasks.firstOrNull { it.id == id }
            Column {
                TextButton(onClick = { menu = true }, modifier = Modifier.testTag("berichtReminder")) {
                    Icon(Icons.Filled.AlarmAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(existing?.let { trf("Nächster Bericht: {0}", it.due) } ?: tr("Erinnerung an den nächsten Bericht"))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    listOf(1, 3, 6, 12).forEach { months ->
                        DropdownMenuItem(
                            text = { Text(if (months == 1) tr("In einem Monat") else trf("In {0} Monaten", months)) },
                            onClick = {
                                menu = false
                                val due = Branchenarbeit.prevWorkday(Branchenarbeit.meetingDate(m).plusMonths(months.toLong()))
                                val who = v.role.trim()
                                val task = TaskItem(
                                    if (who.isNotEmpty()) trf("Nächsten Verlaufsbericht für {0} an den Kostenträger senden", who)
                                    else tr("Nächsten Verlaufsbericht an den Kostenträger senden"),
                                    "offen", Branchenarbeit.fmt(due), id = id, edited = true,
                                )
                                MeetingRepository.update(m.id) { Branchenarbeit.adoptTasks(it, listOf(task)) }
                                runCatching { TaskReminders.schedule(context) }
                            },
                            modifier = Modifier.testTag("bericht_$months"),
                        )
                    }
                }
            }
        }
    }
}
