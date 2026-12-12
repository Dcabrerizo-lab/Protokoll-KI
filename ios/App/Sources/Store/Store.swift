import Foundation
import ProtokollCore
import SwiftUI

/// Ordner der App (alles bleibt auf dem Gerät, Dateischutz bis zur ersten Entsperrung nach dem Neustart; Aufnahme im Hintergrund bleibt möglich).
enum AppPaths {
    static let root: URL = {
        let u = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("ProtokollKI")
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true,
                                                 attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var v = URLResourceValues()
        v.isExcludedFromBackup = true
        var m = u
        try? m.setResourceValues(v)
        return u
    }()
    static func dir(_ name: String) -> URL {
        let u = root.appendingPathComponent(name)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }
    static var meetings: URL { dir("meetings") }
    static var models: URL { dir("models") }
    static var kvcache: URL { dir("kvcache") }
    static var team: URL { dir("team") }
    static func meeting(_ id: String) -> URL { dir("meetings/\(id)") }
}

struct ServerPairing: Codable, Equatable {
    var urls: [String]
    var fingerprint: String
    var token: String
    var name: String
}

struct AppSettings: Codable, Equatable {
    var onboarded = false
    var branche = "ALLGEMEIN"
    var subareas: [String] = []
    var vocabulary: [String] = []
    var defaultTemplate = "ALLGEMEIN"
    var modelSet = "auto"
    var ownName = ""
    var trackTasks = true
    /// Aufgaben erkennen (aus: kein Aufgabenteil, Protokoll schneller fertig)
    var detectTasks = true
    var keepAudio = true
    /// Team-Postfach (Standard aus; der Hausserver kann es zusätzlich für alle abschalten)
    var teamInbox = false
    var server: ServerPairing?
    /// App-Sperre mit Face ID / Touch ID / Code; dazu Sichtschutz im App-Wechsler
    var appLock = false
    /// Aufnahmen nach so vielen Tagen löschen (Text bleibt), 0 = nie
    var audioRetentionDays = 0

    init() {}
    init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        let def = AppSettings()
        onboarded = try c.decodeIfPresent(Bool.self, forKey: .onboarded) ?? def.onboarded
        branche = try c.decodeIfPresent(String.self, forKey: .branche) ?? def.branche
        subareas = try c.decodeIfPresent([String].self, forKey: .subareas) ?? []
        vocabulary = try c.decodeIfPresent([String].self, forKey: .vocabulary) ?? []
        defaultTemplate = try c.decodeIfPresent(String.self, forKey: .defaultTemplate) ?? def.defaultTemplate
        modelSet = try c.decodeIfPresent(String.self, forKey: .modelSet) ?? def.modelSet
        ownName = try c.decodeIfPresent(String.self, forKey: .ownName) ?? ""
        trackTasks = try c.decodeIfPresent(Bool.self, forKey: .trackTasks) ?? true
        detectTasks = try c.decodeIfPresent(Bool.self, forKey: .detectTasks) ?? true
        keepAudio = try c.decodeIfPresent(Bool.self, forKey: .keepAudio) ?? true
        teamInbox = try c.decodeIfPresent(Bool.self, forKey: .teamInbox) ?? false
        server = try c.decodeIfPresent(ServerPairing.self, forKey: .server)
        appLock = try c.decodeIfPresent(Bool.self, forKey: .appLock) ?? false
        audioRetentionDays = try c.decodeIfPresent(Int.self, forKey: .audioRetentionDays) ?? 0
    }

    var domain: [String] { Branchen.terms(branche, subareas) }
}

func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

func writeJSON<T: Encodable>(_ v: T, to url: URL) throws {
    let enc = JSONEncoder()
    enc.outputFormatting = [.sortedKeys]
    let data = try enc.encode(v)
    try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
}

func readJSON<T: Decodable>(_ t: T.Type, from url: URL) -> T? {
    guard let d = try? Data(contentsOf: url) else { return nil }
    return try? JSONDecoder().decode(T.self, from: d)
}

/// Besprechungen, Sprachnotizen, Ordner und Einstellungen
@MainActor
final class MeetingStore: ObservableObject {
    @Published private(set) var meetings: [Meeting] = []
    @Published private(set) var folders: [Folder] = []
    @Published var settings: AppSettings { didSet { if settings != oldValue { try? writeJSON(settings, to: settingsURL) } } }

    let settingsURL = AppPaths.root.appendingPathComponent("settings.json")
    let foldersURL = AppPaths.root.appendingPathComponent("folders.json")

    init() {
        settings = readJSON(AppSettings.self, from: AppPaths.root.appendingPathComponent("settings.json")) ?? AppSettings()
        reload()
    }

    /// beim letzten Beenden unterbrochene Auswertungen (ProtokollApp startet sie neu)
    var resumeIds: [String] = []

