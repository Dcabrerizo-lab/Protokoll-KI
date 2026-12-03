package de.protokollki.data

import java.security.MessageDigest

/**
 * Prüfsumme des Protokollinhalts für die Freigabe (approval.contentHash), gleich wie pc/pkpc/approval.py.
 *
 * SHA-256 (Kleinbuchstaben-Hex) über die UTF-8-Bytes der kanonischen JSON-Darstellung von
 * `{"createdAt", "segments": [Text je Redebeitrag], "summary": {"decisions", "openPoints", "overview",
 * "topics": [{"points", "title"}]}, "tasks": [{"due", "owner", "text"}], "title"}`:
 * Schlüssel nach Codepunkten sortiert, ohne Leerzeichen, Zeichenketten unverändert; maskiert werden nur
 * `"` und `\` sowie Steuerzeichen U+0000–U+001F (\b \f \n \r \t als Kurzform, sonst \u00xx klein).
 * Nicht enthalten: Erledigt-Haken, Belege, Sprecher, Merker für Handänderungen. Siehe docs/freigabe.md.
 * Reine Funktion ohne org.json (dessen Maskierung weicht ab).
 */
object ContentHash {

    fun canonical(m: Meeting): String = buildString {
        val s = m.summary
        append("{\"createdAt\":").append(m.createdAt)
        append(",\"segments\":"); strings(m.segments.map { it.text })
        append(",\"summary\":{\"decisions\":"); strings(s.decisions)
        append(",\"openPoints\":"); strings(s.openPoints)
        append(",\"overview\":"); str(s.overview)
        append(",\"topics\":[")
        s.topics.forEachIndexed { i, t ->
            if (i > 0) append(',')
            append("{\"points\":"); strings(t.points)
            append(",\"title\":"); str(t.title); append('}')
        }
        append("]}")
        append(",\"tasks\":[")
        m.tasks.forEachIndexed { i, t ->
            if (i > 0) append(',')
            append("{\"due\":"); str(t.due)
            append(",\"owner\":"); str(t.owner)
            append(",\"text\":"); str(t.text); append('}')
        }
        append("]")
        append(",\"title\":"); str(m.title)
        append('}')
    }

    fun of(m: Meeting): String = sha256Hex(canonical(m))

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun StringBuilder.strings(list: List<String>) {
        append('[')
        list.forEachIndexed { i, v -> if (i > 0) append(','); str(v) }
        append(']')
    }

    private fun StringBuilder.str(v: String) {
        append('"')
        for (c in v) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c == '\b' -> append("\\b")
                c == '\u000C' -> append("\\f")
                c < ' ' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }
}
