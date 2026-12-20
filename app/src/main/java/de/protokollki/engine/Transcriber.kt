package de.protokollki.engine

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import de.protokollki.audio.Audio16k
import de.protokollki.audio.FloatAudio
import de.protokollki.data.Segment
import kotlin.math.max
import kotlin.math.min

/**
 * Sprechererkennung (pyannote-Segmentierung + Sprecher-Embeddings) und
 * Transkription (Whisper) über sherpa-onnx. Läuft vollständig auf dem Gerät.
 */
class Transcriber(
    private val set: ModelSet,
    private val language: String = "de",
    private val threads: Int = min(4, max(1, Runtime.getRuntime().availableProcessors() - 2)),
) {

    private val sampleRate = 16000

    /** Längste Aufnahme, die in einem Durchgang nach Sprechern getrennt wird (Sekunden). */
    var singlePassMaxSec: Float = 45f * 60f

    /** Vorgegebene Teilnehmerzahl (0 = unbekannt): das Zusammenlegen ähnlicher Stimmen geht nie darunter. */
    var expectedSpeakers: Int = 0

    /** Abschnittslänge für längere Aufnahmen (Sekunden). */
    var windowSec: Float = 30f * 60f

    /**
     * Namen aus eigenem Wörterbuch und Teilnehmerliste. Hört die Erkennung „Herr/Frau <unbekanntes Wort>“, wird
     * die Stelle mit anderem Kontext noch einmal erkannt (nur Parakeet, [TokenAlign.nameFromSecondHearing]): das
     * Modell hört Namen je nach Ausschnitt verschieden (Testszenario Lärm: „Herr Wart, ne?“, mit Kontext ab dem
     * Satzanfang „Herr Wagner“).
     */
    var names: List<String> = emptyList()

    /** Ergebnisse der Live-Mitschrift (nur Parakeet): passende Fenster werden übernommen statt neu erkannt. */
    var live: LiveWords.Lookup? = null

    /**
     * Nur Live-Fenster verwenden, nichts selbst erkennen (Vorlauf während der Aufnahme, [LlmVorlauf]): Fenster
     * gelten auch bei anderer Verstärkung, fehlende Fenster bleiben leer, Namen werden nicht nachgehört.
     */
    var liveOnly: Boolean = false

    /**
     * Wird für jedes im regulären Lauf neu erkannte Parakeet-Fenster aufgerufen (Zwischenstand,
     * [ResumeCheckpoint.WindowSaver]): ein abgebrochener Lauf übernimmt diese Fenster beim Fortsetzen.
     */
    var onFreshWindow: ((LiveWords.Window) -> Unit)? = null

    /** Nach [transcribe]: übernommene Live-Fenster und Fenster insgesamt (für Bericht und Tests). */
    var liveReused: Int = 0
        private set
    var windowCount: Int = 0
        private set

    /** Nach [transcribe] (Parakeet): alle erkannten Wörter mit Zeitstempeln (für [FachNachpruefung]). */
    var lastWords: List<TokenAlign.Word> = emptyList()
        private set

    /** Raw-Sprecherabschnitte (Sekunden, Sprecher-ID). */
    data class Turn(val start: Float, val end: Float, val speaker: Int)

    fun diarize(
        samples: FloatArray,
        numSpeakers: Int,
        onProgress: (Float) -> Boolean,
    ): List<Turn> = diarize(FloatAudio(samples), numSpeakers, onProgress)

    /**
     * Sprechererkennung. Bis [singlePassMaxSec] in einem Durchgang (wie bisher); längere Aufnahmen
     * in Abschnitten von [windowSec], deren Sprecher anschließend über Stimm-Vektoren verbunden
     * werden ([SpeakerLinker]). So liegt nie die ganze Aufnahme als FloatArray im Speicher
     * (3 h wären 690 MB, mehr als der Java-Heap der meisten Handys hergibt).
     */
    fun diarize(
        audio: Audio16k,
        numSpeakers: Int,
        onProgress: (Float) -> Boolean,
    ): List<Turn> {
        val gain = AudioLevel.gain(audio)
        val single = (singlePassMaxSec * sampleRate).toLong()
        if (audio.size <= single) {
            val sd = OfflineSpeakerDiarization(config = diarizationConfig(numSpeakers))
            try {
                val samples = AudioLevel.applyGain(audio.floats(0, audio.size), gain)
                val result = sd.processWithCallback(samples, callback = DiarizationCallback(onProgress))
                return result.sortedBy { it.start }.map { Turn(it.start, it.end, it.speaker) }
            } finally {
                sd.release()
            }
        }
        return diarizeWindowed(audio, gain, numSpeakers, onProgress)
    }

    private fun diarizeWindowed(
        audio: Audio16k,
        gain: Float,
        numSpeakers: Int,
        onProgress: (Float) -> Boolean,
    ): List<Turn> {
        val win = (windowSec * sampleRate).toInt().coerceAtLeast(sampleRate * 10)
        val count = (audio.size + win - 1) / win
        // Kurzer Rest am Ende (< 1/3 Fenster) wird dem letzten Abschnitt zugeschlagen
        val bounds = (0 until count).map { i -> i * win to minOf(audio.size, (i + 1) * win) }.toMutableList()
        if (bounds.size >= 2 && bounds.last().let { it.second - it.first } < win / 3) {
            val last = bounds.removeAt(bounds.size - 1)
            bounds[bounds.size - 1] = bounds.last().first to last.second
        }
        val windowTurns = mutableListOf<List<Turn>>()
        val windowEmb = mutableListOf<Map<Int, FloatArray>>()
        var stopped = false
        // Je Abschnitt frei clustern; die vorgegebene Teilnehmerzahl gilt für die ganze Aufnahme
        val sd = OfflineSpeakerDiarization(config = diarizationConfig(0))
        // Abschnitte verbinden mit dem Stimmprofil-Modell (resnet34), auf das SpeakerLinker abgestimmt ist
        val embedder = SpeakerEmbedder(threads, ModelCatalog.VOICE_EMBEDDING)
        try {
            for ((i, b) in bounds.withIndex()) {
                val (turns, emb) = diarizeWindow(sd, embedder, audio, b.first, b.second, gain) { f ->
                    val go = onProgress((i + f.coerceIn(0f, 1f)) / bounds.size)
                    if (!go) stopped = true
                    go
                }
                windowTurns += turns
                windowEmb += emb
                if (stopped || !onProgress((i + 1f) / bounds.size)) break
            }
        } finally {
            embedder.close()
            sd.release()
        }
        val links = SpeakerLinker.link(windowEmb, numSpeakers)
        val out = mutableListOf<Turn>()
        for ((w, turns) in windowTurns.withIndex()) {
            val map = links.getOrNull(w).orEmpty()
            for (t in turns) {
                // Sprecher ohne Stimm-Vektor (nur Sekundenbruchteile): dem vorigen Beitrag zuschlagen
                val g = map[t.speaker] ?: out.lastOrNull()?.speaker ?: map.values.firstOrNull() ?: 0
                out += t.copy(speaker = g)
            }
        }
        return out.sortedBy { it.start }
    }

    /** Ein Abschnitt [a, e): Sprecherabschnitte (in Sekunden der ganzen Aufnahme) und Stimm-Vektoren. */
    private fun diarizeWindow(
        sd: OfflineSpeakerDiarization,
        embedder: SpeakerEmbedder,
        audio: Audio16k,
        a: Int,
        e: Int,
        gain: Float,
        onProgress: (Float) -> Boolean,
    ): Pair<List<Turn>, Map<Int, FloatArray>> {
        val offset = a / sampleRate.toFloat()
        // Das Abschnitts-Array lebt nur in dieser Funktion und wird danach freigegeben
        val samples = AudioLevel.applyGain(audio.floats(a, e), gain)
        var go = true
        val raw = sd.processWithCallback(samples, callback = DiarizationCallback { f ->
            onProgress(f).also { go = it }
        })
        val turns = raw.sortedBy { it.start }.map { Turn(it.start, it.end, it.speaker) }
        val emb = mutableMapOf<Int, FloatArray>()
        if (go) {
            // Stimm-Vektor je Sprecher (bis 20 s aus den längsten Beiträgen)
            for ((spk, list) in turns.groupBy { it.speaker }) {
                val clip = VoiceMath.collectAudio(samples, list.map { it.start to it.end }, maxSeconds = 20f)
                if (clip.size >= sampleRate * 2) emb[spk] = embedder.embed(clip)
            }
        }
        return turns.map { it.copy(start = it.start + offset, end = it.end + offset) } to emb
    }

    private fun diarizationConfig(numSpeakers: Int) = OfflineSpeakerDiarizationConfig(
        segmentation = OfflineSpeakerSegmentationModelConfig(
            pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(
                model = ModelManager.file(ModelCatalog.SEGMENTATION).absolutePath,
                windowShiftRatio = ModelCatalog.SEGMENTATION_SHIFT,
            ),
            numThreads = threads,
        ),
        embedding = SpeakerEmbeddingExtractorConfig(
            model = ModelManager.file(ModelCatalog.EMBEDDING).absolutePath,
            numThreads = threads,
        ),
        clustering = FastClusteringConfig(
            numClusters = if (numSpeakers > 0) numSpeakers else -1,
            // an 18 deutschen Testszenarien abgestimmt (siehe scripts/bench)
            threshold = ModelCatalog.CLUSTER_THRESHOLD,
        ),
        minDurationOn = 0.3f,
        minDurationOff = 0.5f,
    )

    /**
     * Fasst Abschnitte zusammen und teilt zu lange (Whisper verarbeitet max. 30 s).
     * Sprecher-IDs werden nach erstem Auftreten neu nummeriert (0, 1, 2 …).
     */
    fun planChunks(turns: List<Turn>, samples: FloatArray): List<Turn> = planChunks(turns, FloatAudio(samples))

    fun planChunks(turns: List<Turn>, samples: Audio16k): List<Turn> {
        val totalSec = samples.size / sampleRate.toFloat()
        if (turns.isEmpty()) {
            return splitLong(Turn(0f, totalSec, 0), samples)
        }
        val merged = mutableListOf<Turn>()
        for (raw in turns) {
            val last = merged.lastOrNull()
            // Überlappungen abschneiden, damit kein Audio doppelt transkribiert wird
            val t = if (last != null && raw.start < last.end && raw.speaker != last.speaker)
                raw.copy(start = last.end) else raw
            if (t.end - t.start <= 0f) continue
            if (last != null && last.speaker == t.speaker && t.start - last.end < 1.0f) {
                merged[merged.size - 1] = last.copy(end = max(last.end, t.end))
            } else if (last != null && t.end <= last.end) {
                continue   // vollständig überlappt
            } else {
                merged += t
            }
        }
        // Mini-Abschnitte (< 0,6 s) dem Nachbarn zuschlagen
        val cleaned = mutableListOf<Turn>()
        for (t in merged) {
            if (t.end - t.start < 0.6f && cleaned.isNotEmpty()) {
                val prev = cleaned.last()
                cleaned[cleaned.size - 1] = prev.copy(end = max(prev.end, t.end))
            } else cleaned += t
        }
        val remap = LinkedHashMap<Int, Int>()
        return cleaned.flatMap { t ->
            val id = remap.getOrPut(t.speaker) { remap.size }
            splitLong(t.copy(speaker = id), samples)
        }
    }

    /**
     * Nach [planChunks]: Nachhall schätzen und Sprecher mit nahen Stimm-Mittelwerten oder Kleinstsprecher
     * zusammenlegen ([SpeakerMerge], wie pc/pkpc/transcribe.consolidate). Nie unter [minSpeakers]; bei einem
     * Fehler bleiben die Abschnitte, wie sie sind. [lastMerge] beschreibt das Ergebnis (für den Bericht).
     */
    fun consolidate(samples: Audio16k, chunks: List<Turn>, minSpeakers: Int = 0): List<Turn> {
        if (chunks.map { it.speaker }.distinct().size < 2) return chunks
        return runCatching {
            val (rt, flanks) = SpeakerMerge.hall(samples)
            val h = SpeakerMerge.strength(rt, flanks)
            val gain = AudioLevel.gain(samples)
            val turns = chunks.map { SpeakerMerge.Turn(it.start.toDouble(), it.end.toDouble(), it.speaker) }
            val (out, plan) = SpeakerEmbedder(threads, ModelCatalog.EMBEDDING).use { emb ->
                SpeakerMerge.consolidate(turns, { a, b ->
                    val ia = (a * sampleRate).toInt().coerceIn(0, samples.size)
                    val ib = (b * sampleRate).toInt().coerceIn(ia, samples.size)
                    if (ib - ia < sampleRate) null else emb.embed(AudioLevel.applyGain(samples.floats(ia, ib), gain))
                }, h, minSpeakers)
            }
            lastMerge = "Nachhall %.2f s (%d Flanken), Hall %.2f, %d → %d Sprecher".format(java.util.Locale.ROOT,
                rt, flanks, h, chunks.map { it.speaker }.distinct().size, out.map { it.speaker }.distinct().size)
            if (plan.isEmpty()) chunks else out.mapIndexed { i, t -> chunks[i].copy(speaker = t.speaker) }
        }.onFailure { android.util.Log.w("ProtokollKI", "Sprecher zusammenlegen übersprungen: $it") }.getOrDefault(chunks)
    }

    /** Ergebnis von [consolidate] (Nachhall, Sprecher vorher/nachher), leer wenn nicht gelaufen. */
    var lastMerge: String = ""
        private set

    private fun splitLong(t: Turn, samples: Audio16k): List<Turn> {
        val out = mutableListOf<Turn>()
        var start = t.start
        while (t.end - start > 28f) {
            // leisesten Punkt zwischen 18 und 26 s suchen
            val cut = quietestPoint(samples, start + 18f, start + 26f)
            out += Turn(start, cut, t.speaker)
            start = cut
        }
        out += Turn(start, t.end, t.speaker)
        return out
    }

    private fun quietestPoint(samples: Audio16k, fromSec: Float, toSec: Float): Float =
        TokenAlign.quietestPoint(samples, fromSec, toSec)

    fun transcribe(
        samples: FloatArray,
        chunks: List<Turn>,
        onProgress: (done: Int, total: Int, partial: List<Segment>) -> Boolean,
    ): List<Segment> = transcribe(FloatAudio(samples), chunks, onProgress)

    fun transcribe(
        samples: Audio16k,
        chunks: List<Turn>,
        onProgress: (done: Int, total: Int, partial: List<Segment>) -> Boolean,
    ): List<Segment> {
        if (set.whisperPrefix == "parakeet") return transcribeParakeet(samples, chunks, onProgress)
        val prefix = set.whisperPrefix
        val config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = ModelManager.file("$prefix-encoder.int8.onnx").absolutePath,
                    decoder = ModelManager.file("$prefix-decoder.int8.onnx").absolutePath,
                    language = language,
                    task = "transcribe",
                    tailPaddings = 1000,
                ),
                tokens = ModelManager.file("$prefix-tokens.txt").absolutePath,
                numThreads = threads,
                modelType = "whisper",
            ),
            decodingMethod = "greedy_search",
        )
        // Pegelangleich wie bei der Sprechererkennung (leise Aufnahmen), je Abschnitt ohne zweite Kopie
        val gain = AudioLevel.gain(samples)
        val recognizer = OfflineRecognizer(config = config)
        val segments = mutableListOf<Segment>()
        try {
            for ((i, c) in chunks.withIndex()) {
                val a = (c.start * sampleRate).toInt().coerceIn(0, samples.size)
                val b = (c.end * sampleRate).toInt().coerceIn(a, samples.size)
                if (b - a >= sampleRate / 4) {
                    val stream = recognizer.createStream()
                    try {
                        // Standard sind 6 Token je Sekunde: arabischer und kyrillischer Text braucht mehr, sonst
                        // bricht der Satz mitten ab (Messung scripts/bench/sprachen_bench.py)
                        runCatching { stream.setOption("max_tokens_per_second", WHISPER_TOKENS_PER_SECOND) }
                        stream.acceptWaveform(AudioLevel.applyGain(samples.floats(a, b), gain), sampleRate)
                        recognizer.decode(stream)
                        val text = TextCleanup.clean(recognizer.getResult(stream).text)
                        if (text.isNotEmpty() && !TextCleanup.isHallucination(text, b - a)) {
                            val last = segments.lastOrNull()
                            // gleicher Sprecher direkt danach (geteilter Abschnitt): anhängen
                            if (last != null && last.speakerId == c.speaker && c.start - last.end < 0.3f) {
                                segments[segments.size - 1] =
                                    last.copy(end = c.end, text = last.text + " " + text)
                            } else {
                                segments += Segment(c.speaker, c.start, c.end, text)
                            }
                        }
                    } finally {
                        stream.release()
                    }
                }
                if (!onProgress(i + 1, chunks.size, segments)) break
            }
        } finally {
            recognizer.release()
        }
        return segments
    }

    /**
     * Parakeet: verarbeitet die Aufnahme in Fenstern bis 25 s (an leisen Stellen geschnitten) und
     * ordnet jedes Wort über seinen Zeitstempel dem Sprecher zu. [chunks] liefert die Sprecher-
     * abschnitte (bereits nummeriert wie die Sprecherliste und die Stimmprofile).
     */
    private fun transcribeParakeet(
        samples: Audio16k,
        chunks: List<Turn>,
        onProgress: (done: Int, total: Int, partial: List<Segment>) -> Boolean,
    ): List<Segment> {
        val totalSec = samples.size / sampleRate.toFloat()
        // Nur Fenster mit Sprache (laut Sprechererkennung) verarbeiten
        // Nicht deutsche Besprechungen: je Sprecherabschnitt ein Fenster (in festen 15–25-s-Fenstern ließ die
        // Erkennung bei Englisch ganze Sätze anderer Stimmen aus), überlappende Abschnitte gemeinsam.
        // Deutsch bleibt bei festen Fenstern (die Live-Mitschrift bildet genau diese): Messung 03.12. auf 27
        // deutschen Testszenarien mit Lückennachprüfung, ohne das unbrauchbare Fernmikrofon+Hall+Lärm (84–94 %):
        // feste Fenster 15,1 % Wortfehler, je Sprecherabschnitt 15,5 % (normale Besprechungen 6,8 % → 6,7 %,
        // Durcheinander 15,9 % → 24,9 %, kurze Fenster einzelner Stimmen kippten bei Straßenlärm ins Englische),
        // Pausenfenster mit Neuschnitt bei Sprecherwechsel (live berechenbar) 15,3–16,4 %. Ohne die
        // Lückennachprüfung war der Gewinn je Sprecherabschnitt deutlich (7,8 % → 5,8 %); sie holt die
        // ausgelassenen Sätze inzwischen schon in den festen Fenstern zurück (scripts/bench/fenster_bench.py).
        val quietest = { a: Float, b: Float -> quietestPoint(samples, a, b) }
        val windows = if (language != "de" && chunks.isNotEmpty()) {
            TokenAlign.turnWindows(TokenAlign.joinOverlapping(chunks), totalSec, quietest = quietest)
        } else TokenAlign.windows(totalSec, quietest = quietest)
            .filter { (a, b) -> chunks.isEmpty() || chunks.any { it.end > a && it.start < b } }
        // Pegelangleich wie bei der Sprechererkennung: leise Aufnahmen (Fernmikrofon) ergaben sonst fast
        // nur Fehler oder leeren Text (Messung: 91 % → 73 % Wortfehler bei -35 dBFS). Je Fenster, damit
        // bei langen Aufnahmen keine zweite Kopie der ganzen Aufnahme im Speicher liegt.
        val gain = AudioLevel.gain(samples)
        // Für die Erkennung gerastert, damit die Live-Mitschrift dieselbe Verstärkung trifft (siehe rasterGain)
        val asrGain = AudioLevel.rasterGain(gain)
        // Erkenner erst laden, wenn ein Fenster nicht aus der Live-Mitschrift kommt (spart bei
        // vollständiger Live-Mitschrift das Laden des Modells ganz)
        var recognizer: OfflineRecognizer? = null
        val words = mutableListOf<TokenAlign.Word>()
        var segments: List<Segment> = emptyList()
        var stopped = false
        val live = live
        var reused = 0
        windowCount = windows.size
        try {
            for ((i, w) in windows.withIndex()) {
                val a = (w.first * sampleRate).toInt().coerceIn(0, samples.size)
                val b = (w.second * sampleRate).toInt().coerceIn(a, samples.size)
                val raw = samples.floats(a, b)
                val hash = if (live != null || onFreshWindow != null) LiveWords.hash(raw) else 0L
                val fromLive = live?.find(w.first, w.second, asrGain, hash)
                    ?: if (liveOnly) live?.findBounds(w.first, w.second) else null
                val rec = { recognizer ?: parakeetRecognizer(threads).also { recognizer = it } }
                val found = if (fromLive != null) {
                    reused++
                    fromLive.words
                } else if (liveOnly) {
                    emptyList()
                } else {
                    recognizeWindow(rec(), raw, asrGain, w.first).also { ws ->
                        onFreshWindow?.let { cb -> runCatching { cb(LiveWords.Window(w.first, w.second, asrGain, hash, ws)) } }
                    }
                }
                words += if (liveOnly) found else hearNamesAgain(found, samples, asrGain, rec)
                segments = TokenAlign.segments(words, chunks, renumber = false)
                    .map { it.copy(text = TextCleanup.clean(it.text)) }
                    .filter { it.text.isNotEmpty() }
                if (!onProgress(i + 1, windows.size, segments)) { stopped = true; break }
            }
        } finally {
            recognizer?.release()
        }
        liveReused = reused
        lastWords = words.toList()
        if (live != null && !liveOnly) Timing.report("live_fenster", "Verstärkung $asrGain, " +
            windows.joinToString(" ") { "%.2f-%.2f".format(java.util.Locale.ROOT, it.first, it.second) })
        if (live != null && !liveOnly) Timing.report("live", "wiederverwendet $reused von ${windows.size} Fenstern")
        // Nachclustering: jeder Satz zum ähnlichsten Sprecher (behebt Verwechslung ähnlicher Stimmen)
        if (!stopped && words.isNotEmpty() && chunks.map { it.speaker }.distinct().size >= 2) {
            runCatching {
                // Audio je Satz aus der (ggf. eingeblendeten) Aufnahme holen, nie die ganze Aufnahme
                SpeakerEmbedder(threads, ModelCatalog.EMBEDDING).use { embedder ->
                    val spk = TokenAlign.refineSpeakers(words, chunks, embed = { from, to ->
                        val a = (from * sampleRate).toInt().coerceIn(0, samples.size)
                        val b = (to * sampleRate).toInt().coerceIn(a, samples.size)
                        if (b - a < sampleRate) null
                        else embedder.embed(AudioLevel.applyGain(samples.floats(a, b), gain))
                    }, minSpeakers = expectedSpeakers)
                    segments = TokenAlign.segments(words, chunks, renumber = false, speakers = spk)
                        .map { it.copy(text = TextCleanup.clean(it.text)) }
                        .filter { it.text.isNotEmpty() }
                }
            }.onFailure { android.util.Log.w("ProtokollKI", "Nachclustering übersprungen: $it") }
        }
        return segments
    }

    /** Je unbekanntem Wort nach „Herr/Frau“: Zahl erfolgloser Versuche (begrenzt den Aufwand bei fremden Namen). */
    private val nameTries = HashMap<String, Int>()

    /** Siehe [names]: unbekannte Namen nach „Herr/Frau“ mit anderem Ausschnitt nachhören. */
    private fun hearNamesAgain(
        found: List<TokenAlign.Word>, samples: Audio16k, gain: Float, rec: () -> OfflineRecognizer,
    ): List<TokenAlign.Word> {
        if (names.isEmpty()) return found
        var out = found
        // von hinten, damit Ersetzungen die Indizes davor nicht verschieben
        for (idx in TokenAlign.unknownAddressed(found) { Vocabulary.nameFor(it, names) != null }.reversed()) {
            val key = out[idx].text.lowercase()
            if ((nameTries[key] ?: 0) >= 2) continue
            val fixed = TokenAlign.contextPieces(out, idx).firstNotNullOfOrNull { (from, to) ->
                val a = (from * sampleRate).toInt().coerceIn(0, samples.size)
                val b = (to * sampleRate).toInt().coerceIn(a, samples.size)
                val heard = recognizeWindow(rec(), samples.floats(a, b), gain, a / sampleRate.toFloat())
                TokenAlign.nameFromSecondHearing(out, idx, heard) { Vocabulary.nameFor(it, names) }
            }
            if (fixed != null) out = fixed else nameTries[key] = (nameTries[key] ?: 0) + 1
        }
        return out
    }

    companion object {
        /** Höchstzahl Whisper-Token je Sekunde Audio (sherpa-onnx-Standard 6 schneidet Arabisch/Russisch ab). */
        const val WHISPER_TOKENS_PER_SECOND = "20"

        /**
         * Gesprochene Sprache mit dem Sprachpaket ([prefix]) bestimmen: bis 30 s Sprache aus den ersten
         * Sprecherabschnitten. Sprachcode ("de", "tr" …) oder null, wenn nichts zu hören ist.
         * Messung: alle Testsprachen richtig erkannt (scripts/bench/sprachen_bench.py, small-auto).
         */
        fun identifyLanguage(prefix: String, samples: Audio16k, chunks: List<Turn>, threads: Int): String? =
            LanguageIdSession(prefix, threads).use { lid ->
                lid.identify(samples, AudioLevel.gain(samples), LanguageId.speechPieces(chunks.map { it.start to it.end }, 30f))
            }

        /**
         * Parakeet-Erkenner (gemeinsam für die Verarbeitung und die Live-Mitschrift: gleiche Einstellungen).
         * [provider]: Ausführung in ONNX Runtime, "cpu" (Standard) oder z. B. "nnapi" (nur Messung, RealDeviceTest).
         */
        fun parakeetRecognizer(threads: Int, provider: String = "cpu"): OfflineRecognizer = OfflineRecognizer(
            config = OfflineRecognizerConfig(
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = ModelManager.file("parakeet-encoder.int8.onnx").absolutePath,
                        decoder = ModelManager.file("parakeet-decoder.int8.onnx").absolutePath,
                        joiner = ModelManager.file("parakeet-joiner.int8.onnx").absolutePath,
                    ),
                    tokens = ModelManager.file("parakeet-tokens.txt").absolutePath,
                    numThreads = threads,
                    provider = provider,
                    modelType = "nemo_transducer",
                ),
                decodingMethod = "greedy_search",
            ),
        )

        /**
         * Erkennt ein Fenster ([raw] = Samples ab [offset] s, vor der Verstärkung; wird verstärkt, also verändert).
         * Wörter mit Zeitstempeln der ganzen Aufnahme. Unter 0,25 s: keine Wörter.
         *
         * Das Modell lässt in langen Fenstern gelegentlich einen ganzen Satz aus (Testszenario: „Dann vereinbaren
         * wir: Frau Schmidt beantragt …“ fehlte je nach Pegel). Wortlose Lücken, in denen gesprochen wird, werden
         * darum einzeln noch einmal erkannt ([TokenAlign.silentGaps], [TokenAlign.fillGap]). Messung 02.12. auf
         * 19 Testszenarien: Wortfehler 18,3 % → 16,4 % (Durcheinander-Reden 34 % → 14 %), Rechenzeit +12 %;
         * schlechter nur Fernmikrofon (43,6 % → 45,3 %) und Vereinssitzung (8,4 % → 10,1 %). Mehr Rand um die
         * Lücke (1 s, 2 s) erkannte insgesamt schlechter (17,2 %, 17,0 %).
         */
        fun recognizeWindow(rec: OfflineRecognizer, raw: FloatArray, gain: Float, offset: Float): List<TokenAlign.Word> {
            if (raw.size < 16000 / 4) return emptyList()
            val samples = AudioLevel.applyGain(raw, gain)
            var words = decode(rec, samples, offset)
            for (gap in TokenAlign.silentGaps(words, offset, offset + samples.size / 16000f)) {
                val a = ((gap.first - offset) * 16000).toInt()
                val b = ((gap.second - offset) * 16000).toInt()
                if (AudioLevel.speechSeconds(samples, a, b) < TokenAlign.GAP_SPEECH) continue
                val pa = (a - (TokenAlign.GAP_PAD * 16000).toInt()).coerceAtLeast(0)
                val pb = (b + (TokenAlign.GAP_PAD * 16000).toInt()).coerceAtMost(samples.size)
                if (pb - pa < 16000 / 4) continue
                words = TokenAlign.fillGap(words, gap, decode(rec, samples.copyOfRange(pa, pb), offset + pa / 16000f))
            }
            return words
        }

        private fun decode(rec: OfflineRecognizer, samples: FloatArray, offset: Float): List<TokenAlign.Word> {
            val stream = rec.createStream()
            try {
                stream.acceptWaveform(samples, 16000)
                rec.decode(stream)
                val r = rec.getResult(stream)
                return TokenAlign.words(r.tokens, r.timestamps, r.durations, offset)
            } finally {
                stream.release()
            }
        }
    }
}

