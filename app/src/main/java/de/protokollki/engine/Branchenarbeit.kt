package de.protokollki.engine

import de.protokollki.data.DecisionRegister
import de.protokollki.data.Meeting
import de.protokollki.data.TaskItem
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Branchen-Werkzeuge ohne Sprachmodell (wortgleich mit pc/pkpc/branchenarbeit.py):
 *
 * - Welche weiteren Fassungen je Branche angeboten werden ([kindsFor]).
 * - Fristen aus dem Gespräch (Mitbestimmung nach BetrVG, MVG-EKD, MAVO; Rechtsbehelfs- und Prozessfristen) mit
 *   Fristberechnung nach §§ 187, 188 BGB und bundesweiten Feiertagen ([fristen]). Die Fristen kommen als Aufgaben mit
 *   Termin in die Fassung und lassen sich in die Aufgaben der Besprechung übernehmen (Erinnerung, Kalender).
 * - Risikohinweise aus Pflege-Übergaben (Sturz, Haut, Ernährung …) mit Fundstelle ([risikohinweise]).
 * - ICD-10-Kategorien zu im Gespräch genannten Diagnosen, nur als Vorschlag ([icdVorschlaege]).
 * - Beschlussfähigkeit und Mehrheiten im Verein ([beschlusspruefungText]).
 *
 * Alles regelbasiert und nachprüfbar; jeder Text sagt, dass er fachlich bzw. rechtlich zu prüfen ist.
 * Prüfung der Gleichheit mit dem PC: BranchenarbeitTest gegen branchen_paritaet.json. Keine android.*-Abhängigkeiten.
 */
object Branchenarbeit {
    val RULE_KINDS = listOf("fristen", "risikohinweise", "icd_vorschlaege", "beschlusspruefung")
    val LLM_KINDS = listOf("sis", "teilhabeplan", "verlaufsbericht", "stellungnahme", "patientenbrief", "mandantenmemo",
        "anhoerung", "bescheid_bausteine", "mitgliederinfo", "fortbildungsnachweis")
    val ALL_KINDS = LLM_KINDS + RULE_KINDS
    val LAWS = listOf("BetrVG", "MVG-EKD", "MAVO")

    /** Branchen-Fassungen in der Reihenfolge der Auswahl (ohne die allgemeinen Fassungen). [branche] = Branche.name. */
    fun kindsFor(branche: String, subareas: Collection<String> = emptyList()): List<String> {
        val subs = subareas.toSet()
        val out = when (branche) {
            "MEDIZIN" -> listOf("patientenbrief", "icd_vorschlaege")
            "PFLEGE" -> listOf("sis", "uebergabe_bericht", "risikohinweise")
            "SOZIAL" -> buildList {
                if (subs.isEmpty() || "JUGENDHILFE" in subs) add("hilfeplan")
                if (subs.isEmpty() || (subs - "JUGENDHILFE").isNotEmpty()) add("teilhabeplan")
                add("verlaufsbericht")
            }
            "RECHT" -> listOf("mandantenmemo", "fristen")
            "VERWALTUNG" -> listOf("anhoerung", "bescheid_bausteine", "fristen")
            "MITBESTIMMUNG" -> listOf("fristen", "stellungnahme")
            "VEREIN" -> listOf("beschlusspruefung", "mitgliederinfo")
            else -> emptyList()
        }
        return out + "fortbildungsnachweis"
    }

    // ------------------------------------------------------------------ Datum und Fristberechnung

    private val WD = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

    /** „Fr, 04.12.2026“ (lesbar für Erinnerungen und Kalender, siehe data/DueTasks). */
    fun fmt(d: LocalDate): String =
        "${WD[d.dayOfWeek.value - 1]}, ${d.dayOfMonth.toString().padStart(2, '0')}.${d.monthValue.toString().padStart(2, '0')}.${d.year}"

    /** Ostersonntag (gregorianisch, Meeus/Jones/Butcher). */
    fun easter(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(year, month, day)
    }

    /** Bundesweite gesetzliche Feiertage (Landesfeiertage sind nicht enthalten). */
    fun holidays(year: Int): Map<LocalDate, String> {
        val e = easter(year)
        return linkedMapOf(
            LocalDate.of(year, 1, 1) to "Neujahr", e.minusDays(2) to "Karfreitag", e.plusDays(1) to "Ostermontag",
            LocalDate.of(year, 5, 1) to "Tag der Arbeit", e.plusDays(39) to "Christi Himmelfahrt",
            e.plusDays(50) to "Pfingstmontag", LocalDate.of(year, 10, 3) to "Tag der Deutschen Einheit",
            LocalDate.of(year, 12, 25) to "1. Weihnachtstag", LocalDate.of(year, 12, 26) to "2. Weihnachtstag",
        )
    }

    fun isWorkday(d: LocalDate): Boolean =
        d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY && d !in holidays(d.year)

    /** Fristende nach §§ 187 Abs. 1, 188 BGB: der Ereignistag zählt nicht mit. unit: tage, wochen, monate. */
    fun addPeriod(start: LocalDate, n: Int, unit: String): LocalDate = when (unit) {
        "tage" -> start.plusDays(n.toLong())
        "wochen" -> start.plusDays(7L * n)
        else -> start.plusMonths(n.toLong())   // gleiche Zahl, sonst Monatsletzter (§ 188 Abs. 3 BGB)
    }

    fun nextWorkday(d: LocalDate): LocalDate {
        var x = d
        while (!isWorkday(x)) x = x.plusDays(1)
        return x
    }

    fun prevWorkday(d: LocalDate): LocalDate {
        var x = d
        while (!isWorkday(x)) x = x.minusDays(1)
        return x
    }

    private fun freeName(d: LocalDate): String =
        holidays(d.year)[d] ?: if (d.dayOfWeek == DayOfWeek.SATURDAY) "Samstag" else "Sonntag"

    // ------------------------------------------------------------------ Fristen-Regeln

