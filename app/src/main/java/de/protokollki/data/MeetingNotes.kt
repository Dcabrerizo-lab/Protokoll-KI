package de.protokollki.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import de.protokollki.engine.ocr.PhotoOcr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

/**
 * Notizen und Fotos einer Besprechung anlegen, ändern und löschen. Fotos liegen verkleinert (JPEG) im Ordner
 * der Besprechung unter notes/; ihr Text wird im Hintergrund auf dem Gerät erkannt ([PhotoOcr]).
 */
object MeetingNotes {
    private const val TAG = "MeetingNotes"
    private const val MAX_SIDE = 2048
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ocrLock = Mutex()

    private val _recognizing = MutableStateFlow<Set<String>>(emptySet())
    /** Notizen (Ids), deren Foto gerade gelesen wird. */
    val recognizing: StateFlow<Set<String>> = _recognizing.asStateFlow()

    fun imageFile(meetingId: String, note: MeetingNote): File? =
        note.image?.takeIf { safeNoteImage(it) }?.let { File(MeetingRepository.dirFor(meetingId), it) }

    /** Textnotiz an Sekunde [atSec] (während der Aufnahme: aktuelle Aufnahmezeit). */
    fun addText(meetingId: String, atSec: Float, text: String): MeetingNote? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val n = MeetingNote(atSec = atSec.coerceAtLeast(0f), text = t, createdAt = System.currentTimeMillis())
        MeetingRepository.update(meetingId) { it.copy(notes = it.notes + n) }
        return n
    }

    /** Ziel für ein Kamerafoto (FileProvider-Uri für TakePicture) und die Datei dazu. */
    fun cameraTarget(context: Context): Pair<File, Uri> {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
        val f = File(dir, "foto-${UUID.randomUUID()}.jpg")
        return f to FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
    }

    /**
     * Foto übernehmen (Kamera oder Galerie): verkleinert speichern, Notiz anlegen, Text im Hintergrund erkennen.
     * null, wenn das Bild nicht gelesen werden konnte.
     */
    fun addPhoto(context: Context, meetingId: String, atSec: Float, source: Uri, caption: String = ""): MeetingNote? {
        val id = UUID.randomUUID().toString()
        val name = "notes/$id.jpg"
        val target = File(MeetingRepository.dirFor(meetingId), name)
        val tmp = File(context.cacheDir, "foto-import-$id")
        try {
            target.parentFile?.mkdirs()
            context.contentResolver.openInputStream(source)?.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                ?: return null
            if (!saveScaled(tmp, target)) return null
        } catch (e: Exception) {
            Log.w(TAG, "Foto konnte nicht übernommen werden", e)
            target.delete()
            return null
        } finally {
            tmp.delete()
        }
        val n = MeetingNote(id = id, atSec = atSec.coerceAtLeast(0f), text = caption.trim(), image = name,
            createdAt = System.currentTimeMillis())
        MeetingRepository.update(meetingId) { it.copy(notes = it.notes + n) }
        recognize(context, meetingId, n)
        return n
    }

    /** Foto aus einer Datei (z. B. Kamera-Zwischendatei) übernehmen. */
    fun addPhotoFile(context: Context, meetingId: String, atSec: Float, file: File, caption: String = ""): MeetingNote? =
        if (!file.exists() || file.length() == 0L) null
        else addPhoto(context, meetingId, atSec, Uri.fromFile(file), caption).also { file.delete() }

    /** Bild auf höchstens [MAX_SIDE] verkleinern, richtig herum drehen und als JPEG speichern. */
    private fun saveScaled(src: File, target: File): Boolean {
        val bmp = PhotoOcr.loadBitmap(src, MAX_SIDE) ?: return false
        try {
            target.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        } finally {
            bmp.recycle()
        }
        return target.length() > 0
    }

    /** Text des Fotos auf dem Gerät erkennen und in der Notiz speichern (nacheinander, im Hintergrund). */
    fun recognize(context: Context, meetingId: String, note: MeetingNote) {
        val file = imageFile(meetingId, note) ?: return
        val app = context.applicationContext
        _recognizing.update { it + note.id }
        scope.launch {
            try {
                val text = ocrLock.withLock { runCatching { PhotoOcr.recognize(app, file) }
                    .onFailure { Log.w(TAG, "Texterkennung fehlgeschlagen", it) }.getOrDefault("") }
                if (text.isNotBlank()) MeetingRepository.update(meetingId) { m ->
                    m.copy(notes = m.notes.map { if (it.id == note.id) it.copy(ocr = text) else it })
                }
            } finally {
                _recognizing.update { it - note.id }
            }
        }
    }

    /** Wartet (höchstens [timeoutMs]), bis laufende Texterkennungen fertig sind – vor dem Protokoll-Schritt. */
    fun awaitRecognition(timeoutMs: Long = 60_000) {
        val end = System.currentTimeMillis() + timeoutMs
        while (_recognizing.value.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(200)
    }

    fun update(meetingId: String, noteId: String, text: String? = null, ocr: String? = null, atSec: Float? = null) {
        MeetingRepository.update(meetingId) { m ->
            m.copy(notes = m.notes.map {
                if (it.id != noteId) it
                else it.copy(text = text?.trim() ?: it.text, ocr = ocr?.trim() ?: it.ocr, atSec = atSec ?: it.atSec)
            })
        }
    }

    fun delete(meetingId: String, noteId: String) {
        val m = MeetingRepository.get(meetingId) ?: return
        m.notes.firstOrNull { it.id == noteId }?.let { n -> imageFile(meetingId, n)?.delete() }
        MeetingRepository.update(meetingId) { it.copy(notes = it.notes.filterNot { n -> n.id == noteId }) }
    }
}
