package de.protokollki.engine

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import de.protokollki.audio.GrowingWavAudio
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.data.Speaker
import de.protokollki.service.PowerStatus
import de.protokollki.service.ProcessingService
import java.io.File

/**
 * Vorlauf: liest den Protokoll-Prompt schon WÄHREND der Aufnahme in das Sprachmodell ein. Nach „Fertig“
 * bleibt dann nur der Rest des Prompts (letzte Beiträge, Kopfdaten hinter dem Transkript) und die Antwort.
 * Messung S23+ (03.12.): Einlesen nach „Fertig“ 42 s bei 69 s Audio, 153 s bei 4,7 min.
 *
 * Ablauf je Lauf (sobald die Live-Mitschrift genug neues Audio erkannt hat): Sprechererkennung über das bisher
 * erkannte Audio, Transkript aus den Live-Fenstern, Prompt genau wie die Verarbeitung bauen
 * ([ProcessingService.generateProtocol] mit [PromptCapture]), Sprachmodell kurz laden, nur den neuen Teil
 * einlesen ([LocalLlm.prefill]) und den Zustand als Datei ablegen. Die Verarbeitung lädt ihn ([finish]) und
 * übernimmt genau den Anfang, der mit ihrem Prompt Token für Token übereinstimmt – ändert sich etwas (z. B.
 * Sprecherzuordnung), wird ab dort neu gerechnet. Das Ergebnis ist daher immer dasselbe wie ohne Vorlauf.
 *
 * Läuft nur neben der Live-Mitschrift, auf Handys ab 8 GB RAM, mit genug freiem Speicher, ohne Wärme- oder
 * Akkuprobleme und nur, solange das Protokoll in einem Durchgang entsteht. Niedrige Priorität, wenige Threads;
 * das Sprachmodell wird nach jedem Lauf wieder freigegeben. Die Aufnahme geht immer vor.
 */
object LlmVorlauf {
    private const val TAG = "ProtokollKI-Vorlauf"
    private const val SR = 16000

    /** Erster Lauf ab so viel erkanntem Audio (Sekunden). */
    private const val FIRST_SEC = 30f

    /** Danach je mindestens so viel neues Audio, und mindestens [GROWTH] mehr als beim letzten Lauf. */
    private const val MIN_NEW_SEC = 20f
    private const val GROWTH = 0.4f

    /**
     * Sprachnotiz: schon ab dem ersten Live-Fenster (15–25 s) und danach in kürzeren Schritten. Notizen sind kurz
     * und ohne Sprechererkennung billig; der Prompt-Anfang (Notiz-Regel, Kopfdaten) ist dann schon eingelesen.
     */
    private const val NOTE_FIRST_SEC = 12f
    private const val NOTE_MIN_NEW_SEC = 12f

    /** Jetzt einen Lauf beginnen? [covered] = erkanntes Audio, [lastSec] = Stand des letzten Laufs (0 = keiner). */
    internal fun due(covered: Float, lastSec: Float, note: Boolean): Boolean {
        val first = if (note) NOTE_FIRST_SEC else FIRST_SEC
        val minNew = if (note) NOTE_MIN_NEW_SEC else MIN_NEW_SEC
        return covered >= first && covered - lastSec >= maxOf(minNew, GROWTH * lastSec)
    }

    /** Darüber entsteht das Protokoll meist abschnittsweise (8k-Kontext): kein Vorlauf mehr. */
    private const val MAX_SEC = 12 * 60f

    /** Nur Handys ab 8 GB RAM (melden ca. 6,9–7,3 GB). */
    private const val MIN_RAM_GB = 6.5

    /** Mindestens so viel freier Arbeitsspeicher vor dem Laden des Sprachmodells (Gewichte sind eingeblendet). */
    private const val MIN_FREE_MB = 1800L

    /** Rechen-Threads beim Einlesen (die Live-Mitschrift nutzt daneben 1–2 Kerne). */
    private const val THREADS = 4

    /** Tokens je Block: so kurz, dass „Fertig“ höchstens ein paar Sekunden auf das Ende wartet. */
    private const val CHUNK = 64

    private class Session(val meetingId: String, val audioFile: String) {
        @Volatile var stop = false
        @Volatile var llm: LocalLlm? = null
        val lock = Object()
        var thread: Thread? = null
        fun wake() = synchronized(lock) { lock.notifyAll() }
        fun sleep(ms: Long) = synchronized(lock) { if (!stop) runCatching { lock.wait(ms) } }
    }

    @Volatile private var session: Session? = null

    /** Für Gerätetests: Läufe der letzten Aufnahme und davon gespeicherte Tokens. */
    @Volatile var lastRuns = 0
        private set
    @Volatile var lastTokens = 0
        private set

