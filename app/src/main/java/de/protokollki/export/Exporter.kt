package de.protokollki.export

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.content.FileProvider
import de.protokollki.data.AppSettings
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingVersion
import de.protokollki.i18n.Texts
import de.protokollki.i18n.tr
import de.protokollki.engine.MindMap
import de.protokollki.privacy.RedactionChoice
import de.protokollki.privacy.Redactor
import java.io.File
import java.io.FileOutputStream

enum class ExportFormat(val label: String, val ext: String, val mime: String) {
    PDF("PDF", "pdf", "application/pdf"),
    DOCX("Word", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    MARKDOWN("Markdown", "md", "text/markdown"),
    TEXT("Text", "txt", "text/plain"),
}

/** Weitere Exporte neben dem Protokoll: Untertitel, Kalender, Mindmap. */
enum class ExtraFormat(val label: String, val ext: String, val mime: String, val suffix: String) {
    SRT("Untertitel (SRT)", "srt", "application/x-subrip", ""),
    VTT("Untertitel (WebVTT)", "vtt", "text/vtt", ""),
    ICS("Fristen & Termine (Kalender)", "ics", "text/calendar", "-Termine"),
    MINDMAP_PNG("Mindmap (Bild, PNG)", "png", "image/png", "-Mindmap"),
    MINDMAP_SVG("Mindmap (SVG)", "svg", "image/svg+xml", "-Mindmap");

    /** Gibt es für diese Besprechung etwas zu exportieren? */
    fun available(m: Meeting): Boolean = when (this) {
        SRT, VTT -> Subtitles.available(m)
        ICS -> CalendarIcs.available(m)
        MINDMAP_PNG, MINDMAP_SVG -> !MindmapModel.from(m).isEmpty
    }
}

/**
 * Exportiert Protokolle als PDF, Word, Markdown oder Text nach cacheDir/exports/ und teilt sie
 * über den FileProvider. [export] und [share] arbeiten synchron (PDF bei langen Wortprotokollen
 * ggf. einige hundert ms) – idealerweise aus einem Hintergrund-Thread aufrufen.
 */
object Exporter {

    /** Namenszusatz anonymisierter Exporte. */
    const val ANONYMIZED_SUFFIX = "-anonymisiert"

    /**
     * Schreibt das Protokoll in cacheDir/exports/. Mit [anonymized] wird vorher
     * [Redactor.redact] angewandt (Begriffe der Besprechung + eigene Begriffe aus den
     * Einstellungen); der Dateiname wird dann aus dem geschwärzten Titel gebildet und
     * erhält den Zusatz „-anonymisiert“.
     */
    fun export(context: Context, m: Meeting, f: ExportFormat, anonymized: Boolean = false): File =
        writeExport(context, prepare(m, anonymized), f, anonymized)

    /** Namenszusatz bei „Geschwärzt exportieren“ (wie REDACTED_SUFFIX am PC). */
    const val REDACTED_SUFFIX = " (geschwärzt)"

    /**
     * „Geschwärzt exportieren“: Protokoll mit der Auswahl aus der Vorschau ([choice]) schwärzen. Dateiname
     * aus dem geschwärzten Titel mit Zusatz „ (geschwärzt)“; Fotos und Unterschriftsbilder fehlen.
     */
    fun exportRedacted(context: Context, m: Meeting, f: ExportFormat, choice: RedactionChoice): File =
        writeExport(context, prepare(m, choice), f, true, REDACTED_SUFFIX)

    fun shareRedacted(context: Context, m: Meeting, f: ExportFormat, choice: RedactionChoice) {
        val src = prepare(m, choice)
        val file = writeExport(context, src, f, true, REDACTED_SUFFIX)
        shareFile(context, file, f.mime, src.title, tr("Protokoll teilen"))
    }

    private fun writeExport(
        context: Context, src: Meeting, f: ExportFormat, anonymized: Boolean,
        suffix: String = ANONYMIZED_SUFFIX,
    ): File {
        val dir = exportDir(context)
        cleanup(dir)
        val baseName = sanitizeFileName(src.title) + if (anonymized) suffix else ""
        val file = File(dir, baseName + "." + f.ext)
        // Fotos lassen sich nicht schwärzen: im anonymisierten Export nur die (geschwärzte) Beschriftung
        val blocks = buildBlocks(src, organization = AppSettings.state.value.organization, photoFile = { n ->
            if (anonymized) null else de.protokollki.data.MeetingNotes.imageFile(src.id, n)?.takeIf { it.exists() }?.path
        }, evidence = de.protokollki.data.SaveOptions.state.value.exportEvidence)
        val tmp = File(dir, file.name + ".tmp")
        try {
            when (f) {
                ExportFormat.PDF -> ProtocolPdf.write(blocks, src.title.ifBlank { Texts.t(src.lang, "Protokoll") }, tmp,
                    Texts.t(src.lang, "Seite {0} von {1}"))
                ExportFormat.DOCX -> FileOutputStream(tmp).use { DocxWriter.write(blocks, it) }
                ExportFormat.MARKDOWN -> tmp.writeText(renderMarkdown(blocks, MindMap.mermaidOrNull(src)), Charsets.UTF_8)
                ExportFormat.TEXT -> tmp.writeText(renderPlainText(blocks), Charsets.UTF_8)
            }
            moveInto(tmp, file)
        } catch (e: Exception) {
            tmp.delete()
            throw IllegalStateException("Export als ${f.label} fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}", e)
        }
        return file
    }

