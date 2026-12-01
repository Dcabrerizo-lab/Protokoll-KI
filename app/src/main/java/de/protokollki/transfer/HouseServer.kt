package de.protokollki.transfer

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Optionaler Hausserver (z. B. im Puckenhof): Die Aufnahme wird im eigenen Netz an einen eigenen
 * Server geschickt, der mit großen Modellen auswertet, und das Protokoll kommt zurück.
 * Standard bleibt die Auswertung auf dem Handy. Ist kein Server gekoppelt oder ist er nicht
 * erreichbar, rechnet das Handy wie immer selbst.
 *
 * Sicherheit: HTTPS; das Zertifikat wird nicht über eine Zertifizierungsstelle geprüft, sondern
 * über den beim Koppeln gespeicherten SHA-256-Fingerabdruck. Passt er nicht, wird nichts gesendet.
 * Nach dem Abholen löscht der Server Aufnahme und Ergebnis (Gegenstück: pc/pkpc/hausserver.py).
 */
object HouseServer {

    data class Config(val url: String, val fingerprint: String, val token: String, val name: String,
                      val enabled: Boolean)

    data class PairLink(val url: String, val fingerprint: String, val code: String, val name: String)

    class HouseServerException(message: String) : Exception(message)

    private lateinit var prefs: SharedPreferences
    private val _config = MutableStateFlow<Config?>(null)
    val config: StateFlow<Config?> = _config.asStateFlow()

    /** Kopplungslink, der per QR-Code/Link in die App kam und auf Bestätigung wartet. */
    val pendingLink = MutableStateFlow<String?>(null)

    fun init(context: Context) {
        prefs = context.getSharedPreferences("hausserver", Context.MODE_PRIVATE)
        val url = prefs.getString("url", null)
        _config.value = if (url.isNullOrBlank()) null else Config(
            url, prefs.getString("fingerprint", "") ?: "", prefs.getString("token", "") ?: "",
            prefs.getString("name", "") ?: "", prefs.getBoolean("enabled", true),
        )
    }

    fun parseLink(text: String): PairLink {
        val uri = Uri.parse(text.trim())
        if (uri.scheme != "protokollki" || uri.host != "pair") throw HouseServerException("Das ist kein Kopplungslink von Protokoll KI.")
        val url = uri.getQueryParameter("u").orEmpty()
        val fp = uri.getQueryParameter("f").orEmpty().lowercase()
        if (!url.startsWith("https://") || fp.length != 64) throw HouseServerException("Der Kopplungslink ist unvollständig.")
        return PairLink(url, fp, uri.getQueryParameter("c").orEmpty(), uri.getQueryParameter("n").orEmpty())
    }

    /** Koppelt das Handy mit dem Server aus dem Link (Code steht im Link oder wird eingegeben). */
    fun pair(link: PairLink, code: String = link.code) {
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val res = request(link.url, link.fingerprint, null, "POST", "/api/v1/pair",
            JSONObject().put("code", code.trim()).put("device", device).toString().toByteArray(), "application/json")
        val o = res.json()
        if (res.code != 200) throw HouseServerException(o.optString("error", "Kopplung fehlgeschlagen (${res.code})"))
        val cfg = Config(link.url, link.fingerprint, o.getString("token"), o.optString("name", link.name), true)
        save(cfg)
    }

    fun setEnabled(enabled: Boolean) { _config.value?.let { save(it.copy(enabled = enabled)) } }

    fun unpair() {
        prefs.edit().clear().apply()
        _config.value = null
    }

    private fun save(c: Config) {
        prefs.edit().putString("url", c.url).putString("fingerprint", c.fingerprint).putString("token", c.token)
            .putString("name", c.name).putBoolean("enabled", c.enabled).apply()
        _config.value = c
    }

    /** Kurze Prüfung, ob der Server im Netz ist und seine KI bereit hat (höchstens wenige Sekunden). */
    fun isReady(): Boolean {
        val c = _config.value?.takeIf { it.enabled } ?: return false
        return runCatching {
            val r = request(c.url, c.fingerprint, null, "GET", "/api/v1/info", null, null, timeoutMs = 3000)
            r.code == 200 && r.json().optJSONObject("model")?.optBoolean("ready") == true
        }.getOrDefault(false)
    }

