package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Stand eines Beschlusses ([Meeting.decisionStates]): umgesetzt, offen oder entfällt, dazu eine von Hand
 * gesetzte Frist (ISO „2027-01-31“) und eine Notiz. [key] = [DecisionRegister.key] des Beschlusstexts, damit
 * der Stand auch nach dem Umsortieren oder Bearbeiten anderer Beschlüsse am richtigen Beschluss bleibt.
 */
data class DecisionState(
    val key: String,
    val status: String = DecisionRegister.OPEN,
    val due: String = "",
    val note: String = "",
    val changedAt: Long = 0L,
)

/**
 * Beschlussregister über alle Besprechungen (oder je Art/Gremium): Datum, Abstimmungsergebnis, Frist, Quelle,
 * Status und Suche. Offene Beschlüsse früherer Sitzungen derselben Art werden zu Beginn der nächsten Sitzung
 * angezeigt und wie offene Aufgaben ([TaskTracker]) dem Protokoll-Prompt mitgegeben ([openTasksFor]).
 *
 * Reine Logik ohne android.* (JVM-Unit-Test). Wortgleich mit pc/pkpc/beschluesse.py
 * (Prüfung: DecisionRegisterTest und pc/tests/test_beschluesse.py gegen beschluesse_paritaet.json).
 */
object DecisionRegister {
    const val OPEN = "offen"
    const val DONE = "umgesetzt"
    const val DROPPED = "entfällt"
    const val OVERDUE = "überfällig"
    val STATUSES = listOf(OPEN, DONE, DROPPED)

    /** Kennung offener Beschlüsse in der Aufgaben-Nachverfolgung (OpenTask.taskId / FollowUp.taskId). */
    const val TASK_PREFIX = "beschluss:"

    data class Vote(val text: String, val result: String)

    data class Entry(
        val meetingId: String,
        val meetingTitle: String,
        val createdAt: Long,
        val date: String,           // TT.MM.JJJJ der Besprechung
        val art: String,            // Vorlage (eingebaut: Name, eigene: "custom:<id>")
        val artLabel: String,
        val number: Int,            // 1-basiert wie im Protokoll
        val text: String,
        val key: String,
        val ref: Int,
        val source: String,         // Stelle in der Aufnahme („01:23“), leer ohne Beleg
        val vote: String,
        val result: String,         // angenommen, abgelehnt, vertagt oder leer
        val due: String,            // ISO, leer = keine Frist
        val status: String,
        val note: String,
        val overdue: Boolean,
    )

    val CSV_HEADER = listOf("Datum", "Besprechung", "Art", "Nr.", "Beschluss", "Abstimmung", "Ergebnis", "Frist",
        "Status", "Stelle in der Aufnahme", "Notiz")

    // ------------------------------------------------------------------ Erkennen

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    /** Normalisierter Beschlusstext als Schlüssel (klein, nur Buchstaben/Ziffern, höchstens 120 Zeichen). */
    fun key(text: String): String = NON_WORD.replace(text.lowercase(), " ").trim().take(120).trim()

    private fun count(t: String, vararg patterns: Regex): Int? {
        for (p in patterns) p.find(t)?.let { return it.groupValues[1].toInt() }
        return null
    }

    private val YES_A = Regex("(\\d{1,4})\\s*(?:ja-stimmen|ja-stimme|ja|stimmen dafür|dafür)(?!\\p{L})")
    private val YES_B = Regex("(?<!\\p{L})ja(?:-stimmen)?\\s*[:=]\\s*(\\d{1,4})")
    private val NO_A = Regex("(\\d{1,4})\\s*(?:nein-stimmen|nein-stimme|nein|gegenstimmen|gegenstimme|dagegen)(?!\\p{L})")
    private val NO_B = Regex("(?<!\\p{L})nein(?:-stimmen)?\\s*[:=]\\s*(\\d{1,4})")
    private val ABST_A = Regex("(\\d{1,4})\\s*(?:enthaltungen|enthaltung)(?!\\p{L})")
    private val ABST_B = Regex("(?<!\\p{L})enthaltung(?:en)?\\s*[:=]\\s*(\\d{1,4})")
    private val REJECTED = Regex("abgelehnt|nicht angenommen|nicht beschlossen")
    private val DEFERRED = Regex("vertagt|zurückgestellt")
    /** Beschluss mit etwas zu tun (sonst gilt er mit der Abstimmung als umgesetzt, z. B. „Haushalt genehmigt“). */
    private val ACTION = Regex("(?<!\\p{L})(?:wird|werden|soll|sollen|muss|müssen|bis|offen|umsetzen|organisieren|erstellen|" +
        "prüfen|klären|beschaffen|einführen|beauftragt|überarbeiten|erarbeiten|einladen|informieren|vorlegen)(?!\\p{L})")
    private val ACCEPTED = Regex("angenommen|beschlossen|einstimmig|zugestimmt|stimmt zu|stimmen zu|genehmigt|ohne gegenstimme|mehrheitlich")

