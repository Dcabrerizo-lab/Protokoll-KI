package de.protokollki.ui.screens

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import de.protokollki.data.MeetingVersion
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.engine.LlmProgress
import de.protokollki.engine.TextModel
import de.protokollki.engine.Versions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Oberflächenlogik „Weitere Fassungen“: Auswahl, Prüfung, Standard-Fassungen und E-Mail-Teile. */
class VersionsLogicTest {

    private fun meeting(language: String = "de", versions: List<MeetingVersion> = emptyList()) = Meeting(
        id = "m1", title = "Teamsitzung Fuhrpark", createdAt = 1_764_000_000_000L, audioFile = "",
        status = MeetingStatus.DONE, language = language,
        segments = listOf(
            Segment(0, 0f, 5f, "Die Tour Nord wird ab März geteilt."),
            Segment(1, 5f, 9f, "Ich hole bis Freitag drei Angebote ein."),
        ),
        speakers = listOf(Speaker(0, "Herr Wagner"), Speaker(1, "Frau Becker"), Speaker(2, "Person 3")),
        participants = listOf("Herr Okafor", "frau becker"),
        summary = Summary(overview = "Besprochen wurden die Telefonanlage und die Teilung der Tour Nord."),
        tasks = listOf(
            TaskItem("Drei Angebote einholen", "Frau Becker", "Freitag", id = "t1"),
            TaskItem("Tour Nord aufteilen", "Herr Wagner", "offen", id = "t2"),
            TaskItem("Protokoll verteilen", "alle", "offen", id = "t3"),
            TaskItem("Rückruf", "offen", "offen", id = "t4"),
        ),
        versions = versions,
    )

    @Test
    fun peopleComeFromTasksSpeakersAndParticipantsWithoutDuplicates() {
        // Verantwortliche zuerst; „alle“, „offen“ und unbenannte Sprecher fallen weg; Groß/klein egal
        assertEquals(listOf("Frau Becker", "Herr Wagner", "Herr Okafor"), VersionsLogic.people(meeting()))
    }

    @Test
    fun languagesExcludeMeetingLanguage() {
        val de = VersionsLogic.languages("de")
        assertFalse("de" in de)
        assertEquals("en", de.first())
        assertEquals(Versions.LANGUAGE_NAMES.size - 1, de.size)
        assertTrue("de" in VersionsLogic.languages("en"))
        assertFalse("en" in VersionsLogic.languages("en"))
        // unbekannte Besprechungssprache gilt als Deutsch
        assertFalse("de" in VersionsLogic.languages("auto"))
    }

    @Test
    fun languageLabelsInBothUiLanguages() {
        assertEquals("Französisch", VersionsLogic.languageLabel("fr", english = false))
        assertEquals("French", VersionsLogic.languageLabel("fr", english = true))
        assertEquals("Türkisch", VersionsLogic.languageLabel("tr", english = false))
    }

    @Test
    fun requestNeedsRoleNameOrLanguage() {
        val m = meeting()
        assertEquals(Versions.Request("kurzfassung"), VersionsLogic.request(m, "kurzfassung", role = "egal", lang = "fr"))
        assertNull(VersionsLogic.request(m, "rolle", role = "  "))
        assertEquals(Versions.Request("rolle", "Leitung"), VersionsLogic.request(m, "rolle", role = " Leitung "))
        assertNull(VersionsLogic.request(m, "meine_aufgaben", role = ""))
        assertEquals(Versions.Request("meine_aufgaben", "Frau Becker"), VersionsLogic.request(m, "meine_aufgaben", "Frau Becker"))
        assertEquals(Versions.Request("uebersetzung", lang = "fr"), VersionsLogic.request(m, "uebersetzung", lang = "fr"))
        assertNull("nicht in die eigene Sprache", VersionsLogic.request(m, "uebersetzung", lang = "de"))
        assertNull(VersionsLogic.request(m, "uebersetzung", lang = "xx"))
        assertNull(VersionsLogic.request(m, "unbekannt"))
        // Fachsystem-Entwürfe (Versions.FACH_KINDS) haben einen eigenen Einstieg (Fachsystem-Export),
        // Branchen-Fassungen erscheinen nur für die gewählte Branche (VersionsLogic.branchKinds),
        // die Kurzfassung für Gäste über eigene Knöpfe je Sprache der Gäste.
        assertEquals(Versions.KINDS.toSet(), VersionsLogic.CREATE_KINDS.toSet() + Versions.FACH_KINDS +
            Versions.BRANCH_LLM_KINDS + Versions.RULE_KINDS + de.protokollki.engine.GuestSummary.KIND)
    }

    @Test
    fun missingSkipsExistingVersionsAndDuplicates() {
        val v = MeetingVersion("v1", "kurzfassung", lang = "de", text = "x")
        val r = MeetingVersion("v2", "rolle", role = "Leitung", lang = "de", text = "x")
        val m = meeting(versions = listOf(v, r))
        val reqs = listOf(Versions.Request("kurzfassung"), Versions.Request("email"), Versions.Request("email"),
            Versions.Request("rolle", "leitung"), Versions.Request("rolle", "Team"))
        assertEquals(listOf(Versions.Request("email"), Versions.Request("rolle", "Team")), VersionsLogic.missing(m, reqs))
        // englische Besprechung: deutsche Kurzfassung zählt nicht
        assertEquals(listOf(Versions.Request("kurzfassung")),
            VersionsLogic.missing(meeting("en", listOf(v)), listOf(Versions.Request("kurzfassung"))))
    }

