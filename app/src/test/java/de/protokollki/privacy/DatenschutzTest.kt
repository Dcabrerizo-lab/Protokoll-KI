package de.protokollki.privacy

import de.protokollki.data.Branche
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingConsent
import de.protokollki.data.Speaker
import de.protokollki.data.TaskItem
import de.protokollki.data.consentFromJson
import de.protokollki.data.toJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.TimeZone

/** Löschprotokoll, Einwilligung und Schwärzen mit Auswahl (App-Seite von docs/datenschutz-pc.md). */
class DatenschutzTest {
    private val utc = TimeZone.getTimeZone("UTC")

    // ------------------------------------------------------------ Löschprotokoll

    @Test fun deletionLogStoresNoContentAndExportsCsv() {
        val f = File.createTempFile("loeschprotokoll", ".jsonl").apply { delete() }
        try {
            val log = DeletionLog(f)
            assertTrue(log.entries().isEmpty())
            log.add("id-1", DeletionLog.WHAT_AUDIO, retentionReason(30), 1_796_302_800_000L)
            log.add("id-2", DeletionLog.WHAT_MEETING, "von Hand; gelöscht\nx", 1_796_302_860_000L)
            f.appendText("kaputt\n")
            val e = log.entries()
            assertEquals(listOf("id-1", "id-2"), e.map { it.meeting })
            assertEquals(setOf("time", "meeting", "what", "reason"),
                org.json.JSONObject(f.readLines().first()).keys().asSequence().toSet())
            assertEquals(
                "Datum;Besprechung (Kennung);Gelöscht;Grund\r\n" +
                    "03.12.2026 13:00;id-1;Aufnahme;Frist 30 Tage\r\n" +
                    "03.12.2026 13:01;id-2;Besprechung;von Hand, gelöscht x\r\n",
                log.csv(utc),
            )
        } finally {
            f.delete()
        }
    }

    // ------------------------------------------------------------ Einwilligung

    private val m = Meeting(
        id = "m", title = "t", createdAt = 1L, audioFile = "",
        participants = listOf("Anna Schmidt", "Ben"),
        speakers = listOf(Speaker(0, "Person 1"), Speaker(1, "Ben"), Speaker(2, "Cem Kaya")),
        chair = "Dora", minuteTaker = "ich",
    )

    @Test fun candidatesFromParticipantsSpeakersAndRoles() {
        assertEquals(listOf("Anna Schmidt", "Ben", "Cem Kaya", "Dora"), Consent.candidates(m))
    }

    @Test fun checkedConsentCountsListedPeople() {
        val c = Consent.checked(listOf("Anna Schmidt", " ", "ben", "Ben"), listed = 4, at = 5L, text = "T")
        assertEquals(MeetingConsent.METHOD_CHECKED, c.method)
        assertEquals(listOf("Anna Schmidt", "ben"), c.participants)
        assertEquals(4, c.total)
        assertEquals(c, consentFromJson(c.toJson()))
        assertEquals(4, c.toJson().getInt("total"))
        // ohne Gesamtzahl bleibt das JSON wie am PC
        assertFalse(c.copy(total = 0).toJson().has("total"))
    }

    @Test fun spokenConsentKeepsOrderedRange() {
        val c = Consent.spoken(12.7f, 3.2f, 9L, "T")
        assertEquals(MeetingConsent.METHOD_SPOKEN, c.method)
        assertEquals(3.2f, c.audioStart)
        assertEquals(12.7f, c.audioEnd)
        assertEquals("0:03–0:12", Consent.range(c))
    }

    @Test fun recommendedForSensitiveFields() {
        assertTrue(Consent.recommendedFor(Branche.MEDIZIN))
        assertTrue(Consent.recommendedFor(Branche.PFLEGE))
        assertTrue(Consent.recommendedFor(Branche.SOZIAL))
        assertTrue(Consent.recommendedFor(Branche.MITBESTIMMUNG))
        assertFalse(Consent.recommendedFor(Branche.VEREIN))
        assertFalse(Consent.recommendedFor(Branche.ALLGEMEIN))
    }

    // ------------------------------------------------------------ Schwärzen mit Auswahl

    @Test fun redactionChoiceReplacesTermsAndKeepsDeselectedHits() {
        val src = m.copy(
            sensitiveTerms = listOf("Anna Schmidt"),
            tasks = listOf(TaskItem("Anna Schmidt anrufen: 0171 1234567 oder 030 9876543", "Dora")),
            consent = MeetingConsent(participants = listOf("Anna Schmidt", "Ben")),
            location = "Haus Schmidt",
        )
        val all = Redactor.redact(src, RedactionChoice())
        assertEquals("Person A anrufen: [Telefon] oder [Telefon]", all.tasks[0].text)
        assertEquals("Haus Person A", all.location)
        assertEquals(listOf("Person A", "Ben"), all.consent!!.participants)

        val choice = RedactionChoice(terms = listOf("Ben"), keep = setOf("0171  1234567"))
        val sel = Redactor.redact(src, choice)
        assertEquals("Anna Schmidt anrufen: 0171 1234567 oder [Telefon]", sel.tasks[0].text)
        assertEquals(listOf("Anna Schmidt", "Person A"), sel.consent!!.participants)
        assertEquals(listOf("Ben" to "Person A", "030 9876543" to "[Telefon]"), Redactor.preview(src, choice))
    }

    @Test fun suggestionsSkipGenericNames() {
        val s = Redactor.suggestedTerms(m.copy(sensitiveTerms = listOf("Diabetes", "ben")))
        assertEquals(
            listOf("Diabetes" to Redactor.SOURCE_DETECTED, "ben" to Redactor.SOURCE_DETECTED,
                "Cem Kaya" to Redactor.SOURCE_PARTICIPANTS, "Dora" to Redactor.SOURCE_PARTICIPANTS),
            s,
        )
    }
}
