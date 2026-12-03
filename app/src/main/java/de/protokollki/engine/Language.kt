package de.protokollki.engine

import java.util.Locale

/**
 * Sprache: Besprechungssprache (Spracherkennung, Prompts, Regeln, Export) und Sprache der Oberfläche ([ui]).
 *
 * Spracherkennung: die Grundausstattung kennt 25 europäische Sprachen; Sprachen mit [whisper] brauchen das
 * Sprachpaket (dieselben Dateien wie „Fachbegriffe genauer“, [ModelCatalog.fach]). Angeboten werden nur Sprachen,
 * die auf den Testaufnahmen gut genug erkannt wurden (scripts/bench/sprachen_bench.py, Wortfehler je Sprache):
 * bis etwa 15 % ohne Hinweis, bis etwa 35 % mit Hinweis „ungenauer“ ([accurate] = false), darüber gar nicht.
 * [phone] = false: nur das PC-Programm erkennt die Sprache gut genug (größeres Modell); auf dem Handy nicht zur
 * Auswahl, aber bekannt (vom PC verarbeitete Besprechungen).
 *
 * Protokoll: Deutsch und Englisch mit eigenen Prompts und Regeln; andere Sprachen wahlweise als deutsches
 * Protokoll aus dem fremdsprachigen Transkript oder in der Originalsprache ([ProtocolLanguage]).
 * Oberflächentexte: [de.protokollki.i18n.Texts] (eigene Tabelle je Sprache mit [ui] = true).
 *
 * [label]: Name in der eigenen Sprache (Auswahl der App-Sprache); [german]: deutscher Name (Prompts,
 * Oberflächen-Schlüssel für [de.protokollki.i18n.tr]); [promptName]: englischer Name (englische Prompts).
 */
enum class Lang(
    val code: String,
    val label: String,
    val locale: Locale,
    val german: String,
    val promptName: String,
    val ui: Boolean = false,
    val rtl: Boolean = false,
    val whisper: Boolean = false,
    val accurate: Boolean = true,
    val phone: Boolean = true,
) {
    DE("de", "Deutsch", Locale.GERMAN, "Deutsch", "German", ui = true),
    EN("en", "English", Locale.ENGLISH, "Englisch", "English", ui = true),
    TR("tr", "Türkçe", Locale("tr", "TR"), "Türkisch", "Turkish", ui = true, whisper = true, accurate = false),
    // westliche Ziffern (wie die übrigen Texte und Exporte)
    AR("ar", "العربية", Locale.forLanguageTag("ar-u-nu-latn"), "Arabisch", "Arabic", ui = true, rtl = true, whisper = true,
        accurate = false),
    RU("ru", "Русский", Locale("ru", "RU"), "Russisch", "Russian", ui = true),
    UK("uk", "Українська", Locale("uk", "UA"), "Ukrainisch", "Ukrainian", ui = true),
    PL("pl", "Polski", Locale("pl", "PL"), "Polnisch", "Polish", ui = true),
    FR("fr", "Français", Locale.FRENCH, "Französisch", "French"),
    ES("es", "Español", Locale("es", "ES"), "Spanisch", "Spanish"),
    IT("it", "Italiano", Locale.ITALIAN, "Italienisch", "Italian"),
    NL("nl", "Nederlands", Locale("nl", "NL"), "Niederländisch", "Dutch"),
    PT("pt", "Português", Locale("pt", "PT"), "Portugiesisch", "Portuguese"),
    CS("cs", "Čeština", Locale("cs", "CZ"), "Tschechisch", "Czech"),
    SK("sk", "Slovenčina", Locale("sk", "SK"), "Slowakisch", "Slovak", accurate = false),
    RO("ro", "Română", Locale("ro", "RO"), "Rumänisch", "Romanian"),
    HU("hu", "Magyar", Locale("hu", "HU"), "Ungarisch", "Hungarian", accurate = false),
    SV("sv", "Svenska", Locale("sv", "SE"), "Schwedisch", "Swedish", accurate = false),
    FI("fi", "Suomi", Locale("fi", "FI"), "Finnisch", "Finnish"),
    ID("id", "Bahasa Indonesia", Locale("in", "ID"), "Indonesisch", "Indonesian", whisper = true),
    HI("hi", "हिन्दी", Locale.forLanguageTag("hi-IN-u-nu-latn"), "Hindi", "Hindi", whisper = true, accurate = false),
    VI("vi", "Tiếng Việt", Locale("vi", "VN"), "Vietnamesisch", "Vietnamese", whisper = true, accurate = false),
    ZH("zh", "中文", Locale.SIMPLIFIED_CHINESE, "Chinesisch", "Chinese", whisper = true, accurate = false),
    // nur PC (großes Modell): auf dem Handy zu ungenau
    DA("da", "Dansk", Locale("da", "DK"), "Dänisch", "Danish", phone = false),
    LV("lv", "Latviešu", Locale("lv", "LV"), "Lettisch", "Latvian", accurate = false, phone = false),
    EL("el", "Ελληνικά", Locale("el", "GR"), "Griechisch", "Greek", accurate = false, phone = false);

    /** Eigene Protokoll-Prompts und Regeln (Deutsch, Englisch); andere Sprachen: [ProtocolLanguage]. */
    val hasRules: Boolean get() = this == DE || this == EN

    companion object {
        /** Unbekannt oder leer: Deutsch (alte Besprechungen ohne Sprachangabe). */
        fun of(code: String?): Lang = known(code) ?: DE

        /** Bekannter Sprachcode (sonst null, z. B. "auto" oder eine Sprache, die die App nicht kennt). */
        fun known(code: String?): Lang? {
            val c = code?.lowercase()?.substringBefore('-')?.substringBefore('_') ?: return null
            return entries.firstOrNull { it.code == c }
        }

        /** Auf dem Handy wählbar und automatisch erkennbar (sonst null). */
        fun onPhone(code: String?): Lang? = known(code)?.takeIf { it.phone }

        /** Einstellung „automatisch“ für die Besprechungssprache. */
        const val AUTO = "auto"

        /** Sprachen der Oberfläche (eigene Übersetzungstabelle). */
        val uiLanguages: List<Lang> get() = entries.filter { it.ui }

        /** Besprechungssprachen zur Auswahl auf dem Handy. */
        val meetingLanguages: List<Lang> get() = entries.filter { it.phone }

        /** Braucht diese Besprechungssprache das Sprachpaket ([Lang.whisper])? "auto" und Unbekanntes: nein. */
        fun needsPack(code: String?): Boolean = known(code)?.whisper == true
    }
}

