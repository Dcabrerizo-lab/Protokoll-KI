package de.protokollki.engine.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OcrPipelineTest {
    private val labels = listOf("a", "b", "c")

    private fun logits(vararg best: Int, classes: Int = 5): FloatArray {
        val out = FloatArray(best.size * classes) { 0.01f }
        best.forEachIndexed { t, c -> out[t * classes + c] = 0.9f }
        return out
    }

    @Test fun `ctc entfernt wiederholungen und leerzeichen klasse`() {
        // 0 = leer, 1..3 = a b c, 4 = Leerzeichen
        val (text, conf) = OcrPipeline.ctc(logits(1, 1, 0, 1, 2, 4, 3, 3, 0), 5, labels)
        assertEquals("aab c", text)
        assertEquals(0.9f, conf, 1e-4f)
        assertEquals("" to 0f, OcrPipeline.ctc(FloatArray(0), 0, labels))
        assertEquals("", OcrPipeline.ctc(logits(0, 0), 5, labels).first)
    }

    @Test fun `klassen werden zeichen zugeordnet`() {
        assertEquals("", OcrPipeline.labelOf(0, labels))
        assertEquals("a", OcrPipeline.labelOf(1, labels))
        assertEquals("c", OcrPipeline.labelOf(3, labels))
        assertEquals(" ", OcrPipeline.labelOf(4, labels))
        assertEquals("", OcrPipeline.labelOf(9, labels))
    }

    @Test fun `zeilen in lesereihenfolge`() {
        fun line(cx: Float, cy: Float, len: Float, text: String) =
            OcrPipeline.Line(OcrPipeline.Box(cx, cy, len, 20f, 0f), text, 0.9f)
        val text = OcrPipeline.order(listOf(
            line(300f, 102f, 100f, "Montag"),
            line(100f, 40f, 120f, "Umzug"),
            line(100f, 100f, 120f, "Möbel"),
            line(280f, 44f, 80f, "14.12."),
        ))
        assertEquals("Umzug 14.12.\nMöbel Montag", text)
        assertEquals("", OcrPipeline.order(emptyList()))
    }

    @Test fun `textflaechen aus der wahrscheinlichkeitskarte`() {
        val w = 64; val h = 32
        val prob = FloatArray(w * h)
        // waagerechte Zeile x 8..55, y 10..15
        for (y in 10..15) for (x in 8..55) prob[y * w + x] = 0.9f
        // einzelne schwache Fläche: wird verworfen
        for (y in 25..28) for (x in 2..6) prob[y * w + x] = 0.3f
        val boxes = OcrPipeline.boxes(prob, h, w, 2f, 2f, w * 2, h * 2)
        assertEquals(1, boxes.size)
        val b = boxes[0]
        assertEquals(64f, b.cx, 1f)     // Mitte (8+56)/2 × 2
        assertEquals(26f, b.cy, 1f)     // (10+16)/2 × 2
        assertTrue(abs(b.slope) < 0.01f)
        assertTrue("länger als die Fläche (unclip): ${b.length}", b.length > 96f)
        assertTrue(b.thickness > 12f)
    }

    @Test fun `schraege zeile wird erkannt`() {
        val w = 96; val h = 64
        val prob = FloatArray(w * h)
        for (x in 10..85) {
            val y0 = 20 + (x - 10) / 4
            for (y in y0 until y0 + 5) prob[y * w + x] = 0.8f
        }
        val b = OcrPipeline.boxes(prob, h, w, 1f, 1f, w, h).single()
        assertEquals(0.25f, b.slope, 0.03f)
        assertTrue(b.thickness < 20f)
    }

    @Test fun `ganzer ablauf mit gefaelschten modellen`() {
        // Bild 64×32: dunkle Zeile in der Mitte; Erkennung liefert immer „ab“
        val img = Pixels(64, 32, IntArray(64 * 32) { i -> if ((i / 64) in 12..19 && (i % 64) in 8..55) 0xFF000000.toInt() else -1 })
        val models = object : OcrModels {
            var calls = 0
            override fun detect(input: FloatArray, h: Int, w: Int): FloatArray {
                assertEquals(3 * h * w, input.size)
                assertEquals(0, h % 32); assertEquals(0, w % 32)
                // dunkle Pixel (normiert negativ) gelten als Text
                return FloatArray(h * w) { if (input[it] < -1f) 0.9f else 0f }
            }
            override fun recognize(input: FloatArray, w: Int): Pair<FloatArray, Int> {
                calls++
                assertEquals(3 * OcrPipeline.REC_H * w, input.size)
                return logits(1, 0, 2) to 5
            }
        }
        assertEquals("ab", OcrPipeline.run(img, models, labels))
        assertEquals(1, models.calls)
        assertEquals("", OcrPipeline.run(Pixels(4, 4, IntArray(16)), models, labels))
    }
}
