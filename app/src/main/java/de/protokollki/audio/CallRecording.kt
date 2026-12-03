package de.protokollki.audio

/**
 * Erkennt Anrufaufnahmen der eingebauten Telefon-Apps am Dateinamen (rein, ohne Android). Samsung legt sie
 * z. B. als „Anrufaufnahme Max_231204_101530.m4a“ bzw. „Call recording Max_…“ unter Recordings/Call ab,
 * andere Hersteller mit der Rufnummer am Anfang („+4917012345678_20261204…“, „0301234567 2026-12-04 …“).
 */
object CallRecording {
    private val WORDS = Regex(
        "(?i)(anrufaufnahme|anruf[ _-]?aufzeichnung|gesprächsaufnahme|gespraechsaufnahme|telefonat|" +
            "call[ _-]?record(ing)?|callrec|voice[ _-]?call|phone[ _-]?call|record[ _-]?call)",
    )
    // Rufnummer am Anfang: international (+49…, 0049…) oder mit Vorwahl (030…, 0170…). Nicht: Datumsnamen
    // wie „20261204_101530.m4a“ gewöhnlicher Sprachaufnahmen.
    private val NUMBER_START = Regex("^\\s*(?:(?:\\+|00)[1-9]|0[1-9])[\\d ()/-]{5,}\\d")

    fun looksLikeCall(fileName: String?): Boolean {
        if (fileName.isNullOrBlank()) return false
        val name = fileName.substringAfterLast('/')
        return WORDS.containsMatchIn(name) || NUMBER_START.containsMatchIn(name)
    }
}
