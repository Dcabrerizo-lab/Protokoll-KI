package de.protokollki.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Gemeinsame Design-Bausteine (Design-Runde Dezember 2026): einheitliche Lesebreite auf Tablets,
 * kleine Etiketten im Kopf einer Besprechung und gegliederte Aktionsblätter statt langer Menüs.
 */

/** Größte Lesebreite für Listen und Text; breitere Bildschirme (Tablet, quer) bekommen Rand links und rechts. */
val ReadableWidth: Dp = 720.dp

/**
 * Zusätzlicher Rand links und rechts, damit der Inhalt auf breiten Bildschirmen nicht über die volle Breite läuft.
 * Auf Handys 0 dp.
 */
@Composable
fun extraSidePadding(max: Dp = ReadableWidth): Dp {
    val w = LocalConfiguration.current.screenWidthDp.dp
    return ((w - max) / 2).coerceAtLeast(0.dp)
}

/** Begrenzt die Breite auf [ReadableWidth] (in einem zentrierenden Eltern-Element verwenden). */
fun Modifier.readableWidth(max: Dp = ReadableWidth): Modifier = this.widthIn(max = max).fillMaxWidth()

/**
 * Kleines Etikett im Kopf einer Besprechung (Vorlage, Protokollart, Einwilligung …): überall gleiche Höhe,
 * gleiche Form. [selected] = hervorgehoben (z. B. erfasst/aktiv), [dropdown] = Pfeil für eine Auswahl.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeaderPill(
    icon: ImageVector,
    label: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    dropdown: Boolean = false,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val bg = if (selected) cs.secondaryContainer else cs.surfaceContainerHigh
    val fg = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .heightIn(min = 32.dp)
                .padding(start = 8.dp, end = if (dropdown) 2.dp else 10.dp)
                .alpha(if (enabled) 1f else 0.5f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (dropdown) Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(50), color = bg, modifier = modifier) { content() }
    } else {
        Surface(shape = RoundedCornerShape(50), color = bg, modifier = modifier) { content() }
    }
}

/**
 * Gegliedertes Aktionsblatt von unten (statt eines langen Aufklappmenüs): Überschrift, Abschnitte mit
 * [SheetSection] und Einträge mit [SheetItem]. Öffnet ganz, damit jeder Eintrag erreichbar ist.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionSheet(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = if (subtitle == null) 4.dp else 0.dp),
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 4.dp),
                )
            }
            content()
        }
    }
}

/** Abschnittsüberschrift in einem [ActionSheet]. */
@Composable
fun SheetSection(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
    )
}

/** Eintrag in einem [ActionSheet]; gleiche Parameter wie ein Menüeintrag. Mindesthöhe 52 dp (gut antippbar). */
@Composable
fun SheetItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 52.dp)
                .padding(horizontal = 24.dp, vertical = 8.dp)
                .alpha(if (enabled) 1f else 0.42f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                CompositionLocalProvider(LocalContentColor provides cs.onSurfaceVariant) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { leadingIcon() }
                }
                Spacer(Modifier.width(20.dp))
            }
            Box(Modifier.weight(1f)) {
                CompositionLocalProvider(LocalContentColor provides cs.onSurface) {
                    androidx.compose.material3.ProvideTextStyle(MaterialTheme.typography.bodyLarge) { text() }
                }
            }
            if (trailingIcon != null) {
                Spacer(Modifier.width(12.dp))
                CompositionLocalProvider(LocalContentColor provides cs.onSurfaceVariant) { trailingIcon() }
            }
        }
    }
}

/**
 * Einzeiliger Text, der sich verkleinert statt abgeschnitten zu werden (z. B. Reiter auf schmalen Handys).
 * [sharedSize]: gemeinsame Schriftgröße mehrerer Texte (alle Reiter gleich groß, der längste bestimmt).
 */
@Composable
fun AutoShrinkText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyleOrDefault(),
    minSize: TextUnit = 11.sp,
    sharedSize: androidx.compose.runtime.MutableState<TextUnit>? = null,
) {
    val start = style.fontSize.takeIf { it != TextUnit.Unspecified } ?: 14.sp
    val own = remember(text) { mutableStateOf(start) }
    val size = sharedSize ?: own
    val current = if (size.value == TextUnit.Unspecified) start else size.value
    Text(
        text,
        modifier = modifier,
        style = style.copy(fontSize = current),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { r ->
            if (r.hasVisualOverflow && current.value > minSize.value) size.value = (current.value * 0.93f).sp
        },
    )
}

@Composable
private fun LocalTextStyleOrDefault(): TextStyle = androidx.compose.material3.LocalTextStyle.current

/** Abstand-Raster der App (einheitliche Abstände). */
object Gap {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
}

/**
 * Text links, Bedienelement rechts – bei großer Systemschrift (ab 150 %) untereinander. Daneben blieb dem Text auf
 * schmalen Handys sonst nur ein Wort oder ein Wortstück je Zeile („3 off|en“, „Stand|ardvor|lage“, P2026-12-59).
 */
@androidx.compose.runtime.Composable
fun TextWithTrailing(
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    text: @androidx.compose.runtime.Composable () -> Unit,
    trailing: @androidx.compose.runtime.Composable () -> Unit,
) {
    if (isLargeFont()) {
        androidx.compose.foundation.layout.Column(modifier,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            text(); trailing()
        }
    } else {
        androidx.compose.foundation.layout.Row(modifier, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) { text() }
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.width(12.dp))
            trailing()
        }
    }
}

@androidx.compose.runtime.Composable
fun isLargeFont(): Boolean = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f

/**
 * M7 (Laienprüfung 13.12.): Erklärtext unter einer Einstellung höchstens zwei Zeilen; ist er länger, klappt
 * „Mehr anzeigen“ ihn auf. Vorher standen unter fast jedem Schalter 3–5 Zeilen.
 */
@Composable
fun SettingHint(text: String, modifier: Modifier = Modifier, maxLines: Int = 2) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflow by remember(text) { mutableStateOf(false) }
    Column(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else maxLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { r -> if (!expanded) overflow = r.hasVisualOverflow },
        )
        if (overflow || expanded) {
            // K14 (Fable 20.12.): als Schaltfläche angesagt und mindestens 48 dp hoch (vorher ca. 24 dp)
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { expanded = !expanded }
                    .padding(end = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    if (expanded) de.protokollki.i18n.tr("Weniger anzeigen") else de.protokollki.i18n.tr("Mehr anzeigen"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
