package de.protokollki.export

import android.content.Context
import de.protokollki.data.DecisionRegister
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Beschlussregister als PDF, Word oder CSV (wie pc/pkpc/beschluesse.py: export). */
object DecisionExport {

    enum class Format(val ext: String, val mime: String) {
        PDF("pdf", "application/pdf"),
        DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        CSV("csv", "text/csv"),
    }

    internal fun blocks(entries: List<DecisionRegister.Entry>, organization: String, today: LocalDate): List<Block> = buildList {
        add(Block.Title("Übersicht", "Beschlussregister"))
        if (organization.isNotBlank()) add(Block.Meta("Einrichtung", organization.trim()))
        add(Block.Meta("Stand", today.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))))
        add(Block.Meta("Beschlüsse", entries.size.toString()))
        add(Block.Table(
            listOf("Datum", "Besprechung", "Beschluss", "Abstimmung", "Frist", "Status"),
            DecisionRegister.rows(entries).map { r ->
                listOf(r[0], r[1], "${r[3]}. ${r[4]}", listOf(r[5], r[6]).filter { it.isNotEmpty() }.joinToString(" – "), r[7], r[8])
            },
            listOf(0.12f, 0.18f, 0.38f, 0.14f, 0.09f, 0.09f),
        ))
    }

    /** Schreibt das Register in cacheDir/exports/ (zum Teilen über [Exporter.shareFile]). */
    fun write(context: Context, entries: List<DecisionRegister.Entry>, format: Format, organization: String): File {
        val today = LocalDate.now()
        val file = File(Exporter.exportDir(context), "Beschlussregister $today.${format.ext}")
        when (format) {
            Format.CSV -> file.writeText(DecisionRegister.csv(entries), Charsets.UTF_8)
            Format.DOCX -> file.outputStream().use { DocxWriter.write(blocks(entries, organization, today), it) }
            Format.PDF -> ProtocolPdf.write(blocks(entries, organization, today), "Beschlussregister", file)
        }
        return file
    }
}
