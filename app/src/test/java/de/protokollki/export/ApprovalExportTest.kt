package de.protokollki.export

import de.protokollki.data.Freigabe
import de.protokollki.data.Meeting
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.SignatureEntry
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import de.protokollki.engine.Lang
import de.protokollki.data.MeetingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.TimeZone
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Export freigegebener Protokolle: Unterschriftsbilder, Freigabevermerk mit Prüfsumme, Fußzeile. */
class ApprovalExportTest {
    private val utc = TimeZone.getTimeZone("UTC")

    /** Gültiges PNG 60 × 20 (Graustufen) ohne Bildbibliothek: Signatur, IHDR, IDAT (zlib), IEND. */
    private val png: String = run {
        val out = ByteArrayOutputStream()
        fun chunk(type: String, data: ByteArray) {
            val t = type.toByteArray(Charsets.US_ASCII)
            val len = data.size
            out.write(byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte()))
            out.write(t); out.write(data)
            val crc = java.util.zip.CRC32().apply { update(t); update(data) }.value
            out.write(byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte()))
        }
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        chunk("IHDR", byteArrayOf(0, 0, 0, 60, 0, 0, 0, 20, 8, 0, 0, 0, 0))
        val raw = ByteArray(20 * 61) { if (it % 61 == 0) 0 else 0xFF.toByte() }
        val z = ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(z).use { it.write(raw) }
        chunk("IDAT", z.toByteArray())
        chunk("IEND", ByteArray(0))
        Base64.getEncoder().encodeToString(out.toByteArray())
    }

    private val meeting = Meeting(
        id = "f", title = "Sitzung", createdAt = 0L, audioFile = "", status = MeetingStatus.DONE,
        template = ProtocolTemplate.GREMIENSITZUNG, chair = "Anna Schmidt", minuteTaker = "Ben Kurz",
        summary = Summary("Kurz.", listOf(Topic("Haushalt", listOf("beschlossen"))), listOf("Haushalt beschlossen")),
        tasks = listOf(TaskItem("Veröffentlichen", "Ben Kurz", "offen", id = "t1")),
    )
    private val roles = Freigabe.roles(meeting.template.signatures)

    private fun approved(m: Meeting = meeting): Meeting {
        var x = Freigabe.sign(m, SignatureEntry("Vorsitz", "Anna Schmidt", 86_400_000L, png, "Berlin"), "Anna", 1L)
        x = Freigabe.sign(x, SignatureEntry("Protokollführung", "Ben Kurz", 86_400_000L, png, "Berlin"), "Ben", 2L)
        return Freigabe.approve(x, Freigabe.roles(m.templateChoice.signatures), "Anna Schmidt", 90_000_000L)
    }

    @Test
    fun draftHasNoApprovalBlock() {
        val blocks = buildBlocks(meeting, utc)
        assertNull(blocks.filterIsInstance<Block.Approval>().firstOrNull())
        val sig = blocks.filterIsInstance<Block.Signatures>().single()
        assertTrue(sig.lines.all { it.image.isEmpty() && it.signed.isEmpty() })
    }

    @Test
    fun approvedShowsSignaturesNoteAndHash() {
        val a = approved()
        val blocks = buildBlocks(a, utc)
        val sig = blocks.filterIsInstance<Block.Signatures>().single()
        assertEquals(listOf("Vorsitz", "Protokollführung"), sig.lines.map { it.role })
        assertTrue(sig.lines.all { it.image == png })
        assertEquals("Berlin, 02.01.1970", sig.lines[0].signed)
        assertEquals("Anna Schmidt", sig.lines[0].name)
        val ap = blocks.filterIsInstance<Block.Approval>().single()
        assertEquals("Freigegeben am 02.01.1970, 01:00 Uhr durch Anna Schmidt.", ap.lines[0])
        assertEquals("Prüfsumme (SHA-256): ${a.approval.contentHash}", ap.lines[1])
        assertTrue(ap.footer.contains(Freigabe.shortHash(a.approval.contentHash)))
        assertTrue("Vermerk vor dem Hinweis", blocks.indexOf(ap) == blocks.size - 2)

        val text = renderPlainText(blocks)
        assertTrue(text.contains("[unterschrieben]"))
        assertTrue(text.contains(a.approval.contentHash))
        assertFalse("Linie nur ohne Unterschrift", text.contains(SIGNATURE_LINE))
        assertTrue(renderMarkdown(blocks).contains(a.approval.contentHash))
    }

    @Test
    fun englishExportTranslatesNote() {
        val a = approved(meeting.copy(language = "en"))
        val ap = buildBlocks(a, utc).filterIsInstance<Block.Approval>().single()
        assertTrue(ap.lines[0], ap.lines[0].startsWith("Approved on"))
        assertTrue(renderPlainText(buildBlocks(a, utc)).contains("[signed]"))
        assertEquals(Lang.EN, a.lang)
    }

    @Test
    fun generalTemplateGetsSignatureBlockOnlyWhenSigned() {
        val general = meeting.copy(template = ProtocolTemplate.ALLGEMEIN)
        assertTrue(buildBlocks(general, utc).none { it is Block.Signatures })
        val a = approved(general)
        val sig = buildBlocks(a, utc).filterIsInstance<Block.Signatures>().single()
        assertEquals("Unterschrift ohne Rolle der Vorlage als „Unterschrift“", listOf("Protokollführung", "Unterschrift"), sig.lines.map { it.role })
    }

    @Test
    fun changedAfterApprovalIsMarkedAsDraft_andPcSignatureShown() {
        val a = approved()
        val changed = a.copy(summary = a.summary.copy(overview = "Nachträglich geändert"))
        val ap = buildBlocks(changed, utc).filterIsInstance<Block.Approval>().single()
        assertEquals(listOf("Entwurf (geändert nach Freigabe)"), ap.lines)
        // am PC freigegeben: eine Unterschrift in approval.signature
        val pc = meeting.copy(approval = de.protokollki.data.Approval(de.protokollki.data.ApprovalStatus.FREIGEGEBEN, "Clara", 86_400_000L,
            Freigabe.contentHash(meeting), png))
        val lines = buildBlocks(pc, utc).filterIsInstance<Block.Signatures>().single().lines
        assertEquals(SignatureLine("Unterschrift", "Clara", png, "02.01.1970"), lines.last())
    }

    @Test
    fun docxEmbedsImagesAndFooter() {
        val blocks = buildBlocks(approved(), utc)
        val out = ByteArrayOutputStream()
        DocxWriter.write(blocks, out)
        val names = mutableListOf<String>()
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                names += e.name
                val bytes = zip.readBytes()
                if (e.name.endsWith(".xml") || e.name.endsWith(".rels")) factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
                else assertEquals(0x89.toByte(), bytes[0])
            }
        }
        assertTrue(names.containsAll(listOf("word/media/unterschrift1.png", "word/media/unterschrift2.png", "word/footer1.xml")))
        val doc = DocxWriter.document(blocks, images = DocxWriter.signatureImages(blocks), footer = true)
        assertTrue(doc.contains("r:embed=\"rIdSig1\""))
        assertTrue(doc.contains("r:embed=\"rIdSig2\""))
        assertTrue(doc.contains("<w:footerReference w:type=\"default\" r:id=\"rIdFtr1\"/>"))
        assertTrue(doc.contains("Berlin, 02.01.1970"))
        assertEquals(60 to 20, DocxWriter.pngSize(Base64.getDecoder().decode(png)))
        assertNull(DocxWriter.decodePng("kein png"))
    }

    @Test
    fun docxWithoutApprovalUnchanged() {
        val blocks = buildBlocks(meeting, utc)
        val doc = DocxWriter.document(blocks)
        assertFalse(doc.contains("rIdSig"))
        assertFalse(doc.contains("footerReference"))
        assertEquals(roles.size, 2)
    }
}
