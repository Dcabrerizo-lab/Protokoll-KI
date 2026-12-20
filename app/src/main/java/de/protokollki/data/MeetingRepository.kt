package de.protokollki.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Speichert Besprechungen als JSON im privaten App-Speicher
 * (filesDir/meetings/<id>/meeting.json + audio.wav). Nichts verlässt das Gerät.
 */
object MeetingRepository {
    private lateinit var root: File
    private val _meetings = MutableStateFlow<List<Meeting>>(emptyList())
    val meetings: StateFlow<List<Meeting>> = _meetings.asStateFlow()

    fun init(context: Context) {
        if (::root.isInitialized) return
        runCatching { Signer.init(context) }
        root = File(context.filesDir, "meetings").apply { mkdirs() }
        trashRoot = File(context.filesDir, TRASH_DIR)
        runCatching { FolderStore.init(context.filesDir) }
        runCatching {
            val log = de.protokollki.privacy.DeletionLog.of(context.filesDir)
            purgeTrash(System.currentTimeMillis()).forEach { log.add(it, de.protokollki.privacy.DeletionLog.WHAT_MEETING, TRASH_REASON) }
        }
        rawStatus.clear()
        val loaded = root.listFiles().orEmpty().mapNotNull { dir ->
            if (File(dir, DELETE_MARK).exists()) { dir.deleteRecursively(); return@mapNotNull null }
            runCatching {
                meetingFromJson(JSONObject(File(dir, "meeting.json").readText()))
            }.onSuccess { rawStatus[it.id] = it.status }.recoverCatching {
                // Absturz zwischen Schreiben und Umbenennen: vollständige Hilfsdatei übernehmen
                val tmp = File(dir, "meeting.json.tmp")
                meetingFromJson(JSONObject(tmp.readText())).also { tmp.renameTo(File(dir, "meeting.json")) }
            }.recoverCatching {
                // meeting.json unlesbar, Aufnahme aber da: nicht still verschwinden lassen (P2026-12-19)
                recoverFromAudio(dir) ?: throw it
            }.getOrNull()?.let { m ->
                // Ältere Importe ohne Importzeitpunkt: Zeit der meeting.json (letztes Speichern, also nie vor dem
                // Import) als Beginn der Löschfrist – lieber zu spät als zu früh gelöscht
                if (m.importedFrom != null && m.importedAt <= 0L) {
                    val t = File(dir, "meeting.json").lastModified()
                    if (t > 0L) m.copy(importedAt = t).also { rawStatus.remove(m.id) } else m
                } else m
            }
        }.map {
            // Nach Absturz/Neustart hängende Zustände zurücksetzen
            when {
                it.status == MeetingStatus.RECORDING -> {
                    val f = File(it.audioFile)
                    runCatching { de.protokollki.audio.WavIO.repairHeader(f) }
                    if (f.length() > 16044) it.copy(status = MeetingStatus.RECORDED, error = null,
                        durationSec = runCatching { de.protokollki.audio.WavIO.durationSec(it.audioFile) }
                            .getOrDefault(0f))
                    else it.copy(status = MeetingStatus.ERROR, error = "Aufnahme wurde unterbrochen.")
                }
                // Prozess wurde während der Verarbeitung beendet (Absturz, Systemabschuss, kill -9).
                // Hier nur verständlich melden; die Oberfläche setzt einmal von selbst fort
                // ([de.protokollki.service.AutoResume], ein zweiter Abbruch bleibt stehen: sonst wäre ein
                // wiederholbarer Absturz eine Endlosschleife). "Erneut versuchen" setzt am Zwischenstand fort
                // (mit fertigem Transkript nur noch der Protokoll-Schritt).
                it.isBusy -> if (it.segments.isNotEmpty() && !it.summary.isEmpty)
                    // Neuerstellung eines fertigen Protokolls unterbrochen: altes Protokoll bleibt gültig
                    it.copy(status = MeetingStatus.DONE, progress = 0f, progressText = "")
                else it.copy(status = MeetingStatus.ERROR, progress = 0f, progressText = "",
                    error = INTERRUPTED_MESSAGE)
                else -> it
            }
        }
        _meetings.value = loaded.sortedByDescending { it.createdAt }
        synchronized(interruptedOnLoad) {
            interruptedOnLoad.clear()
            interruptedOnLoad += loaded.filter { it.error == INTERRUPTED_MESSAGE && rawStatus[it.id] != it.status }.map { it.id }
        }
        // Reparierte Zustände auch auf die Platte schreiben (sonst stünde dort weiter "in Arbeit")
        loaded.filter { rawStatus[it.id] != it.status }.forEach { save(it) }
    }

