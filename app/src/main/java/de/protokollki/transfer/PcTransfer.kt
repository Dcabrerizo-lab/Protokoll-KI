package de.protokollki.transfer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import de.protokollki.audio.AudioCompressor
import de.protokollki.data.AppSettings
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.TaskTracker
import de.protokollki.export.Exporter
import de.protokollki.export.sanitizeFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * „Am PC auswerten“: Aufnahme samt Einstellungen als .protokoll-Datei weitergeben (Quick Share,
 * USB-Kabel) und das fertige Protokoll vom PC wieder übernehmen. Die Datei geht nur dorthin,
 * wohin der Nutzer sie selbst schickt; die App lädt nichts hoch.
 */
object PcTransfer {

    /**
     * Erstellt die Austauschdatei im Export-Ordner (für Teilen über den FileProvider).
     * [compressAudio]: Aufnahme als AAC statt WAV (Hausserver, ~15 statt 115 MB je Stunde); klappt
     * das Komprimieren nicht, kommt wie bisher die WAV-Datei hinein. [onProgress] (Anteil des
     * Komprimierens) -> false bricht ab. [versions]: weitere Fassungen, die PC/Hausserver mit erzeugen sollen.
     */
    suspend fun createPackage(
        context: Context, m: Meeting, compressAudio: Boolean = false,
        versions: List<de.protokollki.engine.Versions.Request> = emptyList(),
        onProgress: (Float) -> Boolean = { true },
    ): File = withContext(Dispatchers.IO) {
        val dir = Exporter.exportDir(context)
        val file = File(dir, sanitizeFileName(m.title) + PcPackage.EXT)
        val tmp = File(dir, file.name + ".tmp")
        val compressed = if (compressAudio) compressForUpload(context, m, onProgress) else null
        try {
            tmp.outputStream().use { writeTo(it, m, compressed, versions) }
            Exporter.moveInto(tmp, file)
        } catch (e: Exception) {
            tmp.delete()
            throw IllegalStateException("Die Datei für den PC konnte nicht erstellt werden: ${e.message}", e)
        } finally {
            compressed?.delete()
        }
        file
    }

    /** Aufnahme als .m4a in den Cache; null = nicht möglich (dann wird WAV gesendet). Abbruch wirft. */
    private fun compressForUpload(context: Context, m: Meeting, onProgress: (Float) -> Boolean): File? {
        val src = File(m.audioFile).takeIf { !m.audioDeleted && it.exists() && it.length() > 44 } ?: return null
        val dst = File(context.cacheDir, "upload-" + m.id + AudioCompressor.EXT)
        return try {
            if (AudioCompressor.compress(src, dst, onProgress)) dst else null
        } catch (e: AudioCompressor.Cancelled) {
            dst.delete()
            throw e
        } catch (e: Throwable) {
            Log.w("PcTransfer", "Komprimieren fehlgeschlagen, sende WAV: ${e.message}")
            dst.delete()
            null
        }
    }

