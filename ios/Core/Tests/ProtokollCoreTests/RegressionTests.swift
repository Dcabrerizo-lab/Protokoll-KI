import XCTest
@testable import ProtokollCore

/// Regressionstests: jeder Fall war einmal ein echter Fehler (Nummern siehe docs/testbibliothek.md).
final class RegressionTests: XCTestCase {
    // P2026-12-15: Frist mit Ziffern anderer Schrift brachte die App bei jedem Start zum Absturz
    func testP15FristMitFremdenZiffernStuerztNichtAb() {
        let d = Dates.Day(2026, 12, 12)!
        XCTAssertEqual(Dates.resolve("\u{0661}\u{0665}.\u{0660}\u{0661}.", d), "Fr., 15.01.2027")
        XCTAssertEqual(Dates.resolve("15.01.", d), "Fr., 15.01.2027")
        XCTAssertEqual(Dates.digits("\u{0661}\u{0665}"), 15)
        XCTAssertNil(Dates.digits("1a"))
        XCTAssertNil(Dates.digits(""))
        XCTAssertNil(Dates.digits("12345678901234567890"))
    }

    // P2026-12-17: App während der Aufnahme beendet – Tondatei galt als leer (Längen im Kopf standen auf 0)
    func testP17AufnahmeNachAbsturzWirdGerettet() throws {
        func le(_ v: UInt32) -> [UInt8] {
            let a = UInt8(v & 0xff), b2 = UInt8((v >> 8) & 0xff), c = UInt8((v >> 16) & 0xff), d = UInt8((v >> 24) & 0xff)
            return [a, b2, c, d]
        }
        var b: [UInt8] = []
        func add(_ x: [UInt8]) { b.append(contentsOf: x) }
        func tag(_ t: String) { b.append(contentsOf: Array(t.utf8)) }
        tag("RIFF"); add(le(0)); tag("WAVE")
        tag("fmt "); add(le(16)); add([1, 0, 1, 0]); add(le(16000)); add(le(32000)); add([2, 0, 16, 0])
        tag("FLLR"); add(le(6)); add([0, 0, 0, 0, 0, 0])               // Füllblock wie von iOS geschrieben
        tag("data"); add(le(0))
        let dataAt = b.count
        add([UInt8](repeating: 7, count: 1000))
        let u = FileManager.default.temporaryDirectory.appendingPathComponent("pk-wavrepair-\(UUID().uuidString).wav")
        try Data(b).write(to: u)
        defer { try? FileManager.default.removeItem(at: u) }
        XCTAssertTrue(WavRepair.repair(u))
        let r = [UInt8](try Data(contentsOf: u))
        XCTAssertEqual(r.count, b.count)
        XCTAssertEqual(Array(r[4..<8]), le(UInt32(b.count - 8)))
        XCTAssertEqual(Array(r[(dataAt - 4)..<dataAt]), le(1000))
        XCTAssertEqual(Array(r[dataAt...]), [UInt8](repeating: 7, count: 1000))
        XCTAssertFalse(WavRepair.repair(u))                             // heile Datei bleibt unverändert
        let other = FileManager.default.temporaryDirectory.appendingPathComponent("pk-keinwav-\(UUID().uuidString).wav")
        try Data([UInt8](repeating: 1, count: 100)).write(to: other)
        defer { try? FileManager.default.removeItem(at: other) }
        XCTAssertFalse(WavRepair.repair(other))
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

    // P2026-12-23: Dateinamen wie am PC und in Android (vorher „-“ statt „_“, Steuerzeichen blieben stehen)
    func testP23DateinamenWieAmPC() {
        // Erwartungen = pkpc.export.sanitize_file_name
        XCTAssertEqual(FileName.sanitize("Teamsitzung 12/2026: Dienstplan?"), "Teamsitzung 12_2026_ Dienstplan")
        XCTAssertEqual(FileName.sanitize("  ..Notiz \"Bus\" <neu> | alt.. "), "Notiz _Bus_ _neu_ _ alt")
        XCTAssertEqual(FileName.sanitize("CON"), "CON_")
        XCTAssertEqual(FileName.sanitize("Bericht\tvom\n7.12."), "Bericht_vom_7.12")
        XCTAssertEqual(FileName.sanitize("50%  Rabatt*"), "50% Rabatt")
        XCTAssertEqual(FileName.sanitize(""), "Protokoll")
        XCTAssertLessThanOrEqual(FileName.sanitize(String(repeating: "😀", count: 80)).utf8.count, 180)
    }

    // P2026-12-30: Zuständige aus dem passenden Belegsatz; „Frau X, ich habe …“ ist keine Zuweisung an Frau X
    // (dieselben Fälle wie „zustaendige“ in app/src/test/resources/regression_paritaet.json)
    func testP30ZustaendigeAusBelegsatz() {
        let segs = [(0, "Herr Brandt, wie sieht es mit dem Dienstplan aus?"), (1, "Zwei Nachtdienste sind noch offen."),
                    (0, "Danke, Frau Zelig. Herr Brandt, können Sie die übrigen zwei mit dem Springerpool klären?"),
                    (1, "Frau Albers, ich habe zwei Angebote für einen Neunsitzer eingeholt."),
                    (0, "Herr Brandt, schicken Sie mir bitte die beiden Angebote bis morgen."), (1, "Mache ich.")]
            .enumerated().map { Segment(speakerId: $0.element.0, start: Double($0.offset), end: Double($0.offset + 1), text: $0.element.1) }
        let names = [0: "Frau Albers", 1: "Herr Brandt"]
        let nameOf: (Int) -> String = { names[$0] ?? "Person \($0 + 1)" }
        XCTAssertEqual(ProtocolGenerator.resolveOwner("offen", 2, segs, nameOf, "Die übrigen zwei mit dem Springerpool klären"), "Herr Brandt")
        XCTAssertEqual(ProtocolGenerator.resolveOwner("Herr Brandt", 3, segs, nameOf, "Zwei Angebote für einen Neunsitzer einholen"), "Herr Brandt")
        XCTAssertEqual(ProtocolGenerator.resolveOwner("offen", 4, segs, nameOf, "Mir bitte die beiden Angebote bis morgen schicken"), "Herr Brandt")
    }

    // P2026-12-31: Aufgabe aus einer Bitte: „mir“ = wer bat, „bitte“ weg
    func testP31MirInAufgabeAusBitte() {
        XCTAssertEqual(TranscriptRules.ichBezug("Mir bitte die beiden Angebote bis morgen schicken", "Frau Albers"),
                       "Die beiden Angebote bis morgen an Frau Albers schicken")
        XCTAssertEqual(TranscriptRules.ichBezug("Die übrigen zwei klären und mir bis Mittwoch Bescheid geben", "Frau Albers"),
                       "Die übrigen zwei klären und Frau Albers bis Mittwoch Bescheid geben")
        XCTAssertEqual(TranscriptRules.ichBezug("Mir bitte die Liste schicken", "Person 2"), "Mir die Liste schicken")
        // P2026-12-41: Empfänger mit „an“, „Herrn“ im Dativ/Akkusativ
        XCTAssertEqual(TranscriptRules.ichBezug("Bitte mich morgen anrufen", "Frau Albers"), "Frau Albers morgen anrufen")
        XCTAssertEqual(TranscriptRules.ichBezug("Mir das Protokoll mailen.", "Herr Brandt"), "Das Protokoll an Herrn Brandt mailen.")
        // P2026-12-53: „an“ nur bei Versand-Verben, nie bei „mir und …“ (wie „ichbezug“ in regression_paritaet.json)
        XCTAssertEqual(TranscriptRules.ichBezug("Die Liste mir und Frau Kern schicken", "Herr Maier"), "Die Liste Herrn Maier und Frau Kern schicken")
        XCTAssertEqual(TranscriptRules.ichBezug("Mir bitte den Plan vorlegen", "Thomas"), "Thomas den Plan vorlegen")
        XCTAssertEqual(TranscriptRules.ichBezug("Bis Freitag bitte mir melden", "Frau Albers"), "Bis Freitag Frau Albers melden")
        XCTAssertEqual(TranscriptRules.ichBezug("Mir bitte die Mail weiterleiten", "Frau Kern"), "Die Mail an Frau Kern weiterleiten")
    }

    // P2026-12-42: Folgetermin nicht bei anderem Anlass (dieselben Fälle wie „termin“ in regression_paritaet.json)
    func testP42FolgeterminNichtBeiAnderemAnlass() {
        XCTAssertNil(NextMeeting.find(["Wir treffen uns am 24. Dezember zur Weihnachtsfeier der Bewohner."]))
        XCTAssertNil(NextMeeting.find(["Wir treffen uns zum Grillfest am 5. Juli."]))
        XCTAssertEqual(NextMeeting.find(["Wir treffen uns am 14. Januar zur nächsten Teamsitzung."])?.day, 14)
        XCTAssertEqual(NextMeeting.find(["Wir treffen uns am 2. Februar zum Elterngespräch."])?.month, 2)
        XCTAssertEqual(NextMeeting.find(["Wir sehen uns am 24. Dezember zur Weihnachtsfeier wieder."])?.day, 24)
        XCTAssertEqual(NextMeeting.find(["Gut. Wir treffen uns am 9. März. Zur Weihnachtsfeier kommt jeder."])?.month, 3)
        // P2026-12-55: „zum Jour fixe“, „zum Team“ sind die Besprechung selbst
        XCTAssertEqual(NextMeeting.find(["Wir treffen uns am 15. Januar zum Jour fixe."])?.day, 15)
        XCTAssertEqual(NextMeeting.find(["Wir treffen uns am 20. Februar zum Team."])?.month, 2)
    }

    // P2026-12-49: „Aufgaben erkennen“ aus: Grammatik gibt "aufgaben": [] vor, keine Aufgaben aus Zusagen,
    // Wortprotokoll ohne Modelllauf (wie ProtocolGenerator.kt und generator.py)
    func testP49AufgabenErkennenAus() throws {
        let answer = #"{"zusammenfassung":"Z.","themen":[],"beschluesse":[],"offene_punkte":[],"aufgaben":[{"aufgabe":"Angebote schicken","verantwortlich":"Herr Brandt","frist":"morgen"}],"erledigte_aufgaben":[],"sensible_daten":[]}"#
        let segs = [Segment(speakerId: 0, start: 0, end: 4, text: "Herr Brandt, schicken Sie mir bitte die Angebote bis morgen."),
                    Segment(speakerId: 1, start: 4, end: 6, text: "Ja, das mache ich bis morgen.")]
        let sp = [Speaker(id: 0, name: "Frau Albers"), Speaker(id: 1, name: "Herr Brandt")]
        let an = ParityTests.FakeModel(4096, ["*": answer])
        XCTAssertFalse(try ProtocolGenerator(model: an).generate(title: "T", dateMillis: 1795392000000, segments: segs,
                                                                 speakers: sp, wantSummary: true).tasks.isEmpty)
        let aus = ParityTests.FakeModel(4096, ["*": answer])
        let off = try ProtocolGenerator(model: aus, tasksOn: false).generate(title: "T", dateMillis: 1795392000000,
                                                                             segments: segs, speakers: sp, wantSummary: true)
        XCTAssertTrue(off.tasks.isEmpty)
        XCTAssertEqual(aus.calls.count, 1)
        XCTAssertTrue((aus.calls[0]["grammar"]?.stringValue ?? "").contains("[]\" tail"))
        XCTAssertEqual(aus.calls[0]["user"], an.calls[0]["user"])
        let wort = ParityTests.FakeModel(4096, ["*": answer])
        XCTAssertTrue(try ProtocolGenerator(model: wort, tasksOn: false).generate(title: "T", dateMillis: 1795392000000,
                                                                                  segments: segs, speakers: sp, wantSummary: false).tasks.isEmpty)
        XCTAssertTrue(wort.calls.isEmpty)
    }
}
