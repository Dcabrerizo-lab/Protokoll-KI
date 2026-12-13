package de.protokollki.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2026-12-63: Beim Schreiben des Protokolls blieb der Balken bei rund 60 % stehen („Tokens / Höchstlänge 2600“)
 * und der Schritt „Aufgaben“ schien zu hängen. Jetzt zeitproportionaler Fortschritt mit Restzeit.
 */
class LlmEtaTest {
    private var t = 0L
    private fun eta(expected: Int = 800, hint: Double? = null) = LlmEta(expected, hint) { t }

    @Test
    fun lesenUndSchreibenGebenEhrlicheRestzeit() {
        val e = eta(expected = 800, hint = 10.0)              // 10 Tokens/s schreiben
        e.update(0, 0, 4000)
        t = 10_000; val r = e.update(0, 1000, 4000)           // 100 Tokens/s lesen
        // Rest: 3000/100 = 30 s lesen + 800/10 = 80 s schreiben
        assertEquals(110, r.remainingSec)
        assertEquals(10f / 120f, r.fraction, 0.01f)
        t = 40_000; e.update(0, 4000, 4000)
        e.update(1, 0, 2600)
        t = 60_000; val w = e.update(1, 200, 2600)            // 10 Tokens/s gemessen
        assertEquals(60, w.remainingSec)                       // (800 - 200) / 10
        assertEquals(60f / 120f, w.fraction, 0.01f)
        assertEquals("noch etwa {0} Min." to 1, LlmEta.label(w))
    }

    @Test
    fun ohneTempoKeineRestzeitUndNieRueckwaerts() {
        val e = eta(hint = null)
        val a = e.update(0, 0, 1000)
        assertNull(a.remainingSec)
        assertNull(LlmEta.label(a))
        var last = 0f
        for (i in 1..50) {
            t += 500
            val s = if (i < 20) e.update(0, i * 50, 1000) else e.update(1, (i - 20) * 30, 2600)
            assertTrue("Fortschritt sank bei $i", s.fraction >= last)
            assertTrue(s.fraction < 1f)
            last = s.fraction
        }
    }

    @Test
    fun laengerAlsErwartetHeisstGleichFertigNicht100Prozent() {
        val e = eta(expected = 400, hint = 10.0)
        e.update(1, 0, 2600)
        t = 60_000
        val s = e.update(1, 600, 2600)
        assertTrue(s.almostDone)
        assertNull(s.remainingSec)
        assertTrue(s.fraction in 0.97f..0.99f)
        assertEquals("gleich fertig" to null, LlmEta.label(s))
    }

    @Test
    fun erwarteteLaengeWaechstMitTranskriptUndBleibtUnterDerGrenze() {
        assertEquals(400, LlmEta.expectedAnswer(0, 2600))
        assertEquals(350 + 1000, LlmEta.expectedAnswer(4000, 2600))
        assertEquals(2600, LlmEta.expectedAnswer(100_000, 2600))
        assertEquals(300, LlmEta.expectedAnswer(100, 300))     // Sprachnotiz: kleine Obergrenze
        assertEquals("noch unter 1 Min." to null, LlmEta.label(LlmEta.State(0.5f, 40, false)))
    }

    @Test
    fun schreibtempoWirdFuerDenNaechstenLaufGemerkt() {
        LlmEta.lastWriteRate = null
        val e = eta(expected = 500, hint = null)
        e.update(1, 0, 2600)
        t = 5_000; e.update(1, 60, 2600)
        e.finish()
        assertEquals(12.0, LlmEta.lastWriteRate!!, 0.01)
        LlmEta.lastWriteRate = null
    }
}
