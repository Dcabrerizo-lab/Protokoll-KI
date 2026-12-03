package de.protokollki.engine

import de.protokollki.audio.FloatAudio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpeechEnhancerTest {
    /** Gleiches Signal wie pc/tests/test_enhance.py (Paritätswert 40,0175 dB). */
    private fun signal(): FloatArray {
        val x = FloatArray(48000) { (0.003 * sin(2 * PI * it * 1234 / 16000)).toFloat() }
        for (i in 0 until 16000) x[i] += (0.3 * sin(2 * PI * i * 440 / 16000)).toFloat()
        for (i in 32000 until 40000) x[i] += (0.1 * sin(2 * PI * i * 300 / 16000)).toFloat()
        return x
    }

    @Test fun `stoerabstand wie am pc`() {
        assertEquals(40.0175f, SpeechEnhancer.snrDb(FloatAudio(signal())), 0.01f)
        assertEquals(99f, SpeechEnhancer.snrDb(FloatAudio(FloatArray(1000))), 0f)
        assertFalse(SpeechEnhancer.needed(40f))
        assertTrue(SpeechEnhancer.needed(16f))
    }

    @Test fun `bloecke mit ueberblendung geben jedes sample genau einmal aus`() {
        // 75 s: drei Blöcke; ohne Veränderung muss genau das pegelangeglichene Signal herauskommen
        val n = 16000 * 75
        val x = FloatArray(n) { (0.05 * sin(2 * PI * it * 200 / 16000)).toFloat() }
        val g = AudioLevel.gain(FloatAudio(x))
        val expected = AudioLevel.applyGain(x.copyOf(), g)
        val out = ArrayList<Float>(n)
        var calls = 0
        val ok = SpeechEnhancer.enhance(FloatAudio(x), denoise = { calls++; it }, sink = { y -> y.forEach { out += it } })
        assertTrue(ok)
        assertEquals(3, calls)
        assertEquals(n, out.size)
        assertArrayEquals(expected, out.toFloatArray(), 1e-5f)
    }

    @Test fun `abbruch beendet das entrauschen`() {
        val x = FloatArray(16000 * 70) { (0.05 * sin(2 * PI * it * 200 / 16000)).toFloat() }
        var blocks = 0
        assertFalse(SpeechEnhancer.enhance(FloatAudio(x), denoise = { blocks++; it }, sink = {}, onProgress = { false }))
        assertEquals(1, blocks)
    }
}
