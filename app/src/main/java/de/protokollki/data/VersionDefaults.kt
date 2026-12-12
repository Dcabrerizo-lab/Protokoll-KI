package de.protokollki.data

import android.content.Context
import android.content.SharedPreferences
import de.protokollki.engine.Versions
import de.protokollki.ui.screens.VersionsLogic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Einstellung „Standard-Fassungen“: weitere Fassungen, die nach jeder Verarbeitung automatisch entstehen
 * (Standard: keine). Eigene SharedPreferences-Datei, damit die übrigen Einstellungen unberührt bleiben.
 */
object VersionDefaults {
    private const val PREFS = "fassungen"
    private const val KEY = "auto"
    private var prefs: SharedPreferences? = null
    private val _kinds = MutableStateFlow<Set<String>>(emptySet())
    val kinds: StateFlow<Set<String>> = _kinds.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _kinds.value = VersionsLogic.parseKinds(p.getString(KEY, ""))
    }

    /** Nach „Sicherung übernehmen“ neu einlesen. */
    @Synchronized
    fun reload(context: Context) {
        prefs = null
        init(context)
    }

    fun set(context: Context, kind: String, on: Boolean) {
        init(context)
        val next = if (on) _kinds.value + kind else _kinds.value - kind
        _kinds.value = VersionsLogic.parseKinds(VersionsLogic.formatKinds(next))
        prefs?.edit()?.putString(KEY, VersionsLogic.formatKinds(_kinds.value))?.apply()
    }

    /** Gewünschte Standard-Fassungen (leer = keine). */
    fun requests(context: Context): List<Versions.Request> {
        init(context)
        return VersionsLogic.autoRequests(_kinds.value)
    }
}