    /** Datei des Vorlaufs einer Besprechung (im Cache, wird nach der Verarbeitung gelöscht). */
    fun draftFile(context: Context, meetingId: String) = File(dir(context), "$meetingId.kv")

    private fun dir(context: Context) = File(context.cacheDir, "vorlauf").apply { mkdirs() }

    /** Kann dieses Gerät den Vorlauf? */
    fun deviceCapable(context: Context): Boolean = ModelCatalog.totalRamGb(context) >= MIN_RAM_GB

    /** Zur eben gestarteten Aufnahme starten (vom Aufnahme-Thread, nur mit Live-Mitschrift). */
    @Synchronized
    fun start(context: Context, meetingId: String, audioFile: String) {
        session?.let { stopSession(it) }
        session = null
        lastRuns = 0
        lastTokens = 0
        val app = context.applicationContext
        runCatching { cleanup(app) }
        if (!runCatching { LiveTranscriber.enabled(app) && deviceCapable(app) }.getOrDefault(false)) return
        val s = Session(meetingId, audioFile)
        session = s
        val t = Thread({ run(app, s) }, "ProtokollKI-Vorlauf")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        s.thread = t
        t.start()
    }

    /**
     * Die Verarbeitung braucht das Sprachmodell: Vorlauf beenden (der laufende Block wird noch fertig und
     * gespeichert), darauf warten und die Datei liefern (null = kein Vorlauf).
     */
    fun finish(meetingId: String, context: Context? = null): String? {
        val s = synchronized(this) { session?.takeIf { it.meetingId == meetingId } }
        if (s != null) {
            stopSession(s)
            val t = s.thread
            runCatching { t?.join(15_000) }
            if (t?.isAlive == true) {
                // Hängt das Einlesen: hart abbrechen, nie zwei Sprachmodelle gleichzeitig
                s.llm?.cancel()
                runCatching { t.join(30_000) }
            }
            synchronized(this) { if (session === s) session = null }
        }
        val app = context ?: appContext ?: return null
        return draftFile(app, meetingId).takeIf { it.exists() && File(it.path + ".tok").exists() }?.path
    }

    /**
     * Ein anderes Sprachmodell wird gebraucht (Fragen-Funktion): laufendes Einlesen abbrechen und warten, bis
     * das Modell des Vorlaufs freigegeben ist (höchstens [timeoutMs]). Weitere Läufe warten, bis es wieder frei ist.
     */
    fun releaseNow(timeoutMs: Long = 10_000L) {
        val s = session ?: return
        s.llm?.cancel()
        val until = System.currentTimeMillis() + timeoutMs
        while (s.llm != null && System.currentTimeMillis() < until) {
            runCatching { Thread.sleep(100) }
            s.llm?.cancel()
        }
    }

    /** Aufnahme beendet: keinen neuen Lauf mehr beginnen, der laufende Block wird noch fertig und gespeichert. */
    fun recordingFinished(meetingId: String) {
        val s = synchronized(this) { session?.takeIf { it.meetingId == meetingId } } ?: return
        stopSession(s)
    }

    /** Aufnahme verworfen, Besprechung gelöscht oder Verarbeitung fertig: beenden und Dateien löschen. */
    fun discard(meetingId: String, context: Context? = null) {
        val s = synchronized(this) { session?.takeIf { it.meetingId == meetingId } }
        if (s != null) { stopSession(s); s.llm?.cancel() }
        val app = context ?: appContext ?: return
        val f = draftFile(app, meetingId)
        for (x in listOf(f, File(f.path + ".tok"), File(f.path + ".tmp"), File(f.path + ".tok.tmp"))) x.delete()
    }

    @Volatile private var appContext: Context? = null

    /** Reste abgebrochener Aufnahmen (älter als 6 Stunden) entfernen. */
    private fun cleanup(context: Context) {
        appContext = context
        val old = System.currentTimeMillis() - 6 * 3600_000L
        dir(context).listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
    }

    private fun stopSession(s: Session) {
        s.stop = true
        s.wake()
    }

    // ------------------------------------------------------------------ Hintergrund-Thread

