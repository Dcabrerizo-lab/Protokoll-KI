package de.protokollki.data

import de.protokollki.engine.NoteDoc
import de.protokollki.engine.ProtocolGenerator
import de.protokollki.transfer.PcPackage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.TimeZone

/**
 * Sprachnotiz und Ordner wortgleich mit dem PC: dieselbe Datei (notiz_paritaet.json, pc/tools/make_notiz_golden.py)
 * prüft pc/tests/test_notiz.py. Dazu Abwärtsverträglichkeit, Austauschpaket, Filter und Ablage.
 */
class FoldersTest {
    private val golden = JSONObject(javaClass.classLoader!!.getResource("notiz_paritaet.json")!!.readText())
    private val tz: TimeZone = TimeZone.getTimeZone(golden.getString("tz"))
    private val at = golden.getLong("at")

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private fun folder(o: JSONObject) = Folder(o.getString("id"), o.getString("name"), o.getString("type"),
        o.getString("parentId"), o.getLong("createdAt"), o.getBoolean("archived"))

    @Test fun `vorlagen titel und regeln wie pc`() {
        assertEquals(golden.getString("rule"), NoteDoc.RULE)
        assertEquals(golden.getString("ruleEn"), NoteDoc.RULE_EN)
        assertEquals(golden.getDouble("shortSec").toFloat(), NoteDoc.SHORT_SEC)
        for (c in golden.getJSONArray("notes").objects()) {
            val b = c.getString("branche")
            val t = NoteDoc.template(b)
            assertEquals(b, c.getString("templateId"), NoteDoc.templateId(b))
            assertEquals(b, customTemplateFromJson(c.getJSONObject("template")), t)
            assertEquals(b, t, NoteDoc.builtin(c.getString("templateId")))
            assertTrue(NoteDoc.isBuiltin(c.getString("templateId")))
            assertEquals(b, c.getString("title"), NoteDoc.title(b, "Frau Meier", at, tz))
            assertEquals(b, c.getString("titleNoFolder"), NoteDoc.title(b, "  ", at, tz))
            val rule = listOf(ProtocolGenerator.customRule(t)!!, NoteDoc.RULE).joinToString("\n\n")
            assertEquals(b, c.getString("head"), ProtocolGenerator.templateHead(rule, golden.getString("header")))
            assertEquals(b, c.getString("grammar"), ProtocolGenerator.compact(ProtocolGenerator.sectionsGrammar(t.usedSections)))
            assertEquals(b, c.getString("noteGrammar"),
                ProtocolGenerator.compact(NoteDoc.limitGrammar(ProtocolGenerator.sectionsGrammar(t.usedSections))))
        }
        for (x in golden.getJSONArray("builtinUnknown").strings()) assertNull(x, NoteDoc.builtin(x))
        // eingebaute Notiz-Vorlage wird über die Vorlagenauswahl gefunden, ohne gespeichert zu sein
        assertEquals("Pflegebericht – Verlaufseintrag", NoteDoc.builtin("notiz-pflege")!!.documentTitle)
    }

    @Test fun `ordner json bereinigung und sortierung wie pc`() {
        val got = foldersFromJson(golden.getJSONArray("foldersIn"))
        assertEquals(golden.getJSONArray("folders").objects().map(::folder), got)
        assertEquals(golden.getJSONArray("sorted").strings(), Folders.sorted(got).map { it.id })
        val labels = golden.getJSONObject("typeLabels")
        for (k in labels.keys()) assertEquals(k, labels.getString(k), folderTypeLabel(k))
        val ref = golden.getJSONObject("folderRef")
        val r = folderRefJson(got.first { it.id == "f1" })
        assertEquals(ref.keys().asSequence().toSet(), r.keys().asSequence().toSet())
        for (k in ref.keys()) assertEquals(ref.getString(k), r.getString(k))
        // Rundreise
        assertEquals(got, foldersFromJson(JSONArray(foldersToJson(got).toString())))
        assertTrue(foldersFromJson(null).isEmpty())
        assertTrue(foldersFromJson(JSONArray("[1, \"x\", null]")).isEmpty())
    }

