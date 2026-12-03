package de.protokollki.engine.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import org.json.JSONArray
import java.io.File

/** JNI zu ort_ocr.cpp (Bibliothek pkfach, ONNX Runtime aus dem sherpa-onnx-Paket). */
object OcrNative {
    @Volatile private var ready = false

    @Synchronized
    fun init() {
        if (ready) return
        System.loadLibrary("onnxruntime")
        System.loadLibrary("pkfach")
        nativeInit("")?.let { throw IllegalStateException(it) }
        ready = true
    }

    external fun nativeInit(libPath: String): String?
    external fun nativeOpen(path: String, threads: Int): Long
    external fun nativeClose(handle: Long)
    external fun nativeRun(handle: Long, input: FloatArray, shape: LongArray): FloatArray?
}

/**
 * Texterkennung auf Fotos, vollständig auf dem Gerät: PP-OCRv6 tiny (Apache-2.0, ~6 MB, liegt in der App
 * unter assets/ocr) über die ONNX Runtime, die die Spracherkennung ohnehin mitbringt. Keine Google-Dienste,
 * kein Download, nichts verlässt das Gerät.
 */
object PhotoOcr {
    private const val MAX_SIDE = 1600
    private const val MODEL_VERSION = "ppocrv6-tiny"

    private fun modelDir(context: Context): File {
        // Ordnername mit Modellstand: ein neues Modell in einer späteren Version wird neu entpackt
        val dir = File(context.filesDir, "ocr/$MODEL_VERSION").apply { mkdirs() }
        for (name in listOf("det.onnx", "rec.onnx", "dict.json")) {
            val f = File(dir, name)
            if (!f.exists() || f.length() == 0L) {
                val tmp = File(dir, "$name.tmp")
                context.assets.open("ocr/$name").use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                tmp.renameTo(f)
            }
        }
        return dir
    }

    /** Foto laden: auf höchstens [MAX_SIDE] verkleinern und nach EXIF drehen. */
    fun loadBitmap(file: File, maxSide: Int = MAX_SIDE): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val rotation = runCatching {
            when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        if (rotation == 0f && scale >= 1f) return bmp
        val m = Matrix().apply { postScale(scale, scale); postRotate(rotation) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
    }

    /** Erkannter Text des Fotos ("" ohne Text). Läuft einige Sekunden: nicht im Hauptthread aufrufen. */
    fun recognize(context: Context, photo: File, cancelled: () -> Boolean = { false }): String {
        val bmp = loadBitmap(photo) ?: return ""
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val pixels = Pixels(bmp.width, bmp.height, px)
        bmp.recycle()
        OcrNative.init()
        val dir = modelDir(context)
        val labels = JSONArray(File(dir, "dict.json").readText()).let { a -> (0 until a.length()).map { a.getString(it) } }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val det = OcrNative.nativeOpen(File(dir, "det.onnx").path, threads)
        val rec = OcrNative.nativeOpen(File(dir, "rec.onnx").path, threads)
        try {
            val models = object : OcrModels {
                override fun detect(input: FloatArray, h: Int, w: Int): FloatArray {
                    val r = OcrNative.nativeRun(det, input, longArrayOf(1, 3, h.toLong(), w.toLong())) ?: return FloatArray(h * w)
                    val dims = r[0].toInt()
                    return r.copyOfRange(1 + dims, r.size)
                }
                override fun recognize(input: FloatArray, w: Int): Pair<FloatArray, Int> {
                    val r = OcrNative.nativeRun(rec, input, longArrayOf(1, 3, OcrPipeline.REC_H.toLong(), w.toLong()))
                        ?: return FloatArray(0) to 1
                    val dims = r[0].toInt()
                    val classes = r[dims].toInt()   // letzte Dimension
                    return r.copyOfRange(1 + dims, r.size) to classes
                }
            }
            return OcrPipeline.run(pixels, models, labels, cancelled)
        } finally {
            if (det != 0L) OcrNative.nativeClose(det)
            if (rec != 0L) OcrNative.nativeClose(rec)
        }
    }
}
