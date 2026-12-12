package de.protokollki.export

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.Deflater

/**
 * Schlanker PDF/A-1b-Schreiber für Dokumente, die in Akten- und Fachsysteme übernommen werden: eingebettete
 * TrueType-Schrift als CID-Schrift (Identity-H mit ToUnicode: Namen wie Yıldız, Łukasz, Dvořák bleiben erhalten),
 * sRGB-Ausgabeprofil, XMP-Metadaten passend zum Info-Wörterbuch (Titel, Verfasser,
 * Betreff, Stichwörter mit Dokumentart, Datum und Fall-/Patientennummer), Dokument-ID. Ohne android.* (JVM-Test).
 * Gleicher Aufbau wie pc/pkpc/pdfa.py.
 */
object PdfA {

    data class Meta(
        val title: String,
        val author: String,
        val subject: String,
        val keywords: String,
        val created: String,        // ISO 8601 mit Zeitzone, z. B. 2026-11-23T10:00:00+01:00
        val lang: String = "de-DE",
    )

    data class Content(
        val kicker: String,                         // kleine Zeile über dem Titel (Dokumentart)
        val title: String,
        val meta: List<Pair<String, String>>,
        val sections: List<Pair<String, String>>,
        val footer: String,                         // {0} = Seite, {1} = Seitenzahl
    )

    /** Mögliche Systemschriften (Android, Linux, Windows); erste lesbare TrueType-Datei wird eingebettet. */
    val FONT_CANDIDATES = listOf(
        "/system/fonts/RobotoStatic-Regular.ttf", "/system/fonts/Roboto-Regular.ttf", "/system/fonts/NotoSans-Regular.ttf",
        "/system/fonts/DroidSans.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf", "C:/Windows/Fonts/arial.ttf",
    )

    fun systemFont(): ByteArray? = FONT_CANDIDATES.asSequence().map { File(it) }.filter { it.isFile }
        .mapNotNull { f -> runCatching { f.readBytes() }.getOrNull()?.takeIf { runCatching { Ttf(it) }.isSuccess } }
        .firstOrNull()

    // ------------------------------------------------------------------ TrueType

    /** Die nötigen Angaben einer TrueType-Datei (keine Sammlung, keine CFF-Schrift). */
    class Ttf(val data: ByteArray) {
        private val b = ByteBuffer.wrap(data)
        private val tables = HashMap<String, Int>()
        val unitsPerEm: Int
        val bbox: IntArray
        val ascent: Int
        val descent: Int
        val capHeight: Int
        val name: String
        private val advances: IntArray
        private val cmap = HashMap<Int, Int>()

        private fun u16(o: Int) = b.getShort(o).toInt() and 0xFFFF
        private fun s16(o: Int) = b.getShort(o).toInt()
        private fun u32(o: Int) = b.getInt(o).toLong() and 0xFFFFFFFFL

        init {
            val tag = String(data, 0, 4, Charsets.ISO_8859_1)
            require(tag == "\u0000\u0001\u0000\u0000" || tag == "true") { "keine TrueType-Schrift" }
            val n = u16(4)
            for (i in 0 until n) {
                val r = 12 + i * 16
                tables[String(data, r, 4, Charsets.ISO_8859_1)] = u32(r + 8).toInt()
            }
            for (t in listOf("head", "hhea", "hmtx", "cmap", "glyf", "maxp")) require(t in tables) { "Tabelle $t fehlt" }
            val head = tables.getValue("head")
            unitsPerEm = u16(head + 18)
            bbox = intArrayOf(s16(head + 36), s16(head + 38), s16(head + 40), s16(head + 42)).map { scale(it) }.toIntArray()
            val hhea = tables.getValue("hhea")
            ascent = scale(s16(hhea + 4))
            descent = scale(s16(hhea + 6))
            val nh = u16(hhea + 34)
            val numGlyphs = u16(tables.getValue("maxp") + 4)
            val hmtx = tables.getValue("hmtx")
            advances = IntArray(maxOf(numGlyphs, nh)) { g -> u16(hmtx + 4 * minOf(g, nh - 1)) }
            val os2 = tables["OS/2"]
            capHeight = if (os2 != null && u16(os2) >= 2) scale(s16(os2 + 88)) else (ascent * 7) / 10
            readCmap()
            name = readName()
        }

