package de.protokollki.assistent

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.protokollki.R
import de.protokollki.calendar.CalendarPrefill
import de.protokollki.calendar.DeviceCalendar
import de.protokollki.data.ComfortSettings
import de.protokollki.data.DecisionTracker
import de.protokollki.data.MeetingRepository
import de.protokollki.i18n.Tr
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.quick.QuickStart
import de.protokollki.reminder.TaskReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Routinen des Assistenten, ganz ohne Cloud: Benachrichtigung „Für die nächste Sitzung“ X Minuten vor dem nächsten
 * Kalendertermin (nur mit „Kalender lesen“) und die wöchentliche Übersicht. Weckt wie die Erinnerungen an fällige Aufgaben
 * ([TaskReminders]) per AlarmManager.setAndAllowWhileIdle (ohne Berechtigung für exakte Alarme; ein paar Minuten
 * Verzögerung sind möglich) und nutzt deren Benachrichtigungskanal.
 */
object AssistantReminders {
    private const val TAG = "AssistantReminders"
    internal const val ACTION_BRIEFING = "de.protokollki.assistent.BRIEFING"
    internal const val ACTION_WEEKLY = "de.protokollki.assistent.WEEKLY"
    internal const val EXTRA_BEGIN = "begin"
    private const val BRIEFING_ID = 4600
    private const val WEEKLY_ID = 4601
    /** Ohne Termin in den nächsten Tagen: so oft neu nachsehen. */
    private const val RECHECK_MS = 6L * 3600_000
    private const val LOOKAHEAD_MS = 7L * 24 * 3600_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Beim App-Start (ProtokollApp): Einstellungen laden, planen und bei Änderungen neu planen. */
    fun init(context: Context) {
        val app = context.applicationContext
        AssistantSettings.init(app)
        scope.launch { runCatching { schedule(app) }.onFailure { Log.w(TAG, "nicht geplant", it) } }
        scope.launch {
            AssistantSettings.state.combine(ComfortSettings.state) { a, c -> listOf(a.briefingNotify, a.briefingMinutes, a.weekly, a.weeklyDay, a.weeklyMinutes, c.calendar) }
                .distinctUntilChanged().drop(1)
                .collect { runCatching { schedule(app) } }
        }
    }

    fun schedule(context: Context) {
        scheduleBriefing(context)
        scheduleWeekly(context)
    }