/** Spracherkennung des Sprachpakets für mehrere Prüfstellen (ein geladenes Modell). */
class LanguageIdSession(prefix: String, threads: Int) : AutoCloseable {
    private val lid = com.k2fsa.sherpa.onnx.SpokenLanguageIdentification(
        config = com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationConfig(
            whisper = com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationWhisperConfig(
                encoder = ModelManager.file("$prefix-encoder.int8.onnx").absolutePath,
                decoder = ModelManager.file("$prefix-decoder.int8.onnx").absolutePath,
            ),
            numThreads = threads,
        ),
    )

    /** Sprache der aneinandergehängten Ausschnitte [pieces] (Sekunden); null unter 1 s Sprache. */
    fun identify(samples: Audio16k, gain: Float, pieces: List<Pair<Float, Float>>): String? {
        val buf = ArrayList<FloatArray>()
        for ((from, to) in pieces) {
            val a = (from * 16000).toInt().coerceIn(0, samples.size)
            val b = (to * 16000).toInt().coerceIn(a, samples.size)
            if (b > a) buf += AudioLevel.applyGain(samples.floats(a, b), gain)
        }
        val all = FloatArray(buf.sumOf { it.size }.coerceAtMost(30 * 16000))
        var o = 0
        for (p in buf) {
            if (o >= all.size) break
            val n = minOf(p.size, all.size - o)
            p.copyInto(all, o, 0, n); o += n
        }
        if (all.size < 16000) return null
        val stream = lid.createStream()
        try {
            stream.acceptWaveform(all, 16000)
            return lid.compute(stream).trim().lowercase().ifEmpty { null }
        } finally {
            stream.release()
        }
    }

