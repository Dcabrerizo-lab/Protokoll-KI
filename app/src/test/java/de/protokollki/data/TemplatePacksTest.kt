package de.protokollki.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Vorlagenpakete (assets/vorlagenpakete.json, gleiche Datei im PC-Programm). */
class TemplatePacksTest {
    private val text = File("src/main/assets/vorlagenpakete.json").readText()
    private val packs = TemplatePacks.parse(text)

    @Test
    fun everyBrancheHasACompletePack() {
        assertEquals(Branche.entries.toSet(), packs.mapNotNull { it.branche }.toSet())
        val all = packs.flatMap { it.templates }.distinctBy { it.id }
        assertTrue(all.size >= 13)
        val builtin = ProtocolTemplate.entries.map { it.label }.toSet()
        for (t in all) {
            assertTrue(t.id, t.id.startsWith(TemplatePacks.ID_PREFIX))
            assertTrue(t.name, t.usedSections.size >= 5)
            assertFalse(t.name, t.name in builtin)
        }
        val names = all.map { it.name }.toSet()
        for (want in listOf("Pflegevisite", "Fallkonferenz § 8a SGB VIII", "Mandantengespräch", "BEM-Gespräch",
                "Personalgespräch mit MAV", "Vorstandssitzung", "Mitgliederversammlung")) {
            assertTrue(want, want in names)
        }
        val ordered = TemplatePacks.ordered(packs, Branche.PFLEGE)
        assertEquals(Branche.PFLEGE, ordered[0].branche)
        assertEquals(Branche.ALLGEMEIN, ordered[1].branche)
    }

    @Test
    fun importMergeAndExport() {
        val first = packs.first().templates.first()
        val file = JSONObject(customTemplatesToJson(listOf(first.copy(origin = CustomTemplate.ORIGIN_ORG, locked = true))).toString())
        val items = TemplatePacks.fromFile("﻿" + file)
        assertEquals(1, items.size)
        assertEquals(CustomTemplate.ORIGIN_USER, items[0].origin)
        assertFalse(items[0].locked)

        val org = CustomTemplate(id = first.id, name = "Org", sections = listOf(TemplateSection("A")), origin = CustomTemplate.ORIGIN_ORG)
        val m = TemplatePacks.merge(listOf(org), items)
        assertEquals(1, m.added.size)
        assertTrue(m.added[0].id != first.id)
        assertTrue(TemplatePacks.merge(items, items).added.isEmpty())

        val again = TemplatePacks.fromFile(TemplatePacks.toFile("Caritas", items))
        assertEquals(listOf(first.name), again.map { it.name })
        assertEquals("Caritas", JSONObject(TemplatePacks.toFile("Caritas", items)).getJSONObject("pack").getString("name"))
        assertThrows { TemplatePacks.fromFile("kein json") }
        assertThrows { TemplatePacks.fromFile("{\"templates\": []}") }
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        throw AssertionError("IllegalArgumentException erwartet")
    }
}
