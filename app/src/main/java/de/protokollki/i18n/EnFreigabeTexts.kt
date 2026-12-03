package de.protokollki.i18n

/** Englische Texte zu Freigabe, Verlauf, Untertiteln und Leichter Sprache (FreigabeScreen.kt, HistoryScreen.kt, CaptionsScreen.kt). */
internal object EnFreigabeTexts {
    fun map(): Map<String, String> = mapOf(
        // Freigabe
        "Freigabe & Unterschrift" to "Approval & signature",
        "Entwurf" to "Draft",
        "Zur Freigabe" to "For approval",
        "Freigegeben" to "Approved",
        "Freigegeben am {0} – Bearbeiten gesperrt" to "Approved on {0} – editing locked",
        "{0} von {1} Unterschriften" to "{0} of {1} signatures",
        "Das Protokoll ist freigegeben und gesperrt. Änderungen sind erst nach „Freigabe zurücknehmen“ möglich; das wird im Verlauf festgehalten." to
            "The minutes are approved and locked. Changes are only possible after “Withdraw approval”; this is recorded in the history.",
        "Alle Rollen unterschreiben, dann freigeben. Ändert sich der Inhalt vorher, verfallen die Unterschriften." to
            "All roles sign, then approve. If the content changes before that, the signatures become void.",
        "Unterschreiben Sie mit dem Finger oder einem Stift. Mit der ersten Unterschrift liegt das Protokoll zur Freigabe vor." to
            "Sign with your finger or a stylus. With the first signature the minutes are submitted for approval.",
        "Noch kein Protokoll vorhanden." to "No minutes yet.",
        "Zur Freigabe vorlegen" to "Submit for approval",
        "Es fehlt noch: {0}" to "Still missing: {0}",
        "Freigeben" to "Approve",
        "Zurück in den Entwurf" to "Back to draft",
        "Freigabe zurücknehmen" to "Withdraw approval",
        "Freigabe zurücknehmen?" to "Withdraw approval?",
        "Das Protokoll wird wieder zum Entwurf und kann bearbeitet werden. Die Unterschriften verfallen. Die Rücknahme steht mit Zeit und Name im Verlauf." to
            "The minutes become a draft again and can be edited. The signatures become void. The withdrawal is recorded with time and name in the history.",
        "Grund (optional)" to "Reason (optional)",
        "Zurücknehmen" to "Withdraw",
        "Ihr Name (für Verlauf und Freigabe)" to "Your name (for history and approval)",
        "Ohne Namen steht der Gerätename im Verlauf." to "Without a name, the device name appears in the history.",
        "Unterschreiben" to "Sign",
        "Unterschrift {0}" to "Signature {0}",
        "Neu unterschreiben" to "Sign again",
        "Entfernen" to "Remove",
        "Freigegeben am {0} durch {1}" to "Approved on {0} by {1}",
        "Freigegeben am {0}" to "Approved on {0}",
        "Prüfsumme (SHA-256)" to "Checksum (SHA-256)",
        "Inhalt unverändert seit der Freigabe." to "Content unchanged since approval.",
        "Achtung: Der Inhalt passt nicht mehr zur Prüfsumme der Freigabe." to "Warning: the content no longer matches the approval checksum.",
        "Unterschrift: {0}" to "Signature: {0}",
        "Datum: {0}" to "Date: {0}",
        "Hier unterschreiben" to "Sign here",
        "Unterschrift übernehmen" to "Use signature",
        "Die Unterschrift bleibt auf dem Gerät und erscheint im PDF und Word-Dokument." to
            "The signature stays on the device and appears in the PDF and Word document.",
        "Freigegeben – zum Bearbeiten erst die Freigabe zurücknehmen." to "Approved – withdraw the approval first to edit.",
        "Inhalt geändert – Unterschriften verworfen" to "Content changed – signatures discarded",
        // Export
        "Freigegeben am {0}." to "Approved on {0}.",
        "Freigegeben am {0} durch {1}." to "Approved on {0} by {1}.",
        "Prüfsumme (SHA-256): {0}" to "Checksum (SHA-256): {0}",
        "Spätere Änderungen am Inhalt sind an einer anderen Prüfsumme erkennbar." to "Later changes to the content can be recognised by a different checksum.",
        "Freigegeben {0} · SHA-256 {1}" to "Approved {0} · SHA-256 {1}",
        "Entwurf – zur Freigabe vorgelegt, noch nicht freigegeben." to "Draft – submitted for approval, not yet approved.",
        "Entwurf – nicht freigegeben" to "Draft – not approved",
        "[unterschrieben]" to "[signed]",
        // Verlauf
        "Verlauf" to "History",
        "Protokoll erstellt" to "Minutes created",
        "Protokoll neu erstellt" to "Minutes regenerated",
        "Von Hand bearbeitet" to "Edited by hand",
        "Älteren Stand wiederhergestellt" to "Earlier state restored",
        "Bisheriger Stand" to "Previous state",
        "Weitere Fassung erstellt" to "Additional version created",
        "Zur Freigabe vorgelegt" to "Submitted for approval",
        "Unterschrieben" to "Signed",
        "Freigabe zurückgenommen" to "Approval withdrawn",
        "Noch keine Stände. Jede Änderung am Protokoll (Erstellen, Bearbeiten, Freigabe) wird hier festgehalten." to
            "No states yet. Every change to the minutes (creating, editing, approval) is recorded here.",
        "aktuell" to "current",
        "Höchstens {0} Stände; ältere Stände ohne Vergleich (Speicher sparen)." to "At most {0} states; older states without comparison (to save space).",
        "Gleicher Inhalt wie der aktuelle Stand." to "Same content as the current state.",
        "Vergleich mit dem aktuellen Stand: {0} Zeilen neu, {1} Zeilen entfallen" to "Compared with the current state: {0} lines added, {1} lines removed",
        "damals" to "then",
        "jetzt" to "now",
        "Freigegeben: Wiederherstellen erst nach „Freigabe zurücknehmen“." to "Approved: restoring only after “Withdraw approval”.",
        "Diesen Stand wiederherstellen" to "Restore this state",
        "Stand wiederherstellen?" to "Restore state?",
        "Protokoll und Aufgaben werden auf diesen Stand zurückgesetzt. Der jetzige Stand bleibt im Verlauf erhalten." to
            "Minutes and tasks are reset to this state. The current state remains in the history.",
        "Stand vom {0}" to "State of {0}",
        "Wiederherstellen" to "Restore",
        // Untertitel
        "Untertitel (Vollbild)" to "Captions (full screen)",
        "Untertitel schließen" to "Close captions",
        "Schrift kleiner" to "Smaller text",
        "Schrift größer" to "Larger text",
        "Farben wechseln" to "Change colours",
        "Querformat" to "Landscape",
        "Mitlaufen anhalten" to "Stop following",
        "Wieder mitlaufen" to "Follow again",
        "Auf zweitem Bildschirm zeigen" to "Show on second screen",
        "Live-Mitschrift pausiert: {0}" to "Live transcript paused: {0}",
        "Live-Mitschrift ist für diese Aufnahme nicht aktiv." to "Live transcript is not active for this recording.",
        "Automatisch erkannt, ohne Sprecher. Verzögerung einige Sekunden; kursiver Text ist vorläufig." to
            "Recognised automatically, without speakers. Delay of a few seconds; italic text is provisional.",
        "Warte auf Sprache …" to "Waiting for speech …",
        // Leichte Sprache
        "In Leichter Sprache" to "In plain language",
        "Noch keine Fassung in Leichter Sprache" to "No plain-language version yet",
        "Die Fassung wird auf dem Gerät erstellt (einige Minuten). Danach können Sie sie hier teilen." to
            "The version is created on the device (a few minutes). Afterwards you can share it here.",
        "Bitte zuerst unter „Weitere Fassungen“ die Fassung „Leichte Sprache“ erstellen. Danach können Sie sie hier teilen." to
            "Please first create the “Plain language” version under “Additional versions”. Afterwards you can share it here.",
        "Jetzt erstellen" to "Create now",
        "OK" to "OK",
        "Fassung konnte nicht gestartet werden." to "The version could not be started.",
        "Fassung in Leichter Sprache wird erstellt …" to "Creating plain-language version …",
    )
}
