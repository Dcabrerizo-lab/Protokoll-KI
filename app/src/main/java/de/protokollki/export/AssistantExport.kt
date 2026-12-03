package de.protokollki.export

import android.content.Context
import de.protokollki.assistent.BriefTask
import de.protokollki.assistent.Briefing
import de.protokollki.assistent.WeeklyReview
import de.protokollki.data.DecisionRegister
import de.protokollki.engine.Lang
import de.protokollki.i18n.Texts
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Wochenübersicht und Vorbereitung als PDF (wie pc/pkpc/assistent.py: weekly_blocks / briefing_blocks). */
object AssistantExport {
    private val DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    private fun d(x: LocalDate) = x.format(DMY)

    private fun taskRows(list: List<BriefTask>, lang: Lang): List<List<String>> = list.map { t ->
        listOf(t.text, Texts.openValue(t.owner, lang), t.dueDate?.let { d(it) } ?: Texts.openValue(t.due, lang),
            t.meetingTitle + " (" + d(t.meetingDate) + ")")
    }

    private fun taskHeader(lang: Lang) = listOf(Texts.t(lang, "Aufgabe"), Texts.t(lang, "Verantwortlich"), Texts.t(lang, "Frist"),
        Texts.t(lang, "Besprechung"))

    private val TASK_WEIGHTS = listOf(0.42f, 0.18f, 0.14f, 0.26f)

    internal fun weeklyBlocks(r: WeeklyReview, organization: String, lang: Lang = Lang.DE,
                              zone: ZoneId = ZoneId.systemDefault(), label: (de.protokollki.data.Meeting) -> String = { it.template.label }): List<Block> = buildList {
        add(Block.Title(Texts.t(lang, "Wochenübersicht"), Texts.f(lang, "KW {0}: {1} bis {2}", r.week, d(r.from), d(r.to))))
        if (organization.isNotBlank()) add(Block.Meta(Texts.t(lang, "Einrichtung"), organization.trim()))
        add(Block.Meta(Texts.t(lang, "Besprechungen"), r.meetings.size.toString()))
        add(Block.Meta(Texts.t(lang, "Aufgaben"), Texts.f(lang, "{0} neu, {1} erledigt, {2} überfällig",
            r.newTasks.size, r.doneTasks.size, r.overdueTasks.size)))
        add(Block.Meta(Texts.t(lang, "Beschlüsse"), r.decisions.size.toString()))
        add(Block.Divider)
        add(Block.Heading(Texts.t(lang, "Besprechungen")))
        if (r.meetings.isEmpty()) add(Block.Paragraph(Texts.t(lang, "Keine")))
        else add(Block.Table(
            listOf(Texts.t(lang, "Datum"), Texts.t(lang, "Besprechung"), Texts.t(lang, "Vorlage"), Texts.t(lang, "Aufgaben")),
            r.meetings.map { m ->
                listOf(d(DecisionRegister.localDate(m.createdAt, zone)), m.title, label(m),
                    "${m.tasks.count { !it.done }} / ${m.tasks.size}")
            },
            listOf(0.14f, 0.46f, 0.25f, 0.15f),
        ))
        fun tasks(head: String, list: List<BriefTask>) {
            if (list.isEmpty()) return
            add(Block.Heading(head))
            add(Block.Table(taskHeader(lang), taskRows(list, lang), TASK_WEIGHTS, tasks = true))
        }
        tasks(Texts.t(lang, "Neue Aufgaben"), r.newTasks)
        tasks(Texts.t(lang, "Erledigte Aufgaben"), r.doneTasks)
        tasks(Texts.t(lang, "Überfällige Aufgaben"), r.overdueTasks)
        tasks(Texts.t(lang, "In den nächsten 7 Tagen fällig"), r.dueNextWeek)
        if (r.decisions.isNotEmpty() || r.overdueDecisions.isNotEmpty()) {
            add(Block.Heading(Texts.t(lang, "Beschlüsse")))
            val rows = DecisionRegister.rows((r.decisions + r.overdueDecisions).distinctBy { it.meetingId + it.key })
            add(Block.Table(
                listOf(Texts.t(lang, "Datum"), Texts.t(lang, "Beschluss"), Texts.t(lang, "Frist"), Texts.t(lang, "Status")),
                rows.map { listOf(it[0], it[4], it[7], it[8]) },
                listOf(0.14f, 0.56f, 0.14f, 0.16f),
            ))
        }
    }

