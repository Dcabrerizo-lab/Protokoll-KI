package de.protokollki.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * P2026-12-93 (Fable K11): Die Prüfsummenrechnung (bis 5 GB) ließ sich nicht abbrechen; „Abbrechen“ wirkte erst nach
 * dem Ende der Prüfung. Jetzt wird beim Lesen nachgefragt; bei Abbruch bleibt die Datei zum Fortsetzen liegen.
 */
class ChecksumCancelTest {
    @Test
    fun abbrechenWirktWaehrendDerPruefung() {
        val f = java.io.File.createTempFile("pk-sha", ".part")
        try {
            f.writeBytes(ByteArray(16 shl 20))                        // 16 MB = 256 Blöcke
            var asked = 0
            try {
                ModelCatalog.sha256Ok("parakeet-tokens.txt", f) { ++asked < 2 }
                fail("Abbruch wurde nicht beachtet")
            } catch (e: java.util.concurrent.CancellationException) {
                assertTrue(asked == 2)
            }
            assertTrue(f.exists())                                      // nicht gelöscht: Download kann weiterlaufen
            assertFalse(ModelCatalog.sha256Ok("parakeet-tokens.txt", f))   // ohne Abbruch: normal geprüft (falsch)
            assertTrue(ModelCatalog.sha256Ok("unbekannt.bin", f) { false })  // ohne bekannte Summe: nichts zu prüfen
        } finally {
            f.delete()
        }
    }
}