    override fun close() = lid.release()
}

/** Auswahl der Audiostellen für die Spracherkennung (rein, testbar). */
object LanguageId {
    /** Sprecherabschnitte von vorn, bis zusammen [maxSec] Sekunden erreicht sind (der letzte gekürzt). */
    fun speechPieces(turns: List<Pair<Float, Float>>, maxSec: Float): List<Pair<Float, Float>> {
        val out = mutableListOf<Pair<Float, Float>>()
        var left = maxSec
        for ((a, b) in turns.sortedBy { it.first }) {
            if (left <= 0f) break
            val len = (b - a).coerceAtLeast(0f)
            if (len < 0.3f) continue
            val take = minOf(len, left)
            out += a to a + take
            left -= take
        }
        return out
    }
}

object TextCleanup {
    // Whisper-Halluzinationen bei Stille/Rauschen (P2026-12-32), gleiche Regel wie pkpc/transcribe.py und Align.swift:
    // eindeutige Floskeln als Teilstück (nur kurzer Abschnitt); Sendernamen, „Musik“, „Copyright“ nur als ganzes
    // Wort und nur, wenn sonst (fast) nichts im Abschnitt steht. Vorher flogen „Herr Gerhard ist krank.“ (ard),
    // „Musiktherapie“ oder „Das Copyright der Fotos …“ ganz aus dem Transkript.
    private val hallucinations = listOf(
        "vielen dank fürs zuschauen", "vielen dank für's zuschauen", "danke fürs zuschauen",
        "amara.org", "untertitel im auftrag", "untertitel der amara",
        "untertitelung im auftrag", "abonniert den kanal", "kanal abonnieren", "♪",
        "altyazı", "abone ol", "субтитры", "продолжение следует", "дякую за перегляд",
        "napisy stworzone", "napisy wykonane", "اشتركوا في القناة", "ترجمة نانسي",
    )
    private val halluWords = setOf("untertitel", "untertitelung", "musik", "copyright", "ard", "zdf", "wdr", "swr",
        "ndr", "mdr", "rbb")
    // nur am Anfang eines kurzen Abschnitts (≤ 6 Wörter), P2026-12-54
    private val halluStart = listOf("untertitel von ", "untertitelung des ", "untertitelung von ")
    private val halluFill = halluWords + setOf("bis", "zum", "nächsten", "mal", "im", "auftrag", "des", "der", "und",
        "von", "vielen", "dank", "danke")

