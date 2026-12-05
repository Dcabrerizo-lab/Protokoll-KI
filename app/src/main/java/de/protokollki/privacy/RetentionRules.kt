package de.protokollki.privacy

import de.protokollki.data.ApprovalStatus
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus

/*
 * Reine Regeln der Löschfristen (ohne android.*, per JVM-Unit-Test prüfbar). Gleiche Regeln wie
 * pc/pkpc/core.py (Klasse Retention); Paritätstest über app/src/test/resources/datenschutz_paritaet.json.
 */

internal const val DAY_MS = 24L * 60 * 60 * 1000

/**
 * Ist eine Aufnahme vom Zeitpunkt [createdAt] zum Zeitpunkt [now] (beides Epoch-Millis) älter als
 * [days] volle Tage? `days <= 0` bedeutet „nie löschen“. Zeitstempel in der Zukunft (Uhr verstellt)
 * gelten nie als abgelaufen.
 */
fun isExpired(createdAt: Long, now: Long, days: Int): Boolean {
    if (days <= 0 || createdAt <= 0L || now < createdAt) return false
    return now - createdAt >= days * DAY_MS
}

/**
 * Beginn der Löschfrist: Sitzungsdatum, bei importierten alten Protokollen aber der Zeitpunkt des Imports
 * (sonst wären ältere Importe sofort nach der Auswertung wieder gelöscht). Importe ohne bekannten
 * Importzeitpunkt: 0 = nie automatisch löschen (im Zweifel behalten). Wie retention_start in pc/pkpc/core.py.
 */
fun retentionStart(m: Meeting): Long = if (m.importedFrom != null) m.importedAt else m.createdAt

/**
 * Soll das Audio dieser Besprechung jetzt gelöscht werden? Nur wenn die Frist abgelaufen ist, das
 * Audio noch da ist und die Besprechung fertig verarbeitet wurde. Laufende Aufnahmen/Verarbeitungen
 * und noch nicht transkribierte Aufnahmen werden nie angerührt – sonst ginge die Besprechung
 * unwiederbringlich verloren.
 */
fun shouldDeleteAudio(m: Meeting, now: Long, days: Int): Boolean =
    !m.audioDeleted &&
        m.status == MeetingStatus.DONE &&
        m.segments.isNotEmpty() &&
        isExpired(retentionStart(m), now, days) &&
        !isRetentionExempt(m)

/**
 * Von Löschfristen ausgenommen: „Nicht automatisch löschen“ ([Meeting.keep]) und alles, was gerade
 * aufgenommen oder verarbeitet wird (wie ACTIVE_STATES am PC).
 */
fun isRetentionExempt(m: Meeting): Boolean = m.keep || m.status == MeetingStatus.RECORDING || m.isBusy

/**
 * Soll die ganze Besprechung jetzt gelöscht werden? Frist abgelaufen, nicht ausgenommen und nicht
 * freigegeben: Freigegebene Protokolle sind die verbindliche Fassung und werden nie automatisch ganz
 * gelöscht (ihre Aufnahme fällt weiter unter [shouldDeleteAudio]).
 */
fun shouldDeleteMeeting(m: Meeting, now: Long, days: Int): Boolean =
    isExpired(retentionStart(m), now, days) &&
        m.approval.status != ApprovalStatus.FREIGEGEBEN &&
        !isRetentionExempt(m)

/** Was die Löschfristen mit einer Besprechung tun (die ganze Besprechung hat Vorrang vor der Aufnahme). */
enum class RetentionAction { NONE, AUDIO, MEETING }

fun retentionAction(m: Meeting, now: Long, audioDays: Int, meetingDays: Int): RetentionAction = when {
    shouldDeleteMeeting(m, now, meetingDays) -> RetentionAction.MEETING
    shouldDeleteAudio(m, now, audioDays) -> RetentionAction.AUDIO
    else -> RetentionAction.NONE
}

/** Wie viele Besprechungen bzw. Aufnahmen neue Fristen sofort löschen würden (Vorschau beim Verkürzen). */
data class RetentionImpact(val meetings: Int, val audio: Int) {
    val isEmpty get() = meetings == 0 && audio == 0
}

fun retentionImpact(all: List<Meeting>, now: Long, audioDays: Int, meetingDays: Int): RetentionImpact {
    val actions = all.map { retentionAction(it, now, audioDays, meetingDays) }
    return RetentionImpact(actions.count { it == RetentionAction.MEETING }, actions.count { it == RetentionAction.AUDIO })
}

/** Grund im Löschprotokoll, z. B. „Frist 30 Tage“ (Wortlaut wie am PC). */
fun retentionReason(days: Int): String = "Frist $days Tage"
