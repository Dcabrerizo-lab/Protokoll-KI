package de.protokollki.engine

import de.protokollki.data.Segment
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sprecher automatisch benennen ([SpeakerNaming]) wortgleich mit dem PC (sprechernamen_paritaet.json). */
class SpeakerNamingParityTest {
    @Test
    fun matchesPc() {
        val cases = JSONArray(javaClass.classLoader!!.getResource("sprechernamen_paritaet.json")!!.readText())
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val segs = c.getJSONArray("segments").let { a ->
                (0 until a.length()).map { a.getJSONArray(it).let { r -> Segment(r.getInt(0), 0f, 1f, r.getString(1)) } }
            }
            val parts = c.getJSONArray("participants").let { a -> (0 until a.length()).map { a.getString(it) } }
            val want = c.getJSONObject("out").let { o -> o.keys().asSequence().associate { it.toInt() to o.getString(it) } }
            assertEquals("Fall $i", want, SpeakerNaming.guess(segs, parts))
        }
    }
}
