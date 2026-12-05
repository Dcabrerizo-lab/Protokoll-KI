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
 * Das Sprachmodell übersetzt Zeile für Zeile (Kennungen wie bei der Fassung „Übersetzung“); jede Zeile wird
 * geprüft (Zahlen und Daten vollständig, keine neuen Namen oder Zahlen, nicht auf Deutsch geblieben), Fehlendes
 * einmal nachgefragt. Verantwortliche und Fristen kommen unverändert aus dem Protokoll, so stehen alle Namen und
 * Daten der Aufgaben sicher in der Kurzfassung. Gleiche Regeln am PC (pc/pkpc/gaeste.py), wortgleich geprüft über
 * app/src/test/resources/gaeste_paritaet.json.
 */
object GuestSummary {
    const val KIND = "gaeste"

    /**
     * Sprachen, die das Sprachmodell (Standard/Premium) zuverlässig schreibt. Gemessen mit drei deutschen
     * Protokollen (.github/workflows/gaeste-mess.yml): en, fr, es, pt sinngetreu; it, nl, pl, tr mit Sinnfehlern.
     */
    val RELIABLE = listOf("en", "fr", "es", "pt")
    /** Angeboten, aber als „ungenauer“ gekennzeichnet (vor der Weitergabe prüfen lassen). */
    val LESS_ACCURATE = listOf("it", "nl", "pl", "tr", "ru", "uk", "cs", "ro", "ar", "id", "vi", "zh")

    fun offered(code: String): Boolean = code in RELIABLE || code in LESS_ACCURATE
    fun accurate(code: String, compact: Boolean = false): Boolean = !compact && code in RELIABLE

    /** Feste Wörter je Sprache: Titel, Kernpunkte, Beschlüsse, Aufgaben, verantwortlich, Frist, offen, Sprachname, Hinweis. */
    data class Words(val title: String, val keyPoints: String, val decisions: String, val tasks: String,
                     val owner: String, val due: String, val open: String, val native: String, val notice: String)

    /** Hinweis unter dem Titel jeder Kurzfassung, zusätzlich zur Zielsprache (siehe [Words.notice]). */
    const val NOTICE_DE = "Maschinell übersetzt – vor Weitergabe bitte prüfen."

    /** Modellpaket „kompakt“: Kurzfassung nur auf Knopfdruck, alle Sprachen „ungenauer“ (Messung: Sinn oft falsch). */
    const val COMPACT_SET = "kompakt"

    /** Mit dem Sprachmodell des Pakets „kompakt“ erstellt (Dateiname wie in beiden Modellkatalogen)? */
    fun compactModel(modelName: String): Boolean = modelName.lowercase().contains("qwen2.5-1.5b")

    /** Nach der Verarbeitung automatisch erstellen (Einstellung an und nicht das kompakte Paket)? */
    fun autoAllowed(setId: String): Boolean = setId != COMPACT_SET

