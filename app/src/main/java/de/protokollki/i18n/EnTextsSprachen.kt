package de.protokollki.i18n

/**
 * Englische Texte der weiteren Besprechungssprachen (Sprachnamen, Protokollsprache, Sprachpaket). Eigener Teil
 * von [EnTexts]; dieselben Schlüssel stehen in den Tabellen der übrigen Oberflächensprachen.
 */
internal object EnTextsSprachen {
    fun map(): Map<String, String> = mapOf(
        "Türkisch" to "Turkish",
        "Arabisch" to "Arabic",
        "Russisch" to "Russian",
        "Ukrainisch" to "Ukrainian",
        "Polnisch" to "Polish",
        "Französisch" to "French",
        "Spanisch" to "Spanish",
        "Italienisch" to "Italian",
        "* braucht das Sprachpaket." to "* needs the language pack.",
        "Protokoll in der Originalsprache" to "Minutes in the original language",
        "Gilt für Besprechungen in anderen Sprachen als Deutsch und Englisch. Aus: Protokoll auf Deutsch, das Transkript bleibt in der Originalsprache." to "Applies to meetings in languages other than German and English. Off: minutes in German, the transcript stays in the original language.",
        "Sprachpaket für weitere Sprachen (+{0} MB)" to "Language pack for more languages (+{0} MB)",
        "Installiert. „Automatisch erkennen“ erkennt dann auch die mit * markierten Sprachen und Sprachwechsel innerhalb einer Besprechung." to "Installed. “Detect automatically” then also recognises the languages marked * and language changes within a meeting.",
        "Für die gewählte Besprechungssprache nötig. Ohne Paket kann die Aufnahme nicht verarbeitet werden." to "Needed for the selected meeting language. Without the pack the recording cannot be processed.",
        "Die Sprachen ohne * erkennt die App ohne Zusatzpaket." to "The app recognises the languages without * without an extra pack.",
        "Lade Sprachpaket … {0} %" to "Downloading language pack … {0} %",
        "Sprachpaket laden ({0} MB, einmalig, WLAN empfohlen)" to "Download language pack ({0} MB, once, Wi-Fi recommended)",
        "Erkenne Sprache …" to "Detecting language …",
        "Für {0} wird das Sprachpaket benötigt. Bitte unter Einstellungen > Sprache laden." to "{0} needs the language pack. Please download it under Settings > Language.",
        "Dazu habe ich in Ihren Besprechungen nichts gefunden." to "I found nothing about this in your meetings.",
        "Niederländisch" to "Dutch",
        "Portugiesisch" to "Portuguese",
        "Tschechisch" to "Czech",
        "Slowakisch" to "Slovak",
        "Slowenisch" to "Slovenian",
        "Rumänisch" to "Romanian",
        "Ungarisch" to "Hungarian",
        "Griechisch" to "Greek",
        "Schwedisch" to "Swedish",
        "Dänisch" to "Danish",
        "Finnisch" to "Finnish",
        "Lettisch" to "Latvian",
        "Persisch" to "Persian",
        "Indonesisch" to "Indonesian",
        "Hindi" to "Hindi",
        "Vietnamesisch" to "Vietnamese",
        "Chinesisch" to "Chinese",
        "Georgisch" to "Georgian",
        "Kasachisch" to "Kazakh",
        "Suaheli" to "Swahili",
        "Nepalesisch" to "Nepali",
        "ungenauer" to "less accurate",
        "„ungenauer“: Erkennung fehleranfälliger, Transkript vor der Weitergabe besonders prüfen." to "“less accurate”: recognition makes more mistakes, check the transcript carefully before passing it on.",
    )
}