        fun scale(v: Int): Int = Math.round(v * 1000.0 / unitsPerEm).toInt()

        private fun readCmap() {
            val c = tables.getValue("cmap")
            var sub = -1
            for (i in 0 until u16(c + 2)) {
                val r = c + 4 + i * 8
                val pid = u16(r)
                val eid = u16(r + 2)
                val off = c + u32(r + 4).toInt()
                if (u16(off) == 4 && ((pid == 3 && eid == 1) || (pid == 0 && sub < 0))) sub = off
            }
            require(sub >= 0) { "keine Unicode-Zeichentabelle" }
            val segX2 = u16(sub + 6)
            val ends = sub + 14
            val starts = ends + segX2 + 2
            val deltas = starts + segX2
            val ranges = deltas + segX2
            for (s in 0 until segX2 / 2) {
                val end = u16(ends + 2 * s)
                val start = u16(starts + 2 * s)
                val delta = s16(deltas + 2 * s)
                val ro = u16(ranges + 2 * s)
                if (start > 0xFFFF || start > end) continue
                for (ch in start..minOf(end, 0xFFFE)) {
                    val g = if (ro == 0) (ch + delta) and 0xFFFF
                    else {
                        val at = ranges + 2 * s + ro + 2 * (ch - start)
                        val raw = u16(at)
                        if (raw == 0) 0 else (raw + delta) and 0xFFFF
                    }
                    if (g != 0) cmap[ch] = g
                }
            }
        }

        private fun readName(): String {
            val t = tables["name"] ?: return "ProtokollSans"
            val count = u16(t + 2)
            val strings = t + u16(t + 4)
            for (i in 0 until count) {
                val r = t + 6 + i * 12
                if (u16(r + 6) != 6) continue
                val pid = u16(r)
                val len = u16(r + 8)
                val off = strings + u16(r + 10)
                val s = if (pid == 3 || pid == 0) String(data, off, len, Charsets.UTF_16BE) else String(data, off, len, Charsets.ISO_8859_1)
                val clean = s.filter { it in '!'..'~' && it !in "[](){}<>/%#" }
                if (clean.isNotEmpty()) return clean.take(60)
            }
            return "ProtokollSans"
        }

        fun glyph(cp: Int): Int = cmap[cp] ?: 0
        fun advance(gid: Int): Int = scale(advances.getOrElse(gid) { advances.last() })
    }

    // ------------------------------------------------------------------ Text

    /**
     * Ersatz, wenn die Schrift ein Zeichen nicht hat (vorher wurde jedes Zeichen außerhalb von WinAnsi zu „?“,
     * z. B. „Frau Y?ld?z“, P2026-12-34). Danach: Grundbuchstabe aus der Unicode-Zerlegung (ř → r), sonst „?“.
     */
    private val FALLBACK = mapOf('ı' to 'i', 'ł' to 'l', 'Ł' to 'L', 'đ' to 'd', 'Đ' to 'D', 'ø' to 'o', 'Ø' to 'O',
        'ħ' to 'h', 'Ħ' to 'H', 'ŧ' to 't', '\u2011' to '-', '\u00A0' to ' ', '\u202F' to ' ')

    /** CID-Schrift: Text als Glyphennummern (2 Bytes je Zeichen); merkt sich die benutzten Glyphen. Wie pdfa.Font. */
    class Font(val ttf: Ttf) {
        /** Glyphe → Unicode (für Breiten und ToUnicode), sortiert für gleiche Dateien bei gleicher Eingabe */
        val used = java.util.TreeMap<Int, Int>()

        fun gid(cp0: Int): Int {
            var cp = if (cp0 == 0x09) 32 else cp0
            var g = ttf.glyph(cp)
            if (g == 0) {
                val alt = (if (cp <= 0xFFFF) FALLBACK[cp.toChar()] else null)?.code
                    ?: java.text.Normalizer.normalize(String(Character.toChars(cp)), java.text.Normalizer.Form.NFKD)
                        .takeIf { it.isNotEmpty() }?.codePointAt(0) ?: '?'.code
                cp = if (ttf.glyph(alt) != 0) alt else '?'.code
                g = ttf.glyph(cp)
            }
            used.putIfAbsent(g, cp)
            return g
        }

