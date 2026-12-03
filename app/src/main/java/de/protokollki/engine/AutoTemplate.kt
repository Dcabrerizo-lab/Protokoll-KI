package de.protokollki.engine

import de.protokollki.data.Branche
import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.TemplateChoice

/**
 * Automatische Vorlagenwahl nach der Texterkennung: Schlüsselwörter im Transkript, kein zusätzlicher
 * Sprachmodell-Lauf. Schlägt nur bei klarer Evidenz eine andere Vorlage vor (sonst null: die gewählte
 * bzw. Standardvorlage bleibt). „Allgemein“ wird nie automatisch gewählt.
 */
object AutoTemplate {
    /** Ausdrückliche Bezeichnung der Besprechung zählt viel, Fachwörter wenig. */
    private const val STRONG = 4
    private const val WEAK = 1
    private const val KEYWORD = 3

    /** Mindestpunktzahl und Abstand zur zweitbesten Vorlage („klare Evidenz“). */
    internal const val MIN_SCORE = 7
    internal const val MIN_DISTINCT = 2

    private class Rule(val template: ProtocolTemplate, val strong: List<String>, val weak: List<String>)

    // Wortanfänge (klein geschrieben); "mav" usw. nur als ganzes Wort (Endung "\b")
    private val RULES = listOf(
        Rule(ProtocolTemplate.GREMIENSITZUNG,
            listOf("betriebsrat", "mitarbeitervertretung", "mav\\b", "personalrat"),
            listOf("betriebsvereinbarung", "dienstvereinbarung", "mitbestimmung", "beteiligungspflichtig", "zustimmungsverweigerung",
                "anhörung", "einwendungen", "§ ?99", "§ ?102", "betrvg", "mvg", "mavo", "niederschrift", "beschlussfähig",
                "ordnungsgemäß geladen", "eingruppierung", "versetzung")),
        Rule(ProtocolTemplate.VEREINSSITZUNG,
            listOf("mitgliederversammlung", "vorstandssitzung", "jahreshauptversammlung", "vereinssitzung"),
            listOf("verein", "vorstand", "kassenwart", "kassenprüf", "kassenbericht", "satzung", "mitgliedsbeitr",
                "entlastung", "beschlussfähig", "schriftführ", "ehrenamt", "sommerfest", "mitglieder")),
        Rule(ProtocolTemplate.UEBERGABE,
            listOf("übergabe", "schichtübergabe", "dienstübergabe"),
            listOf("frühdienst", "spätdienst", "nachtdienst", "nächsten dienst", "vitalwerte", "blutdruck", "blutzucker",
                "insulin", "medikament", "bewohner", "geschlafen", "lagerung", "mobilisation", "trinkmenge", "schmerzen",
                "verbandswechsel", "wunde", "stuhlgang", "pflegebericht")),
        Rule(ProtocolTemplate.FALLBESPRECHUNG,
            listOf("fallbesprechung", "fallberatung", "kollegiale beratung", "hilfeplangespräch"),
            listOf("hilfeplan", "jugendamt", "klient", "kindeswohl", "familie", "einschätzung", "ressourcen", "maßnahme",
                "betreuung", "gefährdung", "sorgerecht", "eingliederungshilfe", "teilhabe", "nächste überprüfung")),
        Rule(ProtocolTemplate.DIENSTBESPRECHUNG,
            listOf("dienstbesprechung", "teambesprechung", "teamsitzung", "mitarbeiterbesprechung"),
            listOf("dienstplan", "schichtplan", "urlaub", "fortbildung", "krankmeldung", "einarbeitung", "vertretung",
                "personal", "überstunden", "teamtag", "dienstanweisung")),
    )

    private val compiled: Map<String, Regex> = RULES.flatMap { it.strong + it.weak }.distinct()
        .associateWith { Regex("(?<![\\p{L}])$it") }

    /** Bewertung einer Vorlage: Punkte und Zahl verschiedener Treffer. */
    internal data class Score(val choice: TemplateChoice, val points: Int, val distinct: Int)

    private fun count(text: String, re: Regex): Int = re.findAll(text).take(3).count()

    internal fun scores(text: String, custom: List<CustomTemplate>, branche: Branche = Branche.ALLGEMEIN): List<Score> {
        val t = text.lowercase()
        val builtin = RULES.map { r ->
            var points = 0; var distinct = 0
            r.strong.forEach { k -> count(t, compiled.getValue(k)).takeIf { it > 0 }?.let { points += STRONG * it; distinct++ } }
            r.weak.forEach { k -> count(t, compiled.getValue(k)).takeIf { it > 0 }?.let { points += WEAK * it; distinct++ } }
            Score(TemplateChoice(r.template), points, distinct)
        }
        val own = custom.map { c ->
            var points = 0; var distinct = 0
            val words = (c.keywords + c.name).map { it.trim().lowercase() }.filter { it.length >= 3 }.distinct()
            words.forEach { k ->
                val n = count(t, Regex("(?<![\\p{L}])${Regex.escape(k)}"))
                if (n > 0) { points += KEYWORD * n; distinct++ }
            }
            // gleiche Branche: entscheidet bei Gleichstand
            if (points > 0 && c.branche == branche) points += 1
            Score(TemplateChoice.of(c), points, distinct)
        }
        return (own + builtin).sortedByDescending { it.points }   // stabil: eigene Vorlagen vor eingebauten
    }

    /**
     * Passende Vorlage für das Transkript oder null (keine klare Evidenz bzw. schon gewählt). Klar heißt:
     * mindestens [MIN_SCORE] Punkte aus [MIN_DISTINCT] verschiedenen Treffern und doppelt so viele Punkte wie die
     * zweitbeste andere Vorlage.
     */
    fun choose(segments: List<Segment>, custom: List<CustomTemplate>, branche: Branche, current: TemplateChoice): TemplateChoice? {
        if (segments.isEmpty()) return null
        val ranked = scores(segments.joinToString("\n") { it.text }, custom, branche)
        val best = ranked.firstOrNull() ?: return null
        val second = ranked.drop(1).firstOrNull()?.points ?: 0
        if (best.points < MIN_SCORE || best.distinct < MIN_DISTINCT || best.points < 2 * second) return null
        val same = best.choice.customId?.let { it == current.customId }
            ?: (current.custom == null && best.choice.builtin == current.builtin)
        return if (same) null else best.choice
    }
}