    /**
     * Wertet die Besprechung auf dem Hausserver aus und übernimmt das Ergebnis.
     * onProgress(Anteil, Text, schreibt Protokoll) -> false bricht ab. Wirft bei Fehlern; der Aufrufer rechnet dann selbst.
     */
    fun process(context: Context, m: Meeting, onProgress: (Float, String, Boolean) -> Boolean): Meeting {
        val c = _config.value?.takeIf { it.enabled } ?: throw HouseServerException("Kein Hausserver gekoppelt")
        val pkg = kotlinx.coroutines.runBlocking { PcTransfer.createPackage(context, m) }
        var job: String? = null
        try {
            onProgress(0.01f, "Sende an Hausserver …", false)
            val up = request(c.url, c.fingerprint, c.token, "POST", "/api/v1/jobs", null, "application/zip",
                upload = pkg, timeoutMs = 600_000)
            if (up.code != 202) throw HouseServerException(up.json().optString("error", "Hausserver lehnt ab (${up.code})"))
            job = up.json().getString("jobId")
            pkg.delete()
            var misses = 0
            while (true) {
                val st = runCatching { request(c.url, c.fingerprint, c.token, "GET", "/api/v1/jobs/$job", null, null) }
                    .getOrElse {
                        if (++misses > 30) throw HouseServerException("Verbindung zum Hausserver verloren")
                        Thread.sleep(2000); continue
                    }
                misses = 0
                val o = st.json()
                if (st.code != 200) throw HouseServerException(o.optString("error", "Hausserver-Fehler ${st.code}"))
                val status = o.optString("status")
                val f = o.optDouble("progress", 0.0).toFloat()
                val pos = o.optInt("queuePosition", 0)
                val text = when {
                    status == "QUEUED" && pos > 0 -> "Hausserver: wartet ($pos. in der Reihe) …"
                    status == "TRANSCRIBING" -> "Hausserver: schreibt mit … ${(f * 100).toInt()} %"
                    status == "SUMMARIZING" -> "Hausserver: erstellt Protokoll …"
                    else -> "Hausserver arbeitet …"
                }
                val overall = if (status == "SUMMARIZING") 0.6f + 0.4f * f else 0.05f + 0.55f * f
                if (!onProgress(overall, text, status == "SUMMARIZING")) throw HouseServerException("Abgebrochen")
                if (status == "DONE") break
                if (status == "ERROR" || status == "GONE") throw HouseServerException(o.optString("error", "Auswertung auf dem Hausserver fehlgeschlagen"))
                Thread.sleep(2000)
            }
            val res = request(c.url, c.fingerprint, c.token, "GET", "/api/v1/jobs/$job/result", null, null, timeoutMs = 120_000)
            if (res.code != 200) throw HouseServerException("Ergebnis nicht abholbar (${res.code})")
            val contents = PcPackage.read(res.body.inputStream()) { /* Audio kommt nicht zurück */ }
            if (contents.meeting.id != m.id) throw HouseServerException("Falsches Ergebnis vom Hausserver")
            val merged = MeetingRepository.update(m.id) { PcPackage.merge(it, contents.meeting) }
                ?: throw HouseServerException("Besprechung wurde inzwischen gelöscht")
            PcTransfer.applyFollowUps(merged)
            return merged
        } finally {
            pkg.delete()
            if (job != null) runCatching { request(c.url, c.fingerprint, c.token, "DELETE", "/api/v1/jobs/$job", null, null) }
        }
    }

    // ------------------------------------------------------------------ HTTPS mit Fingerabdruck

    private class Response(val code: Int, val body: ByteArray) {
        fun json(): JSONObject = runCatching { JSONObject(String(body)) }.getOrDefault(JSONObject())
    }

    private class PinnedTrust(private val fingerprint: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw java.security.cert.CertificateException("nicht unterstützt")

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw java.security.cert.CertificateException("kein Zertifikat")
            val fp = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).joinToString("") { "%02x".format(it) }
            if (!MessageDigest.isEqual(fp.toByteArray(), fingerprint.toByteArray()))
                throw java.security.cert.CertificateException("Zertifikat des Hausservers stimmt nicht")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private fun request(
        base: String, fingerprint: String, token: String?, method: String, path: String,
        body: ByteArray?, contentType: String?, upload: File? = null, timeoutMs: Int = 30_000,
    ): Response {
        val conn = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) {
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf(PinnedTrust(fingerprint)), null)
            conn.sslSocketFactory = ctx.socketFactory
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }  // Prüfung über Fingerabdruck
        } else {
            throw HouseServerException("Nur verschlüsselte Verbindungen erlaubt")
        }
        try {
            conn.requestMethod = method
            conn.connectTimeout = minOf(timeoutMs, 5000)
            conn.readTimeout = timeoutMs
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
            when {
                upload != null -> {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(upload.length())
                    conn.outputStream.use { out -> upload.inputStream().use { it.copyTo(out, 1 shl 16) } }
                }
                body != null -> {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            return Response(code, stream?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            conn.disconnect()
        }
    }
}
