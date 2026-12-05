package de.protokollki.i18n

/**
 * Englische Texte der Live-Sprecher (Sprecher schon während der Aufnahme).
 * Eigener Teil von [EnTexts] (leichtere Zusammenführung paralleler Arbeiten).
 */
internal object EnLiveTexts {
    fun map(): Map<String, String> = mapOf(
        "Live-Mitschrift · vorläufig, Sprecher geschätzt" to "Live transcript · preliminary, speakers estimated",
        "Automatisch erkannt, Sprecher geschätzt. Verzögerung einige Sekunden; kursiver Text ist vorläufig." to
            "Recognised automatically, speakers estimated. Delay of a few seconds; italic text is preliminary.",
        "Sprecher live anzeigen" to "Show speakers live",
        "Sprecher live anzeigen (experimentell)" to "Show speakers live (experimental)",
        "Schon während der Aufnahme zeigen, wer spricht (eingelernte Stimmen mit Namen). Vorläufig – maßgeblich ist die Sprechererkennung nach „Fertig“. Braucht etwas mehr Akku." to
            "Show who is speaking while recording (enrolled voices by name). Preliminary – the speaker detection after “Done” is what counts. Uses a little more battery.",
    )
}
