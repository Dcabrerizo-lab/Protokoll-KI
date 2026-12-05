package de.protokollki.ui.components

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HowToVote
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateChoice
import de.protokollki.data.TemplateStore
import de.protokollki.export.MINUTE_TAKER_ROLE
import de.protokollki.export.isFormal

// ================================================================ Vorlagen: Logik

/** Kleine UI-Merkwerte (z. B. zuletzt eingetragene Protokollführung), getrennt von den Einstellungen. */
object UiPrefs {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun lastMinuteTaker(context: Context): String =
        runCatching { prefs(context).getString("lastMinuteTaker", "") ?: "" }.getOrDefault("")

    fun rememberMinuteTaker(context: Context, name: String) {
        val v = name.trim()
        if (v.isNotEmpty()) runCatching { prefs(context).edit().putString("lastMinuteTaker", v).apply() }
    }
}

/** Ob die Vorlage eine Protokollführung vorsieht (dann wird der zuletzt benutzte Name vorbelegt). */
fun ProtocolTemplate.hasMinuteTaker(): Boolean = MINUTE_TAKER_ROLE in signatures
fun TemplateChoice.hasMinuteTaker(): Boolean = MINUTE_TAKER_ROLE in signatures

/**
 * Setzt die Vorlage einer Besprechung. Bei Vorlagen mit Protokollführung wird ein leeres Feld
 * mit dem zuletzt benutzten Namen vorbelegt – spart Tipparbeit. [chosen]: ausdrücklich gewählt
 * (dann keine automatische Vorlagenwahl nach der Texterkennung); die Standardvorlage zählt nicht als Wahl.
 */
fun applyTemplate(context: Context, meetingId: String, template: TemplateChoice, chosen: Boolean = true): Meeting? {
    val last = if (template.hasMinuteTaker()) UiPrefs.lastMinuteTaker(context) else ""
    val custom = template.custom
    return MeetingRepository.update(meetingId) { m ->
        m.copy(
            template = if (custom != null) ProtocolTemplate.ALLGEMEIN else template.builtin,
            customTemplateId = custom?.id,
            templateChosen = m.templateChosen || chosen,
            templateAuto = if (chosen) false else m.templateAuto,
            minuteTaker = if (m.minuteTaker.isBlank() && last.isNotBlank()) last else m.minuteTaker,
        )
    }
}

/** Gleiche Vorlage? (eigene per ID; nicht mehr vorhandene eigene gilt als „Allgemein“) */
fun TemplateChoice.sameAs(other: TemplateChoice): Boolean {
    val a = custom?.id
    val b = other.custom?.id
    return if (a != null || b != null) a == b else builtin == other.builtin
}

fun templateIcon(t: ProtocolTemplate): ImageVector = when (t) {
    ProtocolTemplate.ALLGEMEIN -> Icons.Filled.Description
    ProtocolTemplate.DIENSTBESPRECHUNG -> Icons.Filled.Groups
    ProtocolTemplate.FALLBESPRECHUNG -> Icons.Filled.FolderShared
    ProtocolTemplate.UEBERGABE -> Icons.Filled.SwapHoriz
    ProtocolTemplate.VEREINSSITZUNG -> Icons.Filled.Gavel
    ProtocolTemplate.GREMIENSITZUNG -> Icons.Filled.HowToVote
    ProtocolTemplate.HILFEPLANGESPRAECH -> Icons.Filled.Flag
    ProtocolTemplate.TEAMSITZUNG -> Icons.Filled.Forum
    ProtocolTemplate.ELTERNGESPRAECH -> Icons.Filled.FamilyRestroom
    ProtocolTemplate.SUPERVISION -> Icons.Filled.Psychology
    ProtocolTemplate.TELEFONAT -> Icons.Filled.Call
}

fun templateIcon(t: TemplateChoice): ImageVector = t.custom?.let { if (it.locked) Icons.Filled.Lock else Icons.Filled.Tune } ?: templateIcon(t.builtin)

// ================================================================ Vorlagen: Oberfläche