    private fun words(t: String): List<String> =
        t.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }

    // Einmal übersetzt: clean() läuft bei langen Aufnahmen hunderttausendfach
    private val whitespace = Regex("\\s+")
    private val noise = Regex("\\[.*?]|\\(.*?(Musik|Applaus|Lachen).*?\\)", RegexOption.IGNORE_CASE)

    fun clean(raw: String): String =
        raw.replace(whitespace, " ")
            .replace(noise, "")
            .trim()

    fun isHallucination(text: String, nSamples: Int): Boolean {
        val t = text.lowercase()
        val seconds = nSamples / 16000f
        if (hallucinations.any { t.contains(it) } && (t.length < 80 || seconds < 4f)) return true
        val ws = t.split(" ").filter { it.isNotBlank() }
        if (halluStart.any { t.trim().startsWith(it) } && ws.size <= 6) return true
        val toks = words(t)
        // nur wenn sonst nichts im Abschnitt steht: „Musik machen.“ bleibt (P2026-12-54)
        if (toks.any { it in halluWords } || t.contains("bis zum nächsten mal")) {
            val rest = toks.filter { it !in halluFill && !it.all(Char::isDigit) }
            if (rest.isEmpty()) return true
        }
        // Endlos-Wiederholungen ("ja ja ja ja ...")
        if (ws.size >= 8 && ws.toSet().size <= 2) return true
        return false
    }
}

