package de.protokollki.transfer

import android.content.Context
import android.content.SharedPreferences
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.toJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Zusatzfunktionen des Hausservers (Gegenstück: pc/pkpc/hausanbindung.py):
 *
 * - „Teilen an …“: das geprüfte Protokoll bzw. die Aufgaben an Ziele senden, die die Verwaltung des Servers
 *   eingerichtet hat (Outlook, To Do, Planner, Teams, Notion, Slack, E-Mail, Webhook). Nur auf ausdrückliches
 *   Tippen, nie automatisch. In der App standardmäßig ausgeblendet (Einstellungen → Hausserver-Zusatzfunktionen).
 * - Meeting-Bot: Der Server tritt einer Teams-/Zoom-/Meet-Besprechung bei und schreibt mit; das fertige
 *   Protokoll holt die App wie einen eigenen Auftrag ab und legt es als neue Besprechung an.
 *
 * Ältere Server ohne diese Funktionen antworten mit 404: dann bleibt alles ausgeblendet.
 */
object HouseConnect {

    data class Target(val id: String, val label: String, val service: String, val levels: List<String>,
                      val email: Boolean, val defaultRecipients: List<String>, val tasksOnly: Boolean)

    data class Targets(val enabled: Boolean, val targets: List<Target>, val levelLabels: Map<String, String>,
                       val mailDomains: List<String>)

    data class ShareLine(val target: String, val label: String, val status: String, val text: String)

    data class BotSession(val id: String, val platform: String, val platformLabel: String, val title: String,
                          val startAt: Long, val status: String, val statusText: String, val error: String?,
                          val seconds: Int, val jobId: String?, val protected: Boolean) {
        val active: Boolean get() = status in setOf("geplant", "startet", "beitreten", "warteraum", "aufnahme", "auswertung")
    }

    data class BotInfo(val available: Boolean, val enabled: Boolean, val browser: Boolean, val name: String,
                       val sessions: List<BotSession>)

