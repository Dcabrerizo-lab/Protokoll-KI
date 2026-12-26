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
    fun laengerAlsErwartetHebtSchaetzungAnStattDauerndGleichFertig() {
        // P2026-12-89 (Fable K10a): Wurde die Antwort länger als geschätzt, stand „gleich fertig“ bis zum Ende,
        // auf langsamen Handys minutenlang. Jetzt wird die Schätzung angehoben; „gleich fertig“ erst kurz vor Schluss.
        val e = LlmEta(400, 2.0, max = 2600) { t }
        e.update(1, 0, 2600)
        t = 300_000
        val s = e.update(1, 600, 2600)                 // 2 Tokens/s gemessen, 600 > 400 erwartet
        assertTrue(!s.almostDone)
        assertEquals(60, s.remainingSec)               // angehoben auf 720 → 120 Tokens / 2 Tokens/s
        assertEquals("noch etwa {0} Min." to 1, LlmEta.label(s))
        assertTrue(s.fraction < 0.99f)
        t = 357_000
        val z = e.update(1, 714, 2600)                 // kurz vor der angehobenen Schätzung
        assertTrue(z.almostDone)
        assertEquals("gleich fertig" to null, LlmEta.label(z))
        assertTrue(z.fraction >= s.fraction)
    }

    @Test
    fun anhebenNieUeberDieFesteObergrenze() {
        val e = LlmEta(400, 10.0, max = 500) { t }
        e.update(1, 0, 500)
        t = 49_000
        val s = e.update(1, 490, 500)                  // 10 Tokens/s: Rest höchstens 10 Tokens bis zur Grenze
        assertTrue(s.almostDone)
    }

    @Test
    fun sehrLangeRestzeitWirdGedeckelt() {
        // P2026-12-89 (Fable K10b): Minutenangabe ohne Obergrenze („noch etwa 143 Min.“)
        assertEquals("noch über 60 Min." to null, LlmEta.label(LlmEta.State(0.1f, 3 * 3600, false)))
        assertEquals("noch etwa {0} Min." to 60, LlmEta.label(LlmEta.State(0.1f, 3600, false)))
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