    /** (Ja, Nein, Enthaltungen) aus dem Beschlusstext; null = nicht genannt. */
    fun voteCounts(text: String): Triple<Int?, Int?, Int?> {
        val t = text.lowercase()
        return Triple(count(t, YES_A, YES_B), count(t, NO_A, NO_B), count(t, ABST_A, ABST_B))
    }

    /** Abstimmung aus dem Beschlusstext: „einstimmig (7 Ja)“, „5 Ja, 1 Nein, 2 Enthaltungen“ und das Ergebnis. */
    fun parseVote(text: String): Vote {
        val t = text.lowercase()
        val yes = count(t, YES_A, YES_B)
        val no = count(t, NO_A, NO_B)
        val abst = count(t, ABST_A, ABST_B)
        val counts = buildList {
            if (yes != null) add("$yes Ja")
            if (no != null) add("$no Nein")
            if (abst != null) add(if (abst == 1) "1 Enthaltung" else "$abst Enthaltungen")
        }.joinToString(", ")
        val word = when {
            "einstimmig" in t -> "einstimmig"
            "ohne gegenstimme" in t -> "ohne Gegenstimme"
            "mehrheitlich" in t -> "mehrheitlich"
            else -> ""
        }
        val vote = when {
            word.isNotEmpty() && counts.isNotEmpty() -> "$word ($counts)"
            word.isNotEmpty() -> word
            else -> counts
        }
        val result = when {
            REJECTED.containsMatchIn(t) -> "abgelehnt"
            DEFERRED.containsMatchIn(t) -> "vertagt"
            ACCEPTED.containsMatchIn(t) -> "angenommen"
            yes != null && no != null -> if (yes > no) "angenommen" else "abgelehnt"
            else -> ""
        }
        return Vote(vote, result)
    }

    private val MONTHS = listOf("januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september",
        "oktober", "november", "dezember")
    private val DUE_DATE = Regex("(?<!\\p{L})(?:bis|spätestens|frist|zum|am)\\s*:?\\s*(?:(?:zum|am|spätestens)\\s+)?" +
        "(\\d{1,2})\\.\\s?(\\d{1,2})\\.(?:\\s?(\\d{4}|\\d{2})(?!\\d))?")
    private val DUE_MONTH = Regex("(?<!\\p{L})(?:bis|spätestens|frist)\\s*:?\\s*(?:(?:zum|ende|spätestens)\\s+)*" +
        "(januar|februar|märz|maerz|april|mai|juni|juli|august|september|oktober|november|dezember)(?:\\s+(\\d{4}))?")

    /** Frist aus dem Beschlusstext („bis 31.01.“, „bis Ende März 2027“) als ISO-Datum; leer, wenn keine. */
    fun parseDue(text: String, meetingDate: LocalDate): String {
        val t = text.lowercase()
        DUE_DATE.find(t)?.let { m ->
            val d = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val y = m.groupValues[3]
            return runCatching {
                if (y.isNotEmpty()) LocalDate.of(if (y.length == 2) 2000 + y.toInt() else y.toInt(), mo, d).toString()
                else {
                    val x = LocalDate.of(meetingDate.year, mo, d)
                    (if (x.isBefore(meetingDate)) x.plusYears(1) else x).toString()
                }
            }.getOrDefault("")
        }
        DUE_MONTH.find(t)?.let { m ->
            val name = if (m.groupValues[1] == "maerz") "märz" else m.groupValues[1]
            val mo = MONTHS.indexOf(name) + 1
            val y = m.groupValues[2]
            var x = LocalDate.of(if (y.isNotEmpty()) y.toInt() else meetingDate.year, mo, 1)
            if (y.isEmpty() && x.plusMonths(1).minusDays(1).isBefore(meetingDate)) x = x.plusYears(1)
            return x.plusMonths(1).minusDays(1).toString()
        }
        return ""
    }

