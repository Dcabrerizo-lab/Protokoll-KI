import XCTest
@testable import ProtokollCore

/// Regressionstests: jeder Fall war einmal ein echter Fehler (Nummern siehe docs/testbibliothek.md).
final class RegressionTests: XCTestCase {
    // P2026-12-15: Frist mit Ziffern anderer Schrift brachte die App bei jedem Start zum Absturz
    func testP15FristMitFremdenZiffernStuerztNichtAb() {
        let d = Dates.Day(2026, 12, 12)!
        XCTAssertEqual(Dates.resolve("\u{0661}\u{0665}.\u{0660}\u{0661}.", d), "Fr., 15.01.2027")
        XCTAssertEqual(Dates.resolve("15.01.", d), "Fr., 15.01.2027")
        XCTAssertEqual(Dates.num("\u{0661}\u{0665}"), 15)
        XCTAssertNil(Dates.num("1a"))
        XCTAssertNil(Dates.num(""))
        XCTAssertNil(Dates.num("12345678901234567890"))
    }

    // P2026-12-16: iPhone führte eine abgeschriebene offene Aufgabe erneut als neue Aufgabe
    func testP16AbgeschriebeneOffeneAufgabeWirdVerworfen() {
        let open = [OpenTask(key: "A1", taskId: "t1", meetingId: "m0", text: "Alle Eltern bis Ende der Woche einladen", owner: "Frau Peters")]
        let segs = [Segment(speakerId: 0, start: 0, end: 1, text: "Guten Morgen zusammen."),
                    Segment(speakerId: 1, start: 1, end: 2, text: "Gut."),
                    Segment(speakerId: 0, start: 2, end: 3, text: "Die Eltern der neuen Gruppe müssen wir noch einladen, das übernehme ich.")]
        let copy = TaskItem(text: "Alle Eltern bis Ende der Woche einladen", ref: 1)
        XCTAssertTrue(ProtocolGenerator.isCopiedOpenTask(copy, open, segs))
        XCTAssertTrue(ProtocolGenerator.isCopiedOpenTask(TaskItem(text: "Alle Eltern bis Ende der Woche einladen", ref: -1), open, segs))
        // im Gespräch wirklich erneut besprochen: bleibt
        XCTAssertFalse(ProtocolGenerator.isCopiedOpenTask(TaskItem(text: "Eltern der neuen Gruppe einladen", ref: 2), open, segs))
        // ohne offene Aufgaben nie verwerfen
        XCTAssertFalse(ProtocolGenerator.isCopiedOpenTask(copy, [], segs))
    }
}