/**
 * Sprache des Protokolls einer fremdsprachigen Besprechung (nicht Deutsch, nicht Englisch): Deutsch (Standard,
 * Einstellungen > Sprache) oder die Originalsprache. Leer = wie die Besprechungssprache (Deutsch, Englisch und alle
 * Besprechungen von vor dieser Einstellung).
 */
object ProtocolLanguage {
    /**
     * Protokollsprache nach der Spracherkennung: "" bei Deutsch und Englisch (Protokoll in der Besprechungssprache),
     * sonst "de" oder der Sprachcode, wenn [original] eingestellt ist.
     */
    fun decide(spoken: Lang, original: Boolean): String = when {
        spoken.hasRules -> ""
        original -> spoken.code
        else -> Lang.DE.code
    }

    /** Sprache, in der das Protokoll geschrieben wird ([protocolLanguage] leer: wie [spoken]). */
    fun output(spoken: String, protocolLanguage: String): Lang =
        Lang.of(protocolLanguage.ifEmpty { spoken })
}

/**
 * Erkennt die Sprache an häufigen Funktionswörtern und Schriftzeichen im erkannten Text. Deutsch/Englisch:
 * zuverlässig ab etwa 15 Wörtern (Messung: [LanguageDetectTest], englische und deutsche Testszenarien, auch mit
 * Erkennungsfehlern). Arabische und kyrillische Schrift entscheiden direkt (Ukrainisch an і, ї, є, ґ), die übrigen
 * Sprachen an Funktionswörtern und Sonderzeichen. null, wenn der Text zu kurz oder nicht eindeutig ist.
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
    /** Funktionswörter der übrigen lateinisch geschriebenen Sprachen (keine, die im Deutschen oder Englischen häufig sind). */
    private val OTHER_WORDS = mapOf(
        Lang.TR to setOf("ve", "bir", "bu", "için", "ile", "çok", "evet", "hayır", "ama", "da", "de", "mi", "ne",
            "var", "yok", "olarak", "gibi", "kadar", "sonra", "şimdi", "lütfen", "teşekkürler", "ben", "biz", "siz"),
        Lang.PL to setOf("w", "z", "na", "nie", "się", "jest", "to", "że", "do", "jak", "tak", "czy", "ale",
            "proszę", "dziękuję", "pan", "pani", "będzie", "jeszcze", "już", "tylko", "mamy", "dla"),
        Lang.FR to setOf("le", "la", "les", "et", "est", "pas", "nous", "vous", "une", "des", "pour", "avec", "que",
            "qui", "dans", "sur", "oui", "merci", "c'est", "je", "il", "elle", "du", "au"),
        Lang.ES to setOf("el", "la", "los", "las", "y", "es", "no", "que", "en", "un", "una", "para", "con", "por",
            "sí", "gracias", "pero", "del", "muy", "está", "vamos", "señora", "señor", "lo"),
        Lang.IT to setOf("il", "la", "e", "è", "non", "che", "di", "per", "con", "un", "una", "sono", "sì", "grazie",
            "ma", "del", "della", "anche", "allora", "signora", "signor", "molto", "questo", "gli"),
        Lang.NL to setOf("het", "een", "en", "van", "niet", "ik", "je", "dat", "op", "voor", "met", "ook", "nog",
            "maar", "wel", "dank", "u", "zijn", "wordt", "naar", "bij", "kunt", "jullie", "graag"),
        Lang.PT to setOf("os", "não", "é", "em", "um", "uma", "com", "obrigado", "obrigada", "você", "isso", "muito",
            "do", "da", "dos", "das", "senhora", "senhor", "então", "também", "ainda", "até", "na", "pode", "bom",
            "dia", "ótimo", "são", "vai", "quando"),
        // Tschechisch und Slowakisch nur mit Wörtern, die es in der anderen Sprache so nicht gibt
        Lang.CS to setOf("se", "jak", "jsem", "jsme", "jste", "děkuji", "ještě", "pro", "také", "není", "paní",
            "můžete", "který", "které", "bych", "musíme", "dobrý", "ano", "pak", "kromě", "všechny"),
        Lang.SK to setOf("sa", "ako", "som", "sme", "ste", "ďakujem", "ešte", "pre", "tiež", "nie", "pani",
            "môžete", "ktorý", "ktoré", "by", "musíme", "dobrý", "deň", "áno", "potom", "okrem", "všetkých"),
        Lang.RO to setOf("și", "este", "nu", "că", "în", "un", "pentru", "cu", "pe", "da", "mulțumesc", "dar", "mai",
            "sunt", "vă", "rog", "foarte", "acest", "la", "doamna", "domnule"),
        Lang.HU to setOf("és", "az", "hogy", "nem", "egy", "van", "meg", "igen", "köszönöm", "kérem", "már", "még",
            "ez", "azt", "mert", "lesz", "akkor", "kell"),
        Lang.SV to setOf("och", "att", "det", "är", "inte", "jag", "vi", "du", "en", "ett", "på", "för", "med",
            "som", "också", "men", "tack", "kan", "till", "har", "om"),
        Lang.FI to setOf("ei", "että", "me", "te", "hän", "kun", "mutta", "myös", "kiitos", "nyt", "vielä", "tämä",
            "olen", "olemme", "kyllä", "sitten", "voitteko", "joten"),
        Lang.LV to setOf("ir", "ka", "mēs", "jūs", "par", "ar", "uz", "bet", "jā", "paldies", "lūdzu", "vēl", "būs",
            "tas", "arī", "tad", "līdz"),
    )
    private val WORD = Regex("[\\p{L}']+")
    private val UK_LETTERS = Regex("[іїєґ]")

    /** Sprache des Textes; Entscheidung bei klarem Vorsprung. */
    fun detect(text: String): Lang? {
        val lower = text.lowercase(Locale.ROOT).replace('’', '\'')
        val words = WORD.findAll(lower).map { it.value }.toList()
        if (words.size < 8) return null
        // Schrift: überwiegend arabisch oder kyrillisch
        val letters = lower.count { it.isLetter() }.coerceAtLeast(1)
        val arabic = lower.count { it in '؀'..'ۿ' }
        val cyrillic = lower.count { it in 'Ѐ'..'ӿ' }
        if (arabic * 2 > letters) return Lang.AR
        if (cyrillic * 2 > letters) {
            // Ukrainisch: eigene Buchstaben (і, ї, є, ґ); Russisch: ы, э, ъ, ё
            val uk = UK_LETTERS.findAll(lower).count()
            val ru = lower.count { it in "ыэъё" }
            return if (uk > ru) Lang.UK else Lang.RU
        }
        // Wörter beider Sprachen ("in", "so", "an", "was", "also") stehen bewusst in keiner Liste
        val de = words.count { it in DE_WORDS }
        val en = words.count { it in EN_WORDS }
        val other = OTHER_WORDS.mapValues { (_, set) -> words.count { it in set } }
            .entries.maxByOrNull { it.value }
        if (other != null && other.value >= 4 && other.value >= 2 * maxOf(de, en) + 2) return other.key
        if (de + en < 4) return null
        return when {
            en >= 2 * de + 2 -> Lang.EN
            de >= 2 * en + 2 -> Lang.DE
            else -> null
        }
    }
}
