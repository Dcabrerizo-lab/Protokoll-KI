import Foundation
import XCTest
@testable import ProtokollCore

/// Kleiner Hausserver im Speicher mit denselben Regeln wie pc/pkpc/team.py (seq, base, 409, Postfach-Schalter)
final class FakeTeamServer: @unchecked Sendable {
    private let lock = NSLock()
    var seq = 0
    var records: [String: (seq: Int, blob: String)] = [:]
    var inbox = true

    func sync(since: Int, member: String) -> (Int, JValue) {
        lock.lock(); defer { lock.unlock() }
        let recs = records.filter { $0.value.seq > since && (inbox || !$0.key.hasPrefix("n-")) }
            .sorted { $0.value.seq < $1.value.seq }
            .map { JValue.object(["id": .string($0.key), "seq": .num($0.value.seq), "blob": .string($0.value.blob)]) }
        return (200, .object(["records": .array(recs), "seq": .num(seq), "members": .array([]), "role": .string("edit"),
                              "memberId": .string(member), "inbox": .bool(inbox)]))
    }

    func put(rid: String, blob: String, base: Int) -> (Int, JValue) {
        lock.lock(); defer { lock.unlock() }
        if rid.hasPrefix("n-") && !inbox { return (403, .object(["error": .string("Team-Postfach ist abgeschaltet")])) }
        let cur = records[rid]?.seq ?? 0
        if cur != base {
            let r = records[rid]!
            return (409, .object(["current": .object(["id": .string(rid), "seq": .num(r.seq), "blob": .string(r.blob)])]))
        }
        seq += 1
        records[rid] = (seq, blob)
        return (200, .object(["seq": .num(seq)]))
    }
}

struct FakeTransport: TeamTransport {
    let server: FakeTeamServer
    let member: String
    func sync(since: Int) async throws -> (Int, JValue) { server.sync(since: since, member: member) }
    func put(rid: String, blob: String, base: Int) async throws -> (Int, JValue) { server.put(rid: rid, blob: blob, base: base) }
}

final class TeamSessionTests: XCTestCase {
    let key = TeamCrypto.newTeamKey()

    func session(_ srv: FakeTeamServer, _ id: String) -> TeamSession {
        let m = TeamMembership(urls: ["https://haus.local:8765"], fingerprint: "", teamId: "0123456789abcdef", key: key,
                               memberId: id, token: "t", role: "edit", name: "Team")
        return TeamSession(m, transport: FakeTransport(server: srv, member: id))
    }

    func testTasksSyncAndMergeFields() async throws {
        let srv = FakeTeamServer()
        let anna = session(srv, "anna"), ben = session(srv, "ben")
        let rid = anna.addTask("Dienstplan erstellen", owner: "Ben", due: "2026-12-15")
        try await anna.sync()
        try await ben.sync()
        XCTAssertEqual(ben.tasks().first?.1["text"]?.stringValue, "Dienstplan erstellen")
        // gleichzeitige Änderung verschiedener Felder: beide bleiben erhalten
        anna.change(rid, ["due": .string("2026-12-20")])
        ben.setDone(rid, true, byName: "Ben")
        try await anna.sync()
        try await ben.sync()
        try await anna.sync()
        let t = anna.tasks().first!.1
        XCTAssertEqual(t["due"]?.stringValue, "2026-12-20")
        XCTAssertEqual(t["done"], .bool(true))
        XCTAssertEqual(t["doneBy"]?.stringValue, "Ben")
        XCTAssertTrue(srv.records.values.allSatisfy { !$0.blob.contains("Dienstplan") }, "Server sieht Klartext")
    }

    func testInboxToAllAndToOne() async throws {
        let srv = FakeTeamServer()
        let anna = session(srv, "anna"), ben = session(srv, "ben"), clara = session(srv, "clara")
        var n = Int64(1_000)
        anna.clock = { n += 1; return n }
        let tid = anna.addTask("Getränke bestellen")
        anna.sendMessage("Hallo zusammen")
        anna.sendMessage("Ben, bitte übernehmen", to: ["ben"], ref: (kind: "task", id: tid))
        try await anna.sync()
        try await ben.sync()
        try await clara.sync()
        XCTAssertTrue(ben.state.inboxAllowed)
        XCTAssertEqual(ben.messages().map { $0.1["text"]?.stringValue ?? "" }, ["Hallo zusammen", "Ben, bitte übernehmen"])
        XCTAssertEqual(clara.messages().map { $0.1["text"]?.stringValue ?? "" }, ["Hallo zusammen"])
        XCTAssertEqual(anna.messages().count, 2)
        XCTAssertEqual(ben.messages()[1].1["ref"]?["id"]?.stringValue, tid)
        XCTAssertEqual(ben.messages()[1].1["from"]?.stringValue, "anna")
    }

    func testInboxSwitchedOffCentrally() async throws {
        let srv = FakeTeamServer()
        let anna = session(srv, "anna"), ben = session(srv, "ben")
        anna.sendMessage("Vorher")
        try await anna.sync()
        srv.inbox = false
        try await ben.sync()
        XCTAssertFalse(ben.state.inboxAllowed)
        XCTAssertTrue(ben.messages().isEmpty)
        let rid = anna.sendMessage("Nachher")
        anna.addTask("Weiter möglich")
        do {
            try await anna.sync()
            XCTFail("Abschaltung nicht gemeldet")
        } catch let e as TeamError {
            XCTAssertEqual(e.code, 403)
        }
        XCTAssertTrue(anna.state.pending.isEmpty)
        XCTAssertNil(anna.state.records[rid])
        try await ben.sync()
        XCTAssertEqual(ben.tasks().map { $0.1["text"]?.stringValue ?? "" }, ["Weiter möglich"])
    }
}
