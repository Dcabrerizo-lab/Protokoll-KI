package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Vorlagen der Einrichtung (Hausserver): neue JSON-Felder, Abgleich, Entkoppeln. */
class OrgTemplatesTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("orgvorlagen").toFile()
        TemplateStore.init(dir)
    }

    @After
    fun tearDown() {
        TemplateStore.init(Files.createTempDirectory("leer").toFile())
        dir.deleteRecursively()
    }

    private fun user(id: String, name: String = id) =
        CustomTemplate(id = id, name = name, sections = listOf(TemplateSection("A")))

    private fun org(id: String, name: String = id, at: Long = 1L) = CustomTemplate(
        id = id, name = name, sections = listOf(TemplateSection("A")),
        origin = CustomTemplate.ORIGIN_ORG, locked = true, updatedAt = at, orgName = "Puckenhof",
    )

    @Test
    fun defaultFieldsAreNotWritten() {
        val o = user("eigen-1").toJson()
        assertEquals(
            // wie bisher, keine neuen Schlüssel (branche = null schreibt org.json nicht)
            setOf("id", "name", "description", "documentTitle", "sections", "signatures", "showParticipants",
                "keywords", "base"),
            o.keys().asSequence().toSet(),
        )
        val back = customTemplateFromJson(JSONObject(o.toString()))!!
        assertEquals(CustomTemplate.ORIGIN_USER, back.origin)
        assertFalse(back.locked)
        assertEquals(0L, back.updatedAt)
        assertEquals("", back.orgName)
        assertFalse(back.isOrg)
    }

    @Test
    fun orgFieldsRoundTrip() {
        val t = org("org-1", at = 1764590000123L)
        val o = t.toJson()
        assertEquals("org", o.getString("origin"))
        assertTrue(o.getBoolean("locked"))
        assertEquals(1764590000123L, o.getLong("updatedAt"))
        assertEquals("Puckenhof", o.getString("orgName"))
        assertEquals(t, customTemplateFromJson(JSONObject(o.toString())))
        assertEquals(listOf(t), customTemplatesFromJson(JSONObject(customTemplatesToJson(listOf(t)).toString())))
    }

    @Test
    fun readsJsonWrittenByPythonAndRejectsJunk() {
        // so schreibt pc/pkpc/templates.py bzw. GET /api/v1/templates eine Vorlage der Einrichtung
        val py = JSONObject(
            """{"id": "org-ab12", "name": "Übergabe", "description": "", "documentTitle": "Übergabeprotokoll",
               "sections": [{"title": "Bewohner", "hint": "Befinden"}], "signatures": ["Leitung"],
               "showParticipants": true, "branche": null, "keywords": [], "base": "UEBERGABE",
               "origin": "org", "locked": true, "updatedAt": 1796299910107, "orgName": "Puckenhof"}""",
        )
        val t = customTemplateFromJson(py)!!
        assertTrue(t.isOrg && t.locked)
        assertEquals(1796299910107L, t.updatedAt)
        assertEquals(ProtocolTemplate.UEBERGABE, t.base)
        val junk = customTemplateFromJson(JSONObject(py.toString()).put("origin", "x").put("locked", "ja").put("updatedAt", -5))!!
        assertEquals(CustomTemplate.ORIGIN_USER, junk.origin)
        assertFalse(junk.locked)
        assertEquals(0L, junk.updatedAt)
    }

    @Test
    fun mergeInsertsUpdatesRemovesAndKeepsUserTemplates() {
        val local = listOf(user("eigen-1"), org("org-a", "Alt A"), user("eigen-2"), org("org-weg"))
        val server = listOf(org("org-a", "Neu A", at = 2), org("org-neu"))
        val merged = mergeOrgTemplates(local, server)
        assertEquals(listOf("eigen-1", "org-a", "eigen-2", "org-neu"), merged.map { it.id })
        assertEquals("Neu A", merged[1].name)
        assertEquals(local[0], merged[0])
        assertEquals(local[2], merged[2])
    }

    @Test
    fun mergeForcesOrgAndLockedAndNeverOverwritesUserTemplate() {
        val mine = user("gleich", "Meine")
        val unlocked = CustomTemplate(id = "org-x", name = "X")          // Server schickt ohne Kennzeichen
        val merged = mergeOrgTemplates(listOf(mine), listOf(user("gleich", "Fremd"), unlocked, unlocked))
        assertEquals(listOf("gleich", "org-x"), merged.map { it.id })
        assertEquals("Meine", merged[0].name)
        assertFalse(merged[0].isOrg)
        assertTrue(merged[1].isOrg && merged[1].locked)
    }

    @Test
    fun emptyServerListRemovesAllOrgTemplates() {
        val merged = mergeOrgTemplates(listOf(org("org-a"), user("eigen-1")), emptyList())
        assertEquals(listOf("eigen-1"), merged.map { it.id })
    }

    @Test
    fun storeApplyPersistsAndUnpairRemovesOrg() {
        TemplateStore.save(user("eigen-1"))
        val payload = JSONObject().put("updatedAt", 5).put("orgName", "Puckenhof")
            .put("templates", JSONArray().put(CustomTemplate(id = "org-1", name = "Haus", sections = listOf(TemplateSection("A"))).toJson()))
        assertTrue(TemplateStore.applyOrgTemplates(orgTemplatesFromJson(payload)))
        assertFalse(TemplateStore.applyOrgTemplates(orgTemplatesFromJson(payload)))   // unverändert
        val o = TemplateStore.find("org-1")!!
        assertTrue(o.isOrg && o.locked)
        assertEquals("Puckenhof", o.orgName)

        TemplateStore.init(dir)                         // neu laden: Felder überleben das Speichern
        assertEquals(o, TemplateStore.find("org-1"))

        TemplateStore.removeOrgTemplates()
        assertEquals(listOf("eigen-1"), TemplateStore.templates.value.map { it.id })
    }

    @Test
    fun duplicateOfOrgTemplateIsOwnEditableTemplate() {
        TemplateStore.applyOrgTemplates(listOf(org("org-1", "Haus")))
        val copy = TemplateStore.duplicate("org-1")!!
        assertFalse(copy.isOrg)
        assertFalse(copy.locked)
        assertEquals(0L, copy.updatedAt)
        assertEquals("", copy.orgName)
        assertTrue(copy.id.startsWith(CustomTemplate.ID_PREFIX))
    }

    @Test
    fun orgFirstForDisplayAndMoveStaysWithinGroup() {
        TemplateStore.save(user("eigen-1", "A"))
        TemplateStore.applyOrgTemplates(listOf(org("org-1", "Haus"), org("org-2", "Fall")))
        TemplateStore.save(user("eigen-2", "B"))
        // gespeichert: A, Haus, Fall, B – angezeigt: Vorlagen der Einrichtung zuerst
        assertEquals(listOf("eigen-1", "org-1", "org-2", "eigen-2"), TemplateStore.templates.value.map { it.id })
        assertEquals(listOf("org-1", "org-2", "eigen-1", "eigen-2"), orgFirst(TemplateStore.templates.value).map { it.id })
        // B nach oben: springt über die Vorlagen der Einrichtung zu A
        TemplateStore.move("eigen-2", -1)
        assertEquals(listOf("eigen-2", "eigen-1"), orgFirst(TemplateStore.templates.value).filterNot { it.isOrg }.map { it.id })
        // ganz oben bzw. unten in der Gruppe: nichts passiert
        TemplateStore.move("eigen-2", -1)
        TemplateStore.move("eigen-1", 1)
        assertEquals(listOf("org-1", "org-2", "eigen-2", "eigen-1"), orgFirst(TemplateStore.templates.value).map { it.id })
    }

    @Test
    fun applyMarksUpdateTimeOnlyWhenChanged() {
        val before = TemplateStore.orgUpdatedAt.value
        assertFalse(TemplateStore.applyOrgTemplates(emptyList()))
        assertEquals(before, TemplateStore.orgUpdatedAt.value)
        assertTrue(TemplateStore.applyOrgTemplates(listOf(org("org-1"))))
        assertTrue(TemplateStore.orgUpdatedAt.value >= before && TemplateStore.orgUpdatedAt.value > 0L)
    }
}
