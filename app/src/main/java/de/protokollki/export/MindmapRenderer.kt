package de.protokollki.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Zeichnet ein [MindmapLayout] auf ein android.graphics.Canvas – für die Compose-Ansicht
 * (nativeCanvas) und den PNG-Export. Textbreiten misst [measure] mit denselben Schriften.
 */
object MindmapRenderer {

    private val regular = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val bold = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    /** Textbreite mit den Schriften des Renderers (für [MindmapLayout.compute]). */
    val measure = TextMeasure { text, size, isBold ->
        synchronized(this) {
            val p = if (isBold) bold else regular
            p.textSize = size
            p.measureText(text)
        }
    }

    fun layout(m: de.protokollki.data.Meeting, twoSided: Boolean = true): MindmapLayout =
        MindmapLayout.compute(MindmapModel.from(m), measure, twoSided)

    /** Zeichnet in Layout-Einheiten; Skalierung/Verschiebung vorher am Canvas setzen. */
    fun draw(canvas: Canvas, layout: MindmapLayout, colors: MindmapColors) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val path = Path()
        for (e in layout.edges) {
            val c = edgeControls(e)
            path.reset()
            path.moveTo(e.x1, e.y1)
            path.cubicTo(c[0], c[1], c[2], c[3], e.x2, e.y2)
            line.color = colors.branchColor(layout, e.branch)
            line.strokeWidth = if (e.thick) 3f else 1.6f
            canvas.drawPath(path, line)
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
        val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
        val rect = RectF()
        for (n in layout.nodes) {
            val (f, s, t) = MindmapSvg.nodeColors(layout, colors, n)
            rect.set(n.x, n.y, n.x + n.w, n.y + n.h)
            fill.color = f
            canvas.drawRoundRect(rect, n.style.radius, n.style.radius, fill)
            if (s != null) {
                stroke.color = s
                canvas.drawRoundRect(rect, n.style.radius, n.style.radius, stroke)
            }
            text.typeface = if (n.style.bold) bold.typeface else regular.typeface
            text.textSize = n.style.textSize
            text.color = t
            text.textAlign = if (n.style.centered) Paint.Align.CENTER else Paint.Align.LEFT
            val tx = if (n.style.centered) n.x + n.w / 2 else n.x + n.style.padX
            n.lines.forEachIndexed { i, l -> canvas.drawText(l, tx, baselineOf(n, i), text) }
        }
    }

    /**
     * Schreibt die Mindmap als PNG (heller Hintergrund). Doppelte Auflösung, höchstens 4096 px
     * Kantenlänge und ~8 Mio. Pixel (≈ 32 MB Speicher), damit auch große Mindmaps sicher gelingen.
     */
    fun writePng(layout: MindmapLayout, file: File, colors: MindmapColors = MindmapColors.LIGHT) {
        val area = layout.width * layout.height
        val scale = min(2f, min(4096f / max(layout.width, layout.height), sqrt(8_000_000f / area)))
        val w = max(1, (layout.width * scale).toInt())
        val h = max(1, (layout.height * scale).toInt())
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bmp)
            c.drawColor(colors.background)
            c.scale(scale, scale)
            draw(c, layout, colors)
            FileOutputStream(file).use { out ->
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IllegalStateException("PNG konnte nicht geschrieben werden")
            }
        } finally {
            bmp.recycle()
        }
    }
}
