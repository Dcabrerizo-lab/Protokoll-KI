package de.protokollki.engine

import java.util.Locale

/**
 * Besprechungssprache: steuert Prompts, Regeln, Datumsangaben und Export-Überschriften. Die Spracherkennung
 * (Parakeet) erkennt die Sprache selbst; Whisper bekommt [code]. Weitere Sprachen: Eintrag hier, Prompts in
 * [EnglishProtocol] als Vorbild, Oberflächen- und Export-Texte in [de.protokollki.i18n.Texts].
 */
enum class Lang(val code: String, val label: String, val locale: Locale) {
    DE("de", "Deutsch", Locale.GERMAN),
    EN("en", "English", Locale.ENGLISH);

    companion object {
        /** Unbekannt oder leer: Deutsch (alte Besprechungen ohne Sprachangabe). */
        fun of(code: String?): Lang = entries.firstOrNull { it.code == code?.lowercase()?.take(2) } ?: DE

        /** Einstellung „automatisch“ für die Besprechungssprache. */
        const val AUTO = "auto"
    }
}

/**
 * Erkennt Deutsch oder Englisch an häufigen Funktionswörtern im erkannten Text. Zuverlässig ab etwa
 * 15 Wörtern (Messung: [LanguageDetectTest], englische und deutsche Testszenarien, auch mit Erkennungsfehlern).
 * null, wenn der Text zu kurz oder nicht eindeutig ist.
 */
object LanguageDetect {
    private val DE_WORDS = setOf(
        "und", "der", "die", "das", "ist", "nicht", "ich", "wir", "sie", "es", "ein", "eine", "zu", "mit", "auf",
        "für", "den", "dem", "von", "auch", "noch", "dann", "bitte", "ja", "gut", "haben", "habe", "wird", "sind",
        "bis", "aber", "oder", "wie", "dass", "schon", "mal", "jetzt", "hier", "uns", "im", "zum", "zur",
    )
    private val EN_WORDS = setOf(
        "and", "the", "is", "not", "we", "you", "it", "a", "to", "with", "on", "for", "of", "then",
        "please", "yes", "good", "have", "will", "are", "by", "but", "or", "how", "what", "that", "this", "just",
        "now", "here", "us", "at", "be", "can", "i'll", "we'll", "let's", "our", "thanks", "they", "should",
    )
    private val WORD = Regex("[\\p{L}']+")

    /** Anteil deutscher bzw. englischer Funktionswörter; Entscheidung bei klarem Vorsprung. */
    fun detect(text: String): Lang? {
        val words = WORD.findAll(text.lowercase(Locale.ROOT).replace('’', '\'')).map { it.value }.toList()
        if (words.size < 8) return null
        // Wörter beider Sprachen ("in", "so", "an", "was", "also") stehen bewusst in keiner Liste
        val de = words.count { it in DE_WORDS }
        val en = words.count { it in EN_WORDS }
        if (de + en < 4) return null
        return when {
            en >= 2 * de + 2 -> Lang.EN
            de >= 2 * en + 2 -> Lang.DE
            else -> null
        }
    }
}
