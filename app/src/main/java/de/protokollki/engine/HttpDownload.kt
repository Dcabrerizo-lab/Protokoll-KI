package de.protokollki.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP-Download mit Fortsetzen (Range), wenn die Verbindung abreißt (Modell-Download, [ModelManager]).
 * Ohne android.*: per JVM-Test mit einem lokalen Testserver geprüft (HttpDownloadTest: Abbruch mitten im
 * Download, 429/503, endgültige Fehler). Regeln in [DownloadPolicy].
 */
object HttpDownload {
    /**
     * Lädt [url] nach [target] (vorhandener Teil wird per Range fortgesetzt). onProgress(geladen, Gesamtgröße oder -1).
     * [minFree]: unter diesem freien Platz in [spaceDir] Abbruch mit [DiskFullException] (Handy nicht randvoll
     * schreiben). [baseDelayMs]: Wartezeit vor dem n-ten neuen Versuch = n × baseDelayMs (mindestens Retry-After).
     */
    suspend fun download(
        url: String, target: File, attempts: Int = 5, minFree: Long = 0L, spaceDir: File = target.absoluteFile.parentFile,
        baseDelayMs: Long = 3000L, onProgress: (Long, Long) -> Unit,
    ) {
        var attempt = 0
        var serverWaitMs = 0L
        while (true) {
            try {
                var existing = if (target.exists()) target.length() else 0L
                var current = URL(url)
                var conn: HttpURLConnection
                var redirects = 0
                while (true) {
                    conn = (current.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000
                        readTimeout = 60_000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "ProtokollKI")
                        if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
                    }
                    val code = conn.responseCode
                    if (code in 300..399 && redirects < 10) {
                        current = URL(current, conn.getHeaderField("Location"))
                        conn.disconnect(); redirects++; continue
                    }
                    break
                }
                val code = conn.responseCode
                if (code == 416) { onProgress(existing, existing); return }  // schon vollständig
                // Eindeutig nicht verfügbar (fehlt, gesperrt, nicht öffentlich): erneut versuchen hilft nicht,
                // beim Spiegel gleich auf das Archiv ausweichen
                if (code in DownloadPolicy.PERMANENT) throw java.io.FileNotFoundException("nicht verfügbar ($code): $url")
                if (code !in 200..299) {
                    // Überlastet (429/503): Wartezeit des Servers beachten (höchstens 60 s)
                    serverWaitMs = DownloadPolicy.retryAfterMs(conn.getHeaderField("Retry-After"))
                    throw IllegalStateException("Server antwortet mit $code")
                }
                if (code == 200) existing = 0L                       // kein Range-Support
                val size = conn.contentLengthLong.let { if (it > 0) it + existing else -1L }
                conn.inputStream.use { input ->
                    FileOutputStream(target, existing > 0).use { out ->
                        val buf = ByteArray(1 shl 16)
                        var got = existing
                        var lastReport = 0L
                        var nextSpaceCheck = got
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            // Handy nicht randvoll schreiben (Android wird dann instabil): sauber abbrechen
                            if (minFree > 0 && got >= nextSpaceCheck) {
                                nextSpaceCheck = got + 8_000_000L
                                if (DiskSpace.freeBytes(spaceDir) < minFree) throw DiskFullException()
                            }
                            out.write(buf, 0, n)
                            got += n
                            if (got - lastReport > 1_000_000) { onProgress(got, size); lastReport = got }
                        }
                        onProgress(got, size)
                        // Verbindung ohne Fehlermeldung vorzeitig beendet: nicht als fertig werten
                        // (sonst bliebe ein abgeschnittenes Modell liegen), sondern fortsetzen
                        if (DownloadPolicy.truncated(got, size)) throw java.io.IOException("Download unvollständig ($got von $size Byte)")
                    }
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.FileNotFoundException) {
                throw e                                           // erneut versuchen hilft nicht
            } catch (e: Exception) {
                if (DiskSpace.isDiskFull(e)) throw DiskFullException()   // erneut versuchen hilft nicht
                if (++attempt >= attempts) throw IllegalStateException(
                    "Download fehlgeschlagen (${e.message}). Bitte WLAN prüfen und erneut versuchen.", e)
                kotlinx.coroutines.delay(maxOf(baseDelayMs * attempt, serverWaitMs))
                serverWaitMs = 0L
            }
        }
    }
}
