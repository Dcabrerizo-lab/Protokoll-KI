package de.protokollki.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Zwischenstände je Besprechung, nur im Arbeitsspeicher (nie in der Besprechung gespeichert: bricht das
 * Schreiben ab, bleibt das bisherige Protokoll unverändert). Die Verarbeitung setzt und entfernt sie.
 */
object ProtocolPreviews {
    private val _state = MutableStateFlow<Map<String, ProtocolPreview>>(emptyMap())
    val state: StateFlow<Map<String, ProtocolPreview>> = _state.asStateFlow()

    fun set(meetingId: String, preview: ProtocolPreview) = _state.update { it + (meetingId to preview) }

    fun clear(meetingId: String) = _state.update { it - meetingId }
}
