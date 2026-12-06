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

final class WhisperFeatureTests: XCTestCase {
    func load(_ name: String) throws -> JValue {
        let url = try XCTUnwrap(Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "Fixtures"))
        return try XCTUnwrap(JValue.parse(try String(contentsOf: url, encoding: .utf8)))
    }
    func num(_ v: JValue?) -> Double {
        switch v { case .int(let s)?: return Double(s) ?? 0; case .float(let d)?: return d; default: return 0 }
    }

    func testLogMel() throws {
        let mel = try load("whisper_mel")
        let x = (mel["pcm16"]?.arrayValue ?? []).map { Float(Int(num($0))) / 32768 }
        for c in mel["cases"]?.arrayValue ?? [] {
            let nMels = c["n_mels"]?.intValue ?? 0, frames = c["frames"]?.intValue ?? 0
            XCTAssertEqual(frames, WhisperMel.shortFrames(x.count))
            let short = WhisperMel.logMel(x, nMels: nMels, frames: frames)
            func block(_ key: String, _ a: [Float], _ fr: Int, _ from: Int) {
                var worst = 0.0
                for (m, row) in (c[key]?.arrayValue ?? []).enumerated() {
                    for (j, v) in (row.arrayValue ?? []).enumerated() { worst = max(worst, abs(num(v) - Double(a[m * fr + from + j]))) }
                }
                XCTAssertLessThanOrEqual(worst, 2e-5, "\(nMels) \(key)")
            }
            block("short_first20", short, frames, 0)
            block("short_last10", short, frames, frames - 10)
            XCTAssertEqual(num(c["short_sum"]), short.reduce(0.0) { $0 + Double($1) }, accuracy: 0.05)
            let full = WhisperMel.logMel(x, nMels: nMels, frames: 3000)
            block("full_frames_2990_3000", full, 3000, 2990)
            let sums = c["filter_row_sums"]?.arrayValue ?? []
            let fb = WhisperMel.filters(nMels)
            for m in 0..<nMels { XCTAssertEqual(num(sums[m]), fb[m].reduce(0.0) { $0 + Double($1) }, accuracy: 1e-6) }
        }
        XCTAssertEqual(WhisperMel.shortFrames(8000), 150)
        XCTAssertEqual(WhisperMel.shortFrames(0), 100)
    }

    func testTokenizer() throws {
        let url = try XCTUnwrap(Bundle.module.url(forResource: "whisper_tokens", withExtension: "txt", subdirectory: "Fixtures"))
        let tok = try WhisperTokenizer(file: url)
        let cases = try load("whisper_tokenizer")["cases"]?.arrayValue ?? []
        XCTAssertGreaterThan(cases.count, 500)
        var bad = 0
        for c in cases {
            let want = (c["ids"]?.arrayValue ?? []).map { Int(num($0)) }
            let got = tok.encode(c["text"]?.stringValue ?? "")
            if want != got { bad += 1; if bad < 4 { XCTFail("„\(c["text"]?.stringValue ?? "")“ \(want) ≠ \(got)") } }
        }
        XCTAssertEqual(bad, 0)
    }
}

final class FachNachpruefungTests: XCTestCase {
    final class Fake: AkustikModell {
        var calls = 0
        func score(_ clip: [Float], _ texts: [String], prompt: String) throws -> [Double] {
            calls += 1
            return texts.map { $0.contains("Ramipril") ? -10 : -20 }
        }
    }

    func testAblauf() throws {
        let words = [Align.Word("Wir", 0.5, 0.7), Align.Word("erhöhen", 0.8, 1.2), Align.Word("Ramibrill", 1.3, 1.9), Align.Word("morgen.", 2.0, 2.4),
                     Align.Word("Danke", 3.0, 3.3), Align.Word("schön.", 3.4, 3.8)]
        let segs = [Segment(speakerId: 0, start: 0.5, end: 2.4, text: "Wir erhöhen Ramibrill morgen."),
                    Segment(speakerId: 1, start: 3.0, end: 3.8, text: "Danke schön.")]
        XCTAssertEqual(FachNachpruefung.saetze(words).map { $0.text }, ["Wir erhöhen Ramibrill morgen.", "Danke schön."])
        let fake = Fake()
        let f = FachNachpruefung(own: [], domain: ["Ramipril"], samples: 16000 * 5, clip: { a, b in [Float](repeating: 0, count: b - a) }, modell: { fake })
        let r = try f.anwenden(words, segs)
        XCTAssertEqual(r.segments[0].text, "Wir erhöhen Ramipril morgen.")
        XCTAssertEqual(r.segments[1].text, "Danke schön.")
        XCTAssertEqual(r.geaendert, 1)
        XCTAssertEqual(fake.calls, 2)   // mit Prompt und Gegenprobe ohne Prompt
    }

    final class Frei: FreiErkenner {
        var calls = 0
        func erkenne(_ clip: [Float]) -> String { calls += 1; return "1000 Euro finde ich zu hoch." }
    }