    @Test fun `verlauf eintraege und aufgaben wie pc`() {
        val ms = golden.getJSONArray("meetings").objects().map(::meetingFromJson)
        val fs = foldersFromJson(golden.getJSONArray("foldersIn")).associateBy { it.id }
        assertEquals(golden.getJSONArray("entries").strings(), Folders.entries("f1", ms).map { it.id })
        assertTrue(Folders.entries("", ms).isEmpty())
        val open = golden.getJSONArray("openTasks")
        assertEquals((0 until open.length()).map { open.getJSONArray(it).strings() },
            Folders.openTasks("f1", ms).map { (m, t) -> listOf(m.id, t.id) })
        val counts = golden.getJSONObject("counts")
        assertEquals(counts.keys().asSequence().toSet().associateWith { counts.getInt(it) }, Folders.counts(ms))
        fun same(key: String, m: Meeting) {
            val want = golden.getJSONObject(key)
            assertEquals(key, meetingFromJson(want), m)
            for (k in listOf("kind", "folderId")) assertEquals(key + "/" + k, want.has(k), m.toJson().has(k))
        }
        same("verlauf", Folders.verlauf(fs.getValue("f1"), ms, at + 60000, en = false, tz = tz))
        same("verlaufEn", Folders.verlauf(fs.getValue("f1"), ms, at + 60000, en = true, tz = tz))
        same("verlaufOne", Folders.verlauf(fs.getValue("f2"), ms, at, tz = tz))
        same("verlaufEmpty", Folders.verlauf(Folder("leer", "Leerer Ordner", Folder.TYPE_PROJEKT), ms, at, tz = tz))
    }

    @Test fun `meeting json mit kind und ordner, altes json unveraendert`() {
        for (o in golden.getJSONArray("meetings").objects()) {
            val m = meetingFromJson(o)
            for (k in listOf("kind", "folderId")) assertEquals(k, o.has(k), m.toJson().has(k))
            assertEquals(m, meetingFromJson(m.toJson()))
        }
        val note = meetingFromJson(golden.getJSONArray("meetings").getJSONObject(0))
        assertTrue(note.isNote)
        assertEquals("f1", note.folderId)
        val old = meetingFromJson(golden.getJSONObject("oldMeeting"))
        assertEquals(Meeting.KIND_MEETING, old.kind)
        assertEquals("", old.folderId)
        assertFalse(old.isNote)
        val out = old.toJson()
        assertFalse(out.has("kind"))
        assertFalse(out.has("folderId"))
        assertEquals(old, meetingFromJson(golden.getJSONObject("oldMeetingOut")))
    }

    @Test fun `filter nach ordner`() {
        val a = Meeting(id = "a", title = "A", createdAt = 1, audioFile = "", folderId = "f1")
        val b = Meeting(id = "b", title = "B", createdAt = 1, audioFile = "")
        assertTrue(MeetingFilter(folderId = "f1").matches(a))
        assertFalse(MeetingFilter(folderId = "f1").matches(b))
        assertTrue(MeetingFilter(folderId = "").matches(b))
        assertFalse(MeetingFilter(folderId = "").matches(a))
        assertTrue(MeetingFilter(folderId = "").isActive)
        assertFalse(MeetingFilter().isActive)
    }

    @Test fun `paket nimmt ordner mit und merge behaelt notiz`() {
        val f = Folder("f9", "Frau Meier", Folder.TYPE_KLIENT, createdAt = 5)
        val m = Meeting(id = "n1", title = "Pflegebericht", createdAt = 1, audioFile = "/x/audio.wav",
            kind = Meeting.KIND_NOTE, folderId = "f9", customTemplateId = "notiz-pflege", templateChosen = true)
        val out = ByteArrayOutputStream()
        val info = PcPackage.infoJson(m, "de", emptyList(), "", emptyList(), folder = f)
        assertEquals("f9", info.getJSONObject("folder").getString("id"))
        assertEquals(setOf("id", "name", "type"), info.getJSONObject("folder").keys().asSequence().toSet())
        PcPackage.write(out, info, null)
        val c = PcPackage.read(ByteArrayInputStream(out.toByteArray())) {}
        assertEquals(Folder("f9", "Frau Meier", Folder.TYPE_KLIENT), c.folder)
        assertTrue(c.meeting.isNote)
        assertEquals("f9", c.meeting.folderId)
        // Ordner passt nicht zur Besprechung oder fehlt: kein Eintrag (ältere Versionen sehen dieselbe Datei)
        assertFalse(PcPackage.infoJson(m.copy(folderId = ""), "de", emptyList(), "", emptyList(), folder = f).has("folder"))
        assertFalse(PcPackage.infoJson(m, "de", emptyList(), "", emptyList()).has("folder"))
        // vom PC zurück (dort ohne Ordner): Notiz und Ordner vom Handy bleiben
        val fromPc = c.meeting.copy(kind = Meeting.KIND_MEETING, folderId = "", status = MeetingStatus.DONE,
            summary = Summary(overview = "Vom PC"))
        val merged = PcPackage.merge(m, fromPc)
        assertTrue(merged.isNote)
        assertEquals("f9", merged.folderId)
        // Handy ohne Ordner, PC mit Ordner: Ordner vom PC
        assertEquals("f9", PcPackage.merge(m.copy(folderId = ""), c.meeting).folderId)
    }

