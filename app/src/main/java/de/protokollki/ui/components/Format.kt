package de.protokollki.ui.components

import de.protokollki.engine.Lang
import de.protokollki.i18n.Tr
import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Gebietsschema der Oberfläche (Zahlen, Datumsangaben): Deutsch, Englisch (britisch, Tag vor Monat) bzw. die
 * Oberflächensprache; Arabisch mit lateinischen Ziffern (wie Uhrzeiten und Zahlen im Transkript).
 */
val GermanLocale: Locale get() = when (Tr.ui) {
    Lang.DE -> Locale.GERMANY
    Lang.EN -> Locale.UK
    Lang.AR -> Locale.forLanguageTag("ar-u-nu-latn")
    else -> Tr.ui.locale
}

/** 1:02:03 bzw. 12:34 */
fun formatDuration(sec: Float): String {
    val total = sec.coerceAtLeast(0f).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(GermanLocale, "%d:%02d:%02d", h, m, s)
    else String.format(GermanLocale, "%d:%02d", m, s)
}

/** Immer HH:MM:SS (Aufnahme-Timer). */
fun formatClock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return String.format(
        GermanLocale, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60
    )
}

/** Lesbare Dauer: „45 Sek.“, „12 Min.“, „1 Std. 5 Min.“ */
fun formatDurationWords(sec: Float): String {
    val total = sec.coerceAtLeast(0f).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    return when {
        total < 60 -> trf("{0} Sek.", total)
        h == 0L -> trf("{0} Min.", m)
        m == 0L -> trf("{0} Std.", h)
        else -> trf("{0} Std. {1} Min.", h, m)
    }
}

/** „Mo., 23. November 2026“ */
fun formatDate(millis: Long): String =
    SimpleDateFormat(tr("EEE, d. MMMM yyyy"), GermanLocale).format(Date(millis))

/** „23.11.2026“ */
fun formatDateShort(millis: Long): String =
    SimpleDateFormat(tr("dd.MM.yyyy"), GermanLocale).format(Date(millis))

/** „14:05“ */
fun formatTime(millis: Long): String =
    SimpleDateFormat("HH:mm", GermanLocale).format(Date(millis))

private fun dayStart(millis: Long): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** Gruppenüberschrift: „Heute“, „Gestern“ oder „Montag, 21. November“. */
fun formatDayHeader(millis: Long, now: Long = System.currentTimeMillis()): String {
    val today = dayStart(now)
    val day = dayStart(millis)
    val yesterday = Calendar.getInstance().apply {
        timeInMillis = today; add(Calendar.DAY_OF_YEAR, -1)
    }.timeInMillis
    val sameYear = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR) ==
        Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.YEAR)
    return when (day) {
        today -> tr("Heute")
        yesterday -> tr("Gestern")
        else -> SimpleDateFormat(
            if (sameYear) tr("EEEE, d. MMMM") else tr("EEEE, d. MMMM yyyy"), GermanLocale
        ).format(Date(millis))
    }
}

/** Schlüssel für die Tagesgruppierung. */
fun dayKey(millis: Long): Long = dayStart(millis)

/** „2,4 GB“ */
fun formatGb(bytes: Long): String = String.format(GermanLocale, tr("%.1f GB"), bytes / 1e9)

/** „7,3 GB“ */
fun formatRam(gb: Double): String = String.format(GermanLocale, tr("%.1f GB"), gb)

/** Initialen für Avatare: „Anna Schmidt“ -> „AS“, „Person 3“ -> „P3“. */
fun initialsOf(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase(GermanLocale)
        else -> {
            val second = parts[1]
            val b = if (second.all { it.isDigit() }) second.take(2) else second.take(1)
            (parts[0].take(1) + b).uppercase(GermanLocale)
        }
    }
}

/** Meldung bei fehlgeschlagenem Export; „Speicher voll“ mit Handlungsanweisung statt „ENOSPC …“. */
fun exportFailedText(e: Throwable): String =
    if (de.protokollki.engine.DiskSpace.isDiskFull(e)) tr(de.protokollki.engine.DiskSpace.FULL_MESSAGE)
    else trf("Export fehlgeschlagen: {0}", e.message?.takeIf { it.isNotBlank() } ?: tr("unbekannter Fehler"))
