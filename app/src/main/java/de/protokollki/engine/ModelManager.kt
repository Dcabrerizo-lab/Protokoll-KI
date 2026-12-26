package de.protokollki.engine

import android.content.Context
import android.os.StatFs
import de.protokollki.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class ModelState(
    val set: ModelSet,
    val recommended: ModelSet,
    val installed: Boolean,
    val downloading: Boolean = false,
    val progress: Float = 0f,           // 0..1 über alle Dateien
    val status: String = "",
    val error: String? = null,
    val ramGb: Double = 0.0,
    /** Zusatzpaket „Fachbegriffe genauer“ ([ModelCatalog.fach]). */
    val fachInstalled: Boolean = false,
    val fachDownloading: Boolean = false,
    val fachProgress: Float = 0f,
    val fachError: String? = null,
)

/**
 * Lädt die KI-Modelle EINMALIG herunter (der einzige Moment, in dem die App das
 * Internet nutzt). Danach laufen Transkription und Protokoll komplett offline.
 */
object ModelManager {
    private lateinit var dir: File
    private const val MIN_FREE_DURING_DOWNLOAD = 30L * 1024 * 1024
    private lateinit var _state: MutableStateFlow<ModelState>
    val state: StateFlow<ModelState> get() = _state.asStateFlow()

    fun init(context: Context) {
        if (::dir.isInitialized) return
        dir = File(context.filesDir, "models").apply { mkdirs() }
        val rec = ModelCatalog.recommended(context)
        val set = ModelCatalog.byId(AppSettings.state.value.modelSetId) ?: rec
        _state = MutableStateFlow(
            ModelState(set, rec, isInstalled(set), ramGb = ModelCatalog.totalRamGb(context),
                fachInstalled = isComplete(ModelCatalog.fach))
        )
    }

    val modelsDir: File get() = dir

    fun file(name: String) = File(dir, name)

    private fun filesOf(set: ModelSet) = ModelCatalog.common + set.whisper + set.llm

    private fun isComplete(f: ModelFile): Boolean =
        if (f.extract.isEmpty()) File(dir, f.target).let { it.exists() && it.length() > 0 }
        else f.extract.values.all { File(dir, it).exists() }

    fun isInstalled(set: ModelSet) = filesOf(set).filterNot { it.optional }.all(::isComplete)

    /** Nur die Spracherkennung des Pakets liegt vollständig vor (für die Live-Mitschrift). */
    fun isAsrInstalled(set: ModelSet) = ::dir.isInitialized && isComplete(set.whisper)

    /** Größe der Spracherkennungs-Dateien auf der Platte (Bytes). */
    fun asrBytes(set: ModelSet): Long =
        if (set.whisper.extract.isEmpty()) File(dir, set.whisper.target).length()
        else set.whisper.extract.values.sumOf { File(dir, it).length() }

    fun selectSet(id: String?) {
        AppSettings.update { it.copy(modelSetId = id) }
        val set = ModelCatalog.byId(id) ?: _state.value.recommended
        _state.value = _state.value.copy(set = set, installed = isInstalled(set), error = null)
    }

    fun freeBytes(): Long = StatFs(dir.absolutePath).availableBytes

    fun missingBytes(set: ModelSet = _state.value.set): Long =
        filesOf(set).filterNot(::isComplete).sumOf { it.bytes }

    /**
     * Löscht Modelle, die zu keinem gewählten Paket gehören (Speicher freigeben). Das Zusatzpaket
     * „Fachbegriffe genauer“ bleibt, solange es in den Einstellungen eingeschaltet ist.
     */
    fun deleteUnused() {
        // Sprachpaket (Türkisch, Arabisch) = dieselben Dateien wie „Fachbegriffe genauer“
        val st = AppSettings.state.value
        val files = filesOf(_state.value.set) + if (st.fachGenauer || Lang.needsPack(st.language) || st.language == Lang.AUTO)
            listOf(ModelCatalog.fach) else emptyList()
        val keep = files.flatMap {
            if (it.extract.isEmpty()) listOf(it.target) else it.extract.values.toList()
        }.toSet()
        dir.listFiles().orEmpty().filter { it.name !in keep }.forEach { it.deleteRecursively() }
        _state.value = _state.value.copy(installed = isInstalled(_state.value.set), fachInstalled = isComplete(ModelCatalog.fach))
    }

