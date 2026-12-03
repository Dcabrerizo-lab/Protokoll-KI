package de.protokollki.engine.ocr

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Bild als ARGB-Pixel (Zeile für Zeile), ohne Android-Abhängigkeit. */
class Pixels(val width: Int, val height: Int, val argb: IntArray) {
    init { require(argb.size == width * height) { "Pixelzahl passt nicht" } }
}

/**
 * Die beiden ONNX-Modelle der Texterkennung (PaddleOCR PP-OCRv6 tiny, Apache-2.0).
 * [detect]: Eingang [1, 3, h, w] → Wahrscheinlichkeitskarte [h × w] (Text ja/nein je Pixel).
 * [recognize]: Eingang [1, 3, 48, w] → Logits [T × C] je Spalte (C = Zeichen + Leerzeichen + Leerzeichen-CTC).
 */
interface OcrModels {
    fun detect(input: FloatArray, h: Int, w: Int): FloatArray
    fun recognize(input: FloatArray, w: Int): Pair<FloatArray, Int>   // Logits, C
}

/**
 * Texterkennung auf Fotos (Tafel, Flipchart, Dokument), vollständig auf dem Gerät. Ablauf wie die
 * PaddleOCR-Referenz, vereinfacht: Textflächen finden (DB-Karte, Zusammenhangsflächen), je Fläche die
 * Schräglage schätzen und die Zeile gerade herausschneiden, Zeile lesen (CTC), in Lesereihenfolge bringen.
 * Gemessen am Python-Prototyp (scratch, gleiche Schritte): synthetische, geneigte und unscharfe Tafelbilder
 * mit Umlauten fehlerfrei.
 */
object OcrPipeline {
    const val DET_LIMIT = 960
    const val REC_H = 48
    private const val THRESH = 0.2f
    private const val BOX_THRESH = 0.4f
    private const val UNCLIP = 2.0f
    private const val MIN_CONF = 0.5f
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** Eine gefundene Textzeile im Originalbild: Mitte, Länge entlang der Zeile, Dicke, Steigung. */
    data class Box(val cx: Float, val cy: Float, val length: Float, val thickness: Float, val slope: Float)

    data class Line(val box: Box, val text: String, val confidence: Float)

    /** Erkannter Text in Lesereihenfolge (Zeilen mit „\n“), "" ohne Text. */
    fun run(img: Pixels, models: OcrModels, labels: List<String>, cancelled: () -> Boolean = { false }): String {
        val lines = recognizeLines(img, models, labels, cancelled)
        return order(lines)
    }

    fun recognizeLines(img: Pixels, models: OcrModels, labels: List<String>, cancelled: () -> Boolean = { false }): List<Line> {
        if (img.width < 8 || img.height < 8) return emptyList()
        val (input, nh, nw) = detInput(img, DET_LIMIT)
        val prob = models.detect(input, nh, nw)
        val boxes = boxes(prob, nh, nw, img.width.toFloat() / nw, img.height.toFloat() / nh, img.width, img.height)
        val out = mutableListOf<Line>()
        for (b in boxes) {
            if (cancelled()) break
            val (crop, tw) = crop(img, b)
            val (logits, c) = models.recognize(crop, tw)
            val (text, conf) = ctc(logits, c, labels)
            if (text.isNotBlank() && conf >= MIN_CONF) out += Line(b, text.trim(), conf)
        }
        return out
    }

    // ------------------------------------------------------------------ Vorverarbeitung

    private fun r(p: Int) = (p shr 16) and 0xFF
    private fun g(p: Int) = (p shr 8) and 0xFF
    private fun b(p: Int) = p and 0xFF

