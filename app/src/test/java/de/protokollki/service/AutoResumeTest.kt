package de.protokollki.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** V1 (20.12.2026): von Android beendete Verarbeitung einmal von selbst fortsetzen, nie in einer Schleife. */
class AutoResumeTest {
    @Test fun ersterAbbruchWirdFortgesetzt() {
        val (now, keep) = AutoResume.decide(listOf("a"), emptySet(), setOf("a", "b"))
        assertEquals(listOf("a"), now)
        assertEquals(setOf("a"), keep)
    }

    @Test fun zweiterAbbruchDerselbenBesprechungBleibtStehen() {
        val (now, keep) = AutoResume.decide(listOf("a", "b"), setOf("a"), setOf("a", "b"))
        assertEquals(listOf("b"), now)
        assertEquals(setOf("a", "b"), keep)
    }

    @Test fun geloeschteBesprechungenFallenHeraus() {
        val (now, keep) = AutoResume.decide(listOf("x"), setOf("weg", "a"), setOf("a"))
        assertEquals(emptyList<String>(), now)
        assertEquals(setOf("a"), keep)
    }
}
