package de.protokollki.team

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.protokollki.R
import de.protokollki.data.Meeting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Teambereiche dieses Handys: Mitgliedschaften, entschlüsselter Stand, Abgleich und Mitteilungen bei neuen
 * Nachrichten. Ohne Push-Dienst: Abgleich beim Öffnen, im Vordergrund alle 30 s und im Hintergrund alle 15 min.
 */
object TeamRepository {
    const val CHANNEL = "team"
    private const val JOB_ID = 7301

    class Entry(val session: TeamSession, @Volatile var seenAt: Long = 0, @Volatile var notifiedAt: Long = 0) {
        val teamId get() = session.membership.teamId
    }

    private lateinit var file: File
    private lateinit var prefs: SharedPreferences
    // Ein Fehler in einem Hintergrundschritt (z. B. Speicher voll) darf die App nicht beenden
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO +
        kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.e("TeamRepository", "Hintergrundschritt fehlgeschlagen", e) })
    /** Nur ein Schreibvorgang gleichzeitig (Abgleich, Hintergrundjob, Nutzeraktion, Hauptthread) – P2026-12-33 */
    private val persistLock = Any()
    private val lock = Mutex()
    private val entries = ArrayList<Entry>()

    /** Wird bei jeder Änderung hochgezählt (Oberfläche liest daraus neu) */
    val revision = MutableStateFlow(0)
    val syncing = MutableStateFlow<Set<String>>(emptySet())
    val errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingInvite = MutableStateFlow<String?>(null)
    /** teams.json war beim Start unlesbar: gesichert als teams.json.defekt-…, Hinweis in der Teamübersicht */
    val damaged = MutableStateFlow(false)
    /** Teambereich öffnen: (Team-ID oder null, Postfach zeigen) */
    val openRequest = MutableStateFlow<Pair<String?, Boolean>?>(null)

    /** protokollki://team?… (Einladung) oder protokollki://teaminbox?t=… (Mitteilung) */
    fun openLink(link: String) {
        if (link.startsWith("protokollki://teaminbox")) {
            val tid = link.substringAfter("t=", "").substringBefore('&')
            openRequest.value = tid.takeIf { it.isNotEmpty() } to true
        } else {
            pendingInvite.value = link
            openRequest.value = null to false
        }
    }
    private val _inboxEnabled = MutableStateFlow(false)
    /** Team-Postfach (Standard aus; der Hausserver kann es zusätzlich für alle abschalten) */
    val inboxEnabled: StateFlow<Boolean> get() = _inboxEnabled

    fun init(context: Context) {
        file = File(context.filesDir, "team/teams.json").also { it.parentFile?.mkdirs() }
        prefs = context.getSharedPreferences("team", Context.MODE_PRIVATE)
        _inboxEnabled.value = prefs.getBoolean("inbox", false)
        val loaded = load(file)
        if (loaded == null) {
            // unlesbar: nicht still leer starten (das nächste Speichern würde Mitgliedschaften und Schlüssel
            // endgültig überschreiben), sondern sichern und melden
            runCatching { file.renameTo(File(file.parentFile, "teams.json.defekt-${System.currentTimeMillis()}")) }
            damaged.value = true
        } else entries.addAll(loaded)
        dropDamaged(DAMAGED_KEEP_MS)
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, de.protokollki.i18n.tr("Team-Postfach"), NotificationManager.IMPORTANCE_DEFAULT))
        schedule(context)
    }

    /** teams.json.defekt-… enthält Schlüssel: nach 30 Tagen oder nach erneutem Beitritt löschen (P2026-12-56) */
    private const val DAMAGED_KEEP_MS = 30L * 24 * 3600 * 1000

    internal fun dropDamaged(olderThanMs: Long, dir: File? = if (::file.isInitialized) file.parentFile else null,
                             now: Long = System.currentTimeMillis()) {
        dir?.listFiles { f -> f.name.startsWith("teams.json.defekt-") }?.forEach { f ->
            val at = f.name.substringAfter("defekt-").toLongOrNull() ?: f.lastModified()
            if (now - at >= olderThanMs) f.delete()
        }
    }

    fun setInboxEnabled(context: Context, on: Boolean) {
        _inboxEnabled.value = on
        prefs.edit().putBoolean("inbox", on).apply()
        schedule(context)
        bump()
    }

    val teams: List<Entry> get() = synchronized(entries) { entries.toList() }
    fun entry(teamId: String): Entry? = teams.firstOrNull { it.teamId == teamId }

    private fun bump() { revision.value = revision.value + 1 }

    /** Liest teams.json; null = vorhanden, aber unlesbar (fehlende Datei = keine Teams) */
    internal fun load(f: File, client: (TeamMembership) -> TeamTransport = ::TeamClient): List<Entry>? {
        if (!f.exists()) return emptyList()
        return runCatching {
            val a = JSONArray(f.readText())
            List(a.length()) { i ->
                val o = a.getJSONObject(i)
                val m = TeamMembership.fromJson(o.getJSONObject("membership"))
                Entry(TeamSession(m, TeamState.fromJson(o.getJSONObject("state")), client(m)), o.optLong("seenAt"), o.optLong("notifiedAt"))
            }
        }.getOrNull()
    }

    /**
     * Schreibt alle Teams. Gleichzeitige Aufrufe aus Abgleich, Hintergrundjob und Oberfläche liefen vorher ohne
     * Sperre auf dieselbe Hilfsdatei (P2026-12-33): Absturz durch gleichzeitiges Ändern oder unlesbare teams.json.
     * Jetzt: eine Sperre, Momentaufnahme innerhalb der Sperre (die letzte Schreibung ist immer die neueste),
     * eigene Hilfsdatei, fsync, dann atomar umbenennen. Ein Fehler (Speicher voll) beendet die App nicht.
     */
    internal fun write(f: File, list: List<Entry>) = synchronized(persistLock) {
        val a = JSONArray()
        list.forEach { e ->
            a.put(JSONObject().put("membership", e.session.membership.toJson()).put("state", e.session.state.toJson())
                .put("seenAt", e.seenAt).put("notifiedAt", e.notifiedAt))
        }
        val tmp = File(f.parentFile, "teams.json.${Thread.currentThread().id}.tmp")
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(a.toString().toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun persist() {
        runCatching { synchronized(persistLock) { write(file, teams) } }
            .onFailure { android.util.Log.e("TeamRepository", "Teams konnten nicht gespeichert werden", it) }
        bump()
    }

    // ---------------------------------------------------------------- Beitreten, Einladen, Verlassen

    suspend fun join(context: Context, link: String, name: String): String = withContext(Dispatchers.IO) {
        val inv = TeamInvite.parse(link)
        entry(inv.teamId)?.let { return@withContext it.teamId }
        val m = TeamClient.join(inv)
        val s = TeamSession(m, transport = TeamClient(m))
        s.change("m-${m.memberId}", JSONObject().put("kind", "member").put("name", name))
        synchronized(entries) { entries.add(Entry(s)) }
        damaged.value = false
        persist()
        dropDamaged(0L)          // wieder beigetreten: alte Sicherung mit Schlüsseln wird nicht mehr gebraucht
        schedule(context)
        sync(m.teamId)
        m.teamId
    }

    suspend fun invite(teamId: String, role: String): String = withContext(Dispatchers.IO) {
        val e = entry(teamId) ?: throw TeamException(404, "Team nicht gefunden")
        val m = e.session.membership
        val (code, res) = TeamClient(m).invite(role)
        if (code != 200) throw TeamException(code, res.optString("error").ifEmpty { "Einladung fehlgeschlagen" })
        TeamInvite(m.urls, m.fingerprint, teamId, res.getString("code"), m.key, e.session.teamName).appLink
    }

    /** Nur für Bildschirmfotos/Tests: Team ohne Server wieder entfernen (Gegenstück zu [addLocal]) */
    internal fun removeLocal(teamId: String) {
        synchronized(entries) { entries.removeAll { it.teamId == teamId } }
        persist()
    }

    /** Nur für Bildschirmfotos/Tests: Team ohne Server einhängen */
    internal fun addLocal(session: TeamSession) {
        synchronized(entries) { entries.removeAll { it.teamId == session.membership.teamId }; entries.add(Entry(session)) }
        persist()
    }

    /**
     * Team verlassen. Lehnt der Hausserver ab (409: letzte Teamleitung), bleibt das Team auf dem Handy und die
     * Meldung kommt als [TeamException] zurück (P2026-12-56). Ohne Verbindung wird der Zugang trotzdem gelöscht;
     * dort bleibt das Mitglied eingetragen, bis die Teamleitung es entfernt (L9).
     */
    suspend fun leave(teamId: String) = withContext(Dispatchers.IO) {
        val e = entry(teamId) ?: return@withContext
        val code = runCatching { TeamClient(e.session.membership).leave().first }.getOrNull()
        if (code == 409) throw TeamException(409, de.protokollki.i18n.tr(
            "Sie sind die einzige Teamleitung. Bitte zuerst eine andere Person zur Teamleitung machen oder das Team löschen."))
        synchronized(entries) { entries.removeAll { it.teamId == teamId } }
        persist()
    }

    // ---------------------------------------------------------------- Änderungen

    /** Änderung vormerken (auch ohne Verbindung) und danach abgleichen; läuft nicht auf dem Hauptthread */
    fun change(teamId: String, body: (TeamSession) -> Unit) {
        val e = entry(teamId) ?: return
        scope.launch {
            lock.withLock { body(e.session) }
            persist()
            sync(teamId)
        }
    }

    /** Protokoll ins Team geben: Überblick, Themen, Beschlüsse, offene Punkte und offene Aufgaben (kein Transkript) */
    fun shareProtocol(m: Meeting, teamId: String, sharedBy: String, note: String = "") = change(teamId) { s ->
        val ids = m.tasks.filter { !it.done }.map {
            s.addTask(it.text, it.owner, it.due, JSONObject().put("meetingTitle", m.title).put("meetingDate", m.createdAt))
        }
        val sm = m.summary
        val people = m.participants.ifEmpty { m.speakers.map { it.name }.filter { it.isNotBlank() && !it.startsWith("Person ") } }
        val rid = newTeamRecordId("protocol")
        s.change(rid, JSONObject().put("kind", "protocol").put("title", m.title).put("date", m.createdAt)
            .put("template", m.template.label).put("participants", JSONArray(people)).put("overview", sm.overview)
            .put("topics", JSONArray().apply { sm.topics.forEach { put(JSONObject().put("title", it.title).put("points", JSONArray(it.points))) } })
            .put("decisions", JSONArray(sm.decisions)).put("openPoints", JSONArray(sm.openPoints))
            .put("taskIds", JSONArray(ids)).put("sharedBy", sharedBy))
        if (note.isNotBlank()) s.sendMessage(note.take(2000), emptyList(), "protocol" to rid)
    }

    fun send(teamId: String, text: String, to: List<String>) = change(teamId) { it.sendMessage(text.take(2000), to) }

    // ---------------------------------------------------------------- Abgleich

    suspend fun syncAll() { teams.forEach { sync(it.teamId) } }

    suspend fun sync(teamId: String) = withContext(Dispatchers.IO) {
        val e = entry(teamId) ?: return@withContext
        if (teamId in syncing.value) return@withContext
        syncing.value = syncing.value + teamId
        try {
            lock.withLock { e.session.sync() }
            errors.value = errors.value - teamId
        } catch (x: TeamException) {
            errors.value = errors.value + (teamId to (x.message ?: "Fehler"))
        } catch (x: Exception) {
            errors.value = errors.value + (teamId to "Hausserver nicht erreichbar. Änderungen werden später gesendet.")
        } finally {
            syncing.value = syncing.value - teamId
            persist()
        }
    }

    // ---------------------------------------------------------------- Team-Postfach

    fun inboxActive(teamId: String): Boolean = inboxEnabled.value && (entry(teamId)?.session?.state?.inboxAllowed ?: false)

    fun unread(teamId: String): Int {
        val e = entry(teamId) ?: return 0
        val me = e.session.membership.memberId
        return e.session.messages().count { it.second.optLong("sentAt") > e.seenAt && it.second.optString("from") != me }
    }

    fun markSeen(teamId: String) {
        val e = entry(teamId) ?: return
        val last = e.session.messages().lastOrNull()?.second?.optLong("sentAt") ?: 0
        // Schreiben mit Sperre und fsync nicht auf dem Hauptthread (P2026-12-56)
        if (last > e.seenAt) { e.seenAt = last; scope.launch { persist() } }
    }

    /** Lokale Mitteilung für neue Nachrichten (Inhalt bleibt auf dem Gerät) */
    fun notifyNew(context: Context) {
        if (!inboxEnabled.value) return
        var changed = false
        for (e in teams) {
            if (!inboxActive(e.teamId)) continue
            val me = e.session.membership.memberId
            val fresh = e.session.messages().filter { it.second.optLong("sentAt") > maxOf(e.seenAt, e.notifiedAt) && it.second.optString("from") != me }
            val last = fresh.lastOrNull() ?: continue
            e.notifiedAt = last.second.optLong("sentAt")
            changed = true
            val who = e.session.memberName(last.second.optString("from"))
            val text = if (fresh.size == 1 && !de.protokollki.privacy.AppLock.hideInNotifications()) "${who.ifEmpty { de.protokollki.i18n.tr("Neue Nachricht") }}: ${last.second.optString("text")}"
                else de.protokollki.i18n.trf("{0} neue Nachrichten", fresh.size)
            val open = Intent(context, de.protokollki.MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(android.net.Uri.parse("protokollki://teaminbox?t=${e.teamId}")).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(e.session.teamName)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, e.teamId.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build()
            runCatching { NotificationManagerCompat.from(context).notify("team", e.teamId.hashCode(), n) }
        }
        if (changed) persist()
    }

    /** Hintergrundabgleich nur, wenn ein Team und das Postfach eingeschaltet sind */
    fun schedule(context: Context) {
        val js = context.getSystemService(JobScheduler::class.java) ?: return
        if (teams.isEmpty() || !inboxEnabled.value) { js.cancel(JOB_ID); return }
        if (js.getPendingJob(JOB_ID) != null) return
        js.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, TeamSyncJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15 * 60 * 1000L)
            .setPersisted(true)
            .build())
    }

    fun runInBackground(block: suspend () -> Unit) = scope.launch { block() }
}

class TeamSyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        TeamRepository.runInBackground {
            TeamRepository.syncAll()
            TeamRepository.notifyNew(applicationContext)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
