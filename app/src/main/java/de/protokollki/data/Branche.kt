package de.protokollki.data

/**
 * Arbeitsfeld der Nutzerin bzw. des Nutzers (Einrichtung → Einstellungen). Bestimmt den
 * Fachwortschatz für die Schreibkorrektur und schlägt eine passende Standardvorlage vor.
 */
enum class Branche(val label: String, val description: String, val template: ProtocolTemplate) {
    ALLGEMEIN("Allgemein", "Ohne Fachwortschatz", ProtocolTemplate.ALLGEMEIN),
    MEDIZIN("Medizin / Praxis", "Arztpraxis, MVZ, Klinik", ProtocolTemplate.DIENSTBESPRECHUNG),
    PFLEGE("Pflege", "Ambulant, stationär, Tagespflege", ProtocolTemplate.UEBERGABE),
    SOZIAL("Wohlfahrtspflege und Soziale Arbeit", "Träger, Hilfeplanung, SGB I–XIV", ProtocolTemplate.FALLBESPRECHUNG),
    RECHT("Recht / Kanzlei", "Mandate, Fristen, Verfahren", ProtocolTemplate.ALLGEMEIN),
    VERWALTUNG("Behörde / Verwaltung", "Kommune, Amt, öffentlicher Dienst", ProtocolTemplate.DIENSTBESPRECHUNG),
    MITBESTIMMUNG("Betriebsrat und Mitarbeitervertretung", "BetrVG, MVG-EKD, MAVO, AVR", ProtocolTemplate.GREMIENSITZUNG),
    VEREIN("Verein", "Vorstand, Mitgliederversammlung", ProtocolTemplate.VEREINSSITZUNG);

    /** Ankreuzbare Unterbereiche dieser Branche (bisher nur Wohlfahrtspflege und Soziale Arbeit). */
    val subareas: List<Unterbereich> get() = Unterbereich.entries.filter { it.branche == this }

    companion object {
        fun of(name: String?): Branche = entries.firstOrNull { it.name == name } ?: ALLGEMEIN

        /**
         * Standardvorlage nach einem Branchenwechsel: Hat die Nutzerin die Vorlage der bisherigen
         * Branche nicht selbst geändert, gilt die Vorlage der neuen Branche – sonst bleibt ihre Wahl.
         */
        fun nextTemplate(current: ProtocolTemplate, old: Branche, new: Branche): ProtocolTemplate =
            if (current == old.template) new.template else current
    }
}

enum class Unterbereich(val label: String, val branche: Branche) {
    JUGENDHILFE("Jugendhilfe", Branche.SOZIAL),
    EINGLIEDERUNGSHILFE("Eingliederungshilfe", Branche.SOZIAL),
    ALTENHILFE("Altenhilfe", Branche.SOZIAL),
    BERATUNG("Beratung", Branche.SOZIAL),
    MIGRATION("Migration", Branche.SOZIAL);

    companion object {
        fun of(name: String?): Unterbereich? = entries.firstOrNull { it.name == name }
    }
}
