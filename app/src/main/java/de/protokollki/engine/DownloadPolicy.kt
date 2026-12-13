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

    const val NO_NETWORK =
        "Keine Internetverbindung. Bitte WLAN einschalten und erneut versuchen – der Download setzt dort fort, wo er unterbrochen wurde."
    const val FAILED =
        "Download fehlgeschlagen. Bitte WLAN prüfen und erneut versuchen – der Download setzt dort fort, wo er unterbrochen wurde."
    const val UNAVAILABLE =
        "Die Modelle sind gerade nicht erreichbar. Bitte später erneut versuchen. Bleibt es so: Einstellungen → Über die App → Absturzbericht senden."

    /** Prüfsumme einer geladenen Modelldatei falsch, auch nach einem zweiten Versuch (M5). */
    const val CORRUPT =
        "Eine heruntergeladene KI-Datei war beschädigt und wurde gelöscht. Bitte „Erneut versuchen“ tippen, am besten im WLAN. Bleibt es so: Einstellungen → Über die App → Absturzbericht senden."

    /**
     * Anzeigetext (deutscher Schlüssel der Übersetzungstabellen) für einen fehlgeschlagenen Download – statt technischer
     * Meldungen wie „Unable to resolve host …“. Speicher voll → [DiskSpace.FULL_MESSAGE]; eigene, schon übersetzte
     * Meldungen ([UserMessageException], z. B. „Zu wenig Speicher frei …“) bleiben.
     */
    fun userMessage(e: Throwable?): String {
        if (DiskSpace.isDiskFull(e)) return DiskSpace.FULL_MESSAGE
        if (e is UserMessageException) return e.message.orEmpty()
        var t = e
        var depth = 0
        while (t != null && depth++ < 10) {
            if (t is java.net.UnknownHostException || t is java.net.ConnectException ||
                t is java.net.NoRouteToHostException || t is java.net.SocketTimeoutException ||
                t is javax.net.ssl.SSLException
            ) return NO_NETWORK
            if (t is java.io.FileNotFoundException) return UNAVAILABLE
            t = t.cause
        }
        val m = e?.message.orEmpty()
        return when {
            m.contains("Unable to resolve host") || m.contains("No address associated") || m.contains("failed to connect") ||
                m.contains("Network is unreachable") || m.contains("timeout", ignoreCase = true) ||
                m.contains("timed out", ignoreCase = true) -> NO_NETWORK
            else -> FAILED
        }
    }

    /** Fehler mit fertigem Anzeigetext (schon in der Oberflächensprache). */
    class UserMessageException(message: String) : IllegalStateException(message)
}
