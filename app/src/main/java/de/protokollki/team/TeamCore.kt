package de.protokollki.team

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Teambereich auf dem Handy: gleiche Verschlüsselung und gleicher Abgleich wie pc/pkpc/team.py und
 * ios/Core/Sources/ProtokollCore/Team.swift. Der Hausserver speichert nur Geheimtext; der Schlüssel steckt
 * im Einladungslink und verlässt die Geräte der Mitglieder nie.
 */
object TeamCrypto {
    private val SALT = "protokollki-team".toByteArray()
    private val rnd = SecureRandom()

    fun b64u(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    fun unb64u(s: String): ByteArray? = runCatching {
        Base64.getUrlDecoder().decode(s.trim().replace('+', '-').replace('/', '_').trimEnd('='))
    }.getOrNull()

    fun newTeamKey(): String = ByteArray(32).also { rnd.nextBytes(it) }.let(::b64u)

    fun parseTeamKey(value: String): ByteArray? = unb64u(value)?.takeIf { it.size == 32 }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    /** HKDF-SHA256 (RFC 5869): extract + ein Block expand, info = "enc:" + Team-ID */
    fun contentKey(teamKey: ByteArray, teamId: String): ByteArray {
        val prk = hmac(SALT, teamKey)
        return hmac(prk, ("enc:$teamId").toByteArray() + byteArrayOf(1))
    }

    fun seal(key: ByteArray, teamId: String, rid: String, obj: JSONObject, nonce: ByteArray? = null): String {
        val n = nonce ?: ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, n))
        c.updateAAD("$teamId/$rid".toByteArray())
        return Base64.getEncoder().encodeToString(n + c.doFinal(obj.toString().toByteArray()))
    }

    fun open(key: ByteArray, teamId: String, rid: String, blob: String): JSONObject {
        val raw = Base64.getDecoder().decode(blob)
        require(raw.size > 28) { "Eintrag zu kurz" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        c.updateAAD("$teamId/$rid".toByteArray())
        return JSONObject(String(c.doFinal(raw.copyOfRange(12, raw.size))))
    }
}

class TeamException(val code: Int, message: String) : Exception(message)

/** Einladung: App-Link protokollki://team?u=…&f=…&t=…&c=…&k=…&n=… oder Browser-Link https://…/team/#t=…&c=…&k=…&n=… */
data class TeamInvite(val urls: List<String>, val fingerprint: String, val teamId: String, val code: String,
                      val key: String, val name: String = "") {
    val appLink: String
        get() {
            val q = urls.map { "u" to it } + listOf("f" to fingerprint, "t" to teamId, "c" to code, "k" to key, "n" to name)
            return "protokollki://team?" + q.joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        }

    /** Gleiche Einladung für die Web-Ansicht: Geheimes nur hinter "#", wird nie an den Server geschickt */
    fun webLink(baseUrl: String = urls.firstOrNull() ?: ""): String {
        val frag = listOf("t" to teamId, "c" to code, "k" to key, "n" to name).joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        return baseUrl.trimEnd('/') + "/team/#" + frag
    }

    companion object {
        private val TID = Regex("^[a-f0-9]{16}$")
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        private fun query(q: String): Map<String, List<String>> = q.split("&").filter { it.isNotEmpty() }.map {
            val i = it.indexOf('=')
            val k = URLDecoder.decode(if (i < 0) it else it.substring(0, i), "UTF-8")
            k to URLDecoder.decode(if (i < 0) "" else it.substring(i + 1), "UTF-8")
        }.groupBy({ it.first }, { it.second })

        fun parse(text: String): TeamInvite {
            val t = text.trim()
            val q: Map<String, List<String>>
            val urls: List<String>
            val fp: String
            when {
                t.startsWith("protokollki://team") -> {
                    q = query(t.substringAfter('?', ""))
                    urls = (q["u"] ?: emptyList()).filter { it.startsWith("https://") }
                    fp = (q["f"]?.firstOrNull() ?: "").lowercase()
                }
                t.startsWith("https://") && t.contains("#") && t.substringBefore('#').trimEnd('/').endsWith("/team") -> {
                    q = query(t.substringAfter('#'))
                    val host = t.removePrefix("https://").substringBefore('/')
                    urls = listOf("https://$host")
                    fp = ""
                }
                else -> throw IllegalArgumentException("Kein Einladungslink von Protokoll KI")
            }
            fun g(k: String) = q[k]?.firstOrNull() ?: ""
            if (!TID.matches(g("t")) || g("c").isEmpty() || TeamCrypto.parseTeamKey(g("k")) == null || urls.isEmpty())
                throw IllegalArgumentException("Der Einladungslink ist unvollständig")
            return TeamInvite(urls, fp, g("t"), g("c").uppercase(), g("k"), g("n"))
        }
    }
}

