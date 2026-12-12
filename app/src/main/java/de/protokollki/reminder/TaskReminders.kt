package de.protokollki.reminder

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.protokollki.R
import de.protokollki.calendar.DeviceCalendar
import de.protokollki.data.ComfortSettings
import de.protokollki.data.DueTask
import de.protokollki.data.DueTasks
import de.protokollki.data.MeetingRepository
import de.protokollki.data.TaskTracker
import de.protokollki.i18n.Tr
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.quick.QuickStart
import de.protokollki.quick.RecordWidget
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Erinnerungen an fällige Aufgaben: einmal täglich zur eingestellten Uhrzeit eine gebündelte lokale
 * Benachrichtigung („3 Aufgaben fällig“) mit je einer Unter-Benachrichtigung pro Aufgabe und den Aktionen
 * „Erledigt“, „Öffnen“ und „In Kalender“. Weckt per AlarmManager (setAndAllowWhileIdle: Doze-tauglich, ohne
 * Berechtigung für exakte Alarme; ein paar Minuten Verzögerung sind möglich). Alles bleibt auf dem Gerät.
 */
object TaskReminders {
    private const val TAG = "TaskReminders"
    const val CHANNEL = "reminders"
    private const val GROUP = "de.protokollki.DUE_TASKS"
    private const val SUMMARY_ID = 4100
    private const val MAX_CHILDREN = 6

    internal const val ACTION_FIRE = "de.protokollki.reminder.FIRE"
    internal const val ACTION_DONE = "de.protokollki.reminder.DONE"
    internal const val EXTRA_MEETING = "meeting"
    internal const val EXTRA_TASK = "task"

