package de.protokollki.data

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Versionsverlauf: bei jeder Inhaltsänderung (Erstellen, Neu erstellen, Bearbeiten von Hand,
 * Wiederherstellen) ein Stand mit Zeit, Art, Autor und Prüfsumme; weitere Fassungen und Statuswechsel
 * der Freigabe ebenfalls. Stände tragen einen komprimierten Schnappschuss (gzip + Base64) für Vergleich
 * und Wiederherstellen. Sparsam: höchstens [MAX_ENTRIES] Einträge, Schnappschüsse zusammen höchstens
 * [MAX_SNAPSHOT_CHARS] Zeichen – ältere verlieren zuerst den Schnappschuss (der Eintrag bleibt).
 * Reine Logik ohne android.*.
 */
object History {
    const val MAX_ENTRIES = 60
    const val MAX_SNAPSHOT_CHARS = 600_000

    /** Arten, die den Inhalt ändern (alle anderen sind Statuswechsel oder Fassungen). */
    val CONTENT_ACTIONS = setOf("erstellt", "neu_erstellt", "bearbeitet", "wiederhergestellt", "ausgangsstand", "geändert")

    // ------------------------------------------------------------------ Schnappschuss

    private val SNAPSHOT_KEYS = listOf("title", "mode", "location", "chair", "minuteTaker", "agenda", "summary", "tasks")

    /** Inhalt als JSON (gleiche Felder wie meeting.json); im Wortprotokoll mit Transkript und Sprechern. */
    fun snapshotJson(m: Meeting): JSONObject {
        val full = m.copy(versions = emptyList(), approval = Approval(), history = emptyList()).toJson()
        val o = JSONObject()
        SNAPSHOT_KEYS.forEach { k -> if (full.has(k)) o.put(k, full.get(k)) }
        if (m.mode == ProtocolMode.WORT) { o.put("segments", full.get("segments")); o.put("speakers", full.get("speakers")) }
        return o
    }

    fun snapshot(m: Meeting): String = compress(snapshotJson(m).toString())

    fun compress(text: String): String {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return Base64.getEncoder().encodeToString(bos.toByteArray())
    }

