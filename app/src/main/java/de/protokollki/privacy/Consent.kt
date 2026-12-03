package de.protokollki.privacy

import de.protokollki.data.Branche
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingConsent
import de.protokollki.engine.Lang

/*
 * Einwilligung der Anwesenden (reine Logik, ohne android.*). Gespeichert in Meeting.consent im selben
 * JSON wie am PC (docs/freigabe.md); der Vermerk im Export steht in ExportContent.consentNote.
 */
object Consent {

    /** Text der Einwilligung (zum Vorlesen bzw. zum Zeigen beim Abhaken). */
    fun defaultText(lang: Lang = Lang.DE): String = if (lang == Lang.EN) {
        "This meeting is being recorded so that minutes can be written. The recording stays on this device, " +
            "is processed only here and is deleted according to the retention period. " +
            "Does everyone present agree to the recording?"
    } else {
        "Diese Besprechung wird aufgezeichnet, damit ein Protokoll erstellt werden kann. Die Aufnahme bleibt " +
            "auf diesem Gerät, wird nur hier ausgewertet und nach der Löschfrist gelöscht. " +
            "Sind alle Anwesenden mit der Aufnahme einverstanden?"
    }

    private val GENERIC = Regex(
        "^(?:person|sprecher(?:in)?|speaker|teilnehmer(?:in)?)\\s*\\d+$|^ich$|^protokoll$", RegexOption.IGNORE_CASE,
    )

    /**
     * Namen zum Abhaken: vorab eingetragene Teilnehmende, benannte Sprecher, Leitung und Protokollführung,
     * bereits bestätigte Namen; ohne Doppelte und ohne allgemeine Namen wie „Person 2“.
     */
    fun candidates(m: Meeting): List<String> {
        val out = mutableListOf<String>()
        val seen = HashSet<String>()
        fun add(raw: String?) {
            val n = (raw ?: "").replace(Regex("\\s+"), " ").trim()
            if (n.length >= 2 && !GENERIC.matches(n) && seen.add(n.lowercase())) out += n
        }
        m.participants.forEach(::add)
        m.speakers.forEach { add(it.name) }
        add(m.chair)
        add(m.minuteTaker)
        m.consent?.participants?.forEach(::add)
        return out
    }

    /** Einwilligung per Abhaken: [confirmed] von [listed] Personen. */
    fun checked(confirmed: List<String>, listed: Int, at: Long, text: String): MeetingConsent {
        val names = confirmed.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        return MeetingConsent(
            method = MeetingConsent.METHOD_CHECKED, at = at, participants = names, text = text,
            total = maxOf(listed, names.size),
        )
    }

    /** Ausgesprochene Einwilligung: Stelle [start]..[end] Sekunden der Aufnahme (vertauscht wird korrigiert). */
    fun spoken(start: Float, end: Float, at: Long, text: String, participants: List<String> = emptyList()): MeetingConsent {
        val a = start.coerceAtLeast(0f)
        val b = end.coerceAtLeast(0f)
        return MeetingConsent(
            method = MeetingConsent.METHOD_SPOKEN, at = at, participants = participants, text = text,
            audioStart = minOf(a, b), audioEnd = maxOf(a, b),
        )
    }

    /** „0:00–0:12“ für eine gesprochene Einwilligung (wie im Exportvermerk). */
    fun range(c: MeetingConsent): String = "${mmss(c.audioStart)}–${mmss(c.audioEnd)}"

    fun mmss(sec: Float): String {
        val s = sec.toInt().coerceAtLeast(0)
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** Branchen, in denen „Einwilligung vor jeder Aufnahme abfragen“ empfohlen wird. */
    fun recommendedFor(b: Branche): Boolean =
        b == Branche.MEDIZIN || b == Branche.PFLEGE || b == Branche.SOZIAL || b == Branche.MITBESTIMMUNG
}
