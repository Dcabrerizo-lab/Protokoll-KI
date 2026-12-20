package de.protokollki.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Zwischenstand der Verarbeitung, damit ein Abbruch durch Android (Akkusparen, Neustart, Speichermangel) nicht
 * die ganze Arbeit kostet (V1, 20.12.2026). Gespeichert wird das Ergebnis der Sprechererkennung in
 * `sprecher-zwischenstand.json` neben der Aufnahme; die schon erkannten Textfenster landen in der Datei der
 * Live-Mitschrift ([LiveWords]), die der nächste Lauf ohnehin übernimmt. Beim Fortsetzen gilt der Stand nur,
 * wenn alles gleich ist ([key]: dieselbe Aufnahme, dieselbe Sprecherzahl, dasselbe Modellpaket, dieselbe
 * Sprache) – das Ergebnis ist dann identisch zum Lauf ohne Abbruch. Nach dem Transkribieren wird die Datei
 * gelöscht. Reine Logik und Dateizugriff, ohne android.*.
 */
object ResumeCheckpoint {
    const val FILE_NAME = "sprecher-zwischenstand.json"
    private const val VERSION = 1

    fun file(audioFile: String): File = File(File(audioFile).parentFile, FILE_NAME)

    /**
     * Schlüssel des Zwischenstands. Ändert sich die Aufnahme (Größe, Zeitpunkt), die erwartete Sprecherzahl,
     * die Teilnehmerzahl (Obergrenze der Sprecher), das Modellpaket oder die Sprache, wird neu gerechnet.
     */
    fun key(audioFile: String, expectedSpeakers: Int, participantCount: Int, modelSet: String, language: String): String {
        val f = File(audioFile)
        return listOf(f.length(), f.lastModified(), expectedSpeakers, participantCount, modelSet, language).joinToString("|")
    }

    fun toJson(key: String, turns: List<Transcriber.Turn>): String {
        val arr = JSONArray()
        for (t in turns) arr.put(JSONArray().put(t.start.toDouble()).put(t.end.toDouble()).put(t.speaker))
        return JSONObject().put("version", VERSION).put("key", key).put("turns", arr).toString()
    }

    /** null bei fremdem Schlüssel, alter Fassung oder unlesbarer Datei (dann wird neu gerechnet). */
    fun fromJson(text: String, key: String): List<Transcriber.Turn>? = try {
        val o = JSONObject(text)
        if (o.optInt("version") != VERSION || o.optString("key") != key) null else {
            val arr = o.getJSONArray("turns")
            (0 until arr.length()).map { i ->
                val t = arr.getJSONArray(i)
                Transcriber.Turn(t.getDouble(0).toFloat(), t.getDouble(1).toFloat(), t.getInt(2))
            }.takeIf { turns -> turns.all { it.end >= it.start && it.start >= 0f && it.speaker >= 0 } }
        }
    } catch (e: Exception) {
        null
    }

    fun loadTurns(audioFile: String, key: String): List<Transcriber.Turn>? {
        val f = file(audioFile)
        if (!f.isFile) return null
        return runCatching { fromJson(f.readText(), key) }.getOrNull()
    }

    /** Atomar (Hilfsdatei + Umbenennen); legt keinen Ordner an (Besprechung inzwischen gelöscht → false). */
    fun saveTurns(audioFile: String, key: String, turns: List<Transcriber.Turn>): Boolean {
        val f = file(audioFile)
        val dir = f.parentFile ?: return false
        if (!dir.isDirectory) return false
        val tmp = File(dir, "$FILE_NAME.tmp")
        return try {
            tmp.writeText(toJson(key, turns))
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

    /**
     * Sammelt die im regulären Lauf neu erkannten Textfenster und schreibt sie zusammen mit den Fenstern der
     * Live-Mitschrift spätestens alle [everyMs] in deren Datei. Ein abgebrochener Lauf verliert so höchstens die
     * letzten Sekunden; der nächste Lauf übernimmt die Fenster über [LiveWords.Lookup] (gleiche Grenzen, gleiches
     * Audio, gleiche Verstärkung → gleiches Ergebnis).
     */
    class WindowSaver(
        private val audioFile: String,
        existing: List<LiveWords.Window>,
        private val everyMs: Long = 15_000L,
        private val now: () -> Long = System::currentTimeMillis,
        private val write: (String, LiveWords.Data) -> Boolean = LiveWords::save,
    ) {
        private val windows = existing.associateBy { k(it.start) }.toMutableMap()
        private var lastWrite = now()
        private var dirty = false
        var writes = 0
            private set

        @Synchronized
        fun add(w: LiveWords.Window) {
            windows[k(w.start)] = w
            dirty = true
            if (now() - lastWrite >= everyMs) flush()
        }

        @Synchronized
        fun flush() {
            if (!dirty) return
            if (write(audioFile, LiveWords.Data(LiveWords.PARAKEET_MODEL, windows.values.sortedBy { it.start }))) writes++
            dirty = false
            lastWrite = now()
        }

        @Synchronized
        fun snapshot(): List<LiveWords.Window> = windows.values.sortedBy { it.start }

        private fun k(t: Float) = Math.round(t * 1000.0)
    }
}
