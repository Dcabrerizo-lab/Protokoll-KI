package de.protokollki.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Bevorzugtes Mikrofon für Aufnahmen. */
enum class MicPreference(val label: String) {
    AUTO("Automatisch"),
    BUILTIN("Eingebautes Mikrofon"),
    WIRED("Kabel/USB-Mikrofon"),
    BLUETOOTH("Bluetooth-Headset");

    companion object {
        fun of(name: String?): MicPreference = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

/**
 * Komfort-Einstellungen (Erinnerungen, Kalender, Einwilligungs-Hinweis, Mikrofon, Listen-Sortierung).
 * Eigene Datei „komfort“ neben den Haupteinstellungen, damit beide unabhängig erweitert werden können.
 */
data class ComfortState(
    val reminders: Boolean = true,          // morgens an heute fällige/überfällige Aufgaben erinnern
    val reminderMinutes: Int = 8 * 60,      // Uhrzeit der Erinnerung (Minuten ab Mitternacht)
    val calendar: Boolean = false,          // Gerätekalender lesen (nur mit Berechtigung)
    val consentNotice: Boolean = true,      // Einwilligungs-Hinweis vor der Aufnahme zeigen
    val consentSentence: Boolean = false,   // Satz „Alle Anwesenden wurden … informiert“ als Einwilligungsvermerk im Protokoll
    val mic: MicPreference = MicPreference.AUTO,
    val listSort: MeetingSort = MeetingSort.NEWEST,
)

object ComfortSettings {
    private var prefs: SharedPreferences? = null
    private val _state = MutableStateFlow(ComfortState())
    val state: StateFlow<ComfortState> = _state.asStateFlow()

    fun init(context: Context) {
        val p = context.getSharedPreferences("komfort", Context.MODE_PRIVATE)
        prefs = p
        _state.value = ComfortState(
            reminders = p.getBoolean("reminders", true),
            reminderMinutes = p.getInt("reminderMinutes", 8 * 60).coerceIn(0, 24 * 60 - 1),
            calendar = p.getBoolean("calendar", false),
            consentNotice = p.getBoolean("consentNotice", true),
            consentSentence = p.getBoolean("consentSentence", false),
            mic = MicPreference.of(p.getString("mic", null)),
            listSort = MeetingSort.of(p.getString("listSort", null)),
        )
    }

    fun update(change: (ComfortState) -> ComfortState) {
        val s = change(_state.value)
        _state.value = s
        prefs?.edit()
            ?.putBoolean("reminders", s.reminders)
            ?.putInt("reminderMinutes", s.reminderMinutes)
            ?.putBoolean("calendar", s.calendar)
            ?.putBoolean("consentNotice", s.consentNotice)
            ?.putBoolean("consentSentence", s.consentSentence)
            ?.putString("mic", s.mic.name)
            ?.putString("listSort", s.listSort.name)
            ?.apply()
    }

    /** Auf Standard zurücksetzen (Tests, „Alles löschen“). */
    fun reset() = update { ComfortState() }
}
