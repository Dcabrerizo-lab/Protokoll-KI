package de.protokollki.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import de.protokollki.audio.GrowingWavAudio
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.service.PowerStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/** Zustand der Live-Mitschrift für den Aufnahmebildschirm. */
data class LiveState(
    val meetingId: String? = null,
    /** Die Live-Mitschrift arbeitet für diese Aufnahme. */
    val running: Boolean = false,
    /** Ende des bisher erkannten Textes (ohne Sprecher). */
    val text: String = "",
    /** Erkannte Fenster. */
    val windows: Int = 0,
    /** Grund, falls gerade pausiert (Akku, Wärme, Speicher), sonst null. */
    val pausedReason: String? = null,
    /**
     * Vorschau des noch offenen Fensters (nur für die Untertitel-Ansicht, [LiveTranscriber.previewWanted]):
     * vorläufig, wird nicht gespeichert und ersetzt, sobald das Fenster endgültig erkannt ist.
     */
    val preview: String = "",
)

/**
 * Live-Mitschrift: erkennt die Sprache schon während der Aufnahme, damit nach dem Beenden nur noch
 * Sprechererkennung und Protokoll laufen. Ein Hintergrund-Thread (niedrige Priorität, 1–2 Rechenkerne,
 * die Aufnahme hat stets Vorrang) liest die wachsende WAV-Datei und erkennt jedes Fenster, sobald es
 * endgültig feststeht – genau die Fenster, die [Transcriber] später bildet ([TokenAlign.cutReady]).
 * Ergebnisse stehen je Fenster in `live-words.json` ([LiveWords]); die Verarbeitung übernimmt nur
 * Fenster mit gleichem Audio und gleicher Verstärkung, alles andere erkennt sie wie bisher.
 *
 * Nach dem Beenden der Aufnahme arbeitet die Live-Mitschrift weiter (letztes Fenster, Fenster mit
 * inzwischen anderer Verstärkung), bis die Verarbeitung mit [takeover] übernimmt – meist während
 * der Sprechererkennung. Pausiert bei wenig Akku ohne Ladegerät, Wärme, Energiesparmodus und
 * knappem Arbeitsspeicher. Ein Absturz schadet nicht: Die Datei wird atomar geschrieben, und
 * jedes Fenster wird vor der Übernahme geprüft.
 */
object LiveTranscriber {
    private const val TAG = "ProtokollKI-Live"
    private const val SR = 16000
    private const val MAX_TEXT = 1500

    /** Unter diesem Akkustand (ohne Ladegerät) pausiert die Live-Mitschrift; die Aufnahme geht vor. */
    const val MIN_BATTERY_PERCENT = 20

    /** Geräte mit weniger Arbeitsspeicher (6-GB-Handys melden etwa 5,3–5,6 GB) bekommen keine Live-Mitschrift. */
    private const val MIN_TOTAL_RAM_GB = 5.0

    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()

    private class Session(val meetingId: String, val audioFile: String) {
        /** Endgültige Länge in Samples, sobald die Aufnahme beendet ist (sonst -1). */
        @Volatile var finishedSamples = -1L
        @Volatile var stop = false
        val lock = Object()
        var thread: Thread? = null

        fun wake() = synchronized(lock) { lock.notifyAll() }

        fun sleep(ms: Long) {
            synchronized(lock) { if (!stop) runCatching { lock.wait(ms) } }
        }
    }

    @Volatile private var session: Session? = null

    /**
     * Untertitel-Ansicht offen: zusätzlich das noch offene Ende alle paar Sekunden vorläufig erkennen
     * ([LiveState.preview]). Senkt die Verzögerung der Anzeige von bis zu ~30 s auf wenige Sekunden. Die
     * Fenster für die spätere Verarbeitung bleiben unverändert (Vorschau wird nie gespeichert), es kostet
     * nur zusätzliche Rechenzeit, solange die Ansicht offen ist.
     */
    @Volatile var previewWanted = false
        set(v) { field = v; session?.wake() }

    /** Abstand zwischen zwei Vorschau-Erkennungen (Sekunden neues Audio). */
    private const val PREVIEW_STEP_SEC = 2.5f

    /** Nur für Tests: Gerätevoraussetzung (Arbeitsspeicher) übergehen. */
    @Volatile var ignoreDeviceLimitForTests = false

    /** Kann dieses Gerät die Live-Mitschrift (genug Arbeitsspeicher)? */
    fun deviceCapable(context: Context): Boolean =
        ignoreDeviceLimitForTests || ModelCatalog.totalRamGb(context) >= MIN_TOTAL_RAM_GB

