package de.protokollki.engine

import de.protokollki.data.TaskItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolParsingTest {
    @Test
    fun parsesSummaryWithRefs() {
        val s = ProtocolGenerator.parseSummary(
            """{"zusammenfassung": "Kurz. [3]", "themen": [{"titel": "Umzug", "punkte": ["A ist so. [2]", "B ohne Beleg", ""]}], "beschluesse": ["Ab März neu. [7, 8]"], "offene_punkte": ["Unklar [99]"]}""",
            segmentCount = 10)
        assertEquals("Kurz.", s.overview)
        assertEquals(listOf("A ist so.", "B ohne Beleg"), s.topics[0].points)
        assertEquals(listOf(2, -1), s.topics[0].refs)
        assertEquals(listOf("Ab März neu."), s.decisions)
        assertEquals(listOf(7), s.decisionRefs)
        assertEquals(listOf(-1), s.openPointRefs) // 99 außerhalb des Transkripts
    }

    @Test
    fun parsesTasksAndNormalizes() {
        val t = ProtocolGenerator.parseTasks(
            """{"aufgaben": [{"aufgabe": "Angebote einholen [4]", "verantwortlich": "", "frist": "unbekannt"}]}""", 10)
        assertEquals("Angebote einholen", t[0].text)
        assertEquals("offen", t[0].owner)
        assertEquals("offen", t[0].due)
        assertEquals(4, t[0].ref)
    }

    @Test
    fun splitRefVariants() {
        assertEquals("Text." to 5, ProtocolGenerator.splitRef("Text. [5]", 10))
        assertEquals("Text." to 5, ProtocolGenerator.splitRef("Text [5].", 10))
        assertEquals("Prämie eingeführt." to 3, ProtocolGenerator.splitRef("Prämie eingeführt. [3]. [4]. [5].", 10))
        assertEquals("Prüfen..." to 3, ProtocolGenerator.splitRef("Prüfen... [3]", 10))
        // vom Muster abgeschriebener Platzhalter fällt weg, anderer Klammerinhalt bleibt
        assertEquals("Angebote bis Freitag einholen" to -1,
            ProtocolGenerator.splitRef("Angebote bis Freitag einholen [Zeilennummer]", 10))
        assertEquals("Angebote einholen" to 3, ProtocolGenerator.splitRef("Angebote einholen [Nr.] [3]", 10))
        assertEquals("Zitat [sic]" to -1, ProtocolGenerator.splitRef("Zitat [sic]", 10))
        assertEquals("Text." to 1, ProtocolGenerator.splitRef("Text. [1–3]", 10))
        assertEquals("Text" to -1, ProtocolGenerator.splitRef("Text", 10))
        assertEquals("Text" to -1, ProtocolGenerator.splitRef("Text [12]", 10))
    }

    @Test
    fun parsesCompletedAndSensitive() {
        val raw = """{"aufgaben": [], "erledigte_aufgaben": ["A2 [14]", "A10", "Quatsch"], "sensible_daten": ["Frau Schulz [3]", "Person 2", "Herr Wagner", "ab"]}"""
        assertEquals(listOf("A2" to 14, "A10" to -1), ProtocolGenerator.parseCompleted(raw, 20))
        assertEquals(listOf("Frau Schulz"), ProtocolGenerator.parseSensitive(raw, listOf("Herr Wagner")))
    }

    @Test
    fun dedupesSameEvidenceButKeepsDifferentPersons() {
        val t = ProtocolGenerator.dedupe(listOf(
            TaskItem("Temperatur messen bei Erhöhung über 38,5 Grad", "Person 2", ref = 3, id = "1"),
            TaskItem("Temperatur messen um 16 Uhr", "Person 2", "um 16 Uhr", ref = 3, id = "2"),
            TaskItem("Bericht für Herrn Hoffmann schreiben", "Frau Lenz", ref = 4, id = "3"),
            TaskItem("Bericht für Herrn Schneider schreiben", "Frau Lenz", ref = 4, id = "4"),
        ))
        assertEquals(listOf("2", "3", "4"), t.map { it.id })
    }

    /** Frist steht schon daneben: „… bis Freitag“ fällt im Titel weg, „Seite 1 bis 3“ und offene Fristen bleiben. */
    @Test
    fun dropsDeadlineFromTitle() {
        fun f(text: String, due: String) = ProtocolGenerator.ohneFristImTitel(TaskItem(text, "Anna", due)).text
        assertEquals("Drei Möbelangebote einholen", f("Drei Möbelangebote einholen bis Freitag", "Fr., 11.12.2026"))
        assertEquals("Telefonanlage klären", f("Telefonanlage klären bis Ende März", "Mi., 31.03.2027"))
        assertEquals("Entwurf erstellen", f("Entwurf erstellen bis zur nächsten Sitzung.", "nächste Sitzung"))
        assertEquals("Antrag stellen", f("Antrag stellen, spätestens bis 20.12.2026!", "So., 20.12.2026"))
        assertEquals("Höherstufung beantragen", f("Höherstufung beantragen bis zum 20. Dezember", "So., 20.12.2026"))
        assertEquals("Kapitel 1 bis 3 lesen", f("Kapitel 1 bis 3 lesen bis KW 3", "KW 3"))
        assertEquals("Dienst von Montag bis Freitag", f("Dienst von Montag bis Freitag", "Fr., 11.12.2026"))
        assertEquals("Genehmigung beantragen bis Ende März", f("Genehmigung beantragen bis Ende März", "offen"))
        assertEquals("Bis Freitag melden", f("Bis Freitag melden", "Fr., 11.12.2026"))
    }

    @Test
    fun dedupesSimilarTasksKeepingOwner() {
        val t = ProtocolGenerator.dedupe(listOf(
            TaskItem("Drei Angebote für Möbel einholen", "offen", id = "1"),
            TaskItem("Drei Angebote für die Möbel einholen", "Frau Becker", id = "2"),
            TaskItem("Telefonanlage umziehen", "Herr Wagner", id = "3"),
        ))
        assertEquals(2, t.size)
        assertEquals("Frau Becker", t[0].owner)
    }

    @Test
    fun malformedJsonThrowsLlmException() {
        try {
            ProtocolGenerator.parseSummary("keine Antwort"); throw AssertionError("erwartet Exception")
        } catch (e: LlmException) {
            assertTrue(e.message!!.isNotEmpty())
        }
    }
}
