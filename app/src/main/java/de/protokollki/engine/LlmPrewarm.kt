package de.protokollki.engine

import android.content.Context
import android.os.Build
import android.os.PowerManager
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.data.ProtocolTemplate

/**
 * Vorberechnung des gleichbleibenden Prompt-Anfangs (Regeln, ca. 700 Tokens je Prompt), bevor das erste
 * Protokoll gebraucht wird: nach dem Modell-Download und beim App-Start, wenn er fehlt (neue App-Version mit
 * geänderten Regeln, Cache vom System geleert). Sonst liest das Handy diese Tokens beim ersten Protokoll nach
 * „Fertig“ ein (Pixel 8: ca. 50 s, 03.12.).
 *
 * Läuft als eigener Auftrag im [de.protokollki.service.ProcessingService] (Vordergrunddienst, nie gleichzeitig
 * mit einer Verarbeitung). Eine Aufnahme bricht sie ab ([cancel]).
 */
object LlmPrewarm {
    private const val PREFS = "llm_prewarm"

    /** Kontext für die Vorberechnung: nur der Prompt-Anfang (unter 1000 Tokens) plus Rand. */
    private const val CTX = 2048

    @Volatile private var current: LocalLlm? = null
    @Volatile private var cancelled = false

    /** Gerade aktiv (für Tests). */
    @Volatile var running = false
        private set

    /** Zahl der beendeten Aufträge, auch übersprungener (für Gerätetests). */
    @Volatile var finishedRuns = 0
        private set

    /** Ein vorzuberechnender Prompt: Systemtext, Nutzertext (Anfang + Platzhalter) und Cache-Stufen. */
    internal data class Job(val system: String, val user: String, val levels: String)

    /**
     * Was vorberechnet wird: der Protokoll-Prompt (bei Standard „Wortprotokoll“ der Aufgaben-Prompt), je mit
     * gemeinsamem Anfang aller Varianten und der häufigsten Variante (Vorlage „Allgemein“, ohne Tagesordnung,
     * ohne offene Aufgaben). Zwei Dateien je Sprache, Pixel 8 ca. 50 s.
     */
    internal fun jobs(english: Boolean, tasksOnly: Boolean, branche: String? = null): List<Job> {
        fun job(system: String, prompt: String, extras: String): Job {
            val fixed = ProtocolGenerator.fixedPart(prompt, extras)
            // Hinter dem Anfang folgen in echten Prompts Leerzeile und Kopfdaten
            return Job(system, "$fixed\n\nBesprechung: Vorberechnung", ProtocolGenerator.cacheLevels(fixed))
        }
        val de = ProtocolGenerator.extraRules(false, false, ProtocolTemplate.ALLGEMEIN)
        val out = mutableListOf(job(ProtocolGenerator.SYSTEM,
            if (tasksOnly) ProtocolGenerator.TASKS_PROMPT else ProtocolGenerator.SUMMARY_PROMPT, de))
        // Sprachnotiz des eingestellten Arbeitsfelds: Vorlagen- und Notiz-Regel als weitere Stufe
        if (branche != null) {
            val fixed = ProtocolGenerator.fixedPart(ProtocolGenerator.SUMMARY_PROMPT, de)
            val rules = listOfNotNull(ProtocolGenerator.customRule(NoteDoc.template(branche)), NoteDoc.RULE).joinToString("\n\n")
            out += Job(ProtocolGenerator.SYSTEM, "$fixed\n\n$rules\n\nNotiz: Vorberechnung",
                ProtocolGenerator.cacheLevels(ProtocolGenerator.noteCachePrefix(fixed, rules)))
        }
        if (english) {
            val en = EnglishProtocol.extraRules(false, false, ProtocolTemplate.ALLGEMEIN)
            out += job(EnglishProtocol.SYSTEM, if (tasksOnly) EnglishProtocol.TASKS_PROMPT else EnglishProtocol.SUMMARY_PROMPT, en)
        }
        return out
    }

    private fun currentJobs() = jobs(AppSettings.state.value.language == "en",
        AppSettings.state.value.defaultMode == de.protokollki.data.ProtocolMode.WORT, AppSettings.state.value.branche.name)

    /** Kennung von Modell und Prompts: ändert sich eins davon, wird neu vorberechnet. */
    internal fun signature(set: ModelSet, modelBytes: Long, jobs: List<Job>): String =
        "1|${set.llm.target}|$modelBytes|" + jobs.joinToString("|") { (it.system + it.levels).hashCode().toString(16) }

