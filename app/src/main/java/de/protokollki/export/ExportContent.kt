package de.protokollki.export

import de.protokollki.data.ApprovalStatus
import de.protokollki.data.Freigabe
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingNote
import de.protokollki.engine.MeetingContext
import de.protokollki.data.MeetingVersion
import de.protokollki.data.ProtocolMode
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateChoice
import de.protokollki.engine.Lang
import de.protokollki.i18n.Texts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * Formatunabhängiger Inhalt des Protokolls + Text-/Markdown-Ausgabe.
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 */

internal const val FOOTER_NOTE = "Erstellt mit Protokoll KI (KI-gestützt, vor Weitergabe bitte prüfen)."

internal sealed class Block {
    /** Kopf: Protokollart (z. B. „Ergebnisprotokoll“) + Titel der Besprechung. */
    data class Title(val kind: String, val title: String) : Block()
    data class Meta(val label: String, val value: String) : Block()
    object Divider : Block()
    data class Heading(val text: String) : Block()
    data class SubHeading(val text: String) : Block()
    data class Paragraph(val text: String) : Block()
    data class Bullet(val text: String) : Block()
    data class Numbered(val number: Int, val text: String) : Block()
    data class Table(
        val header: List<String>,
        val rows: List<List<String>>,
        /** relative Spaltenbreiten, Summe 1 */
        val weights: List<Float>,
        /** Aufgaben-Tabelle (Text-Export als Liste) */
        val tasks: Boolean = false,
    ) : Block()
    data class Utterance(val speaker: String, val time: String, val text: String, val marked: Boolean = false) : Block()
    /** Notiz der Protokollführung („Notiz (03:15): …“). */
    data class Remark(val label: String, val text: String) : Block()
    /**
     * Foto zu einer Stelle: [file] = absoluter Pfad (null: Bild nicht verfügbar oder im anonymisierten Export
     * weggelassen), [caption] = Beschriftung, [ocr] = erkannter Text (gekürzt).
     */
    data class Image(val file: String?, val caption: String, val ocr: String = "") : Block()
    data class Note(val text: String) : Block()
    /** Unterschriftsfeld formaler Protokolle: je Rolle eine Linie mit „Ort, Datum“ und der Rolle darunter. */
    data class Signatures(
        val lines: List<SignatureLine>,
        val placeDate: String = SIGNATURE_PLACE_DATE,
        val signedMark: String = SIGNED_MARK,
    ) : Block()
    /** Freigabevermerk ([lines]) und Text für die Fußzeile von PDF/Word ([footer]). */
    data class Approval(val lines: List<String>, val footer: String) : Block()
}

/** Eine Unterschriftszeile: Rolle (z. B. „Sitzungsleitung“) und, falls bekannt, der Name. */
internal data class SignatureLine(
    val role: String,
    val name: String = "",
    /** Unterschrift auf dem Bildschirm (Base64-PNG), leer = Linie zum Unterschreiben. */
    val image: String = "",
    /** „Berlin, 03.12.2026“ – Ort und Datum der Unterschrift (statt „Ort, Datum“). */
    val signed: String = "",
) {
    /** „Sitzungsleitung (Anna Schmidt)“ bzw. nur die Rolle. */
    val label: String get() = if (name.isBlank()) role else "$role (${name.trim()})"
}

internal const val SIGNATURE_LINE = "______________________________"
internal const val SIGNATURE_PLACE_DATE = "Ort, Datum"
internal const val MINUTE_TAKER_ROLE = "Protokollführung"
/** Text-/Markdown-Ausgabe: an Stelle der Linie, wenn auf dem Bildschirm unterschrieben wurde. */
internal const val SIGNED_MARK = "[unterschrieben]"

/**
 * Bezeichnung der Leitung in formalen Protokollen ([Meeting.chair]): die erste Unterschriftsrolle
 * der Vorlage, die nicht die Protokollführung ist („Sitzungsleitung“, „Leitung“ …).
 */
fun chairRole(t: ProtocolTemplate): String =
    t.signatures.firstOrNull { it != MINUTE_TAKER_ROLE } ?: "Leitung"

/** Wie [chairRole] für eingebaute oder eigene Vorlagen. */
fun chairRole(c: TemplateChoice): String =
    c.signatures.firstOrNull { it != MINUTE_TAKER_ROLE } ?: "Leitung"

/** Formale Vorlagen erhalten Kopfblock und Unterschriftsfeld; „Allgemein“ bleibt wie bisher. */
val ProtocolTemplate.isFormal: Boolean get() = this != ProtocolTemplate.ALLGEMEIN

internal val TASK_HEADER = listOf("Nr.", "Aufgabe", "Verantwortlich", "Frist", "Erledigt")
internal val TASK_WEIGHTS = listOf(0.07f, 0.45f, 0.2f, 0.16f, 0.12f)