    /** Art der Besprechung (Gremium): eingebaute Vorlage oder eigene Vorlage. */
    fun art(m: Meeting): String = m.customTemplateId?.let { "custom:$it" } ?: m.template.name

    fun localDate(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    private val DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    /** ISO → „31.01.2027“ (leer bleibt leer). */
    fun displayDate(iso: String): String = runCatching { LocalDate.parse(iso).format(DMY) }.getOrDefault(iso)

    private fun clock(sec: Float): String {
        val s = sec.toInt().coerceAtLeast(0)
        val h = s / 3600
        val m = s % 3600 / 60
        val x = s % 60
        fun two(n: Int) = n.toString().padStart(2, '0')
        return if (h > 0) "$h:${two(m)}:${two(x)}" else "${two(m)}:${two(x)}"
    }

    // ------------------------------------------------------------------ Register

    /** Beschlüsse einer Besprechung mit Stand. [label]: Anzeigename der Art. */
    fun entries(m: Meeting, today: LocalDate, zone: ZoneId = ZoneId.systemDefault(),
                label: (Meeting) -> String = { it.template.label }): List<Entry> {
        if (m.summary.decisions.isEmpty()) return emptyList()
        val day = localDate(m.createdAt, zone)
        val states = m.decisionStates.associateBy { it.key }
        return m.summary.decisions.mapIndexedNotNull { i, raw ->
            val text = raw.trim()
            if (text.isEmpty()) return@mapIndexedNotNull null
            val k = key(text)
            val st = states[k]
            val vote = parseVote(text)
            val due = st?.due?.ifBlank { null } ?: parseDue(text, day)
            val status = st?.status?.takeIf { it in STATUSES } ?: when {
                vote.result == "abgelehnt" -> DROPPED
                vote.result == "vertagt" || due.isNotEmpty() || ACTION.containsMatchIn(text.lowercase()) -> OPEN
                else -> DONE
            }
            val ref = m.summary.decisionRefs.getOrElse(i) { -1 }
            Entry(
                meetingId = m.id, meetingTitle = m.title, createdAt = m.createdAt, date = day.format(DMY),
                art = art(m), artLabel = label(m), number = i + 1, text = text, key = k, ref = ref,
                source = m.segments.getOrNull(ref)?.let { clock(it.start) } ?: "",
                vote = vote.text, result = vote.result, due = due, status = status, note = st?.note ?: "",
                overdue = status == OPEN && due.isNotEmpty() && due < today.toString(),
            )
        }
    }

    /**
     * Alle Beschlüsse, neueste Besprechung zuerst. [art]: nur diese Art; [status]: offen, umgesetzt, entfällt
     * oder überfällig; [query]: alle Wörter müssen in Beschluss, Titel, Abstimmung, Art oder Notiz vorkommen.
     */
    fun register(meetings: List<Meeting>, today: LocalDate, art: String? = null, query: String = "",
                 status: String? = null, zone: ZoneId = ZoneId.systemDefault(),
                 label: (Meeting) -> String = { it.template.label }): List<Entry> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return meetings.filter { art == null || art(it) == art }
            .sortedByDescending { it.createdAt }
            .flatMap { entries(it, today, zone, label) }
            .filter { e ->
                when (status) {
                    null, "" -> true
                    OVERDUE -> e.overdue
                    else -> e.status == status
                }
            }
            .filter { e ->
                val hay = listOf(e.text, e.meetingTitle, e.vote, e.result, e.artLabel, e.note, e.date).joinToString(" ").lowercase()
                words.all { it in hay }
            }
    }

    /** Arten (Gremien), die Beschlüsse haben: (art, Anzeigename), häufigste zuerst. */
    fun arts(meetings: List<Meeting>, label: (Meeting) -> String = { it.template.label }): List<Pair<String, String>> =
        meetings.filter { m -> m.summary.decisions.any { it.isNotBlank() } }
            .groupBy { art(it) }
            .entries.sortedWith(compareBy({ -it.value.size }, { label(it.value.first()) }))
            .map { it.key to label(it.value.first()) }

