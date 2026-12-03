package de.protokollki.export

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/*
 * Minimales WordprocessingML (DOCX) – von Hand geschrieben, ohne Bibliotheken.
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 */

/** XML-Escaping inkl. Entfernen von in XML 1.0 unzulässigen Steuerzeichen. */
internal fun xmlEscape(s: String): String {
    val sb = StringBuilder(s.length + 16)
    for (c in s) {
        when {
            c == '&' -> sb.append("&amp;")
            c == '<' -> sb.append("&lt;")
            c == '>' -> sb.append("&gt;")
            c == '"' -> sb.append("&quot;")
            c == '\'' -> sb.append("&apos;")
            c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
            c < ' ' -> {} // unzulässig
            c == '￾' || c == '￿' -> {}
            else -> sb.append(c)
        }
    }
    return sb.toString()
}

internal object DocxWriter {
    private const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val ACCENT = "4F46E5"
    private const val TEXT_WIDTH = 9638 // A4 (11906) minus 2 × 1134 Twips Rand

    /** Eingebettetes Foto: Datei, Endung (jpeg/png), Maße in EMU. */
    internal class Media(val bytes: ByteArray, val ext: String, val cx: Long, val cy: Long)

    fun write(blocks: List<Block>, out: OutputStream) {
        val images = signatureImages(blocks)
        val footer = blocks.filterIsInstance<Block.Approval>().firstOrNull()?.footer.orEmpty()
        val zip = ZipOutputStream(out)
        val media = mutableListOf<Media>()
        val doc = document(blocks, media, images, footer.isNotEmpty())
        put(zip, "[Content_Types].xml", contentTypes(media, images.isNotEmpty(), footer.isNotEmpty()))
        put(zip, "_rels/.rels", rootRels())
        put(zip, "word/_rels/document.xml.rels", documentRels(media, images.size, footer.isNotEmpty()))
        put(zip, "word/document.xml", doc)
        put(zip, "word/styles.xml", styles())
        if (footer.isNotEmpty()) put(zip, "word/footer1.xml", footerXml(footer))
        media.forEachIndexed { i, m ->
            zip.putNextEntry(ZipEntry("word/media/image${i + 1}.${m.ext}"))
            zip.write(m.bytes)
            zip.closeEntry()
        }
        images.forEachIndexed { i, img ->
            zip.putNextEntry(ZipEntry("word/media/unterschrift${i + 1}.png"))
            zip.write(img)
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
    }

    /** Unterschriftsbilder in Reihenfolge des Auftretens (gültige PNGs). */
    internal fun signatureImages(blocks: List<Block>): List<ByteArray> =
        blocks.filterIsInstance<Block.Signatures>().flatMap { it.lines }.mapNotNull { decodePng(it.image) }

    /** Base64-PNG → Bytes; null, wenn leer oder kein PNG. */
    internal fun decodePng(b64: String): ByteArray? {
        if (b64.isEmpty()) return null
        val bytes = runCatching { java.util.Base64.getDecoder().decode(b64) }.getOrNull() ?: return null
        return if (pngSize(bytes) != null) bytes else null
    }

    /** Breite und Höhe aus dem PNG-Kopf (IHDR), null wenn kein PNG. */
    internal fun pngSize(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 24 || b[0] != 0x89.toByte() || b[1] != 'P'.code.toByte() || b[2] != 'N'.code.toByte()) return null
        fun int(o: Int) = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
        val w = int(16)
        val h = int(20)
        return if (w > 0 && h > 0) w to h else null
    }

