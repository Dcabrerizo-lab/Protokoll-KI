package de.protokollki.screenshots

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic

/** Beispielbesprechungen für die Design-Screenshots (erfundene Inhalte). */
object SampleData {
    const val MAIN = "shot-main"
    const val BUSY = "shot-busy"

    private const val H = 3_600_000L
    private const val D = 24 * H

    fun clear() {
        MeetingRepository.meetings.value.map { it.id }.forEach { MeetingRepository.delete(it) }
    }

    fun fill() {
        clear()
        val now = System.currentTimeMillis()
        val speakers = listOf(Speaker(0, "Anna Berger"), Speaker(1, "Jonas Keller"), Speaker(2, "Miriam Yilmaz"))
        val segs = listOf(
            Segment(0, 0f, 14f, "Guten Morgen zusammen. Wir haben heute drei Punkte: Dienstplan im Januar, die neue Dokumentation und das Sommerfest."),
            Segment(1, 14f, 31f, "Zum Dienstplan: Im Januar fehlen uns noch zwei Spätdienste in der zweiten Woche. Ich kann den Dienstag übernehmen."),
            Segment(2, 31f, 47f, "Den Donnerstag nehme ich, wenn ich dafür am Freitag früher gehen kann."),
            Segment(0, 47f, 63f, "Das passt. Dann ist der Januar vollständig. Jonas, trägst du das bis Freitag ins System ein?"),
            Segment(1, 63f, 70f, "Ja, mache ich bis Freitag."),
            Segment(2, 70f, 92f, "Zur Dokumentation: Die neue Vorlage ist deutlich kürzer. Ich würde vorschlagen, dass wir sie ab dem ersten Januar verbindlich nutzen."),
            Segment(0, 92f, 104f, "Gibt es Einwände? … Dann beschließen wir das so."),
            Segment(1, 104f, 121f, "Beim Sommerfest brauchen wir noch jemanden, der die Getränke organisiert und mit dem Förderverein spricht."),
            Segment(2, 121f, 130f, "Das übernehme ich. Ich melde mich bis Ende Januar beim Förderverein."),
        )
        val summary = Summary(
            overview = "Das Team hat den Dienstplan für Januar vervollständigt, die neue Dokumentationsvorlage ab 1. Januar verbindlich beschlossen und die Organisation der Getränke für das Sommerfest verteilt.",
            topics = listOf(
                Topic("Dienstplan Januar", listOf(
                    "Zwei offene Spätdienste in KW 2 sind besetzt: Dienstag Jonas, Donnerstag Miriam.",
                    "Miriam geht dafür am Freitag früher.",
                ), refs = listOf(1, 2)),
                Topic("Neue Dokumentationsvorlage", listOf(
                    "Die neue Vorlage ist kürzer und übersichtlicher.",
                    "Sie wird ab 1. Januar verbindlich genutzt.",
                ), refs = listOf(5, 6)),
                Topic("Sommerfest", listOf(
                    "Getränke und Absprache mit dem Förderverein übernimmt Miriam.",
                ), refs = listOf(8)),
            ),
            decisions = listOf("Die neue Dokumentationsvorlage gilt ab 1. Januar verbindlich."),
            decisionRefs = listOf(6),
            openPoints = listOf("Budget für das Sommerfest klären"),
        )
        val tasks = listOf(
            TaskItem("Spätdienste KW 2 ins Dienstplansystem eintragen", owner = "Jonas Keller", due = "Freitag", ref = 3, id = "t1"),
            TaskItem("Förderverein wegen Getränken für das Sommerfest kontaktieren", owner = "Miriam Yilmaz", due = "31.01.", ref = 8, id = "t2"),
            TaskItem("Neue Vorlage im Team-Ordner ablegen", owner = "Anna Berger", due = "offen", done = true, id = "t3"),
        )
        save(Meeting(id = MAIN, title = "Teambesprechung Wohngruppe", createdAt = now - 2 * H, durationSec = 130f * 21,
            audioFile = "", status = MeetingStatus.DONE, segments = segs, speakers = speakers, summary = summary,
            tasks = tasks, template = ProtocolTemplate.DIENSTBESPRECHUNG,
            participants = speakers.map { it.name }, tags = listOf("Team")))
        save(Meeting(id = BUSY, title = "Fallbesprechung Familie M.", createdAt = now - 20 * 60_000L, durationSec = 1860f,
            audioFile = "", status = MeetingStatus.SUMMARIZING, progress = 0.62f, progressText = "Protokoll wird geschrieben …",
            template = ProtocolTemplate.FALLBESPRECHUNG, segments = segs.take(4), speakers = speakers))
        save(Meeting(id = "shot-3", title = "Elterngespräch Kita Sonnenschein", createdAt = now - D - 3 * H, durationSec = 1420f,
            audioFile = "", status = MeetingStatus.DONE, segments = segs.take(3), speakers = speakers.take(2),
            summary = summary.copy(overview = "Entwicklungsstand besprochen, nächstes Gespräch im März."),
            tasks = listOf(TaskItem("Termin für März vereinbaren", owner = "Anna Berger", due = "15.02.", id = "t4"))))
        save(Meeting(id = "shot-4", title = "Vorstandssitzung Förderverein", createdAt = now - 3 * D, durationSec = 3540f,
            audioFile = "", status = MeetingStatus.DONE, segments = segs, speakers = speakers, summary = summary,
            template = ProtocolTemplate.ALLGEMEIN, tags = listOf("Verein")))
        save(Meeting(id = "shot-5", title = "Übergabe Frühdienst", createdAt = now - 4 * D, durationSec = 610f,
            audioFile = "", status = MeetingStatus.ERROR, error = "Die Aufnahme ist zu leise für die Texterkennung.",
            template = ProtocolTemplate.UEBERGABE))
    }

    private fun save(m: Meeting) = MeetingRepository.save(m)
}
