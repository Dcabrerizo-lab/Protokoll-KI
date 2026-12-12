package de.protokollki.team

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Gleiche Verschlüsselung und gleicher Abgleich wie PC (team.py) und iPhone (Team.swift) */
class TeamCoreTest {
    private fun fixture(): JSONObject {
        // gemeinsame Prüfdaten, erzeugt aus pc/pkpc/team.py (scripts/ios/gen_fixtures.py)
        val f = listOf("../ios/Core/Tests/ProtokollCoreTests/Fixtures/team.json", "ios/Core/Tests/ProtokollCoreTests/Fixtures/team.json")
            .map(::File).first { it.exists() }
        return JSONObject(f.readText())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun cryptoMatchesPython() {
        val f = fixture()
        val k = TeamCrypto.parseTeamKey(f.getString("key"))!!
        assertEquals((0 until 32).map { it.toByte() }, k.toList())
        val ck = TeamCrypto.contentKey(k, f.getString("teamId"))
        assertEquals(f.getString("contentKey"), hex(ck))
        val plain = TeamCrypto.open(ck, f.getString("teamId"), "t-1", f.getString("blob"))
        assertEquals("Äpfel kaufen", plain.getString("text"))
        assertEquals("task", plain.getString("kind"))
        // eigener Geheimtext ist für Python/Swift lesbar (gleiches Format), hier: Rundweg
        val sealed = TeamCrypto.seal(ck, "0123456789abcdef", "t-1", plain)
        assertEquals("Äpfel kaufen", TeamCrypto.open(ck, "0123456789abcdef", "t-1", sealed).getString("text"))
        // anderer Eintrag (zusätzliche Daten) → nicht lesbar
        try {
            TeamCrypto.open(ck, f.getString("teamId"), "t-2", f.getString("blob"))
            fail("anderer Eintrag darf nicht entschlüsselt werden")
        } catch (_: Exception) {
        }
    }

    @Test
    fun invitesMatchPython() {
        val f = fixture()
        val iv = f.getJSONObject("invite")
        val urls = iv.getJSONArray("urls").let { a -> List(a.length()) { a.getString(it) } }
        val inv = TeamInvite(urls, iv.getString("fingerprint"), iv.getString("teamId"), iv.getString("code"), iv.getString("key"), iv.getString("name"))
        assertEquals(f.getString("appLink"), inv.appLink)
        assertEquals(inv, TeamInvite.parse(f.getString("appLink")))
        assertEquals(f.getString("webLink"), inv.webLink("https://haus.local:8443/"))
        val web = TeamInvite.parse(f.getString("webLink"))
        assertEquals(listOf("https://haus.local:8443"), web.urls)
        assertEquals(inv.name, web.name)
        assertEquals("", web.fingerprint)
        for (bad in listOf("https://example.com/foo#t=x", "protokollki://team?t=0123456789abcdef&c=X", "protokollki://pair?x=1")) {
            try { TeamInvite.parse(bad); fail(bad) } catch (_: IllegalArgumentException) {}
        }
    }

    /** Hausserver im Speicher mit den Regeln aus team.py (seq, base, 409, Postfach-Schalter) */
    private class FakeServer {
        var seq = 0
        val records = HashMap<String, Pair<Int, String>>()
        var inbox = true

        fun transport(member: String) = object : TeamTransport {
            override fun sync(since: Int): Pair<Int, JSONObject> {
                val recs = JSONArray()
                records.filter { it.value.first > since && (inbox || !it.key.startsWith("n-")) }.toList().sortedBy { it.second.first }
                    .forEach { recs.put(JSONObject().put("id", it.first).put("seq", it.second.first).put("blob", it.second.second)) }
                return 200 to JSONObject().put("records", recs).put("seq", seq).put("members", JSONArray()).put("role", "edit")
                    .put("memberId", member).put("inbox", inbox)
            }

            override fun put(rid: String, blob: String, base: Int): Pair<Int, JSONObject> {
                if (rid.startsWith("n-") && !inbox) return 403 to JSONObject().put("error", "Team-Postfach ist abgeschaltet")
                val cur = records[rid]
                if ((cur?.first ?: 0) != base)
                    return 409 to JSONObject().put("current", JSONObject().put("id", rid).put("seq", cur!!.first).put("blob", cur.second))
                seq++
                records[rid] = seq to blob
                return 200 to JSONObject().put("seq", seq)
            }
        }
    }

    private val key = TeamCrypto.newTeamKey()
    private fun session(srv: FakeServer, id: String) =
        TeamSession(TeamMembership(listOf("https://haus.local:8765"), "", "0123456789abcdef", key, id, "t"), transport = srv.transport(id))

    @Test
    fun tasksSyncAndMergeFields() {
        val srv = FakeServer()
        val anna = session(srv, "anna")
        val ben = session(srv, "ben")
        val rid = anna.addTask("Dienstplan erstellen", "Ben", "2026-12-15")
        anna.sync(); ben.sync()
        assertEquals("Dienstplan erstellen", ben.tasks().single().second.getString("text"))
        anna.change(rid, JSONObject().put("due", "2026-12-20"))
        ben.setDone(rid, true, "Ben")
        anna.sync(); ben.sync(); anna.sync()
        val t = anna.tasks().single().second
        assertEquals("2026-12-20", t.getString("due"))
        assertTrue(t.getBoolean("done"))
        assertEquals("Ben", t.getString("doneBy"))
        assertTrue(srv.records.values.none { it.second.contains("Dienstplan") })
        // Stand übersteht Speichern und Laden
        val again = TeamState.fromJson(JSONObject(anna.state.toJson().toString()))
        assertEquals(anna.state.records.keys, again.records.keys)
        assertEquals(anna.state.seq, again.seq)
    }

    @Test
    fun inboxToAllAndToOne() {
        val srv = FakeServer()
        val anna = session(srv, "anna"); val ben = session(srv, "ben"); val clara = session(srv, "clara")
        var n = 1000L
        anna.clock = { ++n }
        val tid = anna.addTask("Getränke bestellen")
        anna.sendMessage("Hallo zusammen")
        anna.sendMessage("Ben, bitte übernehmen", listOf("ben"), "task" to tid)
        anna.sync(); ben.sync(); clara.sync()
        assertTrue(ben.state.inboxAllowed)
        assertEquals(listOf("Hallo zusammen", "Ben, bitte übernehmen"), ben.messages().map { it.second.getString("text") })
        assertEquals(listOf("Hallo zusammen"), clara.messages().map { it.second.getString("text") })
        assertEquals(2, anna.messages().size)
        assertEquals(tid, ben.messages()[1].second.getJSONObject("ref").getString("id"))
    }

    @Test
    fun inboxSwitchedOffCentrally() {
        val srv = FakeServer()
        val anna = session(srv, "anna"); val ben = session(srv, "ben")
        anna.sendMessage("Vorher"); anna.sync()
        srv.inbox = false
        ben.sync()
        assertFalse(ben.state.inboxAllowed)
        assertTrue(ben.messages().isEmpty())
        val rid = anna.sendMessage("Nachher")
        anna.addTask("Weiter möglich")
        try { anna.sync(); fail("Abschaltung nicht gemeldet") } catch (e: TeamException) { assertEquals(403, e.code) }
        assertTrue(anna.state.pending.isEmpty())
        assertNull(anna.state.records[rid])
        ben.sync()
        assertEquals(listOf("Weiter möglich"), ben.tasks().map { it.second.getString("text") })
    }

    // P2026-12-33: Speichern lief ohne Sperre parallel zum Abgleich → ConcurrentModificationException (Absturz)
    // oder unlesbare teams.json (alle Teams weg). Stresstest: 200 Änderungen abgleichen, zwei Threads speichern dabei.
    @Test
    fun p33SpeichernParallelZumAbgleich() {
        val srv = FakeServer()
        val anna = session(srv, "anna")
        val ben = session(srv, "ben")
        val dir = java.nio.file.Files.createTempDirectory("team").toFile()
        val f = File(dir, "teams.json")
        val entries = listOf(TeamRepository.Entry(ben))
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val writers = List(2) {
            Thread {
                try { while (!done.get()) TeamRepository.write(f, entries) } catch (t: Throwable) { errors.add(t) }
            }.apply { start() }
        }
        try {
            for (i in 0 until 200) {
                anna.addTask("Aufgabe $i"); anna.sync()
                ben.change("m-ben", JSONObject().put("kind", "member").put("name", "Ben $i"))
                ben.sync()
            }
        } finally {
            done.set(true); writers.forEach { it.join() }
        }
        assertTrue(errors.joinToString { it.toString() }, errors.isEmpty())
        TeamRepository.write(f, entries)
        val back = TeamRepository.load(f) { srv.transport(it.memberId) }
        assertEquals(1, back!!.size)
        assertEquals(201, back[0].session.state.records.size)
        assertEquals(ben.state.server.size, back[0].session.state.server.size)
        assertTrue("keine Hilfsdateien übrig", dir.listFiles()!!.all { it.name == "teams.json" })
        // unlesbare Datei: null (Aufrufer sichert sie als .defekt und meldet es), fehlende Datei: keine Teams
        f.writeText("[{\"membership\": ")
        assertNull(TeamRepository.load(f))
        assertEquals(0, TeamRepository.load(File(dir, "fehlt.json"))!!.size)
        dir.deleteRecursively()
    }
}
