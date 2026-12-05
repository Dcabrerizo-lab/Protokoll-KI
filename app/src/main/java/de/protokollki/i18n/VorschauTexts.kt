package de.protokollki.i18n

/**
 * Texte der Protokoll-Vorschau während des Schreibens (ui/screens/ProtocolPreviewCard.kt).
 * Eigener Teil der Übersetzungstabellen (leichtere Zusammenführung paralleler Arbeiten).
 */
internal object VorschauTexts {
    fun en(): Map<String, String> = mapOf(
        "Vorschau – wird noch geschrieben" to "Preview – still being written",
        "Abschnitte erscheinen, sobald sie geschrieben sind. Namen und Fristen werden zum Schluss noch geprüft." to
            "Sections appear as soon as they are written. Names and deadlines are checked at the end.",
    )
    fun tr(): Map<String, String> = mapOf(
        "Vorschau – wird noch geschrieben" to "Önizleme – hâlâ yazılıyor",
        "Abschnitte erscheinen, sobald sie geschrieben sind. Namen und Fristen werden zum Schluss noch geprüft." to
            "Bölümler yazılır yazılmaz görünür. İsimler ve son tarihler en sonda kontrol edilir.",
    )
    fun ar(): Map<String, String> = mapOf(
        "Vorschau – wird noch geschrieben" to "معاينة – لا تزال قيد الكتابة",
        "Abschnitte erscheinen, sobald sie geschrieben sind. Namen und Fristen werden zum Schluss noch geprüft." to
            "تظهر الأقسام فور كتابتها. يتم التحقق من الأسماء والمواعيد النهائية في النهاية.",
    )
    fun pl(): Map<String, String> = mapOf(
        "Vorschau – wird noch geschrieben" to "Podgląd – wciąż powstaje",
        "Abschnitte erscheinen, sobald sie geschrieben sind. Namen und Fristen werden zum Schluss noch geprüft." to
            "Sekcje pojawiają się, gdy tylko zostaną napisane. Nazwiska i terminy są sprawdzane na końcu.",
    )
    fun ru(): Map<String, String> = mapOf(
        "Vorschau – wird noch geschrieben" to "Предпросмотр – ещё пишется",
        "Abschnitte erscheinen, sobald sie geschrieben sind. Namen und Fristen werden zum Schluss noch geprüft." to
            "Разделы появляются, как только они написаны. Имена и сроки проверяются в конце.",
    )
    fun uk(): Map<String, String> = mapOf(
        "Vorschau – wird noch geschrieben" to "Попередній перегляд – ще пишеться",
        "Abschnitte erscheinen, sobald sie geschrieben sind. Namen und Fristen werden zum Schluss noch geprüft." to
            "Розділи з’являються, щойно їх написано. Імена та терміни перевіряються наприкінці.",
    )
}