    /** Bilinear abtasten (Ränder wiederholt): Kanal 0 = R, 1 = G, 2 = B, Wert 0..255. */
    private fun sample(img: Pixels, x: Float, y: Float, ch: Int): Float {
        val fx = x.coerceIn(0f, (img.width - 1).toFloat())
        val fy = y.coerceIn(0f, (img.height - 1).toFloat())
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(x0 + 1, img.width - 1); val y1 = min(y0 + 1, img.height - 1)
        val ax = fx - x0; val ay = fy - y0
        fun v(px: Int, py: Int): Float {
            val p = img.argb[py * img.width + px]
            return (when (ch) { 0 -> r(p); 1 -> g(p); else -> b(p) }).toFloat()
        }
        val top = v(x0, y0) * (1 - ax) + v(x1, y0) * ax
        val bot = v(x0, y1) * (1 - ax) + v(x1, y1) * ax
        return top * (1 - ay) + bot * ay
    }

    /** Eingang der Erkennung: längste Seite höchstens [limit], Seiten Vielfache von 32, BGR normiert. */
    internal fun detInput(img: Pixels, limit: Int): Triple<FloatArray, Int, Int> {
        val s = min(1f, limit.toFloat() / max(img.width, img.height))
        val nw = max(32, (img.width * s / 32f).roundToInt() * 32)
        val nh = max(32, (img.height * s / 32f).roundToInt() * 32)
        val out = FloatArray(3 * nh * nw)
        val sx = img.width.toFloat() / nw; val sy = img.height.toFloat() / nh
        val plane = nh * nw
        for (y in 0 until nh) {
            val srcY = (y + 0.5f) * sy - 0.5f
            for (x in 0 until nw) {
                val srcX = (x + 0.5f) * sx - 0.5f
                // Kanalreihenfolge BGR wie im Training (Paddle liest Bilder mit OpenCV)
                for (c in 0 until 3) {
                    val v = sample(img, srcX, srcY, 2 - c) / 255f
                    out[c * plane + y * nw + x] = (v - MEAN[c]) / STD[c]
                }
            }
        }
        return Triple(out, nh, nw)
    }

