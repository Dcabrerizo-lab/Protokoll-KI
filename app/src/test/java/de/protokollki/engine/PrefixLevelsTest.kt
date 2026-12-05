package de.protokollki.engine

import de.protokollki.data.ProtocolTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stufen des vorberechneten Prompt-Anfangs (ProtocolGenerator.cacheLevels, LlmPrewarm). */
class PrefixLevelsTest {
    private fun levels(s: String) = s.split('\u001f')

    @Test
    fun gemeinsamerAnfangGleichFuerAlleVarianten() {
        for (prompt in listOf(ProtocolGenerator.SUMMARY_PROMPT, ProtocolGenerator.TASKS_PROMPT)) {
            val bases = mutableSetOf<String>()
            for (t in ProtocolTemplate.values()) for (agenda in listOf(false, true)) for (open in listOf(false, true)) {
                val fixed = ProtocolGenerator.fixedPart(prompt, ProtocolGenerator.extraRules(agenda, open, t))
                val l = levels(ProtocolGenerator.cacheLevels(fixed))
                assertEquals(2, l.size)
                assertEquals(fixed, l[1])
                assertTrue(fixed.startsWith(l[0]) && l[0].length < fixed.length)
                bases += l[0]
            }
            assertEquals("ein gemeinsamer Anfang je Prompt", 1, bases.size)
        }
    }

    @Test
    fun englischEbenso() {
        val a = ProtocolGenerator.fixedPart(EnglishProtocol.SUMMARY_PROMPT, EnglishProtocol.extraRules(false, false))
        val b = ProtocolGenerator.fixedPart(EnglishProtocol.SUMMARY_PROMPT,
            EnglishProtocol.extraRules(true, true, ProtocolTemplate.FALLBESPRECHUNG))
        assertEquals(levels(ProtocolGenerator.cacheLevels(a))[0], levels(ProtocolGenerator.cacheLevels(b))[0])
        assertEquals(2, levels(ProtocolGenerator.cacheLevels(a)).size)
    }

    @Test
    fun ohneRegelnNurEineStufe() {
        assertEquals("nur Text", ProtocolGenerator.cacheLevels("nur Text"))
    }

    @Test
    fun vorberechnungTrifftDieEchtenPrompts() {
        // Was vorberechnet wird, muss genau der Anfang sein, den ein echtes Protokoll ("Allgemein") benutzt
        val job = LlmPrewarm.jobs(english = false, tasksOnly = false).single()
        val fixed = ProtocolGenerator.fixedPart(ProtocolGenerator.SUMMARY_PROMPT,
            ProtocolGenerator.extraRules(false, false, ProtocolTemplate.ALLGEMEIN))
        assertEquals(ProtocolGenerator.cacheLevels(fixed), job.levels)
        assertEquals(ProtocolGenerator.SYSTEM, job.system)
        assertTrue(job.user.startsWith(fixed + "\n\n"))
        val user = ProtocolGenerator.SUMMARY_PROMPT.format(ProtocolGenerator.extraRules(false, false), "Besprechung: X", "Transkript:\n[0] A: b")
        assertTrue("echter Prompt beginnt mit dem vorberechneten Anfang", user.startsWith(fixed))
        assertEquals(2, LlmPrewarm.jobs(english = true, tasksOnly = true).size)
    }

    @Test
    fun notizHatDritteStufeMitRegeln() {
        val fixed = ProtocolGenerator.fixedPart(ProtocolGenerator.SUMMARY_PROMPT,
            ProtocolGenerator.extraRules(false, false, ProtocolTemplate.ALLGEMEIN))
        val t = NoteDoc.template("PFLEGE")
        val rules = listOfNotNull(ProtocolGenerator.customRule(t), NoteDoc.RULE).joinToString("\n\n")
        val l = levels(ProtocolGenerator.cacheLevels(ProtocolGenerator.noteCachePrefix(fixed, rules)))
        assertEquals(3, l.size)
        assertEquals(levels(ProtocolGenerator.cacheLevels(fixed)), l.take(2))
        assertEquals("$fixed\n\n$rules", l[2])
        // Der echte Notiz-Prompt beginnt mit allen drei Stufen
        val user = ProtocolGenerator.SUMMARY_PROMPT.format(ProtocolGenerator.extraRules(false, false),
            ProtocolGenerator.templateHead(rules, "Notiz: X"), "Transkript:\n[0] A: b")
        for (s in l) assertTrue(user.startsWith(s))
        // Vorberechnung trifft genau diese Stufen
        val job = LlmPrewarm.jobs(english = false, tasksOnly = false, branche = "PFLEGE")
        assertEquals(2, job.size)
        assertEquals(ProtocolGenerator.cacheLevels(ProtocolGenerator.noteCachePrefix(fixed, rules)), job[1].levels)
        assertTrue(job[1].user.startsWith(l[2] + "\n\n"))
    }
}
