package de.protokollki.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallRecordingTest {
    @Test fun `anrufaufnahmen am namen erkennen`() {
        listOf(
            "Anrufaufnahme Max_231204_101530.m4a",
            "Call recording Max_231204_101530.m4a",
            "/storage/emulated/0/Recordings/Call/Anrufaufnahme Pflegekasse.m4a",
            "+4917012345678_20261204101530.amr",
            "0301234567 2026-12-04 10-15.mp3",
            "callrec_0049301234.wav",
            "Gesprächsaufnahme Frau Becker.ogg",
        ).forEach { assertTrue(it, CallRecording.looksLikeCall(it)) }
    }

    @Test fun `andere aufnahmen nicht`() {
        listOf(
            null, "", "Teamsitzung.m4a", "Sprachmemo 12.mp3", "20261204_101530.m4a", "Aufnahme 2026-12-04.wav",
        ).forEach { assertFalse(it.toString(), CallRecording.looksLikeCall(it)) }
    }
}
