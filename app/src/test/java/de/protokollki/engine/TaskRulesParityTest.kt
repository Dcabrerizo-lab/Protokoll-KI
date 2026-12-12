package de.protokollki.engine

import de.protokollki.data.Segment
import de.protokollki.data.TaskItem
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * Aufgaben-Nachbearbeitung aus [ProtocolGenerator.generate] (gleiche Schritte, ohne Verantwortliche): übersehene
 * Zusagen ergänzen, Fristen nur aus dem Gespräch, Sprecherpräfix entfernen, Ein-Wort- und inhaltsleere Aufgaben
 * verwerfen – wortgleich mit PC (generator.nachbearbeiten) und iPhone (aufgaben_paritaet.json,
 * pc/tools/make_aufgaben_golden.py).
 */
class TaskRulesParityTest {

    private fun nachbearbeiten(raw: String, segs: List<Segment>, meeting: LocalDate): List<TaskItem> {
        val commitments = TranscriptRules.commitments(segs)
        fun refine(list: List<TaskItem>) = list
            .map { it.copy(ref = ProtocolGenerator.checkRef(it.text, it.ref, segs, commitments)) }
            .map { it.copy(due = ProtocolGenerator.checkDue(it, segs, meeting)) }
            .map { it.copy(due = DateResolver.resolve(it.due, meeting)) }
        var tasks = refine(ProtocolGenerator.parseTasks(raw, segs.size)
            .filter { it.text.trim().contains(' ') && !TranscriptRules.procedural(it.text) && !ProtocolGenerator.TOPIC_LIKE(it.text) })
            .filterNot { t -> t.ref in segs.indices && commitments.none { it.ref == t.ref } &&
                TranscriptRules.reportedDone(t.text, segs[t.ref].text) }
        val pending = commitments.filter { c -> tasks.none { ProtocolGenerator.covers(it, c, segs) } }
            .filterNot { c -> c.kind == TranscriptRules.Kind.SELF && commitments.any { o ->
                o.kind == TranscriptRules.Kind.REQUEST && o.ref == c.ref - 1 && segs[o.ref].speakerId != segs[c.ref].speakerId } }
            .distinctBy { it.ref to it.sentence }
        if (pending.isNotEmpty()) tasks = tasks + refine(pending
            .map { c -> TaskItem(TranscriptRules.phraseTask(c.sentence), "offen", "offen", ref = c.ref) }
            .filter { it.text.split(' ').size >= 2 })
        return tasks
    }

    @Test
    fun matchesPcAndIphone() {
        val cases = JSONArray(javaClass.classLoader!!.getResource("aufgaben_paritaet.json")!!.readText())
        assertEquals(8, cases.length())
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val segs = c.getJSONArray("segments").let { a ->
                (0 until a.length()).map { a.getJSONArray(it).let { r -> Segment(r.getInt(0), 0f, 1f, r.getString(1)) } }
            }
            val want = c.getJSONArray("out").let { a ->
                (0 until a.length()).map { a.getJSONArray(it).let { r -> Triple(r.getString(0), r.getString(1), r.getInt(2)) } }
            }
            val got = nachbearbeiten(c.getString("raw"), segs, LocalDate.parse(c.getString("meeting")))
                .map { Triple(it.text, it.due, it.ref) }
            assertEquals(c.getString("name"), want, got)
        }
    }
}
