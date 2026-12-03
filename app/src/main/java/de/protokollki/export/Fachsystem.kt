package de.protokollki.export

import de.protokollki.data.Csv
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.data.TaskItem
import de.protokollki.engine.Versions
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.Charset
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Dokumentation direkt ins Fachsystem: Pflegebericht, Verlaufsdokumentation/Aktenvermerk für die Fallakte,
 * Arztbrief-/Befundentwurf, Hilfeplan-Fortschreibung und Übergabebericht als fachlich gegliederter Text –
 * aus der passenden Fassung (engine/Versions.kt, vom lokalen Sprachmodell) oder, solange es sie nicht gibt,
 * regelbasiert aus dem Protokoll. Ausgabe Feld für Feld (Zwischenablage), als GDT-Datei für
 * Praxisverwaltungssysteme, FHIR-JSON (Bundle „document“ mit Composition), CSV, JSON oder PDF/A ([PdfA]).
 *
 * Reine Logik ohne android.* (JVM-Unit-Test). Wortgleich mit pc/pkpc/fachsystem.py
 * (Prüfung: FachsystemTest und pc/tests/test_fachsystem.py gegen fachsystem_paritaet.json).
 */
object Fachsystem {

    /** Ausgabeformate. */
    enum class Format(val key: String, val label: String, val ext: String, val mime: String) {
        CLIPBOARD("clipboard", "In Zwischenablage (Feld für Feld)", "", "text/plain"),
        GDT("gdt", "GDT-Datei (Praxissoftware)", "gdt", "application/octet-stream"),
        PDFA("pdfa", "PDF/A mit Metadaten", "pdf", "application/pdf"),
        FHIR("fhir", "FHIR-JSON (Composition)", "json", "application/fhir+json"),
        CSV("csv", "CSV (Excel, Import)", "csv", "text/csv"),
        JSON("json", "JSON (strukturiert)", "json", "application/json");

        companion object {
            fun of(key: String?): Format? = entries.firstOrNull { it.key == key }
        }
    }

    /** Zielsystem: bestimmt empfohlene Dokumentarten und Formate. */
    enum class Ziel(val key: String, val label: String, val hint: String, val formats: List<Format>, val kinds: List<String>) {
        PRAXIS("praxis", "Praxisverwaltung (GDT)",
            "z. B. Medistar, CGM M1/ALBIS/TURBOMED, tomedo, T2med, x.isynet – Übernahme per GDT-Datei in die Karteikarte",
            listOf(Format.CLIPBOARD, Format.GDT, Format.PDFA, Format.FHIR, Format.CSV), listOf("arztbrief", "aktenvermerk", "protokoll")),
        PFLEGE("pflege", "Pflegesoftware",
            "z. B. MediFox, Vivendi, DAN, Connext, Senso – Pflegebericht Feld für Feld übernehmen oder als PDF/A ablegen",
            listOf(Format.CLIPBOARD, Format.PDFA, Format.CSV, Format.FHIR), listOf("pflegebericht", "uebergabe_bericht", "aktenvermerk")),
        SOZIAL("sozial", "Fachsoftware Soziale Arbeit",
            "z. B. Vivendi PD, OPEN/PROSOZ, Daarwin – Verlauf und Hilfeplan Feld für Feld übernehmen oder als PDF/A in die Fallakte",
            listOf(Format.CLIPBOARD, Format.PDFA, Format.CSV, Format.FHIR), listOf("aktenvermerk", "hilfeplan", "protokoll")),
        FHIR("fhir", "Klinik / FHIR-fähiges System",
            "Krankenhaus-, Pflege- oder Praxissysteme mit FHIR-Import (R4): Composition mit Abschnitten",
            listOf(Format.FHIR, Format.PDFA, Format.CLIPBOARD, Format.CSV), listOf("arztbrief", "pflegebericht", "aktenvermerk")),
        ALLGEMEIN("allgemein", "Andere Software (CSV/JSON)",
            "Dokumentenmanagement, Akten- oder Gremiensoftware: CSV, JSON oder PDF/A mit Metadaten",
            listOf(Format.CLIPBOARD, Format.CSV, Format.JSON, Format.PDFA, Format.FHIR), listOf("aktenvermerk", "protokoll"));