        fun encode(s: String): ByteArray {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                i += Character.charCount(cp)
                if (cp < 32 && cp != 0x09) continue
                val g = gid(cp)
                out.write(g shr 8); out.write(g and 0xFF)
            }
            return out.toByteArray()
        }

        fun width(bytes: ByteArray, size: Float): Float {
            var sum = 0
            var i = 0
            while (i + 1 < bytes.size) { sum += ttf.advance(((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)); i += 2 }
            return sum * size / 1000f
        }

        fun toUnicode(): ByteArray {
            val rows = used.entries.filter { it.key != 0 && it.value <= 0xFFFF }
            val sb = StringBuilder("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n" +
                "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n" +
                "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n")
            rows.chunked(100).forEach { part ->
                sb.append("${part.size} beginbfchar\n")
                part.forEach { sb.append("<%04X> <%04X>\n".format(it.key, it.value)) }
                sb.append("endbfchar\n")
            }
            sb.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
            return sb.toString().toByteArray(Charsets.ISO_8859_1)
        }

        fun widthsArray(): String = used.keys.filter { it != 0 }.joinToString(" ") { "$it [${ttf.advance(it)}]" }
    }

    private const val W = 595f
    private const val H = 842f
    private const val MARGIN = 56f
    private const val TOP = 60f
    private const val BOTTOM = 64f