    data class FristRegel(
        val id: String,
        val law: String,            // BetrVG, MVG-EKD, MAVO oder "" (Verfahrensrecht, für Recht und Behörde)
        val title: String,
        val basis: String,
        val n: Int,
        val unit: String,           // tage, wochen, monate
        val start: String,
        val note: String,
        val pattern: String,        // Suchmuster (klein geschrieben, Wortgrenzen über [a-zäöüß])
        val exclude: String = "",
        val shift: Boolean = true,  // § 193 BGB / § 222 Abs. 2 ZPO: Wochenende/Feiertag → nächster Werktag
    )

    private const val B = "(?<![a-zäöüß])"
    private const val E = "(?![a-zäöüß])"
    private const val PERSONELL = B + "(?:einstellung|einstellen|eingestellt|neueinstellung|eingruppierung|eingruppiert|umgruppierung|" +
        "höhergruppierung|herabgruppierung|versetzung|versetzt|versetzen)"
    private const val KUENDIGUNG = "kündigung|kündigen|gekündigt"
    private const val AUSSER = "außerordentlich|ausserordentlich|fristlos"
    private const val IN_PROBEZEIT = "(?:in|während|innerhalb) der probezeit"
    /** Vorgang erledigt oder nicht anstehend („steht nicht an“, „ist erledigt“): kein Fristlauf. */
    private val DONE = Regex("(?<![a-zäöüß])(?:nicht|nichts) (?:an|vor)(?![a-zäöüß])|erledigt|entfällt|entfallen|zurückgenommen|hinfällig")
    private const val AUSSER_KUENDIGUNG = "(?:" + AUSSER + ")[a-zäöüß]*(?:\\s+[a-zäöüß-]+){0,3}?\\s*(?:" + KUENDIGUNG + ")|" +
        "(?:" + KUENDIGUNG + ")(?:\\s+[a-zäöüß-]+){0,3}?\\s*(?:" + AUSSER + ")"

    val REGELN: List<FristRegel> = listOf(
        // ---- Betriebsverfassungsgesetz
        FristRegel("betrvg_99", "BetrVG", "Zustimmung verweigern (Einstellung, Eingruppierung, Umgruppierung, Versetzung)",
            "§ 99 Abs. 3 BetrVG", 1, "wochen", "ab Unterrichtung durch den Arbeitgeber",
            "Verweigerung schriftlich mit Gründen; ohne fristgerechte Verweigerung gilt die Zustimmung als erteilt.",
            PERSONELL, shift = false),
        FristRegel("betrvg_102", "BetrVG", "Bedenken gegen eine ordentliche Kündigung", "§ 102 Abs. 2 Satz 1 BetrVG", 1, "wochen",
            "ab Anhörung durch den Arbeitgeber",
            "Bedenken schriftlich mit Gründen; ohne Äußerung gilt die Zustimmung als erteilt. Widerspruch nach § 102 Abs. 3 " +
                "in derselben Frist.", "$B(?:$KUENDIGUNG)", exclude = AUSSER, shift = false),
        FristRegel("betrvg_102a", "BetrVG", "Bedenken gegen eine außerordentliche Kündigung", "§ 102 Abs. 2 Satz 3 BetrVG", 3,
            "tage", "ab Anhörung durch den Arbeitgeber", "unverzüglich, spätestens innerhalb von drei Tagen, schriftlich.",
            AUSSER_KUENDIGUNG, shift = false),
        // ---- Mitarbeitervertretungsgesetz der EKD (Neufassung 2024, Stand 12/2025)
        FristRegel("mvg_42", "MVG-EKD", "Zustimmung verweigern oder Erörterung beantragen (Einstellung, Eingruppierung, " +
            "ordentliche Kündigung nach der Probezeit)", "§ 41 Abs. 3 i. V. m. § 38 Abs. 3 MVG-EKD", 2, "wochen",
            "ab Antrag der Dienststellenleitung",
            "schriftlich; sonst gilt die Maßnahme als gebilligt. In dringenden Fällen kann die Dienststellenleitung auf " +
                "drei Arbeitstage abkürzen, auf Antrag verlängern. Abkürzung prüfen.",
            B + "(?:einstellung|einstellen|eingestellt|neueinstellung|eingruppierung|eingruppiert|" + KUENDIGUNG + ")",
            exclude = "$AUSSER|$IN_PROBEZEIT", shift = false),
        FristRegel("mvg_46", "MVG-EKD", "Erörterung verlangen (Mitberatung: außerordentliche Kündigung, Kündigung in der " +
            "Probezeit, Versetzung oder Abordnung über drei Monate)", "§ 45 Abs. 1 i. V. m. § 46 MVG-EKD", 2, "wochen",
            "ab Bekanntgabe der beabsichtigten Maßnahme",
            "sonst gilt die Maßnahme als gebilligt. Bei außerordentlicher Kündigung kann die Dienststellenleitung auf " +
                "drei Arbeitstage verkürzen. Verkürzung prüfen.",
            "(?:$AUSSER)|$IN_PROBEZEIT|$B(?:versetzung|versetzt|versetzen|abordnung|abgeordnet)", shift = false),
        // ---- Mitarbeitervertretungsordnung (katholisch)
        FristRegel("mavo_33", "MAVO", "Einwendungen erheben (Einstellung, Eingruppierung, Versetzung)", "§ 33 Abs. 2 MAVO", 1,
            "wochen", "ab Eingang des Antrags bei der MAV",
            "sonst gilt die Zustimmung als erteilt. Auf Antrag Verlängerung um eine Woche; in dringenden Fällen Verkürzung " +
                "auf drei Tage, bei Einstellungen bis auf 24 Stunden möglich. Verkürzung prüfen.", PERSONELL, shift = false),
        FristRegel("mavo_30", "MAVO", "Einwendungen gegen eine ordentliche Kündigung", "§ 30 Abs. 2 MAVO", 1, "wochen",
            "ab Mitteilung der Kündigungsabsicht", "schriftlich mit Gründen; sonst gilt die Kündigung als nicht beanstandet.",
            "$B(?:$KUENDIGUNG)", exclude = AUSSER, shift = false),
        FristRegel("mavo_31", "MAVO", "Einwendungen gegen eine außerordentliche Kündigung", "§ 31 Abs. 2 MAVO", 3, "tage",
            "ab Mitteilung der Kündigungsabsicht", "schriftlich; der Dienstgeber kann auf 48 Stunden verkürzen.",
            AUSSER_KUENDIGUNG, shift = false),
        // ---- Verfahrensrecht (Recht und Behörde)
        FristRegel("kschg_4", "", "Kündigungsschutzklage erheben", "§ 4 KSchG", 3, "wochen", "ab Zugang der Kündigung",
            "danach gilt die Kündigung als wirksam (§ 7 KSchG).", "kündigungsschutz|kündigungsschutzklage"),
        FristRegel("widerspruch", "", "Widerspruch gegen einen Bescheid einlegen", "§ 70 VwGO, § 84 SGG", 1, "monate",
            "ab Bekanntgabe des Bescheids",
            "mit Rechtsbehelfsbelehrung; ohne oder bei falscher Belehrung ein Jahr (§ 58 VwGO, § 66 SGG).",
            "${B}widerspruch$E|widerspruchsfrist|widerspruch einlegen|widerspruch gegen",
            exclude = "mahnbescheid|widerspruchsbescheid"),
        FristRegel("klage_bescheid", "", "Klage gegen den Widerspruchsbescheid erheben", "§ 74 VwGO, § 87 SGG", 1, "monate",
            "ab Zustellung des Widerspruchsbescheids", "ohne oder bei falscher Belehrung ein Jahr (§ 58 VwGO, § 66 SGG).",
            "widerspruchsbescheid"),
        FristRegel("einspruch_steuer", "", "Einspruch gegen den Steuerbescheid", "§ 355 AO", 1, "monate",
            "ab Bekanntgabe (Zugangsvermutung § 122 AO beachten)", "", "steuerbescheid|einspruch beim finanzamt"),
        FristRegel("berufung", "", "Berufung einlegen", "§ 517 ZPO", 1, "monate", "ab Zustellung des vollständigen Urteils",
            "Begründung binnen zwei Monaten ab Zustellung (§ 520 Abs. 2 ZPO). Andere Verfahrensordnungen abweichend prüfen.",
            "${B}berufung"),
        FristRegel("berufung_begruendung", "", "Berufung begründen", "§ 520 Abs. 2 ZPO", 2, "monate",
            "ab Zustellung des vollständigen Urteils", "auf Antrag verlängerbar.", "${B}berufung"),
        FristRegel("revision", "", "Revision einlegen", "§ 548 ZPO", 1, "monate", "ab Zustellung des vollständigen Urteils",
            "Andere Verfahrensordnungen abweichend prüfen.", "${B}revision$E"),
        FristRegel("versaeumnisurteil", "", "Einspruch gegen das Versäumnisurteil", "§ 339 ZPO", 2, "wochen", "ab Zustellung",
            "Notfrist.", "versäumnisurteil"),
        FristRegel("vollstreckungsbescheid", "", "Einspruch gegen den Vollstreckungsbescheid", "§ 700 Abs. 1, § 339 ZPO", 2,
            "wochen", "ab Zustellung", "Notfrist.", "vollstreckungsbescheid"),
        FristRegel("mahnbescheid", "", "Widerspruch gegen den Mahnbescheid", "§ 692 Abs. 1 Nr. 3, § 694 ZPO", 2, "wochen",
            "ab Zustellung", "danach möglich, solange kein Vollstreckungsbescheid verfügt ist.", "mahnbescheid"),
        FristRegel("strafbefehl", "", "Einspruch gegen den Strafbefehl", "§ 410 Abs. 1 StPO", 2, "wochen", "ab Zustellung", "",
            "strafbefehl"),
        FristRegel("bussgeld", "", "Einspruch gegen den Bußgeldbescheid", "§ 67 Abs. 1 OWiG", 2, "wochen", "ab Zustellung", "",
            "bußgeldbescheid|bussgeldbescheid"),
        FristRegel("sofortige_beschwerde", "", "Sofortige Beschwerde einlegen", "§ 569 Abs. 1 ZPO", 2, "wochen",
            "ab Zustellung der Entscheidung", "Notfrist.", "sofortige beschwerde"),
    )

