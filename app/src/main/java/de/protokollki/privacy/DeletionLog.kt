package de.protokollki.privacy

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Löschprotokoll ohne Inhalte (wie DeletionLog in pc/pkpc/core.py): je Löschung eine JSON-Zeile
 * `{"time", "meeting", "what", "reason"}` in `filesDir/loeschprotokoll.jsonl`. Kein Titel, keine Namen,
 * keine Dateinamen – nur Zeitpunkt, zufällige Kennung der Besprechung, was gelöscht wurde und warum.
 * Nachweis für Datenschutzbeauftragte; „Alle Daten löschen“ lässt es bestehen.
 */
class DeletionLog(private val file: File) {

    data class Entry(val time: Long, val meeting: String, val what: String, val reason: String)

    @Synchronized
    fun add(meeting: String, what: String, reason: String, now: Long = System.currentTimeMillis()) {
        runCatching {
            file.parentFile?.mkdirs()
            val line = JSONObject().put("time", now).put("meeting", meeting).put("what", what).put("reason", reason)
            file.appendText(line.toString() + "\n", Charsets.UTF_8)
        }
    }

    /** Alle Einträge, älteste zuerst; beschädigte Zeilen werden übersprungen. */
    @Synchronized
    fun entries(): List<Entry> {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        return lines.mapNotNull { line ->
            runCatching {
                val o = JSONObject(line)
                Entry(o.optLong("time"), o.optString("meeting"), o.optString("what"), o.optString("reason"))
            }.getOrNull()
        }
    }

    /** CSV für Excel (Semikolon, CRLF), älteste zuerst – gleiche Spalten wie am PC. */
    fun csv(tz: TimeZone = TimeZone.getDefault()): String = csv(entries(), tz)

    companion object {
        const val FILE_NAME = "loeschprotokoll.jsonl"
        const val CSV_HEADER = "Datum;Besprechung (Kennung);Gelöscht;Grund"

        /** Gründe (Wortlaut wie am PC, wo es dort dasselbe gibt). */
        const val REASON_MANUAL = "von Hand gelöscht"
        const val REASON_DELETE_ALL = "Alle Daten gelöscht"
        const val WHAT_AUDIO = "Aufnahme"
        const val WHAT_MEETING = "Besprechung"

        fun of(filesDir: File) = DeletionLog(File(filesDir, FILE_NAME))

        fun csv(entries: List<Entry>, tz: TimeZone = TimeZone.getDefault()): String {
            val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).apply { timeZone = tz }
            fun cell(s: String) = s.replace(";", ",").replace("\n", " ")
            val rows = listOf(CSV_HEADER) + entries.map { e ->
                listOf(fmt.format(Date(e.time)), e.meeting, e.what, e.reason).joinToString(";") { cell(it) }
            }
            return rows.joinToString("\r\n") + "\r\n"
        }
    }
}
