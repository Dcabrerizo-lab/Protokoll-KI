package de.protokollki.engine

import de.protokollki.data.Branche
import de.protokollki.data.Unterbereich
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularyTest {

    private fun fix(text: String, vararg terms: String) = Vocabulary.correct(text, terms.toList())

    @Test fun `name nach frau oder herr wird nie zum fachbegriff`() {
        val d = Branchenwortschatz.terms(Branche.MITBESTIMMUNG)
        assertEquals("Einstellung von Frau Gmav als Fachkraft.", Vocabulary.correct("Einstellung von Frau Gmav als Fachkraft.", emptyList(), d))
        assertEquals("Einstellung von Frau G-Maf als Fachkraft.", Vocabulary.correct("Einstellung von Frau G-Maf als Fachkraft.", emptyList(), d))
        assertEquals("Die GMAV hat getagt.", Vocabulary.correct("Die G-Maf hat getagt.", emptyList(), d))
        // auch wenn der Fachbegriff im eigenen Wörterbuch steht; ein eigener Name wird weiter eingesetzt
        val t = "Einstellung von Frau Graf als Fachkraft."
        assertEquals(t, Vocabulary.correct(t, d, d))
        assertEquals(t, Vocabulary.correct(t, listOf("GMAV"), emptyList()))
        assertEquals(t, Vocabulary.correct("Einstellung von Frau Graaf als Fachkraft.", listOf("Graf"), d))
    }

    @Test fun `koelner phonetik referenzwerte`() {
        // Referenzbeispiele aus der Literatur
        assertEquals("65752682", Vocabulary.colognePhonetic("Müller-Lüdenscheidt"))
        assertEquals(Vocabulary.colognePhonetic("Meier"), Vocabulary.colognePhonetic("Mayer"))
        assertEquals(Vocabulary.colognePhonetic("Schmidt"), Vocabulary.colognePhonetic("Schmitt"))
    }

    @Test fun `korrigiert falsch geschriebene namen nach klang`() {
        assertEquals("Frau Schmitt übernimmt das.", fix("Frau Schmidt übernimmt das.", "Schmitt"))
        assertEquals("Herr Meyer ruft an.", fix("Herr Maier ruft an.", "Meyer"))
        assertEquals("Wir sprechen mit Frau Kowalczyk.", fix("Wir sprechen mit Frau Kowaltschik.", "Kowalczyk"))
    }

    @Test fun `fachbegriffe und schreibweise`() {
        assertEquals("Der Antrag nach SGB XI läuft.", fix("Der Antrag nach sgb xi läuft.", "SGB XI"))
        assertEquals("Die Pflegekasse zahlt.", fix("Die Pflegekase zahlt.", "Pflegekasse"))
    }

    @Test fun `mehrwortbegriffe werden zusammen ersetzt`() {
        assertEquals("Das Haus Sonnenschein meldet sich.",
            fix("Das Haus Sonnenschain meldet sich.", "Haus Sonnenschein"))
    }

    @Test fun `satzzeichen und genitiv bleiben erhalten`() {
        assertEquals("Schmitts Antrag, Schmitt!", fix("Schmidts Antrag, Schmidt!", "Schmitt"))
    }

    @Test fun `keine fehlkorrekturen bei normalen woertern`() {
        val text = "Wir machen das morgen, danke für den Termin und die Woche."
        assertEquals(text, fix(text, "Marchen", "Mogen", "Termine", "Wache"))
        // unähnliche Wörter bleiben
        assertEquals("Herr Becker kommt.", fix("Herr Becker kommt.", "Schneider"))
        // kurze Begriffe werden nicht unscharf ersetzt
        assertEquals("Das ist gut.", fix("Das ist gut.", "Gut"))
    }

    @Test fun `leeres woerterbuch aendert nichts`() {
        assertEquals("Hallo Welt", fix("Hallo Welt"))
        assertEquals("", fix("", "Schmitt"))
    }

    // ------------------------------------------------------------ Branchen-Wortschatz

    private val sozial = Branchenwortschatz.terms(Branche.SOZIAL, Unterbereich.entries.toSet())
    private val alle = Branche.entries.flatMap { Branchenwortschatz.terms(it, Unterbereich.entries.toSet()) }
        .distinctBy { it.lowercase() }

    private fun dom(text: String, domain: List<String> = alle, own: List<String> = emptyList()) =
        Vocabulary.correct(text, own, domain)

    @Test fun `branchenbegriffe werden korrigiert wie von der spracherkennung verhoert`() {
        // echte Fehler der Spracherkennung (Parakeet) aus scripts/bench/branchen_bench.py
        assertEquals("der Hilfeplan liegt beim Kostenträger.", dom("der Hilfsplan liegt beim Kostenträger.", sozial))
        assertEquals("braucht der Dienstgeber die Zustimmung", dom("braucht der Dienstleber die Zustimmung"))
        assertEquals("Die AVR Diakonie und die MAVO regeln das", dom("Die AVR Diakonie und die Mavo regeln das"))
        assertEquals("die WfbM hat zugesagt, nach VwVfG", dom("die WFBM hat zugesagt, nach VWVFG"))
        assertEquals("wegen Kindeswohlgefährdung", dom("wegen Tindeswohlgefährdung"))
        assertEquals("eine Wechseldruckmatratze", dom("eine Wechseltruckmatraxe"))
        assertEquals("die Klageerwiderung", dom("die Klagewiderung"))
        assertEquals("laut Braden-Skala", dom("laut Bradenskalar"))
    }

    @Test fun `getrennt erkannte komposita werden zusammengesetzt`() {
        assertEquals("Die Pflegekasse zahlt.", dom("Die Pflege Kasse zahlt."))
        assertEquals("das Hilfeplangespräch ist am Montag", dom("das hilfplang sprech ist am Montag"))
        assertEquals("Das Ordnungsamt kommt.", Vocabulary.correct("Das Ordnungs Amt kommt.", listOf("Ordnungsamt")))
        // Funktionswörter und richtig getrennte Wortgruppen bleiben
        val ok = "Wir müssen die Hilfe planen, haben mehr Arbeit und fahren auf Sicht. Die gesamte Mitarbeitervertretung war da."
        assertEquals(ok, dom(ok))
        assertEquals("die Mitarbeit der Vertretung", dom("die Mitarbeit der Vertretung"))
    }

    @Test fun `sgb mit arabischer zahl wird roemisch`() {
        assertEquals("nach SGB XI und SGB VIII, SGB II-Leistungen", dom("nach SGB 11 und SGB acht, SGB 2-Leistungen"))
        assertEquals("Sozialgesetzbuch XII", dom("Sozialgesetzbuch zwölf"))
        assertEquals("SGB 15 bleibt", dom("SGB 15 bleibt"))
        // ohne Branchen-Wortschatz unverändert
        assertEquals("SGB 11", Vocabulary.correct("SGB 11", listOf("Schmitt")))
    }

    @Test fun `keine fehlkorrekturen durch branchenbegriffe`() {
        listOf(
            "Die Sitzung beginnt um neun, die Prüfung der Unterlagen dauert länger.",
            "Er hat sich eine Verletzung am Knie zugezogen, die Vernetzung im Stadtteil klappt gut.",
            "Die Medikation wurde angepasst, Meditation hilft ihr beim Einschlafen.",
            "In der Natur fühlt er sich wohl, der Besitzer des Hauses ist informiert.",
            "Die Mandanten haben angerufen, die Vorsitzenden der Ausschüsse auch.",
            "Die Hilfepläne liegen vor, die Pflegekassen zahlen, die Pflegegrade wurden erhöht.",
            "Im betreuten Wohnen ziehen zwei ein, die Gutachten des Medizinischen Dienstes fehlen.",
            "Das Absturzprotokoll liegt vor, die Fortsetzung folgt, die Satzung bleibt.",
            "Einstimmig angenommen. Gemeinnützig ist der Verein seit Jahren.",
        ).forEach { assertEquals(it, dom(it)) }
    }

    @Test fun `eigene begriffe haben vorrang vor branchenbegriffen`() {
        // eigener Name "Satzinger" wird nicht durch "Satzung" verdrängt; eigene Schreibweise gewinnt
        assertEquals("Frau Satzinger kommt.", dom("Frau Satzinger kommt.", own = listOf("Satzinger")))
        assertEquals("Die Hilfe-Plan-Akte", dom("Die hilfe-plan-akte", own = listOf("Hilfe-Plan-Akte")))
    }

    @Test fun `prompt bekommt eigene begriffe und nur vorkommende branchenbegriffe`() {
        val text = "Der Hilfeplan ist fertig. Die Pflegekassen zahlen nach SGB XI, die Medizinischen Dienste prüfen."
        val p = Vocabulary.forPrompt(text, listOf("Kowalczyk", "Haus Sonnenschein"), alle)
        assertEquals(listOf("Kowalczyk", "Haus Sonnenschein"), p.take(2))
        assertTrue(p.containsAll(listOf("Hilfeplan", "Pflegekasse", "SGB XI", "Medizinischer Dienst")))
        assertFalse(p.contains("Inobhutnahme"))
        assertFalse(p.contains("SGB XII"))
        assertTrue(p.size < 12)
        assertEquals(60, Vocabulary.forPrompt(text, (1..80).map { "Name$it" }, alle).size)
        assertEquals(listOf("A b"), Vocabulary.forPrompt(text, listOf("A b", " "), emptyList()))
    }

    @Test fun `prompt bekommt wohl verhoerte branchenbegriffe als schreibhilfe`() {
        // wie pc/tests/test_branchen.py::test_prompt_nahe_begriffe
        val text = "Zwei Angebote für einen gebrauchten neuen Sitzer.\nDie Tochter fragt nach dem Pflegekart.\n" +
            "Die Einstellung ist eigentlich gut, die Eingruppierung auch. Vier Nachtbereitschaften fehlen."
        assertEquals(listOf("Neunsitzer", "Pflegegrad"), Vocabulary.naheBegriffe(text, alle))
        val p = Vocabulary.forPrompt(text, listOf("Meyer"), alle)
        assertEquals("Meyer", p.first())
        assertEquals(listOf("Neunsitzer", "Pflegegrad"), p.takeLast(2))
        assertTrue(listOf("Freistellung", "Eigenmittel", "Umgruppierung").none { it in p })
        // schon erkannter Begriff ist kein Hörfehler eines ähnlichen
        assertFalse("SGB XII" in Vocabulary.forPrompt("Die Pflegekassen zahlen nach SGB XI.", emptyList(), alle))
        assertEquals(emptyList<String>(), Vocabulary.naheBegriffe(text, emptyList()))
    }

    @Test fun `angesprochene namen nach klang`() {
        val own = listOf("Schmidt", "Yilmaz", "Krüger", "Pflegekasse", "Becker")
        // Fremdsprachige Namen nach deutscher Aussprache erkannt
        assertEquals("Und Herr Yilmaz organisiert den Rollator.", Vocabulary.correct("Und Herr Jemats organisiert den Rollator.", own))
        assertEquals("Frau Becker, können Sie das?", Vocabulary.correct("Frau Böcker, können Sie das?", own))
        // Andere Namen, nicht angesprochene Wörter und zu große Abstände bleiben
        assertEquals("Herr Matz kommt morgen.", Vocabulary.correct("Herr Matz kommt morgen.", own))
        assertEquals("Frau Jansen ruft an.", Vocabulary.correct("Frau Jansen ruft an.", own))
        assertEquals("Herr Wart, ne?", Vocabulary.correct("Herr Wart, ne?", listOf("Wagner")))
        assertEquals("Die Jemats kommen.", Vocabulary.correct("Die Jemats kommen.", own))
        // Zwei gleich nahe Namen: keine Wahl
        assertEquals("Herr Jemats", Vocabulary.correct("Herr Jemats", listOf("Yilmaz", "Jilmatz")))
        assertEquals("jilmats", Vocabulary.sound("Yilmaz"))
    }

    @Test fun `verstuemmelte anrede vor eigenem namen`() {
        val own = listOf("Hoffmann", "Wolf", "Neumann", "Schmidt", "Becker")
        // Lärm/Hall: Anlaut von „Frau“ verschluckt (Stress-Szenarien)
        assertEquals("Dann beschließen wir, Frau Wolf fordert beim Hausarzt an.",
            Vocabulary.correct("Dann beschließen wir, Rau Wolf fordert beim Hausarzt an.", own))
        assertEquals("Dann vereinbaren wir Frau Schmidt beantragt bis zum 20. Dezember.",
            Vocabulary.correct("Dann vereinbaren wir Rausch mit beantragt bis zum 20. Dezember.", own))
        assertEquals("Herbert und Herr Becker.", Vocabulary.correct("Herbert und Her Becker.", own))
        // Ohne bekannten Namen oder bei echten Wörtern bleibt alles
        assertEquals("Der Raum ist rau. Rau Jansen ruft an.", Vocabulary.correct("Der Raum ist rau. Rau Jansen ruft an.", own))
        assertEquals("Hermann Wolf kommt.", Vocabulary.correct("Hermann Wolf kommt.", own))
        assertEquals("Rauch steigt auf.", Vocabulary.correct("Rauch steigt auf.", own))
        assertEquals("Frau Wolf kommt.", Vocabulary.correct("Frau Wolf kommt.", own))
    }

    @Test fun `name fuer ein gehoertes wort`() {
        val names = listOf("Wagner", "Becker", "Haus Sonnenschein", "Roth", "pflegekasse")
        assertEquals("Wagner", Vocabulary.nameFor("wagner", names))
        assertEquals("Roth", Vocabulary.nameFor("Roth", names))
        assertEquals("Wagner", Vocabulary.nameFor("Wartner", names))
        assertEquals("Becker", Vocabulary.nameFor("Böcker", names))
        assertEquals(null, Vocabulary.nameFor("Wart", names))
        assertEquals(null, Vocabulary.nameFor("Matz", names))
        assertEquals(null, Vocabulary.nameFor("Sonnenschein", names))
        assertEquals(null, Vocabulary.nameFor("Pflegekasse", names))
        assertEquals(null, Vocabulary.nameFor("Wagner", emptyList()))
    }

    @Test fun levenshtein() {
        assertEquals(0, Vocabulary.levenshtein("abc", "abc"))
        assertEquals(1, Vocabulary.levenshtein("schmidt", "schmitt"))
        assertEquals(3, Vocabulary.levenshtein("", "abc"))
    }

    @Test
    fun rememberedMishearingsAreFixedAsWholeWords() {
        val fx = Vocabulary.fixes(listOf("Vitalzeichen", "Digitalzeichen → Vitalzeichen", "Deutsch Abend -> heute Abend", "ab → xy"))
        assertEquals(listOf("Digitalzeichen" to "Vitalzeichen", "Deutsch Abend" to "heute Abend"), fx)
        assertEquals("Bitte Vitalzeichen und Digitalzeichenkontrolle prüfen.",
            Vocabulary.applyFixes("Bitte digitalzeichen und Digitalzeichenkontrolle prüfen.", fx))
        assertEquals("heute Abend kontrollieren", Vocabulary.applyFixes("Deutsch Abend kontrollieren", fx))
        assertEquals("Digitalzeichen → Vitalzeichen", Vocabulary.fixEntry(" Digitalzeichen", "Vitalzeichen "))
    }
}