        companion object {
            fun of(key: String?): Ziel? = entries.firstOrNull { it.key == key }
        }
    }

    /** Sinnvolle Voreinstellung nach Branche (Branche.name). */
    fun defaultZiel(branche: String): Ziel = when (branche) {
        "MEDIZIN" -> Ziel.PRAXIS
        "PFLEGE" -> Ziel.PFLEGE
        "SOZIAL" -> Ziel.SOZIAL
        else -> Ziel.ALLGEMEIN
    }

    /** Dokumentart: [key] = kind der Fassung (engine/Versions.kt), „protokoll“ = das Protokoll selbst. */
    data class Kind(val key: String, val label: String, val loinc: String, val loincDisplay: String)

    val KINDS = listOf(
        Kind("pflegebericht", "Pflegebericht", "34746-8", "Nurse Note"),
        Kind("aktenvermerk", "Verlaufsdokumentation / Aktenvermerk", "11506-3", "Progress note"),
        Kind("arztbrief", "Arztbrief-/Befundentwurf", "11488-4", "Consult note"),
        Kind("hilfeplan", "Hilfeplan-Fortschreibung", "18776-5", "Plan of care note"),
        Kind("uebergabe_bericht", "Übergabebericht", "34746-8", "Nurse Note"),
        Kind("protokoll", "Protokoll", "34109-9", "Note"),
    )

    fun kind(key: String): Kind = KINDS.firstOrNull { it.key == key } ?: KINDS.last()

    data class Section(val title: String, val text: String)

    data class Doc(
        val kind: Kind,
        val title: String,
        val createdAt: Long,
        val author: String,
        val organization: String,
        val participants: List<String>,
        val sections: List<Section>,
        val fromVersion: Boolean,       // ausformuliert vom Sprachmodell (Fassung), sonst aus dem Protokoll
    )

    /** Person aus dem Zielsystem (alles optional; wird nicht gespeichert). [birthDate]: TT.MM.JJJJ. */
    data class Patient(val id: String = "", val lastName: String = "", val firstName: String = "", val birthDate: String = "") {
        val isEmpty get() = id.isBlank() && lastName.isBlank() && firstName.isBlank() && birthDate.isBlank()
    }

    data class GdtOptions(
        val receiver: String = "PRAX",
        val sender: String = "PROTOKI",
        val version: String = "03.00",
        val charset: Int = 3,           // 9206: 2 = 8 Bit (IBM CP 437), 3 = ISO 8859
        val pdfPath: String = "",       // 6305: Pfad zur PDF/A-Datei, wie die Praxissoftware ihn sieht
    )

    // ------------------------------------------------------------------ Inhalt

    /** Neueste Fassung dieser Art, falls vorhanden. */
    fun versionFor(m: Meeting, kind: String): MeetingVersion? =
        m.versions.filter { it.kind == kind && it.text.isNotBlank() }.maxByOrNull { it.createdAt }

