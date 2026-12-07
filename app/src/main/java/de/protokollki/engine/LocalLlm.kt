package de.protokollki.engine

import android.content.Context

/** Rückmeldung aus dem nativen Code. phase 0 = Text lesen, 1 = Antwort schreiben. */
fun interface LlmProgress {
    fun onProgress(phase: Int, done: Int, total: Int): Boolean
}

/**
 * Fortschritt mit Zwischenstand der Antwort: [text] bekommt alle paar Tokens den bisher geschriebenen Text
 * (llm_jni.cpp ruft [onText] auf, wenn der Rückruf diese Methode hat). Nur für die Anzeige während des
 * Schreibens; am Ergebnis ändert sich nichts. Fehler der Anzeige stören das Schreiben nie.
 */
class LlmTextProgress(private val inner: LlmProgress?, private val text: (String) -> Unit) : LlmProgress {
    override fun onProgress(phase: Int, done: Int, total: Int): Boolean = inner?.onProgress(phase, done, total) ?: true

    /** Bisher geschriebener Text (von llm_jni.cpp aufgerufen). */
    fun onText(partial: String) {
        runCatching { text(partial) }
    }
}

/** JNI-Brücke zu llama.cpp (siehe app/src/main/cpp/llm_jni.cpp). */
object LlamaNative {
    @Volatile private var initialized = false

    fun ensureInit(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            System.loadLibrary("protokollki_llm")
            init(context.applicationInfo.nativeLibraryDir, gpuWanted(context))
            initialized = true
        }
    }

    /** Nur für JVM-Tests auf dem PC (Qualitätstest in der CI). */
    fun initForTest(libPath: String) {
        if (initialized) return
        System.load(libPath)
        init("", false)
        initialized = true
    }

    /**
     * Grafikchip (OpenCL) nutzen? Vorerst nur im Gerätetest (Paket "…+gpu"), bis er auf echten Handys
     * gemessen ist. Nur Qualcomm-Chips (Adreno); auf anderen Handys gar nicht erst laden.
     */
    fun gpuWanted(context: Context): Boolean {
        val qualcomm = android.os.Build.VERSION.SDK_INT >= 31 &&
            android.os.Build.SOC_MANUFACTURER.equals("QTI", ignoreCase = true) ||
            android.os.Build.HARDWARE.lowercase().let { it.startsWith("qcom") || it.contains("kalama") || it.contains("pineapple") }
        return qualcomm && context.getSharedPreferences("llm_guard", Context.MODE_PRIVATE).getBoolean("force_gpu", false)
    }

    external fun init(nativeLibDir: String, gpu: Boolean)
    external fun load(modelPath: String, nCtx: Int, nThreads: Int, fast: Boolean): Long
    external fun contextSize(handle: Long): Int
    external fun countTokens(handle: Long, text: String): Int
    external fun cancel(handle: Long)
    external fun complete(
        handle: Long, system: String, user: String, maxTokens: Int,
        temperature: Float, grammar: String?, callback: LlmProgress?, cachePrefix: String?, draft: String?,
    ): String?
    /**
     * Vorlauf: Prompt nur einlesen und den Zustand in [draft] speichern (setzt einen vorhandenen Vorlauf fort).
     * Gerechnet wird in Blöcken zu [chunk] Tokens; [callback] false = nach dem laufenden Block aufhören.
     * Ergebnis: gespeicherte Tokens, -1 = Fehler.
     */
    external fun prefill(
        handle: Long, system: String, user: String, cachePrefix: String?, draft: String, chunk: Int, callback: LlmProgress?,
    ): Int
    /** Ordner für vorberechnete Anweisungsteile (null = aus). */
    external fun setCacheDir(handle: Long, dir: String?)
    /** Dateien der vorberechneten Stufen für diesen Prompt, eine je Zeile (für [LlmPrewarm]). */
    external fun prefixFiles(handle: Long, system: String, user: String, cachePrefix: String?): String
    external fun free(handle: Long)
}

class LlmException(message: String) : Exception(message)

/**
 * Lokales Sprachmodell. Immer mit [close] freigeben (belegt mehrere GB RAM).
 * [nCtx]: feste Kontextlänge statt nach freiem RAM (Vorberechnung braucht nur wenig). [guard] = false: nicht am
 * Absturzwächter teilnehmen (Vorberechnung im Hintergrund; wird sie beendet, soll das nächste Protokoll nicht
 * als „abgestürzt“ sparsamer arbeiten).
 */