    /**
     * Textflächen aus der Wahrscheinlichkeitskarte: zusammenhängende Pixel über [THRESH] (4er-Nachbarschaft),
     * mittlere Wahrscheinlichkeit mindestens [BOX_THRESH]. Steigung per Ausgleichsgerade über die Pixel,
     * Dicke senkrecht zur Zeile; Fläche vergrößert wie DB-„unclip“ (Fläche × Faktor / Umfang).
     */
    internal fun boxes(prob: FloatArray, h: Int, w: Int, fx: Float, fy: Float, imgW: Int, imgH: Int): List<Box> {
        val label = IntArray(h * w)
        val stack = IntArray(h * w)
        val out = mutableListOf<Box>()
        var id = 0
        for (start in 0 until h * w) {
            if (prob[start] <= THRESH || label[start] != 0) continue
            id++
            var sp = 0
            stack[sp++] = start
            label[start] = id
            var x0 = Int.MAX_VALUE; var x1 = -1; var y0 = Int.MAX_VALUE; var y1 = -1
            var sum = 0.0; var n = 0
            var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
            while (sp > 0) {
                val p = stack[--sp]
                val px = p % w; val py = p / w
                sum += prob[p]; n++
                sx += px; sy += py; sxx += px.toDouble() * px; sxy += px.toDouble() * py
                if (px < x0) x0 = px; if (px > x1) x1 = px
                if (py < y0) y0 = py; if (py > y1) y1 = py
                if (px + 1 < w) { val q = p + 1; if (label[q] == 0 && prob[q] > THRESH) { label[q] = id; stack[sp++] = q } }
                if (px > 0) { val q = p - 1; if (label[q] == 0 && prob[q] > THRESH) { label[q] = id; stack[sp++] = q } }
                if (py + 1 < h) { val q = p + w; if (label[q] == 0 && prob[q] > THRESH) { label[q] = id; stack[sp++] = q } }
                if (py > 0) { val q = p - w; if (label[q] == 0 && prob[q] > THRESH) { label[q] = id; stack[sp++] = q } }
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            if (n < 6 || min(bw, bh) < 3 || sum / n < BOX_THRESH) continue
            val vx = sxx / n - (sx / n) * (sx / n)
            val slope = if (vx > 0) ((sxy / n - (sx / n) * (sy / n)) / vx).toFloat() else 0f
            // Dicke senkrecht zur Zeile (bei Schräglage ist die Box höher als die Zeile)
            val th = max(3f, bh - abs(slope) * bw)
            val d = bw * th * UNCLIP / (2f * (bw + th))
            val cx = (x0 + x1 + 1) / 2f * fx
            val cy = (y0 + y1 + 1) / 2f * fy
            val ang = slope * fy / fx
            val cos = 1f / sqrt(1f + ang * ang)
            val length = ((bw + 2 * d) * fx / cos).coerceAtMost(2f * max(imgW, imgH))
            val thickness = (th + 2 * d) * fy * cos
            out += Box(cx, cy, length, thickness, ang)
        }
        return out
    }

    /** Zeile gerade herausschneiden: Höhe [REC_H], Breite nach Seitenverhältnis; normiert auf -1..1 (BGR). */
    internal fun crop(img: Pixels, box: Box): Pair<FloatArray, Int> {
        val tw = ceil(REC_H * box.length / max(1f, box.thickness)).toInt().coerceIn(16, 3200)
        val norm = 1f / sqrt(1f + box.slope * box.slope)
        val dx = norm; val dy = box.slope * norm          // Richtung der Zeile
        val nx = -dy; val ny = dx                          // senkrecht dazu
        val out = FloatArray(3 * REC_H * tw)
        val plane = REC_H * tw
        for (v in 0 until REC_H) {
            val ov = ((v + 0.5f) / REC_H - 0.5f) * box.thickness
            for (u in 0 until tw) {
                val ou = ((u + 0.5f) / tw - 0.5f) * box.length
                val x = box.cx + ou * dx + ov * nx - 0.5f
                val y = box.cy + ou * dy + ov * ny - 0.5f
                for (c in 0 until 3) {
                    out[c * plane + v * tw + u] = (sample(img, x, y, 2 - c) / 255f - 0.5f) / 0.5f
                }
            }
        }
        return out to tw
    }

    // ------------------------------------------------------------------ Nachverarbeitung

    /** CTC gierig: höchste Klasse je Spalte, Wiederholungen und Leerzeichen-Klasse 0 entfernen. */
    internal fun ctc(logits: FloatArray, classes: Int, labels: List<String>): Pair<String, Float> {
        if (classes <= 0) return "" to 0f
        val t = logits.size / classes
        val sb = StringBuilder()
        var prev = -1
        var confSum = 0f
        var count = 0
        for (i in 0 until t) {
            var best = 0
            var bestV = logits[i * classes]
            for (c in 1 until classes) {
                val v = logits[i * classes + c]
                if (v > bestV) { bestV = v; best = c }
            }
            if (best != prev && best != 0) {
                sb.append(labelOf(best, labels))
                confSum += bestV; count++
            }
            prev = best
        }
        return sb.toString() to (if (count > 0) confSum / count else 0f)
    }

    /** Klasse → Zeichen: 0 = CTC-Leer, 1..n = Wörterbuch, n+1 = Leerzeichen. */
    internal fun labelOf(c: Int, labels: List<String>): String = when {
        c in 1..labels.size -> labels[c - 1]
        c == labels.size + 1 -> " "
        else -> ""
    }

    /** Zeilen nach Höhe gruppieren (gleiche Zeile: Mitten näher als halbe Zeilendicke), dann von links nach rechts. */
    internal fun order(lines: List<Line>): String {
        val sorted = lines.sortedWith(compareBy({ it.box.cy }, { it.box.cx }))
        val rows = mutableListOf<MutableList<Line>>()
        var cy = Float.NaN
        var ch = 0f
        for (l in sorted) {
            if (!cy.isNaN() && abs(l.box.cy - cy) < 0.5f * max(l.box.thickness, ch)) {
                rows.last() += l
            } else {
                rows += mutableListOf(l)
                cy = l.box.cy; ch = l.box.thickness
            }
        }
        return rows.joinToString("\n") { row -> row.sortedBy { it.box.cx - it.box.length / 2 }.joinToString(" ") { it.text } }
    }
}
