package de.protokollki.data

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Eigene Vorlagen: Speichern/Laden, Referenz per ID, Abwärtskompatibilität, Standardvorlage. */
class CustomTemplatesTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("vorlagen").toFile()
        TemplateStore.init(dir)
    }

    @After
    fun tearDown() {
        TemplateStore.init(Files.createTempDirectory("leer").toFile())
        dir.deleteRecursively()
    }

    private fun sample(name: String = "Übergabe Wohngruppe") = CustomTemplate(
        name = name,
        description = "Je Bewohner",
        documentTitle = "Übergabeprotokoll",
        sections = listOf(TemplateSection("Bewohner", "Je Bewohner: Befinden, Maßnahmen"), TemplateSection("Allgemein")),
        signatures = listOf("Übergebende Fachkraft"),
        showParticipants = false,
        branche = Branche.PFLEGE,
        keywords = listOf("Wohngruppe", "Bewohner"),
        base = ProtocolTemplate.UEBERGABE,
    )

    @Test
    fun jsonRoundTrip() {
        val t = sample()
        val back = customTemplateFromJson(JSONObject(t.toJson().toString()))
        assertEquals(t, back)
        // ohne Branche, unbekannte Basis
        val o = t.copy(branche = null).toJson().put("base", "GIBTSNICHT")
        val b2 = customTemplateFromJson(o)!!
        assertNull(b2.branche)
        assertEquals(ProtocolTemplate.ALLGEMEIN, b2.base)
        // unbrauchbare Einträge
        assertNull(customTemplateFromJson(JSONObject().put("id", "x")))
        assertNull(customTemplateFromJson(JSONObject().put("name", "x")))
    }

    @Test
    fun storeSavesAtomicallyAndReloads() {
        val a = sample("A"); val b = sample("B"); val c = sample("C")
        TemplateStore.save(a); TemplateStore.save(b); TemplateStore.save(c)
        TemplateStore.save(b.copy(description = "geändert"))          // gleiche ID: ersetzt, Platz bleibt
        TemplateStore.move(c.id, -1)
        assertEquals(listOf("A", "C", "B"), TemplateStore.templates.value.map { it.name })
        val copy = TemplateStore.duplicate(a.id)!!
        assertEquals("A (Kopie)", copy.name)
        assertTrue(copy.id != a.id && copy.id.startsWith(CustomTemplate.ID_PREFIX))
        TemplateStore.delete(c.id)
        TemplateStore.move(a.id, -1)                                   // schon oben: nichts passiert
        assertFalse(File(dir, "templates.json.tmp").exists())

        TemplateStore.init(dir)                                        // neu laden (App-Neustart)
        assertEquals(listOf("A", "A (Kopie)", "B"), TemplateStore.templates.value.map { it.name })
        assertEquals("geändert", TemplateStore.find(b.id)!!.description)
        assertNull(TemplateStore.find("gibt-es-nicht"))
    }

    @Test
    fun interruptedWriteKeepsTemplates() {
        TemplateStore.save(sample("A"))
        // Absturz zwischen Schreiben und Umbenennen: nur die Hilfsdatei ist vollständig
        File(dir, "templates.json").renameTo(File(dir, "templates.json.tmp"))
        TemplateStore.init(dir)
        assertEquals(listOf("A"), TemplateStore.templates.value.map { it.name })
        // kaputte Datei: leer statt Absturz
        File(dir, "templates.json").writeText("{kaputt")
        File(dir, "templates.json.tmp").delete()
        TemplateStore.init(dir)
        assertTrue(TemplateStore.templates.value.isEmpty())
    }

    @Test
    fun addMissingKeepsExisting() {
        val a = sample("A")
        TemplateStore.save(a)
        TemplateStore.addMissing(listOf(a.copy(name = "vom PC"), sample("Neu")))
        assertEquals(listOf("A", "Neu"), TemplateStore.templates.value.map { it.name })
    }

    @Test
    fun meetingReferencesTemplateById() {
        val t = sample()
        TemplateStore.save(t)
        val m = Meeting(id = "m1", title = "T", createdAt = 0, audioFile = "a.wav", customTemplateId = t.id, templateChosen = true)
        val back = meetingFromJson(JSONObject(m.toJson().toString()))
        assertEquals(t.id, back.customTemplateId)
        assertTrue(back.templateChosen)
        assertFalse(back.templateAuto)
        assertEquals("Übergabe Wohngruppe", back.templateChoice.label)
        assertEquals("Übergabeprotokoll", back.templateChoice.documentTitle)
        assertEquals(listOf("Übergebende Fachkraft"), back.templateChoice.signatures)
        assertTrue(back.templateChoice.isFormal)
        assertFalse(back.templateChoice.showParticipants)
        assertEquals(ProtocolTemplate.UEBERGABE, back.templateChoice.base)

        // Vorlage gelöscht bzw. unbekannte ID: „Allgemein“
        TemplateStore.delete(t.id)
        val gone = back.templateChoice
        assertNull(gone.custom)
        assertEquals(ProtocolTemplate.ALLGEMEIN, gone.builtin)
        assertEquals("Allgemein", gone.label)
        assertFalse(gone.isFormal)
    }

    @Test
    fun oldMeetingJsonStaysCompatible() {
        val old = JSONObject().put("id", "m1").put("title", "Alt").put("template", "FALLBESPRECHUNG")
        val m = meetingFromJson(old)
        assertNull(m.customTemplateId)
        assertFalse(m.templateChosen)
        assertEquals(ProtocolTemplate.FALLBESPRECHUNG, m.templateChoice.builtin)
        assertEquals("Protokoll der Fallbesprechung", m.templateChoice.documentTitle)
        // Eintrag mit null
        assertNull(meetingFromJson(old.put("customTemplateId", JSONObject.NULL)).customTemplateId)
    }

    @Test
    fun documentTitleFallsBackToName() {
        val t = sample().copy(documentTitle = " ")
        TemplateStore.save(t)
        assertEquals("Übergabe Wohngruppe", TemplateChoice.of(t).documentTitle)
    }

    @Test
    fun sectionsAreCleaned() {
        val t = sample().copy(sections = listOf(TemplateSection("  "), TemplateSection("Ter\"mine\\:", "a\n  b")))
        assertEquals(listOf(TemplateSection("Ter'mine/", "a b")), t.usedSections)
        assertEquals("Ter'mine/", t.copy(description = "").summaryLine)
    }

    @Test
    fun duplicateFromBuiltinKeepsLook() {
        ProtocolTemplate.entries.forEach { b ->
            val t = CustomTemplate.fromBuiltin(b)
            assertTrue(b.name, t.usedSections.isNotEmpty())
            assertEquals(b.signatures, t.signatures)
            assertEquals(b.documentTitle, t.documentTitle)
            assertEquals(b, t.base)
        }
    }

    @Test
    fun defaultTemplateCanBeCustomAndSurvivesBrancheChange() {
        val t = sample()
        TemplateStore.save(t)
        val s = SettingsState().withDefault(TemplateChoice.of(t))
        assertEquals(t.id, s.defaultCustomTemplateId)
        assertEquals(t.id, s.defaultChoice.custom?.id)
        val moved = s.withBranche(Branche.VEREIN)
        assertEquals(t.id, moved.defaultCustomTemplateId)
        assertEquals(ProtocolTemplate.ALLGEMEIN, moved.defaultTemplate)
        // zurück auf eine eingebaute
        val builtin = moved.withDefault(TemplateChoice(ProtocolTemplate.UEBERGABE))
        assertNull(builtin.defaultCustomTemplateId)
        assertEquals(ProtocolTemplate.UEBERGABE, builtin.defaultChoice.builtin)
        assertNotNull(builtin)
    }
}
