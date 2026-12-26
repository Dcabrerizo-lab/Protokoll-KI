package de.protokollki.service

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import de.protokollki.MainActivity
import de.protokollki.ProtokollApp
import de.protokollki.R
import de.protokollki.audio.MappedPcm16Audio
import de.protokollki.engine.DiskSpace
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.data.ProtocolMode
import de.protokollki.data.Speaker
import de.protokollki.engine.LlmException
import de.protokollki.engine.LiveTranscriber
import de.protokollki.engine.LiveWords
import de.protokollki.engine.LocalLlm
import de.protokollki.engine.LocalLlmModel
import de.protokollki.engine.ModelManager
import de.protokollki.engine.ProtocolGenerator
import de.protokollki.engine.Transcriber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Verarbeitet Besprechungen im Hintergrund (auch bei ausgeschaltetem Bildschirm):
 * Sprechererkennung → Transkription → Protokoll → Aufgaben. Alles lokal.
 */
class ProcessingService : LifecycleService() {

    /** [versions] != null: nur weitere Fassungen erzeugen (siehe [VersionJobs]). */
    private data class Job(val meetingId: String, val summaryOnly: Boolean,
                           val versions: List<de.protokollki.engine.Versions.Request>? = null)

    private val queue = Channel<Job>(Channel.UNLIMITED)
    private val queued = mutableSetOf<String>()
    private val cancelled = AtomicBoolean(false)
    @Volatile private var timedOut = false
    @Volatile private var currentLlm: LocalLlm? = null
    /** Besprechung, deren weitere Fassungen gerade entstehen (für gezieltes Abbrechen). */
    @Volatile private var currentVersionsId: String? = null
    @Volatile private var workTitle: String? = null
    /** Besprechung, die gerade verarbeitet wird (für gezieltes Abbrechen). */
    @Volatile private var currentId: String? = null
    /** Wartende Besprechungen, die abgebrochen/gelöscht wurden: der Auftrag wird beim Drankommen übersprungen. */
    private val skipped: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var wakeLock: PowerManager.WakeLock? = null
    private var workerStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        try {
            startInForeground(tr("Protokoll KI arbeitet …"), 0f)
        } catch (e: Exception) {
            // z. B. Zeitlimit für Datendienste (Android 15) aufgebraucht: melden statt abstürzen
            android.util.Log.e(TAG, "startForeground fehlgeschlagen", e)
            intent?.getStringExtra(EXTRA_ID)?.let { id ->
                val msg = tr("Die Verarbeitung konnte nicht gestartet werden. Bitte die App öffnen und erneut versuchen.")
                when (intent?.action) {
                    // Fassungen: nur den Auftrag beenden, die fertige Besprechung bleibt unverändert
                    ACTION_VERSIONS -> VersionJobs.finished(id, VersionOutcome(0, 0, error = msg))
                    ACTION_CANCEL_VERSIONS -> {}
                    else -> runCatching { fail(id, msg) }
                }
            }
            if (!workerStarted) stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_CANCEL -> {
                val id = intent.getStringExtra(EXTRA_ID)
                val running = currentId
                if (ProcessingRules.cancelOnlyQueued(id, running)) {
                    // gemeint ist eine wartende Besprechung: die gerade laufende andere nicht abbrechen
                    skipped += id!!
                    MeetingRepository.update(id) {
                        if (it.status == MeetingStatus.QUEUED) it.copy(status = MeetingStatus.RECORDED, progress = 0f, progressText = "") else it
                    }
                } else {
                    cancelled.set(true)
                    currentLlm?.cancel()
                    de.protokollki.engine.LlmPrewarm.cancel()
                }
            }
            ACTION_PREWARM -> {
                synchronized(queued) {
                    if (PREWARM_ID in queued) return START_NOT_STICKY
                    queued += PREWARM_ID
                }
                queue.trySend(Job(PREWARM_ID, false))
            }
            ACTION_VERSIONS -> {
                val id = intent.getStringExtra(EXTRA_ID) ?: return START_NOT_STICKY
                val reqs = runCatching {
                    de.protokollki.engine.Versions.requestsFromJson(org.json.JSONArray(intent.getStringExtra(EXTRA_VERSIONS)),
                        MeetingRepository.get(id)?.lang?.code ?: "de")
                }.getOrDefault(emptyList())
                if (reqs.isEmpty()) VersionJobs.finished(id, VersionOutcome(0, 0))
                else {
                    VersionJobs.queued(id, reqs)    // schon eingereiht, wenn über VersionJobs.start gestartet
                    queue.trySend(Job(id, false, reqs))
                }
            }
            ACTION_CANCEL_VERSIONS -> {
                // Nur den laufenden Fassungs-Auftrag dieser Besprechung abbrechen, nicht die Verarbeitung
                val id = intent.getStringExtra(EXTRA_ID)
                if (id != null && id == currentVersionsId) currentLlm?.cancel()
            }
            ACTION_PROCESS, ACTION_REGENERATE -> {
                val id = intent.getStringExtra(EXTRA_ID) ?: return START_NOT_STICKY
                if (skipped.remove(id) && synchronized(queued) { id in queued }) {
                    // als wartend abgebrochen und gleich wieder gestartet: der alte Auftrag steht noch in der Schlange
                    MeetingRepository.update(id) {
                        it.copy(status = MeetingStatus.QUEUED, progress = 0f,
                            progressText = tr("Wartet auf Verarbeitung …"), error = null)
                    }
                    return START_NOT_STICKY
                }
                synchronized(queued) {
                    // Nach "Abbrechen" darf dieselbe Besprechung sofort neu eingereiht werden,
                    // auch wenn der abgebrochene Lauf noch ausläuft.
                    if (id in queued && !cancelled.get()) return START_NOT_STICKY
                    queued += id
                }
                MeetingRepository.update(id) {
                    it.copy(status = MeetingStatus.QUEUED, progress = 0f,
                        progressText = tr("Wartet auf Verarbeitung …"), error = null)
                }
                queue.trySend(Job(id, intent.action == ACTION_REGENERATE))
            }
        }
        if (!workerStarted) {
            workerStarted = true
            lifecycleScope.launch { worker() }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+: Datendienste dürfen höchstens 6 h pro Tag im Hintergrund laufen. Wird der Dienst
     * danach nicht binnen Sekunden beendet, beendet Android die App mit einem Absturz. Daher sofort
     * abbrechen und verständlich melden.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        android.util.Log.w(TAG, "Zeitlimit für Hintergrundverarbeitung erreicht")
        timedOut = true
        cancelled.set(true)
        currentLlm?.cancel()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private suspend fun worker() {
        acquireWakeLock()
        try {
            while (true) {
                val job = queue.tryReceive().getOrNull() ?: break
                if (timedOut) {
                    if (job.versions != null) {
                        VersionJobs.finished(job.meetingId, VersionOutcome(job.versions.size, 0, error = TIMEOUT_MESSAGE))
                        continue
                    }
                    runCatching { fail(job.meetingId, TIMEOUT_MESSAGE) }
                    synchronized(queued) { queued -= job.meetingId }
                    continue
                }
                cancelled.set(false)
                if (job.meetingId == PREWARM_ID) {
                    // Vorberechnung des Prompt-Anfangs: nie gleichzeitig mit einer Verarbeitung (RAM)
                    runCatching {
                        startInForeground(tr("Bereite Sprachmodell vor …"), 0f)
                        withContext(Dispatchers.Default) { de.protokollki.engine.LlmPrewarm.run(applicationContext) }
                    }
                    synchronized(queued) { queued -= job.meetingId }
                    continue
                }
                if (job.versions != null) {
                    try {
                        withContext(Dispatchers.Default) { runVersions(job.meetingId, job.versions) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        android.util.Log.e(TAG, "Weitere Fassungen abgebrochen", e)
                        VersionJobs.finished(job.meetingId, VersionOutcome(job.versions.size, 0,
                            error = e.message ?: e.javaClass.simpleName))
                    }
                    continue
                }
                if (skipped.remove(job.meetingId)) {
                    synchronized(queued) { queued -= job.meetingId }
                    continue
                }
                try {
                    currentId = job.meetingId
                    withContext(Dispatchers.Default) { run(job) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Darf den Dienst nie zum Absturz bringen (z. B. Speicher voll beim Speichern)
                    android.util.Log.e(TAG, "Verarbeitung abgebrochen", e)
                    runCatching { fail(job.meetingId, trf("Verarbeitung fehlgeschlagen: {0}", e.message ?: e.javaClass.simpleName)) }
                } finally {
                    currentId = null
                }
                synchronized(queued) { queued -= job.meetingId }
            }
        } finally {
            releaseWakeLock()
            workerStarted = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun run(job: Job) {
        val id = job.meetingId
        val meeting = MeetingRepository.get(id) ?: return
        val set = ModelManager.state.value.set
        if (!ModelManager.isInstalled(set)) {
            fail(id, tr("Die KI-Modelle sind noch nicht heruntergeladen. Bitte in den Einstellungen herunterladen."))
            return
        }
        // Der Hausserver wertet immer die ganze Aufnahme neu aus: Handänderungen beim Neuerstellen
        // gingen dabei verloren, daher dann auf dem Handy rechnen.
        val keepLocal = job.summaryOnly && (meeting.hasTranscriptEdits || meeting.hasProtocolEdits)
        // Sprachnotiz: immer auf dem Handy (kurz, ein Sprecher, sofort fertig)
        if (!keepLocal && !meeting.isNote && tryHouseServer(id, meeting)) return
        val tRun = System.currentTimeMillis()
        try {
            val retranscribe = !job.summaryOnly || meeting.segments.isEmpty()
            if (retranscribe) {
                transcribe(id, meeting.expectedSpeakers, set)
            }
            if (cancelled.get()) { abort(id); return }
            summarize(id, set, keepEdits = !retranscribe)
            if (cancelled.get()) { abort(id); return }
            // Schwärzen beim Speichern und Belege je Satz im selben Speichervorgang wie „fertig“
            val done = MeetingRepository.update(id) {
                AfterProcessing.transform(this, it.copy(status = MeetingStatus.DONE, progress = 1f, progressText = ""))
            }
            AfterProcessing.afterSave(this, id)
            AutoResume.finished(this, id)
            if (done != null) notifyDone(done.id, done.title)
            if (meeting.isNote) {
                // Messwert „Zeit bis fertig“ für Sprachnotizen (nur Zahlen, siehe Timing)
                de.protokollki.engine.Timing.since("notiz_fertig", tRun, "Audio ${(done?.durationSec ?: 0f).toInt()} s")
            } else enqueueAutoVersions(id)
        } catch (e: LlmException) {
            if (cancelled.get()) abort(id) else fail(id, e.message ?: tr("Fehler im Sprachmodell"))
        } catch (e: OutOfMemoryError) {
            System.gc()
            fail(id, tr("Zu wenig Arbeitsspeicher. Bitte andere Apps schließen oder ein kleineres Modellpaket wählen."))
        } catch (e: Throwable) {
            fail(id, if (DiskSpace.isDiskFull(e)) DiskSpace.FULL_MESSAGE
                else trf("Verarbeitung fehlgeschlagen: {0}", e.message ?: e.javaClass.simpleName))
        }
    }

    /**
     * Optional: Auswertung auf dem gekoppelten Hausserver (große Modelle, Daten bleiben im Haus).
     * true = erledigt (fertig oder abgebrochen). false = Handy rechnet selbst (kein Server, nicht
     * erreichbar oder Fehler).
     */
    private fun tryHouseServer(id: String, meeting: de.protokollki.data.Meeting): Boolean {
        val audio = java.io.File(meeting.audioFile)
        if (meeting.audioDeleted || !audio.exists() || audio.length() <= 44) return false
        if (!de.protokollki.transfer.HouseServer.isReady(this)) return false
        return try {
            val done = de.protokollki.transfer.HouseServer.process(this, meeting) { f, text, writing ->
                progress(id, if (writing) MeetingStatus.SUMMARIZING else MeetingStatus.TRANSCRIBING, f, text)
                !cancelled.get()
            }
            val saved = AfterProcessing.finish(this, id) ?: done
            notifyDone(saved.id, saved.title)
            enqueueAutoVersions(id)     // was der Hausserver nicht mitgeliefert hat, entsteht am Handy
            true
        } catch (e: Throwable) {
            if (cancelled.get()) { abort(id); return true }
            android.util.Log.w(TAG, "Hausserver nicht nutzbar, werte auf dem Handy aus: ${e.message}")
            progress(id, MeetingStatus.TRANSCRIBING, 0f, "Hausserver nicht verfügbar, werte auf dem Handy aus …")
            false
        }
    }

    private fun transcribe(id: String, expectedSpeakers: Int, set: de.protokollki.engine.ModelSet) {
        progress(id, MeetingStatus.TRANSCRIBING, 0f, tr("Lade Aufnahme …"))
        val meeting = MeetingRepository.get(id) ?: return
        // Nicht die ganze Aufnahme in den Speicher laden (3 h wären 690 MB als FloatArray),
        // sondern abschnittsweise direkt aus der Datei lesen.
        val scratch = File(cacheDir, "audio")
        scratch.listFiles()?.forEach { it.delete() }   // Reste eines abgebrochenen Laufs
        val samples = try {
            MappedPcm16Audio.open(meeting.audioFile, scratch)
        } catch (e: java.io.IOException) {
            if (DiskSpace.isDiskFull(e)) throw IllegalStateException(DiskSpace.FULL_MESSAGE)
            throw IllegalStateException(trf("Die Aufnahme konnte nicht gelesen werden ({0}).", e.message))
        }
        samples.use { transcribeAudio(id, it, expectedSpeakers, set) }
    }

    private fun transcribeAudio(
        id: String,
        samples: MappedPcm16Audio,
        expectedSpeakers: Int,
        set: de.protokollki.engine.ModelSet,
    ) {
        if (samples.size < 16000) throw IllegalStateException(tr("Die Aufnahme ist zu kurz.") + " " + tr("Bitte mindestens einige Sekunden aufnehmen."))
        val participants = MeetingRepository.get(id)?.participants.orEmpty()
        val language = MeetingRepository.get(id)?.language ?: "de"
        // Türkisch, Arabisch: Spracherkennung nur mit dem Sprachpaket (Whisper)
        if (de.protokollki.engine.Lang.needsPack(language) && !ModelManager.isFachInstalled()) {
            throw IllegalStateException(trf("Für {0} wird das Sprachpaket benötigt. Bitte unter Einstellungen > Sprache laden.",
                tr(de.protokollki.engine.Lang.of(language).german)))
        }
        val duration = samples.size / 16000f
        MeetingRepository.update(id) { it.copy(durationSec = duration) }

        val vocab = (participantTerms(participants) + de.protokollki.engine.Vocabulary.terms()).distinct()
        val domain = de.protokollki.engine.Vocabulary.domainTerms()
        // Fachbegriffe genauer (Zusatzpaket): Vorlauf auf der Live-Mitschrift parallel zur Sprechererkennung
        // Gelernte Namen (NameSources) zusätzlich als Kandidaten mit akustischer Gegenprobe
        val learnedNames = NameSources.learned(id)
        val fachDomain = domain + learnedNames.filter { it.length >= 5 && it !in domain }
        val fach = runCatching { startFach(id, samples, vocab, fachDomain, set, language) }
            .onFailure { android.util.Log.w(TAG, "Fachbegriff-Nachprüfung nicht gestartet: $it") }.getOrNull()
        try {
            transcribeWith(id, samples, expectedSpeakers, set, participants, duration, vocab, domain, fach, language)
        } finally {
            fach?.close()   // Whisper vor dem Sprachmodell freigeben
        }
    }

    /**
     * Zusatzpaket „Fachbegriffe genauer“ ([ModelManager.fachAktiv]): Prüfer anlegen und, wenn die Live-Mitschrift
     * schon Wörter hat und genug Arbeitsspeicher frei ist, den Vorlauf starten. null, wenn nicht aktiv.
     */
    private fun startFach(
        id: String,
        samples: MappedPcm16Audio,
        vocab: List<String>,
        domain: List<String>,
        set: de.protokollki.engine.ModelSet,
        language: String,
    ): de.protokollki.engine.FachNachpruefung? {
        // Nur deutsche Besprechungen (bei „automatisch“ entscheidet sich das erst nach der Erkennung)
        if (language != de.protokollki.engine.Lang.DE.code && language != de.protokollki.engine.Lang.AUTO) return null
        if (domain.isEmpty() || !ModelManager.fachAktiv(set)) return null
        val audioFile = MeetingRepository.get(id)?.audioFile.orEmpty()
        val live = if (audioFile.isEmpty()) null
        else LiveWords.load(audioFile, LiveWords.PARAKEET_MODEL)?.windows?.sortedBy { it.start }?.flatMap { it.words }
        val am = getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        // Vorlauf nur mit reichlich freiem Speicher (Sprechererkennung und Live-Mitschrift laufen gleichzeitig)
        val parallel = !live.isNullOrEmpty() && !mi.lowMemory && mi.availMem > FACH_PARALLEL_FREE
        val cores = Runtime.getRuntime().availableProcessors()
        val threads = if (parallel) 2 else minOf(4, maxOf(1, cores - 2))
        val gain = de.protokollki.engine.AudioLevel.gain(samples)
        val f = de.protokollki.engine.FachNachpruefung(domain, vocab, samples, gain, frei = {
            // Sätze mit englischen Ausrutschern von Parakeet einmal frei auf Deutsch neu erkennen (wie am PC)
            de.protokollki.engine.FreiWhisper(de.protokollki.engine.ModelCatalog.FACH_PREFIX, threads)
        }) {
            de.protokollki.engine.OrtWhisper(ModelManager.modelsDir, de.protokollki.engine.ModelCatalog.FACH_PREFIX, threads)
        }
        if (parallel) f.vorlauf(live!!)
        de.protokollki.engine.Timing.report("fach_start",
            if (parallel) "Vorlauf mit ${live!!.size} Live-Wörtern, $threads Threads" else "ohne Vorlauf, $threads Threads")
        return f
    }

    /**
     * Sprachverbesserung bei Lärm ([de.protokollki.engine.SpeechEnhancer]): schätzt den Störabstand und
     * entrauscht nur darunter in eine temporäre Datei (wird mit [MappedPcm16Audio.close] gelöscht). null, wenn
     * nicht nötig, das Modell fehlt oder etwas schiefgeht (dann wie bisher auf dem Original).
     */
    private fun enhanceIfNoisy(id: String, samples: MappedPcm16Audio): MappedPcm16Audio? {
        val enh = de.protokollki.engine.SpeechEnhancer
        val t0 = System.currentTimeMillis()
        val noise = runCatching { enh.measure(samples) }.getOrDefault(de.protokollki.engine.SpeechEnhancer.Noise(99f, 0f))
        val text = noise.toString()
        if (!enh.needed(noise) || !enh.available()) {
            de.protokollki.engine.Timing.report("entrauschen", "$text, nicht nötig" + if (enh.needed(noise)) " (Modell fehlt)" else "")
            return null
        }
        progress(id, MeetingStatus.TRANSCRIBING, 0.2f, tr("Verbessere Sprache bei Lärm …"))
        val out = File(File(cacheDir, "audio").apply { mkdirs() }, "entrauscht-$id.wav")
        return runCatching {
            // Ein Thread: das Modell rechnet Rahmen für Rahmen, mehr Threads machten es langsamer (Messung 03.12.)
            val ok = enh.enhanceToFile(samples, out, threads = 1) { f ->
                progress(id, MeetingStatus.TRANSCRIBING, 0.2f, trf("Verbessere Sprache bei Lärm … {0} %", (100 * f).toInt()))
                !cancelled.get()
            }
            if (!ok) null else MappedPcm16Audio.openOwned(out)
        }.onFailure {
            android.util.Log.w(TAG, "Entrauschen übersprungen: $it")
            out.delete()
        }.getOrNull().also {
            de.protokollki.engine.Timing.since("entrauschen", t0, text + if (it == null) ", übersprungen" else ", entrauscht")
        }
    }

    private fun transcribeWith(
        id: String,
        samples: MappedPcm16Audio,
        expectedSpeakers: Int,
        set: de.protokollki.engine.ModelSet,
        participants: List<String>,
        duration: Float,
        vocab: List<String>,
        domain: List<String>,
        fach: de.protokollki.engine.FachNachpruefung?,
        language: String,
    ) {
        val diarizer = Transcriber(set, if (language == de.protokollki.engine.Lang.AUTO) "" else de.protokollki.engine.Lang.of(language).code)
            .also { it.expectedSpeakers = expectedSpeakers }
        val note = MeetingRepository.get(id)?.isNote == true
        var t0 = System.currentTimeMillis()
        val chunks: List<Transcriber.Turn>
        val speakers: List<Speaker>
        if (note) {
            // Sprachnotiz: ein Sprecher, keine Sprechererkennung und keine Stimmprofile (spart die meiste Zeit)
            chunks = diarizer.planChunks(emptyList(), samples)
            speakers = listOf(Speaker(0, de.protokollki.data.Signer.ownName.value.trim().ifEmpty { "Person 1" }))
        } else {
            progress(id, MeetingStatus.TRANSCRIBING, 0.01f, tr("Erkenne Sprecher …"))
            // Teilnehmerliste als Obergrenze: mehr Stimmen als Teilnehmende sind meist im Lärm/Hall getrennte Stimmen
            val nList = participants.count { it.isNotBlank() }
            // Zwischenstand eines abgebrochenen Laufs (V1): gleiche Aufnahme und Einstellungen → Sprecher nicht neu erkennen
            val audioPath = MeetingRepository.get(id)?.audioFile.orEmpty()
            val ckKey = de.protokollki.engine.ResumeCheckpoint.key(audioPath, expectedSpeakers, nList, set.id, language)
            val resumed = if (audioPath.isEmpty()) null else de.protokollki.engine.ResumeCheckpoint.loadTurns(audioPath, ckKey)
            var turns: List<Transcriber.Turn>
            if (resumed != null) {
                turns = resumed
                de.protokollki.engine.Timing.report("fortgesetzt", "Sprechererkennung übernommen, ${resumed.size} Abschnitte")
            } else {
                turns = diarizer.diarize(samples, expectedSpeakers) { f ->
                    progress(id, MeetingStatus.TRANSCRIBING, 0.2f * f, tr("Erkenne Sprecher …"))
                    !cancelled.get()
                }
                if (expectedSpeakers <= 0 && nList >= 2 && turns.map { it.speaker }.toSet().size > nList && !cancelled.get()) {
                    turns = diarizer.diarize(samples, nList) { f ->
                        progress(id, MeetingStatus.TRANSCRIBING, 0.2f * f, tr("Erkenne Sprecher …"))
                        !cancelled.get()
                    }
                }
                if (cancelled.get()) return
                if (audioPath.isNotEmpty()) de.protokollki.engine.ResumeCheckpoint.saveTurns(audioPath, ckKey, turns)
            }
            if (cancelled.get()) return
            de.protokollki.engine.Timing.since("sprecher", t0, trf("Audio {0} s", duration.toInt()))
            // Hall: aufgeteilte Stimmen zusammenlegen (SpeakerMerge)
            chunks = diarizer.consolidate(samples, diarizer.planChunks(turns, samples), expectedSpeakers)
            if (diarizer.lastMerge.isNotEmpty()) de.protokollki.engine.Timing.report("sprecher_zusammen", diarizer.lastMerge)
            val speakerCount = (chunks.maxOfOrNull { it.speaker } ?: 0) + 1
            // Bekannte Stimmen erkennen (Stimmprofile)
            progress(id, MeetingStatus.TRANSCRIBING, 0.2f, tr("Erkenne bekannte Stimmen …"))
            val known = runCatching {
                de.protokollki.engine.VoiceProfiles.identify(applicationContext, id, samples, chunks)
            }.getOrDefault(emptyMap())
            speakers = (0 until speakerCount).map {
                val p = known[it]
                if (p != null) Speaker(it, p.name, p.id) else Speaker(it, "Person ${it + 1}")
            }
        }
        MeetingRepository.update(id) { it.copy(speakers = speakers, segments = emptyList()) }

        // „Automatisch“ mit Sprachpaket: Sprache je Sprecher bestimmen (auch Sprachen, die nur das Sprachpaket
        // kennt, und Sprachwechsel innerhalb der Besprechung, [de.protokollki.engine.LanguageMix])
        var spoken = language
        var chunkLangs: List<String>? = null
        MeetingRepository.update(id) { it.copy(spokenLanguages = emptyList()) }
        if (language == de.protokollki.engine.Lang.AUTO && ModelManager.isFachInstalled()) {
            progress(id, MeetingStatus.TRANSCRIBING, 0.2f, tr("Erkenne Sprache …"))
            val t1 = System.currentTimeMillis()
            val mixTurns = chunks.map { de.protokollki.engine.LanguageMix.Turn(it.start, it.end, it.speaker) }
            val plan = runCatching {
                de.protokollki.engine.LanguageIdSession(de.protokollki.engine.ModelCatalog.FACH_PREFIX, 2).use { lid ->
                    val gain = de.protokollki.engine.AudioLevel.gain(samples)
                    val found = de.protokollki.engine.LanguageMix.samples(mixTurns)
                        .mapValues { (_, groups) -> groups.map { lid.identify(samples, gain, it) } }
                    val p = de.protokollki.engine.LanguageMix.plan(mixTurns, found)
                    val perChunk = de.protokollki.engine.LanguageMix.needsCheck(mixTurns, p)
                        .associateWith { i -> lid.identify(samples, gain, listOf(chunks[i].start to chunks[i].end)) }
                    chunkLangs = de.protokollki.engine.LanguageMix.chunkLanguages(mixTurns, p) { perChunk[it] }
                    p
                }
            }.onFailure { android.util.Log.w(TAG, "Spracherkennung übersprungen: $it") }.getOrNull()
            de.protokollki.engine.Timing.since("sprache", t1, plan?.languages?.joinToString(",")?.ifEmpty { null } ?: "-")
            val d = plan?.dominant
            if (plan != null && d != null) {
                spoken = d
                val all = if (plan.mixed) plan.languages else emptyList()
                MeetingRepository.update(id) { it.copy(language = d, spokenLanguages = all) }
            }
        }
        // Sprachwechsel mit Sprachen des Sprachpakets: Abschnitte je Sprache getrennt erkennen
        val mixed = chunkLangs?.takeIf { cl -> cl.distinct().size > 1 && cl.any { de.protokollki.engine.Lang.needsPack(it) } }
        val asrSet = if (de.protokollki.engine.Lang.needsPack(spoken))
            set.copy(whisperPrefix = de.protokollki.engine.ModelCatalog.FACH_PREFIX) else set
        val transcriber = Transcriber(asrSet, if (spoken == de.protokollki.engine.Lang.AUTO) "" else de.protokollki.engine.Lang.of(spoken).code)
            .also { it.expectedSpeakers = expectedSpeakers }
        // Branchenwortschatz und Fachkorrektur sind deutsch: bei anderen Sprachen aus
        val domainDe = if (mixed == null) domain else emptyList()
        val learnedNames = NameSources.learned(id)
        transcriber.names = vocab + learnedNames
        // Live-Mitschrift übernehmen: sie hat während der Aufnahme (und der Sprechererkennung) schon
        // Fenster erkannt; passende Fenster werden übernommen, der Rest wie bisher erkannt.
        val audioFile = MeetingRepository.get(id)?.audioFile.orEmpty()
        var saver: de.protokollki.engine.ResumeCheckpoint.WindowSaver? = null
        if (mixed == null && asrSet.whisperPrefix == "parakeet" && audioFile.isNotEmpty()) {
            progress(id, MeetingStatus.TRANSCRIBING, 0.2f, tr("Übernehme Live-Mitschrift …"))
            LiveTranscriber.takeover(id)
            val liveData = LiveWords.load(audioFile, LiveWords.PARAKEET_MODEL)
            transcriber.live = liveData?.let { LiveWords.Lookup(it) }
            // Zwischenstand (V1): neu erkannte Fenster laufend sichern, ein abgebrochener Lauf übernimmt sie
            saver = de.protokollki.engine.ResumeCheckpoint.WindowSaver(audioFile, liveData?.windows.orEmpty())
                .also { sv -> transcriber.onFreshWindow = { w -> sv.add(w) } }
        }
        // Lärm: Spracherkennung auf entrauschter Fassung (nur bei Bedarf, Sprechererkennung bleibt beim Original)
        val enhanced = enhanceIfNoisy(id, samples)
        if (cancelled.get()) { enhanced?.close(); return }
        t0 = System.currentTimeMillis()
        val onPart = { f: Float, partial: List<de.protokollki.data.Segment> ->
            MeetingRepository.update(id, persist = false) {
                it.copy(
                    status = MeetingStatus.TRANSCRIBING,
                    progress = 0.2f + 0.8f * f,
                    progressText = trf("Transkribiere … {0} %", (100f * f).toInt()),
                    segments = partial.toList(),
                )
            }
            !cancelled.get()
        }
        val audio = enhanced ?: samples
        val raw = try {
            if (mixed != null) transcribeMixed(audio, chunks, mixed, set, vocab, expectedSpeakers, onPart)
            else transcriber.transcribe(audio, chunks) { done, total, partial -> onPart(done.toFloat() / total, partial) }
        } finally {
            enhanced?.close()
            // Abbruch oder Fehler: Stand sichern, „Erneut versuchen“ setzt dort fort (bei Erfolg gleich gelöscht)
            saver?.let { sv -> runCatching { sv.flush() } }
        }
        if (cancelled.get()) return
        de.protokollki.engine.Timing.since("text", t0, trf("{0} Beiträge", raw.size))
        if (transcriber.live != null) LiveTranscriber.lastReuse = transcriber.liveReused to transcriber.windowCount
        // Erledigt: Zwischenergebnisse der Live-Mitschrift werden nicht mehr gebraucht
        if (audioFile.isNotEmpty()) runCatching {
            LiveWords.delete(audioFile)
            de.protokollki.engine.ResumeCheckpoint.delete(audioFile)
        }
        // Sprache bestimmen, wenn „automatisch“ gewählt ist (aus dem erkannten Text, sonst Deutsch)
        val lang = if (spoken == de.protokollki.engine.Lang.AUTO) {
            (de.protokollki.engine.LanguageDetect.detect(raw.take(60).joinToString(" ") { it.text }) ?: de.protokollki.engine.Lang.DE)
                .also { l -> MeetingRepository.update(id) { it.copy(language = l.code) } }
        } else de.protokollki.engine.Lang.of(spoken)
        // Protokollsprache fremdsprachiger Besprechungen: Deutsch oder Originalsprache (Einstellungen > Sprache)
        val protocolLang = de.protokollki.engine.ProtocolLanguage.decide(lang, AppSettings.state.value.protocolOriginal)
        MeetingRepository.update(id) { it.copy(protocolLanguage = protocolLang) }
        val domain = if (lang == de.protokollki.engine.Lang.DE) domainDe else emptyList()
        val fixes = de.protokollki.engine.Vocabulary.fixes()
        val snapped = correctTranscript(de.protokollki.engine.Vocabulary.applyFixes(raw, fixes), lang, vocab, domain)
        // Fachbegriffe genauer: unsichere Stellen akustisch nachprüfen (Fehler: Text bleibt wie korrigiert)
        val checkedSegs = if (fach == null || lang != de.protokollki.engine.Lang.DE || mixed != null || transcriber.lastWords.isEmpty()) snapped else runCatching {
            progress(id, MeetingStatus.TRANSCRIBING, 0.99f, "Prüfe Fachbegriffe …")
            val r = fach.anwenden(transcriber.lastWords, snapped) { done, total ->
                if (total > 0 && done % 5 == 0) progress(id, MeetingStatus.TRANSCRIBING, 0.99f,
                    "Prüfe Fachbegriffe … ${100 * done / total} %")
                !cancelled.get()
            }
            de.protokollki.engine.Timing.report("fach_vorlauf",
                "${fach.vorlaufSaetze} Sätze in ${"%.1f".format(java.util.Locale.ROOT, fach.vorlaufSekunden)} s")
            de.protokollki.engine.Timing.report("fach_nachpruefung", r.bericht())
            r.segments
        }.onFailure {
            android.util.Log.w(TAG, "Fachbegriff-Nachprüfung übersprungen: $it")
            de.protokollki.engine.Timing.report("fach_nachpruefung", "übersprungen: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(snapped)
        if (fach != null && lang == de.protokollki.engine.Lang.DE && mixed == null && transcriber.lastWords.isEmpty())
            de.protokollki.engine.Timing.report("fach_nachpruefung", "übersprungen: keine Wortzeiten")
        if (cancelled.get()) return
        // Namen einheitlich schreiben, auch ohne Teilnehmerliste (NameCanon)
        // die Fach-Prüfung arbeitet mit den Wörtern der Erkennung: gemerkte Hörfehler danach erneut
        val segments = unifyNames(de.protokollki.engine.Vocabulary.applyFixes(checkedSegs, fixes), lang, mixed != null,
            participants, vocab, learnedNames)
        val named = nameSpeakers(segments, speakers, participants, lang, note)
        MeetingRepository.update(id) {
            it.copy(segments = segments, speakers = named)
        }
        // Messung: Live-Sprecher (während der Aufnahme) gegen dieses Endergebnis, nur Zahlen ins Protokoll
        LiveTranscriber.speakersFor(id)?.let { sp ->
            runCatching {
                val names = named.associate { it.id to it.name }
                val a = sp.agreement(segments.map { Triple(it.start, it.end, names[it.speakerId] ?: "Person ${it.speakerId + 1}") })
                de.protokollki.engine.Timing.report("live_sprecher_vergleich", "gleich %.1f %%, zugeordnet %.1f %%, Abdeckung %.1f %%"
                    .format(java.util.Locale.ROOT, 100 * a.exact, 100 * a.mapped, 100 * a.coverage))
            }
        }
        if (segments.isEmpty()) throw IllegalStateException(tr("In der Aufnahme wurde keine Sprache erkannt.") + " " + tr("Bitte prüfen, ob das Mikrofon frei war, und näher am Handy sprechen."))
        autoTemplate(id, segments)
    }

    /**
     * Sprachwechsel: Abschnitte der Grundausstattung (sie wechselt die Sprache selbst) gemeinsam, die übrigen je
     * Sprache mit dem Sprachpaket; Ergebnis zeitlich sortiert. [onPart]: Anteil 0–1 und Zwischenstand, false = Abbruch.
     */
    private fun transcribeMixed(
        samples: MappedPcm16Audio,
        chunks: List<Transcriber.Turn>,
        chunkLangs: List<String>,
        set: de.protokollki.engine.ModelSet,
        vocab: List<String>,
        expectedSpeakers: Int,
        onPart: (Float, List<de.protokollki.data.Segment>) -> Boolean,
    ): List<de.protokollki.data.Segment> {
        // "" = Grundausstattung
        val groups = chunks.indices.groupBy { i -> if (de.protokollki.engine.Lang.needsPack(chunkLangs[i])) chunkLangs[i] else "" }
            .entries.sortedBy { it.key }
        val out = mutableListOf<de.protokollki.data.Segment>()
        var before = 0
        for ((lang, idx) in groups) {
            val sub = idx.map { chunks[it] }
            val t = if (lang.isEmpty()) Transcriber(set, "mix")
            else Transcriber(set.copy(whisperPrefix = de.protokollki.engine.ModelCatalog.FACH_PREFIX), lang)
            t.expectedSpeakers = expectedSpeakers
            t.names = vocab
            val done0 = out.toList()
            var go = true
            val part = t.transcribe(samples, sub) { done, total, partial ->
                go = onPart((before + sub.size * done.toFloat() / total) / chunks.size, (done0 + partial).sortedBy { it.start })
                go
            }
            out += part
            before += sub.size
            if (!go || cancelled.get()) break
        }
        return out.sortedBy { it.start }
    }

    /**
     * Automatische Vorlagenwahl (Einstellungen, abschaltbar): nur, wenn für diese Besprechung keine Vorlage
     * ausdrücklich gewählt wurde, und nur bei klarer Evidenz im Transkript ([AutoTemplate]).
     */
    private fun autoTemplate(id: String, segments: List<de.protokollki.data.Segment>) {
        val m = MeetingRepository.get(id) ?: return
        val c = autoTemplateChoice(m, segments) ?: return
        android.util.Log.i(TAG, "Vorlage automatisch gewählt: ${c.label}")
        MeetingRepository.update(id) {
            it.copy(template = c.builtin, customTemplateId = c.customId, templateAuto = true)
        }
    }


    /** [keepEdits]: von Hand geänderte Protokollteile bleiben (nur bei „Neu erstellen“, Belege passen dann noch). */
    private fun summarize(id: String, set: de.protokollki.engine.ModelSet, keepEdits: Boolean = false) {
        // Text gerade angehängter Fotos soll mit ins Protokoll: laufende Texterkennung kurz abwarten
        de.protokollki.data.MeetingNotes.awaitRecognition()
        val meeting = MeetingRepository.get(id) ?: return
        if (meeting.segments.isEmpty()) return
        progress(id, MeetingStatus.SUMMARIZING, 0f, tr("Lade Sprachmodell …"))
        de.protokollki.engine.AskEngine.releaseNow()   // nie zwei Sprachmodelle gleichzeitig im RAM
        // Vorlauf aus der Aufnahme: beenden (gibt sein Sprachmodell frei) und den eingelesenen Prompt übernehmen
        val draft = de.protokollki.engine.LlmVorlauf.finish(id, applicationContext)
        val tSum = System.currentTimeMillis()
        val llm = LocalLlm(applicationContext, set)
        currentLlm = llm
        try {
            val lang = meeting.lang
            val openTasks = openTasksFor(meeting)
            // Fertige Abschnitte schon während des Schreibens zeigen (nur Anzeige, gespeichert wird das Ergebnis)
            loadWriteRate()
            val rawResult = generateProtocol(LocalLlmModel(llm, draft), set, meeting, openTasks, object : ProtocolGenerator.Progress {
                @Volatile var etaText = ""
                override fun update(fraction: Float, text: String): Boolean {
                    val shown = de.protokollki.i18n.Texts.progress(de.protokollki.i18n.Tr.ui, text)
                    progress(id, MeetingStatus.SUMMARIZING, fraction, if (etaText.isEmpty()) shown else "$shown · $etaText")
                    return !cancelled.get()
                }
                // Restzeit beim Schreiben (P2026-12-63): „noch etwa 3 Min.“, „gleich fertig“
                override fun eta(s: de.protokollki.engine.LlmEta.State?) {
                    etaText = s?.let { de.protokollki.engine.LlmEta.label(it) }?.let { (key, n) ->
                        if (n == null) tr(key) else trf(key, n)
                    }.orEmpty()
                }
                override fun preview(p: de.protokollki.engine.ProtocolPreview) = de.protokollki.engine.ProtocolPreviews.set(id, p)
            })
            saveWriteRate()
            de.protokollki.engine.Timing.since("protokoll", tSum, trf("{0} Aufgaben", rawResult.tasks.size))
            // Namen im Protokoll gegen das Transkript prüfen (verschrieben oder erfunden, NameCanon)
            val result = if (lang != de.protokollki.engine.Lang.DE) rawResult else runCatching {
                val f = de.protokollki.engine.NameCanon.fixProtocol(rawResult.summary, rawResult.tasks,
                    meeting.segments.map { it.text }, meeting.participants, meeting.speakers.map { it.name },
                    rawResult.sensitiveTerms)
                if (f.changed > 0) de.protokollki.engine.Timing.report("namen_protokoll", "${f.changed} korrigiert")
                rawResult.copy(summary = f.summary, tasks = f.tasks, sensitiveTerms = f.sensitive)
            }.getOrDefault(rawResult).let { r ->
                // nächster Termin aus dem Gespräch, falls im Protokoll vergessen (NextMeeting)
                if (lang != de.protokollki.engine.Lang.DE || meeting.isNote) r
                else r.copy(summary = de.protokollki.engine.NextMeeting.complete(r.summary, meeting.segments.map { it.text }))
            }
            // Erledigte Aufgaben in den Ursprungs-Besprechungen abhaken
            val dateText = java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.GERMAN)
                .format(java.util.Date(meeting.createdAt))
            val doneIds = result.completed.map { it.taskId }.toSet()
            result.completed.forEach {
                val note = if (lang == de.protokollki.engine.Lang.EN) "Done according to meeting “${meeting.title}” on $dateText"
                else "Erledigt laut Besprechung „${meeting.title}“ vom $dateText"
                if (!de.protokollki.data.DecisionTracker.markDone(it.meetingId, it.taskId, note)) {
                    de.protokollki.data.TaskTracker.setDone(it.meetingId, it.taskId, true, note)
                }
            }
            val followUps = openTasks.map {
                de.protokollki.data.FollowUp(it.taskId, it.meetingId, it.text, it.owner,
                    done = it.taskId in doneIds, ref = result.completedRefs[it.taskId] ?: -1)
            }
            MeetingRepository.update(id) {
                // Erledigt-Häkchen bei gleichem Aufgabentext beibehalten
                val doneTexts = it.tasks.filter { t -> t.done }.map { t -> t.text }.toSet()
                val newSummary = if (meeting.mode == ProtocolMode.ERGEBNIS) result.summary else it.summary
                // Sprachnotiz: Aufgaben fest nachbereinigen (NoteDoc.cleanTasks, wortgleich mit dem PC)
                // und Aufgaben, die ausdrücklich im Diktat stehen („Bitte … anrufen“, „… muss … werden“), fest übernehmen
                val rawTasks = if (meeting.isNote) de.protokollki.engine.NoteDoc.cleanTasks(de.protokollki.engine.NoteDoc.withDictated(
                    result.tasks, de.protokollki.engine.NoteDoc.dictatedTasks(meeting.segments.map { s -> s.text },
                        java.time.Instant.ofEpochMilli(meeting.createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate())))
                else result.tasks
                val newTasks = rawTasks.map { t -> if (t.text in doneTexts) t.copy(done = true) else t }
                val (sum, tasks) = if (keepEdits) de.protokollki.data.ManualEdit.keepEdited(it, newSummary, newTasks)
                else newSummary to newTasks
                it.copy(
                    summary = sum,
                    tasks = tasks,
                    followUps = followUps,
                    sensitiveTerms = (it.sensitiveTerms + result.sensitiveTerms)
                        .distinctBy { t -> t.lowercase() },
                )
            }
        } finally {
            currentLlm = null
            llm.close()
            de.protokollki.engine.LlmVorlauf.discard(id, applicationContext)
            de.protokollki.engine.ProtocolPreviews.clear(id)
        }
    }

    // ---------------------------------------------------------------- Weitere Fassungen

    /** Standard-Fassungen aus den Einstellungen (Standard: keine) und Kurzfassungen für Gäste nach einer fertigen Verarbeitung einreihen. */
    private fun enqueueAutoVersions(id: String) {
        runCatching {
            val m = MeetingRepository.get(id) ?: return
            if (m.mode != ProtocolMode.ERGEBNIS || m.summary.isEmpty) return
            // Kurzfassung für Gäste: automatisch nur mit Standard/Premium/Ultra, mit „kompakt“ nur auf Knopfdruck
            val auto = AppSettings.state.value.guestSummary &&
                de.protokollki.engine.GuestSummary.autoAllowed(ModelManager.state.value.set.id)
            val guests = if (auto) de.protokollki.ui.screens.VersionsLogic.guestRequests(m) else emptyList()
            val reqs = de.protokollki.ui.screens.VersionsLogic.missing(m,
                de.protokollki.data.VersionDefaults.requests(applicationContext) + guests)
            if (reqs.isNotEmpty() && VersionJobs.queued(id, reqs)) queue.trySend(Job(id, false, reqs))
        }.onFailure { android.util.Log.w(TAG, "Standard-Fassungen nicht eingereiht: $it") }
    }

    /**
     * Weitere Fassungen am Handy (siehe [de.protokollki.engine.Versions.generateAll]). Läuft im selben
     * Arbeitsfaden wie die Verarbeitung, also nie parallel dazu; das Sprachmodell der Fragen-Funktion wird
     * vorher freigegeben. Die Besprechung selbst bleibt fertig (kein Statuswechsel).
     */
    private fun runVersions(id: String, reqs: List<de.protokollki.engine.Versions.Request>) {
        val m = MeetingRepository.get(id)
        if (m == null || VersionJobs.isCancelled(id)) {
            VersionJobs.finished(id, VersionOutcome(reqs.size, 0, cancelled = m != null))
            return
        }
        val needsModel = reqs.any { de.protokollki.ui.screens.VersionsLogic.needsModel(it.kind) }
        val test = VersionJobs.testModel
        val set = ModelManager.state.value.set
        if (needsModel && test == null && !ModelManager.isInstalled(set)) {
            VersionJobs.finished(id, VersionOutcome(reqs.size, 0,
                error = tr("Die KI-Modelle sind noch nicht heruntergeladen. Bitte in den Einstellungen herunterladen.")))
            return
        }
        currentVersionsId = id
        workTitle = tr("Weitere Fassung wird erstellt")
        var llm: LocalLlm? = null
        val stopped = { cancelled.get() || VersionJobs.isCancelled(id) }
        val tVersions = System.currentTimeMillis()
        try {
            VersionJobs.progress(id, 0f, 1)
            val model: de.protokollki.engine.TextModel = when {
                !needsModel -> NoModel
                test != null -> test
                else -> {
                    versionProgress(id, 0f, tr("Lade Sprachmodell …"))
                    de.protokollki.engine.AskEngine.releaseNow()   // nie zwei Sprachmodelle gleichzeitig im RAM
                    val l = LocalLlm(applicationContext, set)
                    llm = l
                    currentLlm = l
                    // Abbruch während des Ladens: gar nicht erst rechnen
                    if (stopped()) l.cancel()
                    LocalLlmModel(l)
                }
            }
            val modelName = if (test != null || !needsModel) "" else set.llm.target
            val out = de.protokollki.engine.Versions.generateAll(m, reqs, model, modelName) { f, text ->
                val step = de.protokollki.ui.screens.VersionsLogic.step(text)
                VersionJobs.progress(id, f, step?.first ?: 0)
                versionProgress(id, f, if (step != null) trf("Weitere Fassung {0} von {1} …", step.first, step.second) else text)
                !stopped()
            }
            // Zeit je Auftrag (mit Laden des Sprachmodells), nur Arten und Sprachen, keine Inhalte
            de.protokollki.engine.Timing.since("fassungen", tVersions,
                "${out.size}/${reqs.size}: " + reqs.joinToString(",") { r -> r.kind + if (r.lang.isEmpty()) "" else ":" + r.lang })
            if (out.isNotEmpty()) {
                MeetingRepository.update(id) { it.copy(versions = de.protokollki.engine.Versions.merge(it.versions, out)) }
                AfterProcessing.finish(this, id)     // neue Fassungen: schwärzen (falls eingestellt) und belegen
            }
            VersionJobs.finished(id, VersionOutcome(reqs.size, out.size, cancelled = stopped()))
        } catch (e: LlmException) {
            VersionJobs.finished(id, VersionOutcome(reqs.size, 0, cancelled = stopped(),
                error = if (stopped()) null else e.message))
        } catch (e: OutOfMemoryError) {
            System.gc()
            VersionJobs.finished(id, VersionOutcome(reqs.size, 0,
                error = tr("Zu wenig Arbeitsspeicher. Bitte andere Apps schließen oder ein kleineres Modellpaket wählen.")))
        } finally {
            currentLlm = null
            currentVersionsId = null
            workTitle = null
            llm?.close()
        }
    }

    private fun versionProgress(id: String, f: Float, text: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotify > 1000) {
            lastNotify = now
            runCatching { startInForeground(text, f) }
        }
        if (now - lastLog > 10_000) {
            lastLog = now
            android.util.Log.i(TAG, "Fassungen $id ${"%.3f".format(java.util.Locale.ROOT, f)} $text")
        }
    }

    /** Platzhalter für Aufträge ohne Sprachmodell („Meine Aufgaben“). */
    private object NoModel : de.protokollki.engine.TextModel {
        override val contextSize = 4096
        override fun countTokens(text: String) = text.length / 3
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: de.protokollki.engine.LlmProgress?): String =
            throw LlmException("Kein Sprachmodell")
    }

    private var lastNotify = 0L

    /** Schreibtempo des Sprachmodells für die Restzeit vor dem ersten Token ([LlmEta.lastWriteRate]), je Paket. */
    private fun loadWriteRate() {
        val e = de.protokollki.engine.LlmEta.Companion
        val setId = ModelManager.state.value.set.id
        // K10 (Fable 20.12.): Tempo gehört zum Paket; nach einem Paketwechsel ohne Neustart neu laden
        if (e.lastWriteRate != null && e.lastWriteRateSet == setId) return
        val v = getSharedPreferences("llm_eta", MODE_PRIVATE).getFloat("write_$setId", 0f)
        e.lastWriteRate = if (v > 0f) v.toDouble() else null
        e.lastWriteRateSet = setId
    }

    private fun saveWriteRate() {
        val v = de.protokollki.engine.LlmEta.lastWriteRate ?: return
        getSharedPreferences("llm_eta", MODE_PRIVATE).edit()
            .putFloat("write_" + ModelManager.state.value.set.id, v.toFloat()).apply()
    }

    private fun progress(id: String, status: MeetingStatus, f: Float, text: String) {
        MeetingRepository.update(id, persist = false) {
            it.copy(status = status, progress = f.coerceIn(0f, 1f), progressText = text)
        }
        val now = System.currentTimeMillis()
        if (now - lastNotify > 1000) {
            lastNotify = now
            runCatching { startInForeground(text, f) }
        }
        // Für die Emulator-Tests (lange Aufnahmen): Fortschritt höchstens alle 10 s ins Systemprotokoll
        if (now - lastLog > 10_000) {
            lastLog = now
            android.util.Log.i(TAG, "Fortschritt $id ${status.name} ${"%.3f".format(java.util.Locale.ROOT, f)} $text")
        }
    }

    private var lastLog = 0L

    private fun fail(id: String, message: String) {
        android.util.Log.w(TAG, "Fehlgeschlagen $id: $message")
        MeetingRepository.update(id) {
            it.copy(status = MeetingStatus.ERROR, error = message, progress = 0f, progressText = "",
                segments = ProcessingRules.segmentsAfterFailure(it.status, it.segments))
        }
    }

    private fun abort(id: String) {
        if (timedOut) { fail(id, TIMEOUT_MESSAGE); return }
        MeetingRepository.update(id) {
            // Nur ein fertiges Protokoll (Neuerstellung abgebrochen) bleibt DONE. Ein Abbruch während
            // der Transkription hinterlässt sonst ein scheinbar fertiges, aber unvollständiges Protokoll.
            val back = if (it.segments.isNotEmpty() && it.speakers.isNotEmpty() && !it.summary.isEmpty) MeetingStatus.DONE
            else MeetingStatus.RECORDED
            it.copy(status = back, progress = 0f, progressText = "")
        }
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun buildNotification(text: String, f: Float): Notification =
        NotificationCompat.Builder(this, ProtokollApp.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(workTitle ?: tr("Protokoll wird erstellt"))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, (f * 100).toInt(), f <= 0f)
            .setContentIntent(contentIntent())
            .addAction(0, tr("Abbrechen"), PendingIntent.getService(
                this, 1, Intent(this, ProcessingService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE))
            .build()

    private fun startInForeground(text: String, f: Float) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text, f), type)
    }

    private fun notifyDone(id: String, title: String) {
        val nm = getSystemService(NotificationManager::class.java)
        val n = NotificationCompat.Builder(this, ProtokollApp.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr("Protokoll fertig"))
            .setContentText(if (de.protokollki.privacy.AppLock.hideInNotifications()) "" else title)
            .setAutoCancel(true)
            .setContentIntent(contentIntent())
            .build()
        runCatching { nm.notify(id.hashCode(), n) }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ProtokollKI:processing").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {

        private const val ACTION_PROCESS = "de.protokollki.PROCESS"
        private const val ACTION_REGENERATE = "de.protokollki.REGENERATE"
        private const val ACTION_CANCEL = "de.protokollki.CANCEL"
        private const val ACTION_PREWARM = "de.protokollki.PREWARM"
        private const val PREWARM_ID = "__vorberechnung__"
        private const val ACTION_VERSIONS = "de.protokollki.VERSIONS"
        private const val ACTION_CANCEL_VERSIONS = "de.protokollki.CANCEL_VERSIONS"
        private const val EXTRA_ID = "id"
        private const val EXTRA_VERSIONS = "versions"
        private const val NOTIFICATION_ID = 42
        private const val TAG = "ProtokollKI-Verarbeitung"
        /** Freier Arbeitsspeicher, ab dem der Fachbegriff-Vorlauf neben der Sprechererkennung läuft (Whisper ~0,5 GB). */
        private const val FACH_PARALLEL_FREE = 1_500L * 1024 * 1024
        private val TIMEOUT_MESSAGE get() =
            tr("Android hat die Hintergrundverarbeitung nach mehreren Stunden beendet (Zeitlimit des Systems). Bitte das Handy ans Ladegerät anschließen, die App geöffnet lassen und erneut versuchen.")

        fun process(context: Context, meetingId: String) = send(context, ACTION_PROCESS, meetingId)

        /** „Frau Dr. Schmidt“ → „Schmidt“; „Anna Becker“ → „Anna Becker“, „Becker“ (für die Schreibkorrektur). */
        internal fun participantTerms(names: List<String>): List<String> = names.flatMap { n ->
            val core = n.split(' ').filterNot { it.trimEnd('.').lowercase() in setOf("frau", "herr", "dr", "prof") }
                .joinToString(" ").trim()
            if (core.isEmpty()) emptyList() else listOf(core) + core.split(' ').drop(1).filter { it.length >= 4 }
        }.distinct()

        /** Eigenes Wörterbuch und Branchen-Wortschatz: Namen und Fachbegriffe richtig schreiben (vor der Fach-Nachprüfung). */
        internal fun correctTranscript(
            raw: List<de.protokollki.data.Segment>, lang: de.protokollki.engine.Lang, vocab: List<String>, domain: List<String>,
        ): List<de.protokollki.data.Segment> {
            val corrected = if (vocab.isEmpty() && domain.isEmpty()) raw
            else raw.map { it.copy(text = de.protokollki.engine.Vocabulary.correct(it.text, vocab, domain)) }
            // Englisch: verhörte Namen nach Anrede ("Mr Wacker") an Teilnehmerliste und Wörterbuch angleichen
            return if (lang == de.protokollki.engine.Lang.EN) de.protokollki.engine.EnglishRules.snapNames(corrected, vocab)
            else corrected
        }

        /**
         * Namen im Transkript einheitlich schreiben, auch ohne Teilnehmerliste ([de.protokollki.engine.NameCanon]);
         * nur Deutsch ohne Sprachwechsel. Auch der Vorlauf ([de.protokollki.engine.LlmVorlauf]) nutzt das, damit
         * sein Prompt dem endgültigen gleicht.
         */
        internal fun unifyNames(
            segs: List<de.protokollki.data.Segment>, lang: de.protokollki.engine.Lang, mixed: Boolean,
            participants: List<String>, vocab: List<String>, learnedNames: List<String>, report: Boolean = true,
        ): List<de.protokollki.data.Segment> {
            if (lang != de.protokollki.engine.Lang.DE || mixed) return segs
            return runCatching {
                val known = de.protokollki.engine.NameCanon.learned(participants + vocab) + learnedNames
                val (texts, mapping) = de.protokollki.engine.NameCanon.unify(segs.map { it.text }, known)
                if (report && mapping.isNotEmpty()) de.protokollki.engine.Timing.report("namen", mapping.entries.joinToString { "${it.key}→${it.value}" })
                segs.mapIndexed { i, g -> g.copy(text = texts[i]) }
            }.getOrDefault(segs)
        }

        /** Sprecher mit Text, unbenannte mit Namen aus dem Gespräch („Mein Name ist …“, „Frau Schmidt, …?“). */
        internal fun nameSpeakers(
            segments: List<de.protokollki.data.Segment>, speakers: List<Speaker>, participants: List<String>,
            lang: de.protokollki.engine.Lang, note: Boolean = false,
        ): List<Speaker> {
            val used = segments.map { it.speakerId }.toSet()
            // Sprachnotiz: ein Sprecher mit eigenem Namen, nichts zu raten
            val guessed = if (note) emptyMap() else runCatching {
                if (lang == de.protokollki.engine.Lang.EN) de.protokollki.engine.EnglishRules.speakerNames(segments)
                else if (lang == de.protokollki.engine.Lang.DE) de.protokollki.engine.SpeakerNaming.guess(segments, participants)
                else emptyMap()
            }.getOrDefault(emptyMap())
            return speakers.map { s ->
                val g = guessed[s.id]
                if (g != null && s.profileId == null && s.name.startsWith("Person ")) s.copy(name = g) else s
            }.filter { s -> s.id in used }
        }

        /** Automatisch gewählte Vorlage oder null (abgeschaltet, ausdrücklich gewählt, nicht Deutsch, keine klare Evidenz). */
        internal fun autoTemplateChoice(
            m: de.protokollki.data.Meeting, segments: List<de.protokollki.data.Segment>,
        ): de.protokollki.data.TemplateChoice? {
            val st = AppSettings.state.value
            if (!st.autoTemplate || m.templateChosen) return null
            // Erkennung anhand deutscher Stichwörter
            if (m.lang != de.protokollki.engine.Lang.DE) return null
            return runCatching {
                de.protokollki.engine.AutoTemplate.choose(segments, de.protokollki.data.TemplateStore.templates.value,
                    st.branche, m.templateChoice)
            }.getOrNull()
        }

        /** Offene Aufgaben und Beschlüsse früherer Besprechungen, die im Protokoll abgeglichen werden. */
        internal fun openTasksFor(meeting: de.protokollki.data.Meeting): List<ProtocolGenerator.OpenTask> {
            if (!AppSettings.state.value.trackTasks || !AppSettings.state.value.detectTasks) return emptyList()
            val candidates = de.protokollki.data.TaskTracker.candidatesFor(meeting)
            return candidates.mapIndexed { i, (m, t) ->
                ProtocolGenerator.OpenTask("A${i + 1}", t.id, m.id, t.text, t.owner)
            } + de.protokollki.data.DecisionTracker.openTasks(   // offene Beschlüsse
                meeting, candidates.size + 1, meeting.lang == de.protokollki.engine.Lang.EN)
        }

        /**
         * Protokoll für [meeting] schreiben, genau so wie die Verarbeitung es tut. Auch der Vorlauf während der
         * Aufnahme ([de.protokollki.engine.LlmVorlauf]) baut seinen Prompt hierüber, damit beide übereinstimmen.
         */
        internal fun generateProtocol(
            model: de.protokollki.engine.TextModel,
            set: de.protokollki.engine.ModelSet,
            meeting: de.protokollki.data.Meeting,
            openTasks: List<ProtocolGenerator.OpenTask>,
            progress: ProtocolGenerator.Progress,
        ): ProtocolGenerator.Result {
            val lang = meeting.lang
            return ProtocolGenerator(model, compactJson = set.id == "kompakt", language = lang,
                spoken = meeting.spokenLang, alsoSpoken = meeting.otherSpokenLangs,
                tasksOn = AppSettings.state.value.detectTasks).generate(
                title = meeting.title,
                dateMillis = meeting.createdAt,
                segments = meeting.segments,
                speakers = meeting.speakers,
                wantSummary = meeting.mode == ProtocolMode.ERGEBNIS,
                agenda = meeting.agenda,
                openTasks = openTasks,
                template = meeting.template,
                custom = meeting.templateChoice.custom,
                // eigene Begriffe plus nur die Branchenbegriffe, die im Transkript vorkommen
                vocabulary = de.protokollki.engine.Vocabulary.forPrompt(
                    meeting.segments.joinToString("\n") { it.text },
                    (participantTerms(meeting.participants) + de.protokollki.engine.Vocabulary.terms()).distinct(),
                    if (lang == de.protokollki.engine.Lang.DE) de.protokollki.engine.Vocabulary.domainTerms() else emptyList(),
                ),
                participants = meeting.participants,
                highlights = meeting.highlights,
                notes = meeting.notes,
                noteRule = if (meeting.isNote) de.protokollki.engine.NoteDoc.RULE else null,
                progress = progress,
            )
        }

        fun regenerate(context: Context, meetingId: String) =
            send(context, ACTION_REGENERATE, meetingId)

        /**
         * Verarbeitung abbrechen. Mit [id]: nur diese Besprechung – wartet sie noch, läuft die gerade
         * verarbeitete andere weiter (früher brach „Abbrechen“/„Löschen“ einer wartenden die laufende ab).
         */
        fun cancel(context: Context, id: String? = null) = send(context, ACTION_CANCEL, id)

        /** Prompt-Anfang vorberechnen ([de.protokollki.engine.LlmPrewarm]); läuft in der Warteschlange mit. */
        fun prewarm(context: Context) = send(context, ACTION_PREWARM, null)

        /** Weitere Fassungen erzeugen (über [VersionJobs.start] aufrufen, dort steht der Zustand). */
        internal fun createVersions(context: Context, meetingId: String, reqs: List<de.protokollki.engine.Versions.Request>) =
            send(context, ACTION_VERSIONS, meetingId) {
                it.putExtra(EXTRA_VERSIONS, de.protokollki.engine.Versions.requestsToJson(reqs).toString())
            }

        internal fun cancelVersions(context: Context, meetingId: String) = send(context, ACTION_CANCEL_VERSIONS, meetingId)

        private fun send(context: Context, action: String, id: String?, extra: (Intent) -> Unit = {}) {
            val i = Intent(context, ProcessingService::class.java).setAction(action)
            if (id != null) i.putExtra(EXTRA_ID, id)
            extra(i)
            ContextCompat.startForegroundService(context, i)
        }
    }
}
