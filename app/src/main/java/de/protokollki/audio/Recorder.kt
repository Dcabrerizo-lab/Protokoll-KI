package de.protokollki.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.engine.DiskSpace
import de.protokollki.engine.LiveTranscriber
import de.protokollki.service.ProcessingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecState(
    val meetingId: String? = null,
    val active: Boolean = false,
    val paused: Boolean = false,
    val elapsedMs: Long = 0,
    val levels: List<Float> = emptyList(), // letzte ~120 Pegel 0..1
    val highlights: List<Float> = emptyList(), // markierte Stellen dieser Aufnahme (Sekunden)
    val phoneCall: Boolean = false,            // Modus „Telefonat (Lautsprecher)“
    val callOnDevice: Boolean = false,         // auf diesem Handy läuft gerade ein Anruf (Android liefert dann Stille)
    val tooQuiet: Boolean = false,             // Sprache dauerhaft sehr leise (Handy zu weit weg), siehe QuietDetector
    val micSilenced: Boolean = false,          // Android liefert nur Stille: Anruf oder andere App hat das Mikrofon
)

/**
 * Steuert die Aufnahme. Ablauf:
 * [start] legt die Besprechung an und startet [RecordingService]; der Dienst geht in den
 * Vordergrund und ruft [beginCapture] auf, das einen eigenen Aufnahme-Thread startet.
 * [stop] beendet den Thread; dieser schließt die WAV-Datei, aktualisiert die Besprechung,
 * stößt ggf. die Verarbeitung an und beendet den Dienst.
 */
object Recorder {
    private const val TAG = "Recorder"
    private const val RATE = WavIO.SAMPLE_RATE
    private const val CHUNK = RATE / 10          // 100 ms
    private const val MAX_LEVELS = 120
    private const val LOW_SPACE_STOP =
        "Der Speicher ist fast voll. Die Aufnahme wurde gespeichert und beendet."

    private val _state = MutableStateFlow(RecState())
    val state: StateFlow<RecState> = _state.asStateFlow()

    /**
     * Nur für Tests (Debug-Intent, Gerätetests): statt des Mikrofons wird diese WAV-Datei (16 kHz / mono /
     * PCM16) im Takt der Echtzeit × [testSpeed] „aufgenommen“ – mit allem, was dazugehört (Pause,
     * Live-Mitschrift, Abschluss). Am Dateiende endet die Aufnahme wie mit „Fertig“.
     */
    @Volatile var testSource: File? = null

    /**
     * Nächste Aufnahme als Telefonat (Lautsprecher): zwei Sprecher, Vorlage „Telefonat“, ohne Rauschunterdrückung
     * (sie dämpft die Stimme aus dem Lautsprecher) und mit Verstärkung. Wird von [start] zurückgesetzt.
     */
    @Volatile var requestPhoneCall: Boolean = false

    /**
     * Nächste Aufnahme als Sprachnotiz ([de.protokollki.engine.NoteDoc]): ein Sprecher, Vorlage je Branche, nach dem
     * Stopp immer sofort verarbeiten. Wert = Ordner-Id ("" = ohne Ordner); null = normale Besprechung.
     * Wird von [start] zurückgesetzt.
     */
    @Volatile var requestNote: String? = null

    /** Verstärkung im Telefonat-Modus (Lautsprecherstimme ist leiser als Stimmen im Raum). */
    internal const val PHONE_GAIN = 2.5f
    @Volatile var testSpeed: Float = 1f

    @Volatile private var paused = false
    @Volatile private var stopRequested = false
    @Volatile private var appContext: Context? = null
    private var thread: Thread? = null