    /** Eingeschaltet, Gerät geeignet und Parakeet-Spracherkennung vorhanden. */
    fun enabled(context: Context): Boolean {
        if (!AppSettings.state.value.liveTranscript || !deviceCapable(context)) return false
        val set = runCatching { ModelManager.state.value.set }.getOrNull() ?: return false
        return set.whisperPrefix == "parakeet" && ModelManager.isAsrInstalled(set)
    }

    /** Startet die Live-Mitschrift für eine eben begonnene Aufnahme (vom Aufnahme-Thread aufgerufen). */
    @Synchronized
    fun start(context: Context, meetingId: String, audioFile: String) {
        session?.let { stopSession(it) }
        session = null
        // Türkisch, Arabisch: Parakeet kennt die Sprache nicht, die Mitschrift wäre unbrauchbar
        val lang = runCatching { de.protokollki.data.MeetingRepository.get(meetingId)?.language }.getOrNull()
        if (!runCatching { enabled(context) }.getOrDefault(false) || Lang.needsPack(lang)) {
            _state.value = LiveState()
            return
        }
        val s = Session(meetingId, audioFile)
        session = s
        _state.value = LiveState(meetingId = meetingId, running = true)
        val app = context.applicationContext
        val t = Thread({ run(app, s) }, "ProtokollKI-Live")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        s.thread = t
        t.start()
    }

    /**
     * Die Aufnahme ist beendet und die Datei geschlossen ([samples] = endgültige Länge). Mit
     * [continueAfter] arbeitet die Live-Mitschrift weiter, bis die Verarbeitung übernimmt.
     */
    @Synchronized
    fun recordingFinished(meetingId: String, samples: Long, continueAfter: Boolean) {
        val s = session?.takeIf { it.meetingId == meetingId } ?: return
        s.finishedSamples = samples.coerceAtLeast(0L)
        if (!continueAfter || samples <= 0L) s.stop = true
        s.wake()
    }

    /**
     * Die Verarbeitung übernimmt [meetingId]: Live-Mitschrift beenden (das laufende Fenster wird noch
     * fertig) und höchstens [timeoutMs] darauf warten. Danach liegt `live-words.json` vollständig vor.
     */
    fun takeover(meetingId: String, timeoutMs: Long = 120_000L) {
        val s = synchronized(this) { session?.takeIf { it.meetingId == meetingId } } ?: return
        stopSession(s)
        val t0 = System.currentTimeMillis()
        runCatching { s.thread?.join(timeoutMs) }
        Timing.report("live_uebergabe", "${(System.currentTimeMillis() - t0) / 1000.0} s gewartet")
    }

    /** Aufnahme verworfen oder Besprechung gelöscht: sofort beenden, nicht warten. */
    fun cancel(meetingId: String) {
        val s = synchronized(this) { session?.takeIf { it.meetingId == meetingId } } ?: return
        stopSession(s)
    }

    private fun stopSession(s: Session) {
        s.stop = true
        s.wake()
    }

    /** Letzte Verarbeitung: übernommene Live-Fenster und Fenster insgesamt (für Gerätetests). */
    @Volatile var lastReuse: Pair<Int, Int>? = null

    /** Nur für Oberflächentests: Zustand vorgeben. */
    fun publishForTests(state: LiveState) {
        _state.value = state
    }

    // ------------------------------------------------------------------ Hintergrund-Thread