    /**
     * Offene Beschlüsse früherer Sitzungen derselben Art (höchstens [days] Tage zurück): überfällige zuerst,
     * dann die neuesten. Für die Anzeige zu Beginn der Sitzung und den Protokoll-Prompt.
     */
    fun openFor(meeting: Meeting, meetings: List<Meeting>, today: LocalDate, limit: Int = 10, days: Int = 365,
                zone: ZoneId = ZoneId.systemDefault(), label: (Meeting) -> String = { it.template.label }): List<Entry> {
        val from = meeting.createdAt - days * 24L * 3600 * 1000
        val a = art(meeting)
        return meetings.filter { it.id != meeting.id && art(it) == a && it.createdAt < meeting.createdAt && it.createdAt >= from }
            .sortedByDescending { it.createdAt }
            .flatMap { entries(it, today, zone, label) }
            .filter { it.status == OPEN }
            .sortedWith(compareBy<Entry> { !it.overdue }.thenByDescending { it.createdAt }.thenBy { it.number })
            .take(limit)
    }

    /** Text für die Liste offener Aufgaben im Protokoll-Prompt. */
    fun promptText(e: Entry, english: Boolean = false): String {
        val due = if (e.due.isEmpty()) "" else if (english) " (due ${displayDate(e.due)}${if (e.overdue) ", overdue" else ""})"
        else " (Frist ${displayDate(e.due)}${if (e.overdue) ", überschritten" else ""})"
        return (if (english) "Implement decision: " else "Beschluss umsetzen: ") + e.text + due
    }

    fun promptOwner(e: Entry, english: Boolean = false): String =
        if (english) "decision of ${e.date}" else "Beschluss vom ${e.date}"

    fun taskId(e: Entry): String = TASK_PREFIX + e.key

    fun keyOfTaskId(taskId: String): String? = if (taskId.startsWith(TASK_PREFIX)) taskId.removePrefix(TASK_PREFIX) else null

    /** Stand eines Beschlusses setzen ([due] null = unverändert). */
    fun withState(m: Meeting, key: String, status: String, due: String? = null, note: String? = null, now: Long = 0L): Meeting {
        val old = m.decisionStates.firstOrNull { it.key == key }
        val st = DecisionState(key, status, due ?: old?.due ?: "", note ?: old?.note ?: "", now)
        return m.copy(decisionStates = m.decisionStates.filter { it.key != key } + st)
    }

    /** Stände zweier Fassungen derselben Besprechung zusammenführen: der zuletzt geänderte gewinnt. */
    fun mergeStates(local: List<DecisionState>, incoming: List<DecisionState>): List<DecisionState> {
        val out = linkedMapOf<String, DecisionState>()
        (local + incoming).forEach { s -> val o = out[s.key]; if (o == null || s.changedAt > o.changedAt) out[s.key] = s }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ Export

    fun rows(entries: List<Entry>): List<List<String>> = entries.map { e ->
        listOf(e.date, e.meetingTitle, e.artLabel, e.number.toString(), e.text, e.vote, e.result, displayDate(e.due),
            if (e.overdue) "$OPEN ($OVERDUE)" else e.status, e.source, e.note)
    }

    /** CSV (Semikolon, UTF-8 mit BOM, CRLF) für Excel. */
    fun csv(entries: List<Entry>): String = Csv.table(listOf(CSV_HEADER) + rows(entries))

    // ------------------------------------------------------------------ JSON

    fun statesToJson(states: List<DecisionState>): JSONArray = JSONArray().also { a ->
        states.forEach {
            a.put(JSONObject().put("key", it.key).put("status", it.status).put("due", it.due).put("note", it.note)
                .put("changedAt", it.changedAt))
        }
    }

    fun statesFromJson(a: JSONArray?): List<DecisionState> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val k = o.optString("key").trim()
            if (k.isEmpty()) null
            else DecisionState(k, o.optString("status", OPEN).ifBlank { OPEN }, o.optString("due"), o.optString("note"),
                o.optLong("changedAt", 0L))
        }
    }
}

/** CSV nach RFC 4180 mit Semikolon (deutsches Excel), UTF-8-BOM und CRLF. */
object Csv {
    fun cell(s: String): String =
        if (s.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun table(rows: List<List<String>>): String = "﻿" + rows.joinToString("") { r -> r.joinToString(";") { cell(it) } + "\r\n" }
}
