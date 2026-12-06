package de.protokollki.i18n

/**
 * Englische Texte für Belege je Satz und „Beim Speichern schwärzen“.
 * Eigener Teil von [EnTexts] (Methodengröße der JVM, leichtere Zusammenführung).
 */
internal object EnBelegeTexts {
    fun map(): Map<String, String> = mapOf(
        // Belege je Satz
        "Nicht im Transkript gefunden" to "Not found in the transcript",
        "Belege" to "Sources",
        "[?] = nicht im Transkript gefunden" to "[?] = not found in the transcript",
        "Belege im Export" to "Sources in exports",
        "Hinter jedem Satz eine Fußnote mit Zeitmarke und Sprecher der Aufnahmestelle; „[?]“ = nicht im Transkript gefunden." to
            "A footnote after every sentence with the time and speaker of the recording passage; “[?]” = not found in the transcript.",
        // Beim Speichern schwärzen
        "Beim Speichern schwärzen" to "Redact when saving",
        "Nach der Verarbeitung werden Transkript, Protokoll, Aufgaben und Fassungen nur geschwärzt gespeichert: Namen werden zu „Person A“ (dieselbe Person bleibt über Sitzungen gleich), dazu „Immer schwärzen“, Telefonnummern, Adressen. Ein Original wird nicht aufbewahrt." to
            "After processing, transcript, minutes, tasks and versions are stored only in redacted form: names become “Person A” (the same person keeps the same label across meetings), plus “Always redact”, phone numbers, addresses. No original is kept.",
        "Aufnahme danach löschen" to "Then delete the recording",
        "Die Aufnahme enthält die Namen weiterhin. Ohne Aufnahme lassen sich Belege nur lesen, nicht abspielen." to
            "The recording still contains the names. Without it, sources can only be read, not played.",
        "Geschwärzt gespeichert" to "Stored redacted",
    )
}
