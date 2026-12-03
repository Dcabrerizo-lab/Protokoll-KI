package de.protokollki.engine

import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TemplateSection
import de.protokollki.data.Topic
import de.protokollki.data.customTemplateFromJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Eigene Vorlagen im Protokollgenerator: Prompt, Grammatik, Prompt-Cache und unveränderte eingebaute Vorlagen. */
class CustomTemplatePromptTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("vorlagen_paritaet.json")!!.readText())
    private val goldenTemplate = customTemplateFromJson(golden.getJSONObject("template"))!!

    private val segments = listOf(
        Segment(0, 0f, 5f, "Frau Kaiser hat gut geschlafen, der Blutdruck war normal."),
        Segment(1, 5f, 8f, "Herr Brandt braucht morgen einen neuen Verband."),
    )
    private val speakers = listOf(Speaker(0, "Anna"), Speaker(1, "Ben"))
    private val monday = 1795431600000L

    private val answer = """{"zusammenfassung": "Kurz.", "themen": [{"titel": "Bewohner", "punkte": ["Frau Kaiser hat gut geschlafen. [0]"]},
        {"titel": "Termine/Fristen", "punkte": []}, {"titel": "Für den 'nächsten' Dienst", "punkte": ["Verband bei Herrn Brandt wechseln. [1]"]},
        {"titel": "Sonstiges", "punkte": ["Nichts weiter."]}],
        "beschluesse": [], "offene_punkte": [], "aufgaben": [], "erledigte_aufgaben": [], "sensible_daten": []}"""

    private class Recorder(val answer: String) : TextModel {
        val users = mutableListOf<String>()
        val grammars = mutableListOf<String?>()
        val prefixes = mutableListOf<String>()
        override val contextSize = 16384
        override fun countTokens(text: String) = text.length / 3 + 1
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: LlmProgress?): String {
            users += user; grammars += grammar; return answer
        }
        override fun completeCached(system: String, user: String, maxTokens: Int, temperature: Float,
                                    grammar: String?, progress: LlmProgress?, cachePrefix: String): String {
            prefixes += cachePrefix
            return complete(system, user, maxTokens, temperature, grammar, progress)
        }
    }

    @Test
    fun ruleAndGrammarMatchPcGolden() {
        // dieselbe Datei prüft pc/tests/test_templates.py: Handy und PC bleiben wortgleich
        assertEquals(golden.getString("rule"), ProtocolGenerator.customRule(goldenTemplate))
        assertEquals(golden.getString("head"),
            ProtocolGenerator.templateHead(ProtocolGenerator.customRule(goldenTemplate), golden.getString("header")))
        val g = ProtocolGenerator.sectionsGrammar(goldenTemplate.usedSections)
        assertEquals(golden.getString("grammar"), g)
        assertEquals(golden.getString("grammarCompact"), ProtocolGenerator.compact(g))
    }

    @Test
    fun noSectionsNoRule() {
        assertNull(ProtocolGenerator.customRule(CustomTemplate(name = "Leer", sections = listOf(TemplateSection(" ")))))
        assertEquals("Kopf", ProtocolGenerator.templateHead(null, "Kopf"))
    }

    @Test
    fun customTemplateKeepsCachedPrefixOfGeneral() {
        val m = Recorder(answer)
        val r = ProtocolGenerator(m).generate("Frühdienst", monday, segments, speakers, wantSummary = true,
            custom = goldenTemplate) { _, _ -> true }
        val general = Recorder(answer)
        ProtocolGenerator(general).generate("Frühdienst", monday, segments, speakers, wantSummary = true) { _, _ -> true }
        // gleicher vorberechneter Anfang wie „Allgemein“: kein eigener Prompt-Cache je Vorlage oder Besprechung
        assertEquals(general.prefixes[0], m.prefixes[0])
        assertTrue(m.users[0].startsWith(m.prefixes[0] + "\n\n" + golden.getString("rule") + "\n\nBesprechung: Frühdienst"))
        assertTrue(m.users[0].contains("Art: Übergabe 'Wohngruppe' Nord"))
        assertEquals(golden.getString("grammar"), m.grammars[0])
        // Abschnitte in fester Reihenfolge, leere mit „Keine Angaben.“, weitere Themen danach
        assertEquals(listOf("Bewohner", "Termine/Fristen", "Für den 'nächsten' Dienst", "Sonstiges"), r.summary.topics.map { it.title })
        assertEquals(listOf(ProtocolGenerator.NO_ENTRY), r.summary.topics[1].points)
        assertEquals(listOf(0), r.summary.topics[0].refs)
        // Basis Übergabe: Gesundheitsdaten werden weiter als sensibel vorgeschlagen
        assertTrue(r.sensitiveTerms.any { it.contains("Kaiser") || it.contains("Brandt") || it.contains("Blutdruck") })
    }

    @Test
    fun compactModelGetsCompactSectionGrammar() {
        val m = Recorder(answer)
        ProtocolGenerator(m, compactJson = true).generate("Frühdienst", monday, segments, speakers, wantSummary = true,
            custom = goldenTemplate) { _, _ -> true }
        assertEquals(golden.getString("grammarCompact"), m.grammars[0])
    }

    @Test
    fun agendaRuleOnlyWithoutSections() {
        val m = Recorder(answer)
        ProtocolGenerator(m).generate("Frühdienst", monday, segments, speakers, wantSummary = true,
            agenda = listOf("Bewohner"), custom = goldenTemplate) { _, _ -> true }
        assertTrue(!m.users[0].contains("Gliedere \"themen\" nach der Tagesordnung"))
        assertTrue(m.users[0].contains("TOP 1: Bewohner"))     // Tagesordnung bleibt als Kopfdatum
    }

    /**
     * Eingebaute Vorlagen: Regeln (mit Vorlagen-Regel) als gecachter Anfang, dann die feststehenden Kopfdaten,
     * das Transkript und dahinter, was sich bis zum Ende der Aufnahme noch ändern kann (Stimmen); Standard-Grammatik.
     */
    @Test
    fun builtinTemplatesPromptUnchanged() {
        val date = SimpleDateFormat("EEEE, dd.MM.yyyy", Locale.GERMAN).format(Date(monday))
        ProtocolTemplate.entries.forEach { t ->
            val m = Recorder(answer)
            ProtocolGenerator(m).generate("Team", monday, segments, speakers, wantSummary = true, template = t) { _, _ -> true }
            var header = "Besprechung: Team\nDatum: $date"
            if (t != ProtocolTemplate.ALLGEMEIN) header += "\nArt: ${t.label}"
            val extras = ProtocolGenerator.extraRules(false, false, t)
            val material = "Transkript:\n[0] Anna: ${segments[0].text}\n[1] Ben: ${segments[1].text}\n\nTeilnehmende: Anna, Ben"
            assertEquals(t.name, ProtocolGenerator.SUMMARY_PROMPT.format(extras, header, material), m.users[0])
            assertEquals(t.name, ProtocolGenerator.SUMMARY_GRAMMAR, m.grammars[0])
            assertEquals(t.name, ProtocolGenerator.fixedPart(ProtocolGenerator.SUMMARY_PROMPT, extras), m.prefixes[0])
        }
    }

    @Test
    fun alignSectionsMergesAndFills() {
        val secs = listOf(TemplateSection("Bewohner"), TemplateSection("Termine"))
        val s = Summary("x", listOf(Topic("Sonstiges", listOf("A"), listOf(1)), Topic("bewohner:", listOf("B"), listOf(2)),
            Topic("Bewohner", listOf("C"), listOf(3)), Topic("Leer", emptyList())))
        val out = ProtocolGenerator.alignSections(s, secs)
        assertEquals(listOf("Bewohner", "Termine", "Sonstiges"), out.topics.map { it.title })
        assertEquals(listOf("B", "C"), out.topics[0].points)
        assertEquals(listOf(2, 3), out.topics[0].refs)
        assertEquals(listOf(ProtocolGenerator.NO_ENTRY), out.topics[1].points)
    }
}
