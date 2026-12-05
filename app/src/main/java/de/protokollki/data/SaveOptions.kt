package de.protokollki.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Speichern und Belege (eigene Datei „speichern“ neben den Haupteinstellungen, wie [ComfortSettings]):
 * - [redactOnSave]: nach der Verarbeitung nur geschwärzt speichern (privacy/SaveRedaction.kt), Standard aus;
 * - [deleteAudio]: dabei auch die Aufnahme löschen (sie enthält die Namen weiterhin);
 * - [exportEvidence]: Belege je Satz als Fußnoten in PDF/Word/Text (engine/Belege.kt), Standard aus.
 * Gleiche Bedeutung wie redact_on_save, redact_delete_audio und export_evidence am PC.
 */
data class SaveOptionsState(
    val redactOnSave: Boolean = false,
    val deleteAudio: Boolean = false,
    val exportEvidence: Boolean = false,
)

object SaveOptions {
    private var prefs: SharedPreferences? = null
    private val _state = MutableStateFlow(SaveOptionsState())
    val state: StateFlow<SaveOptionsState> = _state.asStateFlow()

    fun init(context: Context) {
        val p = context.getSharedPreferences("speichern", Context.MODE_PRIVATE)
        prefs = p
        _state.value = SaveOptionsState(
            redactOnSave = p.getBoolean("redactOnSave", false),
            deleteAudio = p.getBoolean("deleteAudio", false),
            exportEvidence = p.getBoolean("exportEvidence", false),
        )
    }

    fun update(change: (SaveOptionsState) -> SaveOptionsState) {
        val s = change(_state.value)
        _state.value = s
        prefs?.edit()
            ?.putBoolean("redactOnSave", s.redactOnSave)
            ?.putBoolean("deleteAudio", s.deleteAudio)
            ?.putBoolean("exportEvidence", s.exportEvidence)
            ?.apply()
    }

    /** Auf Standard zurücksetzen (Tests, „Alles löschen“). */
    fun reset() = update { SaveOptionsState() }
}