    fun participants(m: Meeting): List<String> {
        val names = m.segments.map { it.speakerId }.distinct().map { m.speakerName(it) }.ifEmpty { m.speakers.map { it.name } }
        return (names + m.participants).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun build(m: Meeting, kind: String, organization: String = ""): Doc {
        val k = kind(kind)
        val v = if (k.key == "protokoll") null else versionFor(m, k.key)
        val sections = if (v != null) versionSections(v, k.label) else fallbackSections(m, k.key)
        return Doc(k, m.title.trim().ifEmpty { "Besprechung" }, m.createdAt, m.minuteTaker.trim(), organization.trim(),
            participants(m), sections, v != null)
    }

    private val HEAD_KEYS = setOf("Datum", "Betreff")      // stehen schon im Kopf des Dokuments

    /** Felder der Fassung wie [Versions.fieldMap] (ohne leere und ohne Kopfdaten), sonst nach Überschriften. */
    fun versionSections(v: MeetingVersion, defaultTitle: String): List<Section> =
        Versions.fieldMap(v).filter { it.second.isNotBlank() && it.first !in HEAD_KEYS }.map { Section(it.first, it.second) }
            .ifEmpty { sectionsFromText(v.text, defaultTitle) }

    private val HEADING_MD = Regex("^#{1,6}\\s+(.+?)\\s*#*$")
    private val HEADING_COLON = Regex("^([A-ZÄÖÜ][^:.!?]{1,60}):$")
    private val BOLD = Regex("\\*\\*(.+?)\\*\\*")

    /** Fassungstext in Abschnitte: Markdown-Überschriften oder Zeilen wie „Beurteilung:“. */
    fun sectionsFromText(text: String, defaultTitle: String): List<Section> {
        val out = mutableListOf<Section>()
        var title = defaultTitle
        val buf = mutableListOf<String>()
        fun flush() {
            val body = buf.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
            if (body.isNotEmpty()) out += Section(title, body)
            buf.clear()
        }
        for (raw in text.replace("\r\n", "\n").split("\n")) {
            val line = BOLD.replace(raw.trimEnd()) { it.groupValues[1] }
            val h = HEADING_MD.find(line.trim())?.groupValues?.get(1) ?: HEADING_COLON.find(line.trim())?.groupValues?.get(1)
            if (h != null) {
                flush()
                title = h.trim()
                continue
            }
            if (out.isEmpty() && buf.isEmpty() && title == defaultTitle && line.trim().equals(defaultTitle, true)) continue
            buf += line
        }
        flush()
        return out
    }

    private fun isOpen(v: String) = v.trim().isEmpty() || v.trim().lowercase() == "offen"

    private fun taskLine(t: TaskItem): String {
        val parts = listOfNotNull(t.owner.takeUnless { isOpen(it) }, t.due.takeUnless { isOpen(it) }?.let { "bis $it" })
        return "- ${t.text.trim()}" + if (parts.isEmpty()) "" else " (${parts.joinToString(", ")})"
    }

    private fun bullets(items: List<String>) = items.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n") { "- $it" }

    private fun topicLines(m: Meeting): String = m.summary.topics.mapNotNull { t ->
        val pts = t.points.map { it.trim() }.filter { it.isNotEmpty() }
        if (pts.isEmpty()) null else "${t.title.trim()}: ${pts.joinToString(" ")}"
    }.joinToString("\n")

    /** SIS-Themenfelder (Strukturmodell) mit Schlüsselwörtern für die Zuordnung. */
    val SIS = listOf(
        "Themenfeld 1: Kognitive und kommunikative Fähigkeiten" to listOf("orientier", "demenz", "verwirrt", "gedächtnis",
            "kommunik", "sprache", "spricht", "versteh", "hörgerät", "brille", "kognitiv", "erinner", "unruh"),
        "Themenfeld 2: Mobilität und Beweglichkeit" to listOf("mobil", "sturz", "gestürzt", "rollator", "rollstuhl", "transfer",
            "lagerung", "gehen", "läuft", "laufen", "gangbild", "bettlägerig", "aufsteh", "beweg", "kontraktur"),
        "Themenfeld 3: Krankheitsbezogene Anforderungen und Belastungen" to listOf("medikament", "schmerz", "wunde", "verband",
            "blutzucker", "insulin", "diabet", "blutdruck", "arzt", "ärzt", "therapie", "dekubitus", "infusion", "vital",
            "temperatur", "fieber", "katheter", "injektion", "diagnose", "krankenhaus", "klinik", "atmung"),
        "Themenfeld 4: Selbstversorgung" to listOf("essen", "trinken", "ernährung", "flüssigkeit", "körperpflege", "wasch",
            "dusch", "ankleid", "inkontinen", "toilette", "ausscheid", "mahlzeit", "gewicht", "appetit", "zahn"),
        "Themenfeld 5: Leben in sozialen Beziehungen" to listOf("angehörig", "familie", "tochter", "sohn", "ehefrau", "ehemann",
            "besuch", "kontakt", "freund", "gruppe", "beschäftigung", "tagesstruktur", "stimmung", "einsam", "aktivität"),
        "Themenfeld 6: Haushaltsführung / Wohnen und Häuslichkeit" to listOf("wohnung", "haushalt", "einkauf", "hilfsmittel",
            "pflegebett", "umbau", "hausnotruf", "reinigung", "wäsche", "zimmer"),
    )

    /** Themenfeld (0–5) eines Satzes, -1 = keins. */
    fun sisField(text: String): Int {
        val t = text.lowercase()
        return SIS.indexOfFirst { (_, words) -> words.any { it in t } }
    }

    /** Regelbasierte Gliederung aus dem Protokoll (ohne Sprachmodell), je Dokumentart. */
    fun fallbackSections(m: Meeting, kind: String): List<Section> {
        val s = m.summary
        val openTasks = m.tasks.filter { !it.done }
        val tasks = openTasks.joinToString("\n") { taskLine(it) }
        val list = mutableListOf<Section>()
        fun add(title: String, text: String) { if (text.isNotBlank()) list += Section(title, text.trim()) }
        when (kind) {
            "pflegebericht" -> {
                add("Situation", s.overview)
                val byField = sortedMapOf<Int, MutableList<String>>()
                for (t in s.topics) for (p in t.points.map { it.trim() }.filter { it.isNotEmpty() }) {
                    val item = if (t.title.isBlank() || t.title.trim().equals("Allgemein", true)) p else "${t.title.trim()}: $p"
                    byField.getOrPut(sisField(item)) { mutableListOf() } += item
                }
                for ((f, items) in byField) if (f >= 0) add(SIS[f].first, bullets(items))
                byField[-1]?.let { add("Weitere Beobachtungen", bullets(it)) }
                add("Vereinbarte Maßnahmen", (bullets(s.decisions) + "\n" + tasks).trim())
                add("Offene Punkte", bullets(s.openPoints))
            }
            "uebergabe_bericht" -> {
                for (t in s.topics) add(t.title.trim().ifEmpty { "Allgemein" }, bullets(t.points))
                add("Für den nächsten Dienst", (tasks + "\n" + bullets(s.openPoints)).trim())
            }
            "aktenvermerk" -> {
                add("Anlass", s.overview.ifBlank { m.title })
                add("Verlauf", topicLines(m))
                add("Vereinbarungen", bullets(s.decisions))
                add("Offene Punkte", bullets(s.openPoints))
                add("Nächste Schritte", tasks)
            }
            "arztbrief" -> {
                add("Anlass", s.overview)
                add("Befunde und Verlauf", topicLines(m))
                add("Vereinbartes Vorgehen", bullets(s.decisions))
                add("Weiteres Vorgehen", tasks)
                add("Offene Fragen", bullets(s.openPoints))
            }
            "hilfeplan" -> {
                add("Anlass der Fortschreibung", s.overview)
                add("Verlauf und aktueller Stand", topicLines(m))
                add("Vereinbarte Ziele und Maßnahmen", bullets(s.decisions))
                add("Zuständigkeiten und Fristen", tasks)
                add("Offene Punkte", bullets(s.openPoints))
            }
            else -> {
                add("Zusammenfassung", s.overview)
                for (t in s.topics) add(t.title.trim().ifEmpty { "Thema" }, bullets(t.points))
                add("Beschlüsse", s.decisions.map { it.trim() }.filter { it.isNotEmpty() }
                    .mapIndexed { i, d -> "${i + 1}. $d" }.joinToString("\n"))
                add("Offene Punkte", bullets(s.openPoints))
                add("Aufgaben", tasks)
            }
        }
        return list
    }

    // ------------------------------------------------------------------ Text und Felder

    private fun zoned(ms: Long, zone: ZoneId) = ZonedDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).withNano(0)

