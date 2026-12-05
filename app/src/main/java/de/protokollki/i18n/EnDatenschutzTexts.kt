package de.protokollki.i18n

/** Englische Texte zu Einwilligung, Löschfristen, Löschprotokoll und „Geschwärzt exportieren“ (DatenschutzUi.kt, PrivacySettings.kt). */
internal object EnDatenschutzTexts {
    fun map(): Map<String, String> = mapOf(
        // Einwilligung
        "Einwilligung erfassen" to "Record consent",
        "Einwilligung: gesprochen {0}, {1}" to "Consent: spoken {0}, {1}",
        "Einwilligung: {0} von {1}, abgehakt {2}" to "Consent: {0} of {1}, checked {2}",
        "Einwilligung: {0}, abgehakt {1}" to "Consent: {0}, checked {1}",
        "Abhaken" to "Check off",
        "Gesprochen" to "Spoken",
        "Bitte zu Beginn vorlesen und die Zustimmung abwarten:" to "Please read this out at the start and wait for agreement:",
        "Text der Einwilligung" to "Consent text",
        "Anwesende, die zugestimmt haben" to "Attendees who agreed",
        "Noch keine Namen – unten hinzufügen." to "No names yet – add them below.",
        "Name hinzufügen" to "Add name",
        "Einwilligung speichern ({0} von {1})" to "Save consent ({0} of {1})",
        "Eine gesprochene Einwilligung wird während der Aufnahme markiert. Für diese Besprechung bitte abhaken." to
            "Spoken consent is marked during the recording. For this meeting, please check off the attendees.",
        "Beginn markieren – jetzt vorlesen" to "Mark start – read out now",
        "Beginn markiert bei {0}" to "Start marked at {0}",
        "Ende markieren und speichern" to "Mark end and save",
        "Einwilligung entfernen" to "Remove consent",
        "Einwilligung vor jeder Aufnahme abfragen" to "Ask for consent before every recording",
        "Empfohlen für {0}: vor der Aufnahme erscheint der Hinweis mit „Einwilligung erfassen“ (abhaken oder gesprochen)." to
            "Recommended for {0}: before recording, the notice offers “Record consent” (check off or spoken).",
        "Vor der Aufnahme erscheint der Hinweis mit „Einwilligung erfassen“ (abhaken oder gesprochen); steht im Protokoll." to
            "Before recording, the notice offers “Record consent” (check off or spoken); it is noted in the minutes.",
        // Löschfristen
        "Nicht automatisch löschen" to "Do not delete automatically",
        "1 Jahr" to "1 year",
        "10 Jahre" to "10 years",
        "Ganze Besprechung löschen nach" to "Delete entire meeting after",
        "Gezählt ab dem Tag der Besprechung. Ausgenommen: freigegebene Protokolle, „Nicht automatisch löschen“ und laufende Aufnahmen." to
            "Counted from the day of the meeting. Excluded: approved minutes, “Do not delete automatically” and ongoing recordings.",
        "Löschfrist aktiv: Dieses importierte Protokoll wird {0} Tage nach dem Import automatisch gelöscht. Behalten: in der Besprechung „Nicht automatisch löschen“ wählen." to
            "Retention period active: these imported minutes will be deleted automatically {0} days after the import. To keep them, choose “Do not delete automatically” in the meeting.",
        "Löschfrist verkürzen?" to "Shorten retention period?",
        "Würde sofort löschen:" to "Would delete immediately:",
        "• {0} Besprechungen vollständig" to "• {0} meetings entirely",
        "• {0} Aufnahmen (Transkript und Protokoll bleiben)" to "• {0} recordings (transcript and minutes remain)",
        "Das kann nicht rückgängig gemacht werden. Jede Löschung steht im Löschprotokoll." to
            "This cannot be undone. Every deletion is recorded in the deletion log.",
        "Löschprotokoll" to "Deletion log",
        "Nur Datum, Kennung der Besprechung, was gelöscht wurde und der Grund – keine Titel oder Namen." to
            "Only date, meeting ID, what was deleted and the reason – no titles or names.",
        "Noch nichts gelöscht." to "Nothing deleted yet.",
        "Als CSV teilen" to "Share as CSV",
        "von Hand gelöscht" to "deleted manually",
        "Alle Daten gelöscht" to "All data deleted",
        // Geschwärzt exportieren
        "Geschwärzt exportieren …" to "Export redacted …",
        "Geschwärzt exportieren" to "Export redacted",
        "Namen werden zu „Person A“, „Person B“ …, andere Begriffe zu „[geschwärzt]“. Telefonnummern, E-Mail-Adressen, IBAN, Geburtsdaten und Adressen werden immer ersetzt. Fotos und Unterschriften sind nicht enthalten." to
            "Names become “Person A”, “Person B” …, other terms become “[geschwärzt]”. Phone numbers, e-mail addresses, IBANs, dates of birth and addresses are always replaced. Photos and signatures are not included.",
        "Begriffe" to "Terms",
        "Begriff hinzufügen" to "Add term",
        "Fundstellen" to "Occurrences",
        "Haken entfernen, damit eine Fundstelle stehen bleibt (z. B. die Telefonnummer der eigenen Einrichtung)." to
            "Uncheck an occurrence to keep it (e.g. your own organisation's phone number).",
        "Die Schwärzung arbeitet mit Listen und Mustern. Ergebnis vor der Weitergabe immer lesen." to
            "Redaction works with lists and patterns. Always read the result before passing it on.",
        "Erkannt" to "Detected",
        "Ergänzt" to "Added",
    )
}
