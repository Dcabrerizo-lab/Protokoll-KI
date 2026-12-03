package de.protokollki.ui.components

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HowToVote
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import de.protokollki.data.Branche
import de.protokollki.data.Unterbereich
import de.protokollki.engine.Branchenwortschatz

fun brancheIcon(b: Branche): ImageVector = when (b) {
    Branche.ALLGEMEIN -> Icons.Filled.Apps
    Branche.MEDIZIN -> Icons.Filled.MedicalServices
    Branche.PFLEGE -> Icons.Filled.VolunteerActivism
    Branche.SOZIAL -> Icons.Filled.FamilyRestroom
    Branche.RECHT -> Icons.Filled.Gavel
    Branche.VERWALTUNG -> Icons.Filled.AccountBalance
    Branche.MITBESTIMMUNG -> Icons.Filled.HowToVote
    Branche.VEREIN -> Icons.Filled.Groups
}

/** Kurzinfo zur Branche: Anzahl Fachbegriffe und vorgeschlagene Vorlage. */
fun brancheSummary(b: Branche, subareas: Set<Unterbereich>): String {
    if (b == Branche.ALLGEMEIN) return tr("Ohne Fachwortschatz · eigene Begriffe bleiben ergänzbar")
    val n = Branchenwortschatz.terms(b, subareas).size
    return trf("{0} Fachbegriffe · Vorlage „{1}“", n, tr(b.template.label))
}

/**
 * Auswahl des Arbeitsfelds: eine Karte je Branche, bei Branchen mit Unterbereichen (Soziale Arbeit)
 * darunter ankreuzbare Chips. Für Einrichtung und Einstellungen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrancheList(
    selected: Branche,
    subareas: Set<Unterbereich>,
    onSelect: (Branche) -> Unit,
    onSubareas: (Set<Unterbereich>) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Branche.entries.forEach { b ->
            BrancheOption(b, b == selected) { onSelect(b) }
            if (b == selected && b.subareas.isNotEmpty()) {
                Column(Modifier.padding(start = 12.dp, end = 4.dp, bottom = 4.dp)) {
                    Text(
                        tr("Unterbereiche (optional, mehrere möglich)"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        b.subareas.forEach { u ->
                            val on = u in subareas
                            FilterChip(
                                selected = on,
                                onClick = { onSubareas(if (on) subareas - u else subareas + u) },
                                label = { Text(tr(u.label)) },
                                leadingIcon = if (on) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                                } else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrancheOption(b: Branche, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) cs.primary else cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    brancheIcon(b), contentDescription = null,
                    tint = if (selected) cs.onPrimary else cs.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    tr(b.label),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                )
                Text(
                    tr(b.description),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Filled.CheckCircle, contentDescription = tr("Ausgewählt"), tint = cs.primary)
            }
        }
    }
}

/** Branche als Bottom Sheet (Einstellungen). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrancheSheet(
    selected: Branche,
    subareas: Set<Unterbereich>,
    onSelect: (Branche) -> Unit,
    onSubareas: (Set<Unterbereich>) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(tr("Ihr Arbeitsfeld"), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                tr("Aktiviert passende Fachbegriffe für die Schreibkorrektur und schlägt eine Vorlage vor."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            BrancheList(selected, subareas, onSelect, onSubareas)
        }
    }
}
