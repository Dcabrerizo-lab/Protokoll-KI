package de.protokollki.engine

/**
 * Regeln für den Modell-Download (ohne android.*, per JVM-Unit-Test prüfbar): welche Antworten
 * endgültig sind, wie lange bei Überlastung gewartet wird und wann eine Datei abgeschnitten ist.
 */
object DownloadPolicy {
    /** Endgültig nicht verfügbar: erneut versuchen hilft nicht (Spiegel → gleich das Archiv laden). */
    val PERMANENT = setOf(401, 403, 404, 410)

    /** Höchste Wartezeit, die ein überlasteter Server (429/503, Retry-After) erzwingen kann. */
    const val MAX_SERVER_WAIT_MS = 60_000L

    /** Retry-After in Sekunden (Datumsangaben werden ignoriert) → Millisekunden, höchstens [MAX_SERVER_WAIT_MS]. */
    fun retryAfterMs(header: String?): Long {
        val s = header?.trim()?.toLongOrNull() ?: return 0L
        return (s.coerceAtLeast(0L) * 1000L).coerceAtMost(MAX_SERVER_WAIT_MS)
    }

    /** true, wenn weniger als die angekündigte Größe ankam ([size] ≤ 0: Größe unbekannt, nicht prüfbar). */
    fun truncated(got: Long, size: Long): Boolean = size > 0 && got < size
}