data class TeamMembership(val urls: List<String>, val fingerprint: String, val teamId: String, val key: String,
                          val memberId: String, val token: String, val role: String = "edit", val name: String = "") {
    fun toJson() = JSONObject().put("urls", JSONArray(urls)).put("fingerprint", fingerprint).put("teamId", teamId)
        .put("key", key).put("memberId", memberId).put("token", token).put("role", role).put("name", name)

    companion object {
        fun fromJson(o: JSONObject) = TeamMembership(
            o.optJSONArray("urls")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            o.optString("fingerprint"), o.optString("teamId"), o.optString("key"), o.optString("memberId"),
            o.optString("token"), o.optString("role", "edit"), o.optString("name"))
    }
}

data class TeamMember(val id: String, val role: String, val revoked: Boolean)

/** Abgleich-Schnittstelle (HTTP zum Hausserver, in Tests ein Server im Speicher) */
interface TeamTransport {
    fun sync(since: Int): Pair<Int, JSONObject>
    fun put(rid: String, blob: String, base: Int): Pair<Int, JSONObject>
}

fun teamNowMs(): Long = System.currentTimeMillis()

fun newTeamRecordId(kind: String): String = kind.take(1) + "-" + UUID.randomUUID().toString().replace("-", "").take(20)

fun teamApplyPatch(base: JSONObject?, patch: JSONObject, by: String, ts: Long): JSONObject {
    val out = if (base != null) JSONObject(base.toString()) else JSONObject()
    for (k in patch.keys()) out.put(k, patch.get(k))
    out.put("v", 1).put("updatedAt", ts).put("updatedBy", by)
    if (base == null && !out.has("createdAt")) out.put("createdAt", ts)
    return out
}

/** Lokaler Stand eines Teams (gleiche Felder wie TeamState in team.py/Team.swift) */
class TeamState {
    @Volatile var seq = 0
    // gleichzeitiges Lesen (Oberfläche) und Schreiben (Abgleich) erlaubt; geschrieben wird nur unter der Sperre in TeamRepository
    val records = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
    val seqs = java.util.concurrent.ConcurrentHashMap<String, Int>()
    val pending = java.util.concurrent.CopyOnWriteArrayList<Triple<String, JSONObject, Long>>()
    @Volatile var members: List<TeamMember> = emptyList()
    @Volatile var role = "edit"
    // auch beim Speichern gelesen, während der Abgleich schreibt (vorher HashMap → Absturz, P2026-12-33)
    val server = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
    @Volatile var inbox: Boolean? = null
    val inboxAllowed get() = inbox != false

    fun toJson(): JSONObject {
        val o = JSONObject().put("seq", seq).put("role", role)
        o.put("records", JSONObject().apply { records.forEach { (k, v) -> put(k, v) } })
        o.put("seqs", JSONObject().apply { seqs.forEach { (k, v) -> put(k, v) } })
        o.put("server", JSONObject().apply { server.forEach { (k, v) -> put(k, v) } })
        o.put("pending", JSONArray().apply { pending.forEach { put(JSONObject().put("id", it.first).put("patch", it.second).put("ts", it.third)) } })
        o.put("members", JSONArray().apply { members.forEach { put(JSONObject().put("id", it.id).put("role", it.role).put("revoked", it.revoked)) } })
        inbox?.let { o.put("inbox", it) }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): TeamState = TeamState().apply {
            seq = o.optInt("seq")
            role = o.optString("role", "edit")
            o.optJSONObject("records")?.let { r -> r.keys().forEach { records[it] = r.getJSONObject(it) } }
            o.optJSONObject("seqs")?.let { r -> r.keys().forEach { seqs[it] = r.getInt(it) } }
            o.optJSONObject("server")?.let { r -> r.keys().forEach { server[it] = r.getJSONObject(it) } }
            o.optJSONArray("pending")?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let { pending.add(Triple(it.getString("id"), it.getJSONObject("patch"), it.optLong("ts"))) }
            }
            o.optJSONArray("members")?.let { a ->
                members = List(a.length()) { a.getJSONObject(it).let { m -> TeamMember(m.optString("id"), m.optString("role"), m.optBoolean("revoked")) } }
            }
            if (o.has("inbox")) inbox = o.getBoolean("inbox")
        }
    }
}

/** Abgleich eines Geräts mit dem Teambereich (gleicher Ablauf wie TeamSession in team.py) */
class TeamSession(@Volatile var membership: TeamMembership, val state: TeamState = TeamState(), private val transport: TeamTransport) {
    private val key = TeamCrypto.contentKey(TeamCrypto.parseTeamKey(membership.key) ?: ByteArray(32), membership.teamId)
    var clock: () -> Long = ::teamNowMs

    fun change(rid: String, patch: JSONObject) {
        val ts = clock()
        state.pending.add(Triple(rid, patch, ts))
        state.records[rid] = teamApplyPatch(state.records[rid], patch, membership.memberId, ts)
    }

    fun addTask(text: String, owner: String = "offen", due: String = "offen", extra: JSONObject? = null): String {
        val rid = newTeamRecordId("task")
        val p = JSONObject().put("kind", "task").put("text", text).put("owner", owner).put("due", due).put("done", false)
        extra?.let { e -> e.keys().forEach { p.put(it, e.get(it)) } }
        change(rid, p)
        return rid
    }