internal const val AGENDA_HEADING = "Tagesordnung"
internal const val NOTES_HEADING = "Notizen und Fotos"
internal const val MARK_SIGN = "★"
/** Vermerk, wenn bei der Aufnahme auf die Aufnahme hingewiesen wurde (wie pc/pkpc/export.py); eine erfasste
 *  Einwilligung (Meeting.consent, [consentNote]) ersetzt ihn, damit nichts doppelt im Protokoll steht. */
const val CONSENT_SENTENCE = "Alle Anwesenden wurden über die Aufnahme informiert."
/** Meeting-Bot des Hausservers (M3): Teilnehmende per Chat-Hinweis informiert bzw. Hinweis fehlt (wie pkpc/export.py). */
const val BOT_NOTICE_SENT_SENTENCE = "Die Teilnehmenden wurden per Hinweis im Chat der Online-Besprechung über die Mitschrift informiert."
const val BOT_NOTICE_MISSING_SENTENCE =
    "Der Hinweis auf die Mitschrift konnte im Chat der Online-Besprechung nicht gesendet werden. Die Teilnehmenden wurden dadurch nicht automatisch informiert."
internal const val FOLLOWUP_HEADING = "Stand offener Aufgaben aus früheren Besprechungen"
internal val FOLLOWUP_HEADER = listOf("Aufgabe", "Verantwortlich", "Stand")
internal val FOLLOWUP_WEIGHTS = listOf(0.58f, 0.24f, 0.18f)

/** Teilnehmende in Reihenfolge des ersten Redebeitrags; ohne Transkript die Sprecherliste. */
internal fun participants(m: Meeting): List<String> {
    val fromSegments = m.segments.map { it.speakerId }.distinct().map { m.speakerName(it) }
    val names = fromSegments.ifEmpty { m.speakers.map { it.name } }
    return names.filter { it.isNotBlank() }.distinct()
}

/** Gebietsschema für Datumsangaben im Export (Englisch britisch, Arabisch mit lateinischen Ziffern). */
internal fun exportLocale(lang: Lang): Locale = when (lang) {
    Lang.DE -> Locale.GERMANY
    Lang.EN -> Locale.UK
    Lang.AR -> Locale.forLanguageTag("ar-u-nu-latn")
    else -> lang.locale
}

internal fun formatDate(epochMs: Long, tz: TimeZone = TimeZone.getDefault(), lang: Lang = Lang.DE): String {
    if (lang != Lang.DE) {
        val f = SimpleDateFormat("d MMM yyyy, HH:mm", exportLocale(lang))
        f.timeZone = tz
        return f.format(Date(epochMs))
    }
    val f = SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.GERMANY)
    f.timeZone = tz
    return f.format(Date(epochMs)) + " Uhr"
}

/** Dauer lesbar: „45 Sek.“, „12 Min.“, „1 Std. 5 Min.“ (englisch „45 sec“, „12 min“, „1 h 5 min“). */
internal fun formatDuration(sec: Float, lang: Lang = Lang.DE): String {
    val total = if (sec.isNaN() || sec < 0f) 0 else Math.round(sec)
    val en = lang != Lang.DE   // andere Sprachen: internationale Kurzformen wie im Englischen
    if (total < 60) return if (en) "$total sec" else "$total Sek."
    val h = total / 3600
    val min = (total % 3600) / 60
    if (en) return if (h > 0) "$h h $min min" else "$min min"
    return if (h > 0) "$h Std. $min Min." else "$min Min."
}

/** Zeitstempel im Wortlaut: „mm:ss“, ab einer Stunde „h:mm:ss“. */
internal fun formatTimestamp(sec: Float): String {
    val total = if (sec.isNaN() || sec < 0f) 0 else sec.toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%02d:%02d", m, s)
}

/** Dateiname aus dem Titel (ohne Endung). */
internal fun sanitizeFileName(title: String): String {
    val cleaned = title
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('.', ' ', '_')
    // nicht mitten in einem Emoji (Ersatzzeichenpaar) abschneiden
    val end = if (cleaned.length > 80 && Character.isHighSurrogate(cleaned[79])) 79 else 80
    val cut = (if (cleaned.length > 80) cleaned.substring(0, end).trim() else cleaned).trimEnd('.', ' ')
    // Unter Windows reservierte Namen (CON, NUL, COM1 …) lassen sich dort nicht speichern
    val safe = if (cut.substringBefore('.').uppercase() in WINDOWS_RESERVED) cut + "_" else cut
    return safe.ifBlank { "Protokoll" }
}

private val WINDOWS_RESERVED = setOf("CON", "PRN", "AUX", "NUL") +
    (1..9).flatMap { listOf("COM$it", "LPT$it") }

internal fun taskRows(m: Meeting, lang: Lang = Lang.DE): List<List<String>> = m.tasks.mapIndexed { i, t ->
    listOf(
        "${i + 1}",
        t.text,
        Texts.openValue(t.owner.ifBlank { "offen" }, lang),
        Texts.openValue(t.due.ifBlank { "offen" }, lang),
        if (t.done) "✓" else "",
    )
}