    /**
     * Schreibt Untertitel, Kalender oder Mindmap nach cacheDir/exports/ (optional anonymisiert,
     * wie [export]). Vorher [ExtraFormat.available] prüfen.
     */
    fun exportExtra(context: Context, m: Meeting, f: ExtraFormat, anonymized: Boolean = false): File =
        writeExtra(context, prepare(m, anonymized), f, anonymized)

    private fun writeExtra(context: Context, src: Meeting, f: ExtraFormat, anonymized: Boolean): File {
        val dir = exportDir(context)
        cleanup(dir)
        val baseName = sanitizeFileName(src.title) + f.suffix + if (anonymized) ANONYMIZED_SUFFIX else ""
        val file = File(dir, baseName + "." + f.ext)
        val tmp = File(dir, file.name + ".tmp")
        try {
            when (f) {
                // UTF-8 mit BOM: so erkennen auch ältere Windows-Player die Umlaute
                ExtraFormat.SRT -> tmp.writeText("\uFEFF" + Subtitles.srt(src), Charsets.UTF_8)
                ExtraFormat.VTT -> tmp.writeText(Subtitles.vtt(src), Charsets.UTF_8)
                ExtraFormat.ICS -> tmp.writeText(CalendarIcs.ics(src), Charsets.UTF_8)
                ExtraFormat.MINDMAP_PNG -> MindmapRenderer.writePng(MindmapRenderer.layout(src), tmp)
                ExtraFormat.MINDMAP_SVG -> tmp.writeText(
                    MindmapSvg.render(MindmapRenderer.layout(src), title = src.title), Charsets.UTF_8,
                )
            }
            moveInto(tmp, file)
        } catch (e: Exception) {
            tmp.delete()
            throw IllegalStateException("Export als ${f.label} fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}", e)
        }
        return file
    }

    fun shareExtra(context: Context, m: Meeting, f: ExtraFormat, anonymized: Boolean = false) {
        val src = prepare(m, anonymized)
        val file = writeExtra(context, src, f, anonymized)
        shareFile(context, file, f.mime, src.title, tr("Teilen"))
    }

    /**
     * Schreibt die Aufnahme als M4A oder WAV nach cacheDir/exports/ (Dateiname aus dem Titel,
     * Zusatz „-Aufnahme“). Lange Aufnahmen brauchen einige Sekunden – nur im Hintergrund aufrufen.
     */
    fun exportAudio(
        context: Context,
        m: Meeting,
        f: AudioFormat,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): File {
        if (!AudioExport.available(m)) throw IllegalStateException("Die Aufnahme ist nicht mehr vorhanden.")
        val dir = exportDir(context)
        cleanup(dir)
        val file = File(dir, sanitizeFileName(m.title) + "-Aufnahme." + f.ext)
        val tmp = File(dir, file.name + ".tmp")
        try {
            AudioExport.write(File(m.audioFile), tmp, f, context.cacheDir, progress, cancelled)
            moveInto(tmp, file)
        } catch (e: java.util.concurrent.CancellationException) {
            tmp.delete()
            throw e
        } catch (e: Exception) {
            tmp.delete()
            throw IllegalStateException("Audio-Export fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}", e)
        }
        return file
    }

    fun share(context: Context, m: Meeting, f: ExportFormat, anonymized: Boolean = false) {
        val src = prepare(m, anonymized)
        val file = writeExport(context, src, f, anonymized)
        // Betreff ebenfalls aus dem (ggf. geschwärzten) Titel – sonst stünde der Name doch in der Mail
        shareFile(context, file, f.mime, src.title, tr("Protokoll teilen"))
    }

