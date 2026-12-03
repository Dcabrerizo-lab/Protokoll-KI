package de.protokollki.quick

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import de.protokollki.R
import de.protokollki.audio.Recorder
import de.protokollki.data.DueTasks
import de.protokollki.data.MeetingRepository
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import java.time.LocalDate

/**
 * Startbildschirm-Widget (RemoteViews, ohne Zusatzbibliothek): Aufnahme-Knopf und die heute fälligen
 * offenen Aufgaben (höchstens drei). Aktualisiert sich bei Änderungen an Besprechungen und Aufnahme
 * ([de.protokollki.reminder.Comfort]) sowie alle paar Stunden (Tageswechsel).
 */
class RecordWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, views(context)) }
    }

    companion object {
        private val TASK_VIEWS = intArrayOf(R.id.widget_task1, R.id.widget_task2, R.id.widget_task3)

        /** Alle Widgets neu zeichnen (billig, wenn keins auf dem Startbildschirm liegt). */
        fun updateAll(context: Context) {
            runCatching {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, RecordWidget::class.java))
                if (ids.isEmpty()) return
                val v = views(context)
                ids.forEach { manager.updateAppWidget(it, v) }
            }
        }

        internal fun views(context: Context): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_record)
            val recording = Recorder.state.value.active
            val record = QuickStart.pendingIntent(context, QuickStart.ACTION_RECORD)
            v.setOnClickPendingIntent(R.id.widget_record, record)
            v.setOnClickPendingIntent(R.id.widget_record_label, record)
            v.setTextViewText(R.id.widget_record_label, if (recording) tr("Aufnahme läuft") else tr("Aufnehmen"))
            v.setContentDescription(R.id.widget_record, if (recording) tr("Aufnahme läuft") else tr("Neue Aufnahme"))

            val due = runCatching { DueTasks.dueOn(MeetingRepository.meetings.value, LocalDate.now()) }.getOrDefault(emptyList())
            v.setTextViewText(
                R.id.widget_title,
                when (due.size) {
                    0 -> tr("Heute keine Aufgaben fällig")
                    1 -> tr("1 Aufgabe heute fällig")
                    else -> trf("{0} Aufgaben heute fällig", due.size)
                },
            )
            TASK_VIEWS.forEachIndexed { i, id ->
                val d = due.getOrNull(i)
                if (d == null) {
                    v.setViewVisibility(id, View.GONE)
                } else {
                    v.setViewVisibility(id, View.VISIBLE)
                    val owner = d.task.owner.trim().takeUnless { it.isBlank() || it.equals("offen", true) }
                    v.setTextViewText(id, "• " + d.task.text + (owner?.let { " ($it)" } ?: ""))
                    v.setOnClickPendingIntent(
                        id, QuickStart.pendingIntent(context, QuickStart.ACTION_OPEN_MEETING, d.meeting.id, requestCode = d.meeting.id.hashCode()),
                    )
                }
            }
            v.setOnClickPendingIntent(R.id.widget_title, QuickStart.pendingIntent(context, QuickStart.ACTION_TASKS))
            return v
        }
    }
}
