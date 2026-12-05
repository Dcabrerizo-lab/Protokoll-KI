package de.protokollki.assistent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgendaCoverageTest {
    private val agenda = listOf("1. Dienstplan Dezember", "Fahrzeugwartung", "Neue Klientin Frau Sommer", "Verschiedenes")

    @Test
    fun keywordsSkipNumbersAndStopWords() {
        assertEquals(listOf("dienstpl", "dezemb"), AgendaCoverage.keywords("1. Dienstplan Dezember"))
        assertEquals(listOf("klient", "frau", "somme"), AgendaCoverage.keywords("Neue Klientin Frau Sommer"))
        assertEquals(1, AgendaCoverage.needed(2))
        assertEquals(2, AgendaCoverage.needed(3))
        assertEquals(3, AgendaCoverage.needed(6))
    }

    @Test
    fun coveredByKeywordsAndNumber() {
        val text = "Zuerst zum Dienstplan: im Dezember fehlen zwei Kollegen. Dann die Fahrzeuge."
        assertEquals(setOf(0), AgendaCoverage.covered(agenda, text))
        assertEquals(setOf(1), AgendaCoverage.covered(agenda, "Die Fahrzeugwartung ist erledigt."))
        assertEquals(setOf(2), AgendaCoverage.covered(agenda, "Kommen wir zu TOP drei, bitte."))
        assertEquals(setOf(3), AgendaCoverage.covered(agenda, "Unter Verschiedenes noch eine Sache."))
        assertTrue(AgendaCoverage.covered(agenda, "").isEmpty())
        assertTrue(AgendaCoverage.covered(emptyList(), "Dienstplan").isEmpty())
    }

    @Test
    fun stateAccumulatesPerMeeting() {
        AgendaCoverage.update("a", agenda, "Der Dienstplan steht.")
        val s = AgendaCoverage.update("a", agenda, "Die Fahrzeugwartung ist erledigt.")
        assertEquals(setOf(0, 1), s.indices("a", agenda))
        // Tagesordnung umsortiert: Stand bleibt beim Wortlaut
        assertEquals(setOf(0, 2), s.indices("a", listOf("Fahrzeugwartung", "Neu", "1. Dienstplan Dezember")))
        assertTrue(s.indices("b", agenda).isEmpty())
        val other = AgendaCoverage.update("b", agenda, "nichts davon")
        assertTrue(other.tops.isEmpty())
    }
}
