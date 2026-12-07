package de.protokollki.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietDetectorTest {
    /** Gespräch: abwechselnd Sprache ([speech] dBFS) und Pause (Raumrauschen −60 dBFS), 100-ms-Blöcke. */
    private fun feed(d: QuietDetector, speech: Double, seconds: Int) {
        repeat(seconds * 10) { i -> d.addDb(if (i % 10 < 6) speech else -60.0) }
    }

    @Test
    fun normalMeetingIsNotQuiet() {
        val d = QuietDetector(); feed(d, -22.0, 60); assertFalse(d.tooQuiet)
    }

    @Test
    fun farAwayPhoneIsQuietAndRecovers() {
        val d = QuietDetector()
        feed(d, -40.0, 15); assertFalse("erst nach 20 s", d.tooQuiet)
        feed(d, -40.0, 10); assertTrue(d.tooQuiet)
        feed(d, -34.0, 30); assertTrue("Hysterese: knapp lauter reicht nicht", d.tooQuiet)
        feed(d, -24.0, 25); assertFalse(d.tooQuiet)
    }

    @Test
    fun longPauseIsNoAlarm() {
        val d = QuietDetector()
        feed(d, -22.0, 20)
        repeat(600) { d.addDb(-60.0 + (it % 3)) }   // eine Minute Stille
        assertFalse(d.tooQuiet)
    }
}