    internal fun briefingBlocks(b: Briefing, organization: String, lang: Lang = Lang.DE, zone: ZoneId = ZoneId.systemDefault()): List<Block> = buildList {
        add(Block.Title(Texts.t(lang, "Für die nächste Sitzung"), b.title.ifBlank { Texts.t(lang, "Vorbereitung") }))
        if (organization.isNotBlank()) add(Block.Meta(Texts.t(lang, "Einrichtung"), organization.trim()))
        b.eventBegin?.let {
            add(Block.Meta(Texts.t(lang, "Termin"), java.time.Instant.ofEpochMilli(it).atZone(zone)
                .format(DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm"))))
        }
        b.last?.let { add(Block.Meta(Texts.t(lang, "Letztes Protokoll"), it.title + " (" + d(DecisionRegister.localDate(it.createdAt, zone)) + ")")) }
        add(Block.Divider)
        if (b.agenda.isNotEmpty()) {
            add(Block.Heading(Texts.t(lang, "Vorschlag Tagesordnung")))
            b.agenda.forEachIndexed { i, s -> add(Block.Numbered(i + 1, s)) }
        }
        if (b.openPoints.isNotEmpty()) {
            add(Block.Heading(Texts.t(lang, "Offene Punkte aus dem letzten Protokoll")))
            b.openPoints.forEach { add(Block.Bullet(it)) }
        }
        val all = b.tasks + b.otherDue
        if (all.isNotEmpty()) {
            add(Block.Heading(Texts.t(lang, "Offene Aufgaben")))
            add(Block.Table(taskHeader(lang), taskRows(all, lang), TASK_WEIGHTS, tasks = true))
        }
        if (b.decisions.isNotEmpty()) {
            add(Block.Heading(Texts.t(lang, "Offene Beschlüsse")))
            add(Block.Table(
                listOf(Texts.t(lang, "Datum"), Texts.t(lang, "Beschluss"), Texts.t(lang, "Frist")),
                b.decisions.map { listOf(it.date, it.text, DecisionRegister.displayDate(it.due) + if (it.overdue) " (" + Texts.t(lang, "überfällig") + ")" else "") },
                listOf(0.16f, 0.62f, 0.22f),
            ))
        }
        if (b.deadlines.isNotEmpty()) {
            add(Block.Heading(Texts.t(lang, "Fristen")))
            b.deadlines.forEach { add(Block.Bullet(d(it.date) + ": " + it.text + if (it.overdue) " (" + Texts.t(lang, "überfällig") + ")" else "")) }
        }
    }

    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(60)

    /** Wochenübersicht als PDF in cacheDir/exports/ (zum Teilen über [Exporter.shareFile]). */
    fun writeWeekly(context: Context, r: WeeklyReview, organization: String, lang: Lang,
                    label: (de.protokollki.data.Meeting) -> String): File {
        val title = Texts.t(lang, "Wochenübersicht")
        val file = File(Exporter.exportDir(context), safe("$title KW ${r.week} ${r.from.year}") + ".pdf")
        ProtocolPdf.write(weeklyBlocks(r, organization, lang, label = label), title, file, Texts.t(lang, "Seite {0} von {1}"))
        return file
    }

    fun writeBriefing(context: Context, b: Briefing, organization: String, lang: Lang): File {
        val title = Texts.t(lang, "Für die nächste Sitzung")
        val file = File(Exporter.exportDir(context), safe(title + " " + b.title).ifBlank { "Vorbereitung" } + ".pdf")
        ProtocolPdf.write(briefingBlocks(b, organization, lang), title, file, Texts.t(lang, "Seite {0} von {1}"))
        return file
    }
}
