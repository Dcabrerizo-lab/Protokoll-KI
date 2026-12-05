package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kurzfassung für Gäste: wortgleich mit dem PC (gaeste_paritaet.json), dazu Nachfassen und Anhängen der Aufgaben. */
class GuestSummaryTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("gaeste_paritaet.json")!!.readText())
    private val meeting: Meeting = meetingFromJson(golden.getJSONObject("meeting"))
    private val date = golden.getString("date")

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private class Answers(vararg val out: String) : TextModel {
        override val contextSize = 8192
        val calls = mutableListOf<Float>()
        override fun countTokens(text: String) = text.length / 4 + 1
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: LlmProgress?): String {
            calls += temperature
            return out[minOf(calls.size - 1, out.size - 1)]
        }
    }

    @Test
    fun matchesPc() {
        val langs = golden.getJSONArray("languages")
        for (i in 0 until langs.length()) {
            val c = langs.getJSONObject(i)
            val m = meeting.copy(language = c.getString("language"), protocolLanguage = c.getString("protocolLanguage"),
                spokenLanguages = c.getJSONArray("spokenLanguages").strings())
            assertEquals(c.toString(), c.getJSONArray("result").strings(), GuestSummary.languages(m))
        }
        val lines = golden.getJSONArray("lines")
        assertEquals((0 until lines.length()).map { lines.getJSONArray(it).let { l -> l.getString(0) to l.getString(1) } },
            GuestSummary.lines(meeting))
        val prompts = golden.getJSONArray("prompts")
        for (i in 0 until prompts.length()) {
            val p = prompts.getJSONObject(i)
            val (system, user) = GuestSummary.prompt(meeting, p.getString("lang"))
            assertEquals(p.getString("system"), system)
            assertEquals(p.getString("lang"), p.getString("user"), user)
        }
        val req = GuestSummary.required(meeting)
        assertEquals(golden.getJSONArray("required").strings(), req)
        val acc = golden.getJSONArray("accept")
        for (i in 0 until acc.length()) {
            val a = acc.getJSONObject(i)
            assertEquals(a.toString(), a.getBoolean("ok"), GuestSummary.accept(a.getString("src"), a.getString("dst")))
            assertEquals(a.toString(), a.getInt("german"), GuestSummary.germanWords(a.getString("dst")))
        }
        val answers = golden.getJSONArray("answers")
        for (i in 0 until answers.length()) {
            val a = answers.getJSONObject(i)
            val got = GuestSummary.take(a.getString("raw"), GuestSummary.lines(meeting))
            val exp = a.getJSONObject("accepted")
            assertEquals(exp.keys().asSequence().associateWith { exp.getString(it) }, got)
            val body = GuestSummary.body(meeting, "tr", got)
            assertEquals(a.getString("body"), body)
            assertEquals(a.getJSONArray("missing").strings(), GuestSummary.missing(body, req))
            assertEquals(a.getString("composed"), GuestSummary.compose(meeting, "tr", body))
        }
        val h = golden.getJSONObject("headings")
        for (k in h.keys()) assertEquals(h.getString(k), GuestSummary.heading(k))
        assertEquals(golden.getJSONArray("offered").strings(),
            listOf("en", "tr", "ar", "zh", "hu", "fa", "de").filter { GuestSummary.offered(it) })
    }

    @Test
    fun translatedLinesCheckedRetriedAndTasksKept() {
        val answers = golden.getJSONArray("answers")
        val good = Answers(answers.getJSONObject(0).getString("raw"))
        val v = GuestSummary.generate(meeting, "tr", good, "m", date)!!
        assertEquals(listOf(0.1f), good.calls)
        assertEquals(GuestSummary.KIND, v.kind)
        assertEquals("tr", v.lang)
        assertEquals(answers.getJSONObject(0).getString("composed"), v.text)

        // auf Deutsch geblieben, erfundene Zahl, fehlende Zeilen: einmal nachgefragt, Aufgaben trotzdem vollständig
        val bad = Answers(answers.getJSONObject(1).getString("raw"))
        val w = GuestSummary.generate(meeting, "tr", bad, "m", date)!!
        assertEquals(listOf(0.1f, 0.0f), bad.calls)
        assertEquals(answers.getJSONObject(1).getString("composed"), w.text)
        assertTrue(w.text.contains("Yılmaz Bey") && w.text.contains("02.12.2026") && w.text.contains("Anna Becker"))
        assertFalse(w.text.contains("45") || w.text.contains("wurde"))
        assertTrue(GuestSummary.missing(w.text, GuestSummary.required(meeting)).isEmpty())
        // zweiter Versuch ergänzt nur die fehlenden Zeilen
        val mixed = Answers(answers.getJSONObject(1).getString("raw"), answers.getJSONObject(0).getString("raw"))
        val x = GuestSummary.generate(meeting, "tr", mixed, "m", date)!!.text
        assertTrue(x.contains("## Ana noktalar") && x.contains("## Kararlar") && x.contains("- Planı as – sorumlu: Yılmaz Bey"))

        // Sprache, die das Modell nicht zuverlässig schreibt: keine Kurzfassung; ohne Aufgaben und Kernpunkte: keine
        assertNull(GuestSummary.generate(meeting, "hu", good, "m", date))
        assertNull(GuestSummary.generate(meeting.copy(tasks = emptyList()), "tr", Answers("   "), "m", date))
        assertFalse(GuestSummary.accurate("ar"))
    }

    @Test
    fun noticeAndCompactModel() {
        val v = GuestSummary.generate(meeting, "tr", Answers(golden.getJSONArray("answers").getJSONObject(0).getString("raw")), "m", date)!!
        assertTrue(v.text.contains("⚠ Makine çevirisidir") && v.text.contains("⚠ ${GuestSummary.NOTICE_DE}"))
        assertTrue(de.protokollki.export.guestBlocks(meeting.copy(versions = listOf(v)))
            .contains(de.protokollki.export.Block.Paragraph("⚠ Maschinell übersetzt – vor Weitergabe bitte prüfen.")))
        assertTrue(GuestSummary.WORDS.values.all { it.notice.isNotBlank() })
        assertTrue(GuestSummary.compactModel("qwen2.5-1.5b-instruct-q4_k_m.gguf"))
        assertFalse(GuestSummary.compactModel("Qwen3-4B-Instruct-2507-Q4_0.gguf"))
        assertTrue(GuestSummary.accurate("en"))
        assertFalse(GuestSummary.accurate("tr"))
        assertFalse(GuestSummary.accurate("en", compact = true))
        assertFalse(GuestSummary.autoAllowed("kompakt"))
        assertTrue(GuestSummary.autoAllowed("premium"))
    }

    @Test
    fun versionsRequestAndJsonCompatible() {
        val reqs = Versions.requestsFromJson(JSONArray("""[{"kind":"gaeste","lang":"tr"},{"kind":"gaeste","lang":"hu"},
            {"kind":"gaeste","lang":"pl"}]"""), "pl")
        // auch die Besprechungssprache selbst (polnische Besprechung mit deutschem Protokoll), nicht Ungarisch
        assertEquals(listOf("tr", "pl"), reqs.map { it.lang })
        val v = GuestSummary.generate(meeting, "tr", Answers(golden.getJSONArray("answers").getJSONObject(0).getString("raw")), "m", date)
        assertNotNull(v)
        val m = meeting.copy(versions = listOf(v!!))
        assertEquals("Kurzfassung auf Türkisch", Versions.label(v))
        val back = meetingFromJson(m.toJson())
        assertEquals(v.text, back.versions.single().text)
        assertEquals(emptyList<String>(), GuestSummary.missingLanguages(back))
        // Export (Word/PDF/Teilen): eigener Abschnitt in der Sprache der Gäste, wie am PC
        val blocks = de.protokollki.export.guestBlocks(m)
        assertEquals(de.protokollki.export.Block.Heading("Özet · Türkçe"), blocks.first())
        assertTrue(blocks.contains(de.protokollki.export.Block.SubHeading("Ana noktalar")))
        assertTrue(de.protokollki.export.guestBlocks(meeting).isEmpty())
        assertFalse(meetingFromJson(meeting.toJson()).toJson().has("versions"))
    }

    @Test
    fun buttonAndAutoRequests() {
        // Knopf „Kurzfassung in Türkisch erstellen“: Anfrage behält die Sprache; automatisch nur, was noch fehlt
        val r = de.protokollki.ui.screens.VersionsLogic.request(meeting, GuestSummary.KIND, lang = "tr")
        assertEquals(Versions.Request(GuestSummary.KIND, "", "tr"), r)
        assertNull(de.protokollki.ui.screens.VersionsLogic.request(meeting, GuestSummary.KIND, lang = "hu"))
        assertEquals(listOf(Versions.Request(GuestSummary.KIND, "", "tr")), de.protokollki.ui.screens.VersionsLogic.guestRequests(meeting))
        val v = GuestSummary.generate(meeting, "tr", Answers(golden.getJSONArray("answers").getJSONObject(0).getString("raw")), "m", date)!!
        assertTrue(de.protokollki.ui.screens.VersionsLogic.guestRequests(meeting.copy(versions = listOf(v))).isEmpty())
        // deutsches Protokoll ohne andere Sprache, Protokoll in der Originalsprache: keine Kurzfassung
        assertTrue(GuestSummary.languages(meeting.copy(spokenLanguages = listOf("de"))).isEmpty())
        assertTrue(GuestSummary.languages(meeting.copy(language = "tr", protocolLanguage = "tr", spokenLanguages = emptyList())).isEmpty())
    }
}
