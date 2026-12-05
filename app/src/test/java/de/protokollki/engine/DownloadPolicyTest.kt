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
}