    fun createChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, de.protokollki.i18n.tr("Erinnerungen"), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = de.protokollki.i18n.tr("Fällige Aufgaben aus Besprechungen") }
        )
    }

    /** Nächste Erinnerung planen (oder abbestellen, wenn ausgeschaltet). */
    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = firePendingIntent(context)
        am.cancel(pi)
        val s = ComfortSettings.state.value
        if (!s.reminders) return
        val at = DueTasks.nextTrigger(LocalDateTime.now(), s.reminderMinutes, ZoneId.systemDefault())
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
            .onFailure { Log.w(TAG, "Erinnerung nicht planbar", it) }
    }

    private fun firePendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_FIRE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Heute (und bis 30 Tage überfällig) fällige offene Aufgaben. */
    fun dueNow(today: LocalDate = LocalDate.now()): List<DueTask> =
        DueTasks.dueBy(MeetingRepository.meetings.value, today)

    private fun childId(taskId: String) = 4200 + (taskId.hashCode() and 0x7FFF)

    /** Benachrichtigungen für alle fälligen Aufgaben zeigen; ohne fällige Aufgaben wird nichts angezeigt. */
    fun notifyDue(context: Context, silent: Boolean = false) {
        val nmc = NotificationManagerCompat.from(context)
        val due = dueNow()
        if (due.isEmpty()) {
            nmc.cancel(SUMMARY_ID)
            return
        }
        if (!nmc.areNotificationsEnabled()) return
        val today = LocalDate.now()
        val shown = due.take(MAX_CHILDREN)
        try {
            shown.forEach { d -> nmc.notify(childId(d.task.id), child(context, d, today, silent)) }
            nmc.notify(SUMMARY_ID, summary(context, due, today, silent))
        } catch (e: SecurityException) {
            Log.w(TAG, "Keine Berechtigung für Benachrichtigungen", e)
        }
    }

    private fun dueLine(d: DueTask, today: LocalDate): String {
        val fmt = if (Tr.ui == de.protokollki.engine.Lang.EN) DateTimeFormatter.ofPattern("d MMM", Locale.UK)
        else DateTimeFormatter.ofPattern("dd.MM.", Locale.GERMAN)
        val owner = d.task.owner.trim().takeUnless { it.isBlank() || it.equals("offen", true) }
        val head = if (d.isOverdue(today)) trf("Überfällig seit {0}", fmt.format(d.due)) else tr("Heute fällig")
        return listOfNotNull(head, owner, d.meeting.title.takeIf { it.isNotBlank() }).joinToString(" · ")
    }

    private fun child(context: Context, d: DueTask, today: LocalDate, silent: Boolean): android.app.Notification {
        val hide = de.protokollki.privacy.AppLock.hideInNotifications()
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (hide) tr("Aufgabe fällig") else d.task.text)
            .setContentText(if (hide) tr("Zum Ansehen Protokoll KI öffnen und entsperren.") else dueLine(d, today))
            .apply { if (!hide) setStyle(NotificationCompat.BigTextStyle().bigText(d.task.text + "\n" + dueLine(d, today))) }
            .setGroup(GROUP)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(silent)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openMeeting(context, d.meeting.id))
            // App-Sperre: Abhaken nur nach dem Entsperren in der App (vorher ging „Erledigt“ ohne Entsperren, L7)
            .apply { if (!hide) addAction(0, tr("Erledigt"), donePendingIntent(context, d)) }
            .addAction(0, tr("Öffnen"), openMeeting(context, d.meeting.id))
            .apply { if (!hide) addAction(0, tr("In Kalender"), calendarPendingIntent(context, d)) }
            .build()
    }

    private fun summary(context: Context, due: List<DueTask>, today: LocalDate, silent: Boolean) =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (due.size == 1) tr("1 Aufgabe fällig") else trf("{0} Aufgaben fällig", due.size))
            .apply {
                if (de.protokollki.privacy.AppLock.hideInNotifications()) {
                    setContentText(tr("Zum Ansehen Protokoll KI öffnen und entsperren."))
                } else {
                    setContentText(due.joinToString(" · ") { it.task.text }.take(200))
                    setStyle(NotificationCompat.InboxStyle().also { s ->
                        due.take(MAX_CHILDREN).forEach { s.addLine(it.task.text) }
                        if (due.size > MAX_CHILDREN) s.setSummaryText(trf("und {0} weitere", due.size - MAX_CHILDREN))
                    })
                }
            }
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(silent)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(QuickStart.pendingIntent(context, QuickStart.ACTION_TASKS))
            .addAction(0, tr("Öffnen"), QuickStart.pendingIntent(context, QuickStart.ACTION_TASKS))
            .build()

    private fun openMeeting(context: Context, meetingId: String) =
        QuickStart.pendingIntent(context, QuickStart.ACTION_OPEN_MEETING, meetingId, requestCode = meetingId.hashCode())

    private fun donePendingIntent(context: Context, d: DueTask): PendingIntent = PendingIntent.getBroadcast(
        context, childId(d.task.id),
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_DONE)
            .putExtra(EXTRA_MEETING, d.meeting.id).putExtra(EXTRA_TASK, d.task.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun calendarPendingIntent(context: Context, d: DueTask): PendingIntent {
        val start = d.due.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val desc = listOfNotNull(
            d.task.owner.takeUnless { it.isBlank() || it.equals("offen", true) }?.let { trf("Verantwortlich: {0}", it) },
            d.meeting.title.takeIf { it.isNotBlank() }?.let { trf("Aus der Besprechung „{0}“", it) },
        ).joinToString("\n")
        val intent = DeviceCalendar.insertIntent(d.task.text, desc, start).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context, childId(d.task.id) + 20000, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Aktion „Erledigt“: Aufgabe abhaken, ihre Benachrichtigung entfernen, Übersicht aktualisieren. */
    fun markDone(context: Context, meetingId: String, taskId: String) {
        runCatching { TaskTracker.setDone(meetingId, taskId, true) }
        val nmc = NotificationManagerCompat.from(context)
        nmc.cancel(childId(taskId))
        if (dueNow().isEmpty()) nmc.cancel(SUMMARY_ID) else notifyDue(context, silent = true)
        RecordWidget.updateAll(context)
    }
}

/** Empfängt den täglichen Alarm, die Aktion „Erledigt“ und Systemereignisse (Neustart, Uhrzeit geändert). */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            TaskReminders.ACTION_FIRE -> {
                if (ComfortSettings.state.value.reminders) runCatching { TaskReminders.notifyDue(app) }
                RecordWidget.updateAll(app)
                TaskReminders.schedule(app)
            }
            TaskReminders.ACTION_DONE -> {
                val m = intent.getStringExtra(TaskReminders.EXTRA_MEETING) ?: return
                val t = intent.getStringExtra(TaskReminders.EXTRA_TASK) ?: return
                TaskReminders.markDone(app, m, t)
            }
            else -> {   // BOOT_COMPLETED, MY_PACKAGE_REPLACED, TIME_SET, TIMEZONE_CHANGED
                TaskReminders.schedule(app)
                RecordWidget.updateAll(app)
                // Vorbereitung und Wochenübersicht (AssistantReminders) ebenfalls neu planen
                runCatching { de.protokollki.assistent.AssistantReminders.schedule(app) }
            }
        }
    }
}
