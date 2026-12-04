package de.protokollki.i18n

/**
 * Englische Texte des Assistenten (Vorbereitung „Für die nächste Sitzung“, Wochenübersicht, Live-Hinweis zur
 * Tagesordnung) und der Vorlagenpakete. Eigener Teil von [EnTexts].
 */
internal object EnAssistentTexts {
    fun map(): Map<String, String> = mapOf(
        // Vorbereitung
        "Für die nächste Sitzung" to "For the next meeting",
        "Vorbereitung" to "Preparation",
        "Vorbereitung öffnen" to "Open preparation",
        "Vorbereitung ansehen: offene Punkte, Fristen, Tagesordnung" to "View preparation: open items, deadlines, agenda",
        "Vorschlag für die Tagesordnung ansehen" to "View suggested agenda",
        "Offene Punkte, Fristen, Tagesordnung" to "Open items, deadlines, agenda",
        "Um {0}: {1}" to "At {0}: {1}",
        "Termin" to "Appointment",
        "Termin: {0}" to "Appointment: {0}",
        "Letztes Protokoll" to "Last minutes",
        "Letztes Protokoll: {0} vom {1}" to "Last minutes: {0} of {1}",
        "Reihe: {0}" to "Series: {0}",
        "automatisch" to "automatic",
        "Zusammengestellt auf diesem Gerät aus dem letzten Protokoll der Reihe, offenen Aufgaben und Beschlüssen." to
            "Compiled on this device from the last minutes of the series, open tasks and decisions.",
        "Noch nichts vorzubereiten: keine frühere Sitzung dieser Reihe und keine offenen Aufgaben." to
            "Nothing to prepare yet: no earlier meeting of this series and no open tasks.",
        "Vorschlag Tagesordnung" to "Suggested agenda",
        "Als Tagesordnung übernehmen" to "Use as agenda",
        "Aufnahme mit dieser Tagesordnung starten" to "Start recording with this agenda",
        "Offene Punkte aus dem letzten Protokoll" to "Open items from the last minutes",
        "Offene Aufgaben ({0})" to "Open tasks ({0})",
        "Offene Beschlüsse" to "Open decisions",
        "Offene Beschlüsse ({0})" to "Open decisions ({0})",
        "Fristen" to "Deadlines",
        "bis {0}" to "by {0}",
        "Eröffnung und Genehmigung des Protokolls vom {0}" to "Opening and approval of the minutes of {0}",
        "Rückblick auf die Besprechung vom {0}" to "Review of the meeting of {0}",
        "Stand der offenen Aufgaben ({0})" to "Status of open tasks ({0})",
        "Stand der offenen Aufgaben ({0}, davon {1} überfällig)" to "Status of open tasks ({0}, {1} of them overdue)",
        "Umsetzung offener Beschlüsse ({0})" to "Implementation of open decisions ({0})",
        "Termine und Fristen" to "Dates and deadlines",
        "Verschiedenes" to "Any other business",
        // Wochenübersicht
        "Diese Woche" to "This week",
        "Diese Woche (KW {0})" to "This week (week {0})",
        "Wochenübersicht" to "Weekly overview",
        "Besprechungen, Aufgaben, Beschlüsse" to "Meetings, tasks, decisions",
        "KW {0}: {1} bis {2}" to "Week {0}: {1} to {2}",
        "Vorherige Woche" to "Previous week",
        "Nächste Woche" to "Next week",
        "{0} neue Aufgaben" to "{0} new tasks",
        "{0} erledigt" to "{0} done",
        "{0} Besprechungen · {1} neue Aufgaben · {2} erledigt · {3} überfällig" to "{0} meetings · {1} new tasks · {2} done · {3} overdue",
        "{0} neu, {1} erledigt, {2} überfällig" to "{0} new, {1} done, {2} overdue",
        "In dieser Woche gab es keine Besprechungen und nichts ist überfällig." to "There were no meetings this week and nothing is overdue.",
        "Neue Aufgaben" to "New tasks",
        "Erledigte Aufgaben" to "Completed tasks",
        "Überfällige Aufgaben" to "Overdue tasks",
        "In den nächsten 7 Tagen fällig" to "Due in the next 7 days",
        "Beschluss" to "Decision",
        "Status" to "Status",
        // Live-Hinweis
        "Alle TOPs angesprochen" to "All agenda items covered",
        "{0} von {1} TOPs angesprochen" to "{0} of {1} agenda items covered",
        "Noch offen: {0}" to "Still open: {0}",
        // Einstellungen
        "Assistent" to "Assistant",
        "Vorbereitung vor Terminen" to "Preparation before appointments",
        "Vor dem nächsten Kalendertermin eine Benachrichtigung „Für die nächste Sitzung“: offene Punkte, Fristen und Vorschlag für die Tagesordnung." to
            "Before your next calendar appointment, a “For the next meeting” notification: open items, deadlines and a suggested agenda.",
        "Braucht „Kalender lesen“ (Komfort). Die Vorbereitung ist auch ohne Kalender im Reiter „Aufgaben“ erreichbar." to
            "Needs “Read calendar” (Convenience). Without the calendar, the preparation is available in the “Tasks” tab.",
        "{0} Minuten vorher" to "{0} minutes before",
        "Einmal pro Woche eine Benachrichtigung „Diese Woche“: Besprechungen, erledigte, neue und überfällige Aufgaben, Beschlüsse." to
            "Once a week a “This week” notification: meetings, completed, new and overdue tasks, decisions.",
        "Uhrzeit der Wochenübersicht" to "Time of the weekly overview",
        "Benachrichtigungen sind für Protokoll KI ausgeschaltet." to "Notifications are turned off for Protokoll KI.",
        "Live-Hinweis zur Tagesordnung" to "Live agenda hint",
        "Während der Aufnahme mit Live-Mitschrift dezent zeigen, welche TOPs schon angesprochen wurden (Stichwort-Abgleich)." to
            "While recording with live transcript, quietly show which agenda items have already been covered (keyword match).",
        "Montag" to "Monday", "Dienstag" to "Tuesday", "Mittwoch" to "Wednesday", "Donnerstag" to "Thursday",
        "Freitag" to "Friday", "Samstag" to "Saturday", "Sonntag" to "Sunday",
        // Vorlagenpakete
        "Vorlagen" to "Templates",
        "Vorlagenpakete" to "Template packs",
        "Vorlagenpakete und Import" to "Template packs and import",
        "Fertige Vorlagen je Arbeitsfeld. Übernommene Vorlagen erscheinen unter „Eigene Vorlagen“ und lassen sich anpassen. Für alle Geräte der Einrichtung: Paket auf dem Hausserver importieren." to
            "Ready-made templates for each field of work. Added templates appear under “Custom templates” and can be adjusted. For all devices of your organisation: import the pack on the house server.",
        "Übernommen" to "Added",
        "Aus Datei importieren (.json)" to "Import from file (.json)",
        "Eigene Vorlagen als Datei teilen ({0})" to "Share custom templates as a file ({0})",
        "Alle Vorlagen sind schon vorhanden." to "All templates are already there.",
        "Vorlage „{0}“ hinzugefügt." to "Template “{0}” added.",
        "{0} Vorlagen hinzugefügt." to "{0} templates added.",
        "Die Datei ist keine Vorlagendatei (JSON)." to "The file is not a template file (JSON).",
        "Die Datei enthält keine Vorlagen." to "The file contains no templates.",
        "Die Datei ist zu groß." to "The file is too large.",
    )
}