    @Test fun `folderstore dauerhaft und ensure`() {
        val dir = Files.createTempDirectory("folders").toFile()
        FolderStore.resetForTests(dir)
        val f = FolderStore.create("  Frau\nMeier ", "Klient", now = 5)
        assertEquals("Frau Meier", f.name)
        assertEquals(Folder.TYPE_KLIENT, f.type)
        FolderStore.resetForTests(dir)
        assertEquals(f, FolderStore.get(f.id))
        FolderStore.update(f.id) { it.copy(archived = true) }
        FolderStore.resetForTests(dir)
        assertTrue(FolderStore.get(f.id)!!.archived)
        assertEquals(f.name, FolderStore.ensure(Folder(f.id, "anders", Folder.TYPE_PROJEKT)).name)
        val neu = FolderStore.ensure(Folder("x1", "Projekt X", Folder.TYPE_PROJEKT, createdAt = 7))
        assertEquals(7L, neu.createdAt)
        FolderStore.setLastUsed("x1")
        assertEquals("x1", FolderStore.lastUsed())
        FolderStore.remove(f.id)
        FolderStore.resetForTests(dir)
        assertNull(FolderStore.get(f.id))
        assertNotNull(FolderStore.get("x1"))
        java.io.File(dir, "folders.json").writeText("kaputt")
        FolderStore.resetForTests(dir)
        assertTrue(FolderStore.folders.value.isEmpty())
        dir.deleteRecursively()
    }

    @Test fun `aufgaben der notiz nachbereinigt wie pc`() {
        val tin = golden.getJSONArray("tasksIn").objects().map {
            TaskItem(it.getString("text"), it.getString("owner"), it.getString("due"), id = it.getString("id"), ref = it.getInt("ref"))
        }
        val want = golden.getJSONArray("tasksOut").objects().map {
            listOf(it.getString("text"), it.getString("owner"), it.getString("due"), it.getString("id"), it.getInt("ref").toString())
        }
        assertEquals(want, NoteDoc.cleanTasks(tin).map { listOf(it.text, it.owner, it.due, it.id, it.ref.toString()) })
        val inf = golden.getJSONObject("infinitives")
        for (w in inf.keys()) assertEquals(w, inf.getString(w), NoteDoc.infinitive(w))
        assertEquals(golden.getInt("maxTokens"), NoteDoc.MAX_TOKENS)
    }

    @Test fun `aufgaben aus dem diktat wie pc`() {
        for (c in golden.getJSONArray("dictation").objects()) {
            val want = if (c.isNull("task")) null else c.getJSONArray("task").let { it.getString(0) to it.getString(1) }
            assertEquals(c.getString("sentence"), want, NoteDoc.dictatedTask(c.getString("sentence")))
        }
        val tasks = golden.getJSONArray("modelTasks").objects().map {
            TaskItem(it.getString("text"), it.getString("owner"), it.getString("due"), ref = 0)
        }
        val texts = golden.getJSONArray("dictationTexts").let { a -> (0 until a.length()).map { a.getString(it) } }
        val out = NoteDoc.cleanTasks(NoteDoc.withDictated(tasks,
            NoteDoc.dictatedTasks(texts, java.time.LocalDate.parse(golden.getString("dictationDate")))))
        val want = golden.getJSONArray("dictatedOut").objects().map {
            listOf(it.getString("text"), it.getString("owner"), it.getString("due"), it.getInt("ref").toString())
        }
        assertEquals(want, out.map { listOf(it.text, it.owner, it.due, it.ref.toString()) })
    }
}
