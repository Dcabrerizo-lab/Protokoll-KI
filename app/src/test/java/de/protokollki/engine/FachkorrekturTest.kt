package de.protokollki.engine

import de.protokollki.data.Branche
import de.protokollki.data.Unterbereich
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zweiter Korrekturschritt des Branchen-Wortschatzes (wie pc/tests/test_fachkorrektur.py). */
class FachkorrekturTest {

    private fun dom(b: Branche) = Branchenwortschatz.terms(b, Unterbereich.entries.toSet())

    private val alle by lazy {
        Branche.entries.flatMap { dom(it) }.map { it.trim() }.filter { it.length >= 2 }.distinctBy { it.lowercase() }
    }

    private fun fix(text: String, b: Branche) = Vocabulary.correct(text, emptyList(), dom(b))

    @Test fun `buchstabierte und verhoerte abkuerzungen`() {
        assertEquals("nach dem BTHG läuft", fix("nach dem be te ha ge läuft", Branche.SOZIAL))
        assertEquals("die WfbM hat zugesagt", fix("die WFBN hat zugesagt", Branche.SOZIAL))
        assertEquals("Laut BetrVG hat", fix("Laut BTRVG hat", Branche.MITBESTIMMUNG))
        assertEquals("nach TVöD zustimmen", fix("nach TfÖD zustimmen", Branche.VERWALTUNG))
        assertEquals("das BTHG gilt", fix("das BTH gilt", Branche.SOZIAL))
        // "SGB" allein passt zu vielen Büchern: bleibt
        assertEquals("nach SGB XI und SGB II-Leistungen", fix("nach SGB 11 und SGB 2-Leistungen", Branche.SOZIAL))
    }

    @Test fun `verhoerte zerlegte und abgeschnittene fachwoerter`() {
        assertEquals("macht die Blutentnahme und", fix("macht die Blutentnah und", Branche.MEDIZIN))
        assertEquals("Ein Zugewinnausgleich und", fix("Ein Zugebinn Ausgleich und", Branche.RECHT))
        assertEquals("über den TI-Konnektor verschickt", fix("über den TI-Connector verschickt", Branche.MEDIZIN))
        assertEquals("brauchen eine Folgeverordnung vom", fix("brauchen eine Folge für Ordnung vom", Branche.PFLEGE))
        assertEquals("liegt beim Kostenträger.", fix("liegt beim Kostenträge.", Branche.SOZIAL))
        assertEquals("bei der Pflegekasse.", fix("bei der Fliegekasse.", Branche.PFLEGE))
        assertEquals("die Jugend- und Auszubildendenvertretung wird", fix("die Jugend und auszubildenden Vertretung wird", Branche.MITBESTIMMUNG))
        assertEquals("Das Demenzcafé und", fix("Das Demenscaffee und", Branche.SOZIAL))
    }

    @Test fun `richtige woerter bleiben`() {
        listOf(
            "Die Mitarbeit der Vertretung ist wichtig." to Branche.MITBESTIMMUNG,
            "Die gesamte Mitarbeitervertretung war da." to Branche.MITBESTIMMUNG,
            "Der medizinische Dienst kommt, die medizinische Fachangestellte auch." to Branche.PFLEGE,
            "Bei der eingeschränkten Mitbestimmung gilt das." to Branche.MITBESTIMMUNG,
            "Die Kassenärztliche Vereinigung hat die Abrechnung zurückgeschickt." to Branche.MEDIZIN,
            "Die Prüfung der Unterlagen dauert, die Werkstatt ruft an." to Branche.VERWALTUNG,
            "Die Bürgermeister tagen, die Klassenfahrt ist beschlossen." to Branche.VEREIN,
            "Die Kostenträgern schreiben wir, die Rücklage reicht." to Branche.SOZIAL,
        ).forEach { (t, b) -> assertEquals(t, fix(t, b)) }
        // eigene Begriffe und Namen werden nie zu Fachbegriffen
        assertEquals("Herr Markomar kommt.", Vocabulary.correct("Herr Markomar kommt.", listOf("Markomar"), dom(Branche.MEDIZIN)))
    }

    /** Normale Sätze (Fehlkorrekturen aus dem Europarl-Test), mit dem Wortschatz aller Branchen. */
    @Test fun `normale saetze bleiben`() {
        listOf(
            "Das hat man dann gesagt.",
            "Das Personal hat zugestimmt.",
            "Die EU-Haushaltsmittel reichen.",
            "Erste Gespräche laufen.",
            "Wir tragen die volle Verantwortung.",
            "Die Paritätische Versammlung tagt.",
            "Ein sozialgerechtes Handeln ist nötig.",
            "Das passt zu den sozialen Gegebenheiten.",
            "Wir helfen mit Aufenthaltserlaubnissen.",
            "Die GATT-Verhandlungen laufen.",
            "Die erste Beratung ist kostenlos.",
        ).forEach { assertEquals(it, Vocabulary.correct(it, emptyList(), alle)) }
    }

    /** Gleiche Ergebnisse wie die PC-Version auf echten Erkennungsergebnissen (scripts/bench/fach_faelle.py). */
    @Test fun `paritaet mit der pc version`() {
        val cases = JSONArray(javaClass.classLoader!!.getResource("fachkorrektur_faelle.json")!!.readText())
        assertTrue(cases.length() > 200)
        val diffs = mutableListOf<String>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val b = c.getString("branche")
            val terms = if (b == "ALLE") alle else dom(Branche.valueOf(b))
            val got = Vocabulary.correct(c.getString("text"), emptyList(), terms)
            if (got != c.getString("erwartet")) diffs += "${c.getString("text")}\n  PC:  ${c.getString("erwartet")}\n  App: $got"
        }
        assertTrue("${diffs.size} Abweichungen:\n" + diffs.take(10).joinToString("\n"), diffs.isEmpty())
    }
}