    @Synchronized
    fun start(context: Context): String {
        val current = _state.value
        val currentId = current.meetingId
        if (current.active && currentId != null) return currentId

        // Eine noch abschließende vorige Aufnahme kurz abwarten
        thread?.let { if (it.isAlive) runCatching { it.join(2000) } }
        // Aufnahme hat Vorrang: Vorberechnung des Sprachmodells (Hintergrund) abbrechen
        de.protokollki.engine.LlmPrewarm.cancel()

        val ctx = context.applicationContext
        appContext = ctx
        val noteFolder = requestNote
        requestNote = null
        discardRequested = false
        val phone = requestPhoneCall && noteFolder == null
        requestPhoneCall = false
        val branche = AppSettings.state.value.branche.name
        val title = if (noteFolder != null) de.protokollki.engine.NoteDoc.title(branche,
            de.protokollki.data.FolderStore.get(noteFolder)?.name.orEmpty(), System.currentTimeMillis())
        else (if (phone) "Telefonat " else "Besprechung ") +
            SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date())
        val created = MeetingRepository.create(title, MeetingStatus.RECORDING)
        val mode = AppSettings.state.value.defaultMode
        MeetingRepository.update(created.id) {
            when {
                // Sprachnotiz: ein Sprecher, Dokumentationsvermerk der Branche (feste Vorlage, keine automatische Wahl)
                noteFolder != null -> it.copy(mode = de.protokollki.data.ProtocolMode.ERGEBNIS, kind = de.protokollki.data.Meeting.KIND_NOTE,
                    folderId = noteFolder, expectedSpeakers = 1, customTemplateId = de.protokollki.engine.NoteDoc.templateId(branche),
                    templateChosen = true)
                phone -> it.copy(mode = mode, phoneCall = true, expectedSpeakers = 2)
                else -> it.copy(mode = mode)
            }
        }
        if (noteFolder != null && noteFolder.isNotEmpty()) de.protokollki.data.FolderStore.setLastUsed(noteFolder)
        val id = created.id

        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            markError(id, "Keine Berechtigung für das Mikrofon. Bitte den Zugriff erlauben.")
            _state.value = RecState()
            return id
        }

        // Ohne freien Speicher gar nicht erst starten (sonst bricht die Aufnahme nach Sekunden ab)
        val free = DiskSpace.freeBytes(File(created.audioFile).parentFile ?: ctx.filesDir)
        if (free < DiskSpace.MIN_FREE_TO_START) {
            markError(id, "Zu wenig Speicherplatz frei (${DiskSpace.format(free)}). Für eine Aufnahme werden " +
                "mindestens ${DiskSpace.format(DiskSpace.MIN_FREE_TO_START)} benötigt (etwa 115 MB je Stunde). " +
                "Bitte Platz schaffen und erneut aufnehmen.")
            _state.value = RecState()
            return id
        }

        paused = false
        stopRequested = false
        _state.value = RecState(meetingId = id, active = true, phoneCall = phone)
        try {
            ContextCompat.startForegroundService(
                ctx,
                Intent(ctx, RecordingService::class.java).putExtra(RecordingService.EXTRA_MEETING_ID, id),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Dienst konnte nicht gestartet werden", e)
            _state.value = RecState()
            markError(id, "Die Aufnahme konnte nicht gestartet werden.")
        }
        return id
    }

    fun pause() {
        if (!_state.value.active) return
        paused = true
        _state.update { it.copy(paused = true) }
    }

    fun resume() {
        if (!_state.value.active) return
        paused = false
        _state.update { it.copy(paused = false) }
    }

    /**
     * Markiert die aktuelle Stelle der laufenden Aufnahme als wichtig (auch pausiert möglich) und
     * speichert sie sofort in der Besprechung. Liefert die Sekunde oder null, wenn keine Aufnahme läuft.
     * Ein zweites Tippen innerhalb von 1,5 s zählt nicht doppelt.
     */
    fun mark(at: Float? = null): Float? {
        val s = _state.value
        val id = s.meetingId
        if (!s.active || id == null) return null
        val sec = at ?: (s.elapsedMs / 1000f)
        val last = s.highlights.lastOrNull()
        if (last != null && kotlin.math.abs(sec - last) < 1.5f) return last
        _state.update { if (it.meetingId == id) it.copy(highlights = it.highlights + sec) else it }
        MeetingRepository.update(id) { m -> m.copy(highlights = (m.highlights + sec).distinct().sorted()) }
        return sec
    }

    @Synchronized
    fun stop(context: Context) {
        val s = _state.value
        if (!s.active) return
        appContext = context.applicationContext
        stopRequested = true
        paused = false
        _state.update { it.copy(active = false, paused = false) }
        val id = s.meetingId ?: return
        if (thread == null) {
            // Aufnahme hatte noch nicht begonnen
            finish(id, 0L, null)
        }
    }

    // ------------------------------------------------------------ vom Dienst aufgerufen

    /** Startet den Aufnahme-Thread (nach startForeground). false, wenn nichts aufzunehmen ist. */
    @Synchronized
    internal fun beginCapture(service: Context): Boolean {
        val s = _state.value
        val id = s.meetingId
        if (!s.active || id == null || stopRequested) return false
        if (thread != null) return true
        if (appContext == null) appContext = service.applicationContext
        val source = testSource
        val t = Thread({ if (source != null) fileCaptureLoop(id, source, testSpeed) else captureLoop(id) }, "ProtokollKI-Aufnahme")
        t.priority = Thread.MAX_PRIORITY
        thread = t
        t.start()
        return true
    }

    /** Der Dienst konnte nicht in den Vordergrund gehen. */
    @Synchronized
    internal fun failStart(message: String) {
        val id = _state.value.meetingId
        stopRequested = true
        _state.value = RecState()
        if (id != null && thread == null) markError(id, message)
    }

    /** Dienst wurde vom System beendet, während die Aufnahme noch lief. */
    internal fun onServiceDestroyed(context: Context) {
        if (_state.value.active) stop(context)
    }

    // ------------------------------------------------------------ Aufnahme-Thread

    @SuppressLint("MissingPermission")
    private fun captureLoop(id: String) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        var samples = 0L
        var error: String? = null
        var record: AudioRecord? = null
        var ns: NoiseSuppressor? = null
        var writer: WavWriter? = null
        try {
            val meeting = MeetingRepository.get(id)
                ?: throw IllegalStateException("Besprechung nicht gefunden.")
            val minBuf = AudioRecord.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) throw IllegalStateException("Das Mikrofon unterstützt 16 kHz nicht.")
            val bufBytes = maxOf(minBuf, CHUNK * 2 * 4)
            appContext?.let { MicChoice.beginRouting(it) }   // gewähltes Mikrofon (Bluetooth: Sprechverbindung)

            var rec = createRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufBytes)
                ?: createRecord(MediaRecorder.AudioSource.MIC, bufBytes)
                ?: throw IllegalStateException("Das Mikrofon konnte nicht geöffnet werden.")
            record = rec

            // Rauschunterdrückung an (falls vorhanden), automatische Verstärkung bleibt aus. Im Telefonat-Modus
            // aus: sie hält die Stimme aus dem Lautsprecher oft für Störgeräusch.
            val phone = _state.value.phoneCall
            val audioManager = appContext?.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            var nextCallCheck = 0L
            if (!phone && NoiseSuppressor.isAvailable()) {
                val effect: NoiseSuppressor? = try {
                    NoiseSuppressor.create(rec.audioSessionId)
                } catch (e: Exception) {
                    null
                }
                if (effect != null) {
                    try {
                        effect.setEnabled(true)
                    } catch (e: Exception) {
                        // ignorieren
                    }
                }
                ns = effect
            }

            val w = WavWriter(File(meeting.audioFile))
            writer = w
            startLive(id, meeting.audioFile)
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException(
                    "Das Mikrofon wird gerade von einer anderen App verwendet.",
                )
            }
            MicChoice.noteRouted(rec)

            val buf = ShortArray(CHUNK)
            val levels = ArrayDeque<Float>(MAX_LEVELS + 1)
            val quiet = QuietDetector()
            val dir = File(meeting.audioFile).parentFile
            var nextSpaceCheck = 0L
            while (!stopRequested) {
                // Etwa alle 10 s freien Speicher prüfen: lieber sauber beenden und alles Bisherige
                // behalten, als mitten im Schreiben an "Speicher voll" zu scheitern.
                if (samples >= nextSpaceCheck) {
                    nextSpaceCheck = samples + RATE * 10L
                    if (dir != null && DiskSpace.freeBytes(dir) < DiskSpace.MIN_FREE_WHILE_RECORDING) {
                        throw IllegalStateException(LOW_SPACE_STOP)
                    }
                }
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) {
                    // Mikrofon kurz verloren (Anruf, Audiodienst neu gestartet): neu öffnen statt die
                    // Aufnahme zu beenden; die Lücke wird mit Stille gefüllt, damit die Zeitachse stimmt.
                    Log.w(TAG, "Lesefehler $n – öffne das Mikrofon neu")
                    val lostAt = System.nanoTime()
                    runCatching { rec.stop() }
                    runCatching { rec.release() }
                    runCatching { ns?.release() }
                    ns = null
                    record = null
                    rec = reopenRecord(bufBytes)
                        ?: throw IllegalStateException("Fehler beim Lesen vom Mikrofon ($n).")
                    record = rec
                    if (!paused) {
                        var gap = ((System.nanoTime() - lostAt) / 1_000_000_000.0 * RATE).toLong()
                            .coerceIn(0L, RATE * 60L)
                        val silence = ShortArray(CHUNK)
                        while (gap > 0) {
                            val k = minOf(gap, CHUNK.toLong()).toInt()
                            w.write(silence, k)
                            samples += k
                            gap -= k
                        }
                    }
                    continue
                }
                // Pausiert: weiterlesen (Puffer leeren), aber nichts schreiben – Zeit bleibt stehen.
                if (n == 0 || paused) continue
                if (phone) applyGain(buf, n, PHONE_GAIN)
                // Etwa jede Sekunde: Nimmt Android gerade nur Stille auf (Anruf angenommen, Sprachassistent,
                // Videoanruf oder Sprachnachricht in einer anderen App)? Dann auf dem Bildschirm warnen.
                if (samples >= nextCallCheck) {
                    nextCallCheck = samples + RATE
                    val inCall = audioManager?.mode == android.media.AudioManager.MODE_IN_CALL
                    val silenced = micSilenced(audioManager, rec)
                    val s0 = _state.value
                    if ((phone && inCall != s0.callOnDevice) || silenced != s0.micSilenced) {
                        _state.update { if (it.meetingId == id) it.copy(callOnDevice = phone && inCall, micSilenced = silenced) else it }
                    }
                }
                w.write(buf, n)
                samples += n
                if (quiet.add(buf, n)) _state.update { if (it.meetingId == id) it.copy(tooQuiet = quiet.tooQuiet) else it }
                levels.addLast(levelFromPcm16(buf, n))
                while (levels.size > MAX_LEVELS) levels.removeFirst()
                val elapsed = samples * 1000L / RATE
                val snapshot = levels.toList()
                _state.update {
                    if (it.meetingId == id && it.active) {
                        it.copy(elapsedMs = elapsed, levels = snapshot)
                    } else it
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Aufnahmefehler", e)
            error = if (DiskSpace.isDiskFull(e)) LOW_SPACE_STOP
            else e.message ?: "Unbekannter Fehler bei der Aufnahme."
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { ns?.release() }
            runCatching { writer?.close() }
            runCatching { MicChoice.endRouting(appContext) }
        }
        // Was tatsächlich auf der Platte steht (bei "Speicher voll" evtl. weniger als gelesen)
        writer?.let { samples = minOf(samples, it.samplesWritten) }
        finish(id, samples, error)
    }

    /** Verstärkt PCM16 mit weicher Begrenzung (keine harten Übersteuerungen). */
    /**
     * true, wenn Android dieser Aufnahme gerade nur Stille liefert. Ab Android 10 meldet das System das je
     * Aufnahme selbst ([android.media.AudioRecordingConfiguration.isClientSilenced]: ein Anruf, ein
     * Sprachassistent oder eine andere App hat das Mikrofon). Ältere Versionen: nur Anruf erkennbar.
     */
    internal fun micSilenced(am: android.media.AudioManager?, rec: AudioRecord): Boolean {
        if (am == null) return false
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val own = runCatching {
                am.activeRecordingConfigurations.firstOrNull { it.clientAudioSessionId == rec.audioSessionId }
            }.getOrNull()
            if (own != null) return own.isClientSilenced
        }
        return am.mode == android.media.AudioManager.MODE_IN_CALL
    }

    internal fun applyGain(buf: ShortArray, n: Int, gain: Float) {
        for (i in 0 until n) {
            val x = buf[i] * gain / 32768f
            // tanh-ähnliche Kennlinie: bis ~0,5 nahezu linear, darüber sanft gegen 1
            val y = if (x > 0.5f) 0.5f + (x - 0.5f) / (1f + (x - 0.5f) * 2f)
            else if (x < -0.5f) -0.5f + (x + 0.5f) / (1f - (x + 0.5f) * 2f)
            else x
            buf[i] = (y.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
    }

    /** Live-Mitschrift zur Aufnahme starten; darf die Aufnahme nie stören. */
    private fun startLive(id: String, audioFile: String) {
        val ctx = appContext ?: return
        runCatching { LiveTranscriber.start(ctx, id, audioFile) }
            .onFailure { Log.w(TAG, "Live-Mitschrift nicht gestartet", it) }
        // Protokoll-Prompt schon während der Aufnahme einlesen (nutzt die Live-Mitschrift)
        runCatching { de.protokollki.engine.LlmVorlauf.start(ctx, id, audioFile) }
            .onFailure { Log.w(TAG, "Vorlauf nicht gestartet", it) }
    }

    /** Wie [captureLoop], aber aus einer Datei statt vom Mikrofon (nur Tests, siehe [testSource]). */
    private fun fileCaptureLoop(id: String, source: File, speed: Float) {
        var samples = 0L
        var error: String? = null
        var writer: WavWriter? = null
        try {
            val meeting = MeetingRepository.get(id) ?: throw IllegalStateException("Besprechung nicht gefunden.")
            val info = WavIO.checkedInfo(source)
            if (info.format != 1 || info.channels != 1 || info.sampleRate != RATE || info.bitsPerSample != 16) {
                throw IllegalStateException("Testquelle muss 16 kHz / mono / PCM16 sein.")
            }
            val w = WavWriter(File(meeting.audioFile))
            writer = w
            startLive(id, meeting.audioFile)
            val levels = ArrayDeque<Float>(MAX_LEVELS + 1)
            val quiet = QuietDetector()
            val buf = ShortArray(CHUNK)
            val bytes = ByteArray(CHUNK * 2)
            var consumed = 0L
            val t0 = System.nanoTime()
            val factor = speed.coerceIn(0.1f, 100f)
            java.io.RandomAccessFile(source, "r").use { raf ->
                raf.seek(info.dataOffset)
                var left = info.dataSize / 2
                while (!stopRequested && left > 0) {
                    val n = minOf(CHUNK.toLong(), left).toInt()
                    raf.readFully(bytes, 0, n * 2)
                    for (i in 0 until n) {
                        buf[i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
                    }
                    left -= n
                    consumed += n
                    // Takt wie ein Mikrofon: erst liefern, wenn die Zeit dafür vergangen ist
                    val due = t0 + (consumed * 1_000_000_000.0 / RATE / factor).toLong()
                    val wait = (due - System.nanoTime()) / 1_000_000
                    if (wait > 0) Thread.sleep(wait)
                    if (paused) continue
                    w.write(buf, n)
                    samples += n
                    if (quiet.add(buf, n)) _state.update { if (it.meetingId == id) it.copy(tooQuiet = quiet.tooQuiet) else it }
                    levels.addLast(levelFromPcm16(buf, n))
                    while (levels.size > MAX_LEVELS) levels.removeFirst()
                    val snapshot = levels.toList()
                    _state.update {
                        if (it.meetingId == id && it.active) it.copy(elapsedMs = samples * 1000L / RATE, levels = snapshot) else it
                    }
                }
            }
            // Dateiende: wie „Fertig“
            if (!stopRequested) {
                stopRequested = true
                _state.update { if (it.meetingId == id) it.copy(active = false, paused = false) else it }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Aufnahmefehler (Testquelle)", e)
            error = e.message ?: "Unbekannter Fehler bei der Aufnahme."
        } finally {
            runCatching { writer?.close() }
        }
        writer?.let { samples = minOf(samples, it.samplesWritten) }
        finish(id, samples, error)
    }

    /** Öffnet das Mikrofon erneut (bis zu ~30 s, solange nicht beendet wird). */
    private fun reopenRecord(bufBytes: Int): AudioRecord? {
        repeat(30) {
            if (stopRequested) return null
            val r = createRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufBytes)
                ?: createRecord(MediaRecorder.AudioSource.MIC, bufBytes)
            if (r != null) {
                try {
                    r.startRecording()
                    if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) return r
                } catch (e: Exception) {
                    Log.w(TAG, "Neustart des Mikrofons fehlgeschlagen", e)
                }
                runCatching { r.release() }
            }
            try {
                Thread.sleep(1000)
            } catch (e: InterruptedException) {
                return null
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun createRecord(source: Int, bufBytes: Int): AudioRecord? = try {
        val r = AudioRecord(
            source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes,
        )
        if (r.state == AudioRecord.STATE_INITIALIZED) r.also { MicChoice.applyTo(appContext, it) } else {
            r.release(); null
        }
    } catch (e: Exception) {
        Log.w(TAG, "AudioRecord mit Quelle $source fehlgeschlagen", e)
        null
    }

    /** Nach dem Stopp verarbeiten: Einstellung „automatisch“ oder Sprachnotiz (immer sofort dokumentieren). */
    private fun processAfter(id: String): Boolean =
        !discardRequested && (AppSettings.state.value.autoProcess || MeetingRepository.get(id)?.isNote == true)

    /** Verwerfen läuft (keine Verarbeitung starten, auch nicht für Sprachnotizen). */
    @Volatile var discardRequested: Boolean = false

    /** Abschluss: Besprechung aktualisieren, ggf. verarbeiten, Dienst beenden. */
    private fun finish(id: String, samples: Long, error: String?) {
        val ctx = appContext
        val duration = samples / RATE.toFloat()
        // Live-Mitschrift: bei anschließender Verarbeitung weiterarbeiten, bis diese übernimmt
        runCatching {
            LiveTranscriber.recordingFinished(id, samples, continueAfter = samples > 0L && processAfter(id))
        }
        runCatching { de.protokollki.engine.LlmVorlauf.recordingFinished(id) }
        if (samples <= 0L) {
            markError(id, error ?: "Die Aufnahme ist leer.")
        } else {
            MeetingRepository.update(id) {
                it.copy(
                    status = MeetingStatus.RECORDED,
                    durationSec = duration,
                    error = error?.let { msg -> "Aufnahme vorzeitig beendet: $msg" },
                )
            }
            // Verarbeitung starten, solange unser Vordergrunddienst noch läuft
            // (erlaubt den Start eines weiteren Vordergrunddienstes auch aus dem Hintergrund).
            if (ctx != null && processAfter(id)) {
                try {
                    ProcessingService.process(ctx, id)
                } catch (e: Exception) {
                    Log.e(TAG, "Verarbeitung konnte nicht gestartet werden", e)
                }
            }
        }
        synchronized(this) {
            thread = null
            _state.update {
                if (it.meetingId == id) it.copy(active = false, paused = false) else it
            }
        }
        if (ctx != null) {
            runCatching { ctx.stopService(Intent(ctx, RecordingService::class.java)) }
        }
    }

    private fun markError(id: String, message: String) {
        MeetingRepository.update(id) { it.copy(status = MeetingStatus.ERROR, error = message) }
        val ctx = appContext ?: return
        runCatching { ctx.stopService(Intent(ctx, RecordingService::class.java)) }
    }
}
