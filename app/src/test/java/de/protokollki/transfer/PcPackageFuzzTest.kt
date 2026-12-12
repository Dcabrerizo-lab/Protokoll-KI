package de.protokollki.transfer

import de.protokollki.data.Meeting
import de.protokollki.data.ProtocolTemplate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * Zufallstest (Fuzzing) für Dateien vom PC/Hausserver (docs/testbibliothek.md, Schicht „Zufall“).
 * Tausende verdrehte `protokoll.json`: entweder lesbar oder eine verständliche Meldung, nie eine technische
 * („JSONObject[…] not found“) und nie ein Absturz. Gegenstück am PC: pc/tests/test_fuzz.py. P2026-12-26.
 */
class PcPackageFuzzTest {
    private val n = (System.getenv("PK_FUZZ_N") ?: "300").toInt()
    private val erlaubt = setOf(PcPackage.FOREIGN, PcPackage.NEWER, PcPackage.DAMAGED, PcPackage.TOO_BIG)

    private fun weird(r: Random): Any = when (r.nextInt(12)) {
        0 -> JSONObject.NULL
        1 -> 0
        2 -> -1
        3 -> 1e300
        4 -> ""
        5 -> "x".repeat(3000)
        6 -> JSONArray()
        7 -> JSONArray(listOf(1, "a", JSONObject.NULL))
        8 -> JSONObject()
        9 -> JSONObject(mapOf("a" to 1))
        10 -> true
        else -> "../.."
    }

    private fun mutate(r: Random, o: Any, depth: Int = 0): Any = when {
        o is JSONObject && o.length() > 0 -> {
            val k = o.keys().asSequence().toList().let { it[r.nextInt(it.size)] }
            o.put(k, if (r.nextBoolean() || depth > 4) weird(r) else mutate(r, o.get(k), depth + 1)); o
        }
        o is JSONArray && o.length() > 0 -> {
            val i = r.nextInt(o.length())
            o.put(i, if (r.nextBoolean() || depth > 4) weird(r) else mutate(r, o.get(i), depth + 1)); o
        }
        else -> weird(r)
    }

    private fun basis(): JSONObject {
        val m = Meeting(id = "m1", title = "Dienstbesprechung", createdAt = 1_795_392_000_000,
            audioFile = "/x/audio.wav", template = ProtocolTemplate.FALLBESPRECHUNG, agenda = listOf("Umzug"))
        val out = ByteArrayOutputStream()
        PcPackage.write(out, PcPackage.infoJson(m, "de", listOf("SGB XI"), "Nord",
            listOf(PcPackage.OpenTaskRef("t9", "m0", "Angebote einholen", "Frau Becker"))), null)
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == "protokoll.json") return JSONObject(z.readBytes().toString(Charsets.UTF_8)).apply {
                    getJSONObject("meeting").put("segments", JSONArray("""[{"s":0,"a":0,"b":1,"t":"Hallo"}]"""))
                    getJSONObject("meeting").put("tasks", JSONArray("""[{"text":"x","owner":"A","due":"offen"}]"""))
                    put("folder", JSONObject("""{"id":"f1","name":"F","type":"KLIENT"}"""))
                    put("templates", JSONArray("""[{"id":"u1","name":"V","sections":[{"title":"a"}]}]"""))
                }
            }
        }
        error("kein protokoll.json")
    }

    private fun zip(json: String): ByteArray = ByteArrayOutputStream().also { b ->
        ZipOutputStream(b).use { z -> z.putNextEntry(ZipEntry("protokoll.json")); z.write(json.toByteArray()); z.closeEntry() }
    }.toByteArray()

    @Test
    fun `verdrehte Dateien vom PC ergeben lesbare Besprechung oder verstaendliche Meldung`() {
        val r = Random(1226)
        val base = basis().toString()
        repeat(n) { i ->
            val o = JSONObject(base)
            repeat(1 + r.nextInt(3)) { mutate(r, o) }
            val text = if (r.nextInt(20) == 0) String(r.nextBytes(40), Charsets.ISO_8859_1) else o.toString()
            try {
                PcPackage.read(ByteArrayInputStream(zip(text))) { }
            } catch (e: IllegalArgumentException) {
                assertTrue("Durchlauf $i: technische Meldung „${e.message}“ bei ${text.take(200)}", e.message in erlaubt ||
                    e.message == "Ungültige Kennung der Besprechung")
            } catch (e: Throwable) {
                fail("Durchlauf $i: ${e.javaClass.simpleName}: ${e.message} bei ${text.take(200)}")
            }
        }
    }

    private fun bomb(entries: List<Pair<String, Long>>): ByteArray = ByteArrayOutputStream().also { b ->
        ZipOutputStream(b).use { z ->
            z.putNextEntry(ZipEntry("protokoll.json")); z.write(basis().toString().toByteArray()); z.closeEntry()
            val chunk = ByteArray(1 shl 20)
            for ((name, size) in entries) {
                z.putNextEntry(ZipEntry(name))
                var left = size
                while (left > 0) { val k = minOf(left, chunk.size.toLong()).toInt(); z.write(chunk, 0, k); left -= k }
                z.closeEntry()
            }
        }
    }.toByteArray()

    // P2026-12-35: Handy las .protokoll-Dateien ohne Obergrenze (Zip-Bombe → Absturz oder voller Speicher)
    @Test
    fun `p35 praeparierte Pakete werden mit Obergrenze abgelehnt`() {
        val riesenJson = ByteArrayOutputStream().also { b ->
            ZipOutputStream(b).use { z ->
                z.putNextEntry(ZipEntry("protokoll.json"))
                val spaces = ByteArray(1 shl 20) { ' '.code.toByte() }
                repeat(65) { z.write(spaces) }
                z.closeEntry()
            }
        }.toByteArray()
        val faelle = listOf(
            "JSON über 64 MB" to riesenJson,
            "Foto über 50 MB" to bomb(listOf("notes/a.jpg" to 51L * 1024 * 1024)),
            "über 500 Fotos" to bomb((0..500).map { "notes/f$it.jpg" to 10L }),
        )
        for ((was, data) in faelle) {
            var written = 0L
            try {
                PcPackage.read(ByteArrayInputStream(data), photoSink = { _, inp -> written += inp.readBytes().size }) { }
                fail("$was wurde angenommen")
            } catch (e: IllegalArgumentException) {
                assertTrue("$was: ${e.message}", e.message == PcPackage.TOO_BIG)
            }
            assertTrue("$was: $written Bytes geschrieben", written <= PcPackage.MAX_PHOTO)
        }
        // normale Datei mit Foto bleibt lesbar
        PcPackage.read(ByteArrayInputStream(bomb(listOf("notes/a.jpg" to 1000L)))) { }
    }
}