    private val rawStatus = mutableMapOf<String, MeetingStatus>()

    /** Beim Laden als „unterbrochen“ markierte Besprechungen (Prozess während der Verarbeitung beendet). */
    private val interruptedOnLoad = mutableListOf<String>()

    /** Liefert die beim Laden unterbrochenen Besprechungen einmal ([de.protokollki.service.AutoResume]). */
    fun takeInterrupted(): List<String> = synchronized(interruptedOnLoad) {
        interruptedOnLoad.toList().also { interruptedOnLoad.clear() }
    }

    fun dirFor(id: String): File {
        require(validMeetingId(id)) { "Ungültige Kennung der Besprechung" }
        return File(root, id).apply { mkdirs() }
    }

    /** Legt eine neue, leere Besprechung an (Audio-Datei existiert noch nicht). */
    fun create(title: String, status: MeetingStatus = MeetingStatus.RECORDING): Meeting {
        val id = UUID.randomUUID().toString()
        val m = Meeting(
            id = id,
            title = title,
            createdAt = System.currentTimeMillis(),
            audioFile = File(dirFor(id), "audio.wav").absolutePath,
            status = status,
            language = AppSettings.state.value.language,
        )
        save(m)
        return m
    }

    fun get(id: String): Meeting? = _meetings.value.firstOrNull { it.id == id }

    const val INTERRUPTED_MESSAGE =
        "Die Verarbeitung wurde unterbrochen, weil die App beendet wurde."