    /** Fehlen vorberechnete Anfänge für das gewählte Modellpaket? */
    fun needed(context: Context): Boolean {
        val set = ModelManager.state.value.set
        if (!ModelManager.isInstalled(set)) return false
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sig = signature(set, ModelManager.file(set.llm.target).length(), currentJobs())
        // Zweimal hintereinander nicht fertig geworden (z. B. vom System beendet): für diesen Stand nicht mehr versuchen
        if (p.getInt("abgebrochen", 0) >= 2 && p.getString("abbruch_sig", null) == sig) return false
        if (p.getString("sig", null) != sig) return true
        return p.getStringSet("files", emptySet()).orEmpty().any { !java.io.File(it).exists() }
    }

    /**
     * Jetzt sinnvoll? Nur wenn nichts anderes läuft (keine Aufnahme, keine Verarbeitung, keine KI-Antwort)
     * und Akku, Wärme und Speicher es erlauben.
     */
    fun allowed(context: Context): Boolean {
        if (LocalLlm.crashedLastTime(context)) return false
        if (MeetingRepository.meetings.value.any { it.isBusy || it.status == MeetingStatus.RECORDING }) return false
        if (AskEngine.state.value.answering) return false
        val b = runCatching { de.protokollki.service.PowerStatus.battery(context) }.getOrNull()
        if (b != null && !b.plugged && b.percent < 30) return false
        if (Build.VERSION.SDK_INT >= 29) {
            val t = runCatching { context.getSystemService(PowerManager::class.java)?.currentThermalStatus }.getOrNull()
            if (t != null && t >= PowerManager.THERMAL_STATUS_MODERATE) return false
        }
        val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return false
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return !mi.lowMemory
    }

    /** Startet die Vorberechnung im Verarbeitungsdienst, wenn sie fehlt und gerade erlaubt ist. */
    fun maybeStart(context: Context) {
        runCatching {
            if (needed(context) && allowed(context)) de.protokollki.service.ProcessingService.prewarm(context)
        }
    }

    /** Laufende Vorberechnung abbrechen (z. B. weil eine Aufnahme beginnt). */
    fun cancel() {
        cancelled = true
        current?.cancel()
    }

    /** Vom Verarbeitungsdienst aufgerufen (dessen Arbeits-Thread). */
    fun run(context: Context) {
        try {
            runInner(context)
        } finally {
            finishedRuns++
        }
    }

    private fun runInner(context: Context) {
        if (!needed(context) || !allowed(context)) return
        val app = context.applicationContext
        val set = ModelManager.state.value.set
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val jobs = currentJobs()
        val sig = signature(set, ModelManager.file(set.llm.target).length(), jobs)
        cancelled = false
        running = true
        // Merker: wird die App währenddessen beendet, zählt das als Abbruch
        val tries = if (p.getString("abbruch_sig", null) == sig) p.getInt("abgebrochen", 0) else 0
        p.edit().putInt("abgebrochen", tries + 1).putString("abbruch_sig", sig).commit()
        val t0 = System.currentTimeMillis()
        var done = false
        try {
            AskEngine.releaseNow()
            LocalLlm(app, set, nCtx = CTX, guard = false).use { llm ->
                current = llm
                val files = mutableSetOf<String>()
                for (j in jobs) {
                    if (cancelled) break
                    // Ein Antwort-Token genügt: entscheidend ist das Einlesen (dabei werden die Stufen gespeichert)
                    llm.complete(j.system, j.user, maxTokens = 1, temperature = 0f, cachePrefix = j.levels)
                    files += llm.prefixFiles(j.system, j.user, j.levels)
                }
                if (!cancelled) {
                    p.edit().putString("sig", sig).putStringSet("files", files).putInt("abgebrochen", 0).apply()
                    Timing.since("vorberechnet", t0, "${files.size} Prompt-Anfänge")
                    done = true
                }
            }
        } catch (e: Exception) {
            // Abbruch (Aufnahme) oder Fehler: kein Schaden, das Protokoll rechnet den Anfang dann selbst
            Timing.since("vorberechnet", t0, "nicht fertig: ${e.message}")
        } finally {
            // Gewollter Abbruch zählt nicht als Fehlschlag
            if (!done && cancelled) p.edit().putInt("abgebrochen", (p.getInt("abgebrochen", 1) - 1).coerceAtLeast(0)).apply()
            current = null
            running = false
        }
    }
}
