package de.protokollki.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/*
 * Ordner je Klient, Patient, Gremium oder Projekt (Sprachnotizen und Besprechungen gesammelt, chronologisch).
 * Gespeichert als Liste in folders.json (gleiches Format wie pc/pkpc/folders.py und die iPhone-App):
 *   [{"id", "name", "type": klient|patient|gremium|projekt|sonstig, "parentId", "createdAt", "archived"}]
 * Eine Besprechung gehört über Meeting.folderId zu einem Ordner ("" = keinem).
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar), Gleichheit mit dem PC: FoldersTest gegen
 * notiz_paritaet.json (pc/tools/make_notiz_golden.py).
 */

data class Folder(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: String = TYPE_SONSTIG,
    val parentId: String = "",
    val createdAt: Long = 0L,
    val archived: Boolean = false,
) {
    companion object {
        const val TYPE_KLIENT = "klient"
        const val TYPE_PATIENT = "patient"
        const val TYPE_GREMIUM = "gremium"
        const val TYPE_PROJEKT = "projekt"
        const val TYPE_SONSTIG = "sonstig"
        val TYPES = listOf(TYPE_KLIENT, TYPE_PATIENT, TYPE_GREMIUM, TYPE_PROJEKT, TYPE_SONSTIG)

        /** Unbekannte Art (neuere Version) → sonstig. */
        fun cleanType(t: String?): String = t?.trim()?.lowercase()?.takeIf { it in TYPES } ?: TYPE_SONSTIG

        /** Name ohne Steuerzeichen und doppelte Leerzeichen, höchstens 80 Zeichen. */
        fun cleanName(raw: String): String =
            raw.replace(Regex("[\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(80).trim()
    }
}

/** Bezeichnung der Ordnerart (deutsch; Oberfläche übersetzt per tr()). */
fun folderTypeLabel(type: String): String = when (Folder.cleanType(type)) {
    Folder.TYPE_KLIENT -> "Klient/in"
    Folder.TYPE_PATIENT -> "Patient/in"
    Folder.TYPE_GREMIUM -> "Gremium"
    Folder.TYPE_PROJEKT -> "Projekt"
    else -> "Sonstiges"
}

fun Folder.toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("type", type)
    .put("parentId", parentId).put("createdAt", createdAt).put("archived", archived)

fun folderFromJson(o: JSONObject): Folder? {
    val id = o.optString("id").trim()
    val name = Folder.cleanName(o.optString("name"))
    if (id.isEmpty() || name.isEmpty()) return null
    return Folder(id, name, Folder.cleanType(o.optString("type")), o.optString("parentId", "").trim(),
        o.optLong("createdAt", 0L).coerceAtLeast(0L), o.optBoolean("archived", false))
}

fun foldersToJson(list: List<Folder>): JSONArray = JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }

fun foldersFromJson(a: JSONArray?): List<Folder> {
    if (a == null) return emptyList()
    val seen = HashSet<String>()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::folderFromJson) }.filter { seen.add(it.id) }
}

/** Ordner im Austauschpaket (protokoll.json „folder“): nur id, name, type. */
fun folderRefJson(f: Folder): JSONObject = JSONObject().put("id", f.id).put("name", f.name).put("type", f.type)

object Folders {
    /** Einträge eines Ordners, chronologisch (älteste zuerst). */
    fun entries(folderId: String, meetings: List<Meeting>): List<Meeting> =
        if (folderId.isEmpty()) emptyList() else meetings.filter { it.folderId == folderId }.sortedBy { it.createdAt }

    /** Offene Aufgaben (auch Wiedervorlagen) der Einträge eines Ordners: (Eintrag, Aufgabe), älteste zuerst. */
    fun openTasks(folderId: String, meetings: List<Meeting>): List<Pair<Meeting, TaskItem>> =
        entries(folderId, meetings).flatMap { m -> m.tasks.filter { !it.done }.map { m to it } }

    /** Anzahl Einträge je Ordner. */
    fun counts(meetings: List<Meeting>): Map<String, Int> =
        meetings.filter { it.folderId.isNotEmpty() }.groupingBy { it.folderId }.eachCount()

    /** Sortierung der Ordnerliste: nicht archivierte zuerst, dann nach Name (ohne Groß-/Kleinschreibung). */
    fun sorted(list: List<Folder>): List<Folder> =
        list.sortedWith(compareBy<Folder> { it.archived }.thenBy { it.name.lowercase(Locale.GERMAN) }.thenBy { it.id })

    private val LABELS_DE = mapOf("title" to "Verlauf", "entries" to "{0} Einträge vom {1} bis {2}.",
        "entry" to "1 Eintrag vom {0}.", "empty" to "Noch keine Einträge.", "decision" to "Beschluss", "open" to "Offen")
    private val LABELS_EN = mapOf("title" to "History", "entries" to "{0} entries from {1} to {2}.",
        "entry" to "1 entry from {0}.", "empty" to "No entries yet.", "decision" to "Decision", "open" to "Open")
    private val TYPE_EN = mapOf(Folder.TYPE_KLIENT to "Client", Folder.TYPE_PATIENT to "Patient",
        Folder.TYPE_GREMIUM to "Committee", Folder.TYPE_PROJEKT to "Project", Folder.TYPE_SONSTIG to "Other")
    const val NO_ENTRY = "Keine Angaben."

    private fun fmt(pattern: String, ms: Long, tz: TimeZone): String =
        SimpleDateFormat(pattern, Locale.GERMANY).apply { timeZone = tz }.format(Date(ms))

    private fun fill(s: String, vararg a: String) = a.foldIndexed(s) { i, acc, v -> acc.replace("{$i}", v) }

