import XCTest
@testable import ProtokollCore

/// P2026-12-82/83: iPhone-Sicherung ohne Hausserver-Kopplung, kein halber Besprechungsordner nach Abbruch.
final class BackupFilesTests: XCTestCase {
    func testSettingsWithoutPairingAndLock() throws {
        let raw = #"{"branche":"PFLEGE","appLock":true,"server":{"urls":["https://10.0.0.2:8443"],"fingerprint":"ab","token":"geheim","name":"Haus"},"ownName":"Frau Muster"}"#
        let out = try XCTUnwrap(BackupFiles.sanitizedSettings(Data(raw.utf8)))
        let text = String(decoding: out, as: UTF8.self)
        XCTAssertFalse(text.contains("geheim"))
        XCTAssertFalse(text.contains("fingerprint"))
        XCTAssertFalse(text.contains("10.0.0.2"))
        let obj = try XCTUnwrap(JSONSerialization.jsonObject(with: out) as? [String: Any])
        XCTAssertNil(obj["server"])
        XCTAssertEqual(obj["appLock"] as? Bool, false)
        XCTAssertEqual(obj["branche"] as? String, "PFLEGE")
        XCTAssertEqual(obj["ownName"] as? String, "Frau Muster")
    }

    func testBrokenSettingsAreNotCopied() {
        XCTAssertNil(BackupFiles.sanitizedSettings(Data("kaputt".utf8)))
        XCTAssertNil(BackupFiles.sanitizedSettings(Data("[1,2]".utf8)))
    }

    private func tempDir() throws -> URL {
        let u = FileManager.default.temporaryDirectory.appendingPathComponent("pk-backup-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }

    func testCopyLandsComplete() throws {
        let base = try tempDir()
        defer { try? FileManager.default.removeItem(at: base) }
        let src = base.appendingPathComponent("quelle/m1")
        try FileManager.default.createDirectory(at: src, withIntermediateDirectories: true)
        try Data("{}".utf8).write(to: src.appendingPathComponent("meeting.json"))
        try Data(repeating: 1, count: 1000).write(to: src.appendingPathComponent("audio.wav"))
        let target = base.appendingPathComponent("meetings/m1")
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        let staging = base.appendingPathComponent("zwischen")
        try BackupFiles.copyDirectoryAtomically(from: src, to: target, staging: staging)
        XCTAssertTrue(FileManager.default.fileExists(atPath: target.appendingPathComponent("meeting.json").path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: target.appendingPathComponent("audio.wav").path))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: staging.path), [])
    }

    func testFailedCopyLeavesNothing() throws {
        let base = try tempDir()
        defer { try? FileManager.default.removeItem(at: base) }
        let src = base.appendingPathComponent("gibt-es-nicht")
        let target = base.appendingPathComponent("meetings/m1")
        let staging = base.appendingPathComponent("zwischen")
        XCTAssertThrowsError(try BackupFiles.copyDirectoryAtomically(from: src, to: target, staging: staging))
        XCTAssertFalse(FileManager.default.fileExists(atPath: target.path))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: staging.path), [])
        BackupFiles.clearStaging(staging)
        XCTAssertFalse(FileManager.default.fileExists(atPath: staging.path))
    }

    /// P2026-12-90 (Fable K4): Sicherung in iCloud Drive mit noch nicht geladenen Dateien. Ordner mit Platzhalter
    /// wurden stillschweigend übergangen; eine Kopie mit Platzhaltern darf nicht als Besprechung ankommen.
    func testICloudPlaceholders() throws {
        XCTAssertEqual(BackupFiles.realName(ofPlaceholder: ".meeting.json.icloud"), "meeting.json")
        XCTAssertEqual(BackupFiles.realName(ofPlaceholder: ".audio.m4a.icloud"), "audio.m4a")
        XCTAssertNil(BackupFiles.realName(ofPlaceholder: "meeting.json"))
        XCTAssertNil(BackupFiles.realName(ofPlaceholder: ".icloud"))
        XCTAssertEqual(BackupFiles.placeholderName(for: "meeting.json"), ".meeting.json.icloud")

        let base = try tempDir()
        defer { try? FileManager.default.removeItem(at: base) }
        let src = base.appendingPathComponent("quelle/m1")
        try FileManager.default.createDirectory(at: src, withIntermediateDirectories: true)
        try Data().write(to: src.appendingPathComponent(".meeting.json.icloud"))
        XCTAssertTrue(BackupFiles.looksLikeMeeting(src))
        XCTAssertEqual(BackupFiles.placeholders(in: src).map(\.lastPathComponent), ["meeting.json"])
        let target = base.appendingPathComponent("meetings/m1")
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        let staging = base.appendingPathComponent("zwischen")
        XCTAssertThrowsError(try BackupFiles.copyDirectoryAtomically(from: src, to: target, staging: staging, requiredFile: "meeting.json"))
        XCTAssertFalse(FileManager.default.fileExists(atPath: target.path))
        // geladen: echte Datei da, Platzhalter weg → kommt an
        try FileManager.default.removeItem(at: src.appendingPathComponent(".meeting.json.icloud"))
        try Data("{}".utf8).write(to: src.appendingPathComponent("meeting.json"))
        try Data().write(to: src.appendingPathComponent(".audio.m4a.icloud"))
        XCTAssertThrowsError(try BackupFiles.copyDirectoryAtomically(from: src, to: target, staging: staging, requiredFile: "meeting.json"))
        try FileManager.default.removeItem(at: src.appendingPathComponent(".audio.m4a.icloud"))
        try BackupFiles.copyDirectoryAtomically(from: src, to: target, staging: staging, requiredFile: "meeting.json")
        XCTAssertTrue(FileManager.default.fileExists(atPath: target.appendingPathComponent("meeting.json").path))
        let empty = base.appendingPathComponent("quelle/leer")
        try FileManager.default.createDirectory(at: empty, withIntermediateDirectories: true)
        XCTAssertFalse(BackupFiles.looksLikeMeeting(empty))
    }

    /// P2026-12-91 (Fable K6a): Übernehmen ersetzte das eigene Wörterbuch des Geräts ohne Rückfrage.
    func testWordsAreMerged() {
        XCTAssertEqual(BackupFiles.mergeWords(["Hilfeplan", "SIS"], ["sis", "Teilhabe", " ", "Hilfeplan "]),
                       ["Hilfeplan", "SIS", "Teilhabe"])
    }
}
