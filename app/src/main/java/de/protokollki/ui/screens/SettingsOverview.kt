package de.protokollki.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.protokollki.data.SettingsState
import de.protokollki.engine.Lang
import de.protokollki.engine.ModelState
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.ui.components.OfflineBadge

/*
 * Übersicht der Einstellungen (Design-Runde Dezember 2026): Bereiche mit Kurzbeschreibung statt einer
 * langen Seite. Alle Einstellungen sind unverändert vorhanden, jeweils im passenden Bereich.
 */

/** Titel eines Bereichs (Kopfzeile der Unterseite). */
fun settingsSectionTitle(id: String): String = when (id) {
    "aufnahme" -> tr("Aufnahme & Protokoll")
    "sprache" -> tr("Sprache")
    "fach" -> tr("Arbeitsfeld & Begriffe")
    "komfort" -> tr("Erinnerungen & Assistent")
    "datenschutz" -> tr("Datenschutz & Sicherheit")
    "sichern" -> tr("Sichern & Handywechsel")
    "modelle" -> tr("KI-Modelle & Speicher")
    "server" -> tr("Hausserver & PC")
    else -> tr("Über die App")
}

private data class SectionEntry(val id: String, val icon: ImageVector, val tint: Color, val summary: String)

@Composable
internal fun SettingsOverview(settings: SettingsState, ms: ModelState, onOpen: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val uiLang = runCatching { Lang.of(settings.uiLanguage).label }.getOrDefault(settings.uiLanguage)
    val general = listOf(
        SectionEntry("aufnahme", Icons.Filled.Mic, cs.primary,
            listOf(tr(settings.defaultMode.label), tr(settings.defaultChoice.label),
                if (settings.liveTranscript) tr("Live-Mitschrift an") else tr("Live-Mitschrift aus")).joinToString(" · ")),
        SectionEntry("sprache", Icons.Filled.Translate, cs.secondary, trf("App: {0}", uiLang)),
        SectionEntry("fach", Icons.Filled.Work, cs.tertiary,
            trf("Branche: {0}", tr(settings.branche.label)) + " · " + tr("Wörterbuch, Fachsystem")),
        SectionEntry("komfort", Icons.Filled.NotificationsActive, cs.secondary,
            tr("Erinnerungen, Kalender, Vorbereitung, Wochenübersicht")),
    )
    val system = listOf(
        SectionEntry("datenschutz", Icons.Filled.Shield, cs.primary,
            listOf(if (settings.appLock) tr("App-Sperre an") else tr("App-Sperre aus"),
                tr("Schwärzen, Einwilligung")).joinToString(" · ")),
        // M5 (Laienprüfung 13.12.): Handywechsel eigener Bereich (vorher ganz unten in „Datenschutz & Sicherheit“)
        SectionEntry("sichern", Icons.Filled.Backup, cs.secondary, tr("Alles sichern, auf neues Handy übernehmen")),
        SectionEntry("modelle", Icons.Filled.Memory, cs.tertiary,
            tr(ms.set.label) + " · " + (if (ms.installed) tr("installiert") else tr("nicht geladen"))),
        SectionEntry("server", Icons.Filled.Dns,   // kein Wolken-Symbol: Hausserver ist keine Cloud (P2026-12-59)
            cs.secondary, tr("Hausserver, PC, Teilen an andere Dienste")),
        SectionEntry("ueber", Icons.Filled.Info, cs.onSurfaceVariant, tr("Version, Datenschutzerklärung, Lizenzen, Impressum")),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Vertrauen auf einen Blick. Bei großer Schrift untereinander: daneben blieb dem Satz nur ein Wort je Zeile
        // („hochgelad|en“, P2026-12-59)
        val big = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
        val trust: @Composable (Modifier) -> Unit = { m ->
            Text(
                tr("Alles läuft auf diesem Gerät. Nichts wird hochgeladen."),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = m,
            )
        }
        val box = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(cs.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 12.dp)
        if (big) {
            Column(box, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OfflineBadge()
                trust(Modifier)
            }
        } else {
            Row(box, verticalAlignment = Alignment.CenterVertically) {
                trust(Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                OfflineBadge()
            }
        }
        SettingsGroup(tr("Allgemein")) { SectionRows(general, onOpen) }
        SettingsGroup(tr("System")) { SectionRows(system, onOpen) }
    }
}

@Composable
private fun SectionRows(entries: List<SectionEntry>, onOpen: (String) -> Unit) {
    entries.forEachIndexed { i, e ->
        if (i > 0) HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(start = 66.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpen(e.id) }
                .semantics { role = Role.Button }
                .testTag("settingsSection_${e.id}")
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(e.tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(e.icon, contentDescription = null, tint = e.tint, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(settingsSectionTitle(e.id), style = MaterialTheme.typography.titleSmall)
                Text(
                    e.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
