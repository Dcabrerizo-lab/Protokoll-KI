package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import java.util.UUID

/**
 * Kurzfassung für Gäste in ihrer Sprache: Bei Besprechungen, deren Protokoll auf Deutsch ist, obwohl (auch) eine
 * andere Sprache gesprochen wurde, entsteht aus dem fertigen deutschen Ergebnisprotokoll (nicht aus dem
 * Transkript) eine kurze Fassung je Sprache der Gäste: Kernpunkte, Beschlüsse, Aufgaben mit Verantwortlichen
 * und Fristen. Gespeichert als weitere Fassung ([Versions], Art [KIND], lang = Sprache der Gäste).
 *
 * Prüfung: Alle Namen, Daten und Zahlen aus den Aufgaben müssen in der Kurzfassung stehen; sonst wird einmal
 * nachgefasst und, falls es dann noch fehlt, die Aufgabenliste regelbasiert angehängt. Gleiche Regeln am PC
 * (pc/pkpc/gaeste.py), wortgleich geprüft über app/src/test/resources/gaeste_paritaet.json.
 */
object GuestSummary {
    const val KIND = "gaeste"
    const val MAX_TOKENS = 600

    /** Sprachen, die das Sprachmodell zuverlässig schreibt. */
    val RELIABLE = listOf("en", "fr", "es", "it", "nl", "pt", "pl", "tr")
    /** Angeboten, aber als „ungenauer“ gekennzeichnet (vor der Weitergabe prüfen lassen). */
    val LESS_ACCURATE = listOf("ru", "uk", "cs", "ro", "ar", "id", "vi", "zh")

    fun offered(code: String): Boolean = code in RELIABLE || code in LESS_ACCURATE
    fun accurate(code: String): Boolean = code in RELIABLE

    /** Feste Wörter je Sprache: Titel, Kernpunkte, Beschlüsse, Aufgaben, verantwortlich, Frist, offen, Sprachname. */
    data class Words(val title: String, val keyPoints: String, val decisions: String, val tasks: String,
                     val owner: String, val due: String, val open: String, val native: String)

    val WORDS: Map<String, Words> = mapOf(
        "en" to Words("Summary", "Key points", "Decisions", "Tasks", "responsible", "due", "open", "English"),
        "fr" to Words("Résumé", "Points clés", "Décisions", "Tâches", "responsable", "échéance", "ouvert", "Français"),
        "es" to Words("Resumen", "Puntos clave", "Decisiones", "Tareas", "responsable", "plazo", "abierto", "Español"),
        "it" to Words("Sintesi", "Punti chiave", "Decisioni", "Compiti", "responsabile", "scadenza", "aperto", "Italiano"),
        "nl" to Words("Samenvatting", "Kernpunten", "Besluiten", "Taken", "verantwoordelijk", "termijn", "open", "Nederlands"),
        "pt" to Words("Resumo", "Pontos principais", "Decisões", "Tarefas", "responsável", "prazo", "em aberto", "Português"),
        "pl" to Words("Podsumowanie", "Najważniejsze punkty", "Decyzje", "Zadania", "odpowiedzialny", "termin", "otwarte", "Polski"),
        "tr" to Words("Özet", "Ana noktalar", "Kararlar", "Görevler", "sorumlu", "son tarih", "açık", "Türkçe"),
        "ru" to Words("Краткое изложение", "Основные пункты", "Решения", "Задачи", "ответственный", "срок", "открыто", "Русский"),
        "uk" to Words("Короткий виклад", "Основні пункти", "Рішення", "Завдання", "відповідальний", "строк", "відкрито", "Українська"),
        "cs" to Words("Shrnutí", "Hlavní body", "Rozhodnutí", "Úkoly", "odpovídá", "termín", "otevřeno", "Čeština"),
        "ro" to Words("Rezumat", "Puncte principale", "Decizii", "Sarcini", "responsabil", "termen", "deschis", "Română"),
        "ar" to Words("ملخص", "النقاط الرئيسية", "القرارات", "المهام", "المسؤول", "الموعد النهائي", "مفتوح", "العربية"),
        "id" to Words("Ringkasan", "Poin utama", "Keputusan", "Tugas", "penanggung jawab", "tenggat", "terbuka", "Bahasa Indonesia"),
        "vi" to Words("Tóm tắt", "Điểm chính", "Quyết định", "Nhiệm vụ", "người phụ trách", "hạn", "chưa xác định", "Tiếng Việt"),
        "zh" to Words("摘要", "要点", "决定", "任务", "负责人", "期限", "待定", "中文"),
    )

