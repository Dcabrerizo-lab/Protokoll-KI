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

    /**
     * Sichtbare Texte stehen nicht fest auf Deutsch im Code (sonst bleibt z. B. die englische Oberfläche teilweise
     * deutsch, ohne dass [everyUiTextHasEnglishTranslation] es merkt). Geprüft werden Text("…"), Bedienhilfe-Texte
     * (contentDescription), Systemdialoge und Toasts; Zahlen, Platzhalter und technische Kennungen sind erlaubt.
     */
    @Test
    fun noHardcodedGermanUiTexts() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val literal = Regex("""(?:\bText\(|contentDescription\s*=\s*|setTitle\(|setSubtitle\(|makeText\([^,]+,\s*)"((?:[^"\\]|\\.)*)"""")
        val allowed = setOf("protokollki://pair?…")
        val bad = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") && it.parentFile.name != "i18n" }.forEach { f ->
            f.readLines().forEachIndexed { i, line ->
                literal.findAll(line).forEach { m ->
                    val raw = m.groupValues[1]
                    val plain = raw.replace(Regex("""\$\{[^}]*}|\$\w+"""), "").substringBefore("\${")
                    if (raw !in allowed && !plain.startsWith("SHA-256") && Regex("[A-Za-zÄÖÜäöüß]{4,}").containsMatchIn(plain)) {
                        bad += "${f.name}:${i + 1}: $raw"
                    }
                }
            }
        }
        assertTrue("Fest eingetragene Texte ohne tr():\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun placeholdersMatch() {
        val ph = Regex("""\{\d}""")
        val bad = Texts.table(Lang.EN)!!.filter { (de, en) ->
            ph.findAll(de).map { it.value }.sorted().toList() != ph.findAll(en).map { it.value }.sorted().toList()
        }
        assertTrue("Platzhalter verschieden: $bad", bad.isEmpty())
    }

    /** Weitere Oberflächensprachen: jeder Schlüssel der englischen Tabelle (und jeder Quelltext-Schlüssel) übersetzt. */
    @Test
    fun everyUiLanguageHasAllTexts() {
        val keys = sourceKeys().keys + Texts.table(Lang.EN)!!.keys
        for (l in Lang.uiLanguages.filter { it != Lang.DE && it != Lang.EN }) {
            val table = Texts.table(l)!!
            assertTrue("$l: keine eigene Tabelle", table !== Texts.table(Lang.EN))
            val missing = keys.filter { !table.containsKey(it) || table[it].isNullOrBlank() }
            assertTrue("$l ohne Übersetzung:\n" + missing.joinToString("\n"), missing.isEmpty())
        }
    }

    @Test
    fun placeholdersMatchInAllLanguages() {
        val ph = Regex("""\{\d}""")
        for (l in Lang.uiLanguages.filter { it != Lang.DE }) {
            val bad = Texts.table(l)!!.filter { (de, v) ->
                ph.findAll(de).map { it.value }.sorted().toList() != ph.findAll(v).map { it.value }.sorted().toList() ||
                    de.contains("%.1f") != v.contains("%.1f") ||
                    // zusammengesetzte Textbausteine behalten Leerzeichen am Rand
                    de.startsWith(" ") != v.startsWith(" ") || de.endsWith(" ") != v.endsWith(" ")
            }
            assertTrue("$l: Platzhalter/Leerzeichen verschieden: $bad", bad.isEmpty())
        }
    }

    /** Datums- und Zahlenformate der Übersetzungen sind gültig (sonst Absturz beim Anzeigen). */
    @Test
    fun formatsAreValidInAllLanguages() {
        for (l in Lang.uiLanguages) {
            for (k in listOf("EEE, d. MMMM yyyy", "dd.MM.yyyy", "EEEE, d. MMMM", "EEEE, d. MMMM yyyy")) {
                val out = java.text.SimpleDateFormat(Texts.t(l, k), l.locale).format(java.util.Date(1795392000000))
                assertTrue("$l $k: $out", out.contains("2026") || !k.contains("yyyy"))
            }
            // Speichergröße: Zahl erscheint (Einheit je Sprache, z. B. „ГБ“)
            assertTrue(String.format(java.util.Locale.ROOT, Texts.t(l, "%.1f GB"), 2.5).contains("2.5"))
        }
    }

    @Test
    fun otherMeetingLanguagesUseEnglishHeadings() {
        assertEquals("Tasks", Texts.t(Lang.FR, "Aufgaben"))
        assertEquals("Görevler", Texts.t(Lang.TR, "Aufgaben"))
        assertEquals("Zadania", Texts.t(Lang.PL, "Aufgaben"))
        assertEquals("Turkish", Texts.t(Lang.EN, "Türkisch"))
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
