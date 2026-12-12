package de.protokollki.privacy

import android.content.Context
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.tts.ReadAloud
import java.io.File

/**
 * Löschfristen und „Alles löschen“ (Regeln in RetentionRules.kt, wie pc/pkpc/core.py, Klasse Retention).
 *
 * - Audio: nach `audioRetentionDays` wird `audio.wav` fertig ausgewerteter Besprechungen gelöscht.
 * - Ganze Besprechung: nach `meetingRetentionDays` wird die Besprechung mit allen Dateien gelöscht –
 *   außer freigegebene Protokolle, „Nicht automatisch löschen“ und laufende Aufnahmen/Verarbeitungen.
 * Jede Löschung steht ohne Inhalt im [DeletionLog].
 *
 * [apply] beim App-Start, beim Zurückkehren in die App (höchstens stündlich, [applyIfDue]) und nach
 * Ändern einer Frist aufrufen; die Arbeit ist klein (nur Dateilöschungen), am besten im Hintergrund.
 */
object Retention {
    private const val HOUR_MS = 60L * 60 * 1000
    @Volatile private var lastRun = 0L

    fun log(context: Context): DeletionLog = DeletionLog.of(context.filesDir)

    /** Wie [apply], aber höchstens einmal pro Stunde (z. B. bei jedem Zurückkehren in die App). */
    fun applyIfDue(context: Context): Int {
        val now = System.currentTimeMillis()
        if (now - lastRun < HOUR_MS && now >= lastRun) return 0
        return apply(context)
    }

    /**
     * Wendet beide Fristen an. Audio: `audio.wav` löschen und `audioDeleted = true` setzen; Transkript
     * und Protokoll bleiben. Ganze Besprechung: Ordner der Besprechung löschen.
     * @return Anzahl der Löschungen (Besprechungen + Aufnahmen)
     */
    @Synchronized
    fun apply(context: Context): Int {
        val s = AppSettings.state.value
        val now = System.currentTimeMillis()
        lastRun = now
        if (s.audioRetentionDays <= 0 && s.meetingRetentionDays <= 0) return 0
        val log = log(context)
        var count = 0
        MeetingRepository.meetings.value.forEach { m ->
            runCatching {
                when (retentionAction(m, now, s.audioRetentionDays, s.meetingRetentionDays)) {
                    RetentionAction.MEETING -> {
                        deleteMeetingFiles(m)
                        MeetingRepository.delete(m.id)
                        runCatching { de.protokollki.export.Exporter.clearExports(context) }
                        log.add(m.id, DeletionLog.WHAT_MEETING, retentionReason(s.meetingRetentionDays), now)
                        count++
                    }
                    RetentionAction.AUDIO -> if (deleteAudio(m.id)) {
                        log.add(m.id, DeletionLog.WHAT_AUDIO, retentionReason(s.audioRetentionDays), now)
                        count++
                    }
                    RetentionAction.NONE -> Unit
                }
            }.onFailure { android.util.Log.w("Retention", "Löschfrist für ${m.id}: $it") }
        }
        return count
    }

    /** Aufnahme sofort löschen (z. B. nach „Beim Speichern schwärzen“), mit Eintrag im Löschprotokoll. */
    fun deleteAudioNow(context: Context, id: String, reason: String): Boolean {
        val ok = deleteAudio(id)
        if (ok) log(context).add(id, DeletionLog.WHAT_AUDIO, reason)
        return ok
    }

    private fun deleteAudio(id: String): Boolean {
        val m = MeetingRepository.get(id) ?: return false
        val f = File(m.audioFile)
        val gone = !f.exists() || f.delete()
        if (gone) {
            // Reste einer abgebrochenen Reparatur/Konvertierung gleich mit entfernen
            File(f.parentFile, f.name + ".tmp").delete()
            // Zwischenstand der Live-Mitschrift (Text aus dieser Aufnahme) gleich mit
            runCatching { de.protokollki.engine.LiveWords.delete(m.audioFile) }
            runCatching { de.protokollki.engine.LlmVorlauf.discard(m.id) }
            MeetingRepository.update(m.id) { it.copy(audioDeleted = true) }
        }
        return gone
    }

    private fun deleteMeetingFiles(m: de.protokollki.data.Meeting) {
        runCatching { de.protokollki.engine.LiveWords.delete(m.audioFile) }
        runCatching { de.protokollki.engine.LlmVorlauf.discard(m.id) }
    }

    /** Besprechung von Hand löschen (mit Eintrag im Löschprotokoll). */
    fun deleteByHand(context: Context, id: String) {
        val m = MeetingRepository.get(id)
        if (m != null) deleteMeetingFiles(m)
        MeetingRepository.delete(id)
        runCatching { de.protokollki.export.Exporter.clearExports(context) }
        log(context).add(id, DeletionLog.WHAT_MEETING, DeletionLog.REASON_MANUAL)
    }

    /**
     * Löscht alle Besprechungen (Audio, Transkripte, Protokolle) und alle Export-Dateien.
     * Einstellungen, heruntergeladene Modelle und das Löschprotokoll bleiben erhalten. Eine gerade
     * laufende Aufnahme oder Verarbeitung wird nicht angerührt (vorher stoppen).
     * @return Anzahl der gelöschten Besprechungen
     */
    fun deleteAll(context: Context): Int {
        runCatching { ReadAloud.stop() }
        val all = MeetingRepository.meetings.value
        val active = all.filter { it.status == MeetingStatus.RECORDING || it.isBusy }.map { it.id }.toSet()
        val toDelete = all.filterNot { it.id in active }
        val log = log(context)
        // Papierkorb gehört zu „Alles löschen“ (Inhalte gelöschter Ordner)
        runCatching { MeetingRepository.purgeTrash(System.currentTimeMillis(), all = true).forEach { log.add(it, DeletionLog.WHAT_MEETING, DeletionLog.REASON_DELETE_ALL) } }
        runCatching { de.protokollki.data.FolderStore.clear() }   // Ordnernamen sind oft Klientennamen
        toDelete.forEach {
            MeetingRepository.delete(it.id)
            log.add(it.id, DeletionLog.WHAT_MEETING, DeletionLog.REASON_DELETE_ALL)
        }
        // Ordner auch dann leeren, wenn Dateien nicht (mehr) in der Liste stehen
        File(context.filesDir, "meetings").listFiles()
            ?.filterNot { it.name in active }
            ?.forEach { it.deleteRecursively() }
        File(context.cacheDir, "exports").deleteRecursively()
        runCatching { de.protokollki.engine.VoiceProfiles.deleteAll() }
        runCatching { de.protokollki.service.AfterProcessing.resetTable(context) }   // Zuordnungstabelle der Platzhalter
        return toDelete.size
    }
}
