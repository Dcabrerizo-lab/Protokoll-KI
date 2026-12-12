import XCTest
@testable import ProtokollCore

/// Vergleich mit dem PC-Programm: scripts/ios/gen_fixtures.py rechnet die Fälle mit pc/pkpc, hier muss genau dasselbe
/// herauskommen (Fristen, Wörterbuch, Fachkorrektur, Protokoll-Erzeugung, Spracherkennung-Nachbearbeitung, Team).
final class ParityTests: XCTestCase {

    // MARK: Hilfen

    func fixture(_ name: String) throws -> JValue {
        let url = try XCTUnwrap(Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "Fixtures"),
                                "Fixture \(name) fehlt")
        let text = try String(contentsOf: url, encoding: .utf8)
        return try XCTUnwrap(JValue.parse(text), "Fixture \(name) nicht lesbar")
    }

    func decode<T: Decodable>(_ type: T.Type, _ v: JValue?) throws -> T {
        try JSONDecoder().decode(T.self, from: Data((v ?? .null).jsonText.utf8))
    }

    func str(_ v: JValue?) -> String { v?.stringValue ?? "" }
    func int(_ v: JValue?) -> Int { v?.intValue ?? 0 }
    func dbl(_ v: JValue?) -> Double {
        switch v {
        case .int(let s)?: return Double(s) ?? 0
        case .float(let d)?: return d
        default: return 0
        }
    }
    func strs(_ v: JValue?) -> [String] { (v?.arrayValue ?? []).map { str($0) } }
    func ints(_ v: JValue?) -> [Int] { (v?.arrayValue ?? []).map { int($0) } }
    func arr(_ v: JValue?) -> [JValue] { v?.arrayValue ?? [] }

    func words(_ v: JValue?) -> [Align.Word] { arr(v).map { Align.Word(str($0.arrayValue?[0]), dbl($0.arrayValue?[1]), dbl($0.arrayValue?[2])) } }
    func wordsJ(_ ws: [Align.Word]) -> [[String]] { ws.map { [$0.text, fmt($0.start), fmt($0.end)] } }
    func fmt(_ d: Double) -> String { String(format: "%.9f", d) }
    func pairs(_ v: JValue?) -> [[String]] { arr(v).map { p in (p.arrayValue ?? []).map { fmt(dbl($0)) } } }
    func pairsJ(_ ps: [(Double, Double)]) -> [[String]] { ps.map { [fmt($0.0), fmt($0.1)] } }

    func sumJ(_ s: Summary) -> JValue {
        .object(["overview": .string(s.overview),
                 "topics": .array(s.topics.map { .object(["title": .string($0.title), "points": .array($0.points.map { .string($0) }),
                                                          "refs": .array($0.refs.map { .num($0) })]) }),
                 "decisions": .array(s.decisions.map { .string($0) }), "openPoints": .array(s.openPoints.map { .string($0) }),
                 "decisionRefs": .array(s.decisionRefs.map { .num($0) }), "openPointRefs": .array(s.openPointRefs.map { .num($0) })])
    }

    func taskJ(_ t: TaskItem) -> JValue {
        .object(["text": .string(t.text), "owner": .string(t.owner), "due": .string(t.due), "done": .bool(t.done),
                 "ref": .num(t.ref), "doneNote": t.doneNote.map { .string($0) } ?? .null])
    }

    func segJ(_ s: Segment) -> [String] { [String(s.speakerId), fmt(s.start), fmt(s.end), s.text] }
    func segsF(_ v: JValue?) -> [[String]] { arr(v).map { [String(int($0["s"])), fmt(dbl($0["a"])), fmt(dbl($0["b"])), str($0["t"])] } }

    // MARK: Fristen

    func testDates() throws {
        var bad: [String] = []
        let cases = arr(try fixture("dates"))
        for c in cases {
            let m = ints(c["meeting"])
            let got = Dates.resolve(str(c["raw"]), Dates.Day(m[0], m[1], m[2])!)
            if got != str(c["out"]) { bad.append("\(str(c["raw"])) @\(m): \(got) ≠ \(str(c["out"]))") }
        }
        XCTAssertTrue(bad.isEmpty, "\(bad.count)/\(cases.count) Fristen verschieden:\n" + bad.prefix(30).joined(separator: "\n"))
    }

    // MARK: Wörterbuch und Fachkorrektur

    func testVocabulary() throws {
        let f = try fixture("vocabulary")
        let domains = (f["domains"]?.objectValue ?? [:]).mapValues { strs($0) }
        var bad: [String] = []
        let cases = arr(f["cases"])
        for c in cases {
            let dom = domains[str(c["domain"])] ?? []
            let got = Vocabulary.correct(str(c["text"]), own: strs(c["own"]), domain: dom)
            if got != str(c["out"]) { bad.append("[\(str(c["domain"]))] \(str(c["text"]))\n   Swift:  \(got)\n   Python: \(str(c["out"]))") }
            if let first = c["first"]?.stringValue {
                let g1 = Vocabulary.correct(str(c["text"]), own: strs(c["own"]), domain: dom, second: false)
                if g1 != first { bad.append("(1. Schritt) \(str(c["text"]))\n   Swift:  \(g1)\n   Python: \(first)") }
            }
        }
        XCTAssertTrue(bad.isEmpty, "\(bad.count)/\(cases.count) Korrekturen verschieden:\n" + bad.prefix(30).joined(separator: "\n"))
    }

    func testNamesSoundsTerms() throws {
        let f = try fixture("names")
        for c in arr(f["nameFor"]) {
            XCTAssertEqual(Vocabulary.nameFor(str(c["heard"]), strs(c["names"])), c["out"]?.stringValue, str(c["heard"]))
        }
        for c in arr(f["sound"]) { XCTAssertEqual(Vocabulary.sound(str(c["name"])), str(c["out"]), str(c["name"])) }
        for c in arr(f["cologne"]) { XCTAssertEqual(Vocabulary.colognePhonetic(str(c["text"])), str(c["out"]), str(c["text"])) }
        for c in arr(f["sgb"]) { XCTAssertEqual(Vocabulary.sgbNumerals(str(c["text"])), str(c["out"]), str(c["text"])) }
        for c in arr(f["terms"]) {
            XCTAssertEqual(Branchen.terms(str(c["branche"]), strs(c["subareas"])), strs(c["out"]), str(c["branche"]))
        }
        for c in arr(f["forPrompt"]) {
            let b = str(c["branche"])
            let dom = Branchen.terms(b, Branchen.subareasOf(b).map { $0.name })
            XCTAssertEqual(Vocabulary.forPrompt(str(c["text"]), own: strs(c["own"]), domain: dom), strs(c["out"]), b)
        }
    }

    // MARK: Generator, Einzelteile

    func testParsers() throws {
        let f = try fixture("parse")
        for c in arr(f["summary"]) {
            let raw = str(c["raw"])
            if c["ok"]?.boolValue == true {
                XCTAssertEqual(try sumJ(ProtocolGenerator.parseSummary(raw, int(c["n"]))), c["out"], raw)
            } else {
                XCTAssertThrowsError(try ProtocolGenerator.parseSummary(raw, int(c["n"])), raw)
            }
        }
        for c in arr(f["tasks"]) {
            let raw = str(c["raw"])
            if c["ok"]?.boolValue == true {
                XCTAssertEqual(JValue.array(try ProtocolGenerator.parseTasks(raw, int(c["n"])).map(taskJ)), c["out"], raw)
            } else {
                XCTAssertThrowsError(try ProtocolGenerator.parseTasks(raw, int(c["n"])), raw)
            }
        }
        for c in arr(f["completed"]) {
            let got = ProtocolGenerator.parseCompleted(str(c["raw"]), int(c["n"])).map { JValue.array([.string($0.0), .num($0.1)]) }
            XCTAssertEqual(JValue.array(got), c["out"], str(c["raw"]))
        }
        for c in arr(f["sensitive"]) {
            XCTAssertEqual(ProtocolGenerator.parseSensitive(str(c["raw"]), strs(c["participants"])), strs(c["out"]), str(c["raw"]))
        }
        for c in arr(f["repair"]) { XCTAssertEqual(ProtocolGenerator.repairJson(str(c["raw"])), c["out"]?.stringValue, str(c["raw"])) }
        for c in arr(f["splitRef"]) {
            let (t, r) = ProtocolGenerator.splitRef(str(c["raw"]), int(c["n"]))
            XCTAssertEqual([t, String(r)], [str(c["out"]?.arrayValue?[0]), String(int(c["out"]?.arrayValue?[1]))], str(c["raw"]))
        }
        let segs = try decode([Segment].self, f["segments"])
        let names = (f["names"]?.objectValue ?? [:]).reduce(into: [Int: String]()) { $0[Int($1.key)!] = str($1.value) }
        for c in arr(f["resolveOwner"]) {
            let got = ProtocolGenerator.resolveOwner(str(c["owner"]), int(c["ref"]), segs, { names[$0] ?? "Person \($0 + 1)" }, str(c["task"]))
            XCTAssertEqual(got, str(c["out"]), "\(str(c["owner"])) @\(int(c["ref"]))")
        }
        for c in arr(f["locateRef"]) { XCTAssertEqual(ProtocolGenerator.locateRef(str(c["task"]), segs), int(c["out"]), str(c["task"])) }
        for c in arr(f["shorten"]) {
            XCTAssertEqual(ProtocolGenerator.shortenEvenly(str(c["text"]), dbl(c["factor"])), str(c["out"]), "Faktor \(dbl(c["factor"]))")
        }
        for c in arr(f["dedupe"]) {
            let tasks = try decode([TaskItem].self, c["tasks"])
            XCTAssertEqual(JValue.array(ProtocolGenerator.dedupe(tasks).map(taskJ)), c["out"])
        }
    }

    // MARK: Generator, ganzer Lauf

    final class FakeModel: TextModel {
        let contextSize: Int
        let answers: [String: String]
        var calls: [JValue] = []
        init(_ ctx: Int, _ answers: [String: String]) { contextSize = ctx; self.answers = answers }
        func countTokens(_ text: String) -> Int { text.plen / 4 + 1 }
        func complete(system: String, user: String, maxTokens: Int, temperature: Float, grammar: String?,
                      progress: ((Double) -> Bool)?) throws -> String {
            calls.append(.object(["system": .string(system), "user": .string(user), "maxTokens": .num(maxTokens),
                                  "temperature": .float((Double(temperature) * 10000).rounded() / 10000),
                                  "grammar": grammar.map { .string($0) } ?? .null]))
            _ = progress?(0.5)
            return answers[grammar ?? ""] ?? answers["*"] ?? "- Notiz [0]"
        }
    }

    func testGenerateWholeRun() throws {
        for sc in arr(try fixture("generate")) {
            let name = str(sc["name"])
            let answers = (sc["answers"]?.objectValue ?? [:]).mapValues { str($0) }
            let model = FakeModel(int(sc["ctx"]), answers)
            let gen = ProtocolGenerator(model: model, compactJson: sc["compact"]?.boolValue ?? false)
            let speakers = arr(sc["speakers"]).map { Speaker(id: int($0["id"]), name: str($0["name"])) }
            let open = arr(sc["openTasks"]).map { OpenTask(key: str($0["key"]), taskId: str($0["taskId"]), meetingId: str($0["meetingId"]),
                                                           text: str($0["text"]), owner: str($0["owner"])) }
            var steps: [JValue] = []
            let r = try gen.generate(title: "Teamrunde Dezember", dateMillis: Int64(int(sc["dateMillis"])),
                                     segments: try decode([Segment].self, sc["segments"]), speakers: speakers,
                                     wantSummary: sc["want"]?.boolValue ?? true, agenda: strs(sc["agenda"]), openTasks: open,
                                     template: str(sc["template"]), vocabulary: strs(sc["vocabulary"]),
                                     highlights: arr(sc["highlights"]).map { dbl($0) },
                                     notes: try decode([MeetingNote].self, sc["notes"])) { f, t in
                steps.append(.array([.float((f * 10000).rounded() / 10000), .string(t)])); return true
            }
            let want = arr(sc["calls"])
            XCTAssertEqual(model.calls.count, want.count, "\(name): Zahl der Aufrufe")
            for (i, (a, b)) in zip(model.calls, want).enumerated() {
                for k in ["system", "user", "maxTokens", "grammar"] {
                    if a[k] != b[k] {
                        XCTFail("\(name): Aufruf \(i) \(k) verschieden\nSwift:\n\(a[k]?.stringValue ?? a[k]?.jsonText ?? "")\n" +
                                "Python:\n\(b[k]?.stringValue ?? b[k]?.jsonText ?? "")")
                    }
                }
                XCTAssertEqual(dbl(a["temperature"]), dbl(b["temperature"]), accuracy: 1e-4, "\(name): Temperatur \(i)")
            }
            XCTAssertEqual(steps.map { $0.arrayValue?[1].stringValue ?? "" }, arr(sc["steps"]).map { str($0.arrayValue?[1]) }, "\(name): Schritte")
            for (a, b) in zip(steps, arr(sc["steps"])) {
                XCTAssertEqual(dbl(a.arrayValue?[0]), dbl(b.arrayValue?[0]), accuracy: 1e-3, "\(name): Fortschritt")
            }
            guard let res = sc["result"], !res.isNull else { XCTFail("\(name): Python-Lauf ohne Ergebnis"); continue }
            XCTAssertEqual(sumJ(r.summary), res["summary"], "\(name): Protokoll")
            XCTAssertEqual(JValue.array(r.tasks.map(taskJ)), res["tasks"], "\(name): Aufgaben")
            XCTAssertEqual(r.completed.map { $0.key }, strs(res["completed"]), "\(name): erledigt")
            XCTAssertEqual(r.completedRefs, (res["completedRefs"]?.objectValue ?? [:]).mapValues { int($0) }, "\(name): Belege")
            XCTAssertEqual(r.sensitiveTerms, strs(res["sensitive"]), "\(name): sensible Begriffe")
        }
    }

    // MARK: Kontext und Markierungen

    func testContext() throws {
        let f = try fixture("context")
        let segs = try decode([Segment].self, f["segments"])
        for c in arr(f["promptBlock"]) {
            XCTAssertEqual(MeetingContext.promptBlock(try decode([MeetingNote].self, c["notes"]), segs), str(c["out"]))
        }
        for c in arr(f["clip"]) { XCTAssertEqual(MeetingContext.clip(str(c["text"]), int(c["limit"])), str(c["out"]), str(c["text"])) }
        for c in arr(f["highlights"]) {
            let s = try decode(Summary.self, c["summary"])
            let got = MeetingContext.ensureHighlights(s, segs, Set(ints(c["marked"])), try decode([TaskItem].self, c["tasks"]))
            XCTAssertEqual(sumJ(got), c["out"], "Markierungen \(ints(c["marked"]))")
        }
        for c in arr(f["highlighted"]) {
            XCTAssertEqual(highlightedSegments(segs, arr(c["highlights"]).map { dbl($0) }).sorted(), ints(c["out"]))
        }
    }

    // MARK: Spracherkennung (Nachbearbeitung)

    func testAlign() throws {
        let f = try fixture("align")
        let tk = f["tokens"]
        let toks = strs(tk?["tokens"]), ts = arr(tk?["timestamps"]).map { dbl($0) }, du = arr(tk?["durations"]).map { dbl($0) }
        XCTAssertEqual(wordsJ(Align.tokensToWords(toks, ts, du, dbl(tk?["offset"]))), wordsJ(words(tk?["out"])))
        XCTAssertEqual(wordsJ(Align.tokensToWords(toks, ts, nil, dbl(tk?["offset"]))), wordsJ(words(tk?["outNoDur"])))

        let ws = words(f["words"])
        let turns = arr(f["turns"]).map { Align.Turn(dbl($0.arrayValue?[0]), dbl($0.arrayValue?[1]), int($0.arrayValue?[2])) }
        XCTAssertEqual(Align.wordsToSegments(ws, turns).map(segJ), segsF(f["segments"]))
        XCTAssertEqual(Align.wordsToSegments(ws, turns, renumber: false).map(segJ), segsF(f["segmentsRaw"]))

        let emb = f["embeddings"]?.objectValue ?? [:]
        var missing: [String] = []
        let embed: (Double, Double) -> [Double]? = { a, b in
            let key = String(format: "%.6f|%.6f", a, b)
            guard let v = emb[key] else { missing.append(key); return nil }
            return v.isNull ? nil : self.arr(v).map { self.dbl($0) }
        }
        for (key, want) in f["refined"]?.objectValue ?? [:] {
            let p = key.split(separator: "|")
            let got = Align.refineSpeakers(ws, turns, embed: embed, mergeAbove: Double(p[0])!, minSpeakers: Int(p[1])!)
            XCTAssertEqual(got, ints(want), "Nachclustering \(key)")
        }
        XCTAssertTrue(missing.isEmpty, "Stimmvektoren für andere Abschnitte angefragt: \(missing.prefix(5))")

        let w40 = Array(ws.prefix(40))
        let gaps = Align.silentGaps(w40, 0, w40[39].end + 3)
        XCTAssertEqual(pairsJ(gaps), pairs(f["gaps"]))
        if let g0 = gaps.first {
            XCTAssertEqual(wordsJ(Align.fillGap(w40, g0, words(f["fill"]?["heard"]))), wordsJ(words(f["fill"]?["out"])))
        }

        let ad = f["addressed"]
        let addr = words(ad?["words"]), names = strs(ad?["names"])
        XCTAssertEqual(Align.unknownAddressed(addr, { Vocabulary.nameFor($0, names) != nil }), ints(ad?["unknown"]))
        for (i, want) in arr(ad?["pieces"]).enumerated() {
            XCTAssertEqual(pairsJ(Align.contextPieces(addr, i)), pairs(want), "Ausschnitte \(i)")
        }
        let fixed = Align.nameFromSecondHearing(addr, 1, words(ad?["second"])) { Vocabulary.nameFor($0, names) } ?? []
        XCTAssertEqual(wordsJ(fixed), wordsJ(words(ad?["fixed"])))

        for c in arr(f["windows"]) {
            XCTAssertEqual(pairsJ(Align.windows(dbl(c["total"]), { a, b in (a + b) / 2 + 1.7 })), pairs(c["out"]), "Fenster \(dbl(c["total"]))")
        }
        for c in arr(f["turnWindows"]) {
            let tw = arr(c["turns"]).map { (dbl($0.arrayValue?[0]), dbl($0.arrayValue?[1])) }
            XCTAssertEqual(pairsJ(Align.turnWindows(tw, dbl(c["total"]))), pairs(c["out"]))
            XCTAssertEqual(pairsJ(Align.turnWindows(tw, dbl(c["total"]), quietest: { a, _ in a + 3.3 })), pairs(c["outQ"]))
        }
        XCTAssertEqual(pairsJ(Align.joinOverlapping(Array(turns.prefix(20)))), pairs(f["joinOverlapping"]))
        for c in arr(f["clean"]) { XCTAssertEqual(Align.clean(str(c["text"])), str(c["out"]), str(c["text"])) }
        for c in arr(f["hallucination"]) {
            XCTAssertEqual(Align.isHallucination(str(c["text"]), int(c["n"])), c["out"]?.boolValue, str(c["text"]))
        }
    }

    // MARK: Team

    func testTeamCryptoAndInvites() throws {
        let f = try fixture("team")
        let k = try XCTUnwrap(TeamCrypto.parseTeamKey(str(f["key"])))
        XCTAssertEqual(Array(k), Array(0..<32))
        let ck = TeamCrypto.contentKey(k, str(f["teamId"]))
        XCTAssertEqual(TeamCrypto.keyHex(ck), str(f["contentKey"]))
        XCTAssertEqual(TeamCrypto.keyHex(ck), "fcd55e08d45f758569fba709ea094176ba2e71512a3d9daf5ef7a716ce880c01")
        let plain = try TeamCrypto.open(ck, str(f["teamId"]), "t-1", str(f["blob"]))
        XCTAssertEqual(JValue.object(plain), f["plain"])
        // gleicher Nonce → gleicher Geheimtext wie Python
        let sealed = try TeamCrypto.seal(ck, str(f["teamId"]), "t-1", plain, nonce: Data(100..<112))
        XCTAssertEqual(sealed, str(f["blob"]))
        // anderer Eintrag (AAD) → nicht lesbar
        XCTAssertThrowsError(try TeamCrypto.open(ck, str(f["teamId"]), "t-2", str(f["blob"])))

        let iv = f["invite"]
        let inv = TeamInvite(urls: strs(iv?["urls"]), fingerprint: str(iv?["fingerprint"]), teamId: str(iv?["teamId"]),
                             code: str(iv?["code"]), key: str(iv?["key"]), name: str(iv?["name"]))
        XCTAssertEqual(inv.appLink, str(f["appLink"]))
        XCTAssertEqual(inv.webLink("https://haus.local:8443/"), str(f["webLink"]))
        XCTAssertEqual(try TeamInvite.parse(str(f["appLink"])), inv)
        let web = try TeamInvite.parse(str(f["webLink"]))
        XCTAssertEqual(web.urls, ["https://haus.local:8443"])
        XCTAssertEqual(web.name, inv.name)
        XCTAssertEqual(web.fingerprint, "")
        XCTAssertThrowsError(try TeamInvite.parse("https://example.com/foo#t=x"))
        XCTAssertThrowsError(try TeamInvite.parse("protokollki://team?t=0123456789abcdef&c=X"))
    }

    // MARK: Sprecher automatisch benennen (pc/tools/make_sprechernamen_golden.py)

    func testSpeakerNaming() throws {
        let cases = arr(try fixture("sprechernamen_paritaet"))
        XCTAssertGreaterThan(cases.count, 10)
        for c in cases {
            let segs = arr(c["segments"]).map { p -> Segment in
                let a = p.arrayValue ?? []
                return Segment(speakerId: int(a[0]), start: 0, end: 0, text: str(a[1]))
            }
            let got = SpeakerNaming.guess(segs, participants: strs(c["participants"]))
            var want: [Int: String] = [:]
            for (k, v) in c["out"]?.objectValue ?? [:] { want[Int(k) ?? -1] = str(v) }
            XCTAssertEqual(got, want, segs.map { "\($0.speakerId): \($0.text)" }.joined(separator: " | "))
        }
    }

    // MARK: Aufgaben-Nachbearbeitung wie die App (pc/tools/make_aufgaben_golden.py, TaskRulesParityTest.kt)

    func testTaskRules() throws {
        let cases = arr(try fixture("aufgaben_paritaet"))
        XCTAssertEqual(cases.count, 8)
        for c in cases {
            let segs = arr(c["segments"]).map { p -> Segment in
                let a = p.arrayValue ?? []
                return Segment(speakerId: int(a[0]), start: 0, end: 1, text: str(a[1]))
            }
            let ymd = str(c["meeting"]).split(separator: "-").map { Int($0) ?? 0 }
            let meeting = try XCTUnwrap(Dates.Day(ymd[0], ymd[1], ymd[2]))
            let parsed = try ProtocolGenerator.parseTasks(str(c["raw"]), segs.count)
            let got = ProtocolGenerator.nachbearbeiten(parsed, segs, meeting).tasks.map { [$0.text, $0.due, String($0.ref)] }
            let want = arr(c["out"]).map { o -> [String] in
                let a = o.arrayValue ?? []
                return [str(a[0]), str(a[1]), String(int(a[2]))]
            }
            XCTAssertEqual(got, want, str(c["name"]))
        }
    }
}
