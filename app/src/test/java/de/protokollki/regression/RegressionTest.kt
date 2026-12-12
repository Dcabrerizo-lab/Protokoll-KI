package de.protokollki.regression

import de.protokollki.data.MeetingNote
import de.protokollki.data.MeetingStatus
import de.protokollki.data.Segment
import de.protokollki.data.meetingFromJson
import de.protokollki.data.validMeetingId
import de.protokollki.export.sanitizeFileName
import de.protokollki.privacy.RedactionPlan
import de.protokollki.privacy.Redactor
import de.protokollki.service.ProcessingRules
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressionstests: jeder Fall war einmal ein echter Fehler (Nummern siehe docs/testbibliothek.md).
 * Fälle mit derselben Regel am PC stehen in app/src/test/resources/regression_paritaet.json und werden auch von
 * pc/tests/test_regression.py geprüft. Neue Funde kommen mit Prüfungsnummer hierher.
 */
class RegressionTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("regression_paritaet.json")!!.readText())

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    private fun meetingJson(id: String) = JSONObject()
        .put("id", id).put("title", "t").put("createdAt", 1L).put("audioFile", "").put("status", "RECORDED")

    // P2026-12-02: Kennung einer Besprechung ist der Ordnername – ".." aus einer fremden Datei löschte alle Daten
    @Test
    fun p02_ungueltigeKennungWirdAbgelehnt() {
        golden.getJSONObject("kennungen").getJSONArray("ungueltig").strings().forEach { id ->
            assertFalse("Kennung „$id“", validMeetingId(id))
            val r = runCatching { meetingFromJson(meetingJson(id)) }
            assertTrue("Kennung „$id“ wurde angenommen", r.isFailure)
        }
        assertFalse(validMeetingId(null))
    }

    @Test
    fun p02_gueltigeKennung() {
        golden.getJSONObject("kennungen").getJSONArray("gueltig").strings().forEach { id ->
            assertTrue(validMeetingId(id))
            assertEquals(id, meetingFromJson(meetingJson(id)).id)
        }
    }

    // P2026-12-04: Notizen und Fototext im geschwärzten Export (Parität mit dem PC)
    @Test
    fun p04_notizenUndFototextWerdenGeschwaerzt() {
        val c = golden.getJSONObject("notizen")
        val notes = c.getJSONArray("notes")
        val m = meetingFromJson(meetingJson("n1")).copy(
            sensitiveTerms = c.getJSONArray("terms").strings(),
            notes = (0 until notes.length()).map { i ->
                val n = notes.getJSONObject(i)
                MeetingNote(id = "$i", text = n.getString("text"), ocr = n.getString("ocr"),
                    image = if (n.has("image")) n.getString("image") else null)
            },
        )
        val r = Redactor.redact(m, emptyList())
        val expect = c.getJSONArray("expect")
        assertEquals(expect.length(), r.notes.size)
        r.notes.forEachIndexed { i, n ->
            assertEquals(expect.getJSONArray(i).getString(0), n.text)
            assertEquals(expect.getJSONArray(i).getString(1), n.ocr)
        }
    }

    // P2026-12-07/08: „Frau Weiß“ schwärzt auch „Weiss“; Adressen mit Č, É …
    @Test
    fun p07_p08_schwaerzenEszettUndFremdeGrossbuchstaben() {
        val cases = golden.getJSONArray("schwaerzen")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val plan = RedactionPlan.build(c.getJSONArray("terms").strings(), emptyList())
            assertEquals(c.getString("name"), c.getString("expect"), plan.apply(c.getString("text"), null))
        }
    }

    // P2026-12-09: Dateiname passt in die 255 Bytes der Dateisysteme
    @Test
    fun p09_dateinamePasstIn255Bytes() {
        val cases = golden.getJSONArray("dateinamen")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = sanitizeFileName(c.getString("title"))
            assertTrue(name.isNotEmpty() && name.toByteArray(Charsets.UTF_8).size <= c.getInt("maxBytes"))
        }
    }

    // P2026-12-13: Fehler mitten in der Transkription – „Erneut versuchen“ darf nicht nur den Anfang zusammenfassen
    @Test
    fun p13_teilTranskriptWirdNachFehlerVerworfen() {
        val part = listOf(Segment(0, 0f, 5f, "Guten Morgen"))
        assertTrue(ProcessingRules.segmentsAfterFailure(MeetingStatus.TRANSCRIBING, part).isEmpty())
        // Fehler beim Schreiben des Protokolls: das vollständige Transkript bleibt
        assertEquals(part, ProcessingRules.segmentsAfterFailure(MeetingStatus.SUMMARIZING, part))
        assertEquals(part, ProcessingRules.segmentsAfterFailure(MeetingStatus.DONE, part))
    }

    // P2026-12-14: „Abbrechen“/„Löschen“ einer wartenden Besprechung brach die gerade laufende andere ab
    @Test
    fun p14_abbrechenTrifftNurDieGemeinteBesprechung() {
        assertTrue(ProcessingRules.cancelOnlyQueued("wartet", "laeuft"))
        assertFalse(ProcessingRules.cancelOnlyQueued("laeuft", "laeuft"))
        assertFalse(ProcessingRules.cancelOnlyQueued(null, "laeuft"))     // ohne Kennung wie bisher: laufende abbrechen
        assertFalse(ProcessingRules.cancelOnlyQueued("wartet", null))
    }

    // P2026-12-19: unlesbare meeting.json → Besprechung fehlte in der Liste, die Aufnahme lag unsichtbar herum
    @Test
    fun p19_besprechungAusAufnahmeWiederhergestellt() {
        val dir = java.nio.file.Files.createTempDirectory("pk").toFile().resolve("m_1796637600000")
        dir.mkdirs()
        java.io.File(dir, "meeting.json").writeText("{\"id\": \"m_179")   // abgeschnitten
        assertEquals(null, de.protokollki.data.recoverFromAudio(dir))         // ohne Aufnahme nichts anlegen
        val wav = java.io.File(dir, "audio.wav")
        de.protokollki.audio.WavWriter(wav).use { w -> w.write(ShortArray(32000), 32000) }
        val m = de.protokollki.data.recoverFromAudio(dir)!!
        assertEquals("m_1796637600000", m.id)
        assertEquals(MeetingStatus.RECORDED, m.status)
        assertEquals(wav.absolutePath, m.audioFile)
        assertTrue(m.durationSec in 1.9f..2.1f)
        assertTrue(java.io.File(dir, "meeting.json.defekt").exists())
        // fremder Ordnername wird nie zur Kennung
        val bad = dir.parentFile!!.resolve("..x").apply { mkdirs() }
        assertEquals(null, de.protokollki.data.recoverFromAudio(bad))
        dir.parentFile!!.deleteRecursively()
    }

    // P2026-12-20: sehr große Importe (oder gepackte ZIP-Bomben als .docx) wurden ganz in den Speicher geladen
    @Test
    fun p20_importMitObergrenze() {
        val small = de.protokollki.importdoc.DocumentText.readLimited("Hallo".byteInputStream(), 10)
        assertEquals("Hallo", String(small))
        val r = runCatching { de.protokollki.importdoc.DocumentText.readLimited(ByteArray(11).inputStream(), 10) }
        assertEquals(de.protokollki.importdoc.DocumentText.TOO_BIG, r.exceptionOrNull()?.message)
        // .docx, deren document.xml entpackt über der Grenze liegt (stark gepackt): Meldung statt Speicher voll
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bos).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
            val chunk = ByteArray(1024 * 1024) { ' '.code.toByte() }
            repeat(de.protokollki.importdoc.DocumentText.MAX_TEXT_BYTES / chunk.size + 1) { z.write(chunk) }
            z.closeEntry()
        }
        val d = runCatching { de.protokollki.importdoc.DocumentText.fromDocx(bos.toByteArray().inputStream()) }
        assertEquals(de.protokollki.importdoc.DocumentText.TOO_BIG, d.exceptionOrNull()?.message)
    }

    // P2026-12-30: Zuständige aus dem passenden Belegsatz; „Frau X, ich habe …“ ist keine Zuweisung an Frau X
    @Test fun p30ZustaendigeAusBelegsatz() {
        val cases = golden.getJSONArray("zustaendige")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val arr = c.getJSONArray("segments")
            val segs = (0 until arr.length()).map { j ->
                val s = arr.getJSONArray(j); Segment(s.getInt(0), j.toFloat(), j + 1f, s.getString(1))
            }
            val n = c.getJSONObject("names")
            val names = n.keys().asSequence().associate { it.toInt() to n.getString(it) }
            val got = de.protokollki.engine.ProtocolGenerator.resolveOwner(c.getString("owner"), c.getInt("ref"), segs,
                { names[it] ?: "Person ${it + 1}" }, c.getString("task"), names)
            assertEquals(c.getString("name"), c.getString("out"), got)
        }
    }

    // P2026-12-31: Aufgabe aus einer Bitte: „mir“ = wer bat, „bitte“ weg
    @Test fun p31MirInAufgabeAusBitte() {
        val cases = golden.getJSONArray("ichbezug")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("name"), c.getString("out"),
                de.protokollki.engine.TranscriptRules.ichBezug(c.getString("text"), c.getString("speaker")))
        }
    }

    // P2026-12-32: Halluzinationsfilter löschte echte Sätze („Herr Gerhard“ enthält „ard“, „Musiktherapie“ …)
    @Test fun p32EchteSaetzeSindKeinUntertitelMuell() {
        val cases = golden.getJSONArray("halluzination")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("name"), c.getBoolean("out"),
                de.protokollki.engine.TextCleanup.isHallucination(c.getString("text"), c.getInt("n")))
        }
    }

    // P2026-12-42: „Wir treffen uns am 24. Dezember zur Weihnachtsfeier“ galt als nächste Besprechung
    @Test fun p42FolgeterminNichtBeiAnderemAnlass() {
        val cases = golden.getJSONArray("termin")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val t = de.protokollki.engine.NextMeeting.find(listOf(c.getString("text")))
            val want = c.optJSONArray("out")?.let { listOf(it.getInt(0), it.getInt(1)) }
            assertEquals(c.getString("name"), want, t?.let { listOf(it.day, it.month) })
        }
    }

    // P2026-12-56: teams.json.defekt-… (enthält Schlüssel) blieb für immer liegen → nach 30 Tagen bzw. bei erneutem Beitritt weg
    @Test
    fun p2026_12_56_defekte_teamdatei_wird_geloescht() {
        val dir = kotlin.io.path.createTempDirectory("teams").toFile()
        val now = 1_800_000_000_000L
        val alt = java.io.File(dir, "teams.json.defekt-${now - 31L * 24 * 3600 * 1000}").apply { writeText("x") }
        val neu = java.io.File(dir, "teams.json.defekt-${now - 24L * 3600 * 1000}").apply { writeText("x") }
        val teams = java.io.File(dir, "teams.json").apply { writeText("[]") }
        de.protokollki.team.TeamRepository.dropDamaged(30L * 24 * 3600 * 1000, dir, now)
        assertFalse(alt.exists())
        assertTrue(neu.exists() && teams.exists())
        de.protokollki.team.TeamRepository.dropDamaged(0L, dir, now)
        assertFalse(neu.exists())
        assertTrue(teams.exists())
        dir.deleteRecursively()
    }
}
