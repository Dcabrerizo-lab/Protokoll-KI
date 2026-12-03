package de.protokollki.reminder

import android.content.Context
import android.util.Log
import de.protokollki.audio.Recorder
import de.protokollki.data.ComfortSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.quick.RecordTileService
import de.protokollki.quick.RecordWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Verdrahtet die Komfort-Funktionen beim App-Start (ProtokollApp): Einstellungen laden, Benachrichtigungskanal
 * anlegen, Erinnerung planen und Widget/Kachel aktuell halten, wenn sich Besprechungen oder die Aufnahme ändern.
 */
object Comfort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @OptIn(FlowPreview::class)
    fun init(context: Context) {
        val app = context.applicationContext
        ComfortSettings.init(app)
        runCatching { TaskReminders.createChannel(app) }
        runCatching { TaskReminders.schedule(app) }.onFailure { Log.w("Comfort", "Erinnerung nicht geplant", it) }

        scope.launch {
            ComfortSettings.state.map { it.reminders to it.reminderMinutes }.distinctUntilChanged().drop(1)
                .collect { runCatching { TaskReminders.schedule(app) } }
        }
        scope.launch {
            MeetingRepository.meetings.drop(1).debounce(1500)
                .collect { RecordWidget.updateAll(app) }
        }
        scope.launch {
            Recorder.state.map { it.active }.distinctUntilChanged().drop(1).collect {
                RecordTileService.requestRefresh(app)
                RecordWidget.updateAll(app)
            }
        }
    }
}
