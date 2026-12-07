import XCTest
@testable import ProtokollCore

final class NextMeetingTests: XCTestCase {
    func testWieTerminPy() {
        XCTAssertEqual(NextMeeting.find(["Die nächste Them Sitzung ist am vierzehnten Dezember."]), .init(label: "Sitzung", day: 14, month: 12))
        XCTAssertEqual(NextMeeting.find(["Die nächste Leitungsrunde ist am 11. Januar. Vielen Dank."]), .init(label: "Leitungsrunde", day: 11, month: 1))
        XCTAssertEqual(NextMeeting.find(["Die nächsten Sitzung ist auf den 8. Januar festgelegt."]), .init(label: "Sitzung", day: 8, month: 1))
        XCTAssertNil(NextMeeting.find(["Nächste Woche am 3. März treffen wir uns."]))
        let s = Summary(overview: "Drei Themen.", topics: [Topic(title: "Dienstplan", points: ["Vier Nachtdienste fehlen."])])
        let t = ["Die nächste Teamsitzung ist am vierzehnten Dezember."]
        XCTAssertEqual(NextMeeting.complete(s, t).overview, "Drei Themen. Nächster Termin: Teamsitzung am 14. Dezember.")
        var s2 = s; s2.overview = "Nächste Sitzung am 14.12.2026."
        XCTAssertEqual(NextMeeting.complete(s2, t), s2)
    }
}