    fun decompress(data: String): String? = runCatching {
        GZIPInputStream(ByteArrayInputStream(Base64.getDecoder().decode(data))).use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrNull()

    /** Stand eines Eintrags als Besprechung (übrige Felder aus [base]); null ohne lesbaren Schnappschuss. */
    fun stateOf(base: Meeting, e: HistoryEntry): Meeting? {
        if (e.snapshot.isEmpty()) return null
        val json = decompress(e.snapshot) ?: return null
        val snap = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val o = base.copy(versions = emptyList(), approval = Approval(), history = emptyList()).toJson()
        snap.keys().forEach { k -> o.put(k, snap.get(k)) }
        val s = runCatching { meetingFromJson(o) }.getOrNull() ?: return null
        return base.copy(
            title = s.title, mode = s.mode, location = s.location, chair = s.chair, minuteTaker = s.minuteTaker,
            agenda = s.agenda, summary = s.summary, tasks = s.tasks,
            segments = if (snap.has("segments")) s.segments else base.segments,
            speakers = if (snap.has("speakers")) s.speakers else base.speakers,
        )
    }

    /** Stand wiederherstellen (gesperrt: unverändert). Der Verlauf erhält den Eintrag beim Speichern. */
    fun restore(m: Meeting, e: HistoryEntry): Meeting {
        if (m.isLocked) return m
        return stateOf(m, e) ?: m
    }

    // ------------------------------------------------------------------ Mitschreiben

    /**
     * Neuen Stand anhängen, wenn sich der Inhalt seit dem letzten Eintrag geändert hat (nur fertige
     * Besprechungen; während der Verarbeitung nicht). [action] = Art, sonst abgeleitet: erster Stand
     * „erstellt“, nach einer Verarbeitung „neu_erstellt“, sonst „bearbeitet“. Hat eine ältere Besprechung
     * noch keinen Verlauf, wird zuerst der bisherige Stand als „ausgangsstand“ festgehalten.
     * Neue weitere Fassungen ergeben einen Eintrag „fassung“.
     */
    fun track(old: Meeting?, new: Meeting, by: String, now: Long, action: String? = null, note: String = ""): Meeting {
        // Neu gespeicherte Besprechungen (Import, vom PC) beginnen ihren Verlauf mit der ersten Änderung
        if (old == null || new.status != MeetingStatus.DONE || !Freigabe.hasContent(new)) return new
        var hist = new.history
        val oldIds = old.versions.map { it.id }.toSet()
        val added = new.versions.filter { it.id !in oldIds }
        val h = Freigabe.contentHash(new)
        val lastContent = hist.lastOrNull()?.contentHash
        if (lastContent != h) {
            // Ältere Besprechung ohne Verlauf: bisherigen fertigen Stand zuerst festhalten
            val oh = if (hist.isEmpty() && old.status == MeetingStatus.DONE && Freigabe.hasContent(old))
                Freigabe.contentHash(old) else null
            // beim Speichern geschwärzt: kein Schnappschuss des ungeschwärzten Ausgangsstands
            if (oh != null) hist = hist + HistoryEntry(now, by, "ausgangsstand", oh, "", if (new.redacted) "" else snapshot(old))
            if (oh != h) {
                val a = action ?: when {
                    hist.isEmpty() -> "erstellt"
                    old.isBusy -> "neu_erstellt"
                    else -> "bearbeitet"
                }
                hist = hist + HistoryEntry(now, by, a, h, note, snapshot(new))
            }
        }
        if (added.isNotEmpty()) {
            val labels = added.joinToString(", ") { de.protokollki.engine.Versions.label(it) }
            hist = hist + HistoryEntry(now, by, "fassung", h, labels)
        }
        return if (hist === new.history) new else new.copy(history = prune(hist))
    }

    /** Obergrenzen einhalten: älteste Einträge fallen weg, ältere Schnappschüsse zuerst. */
    fun prune(list: List<HistoryEntry>): List<HistoryEntry> {
        var l = if (list.size > MAX_ENTRIES) list.takeLast(MAX_ENTRIES) else list
        var total = l.sumOf { it.snapshot.length }
        if (total <= MAX_SNAPSHOT_CHARS) return l
        // Schnappschuss der letzten Freigabe und der neueste bleiben möglichst erhalten
        val approvedHash = l.lastOrNull { it.action == "freigegeben" }?.contentHash
        val keep = setOfNotNull(
            l.indexOfLast { approvedHash != null && it.contentHash == approvedHash && it.snapshot.isNotEmpty() }.takeIf { it >= 0 },
            l.indexOfLast { it.snapshot.isNotEmpty() }.takeIf { it >= 0 })
        val out = l.toMutableList()
        for (i in out.indices) {
            if (total <= MAX_SNAPSHOT_CHARS) break
            if (i in keep || out[i].snapshot.isEmpty()) continue
            total -= out[i].snapshot.length
            out[i] = out[i].copy(snapshot = "")
        }
        l = out
        return l
    }

    /** Einträge zweier Seiten zusammenführen (z. B. Ergebnis vom PC), nach Zeit, ohne Doppelte. */
    fun mergeLists(a: List<HistoryEntry>, b: List<HistoryEntry>): List<HistoryEntry> =
        prune((a + b).distinctBy { Triple(it.at, it.action, it.contentHash) }.sortedBy { it.at })

    // ------------------------------------------------------------------ Vergleich

    enum class Change { SAME, ADDED, REMOVED }

    data class DiffLine(val change: Change, val text: String)

    /** Zeilen für den Vergleich ([Freigabe.compareText]). */
    fun lines(m: Meeting): List<String> = Freigabe.compareText(m).trimEnd('\n').split('\n')

    /**
     * Zeilenweiser Vergleich (längste gemeinsame Teilfolge). Sehr lange Texte (über [maxCells] Vergleiche)
     * werden vereinfacht: gemeinsamer Anfang und Ende, dazwischen alles als entfernt/hinzugefügt.
     */
    fun diff(a: List<String>, b: List<String>, maxCells: Long = 4_000_000L): List<DiffLine> {
        var pre = 0
        while (pre < a.size && pre < b.size && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < a.size - pre && suf < b.size - pre && a[a.size - 1 - suf] == b[b.size - 1 - suf]) suf++
        val am = a.subList(pre, a.size - suf)
        val bm = b.subList(pre, b.size - suf)
        val out = mutableListOf<DiffLine>()
        a.take(pre).forEach { out += DiffLine(Change.SAME, it) }
        if (am.size.toLong() * bm.size > maxCells) {
            am.forEach { out += DiffLine(Change.REMOVED, it) }
            bm.forEach { out += DiffLine(Change.ADDED, it) }
        } else {
            val n = am.size
            val k = bm.size
            val lcs = Array(n + 1) { IntArray(k + 1) }
            for (i in n - 1 downTo 0) for (j in k - 1 downTo 0) {
                lcs[i][j] = if (am[i] == bm[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
            var i = 0
            var j = 0
            while (i < n && j < k) {
                when {
                    am[i] == bm[j] -> { out += DiffLine(Change.SAME, am[i]); i++; j++ }
                    lcs[i + 1][j] >= lcs[i][j + 1] -> { out += DiffLine(Change.REMOVED, am[i]); i++ }
                    else -> { out += DiffLine(Change.ADDED, bm[j]); j++ }
                }
            }
            while (i < n) out += DiffLine(Change.REMOVED, am[i++])
            while (j < k) out += DiffLine(Change.ADDED, bm[j++])
        }
        a.takeLast(suf).forEach { out += DiffLine(Change.SAME, it) }
        return out
    }

    /** Anzahl hinzugefügter und entfernter Zeilen. */
    fun stats(d: List<DiffLine>): Pair<Int, Int> = d.count { it.change == Change.ADDED } to d.count { it.change == Change.REMOVED }
}