    val WORDS: Map<String, Words> = mapOf(
        "en" to Words("Summary", "Key points", "Decisions", "Tasks", "responsible", "due", "open", "English", "Machine-translated – please check before passing it on."),
        "fr" to Words("Résumé", "Points clés", "Décisions", "Tâches", "responsable", "échéance", "ouvert", "Français", "Traduction automatique – à vérifier avant toute diffusion."),
        "es" to Words("Resumen", "Puntos clave", "Decisiones", "Tareas", "responsable", "plazo", "abierto", "Español", "Traducción automática – revísela antes de compartirla."),
        "it" to Words("Sintesi", "Punti chiave", "Decisioni", "Compiti", "responsabile", "scadenza", "aperto", "Italiano", "Traduzione automatica – verificare prima di inoltrarla."),
        "nl" to Words("Samenvatting", "Kernpunten", "Besluiten", "Taken", "verantwoordelijk", "termijn", "open", "Nederlands", "Machinaal vertaald – controleer dit vóór het doorsturen."),
        "pt" to Words("Resumo", "Pontos principais", "Decisões", "Tarefas", "responsável", "prazo", "em aberto", "Português", "Tradução automática – verifique antes de partilhar."),
        "pl" to Words("Podsumowanie", "Najważniejsze punkty", "Decyzje", "Zadania", "odpowiedzialny", "termin", "otwarte", "Polski", "Tłumaczenie maszynowe – sprawdź przed przekazaniem."),
        "tr" to Words("Özet", "Ana noktalar", "Kararlar", "Görevler", "sorumlu", "son tarih", "açık", "Türkçe", "Makine çevirisidir – paylaşmadan önce lütfen kontrol edin."),
        "ru" to Words("Краткое изложение", "Основные пункты", "Решения", "Задачи", "ответственный", "срок", "открыто", "Русский", "Машинный перевод – проверьте перед передачей."),
        "uk" to Words("Короткий виклад", "Основні пункти", "Рішення", "Завдання", "відповідальний", "строк", "відкрито", "Українська", "Машинний переклад – перевірте перед передаванням."),
        "cs" to Words("Shrnutí", "Hlavní body", "Rozhodnutí", "Úkoly", "odpovídá", "termín", "otevřeno", "Čeština", "Strojový překlad – před předáním zkontrolujte."),
        "ro" to Words("Rezumat", "Puncte principale", "Decizii", "Sarcini", "responsabil", "termen", "deschis", "Română", "Traducere automată – verificați înainte de transmitere."),
        "ar" to Words("ملخص", "النقاط الرئيسية", "القرارات", "المهام", "المسؤول", "الموعد النهائي", "مفتوح", "العربية", "ترجمة آلية – يرجى المراجعة قبل المشاركة."),
        "id" to Words("Ringkasan", "Poin utama", "Keputusan", "Tugas", "penanggung jawab", "tenggat", "terbuka", "Bahasa Indonesia", "Terjemahan mesin – periksa sebelum dibagikan."),
        "vi" to Words("Tóm tắt", "Điểm chính", "Quyết định", "Nhiệm vụ", "người phụ trách", "hạn", "chưa xác định", "Tiếng Việt", "Bản dịch máy – vui lòng kiểm tra trước khi chia sẻ."),
        "zh" to Words("摘要", "要点", "决定", "任务", "负责人", "期限", "待定", "中文", "机器翻译 – 转发前请核对。"),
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

    const val MAX_KEY_POINTS = 5
    const val MAX_DECISIONS = 5
    private val SENTENCE = Regex("(?<=[.!?])\\s+")

    /**
     * Deutsche Zeilen zum Übersetzen, aus dem fertigen Protokoll: K = Kernpunkte (Überblick, dann Themenpunkte),
     * B = Beschlüsse, A = Aufgaben. Verantwortliche und Fristen werden nicht übersetzt.
     */
    fun lines(m: Meeting): List<Pair<String, String>> {
        val s = m.summary
        val key = mutableListOf<String>()
        for (x in s.overview.trim().split(SENTENCE).map { it.trim() }.take(2) + s.topics.flatMap { t -> t.points.map { it.trim() } }) {
            if (x.isNotEmpty() && x !in key && key.size < MAX_KEY_POINTS) key += x
        }
        val out = key.mapIndexed { i, x -> "K${i + 1}" to x }.toMutableList()
        s.decisions.filter { it.isNotBlank() }.take(MAX_DECISIONS).forEachIndexed { i, d -> out += "B${i + 1}" to d.trim() }
        m.tasks.forEachIndexed { i, t -> out += "A${i + 1}" to t.text.trim() }
        return out
    }

    /**
     * (System, Nutzer): zeilenweise Übersetzung mit Kennungen (wie die Fassung „Übersetzung“); kleine Modelle
     * halten so Sprache, Aufbau und Namen besser ein als beim freien Schreiben.
     */
    fun prompt(m: Meeting, lang: String): Pair<String, String> = Versions.translatePrompt(lines(m), "de", lang)

    private val LETTERS = Regex("\\p{L}+")
    private val NUMBER = Regex("[0-9]+")
    private val DATE = Regex("[0-9]{1,2}\\.[0-9]{1,2}\\.[0-9]{4}")
    /** Typisch deutsche Wörter, die es in den Zielsprachen nicht gibt (nicht „die“, „den“, „des“, „bis“: nl, fr, id). */
    private val GERMAN = setOf("und", "der", "das", "ist", "sind", "wird", "werden", "wurde", "wurden", "nicht", "fehlen", "fehlt",
        "für", "mit", "auf", "dem", "eine", "einen", "einer", "sich", "auch", "zum", "zur", "vom", "beim", "über", "soll",
        "sollen", "muss", "bitte", "noch", "aus")
    /** Anredewörter und unbestimmte Angaben, die kein Name sind. */
    private val NOT_NAME = setOf("frau", "herr", "herrn", "pani", "pan", "pana", "bey", "hanım", "hanim", "mr", "mrs", "ms",
        "dr", "prof", "offen", "person", "alle", "team", "gemeinsam", "all", "everyone", "sprecher", "sprecherin", "unklar",
        "unbekannt", "niemand")

    fun germanWords(text: String): Int = LETTERS.findAll(text.lowercase()).count { it.value in GERMAN }

    /**
     * Übersetzte Zeile übernehmen? Keine neuen Namen oder Zahlen, alle Zahlen und Daten der Vorlage dabei, nicht auf
     * Deutsch geblieben (zwei typisch deutsche Wörter) und nicht unverändert abgeschrieben.
     */
    fun accept(src: String, dst: String): Boolean {
        val d = dst.trim()
        if (d.isEmpty() || !Versions.checkTranslatedLine(src, d)) return false
        if (NUMBER.findAll(src).any { n -> !Regex("(?<![0-9])${n.value}(?![0-9])").containsMatchIn(d) }) return false
        if (germanWords(d) >= 2) return false
        return !(d.lowercase() == src.trim().lowercase() && LETTERS.findAll(src).count() >= 2)
    }

    /** Antwort des Modells → geprüfte Zeilen je Kennung (Hervorhebungen wie „**A1:** …“ entfernt). */
    fun take(raw: String, todo: List<Pair<String, String>>): Map<String, String> {
        val src = todo.toMap()
        val out = linkedMapOf<String, String>()
        for ((k, v) in Versions.parseTranslation(raw, todo.map { it.first })) {
            val x = v.trim().trim('*', '_').trim()
            if (accept(src.getValue(k), x)) out[k] = x
        }
        return out
    }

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

    /**
     * Kurzfassung aus den übernommenen Zeilen: Kernpunkte und Beschlüsse nur übersetzt (Deutsch fällt weg),
     * Aufgaben vollständig mit Verantwortlichen und Fristen wie im Protokoll (Text notfalls auf Deutsch).
     */
    fun body(m: Meeting, lang: String, tr: Map<String, String>): String {
        val w = WORDS.getValue(lang)
        val keys = lines(m).map { it.first }
        val parts = mutableListOf<String>()
        val kp = keys.filter { it.startsWith("K") }.mapNotNull { tr[it] }
        if (kp.isNotEmpty()) parts += "## ${w.keyPoints}\n" + kp.joinToString("\n") { "- $it" }
        val dec = keys.filter { it.startsWith("B") }.mapNotNull { tr[it] }
        if (dec.isNotEmpty()) parts += "## ${w.decisions}\n" + dec.joinToString("\n") { "- $it" }
        if (m.tasks.isNotEmpty()) {
            fun v(s: String) = if (s.trim().isEmpty() || s.trim().lowercase() == "offen") w.open else s.trim()
            parts += "## ${w.tasks}\n" + m.tasks.withIndex().joinToString("\n") { (i, t) ->
                "- ${tr["A${i + 1}"] ?: t.text.trim()} – ${w.owner}: ${v(t.owner)}, ${w.due}: ${v(t.due)}"
            }
        }
        return parts.joinToString("\n\n")
    }

    /**
     * Fertiger Text: Titelzeile „# Özet: Titel“ (wie übersetzte Fassungen), Hinweis „Maschinell übersetzt“ in der
     * Sprache der Gäste und auf Deutsch (steht so auch in jedem Export), dann der Inhalt.
     */
    fun compose(m: Meeting, lang: String, body: String): String {
        val w = WORDS.getValue(lang)
        return "# ${w.title}: ${m.title.trim().ifEmpty { "Besprechung" }}\n\n⚠ ${w.notice}\n⚠ $NOTICE_DE\n\n" + body.trim()
    }

    /**
     * Kurzfassung erzeugen; null, wenn die Sprache nicht angeboten wird oder weder Kernpunkte noch Aufgaben
     * entstehen. Zeilen, die die Prüfung nicht bestehen, werden einmal nachgefragt.
     */
    @Suppress("UNUSED_PARAMETER")
    fun generate(m: Meeting, lang: String, model: TextModel, modelName: String = "", date: String = "",
                 progress: LlmProgress? = null): MeetingVersion? {
        if (!offered(lang)) return null
        val src = lines(m)
        val tr = linkedMapOf<String, String>()
        for (temp in listOf(0.1f, 0.0f)) {
            val todo = src.filter { it.first !in tr }
            if (todo.isEmpty()) break
            val (system, user) = Versions.translatePrompt(todo, "de", lang)
            val chars = todo.sumOf { it.second.length }
            val raw = model.complete(system, user, minOf(maxOf(256, model.contextSize / 2), chars / 2 + 300), temp, null, progress)
            tr.putAll(take(raw, todo))
        }
        if (m.tasks.isEmpty() && tr.keys.none { it.startsWith("K") }) return null
        return version(lang, compose(m, lang, body(m, lang, tr)), modelName)
    }

    private fun version(lang: String, text: String, model: String) =
        MeetingVersion(UUID.randomUUID().toString(), KIND, "", lang, text, System.currentTimeMillis(), model)

    /** Bezeichnung im Export: Titel in der Sprache der Gäste und ihr Sprachname („Özet · Türkçe“). */
    fun heading(lang: String): String = WORDS[lang]?.let { "${it.title} · ${it.native}" } ?: lang
}