internal fun followUpRows(m: Meeting, lang: Lang = Lang.DE): List<List<String>> =
    m.followUps.filter { it.text.isNotBlank() }.map { f ->
        listOf(
            f.text.trim(),
            Texts.openValue(f.owner.trim().ifBlank { "offen" }, lang),
            Texts.t(lang, if (f.done) "erledigt" else "offen"),
        )
    }

/** „01.01.1970“ (englisch „1 Jan 1970“) */
internal fun formatDay(epochMs: Long, tz: TimeZone = TimeZone.getDefault(), lang: Lang = Lang.DE): String {
    val f = if (lang != Lang.DE) SimpleDateFormat("d MMM yyyy", exportLocale(lang)) else SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY)
    f.timeZone = tz
    return f.format(Date(epochMs))
}

/** „14:00 – 15:02 Uhr“ (Beginn bis Ende der Aufnahme), ohne Dauer nur „14:00 Uhr“; englisch ohne „Uhr“. */
internal fun formatTimeRange(epochMs: Long, durationSec: Float, tz: TimeZone = TimeZone.getDefault(), lang: Lang = Lang.DE): String {
    val f = SimpleDateFormat("HH:mm", Locale.GERMANY)
    f.timeZone = tz
    val start = f.format(Date(epochMs))
    val unit = if (lang != Lang.DE) "" else " Uhr"
    val dur = if (durationSec.isNaN() || durationSec < 60f) 0L else Math.round(durationSec.toDouble()) * 1000L
    return if (dur <= 0L) "$start$unit" else "$start – ${f.format(Date(epochMs + dur))}$unit"
}

/** Kopf formaler Protokolle; leere Angaben entfallen. */
internal fun formalHeader(m: Meeting, organization: String, tz: TimeZone): List<Block.Meta> {
    val lang = m.lang
    val meta = mutableListOf<Block.Meta>()
    fun add(label: String, value: String) {
        if (value.isNotBlank()) meta += Block.Meta(Texts.t(lang, label), value.trim())
    }
    add("Einrichtung", organization)
    add("Datum", formatDay(m.createdAt, tz, lang))
    add("Uhrzeit", formatTimeRange(m.createdAt, m.durationSec, tz, lang))
    add("Ort", m.location)
    val t = m.templateChoice
    add(chairRole(t), m.chair)
    add(MINUTE_TAKER_ROLE, m.minuteTaker)
    if (t.showParticipants) add("Teilnehmende", participants(m).joinToString(", "))
    return meta
}

/** Notiz oder Foto als Block: Beschriftung mit Zeitpunkt in der Besprechungssprache. */
internal fun noteBlock(n: MeetingNote, lang: Lang, photoFile: (MeetingNote) -> String?): Block {
    val time = formatTimestamp(n.atSec)
    return if (n.isPhoto) {
        val label = Texts.f(lang, "Foto ({0})", time)
        Block.Image(photoFile(n), if (n.text.isBlank()) label else "$label: ${n.text.trim()}",
            MeetingContext.clip(n.ocr, 600))
    } else Block.Remark(Texts.f(lang, "Notiz ({0})", time), n.text.trim())
}

/** Unterschriftszeilen der Vorlage, Namen aus Leitung/Protokollführung vorbelegt; Rollen in der Besprechungssprache. */
internal fun signatureLines(m: Meeting, tz: TimeZone = TimeZone.getDefault()): List<SignatureLine> {
    val t = m.templateChoice
    val chair = chairRole(t)
    val roles = if (t.signatures.isEmpty() && m.approval.signatures.any { it.role == "Protokollführung" })
        Freigabe.roles(t.signatures) else t.signatures
    return roles.map { role ->
        val sig = m.approval.signatureFor(role)
        val name = sig?.name?.takeIf { it.isNotBlank() } ?: when (role) {
            MINUTE_TAKER_ROLE -> m.minuteTaker
            chair -> m.chair
            else -> ""
        }
        val signed = if (sig == null) "" else listOf(sig.place.trim(), formatDay(sig.at, tz, m.lang))
            .filter { it.isNotEmpty() }.joinToString(", ")
        SignatureLine(Texts.t(m.lang, role), name.trim(), sig?.image.orEmpty(), signed)
    } + otherSignatures(m, roles, tz)
}

/** Unterschriften ohne passende Rolle der Vorlage (z. B. am PC freigegeben): als „Unterschrift“ mit Namen. */
private fun otherSignatures(m: Meeting, roles: List<String>, tz: TimeZone): List<SignatureLine> {
    val a = m.approval
    val label = Texts.t(m.lang, "Unterschrift")
    val extra = a.signatures.filter { it.role !in roles }.map {
        SignatureLine(label, it.name.trim(), it.image, listOf(it.place.trim(), if (it.at > 0) formatDay(it.at, tz, m.lang) else "")
            .filter { x -> x.isNotEmpty() }.joinToString(", "))
    }
    val single = if (a.signature.isNotEmpty() && a.approved)
        listOf(SignatureLine(label, a.by.trim(), a.signature, if (a.at > 0) formatDay(a.at, tz, m.lang) else "")) else emptyList()
    return single + extra
}

