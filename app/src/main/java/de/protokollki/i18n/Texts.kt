package de.protokollki.i18n

import de.protokollki.engine.Lang

/**
 * Übersetzungstabellen (rein, ohne Android/Compose; auch für Export und Tests). Der deutsche Text im Code ist
 * zugleich der Schlüssel: Deutsch bleibt Standard, fehlt eine Übersetzung, erscheint der deutsche Text.
 * Weitere Sprachen: eigene Tabelle wie [EnTexts] und Eintrag in [table]. Platzhalter {0}, {1} … für Werte.
 */
object Texts {
    /** Text in [lang] (z. B. Export in der Besprechungssprache). */
    fun t(lang: Lang, de: String): String = table(lang)?.get(de) ?: de

    /** Wie [t] mit Platzhaltern {0}, {1} … */
    fun f(lang: Lang, de: String, vararg args: Any?): String = fill(t(lang, de), args)

    /** Hat [lang] eine Übersetzung für [de]? (Deutsch: immer) */
    fun has(lang: Lang, de: String): Boolean = table(lang)?.containsKey(de) ?: true

    internal fun table(lang: Lang): Map<String, String>? = when (lang) {
        Lang.DE -> null
        Lang.EN -> EnTexts.map
        Lang.TR -> TrTexts.map
        Lang.AR -> ArTexts.map
        Lang.RU -> RuTexts.map
        Lang.UK -> UkTexts.map
        Lang.PL -> PlTexts.map
        // ohne eigene Oberfläche (nur Besprechungssprache): Export-Überschriften auf Englisch
        Lang.FR, Lang.ES, Lang.IT -> EnTexts.map
    }

    fun fill(template: String, args: Array<out Any?>): String {
        if (args.isEmpty()) return template
        val sb = StringBuilder(template.length + 16)
        var i = 0
        while (i < template.length) {
            val c = template[i]
            if (c == '{') {
                val close = template.indexOf('}', i + 1)
                val n = if (close > i) template.substring(i + 1, close).toIntOrNull() else null
                if (n != null && n in args.indices) {
                    sb.append(args[n]?.toString() ?: ""); i = close + 1; continue
                }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    private val PART = Regex("""^Fasse Abschnitt (\d+) von (\d+) zusammen …$""")
    private val TASKS_N = Regex("""^Ermittle Aufgaben \((\d+)/(\d+)\) …$""")

    /** Fortschrittstext der Protokoll-Erstellung (auch nummerierte Schritte) in [lang]. */
    fun progress(lang: Lang, de: String): String {
        if (lang == Lang.DE) return de
        PART.find(de)?.let { return f(lang, "Fasse Abschnitt {0} von {1} zusammen …", it.groupValues[1], it.groupValues[2]) }
        TASKS_N.find(de)?.let { return f(lang, "Ermittle Aufgaben ({0}/{1}) …", it.groupValues[1], it.groupValues[2]) }
        return t(lang, de)
    }

    /** "offen" (interner Platzhalter für fehlende Verantwortliche/Frist) in der Sprache [lang]. */
    fun openValue(v: String, lang: Lang): String = if (v == "offen") t(lang, "offen") else v
}
