package de.protokollki.calendar

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.util.Log
import de.protokollki.data.ComfortSettings
import de.protokollki.ui.hasPermission

/**
 * Lesezugriff auf den Gerätekalender (CalendarContract), nur wenn der Nutzer ihn in den Einstellungen
 * eingeschaltet UND die Android-Berechtigung erteilt hat. Es wird nie von selbst nach der Berechtigung gefragt.
 * Gelesen wird nur ein kleines Zeitfenster um „jetzt“; gespeichert wird nichts außer dem, was der Nutzer übernimmt.
 */
object DeviceCalendar {
    private const val TAG = "DeviceCalendar"

    /** Kalender darf gelesen werden (Einstellung an und Berechtigung erteilt). */
    fun enabled(context: Context): Boolean =
        ComfortSettings.state.value.calendar && hasPermission(context, Manifest.permission.READ_CALENDAR)

    /** Termin-Vorschlag für eine jetzt beginnende Aufnahme oder null. */
    fun suggestion(context: Context, now: Long = System.currentTimeMillis()): CalEvent? {
        if (!enabled(context)) return null
        return runCatching {
            CalendarPrefill.pick(events(context, now - 12L * 3600_000, now + CalendarPrefill.LOOKAHEAD_MS + 60_000, now), now)
        }.onFailure { Log.w(TAG, "Kalender nicht lesbar", it) }.getOrNull()
    }

    /**
     * Termine zwischen [from] und [to] ohne Teilnehmende (Vorbereitung „Für die nächste Sitzung“), leer ohne Freigabe.
     * Ganztägige Termine entfallen.
     */
    fun between(context: Context, from: Long, to: Long): List<CalEvent> {
        if (!enabled(context)) return emptyList()
        return runCatching { query(context, from, to).map { it.second }.filter { !it.allDay && it.title.isNotBlank() } }
            .onFailure { Log.w(TAG, "Kalender nicht lesbar", it) }.getOrDefault(emptyList())
    }

    private fun events(context: Context, from: Long, to: Long, now: Long): List<CalEvent> {
        val out = query(context, from, to)
        // Teilnehmende nur für den gewählten Termin lesen
        val best = CalendarPrefill.pick(out.map { it.second }, now) ?: return out.map { it.second }
        val id = out.first { it.second === best }.first
        return out.map { (eid, e) -> if (eid == id) e.copy(attendees = attendees(context, eid)) else e }
    }

    private fun query(context: Context, from: Long, to: Long): List<Pair<Long, CalEvent>> {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val proj = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.ALL_DAY,
        )
        val out = mutableListOf<Pair<Long, CalEvent>>()
        context.contentResolver.query(
            uri, proj,
            "${CalendarContract.Instances.VISIBLE} = 1",
            null, "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && out.size < 50) {
                out += c.getLong(0) to CalEvent(
                    title = c.getString(1).orEmpty(),
                    begin = c.getLong(2),
                    end = c.getLong(3),
                    location = c.getString(4).orEmpty(),
                    description = c.getString(5).orEmpty(),
                    allDay = c.getInt(6) != 0,
                )
            }
        }
        return out
    }

    private fun attendees(context: Context, eventId: Long): List<CalAttendee> {
        val list = mutableListOf<CalAttendee>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Attendees.CONTENT_URI,
                arrayOf(
                    CalendarContract.Attendees.ATTENDEE_NAME,
                    CalendarContract.Attendees.ATTENDEE_EMAIL,
                    CalendarContract.Attendees.ATTENDEE_RELATIONSHIP,
                ),
                "${CalendarContract.Attendees.EVENT_ID} = ?", arrayOf(eventId.toString()), null,
            )?.use { c ->
                while (c.moveToNext() && list.size < 40) {
                    list += CalAttendee(
                        name = c.getString(0).orEmpty(),
                        email = c.getString(1).orEmpty(),
                        organizer = c.getInt(2) == CalendarContract.Attendees.RELATIONSHIP_ORGANIZER,
                    )
                }
            }
        }.onFailure { Log.w(TAG, "Teilnehmende nicht lesbar", it) }
        return list
    }

    /**
     * Intent „Termin anlegen“ für die Kalender-App (keine Schreibberechtigung nötig: der Nutzer bestätigt dort).
     * [dayStart] = Tagesbeginn in Millis; ganztägig.
     */
    fun insertIntent(title: String, description: String, dayStart: Long): Intent =
        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.Events.DESCRIPTION, description)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, dayStart)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, dayStart + 24L * 3600_000)
}