class LocalLlm(
    context: Context,
    private val set: ModelSet,
    nCtx: Int? = null,
    private val guard: Boolean = true,
    /** Rechen-Threads (null = nach Gerät); der Vorlauf während der Aufnahme nimmt weniger. */
    nThreads: Int? = null,
) : AutoCloseable {
    private var handle: Long
    private val appContext: Context
    private val modelPath: String
    private val loadThreads: Int
    @Volatile private var fastNow: Boolean

    init {
        LlamaNative.ensureInit(context)
        val path = ModelManager.file(set.llm.target).absolutePath
        val ctx = nCtx ?: contextFor(context, set, java.io.File(path).length())
        android.util.Log.i("ProtokollKI", "Lade Sprachmodell ${set.id} mit Kontext $ctx")
        // Freigegebene Spracherkennung und Audio wirklich zurückgeben, bevor mehrere GB geladen werden
        System.gc()
        val crashed = crashedLastTime(context)
        val threads = nThreads ?: if (crashed) 4 else 0
        val fast = !crashed && fastAllowed(context, java.io.File(path))
        android.util.Log.i("ProtokollKI", "Schnellmodus: $fast")
        appContext = context.applicationContext
        if (guard) markRunning(appContext, true)
        val t0 = System.currentTimeMillis()
        val freeBefore = freeMb(context)
        var h = LlamaNative.load(path, ctx, threads, fast)
        var fastOk = fast && h != 0L
        if (h == 0L && fast) h = LlamaNative.load(path, ctx, threads, false)
        if (h == 0L && ctx > 4096) h = LlamaNative.load(path, 4096, threads, false)
        handle = h
        fastNow = fastOk
        modelPath = path
        loadThreads = threads
        Timing.report("laden", "Sprachmodell ${set.id}, Kontext ${if (h != 0L) LlamaNative.contextSize(h) else 0}, " +
            "schnell=$fast, ${(System.currentTimeMillis() - t0) / 1000.0} s, Modell ${java.io.File(path).length() / 1048576} MB, " +
            "frei vorher $freeBefore MB, nachher ${freeMb(context)} MB")
        if (handle != 0L) runCatching {
            // Vorberechnete Anweisungsteile (je ca. 40–70 MB): nur die acht zuletzt benutzten behalten
            // (llm_jni.cpp setzt beim Laden die Änderungszeit neu)
            val dir = prefixDir(context)
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_PREFIXES)?.forEach { it.delete() }
            LlamaNative.setCacheDir(h, dir.absolutePath)
        }
        if (!fastOk) fastNow = false
        if (handle == 0L) throw LlmException(de.protokollki.i18n.tr(
            "Das Sprachmodell konnte nicht geladen werden. Eventuell ist zu wenig Arbeitsspeicher frei. " +
                "Bitte andere Apps schließen oder in den Einstellungen ein kleineres Modellpaket wählen."))
    }

    val contextSize: Int get() = LlamaNative.contextSize(handle)

    companion object {
        /**
         * Kontextlänge passend zum freien Arbeitsspeicher. Android beendet Apps ohne Rückfrage, wenn
         * sie zu viel RAM belegen; auf 8-GB-Handys (S23+) war 16k Kontext mit 4B-Modell zu viel.
         * KV-Cache (8 Bit) bei Qwen3 4B/8B: ca. 75 KB je Token.
         */
        private const val PREFS = "llm_guard"

        /** So viele vorberechnete Prompt-Anfänge bleiben liegen (Vorberechnung legt zwei je Sprache an). */
        const val KEEP_PREFIXES = 8

        fun prefixDir(context: Context) = java.io.File(context.cacheDir, "llm-prefix").apply { mkdirs() }

        /** Wachhund: so lange ohne Fortschritt gilt der Schnellmodus als hängend (normal: unter 40 s je 512 Tokens). */
        private const val STALL_MS = 180_000L

        /**
         * Wächter gegen wiederholte Abstürze: wird vor dem Sprachmodell gesetzt und danach gelöscht.
         * Steht er beim nächsten Mal noch, wurde die App währenddessen beendet (meist Speicher), und
         * die App arbeitet dann sparsamer (4k Kontext, 4 Threads).
         */
        /** Freier Arbeitsspeicher laut System (für die Messung, ob der Schnellmodus passt). */
        fun freeMb(context: Context): Long {
            val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return -1
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            return mi.availMem / 1048576
        }

        fun markRunning(context: Context, running: Boolean) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (running) p.edit().putBoolean("running", true).commit()
            else p.edit().putBoolean("running", false).putInt("crashes", 0).apply()
        }

        /** true, wenn der letzte Lauf des Sprachmodells nicht sauber beendet wurde. */
        fun crashedLastTime(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("running", false)

        /**
         * Schnellmodus (umgepackte Gewichte, etwa doppelt so schnelles Einlesen) braucht eine zweite
         * Kopie der Gewichte im RAM. Nur wenn danach noch reichlich frei ist; stürzt die App trotzdem
         * ab, schaltet der Absturzwächter ihn beim nächsten Mal ab.
         */
        fun fastAllowed(context: Context, model: java.io.File): Boolean {
            // Nur für Gerätetests: Schnellmodus (umgepackte Gewichte) erzwingen, Paket "…+schnell"
            if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("force_fast", false)) return true
            // Umpacken nur für Q4_0: dafür sind die Int8-Matrixbefehle der Handys gemacht. S23+ (28.11.):
            // kurze Besprechung 186 statt 250 s, Einlesen doppelt so schnell, Schreiben 6,4 statt 5,7 T/s.
            // Q4_K_M umgepackt hing dagegen schon beim Einlesen (26./27.11.).
            if (!model.name.contains("q4_0", ignoreCase = true)) return false
            // Hing der Schnellmodus auf diesem Handy schon einmal (Wachhund in complete), bleibt er aus
            if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("fast_hung", false)) return false
            val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return false
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            if (mi.lowMemory) return false
            // Nur auf Handys ab 10 GB RAM: auf dem S23+ (8 GB, 6,9 GB nutzbar) hing oder starb die App
            // mit Schnellmodus in 3 von 4 langen Besprechungen (29./30.11.), ohne ihn lief sie stets durch.
            if (mi.totalMem < 10L * 1024 * 1024 * 1024) return false
            // Umgepackte Gewichte liegen fest im RAM (S23+: frei 3,9 → 2,1 GB, Minimum 0,9 GB bei langer Besprechung)
            return mi.availMem > model.length() + 1500L * 1024 * 1024
        }

        /** Kontext, den [contextFor] bei ausreichend freiem Speicher wählt (der Vorlauf baut den Prompt dafür). */
        fun plannedContext(set: ModelSet): Int =
            minOf(set.llmContext, if (set.llm.bytes > 2_000_000_000L) 8192 else set.llmContext, 12288)

        fun contextFor(context: Context, set: ModelSet, modelBytes: Long): Int {
            if (crashedLastTime(context)) return 4096
            val am = context.getSystemService(android.app.ActivityManager::class.java)
            val mi = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            // Gewichte sind eingeblendet (mmap) und zählen nicht fest: auf echten Handys (S23+, Pixel 8)
            // blieben mit 8k-Kontext stets über 2 GB frei. Grundlage ist daher der freie RAM abzüglich Puffer.
            val spare = mi.availMem - 800L * 1024 * 1024 - (if (modelBytes > 4_000_000_000L) modelBytes / 2 else 0L)
            val fit = when {
                spare > 1200L * 1024 * 1024 -> 12288
                spare > 600L * 1024 * 1024 -> 8192
                else -> 4096
            }
            // Große Modelle nie über 8k: reicht für etwa eine Stunde Besprechung je Abschnitt
            val cap = if (set.llm.bytes > 2_000_000_000L) 8192 else set.llmContext
            return minOf(set.llmContext, cap, fit)
        }
    }

    fun countTokens(text: String) = LlamaNative.countTokens(handle, text)

    /** Dateien der vorberechneten Stufen, die [complete] mit diesem Prompt anlegt bzw. lädt. */
    fun prefixFiles(system: String, user: String, cachePrefix: String): List<String> =
        LlamaNative.prefixFiles(handle, system, user, cachePrefix).lines().filter { it.isNotBlank() }

    fun cancel() = LlamaNative.cancel(handle)

    /**
     * Wachhund für den Schnellmodus: S23+ (30.11.) hing damit einmal fast vollständig (256 Tokens in
     * 1051 s statt 32 s). Kommt [STALL_MS] lang kein Fortschritt, wird abgebrochen, das Modell ohne
     * Schnellmodus neu geladen und die Anfrage wiederholt; der Schnellmodus bleibt auf dem Handy aus.
     */
    fun complete(
        system: String,
        user: String,
        maxTokens: Int = 1500,
        temperature: Float = 0.2f,
        grammar: String? = null,
        cachePrefix: String? = null,
        /** Vorlauf-Datei ([LlmVorlauf]), genutzt, soweit sie zum Prompt passt. */
        draft: String? = null,
        progress: LlmProgress? = null,
    ): String {
        if (!fastNow) return completeOnce(system, user, maxTokens, temperature, grammar, cachePrefix, progress, draft)
        val last = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val hung = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val wrapped = LlmTextProgress({ phase, d, total ->
            last.set(System.currentTimeMillis())
            progress?.onProgress(phase, d, total) ?: true
        }) { t -> (progress as? LlmTextProgress)?.onText(t) }
        val h = handle
        val dog = Thread({
            try {
                while (!done.get()) {
                    Thread.sleep(5_000)
                    if (!done.get() && System.currentTimeMillis() - last.get() > STALL_MS) {
                        hung.set(true)
                        LlamaNative.cancel(h)
                        break
                    }
                }
            } catch (_: InterruptedException) {
            }
        }, "pk-llm-wachhund").apply { isDaemon = true; start() }
        try {
            return completeOnce(system, user, maxTokens, temperature, grammar, cachePrefix, wrapped, draft)
        } catch (e: LlmException) {
            if (!hung.get()) throw e
        } finally {
            done.set(true)
            dog.interrupt()
        }
        // Schnellmodus hängt: abschalten, ohne ihn neu laden und dieselbe Anfrage wiederholen
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("fast_hung", true).apply()
        val ctx = LlamaNative.contextSize(handle)
        LlamaNative.free(handle)
        val t0 = System.currentTimeMillis()
        var nh = LlamaNative.load(modelPath, ctx, loadThreads, false)
        if (nh == 0L && ctx > 4096) nh = LlamaNative.load(modelPath, 4096, loadThreads, false)
        handle = nh
        fastNow = false
        Timing.report("schnell_haengt", "Schnellmodus nach ${STALL_MS / 1000} s ohne Fortschritt abgebrochen, " +
            "neu geladen ohne Schnellmodus in ${(System.currentTimeMillis() - t0) / 1000.0} s")
        if (nh == 0L) throw LlmException(de.protokollki.i18n.tr("Das Sprachmodell konnte nicht neu geladen werden. Bitte erneut versuchen."))
        runCatching {
            LlamaNative.setCacheDir(nh, prefixDir(appContext).absolutePath)
        }
        return completeOnce(system, user, maxTokens, temperature, grammar, cachePrefix, progress, draft)
    }

    private fun completeOnce(
        system: String,
        user: String,
        maxTokens: Int,
        temperature: Float,
        grammar: String?,
        cachePrefix: String?,
        progress: LlmProgress?,
        draft: String?,
    ): String {
        val prompt = if (set.noThink) "$user /no_think" else user
        val out = LlamaNative.complete(handle, system, prompt, maxTokens, temperature, grammar, progress, cachePrefix,
            draft?.takeIf { java.io.File(it).exists() })
            ?: throw LlmException("Abgebrochen")
        if (out.startsWith("\u0001")) {
            throw LlmException(
                if (out.contains("PROMPT_TOO_LONG")) de.protokollki.i18n.tr("Text zu lang für das Sprachmodell")
                else de.protokollki.i18n.tr("Fehler im Sprachmodell"))
        }
        return out.replace(Regex("(?s)<think>.*?</think>"), "").trim()
    }

    /**
     * Vorlauf ([LlmVorlauf]): Prompt einlesen, ohne zu antworten, und in [draft] ablegen. [progress] false =
     * nach dem laufenden Block aufhören (das Eingelesene bleibt gespeichert). Ergebnis: gespeicherte Tokens.
     */
    fun prefill(system: String, user: String, cachePrefix: String?, draft: String, chunk: Int = 64,
                progress: LlmProgress? = null): Int {
        val prompt = if (set.noThink) "$user /no_think" else user
        return LlamaNative.prefill(handle, system, prompt, cachePrefix, draft, chunk, progress)
    }

    override fun close() {
        LlamaNative.free(handle)
        if (guard) markRunning(appContext, false)
    }
}