    private val LAW_HINTS = listOf(
        "MAVO" to Regex("(?<![a-zäöüß])(?:mavo|dienstgeber|caritas|bistum|diözese)(?![a-zäöüß])"),
        "MVG-EKD" to Regex("(?<![a-zäöüß])(?:mvg|mvg-ekd|dienststellenleitung|diakonie|landeskirche)(?![a-zäöüß])"),
        "BetrVG" to Regex("(?<![a-zäöüß])(?:betriebsrat|betrvg|arbeitgeber)(?![a-zäöüß])"),
    )

    /** Rechtsgrundlage der Mitbestimmung aus dem Gespräch; "" = nicht erkennbar. */
    fun detectLaw(m: Meeting): String {
        val text = m.segments.joinToString("\n") { it.text }.lowercase()
        var best = ""
        var score = 0
        for ((law, pat) in LAW_HINTS) {
            val n = pat.findAll(text).count()
            if (n > score) {
                best = law
                score = n
            }
        }
        return best
    }

    fun normalizeLaw(role: String): String {
        val r = role.trim().lowercase().replace(" ", "")
        return LAWS.firstOrNull { r == it.lowercase() || r == it.lowercase().replace("-", "") } ?: ""
    }

    data class Frist(
        val regel: FristRegel,
        val ref: Int,
        val quote: String,
        val start: LocalDate,
        val end: LocalDate,         // gesetzliches Fristende
        val safe: LocalDate,        // spätester sicherer Tag (Erinnerung)
        val shifted: String,        // Hinweis auf Wochenende/Feiertag, "" = keiner
    )