    func testEnglischeAusrutscher() {
        XCTAssertEqual(FachStellen.englisch("I got for Dienst to Wohnbereich."), 4)
        XCTAssertEqual(FachStellen.englisch("Das Team nutzt die Software im Meeting, okay? Was hat er gesagt, so in etwa."), 0)
        XCTAssertEqual(FachStellen.englisch("Am Do. treffen wir uns."), 0)
        let d = ["Probezeit"]
        XCTAssertTrue(FachStellen.waehleDrift("How 1000 Euro finde ich zu.", "1000 Euro finde ich zu hoch.", domain: d))
        XCTAssertFalse(FachStellen.waehleDrift("How the Probezeit.", "Wie die Zeit.", domain: d))
        XCTAssertFalse(FachStellen.waehleDrift("How 1000 Euro finde ich zu.", "", domain: d))
        XCTAssertFalse(FachStellen.waehleDrift("Exactly.", "Genau, das haben wir gestern lange besprochen und beschlossen.", domain: d))
    }

    func testAblaufEnglischerAusrutscher() throws {
        let words = [Align.Word("How", 0, 0.4), Align.Word("1000", 0.5, 0.9), Align.Word("Euro", 1, 1.4), Align.Word("finde", 1.5, 1.9),
                     Align.Word("ich", 2, 2.4), Align.Word("zu.", 2.5, 2.9), Align.Word("Wir", 4, 4.4), Align.Word("treffen", 4.5, 4.9),
                     Align.Word("uns", 5, 5.4), Align.Word("morgen.", 5.5, 5.9)]
        let segs = [Segment(speakerId: 0, start: 0, end: 2.9, text: "How 1000 Euro finde ich zu."),
                    Segment(speakerId: 1, start: 4, end: 5.9, text: "Wir treffen uns morgen.")]
        let frei = Frei()
        var geladen = 0
        let f = FachNachpruefung(own: [], domain: ["Probezeit"], samples: 16000 * 7, clip: { a, b in [Float](repeating: 0.01, count: b - a) },
                                 frei: { geladen += 1; return frei }, modell: { Fake() })
        let r = try f.anwenden(words, segs)
        XCTAssertEqual(r.segments[0].text, "1000 Euro finde ich zu hoch.")
        XCTAssertEqual(r.segments[1].text, "Wir treffen uns morgen.")
        XCTAssertEqual(geladen, 1)
        XCTAssertEqual(frei.calls, 1)
    }
}

final class SpeechEnhancerTests: XCTestCase {
    func signal() -> [Float] {
        var x = (0..<48000).map { Float(0.003 * sin(2 * Double.pi * Double($0) * 1234 / 16000)) }
        for i in 0..<16000 { x[i] += Float(0.3 * sin(2 * Double.pi * Double(i) * 440 / 16000)) }
        for i in 32000..<40000 { x[i] += Float(0.1 * sin(2 * Double.pi * Double(i) * 300 / 16000)) }
        return x
    }
    func fluctuating() -> [Float] {
        var x = [Float](repeating: 0, count: 64000)
        for i in 0..<64000 {
            let level: Double = 0.001 * (1 + Double(i % 8000) / 800.0)
            let s: Double = sin(2 * Double.pi * Double(i) * 1234 / 16000)
            x[i] = Float(level * s)
        }
        for i in 16000..<20000 { x[i] += Float(0.05 * sin(2 * Double.pi * Double(i) * 440 / 16000)) }
        return x
    }

    func testMessungWieAndroidUndPC() {
        let a = SpeechEnhancer.measure(signal())
        XCTAssertEqual(a.snrDb, 40.0175, accuracy: 0.01)
        XCTAssertEqual(a.spreadDb, 0.0213, accuracy: 0.01)
        XCTAssertFalse(SpeechEnhancer.needed(a))
        let b = SpeechEnhancer.measure(fluctuating())
        XCTAssertEqual(b.snrDb, 13.5798, accuracy: 0.01)
        XCTAssertEqual(b.spreadDb, 7.7228, accuracy: 0.01)
        XCTAssertTrue(SpeechEnhancer.needed(b))
        XCTAssertEqual(SpeechEnhancer.measure([Float](repeating: 0, count: 1000)).snrDb, 99)
        XCTAssertFalse(SpeechEnhancer.needed(.init(15, 1)))
        XCTAssertTrue(SpeechEnhancer.needed(.init(16, 6)))
    }

    func testBloecke() {
        let n = 16000 * 75
        let x = (0..<n).map { Float(0.05 * sin(2 * Double.pi * Double($0) * 200 / 16000)) }
        let g = Align.gain(x)
        let expected = Align.amplify(x[...], g >= 0.9 && g <= 1.1 ? 1 : g)
        var calls = 0
        let out = SpeechEnhancer.enhance(x, denoise: { calls += 1; return $0 })!
        XCTAssertEqual(calls, 3)
        XCTAssertEqual(out.count, n)
        var worst: Float = 0
        for i in 0..<n { worst = max(worst, abs(out[i] - expected[i])) }
        XCTAssertLessThan(worst, 1e-5)
        var blocks = 0
        XCTAssertNil(SpeechEnhancer.enhance(Array(x.prefix(16000 * 70)), denoise: { blocks += 1; return $0 }, progress: { _ in false }))
        XCTAssertEqual(blocks, 1)
    }
}
