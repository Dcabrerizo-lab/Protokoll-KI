package de.protokollki.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.protokollki.engine.ProtocolPreview
import de.protokollki.engine.ProtocolPreviews
import de.protokollki.i18n.openValue
import de.protokollki.i18n.tr

/** Test-Kennung der Vorschau (UI-Tests). */
const val PROTOCOL_PREVIEW_TAG = "protokoll_vorschau"

/**
 * Protokoll, während das Sprachmodell noch schreibt: fertige Abschnitte erscheinen nacheinander (gefühlte
 * Wartezeit). Nur Anzeige; gespeichert wird allein das fertige Protokoll.
 */
@Composable
fun ProtocolPreviewSection(meetingId: String, modifier: Modifier = Modifier) {
    val previews by ProtocolPreviews.state.collectAsState()
    val p = previews[meetingId] ?: return
    ProtocolPreviewCard(p, modifier)
}

@Composable
fun ProtocolPreviewCard(p: ProtocolPreview, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth().testTag(PROTOCOL_PREVIEW_TAG),
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(tr("Vorschau – wird noch geschrieben"), style = MaterialTheme.typography.labelLarge, color = cs.primary)
            }
            Text(
                tr("Abschnitte erscheinen, sobald sie geschrieben sind. Namen und Fristen werden zum Schluss noch geprüft."),
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            // Neue Abschnitte werden von Bildschirmlesern angesagt, ohne den Fokus zu verschieben
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val s = p.summary
                if (s.overview.isNotBlank()) {
                    Heading(tr("Zusammenfassung"))
                    Text(s.overview, style = MaterialTheme.typography.bodyMedium)
                }
                for (t in s.topics) {
                    Heading(t.title)
                    t.points.forEach { Bullet(it) }
                }
                if (s.decisions.isNotEmpty()) {
                    Heading(tr("Beschlüsse"))
                    s.decisions.forEach { Bullet(it) }
                }
                if (p.tasks.isNotEmpty()) {
                    Heading(tr("Aufgaben"))
                    p.tasks.forEach { t ->
                        val who = listOf(t.owner, t.due).filter { it != "offen" }.map(::openValue)
                        Bullet(if (who.isEmpty()) t.text else "${t.text} (${who.joinToString(", ")})")
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Spacer(Modifier.size(4.dp))
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Bullet(text: String) {
    Text("• $text", style = MaterialTheme.typography.bodyMedium)
}
