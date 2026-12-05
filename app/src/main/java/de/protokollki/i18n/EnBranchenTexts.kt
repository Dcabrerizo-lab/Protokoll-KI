package de.protokollki.i18n

/** Englische Texte der Branchen-Fassungen (BranchenUi.kt, VersionsLogic.kindLabel/kindHint). */
internal object EnBranchenTexts {
    fun map(): Map<String, String> = mapOf(
        // Bezeichnungen der Fassungen
        "SIS und Maßnahmenplan" to "SIS and care plan",
        "Teilhabeplan (ICF)" to "Participation plan (ICF)",
        "Verlaufsbericht" to "Progress report",
        "Stellungnahme an den Arbeitgeber" to "Statement to the employer",
        "Patientenbrief" to "Patient letter",
        "Mandantenmemo" to "Client memo",
        "Anhörungsprotokoll" to "Hearing record",
        "Bescheid-Bausteine" to "Decision text modules",
        "Mitgliederinfo" to "Member update",
        "Fortbildungsnachweis" to "Training certificate",
        "Fristen" to "Deadlines",
        "Risikohinweise" to "Risk notes",
        "ICD-10-Vorschläge" to "ICD-10 suggestions",
        "Beschlussprüfung" to "Resolution check",
        "Arztbrief-Entwurf" to "Draft medical report",
        "Dienstübergabe" to "Shift handover",
        "{0} für {1}" to "{0} for {1}",
        // Auswahl
        "Für {0}" to "For {0}",
        "Hilfeplan-Fortschreibung (§ 36 SGB VIII)" to "Care plan update (§ 36 SGB VIII)",
        "Übergabe je Bewohnerin und Bewohner" to "Handover per resident",
        "Teilhabeplan nach ICF" to "Participation plan based on ICF",
        "Verlaufsbericht an den Kostenträger" to "Progress report to the funding body",
        "Patientenbrief in einfacher Sprache" to "Patient letter in plain language",
        "Gesprächsnotiz und Mandantenmemo" to "Meeting note and client memo",
        "Fristen erkennen und berechnen" to "Detect and calculate deadlines",
        "Risikohinweise (Sturz, Haut, Ernährung …)" to "Risk notes (falls, skin, nutrition …)",
        "ICD-10-Vorschläge zum Bestätigen" to "ICD-10 suggestions to confirm",
        "Beschlussfähigkeit und Mehrheiten prüfen" to "Check quorum and majorities",
        "Ausgangslage, Ziele, Hilfen, Zuständigkeiten, nächster Termin." to
            "Situation, goals, support, responsibilities, next appointment.",
        "Besonderheiten und offene Aufgaben je Person für den Schichtwechsel." to
            "Notable events and open tasks per person for the shift change.",
        "Themenfelder 1–6, Hinweise zur Risikomatrix und Maßnahmenplan, wie besprochen." to
            "Topics 1–6, notes for the risk matrix and care plan, as discussed.",
        "Wünsche, ICF-Lebensbereiche, Förderfaktoren und Barrieren, Ziele und Maßnahmen." to
            "Wishes, ICF life areas, facilitators and barriers, goals and measures.",
        "Entwicklung, Stand der Ziele und weiterer Bedarf, mit Erinnerung an den nächsten Bericht." to
            "Development, goal status and further needs, with a reminder for the next report.",
        "Entwurf mit Beschluss und Gründen des Gremiums." to "Draft with the committee's resolution and reasons.",
        "Kurze Sätze, Fachwörter erklärt, immer ärztlich zu prüfen." to
            "Short sentences, technical terms explained, always to be checked by a doctor.",
        "Sachverhalt, Ziel, Fragen, Vorgehen, Fristen, fehlende Unterlagen." to
            "Facts, goal, questions, next steps, deadlines, missing documents.",
        "Niederschrift mit Belehrung, Erklärungen und weiterem Vorgehen." to
            "Record with instructions, statements and next steps.",
        "Sachverhalt und entscheidungserhebliche Punkte, ohne Entscheidung." to
            "Facts and points relevant to the decision, without a decision.",
        "Kurze Info an die Mitglieder, ohne interne Angelegenheiten." to "Short update for members, without internal matters.",
        "Teilnahmenachweis mit Thema, Teilnehmenden und Inhalten." to "Certificate of attendance with topic, participants and content.",
        "Ohne KI: fristgebundene Vorgänge mit Fristende, als Erinnerung übernehmbar." to
            "Without AI: matters with deadlines and their end date, can be added as reminders.",
        "Ohne KI: Fundstellen im Gespräch je Person, fachlich zu prüfen." to
            "Without AI: passages in the conversation per person, to be checked professionally.",
        "Ohne KI: nur im Gespräch genannte Diagnosen als ICD-10-Kategorie." to
            "Without AI: only diagnoses mentioned in the conversation, as ICD-10 category.",
        "Ohne KI: Beschlussfähigkeit und Mehrheit je Beschluss nach BGB und Satzung." to
            "Without AI: quorum and majority per resolution under the German Civil Code and the statutes.",
        // Eingaben
        "Rechtsgrundlage" to "Legal basis",
        "Im Gespräch erkannt: {0}. Bitte prüfen." to "Detected in the conversation: {0}. Please check.",
        "Nicht erkannt: bitte die Rechtsgrundlage Ihres Gremiums wählen." to "Not detected: please choose your committee's legal basis.",
        "Anwesend" to "Present",
        "Mitglieder" to "Members",
        "Beschlussfähig ab (Anzahl oder %)" to "Quorum from (number or %)",
        "laut Satzung, z. B. 10 oder 50%" to "per statutes, e.g. 10 or 50%",
        "Leer lassen, was Sie nicht wissen. Ohne Anwesende zählt die App die Teilnehmenden der Aufnahme." to
            "Leave empty what you don't know. Without a number present, the app counts the participants of the recording.",
        "Maßnahme (optional)" to "Measure (optional)",
        "Person oder Bereich (optional)" to "Person or area (optional)",
        "z. B. Einstellung Frau M." to "e.g. hiring Ms M.",
        "z. B. Frau Kaiser" to "e.g. Ms Kaiser",
        "Mit Person: Angaben zu anderen Klienten, Bewohnern oder Patienten werden weggelassen." to
            "With a person: details about other clients, residents or patients are left out.",
        "Nur ein Vorschlag: immer ärztlich zu prüfen. Kein Medizinprodukt." to
            "Only a suggestion: always to be checked by a doctor. Not a medical device.",
        "Ohne KI, nachrechenbar. Fristende ab dem Besprechungstag; das Eingangsdatum lässt sich danach ändern. Keine Rechtsberatung." to
            "Without AI, verifiable. Deadline counted from the meeting day; the date of receipt can be changed afterwards. Not legal advice.",
        // Karte
        "Als Erinnerung übernehmen" to "Add as reminder",
        "In den Aufgaben" to "In tasks",
        "Eingangsdatum ändern" to "Change date of receipt",
        "Erinnerung an den nächsten Bericht" to "Reminder for the next report",
        "Nächster Bericht: {0}" to "Next report: {0}",
        "In einem Monat" to "In one month",
        "In {0} Monaten" to "In {0} months",
    )
}
