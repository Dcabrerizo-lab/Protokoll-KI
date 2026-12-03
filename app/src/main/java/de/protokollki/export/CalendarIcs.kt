package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.TaskItem
import de.protokollki.engine.DateResolver
import de.protokollki.engine.EnglishRules
import de.protokollki.engine.Lang
import de.protokollki.i18n.Texts
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/*
 * Kalendertermine (iCalendar, RFC 5545) aus Aufgaben mit Frist und einem erkannten Folgetermin.
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 *
 * Warum ganztägige VEVENTs statt VTODO: Google Kalender, Samsung Kalender und die
 * Android-Kalender-Datenbank (CalendarContract) kennen keine Aufgaben – VTODO-Einträge werden beim
 * Import stillschweigend übersprungen. Ganztägige Termine (DTSTART;VALUE=DATE) importiert dagegen
 * jeder Kalender, sie belegen keine Uhrzeit und sind zeitzonenunabhängig (kein Verrutschen um einen
 * Tag). Als „frei“ markiert (TRANSP:TRANSPARENT), damit sie keine Zeit blockieren.
 */

/** Ein in der Besprechung vereinbarter nächster Termin. */
data class NextMeeting(val date: LocalDate, val time: LocalTime?, val source: String)

object CalendarIcs {

    private const val CRLF = "\r\n"
    private const val UID_DOMAIN = "protokoll-ki"
    private val DAY = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val UTC_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val GERMAN_DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    /** Besprechungsdatum in der Zeitzone [zone]. */
    internal fun meetingDate(m: Meeting, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(m.createdAt).atZone(zone).toLocalDate()

    /**
     * Offene Aufgaben mit erkennbarer Frist, sortiert nach Datum. Relative Angaben („Freitag“)
     * werden wie bei der Protokollerstellung ab dem Besprechungsdatum aufgelöst.
     */
    fun datedTasks(m: Meeting, zone: ZoneId = ZoneId.systemDefault()): List<Pair<TaskItem, LocalDate>> {
        val day = meetingDate(m, zone)
        return m.tasks.filter { !it.done && it.text.isNotBlank() }
            .mapNotNull { t -> parseDue(m, t.due, day)?.let { t to it } }
            .sortedBy { it.second }
    }

    /** Frist als Datum: deutsche Angaben über [DateResolver], englische („Fri, 27 Nov 2026“) über [EnglishRules]. */
    private fun parseDue(m: Meeting, due: String, day: LocalDate): LocalDate? =
        if (m.lang == Lang.EN) EnglishRules.parseDate(due, day) ?: DateResolver.parse(due, day)
        else DateResolver.parse(due, day)

    fun available(m: Meeting, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        datedTasks(m, zone).isNotEmpty() || NextMeetingDetector.detect(m, zone) != null

    /** Die .ics-Datei (CRLF, Zeilen nach 75 Byte gefaltet, UTF-8). */
    fun ics(m: Meeting, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): String {
        val lines = mutableListOf(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "PRODID:-//Protokoll KI//Protokoll KI//DE",
            "CALSCALE:GREGORIAN",
            "METHOD:PUBLISH",
            "X-WR-CALNAME:" + escape(m.title.ifBlank { Texts.t(m.lang, "Besprechung") }),
        )
        val en = m.lang == Lang.EN
        fun tx(de: String) = Texts.t(m.lang, de)
        val stamp = UTC_STAMP.format(now)
        val title = m.title.ifBlank { tx("Besprechung") }
        val origin = if (en) "From the meeting “$title” on ${EN_DAY.format(meetingDate(m, zone))}."
        else "Aus der Besprechung „$title“ vom ${GERMAN_DAY.format(meetingDate(m, zone))}."

        for ((t, date) in datedTasks(m, zone)) {
            val owner = t.owner.trim().takeUnless { isOpen(it) }
            val summary = tx("Frist") + ": " + t.text.trim() + (owner?.let { " – $it" } ?: "")
            val desc = buildList {
                add(tx("Aufgabe") + ": ${t.text.trim()}")
                add(tx("Verantwortlich") + ": ${owner ?: tx("offen")}")
                add(tx("Frist laut Protokoll") + ": ${t.due.trim()}")
                add(origin)
                add(FOOTER)
            }.joinToString("\n")
            lines += "BEGIN:VEVENT"
            lines += "UID:" + uidPart(t.id) + "@" + UID_DOMAIN
            lines += "DTSTAMP:$stamp"
            lines += "DTSTART;VALUE=DATE:" + DAY.format(date)
            lines += "DTEND;VALUE=DATE:" + DAY.format(date.plusDays(1))
            lines += "SUMMARY:" + escape(summary)
            lines += "DESCRIPTION:" + escape(desc)
            lines += "CATEGORIES:Aufgabe"
            lines += "TRANSP:TRANSPARENT"
            lines += "END:VEVENT"
        }

        NextMeetingDetector.detect(m, zone)?.let { n ->
            lines += "BEGIN:VEVENT"
            lines += "UID:" + uidPart(m.id) + "-folgetermin@" + UID_DOMAIN
            lines += "DTSTAMP:$stamp"
            if (n.time != null) {
                // Feste Uhrzeit: in UTC umgerechnet (kein VTIMEZONE-Block nötig, überall eindeutig)
                val start = n.date.atTime(n.time).atZone(zone).toInstant()
                lines += "DTSTART:" + UTC_STAMP.format(start)
                lines += "DTEND:" + UTC_STAMP.format(start.plusSeconds(3600))
            } else {
                lines += "DTSTART;VALUE=DATE:" + DAY.format(n.date)
                lines += "DTEND;VALUE=DATE:" + DAY.format(n.date.plusDays(1))
                lines += "TRANSP:TRANSPARENT"
            }
            lines += "SUMMARY:" + escape(tx("Folgetermin") + ": $title")
            if (m.location.isNotBlank()) lines += "LOCATION:" + escape(m.location.trim())
            lines += "DESCRIPTION:" + escape(
                if (en) "Found in the minutes: “${n.source}”\nPlease check date and time.\n$origin\n$FOOTER_EN"
                else "Im Protokoll erkannt: „${n.source}“\nBitte Datum und Uhrzeit prüfen.\n$origin\n$FOOTER"
            )
            lines += "CATEGORIES:Besprechung"
            lines += "END:VEVENT"
        }
        lines += "END:VCALENDAR"
        return lines.joinToString("") { fold(it) + CRLF }
    }

    private const val FOOTER = "Erstellt mit Protokoll KI (offline)."
    private const val FOOTER_EN = "Created with Protokoll KI (offline)."
    private val EN_DAY = DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.UK)

    private fun isOpen(v: String) = v.isBlank() || v.equals("offen", ignoreCase = true)

    /** UID nur aus unkritischen Zeichen. */
    private fun uidPart(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "-").ifEmpty { "x" }

    /** TEXT-Werte nach RFC 5545 3.3.11: \ ; , und Zeilenumbrüche maskieren. */
    internal fun escape(s: String): String {
        val sb = StringBuilder(s.length + 8)
        var i = 0
        while (i < s.length) {
            when (val c = s[i]) {
                '\\' -> sb.append("\\\\")
                ';' -> sb.append("\\;")
                ',' -> sb.append("\\,")
                '\r' -> { sb.append("\\n"); if (i + 1 < s.length && s[i + 1] == '\n') i++ }
                '\n' -> sb.append("\\n")
                else -> if (c < ' ' && c != '\t') sb.append(' ') else sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /**
     * Faltet eine Inhaltszeile nach höchstens 75 Byte (UTF-8); Folgezeilen beginnen mit einem
     * Leerzeichen. Mehrbyte-Zeichen (Umlaute, Emoji) werden nie zerteilt.
     */
    internal fun fold(line: String): String {
        val sb = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val n = Character.charCount(cp)
            val len = utf8Len(cp)
            if (bytes + len > 75) {
                sb.append(CRLF).append(' ')
                bytes = 1
            }
            sb.append(line, i, i + n)
            bytes += len
            i += n
        }
        return sb.toString()
    }

    private fun utf8Len(cp: Int) = when {
        cp < 0x80 -> 1
        cp < 0x800 -> 2
        cp < 0x10000 -> 3
        else -> 4
    }
}

/**
 * Erkennt einen vereinbarten nächsten Termin („Die nächste Sitzung ist am 15.01. um 14 Uhr“,
 * „Wir treffen uns wieder in zwei Wochen“) – rein regelbasiert, ohne Sprachmodell.
 * Zuerst in der Zusammenfassung (bereinigter Text), dann im Transkript (letzte Erwähnung zuerst).
 * Nur Daten nach dem Besprechungstag und höchstens ein Jahr danach zählen.
 */
object NextMeetingDetector {

    private val KEYWORD = Regex(
        "(?:nächste[nrsm]?|kommende[nrsm]?)\\s+(?:\\p{L}+\\s+)?\\p{L}*(?:besprechung|sitzung|treffen|termin|runde|" +
            "versammlung|meeting|jour fixe)" +
            "|folge(?:termin|sitzung|besprechung|treffen)" +
            "|(?:treffen|sehen)\\s+(?:wir\\s+)?uns\\s+(?:wieder|erneut|das nächste mal|am)",
        RegexOption.IGNORE_CASE,
    )

    /** Satzende: Punkt/!/?/; nicht direkt nach einer Ziffer („15. Januar“, „04.12.“ bleiben ganz). */
    private val SENTENCE_END = Regex("(?<!\\d)[.!?;](?=\\s|$)|\\n")

    private val TIME = Regex(
        "\\b(?:um\\s+)?([01]?\\d|2[0-3])(?:[:.]([0-5]\\d))?\\s*uhr\\b|\\bum\\s+([01]?\\d|2[0-3])[:.]([0-5]\\d)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun detect(m: Meeting, zone: ZoneId = ZoneId.systemDefault()): NextMeeting? {
        val day = CalendarIcs.meetingDate(m, zone)
        val s = m.summary
        val summaryTexts = s.decisions + s.openPoints + s.topics.flatMap { it.points } + listOf(s.overview)
        for (t in summaryTexts) find(t, day)?.let { return it }
        for (seg in m.segments.asReversed()) find(seg.text, day)?.let { return it }
        return null
    }

    internal fun find(text: String, day: LocalDate): NextMeeting? {
        if (text.isBlank()) return null
        for (k in KEYWORD.findAll(text)) {
            val sentenceStart = SENTENCE_END.findAll(text).lastOrNull { it.range.last < k.range.first }
                ?.range?.last?.plus(1) ?: 0
            val sentenceEnd = SENTENCE_END.find(text, k.range.last + 1)?.range?.first ?: text.length
            // Erst der Teil ab dem Stichwort, dann der ganze Satz
            for (part in listOf(text.substring(k.range.first, sentenceEnd), text.substring(sentenceStart, sentenceEnd))) {
                parse(part, day)?.let { (date, time) ->
                    return NextMeeting(date, time, text.substring(sentenceStart, sentenceEnd).trim())
                }
            }
        }
        return null
    }

    private fun parse(part: String, day: LocalDate): Pair<LocalDate, LocalTime?>? {
        val tm = TIME.find(part)
        val time = tm?.let {
            val h = (it.groupValues[1].ifEmpty { it.groupValues[3] }).toIntOrNull()
            val min = (it.groupValues[2].ifEmpty { it.groupValues[4] }).toIntOrNull() ?: 0
            h?.let { LocalTime.of(it, min) }
        }
        val rest = if (tm != null) part.removeRange(tm.range) else part
        val date = DateResolver.parse(rest, day) ?: return null
        if (!date.isAfter(day) || date.isAfter(day.plusDays(366))) return null
        return date to time
    }
}
