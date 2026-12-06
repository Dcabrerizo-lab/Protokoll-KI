package de.protokollki.i18n

/** Englische Texte zu Meeting-Bot und „Teilen an …“ (ui/screens/HouseConnectUi.kt). */
internal object EnAnbindungTexts {
    fun map(): Map<String, String> = mapOf(
        "Absagen" to "Cancel visit",
        "Auf dem Hausserver fehlt noch der Browser für den Bot (siehe Anleitung des Servers)." to
            "The house server still lacks the browser for the bot (see the server guide).",
        "Auf dem Hausserver sind keine Ziele eingerichtet oder Anbindungen sind ausgeschaltet." to
            "No destinations are set up on the house server, or integrations are switched off.",
        "Bot in eine Besprechung schicken" to "Send bot to a meeting",
        "Bot ist unterwegs." to "The bot is on its way.",
        "Bot nicht möglich" to "Bot not possible",
        "Bot schicken" to "Send bot",
        "Der Bot erscheint als „{0}“. Das Protokoll kommt danach automatisch auf dieses Handy." to
            "The bot appears as “{0}”. The minutes then arrive on this phone automatically.",
        "Der Hausserver ist nicht erreichbar oder kennt den Meeting-Bot noch nicht (Server aktualisieren)." to
            "The house server is not reachable or does not know the meeting bot yet (update the server).",
        "Der Hausserver tritt Teams-, Zoom- oder Meet-Besprechungen als erkennbarer Gast bei und schreibt mit. Ton und Protokoll bleiben im Haus. Alle Teilnehmenden vorher informieren." to
            "The house server joins Teams, Zoom or Meet meetings as a clearly named guest and takes notes. Audio and minutes stay in-house. Inform all participants beforehand.",
        "Die Verwaltung des Hausservers hat den Meeting-Bot nicht eingeschaltet." to
            "The house server administration has not switched on the meeting bot.",
        "E-Mail an (mehrere mit Komma)" to "Email to (separate several with commas)",
        "Einladungslink (Teams, Zoom, Meet)" to "Invitation link (Teams, Zoom, Meet)",
        "Erlaubt: {0}" to "Allowed: {0}",
        "Frage den Hausserver …" to "Asking the house server …",
        "Hausserver-Zusatzfunktionen" to "House server extras",
        "Ich habe den Inhalt geprüft und darf ihn teilen." to "I have checked the content and may share it.",
        "Inhalte verlassen dabei das Haus und liegen danach beim gewählten Dienst. Bitte vorher prüfen, ob das Protokoll stimmt und das Teilen zulässig ist." to
            "Content leaves the house and will then be stored by the chosen service. Please check beforehand that the minutes are correct and sharing is permitted.",
        "Jetzt senden" to "Send now",
        "Kurze Nachricht (optional)" to "Short message (optional)",
        "Meeting-Bot" to "Meeting bot",
        "Outlook, Planner, Teams, Notion, Slack – verlässt das Haus" to "Outlook, Planner, Teams, Notion, Slack – leaves the house",
        "Sende …" to "Sending …",
        "Stoppen" to "Stop",
        "Teilen an Outlook, Planner, Teams, Notion, Slack …" to "Share to Outlook, Planner, Teams, Notion, Slack …",
        "Teilen an …" to "Share to …",
        "Teilen an … (über Hausserver)" to "Share to … (via house server)",
        "Titel (optional)" to "Title (optional)",
        "Umfang" to "Scope",
        "Zeigt im Teilen-Menü „Teilen an …“ mit den Zielen, die die Verwaltung des Hausservers eingerichtet hat. Achtung: Dabei verlassen Inhalte das Haus. Gesendet wird nur, wenn Sie es ausdrücklich bestätigen." to
            "Shows “Share to …” in the share menu with the destinations set up by the house server administration. Note: content leaves the house. Nothing is sent unless you explicitly confirm.",
        "Ziele" to "Destinations",
        "in 1 h" to "in 1 h",
        "in 15 min" to "in 15 min",
        "sofort" to "now",
        "{0} Protokoll(e) vom Bot übernommen – in der Liste der Besprechungen." to
            "{0} minutes taken over from the bot – see the meeting list.",
        "{0} · nur Aufgaben" to "{0} · tasks only",
        // Umfang (vom Server geliefert)
        "Nur Aufgaben" to "Tasks only",
        "Ergebnisprotokoll mit Aufgaben" to "Summary minutes with tasks",
        "Ergebnisprotokoll mit Wortprotokoll" to "Summary minutes with verbatim transcript",
    )
}