/** Freigabevermerk und Fußzeile; null im Entwurf. */
internal fun approvalBlock(m: Meeting, tz: TimeZone = TimeZone.getDefault()): Block.Approval? {
    val a = m.approval
    val lang = m.lang
    // Nach der Freigabe geändert (z. B. Datei bearbeitet): kein gültiger Freigabevermerk
    if (a.status == ApprovalStatus.FREIGEGEBEN && a.contentHash != Freigabe.contentHash(m)) {
        return Block.Approval(listOf(Texts.t(lang, "Entwurf (geändert nach Freigabe)")), Texts.t(lang, "Entwurf (geändert nach Freigabe)"))
    }
    return when (a.status) {
        ApprovalStatus.FREIGEGEBEN -> {
            val by = a.by.ifBlank { a.signatures.firstOrNull()?.name.orEmpty() }
            val first = if (by.isBlank()) Texts.f(lang, "Freigegeben am {0}.", formatDate(a.at, tz, lang))
            else Texts.f(lang, "Freigegeben am {0} durch {1}.", formatDate(a.at, tz, lang), by)
            Block.Approval(
                listOf(first, Texts.f(lang, "Prüfsumme (SHA-256): {0}", a.contentHash),
                    Texts.t(lang, "Spätere Änderungen am Inhalt sind an einer anderen Prüfsumme erkennbar.")),
                Texts.f(lang, "Freigegeben {0} · SHA-256 {1}", formatDay(a.at, tz, lang), Freigabe.shortHash(a.contentHash)),
            )
        }
        ApprovalStatus.ZUR_FREIGABE -> Block.Approval(
            listOf(Texts.t(lang, "Entwurf – zur Freigabe vorgelegt, noch nicht freigegeben.")),
            Texts.t(lang, "Entwurf – nicht freigegeben"),
        )
        else -> null
    }
}

/**
 * Baut die Abschnitte des Protokolls. [organization] (Einrichtung aus den Einstellungen)
 * erscheint nur im Kopf formaler Vorlagen. [evidence]: Belege je Satz als Fußnoten („[1]“ hinter dem Satz,
 * „[?]“ = nicht im Transkript gefunden) und Abschnitt „Belege“ mit Zeitmarke, Sprecher und Zitat
 * (Einstellung „Belege im Export“, wie export_evidence am PC).
 */
internal fun buildBlocks(
    m: Meeting,
    tz: TimeZone = TimeZone.getDefault(),
    organization: String = "",
    /** Belege je Satz als Fußnoten (Einstellung „Belege im Export“); vor [photoFile], damit es letzter Parameter bleibt. */
    evidence: Boolean = false,
    /** Bilddatei einer Foto-Notiz (null: kein Bild, z. B. anonymisierter Export). */
    photoFile: (MeetingNote) -> String? = { null },
): List<Block> {
    if (!evidence || m.segments.isEmpty()) return buildPlainBlocks(m, tz, organization, photoFile)
    val (marked, notes) = evidenceNotes(m)
    val b = buildPlainBlocks(marked, tz, organization, photoFile).toMutableList()
    // Freigabevermerk aus dem unveränderten Inhalt (die Marken gehören nicht zur Prüfsumme)
    val approval = approvalBlock(m, tz)
    if (approval != null) for (i in b.indices) if (b[i] is Block.Approval) b[i] = approval
    if (notes.isNotEmpty()) {
        val at = b.indexOfLast { it is Block.Note }.let { if (it < 0) b.size else it }
        b.addAll(at, listOf<Block>(Block.Heading(Texts.t(m.lang, EVIDENCE_HEADING))) + notes.map { Block.Paragraph(it) })
    }
    return b
}

internal const val EVIDENCE_HEADING = "Belege"
internal const val EVIDENCE_MISSING = "[?] = nicht im Transkript gefunden"

/**
 * Kopie der Besprechung mit Fußnotenmarken hinter jedem Satz und die Fußnoten („[1] 00:12 Anna: „…““). Gleiche
 * Belegstelle = gleiche Nummer. Wie evidence_notes in pc/pkpc/export.py.
 */
