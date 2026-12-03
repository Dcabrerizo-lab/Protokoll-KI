package de.protokollki.i18n

/**
 * Englische Texte der Komfort-Funktionen (Erinnerungen, Schnellstart, Kalender, Filter, Einwilligung, Mikrofon).
 * Eigener Teil von [EnTexts] (Methodengröße der JVM, leichtere Zusammenführung).
 */
internal object EnTextsKomfort {
    fun texts(): Map<String, String> = mapOf(
        // Einwilligung
        "Alle Anwesenden wurden über die Aufnahme informiert." to "All attendees were informed about the recording.",
        "Alle Anwesenden informieren" to "Inform everyone present",
        "Bitte sagen Sie vor dem Start allen Anwesenden, dass aufgenommen wird, und holen Sie ihre Zustimmung ein." to
            "Before you start, please tell everyone present that you are recording and ask for their consent.",
        "Wer das nichtöffentlich gesprochene Wort ohne Einverständnis aufnimmt, macht sich strafbar (§ 201 StGB). Nach der DSGVO braucht die Aufnahme eine Rechtsgrundlage, in der Regel die Einwilligung. Protokoll KI verarbeitet alles nur auf diesem Gerät." to
            "Recording private conversations without consent is a criminal offence in Germany (Section 201 StGB). Under the GDPR, a recording needs a legal basis, usually consent. Protokoll KI processes everything on this device only.",
        "Im Protokollkopf wird vermerkt: „{0}“" to "The minutes header will state: “{0}”",
        "Nicht mehr anzeigen" to "Don't show again",
        "Alle sind informiert" to "Everyone is informed",
        "Einwilligungs-Hinweis vor der Aufnahme" to "Consent reminder before recording",
        "Erinnert daran, alle Anwesenden zu informieren und ihre Zustimmung einzuholen (§ 201 StGB, DSGVO)." to
            "Reminds you to inform everyone present and obtain their consent (Section 201 StGB, GDPR).",
        "Vermerk im Protokollkopf" to "Note in the minutes header",
        "Neue Aufnahmen erhalten den Satz „{0}“" to "New recordings get the sentence “{0}”",
        // Mikrofon
        "Mikrofon: {0}" to "Microphone: {0}",
        "Eingebautes Mikrofon" to "Built-in microphone",
        "Kabel/USB-Mikrofon" to "Wired/USB microphone",
        "Bluetooth-Headset" to "Bluetooth headset",
        "Gilt ab der nächsten Aufnahme. Ist das gewählte Mikrofon nicht angeschlossen, nimmt Android das eingebaute." to
            "Applies from the next recording. If the selected microphone is not connected, Android uses the built-in one.",
        "Mikrofon wählen" to "Choose microphone",
        "angeschlossen" to "connected",
        "nicht angeschlossen" to "not connected",
        // Kalender
        "Termin übernehmen: {0}" to "Use calendar event: {0}",
        "{0} Teilnehmende" to "{0} attendees",
        "{0} TOPs" to "{0} items",
        "Vorschlag ausblenden" to "Hide suggestion",
        "Kalender lesen" to "Read calendar",
        "Beim Start einer Aufnahme den laufenden oder nächsten Termin vorschlagen und Titel, Teilnehmende (nur Namen) und Tagesordnung übernehmen. Nichts verlässt das Gerät." to
            "When a recording starts, suggest the current or next calendar event and take over title, attendees (names only) and agenda. Nothing leaves the device.",
        "Kein Zugriff auf den Kalender. Sie können ihn in den Android-Einstellungen erlauben." to
            "No access to the calendar. You can allow it in the Android settings.",
        // Einstellungen „Komfort“ und Erinnerungen
        "Komfort" to "Convenience",
        "Erinnerung an fällige Aufgaben" to "Reminder for due tasks",
        "Einmal am Tag eine Benachrichtigung mit heute fälligen und überfälligen Aufgaben – mit „Erledigt“, „Öffnen“ und „In Kalender“." to
            "Once a day, a notification with tasks due today and overdue tasks – with “Done”, “Open” and “To calendar”.",
        "Uhrzeit: {0}" to "Time: {0}",
        "Jetzt anzeigen" to "Show now",
        "Benachrichtigungen sind für Protokoll KI ausgeschaltet. Ohne sie erscheinen keine Erinnerungen." to
            "Notifications are turned off for Protokoll KI. Without them, no reminders appear.",
        "Erlauben" to "Allow",
        "Uhrzeit der Erinnerung" to "Reminder time",
        "Überfällig seit {0}" to "Overdue since {0}",
        "Heute fällig" to "Due today",
        "In Kalender" to "To calendar",
        "1 Aufgabe fällig" to "1 task due",
        "{0} Aufgaben fällig" to "{0} tasks due",
        "und {0} weitere" to "and {0} more",
        "Verantwortlich: {0}" to "Responsible: {0}",
        "Aus der Besprechung „{0}“" to "From the meeting “{0}”",
        // Schnellstart
        "Läuft – tippen zum Beenden" to "Running – tap to stop",
        "Tippen zum Starten" to "Tap to start",
        "Aufnahme beenden" to "Stop recording",
        "Aufnehmen" to "Record",
        "Heute keine Aufgaben fällig" to "No tasks due today",
        "1 Aufgabe heute fällig" to "1 task due today",
        "{0} Aufgaben heute fällig" to "{0} tasks due today",
        // Liste: Filter, Sortierung, Schlagworte
        "Neueste zuerst" to "Newest first",
        "Älteste zuerst" to "Oldest first",
        "Titel A–Z" to "Title A–Z",
        "Längste zuerst" to "Longest first",
        "Meiste offene Aufgaben" to "Most open tasks",
        "Alle Zeiträume" to "Any time",
        "Letzte 7 Tage" to "Last 7 days",
        "Letzte 30 Tage" to "Last 30 days",
        "Letzte 3 Monate" to "Last 3 months",
        "Letztes Jahr" to "Last year",
        "Schlagwort" to "Tag",
        "Alle Schlagworte" to "All tags",
        "Alle Vorlagen" to "All templates",
        "Person" to "Person",
        "Alle Personen" to "All people",
        "Zeitraum" to "Period",
        "Offene Aufgaben" to "Open tasks",
        "{0} von {1} Besprechungen" to "{0} of {1} meetings",
        "Filter zurücksetzen" to "Reset filters",
        "Keine Besprechung passt zum Filter" to "No meeting matches the filter",
        "Schlagworte" to "Tags",
        "Zum Ordnen und Filtern, z. B. Fall, Team, Projekt oder Gremium. Bleibt auf diesem Gerät." to
            "For organising and filtering, e.g. case, team, project or committee. Stays on this device.",
        "Schlagwort hinzufügen (mehrere mit Komma)" to "Add tag (several separated by commas)",
        "Besprechung löschen" to "Delete meeting",
    )
}