    const val LEVEL_TASKS = "aufgaben"
    const val LEVEL_RESULT = "ergebnis"
    const val LEVEL_VERBATIM = "wort"

    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _shareOn = MutableStateFlow(false)
    private val _botOn = MutableStateFlow(false)
    /** „Teilen an …“ anzeigen (Standard: aus). */
    val shareEnabled: StateFlow<Boolean> = _shareOn.asStateFlow()
    /** Meeting-Bot anzeigen (Standard: aus). */
    val botEnabled: StateFlow<Boolean> = _botOn.asStateFlow()
    private val _imported = MutableStateFlow(0)
    /** Zahl der aus Bot-Besuchen übernommenen Protokolle (für Hinweise in der Oberfläche). */
    val imported: StateFlow<Int> = _imported.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("hausserver_extras", Context.MODE_PRIVATE)
        prefs = p
        _shareOn.value = p.getBoolean("share", false)
        _botOn.value = p.getBoolean("bot", false)
        scope.launch {
            while (true) {
                // nur nachsehen, wenn ein Bot unterwegs ist (kein ständiger Netzverkehr)
                if (_botOn.value && p.getBoolean("botPending", false)) runCatching { collectBotResults() }
                delay(120_000)
            }
        }
    }

    fun setShareEnabled(on: Boolean) { prefs?.edit()?.putBoolean("share", on)?.apply(); _shareOn.value = on }

    fun setBotEnabled(on: Boolean) { prefs?.edit()?.putBoolean("bot", on)?.apply(); _botOn.value = on }

    private fun json(b: ByteArray): JSONObject = runCatching { JSONObject(String(b)) }.getOrDefault(JSONObject())

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    // ------------------------------------------------------------------ Teilen an …

    /** Ziele des Servers (leer, wenn ausgeschaltet, nicht erreichbar oder älterer Server). Netzwerk. */
    fun targets(): Targets {
        val empty = Targets(false, emptyList(), emptyMap(), emptyList())
        val (code, body) = runCatching { HouseServer.call("GET", "/api/v1/connectors") }.getOrElse { return empty }
        if (code != 200) return empty
        val o = json(body)
        val arr = o.optJSONArray("targets") ?: JSONArray()
        val list = (0 until arr.length()).map { i ->
            val t = arr.getJSONObject(i)
            Target(t.getString("id"), t.optString("label"), t.optString("service"), strings(t.optJSONArray("levels")),
                t.optBoolean("email"), strings(t.optJSONArray("defaultRecipients")), t.optBoolean("tasksOnly"))
        }
        val lv = o.optJSONArray("levels") ?: JSONArray()
        val labels = (0 until lv.length()).associate { lv.getJSONObject(it).let { x -> x.getString("id") to x.optString("label") } }
        return Targets(o.optBoolean("enabled"), list, labels, strings(o.optJSONArray("allowedMailDomains")))
    }

    /**
     * Teilt [m] (so wie er gerade auf dem Handy steht, also geprüft) an [targetIds] und wartet auf das Ergebnis.
     * [level]: aufgaben | ergebnis | wort. [taskIds] null = alle offenen Aufgaben. Netzwerk.
     */
    fun share(m: Meeting, targetIds: List<String>, level: String, taskIds: List<String>?, recipients: List<String>,
              note: String, onProgress: (List<ShareLine>) -> Unit = {}): List<ShareLine> {
        val body = JSONObject().put("meeting", m.toJson()).put("targets", JSONArray(targetIds)).put("level", level)
            .put("confirmed", true).put("recipients", JSONArray(recipients)).put("note", note)
        if (taskIds != null) body.put("taskIds", JSONArray(taskIds))
        val (code, raw) = HouseServer.call("POST", "/api/v1/share", body.toString().toByteArray(), timeoutMs = 60_000)
        var o = json(raw)
        if (code != 202) throw HouseServer.HouseServerException(o.optString("error", "Teilen nicht möglich ($code)"))
        val id = o.getString("shareId")
        val end = System.currentTimeMillis() + 180_000
        while (true) {
            val lines = lines(o)
            onProgress(lines)
            if (o.optBoolean("done") || System.currentTimeMillis() > end) return lines
            Thread.sleep(1000)
            val (c2, r2) = HouseServer.call("GET", "/api/v1/share/$id")
            if (c2 != 200) return lines
            o = json(r2)
        }
    }

    private fun lines(o: JSONObject): List<ShareLine> {
        val a = o.optJSONArray("results") ?: JSONArray()
        return (0 until a.length()).map { i ->
            val r = a.getJSONObject(i)
            ShareLine(r.optString("target"), r.optString("label"), r.optString("status"), r.optString("text"))
        }
    }

    // ------------------------------------------------------------------ Meeting-Bot

    private fun session(o: JSONObject) = BotSession(
        o.getString("sessionId"), o.optString("platform"), o.optString("platformLabel"), o.optString("title"),
        o.optLong("startAt"), o.optString("status"), o.optString("statusText"),
        o.optString("error").takeIf { it.isNotBlank() && it != "null" }, o.optInt("seconds"),
        o.optString("jobId").takeIf { it.isNotBlank() && it != "null" }, o.optBoolean("protected"),
    )

    /** Stand des Bots auf dem Server und eigene Besuche. Netzwerk. */
    fun botInfo(): BotInfo {
        val (code, raw) = runCatching { HouseServer.call("GET", "/api/v1/bot") }.getOrElse {
            return BotInfo(false, false, false, "", emptyList())
        }
        if (code != 200) return BotInfo(false, false, false, "", emptyList())
        val o = json(raw)
        val a = o.optJSONArray("sessions") ?: JSONArray()
        val list = (0 until a.length()).map { session(a.getJSONObject(it)) }
        prefs?.edit()?.putBoolean("botPending", list.any { it.active || (it.status == "fertig" && it.jobId != null) })?.apply()
        return BotInfo(true, o.optBoolean("enabled"), o.optBoolean("browser"), o.optString("name"), list)
    }

    /** Bot schicken: [startAt] 0 = sofort. Gremien-Geräte (geschützt) erzeugen einen Schlüssel, der nur hier bleibt. */
    fun sendBot(url: String, title: String, startAt: Long, language: String): BotSession {
        val cfg = HouseServer.config.value ?: throw HouseServer.HouseServerException("Kein Hausserver gekoppelt")
        val key = if (cfg.isProtected) ByteArray(32).also { java.security.SecureRandom().nextBytes(it) } else null
        val headers = if (key != null) mapOf("X-Job-Key" to android.util.Base64.encodeToString(key,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)) else emptyMap()
        val body = JSONObject().put("url", url.trim()).put("title", title.trim()).put("language", language)
        if (startAt > 0) body.put("startAt", startAt)
        val (code, raw) = HouseServer.call("POST", "/api/v1/bot/sessions", body.toString().toByteArray(), headers = headers)
        val o = json(raw)
        if (code != 201) throw HouseServer.HouseServerException(o.optString("error", "Bot nicht möglich ($code)"))
        val s = session(o)
        val e = prefs?.edit()?.putBoolean("botPending", true)
        if (key != null) e?.putString("botKey_${s.id}", android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP))
        e?.apply()
        return s
    }

    fun stopBot(id: String) { HouseServer.call("POST", "/api/v1/bot/sessions/$id/stop", "{}".toByteArray()) }

    fun removeBot(id: String) {
        HouseServer.call("DELETE", "/api/v1/bot/sessions/$id", null, null)
        prefs?.edit()?.remove("botKey_$id")?.apply()
    }

    /**
     * Fertige Bot-Protokolle abholen und als neue Besprechungen anlegen; danach auf dem Server löschen.
     * Gibt die Zahl der neuen Besprechungen zurück. Netzwerk.
     */
    @Synchronized
    fun collectBotResults(): Int {
        val p = prefs ?: return 0
        val info = botInfo()
        if (!info.available) return 0
        var n = 0
        for (s in info.sessions) {
            val job = s.jobId ?: continue
            if (s.status != "fertig") continue
            val (sc, sraw) = runCatching { HouseServer.call("GET", "/api/v1/jobs/$job") }.getOrNull() ?: continue
            if (sc != 200) continue
            val st = json(sraw).optString("status")
            if (st == "ERROR" || st == "GONE") { runCatching { removeBot(s.id) }; continue }
            if (st != "DONE") continue
            val (rc, raw) = runCatching { HouseServer.call("GET", "/api/v1/jobs/$job/result", timeoutMs = 120_000) }.getOrNull() ?: continue
            if (rc != 200) continue
            val keyB64 = p.getString("botKey_${s.id}", null)
            val plain = runCatching {
                if (keyB64 != null) HouseServer.decryptResult(raw, android.util.Base64.decode(keyB64, android.util.Base64.NO_WRAP)) else raw
            }.getOrNull() ?: continue
            val contents = runCatching { PcPackage.read(plain.inputStream()) { } }.getOrNull() ?: continue
            if (MeetingRepository.get(contents.meeting.id) == null) {
                MeetingRepository.save(PcPackage.asNew(contents.meeting, "", hasAudio = false))
                n++
            }
            runCatching { HouseServer.call("DELETE", "/api/v1/jobs/$job", null, null) }
            runCatching { removeBot(s.id) }
        }
        if (n > 0) _imported.value += n
        return n
    }
}