internal fun evidenceNotes(m: Meeting): Pair<Meeting, List<String>> {
    val ev = de.protokollki.engine.Belege.resolve(m)
    val numbers = LinkedHashMap<Int, Int>()
    var missing = false
    fun mark(key: String, text: String): String {
        val refs = ev[key] ?: return text
        return de.protokollki.engine.Belege.footnoted(text, refs) { r ->
            when {
                r == null -> ""
                r.isEmpty() -> { missing = true; "[?]" }
                else -> "[" + numbers.getOrPut(r.first()) { numbers.size + 1 } + "]"
            }
        }
    }
    val s = m.summary
    val marked = m.copy(
        summary = s.copy(
            overview = mark("o", s.overview),
            topics = s.topics.mapIndexed { i, t -> t.copy(points = t.points.mapIndexed { j, p -> mark("t$i.$j", p) }) },
            decisions = s.decisions.mapIndexed { i, d -> mark("d$i", d) },
            openPoints = s.openPoints.mapIndexed { i, d -> mark("p$i", d) },
        ),
        tasks = m.tasks.mapIndexed { i, t -> t.copy(text = mark("a$i", t.text)) },
    )
    val en = m.lang == Lang.EN
    val notes = numbers.map { (ref, n) ->
        val seg = m.segments[ref]
        val quote = seg.text.trim().let { if (it.length > 140) it.take(139).trimEnd() + "…" else it }
        val q = if (en) "“$quote”" else "„$quote“"
        "[$n] ${formatTimestamp(seg.start)} ${m.speakerName(seg.speakerId)}: $q"
    } + if (missing) listOf(Texts.t(m.lang, EVIDENCE_MISSING)) else emptyList()
    return marked to notes
}

private fun buildPlainBlocks(
    m: Meeting,
    tz: TimeZone,
    organization: String,
    photoFile: (MeetingNote) -> String?,
): List<Block> {
    val b = mutableListOf<Block>()
    val template = m.templateChoice
    val formal = template.isFormal
    // Überschriften in der Besprechungssprache (Deutsch: Texte unverändert)
    val lang = m.lang
    fun t(de: String) = Texts.t(lang, de)
    if (formal) {
        b += Block.Title(t(template.documentTitle), m.title.ifBlank { t("Besprechung") })
        b += formalHeader(m, organization, tz)
    } else {
        b += Block.Title(t(m.mode.label), m.title.ifBlank { t("Besprechung") })
        b += Block.Meta(t("Datum"), formatDate(m.createdAt, tz, lang))
        b += Block.Meta(t("Dauer"), formatDuration(m.durationSec, lang))
        b += Block.Meta(t("Teilnehmende"), participants(m).joinToString(", ").ifBlank { "–" })
    }
    b += Block.Divider

    val agenda = m.agenda.map { it.trim() }.filter { it.isNotEmpty() }
    if (agenda.isNotEmpty()) {
        b += Block.Heading(t(AGENDA_HEADING))
        agenda.forEachIndexed { i, a -> b += Block.Numbered(i + 1, a) }
    }

    fun tasks() {
        b += Block.Heading(t("Aufgaben"))
        if (m.tasks.isEmpty()) b += Block.Paragraph(t("Keine Aufgaben erfasst."))
        else b += Block.Table(TASK_HEADER.map { t(it) }, taskRows(m, lang), TASK_WEIGHTS, tasks = true)
        val follow = followUpRows(m, lang)
        if (follow.isNotEmpty()) {
            b += Block.Heading(t(FOLLOWUP_HEADING))
            b += Block.Table(FOLLOWUP_HEADER.map { t(it) }, follow, FOLLOWUP_WEIGHTS)
        }
    }

    fun noteBlocks(list: List<MeetingNote>) = list.forEach { n -> b += noteBlock(n, lang, photoFile) }

    when (m.mode) {
        ProtocolMode.ERGEBNIS -> {
            val s = m.summary
            // Notizen und Fotos beim Thema mit den nächstgelegenen Belegen, sonst im eigenen Abschnitt
            val placed = MeetingContext.placeInTopics(s, m.segments, m.notes)
            b += Block.Heading(t("Zusammenfassung"))
            b += Block.Paragraph(s.overview.trim().ifBlank { t("Noch keine Zusammenfassung vorhanden.") })

            b += Block.Heading(t("Besprochene Themen"))
            if (s.topics.isEmpty()) b += Block.Paragraph(t("Keine"))
            s.topics.forEach { tp ->
                b += Block.SubHeading(tp.title.ifBlank { t("Thema") })
                tp.points.filter { it.isNotBlank() }.forEach { b += Block.Bullet(it.trim()) }
                noteBlocks(placed[s.topics.indexOf(tp)].orEmpty())
            }
            placed[-1]?.takeIf { it.isNotEmpty() }?.let {
                b += Block.Heading(t(NOTES_HEADING))
                noteBlocks(it)
            }

            b += Block.Heading(t("Beschlüsse"))
            val decisions = s.decisions.filter { it.isNotBlank() }
            if (decisions.isEmpty()) b += Block.Paragraph(t("Keine"))
            decisions.forEachIndexed { i, d -> b += Block.Numbered(i + 1, d.trim()) }

            b += Block.Heading(t("Offene Punkte"))
            val open = s.openPoints.filter { it.isNotBlank() }
            if (open.isEmpty()) b += Block.Paragraph(t("Keine"))
            open.forEach { b += Block.Bullet(it.trim()) }

            tasks()
            b += guestBlocks(m)
        }
        ProtocolMode.WORT -> {
            tasks()
            b += Block.Heading(t("Wortlaut"))
            if (m.segments.isEmpty()) b += Block.Paragraph(t("Kein Transkript vorhanden."))
            val marked = m.highlightedSegmentIndices()
            // Notizen und Fotos an ihrer Stelle im Wortlaut (vor dem ersten Beitrag, der danach beginnt)
            val pending = m.notes.sortedBy { it.atSec }.toMutableList()
            m.segments.forEachIndexed { i, seg ->
                if (seg.text.isBlank()) return@forEachIndexed
                while (pending.isNotEmpty() && pending.first().atSec < seg.start) noteBlocks(listOf(pending.removeAt(0)))
                b += Block.Utterance(m.speakerName(seg.speakerId), formatTimestamp(seg.start), seg.text.trim(), i in marked)
            }
            if (pending.isNotEmpty()) {
                if (m.segments.isEmpty()) b += Block.Heading(t(NOTES_HEADING))
                noteBlocks(pending)
            }
        }
    }
    if ((formal && template.signatures.isNotEmpty()) || m.approval.signatures.isNotEmpty() ||
        (m.approval.approved && m.approval.signature.isNotEmpty())) {
        b += Block.Signatures(signatureLines(m, tz), t(SIGNATURE_PLACE_DATE), t(SIGNED_MARK))
    }
    // Einwilligungsvermerk: erfasste Einwilligung, sonst der Hinweis-Vermerk aus dem Aufnahme-Dialog
    (consentNote(m, tz) ?: t(CONSENT_SENTENCE).takeIf { m.consentNoted })?.let { b += Block.Paragraph(it) }
    when (m.botNotice) {
        Meeting.BOT_NOTICE_SENT -> b += Block.Paragraph(t(BOT_NOTICE_SENT_SENTENCE))
        Meeting.BOT_NOTICE_MISSING -> b += Block.Paragraph(t(BOT_NOTICE_MISSING_SENTENCE))
    }
    approvalBlock(m, tz)?.let { b += it }
    b += Block.Note(t(FOOTER_NOTE))
    return b
}