    fun dateText(ms: Long, zone: ZoneId): String = zoned(ms, zone).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
    fun timeText(ms: Long, zone: ZoneId): String = zoned(ms, zone).format(DateTimeFormatter.ofPattern("HH:mm"))
    fun isoDateTime(ms: Long, zone: ZoneId): String = zoned(ms, zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    /** Abschnitte als reiner Text (Überschrift, darunter der Text; Leerzeile dazwischen). */
    fun plainText(doc: Doc): String = doc.sections.joinToString("\n\n") { "${it.title}\n${it.text}" }

    /** Felder zum einzelnen Kopieren: Kopfdaten, je Abschnitt ein Feld, zuletzt der Gesamttext. */
    fun fields(doc: Doc, zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, String>> {
        val out = mutableListOf("Dokumentart" to doc.kind.label, "Datum" to dateText(doc.createdAt, zone),
            "Uhrzeit" to timeText(doc.createdAt, zone), "Betreff" to doc.title)
        if (doc.participants.isNotEmpty()) out += "Teilnehmende" to doc.participants.joinToString(", ")
        if (doc.author.isNotEmpty()) out += "Verfasst von" to doc.author
        doc.sections.forEach { out += it.title to it.text }
        out += "Gesamttext" to plainText(doc)
        return out
    }

    // ------------------------------------------------------------------ GDT

    /** Typografische Zeichen, die Praxissoftware im 8-Bit-Zeichensatz nicht kennt, durch einfache ersetzen. */
    fun normalize(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            sb.append(
                when (cp) {
                    0x201E, 0x201C, 0x201D, 0x00AB, 0x00BB -> "\""
                    0x201A, 0x2018, 0x2019, 0x2039, 0x203A -> "'"
                    0x2013, 0x2014, 0x2212 -> "-"
                    0x2026 -> "..."
                    0x2022, 0x00B7 -> "-"
                    0x00A0, 0x2009, 0x202F, 0x2007 -> " "
                    0x20AC -> "EUR"
                    0x09 -> " "
                    else -> String(Character.toChars(cp))
                }
            )
        }
        return sb.toString()
    }

    fun charset(code: Int): Charset = if (code == 2) runCatching { Charset.forName("IBM437") }
        .getOrElse { Charsets.ISO_8859_1 } else Charsets.ISO_8859_1

    /** Nur Zeichen des Zeichensatzes; alles andere wird „?“ (ein Zeichen = ein Byte). */
    private fun encodable(s: String, code: Int): String {
        val enc = charset(code).newEncoder()
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val ch = String(Character.toChars(cp))
            sb.append(if (ch.length == 1 && cp >= 0x20 && enc.canEncode(ch[0])) ch else "?")
        }
        return sb.toString()
    }

