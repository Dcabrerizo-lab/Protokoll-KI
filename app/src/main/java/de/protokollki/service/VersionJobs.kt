package de.protokollki.service

import android.content.Context
import de.protokollki.engine.TextModel
import de.protokollki.engine.Versions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/** Laufender oder wartender Auftrag „weitere Fassungen“ einer Besprechung. */
data class VersionJob(
    val meetingId: String,
    val requests: List<Versions.Request>,
    val running: Boolean = false,
    val progress: Float = 0f,
    /** Laufende Fassung (1-basiert) und Anzahl; 0 = noch nicht begonnen. */
    val step: Int = 0,
    val total: Int = requests.size,
)

/** Ergebnis des letzten Auftrags einer Besprechung (für den Hinweis in der Oberfläche). */
data class VersionOutcome(
    val requested: Int,
    val created: Int,
    val cancelled: Boolean = false,
    val error: String? = null,
)

/**
 * Weitere Fassungen am Handy erzeugen: Aufträge laufen im [ProcessingService] nacheinander mit der
 * Verarbeitung (nie zwei Sprachmodelle gleichzeitig im RAM, Fortschritt in der Benachrichtigung,
 * abbrechbar). Dieser Zustand ist nur im Speicher; die fertigen Fassungen stehen in der Besprechung.
 */
object VersionJobs {
    private val _jobs = MutableStateFlow<Map<String, VersionJob>>(emptyMap())
    val jobs: StateFlow<Map<String, VersionJob>> = _jobs.asStateFlow()
    private val _outcomes = MutableStateFlow<Map<String, VersionOutcome>>(emptyMap())
    val outcomes: StateFlow<Map<String, VersionOutcome>> = _outcomes.asStateFlow()
    private val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Nur für Tests: statt des lokalen Sprachmodells dieses Modell verwenden. */
    @Volatile var testModel: TextModel? = null

    /** Läuft oder wartet ein Auftrag? (Fragen an alle Besprechungen warten dann, wie bei der Verarbeitung.) */
    val active: Boolean get() = _jobs.value.isNotEmpty()

    fun isActive(meetingId: String): Boolean = meetingId in _jobs.value

    /** Auftrag einreihen. false, wenn für die Besprechung schon einer läuft oder nichts angefragt ist. */
    fun start(context: Context, meetingId: String, requests: List<Versions.Request>): Boolean {
        if (requests.isEmpty() || !queued(meetingId, requests)) return false
        try {
            ProcessingService.createVersions(context, meetingId, requests)
        } catch (e: Exception) {
            finished(meetingId, VersionOutcome(requests.size, 0, error = e.message ?: e.javaClass.simpleName))
            return false
        }
        return true
    }

    fun cancel(context: Context, meetingId: String) {
        if (!isActive(meetingId)) return
        cancelled += meetingId
        runCatching { ProcessingService.cancelVersions(context, meetingId) }
    }

    fun clearOutcome(meetingId: String) {
        _outcomes.value = _outcomes.value - meetingId
    }

    // ------------------------------------------------------------------ vom Dienst

    @Synchronized
    internal fun queued(meetingId: String, requests: List<Versions.Request>): Boolean {
        if (meetingId in _jobs.value) return false
        cancelled -= meetingId
        _jobs.value = _jobs.value + (meetingId to VersionJob(meetingId, requests))
        _outcomes.value = _outcomes.value - meetingId
        return true
    }

    internal fun isCancelled(meetingId: String): Boolean = meetingId in cancelled

    @Synchronized
    internal fun progress(meetingId: String, f: Float, step: Int) {
        val j = _jobs.value[meetingId] ?: return
        _jobs.value = _jobs.value + (meetingId to j.copy(running = true, progress = f.coerceIn(0f, 1f),
            step = if (step > 0) step else j.step))
    }

    @Synchronized
    internal fun finished(meetingId: String, outcome: VersionOutcome) {
        _jobs.value = _jobs.value - meetingId
        cancelled -= meetingId
        _outcomes.value = _outcomes.value + (meetingId to outcome)
    }
}
