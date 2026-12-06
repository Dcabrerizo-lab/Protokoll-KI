import Foundation

// Datenmodell wie in der Android-App (data/Model.kt) und im PC-Programm (pkpc/model.py), gleiches JSON.
// So kann eine Besprechung ohne Umwandlung zwischen iPhone, Android, PC und Hausserver wechseln.

public struct Segment: Codable, Equatable, Sendable {
    public var speakerId: Int
    public var start: Double
    public var end: Double
    public var text: String
    public var edited: Bool = false

    public init(speakerId: Int, start: Double, end: Double, text: String, edited: Bool = false) {
        self.speakerId = speakerId; self.start = start; self.end = end; self.text = text; self.edited = edited
    }

    enum CodingKeys: String, CodingKey { case speakerId = "s", start = "a", end = "b", text = "t", edited = "e" }

    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        speakerId = try c.decodeIfPresent(Int.self, forKey: .speakerId) ?? 0
        start = try c.decodeIfPresent(Double.self, forKey: .start) ?? 0
        end = try c.decodeIfPresent(Double.self, forKey: .end) ?? 0
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        edited = try c.decodeIfPresent(Bool.self, forKey: .edited) ?? false
    }

    public func encode(to e: Encoder) throws {
        var c = e.container(keyedBy: CodingKeys.self)
        try c.encode(speakerId, forKey: .speakerId)
        try c.encode(start, forKey: .start)
        try c.encode(end, forKey: .end)
        try c.encode(text, forKey: .text)
        if edited { try c.encode(true, forKey: .edited) }
    }
}

public struct Speaker: Codable, Equatable, Sendable {
    public var id: Int
    public var name: String
    public var profileId: String?
    public init(id: Int, name: String, profileId: String? = nil) { self.id = id; self.name = name; self.profileId = profileId }
}

public struct TaskItem: Codable, Equatable, Identifiable, Sendable {
    public var text: String
    public var owner: String = "offen"
    public var due: String = "offen"
    public var done: Bool = false
    public var id: String = UUID().uuidString.lowercased()
    public var ref: Int = -1
    public var doneNote: String?
    public var edited: Bool = false

    public init(text: String, owner: String = "offen", due: String = "offen", done: Bool = false,
                id: String = UUID().uuidString.lowercased(), ref: Int = -1, doneNote: String? = nil, edited: Bool = false) {
        self.text = text; self.owner = owner; self.due = due; self.done = done; self.id = id; self.ref = ref
        self.doneNote = doneNote; self.edited = edited
    }

    enum CodingKeys: String, CodingKey { case text, owner, due, done, id, ref, doneNote, edited }

    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        owner = try c.decodeIfPresent(String.self, forKey: .owner) ?? "offen"
        due = try c.decodeIfPresent(String.self, forKey: .due) ?? "offen"
        done = try c.decodeIfPresent(Bool.self, forKey: .done) ?? false
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString.lowercased()
        ref = try c.decodeIfPresent(Int.self, forKey: .ref) ?? -1
        doneNote = try c.decodeIfPresent(String.self, forKey: .doneNote)
        edited = try c.decodeIfPresent(Bool.self, forKey: .edited) ?? false
    }

    public func encode(to e: Encoder) throws {
        var c = e.container(keyedBy: CodingKeys.self)
        try c.encode(text, forKey: .text); try c.encode(owner, forKey: .owner); try c.encode(due, forKey: .due)
        try c.encode(done, forKey: .done); try c.encode(id, forKey: .id); try c.encode(ref, forKey: .ref)
        try c.encode(doneNote, forKey: .doneNote)
        if edited { try c.encode(true, forKey: .edited) }
    }
}

public struct FollowUp: Codable, Equatable, Sendable {
    public var taskId: String
    public var meetingId: String
    public var text: String
    public var owner: String
    public var done: Bool
    public var ref: Int = -1
    public init(taskId: String, meetingId: String, text: String, owner: String, done: Bool, ref: Int = -1) {
        self.taskId = taskId; self.meetingId = meetingId; self.text = text; self.owner = owner; self.done = done; self.ref = ref
    }
}