/**
 * Auswahl der Protokollvorlage als Bottom Sheet: Symbol, Name und kurze Beschreibung je Vorlage,
 * eigene Vorlagen unter den eingebauten. [onManage]: Schaltfläche „Eigene Vorlagen verwalten“.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplateSheet(
    selected: TemplateChoice,
    onSelect: (TemplateChoice) -> Unit,
    onDismiss: () -> Unit,
    title: String = tr("Vorlage wählen"),
    subtitle: String = tr("Bestimmt Gliederung und Formulierungen des Protokolls."),
    onManage: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val all by TemplateStore.templates.collectAsStateWithLifecycle()
    // Vorlagen der Einrichtung (Hausserver) stehen oben, eigene unter den eingebauten
    val org = all.filter { it.isOrg }
    val own = all.filterNot { it.isOrg }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (org.isNotEmpty()) {
                    val names = org.map { it.orgName }.filter { it.isNotBlank() }.distinct()
                    Text(
                        if (names.size == 1) trf("Vorlagen von {0}", names[0]) else tr("Vorlagen der Einrichtung"),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    org.forEach { t ->
                        val c = TemplateChoice.of(t)
                        TemplateOption(
                            icon = if (t.locked) Icons.Filled.Lock else Icons.Filled.Tune, label = t.name,
                            description = tr(t.summaryLine),
                            formalLine = if (t.orgName.isNotBlank()) trf("von {0}", t.orgName) else tr("von Ihrer Einrichtung"),
                            selected = c.sameAs(selected), onClick = { onSelect(c) },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        tr("Eingebaute Vorlagen"),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                ProtocolTemplate.entries.forEach { t ->
                    val c = TemplateChoice(t)
                    TemplateOption(
                        icon = templateIcon(t), label = tr(t.label), description = tr(t.description),
                        formalLine = if (t.isFormal) trf("„{0}“ · mit Unterschriftsfeld", tr(t.documentTitle)) else null,
                        selected = c.sameAs(selected), onClick = { onSelect(c) },
                    )
                }
                if (own.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        tr("Eigene Vorlagen"),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                own.forEach { t ->
                    val c = TemplateChoice.of(t)
                    val sections = t.usedSections.size
                    TemplateOption(
                        icon = Icons.Filled.Tune, label = t.name, description = tr(t.summaryLine),
                        formalLine = buildList {
                            add("„${tr(t.documentTitle).trim().ifEmpty { t.name }}“")
                            if (sections > 0) add(if (sections == 1) tr("1 Abschnitt") else trf("{0} Abschnitte", sections))
                            if (t.signatures.any { it.isNotBlank() }) add(tr("mit Unterschriftsfeld"))
                        }.joinToString(" · "),
                        selected = c.sameAs(selected), onClick = { onSelect(c) },
                    )
                }
            }
            if (onManage != null) {
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onManage) {
                    Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (own.isEmpty()) tr("Eigene Vorlage anlegen") else tr("Eigene Vorlagen verwalten"))
                }
            }
        }
    }
}

@Composable
private fun TemplateOption(
    icon: ImageVector,
    label: String,
    description: String,
    formalLine: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) cs.primary else cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon, contentDescription = null,
                    tint = if (selected) cs.onPrimary else cs.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                )
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (formalLine != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        formalLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) cs.onPrimaryContainer else cs.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Filled.CheckCircle, contentDescription = tr("Ausgewählt"), tint = cs.primary)
            }
        }
    }
}

/**
 * Kleines Etikett mit der Vorlage (z. B. unter dem Titel einer Besprechung); antippen = ändern.
 * [auto]: nach der Texterkennung automatisch gewählt (Zusatz „automatisch“).
 */
@Composable
fun TemplateChip(template: TemplateChoice, onClick: (() -> Unit)?, modifier: Modifier = Modifier, auto: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val content: @Composable () -> Unit = {
        // gleiche Höhe und Schrift wie die übrigen Etiketten im Besprechungskopf (DesignKit.HeaderPill)
        Row(
            modifier = Modifier
                .heightIn(min = 32.dp)
                .padding(start = 10.dp, end = if (onClick != null) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                templateIcon(template), contentDescription = null,
                tint = cs.onSecondaryContainer, modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (auto) trf("{0} · automatisch", tr(template.label)) else tr(template.label),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (onClick != null) {
                Icon(
                    Icons.Filled.ArrowDropDown, contentDescription = tr("Vorlage ändern"),
                    tint = cs.onSecondaryContainer, modifier = Modifier.size(18.dp),
                )
            }
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, shape = RoundedCornerShape(50), color = cs.secondaryContainer, modifier = modifier) {
            content()
        }
    } else {
        Surface(shape = RoundedCornerShape(50), color = cs.secondaryContainer, modifier = modifier) { content() }
    }
}
