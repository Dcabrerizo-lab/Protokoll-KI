package de.protokollki.engine

import de.protokollki.audio.Audio16k
import de.protokollki.audio.FloatAudio
import de.protokollki.audio.GrowingWavAudio
import de.protokollki.audio.MappedPcm16Audio
import de.protokollki.audio.WavWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Live-Mitschrift: Fenster während der Aufnahme müssen exakt die späteren Fenster sein, die
 * Verstärkung am Ende exakt die der Verarbeitung, und übernommen wird nur, was wirklich passt.
 */
class LiveWordsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ Testaudio

    /** „Sprache“ (Töne wechselnder Lautstärke) mit Pausen an zufälligen Stellen, dazu leises Rauschen. */
    private fun speechLike(seconds: Int, seed: Int, level: (Float) -> Float = { 0.1f }): ShortArray {
        val rnd = Random(seed)
        val out = ShortArray(seconds * 16000)
        var i = 0
        while (i < out.size) {
            val talk = (16000 * (1.5 + rnd.nextDouble() * 6)).toInt()
            val pause = (16000 * (0.1 + rnd.nextDouble() * 0.8)).toInt()
            val f = 150 + rnd.nextInt(250)
            for (k in 0 until talk) {
                if (i >= out.size) break
                val t = i / 16000f
                val v = level(t) * sin(2 * PI * f * k / 16000).toFloat() + (rnd.nextFloat() - 0.5f) * 0.002f
                out[i++] = (v.coerceIn(-1f, 1f) * 32767).toInt().toShort()
            }
            for (k in 0 until pause) {
                if (i >= out.size) break
                out[i++] = ((rnd.nextFloat() - 0.5f) * 0.002f * 32767).toInt().toShort()
            }
        }
        return out
    }

    /** Erkennung, die nur vom Eingang abhängt (wie Parakeet): gleiche Samples + gleiche Verstärkung = gleiche Wörter. */
    private fun fakeRecognize(raw: FloatArray, gain: Float, offset: Float): List<TokenAlign.Word> {
        val h = LiveWords.hash(raw) xor gain.toBits().toLong()
        return List(3) { k -> TokenAlign.Word("w${(h ushr (k * 8)) and 0xFF}", offset + k, offset + k + 0.5f) }
    }

    /**
     * Simuliert die Aufnahme: schreibt [pcm] in Stücken zufälliger Größe (wie WavWriter mit Flush), lässt
     * zwischendurch die Live-Mitschrift laufen ([stepsPerChunk] Fenster je Stück) und am Ende alles nach.
     * Gibt die Live-Daten und die fertige Datei zurück.
     */
    private fun simulateRecording(pcm: ShortArray, seed: Int, stepsPerChunk: Int = 1, finishLive: Boolean = true,
                                  stableSamples: Int = 60 * 16000): Pair<LiveWords.Data, File> {
        val f = File(tmp.root, "rec-$seed.wav")
        val rnd = Random(seed)
        val levels = LiveWords.LevelTracker()
        val planner = LiveWords.Planner(stableSamples)
        WavWriter(f).use { w ->
            // Der Header steht sofort auf der Platte (WavWriter), die Datei ist also gleich lesbar
            GrowingWavAudio(f).use { live ->
                var pos = 0
                while (pos < pcm.size) {
                    val n = minOf(pcm.size - pos, 1600 * (1 + rnd.nextInt(30)))
                    w.write(pcm.copyOfRange(pos, pos + n), n)
                    w.flush()
                    pos += n
                    val view = live.limited(live.refresh())
                    levels.update(view)
                    repeat(stepsPerChunk) {
                        val g = levels.gain()
                        val job = planner.next(view, false, g) ?: return@repeat
                        val a = (job.start * 16000).toInt(); val b = (job.end * 16000).toInt()
                        val raw = view.floats(a, b)
                        planner.done(job, LiveWords.Window(job.start, job.end, g, LiveWords.hash(raw), fakeRecognize(raw.copyOf(), g, job.start)))
                    }
                }
            }
        }
        if (finishLive) {
            // Nachlauf nach dem Beenden: Datei ist geschlossen, Länge endgültig
            GrowingWavAudio(f).use { live ->
                val view = live.limited(live.refresh())
                levels.update(view)
                while (true) {
                    val g = levels.gain()
                    val job = planner.next(view, true, g) ?: break
                    val a = (job.start * 16000).toInt(); val b = (job.end * 16000).toInt().coerceAtMost(view.size)
                    val raw = view.floats(a, b)
                    planner.done(job, LiveWords.Window(job.start, job.end, g, LiveWords.hash(raw), fakeRecognize(raw.copyOf(), g, job.start)))
                }
            }
        }
        return LiveWords.Data("m", planner.windows.toList()) to f
    }

    /** Wie Transcriber.transcribeParakeet: Fenster der fertigen Aufnahme, übernehmen oder neu erkennen. */
    private fun finalRun(audio: Audio16k, live: LiveWords.Data?): Triple<List<TokenAlign.Word>, Int, Int> {
        val windows = TokenAlign.windows(audio.durationSec) { a, b -> TokenAlign.quietestPoint(audio, a, b) }
        val gain = AudioLevel.rasterGain(AudioLevel.gain(audio))
        val lookup = live?.let { LiveWords.Lookup(it) }
        val words = mutableListOf<TokenAlign.Word>()
        var reused = 0
        for (w in windows) {
            val a = (w.first * 16000).toInt().coerceIn(0, audio.size)
            val b = (w.second * 16000).toInt().coerceIn(a, audio.size)
            val raw = audio.floats(a, b)
            val hit = lookup?.find(w.first, w.second, gain, LiveWords.hash(raw))
            if (hit != null) { words += hit.words; reused++ } else words += fakeRecognize(raw, gain, w.first)
        }
        return Triple(words, reused, windows.size)
    }

    // ------------------------------------------------------------------ Fenster und Verstärkung

    @Test
    fun liveWindows_equalFinalWindows_forManyLengthsAndChunkings() {
        val base = speechLike(200, seed = 1)
        for (seed in 0 until 25) {
            // Längen so gestreut, dass auch das Fensterende knapp über 25 s nach dem letzten Schnitt vorkommt
            val len = 16000 * 20 + Random(seed).nextInt(base.size - 16000 * 20)
            val pcm = base.copyOf(len)
            val (live, f) = simulateRecording(pcm, seed)
            MappedPcm16Audio.open(f.path, File(tmp.root, "s")).use { audio ->
                val expected = TokenAlign.windows(audio.durationSec) { a, b -> TokenAlign.quietestPoint(audio, a, b) }
                assertEquals("Länge $len", expected, live.windows.map { it.start to it.end })
                val (words, reused, total) = finalRun(audio, live)
                assertEquals("alle Fenster übernommen (Länge $len)", total, reused)
                assertEquals("identisch zum Lauf ohne Live-Mitschrift", finalRun(audio, null).first, words)
            }
        }
    }

    @Test
    fun levelTracker_equalsAudioLevelGain_exactly() {
        val pcm = speechLike(90, seed = 7) { t -> if (t < 30) 0.01f else 0.2f }
        val f = File(tmp.root, "g.wav")
        WavWriter(f).use { it.write(pcm, pcm.size) }
        MappedPcm16Audio.open(f.path, File(tmp.root, "s")).use { mapped ->
            GrowingWavAudio(f).use { g ->
                val t = LiveWords.LevelTracker()
                // in Teilen nachführen
                t.update(g.limited(12_345)); t.update(g.limited(400_001)); t.update(g.limited(g.size))
                assertEquals(AudioLevel.rasterGain(AudioLevel.gain(mapped)), t.gain())
                assertEquals(AudioLevel.gain(mapped), AudioLevel.gainFromFrameRms(
                    FloatArray(t.frames) { i -> AudioLevel.frameRms(mapped.floats(i * 400, i * 400 + 400), 0) }, t.frames))
                // gleiche Samples wie über das Memory-Mapping
                assertEquals(LiveWords.hash(mapped.floats(1000, 50_000)), LiveWords.hash(g.floats(1000, 50_000)))
            }
        }
    }

    @Test
    fun gainDrift_earlyWindowsAreRedone_soEverythingMatchesAtTheEnd() {
        // Erst leise, dann laut: die frühe Schätzung liegt mehrere dB daneben
        val pcm = speechLike(240, seed = 3) { t -> if (t < 60) 0.01f else 0.15f }
        val (live, f) = simulateRecording(pcm, 3, stepsPerChunk = 3, stableSamples = 10 * 16000)
        MappedPcm16Audio.open(f.path, File(tmp.root, "s")).use { audio ->
            val (words, reused, total) = finalRun(audio, live)
            assertEquals(total, reused)
            assertEquals(finalRun(audio, null).first, words)
        }
    }

    @Test
    fun withoutNachlauf_onlyFinishedWindowsWithSameGainAreReused_resultStillIdentical() {
        val pcm = speechLike(150, seed = 5) { t -> if (t < 40) 0.02f else 0.12f }
        val (live, f) = simulateRecording(pcm, 5, finishLive = false)
        MappedPcm16Audio.open(f.path, File(tmp.root, "s")).use { audio ->
            val (words, reused, total) = finalRun(audio, live)
            assertTrue("teilweise übernommen: $reused von $total", reused in 1 until total)
            assertEquals(finalRun(audio, null).first, words)
        }
    }

    @Test
    fun changedAudio_windowIsNotReused() {
        val pcm = speechLike(80, seed = 9)
        val (live, f) = simulateRecording(pcm, 9)
        // Ein Sample im zweiten Fenster ändern (z. B. Datei ersetzt/repariert)
        val second = live.windows[1]
        val idx = ((second.start + 1f) * 16000).toInt()
        java.io.RandomAccessFile(f, "rw").use { it.seek(44L + idx * 2L); it.write(byteArrayOf(0x55, 0x22)) }
        MappedPcm16Audio.open(f.path, File(tmp.root, "s")).use { audio ->
            val (words, reused, total) = finalRun(audio, live)
            assertEquals(total - 1, reused)
            assertEquals(finalRun(audio, null).first, words)
        }
    }

    @Test
    fun truncatedRecording_afterCrash_reusesOnlyWindowsThatStillMatch() {
        // Live hat bis 120 s gesehen, auf der Platte stehen nach dem Absturz nur 100 s
        val pcm = speechLike(120, seed = 11)
        val (live, _) = simulateRecording(pcm, 11, finishLive = false)
        val f = File(tmp.root, "cut.wav")
        WavWriter(f).use { it.write(pcm, 100 * 16000) }
        MappedPcm16Audio.open(f.path, File(tmp.root, "s")).use { audio ->
            val (words, reused, _) = finalRun(audio, live)
            assertTrue(reused >= 1)
            assertEquals(finalRun(audio, null).first, words)
        }
    }

    @Test
    fun planner_waitsUntilWindowIsFinal() {
        val audio = FloatAudio(FloatArray(16000 * 25 + 1600) { 0.1f })
        val p = LiveWords.Planner()
        assertNull("25,1 s reichen noch nicht ganz", p.next(audio, false, 1f))
        val more = FloatAudio(FloatArray(16000 * 25 + 1601) { 0.1f })
        assertNotNull(p.next(more, false, 1f))
        // Nach dem Ende: auch der Rest wird ein Fenster
        val job = p.next(audio, true, 1f)!!
        assertEquals(0f, job.start, 0f)
    }

    // ------------------------------------------------------------------ Abgleich

    private val w = LiveWords.Window(15.25f, 39.9f, 1.2589254f, 42L, listOf(TokenAlign.Word("Hallo", 15.3f, 15.7f)))

    @Test
    fun matches_requiresSameBoundsHashAndGain() {
        assertTrue(LiveWords.matches(w, 15.25f, 39.9f, 1.2589254f, 42L))
        assertTrue(LiveWords.matches(w, 15.2504f, 39.9f, 1.2589254f, 42L))
        assertFalse(LiveWords.matches(w, 15.3f, 39.9f, 1.2589254f, 42L))
        assertFalse(LiveWords.matches(w, 15.25f, 40.1f, 1.2589254f, 42L))
        assertFalse(LiveWords.matches(w, 15.25f, 39.9f, 1.2589254f, 43L))
        assertFalse("andere Rasterstufe", LiveWords.matches(w, 15.25f, 39.9f, 1f, 42L))
        val lookup = LiveWords.Lookup(LiveWords.Data("m", listOf(w)))
        assertEquals(w, lookup.find(15.2501f, 39.9f, 1.2589254f, 42L))
        assertNull(lookup.find(0f, 39.9f, 1.2589254f, 42L))
    }

    /** Vorlauf: gleiche Grenzen genügen (Verstärkung und Prüfsumme egal), andere Grenzen nicht. */
    @Test
    fun findBounds_ignoresGainAndHash() {
        val lookup = LiveWords.Lookup(LiveWords.Data("m", listOf(w)))
        assertNull(lookup.find(15.25f, 39.9f, 1f, 7L))
        assertEquals(w, lookup.findBounds(15.2504f, 39.9f))
        assertNull(lookup.findBounds(15.25f, 40.1f))
        assertNull(lookup.findBounds(0f, 39.9f))
    }

    @Test
    fun rasterGain_stepsOf2dB_andZeroStaysUnamplified() {
        assertEquals(1f, AudioLevel.rasterGain(1f), 0f)
        assertEquals(1f, AudioLevel.rasterGain(1.1f), 0f)        // +0,8 dB
        assertEquals(1.2589f, AudioLevel.rasterGain(1.2f), 1e-3f) // +1,6 dB → +2 dB
        assertEquals(0.7943f, AudioLevel.rasterGain(0.84f), 1e-3f) // −1,5 dB → −2 dB
        assertEquals(100f, AudioLevel.rasterGain(100f), 1e-3f)
        assertEquals(1f, AudioLevel.rasterGain(0f), 0f)
        // nie mehr als 1 dB neben der genauen Verstärkung
        for (g in listOf(0.05f, 0.3f, 0.9f, 2f, 17.5f, 80f)) {
            val db = 20 * kotlin.math.log10(AudioLevel.rasterGain(g) / g)
            assertTrue("$g: $db dB", kotlin.math.abs(db) <= 1.0001f)
        }
    }

    // ------------------------------------------------------------------ JSON und Datei

    @Test
    fun json_roundTripIsExact() {
        val rnd = Random(4)
        val windows = List(5) { i ->
            LiveWords.Window(i * 21.37f, i * 21.37f + 20.05f, 0.7943282f + i, rnd.nextLong(),
                List(20) { k -> TokenAlign.Word("Wort$k äöü „x“ ${'"'}", i * 21.37f + k * 0.0833f, i * 21.37f + k * 0.0833f + 0.04f) })
        }
        val d = LiveWords.Data(LiveWords.PARAKEET_MODEL, windows)
        assertEquals(d, LiveWords.fromJson(LiveWords.toJson(d)))
        assertNull(LiveWords.fromJson("{kaputt"))
        assertNull(LiveWords.fromJson(LiveWords.toJson(d).replace("\"version\":1", "\"version\":99")))
    }

    @Test
    fun file_saveLoadDelete_atomicModelCheckedAndNeverCreatesDirectory() {
        val dir = tmp.newFolder("m1")
        val audio = File(dir, "audio.wav").path
        val d = LiveWords.Data("modell-a", listOf(w))
        assertTrue(LiveWords.save(audio, d))
        assertEquals(d, LiveWords.load(audio, "modell-a"))
        assertNull("anderes Modell", LiveWords.load(audio, "modell-b"))
        assertFalse(File(dir, LiveWords.FILE_NAME + ".tmp").exists())
        // halbe Datei (Absturz) → einfach nichts übernehmen
        File(dir, LiveWords.FILE_NAME).writeText(LiveWords.toJson(d).take(30))
        assertNull(LiveWords.load(audio, "modell-a"))
        LiveWords.delete(audio)
        assertFalse(File(dir, LiveWords.FILE_NAME).exists())
        // Besprechung gelöscht: nichts schreiben, Ordner nicht wieder anlegen
        dir.deleteRecursively()
        assertFalse(LiveWords.save(audio, d))
        assertFalse(dir.exists())
    }
}
