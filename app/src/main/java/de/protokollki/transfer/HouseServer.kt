package de.protokollki.transfer

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.TemplateStore
import de.protokollki.data.orgTemplatesFromJson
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

    /** urls: alle Adressen des Servers (Hausnetz, VPN für unterwegs), der Reihe nach probiert. */
    /**
     * protectedMode: geschützter Modus (z. B. MAV, Betriebsrat): Ergebnis kommt mit einem Schlüssel
     * verschlüsselt zurück, den nur dieses Handy kennt; der Server hält nichts auf der Platte.
     * groupProtected: Gerät wurde mit dem Code eines Gremiums gekoppelt, der Modus ist dann immer an.
     */
    data class Config(val urls: List<String>, val fingerprint: String, val token: String, val name: String,
                      val enabled: Boolean, val allowMobile: Boolean = true,
                      val protectedMode: Boolean = false, val groupProtected: Boolean = false,
                      val group: String = "") {
        val url: String get() = urls.first()
        val isProtected: Boolean get() = protectedMode || groupProtected
    }

    data class PairLink(val urls: List<String>, val fingerprint: String, val code: String, val name: String) {
        val url: String get() = urls.first()
    }

    /** Länger soll das Senden nicht dauern; sonst rechnet das Handy selbst (schlechtes Netz unterwegs). */
    private const val MAX_UPLOAD_SEC = 8 * 60
    /** So lange darf die Verbindung nach dem Senden weg sein (Funkloch, WLAN -> Mobilfunk), der Server rechnet weiter. */
    private const val MAX_OFFLINE_MS = 10 * 60_000L

    /** Zuletzt erreichbare Adresse (wird zuerst probiert). */
    @Volatile private var active: String? = null

    class HouseServerException(message: String) : Exception(message)

    private lateinit var prefs: SharedPreferences
    private val _config = MutableStateFlow<Config?>(null)
    val config: StateFlow<Config?> = _config.asStateFlow()

    /** Kopplungslink, der per QR-Code/Link in die App kam und auf Bestätigung wartet. */
    val pendingLink = MutableStateFlow<String?>(null)

    fun init(context: Context) {
        prefs = context.getSharedPreferences("hausserver", Context.MODE_PRIVATE)
        val urls = (prefs.getString("urls", null) ?: prefs.getString("url", null)).orEmpty()
            .split("\n").map { it.trim() }.filter { it.startsWith("https://") }
        _config.value = if (urls.isEmpty()) null else Config(
            urls, prefs.getString("fingerprint", "") ?: "", prefs.getString("token", "") ?: "",
            prefs.getString("name", "") ?: "", prefs.getBoolean("enabled", true), prefs.getBoolean("allowMobile", true),
            prefs.getBoolean("protectedMode", false), prefs.getBoolean("groupProtected", false),
            prefs.getString("group", "") ?: "",
        )
    }

    fun parseLink(text: String): PairLink {
        val uri = Uri.parse(text.trim())
        if (uri.scheme != "protokollki" || uri.host != "pair") throw HouseServerException("Das ist kein Kopplungslink von Protokoll KI.")
        val urls = uri.getQueryParameters("u").map { it.trim() }.filter { it.startsWith("https://") }.distinct()
        val fp = uri.getQueryParameter("f").orEmpty().lowercase()
        if (urls.isEmpty() || fp.length != 64) throw HouseServerException("Der Kopplungslink ist unvollständig.")
        return PairLink(urls, fp, uri.getQueryParameter("c").orEmpty(), uri.getQueryParameter("n").orEmpty())
    }

    /** Koppelt das Handy mit dem Server aus dem Link (Code steht im Link oder wird eingegeben). */
    fun pair(link: PairLink, code: String = link.code) {
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        // erste erreichbare Adresse (beim Koppeln ist man meist im Hausnetz, sonst über VPN)
        val base = link.urls.firstOrNull { u ->
            runCatching { request(u, link.fingerprint, null, "GET", "/api/v1/info", null, null, timeoutMs = 3000).code == 200 }
                .getOrDefault(false)
        } ?: throw HouseServerException("Hausserver nicht erreichbar. Im Hausnetz oder per VPN verbunden?")
        val res = request(base, link.fingerprint, null, "POST", "/api/v1/pair",
            JSONObject().put("code", code.trim()).put("device", device).toString().toByteArray(), "application/json")
        val o = res.json()
        if (res.code != 200) throw HouseServerException(o.optString("error", "Kopplung fehlgeschlagen (${res.code})"))
        val cfg = Config(link.urls, link.fingerprint, o.getString("token"), o.optString("name", link.name), true,
            groupProtected = o.optBoolean("protected", false), group = o.optString("group", ""))
        active = base
        save(cfg)
        syncTemplates(base, cfg, force = true)
    }

    fun setEnabled(enabled: Boolean) { _config.value?.let { save(it.copy(enabled = enabled)) } }

    fun setAllowMobile(allow: Boolean) { _config.value?.let { save(it.copy(allowMobile = allow)) } }

    fun setProtectedMode(on: Boolean) { _config.value?.let { save(it.copy(protectedMode = on)) } }

    fun unpair() {
        prefs.edit().clear().apply()
        _config.value = null
        // Vorlagen der Einrichtung gehören zu diesem Server: beim Entkoppeln entfernen (eigene bleiben)
        lastTemplateSync = 0L
        TemplateStore.removeOrgTemplates()
    }

    private fun save(c: Config) {
        prefs.edit().putString("urls", c.urls.joinToString("\n")).remove("url")
            .putString("fingerprint", c.fingerprint).putString("token", c.token)
            .putString("name", c.name).putBoolean("enabled", c.enabled).putBoolean("allowMobile", c.allowMobile)
            .putBoolean("protectedMode", c.protectedMode).putBoolean("groupProtected", c.groupProtected)
            .putString("group", c.group).apply()
        _config.value = c
    }

    /** true, wenn das Handy gerade über Mobilfunk (4G/5G) statt WLAN/LAN im Netz ist. */
    fun onMobileData(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)

    /**
     * Kurze Prüfung, ob der Server erreichbar ist und seine KI bereit hat (je Adresse höchstens 3 s).
     * Unterwegs (4G/5G) klappt das, wenn ein VPN ins Hausnetz aktiv ist (z. B. WireGuard der FritzBox).
     */
    fun isReady(context: Context? = null): Boolean {
        val c = _config.value?.takeIf { it.enabled } ?: return false
        if (context != null && !c.allowMobile && onMobileData(context)) return false
        val base = pickBase(c) ?: return false
        syncTemplates(base, c)
        return true
    }

    /** Vorlagen der Einrichtung höchstens so oft abgleichen (die Prüfung oben läuft vor jeder Auswertung). */
    private const val TEMPLATE_SYNC_MS = 10 * 60_000L
    @Volatile private var lastTemplateSync = 0L

    /**
     * Holt die Vorlagen der Einrichtung (GET /api/v1/templates) und gleicht sie mit den lokalen Vorlagen
     * ab (siehe [de.protokollki.data.mergeOrgTemplates]). Netzwerk: nicht im Haupt-Thread aufrufen.
     * true = abgeglichen. Fehler (Server nicht erreichbar, ältere Server ohne Vorlagen) ändern nichts.
     */
    fun fetchTemplates(force: Boolean = false): Boolean {
        val c = _config.value ?: return false
        val order = listOfNotNull(active?.takeIf { it in c.urls }) + c.urls.filter { it != active }
        return order.any { syncTemplates(it, c, force) }
    }

    private fun syncTemplates(base: String, c: Config, force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!force && now - lastTemplateSync < TEMPLATE_SYNC_MS) return false
        return runCatching {
            val r = request(base, c.fingerprint, c.token, "GET", "/api/v1/templates", null, null, timeoutMs = 5000)
            val o = r.json()
            lastTemplateSync = now          // auch bei älteren Servern ohne Vorlagen (404) nicht ständig fragen
            // nur eine vollständige Antwort abgleichen, sonst würden Vorlagen fälschlich entfernt
            if (r.code != 200 || o.optJSONArray("templates") == null) return@runCatching false
            TemplateStore.applyOrgTemplates(orgTemplatesFromJson(o))
            true
        }.getOrDefault(false)
    }

    /** Erste Adresse, unter der der Server antwortet und bereit ist; die zuletzt erfolgreiche zuerst. */
    private fun pickBase(c: Config): String? {
        val order = listOfNotNull(active?.takeIf { it in c.urls }) + c.urls.filter { it != active }
        for (u in order) {
            val ok = runCatching {
                val r = request(u, c.fingerprint, null, "GET", "/api/v1/info", null, null, timeoutMs = 3000)
                r.code == 200 && r.json().optJSONObject("model")?.optBoolean("ready") == true
            }.getOrDefault(false)
            if (ok) { active = u; return u }
        }
        return null
    }

    /**
     * Wertet die Besprechung auf dem Hausserver aus und übernimmt das Ergebnis.
     * onProgress(Anteil, Text, schreibt Protokoll) -> false bricht ab. Wirft bei Fehlern; der Aufrufer rechnet dann selbst.
     */
    fun process(context: Context, m: Meeting, onProgress: (Float, String, Boolean) -> Boolean): Meeting {
        val c = _config.value?.takeIf { it.enabled } ?: throw HouseServerException("Kein Hausserver gekoppelt")
        var base = pickBase(c) ?: throw HouseServerException("Hausserver nicht erreichbar")
        // komprimiert (AAC, ~15 statt 115 MB je Stunde): unterwegs über 4G/5G entscheidend
        val pkg = kotlinx.coroutines.runBlocking {
            // Standard-Fassungen (Einstellungen) gleich auf dem Server mit erzeugen lassen
            val versions = if (m.mode == de.protokollki.data.ProtocolMode.ERGEBNIS)
                de.protokollki.data.VersionDefaults.requests(context) else emptyList()
            PcTransfer.createPackage(context, m, compressAudio = true, versions = versions) { f ->
                onProgress(0.01f * f, "Bereite Aufnahme vor … ${(f * 100).toInt()} %", false)
            }
        }
        var job: String? = null
        try {
            onProgress(0.01f, "Sende an Hausserver …", false)
            // geschützter Modus: Schlüssel nur für diesen Auftrag, bleibt auf dem Handy (Server nutzt ihn
            // einmal zum Verschlüsseln und vergisst ihn)
            val jobKey = if (c.isProtected) ByteArray(32).also { java.security.SecureRandom().nextBytes(it) } else null
            val extra = if (jobKey != null) mapOf(
                "X-Protect" to "1",
                "X-Job-Key" to android.util.Base64.encodeToString(jobKey,
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP),
            ) else emptyMap()
            val up = request(base, c.fingerprint, c.token, "POST", "/api/v1/jobs", null, "application/zip",
                upload = pkg, timeoutMs = 600_000, maxUploadSec = MAX_UPLOAD_SEC, headers = extra) { f ->
                onProgress(0.01f + 0.04f * f, "Sende an Hausserver … ${(f * 100).toInt()} %", false)
            }
            if (up.code != 202) throw HouseServerException(up.json().optString("error", "Hausserver lehnt ab (${up.code})"))
            job = up.json().getString("jobId")
            pkg.delete()
            var offlineSince = 0L
            while (true) {
                val st = runCatching { request(base, c.fingerprint, c.token, "GET", "/api/v1/jobs/$job", null, null, timeoutMs = 15_000) }
                    .getOrElse {
                        // Funkloch oder Netzwechsel: der Server rechnet weiter, später erneut fragen
                        val now = System.currentTimeMillis()
                        if (offlineSince == 0L) offlineSince = now
                        if (now - offlineSince > MAX_OFFLINE_MS) throw HouseServerException("Verbindung zum Hausserver verloren")
                        if (!onProgress(0.05f, "Hausserver: warte auf Verbindung …", false)) throw HouseServerException("Abgebrochen")
                        Thread.sleep(5000)
                        pickBase(c)?.let { base = it }
                        continue
                    }
                offlineSince = 0L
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
            val res = request(base, c.fingerprint, c.token, "GET", "/api/v1/jobs/$job/result", null, null, timeoutMs = 120_000)
            if (res.code != 200) throw HouseServerException("Ergebnis nicht abholbar (${res.code})")
            val plain = if (jobKey != null) decrypt(res.body, jobKey) else res.body
            jobKey?.fill(0)
            val contents = PcPackage.read(plain.inputStream()) { /* Audio kommt nicht zurück */ }
            if (contents.meeting.id != m.id) throw HouseServerException("Falsches Ergebnis vom Hausserver")
            val merged = MeetingRepository.update(m.id) { PcPackage.merge(it, contents.meeting) }
                ?: throw HouseServerException("Besprechung wurde inzwischen gelöscht")
            PcTransfer.applyFollowUps(merged)
            return merged
        } finally {
            pkg.delete()
            if (job != null) runCatching { request(base, c.fingerprint, c.token, "DELETE", "/api/v1/jobs/$job", null, null) }
        }
    }

    // ------------------------------------------------------------------ für HouseConnect (Teilen, Meeting-Bot)

    /** Anfrage an den gekoppelten Server (erste erreichbare Adresse). Netzwerk: nicht im Haupt-Thread. */
    internal fun call(method: String, path: String, body: ByteArray? = null, contentType: String? = "application/json",
                      headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20_000): Pair<Int, ByteArray> {
        val c = _config.value?.takeIf { it.enabled } ?: throw HouseServerException("Kein Hausserver gekoppelt")
        val base = pickBase(c) ?: throw HouseServerException("Hausserver nicht erreichbar")
        val r = request(base, c.fingerprint, c.token, method, path, body, contentType, timeoutMs = timeoutMs, headers = headers)
        return r.code to r.body
    }

    internal fun decryptResult(blob: ByteArray, key: ByteArray): ByteArray = decrypt(blob, key)

    /** AES-256-GCM wie pc/pkpc/hausserver.py: 12 Byte Nonce + Geheimtext mit Prüfsumme. */
    private fun decrypt(blob: ByteArray, key: ByteArray): ByteArray {
        if (blob.size < 28) throw HouseServerException("Verschlüsseltes Ergebnis unvollständig")
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, blob, 0, 12))
        c.updateAAD("protokoll-ki-hausserver-v1".toByteArray())
        return runCatching { c.doFinal(blob, 12, blob.size - 12) }
            .getOrElse { throw HouseServerException("Ergebnis ließ sich nicht entschlüsseln") }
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
        maxUploadSec: Int = 0, headers: Map<String, String> = emptyMap(), onUpload: ((Float) -> Boolean)? = null,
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
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            when {
                upload != null -> {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(upload.length())
                    val total = upload.length().coerceAtLeast(1)
                    val t0 = System.currentTimeMillis()
                    conn.outputStream.use { out ->
                        upload.inputStream().use { input ->
                            val buf = ByteArray(1 shl 16)
                            var sent = 0L
                            var lastReport = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                sent += n
                                val elapsed = System.currentTimeMillis() - t0
                                // nach 15 s hochrechnen: zu langsam (schlechtes Netz) -> Handy rechnet selbst
                                if (maxUploadSec > 0 && elapsed > 15_000 && elapsed * total / sent > maxUploadSec * 1000L)
                                    throw HouseServerException("Verbindung zu langsam zum Senden")
                                if (onUpload != null && elapsed - lastReport > 1000) {
                                    lastReport = elapsed
                                    if (!onUpload(sent.toFloat() / total)) throw HouseServerException("Abgebrochen")
                                }
                            }
                        }
                    }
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
