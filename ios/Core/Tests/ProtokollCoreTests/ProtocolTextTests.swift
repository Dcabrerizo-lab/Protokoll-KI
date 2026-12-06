import Foundation
import XCTest
@testable import ProtokollCore

final class ProtocolTextTests: XCTestCase {
    func sample() -> Meeting {
        var m = Meeting(title: "Teamsitzung Dezember", createdAt: 1_764_590_000_000)
        m.template = "TEAMSITZUNG"
        m.durationSec = 1834
        m.speakers = [Speaker(id: 0, name: "Anna"), Speaker(id: 1, name: "Person 2")]
        m.segments = [Segment(speakerId: 0, start: 3, end: 8, text: "Wir starten mit dem Dienstplan."),
                      Segment(speakerId: 1, start: 9, end: 12, text: "Ich übernehme <das> & mehr.")]
        m.summary = Summary(overview: "Dienstplan und Feier besprochen.",
                            topics: [Topic(title: "Dienstplan", points: ["Januar bis Mitte Dezember"])],
                            decisions: ["Feier am 19.12."], openPoints: ["Raum klären"])
        m.tasks = [TaskItem(text: "Dienstplan | Januar erstellen", owner: "Ben", due: "15.12.2026"),
                   TaskItem(text: "Getränke bestellen", owner: "offen", due: "offen", done: true)]
        return m
    }

    func testMarkdown() {
        let md = ProtocolText.markdown(sample(), .init(transcript: true, folderName: "Team Nord"))
        XCTAssertTrue(md.hasPrefix("# Teamsitzung Dezember\n\n**Dokument:** Protokoll der Teamsitzung  \n"))
        XCTAssertTrue(md.contains("**Dauer:** 30:34  \n"))
        XCTAssertTrue(md.contains("**Ordner:** Team Nord  \n"))
        XCTAssertTrue(md.contains("**Anwesend:** Anna  \n\n## Überblick\n\nDienstplan und Feier besprochen.\n"))
        XCTAssertTrue(md.contains("### 1. Dienstplan\n\n- Januar bis Mitte Dezember\n"))
        XCTAssertTrue(md.contains("## Beschlüsse\n\n- Feier am 19.12.\n"))
        XCTAssertTrue(md.contains("| ☐ | Dienstplan / Januar erstellen | Ben | 15.12.2026 |"))
        XCTAssertTrue(md.contains("| ✓ | Getränke bestellen | offen | offen |"))
        XCTAssertTrue(md.contains("**Person 2** (0:09): Ich übernehme <das> & mehr."))
        XCTAssertTrue(md.contains("Moderation: ____"))
        XCTAssertTrue(md.hasSuffix("______________________________\n"))
    }

    func testHtmlEscapesAndNotes() {
        var m = sample()
        let h = ProtocolText.html(m, .init(transcript: true))
        XCTAssertTrue(h.contains("Ich übernehme &lt;das&gt; &amp; mehr."))
        XCTAssertFalse(h.contains("<das>"))
        XCTAssertTrue(h.contains("<h2>Aufgaben</h2><table class=\"tasks\">"))
        m.kind = "note"
        let md = ProtocolText.markdown(m)
        XCTAssertTrue(md.contains("**Art:** Sprachnotiz / Aktenvermerk"))
        XCTAssertTrue(md.contains("## Inhalt"))
        XCTAssertFalse(md.contains("Moderation"))
        XCTAssertFalse(md.contains("Transkript"))
    }

    func testTeamRecord() {
        let r = ProtocolText.teamRecord(sample(), taskIds: ["t-1"], sharedBy: "Anna")
        XCTAssertEqual(r["kind"]?.stringValue, "protocol")
        XCTAssertEqual(r["template"]?.stringValue, "Teamsitzung")
        XCTAssertEqual(r["participants"], .array([.string("Anna")]))
        XCTAssertEqual(r["decisions"], .array([.string("Feier am 19.12.")]))
        XCTAssertEqual(r["date"]?.intValue, 1_764_590_000_000)
    }
}

final class ConsentTests: XCTestCase {
    func testConsentNoteMatchesAndroid() throws {
        let utc = TimeZone(identifier: "UTC")!
        let checked = MeetingConsent(at: 1_796_738_700_000, participants: ["Anna", " Ben ", ""])
        XCTAssertEqual(checked.note(timeZone: utc), "Einwilligung der Anwesenden eingeholt am 08.12.2026 14:05 (abgehakt: Anna, Ben)")
        let spoken = MeetingConsent(method: MeetingConsent.spoken, at: 0, audioStart: 3.7, audioEnd: 72)
        XCTAssertEqual(spoken.note(), "Einwilligung der Anwesenden eingeholt (gesprochen, 0:03–1:12)")
        // JSON wie Android/PC, fehlende Felder mit Standardwerten
        let m = try JSONDecoder().decode(Meeting.self, from: Data(#"{"id":"x","consent":{"participants":["Anna"]}}"#.utf8))
        XCTAssertEqual(m.consent?.method, "abgehakt")
        XCTAssertTrue(ProtocolText.markdown(m, .init()).contains("Einwilligung der Anwesenden eingeholt (abgehakt: Anna)"))
    }
}