    /**
     * Speichert atomar (erst Hilfsdatei, dann umbenennen): wird die App beim Schreiben beendet,
     * bleibt die alte meeting.json vollständig erhalten statt abgeschnitten (die Besprechung
     * wäre sonst beim nächsten Start verschwunden). Ist der Speicher voll, bleibt der Stand im
     * Arbeitsspeicher erhalten und die App stürzt nicht ab.
     *
     * Vorher: Sperre freigegebener Protokolle und Versionsverlauf ([Freigabe], [History]); [action] und
     * [note] beschreiben die Änderung im Verlauf (sonst abgeleitet).
     */
    @Synchronized
    fun save(m0: Meeting, action: String? = null, note: String = "") {
        val old = get(m0.id)
        val m = withHistory(old, runCatching { TaskTracker.stampDone(old, m0, System.currentTimeMillis()) }.getOrDefault(m0), action, note)
        _meetings.value = (_meetings.value.filterNot { it.id == m.id } + m)
            .sortedByDescending { it.createdAt }
        try {
            val dir = dirFor(m.id)
            val tmp = File(dir, "meeting.json.tmp")
            // erst sicher auf der Platte, dann umbenennen: sonst kann nach einem Absturz/leeren Akku eine
            // leere meeting.json stehen und die Besprechung verschwindet aus der Liste
            java.io.FileOutputStream(tmp).use { out ->
                out.write(m.toJson().toString().toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(File(dir, "meeting.json"))) {
                File(dir, "meeting.json").writeText(tmp.readText())
                tmp.delete()
            }
        } catch (e: Exception) {
            android.util.Log.e("MeetingRepository", "Besprechung ${m.id} konnte nicht gespeichert werden", e)
        }
    }

    /** Atomar ändern. Fortschritt wird nur im Speicher gehalten, nicht jedes Mal geschrieben. */
    @Synchronized
    fun update(id: String, persist: Boolean = true, action: String? = null, note: String = "",
               change: (Meeting) -> Meeting): Meeting? {
        val current = get(id) ?: return null
        val changed = change(current)
        if (persist) save(changed, action, note) else {
            val updated = runCatching { Freigabe.guard(current, changed) }.getOrDefault(changed)
            _meetings.value = _meetings.value.map { if (it.id == id) updated else it }
            return updated
        }
        return get(id)
    }

    /** Sperre, Verlauf und Rücksetzen bei Inhaltsänderung; ein Fehler darin verhindert nie das Speichern. */
    private fun withHistory(old: Meeting?, new: Meeting, action: String?, note: String): Meeting = runCatching {
        val by = Signer.name()
        val now = System.currentTimeMillis()
        val guarded = Freigabe.guard(old, new)
        Freigabe.resetOnChange(old, History.track(old, guarded, by, now, action, note), by, now)
    }.getOrElse {
        android.util.Log.w("MeetingRepository", "Verlauf nicht aktualisiert: $it")
        new
    }

    @Synchronized
    fun delete(id: String) {
        // nie über eine fremde Kennung ("..", "") den Ordner aller Besprechungen löschen
        if (validMeetingId(id)) {
            val dir = File(root, id)
            // Löschmarke zuerst: wird das Löschen unterbrochen (JSON weg, Ton noch da), tauchte die Besprechung
            // sonst als „Wiederhergestellte Aufnahme“ wieder auf (L8); beim nächsten Start wird zu Ende gelöscht
            runCatching { File(dir, DELETE_MARK).createNewFile() }
            dir.deleteRecursively()
        }
        _meetings.value = _meetings.value.filterNot { it.id == id }
    }

    // ---------------------------------------------------------------- Papierkorb

    /** Papierkorb: filesDir/papierkorb/<id>/ (ganzer Besprechungsordner) mit Zeitpunkt in trashed-at.txt. */
    const val TRASH_DIR = "papierkorb"
    /** Nach so vielen Tagen wird der Papierkorb endgültig geleert. */
    const val TRASH_DAYS = 30
    const val TRASH_REASON = "Papierkorb nach 30 Tagen geleert"
    private lateinit var trashRoot: File

    data class Trashed(val meeting: Meeting, val trashedAt: Long)

    private val _trash = MutableStateFlow<List<Trashed>>(emptyList())
    val trash: StateFlow<List<Trashed>> = _trash.asStateFlow()

    private fun loadTrash(): List<Trashed> = trashRoot.listFiles().orEmpty().mapNotNull { dir ->
        runCatching {
            Trashed(meetingFromJson(JSONObject(File(dir, "meeting.json").readText())),
                File(dir, "trashed-at.txt").readText().trim().toLong())
        }.getOrNull()
    }.sortedByDescending { it.trashedAt }

    /**
     * In den Papierkorb (z. B. beim Löschen eines Ordners): Ordner der Besprechung wird verschoben, nicht gelöscht.
     * Laufende Aufnahmen und Verarbeitungen bleiben. false, wenn nicht möglich.
     */
    @Synchronized
    fun moveToTrash(id: String, now: Long = System.currentTimeMillis()): Boolean {
        val m = get(id) ?: return false
        if (m.status == MeetingStatus.RECORDING || m.isBusy) return false
        val src = File(root, id)
        val dst = File(trashRoot.apply { mkdirs() }, id)
        if (dst.exists()) dst.deleteRecursively()
        val moved = src.renameTo(dst) || runCatching { src.copyRecursively(dst, overwrite = true); src.deleteRecursively() }.getOrDefault(false)
        if (!moved) return false
        // Pfad der Aufnahme zeigt nach dem Verschieben in den Papierkorb (für das Wiederherstellen egal: wird zurückgesetzt)
        runCatching { File(dst, "trashed-at.txt").writeText(now.toString()) }
        _meetings.value = _meetings.value.filterNot { it.id == id }
        _trash.value = loadTrash()
        return true
    }

    /** Aus dem Papierkorb zurückholen (ohne Ordner, falls dieser gelöscht ist). */
    @Synchronized
    fun restoreFromTrash(id: String): Meeting? {
        val dir = File(trashRoot, id)
        val m = runCatching { meetingFromJson(JSONObject(File(dir, "meeting.json").readText())) }.getOrNull() ?: return null
        val dst = File(root, id)
        if (dst.exists() || !(dir.renameTo(dst) || runCatching { dir.copyRecursively(dst, true); dir.deleteRecursively() }.getOrDefault(false))) return null
        File(dst, "trashed-at.txt").delete()
        val restored = m.copy(audioFile = File(dst, File(m.audioFile).name.ifEmpty { "audio.wav" }).absolutePath,
            folderId = if (FolderStore.get(m.folderId) != null) m.folderId else "")
        _trash.value = loadTrash()
        save(restored)
        return get(id)
    }

    /** Endgültig löschen (eine Besprechung im Papierkorb). */
    @Synchronized
    fun deleteFromTrash(id: String) {
        File(trashRoot, id).deleteRecursively()
        _trash.value = loadTrash()
    }

    /** Papierkorb leeren: alles bzw. nur Einträge älter als [TRASH_DAYS]. Rückgabe: gelöschte Ids. */
    @Synchronized
    fun purgeTrash(now: Long, all: Boolean = false): List<String> {
        if (!::trashRoot.isInitialized) return emptyList()
        val limit = now - TRASH_DAYS * 24L * 3600 * 1000
        val gone = loadTrash().filter { all || it.trashedAt < limit }.map { it.meeting.id }
        gone.forEach { File(trashRoot, it).deleteRecursively() }
        // unlesbare Reste ebenfalls entfernen
        if (all) trashRoot.listFiles()?.forEach { it.deleteRecursively() }
        _trash.value = loadTrash()
        return gone
    }
}

/**
 * Besprechung aus der erhaltenen Aufnahme wieder anlegen, wenn ihre meeting.json unlesbar ist (Speicher voll,
 * Absturz beim Schreiben, Fehler im Dateisystem). Vorher fehlte sie still in der Liste und der Ton blieb unsichtbar
 * liegen (Abschlussprüfung 12.12., P2026-12-19). Die defekte Datei bleibt als meeting.json.defekt erhalten; die
 * Besprechung erscheint als „aufgenommen“ mit Hinweis und kann neu verarbeitet werden. Ohne Aufnahme: null.
 */
/** Marke „wird gelöscht“ im Besprechungsordner (siehe MeetingRepository.delete) */
internal const val DELETE_MARK = ".wird-geloescht"

internal fun recoverFromAudio(dir: File): Meeting? {
    if (!validMeetingId(dir.name)) return null
    val audio = File(dir, "audio.wav")
    if (!audio.isFile || audio.length() <= 16044) return null
    runCatching { de.protokollki.audio.WavIO.repairHeader(audio) }
    val json = File(dir, "meeting.json")
    if (json.exists()) runCatching { json.renameTo(File(dir, "meeting.json.defekt")) }
    return Meeting(
        id = dir.name,
        title = de.protokollki.i18n.tr("Wiederhergestellte Aufnahme"),
        createdAt = audio.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
        durationSec = runCatching { de.protokollki.audio.WavIO.durationSec(audio.absolutePath) }.getOrDefault(0f),
        audioFile = audio.absolutePath,
        status = MeetingStatus.RECORDED,
        error = "Die Angaben zu dieser Besprechung waren beschädigt. Die Aufnahme ist erhalten und kann neu ausgewertet werden.",
    )
}