/**
 * Einwilligungsvermerk am Ende des Protokolls (gleicher Wortlaut wie pc/pkpc/approval.py, consent_note):
 * „Einwilligung der Anwesenden eingeholt am 03.12.2026 14:05 (gesprochen, 0:00–0:12)“ bzw.
 * „… (abgehakt: Anna, Ben)“. null = keine Einwilligung erfasst.
 */
internal fun consentNote(m: Meeting, tz: TimeZone = TimeZone.getDefault()): String? {
    val c = m.consent ?: return null
    val at = if (c.at > 0) " am " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).also { it.timeZone = tz }.format(Date(c.at)) else ""
    val head = "Einwilligung der Anwesenden eingeholt$at"
    fun mmss(sec: Float): String {
        val t = if (sec.isNaN() || sec < 0f) 0 else sec.toInt()
        return "${t / 60}:${"%02d".format(t % 60)}"
    }
    if (c.method == de.protokollki.data.MeetingConsent.METHOD_SPOKEN) return "$head (gesprochen, ${mmss(c.audioStart)}–${mmss(c.audioEnd)})"
    val names = c.participants.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
    return if (names.isEmpty()) "$head (abgehakt)" else "$head (abgehakt: $names)"
}

// ------------------------------------------------------------------ Text / Markdown

internal fun renderPlainText(blocks: List<Block>): String {
    val sb = StringBuilder()
    for (bl in blocks) {
        when (bl) {
            is Block.Title -> {
                sb.append(bl.kind.uppercase(Locale.GERMANY)).append('\n')
                sb.append(bl.title).append('\n')
                sb.append("=".repeat(bl.title.length.coerceIn(10, 60))).append("\n\n")
            }
            is Block.Meta -> sb.append(bl.label).append(": ").append(bl.value).append('\n')
            Block.Divider -> sb.append('\n')
            is Block.Heading -> {
                trimBlankLines(sb)
                sb.append("\n\n").append(bl.text.uppercase(Locale.GERMANY)).append('\n')
                sb.append("-".repeat(bl.text.length)).append('\n')
            }
            is Block.SubHeading -> sb.append('\n').append(bl.text).append('\n')
            is Block.Paragraph -> sb.append(bl.text).append('\n')
            is Block.Bullet -> sb.append("• ").append(bl.text).append('\n')
            is Block.Numbered -> sb.append(bl.number).append(". ").append(bl.text).append('\n')
            is Block.Table -> if (bl.tasks || bl.header == TASK_HEADER) {
                bl.rows.forEach { r ->
                    // Aufgaben-Tabelle als gut lesbare Liste (Beschriftungen aus dem Tabellenkopf)
                    sb.append(r.getOrElse(0) { "" }).append(". ").append(r.getOrElse(1) { "" }).append('\n')
                    sb.append("   ").append(bl.header.getOrElse(2) { "Verantwortlich" }).append(": ").append(r.getOrElse(2) { "" })
                        .append(" · ").append(bl.header.getOrElse(3) { "Frist" }).append(": ").append(r.getOrElse(3) { "" })
                    if (r.getOrElse(4) { "" }.isNotBlank()) {
                        sb.append(" · ").append(bl.header.getOrElse(4) { "Erledigt" }.lowercase(Locale.GERMANY)).append(" ✓")
                    }
                    sb.append('\n')
                }
            } else {
                // Andere Tabellen: erste Spalte als Listenpunkt, Rest als „Kopf: Wert“
                bl.rows.forEach { r ->
                    sb.append("• ").append(r.getOrElse(0) { "" })
                    for (i in 1 until bl.header.size) {
                        val v = r.getOrElse(i) { "" }
                        if (v.isNotBlank()) sb.append(" · ").append(bl.header[i]).append(": ").append(v)
                    }
                    sb.append('\n')
                }
            }
            is Block.Utterance -> sb.append(if (bl.marked) "$MARK_SIGN " else "").append(bl.speaker).append(" [").append(bl.time).append("]: ")
                .append(bl.text).append("\n\n")
            is Block.Remark -> sb.append(bl.label).append(": ").append(bl.text).append('\n')
            is Block.Image -> {
                sb.append('[').append(bl.caption).append(']').append('\n')
                if (bl.ocr.isNotBlank()) sb.append("   ").append(bl.ocr).append('\n')
            }
            is Block.Note -> {
                trimBlankLines(sb)
                sb.append("\n\n---\n").append(bl.text).append('\n')
            }
            is Block.Signatures -> {
                trimBlankLines(sb)
                sb.append('\n')
                bl.lines.forEach { l ->
                    if (l.image.isNotEmpty()) sb.append("\n\n").append(bl.signedMark).append('\n')
                    else sb.append("\n\n\n").append(SIGNATURE_LINE).append('\n')
                    sb.append(l.signed.ifEmpty { bl.placeDate }).append('\n')
                    sb.append(l.label).append('\n')
                }
            }
            is Block.Approval -> {
                trimBlankLines(sb)
                sb.append("\n\n")
                bl.lines.forEach { sb.append(it).append('\n') }
            }
        }
    }
    return sb.toString().trimEnd() + "\n"
}

