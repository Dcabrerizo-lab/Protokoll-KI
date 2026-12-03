package de.protokollki.i18n

/** Englische Texte zu „Ins Fachsystem“ und zum Beschlussregister (FachsystemDialog.kt, DecisionRegisterScreen.kt). */
internal object EnFachTexts {
    fun map(): Map<String, String> = mapOf(
        // Beschlussregister
        "umgesetzt" to "implemented",
        "entfällt" to "dropped",
        "überfällig" to "overdue",
        "angenommen" to "adopted",
        "abgelehnt" to "rejected",
        "vertagt" to "postponed",
        "Beschlussregister" to "Decision register",
        "{0} Beschlüsse · {1} offen · {2} überfällig" to "{0} decisions · {1} open · {2} overdue",
        "Exportieren" to "Export",
        "Als PDF" to "As PDF",
        "Als Word-Datei" to "As Word file",
        "Als CSV (Excel)" to "As CSV (Excel)",
        "Beschlüsse durchsuchen" to "Search decisions",
        "Alle Gremien/Arten" to "All committees/types",
        "{0} Beschlüsse" to "{0} decisions",
        "Keine Beschlüsse gefunden. Beschlüsse stammen aus den Protokollen (Abschnitt „Beschlüsse“)." to
            "No decisions found. Decisions come from the minutes (section “Decisions”).",
        "Stelle {0}" to "At {0}",
        "Frist {0} – überfällig" to "Due {0} – overdue",
        "Frist {0}" to "Due {0}",
        "Notiz: {0}" to "Note: {0}",
        "{0} offene Beschlüsse, {1} überfällig" to "{0} open decisions, {1} overdue",
        "{0} offene Beschlüsse" to "{0} open decisions",
        // Ins Fachsystem
        "Ins Fachsystem" to "To records system",
        "Datei konnte im Ordner nicht angelegt werden" to "Could not create the file in the folder",
        "Ordner nicht beschreibbar" to "Folder is not writable",
        "„{0}“ kopiert" to "“{0}” copied",
        "Ausgabe fehlgeschlagen: {0}" to "Output failed: {0}",
        "Zielsystem: {0}" to "Target system: {0}",
        "Dokumentart" to "Document type",
        "Ausformulierte Fassung vorhanden – bitte vor der Übernahme prüfen." to
            "A written-out version exists – please review before transferring it.",
        "Inhalt aus dem Protokoll." to "Content taken from the minutes.",
        "Noch keine ausformulierte Fassung dieser Art: Der Inhalt ist aus dem Protokoll zusammengestellt. Ausformulieren lässt sie sich hier am Handy oder am PC." to
            "No written-out version of this type yet: the content is compiled from the minutes. It can be written out here on the phone or on the PC.",
        "Entwurf wird erstellt …" to "Creating draft …",
        "Entwurf am Handy ausformulieren" to "Write out draft on the phone",
        "Name der Person unten eintragen, damit der Entwurf nur sie betrifft." to "Enter the person's name below so the draft covers only them.",
        "Felder zum Kopieren" to "Fields to copy",
        "{0} kopieren" to "Copy {0}",
        "Patient/Klient (optional, wird nicht gespeichert)" to "Patient/client (optional, not stored)",
        "Nummer" to "Number",
        "Geburtsdatum" to "Date of birth",
        "Nachname" to "Last name",
        "Vorname" to "First name",
        "Ausgabe" to "Output",
        "GDT-Ordner" to "GDT folder",
        "Entwurf aus einer KI-gestützten Auswertung – vor der Übernahme ins Fachsystem fachlich prüfen." to
            "Draft from an AI-assisted analysis – review professionally before transferring it to the records system.",
        "{0} im GDT-Ordner abgelegt" to "{0} saved to the GDT folder",
        "Keine passende Schrift auf dem Gerät gefunden – PDF/A nicht möglich." to "No suitable font found on the device – PDF/A not possible.",
        "Zielsystem" to "Target system",
        "nach Arbeitsfeld" to "by field of work",
        "GDT-Ausgabe" to "GDT output",
        "Ordner, den die Praxissoftware überwacht (z. B. ein synchronisierter Austauschordner). Ohne Ordner wird die GDT-Datei geteilt." to
            "Folder watched by the practice software (e.g. a synced exchange folder). Without a folder the GDT file is shared.",
        "Ordner wählen" to "Choose folder",
        "Ordner ändern" to "Change folder",
        "Kein Ordner" to "No folder",
        "Empfänger-Kürzel" to "Receiver ID",
        "Sender-Kürzel" to "Sender ID",
        "Dateiname: {0}" to "File name: {0}",
        "PDF/A daneben ablegen und verweisen" to "Save PDF/A alongside and reference it",
        "Nach Arbeitsfeld ({0})" to "By field of work ({0})",
        // Labels aus export/Fachsystem.kt (Zielsysteme, Dokumentarten, Formate, Felder)
        "Praxisverwaltung (GDT)" to "Practice management (GDT)",
        "Pflegesoftware" to "Care software",
        "Fachsoftware Soziale Arbeit" to "Social work software",
        "Klinik / FHIR-fähiges System" to "Hospital / FHIR-capable system",
        "Andere Software (CSV/JSON)" to "Other software (CSV/JSON)",
        "z. B. Medistar, CGM M1/ALBIS/TURBOMED, tomedo, T2med, x.isynet – Übernahme per GDT-Datei in die Karteikarte" to
            "e.g. Medistar, CGM M1/ALBIS/TURBOMED, tomedo, T2med, x.isynet – import into the patient record via GDT file",
        "z. B. MediFox, Vivendi, DAN, Connext, Senso – Pflegebericht Feld für Feld übernehmen oder als PDF/A ablegen" to
            "e.g. MediFox, Vivendi, DAN, Connext, Senso – transfer the care report field by field or file it as PDF/A",
        "z. B. Vivendi PD, OPEN/PROSOZ, Daarwin – Verlauf und Hilfeplan Feld für Feld übernehmen oder als PDF/A in die Fallakte" to
            "e.g. Vivendi PD, OPEN/PROSOZ, Daarwin – transfer progress notes and care plan field by field or as PDF/A into the case file",
        "Krankenhaus-, Pflege- oder Praxissysteme mit FHIR-Import (R4): Composition mit Abschnitten" to
            "Hospital, care or practice systems with FHIR import (R4): Composition with sections",
        "Dokumentenmanagement, Akten- oder Gremiensoftware: CSV, JSON oder PDF/A mit Metadaten" to
            "Document management, records or committee software: CSV, JSON or PDF/A with metadata",
        "Pflegebericht" to "Care report",
        "Verlaufsdokumentation / Aktenvermerk" to "Progress note / file note",
        "Arztbrief-/Befundentwurf" to "Draft doctor's letter / findings",
        "Hilfeplan-Fortschreibung" to "Care plan update",
        "Übergabebericht" to "Handover report",
        "In Zwischenablage (Feld für Feld)" to "To clipboard (field by field)",
        "GDT-Datei (Praxissoftware)" to "GDT file (practice software)",
        "PDF/A mit Metadaten" to "PDF/A with metadata",
        "FHIR-JSON (Composition)" to "FHIR JSON (Composition)",
        "CSV (Excel, Import)" to "CSV (Excel, import)",
        "JSON (strukturiert)" to "JSON (structured)",
        "Betreff" to "Subject",
        "Verfasst von" to "Written by",
        "Gesamttext" to "Full text",
    )
}