    private fun run(context: Context, s: Session) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        var lastSec = 0f
        var expectTokens = 0
        try {
            while (!s.stop) {
                s.sleep(4000)
                if (s.stop) break
                val m = MeetingRepository.get(s.meetingId) ?: break
                if (m.status != MeetingStatus.RECORDING) break
                val covered = coveredSec(s.audioFile)
                if (covered > MAX_SEC) break
                if (!due(covered, lastSec, m.isNote)) continue
                val why = blocked(context)
                if (why != null) { Log.i(TAG, "pausiert: $why"); continue }
                val n = runOnce(context, s, covered, expectTokens) ?: continue
                lastSec = covered
                expectTokens = n
            }
        } catch (t: Throwable) {
            // Darf weder Aufnahme noch Verarbeitung stören: einfach beenden (die Verarbeitung rechnet dann alles)
            Log.w(TAG, "Vorlauf beendet: $t")
        } finally {
            s.llm = null
        }
    }

    /** Ende des lückenlos erkannten Audios ab 0 (Sekunden), laut Live-Mitschrift. */
    private fun coveredSec(audioFile: String): Float {
        val data = LiveWords.load(audioFile, LiveWords.PARAKEET_MODEL) ?: return 0f
        var end = 0f
        for (w in data.windows.sortedBy { it.start }) {
            if (w.start > end + 0.01f) break
            end = maxOf(end, w.end)
        }
        return end
    }

    /** Grund, jetzt nicht zu rechnen, oder null. */
    private fun blocked(context: Context): String? {
        if (LocalLlm.crashedLastTime(context)) return "Sprachmodell zuletzt abgestürzt"
        if (AskEngine.state.value.answering || AskEngine.modelLoaded) return "Fragen-Funktion aktiv"
        val b = PowerStatus.battery(context)
        if (b != null && !b.plugged && b.percent < 30) return "Akku"
        if (PowerStatus.powerSaveMode(context)) return "Energiesparmodus"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val t = runCatching { context.getSystemService(PowerManager::class.java)?.currentThermalStatus }.getOrNull()
            if (t != null && t >= PowerManager.THERMAL_STATUS_MODERATE) return "Gerät ist warm"
        }
        val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return "kein Speicherdienst"
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        if (mi.lowMemory || mi.availMem < MIN_FREE_MB * 1024 * 1024) return "wenig freier Arbeitsspeicher"
        return null
    }

    /**
     * Wo die Verarbeitung ihr Transkript NICHT aus den Live-Fenstern baut, passt ein Vorlauf-Prompt nicht zu ihrem:
     * Grund oder null. Lärm: sie erkennt auf der entrauschten Fassung neu ([SpeechEnhancer]); Sprachen des
     * Sprachpakets: anderes Erkennungsmodell; Hausserver: rechnet dort. (Fehlgriffe wären nur vergebene Rechenzeit,
     * das Ergebnis bliebe gleich.)
     */
    internal fun mismatch(meeting: de.protokollki.data.Meeting, noisy: Boolean, houseServer: Boolean): String? = when {
        Lang.needsPack(meeting.language) -> "Sprachpaket"
        noisy -> "Lärm (Verarbeitung entrauscht)"
        houseServer && !meeting.isNote -> "Hausserver"
        else -> null
    }

    /** Ein Lauf über die ersten [covered] Sekunden. Ergebnis: Prompt-Tokens (null = nichts eingelesen). */
    private fun runOnce(context: Context, s: Session, covered: Float, expectTokens: Int): Int? {
        val set = ModelManager.state.value.set
        if (!ModelManager.isInstalled(set) || set.whisperPrefix != "parakeet") return null
        val meeting = MeetingRepository.get(s.meetingId) ?: return null
        val t0 = System.currentTimeMillis()
        val live = LiveWords.load(s.audioFile, LiveWords.PARAKEET_MODEL) ?: return null
        val segments: List<de.protokollki.data.Segment>
        val speakers: List<Speaker>
        val lang: Lang
        GrowingWavAudio(File(s.audioFile)).use { audio ->
            audio.refresh()
            val view = audio.limited((covered * SR).toInt())
            if (view.size < SR * 5) return null
            val noisy = runCatching { SpeechEnhancer.needed(SpeechEnhancer.measure(view)) && SpeechEnhancer.available() }
                .getOrDefault(false)
            val house = de.protokollki.transfer.HouseServer.config.value?.enabled == true
            mismatch(meeting, noisy, house)?.let { Log.i(TAG, "kein Vorlauf: $it"); return null }
            // Wie ProcessingService.transcribeWith, aber nur mit den Live-Fenstern und ohne Fach-Nachprüfung
            val language = meeting.language
            val transcriber = Transcriber(set, if (language == Lang.AUTO) "" else Lang.of(language).code, threads = 2)
                .also { it.expectedSpeakers = meeting.expectedSpeakers }
            val chunks: List<Transcriber.Turn>
            val all: List<Speaker>
            if (meeting.isNote) {
                // Sprachnotiz: ein Sprecher, keine Sprechererkennung (wie die Verarbeitung)
                chunks = transcriber.planChunks(emptyList(), view)
                all = listOf(Speaker(0, de.protokollki.data.Signer.ownName.value.trim().ifEmpty { "Person 1" }))
            } else {
                val turns = transcriber.diarize(view, meeting.expectedSpeakers) { !s.stop }
                if (s.stop) return null
                // wie die Verarbeitung: aufgeteilte Stimmen (Hall) zusammenlegen
                chunks = transcriber.consolidate(view, transcriber.planChunks(turns, view), meeting.expectedSpeakers)
                if (s.stop) return null
                val count = (chunks.maxOfOrNull { it.speaker } ?: 0) + 1
                val known = runCatching { VoiceProfiles.identify(context, s.meetingId, view, chunks) }.getOrDefault(emptyMap())
                all = (0 until count).map { known[it]?.let { p -> Speaker(it, p.name, p.id) } ?: Speaker(it, "Person ${it + 1}") }
            }
            val vocab = (ProcessingService.participantTerms(meeting.participants) + Vocabulary.terms()).distinct()
            val learned = runCatching { de.protokollki.service.NameSources.learned(s.meetingId) }.getOrDefault(emptyList())
            transcriber.names = vocab + learned
            transcriber.live = LiveWords.Lookup(live)
            transcriber.liveOnly = true
            val raw = transcriber.transcribe(view, chunks) { _, _, _ -> !s.stop }
            if (s.stop || raw.isEmpty()) return null
            lang = if (language == Lang.AUTO) LanguageDetect.detect(raw.take(60).joinToString(" ") { it.text }) ?: Lang.DE
            else Lang.of(language)
            val domain = if (lang == Lang.DE) Vocabulary.domainTerms() else emptyList()
            // wie die Verarbeitung: Schreibkorrektur, dann Namen vereinheitlichen (ohne Sprachwechsel)
            segments = ProcessingService.unifyNames(ProcessingService.correctTranscript(raw, lang, vocab, domain),
                lang = lang, mixed = false, participants = meeting.participants, vocab = vocab, learnedNames = learned,
                report = false)
            speakers = ProcessingService.nameSpeakers(segments, all, meeting.participants, lang, meeting.isNote)
        }
        return prefill(context, s, vorlaufMeeting(meeting, lang, segments, speakers,
            AppSettings.state.value.protocolOriginal), set, covered, expectTokens, t0)
    }

    /**
     * Besprechung, wie die Verarbeitung sie dem Protokoll übergibt: erkannte Sprache und daraus folgende
     * Protokollsprache ([ProtocolLanguage.decide]), Transkript und Sprecher. Nur für den Prompt, gespeichert
     * wird nichts.
     */
    internal fun vorlaufMeeting(
        meeting: de.protokollki.data.Meeting, lang: Lang, segments: List<de.protokollki.data.Segment>,
        speakers: List<Speaker>, protocolOriginal: Boolean,
    ) = meeting.copy(language = lang.code, protocolLanguage = ProtocolLanguage.decide(lang, protocolOriginal),
        spokenLanguages = emptyList(), segments = segments, speakers = speakers)

    private fun prefill(
        context: Context, s: Session, partial: de.protokollki.data.Meeting, set: ModelSet, covered: Float,
        expectTokens: Int, t0: Long,
    ): Int? {
        val tText = System.currentTimeMillis()
        val chosen = ProcessingService.autoTemplateChoice(partial, partial.segments)
        val m = if (chosen != null) partial.copy(template = chosen.builtin, customTemplateId = chosen.customId) else partial
        // Kontext nur so groß wie nötig (KV-Speicher), Prompt aber für den Kontext der Verarbeitung gebaut
        val planned = LocalLlm.plannedContext(set)
        val guess = (expectTokens + ((covered * 8).toInt()) + 1024).coerceAtLeast(2048)
        var nCtx = minOf(planned, (guess + 1023) / 1024 * 1024)
        var llm = LocalLlm(context, set, nCtx = nCtx, guard = false, nThreads = THREADS)
        s.llm = llm
        try {
            if (s.stop || AskEngine.state.value.answering) return null
            val call = PromptCapture(llm::countTokens, planned).run { model ->
                ProcessingService.generateProtocol(model, set, m, ProcessingService.openTasksFor(m)) { _, _ -> !s.stop }
            } ?: return null
            val need = llm.countTokens(call.system) + llm.countTokens(call.user) + 64
            if (need > nCtx) {
                if (need > planned) return null
                llm.close()
                nCtx = minOf(planned, (need + 1023) / 1024 * 1024)
                llm = LocalLlm(context, set, nCtx = nCtx, guard = false, nThreads = THREADS)
                s.llm = llm
            }
            if (s.stop) return null
            val tp = System.currentTimeMillis()
            val n = llm.prefill(call.system, call.user, call.cacheLevels, draftFile(context, s.meetingId).path, CHUNK) { _, _, _ -> !s.stop }
            if (n <= 0) return null
            lastRuns++
            lastTokens = n
            Timing.report("vorlauf", "Lauf $lastRuns: Audio ${covered.toInt()} s, Text ${(tText - t0) / 1000.0} s, " +
                "Einlesen ${(System.currentTimeMillis() - tp) / 1000.0} s, gespeichert $n Tokens, Kontext $nCtx")
            return n
        } finally {
            s.llm = null
            llm.close()
        }
    }
}