private fun trimBlankLines(sb: StringBuilder) {
    while (sb.isNotEmpty() && (sb[sb.length - 1] == '\n' || sb[sb.length - 1] == ' ')) {
        sb.setLength(sb.length - 1)
    }
}

/** Markdown-Sonderzeichen in Fließtext entschärfen (nur die kritischen). */
internal fun mdEscape(s: String): String {
    val sb = StringBuilder(s.length + 8)
    for (c in s) {
        when (c) {
            '\\', '*', '_', '`', '[', ']', '<', '>', '#', '|' -> sb.append('\\').append(c)
            '\n', '\r' -> sb.append(' ')
            else -> sb.append(c)
        }
    }
    return sb.toString()
}

internal const val MINDMAP_HEADING = "Mindmap"

/**
 * Markdown-Ausgabe. Ist [mindMap] gesetzt (Mermaid-`mindmap`, siehe
 * [de.protokollki.engine.MindMap.mermaidOrNull]), steht es als Abschnitt „Mindmap“ vor dem Fußhinweis.
 */
internal fun renderMarkdown(blocks: List<Block>, mindMap: String? = null): String {
    val sb = StringBuilder()
    var lastWasList = false
    fun endList() {
        if (lastWasList) sb.append('\n')
        lastWasList = false
    }
    for (bl in blocks) {
        when (bl) {
            is Block.Title -> {
                sb.append("# ").append(mdEscape(bl.kind)).append(": ").append(mdEscape(bl.title)).append("\n\n")
            }
            is Block.Meta -> {
                sb.append("**").append(mdEscape(bl.label)).append(":** ").append(mdEscape(bl.value)).append("  \n")
            }
            Block.Divider -> { endList(); sb.append("\n---\n\n") }
            is Block.Heading -> { endList(); sb.append("## ").append(mdEscape(bl.text)).append("\n\n") }
            is Block.SubHeading -> { endList(); sb.append("### ").append(mdEscape(bl.text)).append("\n\n") }
            is Block.Paragraph -> { endList(); sb.append(mdEscape(bl.text)).append("\n\n") }
            is Block.Bullet -> { sb.append("- ").append(mdEscape(bl.text)).append('\n'); lastWasList = true }
            is Block.Numbered -> {
                sb.append(bl.number).append(". ").append(mdEscape(bl.text)).append('\n'); lastWasList = true
            }
            is Block.Table -> {
                endList()
                sb.append("| ").append(bl.header.joinToString(" | ") { mdEscape(it) }).append(" |\n")
                sb.append("|").append(bl.header.joinToString("|") { "---" }).append("|\n")
                bl.rows.forEach { r ->
                    sb.append("| ").append(r.joinToString(" | ") { mdEscape(it) }).append(" |\n")
                }
                sb.append('\n')
            }
            is Block.Utterance -> {
                endList()
                if (bl.marked) sb.append(MARK_SIGN).append(' ')
                sb.append("**").append(mdEscape(bl.speaker)).append("** [").append(bl.time).append("]: ")
                    .append(mdEscape(bl.text)).append("\n\n")
            }
            is Block.Remark -> {
                endList()
                sb.append("> **").append(mdEscape(bl.label)).append(":** ").append(mdEscape(bl.text)).append("\n\n")
            }
            is Block.Image -> {
                endList()
                sb.append("> *").append(mdEscape(bl.caption)).append('*')
                if (bl.ocr.isNotBlank()) sb.append("  \n> ").append(mdEscape(bl.ocr))
                sb.append("\n\n")
            }
            is Block.Note -> {
                endList()
                if (!mindMap.isNullOrBlank()) {
                    sb.append("## ").append(MINDMAP_HEADING).append("\n\n```mermaid\n")
                        .append(mindMap.trimEnd()).append("\n```\n\n")
                }
                sb.append("---\n\n*").append(mdEscape(bl.text)).append("*\n")
            }
            is Block.Signatures -> {
                endList()
                // Eine Zeile nur aus Unterstrichen wäre in Markdown eine Trennlinie – daher maskiert
                bl.lines.forEach { l ->
                    if (l.image.isNotEmpty()) sb.append("\n*").append(mdEscape(bl.signedMark)).append("*  \n")
                    else sb.append("\n").append(mdEscape(SIGNATURE_LINE)).append("  \n")
                    sb.append(mdEscape(l.signed.ifEmpty { bl.placeDate })).append("  \n")
                    sb.append("**").append(mdEscape(l.role)).append("**")
                    if (l.name.isNotBlank()) sb.append(" (").append(mdEscape(l.name)).append(')')
                    sb.append("\n\n")
                }
            }
            is Block.Approval -> {
                endList()
                bl.lines.forEach { sb.append("*").append(mdEscape(it)).append("*  \n") }
                sb.append('\n')
            }
        }
    }
    return sb.toString()
}

