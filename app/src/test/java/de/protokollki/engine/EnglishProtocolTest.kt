package de.protokollki.engine

import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Englische Besprechungen: Prompts, englische JSON-Schlüssel, Regeln für Fristen, Verantwortliche und Abstimmungen. */
class EnglishProtocolTest {

    private class FakeModel(val answer: (user: String, grammar: String?) -> String) : TextModel {
        override val contextSize = 16384
        val prompts = mutableListOf<String>()
        val systems = mutableListOf<String>()
        override fun countTokens(text: String) = (text.length * 0.3).toInt() + 1
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: LlmProgress?): String {
            prompts += user; systems += system
            return answer(user, grammar)
        }
    }

    private val segments = listOf(
        Segment(0, 0f, 5f, "Ms Becker, could you please get three quotes by Friday?"),
        Segment(1, 5f, 8f, "Yes, I'll do that. By the way, I've already finished the phone list."),
        Segment(0, 8f, 12f, "Good. We agreed that the move will take place in January."),
    )
    private val speakers = listOf(Speaker(0, "Mr Walker"), Speaker(1, "Ms Becker"))
    private val monday = 1795431600000L // Montag, 23.11.2026

    private val answer = """{"summary": "Short.", "topics": [{"title": "Item 1: Move", "points": ["Quotes are being obtained. [0]"]}],
        "decisions": ["The move will take place in January. [2]"], "open_points": [],
        "tasks": [{"task": "Get three quotes [0]", "owner": "Ms Becker", "due": "Friday"}],
        "completed_tasks": ["A1 [1]"], "sensitive_data": []}"""

    private fun generate(model: TextModel, agenda: List<String> = listOf("Move")) =
        ProtocolGenerator(model, language = Lang.EN).generate(
            "Team", monday, segments, speakers, wantSummary = true, agenda = agenda,
            openTasks = listOf(ProtocolGenerator.OpenTask("A1", "t1", "m0", "Create phone list", "Ms Becker")),
        ) { _, _ -> true }

    @Test
    fun englishPromptGrammarAndParsing() {
        val model = FakeModel { _, grammar ->
            assertTrue(grammar!!.contains("summary"))
            assertTrue(grammar.contains("owner"))
            assertFalse(grammar.contains("verantwortlich"))
            answer
        }
        val r = generate(model)
        assertEquals(1, model.prompts.size)
        val prompt = model.prompts[0]
        assertTrue(prompt.contains("Item 1: Move"))
        assertTrue(prompt.contains("[2] Mr Walker: Good."))
        assertTrue(prompt.contains("A1: Create phone list (Ms Becker)"))
        assertFalse(prompt.contains("Besprechung"))
        assertFalse(model.systems[0].contains("Protokoll"))

        assertEquals("Short.", r.summary.overview)
        assertTrue(r.summary.topics[0].title.startsWith("Item 1"))
        assertEquals("Ms Becker", r.tasks[0].owner)
        assertEquals("Fri, 27 Nov 2026", r.tasks[0].due)
        assertEquals(0, r.tasks[0].ref)
        assertEquals(listOf("t1"), r.completed.map { it.taskId })
        assertTrue(r.summary.decisions.any { it.contains("January") })
    }

    @Test
    fun germanPathUnchangedByLanguageParameter() {
        val de = mutableListOf<String>()
        val model = FakeModel { u, _ -> de += u; """{"zusammenfassung": "", "themen": [], "beschluesse": [], "offene_punkte": [], "aufgaben": [], "erledigte_aufgaben": [], "sensible_daten": []}""" }
        ProtocolGenerator(model).generate("T", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        val model2 = FakeModel { _, _ -> """{"zusammenfassung": "", "themen": [], "beschluesse": [], "offene_punkte": [], "aufgaben": [], "erledigte_aufgaben": [], "sensible_daten": []}""" }
        ProtocolGenerator(model2, language = Lang.DE).generate("T", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        assertEquals(model.prompts, model2.prompts)
        assertTrue(model.prompts[0].contains("Transkript") || model.prompts[0].contains("Gespräch"))
    }

    @Test
    fun modelWithoutOwnerFallsBackToRules() {
        val model = FakeModel { _, _ ->
            """{"summary": "", "topics": [], "decisions": [], "open_points": [],
            "tasks": [{"task": "Get three quotes [0]", "owner": "unknown", "due": "none"}], "completed_tasks": [], "sensitive_data": []}"""
        }
        val r = generate(model, agenda = emptyList())
        assertEquals("Ms Becker", r.tasks[0].owner)       // aus der Anrede „Ms Becker, could you …“
        assertEquals("Fri, 27 Nov 2026", r.tasks[0].due)  // „by Friday“ aus dem Beleg
    }

    @Test
    fun dateResolution() {
        val d = LocalDate.of(2026, 11, 23) // Montag
        assertEquals("Fri, 27 Nov 2026", EnglishRules.resolveDate("by Friday", d))
        assertEquals(LocalDate.of(2026, 11, 24), EnglishRules.parseDate("tomorrow", d))
        assertEquals(LocalDate.of(2026, 12, 4), EnglishRules.parseDate("Fri, 4 Dec 2026", d))
        assertEquals(LocalDate.of(2027, 1, 15), EnglishRules.parseDate("15 January", d))
        assertNull(EnglishRules.parseDate("soon", d))
    }

    @Test
    fun votesAreDetected() {
        val segs = listOf(
            Segment(0, 0f, 3f, "Membership fee: who is in favour of raising the fee to 60 euros?"),
            Segment(0, 3f, 6f, "Five in favour, one against, one abstention. The motion is carried."),
        )
        val votes = EnglishRules.detectVotes(segs)
        assertEquals(1, votes.size)
        assertEquals(5, votes[0].yes)
        assertEquals(1, votes[0].no)
        assertEquals(1, votes[0].abstain)
    }

    @Test
    fun languageDetection() {
        assertEquals(Lang.EN, LanguageDetect.detect("Good morning everyone, thanks for coming. Let's start with the first item on the agenda and then we will look at the budget."))
        assertEquals(Lang.DE, LanguageDetect.detect("Guten Morgen zusammen, danke dass ihr da seid. Wir fangen mit dem ersten Punkt an und dann schauen wir uns den Haushalt an."))
        assertNull(LanguageDetect.detect("Okay."))
        assertEquals(Lang.DE, Lang.of(null))
        assertEquals(Lang.EN, Lang.of("en-GB"))
    }

    @Test
    fun misheardTitledNamesSnapToParticipants() {
        val terms = listOf("Mr Walker", "Ms Becker", "Mr Shaw", "Mr Patel", "Ms Smith")
        assertEquals("Thank you, Mr Walker.", EnglishRules.snapNames("Thank you, Mr Wacker.", terms))
        assertEquals("Ms Becker will get quotes", EnglishRules.snapNames("Ms Backer will get quotes", terms))
        assertEquals("Thank you, Mr Shaw. Next item", EnglishRules.snapNames("Thank you, Mr Shore. Next item", terms))
        assertEquals("And Mr Patel will organise it", EnglishRules.snapNames("And Mr Pat Hell will organise it", terms))
        assertEquals("So Ms Smith will apply", EnglishRules.snapNames("So Ms Smyth will apply", terms))
        // Andere Namen, Namen ohne Anrede und richtige Namen bleiben
        assertEquals("Mr Kruger and Walter and Mr Walker Jones", EnglishRules.snapNames("Mr Kruger and Walter and Mr Walker Jones", terms))
        assertEquals("Mr Wacker", EnglishRules.snapNames("Mr Wacker", emptyList()))
        assertEquals("discussing Mr Kruger from", EnglishRules.snapNames("discussing Mr Kruga from", listOf("Kruger")))
        assertTrue(EnglishRules.addressesAndPhones(listOf(Segment(0, 0f, 1f, "Mr Kruga from twelve Lyndon road."))).contains("twelve Lyndon road"))
        val decided = EnglishRules.explicitDecisions(listOf(Segment(0, 0f, 1f, "Thanks. Then we order from Hollis."),
            Segment(1, 1f, 2f, "Then we move on to the next item. So we need to wait.")))
        assertEquals(listOf("We order from Hollis." to 0), decided)
        // Buchstabierte Anrede und verhörter Anlaut
        assertEquals("Hello Ms Carter, Mr Shaw and Ms Becker", EnglishRules.snapNames(
            listOf(Segment(0, 0f, 1f, "Hello M S Carter, M R Shaw and M S Specker")), listOf("Ms Becker"))[0].text)
        assertEquals("Hello Ms Carter", EnglishRules.normalizeTitles("Hello MS Carter"))
        assertEquals("Mr Walker", EnglishRules.withTitle("Walker", "Mr Walker, please call. Mr. Walker will prepare it."))
        assertEquals("Walker", EnglishRules.withTitle("Walker", "Mr Walker and Ms Walker"))
        assertEquals("Sarah", EnglishRules.withTitle("Sarah", "Sarah, can you chase marketing?"))
        assertEquals("open", EnglishRules.withTitle("open", "Mr open"))
        assertEquals("John M Smith", EnglishRules.normalizeTitles("John M Smith"))
        val nextSentence = EnglishRules.explicitDecisions(listOf(Segment(0, 0f, 1f,
            "So we agree. From March the North Route will be split into two routes. Mr. Walker will prepare a draft.")))
        assertEquals(listOf("From March the North Route will be split into two routes." to 0), nextSentence)
    }

    @Test
    fun sensitiveDataByRules() {
        val segs = listOf(
            Segment(0, 0f, 5f, "Today we are discussing Mr Kruger from twelve Linden Road. Since his fall he has been unsteady."),
            Segment(1, 5f, 9f, "His daughter called, her number is oh seven seven zero zero, nine zero zero one two three. She would like a visit."),
            Segment(0, 9f, 12f, "So we agree: Ms Smith will apply for the higher care level by the twentieth of December."),
            Segment(1, 12f, 15f, "And Mr Patel will organise the walking frame, ideally this week."))
        val found = EnglishRules.addressesAndPhones(segs)
        assertTrue(found.toString(), found.contains("twelve Linden Road"))
        assertTrue(found.toString(), found.any { it.startsWith("oh seven seven zero zero") && it.endsWith("three") })
        val staff = EnglishRules.staffNames(segs)
        assertTrue(staff.containsAll(listOf("smith", "patel")))
        assertEquals(listOf("Mr Kruger"), EnglishRules.clients(segs, staff, allTitled = true))
        assertEquals(listOf("Mr Kruger"), EnglishRules.clients(segs, staff, allTitled = false))
        val handover = listOf(Segment(0, 0f, 5f, "How is Mr Baker doing?"), Segment(1, 5f, 9f, "Mrs Lewis in room three drank very little."))
        assertEquals(listOf("Mrs Lewis"), EnglishRules.clients(handover, emptySet(), allTitled = false))
        assertEquals(listOf("Mr Baker", "Mrs Lewis"), EnglishRules.clients(handover, emptySet(), allTitled = true))
        // Keine Adresse: Datum und Ort
        assertTrue(EnglishRules.addressesAndPhones(listOf(Segment(0, 0f, 1f, "On the fourteenth of June in the City Park."))).isEmpty())
    }
}
