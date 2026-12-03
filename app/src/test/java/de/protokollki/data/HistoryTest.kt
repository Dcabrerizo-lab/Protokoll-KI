package de.protokollki.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Versionsverlauf: Mitschreiben bei Änderungen, Schnappschuss, Wiederherstellen, Vergleich, Obergrenzen. */
class HistoryTest {

    private val golden = JSONObject(javaClass.classLoader!!.getResource("freigabe_faelle.json")!!.readText())
    private val base = meetingFromJson(golden.getJSONArray("faelle").getJSONObject(0).getJSONObject("meeting"))

    private fun track(old: Meeting?, new: Meeting, at: Long, action: String? = null, note: String = "") =
        History.track(old, new, "Tester", at, action, note)

    @Test
    fun firstProcessingIsCreated_thenEditsAndRegeneration() {
        val busy = base.copy(status = MeetingStatus.SUMMARIZING, summary = Summary(), tasks = emptyList())
        // während der Verarbeitung nichts
        val progressing = busy.copy(progress = 0.5f)
        assertSame(progressing, track(busy, progressing, 1L))
        val done = track(busy, base, 2L)
        assertEquals(listOf("erstellt"), done.history.map { it.action })
        assertEquals("Tester", done.history[0].by)
        assertEquals(Freigabe.contentHash(base), done.history[0].contentHash)

        // gleicher Inhalt (nur Häkchen): kein neuer Stand
        val ticked = done.copy(tasks = done.tasks.map { it.copy(done = true) })
        assertSame(ticked, track(done, ticked, 3L))

        val edited = track(done, ManualEdit.setOverview(done, "Neuer Überblick"), 4L, note = "Überblick geändert.")
        assertEquals("bearbeitet", edited.history.last().action)
        assertEquals("Überblick geändert.", edited.history.last().note)

        val regenBusy = edited.copy(status = MeetingStatus.SUMMARIZING)
        val regen = track(regenBusy, edited.copy(summary = edited.summary.copy(openPoints = listOf("Neu"))), 5L)
        assertEquals("neu_erstellt", regen.history.last().action)
        assertEquals(3, regen.history.size)
    }

    @Test
    fun olderMeetingWithoutHistoryKeepsPreviousStateFirst() {
        val edited = track(base, base.copy(title = "Neuer Titel"), 10L)
        assertEquals(listOf("ausgangsstand", "bearbeitet"), edited.history.map { it.action })
        val restored = History.restore(edited, edited.history[0])
        assertEquals(base.title, restored.title)
    }

    @Test
    fun freshlySavedMeetingStartsWithoutHistory() {
        assertSame(base, track(null, base, 1L))
    }

    @Test
    fun newVersionIsLogged() {
        val v = MeetingVersion("v1", "leichte_sprache", text = "Text")
        val n = track(base.copy(history = listOf(HistoryEntry(1L, "x", "erstellt", Freigabe.contentHash(base)))),
            base.copy(versions = listOf(v), history = listOf(HistoryEntry(1L, "x", "erstellt", Freigabe.contentHash(base)))), 2L)
        assertEquals("fassung", n.history.last().action)
        assertEquals("Leichte Sprache", n.history.last().note)
        assertEquals("", n.history.last().snapshot)
    }

    @Test
    fun snapshotRoundTripAndRestore() {
        val snap = History.snapshot(base)
        assertTrue("komprimiert kleiner als JSON", snap.length < base.toJson().toString().length)
        val e = HistoryEntry(1L, "x", "erstellt", Freigabe.contentHash(base), snapshot = snap)
        val changed = ManualEdit.setDecisions(base, listOf(ManualEdit.Line("Anders")))
            .copy(title = "Anders", tasks = emptyList())
        val back = History.restore(changed, e)
        assertEquals(base.summary, back.summary)
        assertEquals(base.tasks, back.tasks)
        assertEquals(base.title, back.title)
        assertEquals(Freigabe.contentHash(base), Freigabe.contentHash(back))
        assertEquals("übrige Felder bleiben", changed.segments, back.segments)
        // gesperrt: kein Wiederherstellen
        val locked = changed.copy(approval = Approval(status = ApprovalStatus.FREIGEGEBEN))
        assertSame(locked, History.restore(locked, e))
        // Wortprotokoll: Transkript im Schnappschuss
        val wort = base.copy(mode = ProtocolMode.WORT)
        val ew = HistoryEntry(1L, "x", "erstellt", "", snapshot = History.snapshot(wort))
        val wortChanged = wort.copy(segments = wort.segments.map { it.copy(text = "x") })
        assertEquals(wort.segments, History.restore(wortChanged, ew).segments)
        // unlesbarer Schnappschuss
        assertSame(changed, History.restore(changed, e.copy(snapshot = "kaputt")))
    }

