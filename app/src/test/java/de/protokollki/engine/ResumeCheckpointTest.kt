package de.protokollki.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** V1 (20.12.2026): Zwischenstand der Verarbeitung, damit ein Abbruch durch Android nicht alles kostet. */
class ResumeCheckpointTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun audio(bytes: Int = 64_044): String {
        val dir = tmp.newFolder()
        val f = File(dir, "audio.wav"); f.writeBytes(ByteArray(bytes))
        return f.absolutePath
    }

    private val turns = listOf(Transcriber.Turn(0f, 3.5f, 0), Transcriber.Turn(3.5f, 9.25f, 1), Transcriber.Turn(9.25f, 12f, 0))

    @Test fun sprecherZwischenstandWirdGenauSoUebernommen() {
        val a = audio()
        val key = ResumeCheckpoint.key(a, 0, 3, "premium", "de")
        assertTrue(ResumeCheckpoint.saveTurns(a, key, turns))
        assertEquals(turns, ResumeCheckpoint.loadTurns(a, key))
    }

    @Test fun andereEinstellungenOderAndereAufnahme_rechnetNeu() {
        val a = audio()
        val key = ResumeCheckpoint.key(a, 0, 3, "premium", "de")
        ResumeCheckpoint.saveTurns(a, key, turns)
        assertNull(ResumeCheckpoint.loadTurns(a, ResumeCheckpoint.key(a, 2, 3, "premium", "de")))
        assertNull(ResumeCheckpoint.loadTurns(a, ResumeCheckpoint.key(a, 0, 4, "premium", "de")))
        assertNull(ResumeCheckpoint.loadTurns(a, ResumeCheckpoint.key(a, 0, 3, "standard", "de")))
        assertNull(ResumeCheckpoint.loadTurns(a, ResumeCheckpoint.key(a, 0, 3, "premium", "en")))
        File(a).appendBytes(ByteArray(32))   // Aufnahme verändert
        assertNotEquals(key, ResumeCheckpoint.key(a, 0, 3, "premium", "de"))
        assertNull(ResumeCheckpoint.loadTurns(a, ResumeCheckpoint.key(a, 0, 3, "premium", "de")))
    }

    @Test fun kaputteOderFremdeDatei_rechnetNeuOhneAbsturz() {
        val a = audio()
        val key = ResumeCheckpoint.key(a, 0, 0, "premium", "de")
        val f = ResumeCheckpoint.file(a)
        for (bad in listOf("", "{", "[]", """{"version":1,"key":"$key","turns":[[1,0.5,0]]}""",
            """{"version":1,"key":"$key","turns":[[0,1,-1]]}""", """{"version":2,"key":"$key","turns":[]}""",
            """{"version":1,"key":"$key","turns":[["x",1,0]]}""")) {
            f.writeText(bad)
            assertNull(bad, ResumeCheckpoint.loadTurns(a, key))
        }
    }

    @Test fun ohneOrdnerWirdNichtsAngelegt_undLoeschenRaeumtAuf() {
        val gone = File(tmp.root, "geloescht/audio.wav").absolutePath
        assertFalse(ResumeCheckpoint.saveTurns(gone, "k", turns))
        assertFalse(File(tmp.root, "geloescht").exists())
        val a = audio()
        ResumeCheckpoint.saveTurns(a, "k", turns)
        ResumeCheckpoint.delete(a)
        assertFalse(ResumeCheckpoint.file(a).exists())
    }

    private fun w(start: Float, end: Float, word: String, gain: Float = 1f) =
        LiveWords.Window(start, end, gain, start.toLong() * 31, listOf(TokenAlign.Word(word, start + 0.1f, start + 0.4f)))

    @Test fun fensterWerdenGesammeltUndMitLiveFensternGesichert() {
        val a = audio()
        var t = 0L
        val saver = ResumeCheckpoint.WindowSaver(a, listOf(w(0f, 20f, "live")), everyMs = 15_000L, now = { t })
        saver.add(w(20f, 40f, "eins"))
        assertFalse("vor Ablauf der Frist nicht geschrieben", LiveWords.file(a).exists())
        t = 15_000L
        saver.add(w(40f, 60f, "zwei"))
        val d = LiveWords.load(a, LiveWords.PARAKEET_MODEL)!!
        assertEquals(listOf("live", "eins", "zwei"), d.windows.map { it.words.single().text })
        // Neu erkanntes Fenster ersetzt das Live-Fenster mit gleichem Beginn (andere Verstärkung)
        saver.add(w(0f, 20f, "neu", gain = 2f)); saver.flush()
        val d2 = LiveWords.load(a, LiveWords.PARAKEET_MODEL)!!
        assertEquals(listOf("neu", "eins", "zwei"), d2.windows.map { it.words.single().text })
        assertEquals(2, saver.writes)
        saver.flush()
        assertEquals("ohne Neues kein weiteres Schreiben", 2, saver.writes)
    }

    @Test fun gesicherteFensterWerdenBeimFortsetzenGefunden() {
        val a = audio()
        val saver = ResumeCheckpoint.WindowSaver(a, emptyList())
        val win = LiveWords.Window(25.0f, 49.875f, 1.4125375f, 123456789L, listOf(TokenAlign.Word("Dienstplan", 26f, 26.6f)))
        saver.add(win); saver.flush()
        val lookup = LiveWords.Lookup(LiveWords.load(a, LiveWords.PARAKEET_MODEL)!!)
        val found = lookup.find(25.0f, 49.875f, 1.4125375f, 123456789L)
        assertEquals(win.words, found?.words)
        assertNull("anderes Audio", lookup.find(25.0f, 49.875f, 1.4125375f, 1L))
    }
}