    /** Zusatzpaket „Fachbegriffe genauer“ vollständig vorhanden. */
    fun isFachInstalled(): Boolean = ::dir.isInitialized && isComplete(ModelCatalog.fach)

    /** Nur für Tests: Arbeitsspeicher-Voraussetzung des Zusatzpakets übergehen. */
    @Volatile var ignoreFachRamForTests = false

    /** Gerät hat genug Arbeitsspeicher für das Zusatzpaket (ab 8-GB-Handys). */
    fun fachGeeignet(): Boolean = ignoreFachRamForTests || _state.value.ramGb >= ModelCatalog.FACH_MIN_RAM_GB

    /**
     * Akustische Nachprüfung der Fachbegriffe verwenden? Zusatzpaket geladen und eingeschaltet, Branche
     * gewählt (nicht „Allgemein“), Sprache Deutsch, Parakeet-Erkennung (Wort-Zeitstempel), genug Arbeitsspeicher.
     */
    fun fachAktiv(set: ModelSet = _state.value.set): Boolean {
        val st = AppSettings.state.value
        return st.fachGenauer && st.branche != de.protokollki.data.Branche.ALLGEMEIN && st.language == "de" &&
            set.whisperPrefix == "parakeet" && fachGeeignet() && isFachInstalled()
    }