public struct Topic: Codable, Equatable, Sendable {
    public var title: String
    public var points: [String]
    public var refs: [Int] = []
    public init(title: String, points: [String], refs: [Int] = []) { self.title = title; self.points = points; self.refs = refs }

    enum CodingKeys: String, CodingKey { case title, points, refs }
    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        points = try c.decodeIfPresent([String].self, forKey: .points) ?? []
        refs = try c.decodeIfPresent([Int].self, forKey: .refs) ?? []
    }
}

public struct Summary: Codable, Equatable, Sendable {
    public var overview: String = ""
    public var topics: [Topic] = []
    public var decisions: [String] = []
    public var openPoints: [String] = []
    public var decisionRefs: [Int] = []
    public var openPointRefs: [Int] = []

    public init(overview: String = "", topics: [Topic] = [], decisions: [String] = [], openPoints: [String] = [],
                decisionRefs: [Int] = [], openPointRefs: [Int] = []) {
        self.overview = overview; self.topics = topics; self.decisions = decisions; self.openPoints = openPoints
        self.decisionRefs = decisionRefs; self.openPointRefs = openPointRefs
    }

    public var isEmpty: Bool { overview.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && topics.isEmpty }

    enum CodingKeys: String, CodingKey { case overview, topics, decisions, openPoints, decisionRefs, openPointRefs }
    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        overview = try c.decodeIfPresent(String.self, forKey: .overview) ?? ""
        topics = try c.decodeIfPresent([Topic].self, forKey: .topics) ?? []
        decisions = try c.decodeIfPresent([String].self, forKey: .decisions) ?? []
        openPoints = try c.decodeIfPresent([String].self, forKey: .openPoints) ?? []
        decisionRefs = try c.decodeIfPresent([Int].self, forKey: .decisionRefs) ?? []
        openPointRefs = try c.decodeIfPresent([Int].self, forKey: .openPointRefs) ?? []
    }
}

public struct MeetingNote: Codable, Equatable, Identifiable, Sendable {
    public var id: String = UUID().uuidString.lowercased()
    public var atSec: Double = 0
    public var text: String = ""
    public var image: String?
    public var ocr: String = ""
    public var createdAt: Int64 = 0
    public var isPhoto: Bool { image != nil }
    public init(id: String = UUID().uuidString.lowercased(), atSec: Double = 0, text: String = "", image: String? = nil,
                ocr: String = "", createdAt: Int64 = 0) {
        self.id = id; self.atSec = atSec; self.text = text; self.image = image; self.ocr = ocr; self.createdAt = createdAt
    }
    enum CodingKeys: String, CodingKey { case id, atSec = "at", text, image, ocr, createdAt }
    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString.lowercased()
        atSec = max(0, (try? c.decodeIfPresent(Double.self, forKey: .atSec)) ?? 0)
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        image = try c.decodeIfPresent(String.self, forKey: .image)
        ocr = try c.decodeIfPresent(String.self, forKey: .ocr) ?? ""
        createdAt = (try? c.decodeIfPresent(Int64.self, forKey: .createdAt)) ?? 0
    }
}

public enum MeetingStatus: String, Codable, Sendable {
    case RECORDING, RECORDED, QUEUED, TRANSCRIBING, SUMMARIZING, DONE, FAILED
}

