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

    @Test fun `mit prompt gewinnt ein vorschlag nur mit gegenprobe ohne prompt`() {
        val v = FachStellen.varianten(text, stellen)
        val scores = doubleArrayOf(-18.0, -19.5)   // Gewinn mit Prompt: 2 und 0,5
        assertEquals(listOf(0, 1), FachStellen.anwaerter(-20.0, v, scores, stellen))
        // ohne Gegenprobe kein Gewinn
        assertTrue(FachStellen.entscheide(-20.0, v, scores, stellen, emptyMap()).isEmpty())
        // ohne Prompt etwas schlechter: 2 + 0,1·(−5) > 0 gewinnt, 0,5 + 0,1·(−6) < 0 nicht
        assertEquals(mapOf(0 to 0), FachStellen.entscheide(-20.0, v, scores, stellen, mapOf(0 to -5.0, 1 to -6.0)))
        // ohne Prompt deutlich schlechter: nichts
        assertTrue(FachStellen.entscheide(-20.0, v, scores, stellen, mapOf(0 to -25.0, 1 to -30.0)).isEmpty())
        assertEquals(mapOf(0 to 0, 1 to 0), FachStellen.entscheide(-20.0, v, scores, stellen, mapOf(0 to 1.0, 1 to 0.0)))
    }

    @Test fun `prompt aus allen vorschlaegen`() {
        assertEquals("Hausarzt, Hausbesuch, Hilfeplan.", FachStellen.prompt(stellen))
        assertEquals("", FachStellen.prompt(emptyList()))
    }

    @Test fun `keine variante verliert einen richtigen begriff`() {
        val d = dom(Branche.SOZIAL)
        // Kompositum: entscheidet die Akustik mit Gegenprobe
        assertTrue(FachStellen.zulaessig("Beratungen", "Beratungsschein", "an diesen Beratungsschein teilzunehmen", emptyList()))
        assertTrue(FachStellen.zulaessig("Job Zentrum", "Jobcenter", "beim Jobcenter", emptyList()))
        assertTrue(FachStellen.zulaessig("Fallberatung", "Pflegeberatung", "die Pflegeberatung", emptyList()))
        // richtiger Begriff im Original geht verloren: nicht
        assertFalse(FachStellen.zulaessig("Haushaltssperre", "Haushaltsstelle", "Wegen der Haushaltsstelle gibt es",
            listOf("Haushaltssperre")))
        val t = "Wegen der Kindeswohlgefährdung wurde eine Gefährdungseinschätzung gemacht."
        val st = FachStellen.stellen(t, d)
        val alle = FachStellen.varianten(t, st, min = 0.0)
        val gefiltert = FachStellen.varianten(t, st, min = 0.0, domain = d)
        assertTrue(gefiltert.all { v -> FachStellen.gefunden("Gefährdungseinschätzung", v.text) || !FachStellen.gefunden("Gefährdungseinschätzung", t) })
        assertTrue(gefiltert.size <= alle.size)
    }

    @Test fun `gleiche schreibung gewinnt ohne akustik`() {
        val st = listOf(FachStellen.Stelle(4, 30, "schwer behinderten Menschen",
            listOf(FachStellen.Vorschlag("Schwerbehindertenvertretung", 0.8), FachStellen.Vorschlag("schwerbehinderten Menschen", 1.0))))
        val v = listOf(FachStellen.Variante(0, 0, "a"), FachStellen.Variante(0, 1, "b"))
        assertFalse(FachStellen.gleicheSchreibung(st, v[0]))
        assertTrue(FachStellen.gleicheSchreibung(st, v[1]))
        // akustisch schlechter, ohne Gegenprobe: gewinnt trotzdem
        assertEquals(mapOf(0 to 1), FachStellen.entscheide(-20.0, v, doubleArrayOf(-18.0, -25.0), st, emptyMap()))
    }

    @Test fun `sehr aehnlicher vorschlag mit spielraum`() {
        val st = listOf(FachStellen.Stelle(0, 5, "Haubehandlung", listOf(FachStellen.Vorschlag("Hauptverhandlung", 0.9))),
            FachStellen.Stelle(10, 15, "Plann", listOf(FachStellen.Vorschlag("Hilfeplan", 0.8))))
        val v = listOf(FachStellen.Variante(0, 0, "a"), FachStellen.Variante(1, 0, "b"))
        // beide 1,5 schlechter: nur der sehr ähnliche ist Anwärter und gewinnt (Gegenprobe −1: −1,5 + 2 − 0,15 > 0)
        assertEquals(listOf(0), FachStellen.anwaerter(-20.0, v, doubleArrayOf(-21.5, -21.5), st))
        assertEquals(mapOf(0 to 0), FachStellen.entscheide(-20.0, v, doubleArrayOf(-21.5, -21.5), st, mapOf(0 to -1.0)))
        // 2,5 schlechter: nicht
        assertTrue(FachStellen.entscheide(-20.0, v, doubleArrayOf(-22.5, -21.5), st, mapOf(0 to 0.0)).isEmpty())
    }

    @Test fun `weitere kandidaten abkuerzung fuellwort langer begriff`() {
        fun beste(text: String, b: Branche) = FachStellen.stellen(text, dom(b)).map { it.window to it.vorschlaege.first().term }
        assertTrue(FachStellen.abkuerzung("SAPV") && FachStellen.abkuerzung("beA") && !FachStellen.abkuerzung("Satzung"))
        assertEquals("esapefau", FachStellen.buchstabiert("SAPV"))
        assertEquals("apefauteam", FachStellen.buchstabiert("A P V Team"))
        assertTrue(("A P V" to "SAPV") in beste("Für Herrn Vogel ist das A P V Team eingebunden.", Branche.PFLEGE))
        assertTrue(("APV" to "SAPV") in beste("Für Herrn Vogel ist das APV-Team eingebunden.", Branche.PFLEGE))
        assertTrue(("V.O.B" to "VOB") in beste("Der Zuschlag geht an den günstigsten Bieter nach V.O.B.", Branche.VERWALTUNG))
        assertTrue(("noch frisst" to "Notfrist") in beste("Bitte prüfen, die noch frisst endet am Donnerstag.", Branche.RECHT))
        assertTrue(("Vertrauensperson der schwer behinderten Menschen" to "Vertrauensperson der schwerbehinderten Menschen") in
            beste("Die Vertrauensperson der schwer behinderten Menschen wird gehört.", Branche.MITBESTIMMUNG))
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
        assertEquals(((4f + 0.4f + 0.35f) * 16000f).toInt(), fake.clips.distinct().single())
        // erst mit den Vorschlägen als Kontext-Prompt, dann Gegenprobe des Gewinners ohne Prompt
        assertEquals(2, fake.calls)
        assertEquals(listOf(FachStellen.prompt(FachStellen.stellen(korr, d)), ""), fake.prompts)
        assertTrue(fake.prompts[0], "Praxisverwaltungssystem" in fake.prompts[0])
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

    @Test fun `englische ausrutscher - erkennen und deutsche neuerkennung waehlen`() {
        assertEquals(4, FachStellen.englisch("I got for Dienst to Wohnbereich."))
        assertEquals(0, FachStellen.englisch("Das Team nutzt die Software im Meeting, okay? Was hat er gesagt, so in etwa."))
        assertEquals(0, FachStellen.englisch("Am Do. treffen wir uns."))
        val d = listOf("Probezeit")
        assertTrue(FachStellen.waehleDrift("How 1000 Euro finde ich zu.", "1000 Euro finde ich zu hoch.", d))
        assertFalse(FachStellen.waehleDrift("How the Probezeit.", "Wie die Zeit.", d))          // Begriff ginge verloren
        assertFalse(FachStellen.waehleDrift("How 1000 Euro finde ich zu.", "", d))
        assertFalse(FachStellen.waehleDrift("Die nächste Them Sitzung ist am vierzehnten Dezember.", "Die nächste TM-Sitzung ist am 14. Dezember.", d))   // erfundene Abkürzung
        assertFalse(FachStellen.waehleDrift("How, Frau Lorenz, the Probezeit.", "Wie die Probezeit.", d))   // Anrede ginge verloren
        assertFalse(FachStellen.waehleDrift("Exactly.", "Genau, das haben wir gestern lange besprochen und beschlossen.", d))
    }

    @Test fun `ablauf - satz mit englischem ausrutscher wird frei auf deutsch neu erkannt`() {
        val d = dom(Branche.SOZIAL)
        val ws = words("How" to 0f, "1000" to 0.5f, "Euro" to 1f, "finde" to 1.5f, "ich" to 2f, "zu." to 2.5f,
            "Wir" to 4f, "treffen" to 4.5f, "uns" to 5f, "morgen." to 5.5f)
        val segs = listOf(Segment(0, 0f, 2.9f, "How 1000 Euro finde ich zu."), Segment(1, 4f, 5.9f, "Wir treffen uns morgen."))
        var geladen = 0
        var geschlossen = false
        val frei = object : FachNachpruefung.FreiErkenner {
            override fun text(clip: FloatArray) = "1000 Euro finde ich zu hoch."
            override fun close() { geschlossen = true }
        }
        val f = FachNachpruefung(d, emptyList(), FloatAudio(FloatArray(16000 * 7) { 0.01f }), 1f,
            frei = { geladen++; frei }) { Fake("x") }
        val r = f.anwenden(ws, segs)
        assertEquals("1000 Euro finde ich zu hoch.", r.segments[0].text)
        assertEquals("Wir treffen uns morgen.", r.segments[1].text)
        assertEquals(1, geladen)
        f.close()
        assertTrue(geschlossen)
    }
}