    /** Zusatzpaket „Fachbegriffe genauer“ laden (vom [DownloadService]); gleicher Weg wie [downloadAll]. */
    suspend fun downloadFach() = withContext(Dispatchers.IO) {
        val f = ModelCatalog.fach
        if (isComplete(f)) {
            _state.value = _state.value.copy(fachInstalled = true)
            return@withContext
        }
        _state.value = _state.value.copy(fachDownloading = true, fachError = null, fachProgress = 0f)
        try {
            if (freeBytes() < f.bytes * 1.3) {
                throw DownloadPolicy.UserMessageException(de.protokollki.i18n.trf("Zu wenig Speicher frei. Benötigt werden etwa {0} GB.", "%.1f".format(f.bytes * 1.3 / 1e9)))
            }
            fun report(fraction: Float, text: String) {
                _state.value = _state.value.copy(fachProgress = fraction.coerceIn(0f, 1f), status = text)
            }
            if (!downloadDirect(f) { frac, _ -> report(frac, de.protokollki.i18n.tr("Lade Fachbegriff-Paket …")) }) {
                val tmp = File(dir, f.target + ".part")
                download(f.url, tmp) { got, size -> report(0.7f * got / (if (size > 0) size else f.bytes), de.protokollki.i18n.tr("Lade Fachbegriff-Paket …")) }
                extractTarBz2(tmp, f.extract) { frac -> report(0.7f + 0.3f * frac, de.protokollki.i18n.trf("Entpacke Fachbegriff-Paket … {0} %", (frac * 100).toInt())) }
                tmp.delete()
            }
            _state.value = _state.value.copy(fachDownloading = false, fachInstalled = isComplete(f), fachProgress = 1f, status = "")
        } catch (e: CancellationException) {
            _state.value = _state.value.copy(fachDownloading = false, status = "")
            throw e
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                fachDownloading = false, status = "",
                fachError = de.protokollki.i18n.tr(DownloadPolicy.userMessage(e)),
            )
        }
    }

    /** Zusatzpaket „Fachbegriffe genauer“ entfernen (Speicher freigeben). */
    fun removeFach() {
        ModelCatalog.fach.extract.values.forEach { File(dir, it).delete() }
        _state.value = _state.value.copy(fachInstalled = false)
    }

    /** Wird vom [DownloadService] im Hintergrund aufgerufen. */
    suspend fun downloadAll() = withContext(Dispatchers.IO) {
        val set = _state.value.set
        val todo = filesOf(set).filterNot(::isComplete)
        val total = todo.sumOf { it.bytes }.coerceAtLeast(1)
        var doneBefore = 0L
        _state.value = _state.value.copy(downloading = true, error = null, progress = 0f)
        try {
            if (freeBytes() < missingBytes(set) * 1.3) {
                throw DownloadPolicy.UserMessageException(
                    de.protokollki.i18n.trf("Zu wenig Speicher frei. Benötigt werden etwa {0} GB.", "%.1f".format(missingBytes(set) * 1.3 / 1e9))
                )
            }
            for ((index, f) in todo.withIndex()) {
                val label = de.protokollki.i18n.trf("Lade Modell {0} von {1} …", index + 1, todo.size)
                val checking = de.protokollki.i18n.trf("Prüfe Modell {0} von {1} …", index + 1, todo.size)
                // Fortschritt dieser Datei (0..1) auf ihren Anteil am Gesamtpaket abbilden
                fun report(fraction: Float, text: String = label) {
                    _state.value = _state.value.copy(
                        progress = ((doneBefore + f.bytes * fraction.coerceIn(0f, 1f)) / total).coerceIn(0f, 1f),
                        status = text,
                    )
                }
                if (f.optional) {
                    // Optionale Datei (z. B. Sprachverbesserung): ein Fehler hält das Paket nicht auf
                    try {
                        downloadChecked(f.url, f.target, onCheck = { report(1f, checking) }) { got, size ->
                            report(got.toFloat() / (if (size > 0) size else f.bytes))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("ProtokollKI", "Optionale Datei ${f.target} nicht geladen: $e")
                    }
                } else if (f.direct.isNotEmpty() && downloadDirect(f, ::report)) {
                    // fertig, ohne Entpacken
                } else if (f.extract.isEmpty()) {
                    // Einzeldatei (Sprachmodell, Stimmen-Modell): nach dem Laden Prüfsumme (M5)
                    downloadChecked(f.url, f.target, onCheck = { report(1f, checking) }) { got, size ->
                        report(got.toFloat() / (if (size > 0) size else f.bytes))
                    }
                } else {
                    val tmp = File(dir, f.target + ".part")
                    download(f.url, tmp) { got, size ->
                        // beim Archiv: Laden = 70 %, Entpacken = 30 % des Anteils
                        report(0.7f * got.toFloat() / (if (size > 0) size else f.bytes))
                    }
                    extractTarBz2(tmp, f.extract) { frac ->
                        report(0.7f + 0.3f * frac, de.protokollki.i18n.trf("Entpacke Modell {0} … {1} %", index + 1, (frac * 100).toInt()))
                    }
                    tmp.delete()
                }
                doneBefore += f.bytes
            }
            _state.value = _state.value.copy(
                downloading = false, installed = isInstalled(set), progress = 1f,
                status = de.protokollki.i18n.tr("Fertig. Die App arbeitet ab jetzt komplett offline."),
            )
        } catch (e: CancellationException) {
            _state.value = _state.value.copy(downloading = false, status = de.protokollki.i18n.tr("Abgebrochen"))
            throw e
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                downloading = false,
                error = de.protokollki.i18n.tr(DownloadPolicy.userMessage(e)),
                status = "",
            )
        }
    }

    /**
     * Lädt die entpackten Einzeldateien vom Spiegel. false, wenn der Spiegel nicht erreichbar ist
     * (dann wird das Archiv geladen). Bereits fertige Einzeldateien bleiben erhalten.
     */
    private suspend fun downloadDirect(f: ModelFile, report: (Float, String) -> Unit): Boolean {
        val sizes = LongArray(f.direct.size)
        val got = LongArray(f.direct.size)
        for ((i, name) in f.direct.withIndex()) {
            val dest = File(dir, name)
            if (dest.exists() && dest.length() > 0) { got[i] = dest.length(); sizes[i] = dest.length(); continue }
            val tmp = File(dir, "$name.part")
            try {
                download("${ModelCatalog.MIRROR}/$name", tmp, attempts = 4) { g, size ->
                    got[i] = g; if (size > 0) sizes[i] = size
                    // unbekannte Größen grob schätzen, damit der Balken nicht springt
                    val known = sizes.sum().coerceAtLeast(1)
                    report((got.sum().toFloat() / known) * (sizes.count { it > 0 }.toFloat() / sizes.size),
                        de.protokollki.i18n.trf("Lade Spracherkennung … {0}", name.substringAfter('-').substringBefore('.')))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tmp.delete()
                if (DiskSpace.isDiskFull(e)) throw DiskFullException()   // Archiv wäre noch größer
                return false
            }
            // abgeschnitten oder verändert (P2026-12-38): verwerfen, dann das Archiv laden
            if (!checkSum(name, tmp)) { tmp.delete(); return false }
            if (!tmp.renameTo(dest)) return false
        }
        return f.direct.all { File(dir, it).let { d -> d.exists() && d.length() > 0 } }
    }

    /**
     * Lädt eine Einzeldatei nach [name] und prüft die SHA-256 ([ModelCatalog.sha256Ok], M5). Passt sie nicht
     * (abgebrochen, verändert), wird die Datei verworfen und einmal ganz neu geladen; passt sie dann wieder nicht,
     * kommt eine verständliche Meldung ([DownloadPolicy.CORRUPT]) statt eines späteren unklaren Ladefehlers.
     */
    private suspend fun downloadChecked(url: String, name: String, onCheck: () -> Unit = {}, onProgress: (Long, Long) -> Unit) {
        val tmp = File(dir, "$name.part")
        repeat(2) {
            download(url, tmp, onProgress = onProgress)
            currentCoroutineContext().ensureActive()
            onCheck()
            if (checkSum(name, tmp)) {
                val dest = File(dir, name)
                dest.delete()
                if (!tmp.renameTo(dest)) throw java.io.IOException("$name: Umbenennen fehlgeschlagen")
                return
            }
            android.util.Log.w("ProtokollKI", "Prüfsumme falsch, lade neu: $name")
            tmp.delete()
        }
        throw DownloadPolicy.UserMessageException(DownloadPolicy.CORRUPT)
    }

    /** Prüfsumme, abbrechbar über „Abbrechen“ (K11, Fable 20.12.). */
    private suspend fun checkSum(name: String, file: File): Boolean {
        val ctx = currentCoroutineContext()
        return ModelCatalog.sha256Ok(name, file) { ctx.isActive }
    }

    /** HTTP-Download mit Fortsetzen (Range), falls die Verbindung abreißt ([HttpDownload]). */
    private suspend fun download(url: String, target: File, attempts: Int = 5, onProgress: (Long, Long) -> Unit) =
        HttpDownload.download(url, target, attempts, MIN_FREE_DURING_DOWNLOAD, target.parentFile ?: dir, onProgress = onProgress)

    private suspend fun extractTarBz2(archive: File, wanted: Map<String, String>, onProgress: (Float) -> Unit = {}) {
        val total = archive.length().coerceAtLeast(1)
        var read = 0L
        var lastReport = 0L
        // Zählt die gelesenen (gepackten) Bytes, damit beim Entpacken ein Fortschritt sichtbar ist
        val counting = object : java.io.FilterInputStream(FileInputStream(archive)) {
            override fun read(): Int = super.read().also { if (it >= 0) count(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }
            private fun count(n: Long) {
                read += n
                if (read - lastReport > 2_000_000) { lastReport = read; onProgress(read.toFloat() / total) }
            }
        }
        TarArchiveInputStream(
            BZip2CompressorInputStream(BufferedInputStream(counting, 1 shl 16))
        ).use { tar ->
            var found = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = tar.nextEntry ?: break
                val dest = wanted[entry.name.removePrefix("./")] ?: continue
                val tmp = File(dir, "$dest.tmp")
                FileOutputStream(tmp).use { tar.copyTo(it, 1 shl 16) }
                if (!checkSum(dest, tmp)) {
                    // Archiv verwerfen, sonst würde „Erneut versuchen“ dasselbe kaputte Archiv wieder entpacken
                    tmp.delete()
                    archive.delete()
                    throw DownloadPolicy.UserMessageException(DownloadPolicy.CORRUPT)
                }
                tmp.renameTo(File(dir, dest))
                if (++found == wanted.size) break
            }
            if (found < wanted.size) {
                archive.delete()
                throw DownloadPolicy.UserMessageException(DownloadPolicy.CORRUPT)
            }
        }
    }
}