public struct Meeting: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var title: String
    public var createdAt: Int64
    public var durationSec: Double = 0
    public var audioFile: String = ""
    public var status: MeetingStatus = .RECORDED
    public var mode: String = "ERGEBNIS"               // ERGEBNIS | WORT
    public var expectedSpeakers: Int = 0
    public var segments: [Segment] = []
    public var speakers: [Speaker] = []
    public var summary: Summary = Summary()
    public var tasks: [TaskItem] = []
    public var error: String?
    public var agenda: [String] = []
    public var followUps: [FollowUp] = []
    public var sensitiveTerms: [String] = []
    public var audioDeleted: Bool = false
    public var template: String = "ALLGEMEIN"
    public var location: String = ""
    public var chair: String = ""
    public var minuteTaker: String = ""
    public var highlights: [Double] = []
    public var notes: [MeetingNote] = []
    public var participants: [String] = []
    public var tags: [String] = []
    public var language: String = ""
    public var progress: Double = 0                   // nur auf dem iPhone (Fortschritt der Auswertung)
    public var progressText: String = ""
    /// "meeting" (Standard) oder "note" (Sprachnotiz/Diktat), wie Android/PC
    public var kind: String = "meeting"
    /// Ordner der Dokumentation ("" = keiner), siehe Folder
    public var folderId: String = ""
    /// Einwilligung der Anwesenden (gleiches JSON wie Android/PC), nil = keine erfasst
    public var consent: MeetingConsent?
    /// Sprache des Protokolls ("" = wie Besprechung), erkannte gesprochene Sprachen, weitere Fassungen (wie Android/PC)
    public var protocolLanguage: String = ""
    public var spokenLanguages: [String] = []
    public var versions: [MeetingVersion] = []

    public var isNote: Bool { kind == "note" }

    public init(id: String = UUID().uuidString.lowercased(), title: String, createdAt: Int64) {
        self.id = id; self.title = title; self.createdAt = createdAt
    }

    public func speakerName(_ sid: Int) -> String {
        speakers.first(where: { $0.id == sid })?.name ?? "Person \(sid + 1)"
    }

    enum CodingKeys: String, CodingKey {
        case id, title, createdAt, durationSec, audioFile, status, mode, expectedSpeakers, segments, speakers, summary,
             tasks, error, agenda, followUps, sensitiveTerms, audioDeleted, template, location, chair, minuteTaker,
             highlights, notes, participants, tags, language, progress, progressText, kind, folderId, consent,
             protocolLanguage, spokenLanguages, versions
    }

    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        createdAt = try c.decodeIfPresent(Int64.self, forKey: .createdAt) ?? 0
        durationSec = try c.decodeIfPresent(Double.self, forKey: .durationSec) ?? 0
        audioFile = try c.decodeIfPresent(String.self, forKey: .audioFile) ?? ""
        status = (try? c.decodeIfPresent(MeetingStatus.self, forKey: .status)) ?? .RECORDED
        mode = try c.decodeIfPresent(String.self, forKey: .mode) ?? "ERGEBNIS"
        expectedSpeakers = try c.decodeIfPresent(Int.self, forKey: .expectedSpeakers) ?? 0
        segments = try c.decodeIfPresent([Segment].self, forKey: .segments) ?? []
        speakers = try c.decodeIfPresent([Speaker].self, forKey: .speakers) ?? []
        summary = try c.decodeIfPresent(Summary.self, forKey: .summary) ?? Summary()
        tasks = try c.decodeIfPresent([TaskItem].self, forKey: .tasks) ?? []
        error = try c.decodeIfPresent(String.self, forKey: .error)
        agenda = try c.decodeIfPresent([String].self, forKey: .agenda) ?? []
        followUps = try c.decodeIfPresent([FollowUp].self, forKey: .followUps) ?? []
        sensitiveTerms = try c.decodeIfPresent([String].self, forKey: .sensitiveTerms) ?? []
        audioDeleted = try c.decodeIfPresent(Bool.self, forKey: .audioDeleted) ?? false
        template = try c.decodeIfPresent(String.self, forKey: .template) ?? "ALLGEMEIN"
        location = try c.decodeIfPresent(String.self, forKey: .location) ?? ""
        chair = try c.decodeIfPresent(String.self, forKey: .chair) ?? ""
        minuteTaker = try c.decodeIfPresent(String.self, forKey: .minuteTaker) ?? ""
        highlights = try c.decodeIfPresent([Double].self, forKey: .highlights) ?? []
        notes = try c.decodeIfPresent([MeetingNote].self, forKey: .notes) ?? []
        participants = try c.decodeIfPresent([String].self, forKey: .participants) ?? []
        tags = try c.decodeIfPresent([String].self, forKey: .tags) ?? []
        language = try c.decodeIfPresent(String.self, forKey: .language) ?? ""
        progress = try c.decodeIfPresent(Double.self, forKey: .progress) ?? 0
        progressText = try c.decodeIfPresent(String.self, forKey: .progressText) ?? ""
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? "meeting"
        folderId = try c.decodeIfPresent(String.self, forKey: .folderId) ?? ""
        consent = try? c.decodeIfPresent(MeetingConsent.self, forKey: .consent)
        protocolLanguage = try c.decodeIfPresent(String.self, forKey: .protocolLanguage) ?? ""
        spokenLanguages = (try? c.decodeIfPresent([String].self, forKey: .spokenLanguages)) ?? []
        versions = (try? c.decodeIfPresent([MeetingVersion].self, forKey: .versions)) ?? []
    }
}