    /** (gesetzliches Fristende, sicherer Tag, Hinweis). */
    fun compute(regel: FristRegel, start: LocalDate): Triple<LocalDate, LocalDate, String> {
        val end = addPeriod(start, regel.n, regel.unit)
        if (isWorkday(end)) return Triple(end, end, "")
        val free = freeName(end)
        if (regel.shift) {
            val nxt = nextWorkday(end)
            return Triple(nxt, nxt, "${fmt(end)} ist $free: Fristende verschiebt sich auf den nächsten Werktag.")
        }
        val prev = prevWorkday(end)
        return Triple(end, prev, "Fristende fällt auf $free; vorsorglich bis ${fmt(prev)} abgeben.")
    }

    private val SENT = Regex("(?<=[.!?])\\s+")

    fun clock(sec: Float): String {
        val s = maxOf(0, sec.toInt())
        val h = s / 3600
        val mi = s % 3600 / 60
        val x = s % 60
        fun two(n: Int) = n.toString().padStart(2, '0')
        return if (h > 0) "$h:${two(mi)}:${two(x)}" else "${two(mi)}:${two(x)}"
    }

    private data class Sentence(val seg: Int, val text: String, val low: String)

    private fun sentences(m: Meeting): List<Sentence> = buildList {
        m.segments.forEachIndexed { i, s ->
            for (p in s.text.trim().split(SENT)) if (p.isNotBlank()) add(Sentence(i, p.trim(), p.trim().lowercase()))
        }
    }

    fun rulesFor(branche: String, law: String): List<FristRegel> =
        if (branche == "MITBESTIMMUNG") REGELN.filter { it.law == law.ifEmpty { "BetrVG" } } else REGELN.filter { it.law == "" }