    /**
     * Sprachen der Gäste: Protokoll auf Deutsch, gesprochen (auch) in anderen angebotenen Sprachen
     * (Sprachwechsel: alle erkannten Sprachen, sonst die Besprechungssprache). Deutsch selbst nie.
     */
    fun languages(m: Meeting): List<String> {
        val germanMinutes = m.protocolLanguage == "de" || (m.protocolLanguage.isEmpty() && Lang.of(m.language) == Lang.DE)
        if (!germanMinutes) return emptyList()
        return (m.spokenLanguages + m.language).mapNotNull { Lang.known(it)?.code }
            .filter { it != "de" && offered(it) }.distinct()
    }

    /** Sprachen der Gäste, für die es noch keine Kurzfassung gibt. */
    fun missingLanguages(m: Meeting): List<String> =
        languages(m).filter { l -> m.versions.none { it.kind == KIND && it.lang == l } }

    /** (System, Nutzer): deutsches Protokoll als Material, Anweisungen mit den festen Überschriften der Zielsprache. */
    fun prompt(m: Meeting, lang: String, date: String): Pair<String, String> {
        val w = WORDS.getValue(lang)
        val name = Versions.languageName(lang)
        val rules = """Schreibe eine kurze Fassung dieses Protokolls auf $name für Teilnehmende, die kein Deutsch sprechen.
Aufbau, Überschriften wörtlich übernehmen:
## ${w.keyPoints}
3 bis 5 Stichpunkte mit "- ": die wichtigsten Ergebnisse.
## ${w.decisions}
je Beschluss ein Stichpunkt; ohne Beschlüsse den Abschnitt weglassen.
## ${w.tasks}
je Aufgabe ein Stichpunkt: Aufgabe – ${w.owner}: Name, ${w.due}: Frist.
Namen von Personen, Zahlen und Datumsangaben unverändert aus dem Protokoll übernehmen.
Höchstens 200 Wörter, alles auf $name.
${Versions.GROUND_RULE}"""
        return Versions.SYSTEM to Versions.protocolText(m, date) + "\n\n" + rules
    }

    private val LETTERS = Regex("\\p{L}+")
    private val NUMBER = Regex("[0-9]+")
    private val DATE = Regex("[0-9]{1,2}\\.[0-9]{1,2}\\.[0-9]{4}")
    /** Anredewörter und unbestimmte Angaben, die kein Name sind. */
    private val NOT_NAME = setOf("frau", "herr", "herrn", "pani", "pan", "pana", "bey", "hanım", "hanim", "mr", "mrs", "ms",
        "dr", "prof", "offen", "person", "alle", "team", "gemeinsam", "all", "everyone", "sprecher", "sprecherin", "unklar",
        "unbekannt", "niemand")

    /** Was aus den Aufgaben in der Kurzfassung stehen muss: Namen der Verantwortlichen, Daten der Fristen, Zahlen. */
    fun required(m: Meeting): List<String> {
        val out = linkedSetOf<String>()
        for (t in m.tasks) {
            LETTERS.findAll(t.owner).map { it.value }.filter { it.length >= 3 && it.lowercase() !in NOT_NAME }.forEach { out += it }
            DATE.findAll(t.due).forEach { out += it.value }
            NUMBER.findAll(t.text).forEach { out += it.value }
        }
        return out.toList()
    }