    /** Pixelmaße aus dem Dateikopf (PNG: IHDR, JPEG: SOF-Marker), null wenn unbekannt. */
    internal fun imageSize(b: ByteArray): Pair<Int, Int>? {
        fun u16(i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        fun u32(i: Int) = (u16(i).toLong() shl 16 or u16(i + 2).toLong()).toInt()
        if (b.size > 24 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte()) {
            return u32(16) to u32(20)
        }
        if (b.size > 4 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) {
            var i = 2
            while (i + 9 < b.size) {
                if (b[i] != 0xFF.toByte()) { i++; continue }
                val marker = b[i + 1].toInt() and 0xFF
                if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) { i += 2; continue }
                val len = u16(i + 2)
                if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                    return u16(i + 7) to u16(i + 5)
                }
                i += 2 + len
            }
        }
        return null
    }

    private const val EMU_PER_TWIP = 635L
    private const val IMAGE_MAX_W = (TEXT_WIDTH - 284) * EMU_PER_TWIP
    private const val IMAGE_MAX_H = 3_240_000L   // 9 cm

    private fun media(file: String?): Media? {
        if (file == null) return null
        val f = java.io.File(file)
        if (!f.exists() || f.length() > 20_000_000) return null
        val bytes = f.readBytes()
        val (w, h) = imageSize(bytes) ?: return null
        if (w <= 0 || h <= 0) return null
        val ext = if (bytes[0] == 0x89.toByte()) "png" else "jpeg"
        // 96 dpi: 9525 EMU je Pixel, auf Textbreite und 9 cm Höhe begrenzt
        val scale = minOf(1.0, IMAGE_MAX_W.toDouble() / (w * 9525L), IMAGE_MAX_H.toDouble() / (h * 9525L))
        return Media(bytes, ext, (w * 9525L * scale).toLong(), (h * 9525L * scale).toLong())
    }

    private fun image(sb: StringBuilder, m: Media, index: Int) {
        val id = index + 1
        sb.append("<w:p><w:pPr><w:keepNext/><w:ind w:left=\"284\"/><w:spacing w:before=\"120\" w:after=\"40\"/></w:pPr><w:r><w:drawing>")
        sb.append("<wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">")
        sb.append("<wp:extent cx=\"").append(m.cx).append("\" cy=\"").append(m.cy).append("\"/>")
        sb.append("<wp:docPr id=\"").append(id).append("\" name=\"Foto ").append(id).append("\"/>")
        sb.append("<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">")
        sb.append("<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
        sb.append("<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
        sb.append("<pic:nvPicPr><pic:cNvPr id=\"").append(id).append("\" name=\"image").append(id).append('.').append(m.ext)
            .append("\"/><pic:cNvPicPr/></pic:nvPicPr>")
        sb.append("<pic:blipFill><a:blip r:embed=\"rIdImg").append(id).append("\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
        sb.append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"").append(m.cx).append("\" cy=\"").append(m.cy)
            .append("\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>")
        sb.append("</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")
    }

    private fun put(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    private fun contentTypes(media: List<Media> = emptyList(), png: Boolean = false, footer: Boolean = false) = XML_HEAD +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        (if (media.any { it.ext == "jpeg" }) "<Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>" else "") +
        (if (png || media.any { it.ext == "png" }) "<Default Extension=\"png\" ContentType=\"image/png\"/>" else "") +
        (if (footer) "<Override PartName=\"/word/footer1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml\"/>" else "") +
        "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
        "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
        "</Types>"

    private fun rootRels() = XML_HEAD +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
        "</Relationships>"

    private fun documentRels(media: List<Media> = emptyList(), images: Int = 0, footer: Boolean = false) = XML_HEAD +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
        media.mapIndexed { i, m ->
            "<Relationship Id=\"rIdImg${i + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/image${i + 1}.${m.ext}\"/>"
        }.joinToString("") +
        (1..images).joinToString("") {
            "<Relationship Id=\"rIdSig$it\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/unterschrift$it.png\"/>"
        } +
        (if (footer) "<Relationship Id=\"rIdFtr1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer\" Target=\"footer1.xml\"/>" else "") +
        "</Relationships>"

    /** Fußzeile mit Freigabevermerk und Prüfsumme. */
    private fun footerXml(text: String) = XML_HEAD +
        "<w:ftr xmlns:w=\"$W_NS\"><w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr>" +
        "<w:r><w:rPr><w:color w:val=\"6B7280\"/><w:sz w:val=\"16\"/><w:szCs w:val=\"16\"/></w:rPr>" +
        "<w:t xml:space=\"preserve\">" + xmlEscape(text) + "</w:t></w:r></w:p></w:ftr>"

    // ------------------------------------------------------------------ document.xml

    internal fun document(
        blocks: List<Block>,
        media: MutableList<Media> = mutableListOf(),
        images: List<ByteArray> = emptyList(),
        footer: Boolean = false,
    ): String {
        val sb = StringBuilder()
        var imageNo = 0
        sb.append(XML_HEAD)
        sb.append("<w:document xmlns:w=\"").append(W_NS)
            .append("\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"")
            .append(" xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"")
        if (images.isNotEmpty()) {
            sb.append(" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"")
            sb.append(" xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"")
        }
        sb.append("><w:body>")
        for (bl in blocks) {
            when (bl) {
                is Block.Title -> {
                    para(sb, "Subtitle", listOf(Run(bl.kind)))
                    para(sb, "Title", listOf(Run(bl.title)))
                }
                is Block.Meta ->
                    para(sb, "Meta", listOf(Run(bl.label + ": ", bold = true), Run(bl.value)))
                Block.Divider -> sb.append(
                    "<w:p><w:pPr><w:pBdr><w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"1\" w:color=\"D1D5DB\"/></w:pBdr>" +
                        "<w:spacing w:after=\"120\"/></w:pPr></w:p>",
                )
                is Block.Heading -> para(sb, "Heading1", listOf(Run(bl.text)))
                is Block.SubHeading -> para(sb, "Heading2", listOf(Run(bl.text)))
                is Block.Paragraph -> para(sb, null, listOf(Run(bl.text)))
                is Block.Bullet -> para(sb, "ListBullet", listOf(Run("•\t"), Run(bl.text)))
                is Block.Numbered -> para(sb, "ListBullet", listOf(Run("${bl.number}.\t"), Run(bl.text)))
                is Block.Table -> table(sb, bl)
                is Block.Utterance -> para(
                    sb, null,
                    (if (bl.marked) listOf(Run("$MARK_SIGN ", bold = true, color = "D97706")) else emptyList()) + listOf(
                        Run(bl.speaker, bold = true, color = ACCENT),
                        Run(" [${bl.time}]: ", color = "6B7280"),
                        Run(bl.text),
                    ),
                )
                is Block.Note -> para(sb, "Note", listOf(Run(bl.text)))
                is Block.Remark -> para(sb, "Remark", listOf(Run(bl.label + ": ", bold = true), Run(bl.text)))
                is Block.Image -> {
                    media(bl.file)?.let { m -> media += m; image(sb, m, media.size - 1) }
                    para(sb, "Caption", listOf(Run(bl.caption)))
                    if (bl.ocr.isNotBlank()) para(sb, "Caption", listOf(Run(bl.ocr)))
                }
                is Block.Signatures -> imageNo = signatures(sb, bl, images, imageNo)
                is Block.Approval -> bl.lines.forEachIndexed { i, l ->
                    para(sb, "Meta", listOf(Run(l, bold = i == 0)))
                }
            }
        }
        sb.append("<w:sectPr>")
        if (footer) sb.append("<w:footerReference w:type=\"default\" r:id=\"rIdFtr1\"/>")
        sb.append("<w:pgSz w:w=\"11906\" w:h=\"16838\"/>")
        sb.append("<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/>")
        sb.append("</w:sectPr>")
        sb.append("</w:body></w:document>")
        return sb.toString()
    }

    private class Run(val text: String, val bold: Boolean = false, val color: String? = null)

    private fun para(sb: StringBuilder, style: String?, runs: List<Run>) {
        sb.append("<w:p>")
        if (style != null) sb.append("<w:pPr><w:pStyle w:val=\"").append(style).append("\"/></w:pPr>")
        runs.forEach { run(sb, it) }
        sb.append("</w:p>")
    }

    private fun run(sb: StringBuilder, r: Run) {
        val lines = r.text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        sb.append("<w:r>")
        if (r.bold || r.color != null) {
            sb.append("<w:rPr>")
            if (r.bold) sb.append("<w:b/><w:bCs/>")
            if (r.color != null) sb.append("<w:color w:val=\"").append(r.color).append("\"/>")
            sb.append("</w:rPr>")
        }
        lines.forEachIndexed { i, line ->
            if (i > 0) sb.append("<w:br/>")
            // Tabulatoren als eigenes Element
            val parts = line.split('\t')
            parts.forEachIndexed { j, part ->
                if (j > 0) sb.append("<w:tab/>")
                if (part.isNotEmpty()) {
                    sb.append("<w:t xml:space=\"preserve\">").append(xmlEscape(part)).append("</w:t>")
                }
            }
        }
        sb.append("</w:r>")
    }

    private fun table(sb: StringBuilder, t: Block.Table) {
        val cols = t.header.size
        val widths = IntArray(cols) { i ->
            (TEXT_WIDTH * (t.weights.getOrElse(i) { 1f / cols })).toInt()
        }
        val border = "w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\""
        sb.append("<w:tbl><w:tblPr>")
        sb.append("<w:tblW w:w=\"").append(widths.sum()).append("\" w:type=\"dxa\"/>")
        sb.append("<w:tblBorders>")
        for (side in listOf("top", "left", "bottom", "right", "insideH", "insideV")) {
            sb.append("<w:").append(side).append(' ').append(border).append("/>")
        }
        sb.append("</w:tblBorders>")
        sb.append("<w:tblLayout w:type=\"fixed\"/>")
        sb.append("<w:tblCellMar><w:top w:w=\"40\" w:type=\"dxa\"/><w:left w:w=\"80\" w:type=\"dxa\"/>")
        sb.append("<w:bottom w:w=\"40\" w:type=\"dxa\"/><w:right w:w=\"80\" w:type=\"dxa\"/></w:tblCellMar>")
        sb.append("<w:tblLook w:val=\"04A0\" w:firstRow=\"1\" w:lastRow=\"0\" w:firstColumn=\"0\" w:lastColumn=\"0\" w:noHBand=\"0\" w:noVBand=\"1\"/>")
        sb.append("</w:tblPr>")
        sb.append("<w:tblGrid>")
        widths.forEach { sb.append("<w:gridCol w:w=\"").append(it).append("\"/>") }
        sb.append("</w:tblGrid>")

        fun row(cells: List<String>, header: Boolean) {
            sb.append("<w:tr>")
            if (header) sb.append("<w:trPr><w:tblHeader/></w:trPr>")
            for (i in 0 until cols) {
                sb.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(widths[i]).append("\" w:type=\"dxa\"/>")
                if (header) sb.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"EEF2FF\"/>")
                sb.append("</w:tcPr>")
                para(sb, "TableText", listOf(Run(cells.getOrElse(i) { "" }, bold = header)))
                sb.append("</w:tc>")
            }
            sb.append("</w:tr>")
        }
        row(t.header, true)
        t.rows.forEach { row(it, false) }
        sb.append("</w:tbl>")
        // Word verlangt nach einer Tabelle einen Absatz vor dem nächsten Element/Ende
        sb.append("<w:p><w:pPr><w:spacing w:after=\"0\"/></w:pPr></w:p>")
    }

    /**
     * Unterschriftsfeld: rahmenlose Tabelle mit zwei Spalten; je Feld Platz zum Unterschreiben,
     * eine Linie (oberer Absatzrahmen), darunter „Ort, Datum“ und die Rolle.
     */
    private fun signatures(sb: StringBuilder, s: Block.Signatures, images: List<ByteArray>, first: Int): Int {
        var next = first
        if (s.lines.isEmpty()) return next
        val gap = 567 // 1 cm
        val col = (TEXT_WIDTH - gap) / 2
        val widths = intArrayOf(col, gap, col)
        sb.append("<w:p><w:pPr><w:spacing w:before=\"360\" w:after=\"0\"/></w:pPr></w:p>")
        sb.append("<w:tbl><w:tblPr>")
        sb.append("<w:tblW w:w=\"").append(widths.sum()).append("\" w:type=\"dxa\"/>")
        sb.append("<w:tblBorders>")
        for (side in listOf("top", "left", "bottom", "right", "insideH", "insideV")) {
            sb.append("<w:").append(side).append(" w:val=\"nil\"/>")
        }
        sb.append("</w:tblBorders>")
        sb.append("<w:tblLayout w:type=\"fixed\"/>")
        sb.append("<w:tblCellMar><w:left w:w=\"0\" w:type=\"dxa\"/><w:right w:w=\"0\" w:type=\"dxa\"/></w:tblCellMar>")
        sb.append("</w:tblPr><w:tblGrid>")
        widths.forEach { sb.append("<w:gridCol w:w=\"").append(it).append("\"/>") }
        sb.append("</w:tblGrid>")
        s.lines.chunked(2).forEach { pair ->
            sb.append("<w:tr><w:trPr><w:cantSplit/></w:trPr>")
            for (i in 0 until 3) {
                sb.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(widths[i]).append("\" w:type=\"dxa\"/></w:tcPr>")
                val line = when (i) {
                    0 -> pair.getOrNull(0)
                    2 -> pair.getOrNull(1)
                    else -> null
                }
                if (line == null) {
                    sb.append("<w:p/>")
                } else if (decodePng(line.image) != null && next < images.size) {
                    // Unterschrift auf dem Bildschirm: Bild über der Linie
                    next++
                    sb.append("<w:p><w:pPr><w:keepNext/><w:spacing w:before=\"120\" w:after=\"0\"/></w:pPr>")
                    drawing(sb, next, images[next - 1])
                    sb.append("</w:p>")
                    sb.append("<w:p><w:pPr><w:keepNext/><w:pBdr><w:top w:val=\"single\" w:sz=\"6\" w:space=\"2\" w:color=\"374151\"/></w:pBdr>")
                    sb.append("<w:spacing w:after=\"0\"/></w:pPr>")
                    sb.append("<w:r><w:rPr><w:color w:val=\"6B7280\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/></w:rPr>")
                    sb.append("<w:t xml:space=\"preserve\">").append(xmlEscape(line.signed.ifEmpty { s.placeDate })).append("</w:t></w:r></w:p>")
                    para(sb, "TableText", listOf(Run(line.label, bold = true)))
                } else {
                    // Platz zum Unterschreiben
                    sb.append("<w:p><w:pPr><w:keepNext/><w:spacing w:before=\"720\" w:after=\"0\"/></w:pPr></w:p>")
                    sb.append("<w:p><w:pPr><w:keepNext/><w:pBdr><w:top w:val=\"single\" w:sz=\"6\" w:space=\"2\" w:color=\"374151\"/></w:pBdr>")
                    sb.append("<w:spacing w:after=\"0\"/></w:pPr>")
                    sb.append("<w:r><w:rPr><w:color w:val=\"6B7280\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/></w:rPr>")
                    sb.append("<w:t xml:space=\"preserve\">").append(xmlEscape(s.placeDate)).append("</w:t></w:r></w:p>")
                    para(sb, "TableText", listOf(Run(line.label, bold = true)))
                }
                sb.append("</w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl>")
        sb.append("<w:p><w:pPr><w:spacing w:after=\"0\"/></w:pPr></w:p>")
        return next
    }

    /** Eingebettetes Bild Nr. [no] (höchstens 5 × 1,6 cm, Seitenverhältnis bleibt). */
    private fun drawing(sb: StringBuilder, no: Int, png: ByteArray) {
        val (w, h) = pngSize(png) ?: return
        val maxW = 1_800_000L   // EMU, 5 cm
        val maxH = 576_000L     // 1,6 cm
        var cx = maxW
        var cy = cx * h / w
        if (cy > maxH) { cy = maxH; cx = cy * w / h }
        sb.append("<w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">")
        sb.append("<wp:extent cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/>")
        sb.append("<wp:docPr id=\"").append(1000 + no).append("\" name=\"Unterschrift ").append(no).append("\"/>")
        sb.append("<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic>")
        sb.append("<pic:nvPicPr><pic:cNvPr id=\"").append(1000 + no).append("\" name=\"unterschrift").append(no).append(".png\"/><pic:cNvPicPr/></pic:nvPicPr>")
        sb.append("<pic:blipFill><a:blip r:embed=\"rIdSig").append(no).append("\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
        sb.append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/></a:xfrm>")
        sb.append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>")
        sb.append("</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>")
    }

    // ------------------------------------------------------------------ styles.xml

    private fun styles(): String {
        fun pStyle(
            id: String, name: String, pPr: String = "", rPr: String = "", builtIn: Boolean = true,
        ) = "<w:style w:type=\"paragraph\"" + (if (!builtIn) " w:customStyle=\"1\"" else "") +
            " w:styleId=\"$id\"><w:name w:val=\"$name\"/><w:basedOn w:val=\"Normal\"/>" +
            "<w:next w:val=\"Normal\"/><w:qFormat/>" +
            (if (pPr.isNotEmpty()) "<w:pPr>$pPr</w:pPr>" else "") +
            (if (rPr.isNotEmpty()) "<w:rPr>$rPr</w:rPr>" else "") +
            "</w:style>"

        return XML_HEAD +
            "<w:styles xmlns:w=\"$W_NS\">" +
            "<w:docDefaults><w:rPrDefault><w:rPr>" +
            "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Calibri\" w:cs=\"Calibri\"/>" +
            "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/><w:lang w:val=\"de-DE\" w:eastAsia=\"de-DE\" w:bidi=\"ar-SA\"/>" +
            "</w:rPr></w:rPrDefault>" +
            "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\" w:line=\"276\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault>" +
            "</w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
            pStyle(
                "Title", "Title",
                pPr = "<w:spacing w:after=\"160\"/>",
                rPr = "<w:b/><w:bCs/><w:color w:val=\"111827\"/><w:sz w:val=\"40\"/><w:szCs w:val=\"40\"/>",
            ) +
            pStyle(
                "Subtitle", "Subtitle",
                pPr = "<w:spacing w:after=\"40\"/>",
                rPr = "<w:b/><w:bCs/><w:color w:val=\"$ACCENT\"/><w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/>",
            ) +
            pStyle(
                "Heading1", "heading 1",
                pPr = "<w:keepNext/><w:keepLines/><w:spacing w:before=\"320\" w:after=\"120\"/><w:outlineLvl w:val=\"0\"/>",
                rPr = "<w:b/><w:bCs/><w:color w:val=\"$ACCENT\"/><w:sz w:val=\"28\"/><w:szCs w:val=\"28\"/>",
            ) +
            pStyle(
                "Heading2", "heading 2",
                pPr = "<w:keepNext/><w:keepLines/><w:spacing w:before=\"200\" w:after=\"60\"/><w:outlineLvl w:val=\"1\"/>",
                rPr = "<w:b/><w:bCs/><w:color w:val=\"1F2937\"/><w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/>",
            ) +
            pStyle(
                "ListBullet", "List Bullet",
                pPr = "<w:tabs><w:tab w:val=\"left\" w:pos=\"360\"/></w:tabs>" +
                    "<w:spacing w:after=\"60\"/><w:ind w:left=\"360\" w:hanging=\"360\"/>",
            ) +
            pStyle(
                "Meta", "Meta", builtIn = false,
                pPr = "<w:spacing w:after=\"20\"/>",
                rPr = "<w:color w:val=\"374151\"/>",
            ) +
            pStyle("TableText", "Table Text", builtIn = false, pPr = "<w:spacing w:after=\"0\"/>") +
            pStyle(
                "Remark", "Remark", builtIn = false,
                pPr = "<w:spacing w:after=\"60\"/><w:ind w:left=\"284\"/>",
                rPr = "<w:color w:val=\"374151\"/>",
            ) +
            pStyle(
                "Caption", "caption",
                pPr = "<w:spacing w:after=\"60\"/><w:ind w:left=\"284\"/>",
                rPr = "<w:i/><w:iCs/><w:color w:val=\"6B7280\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/>",
            ) +
            pStyle(
                "Note", "Note", builtIn = false,
                pPr = "<w:spacing w:before=\"480\"/>",
                rPr = "<w:i/><w:iCs/><w:color w:val=\"6B7280\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/>",
            ) +
            "</w:styles>"
    }
}
