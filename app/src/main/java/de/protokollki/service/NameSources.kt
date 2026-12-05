package de.protokollki.service

import de.protokollki.data.Folder
import de.protokollki.data.FolderStore
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.engine.NameCanon
import de.protokollki.engine.VoiceProfiles

/**
 * Gelernte Namen ([NameCanon.learned]) wie Processor.learned_names auf dem PC: Stimmprofile, Ordner für
 * Klienten/Patienten, frühere Besprechungen (Teilnehmende, benannte Sprecher, Zuständige), neueste zuerst.
 */
object NameSources {
    fun learned(currentId: String): List<String> = runCatching {
        val entries = mutableListOf<String>()
        entries += VoiceProfiles.profiles.value.map { it.name }
        entries += FolderStore.folders.value.filter { it.type == Folder.TYPE_KLIENT || it.type == Folder.TYPE_PATIENT }
            .map { it.name }
        entries += fromMeetings(MeetingRepository.meetings.value, currentId)
        NameCanon.learned(entries)
    }.getOrDefault(emptyList())

    internal fun fromMeetings(meetings: List<Meeting>, currentId: String): List<String> {
        val out = mutableListOf<String>()
        for (m in meetings.sortedByDescending { it.createdAt }.take(300)) {
            if (m.id == currentId) continue
            out += m.participants
            out += m.speakers.filter { it.profileId != null || !(it.name.startsWith("Person ") || it.name.startsWith("Sprecher ")) }
                .map { it.name }
            out += m.tasks.map { it.owner }.filter { it.isNotBlank() && it != "offen" }
        }
        return out
    }
}
