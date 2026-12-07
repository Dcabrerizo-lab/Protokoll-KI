package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import de.protokollki.data.versionFromJson
import de.protokollki.transfer.PcPackage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Weitere Fassungen: Prompts, Belegprüfung, „Meine Aufgaben“ und Übersetzung wortgleich mit dem PC
 * (dieselbe Datei prüft pc/tests/test_versions.py), JSON und Paket.
 */
class VersionsTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("versionen_paritaet.json")!!.readText())
    private val meeting: Meeting = meetingFromJson(golden.getJSONObject("meeting"))
    private val date = golden.getString("date")

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private class Fake(val answer: (String, String) -> String) : TextModel {
        val calls = mutableListOf<Pair<String, Float>>()
        val prefixes = mutableListOf<String>()
        override val contextSize = 8192
        override fun countTokens(text: String) = text.length / 3 + 1
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: LlmProgress?): String {
            calls += user to temperature
            return answer(system, user)
        }
        override fun completeCached(system: String, user: String, maxTokens: Int, temperature: Float,
                                    grammar: String?, progress: LlmProgress?, cachePrefix: String): String {
            prefixes += cachePrefix
            return complete(system, user, maxTokens, temperature, grammar, progress)
        }
    }

    @Test
    fun promptsMatchPc() {
        val cases = golden.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val (system, user) = Versions.buildPrompt(meeting, c.getString("kind"), c.getString("role"), c.getString("lang"),
                date, c.getInt("context"))
            assertEquals(c.getString("kind") + "/" + c.getString("role"), c.getString("system"), system)
            assertEquals(c.getString("kind") + "/" + c.getString("role") + "/" + c.getInt("context"), c.getString("user"), user)
        }
        assertEquals(golden.getString("source"), Versions.protocolText(meeting, date) + "\n\n" + Versions.transcriptText(meeting, 60000))
        val cut = golden.getJSONArray("transcriptCut")
        for (i in 0 until cut.length()) {
            val x = cut.getJSONArray(i)
            assertEquals(x.getString(1), Versions.transcriptText(meeting, x.getInt(0)))
        }
        val budget = golden.getJSONArray("budget")
        for (i in 0 until budget.length()) {
            val b = budget.getJSONArray(i)
            assertEquals(b.getInt(3), Versions.transcriptBudget(b.getInt(0), b.getInt(1), b.getInt(2)))
        }
        assertEquals(golden.getString("redacted"),
            Versions.redact("Frau KAISER hat Diabetes, kaiserlich.", Versions.redactTerms(meeting, "Kostenträger")))
        val ext = golden.getJSONObject("external")
        for (k in ext.keys()) assertEquals(k, ext.getBoolean(k), Versions.isExternal(k))
    }

    @Test
    fun groundingMatchesPc() {
        val src = golden.getString("source")
        val cases = golden.getJSONArray("grounding")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val g = Versions.ground(c.getString("text"), src, c.getJSONArray("forbidden").strings())
            assertEquals(c.getString("text"), if (c.isNull("result")) null else c.getString("result"), g.text)
            assertEquals(c.getJSONArray("dropped").strings(), g.dropped)
        }
        val cleaned = golden.getJSONArray("cleaned")
        for (i in 0 until cleaned.length()) {
            val x = cleaned.getJSONArray(i)
            assertEquals(x.getString(1), Versions.cleanOutput(x.getString(0)))
        }
    }

    @Test
    fun myTasksLabelsAndRequestsMatchPc() {
        val mt = golden.getJSONArray("myTasks")
        for (i in 0 until mt.length()) {
            val x = mt.getJSONObject(i)
            assertEquals(x.getString("text"), Versions.myTasksText(meeting, x.getString("person"), date))
        }
        val labels = golden.getJSONArray("labels")
        for (i in 0 until labels.length()) {
            val l = labels.getJSONArray(i)
            assertEquals(l.getString(3), Versions.label(MeetingVersion("x", l.getString(0), l.getString(1), l.getString(2))))
        }
        val req = golden.getJSONObject("requests")
        val got = Versions.requestsToJson(Versions.requestsFromJson(req.getJSONArray("input"), "de"))
        val want = req.getJSONArray("output")
        assertEquals((0 until want.length()).map { want.getJSONObject(it).asMap() }, (0 until got.length()).map { got.getJSONObject(it).asMap() })
    }

    @Test
    fun translationMatchesPc() {
        val t = golden.getJSONObject("translation")
        val lines = Versions.translationLines(meeting)
        assertEquals(t.getJSONArray("lines").toString(), JSONArray(lines.map { JSONArray(listOf(it.first, it.second)) }).toString())
        val batches = Versions.translationBatches(lines, t.getInt("batchChars"))
        assertEquals(t.getJSONArray("batches").toString(), JSONArray(batches.map { b -> JSONArray(b.map { it.first }) }).toString())
        val prompts = t.getJSONArray("prompts")
        batches.forEachIndexed { i, b ->
            val (s, u) = Versions.translatePrompt(b, "de", "en")
            assertEquals(prompts.getJSONArray(i).getString(0), s)
            assertEquals(prompts.getJSONArray(i).getString(1), u)
        }
        val parsed = Versions.parseTranslation(t.getString("answer"), lines.map { it.first })
        assertEquals(t.getJSONObject("parsed").asMap(), parsed)
        val src = lines.toMap()
        val accepted = parsed.filter { (k, v) -> Versions.checkTranslatedLine(src.getValue(k), v) }
        assertEquals(t.getJSONObject("accepted").asMap(), accepted)
        val tr = Versions.applyTranslation(meeting, accepted)
        val expected = versionFromJson(t.getJSONObject("version"))!!
        assertEquals(expected.text, tr.text)
        assertEquals(expected.summary, tr.summary)
        assertEquals(expected.tasks, tr.tasks)
        // Belege und Kennungen bleiben
        assertEquals(meeting.summary.topics.map { it.refs }, tr.summary.topics.map { it.refs })
        assertEquals(meeting.tasks.map { it.id to it.ref }, tr.tasks.map { it.id to it.ref })
    }

    @Test
    fun generateUsesCachedMaterialAndRejectsInventions() {
        val ok = Fake { _, _ -> "Der Dienstplan für Februar kommt bis 20. Januar. Die Tour Nord wird geteilt." }
        val v = Versions.generate(meeting, Versions.Request("kurzfassung"), ok, "qwen", date)
        assertNotNull(v)
        assertEquals("kurzfassung", v!!.kind)
        assertEquals("de", v.lang)
        assertTrue(ok.calls[0].first.startsWith(ok.prefixes[0] + "\n\n"))      // Material als Prompt-Cache
        val bad = Fake { _, _ -> "Frau Müller und Herr Schmidt übernehmen. Dr. Wagner prüft am 31. März." }
        assertNull(Versions.generate(meeting, Versions.Request("kurzfassung"), bad, "qwen", date))
        assertEquals(listOf(0.2f, 0.0f), bad.calls.map { it.second })
        val none = Fake { _, _ -> error("kein Aufruf") }
        assertTrue(Versions.generate(meeting, Versions.Request("meine_aufgaben", "Brandt"), none, "", date)!!.text
            .contains("Antrag beim Kostenträger stellen – Frist: Freitag"))
        // Übersetzung mit Fake: „Kennung: EN Text“
        val en = Fake { _, u ->
            u.substringAfter("Zeilen:\n").split("\n").joinToString("\n") { "${it.substringBefore(": ")}: EN ${it.substringAfter(": ")}" }
        }
        val tv = Versions.generate(meeting, Versions.Request("uebersetzung", lang = "en"), en, "q", date)!!
        assertEquals(listOf("Freitag", "20.01.2027", "EN offen"), tv.tasks.map { it.due })
        assertTrue(tv.text.startsWith("# EN Protokoll: EN Fallbesprechung Wohngruppe Nord"))
    }

    @Test
    fun jsonUnchangedWithoutVersionsAndRoundTrip() {
        assertFalse(meeting.toJson().has("versions"))
        val v1 = MeetingVersion("v1", "kurzfassung", "", "de", "Kurz.", 5L, "m")
        val v2 = versionFromJson(golden.getJSONObject("translation").getJSONObject("version"))!!
        val m = meeting.copy(versions = listOf(v1, v2))
        val back = meetingFromJson(JSONObject(m.toJson().toString()))
        assertEquals(m.versions, back.versions)
        assertEquals(setOf("id", "kind", "role", "lang", "text", "createdAt", "model"),
            m.toJson().getJSONArray("versions").getJSONObject(0).keyNames())
        // Format wie am PC (golden: version_to_json)
        assertEquals(golden.getJSONObject("translation").getJSONObject("version").asMap(), v2.toJson().asMap())
    }

    @Test
    fun packageCarriesRequestsAndVersions() {
        val reqs = listOf(Versions.Request("rolle", "Leitung"), Versions.Request("uebersetzung", lang = "en"))
        val m = meeting.copy(versions = listOf(MeetingVersion("v1", "kurzfassung", "", "de", "Kurz.", 5L, "m")))
        val info = PcPackage.infoJson(m, "de", emptyList(), "", emptyList(), versions = reqs)
        val out = ByteArrayOutputStream()
        PcPackage.write(out, info, null)
        val back = PcPackage.read(ByteArrayInputStream(out.toByteArray())) {}
        assertEquals(reqs, back.versions)
        assertEquals("Kurz.", back.meeting.versions.single().text)
        assertFalse(PcPackage.infoJson(meeting, "de", emptyList(), "", emptyList()).getJSONObject("settings").has("versions"))
        // Arbeitsfeld für den Fachwortschatz auf dem Hausserver (nur wenn gesetzt)
        val bs = PcPackage.infoJson(meeting, "de", emptyList(), "", emptyList(), branche = "SOZIAL", subareas = listOf("JUGENDHILFE")).getJSONObject("settings")
        assertEquals("SOZIAL", bs.getString("branche")); assertEquals("JUGENDHILFE", bs.getJSONArray("subareas").getString(0))
        assertFalse(PcPackage.infoJson(meeting, "de", emptyList(), "", emptyList()).getJSONObject("settings").has("branche"))
        // Ergebnis vom Server: ersetzt gleichartige Fassungen, behält andere
        val local = meeting.copy(versions = listOf(MeetingVersion("a", "rolle", "Leitung", "de", "alt"),
            MeetingVersion("b", "email", "", "de", "Mail")))
        val incoming = meeting.copy(versions = listOf(MeetingVersion("c", "rolle", "leitung", "de", "neu")))
        assertEquals(listOf("Mail", "neu"), PcPackage.merge(local, incoming).versions.map { it.text })
    }

    // ------------------------------------------------------------------ Fachsystem-Entwürfe

    private val fach = golden.getJSONObject("fach")
    private val pflege: Meeting = meetingFromJson(fach.getJSONObject("meeting"))

    private fun JSONArray.pairs() = (0 until length()).map { getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }

    @Test
    fun fachPromptsAndPersonFilterMatchPc() {
        val cases = fach.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val (system, user) = Versions.buildPrompt(pflege, c.getString("kind"), c.getString("role"), c.getString("lang"),
                date, c.getInt("context"))
            assertEquals(c.getString("kind"), c.getString("system"), system)
            assertEquals(c.getString("kind") + "/" + c.getString("role") + "/" + c.getInt("context"), c.getString("user"), user)
        }
        val source = fach.getString("source")
        assertEquals(source, Versions.protocolText(pflege, date) + "\n\n" + Versions.transcriptText(pflege, 60000))
        assertEquals(fach.getJSONArray("personTerms").strings(), Versions.personTerms(pflege, source))
        val pfs = fach.getJSONArray("personFilter")
        for (i in 0 until pfs.length()) {
            val x = pfs.getJSONObject(i)
            val pf = Versions.personFilter(pflege, x.getString("role"), source)
            if (x.isNull("filter")) {
                assertNull(x.getString("role"), pf)
            } else {
                val f = x.getJSONObject("filter")
                assertEquals(x.getString("role"), f.getJSONArray("allowed").strings(), pf!!.allowed.sorted())
                assertEquals(x.getString("role"), f.getJSONArray("others").strings(), pf.others)
            }
        }
        assertTrue(Versions.isExternalFor("rolle", "Jugendamt"))
        assertFalse(Versions.isExternalFor("hilfeplan", "Klientin Frau Kaiser"))
    }

    @Test
    fun fachGroundingMatchesPc() {
        val source = fach.getString("source")
        val cases = fach.getJSONArray("grounding")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val role = c.getString("role")
            val g = Versions.ground(c.getString("text"), source + "\n" + role, emptyList(), c.getBoolean("medical"),
                Versions.personFilter(pflege, role, source))
            assertEquals(c.getString("text"), if (c.isNull("result")) null else c.getString("result"), g.text)
            assertEquals(c.getString("text"), c.getJSONArray("dropped").strings(), g.dropped)
        }
        val fin = fach.getJSONArray("finish")
        for (i in 0 until fin.length()) {
            val x = fin.getJSONArray(i)
            assertEquals(x.getString(2), Versions.finish(x.getString(0), x.getString(1)))
        }
    }

    @Test
    fun fachsystemTextAndFieldsMatchPc() {
        val plain = fach.getJSONArray("plain")
        for (i in 0 until plain.length()) {
            val x = plain.getJSONObject(i)
            val limit = if (x.isNull("maxChars")) null else x.getInt("maxChars")
            val got = Versions.toFachsystemText(x.getString("text"), limit, x.getString("style"), x.getBoolean("crlf"))
            assertEquals("$i/$limit/${x.getString("style")}/${x.getBoolean("crlf")}", x.getString("result"), got)
            if (limit != null) assertTrue(got.length <= limit)
        }
        val fields = fach.getJSONArray("fields")
        for (i in 0 until fields.length()) {
            val x = fields.getJSONObject(i)
            val v = MeetingVersion("x", x.getString("kind"), x.getString("role"), "de", x.getString("text"))
            assertEquals(x.getString("kind"), x.getJSONArray("fields").pairs(), Versions.fieldMap(v))
        }
        var failed = false
        try {
            Versions.toFachsystemText("x", sectionsStyle = "html")
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun generateFachVersions() {
        // Arztbrief: Prüfvermerk, erfundene Dosis fliegt raus, Eingrenzung im Prompt
        val ab = Fake { _, _ ->
            "## Anlass\n- Herr Yilmaz ist im Bad gestürzt.\n## Befunde\n- Keine sichtbare Verletzung.\n" +
                "## Procedere\n- Dr. Brandt kommt am Donnerstag.\n- Er bekommt 400 mg Ibuprofen."
        }
        val v = Versions.generate(pflege, Versions.Request("arztbrief", "Herr Yilmaz"), ab, "q", date)!!
        assertTrue(v.text.startsWith(Versions.ARZTBRIEF_MARK + "\n\n## Anlass"))
        assertFalse(v.text.contains("Ibuprofen"))
        assertTrue(ab.calls[0].first.contains("Eingrenzung: Schreibe nur über Herr Yilmaz."))
        assertTrue(ab.calls[0].first.startsWith(ab.prefixes[0] + "\n\n"))       // gleiches Material, Prompt-Cache
        // Pflegebericht für eine Person: nichts über den anderen Bewohner
        val pb = Fake { _, _ ->
            "Datum: Montag, 23.11.2026\n## Frau Kaiser\n- Unruhige Nacht, morgens verwirrt.\n- Trinkmenge 800 ml.\n" +
                "## Herr Yilmaz\n- Sturz im Bad."
        }
        val p = Versions.generate(pflege, Versions.Request("pflegebericht", "Frau Kaiser"), pb, "q", date)!!
        assertFalse(p.text.contains("Yilmaz"))
        assertTrue(p.text.contains("800 ml"))
        assertEquals("Pflegebericht für Frau Kaiser", Versions.label(p))
        assertEquals(listOf("Datum" to "Montag, 23.11.2026", "Frau Kaiser" to "– Unruhige Nacht, morgens verwirrt.\n– Trinkmenge 800 ml."),
            Versions.fieldMap(p))
        // Übergabe für einen Bereich: keine Personen-Eingrenzung
        val ue = Fake { _, _ -> "## Frau Kaiser\n- Verwirrt.\n## Herr Yilmaz\n- Sturz im Bad, Dr. Brandt kommt am Donnerstag." }
        val u = Versions.generate(pflege, Versions.Request("uebergabe_bericht", "Wohnbereich 2"), ue, "q", date)!!
        assertTrue(u.text.contains("Herr Yilmaz") && u.text.contains("Frau Kaiser"))
        // erfundene Namen: verworfen
        val bad = Fake { _, _ -> "## Ziele\n- Frau Müller übernimmt.\n- Herr Schmidt prüft am 31. März." }
        assertNull(Versions.generate(pflege, Versions.Request("hilfeplan"), bad, "q", date))
    }
}

// Android-org.json (android.jar) kennt toMap()/keySet() nicht: eigene, rekursive Umwandlung
private fun JSONObject.keyNames(): Set<String> = keys().asSequence().toSet()

private fun JSONObject.asMap(): Map<String, Any?> = keyNames().associateWith { k -> plain(opt(k)) }

private fun plain(v: Any?): Any? = when (v) {
    is JSONObject -> v.asMap()
    is org.json.JSONArray -> (0 until v.length()).map { plain(v.opt(it)) }
    JSONObject.NULL -> null
    else -> v
}