    private fun pending(context: Context, action: String, code: Int, begin: Long = 0L): PendingIntent = PendingIntent.getBroadcast(
        context, code,
        Intent(context, AssistantReceiver::class.java).setAction(action).putExtra(EXTRA_BEGIN, begin),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun set(context: Context, at: Long, pi: PendingIntent) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }.onFailure { Log.w(TAG, "nicht planbar", it) }
    }

    private fun cancel(context: Context, pi: PendingIntent) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pi)
    }

    /** Nächste Vorbereitung planen: [AssistantState.briefingMinutes] vor dem nächsten Termin (sonst später neu nachsehen). */
    fun scheduleBriefing(context: Context, now: Long = System.currentTimeMillis()) {
        val s = AssistantSettings.state.value
        cancel(context, pending(context, ACTION_BRIEFING, BRIEFING_ID))
        if (!s.briefingNotify || !DeviceCalendar.enabled(context)) return
        val events = DeviceCalendar.between(context, now, now + LOOKAHEAD_MS)
        val next = BriefingRules.nextAlarm(events, now, s.briefingMinutes)
        if (next != null && next.second - now <= RECHECK_MS) {
            set(context, next.second, pending(context, ACTION_BRIEFING, BRIEFING_ID, next.first.begin))
        } else {
            // Termin weit weg oder keiner: später neu nachsehen (Termine können sich ändern)
            set(context, now + RECHECK_MS, pending(context, ACTION_BRIEFING, BRIEFING_ID))
        }
    }

    fun scheduleWeekly(context: Context) {
        val s = AssistantSettings.state.value
        cancel(context, pending(context, ACTION_WEEKLY, WEEKLY_ID))
        if (!s.weekly) return
        set(context, WeeklyRules.nextTrigger(LocalDateTime.now(), s.weeklyDay, s.weeklyMinutes, ZoneId.systemDefault()),
            pending(context, ACTION_WEEKLY, WEEKLY_ID))
    }

    /** Vorbereitung für den Termin, der um [begin] beginnt (0 = nächster Termin), anzeigen. false = kein Termin. */
    fun notifyBriefing(context: Context, begin: Long = 0L, now: Long = System.currentTimeMillis()): Boolean {
        val events = DeviceCalendar.between(context, now - 3600_000, now + 26L * 3600_000)
        val event = events.firstOrNull { begin > 0 && it.begin == begin } ?: BriefingRules.nextEvent(events, now) ?: return false
        val b = BriefingRules.build(MeetingRepository.meetings.value, LocalDate.now(), now, title = event.title,
            eventBegin = event.begin, eventAgenda = CalendarPrefill.agenda(event.description), lang = Tr.ui, label = DecisionTracker.label)
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY).format(java.util.Date(event.begin))
        val parts = listOfNotNull(
            (b.tasks.size + b.otherDue.size).takeIf { it > 0 }?.let { trf("{0} offene Aufgaben", it) },
            b.decisions.size.takeIf { it > 0 }?.let { trf("{0} offene Beschlüsse", it) },
            b.overdueCount.takeIf { it > 0 }?.let { trf("{0} überfällig", it) },
        )
        val text = if (parts.isEmpty()) tr("Vorschlag für die Tagesordnung ansehen") else parts.joinToString(" · ")
        val open = QuickStart.pendingIntent(context, QuickStart.ACTION_BRIEFING)
        val n = NotificationCompat.Builder(context, TaskReminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(trf("Um {0}: {1}", time,
                if (de.protokollki.privacy.AppLock.hideInNotifications()) tr("Termin") else event.title.take(80)))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                text + if (b.agenda.isEmpty() || de.protokollki.privacy.AppLock.hideInNotifications()) ""
                else "\n" + b.agenda.take(5).mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setContentIntent(open)
            .addAction(0, tr("Vorbereitung öffnen"), open)
            .build()
        return show(context, BRIEFING_ID, n)
    }

    /** Wochenübersicht anzeigen; [force] auch ohne Inhalt (Einstellungen „Jetzt anzeigen“). */
    fun notifyWeekly(context: Context, force: Boolean = false): Boolean {
        val today = LocalDate.now()
        val r = WeeklyRules.build(MeetingRepository.meetings.value, today, today, label = DecisionTracker.label)
        if (r.isEmpty && !force) return false
        val text = trf("{0} Besprechungen · {1} neue Aufgaben · {2} erledigt · {3} überfällig",
            r.meetings.size, r.newTasks.size, r.doneTasks.size, r.overdueTasks.size)
        val open = QuickStart.pendingIntent(context, QuickStart.ACTION_WEEKLY)
        val n = NotificationCompat.Builder(context, TaskReminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(trf("Diese Woche (KW {0})", r.week))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text +
                if (r.decisions.isEmpty()) "" else "\n" + trf("{0} Beschlüsse", r.decisions.size)))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .addAction(0, tr("Öffnen"), open)
            .build()
        return show(context, WEEKLY_ID, n)
    }

    private fun show(context: Context, id: Int, n: android.app.Notification): Boolean {
        val nmc = NotificationManagerCompat.from(context)
        if (!nmc.areNotificationsEnabled()) return false
        return try {
            nmc.notify(id, n); true
        } catch (e: SecurityException) {
            Log.w(TAG, "Keine Berechtigung für Benachrichtigungen", e); false
        }
    }
}

/** Empfängt die Weckzeiten der Vorbereitung und der Wochenübersicht. Neustart: [de.protokollki.reminder.ReminderReceiver]. */
class AssistantReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val result = goAsync()
        Thread {
            try {
                when (intent.action) {
                    AssistantReminders.ACTION_BRIEFING -> {
                        val begin = intent.getLongExtra(AssistantReminders.EXTRA_BEGIN, 0L)
                        val s = AssistantSettings.state.value
                        if (begin > 0 && s.briefingNotify) runCatching { AssistantReminders.notifyBriefing(app, begin) }
                        AssistantReminders.scheduleBriefing(app)
                    }
                    AssistantReminders.ACTION_WEEKLY -> {
                        if (AssistantSettings.state.value.weekly) runCatching { AssistantReminders.notifyWeekly(app) }
                        AssistantReminders.scheduleWeekly(app)
                    }
                }
            } catch (e: Exception) {
                Log.w("AssistantReceiver", "Fehler", e)
            } finally {
                result.finish()
            }
        }.start()
    }
}
