import XCTest
@testable import ProtokollCore

/// Kurzfassung für Gäste: wortgleich mit PC und Android (gaeste_paritaet.json)
final class GuestSummaryTests: XCTestCase {
    func load() throws -> JValue {
        let url = try XCTUnwrap(Bundle.module.url(forResource: "gaeste_paritaet", withExtension: "json", subdirectory: "Fixtures"))
        return try XCTUnwrap(JValue.parse(try String(contentsOf: url, encoding: .utf8)))
    }
    func strs(_ v: JValue?) -> [String] { (v?.arrayValue ?? []).map { $0.stringValue ?? "" } }

    func testWieAndroidUndPC() throws {
        let g = try load()
        let base = try JSONDecoder().decode(Meeting.self, from: Data((g["meeting"] ?? .null).jsonText.utf8))
        for c in g["languages"]?.arrayValue ?? [] {
            var m = base
            m.language = c["language"]?.stringValue ?? ""
            m.protocolLanguage = c["protocolLanguage"]?.stringValue ?? ""
            m.spokenLanguages = strs(c["spokenLanguages"])
            XCTAssertEqual(GuestSummary.languages(m), strs(c["result"]), c.jsonText)
        }
        let lines = (g["lines"]?.arrayValue ?? []).map { strs($0) }
        XCTAssertEqual(GuestSummary.lines(base).map { [$0.0, $0.1] }, lines)
        for p in g["prompts"]?.arrayValue ?? [] {
            let (system, user) = GuestSummary.prompt(base, p["lang"]?.stringValue ?? "")
            XCTAssertEqual(system, p["system"]?.stringValue)
            XCTAssertEqual(user, p["user"]?.stringValue)
        }
        let req = GuestSummary.required(base)
        XCTAssertEqual(req, strs(g["required"]))
        for a in g["accept"]?.arrayValue ?? [] {
            let src = a["src"]?.stringValue ?? "", dst = a["dst"]?.stringValue ?? ""
            XCTAssertEqual(GuestSummary.accept(src, dst), a["ok"]?.boolValue, a.jsonText)
            XCTAssertEqual(GuestSummary.germanWords(dst), a["german"]?.intValue, a.jsonText)
        }
        for a in g["answers"]?.arrayValue ?? [] {
            let got = GuestSummary.take(a["raw"]?.stringValue ?? "", GuestSummary.lines(base))
            var exp: [String: String] = [:]
            if case .object(let o)? = a["accepted"] { for (k, v) in o { exp[k] = v.stringValue } }
            XCTAssertEqual(got, exp)
            let body = GuestSummary.body(base, "tr", got)
            XCTAssertEqual(body, a["body"]?.stringValue)
            XCTAssertEqual(GuestSummary.missing(body, req), strs(a["missing"]))
            XCTAssertEqual(GuestSummary.compose(base, "tr", body), a["composed"]?.stringValue)
        }
        if case .object(let h)? = g["headings"] { for (k, v) in h { XCTAssertEqual(GuestSummary.heading(k), v.stringValue) } }
        XCTAssertEqual(["en", "tr", "ar", "zh", "hu", "fa", "de"].filter { GuestSummary.offered($0) }, strs(g["offered"]))
    }

    func testErzeugenMitNachfrage() throws {
        let g = try load()
        let m = try JSONDecoder().decode(Meeting.self, from: Data((g["meeting"] ?? .null).jsonText.utf8))
        var calls = 0
        let v = GuestSummary.generate(m, "en", contextSize: 8192, modelName: "x", nowMs: 1) { _, _, _, _ in
            calls += 1
            return calls == 1 ? "K1: The December roster was discussed." : "A1: Finish and post the roster\nK2: Two night shifts in the second week are open."
        }
        XCTAssertEqual(calls, 2)
        XCTAssertEqual(v?.kind, "gaeste")
        XCTAssertTrue(v?.text.contains("Yılmaz Bey") == true)
        XCTAssertTrue(v?.text.contains("Finish and post the roster") == true)
    }
}

final class LanguageMixTests: XCTestCase {
    func testPlanUndErsetzen() {
        let turns = [Align.Turn(0, 20, 0), Align.Turn(20, 30, 1), Align.Turn(30, 80, 0)]
        let s = LanguageMix.samples(turns)
        XCTAssertEqual(s[0]?.count, 2)          // 70 s Redezeit: Anfang und Ende
        XCTAssertEqual(s[1]?.count, 1)
        XCTAssertEqual(s[0]?[0].map { $0.1 - $0.0 }.reduce(0, +), 30)
        let p = LanguageMix.plan(turns, [0: ["de", "de"], 1: ["tr"]])
        XCTAssertEqual(p.languages, ["de", "tr"])
        XCTAssertEqual(p.bySpeaker[1], "tr")
        XCTAssertEqual(LanguageMix.plan(turns, [0: ["xx"]]).languages, [])
        let w = LanguageMix.spread("Merhaba nasılsın", 20, 22)
        XCTAssertEqual(w.count, 2)
        XCTAssertEqual(w[0].start, 20)
        let old = [Align.Word("a", 1, 2), Align.Word("b", 20.5, 21), Align.Word("c", 31, 32)]
        XCTAssertEqual(LanguageMix.replace(old, 20, 30, with: w).map { $0.text }, ["a", "Merhaba", "nasılsın", "c"])
        XCTAssertEqual(ProtocolGenerator.crossLanguageRule(["de"]), nil)
        XCTAssertEqual(ProtocolGenerator.crossLanguageRule(["de", "tr"]), "Sprachen des Transkripts: Deutsch und Türkisch. Schreibe das gesamte Protokoll auf Deutsch; Namen bleiben, wie sie im Gespräch genannt werden.")
    }
}

final class GuestExportTests: XCTestCase {
    func testGuestSectionsInMarkdown() throws {
        var m = Meeting(id: "x", title: "Elterngespräch", createdAt: 0)
        m.mode = "ERGEBNIS"
        m.summary.overview = "Kurzer Überblick."
        m.versions = [MeetingVersion(kind: GuestSummary.KIND, lang: "tr",
                                     text: "# Özet\n## Önemli noktalar\n- Birinci\n- İkinci\n1. Görev", createdAt: 0, model: "q")]
        let md = ProtocolText.markdown(m)
        XCTAssertTrue(md.contains(GuestSummary.heading("tr")), md)
        XCTAssertTrue(md.contains("Birinci"))
        XCTAssertTrue(md.contains("Görev"))
        XCTAssertFalse(md.contains("# Özet\n"))
        m.mode = "WORT"
        XCTAssertFalse(ProtocolText.markdown(m).contains("Birinci"))
    }
}