    /**
     * Schreibt eine weitere Fassung ([MeetingVersion]) als eigenes Dokument nach cacheDir/exports/,
     * z. B. „Teamsitzung (Englisch).docx“ oder „Teamsitzung (Kurzfassung).md“.
     */
    fun exportVersion(context: Context, m: Meeting, v: MeetingVersion, f: ExportFormat): File {
        val dir = exportDir(context)
        cleanup(dir)
        val file = File(dir, versionFileBase(m, v) + "." + f.ext)
        val blocks = versionBlocks(m, v)
        val tmp = File(dir, file.name + ".tmp")
        try {
            when (f) {
                ExportFormat.PDF -> ProtocolPdf.write(blocks, m.title.ifBlank { "Protokoll" }, tmp, "Seite {0} von {1}")
                ExportFormat.DOCX -> FileOutputStream(tmp).use { DocxWriter.write(blocks, it) }
                ExportFormat.MARKDOWN -> tmp.writeText(renderMarkdown(blocks), Charsets.UTF_8)
                ExportFormat.TEXT -> tmp.writeText(renderPlainText(blocks), Charsets.UTF_8)
            }
            moveInto(tmp, file)
        } catch (e: Exception) {
            tmp.delete()
            throw IllegalStateException("Export als ${f.label} fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}", e)
        }
        return file
    }

    fun shareVersion(context: Context, m: Meeting, v: MeetingVersion, f: ExportFormat) {
        val file = exportVersion(context, m, v, f)
        shareFile(context, file, f.mime, "${m.title} – ${de.protokollki.engine.Versions.label(v)}", tr("Teilen"))
    }

    /** Fassung als Klartext (z. B. für die Zwischenablage oder als E-Mail-Text). */
    fun versionPlainText(m: Meeting, v: MeetingVersion): String = renderPlainText(versionBlocks(m, v))

    /** Protokoll als Klartext (z. B. für die Zwischenablage), optional anonymisiert. */
    fun plainText(m: Meeting, anonymized: Boolean = false): String =
        renderPlainText(buildBlocks(prepare(m, anonymized), organization = AppSettings.state.value.organization))

    /**
     * Teilt eine Datei aus cacheDir/exports/ über den FileProvider (z. B. den Datenschutz-Nachweis).
     * Liegt [file] woanders, wird sie vorher dorthin kopiert.
     */
    fun shareFile(context: Context, file: File, mime: String, subject: String, chooserTitle: String = "Teilen") {
        val dir = exportDir(context)
        val shared = if (file.parentFile?.canonicalPath == dir.canonicalPath) file
        else File(dir, file.name).also { file.copyTo(it, overwrite = true) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shared)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TITLE, shared.name)
            clipData = ClipData.newUri(context.contentResolver, shared.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (findActivity(context) == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    /** Export-Ordner (vom FileProvider freigegeben). */
    internal fun exportDir(context: Context): File = File(context.cacheDir, "exports").apply { mkdirs() }

    /** Fertige temporäre Datei an ihren Zielort bringen (überschreibt). */
    internal fun moveInto(tmp: File, file: File) {
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun prepare(m: Meeting, anonymized: Boolean): Meeting =
        if (!anonymized) m else prepare(m, RedactionChoice(extra = AppSettings.state.value.customTerms))

    /** Geschwärzte Kopie für den Export (auch Ort, Leitung, Protokollführung und Einwilligung, siehe Redactor). */
    private fun prepare(m: Meeting, choice: RedactionChoice): Meeting {
        val redacted = Redactor.redact(m, choice)
        val r = Redactor.textRedactor(m, choice)
        // Unterschriften: Namen geschwärzt, keine Bilder (der Freigabevermerk mit Prüfsumme bleibt)
        val a = m.approval
        val approval = a.copy(by = r(a.by), signature = "",
            signatures = a.signatures.map { it.copy(name = r(it.name), place = r(it.place), image = "") })
        return redacted.copy(approval = approval)
    }

    private fun findActivity(context: Context): Activity? {
        var c: Context? = context
        while (c != null) {
            if (c is Activity) return c
            c = (c as? ContextWrapper)?.baseContext
        }
        return null
    }

    /**
     * Alle zum Teilen erzeugten Kopien (PDF, Word, Audio …) entfernen. Aufgerufen, wenn eine Besprechung gelöscht
     * wird (von Hand oder per Löschfrist) und beim App-Start für Altes: sonst überlebten Kopien die Löschung.
     */
    fun clearExports(context: Context, olderThanMs: Long = 0L) {
        val limit = System.currentTimeMillis() - olderThanMs
        File(context.cacheDir, "exports").listFiles()?.forEach { if (it.lastModified() <= limit) it.deleteRecursively() }
    }

    /** Alte Exporte (älter als 1 Tag) entfernen. */
    private fun cleanup(dir: File) {
        val limit = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        dir.listFiles()?.forEach { if (it.lastModified() < limit) it.delete() }
    }
}
