package de.protokollki.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.AppSettings
import de.protokollki.data.SettingsState
import de.protokollki.engine.Lang
import de.protokollki.engine.ModelCatalog
import de.protokollki.engine.ModelManager
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.service.DownloadService

/** Auswahl der App-Sprache; die Namen stehen jeweils in ihrer eigenen Sprache. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun UiLanguageSelector(current: String, modifier: Modifier = Modifier) {
    val selected = AppSettings.uiLang(current)
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Lang.uiLanguages.forEach { l ->
            FilterChip(
                selected = selected == l,
                onClick = { AppSettings.update { it.copy(uiLanguage = l.code) } },
                label = { Text(l.label, maxLines = 1) },
                modifier = Modifier.testTag("uiLang_${l.code}"),
            )
        }
    }
}

/**
 * Optionen der Besprechungssprache: Deutsch, Englisch, die weiteren auf dem Handy angebotenen Sprachen
 * ([Lang.meetingLanguages], manche mit Sprachpaket), optional automatisch. Zweiter Wert: deutscher Name
 * (Schlüssel für [tr]).
 */
fun meetingLanguageOptions(withAuto: Boolean): List<Pair<String, String>> =
    buildList {
        Lang.meetingLanguages.forEach { add(it.code to it.german) }
        if (withAuto) add(Lang.AUTO to "Automatisch erkennen")
    }

/** Bezeichnung einer Besprechungssprache ("de", "tr", "auto" …) in der Oberflächensprache. */
fun meetingLanguageLabel(code: String): String =
    if (code == Lang.AUTO) tr("Automatisch erkennen") else tr(Lang.of(code).german)

/** Eintrag in der Sprachauswahl: Name, „*“ = braucht das Sprachpaket, Hinweis bei ungenauerer Erkennung. */
fun meetingLanguageChoice(code: String): String {
    val l = Lang.known(code) ?: return meetingLanguageLabel(code)
    return tr(l.german) + (if (l.whisper) " *" else "") + (if (!l.accurate) " (" + tr("ungenauer") + ")" else "")
}

/** Besprechungssprache einer Besprechung, bei Sprachwechsel alle erkannten Sprachen („Deutsch + Türkisch“). */
fun meetingLanguagesLabel(m: de.protokollki.data.Meeting): String =
    if (m.spokenLanguages.size > 1) m.spokenLanguages.joinToString(" + ") { meetingLanguageLabel(it) }
    else meetingLanguageLabel(m.language)

/** Sprachen, durch die der Knopf auf dem Aufnahmebildschirm schaltet: Deutsch, Englisch, die Standardsprache, automatisch. */
fun quickLanguageCycle(default: String): List<String> =
    (listOf(Lang.DE.code, Lang.EN.code, default, Lang.AUTO)).distinct()

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MeetingLanguageSelector(current: String, withAuto: Boolean, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val opts = meetingLanguageOptions(withAuto)
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        opts.forEach { (code, label) ->
            FilterChip(
                selected = current == code,
                onClick = { onSelect(code) },
                label = { Text(meetingLanguageChoice(code), maxLines = 1) },
                modifier = Modifier.testTag("meetLang_$code"),
            )
        }
    }
}