    fun setDone(rid: String, done: Boolean, byName: String = "") =
        change(rid, JSONObject().put("done", done).put("doneAt", if (done) clock() else 0).put("doneBy", if (done) byName else ""))

    fun sendMessage(text: String, to: List<String> = emptyList(), ref: Pair<String, String>? = null): String {
        val rid = newTeamRecordId("n")
        val p = JSONObject().put("kind", "msg").put("text", text).put("to", JSONArray(to)).put("from", membership.memberId)
            .put("sentAt", clock())
        ref?.let { p.put("ref", JSONObject().put("kind", it.first).put("id", it.second)) }
        change(rid, p)
        return rid
    }

    fun messages(): List<Pair<String, JSONObject>> {
        val me = membership.memberId
        return state.records.filter { (_, v) ->
            v.optString("kind") == "msg" && !v.optBoolean("deleted") && run {
                val to = v.optJSONArray("to")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
                to.isEmpty() || me in to || v.optString("from") == me
            }
        }.toList().sortedWith(compareBy({ it.second.optLong("sentAt") }, { state.seqs[it.first] ?: Int.MAX_VALUE }, { it.first }))
    }

    fun tasks(includeDeleted: Boolean = false): List<Pair<String, JSONObject>> =
        state.records.filter { (_, v) -> v.optString("kind") == "task" && (includeDeleted || !v.optBoolean("deleted")) }
            .toList().sortedWith(compareBy({ it.second.optLong("createdAt") }, { it.first }))

    fun records(kind: String): List<Pair<String, JSONObject>> =
        state.records.filter { (_, v) -> v.optString("kind") == kind && !v.optBoolean("deleted") }.toList().sortedBy { it.first }

    val teamName: String get() = state.records["team"]?.optString("name")?.takeIf { it.isNotEmpty() } ?: membership.name

    fun memberName(id: String): String = state.records["m-$id"]?.optString("name") ?: ""

    /** Holt Neues, schickt Ausstehendes; Rückgabe: Zahl der vom Server übernommenen Einträge */
    fun sync(): Int {
        val got = pull()
        var retries = 0
        var dropped = 0
        while (state.pending.isNotEmpty()) {
            val (rid, patch, ts) = state.pending[0]
            val baseSeq = state.seqs[rid] ?: 0
            val serverRec = if (state.seqs.containsKey(rid)) state.server[rid] else null
            val new = teamApplyPatch(serverRec, patch, membership.memberId, ts)
            val (code, res) = transport.put(rid, TeamCrypto.seal(key, membership.teamId, rid, new), baseSeq)
            if (code == 200) {
                state.seqs[rid] = res.optInt("seq", baseSeq)
                state.server[rid] = new
                state.pending.removeAt(0)
                state.records[rid] = view(rid)
                continue
            }
            if (code == 409 && retries < 20) {
                retries++
                res.optJSONObject("current")?.let { accept(it) }
                continue
            }
            if (code == 403 && rid.startsWith("n-")) {
                // Postfach zentral abgeschaltet: Nachricht verwerfen, Aufgaben und Protokolle trotzdem abgleichen
                state.pending.removeAt(0)
                state.records.remove(rid)
                dropped++
                continue
            }
            throw TeamException(code, res.optString("error").ifEmpty { "Abgleich fehlgeschlagen" })
        }
        if (dropped > 0) throw TeamException(403, "Das Team-Postfach ist auf dem Hausserver abgeschaltet. Die Nachricht wurde nicht gesendet.")
        return got
    }

    private fun view(rid: String): JSONObject {
        var v = state.server[rid]
        for ((id, patch, ts) in state.pending) if (id == rid) v = teamApplyPatch(v, patch, membership.memberId, ts)
        return v ?: JSONObject()
    }

    private fun accept(rec: JSONObject): Boolean {
        val rid = rec.optString("id")
        val obj = runCatching { TeamCrypto.open(key, membership.teamId, rid, rec.optString("blob")) }.getOrNull() ?: return false
        state.server[rid] = obj
        state.seqs[rid] = rec.optInt("seq")
        state.records[rid] = view(rid)
        return true
    }

    private fun pull(): Int {
        val (code, res) = transport.sync(state.seq)
        if (code != 200) throw TeamException(code, res.optString("error").ifEmpty { "Abgleich fehlgeschlagen" })
        var n = 0
        res.optJSONArray("records")?.let { a -> for (i in 0 until a.length()) if (accept(a.getJSONObject(i))) n++ }
        state.seq = maxOf(state.seq, res.optInt("seq"))
        res.optJSONArray("members")?.let { a ->
            state.members = List(a.length()) { a.getJSONObject(it).let { m -> TeamMember(m.optString("id"), m.optString("role"), m.optBoolean("revoked")) } }
        }
        res.optString("role").takeIf { it.isNotEmpty() }?.let { state.role = it; membership = membership.copy(role = it) }
        if (res.has("inbox") && !res.isNull("inbox")) state.inbox = res.optBoolean("inbox", true)
        return n
    }
}