// ------------------------------------------------------------------ weitere Fassungen

/** Kurzfassungen für Gäste ([de.protokollki.engine.GuestSummary]) als eigene Abschnitte: „Özet · Türkçe“, darunter der Text. */
internal fun guestBlocks(m: Meeting): List<Block> {
    val out = mutableListOf<Block>()
    for (v in m.versions.filter { it.kind == de.protokollki.engine.GuestSummary.KIND && it.text.isNotBlank() }.sortedBy { it.lang }) {
        out += Block.Heading(de.protokollki.engine.GuestSummary.heading(v.lang))
        for (raw in v.text.trim().split("\n")) {
            val line = raw.trim()
            if (line.isEmpty() || (line.startsWith("# ") && !line.startsWith("## "))) continue   // Titelzeile steht in der Überschrift
            val num = MD_NUM.find(line)
            out += when {
                line.startsWith("#") -> Block.SubHeading(line.trimStart('#').trim())
                line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> Block.Bullet(line.substring(2).trim())
                num != null -> Block.Numbered(num.groupValues[1].toInt(), num.groupValues[2].trim())
                else -> Block.Paragraph(line)
            }
        }
    }
    return out
}

/** Dateiname einer Fassung ohne Endung, z. B. „Teamsitzung (Englisch)“ (wie pc/pkpc/export.py). */
internal fun versionFileBase(m: Meeting, v: MeetingVersion): String =
    sanitizeFileName("${sanitizeFileName(m.title)} (${de.protokollki.engine.Versions.label(v)})")

private val MD_NUM = Regex("^([0-9]{1,3})[.)]\\s+(.*)$")

/**
 * Fassung als eigene Abschnitte (eigenes Dokument): Titel, Datum, Text (Überschriften „##“,
 * Listen „-“/„1.“), Hinweis. Übersetzungen tragen Art und Titel übersetzt in der ersten Zeile.
 */
internal fun versionBlocks(m: Meeting, v: MeetingVersion, tz: TimeZone = TimeZone.getDefault()): List<Block> {
    var lines = v.text.trim().split("\n")
    val first = lines.firstOrNull()?.trim().orEmpty()
    val kind: String
    val title: String
    if (first.startsWith("# ") && first.contains(": ")) {
        kind = first.substring(2).substringBefore(": ")
        title = first.substring(2).substringAfter(": ")
        lines = lines.drop(1)
    } else {
        kind = de.protokollki.engine.Versions.label(v)
        title = m.title.ifBlank { "Besprechung" }
    }
    val b = mutableListOf<Block>(Block.Title(kind, title),
        Block.Meta("Datum", SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).apply { timeZone = tz }.format(Date(m.createdAt))),
        Block.Divider)
    for (raw in lines) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val num = MD_NUM.find(line)
        b += when {
            line.startsWith("### ") -> Block.SubHeading(line.substring(4).trim())
            line.startsWith("## ") || line.startsWith("# ") -> Block.Heading(line.trimStart('#').trim())
            line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> Block.Bullet(line.substring(2).trim())
            num != null -> Block.Numbered(num.groupValues[1].toInt(), num.groupValues[2].trim())
            else -> Block.Paragraph(line)
        }
    }
    b += Block.Note(FOOTER_NOTE)
    return b
}