    /** Fehlende Pflichtangaben (Namen ohne Groß-/Kleinschreibung, Zahlen als ganze Zahl). */
    fun missing(text: String, required: List<String>): List<String> {
        val low = text.lowercase()
        return required.filter { r ->
            if (r.all { it.isDigit() }) !Regex("(?<![0-9])$r(?![0-9])").containsMatchIn(text)
            else !low.contains(r.lowercase())
        }
    }

    /** Antwort bereinigen; Zeilen mit Zahlen, die nicht im Protokoll stehen (außer 1 bis 12), fallen weg. */
    fun clean(raw: String, source: String): String {
        val nums = Versions.sourceIndex(source).nums
        return Versions.cleanOutput(raw).split("\n").filter { line ->
            NUMBER.findAll(line).map { it.value }.filter { it.length <= 9 }.all { it.toLong() in nums || it.toLong() <= 12 }
        }.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** Aufgabenabschnitt des Modells durch die Aufgabenliste aus dem Protokoll ersetzen (Namen und Fristen sicher). */
    fun withTaskList(body: String, m: Meeting, lang: String): String {
        val w = WORDS.getValue(lang)
        val kept = mutableListOf<String>()
        var skip = false
        for (line in body.split("\n")) {
            val t = line.trim()
            if (t.startsWith("#")) skip = t.trimStart('#').trim().equals(w.tasks, ignoreCase = true)
            if (!skip) kept += line
        }
        val base = kept.joinToString("\n").trim()
        if (m.tasks.isEmpty()) return base
        fun v(s: String) = if (s.trim().isEmpty() || s.trim().lowercase() == "offen") w.open else s.trim()
        val list = m.tasks.joinToString("\n") { "- ${it.text.trim()} – ${w.owner}: ${v(it.owner)}, ${w.due}: ${v(it.due)}" }
        return (if (base.isEmpty()) "" else base + "\n\n") + "## ${w.tasks}\n" + list
    }

    /** Fertiger Text: Titelzeile „# Özet: Titel“ (wie übersetzte Fassungen), dann der Inhalt. */
    fun compose(m: Meeting, lang: String, body: String): String =
        "# ${WORDS.getValue(lang).title}: ${m.title.trim().ifEmpty { "Besprechung" }}\n\n" + body.trim()

    /** Kurzfassung erzeugen; null, wenn die Sprache nicht angeboten wird oder nichts Brauchbares entsteht. */
    fun generate(m: Meeting, lang: String, model: TextModel, modelName: String = "", date: String = Versions.dateText(m.createdAt),
                 progress: LlmProgress? = null): MeetingVersion? {
        if (!offered(lang)) return null
        val (system, user) = prompt(m, lang, date)
        val source = Versions.protocolText(m, date)
        val req = required(m)
        var best: String? = null
        var bestMissing = Int.MAX_VALUE
        for (temp in listOf(0.2f, 0.0f)) {
            val body = clean(model.complete(system, user, MAX_TOKENS, temp, null, progress), source)
            if (body.isBlank()) continue
            val miss = missing(body, req).size
            if (miss == 0) return version(lang, compose(m, lang, body), modelName)
            if (miss < bestMissing) { best = body; bestMissing = miss }
        }
        val body = best ?: if (m.tasks.isNotEmpty()) "" else return null
        return version(lang, compose(m, lang, withTaskList(body, m, lang)), modelName)
    }

    private fun version(lang: String, text: String, model: String) =
        MeetingVersion(UUID.randomUUID().toString(), KIND, "", lang, text, System.currentTimeMillis(), model)

    /** Bezeichnung im Export: Titel in der Sprache der Gäste und ihr Sprachname („Özet · Türkçe“). */
    fun heading(lang: String): String = WORDS[lang]?.let { "${it.title} · ${it.native}" } ?: lang
}
