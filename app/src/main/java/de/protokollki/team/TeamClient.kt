package de.protokollki.team

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * HTTPS zum Hausserver der Einrichtung mit festgelegtem Zertifikat (SHA-256-Fingerabdruck aus der Einladung),
 * keine fremde Cloud, kein Push-Dienst.
 */
class TeamClient(private val m: TeamMembership) : TeamTransport {
    override fun sync(since: Int) = request(m.urls, m.fingerprint, m.token, "GET", "$API/${m.teamId}/sync?since=$since", null)

    override fun put(rid: String, blob: String, base: Int) =
        request(m.urls, m.fingerprint, m.token, "PUT", "$API/${m.teamId}/records/$rid", JSONObject().put("blob", blob).put("base", base))

    fun invite(role: String, hours: Int = 72) =
        request(m.urls, m.fingerprint, m.token, "POST", "$API/${m.teamId}/invite", JSONObject().put("role", role).put("hours", hours))

    /** Selbst austreten (Zugang wird auf dem Hausserver gesperrt) */
    fun leave() = request(m.urls, m.fingerprint, m.token, "POST", "$API/${m.teamId}/members/${m.memberId}/remove", JSONObject())

    companion object {
        const val API = "/api/v1/team"
        /** Größte angenommene Antwort des Hausservers (L10: vorher ohne Grenze gelesen) */
        const val MAX_RESPONSE = 64 * 1024 * 1024

        fun join(inv: TeamInvite): TeamMembership {
            if (inv.fingerprint.isEmpty())
                throw TeamException(400, "Dieser Link ist für den Browser. Bitte den QR-Code „für die App“ verwenden.")
            val (code, res) = request(inv.urls, inv.fingerprint, "", "POST", "$API/${inv.teamId}/join", JSONObject().put("code", inv.code))
            if (code != 200 || !res.has("token")) throw TeamException(code, res.optString("error").ifEmpty { "Beitritt fehlgeschlagen" })
            return TeamMembership(inv.urls, inv.fingerprint, inv.teamId, inv.key, res.getString("memberId"), res.getString("token"),
                res.optString("role", "edit"), inv.name)
        }

        private class Pinned(private val fp: String) : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("nicht unterstützt")
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("kein Zertifikat")
                val hex = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).joinToString("") { "%02x".format(it) }
                if (fp.isEmpty() || !MessageDigest.isEqual(hex.toByteArray(), fp.lowercase().toByteArray()))
                    throw CertificateException("Zertifikat des Hausservers stimmt nicht")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        internal fun readLimited(input: java.io.InputStream, max: Int = MAX_RESPONSE): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > max) throw TeamException(507, "Antwort des Hausservers zu groß")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        /** Anfrage an die erste erreichbare Adresse */
        fun request(urls: List<String>, fingerprint: String, token: String, method: String, path: String, body: JSONObject?): Pair<Int, JSONObject> {
            var last: Exception = java.io.IOException("Hausserver nicht erreichbar")
            for (base in urls) {
                try {
                    val conn = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
                    if (conn !is HttpsURLConnection) throw TeamException(400, "Nur verschlüsselte Verbindungen erlaubt")
                    val ctx = SSLContext.getInstance("TLS")
                    ctx.init(null, arrayOf(Pinned(fingerprint)), null)
                    conn.sslSocketFactory = ctx.socketFactory
                    conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }   // Prüfung über den Fingerabdruck
                    try {
                        conn.requestMethod = method
                        conn.connectTimeout = 5000
                        conn.readTimeout = 20_000
                        if (token.isNotEmpty()) conn.setRequestProperty("X-Team-Token", token)
                        if (body != null) {
                            val data = body.toString().toByteArray()
                            conn.doOutput = true
                            conn.setRequestProperty("Content-Type", "application/json")
                            conn.setFixedLengthStreamingMode(data.size)
                            conn.outputStream.use { it.write(data) }
                        }
                        val code = conn.responseCode
                        val raw = (if (code >= 400) conn.errorStream else conn.inputStream)?.use { readLimited(it) } ?: ByteArray(0)
                        return code to (runCatching { JSONObject(String(raw)) }.getOrDefault(JSONObject()))
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: TeamException) {
                    throw e
                } catch (e: Exception) {
                    last = e
                }
            }
            throw last
        }
    }
}
