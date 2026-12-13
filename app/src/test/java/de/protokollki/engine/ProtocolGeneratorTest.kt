package de.protokollki.engine

import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Testet den Ablauf mit einem gefälschten Sprachmodell (prüft Prompts und Zusammenführung). */
class ProtocolGeneratorTest {

    private class FakeModel(
        override val contextSize: Int = 16384,
        val tokensPerChar: Double = 0.3,
        val answer: (user: String, grammar: String?) -> String,
    ) : TextModel {
        val prompts = mutableListOf<String>()
        override fun countTokens(text: String) = (text.length * tokensPerChar).toInt() + 1
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: LlmProgress?): String {
            prompts += user
            progress?.onProgress(0, 1, 1); progress?.onProgress(1, 1, 1)
            return answer(user, grammar)
        }
    }

    private val segments = listOf(
        Segment(0, 0f, 5f, "Frau Becker, holen Sie bitte bis Freitag drei Angebote ein?"),
        Segment(1, 5f, 8f, "Ja, mache ich. Die Telefonliste habe ich übrigens schon erledigt."),
        Segment(0, 8f, 12f, "Gut. Bei Frau Schulz in der Lindenstraße 4 gab es einen Sturz."),
    )
    private val speakers = listOf(Speaker(0, "Herr Wagner"), Speaker(1, "Frau Becker"))
    private val monday = 1795431600000L // Montag, 23.11.2026

    private val summaryJson = """{"zusammenfassung": "Kurz.", "themen": [{"titel": "TOP 1: Umzug", "punkte": ["Angebote werden eingeholt. [0]"]}],
        "beschluesse": [], "offene_punkte": [], "aufgaben": [{"aufgabe": "Drei Angebote einholen [0]", "verantwortlich": "Frau Becker", "frist": "Freitag"}],
        "erledigte_aufgaben": ["A1 [1]"], "sensible_daten": ["Frau Schulz", "Lindenstraße 4", "Frau Becker"]}"""

    /** Stimmen, Schreibweisen und Notizen stehen hinter dem Transkript, Feststehendes davor. */
    @Test
    fun lateHeaderFollowsTranscript() {
        val model = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(model).generate("Team", monday, segments, speakers, wantSummary = true,
            agenda = listOf("Umzug"), vocabulary = listOf("Lindenstraße"), participants = listOf("Anna Becker")) { _, _ -> true }
        val p = model.prompts[0]
        val transcript = p.indexOf("Transkript:\n[0] Herr Wagner:")
        assertTrue(p.indexOf("Besprechung: Team\nDatum: ") in 0 until transcript)
        assertTrue(p.indexOf("Teilnehmende laut Einladung: Anna Becker") in 0 until transcript)
        assertTrue(p.indexOf("TOP 1: Umzug") in 0 until transcript)
        assertTrue(p.endsWith("[2] Herr Wagner: ${segments[2].text}\n\nTeilnehmende: Herr Wagner, Frau Becker\n" +
            "Richtige Schreibweise von Namen und Fachbegriffen: Lindenstraße"))
    }

    /**
     * Vorlauf während der Aufnahme: Der Prompt aus dem Anfang der Besprechung stimmt mit dem endgültigen bis ins
     * Transkript überein, auch wenn später neue Stimmen und Begriffe dazukommen ([LlmVorlauf], [PromptCapture]).
     */
    @Test
    fun earlyPromptSharesTranscriptPrefix() {
        val later = segments + Segment(2, 12f, 15f, "Ich bin neu dabei und übernehme die Tour Nord.")
        val sp = speakers + Speaker(2, "Person 3")
        fun capture(segs: List<Segment>, vocab: List<String>) = PromptCapture({ it.length / 3 + 1 }, 8192).run { m ->
            ProtocolGenerator(m).generate("Team", monday, segs, sp.filter { s -> segs.any { it.speakerId == s.id } },
                wantSummary = true, vocabulary = vocab) { _, _ -> true }
        }!!
        val early = capture(segments, emptyList())
        val full = capture(later, listOf("Tour Nord"))
        assertEquals(early.system, full.system)
        assertEquals(early.cacheLevels, full.cacheLevels)
        val common = early.user.commonPrefixWith(full.user)
        assertTrue(common.endsWith("[2] Herr Wagner: ${segments[2].text}\n"))
        assertTrue(full.user.contains("Teilnehmende: Herr Wagner, Frau Becker, Person 3"))
    }

    /**
     * Sprachnotiz: die Notiz-Regel steht vor den Kopfdaten (fester Anfang, schon während der Aufnahme eingelesen);
     * der frühe Prompt teilt den Anfang bis ins Transkript.
     */
    @Test
    fun notePromptKeepsRuleBeforeTranscript() {
        val note = listOf(Segment(0, 0f, 4f, "Hausbesuch bei Frau Meier, Blutdruck gemessen."),
            Segment(0, 4f, 8f, "Ich rufe morgen den Hausarzt an."))
        val sp = listOf(Speaker(0, "Anna Becker"))
        fun capture(segs: List<Segment>) = PromptCapture({ it.length / 3 + 1 }, 8192).run { m ->
            ProtocolGenerator(m).generate("Notiz", monday, segs, sp, wantSummary = true,
                noteRule = NoteDoc.RULE) { _, _ -> true }
        }!!
        val early = capture(note.take(1))
        val full = capture(note)
        val transcript = full.user.indexOf("Transkript:\n[0] Anna Becker:")
        assertTrue(full.user.indexOf(NoteDoc.RULE) in 0 until transcript)
        assertTrue(early.user.commonPrefixWith(full.user).endsWith("[0] Anna Becker: ${note[0].text}\n"))
    }

    /** Sprachwechsel: Hinweis zu den Sprachen hängt vom Transkript ab und steht dahinter (Vorlauf bleibt nutzbar). */
    @Test
    fun crossLingualRuleFollowsTranscript() {
        val model = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(model, language = Lang.DE, spoken = Lang.DE, alsoSpoken = listOf(Lang.TR))
            .generate("Team", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        val p = model.prompts[0]
        val rule = p.indexOf(ProtocolGenerator.crossLingualRule(Lang.DE, listOf(Lang.TR)))
        assertTrue(rule > p.indexOf("[2] Herr Wagner: ${segments[2].text}"))
    }

    /** Zwischenstand während des Schreibens: nur fertige Teile, nichts Halbes; stabile Aufgaben-Kennungen. */
    @Test
    fun previewShowsOnlyFinishedParts() {
        assertEquals(null, ProtocolGenerator.previewOf("""{"zusammenfassung": "Das Team pla"""))
        val p1 = ProtocolGenerator.previewOf("""{"zusammenfassung": "Kurz [1].", "themen": [{"titel": "Umzug", "punkte": ["Termin im M""", 5)!!
        assertEquals("Kurz.", p1.summary.overview)
        assertEquals(listOf("Umzug"), p1.summary.topics.map { it.title })
        assertTrue(p1.summary.topics[0].points.isEmpty())
        val p2 = ProtocolGenerator.previewOf(summaryJson.substringBefore("\"erledigte_aufgaben\""), 5)!!
        assertEquals(listOf("Angebote werden eingeholt."), p2.summary.topics[0].points)
        assertEquals(listOf("Drei Angebote einholen"), p2.tasks.map { it.text })
        assertEquals(p2, ProtocolGenerator.previewOf(summaryJson.substringBefore("\"erledigte_aufgaben\""), 5))
    }

    /**
     * Gefühlte Wartezeit: Der Generator meldet Zwischenstände, sobald das Modell Text liefert; das Ergebnis ist
     * dasselbe wie ohne Anzeige.
     */
    @Test
    fun generatorReportsPreviewsAndSameResult() {
        val streaming = FakeModel { _, _ -> summaryJson }
        val parts = listOf(summaryJson.take(40), summaryJson.take(160), summaryJson.take(300))
        val model = object : TextModel {
            override val contextSize = streaming.contextSize
            override fun countTokens(text: String) = streaming.countTokens(text)
            override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                                  grammar: String?, progress: LlmProgress?): String {
                parts.forEach { (progress as? LlmTextProgress)?.onText(it) }
                return streaming.complete(system, user, maxTokens, temperature, grammar, progress)
            }
        }
        val seen = mutableListOf<ProtocolPreview>()
        val withPreview = ProtocolGenerator(model).generate("Team", monday, segments, speakers, wantSummary = true,
            progress = object : ProtocolGenerator.Progress {
                override fun update(fraction: Float, text: String) = true
                override fun preview(p: ProtocolPreview) { seen += p }
            })
        val plain = ProtocolGenerator(FakeModel { _, _ -> summaryJson }).generate("Team", monday, segments, speakers,
            wantSummary = true) { _, _ -> true }
        assertTrue(seen.isNotEmpty())
        assertEquals(seen, seen.distinct())
        assertEquals("Kurz.", seen.last().summary.overview)
        assertEquals(plain.summary, withPreview.summary)
        assertEquals(plain.tasks.map { it.copy(id = "") }, withPreview.tasks.map { it.copy(id = "") })
    }

    /** P2026-12-63: beim Schreiben kommt eine Restzeit an, am Ende wird sie gelöscht; der Anteil sinkt nie. */
    @Test
    fun generatorReportsEtaWhileWriting() {
        val model = object : TextModel {
            val inner = FakeModel { _, _ -> summaryJson }
            override val contextSize = inner.contextSize
            override fun countTokens(text: String) = inner.countTokens(text)
            override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                                  grammar: String?, progress: LlmProgress?): String {
                for (i in 0..10) progress?.onProgress(0, i * 100, 1000)
                for (i in 0..10) progress?.onProgress(1, i * 20, maxTokens)
                return inner.complete(system, user, maxTokens, temperature, grammar, progress)
            }
        }
        val etas = mutableListOf<LlmEta.State?>()
        val fractions = mutableListOf<Float>()
        ProtocolGenerator(model).generate("Team", monday, segments, speakers, wantSummary = true,
            progress = object : ProtocolGenerator.Progress {
                override fun update(fraction: Float, text: String): Boolean { fractions += fraction; return true }
                override fun eta(s: LlmEta.State?) { etas += s }
            })
        assertTrue(etas.size >= 22)
        assertEquals(null, etas.last())
        assertEquals(fractions, fractions.sorted())
        assertEquals(1f, fractions.last(), 0f)
    }

    @Test
    fun promptCaptureStopsAtFirstCall() {
        var after = false
        val call = PromptCapture({ 1 }, 4096).run { m ->
            m.complete("S", "U", 10, 0f, null, null)
            after = true
        }
        assertEquals("U", call!!.user)
        assertEquals(null, call.cacheLevels)
        assertTrue(!after)
        assertEquals(null, PromptCapture({ 1 }, 4096).run { })
    }

    @Test
    fun singlePassProducesEverything() {
        val model = FakeModel { _, grammar ->
            assertTrue(grammar!!.contains("erledigte_aufgaben"))
            summaryJson
        }
        val r = ProtocolGenerator(model).generate(
            "Team", monday, segments, speakers, wantSummary = true,
            agenda = listOf("Umzug", "Sonstiges"),
            openTasks = listOf(ProtocolGenerator.OpenTask("A1", "t1", "m0", "Telefonliste erstellen", "Frau Becker")),
        ) { _, _ -> true }

        assertEquals(1, model.prompts.size)                       // nur ein LLM-Durchgang
        val prompt = model.prompts[0]
        assertTrue(prompt.contains("TOP 1: Umzug"))
        assertTrue(prompt.contains("A1: Telefonliste erstellen (Frau Becker)"))
        assertTrue(prompt.contains("[2] Herr Wagner: Gut."))      // Zeilennummern für Quellen
        assertEquals(listOf(0), r.summary.topics[0].refs)
        assertEquals("Fr., 27.11.2026", r.tasks[0].due)           // Frist exakt berechnet
        assertEquals(0, r.tasks[0].ref)
        assertEquals(listOf("t1"), r.completed.map { it.taskId })
        assertEquals(1, r.completedRefs["t1"])
        assertEquals(listOf("Frau Schulz", "Lindenstraße 4"), r.sensitiveTerms) // Teilnehmende nicht
    }

    @Test
    fun verbatimModeOnlyExtractsTasks() {
        val model = FakeModel { _, _ ->
            """{"aufgaben": [{"aufgabe": "Liste schreiben [1]", "verantwortlich": "offen", "frist": "Freitag"}, {"aufgabe": "Bericht senden [1]", "verantwortlich": "offen", "frist": "morgen"}], "erledigte_aufgaben": [], "sensible_daten": []}"""
        }
        val r = ProtocolGenerator(model).generate("T", monday, segments, speakers, wantSummary = false) { _, _ -> true }
        assertTrue(r.summary.isEmpty)
        assertEquals("Fr., 27.11.2026", r.tasks[0].due)
        assertEquals("offen", r.tasks[1].due)          // "morgen" fällt im Gespräch nicht: nicht erfinden
        assertTrue(model.prompts[0].contains("immer leere Liste"))
    }

    @Test
    fun longMeetingUsesMapReduceAndKeepsGlobalLineNumbers() {
        val many = (0 until 400).map { Segment(it % 2, it.toFloat(), it + 1f, "Beitrag Nummer $it mit etwas Inhalt zur Planung.") }
        val model = FakeModel(contextSize = 4096) { user, grammar ->
            if (grammar == null) "- Notiz [${Regex("\\[(\\d+)]").find(user.substringAfter("Transkript:"))!!.groupValues[1]}]"
            else summaryJson
        }
        val r = ProtocolGenerator(model).generate("Lang", monday, many, speakers, wantSummary = true) { _, _ -> true }
        val notes = model.prompts.dropLast(1)
        assertTrue("mehrere Abschnitte erwartet", notes.size >= 2)
        // jeder Abschnitt beginnt mit einer höheren globalen Zeilennummer
        val firstLines = notes.map { Regex("\\[(\\d+)] ").find(it.substringAfter("Transkript:"))!!.groupValues[1].toInt() }
        assertEquals(firstLines.sorted(), firstLines)
        assertTrue(firstLines.last() > 0)
        assertTrue(model.prompts.last().contains("Notizen zu Teil 2"))
        assertEquals("TOP 1: Umzug", r.summary.topics[0].title)
    }

    @Test
    fun cancelStopsProcessing() {
        val model = FakeModel { _, _ -> summaryJson }
        try {
            ProtocolGenerator(model).generate("T", monday, segments, speakers, true) { _, _ -> false }
            throw AssertionError("Abbruch erwartet")
        } catch (e: LlmException) {
            assertEquals(0, model.prompts.size)
        }
    }

    @Test
    fun templateAndVocabularyReachThePrompt() {
        val model = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(model).generate(
            "Vorstand", monday, segments, speakers, wantSummary = true,
            template = ProtocolTemplate.VEREINSSITZUNG,
            vocabulary = listOf("Kowalczyk", "SGB XI"),
        ) { _, _ -> true }
        val prompt = model.prompts.single()
        assertTrue(prompt.contains("Art: Vereinssitzung"))
        assertTrue(prompt.contains("Abstimmung: X Ja, Y Nein, Z Enthaltungen"))
        assertTrue(prompt.contains("Richtige Schreibweise von Namen und Fachbegriffen: Kowalczyk, SGB XI"))
    }

    @Test
    fun vocabularyStaysBehindCachedPrefix() {
        // Fachbegriffe ändern sich je Besprechung: sie dürfen nicht im vorberechneten Präfix stehen,
        // sonst wäre der gespeicherte KV-Zustand der Regeln nicht wiederverwendbar.
        val prefixes = mutableListOf<String>()
        val users = mutableListOf<String>()
        val model = object : TextModel {
            override val contextSize = 16384
            override fun countTokens(text: String) = text.length / 3 + 1
            override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                                  grammar: String?, progress: LlmProgress?) = summaryJson
            override fun completeCached(system: String, user: String, maxTokens: Int, temperature: Float,
                                        grammar: String?, progress: LlmProgress?, cachePrefix: String): String {
                prefixes += cachePrefix
                users += user
                return summaryJson
            }
        }
        for (vocab in listOf(listOf("Hilfeplan", "MVG-EKD"), listOf("Kowalczyk"))) {
            ProtocolGenerator(model).generate("BR", monday, segments, speakers, wantSummary = true,
                template = ProtocolTemplate.GREMIENSITZUNG, vocabulary = vocab) { _, _ -> true }
        }
        assertEquals(2, prefixes.size)
        assertEquals(prefixes[0], prefixes[1])   // gleicher Präfix trotz anderem Wortschatz
        assertTrue(prefixes[0].contains("Vorlage Betriebsrats-/MAV-Sitzung"))
        assertTrue(!prefixes[0].contains("Hilfeplan") && !prefixes[0].contains("Richtige Schreibweise"))
        users.forEach { assertTrue(it.startsWith(prefixes[0])) }
        assertTrue(users[0].contains("Richtige Schreibweise von Namen und Fachbegriffen: Hilfeplan, MVG-EKD"))
        assertTrue(users[0].contains("Art: Betriebsrats-/MAV-Sitzung"))
    }

    @Test
    fun everyTemplateExceptGeneralHasRules() {
        ProtocolTemplate.entries.forEach { t ->
            val rule = ProtocolGenerator.templateRule(t)
            if (t == ProtocolTemplate.ALLGEMEIN) assertEquals(null, rule)
            else assertTrue("Regel fehlt: $t", !rule.isNullOrBlank())
        }
        val general = ProtocolGenerator.extraRules(false, false)
        assertTrue(!general.contains("Vorlage"))
    }

    @Test
    fun socialTemplatesReachThePrompt() {
        val expected = mapOf(
            ProtocolTemplate.HILFEPLANGESPRAECH to "\"Vereinbarte Hilfen\", \"Zuständigkeiten\", \"Nächster Termin\"",
            ProtocolTemplate.TEAMSITZUNG to "Vorlage Teamsitzung",
            ProtocolTemplate.ELTERNGESPRAECH to "\"Anlass\", \"Sichtweise der Fachkräfte\", \"Sichtweise der Eltern\", \"Vereinbarungen\"",
            ProtocolTemplate.SUPERVISION to "nur mit Kürzel",
        )
        expected.forEach { (t, phrase) ->
            val model = FakeModel { _, _ -> summaryJson }
            ProtocolGenerator(model).generate("Runde", monday, segments, speakers, wantSummary = true, template = t) { _, _ -> true }
            val prompt = model.prompts.single()
            assertTrue("Art fehlt: $t", prompt.contains("Art: ${t.label}"))
            assertTrue("Regel fehlt: $t", prompt.contains(phrase))
        }
    }

    @Test
    fun clientTemplatesTreatAddressedPersonsAsSensitive() {
        assertEquals(
            setOf(ProtocolTemplate.FALLBESPRECHUNG, ProtocolTemplate.UEBERGABE,
                ProtocolTemplate.HILFEPLANGESPRAECH, ProtocolTemplate.SUPERVISION),
            ProtocolTemplate.entries.filter { it.concernsClients }.toSet(),
        )
        val segs = listOf(
            Segment(0, 0f, 4f, "Bei Herrn Kühn gab es seit dem Umzug Schlafprobleme."),
            Segment(1, 4f, 8f, "Das sehe ich auch so."),
        )
        val empty = summaryJson.replace("[\"Frau Schulz\", \"Lindenstraße 4\", \"Frau Becker\"]", "[]")
            // ohne Aufgaben: deren Beleg [0] wäre hier der Satz über Herrn Kühn und machte ihn zum Verantwortlichen
            .replace("[{\"aufgabe\": \"Drei Angebote einholen [0]\", \"verantwortlich\": \"Frau Becker\", \"frist\": \"Freitag\"}]", "[]")
        listOf(ProtocolTemplate.FALLBESPRECHUNG, ProtocolTemplate.HILFEPLANGESPRAECH, ProtocolTemplate.SUPERVISION).forEach { t ->
            val r = ProtocolGenerator(FakeModel { _, _ -> empty }).generate(
                "Runde", monday, segs, speakers, wantSummary = true, template = t) { _, _ -> true }
            assertTrue("$t: ${r.sensitiveTerms}", r.sensitiveTerms.any { it.contains("Kühn") })
        }
    }

    @Test
    fun highlightsMarkLinesAndAddRule() {
        val model = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(model).generate("Team", monday, segments, speakers, wantSummary = true,
            highlights = listOf(6f)) { _, _ -> true }
        val prompt = model.prompts.single()
        assertTrue(prompt.contains("[1] [MARKIERT] Frau Becker: Ja, mache ich."))
        assertTrue(prompt.contains("[0] Herr Wagner: Frau Becker"))          // nicht markierte Zeile unverändert
        assertTrue(prompt.contains("während der Aufnahme als besonders wichtig markiert"))
        // Kennzeichnung, die das Modell in die Antwort übernimmt, wird entfernt
        assertEquals("Text." to 5, ProtocolGenerator.splitRef("[MARKIERT] Text. [5]", 10))
    }

    @Test
    fun noHighlightsKeepPromptByteIdentical() {
        val a = FakeModel { _, _ -> summaryJson }
        val b = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(a).generate("Team", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        ProtocolGenerator(b).generate("Team", monday, segments, speakers, wantSummary = true,
            highlights = emptyList()) { _, _ -> true }
        assertEquals(a.prompts, b.prompts)
        assertTrue(!a.prompts.single().contains("MARKIERT"))
        assertEquals(ProtocolGenerator.extraRules(false, false), ProtocolGenerator.extraRules(false, false, ProtocolTemplate.ALLGEMEIN, false))
    }

    @Test
    fun generalTemplateKeepsPromptUnchanged() {
        val model = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(model).generate("Team", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        assertTrue(!model.prompts.single().contains("Art:"))
        assertTrue(!model.prompts.single().contains("Richtige Schreibweise"))
    }

    @Test
    fun missingTasksTriggerDedicatedTaskPass() {
        val noTasks = summaryJson.replace(
            """[{"aufgabe": "Drei Angebote einholen [0]", "verantwortlich": "Frau Becker", "frist": "Freitag"}]""", "[]")
        assertTrue(noTasks != summaryJson)
        val model = FakeModel { _, grammar ->
            if (grammar!!.contains("zusammenfassung")) noTasks
            else """{"aufgaben": [{"aufgabe": "Schlüssel abgeben [0]", "verantwortlich": "Herr Wagner", "frist": "offen"}], "erledigte_aufgaben": [], "sensible_daten": []}"""
        }
        // Keine erkennbaren Zusagen im Transkript: eigener Aufgaben-Durchgang
        val plain = listOf(Segment(0, 0f, 3f, "Der Schlüssel liegt noch im Büro."), Segment(1, 3f, 5f, "Das sollte sich jemand ansehen."))
        val r = ProtocolGenerator(model).generate("Team", monday, plain, speakers, wantSummary = true) { _, _ -> true }
        assertEquals(2, model.prompts.size)
        assertEquals("Kurz.", r.summary.overview)
        assertEquals(listOf("Schlüssel abgeben"), r.tasks.map { it.text })
    }

    @Test
    fun missedCommitmentBecomesTaskWithoutExtraPass() {
        val noTasks = summaryJson.replace(
            """[{"aufgabe": "Drei Angebote einholen [0]", "verantwortlich": "Frau Becker", "frist": "Freitag"}]""", "[]")
        val model = FakeModel { _, _ -> noTasks }
        val r = ProtocolGenerator(model).generate("Team", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        assertEquals(1, model.prompts.size)
        val t = r.tasks.single()
        assertEquals("Bis Freitag drei Angebote einholen", t.text)
        assertEquals("Frau Becker", t.owner)
        assertEquals("Fr., 27.11.2026", t.due)
        assertEquals(0, t.ref)
    }

    @Test
    fun genericOwnerIsResolvedFromAddress() {
        val segs = listOf(
            Segment(0, 0f, 3f, "Frau Becker, können Sie bis Freitag drei Angebote einholen?"),
            Segment(1, 3f, 5f, "Ja, das mache ich."),
            Segment(0, 5f, 8f, "Herrn Dr. Wagner bitten wir um den Entwurf."),
        )
        val name = { id: Int -> "Person ${id + 1}" }
        assertEquals("Frau Becker", ProtocolGenerator.resolveOwner("Person 2", 1, segs, name))
        assertEquals("Frau Becker", ProtocolGenerator.resolveOwner("Person 2", 0, segs, name))
        assertEquals("Herr Wagner", ProtocolGenerator.resolveOwner("offen", 2, segs, name))
        // Konkreter Name bleibt, ungültiger Beleg ändert nichts
        assertEquals("Herr Schulz", ProtocolGenerator.resolveOwner("Herr Schulz", 1, segs, name))
        assertEquals("Person 2", ProtocolGenerator.resolveOwner("Person 2", 9, segs, name))
        // Spricht die angesprochene Person selbst, wird sie nicht übernommen
        val self = { id: Int -> if (id == 0) "Frau Becker" else "Person 2" }
        assertEquals("Person 2", ProtocolGenerator.resolveOwner("Person 2", 0, segs.take(1), self))
    }

    @Test
    fun addressedClientsExcludeTaskOwners() {
        val segs = listOf(
            Segment(0, 0f, 3f, "Wir besprechen heute Herrn Krüger aus der Lindenstraße."),
            Segment(1, 3f, 5f, "Frau Schmidt beantragt die Höherstufung, Herr Krüger braucht einen Rollator."),
        )
        val tasks = listOf(de.protokollki.data.TaskItem("Höherstufung beantragen", "Frau Schmidt", "", ref = 1))
        assertEquals(listOf("Krüger"), ProtocolGenerator.addressedClients(segs, tasks))
        val name = { id: Int -> "Person ${id + 1}" }
        assertEquals("Frau Schmidt", ProtocolGenerator.resolveOwner("Sie", 1, segs, name))
    }

    @Test
    fun missingRefIsLocatedAndOwnerTakenFromTaskText() {
        val segs = listOf(
            Segment(0, 0f, 3f, "Guten Morgen, wir sprechen über den Umzug."),
            Segment(0, 3f, 6f, "Frau Becker, können Sie bis Freitag drei Angebote für die Möbel einholen?"),
            Segment(1, 6f, 8f, "Ja, das mache ich."),
        )
        assertEquals(1, ProtocolGenerator.locateRef("Drei Angebote für Möbel einholen", segs))
        assertEquals(-1, ProtocolGenerator.locateRef("Kaffee kaufen", segs))
        val name = { id: Int -> "Person ${id + 1}" }
        assertEquals("Herr Wagner", ProtocolGenerator.resolveOwner("Person 1", -1, segs, name,
            "Herr Wagner Telefonanlage klären mit Anbieter"))
        assertEquals("Frau Becker", ProtocolGenerator.resolveOwner("Person 3", 1, segs, name, "Angebote einholen"))
    }

    @Test
    fun truncatedJsonIsRepaired() {
        val raw = """{
  "aufgaben": [
    {"aufgabe": "Drei Angebote einholen [1]", "verantwortlich": "Frau Becker", "frist": "Freitag"},
    {"aufgabe": "Telefonanlage klären", "verantwortlich": "Herr Wagner", "frist": "Ende Januar"},
    {"aufgabe": "Bichtig, Braubecker können Sie bis Fre"""
        val tasks = ProtocolGenerator.parseTasks(raw, 5)
        assertEquals(listOf("Drei Angebote einholen", "Telefonanlage klären"), tasks.map { it.text })
        assertEquals(1, tasks[0].ref)
        val sum = ProtocolGenerator.parseSummary("""{"zusammenfassung": "Kurz.", "themen": [{"titel": "Umzug", "punkte": ["Einzug Februar"]}, {"titel": "To""", 5)
        assertEquals("Kurz.", sum.overview)
        assertEquals(listOf("Umzug"), sum.topics.map { it.title })
    }

    @Test
    fun shortenEvenlyKeepsEveryPart() {
        val text = (1..3).joinToString("\n\n") { n -> "Notizen zu Teil $n:\n" + (1..20).joinToString("\n") { "- Punkt $it aus Teil $n" } }
        val short = ProtocolGenerator.shortenEvenly(text, 0.5)
        assertTrue(short.length < text.length * 0.6)
        (1..3).forEach { assertTrue(short.contains("Notizen zu Teil $it:")) }
    }

    @Test
    fun rulesCompleteSmallModelOutput() {
        // Kleine Modelle: Sprecherbezeichnung als Verantwortliche, Abstimmung ohne Ergebnis, nichts erledigt
        val segs = listOf(
            Segment(0, 0f, 3f, "Zum Ausflug: Wir stimmen ab: Ausflug in den Zoo im Mai. Wer ist dafür? Sechs. Dagegen? Keiner. Der Antrag ist angenommen."),
            Segment(1, 3f, 5f, "Ich kümmere mich um die Busreservierung, bis Ende April."),
            Segment(0, 5f, 8f, "Danke, Herr Okafor. Die Gästeliste liegt übrigens vor, das ist erledigt."),
        )
        val spk = listOf(Speaker(0, "Person 1"), Speaker(1, "Person 2"))
        val answer = """{"zusammenfassung": "Ausflug geplant.", "themen": [{"titel": "Ausflug", "punkte": ["Zoo im Mai. [0]"]}],
            "beschluesse": ["Ausflug in den Zoo im Mai. [0]"], "offene_punkte": [],
            "aufgaben": [{"aufgabe": "Bus reservieren [1]", "verantwortlich": "Person 2", "frist": "offen"}],
            "erledigte_aufgaben": [], "sensible_daten": []}"""
        val model = FakeModel { _, _ -> answer }
        val r = ProtocolGenerator(model).generate("Verein", monday, segs, spk, wantSummary = true,
            openTasks = listOf(ProtocolGenerator.OpenTask("A1", "t1", "m0", "Gästeliste erstellen", "Herr Okafor"),
                ProtocolGenerator.OpenTask("A2", "t2", "m0", "Kasse prüfen", "Frau Wolf"))) { _, _ -> true }
        assertEquals(1, model.prompts.size)                                     // keine zusätzliche LLM-Runde
        assertTrue(model.prompts[0].contains("[1] Herr Okafor: Ich kümmere mich"))  // Name aus "Danke, Herr Okafor"
        assertEquals("Herr Okafor", r.tasks.single().owner)
        assertEquals("Fr., 30.04.2027", r.tasks.single().due)                    // Frist aus dem Beleg
        assertEquals(listOf("Ausflug in den Zoo im Mai – Abstimmung: 6 Ja, 0 Nein, angenommen."), r.summary.decisions)
        assertEquals(listOf("t1"), r.completed.map { it.taskId })
    }

    @Test
    fun participantsReachHeaderAndAreNeverSensitive() {
        val model = FakeModel { _, _ -> summaryJson.replace("\"Frau Schulz\"", "\"Herr Wagner\"") }
        val r = ProtocolGenerator(model).generate("Team", monday, segments, listOf(Speaker(0, "Person 1"), Speaker(1, "Person 2")),
            wantSummary = true, participants = listOf("Frau Becker", "Herr Wagner")) { _, _ -> true }
        assertTrue(model.prompts.single().contains("Teilnehmende laut Einladung: Frau Becker, Herr Wagner"))
        assertTrue(r.sensitiveTerms.toString(), r.sensitiveTerms.none { it.contains("Wagner") || it.contains("Becker") })
    }

    @Test
    fun staffDoingTasksAreNotClients() {
        val segs = listOf(
            Segment(0, 0f, 3f, "Fallbesprechung Frau Hoffmann, Pflegegrad drei."),
            Segment(1, 3f, 5f, "Frau Wolf fordert die Verordnung an, Herr Neumann übernimmt das Assessment."),
        )
        assertEquals(listOf("Hoffmann"), ProtocolGenerator.addressedClients(segs, emptyList()))
    }

    @Test
    fun speakerPrefixIsStrippedFromTaskText() {
        val raw = """{"aufgaben":[{"aufgabe":"Person 2: Kontakt zum Kundendienst aufnehmen [1]","verantwortlich":"Person 2","frist":"offen"},
            {"aufgabe":"Frau Kaiser: lädt alle ein [0]","verantwortlich":"Frau Kaiser","frist":"offen"}]}"""
        val tasks = ProtocolGenerator.parseTasks(raw, 5)
        assertEquals(listOf("Kontakt zum Kundendienst aufnehmen", "Lädt alle ein"), tasks.map { it.text })
    }

    @Test
    fun copiedOpenTaskWithForeignRefIsDropped() {
        // Fallbesprechung nach anderen Besprechungen: das Modell schreibt eine offene Aufgabe ab und hängt einen
        // fremden Beleg an. Sie verdrängte bisher die Zusage in diesem Beitrag.
        val segs = listOf(
            Segment(0, 0f, 5f, "Wir besprechen heute Herrn Krüger aus der Lindenstraße zwölf."),
            Segment(1, 5f, 9f, "Dann vereinbaren wir. Frau Schmidt beantragt bis zum 20. Dezember die Höherstufung bei der Pflegekasse."),
            Segment(0, 9f, 13f, "Und Herr Yilmaz organisiert den Rollator über das Sanitätshaus, möglichst diese Woche."),
        )
        val json = """{"zusammenfassung": "Fall Krüger.", "themen": [], "beschluesse": [], "offene_punkte": [],
            "aufgaben": [{"aufgabe": "Alle bis Ende der Woche einladen [2]", "verantwortlich": "Herr Yilmaz", "frist": "Ende der Woche"}],
            "erledigte_aufgaben": [], "sensible_daten": []}"""
        val open = listOf(ProtocolGenerator.OpenTask("A1", "t1", "m1", "Alle bis Ende der Woche einladen", "Frau Kaiser"))
        val r = ProtocolGenerator(FakeModel { _, _ -> json }).generate("Fall", monday, segs,
            listOf(Speaker(0, "Person 1"), Speaker(1, "Person 2")), wantSummary = true, openTasks = open,
            template = ProtocolTemplate.FALLBESPRECHUNG) { _, _ -> true }
        assertTrue(r.tasks.toString(), r.tasks.none { it.text.contains("einladen") })
        assertTrue(r.tasks.toString(), r.tasks.any { it.owner == "Frau Schmidt" && it.text.contains("Höherstufung") })
        assertTrue(r.tasks.toString(), r.tasks.any { it.owner == "Herr Yilmaz" && it.text.contains("Rollator") })
        // Keine Themen vom Modell: die Zusammenfassung wird zum Thema (mit Fall-Gliederung)
        assertEquals(1, r.summary.topics.size)
        assertTrue(r.summary.topics[0].title, r.summary.topics[0].title.startsWith("Fall: Herr Krüger"))
    }

    @Test
    fun pastIsNoDeadline() {
        val segs = listOf(Segment(0, 0f, 2f, "Ich habe die Werkstatt gestern angerufen."))
        assertEquals("offen", ProtocolGenerator.checkDue(de.protokollki.data.TaskItem("Werkstatt anrufen", "offen", "gestern", ref = 0), segs, java.time.LocalDate.of(2026, 11, 23)))
    }

    @Test
    fun notesReachThePromptBehindTheFixedPart() {
        val notes = listOf(de.protokollki.data.MeetingNote(atSec = 9f, text = "Sturz", image = "notes/x.jpg",
            ocr = "Sturzprotokoll 22.11."))
        val plain = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(plain).generate("Team", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        val withNotes = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(withNotes).generate("Team", monday, segments, speakers, wantSummary = true, notes = notes) { _, _ -> true }
        val a = plain.prompts.single()
        val b = withNotes.prompts.single()
        assertTrue(!a.contains(MeetingContext.HEAD_DE))
        assertTrue(b.contains(MeetingContext.HEAD_DE + "\n- Zu Zeile [2]: Foto „Sturz“, darauf erkannter Text: Sturzprotokoll 22.11."))
        // gleicher Anfang bis zu den Kopfdaten: der vorberechnete Teil bleibt nutzbar
        val common = a.commonPrefixWith(b)
        assertTrue(common.contains("Besprechung: Team"))
    }

    @Test
    fun markedPassageIsNotLost() {
        // Markierung bei Sekunde 10 → Zeile [2]; die Antwort belegt nur [0]
        val model = FakeModel { _, _ -> summaryJson }
        val r = ProtocolGenerator(model).generate("Team", monday, segments, speakers, wantSummary = true,
            highlights = listOf(10f)) { _, _ -> true }
        assertTrue(r.summary.topics.flatMap { it.points }.any { it.startsWith(MeetingContext.MARKED_DE) })
        assertTrue(r.summary.topics.flatMap { it.refs }.contains(2))
    }

    @Test
    fun phoneCallTemplateHasRule() {
        val model = FakeModel { _, _ -> summaryJson }
        ProtocolGenerator(model).generate("Anruf", monday, segments, speakers, wantSummary = true,
            template = ProtocolTemplate.TELEFONAT) { _, _ -> true }
        assertTrue(model.prompts.single().contains("Art: ${ProtocolTemplate.TELEFONAT.label}"))
    }

    /**
     * P2026-12-49: „Aufgaben erkennen“ aus. Grammatik gibt "aufgaben": [] vor (Prompt unverändert, Vorberechnung passt),
     * keine Aufgaben aus Zusagen, kein Nachfassen; Wortprotokoll ohne Modelllauf.
     */
    @Test
    fun p49AufgabenErkennenAus() {
        val grammars = mutableListOf<String?>()
        val an = FakeModel { _, g -> grammars += g; summaryJson }
        val on = ProtocolGenerator(an).generate("Team", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        assertTrue(on.tasks.isNotEmpty())
        val promptOn = an.prompts[0]
        grammars.clear()
        val aus = FakeModel { _, g -> grammars += g; summaryJson }
        val off = ProtocolGenerator(aus, tasksOn = false).generate("Team", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        assertTrue(off.tasks.isEmpty())
        assertEquals(1, grammars.size)
        assertTrue(grammars[0]!!.contains("[]\" tail") && !grammars[0]!!.contains("\" tasks tail"))
        assertEquals(promptOn, aus.prompts[0])
        val wort = FakeModel { _, _ -> summaryJson }
        assertTrue(ProtocolGenerator(wort, tasksOn = false).generate("Team", monday, segments, speakers, wantSummary = false) { _, _ -> true }.tasks.isEmpty())
        assertTrue(wort.prompts.isEmpty())
        assertTrue(ProtocolGenerator.withoutTasks(ProtocolGenerator.compact(ProtocolGenerator.SUMMARY_GRAMMAR)).contains("[]\" tail"))
    }
}