    /** Zeilen höchstens [width] Zeichen, an Leerzeichen umbrochen (lange Wörter hart). */
    fun wrap(text: String, width: Int = 60): List<String> {
        val out = mutableListOf<String>()
        for (para in text.split("\n")) {
            val words = para.trim().split(Regex(" +")).filter { it.isNotEmpty() }
            var cur = ""
            for (w0 in words) {
                var w = w0
                while (w.length > width) {
                    if (cur.isNotEmpty()) { out += cur; cur = "" }
                    out += w.take(width)
                    w = w.drop(width)
                }
                cur = when {
                    cur.isEmpty() -> w
                    cur.length + 1 + w.length <= width -> "$cur $w"
                    else -> { out += cur; w }
                }
            }
            if (cur.isNotEmpty()) out += cur
        }
        return out
    }

    private val ID_CHARS = Regex("[^A-Za-z0-9_]")

    fun gdtId(s: String, fallback: String): String = ID_CHARS.replace(s, "").take(8).ifEmpty { fallback }.uppercase()

    /** Dateiname nach GDT-Konvention: Kürzel Empfänger + Kürzel Sender (je 4 Zeichen), Endung .gdt. */
    fun gdtFileName(o: GdtOptions): String = gdtId(o.receiver, "PRAX").take(4) + gdtId(o.sender, "PROTOKI").take(4) + ".gdt"

    private fun birthDigits(s: String): String {
        val m = Regex("(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})").find(s.trim()) ?: return ""
        return m.groupValues[1].padStart(2, '0') + m.groupValues[2].padStart(2, '0') + m.groupValues[3]
    }

