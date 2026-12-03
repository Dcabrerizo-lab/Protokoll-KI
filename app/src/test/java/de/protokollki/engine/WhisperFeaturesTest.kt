package de.protokollki.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Log-Mel und Tokenizer der akustischen Fachbegriff-Nachprüfung gegen die Python-Referenz der Messung
 * (faster-whisper FeatureExtractor, tiktoken; Golden-Dateien aus scripts/bench/fach_handy_golden.py).
 */
class WhisperFeaturesTest {

    private fun res(name: String) = javaClass.classLoader!!.getResource("fach_handy/$name")!!

    private val mel by lazy { JSONObject(res("mel.json").readText()) }

    private fun signal(): FloatArray {
        val pcm = mel.getJSONArray("pcm16")
        return FloatArray(pcm.length()) { pcm.getInt(it) / 32768f }
    }

    private fun assertBlock(expected: JSONArray, actual: FloatArray, nMels: Int, frames: Int, from: Int, tol: Double, what: String) {
        var worst = 0.0
        for (m in 0 until nMels) {
            val row = expected.getJSONArray(m)
            for (j in 0 until row.length()) {
                val d = abs(row.getDouble(j) - actual[m * frames + from + j])
                if (d > worst) worst = d
            }
        }
        assertTrue("$what: größte Abweichung $worst", worst <= tol)
    }

    @Test fun `log mel wie faster-whisper (80 und 128 baender, kurzes und volles fenster)`() {
        val x = signal()
        val cases = mel.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val nMels = c.getInt("n_mels")
            val frames = c.getInt("frames")
            assertEquals(frames, WhisperMel.shortFrames(x.size))
            val short = WhisperMel.logMel(x, nMels, frames)
            assertBlock(c.getJSONArray("short_first20"), short, nMels, frames, 0, 2e-5, "$nMels Anfang")
            assertBlock(c.getJSONArray("short_last10"), short, nMels, frames, frames - 10, 2e-5, "$nMels Ende")
            assertEquals(c.getDouble("short_sum"), short.sumOf { it.toDouble() }, 0.05)
            val full = WhisperMel.logMel(x, nMels, WhisperMel.MAX_FRAMES)
            assertBlock(c.getJSONArray("full_frames_2990_3000"), full, nMels, 3000, 2990, 2e-5, "$nMels volles Fenster")
            // kurzes Fenster = Anfang des vollen Fensters
            for (k in 0 until nMels) for (f in 0 until frames) {
                assertEquals(full[k * 3000 + f], short[k * frames + f], 1e-6f)
            }
            val sums = c.getJSONArray("filter_row_sums")
            val fb = WhisperMel.filters(nMels)
            for (m in 0 until nMels) assertEquals(sums.getDouble(m), fb[m].sumOf { it.toDouble() }, 1e-6)
        }
    }

    @Test fun `kurzes encoder-fenster wie die messung`() {
        assertEquals(150, WhisperMel.shortFrames(8000))
        assertEquals(3000, WhisperMel.shortFrames(480000))
        assertEquals(3000, WhisperMel.shortFrames(1_000_000))
        assertEquals(100, WhisperMel.shortFrames(0))
    }

    @Test fun `tokenizer wie tiktoken`() {
        val tok = res("tokens.txt").openStream().bufferedReader().useLines { WhisperTokenizer(it.toList().asSequence()) }
        val cases = JSONObject(res("tokenizer.json").readText()).getJSONArray("cases")
        assertTrue(cases.length() > 500)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val ids = c.getJSONArray("ids")
            assertArrayEquals("„${c.getString("text")}“", IntArray(ids.length()) { ids.getInt(it) }, tok.encode(c.getString("text")))
        }
    }
}
