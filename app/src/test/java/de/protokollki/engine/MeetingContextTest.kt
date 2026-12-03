package de.protokollki.engine

import de.protokollki.data.MeetingNote
import de.protokollki.data.Segment
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingContextTest {
    private val segs = listOf(
        Segment(0, 0f, 10f, "Wir beginnen mit dem Umzug der Wohngruppe."),
        Segment(1, 12f, 20f, "Die Möbel kommen am Montag, das ist fest vereinbart."),
        Segment(0, 25f, 30f, "Dann zum Dienstplan im Dezember."),
        Segment(1, 31f, 40f, "Frau Becker übernimmt die Spätdienste an Heiligabend."),
    )

    @Test fun `zeitpunkt findet den passenden redebeitrag`() {
        assertEquals(-1, MeetingContext.segmentAt(emptyList(), 3f))
        assertEquals(0, MeetingContext.segmentAt(segs, 5f))
        assertEquals(1, MeetingContext.segmentAt(segs, 22f))   // Pause: letzter davor
        assertEquals(3, MeetingContext.segmentAt(segs, 99f))
        assertEquals(0, MeetingContext.segmentAt(listOf(Segment(0, 5f, 8f, "x")), 1f)) // vor dem ersten
    }

    @Test fun `kontextblock nennt zeile notiz und erkannten text`() {
        val notes = listOf(
            MeetingNote(atSec = 26f, text = "Dienstplan\nhängt aus"),
            MeetingNote(atSec = 2f, text = "Tafel", image = "notes/a.jpg", ocr = "Umzug 14.12.\nMöbel Montag"),
            MeetingNote(atSec = 3f, image = "notes/b.jpg"),            // ohne Text: nichts beizutragen
        )
        val de = MeetingContext.promptBlock(notes, segs, Lang.DE)
        val lines = de.lines()
        assertEquals(MeetingContext.HEAD_DE, lines[0])
        assertEquals("- Zu Zeile [0]: Foto „Tafel“, darauf erkannter Text: Umzug 14.12. / Möbel Montag", lines[1])
        assertEquals("- Zu Zeile [2]: Notiz: Dienstplan / hängt aus", lines[2])
        assertEquals(3, lines.size)
        val en = MeetingContext.promptBlock(notes, segs, Lang.EN)
        assertTrue(en.startsWith(MeetingContext.HEAD_EN))
        assertTrue(en.contains("- At line [0]: Photo \"Tafel\", recognised text: Umzug 14.12."))
        assertTrue(en.contains("- At line [2]: Note: Dienstplan / hängt aus"))
    }

    @Test fun `ohne notizen bleibt der prompt unveraendert`() {
        assertEquals("", MeetingContext.promptBlock(emptyList(), segs))
        assertEquals("", MeetingContext.promptBlock(listOf(MeetingNote(image = "notes/x.jpg")), segs))
        assertEquals("", MeetingContext.promptBlock(listOf(MeetingNote(text = "   ")), segs))
    }

    @Test fun `kontextblock ist begrenzt`() {
        val long = (1..400).joinToString(" ") { "Wort$it" }
        val notes = (0 until 20).map { MeetingNote(atSec = it.toFloat(), text = long) }
        val b = MeetingContext.promptBlock(notes, segs)
        assertTrue(b.length <= MeetingContext.MAX_CHARS + MeetingContext.MORE_DE.length + 1)
        assertTrue(b.endsWith(MeetingContext.MORE_DE))
        b.lines().drop(1).dropLast(1).forEach { assertTrue(it.length < MeetingContext.MAX_ITEM + 40) }
        // Kürzen an einer Wortgrenze
        assertEquals("eins zwei …", MeetingContext.clip("eins zwei drei", 12))
        assertEquals("kurz", MeetingContext.clip("  kurz ", 12))
    }

    @Test fun `markierte stelle wird ergaenzt wenn sie fehlt`() {
        val s = Summary(topics = listOf(
            Topic("Umzug", listOf("Möbel kommen Montag."), listOf(1)),
            Topic("Dienstplan", listOf("Plan steht."), listOf(2)),
        ))
        // [3] ist nicht belegt (nur [2] im Abstand 1 → gilt als belegt)
        assertEquals(s, MeetingContext.ensureHighlights(s, segs, setOf(3), emptyList()))
        val segs2 = segs + Segment(0, 41f, 50f, "Und die Schlüssel bekommt ab Januar Herr Kühn.")
        val out = MeetingContext.ensureHighlights(s, segs2, setOf(4), emptyList())
        val t = out.topics[1]
        assertEquals(2, t.points.size)
        assertEquals("Markierte Stelle: „Und die Schlüssel bekommt ab Januar Herr Kühn“", t.points[1])
        assertEquals(listOf(2, 4), t.refs)
        // als Aufgabe belegt: nichts ergänzen
        assertEquals(s, MeetingContext.ensureHighlights(s, segs2, setOf(4), listOf(TaskItem("Schlüssel", ref = 4))))
        // ohne Themen: eigener Abschnitt, englisch mit geraden Anführungszeichen
        val en = MeetingContext.ensureHighlights(Summary(), segs2, setOf(4), emptyList(), Lang.EN)
        assertEquals(MeetingContext.MARKED_TOPIC_EN, en.topics.single().title)
        assertEquals("Marked passage: \"Und die Schlüssel bekommt ab Januar Herr Kühn\"", en.topics.single().points.single())
    }

    @Test fun `notizen landen beim thema mit den naechsten belegen`() {
        val s = Summary(topics = listOf(Topic("Umzug", listOf("a"), listOf(0)), Topic("Dienstplan", listOf("b"), listOf(3))))
        val n1 = MeetingNote(atSec = 15f, text = "Möbel")
        val n2 = MeetingNote(atSec = 35f, text = "Heiligabend")
        val placed = MeetingContext.placeInTopics(s, segs, listOf(n2, n1))
        assertEquals(listOf(n1), placed[0])
        assertEquals(listOf(n2), placed[1])
        assertEquals(listOf(n1), MeetingContext.placeInTopics(s, emptyList(), listOf(n1))[-1])
        assertEquals("Tafel Umzug", MeetingContext.searchText(MeetingNote(text = "Tafel", ocr = "Umzug")))
    }
}
