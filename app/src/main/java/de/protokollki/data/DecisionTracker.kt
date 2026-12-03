package de.protokollki.data

import de.protokollki.engine.ProtocolGenerator
import java.time.LocalDate

/**
 * Beschlussregister mit den gespeicherten Besprechungen ([MeetingRepository]); die Logik steckt in
 * [DecisionRegister]. Offene Beschlüsse laufen wie offene Aufgaben ([TaskTracker]) durch die Nachverfolgung:
 * Sie stehen im Protokoll-Prompt der nächsten Sitzung derselben Art, und als umgesetzt erkannte werden hier
 * abgehakt.
 */
object DecisionTracker {

    /** Anzeigename der Art (eigene Vorlage mit ihrem Namen). */
    val label: (Meeting) -> String = { m -> runCatching { m.templateChoice.label }.getOrDefault(m.template.label) }

    fun register(art: String? = null, query: String = "", status: String? = null): List<DecisionRegister.Entry> =
        DecisionRegister.register(MeetingRepository.meetings.value, LocalDate.now(), art, query, status, label = label)

    fun arts(): List<Pair<String, String>> = DecisionRegister.arts(MeetingRepository.meetings.value, label)

    /** Offene Beschlüsse früherer Sitzungen derselben Art (für den Beginn der Sitzung). */
    fun openFor(meeting: Meeting): List<DecisionRegister.Entry> =
        runCatching { DecisionRegister.openFor(meeting, MeetingRepository.meetings.value, LocalDate.now(), label = label) }
            .getOrDefault(emptyList())

    /** Offene Beschlüsse als „offene Aufgaben“ für den Protokoll-Prompt, Kennungen ab A[start]. */
    fun openTasks(meeting: Meeting, start: Int, english: Boolean): List<ProtocolGenerator.OpenTask> =
        openFor(meeting).mapIndexed { i, e ->
            ProtocolGenerator.OpenTask("A${start + i}", DecisionRegister.taskId(e), e.meetingId,
                DecisionRegister.promptText(e, english), DecisionRegister.promptOwner(e, english))
        }

    /** Stand setzen (z. B. aus dem Register). */
    fun setState(meetingId: String, key: String, status: String, due: String? = null, note: String? = null) {
        MeetingRepository.update(meetingId) { DecisionRegister.withState(it, key, status, due, note, System.currentTimeMillis()) }
    }

    /** Als umgesetzt erkannter Beschluss (Kennung aus [DecisionRegister.taskId]); andere Kennungen: nichts. */
    fun markDone(meetingId: String, taskId: String, note: String): Boolean {
        val key = DecisionRegister.keyOfTaskId(taskId) ?: return false
        val origin = MeetingRepository.get(meetingId) ?: return false
        val current = DecisionRegister.entries(origin, LocalDate.now()).firstOrNull { it.key == key } ?: return false
        if (current.status != DecisionRegister.OPEN) return false
        setState(meetingId, key, DecisionRegister.DONE, note = note)
        return true
    }
}
