package de.protokollki.engine

import de.protokollki.audio.FloatAudio
import de.protokollki.data.Branche
import de.protokollki.data.Segment
import de.protokollki.data.Unterbereich
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offene Stellen, Auswahlregel und Ablauf der akustischen Fachbegriff-Nachprüfung. */
class FachStellenTest {

    private fun dom(b: Branche) = Branchenwortschatz.terms(b, Unterbereich.entries.toSet())

    @Test fun `offene stellen wie die messung (golden)`() {
        val cases = JSONArray(javaClass.classLoader!!.getResource("fach_handy/stellen.json")!!.readText())
        assertTrue(cases.length() >= 250)
        var mitStellen = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val text = c.getString("text")
            val pg = c.getJSONArray("groups")
            val expected = (0 until pg.length()).joinToString("|") { k ->
                val g = pg.getJSONObject(k)
                val cs = g.getJSONArray("cands")
                "${g.getInt("start")}-${g.getInt("end")}:${g.getString("win")}:" +
                    (0 until cs.length()).joinToString(",") { j -> cs.getJSONArray(j).let { "${it.getString(0)}=${it.getDouble(1)}" } }
            }
            val actual = FachStellen.stellen(text, dom(Branche.valueOf(c.getString("branche")))).joinToString("|") { g ->
                "${g.start}-${g.end}:${g.window}:" + g.vorschlaege.joinToString(",") { "${it.term}=${it.score}" }
            }
            assertEquals("„$text“", expected, actual)
            if (pg.length() > 0) mitStellen++
        }
        assertTrue(mitStellen > 150)
    }

    @Test fun `kontext-prompt wie am pc (golden)`() {
        val cases = JSONArray(javaClass.classLoader!!.getResource("fach_handy/prompts.json")!!.readText())
        assertTrue(cases.length() >= 250)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val text = c.getString("text")
            assertEquals("„$text“", c.getString("prompt"), FachStellen.prompt(text, dom(Branche.valueOf(c.getString("branche")))))
        }
    }

    @Test fun `aehnlichkeit und rundung wie python`() {
        assertEquals(1.0, FachStellen.sim("", ""), 0.0)
        assertEquals(0.0, FachStellen.sim("abc", ""), 0.0)
        assertEquals(2.0 * 3 / 9, FachStellen.sim("pflege", "pfl"), 1e-12)
        assertEquals(0.712, FachStellen.round3(0.7124999999999999), 0.0)
        assertEquals(0.72, FachStellen.round3(0.7196), 0.0)
        assertEquals(0.719, FachStellen.round3(0.7194), 0.0)
    }

    @Test fun `begriff schon richtig ist keine offene stelle`() {
        val d = dom(Branche.SOZIAL)
        assertTrue(FachStellen.stellen("Er bekommt jetzt Pflegegrad drei.", d).none { s -> s.vorschlaege.any { it.term == "Pflegegrad" } })
        assertTrue(FachStellen.stellen("Wir treffen uns morgen um zehn Uhr im Büro.", d).isEmpty())
        assertTrue(FachStellen.stellen("", d).isEmpty())
        assertTrue(FachStellen.stellen("Die Hilfe Plan Konferenz ist morgen.", emptyList()).isEmpty())
        assertTrue(FachStellen.gefunden("Besondere Wohnform", "in der besonderen Wohnform leben"))
        assertFalse(FachStellen.gefunden("Besondere Wohnform", "in der besonderen Wohnformen"))
        assertTrue(FachStellen.gefunden("Hilfeplangespräch", "das hilfeplangespräch"))
        assertFalse(FachStellen.gefunden("Hilfeplan", "Hilfeplankonferenz"))
    }

    private val stellen = listOf(
        FachStellen.Stelle(4, 9, "Haus", listOf(FachStellen.Vorschlag("Hausarzt", 0.8), FachStellen.Vorschlag("Hausbesuch", 0.7))),
        FachStellen.Stelle(14, 19, "Plann", listOf(FachStellen.Vorschlag("Hilfeplan", 0.75))),
    )
    private val text = "Der Haus- und Plann bleibt."

    @Test fun `varianten nur mit vorschlaegen ab der schwelle`() {
        val v = FachStellen.varianten(text, stellen)
        assertEquals(listOf(0 to 0, 1 to 0), v.map { it.stelle to it.vorschlag })
        assertEquals("Der Hausarzt und Plann bleibt.", v[0].text)
        assertEquals("Der Haus- und Hilfeplan bleibt.", v[1].text)
        assertEquals(3, FachStellen.varianten(text, stellen, min = 0.0).size)
        assertTrue(FachStellen.zuPruefen(stellen))
        assertFalse(FachStellen.zuPruefen(listOf(stellen[0].copy(vorschlaege = listOf(FachStellen.Vorschlag("X", 0.719))))))
    }

    @Test fun `vorschlag gewinnt nur, wenn er akustisch wahrscheinlicher ist als das original`() {
        val v = FachStellen.varianten(text, stellen)
        // beide besser als das Original
        assertEquals(mapOf(0 to 0, 1 to 0), FachStellen.entscheide(-20.0, v, doubleArrayOf(-18.0, -19.5), stellen))
        // gleich gut wie das Original: bleibt (Abstand muss > 0 sein)
        assertEquals(mapOf(1 to 0), FachStellen.entscheide(-20.0, v, doubleArrayOf(-20.0, -19.9), stellen))
        // schlechter: nichts
        assertTrue(FachStellen.entscheide(-20.0, v, doubleArrayOf(-25.0, -21.0), stellen).isEmpty())
        // ein Vorschlag unter der Schwelle gewinnt nie, auch wenn er bewertet wurde
        val all = FachStellen.varianten(text, stellen, min = 0.0)
        assertEquals(mapOf(0 to 0), FachStellen.entscheide(-20.0, all, doubleArrayOf(-19.0, -5.0, -30.0), stellen))
        // mehrere Vorschläge einer Stelle: der beste
        val st2 = listOf(stellen[0].copy(vorschlaege = listOf(FachStellen.Vorschlag("Hausarzt", 0.8), FachStellen.Vorschlag("Hausbesuch", 0.74))))
        val v2 = FachStellen.varianten(text, st2)
        assertEquals(mapOf(0 to 1), FachStellen.entscheide(-20.0, v2, doubleArrayOf(-19.0, -18.0), st2))
        assertEquals("Der Hausbesuch und Plann bleibt.", FachStellen.anwenden(text, st2, mapOf(0 to 1)))
        assertEquals("Der Hausarzt und Hilfeplan bleibt.", FachStellen.anwenden(text, stellen, mapOf(0 to 0, 1 to 0)))
        assertEquals(text, FachStellen.anwenden(text, stellen, emptyMap()))
    }

    // ------------------------------------------------------------------ Ablauf mit Testmodell

    /** Testmodell: Texte mit [lieber] sind wahrscheinlicher; zählt die Aufrufe. */
    private class Fake(val lieber: String) : AkustikModell {
        var calls = 0
        var closed = false
        val clips = mutableListOf<Int>()
        val prompts = mutableListOf<String>()
        override fun score(clip: FloatArray, texts: List<String>, prompt: String): DoubleArray {
            calls++
            clips += clip.size
            prompts += prompt
            return DoubleArray(texts.size) { if (lieber in texts[it]) -10.0 else -20.0 - it }
        }
        override fun close() { closed = true }
    }

    /** Wörter je 0,4 s lang; Paare (Wort, Beginn). */
    private fun words(vararg w: Pair<String, Float>): List<TokenAlign.Word> = w.map { (t, s) -> TokenAlign.Word(t, s, s + 0.4f) }

    @Test fun `saetze aus woertern und zuordnung zu beitraegen`() {
        val ws = words("Die" to 0f, "Hilfe" to 0.5f, "Plan" to 1f, "Konferenz." to 1.5f, "Ja," to 3f, "gut?" to 3.5f)
        val sl = FachNachpruefung.saetze(ws)
        assertEquals(listOf("Die Hilfe Plan Konferenz.", "Ja, gut?"), sl.map { it.text })
        assertEquals(0f, sl[0].start); assertEquals(1.9f, sl[0].end, 1e-6f)
        val segs = listOf(Segment(0, 0f, 1.9f, "x"), Segment(1, 3f, 3.9f, "y"))
        assertEquals(0, FachNachpruefung.segmentOf(sl[0], segs))
        assertEquals(1, FachNachpruefung.segmentOf(sl[1], segs))
        // Satz über einen Sprecherwechsel: kein Beitrag
        assertEquals(-1, FachNachpruefung.segmentOf(sl[0], listOf(Segment(0, 0f, 1.0f, "x"), Segment(1, 1.5f, 1.9f, "y"))))
    }

    @Test fun `ablauf - vorschlag wird eingesetzt, vorlauf-ergebnisse werden uebernommen`() {
        val d = dom(Branche.MEDIZIN)
        val ws = words("Das" to 0f, "Praxisverwaltungssystems" to 0.5f, "sitzt" to 1f, "ab," to 1.5f, "seit" to 2f,
            "die" to 2.5f, "Telematikinfrastruktur" to 3f, "umgestellt" to 3.5f, "wurde." to 4f,
            "Wir" to 6f, "treffen" to 6.5f, "uns" to 7f, "um" to 7.5f, "zehn." to 8f)
        val raw = "Das Praxisverwaltungssystems sitzt ab, seit die Telematikinfrastruktur umgestellt wurde."
        val korr = Vocabulary.correct(raw, emptyList(), d)
        val segs = listOf(Segment(0, 0f, 4.4f, korr), Segment(1, 6f, 8.4f, "Wir treffen uns um zehn."))
        assertTrue(korr, FachStellen.zuPruefen(FachStellen.stellen(korr, d)))
        val fake = Fake("Praxisverwaltungssystem ")
        val audio = FloatAudio(FloatArray(16000 * 9) { 0.01f })
        val f = FachNachpruefung(d, emptyList(), audio, 1f) { fake }
        val r = f.anwenden(ws, segs)
        assertEquals(1, r.geprueft)
        assertEquals(1, r.geaendert)
        assertEquals("Das Praxisverwaltungssystem sitzt ab, seit die Telematikinfrastruktur umgestellt wurde.", r.segments[0].text)
        assertEquals("Wir treffen uns um zehn.", r.segments[1].text)
        // Ausschnitt: Satz plus Rand (davor bis zum Audiobeginn, danach 0,35 s)
        assertEquals(((4f + 0.4f + 0.35f) * 16000f).toInt(), fake.clips.single())
        // Kontext-Prompt aus den Kandidaten des rohen Satzes (wie PC)
        assertEquals(FachStellen.prompt(raw, d), fake.prompts.single())
        assertTrue(fake.prompts.single(), "Praxisverwaltungssystem" in fake.prompts.single())
        val calls = fake.calls
        // gleiche Wörter noch einmal (wie nach dem Vorlauf): Ergebnis aus dem Zwischenspeicher
        val r2 = f.anwenden(ws, segs)
        assertEquals(calls, fake.calls)
        assertEquals(1, r2.ausVorlauf)
        assertEquals(r.segments, r2.segments)
        f.close()
        assertTrue(fake.closed)
    }

    @Test fun `ablauf - original bleibt, wenn whisper es fuer wahrscheinlicher haelt`() {
        val d = dom(Branche.MEDIZIN)
        val ws = words("Das" to 0f, "Praxisverwaltungssystems" to 0.5f, "sitzt" to 1f, "ab." to 1.5f)
        val korr = Vocabulary.correct("Das Praxisverwaltungssystems sitzt ab.", emptyList(), d)
        val segs = listOf(Segment(0, 0f, 1.9f, korr))
        val f = FachNachpruefung(d, emptyList(), FloatAudio(FloatArray(16000 * 3)), 1f) { Fake("systems") }
        val r = f.anwenden(ws, segs)
        assertEquals(segs, r.segments)
        assertEquals(0, r.geaendert)
        f.close()
    }

    @Test fun `ablauf - ohne offene stellen wird kein modell geladen`() {
        val d = dom(Branche.SOZIAL)
        val ws = words("Wir" to 0f, "treffen" to 0.5f, "uns" to 1f, "morgen." to 1.5f)
        var loaded = false
        val f = FachNachpruefung(d, emptyList(), FloatAudio(FloatArray(16000 * 3)), 1f) { loaded = true; Fake("x") }
        val segs = listOf(Segment(0, 0f, 1.9f, "Wir treffen uns morgen."))
        val r = f.anwenden(ws, segs)
        assertFalse(loaded)
        assertEquals(segs, r.segments)
        assertEquals(0, r.geprueft)
        f.close()
    }
}
