package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.meetingFromJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.ZoneId
import java.util.zip.Inflater

/**
 * Ins Fachsystem: Gliederung je Dokumentart, Felder, GDT-Satz (Feldkennungen, Zeilen- und Satzlängen),
 * FHIR-Bundle, CSV und JSON wortgleich mit dem PC (fachsystem_paritaet.json, pc/tests/test_fachsystem.py),
 * dazu der Aufbau der PDF/A-Datei.
 */
class FachsystemTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("fachsystem_paritaet.json")!!.readText())
    private val zone = ZoneId.of(golden.getString("zone"))
    private val meeting: Meeting = meetingFromJson(golden.getJSONObject("meeting"))
    private val org = golden.getString("organization")
    private val patient = golden.getJSONObject("patient").let {
        Fachsystem.Patient(it.getString("id"), it.getString("lastName"), it.getString("firstName"), it.getString("birthDate"))
    }
    private val ids = golden.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getString(it) } }

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun JSONArray.pairs() = (0 until length()).map { getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }
    private fun doc(kind: String) = Fachsystem.build(meeting, kind, org)

    @Test
    fun docsAndFieldsMatchPc() {
        val docs = golden.getJSONObject("docs")
        for (k in Fachsystem.KINDS.map { it.key }) {
            val want = docs.getJSONObject(k)
            val d = doc(k)
            assertEquals(k, want.getBoolean("fromVersion"), d.fromVersion)
            assertEquals(k, want.getString("author"), d.author)
            assertEquals(k, want.getJSONArray("participants").strings(), d.participants)
            assertEquals(k, want.getJSONArray("sections").pairs(), d.sections.map { it.title to it.text })
            assertEquals(k, want.getJSONArray("fields").pairs(), Fachsystem.fields(d, zone))
            assertEquals(k, want.getString("plain"), Fachsystem.plainText(d))
            assertEquals(k, golden.getJSONObject("fileBase").getString(k), Fachsystem.fileBase(d))
        }
        // neueste Fassung gewinnt, leere Fassung zählt nicht
        assertTrue(doc("pflegebericht").fromVersion)
        assertFalse(doc("hilfeplan").fromVersion)
    }

    @Test
    fun helpersMatchPc() {
        val wrap = golden.getJSONArray("wrap")
        for (i in 0 until wrap.length()) {
            val c = wrap.getJSONArray(i)
            assertEquals(c.getString(0), c.getJSONArray(2).strings(), Fachsystem.wrap(c.getString(0), c.getInt(1)))
        }
        golden.getJSONArray("normalize").pairs().forEach { (a, b) -> assertEquals(b, Fachsystem.normalize(a)) }
        val sis = golden.getJSONArray("sis")
        for (i in 0 until sis.length()) assertEquals(sis.getJSONArray(i).getInt(1), Fachsystem.sisField(sis.getJSONArray(i).getString(0)))
        val st = golden.getJSONArray("sectionsFromText")
        for (i in 0 until st.length()) {
            val c = st.getJSONArray(i)
            assertEquals(c.getJSONArray(2).pairs(), Fachsystem.sectionsFromText(c.getString(0), c.getString(1)).map { it.title to it.text })
        }
        val dz = golden.getJSONObject("defaultZiel")
        for (b in dz.keys()) assertEquals(b, dz.getString(b), Fachsystem.defaultZiel(b).key)
    }

    @Test
    fun gdtRecordMatchesPcAndSpec() {
        val cases = golden.getJSONArray("gdt")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val o = c.getJSONObject("options")
            val opts = Fachsystem.GdtOptions(o.getString("receiver"), o.getString("sender"), o.getString("version"),
                o.getInt("charset"), o.getString("pdf_path"))
            val p = if (c.getBoolean("patient")) patient else Fachsystem.Patient()
            val d = doc(c.getString("doc"))
            val lines = Fachsystem.gdtLines(d, p, opts, zone)
            assertEquals(c.getJSONArray("lines").strings(), lines)
            assertEquals(c.getString("file"), Fachsystem.gdtFileName(opts))
            val bytes = Fachsystem.gdtBytes(d, p, opts, zone)
            assertEquals(c.getString("bytesHex"), bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) })
            // Aufbau: Länge (3 Ziffern) = Bytes der Zeile inkl. CR LF, Feldkennung 4 Ziffern, Satzart 6310 zuerst
            assertEquals("01380006310", lines[0])
            for (l in lines) {
                assertTrue(l, l.substring(0, 7).all { it.isDigit() })
                assertEquals(l, l.substring(0, 3).toInt(), l.length + 2)
                assertTrue(l, l.length - 7 <= 60 || l.substring(3, 7) == "6305")
            }
            // 8100 = Länge des ganzen Satzes in Bytes
            assertEquals("8100", lines[1].substring(3, 7))
            assertEquals(bytes.size, lines[1].substring(7).toInt())
            assertTrue(String(bytes, Charsets.ISO_8859_1).endsWith("\r\n"))
        }
        val first = Fachsystem.gdtLines(doc("pflegebericht"), patient, Fachsystem.GdtOptions(pdfPath = "x.pdf"), zone)
        assertTrue(first.contains("01330004711") && first.contains("017310303021941") && first.contains("014921803.00"))
        assertTrue(first.any { it.startsWith("0126303PDF") })
    }

    private fun JSONObject.asMap(): Map<String, Any?> = keys().asSequence().toSet().associateWith { plain(opt(it)) }
    private fun plain(v: Any?): Any? = when (v) {
        is JSONObject -> v.asMap()
        is JSONArray -> (0 until v.length()).map { plain(v.opt(it)) }
        JSONObject.NULL -> null
        is Number -> v.toDouble()
        else -> v
    }

    @Test
    fun fhirCsvJsonMatchPc() {
        val f = golden.getJSONObject("fhir")
        val with = Fachsystem.fhir(doc("pflegebericht"), patient, ids, zone)
        assertEquals(f.getJSONObject("withPatient").asMap(), with.asMap())
        assertEquals(f.getJSONObject("without").asMap(), Fachsystem.fhir(doc("arztbrief"), Fachsystem.Patient(), ids, zone).asMap())
        // Struktur: Bundle „document“, erster Eintrag Composition, Entwurf, LOINC, Patient verknüpft
        assertEquals("document", with.getString("type"))
        val comp = with.getJSONArray("entry").getJSONObject(0).getJSONObject("resource")
        assertEquals("Composition", comp.getString("resourceType"))
        assertEquals("preliminary", comp.getString("status"))
        assertEquals("34746-8", comp.getJSONObject("type").getJSONArray("coding").getJSONObject(0).getString("code"))
        assertEquals("urn:uuid:p-1", comp.getJSONObject("subject").getString("reference"))
        assertTrue(comp.getJSONArray("section").getJSONObject(0).getJSONObject("text").getString("div")
            .startsWith("<div xmlns=\"http://www.w3.org/1999/xhtml\">"))
        assertEquals(golden.getString("csv"), Fachsystem.csv(doc("pflegebericht"), patient, zone))
        assertEquals(golden.getJSONObject("json").asMap(), Fachsystem.json(doc("pflegebericht"), patient, zone).asMap())
        assertEquals(golden.getJSONObject("jsonNoPatient").asMap(), Fachsystem.json(doc("arztbrief"), Fachsystem.Patient(), zone).asMap())
    }

    @Test
    fun formatsAndTargets() {
        assertEquals(Fachsystem.Format.GDT, Fachsystem.Ziel.PRAXIS.formats[1])
        assertFalse(Fachsystem.Ziel.PFLEGE.formats.contains(Fachsystem.Format.GDT))
        assertEquals(listOf("pflegebericht", "uebergabe_bericht", "aktenvermerk"), Fachsystem.Ziel.PFLEGE.kinds)
        Fachsystem.Ziel.entries.forEach { z -> z.kinds.forEach { k -> assertEquals(k, Fachsystem.kind(k).key) } }
    }

    // ------------------------------------------------------------------ PDF/A

    private fun font(): ByteArray? = PdfA.FONT_CANDIDATES.map { java.io.File(it) }.firstOrNull { it.isFile }?.readBytes()

    private fun inflate(b: ByteArray): String {
        val inf = Inflater()
        inf.setInput(b)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && inf.needsInput()) break; out.write(buf, 0, n) }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    @Test
    fun pdfaStructure() {
        val f = font()
        assumeTrue("keine TrueType-Schrift auf diesem Rechner", f != null)
        val pdf = PdfA.document(doc("pflegebericht"), patient, f!!, zone)
        val s = String(pdf, Charsets.ISO_8859_1)
        assertTrue(s.startsWith("%PDF-1.4\n%"))
        assertTrue(pdf[10].toInt() and 0xFF >= 128)                          // Binärkennung im Kopf
        assertTrue(s.contains("/S /GTS_PDFA1") && s.contains("/DestOutputProfile 4 0 R"))
        assertTrue(s.contains("<pdfaid:part>1</pdfaid:part>") && s.contains("<pdfaid:conformance>B</pdfaid:conformance>"))
        assertTrue(s.contains("/FontFile2 7 0 R") && s.contains("/Encoding /Identity-H") && s.contains("/CIDToGIDMap /Identity") && s.contains("/ToUnicode"))
        assertTrue(s.contains("<pdf:Keywords>Dokumentart=Pflegebericht; Datum=23.11.2026; Fall=4711; Entwurf</pdf:Keywords>"))
        assertTrue(s.contains("/CreationDate (D:20261123120000+01'00')"))
        assertTrue(s.contains("<xmp:CreateDate>2026-11-23T12:00:00+01:00</xmp:CreateDate>"))
        assertTrue(Regex("/ID \\[<[0-9A-F]{32}> <[0-9A-F]{32}>]").containsMatchIn(s))
        // xref-Offsets zeigen auf die Objekte
        val xref = s.substringAfterLast("startxref\n").trim().removeSuffix("%%EOF").trim().toInt()
        val table = s.substring(xref).lines()
        val count = table[1].split(" ")[1].toInt()
        for (i in 1 until count) {
            val off = table[2 + i].substring(0, 10).toInt()
            assertTrue("Objekt $i", s.startsWith("$i 0 obj", off))
        }
        // Text der ersten Seite (Glyphennummern, hex) enthält Überschrift und Umlaute
        val m = Regex("/Contents (\\d+) 0 R").find(s)!!
        val obj = s.indexOf("\n${m.groupValues[1]} 0 obj") + 1
        val start = s.indexOf("stream\n", obj) + 7
        val len = Regex("/Length (\\d+)").find(s, obj)!!.groupValues[1].toInt()
        val content = inflate(pdf.copyOfRange(start, start + len))
        val texts = Regex("<([0-9A-F]+)> Tj").findAll(content).map { it.groupValues[1] }.toList()
        val enc = PdfA.Font(PdfA.Ttf(f))
        fun hexOf(t: String) = enc.encode(t).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        assertTrue(texts.toString(), texts.any { it.startsWith(hexOf("Vereinbarte Maßnahmen")) })
        assertTrue(texts.any { it.startsWith(hexOf("Entwurf aus Protokoll KI – vor Freigabe prüfen · Seite 1 von 1")) })
        // gleiche Eingabe, gleiche Datei
        assertArrayEquals(pdf, PdfA.document(doc("pflegebericht"), patient, f, zone))
    }

    // P2026-12-34: türkische, polnische, tschechische Namen wurden in der PDF/A-Datei zu „?“
    @Test
    fun p34PdfaNamenOhneFragezeichen() {
        val f = font()
        assumeTrue(f != null)
        for (name in listOf("Frau Yıldız", "Herr Łukasz Wiśniewski", "Şahin", "Dvořák", "Ølsen", "Đorđević")) {
            val enc = PdfA.Font(PdfA.Ttf(f!!))
            enc.encode(name)
            assertEquals(name, name.codePoints().toArray().toSortedSet(), enc.used.values.toSortedSet())
            val s = String(PdfA.document(doc("pflegebericht").copy(title = "Fall $name"), Fachsystem.Patient(), f, zone), Charsets.ISO_8859_1)
            assertTrue(s.contains("/ToUnicode"))
        }
    }

    @Test
    fun pdfaWrapsLongTextOntoPages() {
        val f = font()
        assumeTrue(f != null)
        val long = (1..400).joinToString("\n") { "- Punkt $it mit etwas Text, der eine Zeile füllt." }
        val d = doc("protokoll").copy(sections = listOf(Fachsystem.Section("Lang", long)))
        val s = String(PdfA.document(d, Fachsystem.Patient(), f!!, zone), Charsets.ISO_8859_1)
        val n = Regex("/Count (\\d+)").find(s)!!.groupValues[1].toInt()
        assertTrue("Seiten: $n", n >= 8)
        assertEquals(n, Regex("/Type /Page /Parent").findAll(s).count())
    }

    // P2026-12-47: Zeit mit Sekundenbruchteilen verlor die Zeitzone, Steuerzeichen im Titel machten XMP ungültig
    @Test
    fun p47PdfaDatumUndSteuerzeichen() {
        assertEquals("D:20261212100000+01'00'", PdfA.pdfDate("2026-12-12T10:00:00.123+01:00"))
        assertEquals("D:20261212100000Z", PdfA.pdfDate("2026-12-12T10:00:00.5Z"))
        assertEquals("2026-12-12T10:00:00+01:00", PdfA.xmpDate("2026-12-12T10:00:00.123+01:00"))
        val x = PdfA.xmp(PdfA.Meta("Team\u000Bsitzung\u0001", "A", "S", "K", "2026-12-12T10:00:00.123+01:00"), PdfA.PRODUCER)
        assertTrue(x.contains("Team sitzung "))
        assertFalse(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]").containsMatchIn(x))
    }
}
