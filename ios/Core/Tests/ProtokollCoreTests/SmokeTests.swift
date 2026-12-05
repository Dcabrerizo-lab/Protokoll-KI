import XCTest
@testable import ProtokollCore

final class SmokeTests: XCTestCase {
    func testDates() {
        let d = Dates.Day(2026, 12, 3)!
        XCTAssertEqual(Dates.resolve("Freitag", d), "Fr., 04.12.2026")
    }
}
