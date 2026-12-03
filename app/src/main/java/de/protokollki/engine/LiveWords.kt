package de.protokollki.engine

import de.protokollki.audio.Audio16k
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Ergebnisse der Live-Mitschrift (Spracherkennung schon während der Aufnahme), je Fenster in
 * `live-words.json` neben der Aufnahme. Die spätere Verarbeitung übernimmt ein Fenster nur, wenn es
 * genau dasselbe ist wie im regulären Lauf: gleiche Grenzen, gleiches Audio (Prüfsumme) und gleiche
 * (gerasterte) Verstärkung. Sonst wird es wie bisher neu erkannt – das Ergebnis ist identisch.
 * Reine Logik, ohne android.*.
 */
object LiveWords {
    const val FILE_NAME = "live-words.json"

    /** Kennung des Modells, mit dem Live-Fenster erkannt werden (anderes Modell → Fenster ungültig). */
    const val PARAKEET_MODEL = "parakeet-tdt-0.6b-v3-int8"
    private const val VERSION = 1

    /** Grenzen gelten als gleich bis auf eine Millisekunde (Rundung beim Speichern). */
    private const val BOUND_TOLERANCE = 0.001f

    /** Ein erkanntes Fenster [start, end) (Sekunden), mit der verwendeten Verstärkung und Prüfsumme des Audios. */
    data class Window(
        val start: Float,
        val end: Float,
        val gain: Float,
        val hash: Long,
        val words: List<TokenAlign.Word>,
    )

    /** Inhalt der Datei; [model] = Spracherkennungsmodell, mit dem erkannt wurde. */
    data class Data(val model: String, val windows: List<Window>)

    /**
     * Gleiche Verstärkung? Die Verarbeitung rastert sie ([AudioLevel.rasterGain]), daher muss sie exakt
     * übereinstimmen: Parakeet ist nicht pegelunabhängig – schon 0,5 dB Unterschied änderten auf den
     * Testszenarien einzelne Wörter („Einzug“/„Ein Zug“). So bleibt das Ergebnis identisch.
     */
    fun gainMatches(a: Float, b: Float): Boolean = abs(a - b) <= 1e-4f * maxOf(abs(a), abs(b), 1f)

    /** Prüfsumme (FNV-1a, 64 bit) über die Samples eines Fensters, vor der Verstärkung. */
    fun hash(samples: FloatArray): Long {
        var h = -0x340d631b7bdddcdbL   // 0xcbf29ce484222325
        for (v in samples) {
            val bits = java.lang.Float.floatToRawIntBits(v)
            for (k in 0 until 4) {
                h = h xor ((bits ushr (8 * k)) and 0xFF).toLong()
                h *= 0x100000001b3L
            }
        }
        return h
    }

    /** true, wenn [w] das reguläre Fenster [start, end) mit Verstärkung [gain] und Prüfsumme [hash] ersetzen darf. */
    fun matches(w: Window, start: Float, end: Float, gain: Float, hash: Long): Boolean =
        abs(w.start - start) <= BOUND_TOLERANCE && abs(w.end - end) <= BOUND_TOLERANCE &&
            w.hash == hash && gainMatches(w.gain, gain)

    /** Schneller Zugriff auf die Live-Fenster nach Beginn. */
    class Lookup(data: Data) {
        private val byStart = data.windows.associateBy { key(it.start) }

        val size: Int get() = byStart.size

        fun find(start: Float, end: Float, gain: Float, hash: Long): Window? {
            for (k in key(start) - 1..key(start) + 1) {
                val w = byStart[k] ?: continue
                if (matches(w, start, end, gain, hash)) return w
            }
            return null
        }

        /**
         * Fenster mit diesen Grenzen, gleich mit welcher Verstärkung (nur für den Vorlauf, [LlmVorlauf]: dort
         * zählt die beste Schätzung; die Verarbeitung nimmt weiter nur exakt passende Fenster).
         */
        fun findBounds(start: Float, end: Float): Window? {
            for (k in key(start) - 1..key(start) + 1) {
                val w = byStart[k] ?: continue
                if (abs(w.start - start) <= BOUND_TOLERANCE && abs(w.end - end) <= BOUND_TOLERANCE) return w
            }
            return null
        }

        private fun key(t: Float) = Math.round(t * 1000.0)
    }

    // ------------------------------------------------------------------ Planung während der Aufnahme

    /**
     * Pegel je 25-ms-Rahmen der wachsenden Aufnahme, fortlaufend nachgeführt. [gain] rechnet exakt wie
     * [AudioLevel.gain] + [AudioLevel.rasterGain] über den bisherigen Teil – nach dem Aufnahmeende also genau
     * die Verstärkung der Verarbeitung. Zusatzspeicher: ein Float je Rahmen (2 h ≈ 1,2 MB).
     */
    class LevelTracker {
        private var rms = FloatArray(16_384)
        var frames = 0
            private set

        fun update(audio: Audio16k) {
            val avail = audio.size / AudioLevel.FRAME
            while (frames < avail) {
                val n = minOf(4096, avail - frames)
                if (rms.size < frames + n) rms = rms.copyOf(maxOf(rms.size * 2, frames + n))
                val block = audio.floats(frames * AudioLevel.FRAME, (frames + n) * AudioLevel.FRAME)
                for (k in 0 until n) rms[frames + k] = AudioLevel.frameRms(block, k * AudioLevel.FRAME)
                frames += n
            }
        }

