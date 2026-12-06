package de.protokollki.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPolicyTest {
    @Test
    fun permanentCodes_noRetry_butOverloadIsRetried() {
        for (c in listOf(401, 403, 404, 410)) assertTrue("$c endgültig", c in DownloadPolicy.PERMANENT)
        // Überlastung oder Serverfehler: nicht endgültig (Download wird wiederholt)
        for (c in listOf(429, 500, 502, 503, 504)) assertFalse("$c vorübergehend", c in DownloadPolicy.PERMANENT)
    }

    @Test
    fun retryAfter_secondsCappedAt60s_invalidIsZero() {
        assertEquals(0L, DownloadPolicy.retryAfterMs(null))
        assertEquals(0L, DownloadPolicy.retryAfterMs(""))
        assertEquals(0L, DownloadPolicy.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertEquals(0L, DownloadPolicy.retryAfterMs("-5"))
        assertEquals(7_000L, DownloadPolicy.retryAfterMs(" 7 "))
        assertEquals(60_000L, DownloadPolicy.retryAfterMs("3600"))
    }

    @Test
    fun truncatedDownload_isDetected_unknownSizeIsAccepted() {
        assertTrue(DownloadPolicy.truncated(999, 1000))
        assertFalse(DownloadPolicy.truncated(1000, 1000))
        assertFalse(DownloadPolicy.truncated(5000, -1))
        assertFalse(DownloadPolicy.truncated(0, 0))
    }

    /** Vertriebsreife: Laien sehen keine technischen Meldungen („Unable to resolve host …“), sondern was zu tun ist. */
    @Test
    fun userMessages_areUnderstandable() {
        assertEquals(DownloadPolicy.NO_NETWORK, DownloadPolicy.userMessage(java.net.UnknownHostException("Unable to resolve host \"huggingface.co\"")))
        assertEquals(DownloadPolicy.NO_NETWORK, DownloadPolicy.userMessage(
            IllegalStateException("Download fehlgeschlagen (x)", java.net.SocketTimeoutException("timeout"))))
        assertEquals(DownloadPolicy.NO_NETWORK, DownloadPolicy.userMessage(
            IllegalStateException("Download fehlgeschlagen (Unable to resolve host \"github.com\": No address associated with hostname).")))
        assertEquals(DownloadPolicy.UNAVAILABLE, DownloadPolicy.userMessage(java.io.FileNotFoundException("nicht verfügbar (404): https://x")))
        assertEquals(DiskSpace.FULL_MESSAGE, DownloadPolicy.userMessage(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals("Zu wenig Speicher frei. Benötigt werden etwa 3.2 GB.",
            DownloadPolicy.userMessage(DownloadPolicy.UserMessageException("Zu wenig Speicher frei. Benötigt werden etwa 3.2 GB.")))
        assertEquals(DownloadPolicy.FAILED, DownloadPolicy.userMessage(IllegalStateException("Server antwortet mit 500")))
        assertEquals(DownloadPolicy.FAILED, DownloadPolicy.userMessage(null))
    }

    /** Die Meldungen stehen in allen Oberflächensprachen (Schlüssel = deutscher Text). */
    @Test
    fun userMessages_areTranslated() {
        for (k in listOf(DownloadPolicy.NO_NETWORK, DownloadPolicy.FAILED, DownloadPolicy.UNAVAILABLE, DiskSpace.FULL_MESSAGE)) {
            for (l in Lang.uiLanguages.filter { it != Lang.DE }) {
                assertTrue("$l: $k", de.protokollki.i18n.Texts.has(l, k) && de.protokollki.i18n.Texts.t(l, k) != k)
            }
        }
    }
}
