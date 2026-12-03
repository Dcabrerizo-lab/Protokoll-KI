package de.protokollki.service

import android.content.Context
import de.protokollki.data.AppSettings
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.SaveOptions
import de.protokollki.engine.Belege
import de.protokollki.privacy.PseudonymTable
import de.protokollki.privacy.Retention
import de.protokollki.privacy.SaveRedaction
import org.json.JSONObject
import java.io.File

/**
 * Nach der Verarbeitung (wie Processor.after_processing am PC):
 * 1. „Beim Speichern schwärzen“ ([SaveOptions.redactOnSave]): nur die geschwärzte Fassung wird gespeichert, mit
 *    über Sitzungen stabilen Platzhaltern aus der lokalen Zuordnungstabelle ([PseudonymTable]);
 * 2. Belege je Satz ([Belege]) neu berechnen;
 * 3. auf Wunsch die Aufnahme löschen ([SaveOptions.deleteAudio]).
 *
 * [transform] läuft im selben Speichervorgang wie der Wechsel auf „fertig“, damit kein ungeschwärzter Stand
 * (auch nicht im Versionsverlauf) auf dem Speicher landet.
 */
object AfterProcessing {
    private const val TAG = "AfterProcessing"
    const val REASON_REDACTED = "Beim Speichern geschwärzt"
    private val lock = Any()

    /** Geschwärzt (falls eingestellt) und mit frischen Belegen; Fehler lassen die Besprechung unverändert. */
    fun transform(context: Context, m: Meeting): Meeting {
        var out = m
        if (SaveOptions.state.value.redactOnSave) {
            runCatching {
                synchronized(lock) {
                    val table = loadTable(context)
                    val r = SaveRedaction.apply(m, AppSettings.state.value.customTerms, table)
                    if (r !== m) {
                        saveTable(context, table)
                        out = r
                    }
                }
            }.onFailure { android.util.Log.e(TAG, "Schwärzen beim Speichern fehlgeschlagen", it) }
        }
        return runCatching { Belege.attach(out) }
            .onFailure { android.util.Log.w(TAG, "Belege nicht berechnet: $it") }
            .getOrDefault(out)
    }

    /** Nach dem Speichern: Aufnahme löschen, wenn geschwärzt gespeichert und so eingestellt. */
    fun afterSave(context: Context, id: String) {
        val opt = SaveOptions.state.value
        val m = MeetingRepository.get(id) ?: return
        if (opt.redactOnSave && opt.deleteAudio && m.redacted && !m.audioDeleted) {
            runCatching { Retention.deleteAudioNow(context, id, REASON_REDACTED) }
                .onFailure { android.util.Log.w(TAG, "Aufnahme nicht gelöscht: $it") }
        }
    }

    /** Für schon gespeicherte Besprechungen (Hausserver, neue Fassungen): [transform] und [afterSave]. */
    fun finish(context: Context, id: String): Meeting? {
        val out = MeetingRepository.update(id) { transform(context, it) }
        afterSave(context, id)
        return MeetingRepository.get(id) ?: out
    }

    /** Platzhalter einer schon bekannten Person (Suche nach „Becker“ findet „Person A“), sonst null. */
    fun placeholderFor(context: Context, name: String): String? =
        runCatching { synchronized(lock) { loadTable(context).lookup(name) } }.getOrNull()

    private fun tableFile(context: Context) = File(context.filesDir, PseudonymTable.FILE_NAME)

    private fun loadTable(context: Context): PseudonymTable {
        val f = tableFile(context)
        return if (!f.exists()) PseudonymTable()
        else runCatching { PseudonymTable.fromJson(JSONObject(f.readText())) }.getOrElse { PseudonymTable() }
    }

    private fun saveTable(context: Context, table: PseudonymTable) {
        val f = tableFile(context)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(table.toJson().toString())
        if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
    }

    /** Zuordnungstabelle löschen („Alles löschen“, Einstellungen): neue Sitzungen beginnen wieder bei „Person A“. */
    fun resetTable(context: Context) {
        synchronized(lock) { tableFile(context).delete() }
    }
}
