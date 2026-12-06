package de.protokollki.engine

import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Einheitliche Namen ([NameCanon]) und Sprecher zusammenlegen ([SpeakerMerge]) wortgleich mit dem PC
 * (namen_paritaet.json, pc/tools/make_namen_golden.py).
 */
class NameCanonParityTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("namen_paritaet.json")!!.readText())

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun JSONArray.arrays() = (0 until length()).map { getJSONArray(it) }
    private fun JSONObject.stringMap() = keys().asSequence().associateWith { getString(it) }

    @Test
    fun mentionsSimilarSurname() {
        for (row in golden.getJSONArray("mentions").arrays()) {
            val want = row.getJSONArray(1).arrays().map { it.getString(0) to it.getString(1) }
            assertEquals(row.getString(0), want, NameCanon.mentions(row.getString(0)))
        }
        for (row in golden.getJSONArray("similar").arrays())
            assertEquals("${row.getString(0)}/${row.getString(1)}", row.getBoolean(2), NameCanon.similar(row.getString(0), row.getString(1)))
        for (row in golden.getJSONArray("surname").arrays())
            assertEquals(row.getString(0), row.getString(1), NameCanon.surname(row.getString(0)))
        val l = golden.getJSONArray("learned")
        assertEquals(l.getJSONArray(1).strings(), NameCanon.learned(l.getJSONArray(0).strings()))
        assertEquals(l.getJSONArray(2).strings(), NameCanon.learned(l.getJSONArray(0).strings(), 3))
        val t = golden.getJSONArray("transcriptNames")
        assertEquals(t.getJSONArray(2).strings(), NameCanon.transcriptNames(t.getJSONArray(0).strings(), t.getJSONArray(1).strings()))
    }

    @Test
    fun unify() {
        val u = golden.getJSONArray("unify")
        for (i in 0 until u.length()) {
            val c = u.getJSONObject(i)
            val (out, map) = NameCanon.unify(c.getJSONArray("texts").strings(), c.getJSONArray("known").strings())
            assertEquals("Fall $i", c.getJSONObject("map").stringMap(), map)
            assertEquals("Fall $i", c.getJSONArray("out").strings(), out)
        }
    }

    @Test
    fun protocolFixes() {
        for (row in golden.getJSONArray("fixText").arrays())
            assertEquals(row.getString(3), NameCanon.fixNameText(row.getString(0), row.getJSONArray(1).strings(), row.getString(2)))
        for (row in golden.getJSONArray("fixOwner").arrays())
            assertEquals(row.getString(0), row.getString(4),
                NameCanon.fixOwner(row.getString(0), row.getJSONArray(1).strings(), row.getString(2), row.getJSONArray(3).strings()))
    }

    @Test
    fun fixProtocolLikePc() {
        val summ = Summary(overview = "Frau Maller wird mobilisiert.", topics = listOf(Topic("Frau Maller", listOf("Herr Krauss prüft."))))
        val tasks = listOf(TaskItem("Matratze bestellen", "Frau Maller"), TaskItem("Anrufen", "Frau Zimmermann"),
            TaskItem("Plan", "Person 2"), TaskItem("Bericht", "Hausarzt"))
        val f = NameCanon.fixProtocol(summ, tasks, listOf("Frau Haller liegt in Zimmer 12. Herr Kraus, bitte prüfen."),
            emptyList(), listOf("Person 1", "Person 2"), listOf("Frau Maller"))
        assertEquals("Frau Haller wird mobilisiert.", f.summary.overview)
        assertEquals(listOf("Herr Kraus prüft."), f.summary.topics[0].points)
        assertEquals(listOf("Frau Haller", "offen", "Person 2", "Hausarzt"), f.tasks.map { it.owner })
        assertEquals(listOf("Frau Haller"), f.sensitive)
        assertTrue(f.changed >= 4)
    }

    @Test
    fun speakerMerge() {
        val sp = golden.getJSONObject("sprecher")
        val merge = sp.getJSONArray("merge")
        for (i in 0 until merge.length()) {
            val c = merge.getJSONObject(i)
            val turns = c.getJSONArray("turns").arrays().map { SpeakerMerge.Turn(it.getDouble(0), it.getDouble(1), it.getInt(2)) }
            val e = c.getJSONObject("embs")
            val embs = e.keys().asSequence().associate { k ->
                val a = e.getJSONArray(k)
                k.toInt() to DoubleArray(a.length()) { a.getDouble(it) }
            }
            val plan = SpeakerMerge.mergePlan(turns, embs, c.getDouble("h"), c.getInt("minSpeakers"))
            val want = c.getJSONObject("plan").let { p -> p.keys().asSequence().associate { it.toInt() to p.getInt(it) } }
            assertEquals("Fall ${c.getString("name")} h=${c.getDouble("h")}", want, plan)
            val out = SpeakerMerge.apply(turns, plan).map { it.speaker }
            assertEquals(c.getJSONArray("out").arrays().map { it.getInt(2) }, out)
        }
        val hall = sp.getJSONArray("hall")
        for (i in 0 until hall.length()) {
            val c = hall.getJSONObject(i)
            val en = c.getJSONArray("energies")
            val (rt, k) = SpeakerMerge.hallFromEnergies(DoubleArray(en.length()) { en.getDouble(it) })
            assertEquals(c.getDouble("rt"), rt, 1e-6)
            assertEquals(c.getInt("flanks"), k)
            assertEquals(c.getDouble("h"), SpeakerMerge.strength(rt, k), 1e-6)
        }
        val pick = sp.getJSONObject("pick")
        val pt = pick.getJSONArray("turns").arrays().map { SpeakerMerge.Turn(it.getDouble(0), it.getDouble(1), it.getInt(2)) }
        assertEquals((0 until pick.getJSONArray("out").length()).map { pick.getJSONArray("out").getInt(it) }, SpeakerMerge.pick(pt))
    }

    @Test
    fun frameEnergiesLikeBlockwise() {
        // Energieverlauf blockweise gelesen = am Stück gerechnet
        val rnd = java.util.Random(3)
        val x = FloatArray(16000 * 3) { (rnd.nextGaussian() * 0.1).toFloat() }
        val e = SpeakerMerge.frameEnergies(de.protokollki.audio.FloatAudio(x))
        val n = (x.size - 320) / 160
        assertEquals(n, e.size)
        var prev = 0.0
        val d = DoubleArray(x.size) { val v = x[it].toDouble(); val r = v - prev; prev = v; r }
        for (i in listOf(0, 7, n - 1)) {
            var s = 0.0
            for (j in i * 160 until i * 160 + 320) s += d[j] * d[j]
            assertEquals(10 * kotlin.math.log10(s / 320 + 1e-10), e[i], 1e-9)
        }
    }
}
