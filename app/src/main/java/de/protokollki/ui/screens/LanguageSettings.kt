package de.protokollki.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.protokollki.data.AppSettings
import de.protokollki.data.SettingsState
import de.protokollki.engine.Lang
import de.protokollki.i18n.tr

/** Auswahl der App-Sprache; die Namen stehen jeweils in ihrer eigenen Sprache. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UiLanguageSelector(current: String, modifier: Modifier = Modifier) {
    val langs = Lang.entries
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        langs.forEachIndexed { i, l ->
            SegmentedButton(
                selected = Lang.of(current) == l,
                onClick = { AppSettings.update { it.copy(uiLanguage = l.code) } },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = langs.size),
                modifier = Modifier.testTag("uiLang_${l.code}"),
            ) { Text(l.label, maxLines = 1) }
        }
    }
}

/** Optionen der Besprechungssprache: Deutsch, Englisch, optional automatisch. */
fun meetingLanguageOptions(withAuto: Boolean): List<Pair<String, String>> =
    buildList {
        add(Lang.DE.code to "Deutsch")
        add(Lang.EN.code to "Englisch")
        if (withAuto) add(Lang.AUTO to "Automatisch erkennen")
    }

/** Bezeichnung einer Besprechungssprache ("de", "en", "auto") in der Oberflächensprache. */
fun meetingLanguageLabel(code: String): String = tr(
    meetingLanguageOptions(true).firstOrNull { it.first == code }?.second ?: "Deutsch"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingLanguageSelector(current: String, withAuto: Boolean, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val opts = meetingLanguageOptions(withAuto)
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        opts.forEachIndexed { i, (code, label) ->
            SegmentedButton(
                selected = current == code,
                onClick = { onSelect(code) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = opts.size),
                modifier = Modifier.testTag("meetLang_$code"),
            ) { Text(tr(label), maxLines = 1) }
        }
    }
}

/** Einstellungen > Sprache: App-Sprache und Standard-Besprechungssprache. */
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
        }
    }
}