/// Weitere Fassung einer Besprechung (z. B. Kurzfassung für Gäste), gleiches JSON wie Android/PC (MeetingVersion)
public struct MeetingVersion: Codable, Equatable, Sendable, Identifiable {
    public var id: String
    public var kind: String
    public var role: String = ""
    public var lang: String = "de"
    public var text: String = ""
    public var createdAt: Int64 = 0
    public var model: String = ""

    public init(id: String = UUID().uuidString.lowercased(), kind: String, role: String = "", lang: String, text: String, createdAt: Int64, model: String) {
        self.id = id; self.kind = kind; self.role = role; self.lang = lang; self.text = text; self.createdAt = createdAt; self.model = model
    }

    enum CodingKeys: String, CodingKey { case id, kind, role, lang, text, createdAt, model }

    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString.lowercased()
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? ""
        role = try c.decodeIfPresent(String.self, forKey: .role) ?? ""
        lang = try c.decodeIfPresent(String.self, forKey: .lang) ?? "de"
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        createdAt = try c.decodeIfPresent(Int64.self, forKey: .createdAt) ?? 0
        model = try c.decodeIfPresent(String.self, forKey: .model) ?? ""
    }
}

/// Einwilligung der Anwesenden in die Aufnahme (wie Model.kt MeetingConsent / pc/pkpc/model.py).
/// method "gesprochen" (audioStart…audioEnd Sekunden) oder "abgehakt" (Namen in participants bestätigt); at in Epoch-ms.
public struct MeetingConsent: Codable, Equatable, Sendable {
    public static let spoken = "gesprochen"
    public static let checked = "abgehakt"
    public var method: String = MeetingConsent.checked
    public var at: Int64 = 0
    public var participants: [String] = []
    public var text: String = ""
    public var audioStart: Double = 0
    public var audioEnd: Double = 0
    public var total: Int = 0

    public init(method: String = MeetingConsent.checked, at: Int64 = 0, participants: [String] = [], text: String = "",
                audioStart: Double = 0, audioEnd: Double = 0, total: Int = 0) {
        self.method = method; self.at = at; self.participants = participants; self.text = text
        self.audioStart = audioStart; self.audioEnd = audioEnd; self.total = total
    }

    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        let m = try c.decodeIfPresent(String.self, forKey: .method) ?? ""
        method = m.isEmpty ? MeetingConsent.checked : m
        at = try c.decodeIfPresent(Int64.self, forKey: .at) ?? 0
        participants = try c.decodeIfPresent([String].self, forKey: .participants) ?? []
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        audioStart = try c.decodeIfPresent(Double.self, forKey: .audioStart) ?? 0
        audioEnd = try c.decodeIfPresent(Double.self, forKey: .audioEnd) ?? 0
        total = max(0, try c.decodeIfPresent(Int.self, forKey: .total) ?? 0)
    }

    /// Vermerk am Ende des Protokolls, gleicher Wortlaut wie ExportContent.kt consentNote / approval.py consent_note
    public func note(timeZone: TimeZone = .current) -> String {
        var head = "Einwilligung der Anwesenden eingeholt"
        if at > 0 {
            let f = DateFormatter()
            f.locale = Locale(identifier: "de_DE"); f.timeZone = timeZone; f.dateFormat = "dd.MM.yyyy HH:mm"
            head += " am " + f.string(from: Date(timeIntervalSince1970: Double(at) / 1000))
        }
        func mmss(_ s: Double) -> String { let t = s.isNaN || s < 0 ? 0 : Int(s); return "\(t / 60):" + String(format: "%02d", t % 60) }
        if method == MeetingConsent.spoken { return "\(head) (gesprochen, \(mmss(audioStart))–\(mmss(audioEnd)))" }
        let names = participants.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.joined(separator: ", ")
        return names.isEmpty ? "\(head) (abgehakt)" : "\(head) (abgehakt: \(names))"
    }
}