    /**
     * Verlauf eines Ordners als ein Dokument (für PDF/Word über den vorhandenen Export): je Eintrag ein Abschnitt
     * „<Datum Uhrzeit> – <Titel>“ mit Kurzfassung und den Punkten des Vermerks bzw. Protokolls, darunter die offenen
     * Aufgaben aller Einträge. Begriffe zum Schwärzen aller Einträge gelten auch hier.
     */
    fun verlauf(folder: Folder, meetings: List<Meeting>, now: Long, en: Boolean = false,
                tz: TimeZone = TimeZone.getDefault()): Meeting {
        val l = if (en) LABELS_EN else LABELS_DE
        val list = entries(folder.id, meetings)
        val type = if (en) TYPE_EN.getValue(Folder.cleanType(folder.type)) else folderTypeLabel(folder.type)
        val overview = "$type: ${folder.name}. " + when (list.size) {
            0 -> l.getValue("empty")
            1 -> fill(l.getValue("entry"), fmt("dd.MM.yyyy", list[0].createdAt, tz))
            else -> fill(l.getValue("entries"), list.size.toString(), fmt("dd.MM.yyyy", list.first().createdAt, tz),
                fmt("dd.MM.yyyy", list.last().createdAt, tz))
        }
        val topics = list.map { m ->
            val points = mutableListOf<String>()
            if (m.summary.overview.isNotBlank()) points += m.summary.overview.trim()
            m.summary.topics.forEach { t ->
                t.points.filter { it.isNotBlank() && it.trim() != NO_ENTRY }.forEach { points += "${t.title}: ${it.trim()}" }
            }
            m.summary.decisions.filter { it.isNotBlank() }.forEach { points += "${l.getValue("decision")}: ${it.trim()}" }
            m.summary.openPoints.filter { it.isNotBlank() }.forEach { points += "${l.getValue("open")}: ${it.trim()}" }
            Topic("${fmt("dd.MM.yyyy HH:mm", m.createdAt, tz)} – ${m.title}", points, points.map { -1 })
        }
        val tasks = list.flatMap { m -> m.tasks.filter { !it.done }.map { it.copy(ref = -1) } }
        return Meeting(
            id = "verlauf-${folder.id}",
            title = "${l.getValue("title")} – ${folder.name}",
            createdAt = now,
            audioFile = "",
            status = MeetingStatus.DONE,
            summary = Summary(overview = overview, topics = topics),
            tasks = tasks,
            sensitiveTerms = list.flatMap { it.sensitiveTerms }.distinctBy { it.lowercase() },
            language = if (en) "en" else "de",
            audioDeleted = true,
            folderId = folder.id,
        )
    }
}

/**
 * Ordner auf dem Gerät: filesDir/folders.json. Schreibt atomar (Hilfsdatei, dann umbenennen) wie
 * [MeetingRepository]. Zuletzt genutzter Ordner (Vorauswahl bei „Notiz einsprechen“) in last-folder.txt.
 */
object FolderStore {
    private var file: File? = null
    private val _folders = MutableStateFlow<List<Folder>>(emptyList())
    val folders: StateFlow<List<Folder>> = _folders.asStateFlow()

    fun init(dir: File) {
        if (file != null) return
        val f = File(dir, "folders.json")
        file = f
        _folders.value = runCatching { foldersFromJson(JSONArray(f.readText())) }.getOrDefault(emptyList())
    }

    /** Nur für Tests: anderen Ordner verwenden. */
    fun resetForTests(dir: File) {
        file = null
        init(dir)
    }

    fun get(id: String?): Folder? = if (id.isNullOrEmpty()) null else _folders.value.firstOrNull { it.id == id }

    @Synchronized
    private fun write(list: List<Folder>) {
        _folders.value = list
        val f = file ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "folders.json.tmp")
            tmp.writeText(foldersToJson(list).toString(1))
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        }
    }

    @Synchronized
    fun create(name: String, type: String, now: Long = System.currentTimeMillis()): Folder {
        val n = Folder.cleanName(name).ifEmpty { "Ordner" }
        val folder = Folder(name = n, type = Folder.cleanType(type), createdAt = now)
        write(_folders.value + folder)
        return folder
    }

    /** Ordner aus einem Paket: vorhandene Id bleibt (Name/Art nicht überschrieben), sonst neu angelegt. */
    @Synchronized
    fun ensure(ref: Folder): Folder {
        get(ref.id)?.let { return it }
        val f = ref.copy(name = Folder.cleanName(ref.name).ifEmpty { "Ordner" }, type = Folder.cleanType(ref.type),
            createdAt = if (ref.createdAt > 0) ref.createdAt else System.currentTimeMillis())
        write(_folders.value + f)
        return f
    }

    @Synchronized
    fun update(id: String, change: (Folder) -> Folder) {
        write(_folders.value.map { if (it.id == id) change(it).let { c -> c.copy(id = it.id, name = Folder.cleanName(c.name).ifEmpty { it.name }, type = Folder.cleanType(c.type)) } else it })
    }

    @Synchronized
    fun remove(id: String) {
        write(_folders.value.filterNot { it.id == id }.map { if (it.parentId == id) it.copy(parentId = "") else it })
        if (lastUsed() == id) setLastUsed("")
    }

    /** Alle Ordner löschen („Alle Daten löschen“). */
    @Synchronized
    fun clear() {
        write(emptyList())
        setLastUsed("")
    }

    fun lastUsed(): String = runCatching { File(file!!.parentFile, "last-folder.txt").readText().trim() }.getOrDefault("")
        .takeIf { id -> get(id)?.archived == false } ?: ""

    fun setLastUsed(id: String) {
        runCatching { File(file!!.parentFile, "last-folder.txt").writeText(id) }
    }
}