    /**
     * GDT-Satz 6310 („Daten einer Untersuchung übermitteln“): jede Zeile = Länge (3 Ziffern, in Bytes inkl. CR LF)
     * + Feldkennung (4) + Inhalt. 8100 = Satzlänge in Bytes. Text als Befund (6220) in Zeilen zu 60 Zeichen,
     * Dokumentart und Titel als Kommentar (6227), optional ein Verweis auf die PDF/A-Datei (6303–6305).
     */
    fun gdtLines(doc: Doc, p: Patient, o: GdtOptions, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val fields = mutableListOf<Pair<String, String>>()
        fun f(id: String, v: String) { fields += id to encodable(normalize(v), o.charset) }
        f("8000", "6310")
        f("8100", "00000")
        f("8315", gdtId(o.receiver, "PRAX"))
        f("8316", gdtId(o.sender, "PROTOKI"))
        f("9206", if (o.charset == 2) "2" else "3")
        f("9218", o.version)
        if (p.id.isNotBlank()) f("3000", p.id.trim())
        if (p.lastName.isNotBlank()) f("3101", p.lastName.trim())
        if (p.firstName.isNotBlank()) f("3102", p.firstName.trim())
        birthDigits(p.birthDate).takeIf { it.isNotEmpty() }?.let { f("3103", it) }
        val z = zoned(doc.createdAt, zone)
        f("6200", z.format(DateTimeFormatter.ofPattern("ddMMyyyy")))
        f("6201", z.format(DateTimeFormatter.ofPattern("HHmmss")))
        f("8402", "ALLG00")
        wrap("${doc.kind.label}: ${doc.title}" + if (doc.fromVersion) "" else " (aus dem Protokoll)").forEach { f("6227", it) }
        for (s in doc.sections) {
            wrap(s.title + ":").forEach { f("6220", it) }
            wrap(s.text).forEach { f("6220", it) }
        }
        f("6227", "Entwurf aus Protokoll KI - vor Freigabe bitte prüfen")
        if (o.pdfPath.isNotBlank()) {
            f("6303", "PDF")
            f("6304", "${doc.kind.label} ${dateText(doc.createdAt, zone)}")
            f("6305", o.pdfPath.trim())
        }
        fun line(id: String, v: String) = (3 + 4 + v.length + 2).toString().padStart(3, '0') + id + v
        val total = fields.sumOf { (id, v) -> line(id, v).length + 2 }
        return fields.map { (id, v) -> line(id, if (id == "8100") total.toString().padStart(5, '0') else v) }
    }

    fun gdtBytes(doc: Doc, p: Patient, o: GdtOptions, zone: ZoneId = ZoneId.systemDefault()): ByteArray =
        gdtLines(doc, p, o, zone).joinToString("") { it + "\r\n" }.toByteArray(charset(o.charset))

    // ------------------------------------------------------------------ FHIR

