package de.protokollki.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vertriebsreife: Fehlermeldungen der Verarbeitung sind für Laien lesbar und nennen, was zu tun ist. */
class FriendlyErrorTest {

    @Test
    fun plainMessageWithoutDoublePrefix() {
        assertEquals(
            "Die Aufnahme ist zu kurz. Bitte mindestens einige Sekunden aufnehmen.",
            friendlyProcessingError("Verarbeitung fehlgeschlagen: Die Aufnahme ist zu kurz. Bitte mindestens einige Sekunden aufnehmen."),
        )
        assertEquals("Zu wenig Speicherplatz.", friendlyProcessingError("Zu wenig Speicherplatz."))
    }

    @Test
    fun emptyIsUnknown() {
        assertEquals("Unbekannter Fehler.", friendlyProcessingError(null))
        assertEquals("Unbekannter Fehler.", friendlyProcessingError("Verarbeitung fehlgeschlagen: "))
    }

    @Test
    fun technicalMessagesGetInstructions() {
        for (raw in listOf(
            "Verarbeitung fehlgeschlagen: java.io.FileNotFoundException: /data/x/audio.wav: open failed: ENOENT (No such file or directory)",
            "Verarbeitung fehlgeschlagen: NullPointerException",
            "kotlin.UninitializedPropertyAccessException: lateinit property x has not been initialized",
        )) {
            val out = friendlyProcessingError(raw)
            assertTrue(out, out.startsWith("Ein technischer Fehler ist aufgetreten. Bitte erneut versuchen."))
            assertTrue(out, out.contains("Absturzbericht senden"))
            assertTrue(out, out.contains("Technische Angabe: "))
        }
    }
}
