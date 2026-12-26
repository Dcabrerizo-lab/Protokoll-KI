package de.protokollki.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.engine.VoiceProfiles
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf

/**
 * S1 (Laienprüfung 13.12.): Teilnehmende schon während der Aufnahme erfassen. Mit Namensliste werden Namen richtig
 * geschrieben und Sprecher und Aufgaben deutlich zuverlässiger zugeordnet (Benchmark Handy 86 → 92). Vorher gab es das
 * Feld nur auf der Karte „Bereit zur Verarbeitung“, die bei „Automatisch verarbeiten“ (Standard) nie erschien.
 */
@Composable
internal fun ParticipantsPill(participants: List<String>, enabled: Boolean, onClick: () -> Unit) {
    val empty = participants.isEmpty()
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            // leer etwas heller, damit der Knopf auffällt: er bringt die größte Verbesserung
            .background(Color.White.copy(alpha = if (empty) 0.18f else 0.10f))
            // K14 (Fable 20.12.): als Schaltfläche angesagt und mindestens 48 dp hoch (vorher ca. 38 dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 9.dp)
            .testTag("recParticipants"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (empty) Icons.Filled.Add else Icons.Filled.Groups, contentDescription = null, tint = Color.White,
            modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            participantsPillLabel(participants),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun participantsPillLabel(participants: List<String>): String = when (participants.size) {
    0 -> tr("Wer ist dabei?")
    1 -> trf("Dabei: {0}", participants[0])
    2 -> trf("Dabei: {0}", participants.joinToString(", "))
    // ab drei Namen nur die Zahl: vorher „Dabei: Anna Berger, Jonas Keller und 1 weite…“ abgeschnitten
    else -> trf("Dabei: {0} Personen", participants.size)
}

/**
 * Vorschläge, neueste und passendste zuerst: Teilnehmende der letzten Besprechung mit derselben Vorlage (meist dasselbe
 * Team), dann eingelernte Stimmen, dann Teilnehmende früherer Besprechungen. Höchstens [limit], ohne bereits gewählte.
 */
internal fun participantSuggestions(
    current: Meeting?,
    meetings: List<Meeting>,
    voiceNames: List<String>,
    limit: Int = 12,
): List<String> {
    val out = LinkedHashMap<String, String>()
    fun add(n: String) {
        val t = n.trim()
        if (t.length < 2 || t.startsWith("Person ") || t.startsWith("Sprecher ")) return
        out.putIfAbsent(t.lowercase(), t)
    }
    val others = meetings.filter { it.id != current?.id }.sortedByDescending { it.createdAt }
    if (current != null) {
        others.firstOrNull { it.templateChoice == current.templateChoice && it.participants.isNotEmpty() }
            ?.participants?.forEach(::add)
    }
    voiceNames.forEach(::add)
    others.take(30).forEach { m -> m.participants.forEach(::add) }
    val chosen = current?.participants.orEmpty().map { it.lowercase() }.toSet()
    return out.filterKeys { it !in chosen }.values.take(limit)
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ParticipantsSheet(meetingId: String, onDismiss: () -> Unit) {
    val meeting = remember { MeetingRepository.get(meetingId) }
    var names by remember { mutableStateOf(meeting?.participants.orEmpty()) }
    var input by remember { mutableStateOf("") }
    val suggestions = remember {
        participantSuggestions(meeting, MeetingRepository.meetings.value,
            runCatching { VoiceProfiles.profiles.value.map { it.name } }.getOrDefault(emptyList()), limit = 16)
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun addFrom(raw: String) {
        val parts = raw.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val known = names.map { it.lowercase() }.toMutableSet()
        val add = parts.filter { known.add(it.lowercase()) }
        if (add.isNotEmpty()) names = names + add
    }
    fun save() {
        if (input.isNotBlank()) { addFrom(input); input = "" }
        val cur = MeetingRepository.get(meetingId) ?: return
        if (cur.participants != names) MeetingRepository.update(meetingId) { it.copy(participants = names) }
    }
    val finish: () -> Unit = { save(); onDismiss() }
    // Auch speichern, wenn das Blatt ohne „Fertig“ verschwindet (z. B. Aufnahme beendet)
    DisposableEffect(Unit) { onDispose { save() } }

    ModalBottomSheet(onDismissRequest = finish, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(tr("Wer ist dabei?"), style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                tr("Mit Namen wird das Protokoll deutlich besser: Namen werden richtig geschrieben, Sprecher und Aufgaben der richtigen Person zugeordnet. Optional."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (names.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    names.forEach { n ->
                        // K14 (Fable 20.12.): ein Tipp auf den Namen löschte ihn sofort. Jetzt: Tipp auf den Namen
                        // = zum Ändern ins Eingabefeld (geht beim Schließen nicht verloren), Entfernen nur über das ×.
                        InputChip(
                            selected = true,
                            onClick = {
                                if (input.isNotBlank()) addFrom(input)
                                names = names - n
                                input = n
                            },
                            label = { Text(n) },
                            modifier = Modifier.testTag("participantChip"),
                            trailingIcon = {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = trf("{0} entfernen", n),
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { names = names - n }
                                        .padding(6.dp)
                                        .testTag("participantRemove"),
                                )
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = input,
                onValueChange = { v ->
                    if (v.contains(',') || v.contains('\n')) {
                        val idx = maxOf(v.lastIndexOf(','), v.lastIndexOf('\n'))
                        addFrom(v.substring(0, idx))
                        input = v.substring(idx + 1).trimStart()
                    } else input = v
                },
                modifier = Modifier.fillMaxWidth().testTag("participantsInput"),
                singleLine = true,
                placeholder = { Text(tr("z. B. Frau Schmidt, Herr Yilmaz")) },
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { addFrom(input); input = "" }),
                trailingIcon = {
                    IconButton(onClick = { addFrom(input); input = "" }, enabled = input.isNotBlank()) {
                        Icon(Icons.Filled.Add, contentDescription = tr("Hinzufügen"))
                    }
                },
            )
            val open = suggestions.filter { s -> names.none { it.equals(s, ignoreCase = true) } }
            if (open.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(tr("Vorschläge"), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    open.forEach { s ->
                        FilterChip(
                            selected = false,
                            onClick = { names = names + s },
                            label = { Text(s) },
                            leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = finish, modifier = Modifier.fillMaxWidth().testTag("participantsDone")) {
                Icon(Icons.Filled.Check, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Fertig"))
            }
        }
    }
}
