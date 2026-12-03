package de.protokollki.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Autor für Verlauf und Freigabe: der eigene Name (in der Freigabe-Ansicht einstellbar) oder, wenn keiner
 * eingetragen ist, der Gerätename. Außerdem der zuletzt verwendete Ort für Unterschriften.
 */
object Signer {
    private var prefs: SharedPreferences? = null
    private var deviceName: String = "Gerät"
    private val _name = MutableStateFlow("")
    val ownName: StateFlow<String> = _name.asStateFlow()
    private val _place = MutableStateFlow("")
    val lastPlace: StateFlow<String> = _place.asStateFlow()

    fun init(context: Context) {
        val p = context.getSharedPreferences("freigabe", Context.MODE_PRIVATE)
        prefs = p
        _name.value = p.getString("name", "") ?: ""
        _place.value = p.getString("place", "") ?: ""
        deviceName = runCatching {
            android.provider.Settings.Global.getString(context.contentResolver, "device_name")
        }.getOrNull()?.trim()?.ifEmpty { null } ?: listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }.joinToString(" ").ifBlank { "Gerät" }
    }

    /** Name für neue Einträge im Verlauf. */
    fun name(): String = _name.value.trim().ifEmpty { deviceName }

    fun device(): String = deviceName

    fun setName(n: String) {
        _name.value = n.trim().take(80)
        prefs?.edit()?.putString("name", _name.value)?.apply()
    }

    fun setPlace(p: String) {
        _place.value = p.trim().take(80)
        prefs?.edit()?.putString("place", _place.value)?.apply()
    }
}
