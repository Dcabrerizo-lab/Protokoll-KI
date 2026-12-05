package de.protokollki.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Live-Sprecher: Sätze bilden, online zuordnen, Profile mit Namen, kurze Sätze erben. */
class LiveSpeakersTest {

    private val rnd = Random(7)
    private val dim = 64

    /** Zufällige Stimme (Einheitsvektor). */
    private fun voice(): FloatArray = VoiceMath.normalize(FloatArray(dim) { rnd.nextFloat() * 2 - 1 })

    /** Stimm-Vektor eines Satzes: Stimme + etwas Rauschen (Kosinus zur Stimme etwa 0,8). */
    private fun noisy(v: FloatArray, noise: Float = 0.08f): FloatArray =
        FloatArray(dim) { v[it] + (rnd.nextFloat() * 2 - 1) * noise }

    private data class Utt(val voice: FloatArray, val text: String, val start: Float, val end: Float)

    /** Wörter eines Satzes gleichmäßig über [start, end) verteilt, letztes Wort mit Punkt. */
    private fun words(u: Utt): List<TokenAlign.Word> {
        val ws = u.text.split(" ")
        val step = (u.end - u.start) / ws.size
        return ws.mapIndexed { i, w ->
            TokenAlign.Word(if (i == ws.size - 1) "$w." else w, u.start + i * step, u.start + (i + 1) * step - 0.02f)
        }
    }

    private fun at(utts: List<Utt>, t: Float) = utts.first { t >= it.start - 0.1f && t <= it.end + 0.1f }

    private fun run(sp: LiveSpeakers, utts: List<Utt>, windowSec: Float = 20f): List<TokenAlign.Word> {
        val all = utts.flatMap { words(it) }
        val end = utts.maxOf { it.end }
        var a = 0f
        while (a < end) {
            val b = a + windowSec
            val w = all.filter { (it.start + it.end) / 2 >= a && (it.start + it.end) / 2 < b }
            sp.addWindow(w, { from, to -> noisy(at(utts, (from + to) / 2).voice) }) { spans ->
                // Stimmprofil-Vektor: Mittel der Stimmen in den Abschnitten
                val v = FloatArray(dim)
                for ((x, y) in spans) { val u = at(utts, (x + y) / 2).voice; for (i in v.indices) v[i] += u[i] }
                noisy(VoiceMath.normalize(v), 0.03f)
            }
            a = b
        }
        return all
    }

    @Test
    fun sentences_splitAtPunctuationAndPauses() {
        val w = listOf(
            TokenAlign.Word("Hallo", 0f, 0.4f), TokenAlign.Word("zusammen.", 0.4f, 0.9f),
            TokenAlign.Word("Ja", 1.0f, 1.2f), TokenAlign.Word("genau", 2.0f, 2.4f),
            TokenAlign.Word("so", 2.4f, 2.6f),
        )
        assertEquals(listOf(0..1, 2..2, 3..4), LiveSpeakers.sentences(w))
    }

    @Test
    fun withoutProfiles_twoAlternatingSpeakers_numberedByFirstAppearance() {
        val a = voice(); val b = voice()
        val utts = (0 until 8).map { i ->
            Utt(if (i % 2 == 0) a else b, "eins zwei drei vier fünf sechs", i * 5f, i * 5f + 4f)
        }
        val sp = LiveSpeakers(emptyList())
        val all = run(sp, utts)
        val lines = sp.lines(all)
        assertEquals(8, lines.size)
        lines.forEachIndexed { i, l -> assertEquals(if (i % 2 == 0) "Person 1" else "Person 2", l.speaker) }
        assertEquals(2, sp.speakerCount)
    }

    @Test
    fun withProfiles_namesShown_unknownVoiceIsPerson() {
        val anna = voice(); val ben = voice(); val gast = voice()
        val profiles = listOf(LiveSpeakers.Profile("1", "Anna", noisy(anna, 0.05f)), LiveSpeakers.Profile("2", "Ben", noisy(ben, 0.05f)))
        val utts = listOf(
            // je 5 s: Namen gibt es ab 4 s Sprechzeit eines Sprechers
            Utt(anna, "Guten Morgen ich eröffne die Sitzung", 0f, 5f),
            Utt(gast, "Hallo ich bin heute zu Gast hier", 6f, 11f),
            Utt(ben, "Danke ich fange mit dem Bericht an", 12f, 17f),
            Utt(anna, "Gut dann machen wir weiter so", 25f, 30f),
            Utt(gast, "Ich hätte noch eine kurze Frage dazu", 31f, 36f),
        )
        val sp = LiveSpeakers(profiles)
        val lines = sp.lines(run(sp, utts))
        assertEquals(listOf("Anna", "Person 2", "Ben", "Anna", "Person 2"), lines.map { it.speaker })
        assertEquals("Ben", sp.speakerAt(14f))
        assertNull(sp.speakerAt(60f))
    }

    @Test
    fun shortSentence_inheritsPreviousSpeaker() {
        val a = voice(); val b = voice()
        val utts = listOf(
            Utt(a, "Das ist der erste lange Satz hier", 0f, 4f),
            Utt(b, "Und hier spricht jemand anderes lange", 5f, 9f),
            Utt(a, "Ja", 9.2f, 9.5f),   // zu kurz für einen Stimm-Vektor: erbt den Sprecher davor
        )
        val sp = LiveSpeakers(emptyList())
        val lines = sp.lines(run(sp, utts))
        assertEquals(listOf("Person 1", "Person 2"), lines.map { it.speaker })
        assertTrue(lines.last().text.endsWith("Ja."))
    }

    @Test
    fun liveThreads_oneUnlessPreviewOrBacklog() {
        assertEquals(1, LiveTranscriber.threadsFor(2, preview = false, backlogSec = 30f))
        assertEquals(2, LiveTranscriber.threadsFor(2, preview = true, backlogSec = 0f))
        assertEquals(2, LiveTranscriber.threadsFor(2, preview = false, backlogSec = LiveTranscriber.BACKLOG_SEC + 1))
        assertEquals(1, LiveTranscriber.threadsFor(1, preview = true, backlogSec = 500f))
    }

    @Test
    fun recentLines_keepNewestWithinLimit() {
        val many = (0 until 100).map { LiveSpeakers.Line("Person ${it % 2 + 1}", "x".repeat(40), it.toFloat(), it + 1f) }
        val kept = LiveTranscriber.recentLines(many)
        assertTrue(kept.sumOf { it.text.length } <= 1500)
        assertEquals(many.last(), kept.last())
    }
}
