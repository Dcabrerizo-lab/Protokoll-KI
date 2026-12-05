package de.protokollki.engine

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Modell-Download bei gestörtem Netz, gegen einen lokalen Testserver (rohe Sockets, damit sich Abbrüche genau
 * steuern lassen): Verbindung reißt mitten im Download ab (mit und ohne Fehler beim Client), Server überlastet
 * (429 mit Retry-After, 503), Datei fehlt (404) bzw. nicht öffentlich (401). Es darf nie eine abgeschnittene
 * Datei als fertig gelten; fortgesetzt wird per Range.
 */
class HttpDownloadTest {
    private val payload = ByteArray(300_000) { (it * 31 + 7).toByte() }
    private lateinit var server: ServerSocket
    private val requests = AtomicInteger()
    private val ranges = Collections.synchronizedList(mutableListOf<String?>())
    @Volatile private var handler: (n: Int, range: Long?, out: OutputStream, sock: Socket) -> Unit = { _, _, _, _ -> }
    private lateinit var dir: File

    @Before fun start() {
        dir = java.nio.file.Files.createTempDirectory("dl").toFile()
        server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use { sock ->
                        val head = StringBuilder()
                        val inp = sock.getInputStream()
                        while (!head.endsWith("\r\n\r\n")) { val c = inp.read(); if (c < 0) return@thread; head.append(c.toChar()) }
                        val range = Regex("(?im)^Range: bytes=(\\d+)-").find(head)?.groupValues?.get(1)
                        ranges += range
                        val n = requests.incrementAndGet()
                        runCatching { handler(n, range?.toLong(), sock.getOutputStream(), sock) }
                    }
                }
            }
        }
    }

    @After fun stop() { server.close(); dir.deleteRecursively() }

    private val url get() = "http://127.0.0.1:${server.localPort}/modell.onnx"

    private fun OutputStream.head(status: String, vararg headers: String) {
        write(("HTTP/1.1 $status\r\nConnection: close\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n").toByteArray())
    }

    /** Liefert ab [from] (Range → 206) vollständig aus. */
    private fun OutputStream.serve(from: Long?) {
        if (from != null && from > 0) {
            head("206 Partial Content", "Content-Length: ${payload.size - from}",
                "Content-Range: bytes $from-${payload.size - 1}/${payload.size}")
            write(payload, from.toInt(), (payload.size - from).toInt())
        } else {
            head("200 OK", "Content-Length: ${payload.size}")
            write(payload)
        }
        flush()
    }

    private fun load(target: File, attempts: Int = 5) = runBlocking {
        HttpDownload.download(url, target, attempts, baseDelayMs = 10L) { _, _ -> }
    }

    @Test fun connectionDropsMidDownload_resumesWithRange_fileComplete() {
        handler = { n, range, out, _ ->
            if (n == 1) {
                // Größe angekündigt, aber nach einem Drittel Verbindung zu
                out.head("200 OK", "Content-Length: ${payload.size}")
                out.write(payload, 0, 100_000); out.flush()
            } else out.serve(range)
        }
        val f = File(dir, "a.part")
        load(f)
        assertArrayEquals("Datei muss vollständig und unverfälscht sein", payload, f.readBytes())
        assertTrue("zweiter Versuch muss per Range fortsetzen: $ranges", ranges.drop(1).any { it != null && it.toLong() > 0 })
    }

    @Test fun repeatedDrops_eachAttemptContinues_untilComplete() {
        handler = { n, range, out, _ ->
            val from = range ?: 0L
            if (n <= 3) {
                // jeweils nur 50 kB mehr, dann Abbruch
                val len = 50_000
                if (from > 0) out.head("206 Partial Content", "Content-Length: ${payload.size - from}",
                    "Content-Range: bytes $from-${payload.size - 1}/${payload.size}")
                else out.head("200 OK", "Content-Length: ${payload.size}")
                out.write(payload, from.toInt(), len); out.flush()
            } else out.serve(range)
        }
        val f = File(dir, "b.part")
        load(f)
        assertArrayEquals(payload, f.readBytes())
        assertEquals(4, requests.get())
    }

    @Test fun serverWithoutRange_restartsFromZero_noDuplicatedBytes() {
        handler = { n, _, out, _ ->
            if (n == 1) { out.head("200 OK", "Content-Length: ${payload.size}"); out.write(payload, 0, 120_000); out.flush() }
            else out.serve(null)   // ignoriert Range: 200 mit ganzer Datei
        }
        val f = File(dir, "c.part")
        load(f)
        assertArrayEquals("bei 200 statt 206 darf nicht angehängt werden", payload, f.readBytes())
    }

    @Test fun tooManyRequests_honoursRetryAfter_thenSucceeds() {
        handler = { n, range, out, _ ->
            if (n == 1) { out.head("429 Too Many Requests", "Retry-After: 1", "Content-Length: 0"); out.flush() }
            else out.serve(range)
        }
        val f = File(dir, "d.part")
        val t0 = System.nanoTime()
        load(f)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertArrayEquals(payload, f.readBytes())
        assertTrue("Retry-After 1 s muss abgewartet werden (gewartet $ms ms)", ms >= 950)
    }

    @Test fun serviceUnavailableTwice_thenSucceeds() {
        handler = { n, range, out, _ ->
            if (n <= 2) { out.head("503 Service Unavailable", "Content-Length: 0"); out.flush() } else out.serve(range)
        }
        val f = File(dir, "e.part")
        load(f)
        assertArrayEquals(payload, f.readBytes())
        assertEquals(3, requests.get())
    }

    @Test fun permanentErrors_failImmediately_withoutRetry() {
        for (status in listOf("404 Not Found", "401 Unauthorized", "403 Forbidden")) {
            requests.set(0)
            handler = { _, _, out, _ -> out.head(status, "Content-Length: 0"); out.flush() }
            try {
                load(File(dir, "f.part"))
                fail("$status muss fehlschlagen")
            } catch (e: java.io.FileNotFoundException) {
                assertEquals("$status: kein zweiter Versuch", 1, requests.get())
            }
        }
    }

    @Test fun networkGoneForGood_failsWithGermanMessage_partialFileNotComplete() {
        handler = { _, _, out, _ -> out.head("200 OK", "Content-Length: ${payload.size}"); out.write(payload, 0, 10_000); out.flush() }
        val f = File(dir, "g.part")
        try {
            load(f, attempts = 3)
            fail("darf nicht als fertig gelten")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!, e.message!!.contains("WLAN prüfen"))
        }
        assertEquals(3, requests.get())
        assertFalse("abgeschnittene Datei darf nicht vollständig sein", f.length() >= payload.size)
    }

    @Test fun alreadyComplete_416_isAccepted() {
        val f = File(dir, "h.part").apply { writeBytes(payload) }
        handler = { _, _, out, _ -> out.head("416 Range Not Satisfiable", "Content-Length: 0"); out.flush() }
        load(f)
        assertArrayEquals(payload, f.readBytes())
    }
}