/** Einstellungen > Sprache: App-Sprache, Standard-Besprechungssprache, Protokollsprache und Sprachpaket. */
@Composable
internal fun LanguageSettingsGroup(settings: SettingsState) {
    SettingsGroup(tr("Sprache")) {
        Column(Modifier.padding(16.dp)) {
            Text(tr("Sprache der App"), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(12.dp))
            UiLanguageSelector(settings.uiLanguage)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Column(Modifier.padding(16.dp)) {
            Text(tr("Standard-Besprechungssprache"), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                tr("Sprache der Gespräche: bestimmt Spracherkennung, Protokoll und Export. Pro Besprechung änderbar.") + " " +
                    tr("Fachwortschatz und Fachkorrektur gelten nur für deutsche Besprechungen."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            MeetingLanguageSelector(settings.language, withAuto = true,
                onSelect = { code -> AppSettings.update { it.copy(language = code) } })
            Spacer(Modifier.height(4.dp))
            Text(
                tr("* braucht das Sprachpaket.") + " " +
                    tr("„ungenauer“: Erkennung fehleranfälliger, Transkript vor der Weitergabe besonders prüfen."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ProtocolLanguageRow(settings)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        GuestSummaryRow(settings)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        LanguagePackRow(settings)
    }
}

/** Protokoll fremdsprachiger Besprechungen: Deutsch (Standard) oder in der Originalsprache. */
@Composable
private fun ProtocolLanguageRow(settings: SettingsState) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("Protokoll in der Originalsprache"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("Gilt für Besprechungen in anderen Sprachen als Deutsch und Englisch. Aus: Protokoll auf Deutsch, das Transkript bleibt in der Originalsprache."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = settings.protocolOriginal,
            onCheckedChange = { v -> AppSettings.update { it.copy(protocolOriginal = v) } },
            modifier = Modifier.testTag("protocolOriginal"),
        )
    }
}

/** Mehrsprachige Besprechungen mit deutschem Protokoll: zusätzlich eine Kurzfassung je Sprache der Gäste. */
@Composable
private fun GuestSummaryRow(settings: SettingsState) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("Kurzfassung für Gäste in ihrer Sprache"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("Wenn in einer Besprechung mit deutschem Protokoll auch andere Sprachen gesprochen wurden: zusätzlich Kernpunkte, Beschlüsse und Aufgaben in jeder dieser Sprachen. Maschinell übersetzt, vor Weitergabe prüfen. Mit dem Modellpaket „Kompakt“ nur auf Knopfdruck am Protokoll."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = settings.guestSummary,
            onCheckedChange = { v -> AppSettings.update { it.copy(guestSummary = v) } },
            modifier = Modifier.testTag("guestSummary"),
        )
    }
}

/**
 * Sprachpaket für die mit * markierten Sprachen (dieselben Dateien wie „Fachbegriffe genauer“): Download nur auf
 * Wunsch; ohne Paket erkennt „Automatisch“ diese Sprachen und Sprachwechsel mit ihnen nicht.
 */
@Composable
private fun LanguagePackRow(settings: SettingsState) {
    val context = LocalContext.current
    val ms by remember { ModelManager.state }.collectAsStateWithLifecycle()
    val mb = (ModelCatalog.fach.bytes / 1_000_000L).toInt()
    Column(Modifier.padding(16.dp).testTag("languagePack")) {
        Text(trf("Sprachpaket für weitere Sprachen (+{0} MB)", mb), style = MaterialTheme.typography.titleSmall)
        Text(
            when {
                ms.fachInstalled -> tr("Installiert. „Automatisch erkennen“ erkennt dann auch die mit * markierten Sprachen und Sprachwechsel innerhalb einer Besprechung.")
                Lang.needsPack(settings.language) -> tr("Für die gewählte Besprechungssprache nötig. Ohne Paket kann die Aufnahme nicht verarbeitet werden.")
                else -> tr("Die Sprachen ohne * erkennt die App ohne Zusatzpaket.")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (ms.fachDownloading) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(progress = { ms.fachProgress }, modifier = Modifier.fillMaxWidth().height(8.dp))
            Text(
                trf("Lade Sprachpaket … {0} %", (ms.fachProgress * 100).toInt()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!ms.fachInstalled) {
            ms.fachError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(8.dp))
            val wifiGuard = de.protokollki.ui.components.rememberWifiGuard(de.protokollki.engine.ModelCatalog.fach.bytes)
            OutlinedButton(
                onClick = { wifiGuard { DownloadService.startFach(context) } },
                modifier = Modifier.fillMaxWidth().testTag("languagePackDownload"),
            ) { Text(trf("Sprachpaket laden ({0} MB, einmalig, WLAN empfohlen)", mb)) }
        }
    }
}
