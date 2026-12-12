package de.protokollki.service

import de.protokollki.data.MeetingStatus
import de.protokollki.data.Segment

/** Entscheidungen des [ProcessingService] ohne Android-Abhängigkeit (prüfbar in RegressionTest). */
internal object ProcessingRules {
    /**
     * Bricht die Transkription mit einem Fehler ab, steht erst ein Teil des Gesprochenen da. Bliebe er
     * stehen, schriebe „Erneut versuchen“ ein Protokoll nur aus diesem Anfang (und meldete „fertig“).
     */
    fun segmentsAfterFailure(status: MeetingStatus, segments: List<Segment>): List<Segment> =
        if (status == MeetingStatus.TRANSCRIBING) emptyList() else segments

    /** true = [id] wartet nur (eine andere läuft gerade): nur aus der Schlange nehmen, die laufende nicht abbrechen. */
    fun cancelOnlyQueued(id: String?, running: String?): Boolean =
        id != null && running != null && id != running
}