/**
 * Fortschritts-Callback für sherpa-onnx. Die native Seite sucht per JNI exakt die Methode
 * `invoke(IIJ)Ljava/lang/Integer;`. Ein Kotlin-Lambda hat nur `invoke(Object, Object, Object)`
 * und führt zum Absturz ("JNI DETECTED ERROR"). Diese Klasse erzeugt die passende Signatur
 * (geprüft mit javap: `public java.lang.Integer invoke(int, int, long)`).
 */
class DiarizationCallback(private val onProgress: (Float) -> Boolean) : (Int, Int, Long) -> Int {
    override fun invoke(done: Int, total: Int, arg: Long): Int =
        if (onProgress(if (total > 0) done.toFloat() / total else 0f)) 0 else 1
}

/**
 * Freie Whisper-Erkennung eines Ausschnitts mit fest eingestellter Sprache (sherpa-onnx, Modelldateien
 * „<prefix>-encoder.int8.onnx“ usw.), für die Neuerkennung von Sätzen mit englischen Ausrutschern
 * ([FachNachpruefung.FreiErkenner]). Wird erst beim ersten Satz geladen.
 */
class FreiWhisper(prefix: String, threads: Int, language: String = "de") : FachNachpruefung.FreiErkenner {
    private val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
        modelConfig = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = ModelManager.file("$prefix-encoder.int8.onnx").absolutePath,
                decoder = ModelManager.file("$prefix-decoder.int8.onnx").absolutePath,
                language = language,
                task = "transcribe",
                tailPaddings = 1000,
            ),
            tokens = ModelManager.file("$prefix-tokens.txt").absolutePath,
            numThreads = threads,
            modelType = "whisper",
        ),
        decodingMethod = "greedy_search",
    ))

    override fun text(clip: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(clip, 16000)
            recognizer.decode(stream)
            val t = TextCleanup.clean(recognizer.getResult(stream).text)
            return if (t.isEmpty() || TextCleanup.isHallucination(t, clip.size)) "" else t
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()
}
