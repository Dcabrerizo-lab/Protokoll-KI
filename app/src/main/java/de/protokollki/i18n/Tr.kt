package de.protokollki.i18n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.protokollki.engine.Lang

/**
 * Sprache der Oberfläche (Einstellungen > Sprache; Standard Deutsch). Compose-Zustand: ändert sie sich,
 * werden alle Texte neu gezeichnet, ohne Neustart und ohne die Navigation zu verlieren.
 */
object Tr {
    var ui: Lang by mutableStateOf(Lang.DE)
}

/** Oberflächentext in der eingestellten Sprache ([Texts]). */
fun tr(de: String): String = Texts.t(Tr.ui, de)

/** Oberflächentext mit Platzhaltern {0}, {1} … */
fun trf(de: String, vararg args: Any?): String = Texts.fill(tr(de), args)

/** "offen" als Anzeige in der Oberflächensprache. */
fun openValue(v: String): String = Texts.openValue(v, Tr.ui)