    func reload() {
        resumeIds = []
        let fm = FileManager.default
        let dirs = (try? fm.contentsOfDirectory(at: AppPaths.meetings, includingPropertiesForKeys: nil)) ?? []
        var out: [Meeting] = []
        for d in dirs {
            if var m = readJSON(Meeting.self, from: d.appendingPathComponent("meeting.json")) {
                // Abgebrochene Auswertung (App beendet): wieder als aufgenommen anzeigen
                // und beim Start von selbst weiter auswerten (resumeIds)
                if [.TRANSCRIBING, .SUMMARIZING, .QUEUED].contains(m.status) {
                    m.status = .RECORDED; m.progress = 0; m.progressText = ""
                    resumeIds.append(m.id)
                }
                if m.status == .RECORDING {
                    // App während der Aufnahme beendet: Längen im Kopf der Tondatei nachtragen, sonst gälte sie als leer
                    WavRepair.repair(d.appendingPathComponent(m.audioFile.isEmpty ? "audio.wav" : m.audioFile))
                    m.status = .RECORDED
                }
                out.append(m)
            }
        }
        meetings = out.sorted { $0.createdAt > $1.createdAt }
        folders = readJSON([Folder].self, from: foldersURL) ?? []
    }

    func meeting(_ id: String) -> Meeting? { meetings.first { $0.id == id } }

    func hasAudio(_ m: Meeting) -> Bool { fileSize(audioURL(m)) > 44 }
    func audioURL(_ m: Meeting) -> URL { AppPaths.meeting(m.id).appendingPathComponent(m.audioFile.isEmpty ? "audio.wav" : m.audioFile) }

    func create(title: String, kind: String = "meeting", folderId: String = "") -> Meeting {
        var m = Meeting(title: title, createdAt: nowMs())
        m.status = .RECORDING
        m.template = settings.defaultTemplate
        m.kind = kind
        m.folderId = folderId
        m.audioFile = "audio.wav"
        if kind == "note" { m.template = noteTemplate(); m.expectedSpeakers = 1 }
        save(m)
        return m
    }

    /// Vorlage für Sprachnotizen: Aktenvermerk, wenn vorhanden
    func noteTemplate() -> String {
        Templates.all.first { ["AKTENVERMERK", "VERMERK", "DIKTAT"].contains($0.name) }?.name ?? "ALLGEMEIN"
    }

    func save(_ m: Meeting, persist: Bool = true) {
        if let i = meetings.firstIndex(where: { $0.id == m.id }) { meetings[i] = m } else {
            meetings.insert(m, at: 0)
        }
        if persist { try? writeJSON(m, to: AppPaths.meeting(m.id).appendingPathComponent("meeting.json")) }
    }

    func update(_ id: String, persist: Bool = true, _ change: (inout Meeting) -> Void) {
        guard var m = meeting(id) else { return }
        change(&m)
        save(m, persist: persist)
    }

    func delete(_ id: String) {
        meetings.removeAll { $0.id == id }
        let dir = AppPaths.meeting(id)
        // Inhalt überschreiben ist auf Flash nicht verlässlich; Dateischutz + Löschen entfernt den Schlüssel
        try? FileManager.default.removeItem(at: dir)
        // zum Teilen erzeugte Kopien (PDF, Text) mit löschen
        try? FileManager.default.removeItem(at: FileManager.default.temporaryDirectory.appendingPathComponent("export", isDirectory: true))
    }

    /// Löschfrist: Aufnahmen fertig ausgewerteter Besprechungen nach der eingestellten Zahl von Tagen entfernen
    func applyRetention() {
        let days = settings.audioRetentionDays
        guard days > 0 else { return }
        let limit = nowMs() - Int64(days) * 86_400_000
        for m in meetings where m.status == .DONE && !m.audioDeleted && m.createdAt > 0 && m.createdAt < limit {
            deleteAudio(m.id)
        }
    }

    func deleteAudio(_ id: String) {
        guard let m = meeting(id) else { return }
        try? FileManager.default.removeItem(at: audioURL(m))
        update(id) { $0.audioDeleted = true }
    }

    // MARK: Aufgaben über alle Besprechungen

    func setTaskDone(_ mid: String, _ taskId: String, _ done: Bool, note: String? = nil) {
        update(mid) { m in
            if let i = m.tasks.firstIndex(where: { $0.id == taskId }) {
                m.tasks[i].done = done
                if let note { m.tasks[i].doneNote = note }
            }
        }
    }

    /// Offene Aufgaben früherer Besprechungen (bis 90 Tage, höchstens 20) für den Abgleich im neuen Protokoll
    func openTaskCandidates(for m: Meeting, limit: Int = 20, days: Int = 90) -> [(Meeting, TaskItem)] {
        let from = m.createdAt - Int64(days) * 86_400_000
        var out: [(Meeting, TaskItem)] = []
        for o in meetings where o.id != m.id && o.createdAt < m.createdAt && o.createdAt >= from && o.status == .DONE {
            for t in o.tasks where !t.done { out.append((o, t)) }
        }
        return Array(out.prefix(limit))
    }

    // MARK: Ordner

    func saveFolders(_ f: [Folder]) {
        folders = f
        try? writeJSON(f, to: foldersURL)
    }

    func addFolder(_ name: String, type: String, parent: String = "") -> Folder {
        let f = Folder(name: name.trimmingCharacters(in: .whitespacesAndNewlines), type: type, parentId: parent)
        saveFolders(folders + [f])
        return f
    }

    func folder(_ id: String) -> Folder? { id.isEmpty ? nil : folders.first { $0.id == id } }
}
