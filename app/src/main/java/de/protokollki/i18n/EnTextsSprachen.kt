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
        "* Türkisch und Arabisch brauchen das Sprachpaket." to "* Turkish and Arabic need the language pack.",
        "Protokoll in der Originalsprache" to "Minutes in the original language",
        "Gilt für Besprechungen in anderen Sprachen als Deutsch und Englisch. Aus: Protokoll auf Deutsch, das Transkript bleibt in der Originalsprache." to "Applies to meetings in languages other than German and English. Off: minutes in German, the transcript stays in the original language.",
        "Sprachpaket Türkisch und Arabisch (+{0} MB)" to "Language pack Turkish and Arabic (+{0} MB)",
        "Installiert. Erkennt bei „Automatisch erkennen“ auch Türkisch und Arabisch." to "Installed. “Detect automatically” also recognises Turkish and Arabic.",
        "Für die gewählte Besprechungssprache nötig. Ohne Paket kann die Aufnahme nicht verarbeitet werden." to "Needed for the selected meeting language. Without the pack the recording cannot be processed.",
        "Polnisch, Russisch, Ukrainisch, Französisch, Spanisch und Italienisch erkennt die App ohne Zusatzpaket." to "The app recognises Polish, Russian, Ukrainian, French, Spanish and Italian without an extra pack.",
        "Lade Sprachpaket … {0} %" to "Downloading language pack … {0} %",
        "Sprachpaket laden ({0} MB, einmalig, WLAN empfohlen)" to "Download language pack ({0} MB, once, Wi-Fi recommended)",
        "Erkenne Sprache …" to "Detecting language …",
        "Für {0} wird das Sprachpaket benötigt. Bitte unter Einstellungen > Sprache laden." to "{0} needs the language pack. Please download it under Settings > Language.",
        "Dazu habe ich in Ihren Besprechungen nichts gefunden." to "I found nothing about this in your meetings.",
    )
}
