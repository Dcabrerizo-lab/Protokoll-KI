package de.protokollki.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

/** P2026-12-69: Aufgaben-Übersicht zeigt kurzes Datum statt langer Besprechungsangabe (Laienprüfung L5). */
class TaskDateTest {
    private fun at(y: Int, m: Int, d: Int) = Calendar.getInstance().apply {
        clear(); set(y, m - 1, d, 12, 0)
    }.timeInMillis

    @Test fun sameYearWithoutYear() {
        assertEquals("03.12.", shortTaskDate(at(2026, 12, 3), now = at(2026, 12, 13)))
    }

    @Test fun otherYearWithShortYear() {
        assertEquals("28.11.25", shortTaskDate(at(2025, 11, 28), now = at(2026, 12, 13)))
    }
}