/// Redebeiträge, in die eine während der Aufnahme markierte Stelle fällt (wie Model.kt/model.py).
/// In einer Sprechpause zählt der Beitrag direkt davor (bis 10 s zurück), sonst der direkt danach (bis 3 s).
public func highlightedSegments(_ segments: [Segment], _ highlights: [Double]) -> Set<Int> {
    var out = Set<Int>()
    if highlights.isEmpty || segments.isEmpty { return out }
    for h in highlights {
        let inside = segments.indices.filter { segments[$0].start <= h && h <= segments[$0].end }
        if !inside.isEmpty { out.formUnion(inside); continue }
        let before = segments.indices.filter { segments[$0].end <= h }
        if let b = before.max(by: { segments[$0].end < segments[$1].end }), h - segments[b].end <= 10.0 {
            out.insert(b); continue
        }
        let after = segments.indices.filter { segments[$0].start >= h }
        if let a = after.min(by: { segments[$0].start < segments[$1].start }), segments[a].start - h <= 3.0 {
            out.insert(a)
        }
    }
    return out
}

// ---------------------------------------------------------------- Vorlagen

public struct ProtocolTemplate: Sendable, Identifiable, Hashable {
    public let name: String
    public let label: String
    public let description: String
    public let documentTitle: String
    public let signatures: [String]
    public let concernsClients: Bool
    public var id: String { name }
}

public enum Templates {
    public static let all: [ProtocolTemplate] = [
        .init(name: "ALLGEMEIN", label: "Allgemein", description: "Für jede Art von Besprechung", documentTitle: "Ergebnisprotokoll", signatures: [], concernsClients: false),
        .init(name: "DIENSTBESPRECHUNG", label: "Dienstbesprechung", description: "Team, Organisation, Termine", documentTitle: "Protokoll der Dienstbesprechung", signatures: ["Protokollführung", "Leitung"], concernsClients: false),
        .init(name: "FALLBESPRECHUNG", label: "Fallbesprechung", description: "Je Fall: Lage, Einschätzung, Maßnahmen", documentTitle: "Protokoll der Fallbesprechung", signatures: ["Protokollführung", "Fallverantwortliche Fachkraft"], concernsClients: true),
        .init(name: "UEBERGABE", label: "Übergabe", description: "Schicht- oder Dienstübergabe je Person", documentTitle: "Übergabeprotokoll", signatures: ["Übergebende Fachkraft", "Übernehmende Fachkraft"], concernsClients: true),
        .init(name: "VEREINSSITZUNG", label: "Vereinssitzung", description: "TOPs, Abstimmungen, Beschlussfähigkeit", documentTitle: "Sitzungsprotokoll", signatures: ["Sitzungsleitung", "Protokollführung"], concernsClients: false),
        .init(name: "GREMIENSITZUNG", label: "Betriebsrats-/MAV-Sitzung", description: "Beschlüsse mit Abstimmung, Mitbestimmung", documentTitle: "Sitzungsniederschrift", signatures: ["Vorsitz", "Protokollführung"], concernsClients: false),
        .init(name: "HILFEPLANGESPRAECH", label: "Hilfeplangespräch", description: "Ziele, Hilfen, Zuständigkeiten (§ 36 SGB VIII)", documentTitle: "Protokoll des Hilfeplangesprächs", signatures: ["Fallführende Fachkraft", "Protokollführung"], concernsClients: true),
        .init(name: "TEAMSITZUNG", label: "Teamsitzung", description: "Themen, Absprachen, Aufgaben im Team", documentTitle: "Protokoll der Teamsitzung", signatures: ["Moderation", "Protokollführung"], concernsClients: false),
        .init(name: "ELTERNGESPRAECH", label: "Elterngespräch", description: "Anlass, Sichtweisen, Vereinbarungen", documentTitle: "Protokoll des Elterngesprächs", signatures: ["Gesprächsführung", "Protokollführung"], concernsClients: false),
        .init(name: "SUPERVISION", label: "Supervision", description: "Fall- oder Teamsupervision, anonymisiert", documentTitle: "Protokoll der Supervision", signatures: ["Supervisionsleitung", "Protokollführung"], concernsClients: true),
        .init(name: "TELEFONAT", label: "Telefonat / Gesprächsnotiz", description: "Zwei Gesprächspartner: Anliegen, Absprachen, Rückruf", documentTitle: "Gesprächsnotiz", signatures: [], concernsClients: false),
    ]

