package de.protokollki.i18n

/** Englische Texte für „Weitere Fassungen“ und Vorlagen der Einrichtung (Teil von [EnTexts]). */
internal object EnTextsFassungen {
    fun map(): Map<String, String> = mapOf(
        // Verarbeitungsdienst
        "Weitere Fassung wird erstellt" to "Creating another version",
        "Weitere Fassung {0} von {1} …" to "Version {0} of {1} …",
        // Vorlagen der Einrichtung
        "Vorlagen von {0}" to "Templates from {0}",
        "Vorlagen der Einrichtung" to "Organisation templates",
        "von {0}" to "from {0}",
        "von Ihrer Einrichtung" to "from your organisation",
        "Eingebaute Vorlagen" to "Built-in templates",
        "Diese Vorlage wird von {0} verwaltet und kann auf diesem Gerät nicht geändert oder gelöscht werden. Zum Anpassen duplizieren: Die Kopie ist eine eigene, änderbare Vorlage." to
            "This template is managed by {0} and cannot be changed or deleted on this device. To adapt it, duplicate it: the copy is your own, editable template.",
        "Diese Vorlage wird von Ihrer Einrichtung verwaltet und kann auf diesem Gerät nicht geändert oder gelöscht werden. Zum Anpassen duplizieren: Die Kopie ist eine eigene, änderbare Vorlage." to
            "This template is managed by your organisation and cannot be changed or deleted on this device. To adapt it, duplicate it: the copy is your own, editable template.",
        "Vom Hausserver verteilt, auf diesem Gerät nicht änderbar. Duplizieren ergibt eine eigene, änderbare Vorlage." to
            "Distributed by the in-house server, not editable on this device. Duplicating creates your own, editable template.",
        "Gerade vom Hausserver aktualisiert ({0})." to "Just updated from the in-house server ({0}).",
        "Stand: {0}" to "As of: {0}",
        "Hausserver nicht erreichbar – die Vorlagen bleiben wie sie sind." to "In-house server not reachable – the templates stay as they are.",
        "Gleiche ab …" to "Syncing …",
        "Jetzt abgleichen" to "Sync now",
        "Gesperrt" to "Locked",
        // Fassungen: Arten
        "Fassung für {0}" to "Version for {0}",
        "Kurzfassung" to "Short summary",
        "E-Mail-Entwurf" to "E-mail draft",
        "Aktenvermerk" to "File note",
        "Leichte Sprache" to "Easy-to-read language",
        "Aufgaben von {0}" to "Tasks of {0}",
        "Übersetzung: {0}" to "Translation: {0}",
        "Für Rolle oder Zielgruppe" to "For a role or audience",
        "Nur meine Aufgaben" to "Only my tasks",
        "Übersetzung" to "Translation",
        "Fünf Sätze: Anlass, Ergebnisse, Beschlüsse, Aufgaben, nächster Schritt." to "Five sentences: occasion, results, decisions, tasks, next step.",
        "Entwurf an die Teilnehmenden mit Beschlüssen und Aufgaben." to "Draft to the participants with decisions and tasks.",
        "Förmlich, in der dritten Person, nach Themen gegliedert." to "Formal, in the third person, structured by topic.",
        "Kurze Sätze, einfache Wörter, schwierige Wörter erklärt." to "Short sentences, simple words, difficult words explained.",
        "Auswahl und Ton passend zur Zielgruppe, z. B. Leitung oder Angehörige." to "Content and tone suited to the audience, e.g. management or relatives.",
        "Aufgaben einer Person, ohne Sprachmodell, sofort fertig." to "One person's tasks, without the language model, ready at once.",
        "Zusammenfassung und Aufgaben in einer anderen Sprache." to "Summary and tasks in another language.",
        "Team" to "Team",
        "Angehörige" to "Relatives",
        "Kostenträger" to "Funding body",
        // Fassungen: Bereich in der Besprechung
        "Weitere Fassungen" to "Other versions",
        "Erstellen" to "Create",
        "Kurzfassung, E-Mail-Entwurf, Aktenvermerk, Leichte Sprache, Fassung für eine Zielgruppe oder Übersetzung – aus diesem Protokoll, offline erstellt." to
            "Short summary, e-mail draft, file note, easy-to-read language, a version for an audience or a translation – created offline from these minutes.",
        "Wartet auf laufende Verarbeitung …" to "Waiting for the current processing …",
        "Weitere Fassung wird erstellt …" to "Creating another version …",
        "Abgebrochen." to "Cancelled.",
        "Die Fassung bestand die Belegprüfung nicht (Namen oder Zahlen, die nicht im Protokoll stehen). Bitte erneut versuchen oder eine andere Art wählen." to
            "The version failed the source check (names or numbers that are not in the minutes). Please try again or choose another type.",
        "{0} von {1} Fassungen erstellt. Die übrigen bestanden die Belegprüfung nicht." to "{0} of {1} versions created. The others failed the source check.",
        "Fassung erstellt." to "Version created.",
        "{0} Fassungen erstellt." to "{0} versions created.",
        "Hinweis schließen" to "Close notice",
        "ohne KI" to "without AI",
        "Externe Zielgruppe: sensible Angaben anonymisiert" to "External audience: sensitive details anonymised",
        "Weniger anzeigen" to "Show less",
        "Mehr anzeigen" to "Show more",
        "Als E-Mail öffnen" to "Open as e-mail",
        "{0} kopieren" to "Copy {0}",
        "{0} teilen" to "Share {0}",
        "{0} löschen" to "Delete {0}",
        "Fassung löschen?" to "Delete version?",
        "„{0}“ wird von diesem Gerät gelöscht. Das Protokoll bleibt unverändert." to "“{0}” will be deleted from this device. The minutes stay unchanged.",
        "Keine E-Mail-App gefunden. Der Text wurde kopiert." to "No e-mail app found. The text has been copied.",
        // Fassungen: Erstellen
        "Weitere Fassung erstellen" to "Create another version",
        "Entsteht aus diesem Protokoll. Namen und Zahlen, die nicht im Material stehen, werden entfernt." to
            "Created from these minutes. Names and numbers that are not in the material are removed.",
        "Zielgruppe" to "Audience",
        "z. B. Leitung, Team, Angehörige" to "e.g. management, team, relatives",
        "Externe Zielgruppe: Namen anderer Klienten und sensible Begriffe werden anonymisiert." to
            "External audience: names of other clients and sensitive terms are anonymised.",
        "Zielsprache: {0}" to "Target language: {0}",
        "Namen, Zahlen und Fristen bleiben unverändert; Quellenbelege bleiben erhalten." to "Names, numbers and deadlines stay unchanged; source references are kept.",
        "Für diese Fassung bitte zuerst die KI-Modelle herunterladen – oder am PC erstellen." to "For this version, please download the AI models first – or create it on the PC.",
        "Startet, sobald die laufende Verarbeitung fertig ist." to "Starts as soon as the current processing has finished.",
        "Für diese Besprechung wird gerade schon eine Fassung erstellt." to "A version is already being created for this meeting.",
        "Am Handy erstellen" to "Create on the phone",
        "Am PC erstellen" to "Create on the PC",
        "Am PC: Die Datei geht mit diesem Wunsch an „Protokoll KI für Windows“; die Fassung kommt mit dem Protokoll zurück in die App." to
            "On the PC: the file goes with this request to “Protokoll KI for Windows”; the version comes back to the app with the minutes.",
        // Einstellungen
        "Standard-Fassungen" to "Default versions",
        "Entstehen nach jeder Verarbeitung automatisch zusätzlich zum Protokoll (dauert etwas länger). Einzeln jederzeit in der Besprechung unter „Weitere Fassungen“." to
            "Created automatically after every processing in addition to the minutes (takes a little longer). Individually at any time in the meeting under “Other versions”.",
    )
}
