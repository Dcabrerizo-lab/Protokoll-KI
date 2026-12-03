package de.protokollki.engine

import de.protokollki.data.MeetingNote
import de.protokollki.data.Segment
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic

/**
 * Kontext der Nutzerin/des Nutzers für das Protokoll: Notizen, Fotos (erkannter Text) und markierte Stellen.
 * Rein (ohne Android), gleiche Regeln wie pc/pkpc/context.py.
 *
 * Der Kontextblock steht in den Kopfdaten, also hinter dem vorberechneten Prompt-Anfang
 * ([ProtocolGenerator.fixedPart]); ohne Notizen bleibt der Prompt unverändert.
 */
object MeetingContext {
    /** Höchstlänge des ganzen Kontextblocks (Zeichen, ~500 Tokens) und je Eintrag. */
    const val MAX_CHARS = 1800
    const val MAX_ITEM = 500

    const val HEAD_DE = "Notizen und Fotos der Protokollführung (ergänzende Hinweise, nicht Teil des Gesprächs; nur übernehmen, was zum Gespräch passt):"
    const val HEAD_EN = "Notes and photos from the minute taker (additional hints, not part of the conversation; only use what fits the conversation):"
    const val MORE_DE = "- … (weitere Notizen gekürzt)"
    const val MORE_EN = "- … (further notes shortened)"
    const val MARKED_DE = "Markierte Stelle"
    const val MARKED_EN = "Marked passage"
    const val MARKED_TOPIC_DE = "Markierte Stellen"
    const val MARKED_TOPIC_EN = "Marked passages"

    /**
     * Redebeitrag zu einer Zeit: der, in den sie fällt, sonst der letzte davor (sonst der erste).
     * -1 ohne Transkript.
     */
    fun segmentAt(segments: List<Segment>, sec: Float): Int {
        if (segments.isEmpty()) return -1
        val inside = segments.indexOfFirst { it.start <= sec && sec <= it.end }
        if (inside >= 0) return inside
        val before = segments.indices.filter { segments[it].start <= sec }.maxByOrNull { segments[it].start }
        return before ?: 0
    }

    /** Text auf eine Zeile bringen und an einer Wortgrenze kürzen. */
    internal fun clip(text: String, max: Int): String {
        val one = text.replace(Regex("\\s*\\n\\s*"), " / ").replace(Regex("\\s+"), " ").trim()
        if (one.length <= max) return one
        val cut = one.take(max)
        val sp = cut.lastIndexOf(' ')
        return (if (sp > max / 2) cut.take(sp) else cut).trimEnd(' ', ',', ';', '/') + " …"
    }

    /** Eine Zeile des Kontextblocks (null: nichts Verwertbares). */
    internal fun line(n: MeetingNote, segments: List<Segment>, lang: Lang): String? {
        val text = n.text.trim()
        val ocr = n.ocr.trim()
        if (text.isEmpty() && ocr.isEmpty()) return null
        val idx = segmentAt(segments, n.atSec)
        val en = lang == Lang.EN
        val where = if (idx >= 0) (if (en) "At line [$idx]: " else "Zu Zeile [$idx]: ") else ""
        val body = if (n.isPhoto) {
            val cap = if (text.isNotEmpty()) (if (en) "Photo \"${clip(text, 120)}\"" else "Foto „${clip(text, 120)}“")
            else (if (en) "Photo" else "Foto")
            if (ocr.isNotEmpty()) cap + (if (en) ", recognised text: " else ", darauf erkannter Text: ") + clip(ocr, MAX_ITEM)
            else cap
        } else (if (en) "Note: " else "Notiz: ") + clip(text, MAX_ITEM)
        return "- $where$body"
    }

    /** Kontextblock für die Kopfdaten des Prompts ("" ohne verwertbare Notizen), höchstens [MAX_CHARS] Zeichen. */
    fun promptBlock(notes: List<MeetingNote>, segments: List<Segment>, lang: Lang = Lang.DE): String {
        val lines = notes.sortedBy { it.atSec }.mapNotNull { line(it, segments, lang) }
        // Fotos ohne Text und ohne Beschriftung tragen nichts bei
        val useful = lines.filterNot { it.endsWith(": Foto") || it.endsWith(": Photo") || it == "- Foto" || it == "- Photo" }
        if (useful.isEmpty()) return ""
        val sb = StringBuilder(if (lang == Lang.EN) HEAD_EN else HEAD_DE)
        for ((i, l) in useful.withIndex()) {
            if (sb.length + 1 + l.length > MAX_CHARS) {
                if (i > 0) sb.append('\n').append(if (lang == Lang.EN) MORE_EN else MORE_DE)
                break
            }
            sb.append('\n').append(l)
        }
        return sb.toString()
    }

