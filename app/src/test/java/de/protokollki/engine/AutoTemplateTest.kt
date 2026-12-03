package de.protokollki.engine

import de.protokollki.data.Branche
import de.protokollki.data.CustomTemplate
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.Segment
import de.protokollki.data.TemplateChoice
import de.protokollki.data.TemplateSection
import de.protokollki.data.TemplateStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

/** Automatische Vorlagenwahl per Schlüsselwörtern: nur bei klarer Evidenz. */
class AutoTemplateTest {
    private fun segs(vararg t: String) = t.mapIndexed { i, s -> Segment(i % 2, i * 5f, i * 5f + 4f, s) }
    private val general = TemplateChoice()

    @After
    fun tearDown() = TemplateStore.init(Files.createTempDirectory("leer").toFile())

    @Test
    fun clearWorksCouncilMeeting() {
        val s = segs(
            "Ich eröffne die Betriebsratssitzung, wir sind beschlussfähig, alle wurden ordnungsgemäß geladen.",
            "Erster Punkt ist die Anhörung zur Versetzung von Frau Klein nach § 99.",
            "Der Betriebsrat stimmt der Versetzung zu. Dann die Betriebsvereinbarung zur Arbeitszeit.",
        )
        assertEquals(TemplateChoice(ProtocolTemplate.GREMIENSITZUNG), AutoTemplate.choose(s, emptyList(), Branche.ALLGEMEIN, general))
    }

    @Test
    fun clearHandover() {
        val s = segs(
            "Dann machen wir die Übergabe vom Frühdienst.",
            "Frau Kaiser hat gut geschlafen, Blutdruck 130 zu 80, Insulin wie gehabt.",
            "Bei Herrn Brandt bitte im Spätdienst die Lagerung beachten, die Trinkmenge war zu gering.",
        )
        assertEquals(TemplateChoice(ProtocolTemplate.UEBERGABE), AutoTemplate.choose(s, emptyList(), Branche.ALLGEMEIN, general))
    }

    @Test
    fun ordinaryMeetingStaysUnchanged() {
        val s = segs(
            "Guten Morgen zusammen, wir sprechen heute über den Umzug ins neue Büro.",
            "Die Möbel kommen am Dienstag, die Telefone richtet die IT ein.",
            "Frau Becker holt bitte drei Angebote für die Reinigung ein.",
        )
        assertNull(AutoTemplate.choose(s, emptyList(), Branche.ALLGEMEIN, general))
    }

    @Test
    fun weakOrMixedEvidenceIsNotEnough() {
        // ein einzelnes Wort genügt nicht
        assertNull(AutoTemplate.choose(segs("Der Urlaub ist genehmigt."), emptyList(), Branche.ALLGEMEIN, general))
        // Vereins- und Gremienwörter gemischt, kein klarer Sieger
        val mixed = segs("Der Verein und der Betriebsrat sprechen über das Sommerfest.")
        assertNull(AutoTemplate.choose(mixed, emptyList(), Branche.ALLGEMEIN, general))
        assertNull(AutoTemplate.choose(emptyList(), emptyList(), Branche.ALLGEMEIN, general))
    }

    @Test
    fun alreadySelectedTemplateIsNotSuggestedAgain() {
        val s = segs(
            "Willkommen zur Mitgliederversammlung des Vereins, wir sind beschlussfähig.",
            "Der Kassenwart trägt den Kassenbericht vor, danach die Entlastung des Vorstands.",
        )
        assertEquals(TemplateChoice(ProtocolTemplate.VEREINSSITZUNG), AutoTemplate.choose(s, emptyList(), Branche.ALLGEMEIN, general))
        assertNull(AutoTemplate.choose(s, emptyList(), Branche.ALLGEMEIN, TemplateChoice(ProtocolTemplate.VEREINSSITZUNG)))
    }

    @Test
    fun customTemplateKeywordsWin() {
        val own = CustomTemplate(name = "Wohngruppe Nord", sections = listOf(TemplateSection("Bewohner")),
            keywords = listOf("Wohngruppe", "Nachtbereitschaft", "Bewohnerrat"), branche = Branche.SOZIAL)
        TemplateStore.init(Files.createTempDirectory("vorlagen").toFile())
        TemplateStore.save(own)
        val s = segs(
            "Kurz zur Wohngruppe: die Nachtbereitschaft war ruhig.",
            "Der Bewohnerrat möchte im Mai einen Ausflug, die Wohngruppe plant das.",
        )
        assertEquals(TemplateChoice.of(own), AutoTemplate.choose(s, listOf(own), Branche.SOZIAL, general))
        // schon gewählt: kein Vorschlag
        assertNull(AutoTemplate.choose(s, listOf(own), Branche.SOZIAL, TemplateChoice.of(own)))
        // Stichwort nur einmal: zu wenig
        assertNull(AutoTemplate.choose(segs("Die Wohngruppe hat neue Stühle."), listOf(own), Branche.SOZIAL, general))
    }
}