        fun gain(): Float = AudioLevel.rasterGain(AudioLevel.gainFromFrameRms(rms, frames))
    }

    /**
     * Wählt das nächste Fenster der Live-Mitschrift – genau wie [TokenAlign.windows] über die fertige
     * Aufnahme: während der Aufnahme nur Fenster, deren Ende schon endgültig feststeht ([TokenAlign.cutReady]),
     * nach dem Ende ([finished], [audio] = ganze Aufnahme) auch das letzte. Gibt es nichts Neues, wird das
     * älteste Fenster nachgeholt, dessen Verstärkung von der aktuellen abweicht.
     */
    class Planner(private val stableSamples: Int = 60 * 16000) {
        val windows = mutableListOf<Window>()
        var nextStart = 0f
            private set
        private var lastGain: Float? = null
        private var gainSince = 0

        /** [redo] = Index des neu zu erkennenden Fensters, -1 für ein neues Fenster. */
        data class Job(val start: Float, val end: Float, val redo: Int)

        fun next(audio: Audio16k, finished: Boolean, gain: Float): Job? {
            val size = audio.size
            val totalSec = size / 16000f
            val quietest = { a: Float, b: Float -> TokenAlign.quietestPoint(audio, a, b) }
            if ((!finished && TokenAlign.cutReady(nextStart, size)) || (finished && totalSec - nextStart > TokenAlign.WINDOW_MAX)) {
                return Job(nextStart, TokenAlign.nextCut(nextStart, quietest = quietest), -1)
            }
            if (finished && totalSec - nextStart > 0.05f) return Job(nextStart, totalSec, -1)
            // Während der Aufnahme erst nachholen, wenn die Verstärkung eine Minute lang stabil war
            // (schwankt sie an einer Rastergrenze, würde sonst ständig hin und her erkannt)
            if (lastGain == null || !gainMatches(lastGain!!, gain)) { lastGain = gain; gainSince = size }
            if (!finished && size - gainSince < stableSamples) return null
            val redo = windows.indexOfFirst { !gainMatches(it.gain, gain) }
            return if (redo >= 0) Job(windows[redo].start, windows[redo].end, redo) else null
        }

        fun done(job: Job, w: Window) {
            if (job.redo >= 0) windows[job.redo] = w else { windows += w; nextStart = w.end }
        }
    }

    // ------------------------------------------------------------------ Datei

    fun file(audioFile: String): File = File(File(audioFile).parentFile, FILE_NAME)

    fun toJson(d: Data): String {
        val ws = JSONArray()
        for (w in d.windows) {
            val words = JSONArray()
            for (x in w.words) {
                // Float → Double → Text → Double → Float ist verlustfrei
                words.put(JSONArray().put(x.text).put(x.start.toDouble()).put(x.end.toDouble()))
            }
            ws.put(JSONObject()
                .put("start", w.start.toDouble())
                .put("end", w.end.toDouble())
                .put("gain", w.gain.toDouble())
                .put("hash", w.hash.toString())
                .put("words", words))
        }
        return JSONObject().put("version", VERSION).put("model", d.model).put("windows", ws).toString()
    }

    /** null bei unlesbarer, fremder oder veralteter Datei (dann wird alles neu erkannt). */
    fun fromJson(text: String): Data? = try {
        val o = JSONObject(text)
        if (o.optInt("version") != VERSION) null else {
            val arr = o.getJSONArray("windows")
            val windows = (0 until arr.length()).map { i ->
                val w = arr.getJSONObject(i)
                val ja = w.getJSONArray("words")
                val words = (0 until ja.length()).map { k ->
                    val x = ja.getJSONArray(k)
                    TokenAlign.Word(x.getString(0), x.getDouble(1).toFloat(), x.getDouble(2).toFloat())
                }
                Window(w.getDouble("start").toFloat(), w.getDouble("end").toFloat(),
                    w.getDouble("gain").toFloat(), w.getString("hash").toLong(), words)
            }
            Data(o.getString("model"), windows)
        }
    } catch (e: Exception) {
        null
    }

    /** Lädt die Live-Fenster zu [audioFile], nur wenn sie mit [model] erkannt wurden. */
    fun load(audioFile: String, model: String): Data? {
        val f = file(audioFile)
        if (!f.isFile) return null
        val d = runCatching { fromJson(f.readText()) }.getOrNull() ?: return null
        return if (d.model == model) d else null
    }

    /**
     * Speichert atomar (Hilfsdatei + Umbenennen): ein Absturz hinterlässt nie eine halbe Datei. Legt keinen
     * Ordner an – ist die Besprechung inzwischen gelöscht, wird nichts geschrieben (false).
     */
    fun save(audioFile: String, d: Data): Boolean {
        val f = file(audioFile)
        val dir = f.parentFile ?: return false
        if (!dir.isDirectory) return false
        val tmp = File(dir, "$FILE_NAME.tmp")
        return try {
            tmp.writeText(toJson(d))
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
            true
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    fun delete(audioFile: String) {
        val f = file(audioFile)
        f.delete()
        File(f.parentFile, "$FILE_NAME.tmp").delete()
    }
}