    /** Schreibt die Austauschdatei direkt an einen vom Nutzer gewählten Ort (z. B. „Download“). */
    suspend fun saveTo(context: Context, m: Meeting, target: Uri) = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(target, "w")
            ?: throw IllegalStateException("Der Speicherort ist nicht beschreibbar.")
        out.use { writeTo(it, m) }
    }

    fun suggestedName(m: Meeting): String = sanitizeFileName(m.title) + PcPackage.EXT

    /** Ergebnis von [backupAll]/[restoreAll]: geschafft, fehlgeschlagen (z. B. gerade in Arbeit). */
    data class BulkResult(val ok: Int, val failed: Int, val settings: Boolean = false)

    /** Fortschritt von „Alles sichern“/„Sicherung übernehmen“ (null = nichts läuft), übersteht Drehen (P2026-12-57) */
    val bulkProgress = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /**
     * Handywechsel (P2026-12-48): Die App ist von Cloud-Sicherung und Geräteumzug ausgeschlossen. Daher hier alle
     * Besprechungen als einzelne .protokoll-Dateien (mit Aufnahme und Fotos) in einen gewählten Ordner schreiben.
     */
    suspend fun backupAll(context: Context, tree: Uri, onProgress: (Int, Int) -> Unit = { _, _ -> }): BulkResult =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val all = MeetingRepository.meetings.value.filter { !it.isBusy }
            val skipped = MeetingRepository.meetings.value.size - all.size
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.GERMANY)
            var ok = 0
            var failed = skipped
            all.forEachIndexed { i, m ->
                onProgress(i, all.size)
                val name = day.format(Date(m.createdAt)) + " " + sanitizeFileName(m.title).take(60) + " " +
                    m.id.take(6) + PcPackage.EXT
                val doc = runCatching { DocumentsContract.createDocument(resolver, dir, PcPackage.MIME, name) }.getOrNull()
                val written = doc != null && runCatching {
                    resolver.openOutputStream(doc, "w")!!.use { writeTo(it, m) }
                }.onFailure { e ->
                    Log.w("PcTransfer", "Sicherung ${m.id}", e)
                    runCatching { DocumentsContract.deleteDocument(resolver, doc!!) }
                }.isSuccess
                if (written) ok++ else failed++
            }
            // Einstellungen, Wörterbuch, Stimmprofile, Vorlagen und Ordner (P2026-12-51)
            val settingsOk = runCatching {
                val doc = DocumentsContract.createDocument(resolver, dir, "application/json", DeviceBackup.FILE_NAME)!!
                resolver.openOutputStream(doc, "w")!!.use { it.write(DeviceBackup.export(context).toString(1).toByteArray()) }
            }.onFailure { Log.w("PcTransfer", "Sicherung Einstellungen", it) }.isSuccess
            if (!settingsOk) failed++
            onProgress(all.size, all.size)
            BulkResult(ok, failed)
        }

    /** Gegenstück zu [backupAll]: alle .protokoll-Dateien eines Ordners übernehmen (vorhandene werden ergänzt). */
    suspend fun restoreAll(context: Context, tree: Uri, onProgress: (Int, Int) -> Unit = { _, _ -> }): BulkResult =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val files = mutableListOf<Uri>()
            var settings: Uri? = null
            resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    if (name.endsWith(PcPackage.EXT, ignoreCase = true)) files += uri
                    // Einstellungs-Sicherung (auch „… (1).json“ bei mehrfacher Sicherung in denselben Ordner)
                    else if (name.startsWith(DeviceBackup.FILE_NAME.removeSuffix(".json")) && name.endsWith(".json", true)) settings = uri
                }
            }
            var ok = 0
            var failed = 0
            var settingsDone = false
            settings?.let { u ->
                // Ordner/Vorlagen zuerst, damit die Besprechungen ihre Ordner finden
                val done = runCatching {
                    val text = resolver.openInputStream(u)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                    DeviceBackup.import(context, org.json.JSONObject(text))
                }.onFailure { Log.w("PcTransfer", "Einstellungen übernehmen", it) }.isSuccess
                if (!done) failed++ else settingsDone = true
            }
            files.forEachIndexed { i, f ->
                onProgress(i, files.size)
                if (runCatching { import(context, f) }.onFailure { Log.w("PcTransfer", "Wiederherstellen", it) }.isSuccess) ok++
                else failed++
            }
            onProgress(files.size, files.size)
            BulkResult(ok, failed, settingsDone)
        }

    fun share(context: Context, file: File, m: Meeting) =
        Exporter.shareFile(context, file, PcPackage.MIME, m.title, "An PC senden")

    private fun writeTo(out: java.io.OutputStream, m: Meeting, compressed: File? = null,
                        versions: List<de.protokollki.engine.Versions.Request> = emptyList()) {
        val s = AppSettings.state.value
        val open = if (s.trackTasks) TaskTracker.candidatesFor(m).map { (om, t) ->
            PcPackage.OpenTaskRef(t.id, om.id, t.text, t.owner)
        } + de.protokollki.data.DecisionTracker.openFor(m).map { e ->        // offene Beschlüsse wie offene Aufgaben
            PcPackage.OpenTaskRef(de.protokollki.data.DecisionRegister.taskId(e), e.meetingId,
                de.protokollki.data.DecisionRegister.promptText(e), de.protokollki.data.DecisionRegister.promptOwner(e))
        } else emptyList()
        val info = PcPackage.infoJson(m, s.language, de.protokollki.engine.Vocabulary.terms(), s.organization, open,
            listOfNotNull(m.templateChoice.custom?.takeUnless { de.protokollki.engine.NoteDoc.isBuiltin(it.id) }), versions,
            de.protokollki.data.FolderStore.get(m.folderId), s.branche.name, s.subareas.map { it.name }.sorted(),
            s.detectTasks)
        // Fotos der Notizen mitnehmen (der PC zeigt sie an und exportiert sie)
        val photos = m.notes.mapNotNull { n ->
            val f = de.protokollki.data.MeetingNotes.imageFile(m.id, n)?.takeIf { it.exists() } ?: return@mapNotNull null
            n.image!! to { f.inputStream() as java.io.InputStream? }
        }.toMap()
        if (compressed != null) {
            compressed.inputStream().use { PcPackage.write(out, info, it, PcPackage.AUDIO_M4A, photos) }
            return
        }
        val audio = File(m.audioFile).takeIf { !m.audioDeleted && it.exists() && it.length() > 44 }
        if (audio != null) audio.inputStream().use { PcPackage.write(out, info, it, photos = photos) }
        else PcPackage.write(out, info, null, photos = photos)
    }

    // ------------------------------------------------------------------ Import

    /** true, wenn die Datei eine .protokoll-Datei ist (Endung oder Inhalt). */
    suspend fun isPackage(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val name = displayName(context, uri)?.lowercase().orEmpty()
        if (name.endsWith(PcPackage.EXT)) return@withContext true
        val mime = context.contentResolver.getType(uri).orEmpty()
        if (mime.startsWith("audio/") || mime.startsWith("video/") || mime.startsWith("text/") ||
            mime == "application/pdf") return@withContext false
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val z = ZipInputStream(input)
                var found = false
                var n = 0
                while (n++ < 4) {
                    val e = z.nextEntry ?: break
                    if (e.name == "protokoll.json") { found = true; break }
                }
                found
            } ?: false
        }.getOrDefault(false)
    }

    /**
     * Übernimmt eine .protokoll-Datei. Gibt es die Besprechung schon (zurück vom PC), wird sie
     * aktualisiert, sonst neu angelegt (z. B. am PC aufgenommen). Rückgabe: die Besprechung.
     */
    suspend fun import(context: Context, uri: Uri): Meeting = withContext(Dispatchers.IO) {
        val tmpDir = File(context.cacheDir, "pc-import-" + UUID.randomUUID()).apply { mkdirs() }
        val tmpAudio = File(tmpDir, "audio.wav")
        try {
            val contents = context.contentResolver.openInputStream(uri)?.use { input ->
                PcPackage.read(input, photoSink = { name, data ->
                    File(tmpDir, name).apply { parentFile?.mkdirs() }.outputStream().use { data.copyTo(it) }
                }) { audio -> tmpAudio.outputStream().use { audio.copyTo(it, 1 shl 16) } }
            } ?: throw IllegalArgumentException("Die Datei konnte nicht geöffnet werden.")
            val incoming = contents.meeting
            // Eigene Vorlage aus der Datei übernehmen, falls auf dem Handy unbekannt (vorhandene bleiben)
            de.protokollki.data.TemplateStore.addMissing(contents.templates)
            // Ordner aus der Datei: fehlenden anlegen (vorhandener bleibt, wie er ist)
            contents.folder?.let { de.protokollki.data.FolderStore.ensure(it) }
            val hasAudio = tmpAudio.exists() && tmpAudio.length() > 44
            val existing = MeetingRepository.get(incoming.id)
            val result = if (existing != null) {
                if (existing.isBusy) throw IllegalStateException("Diese Besprechung wird gerade verarbeitet. Bitte danach erneut übernehmen.")
                val local = File(existing.audioFile)
                // Aufnahme nur ergänzen, wenn sie auf dem Handy fehlt und nicht per Löschfrist entfernt wurde
                if (hasAudio && !local.exists() && !existing.audioDeleted) moveFile(tmpAudio, local)
                MeetingRepository.update(existing.id) { PcPackage.merge(it, incoming) }!!
            } else {
                val target = File(MeetingRepository.dirFor(incoming.id), "audio.wav")
                if (hasAudio) moveFile(tmpAudio, target)
                PcPackage.asNew(incoming, target.absolutePath, hasAudio).also { MeetingRepository.save(it) }
            }
            // Fotos der Notizen in den Ordner der Besprechung (vorhandene bleiben)
            File(tmpDir, "notes").listFiles()?.forEach { f ->
                val dst = File(MeetingRepository.dirFor(result.id), "notes/${f.name}")
                if (!dst.exists() && de.protokollki.data.safeNoteImage("notes/${f.name}")) {
                    dst.parentFile?.mkdirs(); moveFile(f, dst)
                }
            }
            applyFollowUps(result)
            result
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    /** Am PC als erledigt erkannte Aufgaben früherer Besprechungen auch auf dem Handy abhaken. */
    internal fun applyFollowUps(m: Meeting) {
        val date = SimpleDateFormat("dd.MM.yyyy", Locale.GERMAN).format(Date(m.createdAt))
        m.followUps.filter { it.done }.forEach { f ->
            if (de.protokollki.data.DecisionTracker.markDone(f.meetingId, f.taskId, "Umgesetzt laut Besprechung „${m.title}“ vom $date")) return@forEach
            val origin = MeetingRepository.get(f.meetingId) ?: return@forEach
            if (origin.tasks.any { it.id == f.taskId && !it.done }) {
                TaskTracker.setDone(f.meetingId, f.taskId, true, "Erledigt laut Besprechung „${m.title}“ vom $date")
            }
        }
    }

    private fun moveFile(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            src.copyTo(dst, overwrite = true)
            src.delete()
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        if (uri.scheme == "file") return@runCatching uri.lastPathSegment
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