    private fun run(context: Context, s: Session) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        val threads = if (Runtime.getRuntime().availableProcessors() >= 6) 2 else 1
        var audio: GrowingWavAudio? = null
        var rec: OfflineRecognizer? = null
        val levels = LiveWords.LevelTracker()
        val planner = LiveWords.Planner()
        val windows = planner.windows
        var recognized = 0
        var previewAt = 0
        val t0 = System.currentTimeMillis()
        var busyMs = 0L
        try {
            while (!s.stop) {
                if (MeetingRepository.get(s.meetingId) == null) break   // verworfen
                val finished = s.finishedSamples >= 0L
                val a0 = audio ?: runCatching { GrowingWavAudio(File(s.audioFile)) }.getOrNull()
                if (a0 == null) {
                    if (finished) break
                    s.sleep(1000); continue
                }
                audio = a0
                var size = a0.refresh()
                if (finished) size = minOf(size.toLong(), s.finishedSamples).toInt()
                // Fester Stand für alle Rechnungen dieses Durchgangs
                val view = a0.limited(size)
                levels.update(view)
                val gain = levels.gain()

                val pause = pauseReason(context, rec != null)
                if (pause != null) {
                    if (pause == LOW_MEMORY) { rec?.release(); rec = null }
                    _state.update { if (it.meetingId == s.meetingId) it.copy(pausedReason = pause) else it }
                    s.sleep(5000); continue
                }
                _state.update { if (it.meetingId == s.meetingId && it.pausedReason != null) it.copy(pausedReason = null) else it }

                val job = planner.next(view, finished, gain)
                if (job == null) {
                    if (finished) break   // alles erledigt
                    // Untertitel: offenes Ende vorläufig erkennen (nur Anzeige, nicht gespeichert)
                    val tailStart = (planner.nextStart * SR).toInt().coerceIn(0, size)
                    if (previewWanted && size - tailStart >= 2 * SR && size - previewAt >= (PREVIEW_STEP_SEC * SR).toInt()) {
                        if (rec == null && memoryAllowsLoad(context)) rec = Transcriber.parakeetRecognizer(threads)
                        val r = rec
                        if (r != null) {
                            val tw = System.currentTimeMillis()
                            previewAt = size
                            val words = Transcriber.recognizeWindow(r, view.floats(tailStart, size), gain, planner.nextStart)
                            busyMs += System.currentTimeMillis() - tw
                            val pv = TextCleanup.clean(TokenAlign.join(words))
                            _state.update { if (it.meetingId == s.meetingId) it.copy(preview = pv) else it }
                            continue
                        }
                    }
                    s.sleep(if (previewWanted) 700 else 2000); continue
                }
                if (rec == null) {
                    if (!memoryAllowsLoad(context)) {
                        _state.update { if (it.meetingId == s.meetingId) it.copy(pausedReason = LOW_MEMORY) else it }
                        s.sleep(10_000); continue
                    }
                    rec = Transcriber.parakeetRecognizer(threads)
                }
                val tw = System.currentTimeMillis()
                val a = (job.start * SR).toInt().coerceIn(0, size)
                val b = (job.end * SR).toInt().coerceIn(a, size)
                val raw = view.floats(a, b)
                val hash = LiveWords.hash(raw)
                val words = Transcriber.recognizeWindow(rec, raw, gain, job.start)
                planner.done(job, LiveWords.Window(job.start, job.end, gain, hash, words))
                recognized++
                busyMs += System.currentTimeMillis() - tw
                if (!LiveWords.save(s.audioFile, LiveWords.Data(LiveWords.PARAKEET_MODEL, windows.toList()))) break
                val text = TokenAlign.join(windows.flatMap { it.words }.takeLast(400)).takeLast(MAX_TEXT)
                _state.update {
                    if (it.meetingId == s.meetingId) it.copy(text = TextCleanup.clean(text), windows = windows.size,
                        preview = if (job.redo < 0) "" else it.preview) else it
                }
            }
        } catch (t: Throwable) {
            // Darf die Aufnahme nie gefährden: Live-Mitschrift einfach beenden (die Verarbeitung erkennt den Rest)
            Log.w(TAG, "Live-Mitschrift beendet: $t")
        } finally {
            runCatching { rec?.release() }
            audio?.close()
            _state.update { if (it.meetingId == s.meetingId) it.copy(running = false, pausedReason = null, preview = "") else it }
            Timing.report("live_mitschrift", "${windows.size} Fenster, $recognized Erkennungen, " +
                "${busyMs / 1000.0} s Rechenzeit in ${(System.currentTimeMillis() - t0) / 1000.0} s")
        }
    }

    private const val LOW_MEMORY = "wenig freier Arbeitsspeicher"

    /** Grund zum Pausieren oder null. */
    private fun pauseReason(context: Context, loaded: Boolean): String? {
        val b = PowerStatus.battery(context)
        if (b != null && !b.plugged && b.percent < MIN_BATTERY_PERCENT) return "Akku unter $MIN_BATTERY_PERCENT %"
        if (PowerStatus.powerSaveMode(context)) return "Energiesparmodus"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val t = runCatching { context.getSystemService(PowerManager::class.java)?.currentThermalStatus }.getOrNull()
            if (t != null && t >= PowerManager.THERMAL_STATUS_MODERATE) return "Gerät ist warm"
        }
        if (loaded) {
            val mi = memoryInfo(context) ?: return null
            if (mi.lowMemory || mi.availMem < 300L * 1024 * 1024) return LOW_MEMORY
        }
        return null
    }

    /** Modell nur laden, wenn danach noch reichlich frei bleibt (Aufnahme und andere Apps gehen vor). */
    private fun memoryAllowsLoad(context: Context): Boolean {
        val mi = memoryInfo(context) ?: return false
        val model = runCatching { ModelManager.asrBytes(ModelManager.state.value.set) }.getOrDefault(700L * 1024 * 1024)
        return !mi.lowMemory && mi.availMem > model + 800L * 1024 * 1024
    }

    private fun memoryInfo(context: Context): ActivityManager.MemoryInfo? = runCatching {
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    }.getOrNull()
}
