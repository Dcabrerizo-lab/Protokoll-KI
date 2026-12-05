package de.protokollki.i18n

/**
 * Englische Texte der Kurzfassung für Gäste in ihrer Sprache (Einstellung, Knöpfe, Bezeichnung). Eigener Teil
 * von [EnTexts]; dieselben Schlüssel stehen in den Tabellen der übrigen Oberflächensprachen.
 */
internal object EnGaesteTexts {
    fun map(): Map<String, String> = mapOf(
        "Kurzfassung für Gäste in ihrer Sprache" to "Summary for guests in their language",
        "Wenn in einer Besprechung mit deutschem Protokoll auch andere Sprachen gesprochen wurden: zusätzlich Kernpunkte, Beschlüsse und Aufgaben in jeder dieser Sprachen. Maschinell übersetzt, vor Weitergabe prüfen. Mit dem Modellpaket „Kompakt“ nur auf Knopfdruck am Protokoll." to "If other languages were also spoken in a meeting with German minutes: additionally key points, decisions and tasks in each of these languages. Machine-translated, check before passing it on. With the “Compact” model pack only on request, via the button on the minutes.",
        "Kurzfassung auf {0}" to "Summary in {0}",
        "Kurzfassung auf {0} (ungenauer)" to "Summary in {0} (less accurate)",
        "Kurzfassung in {0} erstellen" to "Create summary in {0}",
        "Kurzfassung in {0} erstellen (ungenauer)" to "Create summary in {0} (less accurate)",
        "In der Besprechung wurde auch in anderen Sprachen gesprochen. Kurzfassung für die Gäste in ihrer Sprache:" to "Other languages were also spoken in this meeting. Summary for the guests in their language:",
    )
}
