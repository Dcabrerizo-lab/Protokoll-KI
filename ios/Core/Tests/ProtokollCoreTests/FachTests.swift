import XCTest
@testable import ProtokollCore

/// Fachbegriff-Nachprüfung: gleiche Stellen und Regeln wie die Android-App (Golden-Datei aus der Messung).
final class FachTests: XCTestCase {
    func load(_ name: String) throws -> JValue {
        let url = try XCTUnwrap(Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "Fixtures"))
        return try XCTUnwrap(JValue.parse(try String(contentsOf: url, encoding: .utf8)))
    }

    func dom(_ b: String) -> [String] { Branchen.terms(b, Branchen.subareasOf(b).map { $0.name }) }

    func num(_ v: JValue?) -> Double {
        switch v { case .int(let s)?: return Double(s) ?? 0; case .float(let d)?: return d; default: return 0 }
    }

    func testStellenWieMessung() throws {
        let cases = try load("fach_stellen").arrayValue ?? []
        XCTAssertGreaterThanOrEqual(cases.count, 250)
        var mit = 0, bad = 0
        for c in cases {
            let text = c["text"]?.stringValue ?? ""
            let groups = c["groups"]?.arrayValue ?? []
            let expected = groups.map { g -> String in
                let cs = (g["cands"]?.arrayValue ?? []).map { p -> String in
                    let a = p.arrayValue ?? []
                    return "\(a[0].stringValue ?? "")=\(num(a[1]))"
                }
                return "\(g["start"]?.intValue ?? -1)-\(g["end"]?.intValue ?? -1):\(g["win"]?.stringValue ?? ""):" + cs.joined(separator: ",")
            }.joined(separator: "|")
            let actual = FachStellen.stellen(text, dom(c["branche"]?.stringValue ?? "")).map { g in
                "\(g.start)-\(g.end):\(g.window):" + g.vorschlaege.map { "\($0.term)=\($0.score)" }.joined(separator: ",")
            }.joined(separator: "|")
            if expected != actual { bad += 1; if bad <= 5 { XCTFail("„\(text)“\n erwartet \(expected)\n erhalten \(actual)") } }
            if !groups.isEmpty { mit += 1 }
        }
        XCTAssertEqual(bad, 0)
        XCTAssertGreaterThan(mit, 150)
    }

    func testEntscheidung() {
        let text = "Wir erhöhen Ramibrill morgen."
        let st = FachStellen.stellen(text, ["Ramipril"])
        XCTAssertEqual(st.count, 1)
        let vars = FachStellen.varianten(text, st, domain: ["Ramipril"])
        XCTAssertEqual(vars.map { $0.text }, ["Wir erhöhen Ramipril morgen."])
        XCTAssertEqual(FachStellen.prompt(st), "Ramipril.")
        // mit Prompt besser, ohne Prompt nicht deutlich schlechter → gewinnt
        XCTAssertEqual(FachStellen.entscheide(-20, vars, [-18], st, ohne: [0: -1]), [0: 0])
        // ohne Prompt viel schlechter → bleibt (Spielraum 2 bei sehr ähnlichen Vorschlägen)
        XCTAssertEqual(FachStellen.entscheide(-20, vars, [-19.9], st, ohne: [0: -20]), [:])
        XCTAssertEqual(FachStellen.anwenden(text, st, [0: 0]), "Wir erhöhen Ramipril morgen.")
    }
}