    @Test
    fun diffHighlightsChangedLines() {
        val a = listOf("Titel: A", "Thema: X", "-: eins", "-: zwei", "Beschluss: B")
        val b = listOf("Titel: A", "Thema: X", "-: eins", "-: drei", "Beschluss: B", "Offen: neu")
        val d = History.diff(a, b)
        assertEquals(listOf(
            History.DiffLine(History.Change.SAME, "Titel: A"),
            History.DiffLine(History.Change.SAME, "Thema: X"),
            History.DiffLine(History.Change.SAME, "-: eins"),
            History.DiffLine(History.Change.REMOVED, "-: zwei"),
            History.DiffLine(History.Change.ADDED, "-: drei"),
            History.DiffLine(History.Change.SAME, "Beschluss: B"),
            History.DiffLine(History.Change.ADDED, "Offen: neu"),
        ), d)
        assertEquals(2 to 1, History.stats(d))
        assertTrue(History.diff(a, a).all { it.change == History.Change.SAME })
        // sehr lang: vereinfacht, aber vollständig
        val big = History.diff(listOf("a", "x", "z"), listOf("a", "y", "z"), maxCells = 0L)
        assertEquals(listOf("a", "x", "y", "z"), big.map { it.text })
        // aus Besprechungen
        val lines = History.diff(History.lines(base), History.lines(base.copy(title = "Neu")))
        assertEquals(1 to 1, History.stats(lines))
    }

    @Test
    fun pruneKeepsLimits() {
        val many = (1..(History.MAX_ENTRIES + 15)).map { HistoryEntry(it.toLong(), "x", "bearbeitet", "h$it") }
        val p = History.prune(many)
        assertEquals(History.MAX_ENTRIES, p.size)
        assertEquals((History.MAX_ENTRIES + 15).toLong(), p.last().at)

        val bigSnap = "A".repeat(History.MAX_SNAPSHOT_CHARS / 3)
        val withSnaps = listOf(
            HistoryEntry(1L, "x", "erstellt", "h1", snapshot = bigSnap),
            HistoryEntry(2L, "x", "bearbeitet", "h2", snapshot = bigSnap),
            HistoryEntry(3L, "x", "freigegeben", "h2"),
            HistoryEntry(4L, "x", "bearbeitet", "h3", snapshot = bigSnap),
            HistoryEntry(5L, "x", "bearbeitet", "h4", snapshot = bigSnap),
        )
        val q = History.prune(withSnaps)
        assertTrue(q.sumOf { it.snapshot.length } <= History.MAX_SNAPSHOT_CHARS)
        assertEquals("ältester verliert zuerst den Schnappschuss", "", q[0].snapshot)
        assertTrue("Inhalt der Freigabe bleibt", q[1].snapshot.isNotEmpty())
        assertTrue("neuester bleibt", q[4].snapshot.isNotEmpty())
        assertEquals(5, q.size)
    }

    @Test
    fun mergeListsSortsAndDeduplicates() {
        val a = listOf(HistoryEntry(1L, "x", "erstellt", "h1"), HistoryEntry(3L, "x", "bearbeitet", "h2"))
        val b = listOf(HistoryEntry(2L, "pc", "bearbeitet", "h3"), HistoryEntry(1L, "x", "erstellt", "h1"))
        assertEquals(listOf(1L, 2L, 3L), History.mergeLists(a, b).map { it.at })
    }

    @Test
    fun stateOfEntryWithoutSnapshotIsNull() {
        assertEquals(null, History.stateOf(base, HistoryEntry(1L, "x", "fassung", "h")))
        assertNotNull(History.stateOf(base, HistoryEntry(1L, "x", "erstellt", "h", snapshot = History.snapshot(base))))
    }
}
