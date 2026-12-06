package de.protokollki

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.protokollki.audio.Recorder
import de.protokollki.audio.importAudio
import de.protokollki.data.AppSettings
import de.protokollki.data.Branche
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.engine.AskEngine
import de.protokollki.engine.FachNachpruefung
import de.protokollki.engine.LiveTranscriber
import de.protokollki.engine.ModelCatalog
import de.protokollki.engine.ModelManager
import de.protokollki.engine.ModelSet
import de.protokollki.export.ExportFormat
import de.protokollki.export.Exporter
import de.protokollki.service.PowerStatus
import de.protokollki.service.ProcessingService
import de.protokollki.testutil.Documents
import de.protokollki.testutil.TestEnv
import de.protokollki.testutil.TestEnv.context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Kompletter Ablauf auf einem ECHTEN Handy (Firebase Test Lab, .github/workflows/real-devices.yml):
 *
 *  1. Modelle so laden, wie die App es tut (Internet nur hier), Standard: das Paket, das die App
 *     für dieses Handy empfiehlt; mit `-e modelSet premium` ein bestimmtes Paket.
 *  2. meeting.wav (69 s, 3 Personen) bis zum fertigen Protokoll verarbeiten, PDF und Word exportieren.
 *  3. Lange Besprechung (lang.wav, 4,7 min) – prüft den Speicher beim Schreiben des Protokolls.
 *  4. Aufnahme mit Live-Mitschrift und Live-Sprechern (Datei in Echtzeit statt Mikrofon) bis zum fertigen
 *     Protokoll, mit Akku-/Energie- und Zeitmessung (`-e live dauer20`: 20-min-Aufnahme).
 *  5. Live-Erkenner CPU (2 und 1 Rechenkern) gegen NNAPI (NPU/GPU über Android): Zeit, CPU-Zeit, Akku, gleicher Text.
 *
 * Jede wichtige Messung wird als Zeile „PKREPORT schlüssel=wert“ ins Systemprotokoll geschrieben;
 * der Workflow liest sie aus und baut daraus den Bericht. Die Tests laufen in Namensreihenfolge
 * im selben Prozess, die Modelle aus Schritt 1 bleiben also für 2 und 3 liegen.
 *
 * Auf dem Emulator wird diese Klasse nicht gestartet (instrumented.sh wählt Klassen explizit).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class RealDeviceTest {

    private fun report(key: String, value: Any?) = TestEnv.log("PKREPORT $key=$value")

    private fun arg(name: String): String? =
        InstrumentationRegistry.getArguments().getString(name)?.takeIf { it.isNotBlank() }

    /** Gewünschtes Paket: `-e modelSet <id>` oder die Empfehlung der App für dieses Handy. */
    private fun wantedSet(): ModelSet {
        val parts = arg("modelSet")?.split('+').orEmpty()
        // "premium+schnell": Schnellmodus (umgepackte Gewichte), "premium+gpu": Grafikchip – zum Messen erzwingen
        val fast = "schnell" in parts
        val gpu = "gpu" in parts
        context.getSharedPreferences("llm_guard", Context.MODE_PRIVATE).edit()
            .putBoolean("force_fast", fast).putBoolean("force_gpu", gpu).commit()
        report("schnell_erzwungen", fast)
        report("gpu_erzwungen", gpu)
        // "premium+lookup": Entwürfe aus dem Transkript (Prompt Lookup, sonst aus) – Messung auf echten Handys
        if ("lookup" in parts) {
            android.system.Os.setenv("PK_LOOKUP", "4:3", true)
            report("lookup_erzwungen", "4:3")
        }
        fach = "fach" in parts
        report("fach_erzwungen", fach)
        val id = parts.firstOrNull()
        if (id == null || id == "recommended") return ModelCatalog.recommended(context)
        return ModelCatalog.byId(id) ?: error("Unbekanntes Modellpaket „$id“")
    }

    /** "premium+fach": Zusatzpaket „Fachbegriffe genauer“ laden und mit Branche Soziales nutzen. */
    private var fach = false

    /** Setzt nach dem Zurücksetzen die Einstellungen für [fach] (echte RAM-Prüfung, kein Übergehen). */
    private fun applyFach() {
        if (!fach) return
        AppSettings.update { it.copy(fachGenauer = true, branche = Branche.SOZIAL) }
        report("fach_geeignet", ModelManager.fachGeeignet())
    }

    /** Ergebnis der Fach-Nachprüfung nach einer Verarbeitung (nur mit [fach]). */
    private fun reportFach(label: String) {
        if (!fach) return
        report("$label.fach", FachNachpruefung.last?.bericht() ?: "nicht gelaufen")
        FachNachpruefung.last = null
    }

    private fun ramInfo(): ActivityManager.MemoryInfo {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    }

    private fun mb(bytes: Long) = bytes / 1024 / 1024

    /**
     * Misst während [block] alle 2 s den Speicher der App (PSS, nativer Heap) und den freien
     * RAM des Handys. So sieht man, wie knapp es beim Laden des Sprachmodells wird.
     */
    private fun <T> measured(label: String, block: () -> T): T {
        val running = AtomicBoolean(true)
        val maxPss = AtomicLong(0)
        val maxNative = AtomicLong(0)
        val minAvail = AtomicLong(Long.MAX_VALUE)
        val lowMemorySeen = AtomicBoolean(false)
        // Akku und Wärme: Stand vorher/nachher, höchste Akkutemperatur, höchster Thermal-Status
        val before = PowerStatus.battery(context)
        val capacityBefore = batteryCapacity()
        val maxTempTenths = AtomicLong(Long.MIN_VALUE)
        val maxThermal = AtomicLong(-1)
        val pluggedSeen = AtomicBoolean(before?.plugged == true)
        // Energie: Ladungszähler (µAh), Energiezähler (nWh, selten unterstützt), mittlerer Strom (µA)
        val chargeBefore = batteryInt(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val energyBefore = batteryLong(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
        val cpuBefore = android.os.Process.getElapsedCpuTime()
        val currentSum = AtomicLong(0)
        val currentN = AtomicLong(0)
        val sampler = Thread {
            while (running.get()) {
                runCatching {
                    PowerStatus.battery(context)?.let { b ->
                        b.temperatureC?.let { t -> maxTempTenths.accumulateAndGet((t * 10).toLong()) { a, c -> maxOf(a, c) } }
                        if (b.plugged) pluggedSeen.set(true)
                    }
                    thermalStatus()?.let { t -> maxThermal.accumulateAndGet(t.toLong()) { a, c -> maxOf(a, c) } }
                    batteryInt(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.let { c ->
                        currentSum.addAndGet(kotlin.math.abs(c.toLong())); currentN.incrementAndGet()
                    }
                }
                runCatching {
                    val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
                    maxPss.accumulateAndGet(mi.totalPss * 1024L) { a, b -> maxOf(a, b) }
                    maxNative.accumulateAndGet(Debug.getNativeHeapAllocatedSize()) { a, b -> maxOf(a, b) }
                    val r = ramInfo()
                    minAvail.accumulateAndGet(r.availMem) { a, b -> minOf(a, b) }
                    if (r.lowMemory) lowMemorySeen.set(true)
                }
                Thread.sleep(2_000)
            }
        }.apply { isDaemon = true; start() }
        val t0 = SystemClock.elapsedRealtime()
        try {
            return block()
        } finally {
            running.set(false)
            sampler.join(5_000)
            report("$label.sekunden", (SystemClock.elapsedRealtime() - t0) / 1000)
            report("$label.max_app_speicher_mb", mb(maxPss.get()))
            report("$label.max_nativ_mb", mb(maxNative.get()))
            report("$label.min_frei_ram_mb", if (minAvail.get() == Long.MAX_VALUE) "?" else mb(minAvail.get()))
            report("$label.speicher_knapp", lowMemorySeen.get())
            val after = PowerStatus.battery(context)
            report("$label.akku_vorher", capacityBefore ?: before?.percent ?: "?")
            report("$label.akku_nachher", batteryCapacity() ?: after?.percent ?: "?")
            report("$label.akku_temp_max", if (maxTempTenths.get() == Long.MIN_VALUE) "?" else "%.1f".format(java.util.Locale.ROOT, maxTempTenths.get() / 10.0))
            report("$label.thermal_max", if (maxThermal.get() < 0) "?" else thermalName(maxThermal.get().toInt()))
            report("$label.laedt", pluggedSeen.get())
            val hours = (SystemClock.elapsedRealtime() - t0) / 3_600_000.0
            report("$label.prozess_cpu_s", (android.os.Process.getElapsedCpuTime() - cpuBefore) / 1000)
            val chargeAfter = batteryInt(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            if (chargeBefore != null && chargeAfter != null) {
                val mah = (chargeBefore - chargeAfter) / 1000.0
                report("$label.akku_verbrauch_mah", "%.1f".format(java.util.Locale.ROOT, mah))
                if (hours > 0) report("$label.akku_mah_pro_stunde", "%.0f".format(java.util.Locale.ROOT, mah / hours))
            } else report("$label.akku_verbrauch_mah", "?")
            val energyAfter = batteryLong(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
            report("$label.akku_energie_mwh", if (energyBefore != null && energyAfter != null)
                "%.1f".format(java.util.Locale.ROOT, (energyBefore - energyAfter) / 1e6) else "?")
            report("$label.strom_mittel_ma", if (currentN.get() > 0)
                "%.0f".format(java.util.Locale.ROOT, currentSum.get() / currentN.get() / 1000.0) else "?")
        }
    }

    /** BatteryManager-Wert (Int) oder null, wenn das Gerät ihn nicht liefert. */
    private fun batteryInt(prop: Int): Int? = runCatching {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        bm.getIntProperty(prop).takeIf { it != Int.MIN_VALUE && it != 0 }
    }.getOrNull()

    private fun batteryLong(prop: Int): Long? = runCatching {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        bm.getLongProperty(prop).takeIf { it != Long.MIN_VALUE && it != 0L }
    }.getOrNull()

    /** Akkustand in Prozent laut BatteryManager (genauer als der Broadcast), null wenn unbekannt. */
    private fun batteryCapacity(): Int? = runCatching {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
    }.getOrNull()

    /** PowerManager.getCurrentThermalStatus (ab Android 10), sonst null. */
    private fun thermalStatus(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.currentThermalStatus
    }

    private fun thermalName(s: Int): String = when (s) {
        0 -> "0 (normal)"
        1 -> "1 (leicht)"
        2 -> "2 (mittel)"
        3 -> "3 (stark – Drosselung)"
        4 -> "4 (kritisch)"
        5 -> "5 (Notfall)"
        6 -> "6 (Abschaltung)"
        else -> s.toString()
    }

    private fun assetToCache(asset: String): File {
        val out = File(context.cacheDir, "realdevice-" + asset.substringAfterLast('/'))
        if (!out.exists() || out.length() < 1000) {
            TestEnv.testContext.assets.open(asset).use { input ->
                FileOutputStream(out).use { input.copyTo(it) }
            }
        }
        return out
    }

    private fun prepareForProcessing(): ModelSet {
        val set = wantedSet()
        if (!ModelManager.isInstalled(set)) fail("Modelle „${set.id}“ fehlen – ist Schritt 1 (Download) gescheitert?")
        TestEnv.awaitNoBusyMeeting()
        TestEnv.resetAppState()
        ModelManager.selectSet(set.id)
        applyFach()
        FachNachpruefung.last = null
        return set
    }

    /** Verarbeitet eine Audiodatei über den echten Weg der App (Import → Dienst → Protokoll). */
    private fun processFile(label: String, wav: File, timeoutMin: Long): Meeting {
        val imported = runBlocking { importAudio(context, Uri.fromFile(wav)) }
        assertEquals(MeetingStatus.RECORDED, imported.status)
        val run = measured(label) {
            TestEnv.withAppInForeground {
                ProcessingService.process(context, imported.id)
                TestEnv.awaitProcessing(imported.id, timeoutMs = timeoutMin * 60_000L)
            }
        }
        val m = run.meeting
        reportFach(label)
        report("$label.status", m.status)
        report("$label.fehler", m.error)
        report("$label.sprecher", m.speakers.size)
        report("$label.beitraege", m.segments.size)
        report("$label.aufgaben", m.tasks.size)
        report("$label.beschluesse", m.summary.decisions.size)
        TestEnv.log("[$label] Überblick: ${m.summary.overview}")
        m.tasks.forEach { TestEnv.log("[$label] Aufgabe: ${it.text} | ${it.owner} | ${it.due}") }
        assertNull("[$label] Fehler: ${m.error}", m.error)
        assertEquals("[$label] Protokoll nicht fertig", MeetingStatus.DONE, m.status)
        assertTrue("[$label] Phase Protokoll nie erreicht: ${run.seenStatuses}",
            MeetingStatus.SUMMARIZING in run.seenStatuses)
        assertTrue("[$label] kein Transkript", m.segments.isNotEmpty())
        assertTrue("[$label] keine Zusammenfassung", m.summary.overview.isNotBlank())
        return m
    }

    // ================================================================ 1. Modelle laden

    @Test
    fun step1_downloadModels() {
        val ram = ramInfo()
        val set = wantedSet()
        report("geraet", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        report("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        report("ram_gesamt_gb", "%.1f".format(ram.totalMem / 1024.0 / 1024 / 1024))
        report("ram_frei_mb", mb(ram.availMem))
        report("empfohlen", ModelCatalog.recommended(context).id)
        report("paket", set.id)
        report("speicher_frei_gb", "%.1f".format(ModelManager.freeBytes() / 1e9))

        ModelManager.selectSet(set.id)
        if (fach) downloadFach()
        if (ModelManager.isInstalled(set)) {
            report("download", "schon vorhanden")
            prewarm()
            return
        }
        measured("download") {
            runBlocking {
                // Wie der Download-Dienst der App; bei Netzaussetzern bis zu 3 Anläufe
                // (bereits fertige Dateien bleiben erhalten).
                repeat(3) { attempt ->
                    if (ModelManager.isInstalled(set)) return@runBlocking
                    TestEnv.log("Download-Anlauf ${attempt + 1}: ${"%.2f".format(ModelManager.missingBytes(set) / 1e9)} GB fehlen")
                    ModelManager.downloadAll()
                    ModelManager.state.value.error?.let { TestEnv.log("Download-Fehler: $it") }
                }
            }
        }
        val st = ModelManager.state.value
        assertTrue("Modelle „${set.id}“ nicht vollständig geladen: ${st.error}", ModelManager.isInstalled(set))
        report("download", "ok")
        prewarm()
    }

    /**
     * Wie der Download-Dienst nach dem Laden: Prompt-Anfang vorberechnen (LlmPrewarm) und abwarten. Echte Nutzer
     * starten die erste Besprechung nicht in derselben Minute; ohne Warten liefe die Vorberechnung in Schritt 2.
     */
    private fun prewarm() {
        val before = de.protokollki.engine.LlmPrewarm.finishedRuns
        report("vorberechnung_noetig", de.protokollki.engine.LlmPrewarm.needed(context))
        val t0 = SystemClock.elapsedRealtime()
        ProcessingService.prewarm(context)
        runCatching {
            TestEnv.waitUntil("Vorberechnung beendet", 10 * 60_000L, pollMs = 2_000,
                describe = { "läuft=${de.protokollki.engine.LlmPrewarm.running}" }) {
                de.protokollki.engine.LlmPrewarm.finishedRuns > before
            }
        }.onFailure { TestEnv.log("Vorberechnung nicht beendet: ${it.message}") }
        report("vorberechnung_s", (SystemClock.elapsedRealtime() - t0) / 1000)
        report("vorberechnung_fehlt_noch", de.protokollki.engine.LlmPrewarm.needed(context))
    }

    /** Lädt das Zusatzpaket „Fachbegriffe genauer“ (bis zu 3 Anläufe). */
    private fun downloadFach() {
        if (ModelManager.isFachInstalled()) { report("fach_download", "schon vorhanden"); return }
        val t0 = SystemClock.elapsedRealtime()
        runBlocking {
            repeat(3) {
                if (ModelManager.isFachInstalled()) return@runBlocking
                ModelManager.downloadFach()
                ModelManager.state.value.fachError?.let { e -> TestEnv.log("Fach-Download-Fehler: $e") }
            }
        }
        assertTrue("Fachbegriff-Paket nicht geladen: ${ModelManager.state.value.fachError}", ModelManager.isFachInstalled())
        report("fach_download", "ok in ${(SystemClock.elapsedRealtime() - t0) / 1000} s")
    }

    // ================================================================ 2. Kurze Besprechung

    @Test
    fun step2_meetingWav_toFinishedProtocol_andExport() {
        prepareForProcessing()
        val m = processFile("kurz", TestEnv.meetingWav(), timeoutMin = 15)
        importedTranscript["kurz"] = m.segments.joinToString(" ") { it.text }
        assertTrue("${m.speakers.size} Sprecher, erwartet 2–4", m.speakers.size in 2..4)
        assertTrue("keine Aufgaben erkannt", m.tasks.isNotEmpty())
        val pdf = Exporter.export(context, m, ExportFormat.PDF)
        Documents.assertValidPdf(pdf)
        Documents.readDocx(Exporter.export(context, m, ExportFormat.DOCX))
        report("kurz.export", "PDF ${pdf.length() / 1024} KB + Word ok")
        AskEngine.releaseNow()
    }

    // ================================================================ 3. Lange Besprechung

    @Test
    fun step3_longMeeting_toFinishedProtocol() {
        prepareForProcessing()
        val m = processFile("lang", assetToCache("scenarios/out/lang.wav"), timeoutMin = 25)
        importedTranscript["lang"] = m.segments.joinToString(" ") { it.text }
        assertTrue("keine Aufgaben in der langen Besprechung", m.tasks.isNotEmpty())
        AskEngine.releaseNow()
        TestEnv.resetAppState()
    }

    // ================================================================ 4. Aufnahme mit Live-Mitschrift

    /**
     * Wie eine echte Aufnahme mit Live-Mitschrift: Im Test Lab spricht niemand ins Mikrofon, deshalb
     * „nimmt“ die Testquelle des Recorders eine Datei in Echtzeit auf – mit Vordergrunddienst, Live-
     * Mitschrift, Akku-/Wärme-/Speicherprüfungen und automatischer Verarbeitung wie bei „Fertig“.
     * Standard: meeting.wav (69 s, vergleichbar mit Schritt 2); `-e live lang`: lang.wav (4,7 min, wie
     * Schritt 3); `-e live dauerN`: N Minuten (lang.wav wiederholt, Akku-Langtest); `-e live aus`: überspringen.
     * Live-Sprecher sind eingeschaltet (`-e livesprecher aus`: ohne). Gemessen: Zeit von „Fertig“ bis zum
     * Protokoll, übernommene Fenster, Akku (Prozent, Ladungszähler, Strom), Wärme, CPU-Zeit der Live-Mitschrift
     * je Audiominute, Übereinstimmung der Live-Sprecher mit dem Endergebnis, gleiches Transkript wie beim Import.
     */
    @Test
    fun step4_recordingWithLiveTranscript_toFinishedProtocol() {
        // "premium+livelang": Aufnahme mit lang.wav (über das Paketfeld des Workflows wählbar)
        val variant = arg("live") ?: if ("livelang" in arg("modelSet")?.split('+').orEmpty()) "lang" else "kurz"
        if (variant == "aus") { report("live", "übersprungen"); return }
        prepareForProcessing()
        val minutes = variant.removePrefix("dauer").toIntOrNull()?.takeIf { variant.startsWith("dauer") }
        val (key, wav) = when {
            minutes != null -> "dauer$minutes" to repeatedWav(assetToCache("scenarios/out/lang.wav"), minutes)
            variant == "lang" -> "lang" to assetToCache("scenarios/out/lang.wav")
            else -> "kurz" to TestEnv.meetingWav()
        }
        val label = "live_$key"
        val speakersOn = arg("livesprecher") != "aus"
        report("$label.geraet_geeignet", LiveTranscriber.deviceCapable(context))
        report("$label.live_sprecher", speakersOn)
        LiveTranscriber.lastStats = null
        LiveTranscriber.lastSpeakers = null
        de.protokollki.data.AppSettings.update { it.copy(autoProcess = true, liveTranscript = true, liveSpeakers = speakersOn) }
        Recorder.testSource = wav
        Recorder.testSpeed = 1f
        var maxWindows = 0
        val paused = linkedSetOf<String>()
        var stopAt = 0L
        try {
            val run = measured(label) {
                TestEnv.withAppInForeground {
                    val id = Recorder.start(context)
                    TestEnv.waitUntil("Aufnahme aus Datei beendet", ((minutes ?: 0) + 20) * 60_000L, pollMs = 2_000,
                        describe = { "${MeetingRepository.get(id)?.status} ${LiveTranscriber.state.value}" }) {
                        val st = LiveTranscriber.state.value
                        if (st.meetingId == id) maxWindows = maxOf(maxWindows, st.windows)
                        st.pausedReason?.let { paused += it }
                        MeetingRepository.get(id)?.status != MeetingStatus.RECORDING
                    }
                    stopAt = SystemClock.elapsedRealtime()
                    TestEnv.awaitProcessing(id, timeoutMs = 25 * 60_000L, from = MeetingStatus.RECORDED)
                }
            }
            val m = run.meeting
            val afterStop = (SystemClock.elapsedRealtime() - stopAt) / 1000
            reportFach(label)
            report("$label.status", m.status)
            report("$label.fehler", m.error)
            report("$label.sekunden_nach_fertig", afterStop)
            report("$label.live_fenster_bei_fertig", maxWindows)
            report("$label.pausiert", paused.joinToString().ifEmpty { "nie" })
            LiveTranscriber.lastReuse?.let { (reused, total) -> report("$label.wiederverwendet", "$reused von $total") }
            report("$label.vorlauf", "${de.protokollki.engine.LlmVorlauf.lastRuns} Läufe, " +
                "${de.protokollki.engine.LlmVorlauf.lastTokens} Tokens vorab eingelesen" +
                if (de.protokollki.engine.LlmVorlauf.deviceCapable(context)) "" else " (Gerät nicht geeignet)")
            LiveTranscriber.lastStats?.let { st ->
                val audioMin = (st.audioSec / 60f).coerceAtLeast(0.01f)
                report("$label.live_audio_min", "%.1f".format(java.util.Locale.ROOT, audioMin))
                report("$label.live_erkennung_s", "%.1f".format(java.util.Locale.ROOT, st.busySec))
                report("$label.live_prozess_cpu_s", "%.1f".format(java.util.Locale.ROOT, st.cpuSec))
                report("$label.live_cpu_s_pro_audiominute", "%.2f".format(java.util.Locale.ROOT, st.cpuSec / audioMin))
                report("$label.live_sprecher_s", "%.1f".format(java.util.Locale.ROOT, st.speakerSec))
                report("$label.live_sprecher_saetze", st.speakerSentences)
                report("$label.live_sprecher_anzahl", st.speakers)
            }
            LiveTranscriber.lastSpeakers?.let { sp ->
                val names = m.speakers.associate { it.id to it.name }
                val final = m.segments.map { Triple(it.start, it.end, names[it.speakerId] ?: "Person ${it.speakerId + 1}") }
                val a = sp.agreement(final)
                report("$label.live_sprecher_gleich_ende_pct", "%.1f".format(java.util.Locale.ROOT, 100 * a.exact))
                report("$label.live_sprecher_gleich_ende_zugeordnet_pct", "%.1f".format(java.util.Locale.ROOT, 100 * a.mapped))
                report("$label.live_sprecher_abdeckung_pct", "%.1f".format(java.util.Locale.ROOT, 100 * a.coverage))
            }
            val text = m.segments.joinToString(" ") { it.text }
            importedTranscript[key]?.let { report("$label.transkript_wie_import", it == text) }
            assertNull("[$label] Fehler: ${m.error}", m.error)
            assertEquals("[$label] Protokoll nicht fertig", MeetingStatus.DONE, m.status)
            assertTrue("[$label] kein Transkript", m.segments.isNotEmpty())
            if (LiveTranscriber.deviceCapable(context)) {
                assertTrue("[$label] Live-Mitschrift hat kein Fenster erkannt (pausiert: $paused)",
                    maxWindows > 0 || paused.isNotEmpty())
            }
        } finally {
            Recorder.testSource = null
            AskEngine.releaseNow()
            TestEnv.resetAppState()
        }
    }

    /** WAV aus [src] (16 kHz mono PCM16) so oft wiederholt, bis [minutes] Minuten erreicht sind. */
    private fun repeatedWav(src: File, minutes: Int): File {
        val out = File(context.cacheDir, "realdevice-dauer$minutes.wav")
        val target = minutes * 60L * 16000L
        if (out.exists() && out.length() >= 44 + target * 2) return out
        val samples = de.protokollki.audio.WavIO.readMono16k(src.absolutePath)
        val pcm = ShortArray(samples.size) { (samples[it] * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
        de.protokollki.audio.WavWriter(out).use { w ->
            var written = 0L
            while (written < target) {
                val n = minOf(pcm.size.toLong(), target - written).toInt()
                w.write(pcm, n)
                written += n
            }
        }
        return out
    }

    // ================================================================ 5. Live-Erkenner: CPU gegen NNAPI

    /**
     * Prüft, ob der Live-Erkenner über NNAPI (Android-Schnittstelle zu NPU/GPU/DSP, z. B. Snapdragon-NPU im S23)
     * schneller oder sparsamer wäre als auf der CPU – und ob er dabei denselben Text liefert. Gleiche Fenster wie
     * die Live-Mitschrift über meeting.wav, je Variante dreimal (der Akku-Ladungszähler braucht etwas Laufzeit).
     * Die App nutzt NNAPI erst, wenn diese Messung auf echten Handys gleichen Text und weniger Energie zeigt;
     * bis dahin bleibt sie bei der CPU. `-e npu aus`: überspringen.
     */
    @Test
    fun step5_liveRecognizer_cpuVsNnapi() {
        if (arg("npu") == "aus") { report("npu", "übersprungen"); return }
        val set = prepareForProcessing()
        if (set.whisperPrefix != "parakeet") { report("npu", "nur mit Parakeet (Paket ${set.id})"); return }
        val audio = de.protokollki.audio.GrowingWavAudio(TestEnv.meetingWav())
        try {
            val size = audio.refresh()
            val total = size / 16000f
            val windows = de.protokollki.engine.TokenAlign.windows(total) { a, b ->
                de.protokollki.engine.TokenAlign.quietestPoint(audio, a, b)
            }
            val gain = de.protokollki.engine.AudioLevel.rasterGain(de.protokollki.engine.AudioLevel.gain(audio))
            var cpuText: String? = null
            for ((name, threads, provider) in listOf(Triple("cpu2", 2, "cpu"), Triple("cpu1", 1, "cpu"), Triple("nnapi", 2, "nnapi"))) {
                val label = "npu_$name"
                val tl = SystemClock.elapsedRealtime()
                val rec = runCatching { de.protokollki.engine.Transcriber.parakeetRecognizer(threads, provider) }
                    .onFailure { report("$label.fehler", "${it.javaClass.simpleName}: ${it.message}") }.getOrNull() ?: continue
                report("$label.laden_s", "%.1f".format(java.util.Locale.ROOT, (SystemClock.elapsedRealtime() - tl) / 1000.0))
                try {
                    var text = ""
                    val rounds = 3
                    measured(label) {
                        repeat(rounds) {
                            text = windows.joinToString(" ") { (a, b) ->
                                val ia = (a * 16000).toInt()
                                val ib = (b * 16000).toInt().coerceAtMost(size)
                                de.protokollki.engine.Transcriber.recognizeWindow(rec, audio.floats(ia, ib), gain, a)
                                    .joinToString(" ") { it.text }
                            }
                        }
                    }
                    report("$label.audio_s", "%.0f".format(java.util.Locale.ROOT, total * rounds))
                    if (cpuText == null) cpuText = text
                    report("$label.text_wie_cpu", text == cpuText)
                    report("$label.woerter", text.split(' ').count { it.isNotBlank() })
                } finally {
                    rec.release()
                }
            }
        } finally {
            audio.close()
            TestEnv.resetAppState()
        }
    }

    companion object {
        /** Transkripte aus Schritt 2/3 (Import) zum Vergleich mit der Aufnahme in Schritt 4. */
        val importedTranscript = mutableMapOf<String, String>()
    }
}
