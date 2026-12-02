package de.protokollki.engine

import de.protokollki.data.Branche
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.SettingsState
import de.protokollki.data.Unterbereich
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BranchenwortschatzTest {

    @Test fun `jede branche hat 80 bis 200 begriffe ohne doppelte`() {
        assertTrue(Branchenwortschatz.terms(Branche.ALLGEMEIN).isEmpty())
        Branche.entries.filter { it != Branche.ALLGEMEIN }.forEach { b ->
            val t = Branchenwortschatz.terms(b)
            assertTrue("$b: ${t.size}", t.size in 80..200)
            assertEquals("$b doppelt", t.size, t.map { it.lowercase() }.toSet().size)
            assertTrue("$b leer/Kommentar", t.none { it.isBlank() || it.startsWith("#") })
        }
    }

    @Test fun `unterbereiche gehoeren zur sozialen arbeit`() {
        assertEquals(Unterbereich.entries.toList(), Branche.SOZIAL.subareas)
        assertTrue(Branche.PFLEGE.subareas.isEmpty())
        val base = Branchenwortschatz.terms(Branche.SOZIAL)
        val jh = Branchenwortschatz.terms(Branche.SOZIAL, setOf(Unterbereich.JUGENDHILFE))
        assertTrue(jh.containsAll(base) && "Inobhutnahme" in jh && "Inobhutnahme" !in base)
        // fremde Unterbereiche werden ignoriert
        assertEquals(Branchenwortschatz.terms(Branche.PFLEGE), Branchenwortschatz.terms(Branche.PFLEGE, setOf(Unterbereich.MIGRATION)))
    }

    @Test fun `wichtige begriffe sind enthalten`() {
        val sozial = Branchenwortschatz.terms(Branche.SOZIAL)
        assertTrue(sozial.containsAll(listOf("SGB I", "SGB XIV", "Hilfeplan", "Träger", "Kostenträger",
            "Fachleistungsstunde", "Leistungsberechtigte")))
        val mit = Branchenwortschatz.terms(Branche.MITBESTIMMUNG)
        assertTrue(mit.containsAll(listOf("BetrVG", "Betriebsvereinbarung", "Arbeitgeber", "Einigungsstelle",
            "MVG-EKD", "MAVO", "AVR", "Dienstgeber", "Dienstvereinbarung", "Mitbestimmung", "Schlichtungsstelle")))
    }

    @Test fun `schutzliste ist normalisiert und enthaelt keine fachbegriffe`() {
        val p = Branchenwortschatz.protectedNorms
        assertTrue(p.size > 50)
        assertTrue(p.all { it == Vocabulary.norm(it) })
        val all = Branche.entries.flatMap { Branchenwortschatz.terms(it, Unterbereich.entries.toSet()) }
            .map { Vocabulary.norm(it) }.toSet()
        assertTrue((p intersect all).isEmpty())
        assertTrue("verletzung" in p)
    }

    @Test fun `vorlage folgt der branche solange nicht selbst gewaehlt`() {
        assertEquals(ProtocolTemplate.UEBERGABE, Branche.PFLEGE.template)
        assertEquals(ProtocolTemplate.FALLBESPRECHUNG, Branche.SOZIAL.template)
        assertEquals(ProtocolTemplate.VEREINSSITZUNG, Branche.VEREIN.template)
        assertEquals(ProtocolTemplate.GREMIENSITZUNG, Branche.MITBESTIMMUNG.template)
        assertEquals(Branche.ALLGEMEIN, Branche.of("gibt es nicht"))

        val s0 = SettingsState()
        val s1 = s0.withBranche(Branche.SOZIAL, setOf(Unterbereich.JUGENDHILFE))
        assertEquals(ProtocolTemplate.FALLBESPRECHUNG, s1.defaultTemplate)
        assertEquals(setOf(Unterbereich.JUGENDHILFE), s1.subareas)
        val s2 = s1.withBranche(Branche.PFLEGE)
        assertEquals(ProtocolTemplate.UEBERGABE, s2.defaultTemplate)
        assertTrue(s2.subareas.isEmpty())
        val own = s2.copy(defaultTemplate = ProtocolTemplate.DIENSTBESPRECHUNG).withBranche(Branche.VEREIN)
        assertEquals(ProtocolTemplate.DIENSTBESPRECHUNG, own.defaultTemplate)
        assertFalse(own.subareas.isNotEmpty())
    }
}
