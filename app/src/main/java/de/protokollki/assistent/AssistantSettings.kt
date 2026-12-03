package de.protokollki.assistent

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Einstellungen des Assistenten (Vorbereitung, Wochenübersicht, Live-Hinweis zur Tagesordnung). Eigene Datei
 * „assistent“ neben „komfort“ und den Haupteinstellungen.
 */
data class AssistantState(
    /** Benachrichtigung „Für die nächste Sitzung“ vor Kalenderterminen (braucht „Kalender lesen“). */
    val briefingNotify: Boolean = false,
    /** So viele Minuten vor dem Termin. */
    val briefingMinutes: Int = 15,
    /** Wöchentliche Übersicht als Benachrichtigung (Standard aus). */
    val weekly: Boolean = false,
    /** Wochentag der Übersicht, 1 = Montag … 7 = Sonntag. */
    val weeklyDay: Int = 5,
    /** Uhrzeit der Übersicht (Minuten ab Mitternacht). */
    val weeklyMinutes: Int = 15 * 60,
    /** Während der Aufnahme mit Live-Mitschrift zeigen, welche TOPs schon besprochen wurden. */
    val liveAgenda: Boolean = true,
)

object AssistantSettings {
    /** Wählbare Vorlaufzeiten für die Vorbereitung (Minuten). */
    val BRIEFING_MINUTES = listOf(5, 10, 15, 30, 60, 120)

    private var prefs: SharedPreferences? = null
    private val _state = MutableStateFlow(AssistantState())
    val state: StateFlow<AssistantState> = _state.asStateFlow()

    fun init(context: Context) {
        val p = context.getSharedPreferences("assistent", Context.MODE_PRIVATE)
        prefs = p
        _state.value = AssistantState(
            briefingNotify = p.getBoolean("briefingNotify", false),
            briefingMinutes = p.getInt("briefingMinutes", 15).coerceIn(1, 24 * 60),
            weekly = p.getBoolean("weekly", false),
            weeklyDay = p.getInt("weeklyDay", 5).coerceIn(1, 7),
            weeklyMinutes = p.getInt("weeklyMinutes", 15 * 60).coerceIn(0, 24 * 60 - 1),
            liveAgenda = p.getBoolean("liveAgenda", true),
        )
    }

    fun update(change: (AssistantState) -> AssistantState) {
        val s = change(_state.value)
        _state.value = s
        prefs?.edit()
            ?.putBoolean("briefingNotify", s.briefingNotify)
            ?.putInt("briefingMinutes", s.briefingMinutes)
            ?.putBoolean("weekly", s.weekly)
            ?.putInt("weeklyDay", s.weeklyDay)
            ?.putInt("weeklyMinutes", s.weeklyMinutes)
            ?.putBoolean("liveAgenda", s.liveAgenda)
            ?.apply()
    }

    /** Auf Standard zurücksetzen (Tests, „Alles löschen“). */
    fun reset() = update { AssistantState() }
}
