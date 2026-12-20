package de.protokollki.service

import android.content.Context
import de.protokollki.data.MeetingRepository

/**
 * Setzt eine Verarbeitung, die Android beendet hat (Akkusparen, Neustart, Speichermangel), beim nächsten Öffnen
 * der App einmal von selbst fort (V1, 20.12.2026). Sie beginnt dabei am Zwischenstand
 * ([de.protokollki.engine.ResumeCheckpoint]), nicht von vorn. Bricht dieselbe Besprechung noch einmal ab, bleibt
 * sie bei „fehlgeschlagen“ mit „Erneut versuchen“ stehen: ein Fehler, der jedes Mal zum Absturz führt, darf
 * keine Endlosschleife werden. Aufgerufen aus [de.protokollki.MainActivity] (App im Vordergrund, daher darf der
 * Vordergrunddienst starten).
 */
object AutoResume {
    private const val PREFS = "verarbeitung"
    private const val KEY = "auto_fortgesetzt"

    /** Ids, die schon einmal von selbst fortgesetzt wurden; nur die der noch vorhandenen Besprechungen. */
    internal fun decide(interrupted: List<String>, alreadyResumed: Set<String>, existing: Set<String>): Pair<List<String>, Set<String>> {
        val keep = alreadyResumed.filter { it in existing }.toMutableSet()
        val now = interrupted.filter { it in existing && it !in keep }
        keep += now
        return now to keep
    }

    fun run(context: Context) {
        val interrupted = MeetingRepository.takeInterrupted()
        if (interrupted.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = MeetingRepository.meetings.value.map { it.id }.toSet()
        val (now, keep) = decide(interrupted, prefs.getStringSet(KEY, emptySet()).orEmpty(), existing)
        prefs.edit().putStringSet(KEY, keep).apply()
        // Wie „Erneut versuchen“: mit fertigem Transkript nur noch der Protokoll-Schritt
        now.forEach { id ->
            runCatching {
                if (MeetingRepository.get(id)?.segments.isNullOrEmpty()) ProcessingService.process(context, id)
                else ProcessingService.regenerate(context, id)
            }
        }
    }

    /** Fertig verarbeitet: beim nächsten Abbruch darf wieder einmal fortgesetzt werden. */
    fun finished(context: Context, id: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY, emptySet()).orEmpty()
        if (id in set) prefs.edit().putStringSet(KEY, set - id).apply()
    }
}