    fun meetingDate(m: Meeting, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(m.createdAt).atZone(zone).toLocalDate()

    data class FristenResult(val fristen: List<Frist>, val law: String, val known: Boolean)

    /** Fristen aus dem Gespräch mit Rechtsgrundlage (bei Mitbestimmung) und ob sie erkannt bzw. angegeben wurde. */
    fun fristen(m: Meeting, branche: String, role: String = "", start: LocalDate? = null): FristenResult {
        var law = ""
        var known = true
        if (branche == "MITBESTIMMUNG") {
            law = normalizeLaw(role).ifEmpty { detectLaw(m) }
            known = law.isNotEmpty()
            law = law.ifEmpty { "BetrVG" }
        }
        val begin = start ?: meetingDate(m)
        val all = sentences(m)
        val out = mutableListOf<Frist>()
        for (regel in rulesFor(branche, law)) {
            val pat = Regex(regel.pattern)
            val exc = if (regel.exclude.isNotEmpty()) Regex(regel.exclude) else null
            val hit = all.firstOrNull { s ->
                val mt = pat.find(s.low)
                mt != null && !(exc?.containsMatchIn(s.low) ?: false) && !negated(s.low, mt.range.first) && !DONE.containsMatchIn(s.low)
            } ?: continue
            val (end, safe, note) = compute(regel, begin)
            out += Frist(regel, hit.seg, hit.text, begin, end, safe, note)
        }
        return FristenResult(out, law, known)
    }

    private fun unitText(n: Int, unit: String): String = when (unit) {
        "tage" -> if (n == 1) "1 Tag" else "$n Tage"
        "wochen" -> if (n == 1) "1 Woche" else "$n Wochen"
        else -> if (n == 1) "1 Monat" else "$n Monate"
    }

    const val FRISTEN_NOTE = "Hinweis: Fristen ohne Gewähr und keine Rechtsberatung. Berechnet nach §§ 187, 188 BGB mit bundesweiten " +
        "Feiertagen; Landesfeiertage, abweichende Zustellung und Verkürzungen bitte prüfen."

    fun fristenText(m: Meeting, branche: String, role: String = "", start: LocalDate? = null): Pair<String, List<TaskItem>> {
        val (fs, law, known) = fristen(m, branche, role, start)
        val begin = start ?: meetingDate(m)
        var head = "Fristen aus der Besprechung „${m.title}“"
        if (branche == "MITBESTIMMUNG") head += " (Rechtsgrundlage: $law)"
        val lines = mutableListOf(head,
            "Berechnet ab ${fmt(begin)} als Tag des Eingangs bzw. der Zustellung. Bitte das tatsächliche Datum prüfen.")
        if (branche == "MITBESTIMMUNG" && !known) {
            lines += "Rechtsgrundlage nicht erkannt: BetrVG angenommen. Für MVG-EKD oder MAVO bitte neu erstellen."
        }
        val tasks = mutableListOf<TaskItem>()
        if (fs.isEmpty()) lines += listOf("", "In dieser Besprechung wurde kein fristgebundener Vorgang erkannt.")
        for (f in fs) {
            val r = f.regel
            lines += listOf("", "## ${r.title}", "- Rechtsgrundlage: ${r.basis}", "- Frist: ${unitText(r.n, r.unit)} ${r.start}",
                "- Fristende: ${fmt(f.end)}")
            if (f.shifted.isNotEmpty()) lines += "- ${f.shifted}"
            if (r.note.isNotEmpty()) lines += "- Hinweis: ${r.note}"
            if (f.ref >= 0) lines += "- Anlass im Gespräch: „${f.quote}“ (${clock(m.segments[f.ref].start)})"
            tasks += TaskItem("Frist ${r.basis}: ${r.title} (Fristende ${fmt(f.end)})", "offen", fmt(f.safe),
                id = "frist-${r.id}-${m.id}", ref = f.ref, edited = true)
            if (branche != "MITBESTIMMUNG") {
                val pre = f.safe.minusDays(7)
                if (pre.isAfter(begin)) {
                    tasks += TaskItem("Vorfrist ${r.basis}: ${r.title} (Fristende ${fmt(f.end)})", "offen", fmt(prevWorkday(pre)),
                        id = "vorfrist-${r.id}-${m.id}", ref = f.ref, edited = true)
                }
            }
        }
        lines += listOf("", FRISTEN_NOTE)
        return lines.joinToString("\n") to tasks
    }

    // ------------------------------------------------------------------ Pflege: Risikohinweise

    data class Risiko(val id: String, val label: String, val pattern: String, val hint: String)

    val RISIKEN: List<Risiko> = listOf(
        Risiko("sturz", "Sturz", "gestürzt|stürzt|(?<![a-zäöüß])sturz(?![a-zäöüß])|sturzereignis|hingefallen|umgefallen|" +
            "aus dem bett gefallen|ausgerutscht|gestolpert",
            "Sturzrisiko einschätzen, Sturzereignisprotokoll prüfen (Expertenstandard Sturzprophylaxe)."),
        Risiko("haut", "Haut und Dekubitus", "dekubitus|druckstelle|druckgeschwür|gerötet|rötung|wunde|wundgelegen|" +
            "offene stelle|hautdefekt|hautriss",
            "Haut beurteilen, Dekubitusrisiko einschätzen, Wunddokumentation prüfen (Expertenstandard Dekubitusprophylaxe)."),
        Risiko("ernaehrung", "Ernährung und Flüssigkeit", "trinkt wenig|trinkt zu wenig|trinkt kaum|trinkt nicht genug|" +
            "wenig getrunken|nur \\d+ ?ml|exsikk|dehydr|gewichtsverlust|gewichtsabnahme|abgenommen|isst wenig|isst kaum|" +
            "isst nichts|kaum gegessen|nichts gegessen|wenig gegessen|appetitlos|schluckbeschwerden|verschluckt",
            "Ess- und Trinkmenge beobachten, Gewicht kontrollieren (Expertenstandard Ernährungsmanagement)."),
        Risiko("schmerz", "Schmerz", "schmerz",
            "Schmerz einschätzen und dokumentieren (Expertenstandard Schmerzmanagement)."),
        Risiko("kognition", "Verhalten und Orientierung", "verwirrt|desorientiert|unruhig|weglauf|hinlauf|aggressiv|delir",
            "Veränderung beobachten und dokumentieren; bei plötzlicher Verwirrtheit ärztlich abklären lassen."),
        Risiko("kontinenz", "Kontinenz", "inkontinen|eingenässt|eingekotet|harnverhalt",
            "Kontinenz einschätzen (Expertenstandard Kontinenzförderung)."),
        Risiko("medikation", "Medikation", "(?:tablette|tabletten|medikament|medikamente|medikation)[a-zäöüß]*(?: [a-zäöüß]+){0,4} " +
            "(?:verweigert|nicht genommen|vergessen|ausgespuckt)|verweigert (?:die |ihre |seine )?(?:tablette|medikament)",
            "Einnahme dokumentieren und ärztlich informieren."),
        Risiko("vital", "Vitalzeichen", "fieber|unterzucker|überzucker|hypoglyk|blutzucker(?: [a-zäöüß]+){0,2} (?:zu )?(?:hoch|niedrig)|" +
            "blutdruck(?: [a-zäöüß]+){0,2} (?:zu )?(?:hoch|niedrig)|atemnot|luftnot|kurzatmig",
            "Vitalzeichen kontrollieren, bei Auffälligkeit ärztlich informieren."),
    )
    private val RISIKO_RX = RISIKEN.associate { it.id to Regex(it.pattern) }

    private val NEG = Regex("(?<![a-zäöüß])(?:kein|keine|keinen|keinem|nicht|nie|ohne)(?![a-zäöüß])")
    private val PERSON = Regex("(?<![A-Za-zÄÖÜäöüß])(?:Frau|Herrn?)\\s+(?:Dr\\.\\s+)?([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)")
    private val WORD3 = Regex("[a-zäöüß]{3,}")

    private val NEG_AFTER = Regex("nicht (?:vor|bestätigt|gesichert)|ausgeschlossen|unauffällig")
    private val CLAUSE = Regex("[,;:]| aber | jedoch ")

    /**
     * Verneinung kurz vor der Fundstelle („nicht gestürzt“, „keine Rötung“) oder danach im selben Satzteil
     * („Depression liegt nicht vor“, „Sturz ausgeschlossen“).
     */
    private fun negated(low: String, start: Int): Boolean {
        if (NEG.containsMatchIn(low.substring(maxOf(0, start - 25), start))) return true
        val clause = low.substring(start).split(CLAUSE, limit = 2)[0]
        return NEG_AFTER.containsMatchIn(clause)
    }

    private fun personKey(name: String, title: String): String = (if (title.startsWith("Frau")) "Frau " else "Herr ") + name

    data class RisikoHinweis(val person: String, val risiko: Risiko, val seg: Int, val sentence: String)

    /** Hinweise in Reihenfolge des Gesprächs, je Person und Risiko einmal. */
    fun risikohinweise(m: Meeting): List<RisikoHinweis> {
        val out = mutableListOf<RisikoHinweis>()
        val seen = mutableSetOf<Pair<String, String>>()
        var current = ""
        for (s in sentences(m)) {
            val names = PERSON.findAll(s.text).map { personKey(it.groupValues[1], it.value) }.toList()
            if (names.isNotEmpty()) current = names.first()
            for (r in RISIKEN) {
                val mt = RISIKO_RX.getValue(r.id).find(s.low) ?: continue
                if (negated(s.low, mt.range.first)) continue
                if (!seen.add(current to r.id)) continue
                out += RisikoHinweis(current, r, s.seg, s.text)
            }
        }
        return out
    }

    const val RISIKO_NOTE = "Hinweise aus dem Gespräch, regelbasiert erkannt. Keine Risikoeinschätzung und kein Ersatz für die " +
        "fachliche Beurteilung durch die Pflegefachkraft."

    fun risikohinweiseText(m: Meeting, person: String = ""): String {
        var items = risikohinweise(m)
        if (person.isNotBlank()) {
            val want = WORD3.findAll(person.lowercase()).map { it.value }.filter { it !in setOf("frau", "herr", "herrn") }.toSet()
            items = items.filter { h -> WORD3.findAll(h.person.lowercase()).any { it.value in want } }
        }
        val lines = mutableListOf("Risikohinweise aus „${m.title}“ – fachlich prüfen", RISIKO_NOTE)
        if (items.isEmpty()) {
            lines += listOf("", "Keine Hinweise auf Sturz, Haut, Ernährung, Schmerz, Orientierung, Kontinenz, Medikation oder " +
                "Vitalzeichen erkannt.")
            return lines.joinToString("\n")
        }
        for (p in items.map { it.person }.distinct()) {
            lines += listOf("", "## ${p.ifEmpty { "Ohne Namensnennung" }}")
            for (h in items.filter { it.person == p }) {
                lines += "- ${h.risiko.label}: „${h.sentence}“ (${clock(m.segments[h.seg].start)}). ${h.risiko.hint}"
            }
        }
        return lines.joinToString("\n")
    }

    // ------------------------------------------------------------------ Medizin: ICD-10-Vorschläge

    /**
     * (Suchmuster, Bezeichnung, ICD-10-Kategorie). Nur dreistellige Kategorien (bzw. eindeutige Schlüssel), damit der
     * endständige ICD-10-GM-Kode im Praxisverwaltungssystem gewählt wird. Spezifische Muster vor allgemeinen.
     */
    val ICD: List<Triple<String, String, String>> = listOf(
        Triple("diabetes mellitus typ (?:2|ii|zwei)|typ[- ]2[- ]diabet|typ[- ]ii[- ]diabet|diabetes typ (?:2|ii|zwei)",
            "Diabetes mellitus Typ 2", "E11"),
        Triple("diabetes mellitus typ (?:1|i|eins)(?![a-zäöüß0-9])|typ[- ]1[- ]diabet|diabetes typ (?:1|i|eins)(?![a-zäöüß0-9])",
            "Diabetes mellitus Typ 1", "E10"),
        Triple("diabetes|zuckerkrank", "Diabetes mellitus, nicht näher bezeichnet", "E14"),
        Triple("hypertonie|bluthochdruck", "Essentielle Hypertonie", "I10"),
        Triple("hypercholesterin|fettstoffwechselstörung|hyperlipid", "Störung des Lipoproteinstoffwechsels", "E78"),
        Triple("hypothyreose|schilddrüsenunterfunktion", "Hypothyreose", "E03"),
        Triple("hyperthyreose|schilddrüsenüberfunktion", "Hyperthyreose", "E05"),
        Triple("adipositas", "Adipositas", "E66"),
        Triple("exsikkose|dehydratation|dehydration", "Volumenmangel", "E86"),
        Triple("eisenmangelanämie", "Eisenmangelanämie", "D50"),
        Triple("anämie|blutarmut", "Anämie", "D64"),
        Triple("vorhofflimmern", "Vorhofflimmern und Vorhofflattern", "I48"),
        Triple("herzinsuffizienz|herzschwäche", "Herzinsuffizienz", "I50"),
        Triple("koronare herzkrankheit|(?<![a-zäöüß])khk(?![a-zäöüß])", "Chronische ischämische Herzkrankheit", "I25"),
        Triple("herzinfarkt|myokardinfarkt", "Akuter Myokardinfarkt", "I21"),
        Triple("(?<![a-zäöüß])tia(?![a-zäöüß])|transitorische ischämische attacke", "Transitorische zerebrale Ischämie", "G45"),
        Triple("schlaganfall|hirninfarkt|apoplex", "Hirninfarkt", "I63"),
        Triple("lungenembolie", "Lungenembolie", "I26"),
        Triple("beinvenenthrombose|tiefe venenthrombose|thrombose", "Venenthrombose", "I80"),
        Triple("asthma", "Asthma bronchiale", "J45"),
        Triple("(?<![a-zäöüß])copd(?![a-zäöüß])|chronisch obstruktive lungen", "Chronische obstruktive Lungenkrankheit", "J44"),
        Triple("pneumonie|lungenentzündung", "Pneumonie", "J18"),
        Triple("akute bronchitis|(?<![a-zäöüß])bronchitis", "Akute Bronchitis", "J20"),
        Triple("covid|corona-infektion|coronainfektion", "COVID-19, Virus nachgewiesen", "U07.1"),
        Triple("influenza|(?<![a-zäöüß])grippe(?![a-zäöüß])", "Grippe", "J11"),
        Triple("grippaler infekt|erkältung|infekt der oberen atemwege", "Akute Infektion der oberen Atemwege", "J06"),
        Triple("sinusitis|nasennebenhöhlenentzündung", "Akute Sinusitis", "J01"),
        Triple("tonsillitis|mandelentzündung", "Akute Tonsillitis", "J03"),
        Triple("mittelohrentzündung|otitis media", "Otitis media", "H66"),
        Triple("harnwegsinfekt|harnwegsinfektion|blasenentzündung|zystitis", "Harnwegsinfektion", "N39.0"),
        Triple("gastroenteritis|magen-darm-infekt|magen-darm-grippe", "Gastroenteritis", "A09"),
        Triple("refluxkrankheit|(?<![a-zäöüß])reflux|sodbrennen", "Gastroösophageale Refluxkrankheit", "K21"),
        Triple("obstipation|verstopfung", "Obstipation", "K59"),
        Triple("chronische niereninsuffizienz|niereninsuffizienz", "Chronische Nierenkrankheit", "N18"),
        Triple("bandscheibenvorfall", "Bandscheibenschaden", "M51"),
        Triple("rückenschmerz|kreuzschmerz|lumbago|lumbalgie", "Rückenschmerzen", "M54"),
        Triple("gonarthrose|kniearthrose|arthrose im knie|arthrose des knie", "Gonarthrose", "M17"),
        Triple("koxarthrose|hüftarthrose|arthrose der hüfte|arthrose in der hüfte", "Koxarthrose", "M16"),
        Triple("arthrose", "Arthrose, sonstige", "M19"),
        Triple("osteoporose", "Osteoporose", "M81"),
        Triple("gicht", "Gicht", "M10"),
        Triple("dekubitus|druckgeschwür", "Dekubitalgeschwür", "L89"),
        Triple("neurodermitis|atopisches ekzem|atopische dermatitis", "Atopisches Ekzem", "L20"),
        Triple("psoriasis|schuppenflechte", "Psoriasis", "L40"),
        Triple("rezidivierende depressi", "Rezidivierende depressive Störung", "F33"),
        Triple("depressi", "Depressive Episode", "F32"),
        Triple("panikstörung|panikattacke", "Panikstörung", "F41"),
        Triple("angststörung", "Andere Angststörung", "F41"),
        Triple("posttraumatische belastungsstörung|(?<![a-zäöüß])ptbs(?![a-zäöüß])", "Posttraumatische Belastungsstörung", "F43"),
        Triple("anpassungsstörung", "Anpassungsstörung", "F43"),
        Triple("alzheimer", "Alzheimer-Krankheit", "G30"),
        Triple("demenz", "Demenz, nicht näher bezeichnet", "F03"),
        Triple("parkinson", "Primäres Parkinson-Syndrom", "G20"),
        Triple("multiple sklerose|(?<![a-zäöüß])ms-schub", "Multiple Sklerose", "G35"),
        Triple("epilepsie|krampfanfall", "Epilepsie", "G40"),
        Triple("migräne", "Migräne", "G43"),
        Triple("schlafstörung|insomnie", "Schlafstörung", "G47"),
        Triple("alkoholabhängig|alkoholkrank|alkoholsucht", "Psychische und Verhaltensstörungen durch Alkohol", "F10"),
        Triple("nikotinabhängig|tabakabhängig", "Psychische und Verhaltensstörungen durch Tabak", "F17"),
        Triple("schizophren", "Schizophrenie", "F20"),
        Triple("(?<![a-zäöüß])adhs(?![a-zäöüß])|aufmerksamkeitsdefizit", "Hyperkinetische Störung", "F90"),
        Triple("autismus|autistisch", "Tiefgreifende Entwicklungsstörung", "F84"),
        Triple("harninkontinenz", "Harninkontinenz, nicht näher bezeichnet", "R32"),
        Triple("stuhlinkontinenz", "Stuhlinkontinenz", "R15"),
        Triple("schwindel", "Schwindel und Taumel", "R42"),
    )
    private val ICD_RX = ICD.map { Regex(it.first) }

    private val DOUBT = Regex("verdacht auf|(?<![a-zäöüß])v\\. ?a\\.|verdachtsdiagnose|vermutlich|möglicherweise")
    private val HISTORY = Regex("zustand nach|(?<![a-zäöüß])z\\. ?n\\.")
    private val FAMILY = Regex("(?<![a-zäöüß])(?:vater|mutter|bruder|schwester|eltern|großvater|großmutter|oma|opa|familie)(?![a-zäöüß])")

    data class IcdVorschlag(val code: String, val name: String, val seg: Int, val sentence: String, val extra: String)

    /** Je Kode einmal, in Reihenfolge des Gesprächs; verneinte Nennungen und Familienanamnese fallen weg. */
    fun icdVorschlaege(m: Meeting): List<IcdVorschlag> {
        val out = mutableListOf<IcdVorschlag>()
        val seen = mutableSetOf<String>()
        for (s in sentences(m)) {
            val taken = mutableListOf<IntRange>()
            ICD.forEachIndexed { k, (_, name, code) ->
                for (mt in ICD_RX[k].findAll(s.low)) {
                    if (taken.any { mt.range.first >= it.first && mt.range.first < it.last + 1 }) continue
                    taken += mt.range.first until mt.range.last + 1
                    if (code in seen || negated(s.low, mt.range.first) || FAMILY.containsMatchIn(s.low)) break
                    seen += code
                    val extra = when {
                        DOUBT.containsMatchIn(s.low) -> "Verdacht"
                        HISTORY.containsMatchIn(s.low) -> "Zustand nach"
                        else -> ""
                    }
                    out += IcdVorschlag(code, name, s.seg, s.text, extra)
                    break
                }
            }
        }
        val codes = out.map { it.code }.toSet()
        return out.filter { v -> ICD_GENERAL[v.code].orEmpty().none { it in codes } }
    }

    /** Allgemeiner Kode entfällt, wenn ein spezifischer derselben Gruppe genannt ist. */
    val ICD_GENERAL = mapOf("E14" to listOf("E10", "E11"), "F32" to listOf("F33"), "M19" to listOf("M16", "M17"),
        "D64" to listOf("D50"), "F03" to listOf("G30"), "I80" to listOf("I26"))

    const val ICD_NOTE = "Nur Diagnosen, die im Gespräch ausdrücklich genannt wurden, als ICD-10-Kategorie. Den endständigen " +
        "ICD-10-GM-Kode und die Zusatzkennzeichen (G, V, Z, A) bitte im Praxisverwaltungssystem wählen. " +
        "Keine Abrechnungsziffern (EBM/GOÄ)."

    fun icdText(m: Meeting, person: String = ""): String {
        val items = icdVorschlaege(m)
        val lines = mutableListOf("Entwurf – ärztlich zu prüfen",
            "ICD-10-Vorschläge aus „${m.title}“" + if (person.isNotBlank()) " für ${person.trim()}" else "", ICD_NOTE, "")
        if (items.isEmpty()) lines += "Im Gespräch wurde keine Diagnose aus der Vorschlagsliste genannt."
        for (v in items) {
            val add = if (v.extra.isNotEmpty()) " (${v.extra})" else ""
            lines += "- ${v.code} – ${v.name}$add: „${v.sentence}“ (${clock(m.segments[v.seg].start)})"
        }
        return lines.joinToString("\n")
    }

    // ------------------------------------------------------------------ Verein: Beschlussfähigkeit und Mehrheiten

    data class Quorum(val present: Int, val members: Int, val required: String)

    private val REQ = Regex("\\d{1,6}%?")
    private val DIGITS = Regex("\\d{1,6}")

    /** „anwesend/Mitglieder/erforderlich“ (z. B. „12/30/50%“ oder „12/30/10“). */
    fun parseQuorum(role: String): Quorum {
        val parts = role.split("/").map { it.trim() } + listOf("", "", "")
        fun num(s: String) = if (DIGITS.matches(s)) s.toInt() else 0
        val req = parts[2].replace(" ", "").let { if (REQ.matches(it)) it else "" }
        return Quorum(num(parts[0]), num(parts[1]), req)
    }

    /** (Art, erforderliche Mehrheit) nach BGB, falls die Satzung nichts anderes bestimmt (§ 40 BGB). */
    private fun voteKind(text: String): Pair<String, String> {
        val t = text.lowercase()
        if ("zweck" in t && ("änder" in t || "geändert" in t)) return "Zweckänderung" to "Zustimmung aller Mitglieder (§ 33 Abs. 1 Satz 2 BGB)"
        if ("satzung" in t && ("änder" in t || "geändert" in t || "neufassung" in t)) {
            return "Satzungsänderung" to "drei Viertel der abgegebenen Stimmen (§ 33 Abs. 1 Satz 1 BGB)"
        }
        if ("auflösung" in t && "verein" in t) return "Auflösung" to "drei Viertel der abgegebenen Stimmen (§ 41 BGB)"
        return "" to "Mehrheit der abgegebenen Stimmen (§ 32 Abs. 1 Satz 3 BGB)"
    }

    fun checkVote(text: String): String {
        val (yes, no, abst) = DecisionRegister.voteCounts(text)
        val (kind, need) = voteKind(text)
        val low = text.lowercase()
        if (yes == null && no == null) {
            if ("einstimmig" in low || "ohne gegenstimme" in low) {
                if (kind == "Zweckänderung") return "einstimmig – erforderlich: $need; erreicht, wenn alle Mitglieder zugestimmt haben"
                return "einstimmig – erforderlich: $need; erreicht"
            }
            return "Abstimmungsergebnis nicht erfasst – erforderlich: $need; bitte Ja, Nein und Enthaltungen nachtragen"
        }
        val y = yes ?: 0
        val n = no ?: 0
        val counts = listOfNotNull(yes?.let { "$it Ja" }, no?.let { "$it Nein" },
            abst?.let { "$it Enthaltung${if (it != 1) "en" else ""}" }).joinToString(", ")
        if (kind == "Zweckänderung") return "$counts – erforderlich: $need; nur mit Zustimmung aller Mitglieder wirksam, bitte prüfen"
        val ok = if (kind == "Satzungsänderung" || kind == "Auflösung") y + n > 0 && 4 * y >= 3 * (y + n) else y > n
        return "$counts (Enthaltungen zählen nicht) – erforderlich: $need; ${if (ok) "erreicht" else "nicht erreicht"}"
    }

    const val VEREIN_NOTE = "Hinweis: Prüfung nach den Regeln des BGB. Die Satzung geht vor (§ 40 BGB): Beschlussfähigkeit, " +
        "Mehrheiten und Ladung bitte mit der Satzung abgleichen. Keine Rechtsberatung."

    fun beschlusspruefungText(m: Meeting, role: String = ""): String {
        var (present, members, req) = parseQuorum(role)
        val lines = mutableListOf("Beschlussprüfung „${m.title}“")
        val src: String
        if (present == 0) {
            val names = (m.speakers.map { it.name.trim().lowercase() }.filter { it.isNotEmpty() } +
                m.participants.map { it.trim().lowercase() }.filter { it.isNotEmpty() }).toSet()
            present = names.size
            src = "$present (Teilnehmende laut Aufnahme, bitte prüfen)"
        } else {
            src = present.toString()
        }
        lines += "Anwesend: $src" + if (members > 0) " von $members Mitgliedern" else ""
        when {
            req.endsWith("%") -> if (members > 0) {
                val need = (members * req.dropLast(1).toInt() + 99) / 100
                val ok = present >= need
                lines += "Beschlussfähigkeit: ${if (ok) "gegeben" else "nicht gegeben"} (erforderlich laut Satzung $req = $need Mitglieder)"
            } else {
                lines += "Beschlussfähigkeit: nicht prüfbar – Zahl der Mitglieder fehlt"
            }
            req.isNotEmpty() -> {
                val ok = present >= req.toInt()
                lines += "Beschlussfähigkeit: ${if (ok) "gegeben" else "nicht gegeben"} (erforderlich laut Satzung $req Anwesende)"
            }
            else -> lines += "Beschlussfähigkeit: Das BGB verlangt keine Mindestzahl; ordnungsgemäße Einladung vorausgesetzt. " +
                "Mindestzahl laut Satzung bitte angeben."
        }
        val decisions = m.summary.decisions
        lines += listOf("", "## Beschlüsse")
        if (decisions.isEmpty()) lines += "- Im Protokoll stehen keine Beschlüsse."
        decisions.forEachIndexed { j, d -> lines += "- ${j + 1}. ${d.trim()} → ${checkVote(d)}" }
        lines += listOf("", VEREIN_NOTE)
        return lines.joinToString("\n")
    }

    // ------------------------------------------------------------------ Einstieg für Versions.generate

    /** Fristen-Art aus der Zielgruppe: Rechtsgrundlage der Mitbestimmung („auto“ = erkennen) oder leer = Verfahrensrecht. */
    fun fristenBranche(role: String): String =
        if (normalizeLaw(role).isNotEmpty() || role.trim().lowercase() == "auto") "MITBESTIMMUNG" else "RECHT"

    /** Text (bei Fristen auch die Fristen als Aufgaben) einer regelbasierten Fassung. */
    fun generateText(m: Meeting, kind: String, role: String): Pair<String, List<TaskItem>> = when (kind) {
        "fristen" -> fristenText(m, fristenBranche(role), normalizeLaw(role))
        "risikohinweise" -> risikohinweiseText(m, role) to emptyList()
        "icd_vorschlaege" -> icdText(m, role) to emptyList()
        "beschlusspruefung" -> beschlusspruefungText(m, role) to emptyList()
        else -> throw IllegalArgumentException(kind)
    }

    /** Fristen einer Fassung in die Aufgaben der Besprechung übernehmen (gleiche Kennung wird ersetzt, nicht verdoppelt). */
    fun adoptTasks(m: Meeting, tasks: List<TaskItem>): Meeting {
        val ids = tasks.map { it.id }.toSet()
        return m.copy(tasks = m.tasks.filter { it.id !in ids } + tasks.map { it.copy(edited = true) })
    }
}