    @Test
    fun autoKindsParseAndFormat() {
        assertEquals(emptySet<String>(), VersionsLogic.parseKinds(null))
        assertEquals(emptySet<String>(), VersionsLogic.parseKinds(""))
        assertEquals(setOf("email", "kurzfassung"), VersionsLogic.parseKinds("email, kurzfassung,rolle,quatsch"))
        assertEquals("kurzfassung,email", VersionsLogic.formatKinds(setOf("email", "kurzfassung", "rolle")))
        assertEquals(listOf(Versions.Request("kurzfassung"), Versions.Request("leichte_sprache")),
            VersionsLogic.autoRequests(setOf("leichte_sprache", "kurzfassung")))
        // Standard: keine
        assertTrue(VersionsLogic.autoRequests(VersionsLogic.parseKinds(null)).isEmpty())
        assertTrue(VersionsLogic.AUTO_KINDS.all { VersionsLogic.needsModel(it) })
        assertFalse(VersionsLogic.needsModel("meine_aufgaben"))
    }

    @Test
    fun emailSubjectFromFirstLine() {
        val (s, b) = VersionsLogic.emailParts("Betreff: Teamsitzung Fuhrpark\n\nLiebe Kolleginnen,\nBeschlüsse:\n- Tour Nord", "Fallback")
        assertEquals("Teamsitzung Fuhrpark", s)
        assertEquals("Liebe Kolleginnen,\nBeschlüsse:\n- Tour Nord", b)
        assertEquals("Ergebnisse" to "Hallo", VersionsLogic.emailParts("**Betreff:** Ergebnisse\nHallo", "F"))
        assertEquals("Minutes" to "Dear all", VersionsLogic.emailParts("Subject: Minutes\nDear all", "F"))
        assertEquals("F" to "Hallo zusammen", VersionsLogic.emailParts("  Hallo zusammen  ", "F"))
        assertEquals("F" to "Text", VersionsLogic.emailParts("Betreff:\nText", "F"))
    }

    @Test
    fun stepParsesGenerateAllProgress() {
        assertEquals(2 to 3, VersionsLogic.step("Weitere Fassung 2 von 3 …"))
        assertNull(VersionsLogic.step("Lade Sprachmodell …"))
    }

    @Test
    fun sortedNewestFirst() {
        val a = MeetingVersion("a", "kurzfassung", createdAt = 1)
        val b = MeetingVersion("b", "email", createdAt = 3)
        val c = MeetingVersion("c", "aktenvermerk", createdAt = 2)
        assertEquals(listOf("b", "c", "a"), VersionsLogic.sorted(listOf(a, b, c)).map { it.id })
    }

    /** Ablauf wie am Handy: Anfrage aus der Auswahl → generateAll mit Testmodell → merge in die Besprechung. */
    @Test
    fun shortSummaryFromSelectionWithFakeModel() {
        val m = meeting()
        val model = object : TextModel {
            override val contextSize = 4096
            override fun countTokens(text: String) = text.length / 3
            override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                                  grammar: String?, progress: LlmProgress?): String =
                user.lines().first { it.startsWith("Zusammenfassung: ") }.removePrefix("Zusammenfassung: ")
        }
        val req = VersionsLogic.request(m, "kurzfassung")!!
        val steps = mutableListOf<Pair<Int, Int>?>()
        val out = Versions.generateAll(m, listOf(req, VersionsLogic.request(m, "meine_aufgaben", "Frau Becker")!!), model) { _, t ->
            steps += VersionsLogic.step(t); true
        }
        assertEquals(listOf("kurzfassung", "meine_aufgaben"), out.map { it.kind })
        assertEquals(m.summary.overview, out[0].text)
        assertTrue(out[1].text.contains("Drei Angebote einholen"))
        assertEquals(listOf(1 to 2, 2 to 2), steps.filterNotNull().distinct())
        val merged = Versions.merge(m.versions, out)
        assertNotNull(merged.firstOrNull { it.kind == "kurzfassung" })
        assertTrue(VersionsLogic.missing(m.copy(versions = merged), listOf(req)).isEmpty())
    }

    @Test
    fun branchKindsOnlyForChosenBranche() {
        assertEquals(listOf("fortbildungsnachweis"), VersionsLogic.branchKinds("ALLGEMEIN"))
        assertEquals(listOf("fristen", "stellungnahme", "fortbildungsnachweis"), VersionsLogic.branchKinds("MITBESTIMMUNG"))
        assertFalse("hilfeplan" in VersionsLogic.branchKinds("SOZIAL", listOf("EINGLIEDERUNGSHILFE")))
        val all = de.protokollki.data.Branche.entries.flatMap { VersionsLogic.branchKinds(it.name) }.toSet()
        all.forEach { k ->
            assertTrue(k, VersionsLogic.kindLabel(k) != k)
            assertTrue(k, VersionsLogic.kindHint(k).isNotEmpty())
            assertTrue(k, k in Versions.KINDS)
        }
        assertFalse(VersionsLogic.needsModel("fristen"))
        assertTrue(VersionsLogic.needsModel("sis"))
    }

    @Test
    fun branchRequestsKeepRole() {
        val m = meeting()
        assertEquals(Versions.Request("fristen", "MAVO"), VersionsLogic.request(m, "fristen", "MAVO"))
        assertEquals(Versions.Request("sis", "Frau Becker"), VersionsLogic.request(m, "sis", " Frau Becker "))
        assertEquals(Versions.Request("mitgliederinfo"), VersionsLogic.request(m, "mitgliederinfo", "egal"))
        assertEquals("12/30/50%", VersionsLogic.quorumRole("12", "30", "50 %"))
        assertEquals("12", VersionsLogic.quorumRole("12", "", ""))
        assertEquals("BetrVG", VersionsLogic.defaultRole(m, "fristen", "MITBESTIMMUNG"))
        assertEquals("", VersionsLogic.defaultRole(m, "fristen", "RECHT"))
    }
}