    /** Zeilen (als WinAnsi-Bytes) höchstens [maxWidth] breit, an Leerzeichen umbrochen. */
    fun wrapLines(font: Font, text: String, size: Float, maxWidth: Float): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        for (para in text.split("\n")) {
            val words = para.trim().split(Regex(" +")).filter { it.isNotEmpty() }
            if (words.isEmpty()) { out += ByteArray(0); continue }
            var cur = ""
            for (w0 in words) {
                var w = w0
                while (font.width(font.encode(w), size) > maxWidth && w.length > 1) {
                    var n = w.length - 1
                    while (n > 1 && font.width(font.encode(w.take(n)), size) > maxWidth) n--
                    if (cur.isNotEmpty()) { out += font.encode(cur); cur = "" }
                    out += font.encode(w.take(n))
                    w = w.drop(n)
                }
                val cand = if (cur.isEmpty()) w else "$cur $w"
                if (cur.isEmpty() || font.width(font.encode(cand), size) <= maxWidth) cur = cand
                else { out += font.encode(cur); cur = w }
            }
            out += font.encode(cur)
        }
        return out
    }

    private const val HEX = "0123456789ABCDEF"

    private fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) { val v = x.toInt() and 0xFF; sb.append(HEX[v shr 4]).append(HEX[v and 15]) }
        return sb.toString()
    }

    private class Line(val bytes: ByteArray, val size: Float, val x: Float, val gapBefore: Float, val rule: Boolean = false)

    private fun layout(font: Font, c: Content): List<Line> {
        val maxW = W - 2 * MARGIN
        val lines = mutableListOf<Line>()
        wrapLines(font, c.kicker, 9.5f, maxW).forEach { lines += Line(it, 9.5f, MARGIN, 0f) }
        wrapLines(font, c.title, 16f, maxW).forEachIndexed { i, l -> lines += Line(l, 16f, MARGIN, if (i == 0) 4f else 0f) }
        c.meta.forEachIndexed { i, (k, v) ->
            wrapLines(font, "$k: $v", 9.5f, maxW).forEachIndexed { j, l -> lines += Line(l, 9.5f, MARGIN, if (i == 0 && j == 0) 8f else 0f) }
        }
        lines += Line(ByteArray(0), 1f, MARGIN, 6f, rule = true)
        for ((title, text) in c.sections) {
            wrapLines(font, title, 12f, maxW).forEachIndexed { i, l -> lines += Line(l, 12f, MARGIN, if (i == 0) 12f else 0f) }
            for (raw in text.split("\n")) {
                val bullet = raw.trimStart().startsWith("- ")
                val body = if (bullet) raw.trimStart().removePrefix("- ") else raw
                val indent = if (bullet) 12f else 0f
                val mark = font.encode(if (font.ttf.glyph(0x2022) != 0) "\u2022 " else "- ")
                wrapLines(font, body, 10.5f, maxW - indent).forEachIndexed { i, l ->
                    val bytes = if (bullet && i == 0) mark + l else l
                    lines += Line(bytes, 10.5f, MARGIN + if (bullet && i == 0) 0f else indent, if (i == 0) 2f else 0f)
                }
            }
        }
        return lines
    }

    private fun pages(font: Font, c: Content): List<String> {
        val pages = mutableListOf<StringBuilder>()
        var sb = StringBuilder()
        var y = H - TOP
        pages += sb
        for (l in layout(font, c)) {
            val lh = if (l.rule) 4f else l.size * 1.38f
            if (y - l.gapBefore - lh < BOTTOM) {
                sb = StringBuilder(); pages += sb; y = H - TOP
            } else y -= l.gapBefore
            y -= lh
            if (l.rule) sb.append("0.6 G 0.6 w ${fmt(MARGIN)} ${fmt(y + 2)} m ${fmt(W - MARGIN)} ${fmt(y + 2)} l S 0 G\n")
            else if (l.bytes.isNotEmpty()) sb.append("BT /F1 ${fmt(l.size)} Tf ${fmt(l.x)} ${fmt(y + l.size * 0.3f)} Td <${hex(l.bytes)}> Tj ET\n")
        }
        return pages.mapIndexed { i, p ->
            val foot = font.encode(c.footer.replace("{0}", "${i + 1}").replace("{1}", "${pages.size}"))
            p.append("0.6 G 0.4 w ${fmt(MARGIN)} 44 m ${fmt(W - MARGIN)} 44 l S 0 G\n")
            p.append("BT /F1 8 Tf ${fmt(MARGIN)} 32 Td <${hex(foot)}> Tj ET\n")
            p.toString()
        }
    }

    private fun fmt(v: Float): String {
        val r = Math.round(v * 100.0) / 100.0
        val s = if (r == Math.floor(r)) r.toLong().toString() else r.toString()
        return s
    }

    // ------------------------------------------------------------------ PDF

    /** Steuerzeichen machen XMP ungültig (XML 1.0) und Info/XMP ungleich → Leerzeichen (P2026-12-47). */
    internal fun metaClean(s: String): String = s.replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")

    private fun xmlEsc(s: String) = metaClean(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** PDF-Textstring als UTF-16BE mit BOM (hex). */
    private fun pdfText(s: String): String = "<FEFF" + hex(metaClean(s).toByteArray(Charsets.UTF_16BE)) + ">"

    /** „2026-11-23T10:00:00+01:00“ → „D:20261123100000+01'00'“. */
    fun pdfDate(iso: String): String {
        val m = Regex("(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d+)?(Z|([+-])(\\d{2}):(\\d{2}))?").find(iso) ?: return "D:19700101000000Z"
        val g = m.groupValues
        val tz = when {
            g[7].isEmpty() || g[7] == "Z" -> "Z"
            else -> "${g[8]}${g[9]}'${g[10]}'"
        }
        return "D:${g[1]}${g[2]}${g[3]}${g[4]}${g[5]}${g[6]}$tz"
    }

    internal fun xmpDate(iso: String): String = iso.replace(Regex("(:\\d{2})\\.\\d+"), "$1").replace(Regex("Z$"), "+00:00")

    fun xmp(meta: Meta, producer: String): String = """<?xpacket begin="${'\uFEFF'}" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:format>application/pdf</dc:format>
<dc:title><rdf:Alt><rdf:li xml:lang="x-default">${xmlEsc(meta.title)}</rdf:li></rdf:Alt></dc:title>
<dc:creator><rdf:Seq><rdf:li>${xmlEsc(meta.author)}</rdf:li></rdf:Seq></dc:creator>
<dc:description><rdf:Alt><rdf:li xml:lang="x-default">${xmlEsc(meta.subject)}</rdf:li></rdf:Alt></dc:description>
<dc:language><rdf:Bag><rdf:li>${xmlEsc(meta.lang)}</rdf:li></rdf:Bag></dc:language>
</rdf:Description>
<rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/">
<xmp:CreateDate>${xmpDate(meta.created)}</xmp:CreateDate>
<xmp:ModifyDate>${xmpDate(meta.created)}</xmp:ModifyDate>
<xmp:CreatorTool>${xmlEsc(producer)}</xmp:CreatorTool>
</rdf:Description>
<rdf:Description rdf:about="" xmlns:pdf="http://ns.adobe.com/pdf/1.3/">
<pdf:Producer>${xmlEsc(producer)}</pdf:Producer>
<pdf:Keywords>${xmlEsc(meta.keywords)}</pdf:Keywords>
</rdf:Description>
<rdf:Description rdf:about="" xmlns:pdfaid="http://www.aiim.org/pdfa/ns/id/">
<pdfaid:part>1</pdfaid:part>
<pdfaid:conformance>B</pdfaid:conformance>
</rdf:Description>
</rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""

    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION)
        d.setInput(b)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1 shl 15)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    const val PRODUCER = "Protokoll KI"

    /** PDF/A-1b als Bytes. [fontData]: TrueType-Datei (z. B. [systemFont]). */
    fun write(content: Content, meta: Meta, fontData: ByteArray): ByteArray {
        val font = Font(Ttf(fontData))
        val pageStreams = pages(font, content)
        val out = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        fun raw(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        fun obj(body: String) { offsets += out.size(); raw("${offsets.size} 0 obj\n$body\nendobj\n") }
        fun stream(dict: String, data: ByteArray) {
            offsets += out.size()
            raw("${offsets.size} 0 obj\n<< $dict /Length ${data.size} >>\nstream\n")
            out.write(data)
            raw("\nendstream\nendobj\n")
        }
        out.write("%PDF-1.4\n%".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))
        val n = pageStreams.size
        val firstPage = 9
        val kids = (0 until n).joinToString(" ") { "${firstPage + 2 * it} 0 R" }
        val icc = java.util.Base64.getDecoder().decode(SRGB_ICC)
        val xmpBytes = xmp(meta, PRODUCER).toByteArray(Charsets.UTF_8)
        val fontName = font.ttf.name
        obj("<< /Type /Catalog /Pages 2 0 R /Metadata 3 0 R /Lang ${pdfText(meta.lang)} /OutputIntents [<< /Type /OutputIntent " +
            "/S /GTS_PDFA1 /OutputConditionIdentifier (sRGB IEC61966-2.1) /Info (sRGB IEC61966-2.1) /DestOutputProfile 4 0 R >>] >>")
        obj("<< /Type /Pages /Kids [$kids] /Count $n >>")
        stream("/Type /Metadata /Subtype /XML", xmpBytes)
        stream("/N 3", icc)
        val cid = firstPage + 2 * n
        obj("<< /Type /Font /Subtype /Type0 /BaseFont /$fontName /Encoding /Identity-H /DescendantFonts [$cid 0 R] " +
            "/ToUnicode ${cid + 1} 0 R >>")
        val t = font.ttf
        obj("<< /Type /FontDescriptor /FontName /$fontName /Flags 32 /FontBBox [${t.bbox.joinToString(" ")}] /ItalicAngle 0 " +
            "/Ascent ${t.ascent} /Descent ${t.descent} /CapHeight ${t.capHeight} /StemV 80 /FontFile2 7 0 R >>")
        stream("/Length1 ${fontData.size} /Filter /FlateDecode", deflate(fontData))
        obj("<< /Title ${pdfText(meta.title)} /Author ${pdfText(meta.author)} /Subject ${pdfText(meta.subject)} " +
            "/Keywords ${pdfText(meta.keywords)} /Creator ${pdfText(PRODUCER)} /Producer ${pdfText(PRODUCER)} " +
            "/CreationDate (${pdfDate(meta.created)}) /ModDate (${pdfDate(meta.created)}) >>")
        pageStreams.forEachIndexed { i, s ->
            obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 5 0 R >> >> " +
                "/Contents ${firstPage + 2 * i + 1} 0 R >>")
            stream("/Filter /FlateDecode", deflate(s.toByteArray(Charsets.ISO_8859_1)))
        }
        obj("<< /Type /Font /Subtype /CIDFontType2 /BaseFont /$fontName /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) " +
            "/Supplement 0 >> /FontDescriptor 6 0 R /DW 1000 /W [${font.widthsArray()}] /CIDToGIDMap /Identity >>")
        stream("/Filter /FlateDecode", deflate(font.toUnicode()))
        val xref = out.size()
        val id = hex(MessageDigest.getInstance("MD5").digest(xmpBytes + pageStreams.joinToString("").toByteArray(Charsets.ISO_8859_1)))
        raw("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { raw(it.toString().padStart(10, '0') + " 00000 n \n") }
        raw("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R /Info 8 0 R /ID [<$id> <$id>] >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    /** Fachsystem-Dokument als PDF/A (Stichwörter: Dokumentart, Datum, Fall-/Patientennummer). */
    fun document(doc: Fachsystem.Doc, p: Fachsystem.Patient, fontData: ByteArray,
                 zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): ByteArray {
        val date = Fachsystem.dateText(doc.createdAt, zone)
        val meta = buildList {
            add("Datum" to "$date, ${Fachsystem.timeText(doc.createdAt, zone)} Uhr")
            val person = listOf(p.id.trim(), listOf(p.lastName.trim(), p.firstName.trim()).filter { it.isNotEmpty() }.joinToString(", "))
                .filter { it.isNotEmpty() }.joinToString(" ")
            if (person.isNotEmpty()) add("Patient/Klient" to person)
            if (doc.participants.isNotEmpty()) add("Teilnehmende" to doc.participants.joinToString(", "))
            if (doc.author.isNotEmpty()) add("Verfasst von" to doc.author)
            if (doc.organization.isNotEmpty()) add("Einrichtung" to doc.organization)
        }
        val keywords = listOfNotNull("Dokumentart=${doc.kind.label}", "Datum=$date",
            p.id.trim().takeIf { it.isNotEmpty() }?.let { "Fall=$it" }, "Entwurf").joinToString("; ")
        return write(
            Content(doc.kind.label, doc.title, meta, doc.sections.map { it.title to it.text },
                "Entwurf aus Protokoll KI – vor Freigabe prüfen · Seite {0} von {1}"),
            Meta("${doc.kind.label}: ${doc.title}", doc.author.ifEmpty { doc.organization.ifEmpty { PRODUCER } },
                "${doc.kind.label} vom $date", keywords, Fachsystem.isoDateTime(doc.createdAt, zone)),
            fontData,
        )
    }

    /** sRGB-Ausgabeprofil (ICC v2, 456 Bytes, „sRGB-v2-micro“ aus Compact-ICC-Profiles, CC0). */
    const val SRGB_ICC = "AAAByGxjbXMCEAAAbW50clJHQiBYWVogB+IAAwAUAAkADgAdYWNzcE1TRlQAAAAAc2F3c2N0cmwAAAAAAAAAAAAAAAAAAPbWAAEAAAAA0y1oYW5knZEAPUCAsD1AdCyBnqUijgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJZGVzYwAAAPAAAABfY3BydAAAAQwAAAAMd3RwdAAAARgAAAAUclhZWgAAASwAAAAUZ1hZWgAAAUAAAAAUYlhZWgAAAVQAAAAUclRSQwAAAWgAAABgZ1RSQwAAAWgAAABgYlRSQwAAAWgAAABgZGVzYwAAAAAAAAAFdVJHQgAAAAAAAAAAAAAAAHRleHQAAAAAQ0MwAFhZWiAAAAAAAADzVAABAAAAARbJWFlaIAAAAAAAAG+gAAA48gAAA49YWVogAAAAAAAAYpYAALeJAAAY2lhZWiAAAAAAAAAkoAAAD4UAALbEY3VydgAAAAAAAAAqAAAAfAD4AZwCdQODBMkGTggSChgMYg70Ec8U9hhqHC4gQySsKWoufjPrObM/1kZXTTZUdlwXZB1shnVWfo2ILJI2nKunjLLbvpnKx9dl5Hfx+f//"
}
