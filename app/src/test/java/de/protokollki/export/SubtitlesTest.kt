package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlesTest {

    private fun meeting(vararg segs: Segment, imported: String? = null) = Meeting(
        id = "s",
        title = "Test",
        createdAt = 0L,
        audioFile = "",
        segments = segs.toList(),
        speakers = listOf(Speaker(0, "Frau Müller"), Speaker(1, "Herr Öztürk")),
        importedFrom = imported,
    )

    @Test
    fun srt_basicFormat_crlf_speakerInFront() {
        val m = meeting(
            Segment(0, 0f, 2.5f, "Guten Morgen."),
            Segment(1, 2.5f, 3725.25f, "Hallo & willkommen <alle>."),
        )
        val srt = Subtitles.srt(m)
        val expected = "1\r\n00:00:00,000 --> 00:00:02,500\r\nFrau Müller: Guten Morgen.\r\n\r\n" +
            "2\r\n00:00:02,500 --> 01:02:05,250\r\nHerr Öztürk: Hallo & willkommen <alle>.\r\n\r\n"
        assertEquals(expected, srt)
        // Keine nackten LF ohne CR
        assertFalse(Regex("(?<!\r)\n").containsMatchIn(srt))
    }

    @Test
    fun vtt_header_dotMillis_escapesEntities() {
        val m = meeting(Segment(1, 61.004f, 62f, "A & B <c> --> d"))
        val vtt = Subtitles.vtt(m)
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertTrue(vtt, vtt.contains("00:01:01.004 --> 00:01:02.000\n"))
        assertTrue(vtt, vtt.contains("Herr Öztürk: A &amp; B &lt;c&gt; --&gt; d\n"))
        assertFalse("-->“ im Text verboten", vtt.lines().filter { !it.contains(" --> ") }.any { it.contains("-->") })
    }

    @Test
    fun longContribution_splitIntoCues_max2Lines_max42Chars_timesProportional() {
        val text = "Wir haben heute sehr viele Punkte auf der Tagesordnung und ich möchte zunächst " +
            "über die neue Telefonanlage sprechen, dann über die Tourenplanung im Frühjahr, " +
            "anschließend über die Spenden und zuletzt über den Dienstplan für die Feiertage."
        val m = meeting(Segment(0, 10f, 40f, text))
        val cues = Subtitles.cues(m)
        assertTrue("mehrere Untertitel erwartet: ${cues.size}", cues.size >= 3)
        cues.forEach { c ->
            assertTrue(c.lines.toString(), c.lines.size in 1..2)
            c.lines.forEach { assertTrue("zu lang: „$it“ (${it.length})", it.length <= Subtitles.MAX_LINE) }
            assertTrue(c.end > c.start)
        }
        assertTrue(cues.first().lines.first().startsWith("Frau Müller: "))
        assertEquals(10.0, cues.first().start, 1e-6)
        assertEquals(40.0, cues.last().end, 1e-6)
        // lückenlos aneinander
        for (i in 1 until cues.size) assertEquals(cues[i - 1].end, cues[i].start, 1e-9)
        // Kein Wort geht verloren
        val joined = cues.flatMap { it.lines }.joinToString(" ")
        assertEquals("Frau Müller: $text", joined)
    }

    @Test
    fun twoLines_areBalanced() {
        val chunks = Subtitles.chunk("Das ist ein Satz, der ziemlich genau in zwei Zeilen passen soll ok")
        assertEquals(1, chunks.size)
        assertEquals(2, chunks[0].size)
        val (a, b) = chunks[0]
        assertTrue("$a | $b", kotlin.math.abs(a.length - b.length) <= 14)
    }

    @Test
    fun overlongWord_isHardSplit() {
        val word = "Donaudampfschifffahrtsgesellschaftskapitänsmützenabzeichen"
        Subtitles.chunk(word).flatten().forEach { assertTrue(it.length <= Subtitles.MAX_LINE) }
    }

    @Test
    fun overlapAndMissingEnd_areRepaired() {
        val m = meeting(
            Segment(0, 5f, 20f, "Erster Beitrag."),
            Segment(1, 8f, 8f, "Zweiter."),        // Ende fehlt
            Segment(0, 30f, 31f, "Dritter."),
        )
        val cues = Subtitles.cues(m)
        assertEquals(8.0, cues[0].end, 1e-6)      // endet mit Beginn des nächsten
        assertTrue(cues[1].end > cues[1].start)
        assertTrue(cues[1].end <= 30.0)
    }

    @Test
    fun available_onlyWithTimestamps_notForImported() {
        assertTrue(Subtitles.available(meeting(Segment(0, 0f, 2f, "Hallo"))))
        assertFalse(Subtitles.available(meeting(Segment(0, 0f, 0f, "Absatz"))))
        assertFalse(Subtitles.available(meeting(Segment(0, 0f, 2f, "Hallo"), imported = "alt.pdf")))
        assertFalse(Subtitles.available(meeting()))
    }

    @Test
    fun time_format_roundsMillis_andHandlesHours() {
        assertEquals("00:00:00,000", Subtitles.time(-1.0, ','))
        assertEquals("00:00:01,235", Subtitles.time(1.2349, ','))
        assertEquals("10:00:00.000", Subtitles.time(36000.0, '.'))
    }
}
