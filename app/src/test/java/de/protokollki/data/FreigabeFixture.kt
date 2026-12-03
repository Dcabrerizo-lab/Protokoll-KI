package de.protokollki.data

/** Fertige Besprechung (Gremiensitzung) für die Tests zu Freigabe und Verlauf. */
internal object FreigabeFixture {
    fun meeting(): Meeting = Meeting(
        id = "freigabe-1",
        title = "Sitzung des Vorstands",
        createdAt = 1_764_766_800_000L,
        durationSec = 1800f,
        audioFile = "",
        status = MeetingStatus.DONE,
        template = ProtocolTemplate.GREMIENSITZUNG,
        location = "Berlin",
        chair = "Anna Schmidt",
        minuteTaker = "Ben Kurz",
        agenda = listOf("Begrüßung", "Haushalt 2027"),
        segments = listOf(Segment(0, 0f, 4f, "Wir beginnen."), Segment(1, 4f, 9.5f, "Der Haushalt steht.")),
        speakers = listOf(Speaker(0, "Anna Schmidt")),
        summary = Summary(
            overview = "Der Vorstand berät den Haushalt. Er wird beschlossen.",
            topics = listOf(Topic("Haushalt", listOf("Entwurf liegt vor"), listOf(1))),
            decisions = listOf("Haushalt 2027 beschlossen (5 Ja, 0 Nein)"),
            openPoints = listOf("Kassenprüfung"),
            decisionRefs = listOf(1),
            openPointRefs = listOf(-1),
        ),
        tasks = listOf(
            TaskItem("Haushalt veröffentlichen", "Ben Kurz", "31.01.2027", id = "t1", ref = 1),
            TaskItem("Kassenprüfer anfragen", "offen", "offen", done = true, id = "t2"),
        ),
    )
}