    public static func of(_ name: String?) -> ProtocolTemplate {
        all.first(where: { $0.name == name }) ?? all[0]
    }
}

/// Ordner der Dokumentation (pro Klient, Patient, Gremium …), Format wie folders.json in Android/PC
public struct Folder: Codable, Equatable, Identifiable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var type: String          // klient | patient | gremium | projekt | sonstig
    public var parentId: String
    public var createdAt: Int64
    public var archived: Bool

    public static let types: [(String, String)] = [("klient", "Klient/in"), ("patient", "Patient/in"), ("gremium", "Gremium"),
                                                   ("projekt", "Projekt"), ("sonstig", "Sonstiges")]

    public init(id: String = UUID().uuidString.lowercased(), name: String, type: String = "sonstig", parentId: String = "",
                createdAt: Int64 = Int64(Date().timeIntervalSince1970 * 1000), archived: Bool = false) {
        self.id = id; self.name = name; self.type = type; self.parentId = parentId; self.createdAt = createdAt; self.archived = archived
    }

    public init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        type = try c.decodeIfPresent(String.self, forKey: .type) ?? "sonstig"
        parentId = try c.decodeIfPresent(String.self, forKey: .parentId) ?? ""
        createdAt = try c.decodeIfPresent(Int64.self, forKey: .createdAt) ?? 0
        archived = try c.decodeIfPresent(Bool.self, forKey: .archived) ?? false
    }

    /// Ordner, dessen Name im Diktat genannt wird ("… für Frau Meier", "Ordner Teamsitzung"): längster Treffer
    public static func suggest(_ text: String, _ folders: [Folder]) -> Folder? {
        let t = " " + Vocabulary.norm(text.replacingOccurrences(of: "-", with: " ")) + " "
        let flatText = " " + text.lowercased().components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }
            .joined(separator: " ") + " "
        var best: Folder?
        for f in folders where !f.archived {
            let words = f.name.lowercased().components(separatedBy: CharacterSet.alphanumerics.inverted).filter { $0.count >= 3 }
            guard !words.isEmpty else { continue }
            let hit = flatText.contains(" " + words.joined(separator: " ") + " ") ||
                (words.count > 1 && words.allSatisfy { flatText.contains(" " + $0 + " ") }) ||
                (words.count == 1 && t.contains(Vocabulary.norm(f.name)) && Vocabulary.norm(f.name).count >= 5)
            if hit && (best == nil || f.name.count > best!.name.count) { best = f }
        }
        return best
    }
}