    /** Alle Belegstellen des Protokolls (Themenpunkte, Beschlüsse, offene Punkte, Aufgaben). */
    private fun cited(s: Summary, tasks: List<TaskItem>): Set<Int> =
        (s.topics.flatMap { it.refs } + s.decisionRefs + s.openPointRefs + tasks.map { it.ref }).filter { it >= 0 }.toSet()

    /** Thema, dessen Belegstellen [ref] am nächsten liegen (-1 ohne Themen). */
    fun nearestTopic(s: Summary, ref: Int): Int {
        if (s.topics.isEmpty()) return -1
        var best = -1
        var dist = Int.MAX_VALUE
        s.topics.forEachIndexed { i, t ->
            t.refs.filter { it >= 0 }.forEach { r ->
                val d = kotlin.math.abs(r - ref)
                if (d < dist) { dist = d; best = i }
            }
        }
        return if (best >= 0) best else s.topics.lastIndex
    }

    /**
     * Markierte Stellen sicher im Protokoll: Ist ein markierter Redebeitrag (±1 Zeile) nirgends belegt, kommt er
     * als eigener Punkt („Markierte Stelle: …“) in das Thema mit den nächstgelegenen Belegen. Kleine Modelle
     * übergehen Markierungen sonst gelegentlich.
     */
    fun ensureHighlights(s: Summary, segments: List<Segment>, marked: Set<Int>, tasks: List<TaskItem>,
                         lang: Lang = Lang.DE): Summary {
        if (marked.isEmpty() || segments.isEmpty()) return s
        var out = s
        for (r in marked.sorted()) {
            if (r !in segments.indices) continue
            val refs = cited(out, tasks)
            if (refs.any { kotlin.math.abs(it - r) <= 1 }) continue
            val text = clip(segments[r].text, 240).trimEnd('.', ' ', '…')
            if (text.split(' ').size < 3) continue
            val point = (if (lang == Lang.EN) MARKED_EN else MARKED_DE) + ": „" + text + "“"
            val pointText = if (lang == Lang.EN) point.replace("„", "\"").replace("“", "\"") else point
            val t = nearestTopic(out, r)
            out = if (t < 0) {
                out.copy(topics = out.topics + Topic(if (lang == Lang.EN) MARKED_TOPIC_EN else MARKED_TOPIC_DE,
                    listOf(pointText), listOf(r)))
            } else {
                val topic = out.topics[t]
                // Position nach Zeilennummer einsortieren
                val refsPadded = topic.points.indices.map { topic.refAt(it) }
                val at = refsPadded.indexOfFirst { it > r }.let { if (it < 0) topic.points.size else it }
                val pts = topic.points.toMutableList().apply { add(at, pointText) }
                val rs = refsPadded.toMutableList().apply { add(at, r) }
                out.copy(topics = out.topics.toMutableList().apply { set(t, topic.copy(points = pts, refs = rs)) })
            }
        }
        return out
    }

    /**
     * Stelle im Ergebnisprotokoll je Notiz (für Anzeige und Export): Index des Themas mit den nächstgelegenen
     * Belegen; -1 = ohne Themen oder ohne Transkript (dann im Anhang).
     */
    fun placeInTopics(s: Summary, segments: List<Segment>, notes: List<MeetingNote>): Map<Int, List<MeetingNote>> =
        notes.sortedBy { it.atSec }.groupBy { n ->
            val idx = segmentAt(segments, n.atSec)
            if (idx < 0) -1 else nearestTopic(s, idx)
        }

    /** Durchsuchbarer Text einer Notiz (Notiz und erkannter Text). */
    fun searchText(n: MeetingNote): String = listOf(n.text, n.ocr).filter { it.isNotBlank() }.joinToString(" ")
}
