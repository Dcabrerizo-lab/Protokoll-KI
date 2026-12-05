package de.protokollki.ui.components

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import de.protokollki.data.Meeting
import de.protokollki.engine.Belege
import de.protokollki.i18n.tr
import de.protokollki.ui.theme.WarningAmber

/*
 * Belege je Satz (engine/Belege.kt): dezente Marke je Satz. Antippen spielt die Stelle ab und zeigt das Zitat
 * (MeetingScreen.cite). „?“ = der Satz wurde im Transkript nicht gefunden (Hinweis auf eine mögliche Erfindung).
 */

/** Belege aller Texte der Besprechung (gespeichert oder frisch berechnet), einmal je Stand. */
@Composable
fun rememberEvidence(m: Meeting): Map<String, List<List<Int>?>> =
    remember(m.segments, m.summary, m.tasks, m.versions, m.evidence, m.language) {
        runCatching { Belege.resolve(m) }.getOrDefault(emptyMap())
    }

/**
 * Marken eines Textes: je belegtem Satz ein Beleg „▶ 0:12“ (gleiche Stelle nur einmal), je unbelegtem Satz „?“.
 * [numbered]: Satznummer vor die Marke (Überblick mit mehreren Sätzen). Ohne berechnete Belege ([sentences] null)
 * bleibt der Beleg des Sprachmodells ([fallbackRef]); findet die Ausrichtung nichts, der Modellbeleg aber schon,
 * zählt der Modellbeleg (er wurde bei der Erstellung geprüft).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EvidenceMarks(
    m: Meeting,
    key: String,
    sentences: List<List<Int>?>?,
    fallbackRef: Int,
    onCite: (Int) -> Unit,
    numbered: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val valid = fallbackRef in m.segments.indices
    val modelOnly = valid && sentences != null && sentences.size == 1 && sentences[0]?.isEmpty() == true
    if (sentences == null || modelOnly) {
        if (valid) SourceChip(m, fallbackRef, onCite, modifier.testTag("evidence_${key}_0"))
        return
    }
    if (sentences.all { it == null }) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        var last = -1
        sentences.forEachIndexed { i, refs ->
            when {
                refs == null -> Unit
                refs.isEmpty() -> MissingMark(if (numbered) i + 1 else null, Modifier.testTag("evidence_${key}_$i"))
                refs.first() != last || numbered -> {
                    last = refs.first()
                    EvidenceChip(m, refs.first(), if (numbered) i + 1 else null, onCite, Modifier.testTag("evidence_${key}_$i"))
                }
            }
        }
    }
}

/** Beleg „1 ▶ 0:12“ (Nummer optional), wie [SourceChip]. */
@Composable
fun EvidenceChip(m: Meeting, ref: Int, number: Int?, onCite: (Int) -> Unit, modifier: Modifier = Modifier) {
    val seg = m.segments.getOrNull(ref) ?: return
    val cs = MaterialTheme.colorScheme
    val audio = !m.audioDeleted
    val imported = m.importedFrom != null
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(cs.primary.copy(alpha = 0.08f))
            .clickable { onCite(ref) }
            .padding(start = 5.dp, end = 7.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Text("$number", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.width(3.dp))
        }
        Icon(
            if (audio) Icons.Filled.PlayArrow else Icons.Filled.FormatQuote,
            contentDescription = if (audio) tr("Quelle abspielen") else tr("Quelle anzeigen"),
            tint = cs.primary,
            modifier = Modifier.size(13.dp),
        )
        if (!imported) {
            Spacer(Modifier.width(2.dp))
            Text(formatDuration(seg.start), style = MaterialTheme.typography.labelSmall, color = cs.primary, maxLines = 1)
        }
    }
}

/** „?“: Satz nicht im Transkript gefunden. */
@Composable
fun MissingMark(number: Int?, modifier: Modifier = Modifier) {
    val label = tr("Nicht im Transkript gefunden")
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(WarningAmber.copy(alpha = 0.12f))
            .semantics { contentDescription = label }
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Text("$number ", style = MaterialTheme.typography.labelSmall, color = WarningAmber)
        }
        Text("?", style = MaterialTheme.typography.labelSmall, color = WarningAmber)
    }
}

/** Text mit hochgestellter Satznummer hinter jedem Satz, der eine Marke hat (Überblick). */
fun numberedSentences(text: String, sentences: List<List<Int>?>?): AnnotatedString {
    val spans = Belege.splitSentences(text)
    if (sentences == null || spans.size != sentences.size || spans.size < 2) return AnnotatedString(text)
    return buildAnnotatedString {
        var last = 0
        spans.forEachIndexed { i, r ->
            append(text.substring(last, r.last + 1))
            if (sentences[i] != null) {
                withStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.7.em)) { append("${i + 1}") }
            }
            last = r.last + 1
        }
        append(text.substring(last))
    }
}
