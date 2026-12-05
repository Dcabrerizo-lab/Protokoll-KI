package de.protokollki.quick

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import de.protokollki.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow

/** Ziel eines Schnellstarts (App-Shortcut, Schnelleinstellungs-Kachel, Widget, Erinnerung). */
sealed class QuickRoute {
    data object Record : QuickRoute()
    data object Import : QuickRoute()
    data object Ask : QuickRoute()
    data object Tasks : QuickRoute()
    /** Vorbereitung „Für die nächste Sitzung“ (Benachrichtigung vor dem Termin). */
    data object Briefing : QuickRoute()
    /** Wochenübersicht (wöchentliche Benachrichtigung). */
    data object Weekly : QuickRoute()
    data class Meeting(val id: String) : QuickRoute()
}

/**
 * Schnellstart in die App: Intents mit eigenen Aktionen (auch aus res/xml/shortcuts.xml) werden in [pending]
 * abgelegt; die Navigation ([de.protokollki.ui.AppNavigation]) führt sie aus, sobald die Startseite bereit ist.
 */
object QuickStart {
    const val ACTION_RECORD = "de.protokollki.action.RECORD"
    const val ACTION_IMPORT = "de.protokollki.action.IMPORT"
    const val ACTION_ASK = "de.protokollki.action.ASK"
    const val ACTION_TASKS = "de.protokollki.action.TASKS"
    const val ACTION_OPEN_MEETING = "de.protokollki.action.OPEN_MEETING"
    const val ACTION_BRIEFING = "de.protokollki.action.BRIEFING"
    const val ACTION_WEEKLY = "de.protokollki.action.WEEKLY"
    const val EXTRA_MEETING_ID = "meeting_id"

    /** Noch auszuführender Schnellstart (null = keiner). */
    val pending = MutableStateFlow<QuickRoute?>(null)

    /** Wunsch-Reiter der Startseite (1 = Aufgaben), von der Startseite verbraucht. */
    val homeTab = MutableStateFlow<Int?>(null)

    /** Erkennt einen Schnellstart-Intent; true, wenn er übernommen wurde. */
    fun handle(intent: Intent?): Boolean {
        val route = routeOf(intent) ?: return false
        pending.value = route
        return true
    }

    fun routeOf(intent: Intent?): QuickRoute? = when (intent?.action) {
        ACTION_RECORD -> QuickRoute.Record
        ACTION_IMPORT -> QuickRoute.Import
        ACTION_ASK -> QuickRoute.Ask
        ACTION_TASKS -> QuickRoute.Tasks
        ACTION_BRIEFING -> QuickRoute.Briefing
        ACTION_WEEKLY -> QuickRoute.Weekly
        ACTION_OPEN_MEETING -> intent.getStringExtra(EXTRA_MEETING_ID)?.takeIf { it.isNotBlank() }
            ?.let { QuickRoute.Meeting(it) } ?: QuickRoute.Tasks
        else -> null
    }

    /** Intent, der die App (vorhandene Instanz) mit [action] öffnet. */
    fun intent(context: Context, action: String, meetingId: String? = null): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(action)
            .apply { if (meetingId != null) putExtra(EXTRA_MEETING_ID, meetingId) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** PendingIntent für [intent]; [requestCode] unterscheidet gleichzeitig gültige Ziele. */
    fun pendingIntent(context: Context, action: String, meetingId: String? = null, requestCode: Int = action.hashCode()): PendingIntent =
        PendingIntent.getActivity(
            context, requestCode, intent(context, action, meetingId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
