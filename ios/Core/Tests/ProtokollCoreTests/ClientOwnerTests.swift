import XCTest
@testable import ProtokollCore

final class ClientOwnerTests: XCTestCase {
    let segs = [Segment(speakerId: 0, start: 0, end: 1, text: "Frau Wagner ist gestürzt. Heute Abend die Vitalzeichen kontrollieren."),
                Segment(speakerId: 1, start: 1, end: 2, text: "Mache ich. Sonst noch etwas?"),
                Segment(speakerId: 0, start: 2, end: 3, text: "Herr Schuster bekommt morgen Besuch.")]

    func name(_ i: Int) -> String { i == 0 ? "Frau Peters" : "Herr Quast" }

    func testWieClientOwnersPy() {
        let t = [TaskItem(text: "Vitalzeichen von Frau Wagner kontrollieren", owner: "Frau Wagner", ref: 0),
                 TaskItem(text: "Besuch bei Herrn Schuster vorbereiten", owner: "Herr Schuster", ref: 2),
                 TaskItem(text: "Beim Amt anrufen", owner: "Frau Meier", ref: 0)]
        let out = ProtocolGenerator.clientOwners(t, ["Frau Wagner", "Herr Schuster", "Frau Meier"], segs, name, [])
        XCTAssertEqual(out.map { $0.owner }, ["Herr Quast", "offen", "Frau Meier"])
    }
}

final class TaskDecisionTests: XCTestCase {
    func testBeschlussDerNurAufgabeWiederholt() {
        let s = Summary(overview: "x", decisions: ["Der Bus wird nicht repariert.",
                                                   "Herr Brandt sendet die beiden Angebote bis morgen an Frau Albers."],
                        decisionRefs: [1, 2])
        let r = ProtocolGenerator.ohneAufgabenBeschluesse(s, [TaskItem(text: "Zwei Angebote übermitteln", owner: "Herr Brandt")])
        XCTAssertEqual(r.decisions, ["Der Bus wird nicht repariert."])
        XCTAssertEqual(r.decisionRefs, [1])
        XCTAssertEqual(ProtocolGenerator.splitRef("Wird beschlossen. [3].", 10).0, "Wird beschlossen.")
    }
}