    private fun xhtml(text: String): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val sb = StringBuilder("<div xmlns=\"http://www.w3.org/1999/xhtml\">")
        var inList = false
        for (raw in text.split("\n")) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("- ")) {
                if (!inList) { sb.append("<ul>"); inList = true }
                sb.append("<li>").append(esc(line.removePrefix("- ").trim())).append("</li>")
            } else {
                if (inList) { sb.append("</ul>"); inList = false }
                sb.append("<p>").append(esc(line)).append("</p>")
            }
        }
        if (inList) sb.append("</ul>")
        return sb.append("</div>").toString()
    }

    private fun isoBirth(s: String): String = birthDigits(s).let { if (it.isEmpty()) "" else "${it.substring(4)}-${it.substring(2, 4)}-${it.substring(0, 2)}" }

    /**
     * FHIR R4 Bundle vom Typ „document“: Composition (Status „preliminary“ = Entwurf, Art per LOINC, Abschnitte mit
     * Text) und, falls angegeben, Patient. [ids]: Bundle, Composition, Patient (UUIDs).
     */
    fun fhir(doc: Doc, p: Patient, ids: List<String>, zone: ZoneId = ZoneId.systemDefault()): JSONObject {
        val (bundleId, compId, patId) = ids
        val when_ = isoDateTime(doc.createdAt, zone)
        val comp = JSONObject()
            .put("resourceType", "Composition")
            .put("id", compId)
            .put("status", "preliminary")
            .put("type", JSONObject()
                .put("coding", JSONArray().put(JSONObject().put("system", "http://loinc.org").put("code", doc.kind.loinc)
                    .put("display", doc.kind.loincDisplay)))
                .put("text", doc.kind.label))
            .put("date", when_)
            .put("author", JSONArray().put(JSONObject().put("display",
                doc.author.ifEmpty { doc.organization.ifEmpty { "Protokoll KI" } })))
            .put("title", "${doc.kind.label}: ${doc.title}")
            .put("section", JSONArray().also { a ->
                doc.sections.forEach { s ->
                    a.put(JSONObject().put("title", s.title)
                        .put("text", JSONObject().put("status", "generated").put("div", xhtml(s.text))))
                }
            })
        if (doc.organization.isNotEmpty()) comp.put("custodian", JSONObject().put("display", doc.organization))
        val entries = JSONArray()
        entries.put(JSONObject().put("fullUrl", "urn:uuid:$compId").put("resource", comp))
        if (!p.isEmpty) {
            comp.put("subject", JSONObject().put("reference", "urn:uuid:$patId"))
            val pat = JSONObject().put("resourceType", "Patient").put("id", patId)
            if (p.id.isNotBlank()) pat.put("identifier", JSONArray().put(JSONObject().put("value", p.id.trim())))
            if (p.lastName.isNotBlank() || p.firstName.isNotBlank()) {
                val n = JSONObject()
                if (p.lastName.isNotBlank()) n.put("family", p.lastName.trim())
                if (p.firstName.isNotBlank()) n.put("given", JSONArray().put(p.firstName.trim()))
                pat.put("name", JSONArray().put(n))
            }
            isoBirth(p.birthDate).takeIf { it.isNotEmpty() }?.let { pat.put("birthDate", it) }
            entries.put(JSONObject().put("fullUrl", "urn:uuid:$patId").put("resource", pat))
        }
        return JSONObject()
            .put("resourceType", "Bundle")
            .put("id", bundleId)
            .put("identifier", JSONObject().put("system", "urn:ietf:rfc:3986").put("value", "urn:uuid:$bundleId"))
            .put("type", "document")
            .put("timestamp", when_)
            .put("entry", entries)
    }

    // ------------------------------------------------------------------ CSV und JSON

    val CSV_HEADER = listOf("Datum", "Uhrzeit", "Patient/Klient", "Dokumentart", "Betreff", "Verfasst von", "Abschnitt", "Text")

    private fun personText(p: Patient): String =
        listOf(p.id.trim(), listOf(p.lastName.trim(), p.firstName.trim()).filter { it.isNotEmpty() }.joinToString(", "))
            .filter { it.isNotEmpty() }.joinToString(" ")

    /** Eine Zeile je Abschnitt (Semikolon, UTF-8 mit BOM, CRLF). */
    fun csv(doc: Doc, p: Patient, zone: ZoneId = ZoneId.systemDefault()): String =
        Csv.table(listOf(CSV_HEADER) + doc.sections.map { s ->
            listOf(dateText(doc.createdAt, zone), timeText(doc.createdAt, zone), personText(p), doc.kind.label, doc.title,
                doc.author, s.title, s.text)
        })

    fun json(doc: Doc, p: Patient, zone: ZoneId = ZoneId.systemDefault()): JSONObject = JSONObject()
        .put("dokumentart", doc.kind.label)
        .put("art", doc.kind.key)
        .put("loinc", doc.kind.loinc)
        .put("betreff", doc.title)
        .put("zeitpunkt", isoDateTime(doc.createdAt, zone))
        .put("verfasst_von", doc.author)
        .put("einrichtung", doc.organization)
        .put("teilnehmende", JSONArray(doc.participants))
        .put("patient", if (p.isEmpty) JSONObject.NULL else JSONObject().put("id", p.id.trim()).put("name", p.lastName.trim())
            .put("vorname", p.firstName.trim()).put("geburtsdatum", isoBirth(p.birthDate)))
        .put("abschnitte", JSONArray().also { a -> doc.sections.forEach { a.put(JSONObject().put("titel", it.title).put("text", it.text)) } })
        .put("text", plainText(doc))
        .put("entwurf", true)
        .put("ausformuliert", doc.fromVersion)
        .put("quelle", "Protokoll KI")

    /** Dateiname ohne Endung: „Titel (Pflegebericht)“. */
    fun fileBase(doc: Doc): String = sanitizeFileName("${sanitizeFileName(doc.title)} (${doc.kind.label.substringBefore(" /").substringBefore("-/")})")
}
