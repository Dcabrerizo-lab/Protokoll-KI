package de.protokollki.i18n

import de.protokollki.engine.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Übersetzungstabellen: jeder Oberflächentext im Code hat eine englische Fassung mit denselben Platzhaltern. */
class TextsTest {

    private val key = Regex(
        """\b(?:tr|trf)\(\s*"((?:[^"\\]|\\.)*)"|\bTexts\.[tf]\(\s*[\w.]+\s*,\s*"((?:[^"\\]|\\.)*)""""
    )

    /** Kotlin-Stringliteral wie im Quelltext → Laufzeitwert (nur die vorkommenden Escapes). */
    private fun unescape(s: String) = s.replace("\\n", "\n").replace("\\\"", "\"").replace("\\$", "$").replace("\\\\", "\\")

    private fun sourceKeys(): Map<String, String> {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val keys = linkedMapOf<String, String>()
        root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") && it.name != "EnTexts.kt" }.forEach { f ->
            key.findAll(f.readText()).forEach { m ->
                val raw = m.groupValues[1].ifEmpty { m.groupValues[2] }
                if (raw.isNotEmpty() && !raw.contains("\${")) keys.putIfAbsent(unescape(raw), f.name)
            }
        }
        return keys
    }

    @Test
    fun everyUiTextHasEnglishTranslation() {
        val keys = sourceKeys()
        assertTrue("zu wenige Schlüssel gefunden: ${keys.size}", keys.size > 400)
        val missing = keys.filter { (k, _) -> !Texts.has(Lang.EN, k) }
        assertTrue("Ohne englische Übersetzung:\n" + missing.entries.joinToString("\n") { "${it.value}: ${it.key}" }, missing.isEmpty())
    }

    @Test
    fun placeholdersMatch() {
        val ph = Regex("""\{\d}""")
        val bad = Texts.table(Lang.EN)!!.filter { (de, en) ->
            ph.findAll(de).map { it.value }.sorted().toList() != ph.findAll(en).map { it.value }.sorted().toList()
        }
        assertTrue("Platzhalter verschieden: $bad", bad.isEmpty())
    }

    @Test
    fun germanIsIdentityAndFillWorks() {
        assertEquals("Einstellungen", Texts.t(Lang.DE, "Einstellungen"))
        assertEquals("Settings", Texts.t(Lang.EN, "Einstellungen"))
        assertEquals("Unbekannter Text", Texts.t(Lang.EN, "Unbekannter Text"))
        assertEquals("3 Aufgaben", Texts.f(Lang.DE, "{0} Aufgaben", 3))
        assertEquals("open", Texts.openValue("offen", Lang.EN))
        assertEquals("offen", Texts.openValue("offen", Lang.DE))
        assertEquals("Summarising part 2 of 3 …", Texts.progress(Lang.EN, "Fasse Abschnitt 2 von 3 zusammen …"))
        assertEquals("Finding tasks (1/2) …", Texts.progress(Lang.EN, "Ermittle Aufgaben (1/2) …"))
    }
}
