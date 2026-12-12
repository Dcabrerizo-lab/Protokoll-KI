import BackgroundTasks
import Foundation
import ProtokollCore
import UserNotifications

/// Teambereiche dieses iPhones: Mitgliedschaften, entschlüsselter Stand, Abgleich und Mitteilungen bei neuen Nachrichten.
/// Ohne Push-Dienst (Datenschutz): Abgleich beim Öffnen, alle 30 s im Vordergrund und per Hintergrundaktualisierung.
@MainActor
final class TeamStore: ObservableObject {
    static let refreshTask = "de.protokollki.team.refresh"

    struct Entry: Codable {
        var membership: TeamMembership
        var state: TeamState
        var seenMessagesAt: Int64 = 0
        var notifiedAt: Int64 = 0
    }

    @Published private(set) var teams: [Entry] = []
    @Published private(set) var syncing: Set<String> = []
    @Published var lastError: [String: String] = [:]
    @Published private(set) var revision = 0
    /// teams.json war beim Start unlesbar (gesichert als teams.json.defekt-…)
    @Published private(set) var damaged = false

    private var sessions: [String: TeamSession] = [:]
    private var timer: Timer?
    private let file = AppPaths.team.appendingPathComponent("teams.json")

    init() {
        if FileManager.default.fileExists(atPath: file.path), readJSON([Entry].self, from: file) == nil {
            // unlesbar: sichern und melden statt still leer starten und beim nächsten Speichern überschreiben (P2026-12-33)
            let backup = file.deletingLastPathComponent()
                .appendingPathComponent("teams.json.defekt-\(Int(Date().timeIntervalSince1970))")
            try? FileManager.default.moveItem(at: file, to: backup)
            damaged = true
        }
        teams = readJSON([Entry].self, from: file) ?? []
        for e in teams { sessions[e.membership.teamId] = TeamSession(e.membership, state: e.state, transport: TeamClient(e.membership)) }
    }

    func session(_ teamId: String) -> TeamSession? { sessions[teamId] }
    func entry(_ teamId: String) -> Entry? { teams.first { $0.membership.teamId == teamId } }

    private func persist() {
        for i in teams.indices {
            if let s = sessions[teams[i].membership.teamId] {
                teams[i].state = s.state
                teams[i].membership = s.membership
            }
        }
        try? writeJSON(teams, to: file)
        revision += 1
    }

    // MARK: Beitreten und Verlassen

    func join(_ link: String, name: String) async throws -> String {
        let inv = try TeamInvite.parse(link)
        if entry(inv.teamId) != nil { return inv.teamId }
        guard !inv.fingerprint.isEmpty else {
            throw TeamError(0, "Dieser Link ist für den Browser. Bitte den QR-Code „für die App“ verwenden.")
        }
        let m = try await TeamClient.join(inv, name: name)
        let s = TeamSession(m, transport: TeamClient(m))
        sessions[m.teamId] = s
        damaged = false
        teams.append(Entry(membership: m, state: s.state))
        // eigenen Namen im Team hinterlegen (verschlüsselt wie alles andere)
        s.change("m-\(m.memberId)", ["kind": .string("member"), "name": .string(name)])
        persist()
        await sync(m.teamId)
        return m.teamId
    }

    /// Nur für Bildschirmfotos (DemoMode): Team ohne Hausserver einhängen
    func addLocal(_ m: TeamMembership, state: TeamState, transport: TeamTransport) {
        sessions[m.teamId] = TeamSession(m, state: state, transport: transport)
        teams.removeAll { $0.membership.teamId == m.teamId }
        teams.append(Entry(membership: m, state: state))
        persist()
    }

    func leave(_ teamId: String) {
        // auch beim Hausserver abmelden, sonst sehen die anderen das Mitglied weiter (L9); ohne Verbindung best effort
        if let m = entry(teamId)?.membership { Task.detached { _ = try? await TeamClient(m).leave() } }
        sessions[teamId] = nil
        teams.removeAll { $0.membership.teamId == teamId }
        persist()
    }

    func invite(_ teamId: String, role: String) async throws -> String {
        guard let e = entry(teamId) else { throw TeamError(404, "Team nicht gefunden") }
        let (code, res) = try await TeamClient(e.membership).invite(role: role, hours: 72)
        guard code == 200, let c = res["code"]?.stringValue else { throw TeamError(code, res["error"]?.stringValue ?? "Einladung fehlgeschlagen") }
        let inv = TeamInvite(urls: e.membership.urls, fingerprint: e.membership.fingerprint, teamId: teamId, code: c,
                             key: e.membership.key, name: sessions[teamId]?.teamName ?? e.membership.name)
        return inv.appLink
    }

    // MARK: Änderungen

    func change(_ teamId: String, _ body: (TeamSession) -> Void) {
        guard let s = sessions[teamId] else { return }
        body(s)
        persist()
        Task { await sync(teamId) }
    }

    func shareProtocol(_ m: Meeting, to teamId: String, sharedBy: String) {
        change(teamId) { s in
            var ids: [String] = []
            for t in m.tasks where !t.done {
                ids.append(s.addTask(t.text, owner: t.owner, due: t.due,
                                     extra: ["meetingTitle": .string(m.title), "meetingDate": .num(m.createdAt)]))
            }
            s.change(newTeamRecordId("protocol"), ProtocolText.teamRecord(m, taskIds: ids, sharedBy: sharedBy))
        }
    }

    // MARK: Abgleich

    func syncAll() async {
        for e in teams { await sync(e.membership.teamId) }
    }

    func sync(_ teamId: String) async {
        guard let s = sessions[teamId], !syncing.contains(teamId) else { return }
        syncing.insert(teamId)
        defer { syncing.remove(teamId) }
        do {
            try await s.sync()
            lastError[teamId] = nil
        } catch let e as TeamError {
            lastError[teamId] = e.message
        } catch {
            lastError[teamId] = "Hausserver nicht erreichbar. Änderungen werden später gesendet."
        }
        persist()
    }

    func startForegroundSync() {
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.syncAll() }
        }
        Task { await syncAll() }
    }

    func stopForegroundSync() { timer?.invalidate(); timer = nil }

    // MARK: Team-Postfach

    func inboxActive(_ teamId: String, enabled: Bool) -> Bool {
        enabled && (sessions[teamId]?.state.inboxAllowed ?? false)
    }

    func messages(_ teamId: String) -> [(String, [String: JValue])] { sessions[teamId]?.messages() ?? [] }

    func unread(_ teamId: String) -> Int {
        guard let e = entry(teamId), let s = sessions[teamId] else { return 0 }
        return s.messages().filter { ($0.1["sentAt"]?.intValue ?? 0) > Int(e.seenMessagesAt) && $0.1["from"]?.stringValue != e.membership.memberId }.count
    }

    func markSeen(_ teamId: String) {
        guard let i = teams.firstIndex(where: { $0.membership.teamId == teamId }) else { return }
        let last = Int64(messages(teamId).last?.1["sentAt"]?.intValue ?? 0)
        if last > teams[i].seenMessagesAt { teams[i].seenMessagesAt = last; persist() }
    }

    func send(_ teamId: String, text: String, to: [String], ref: (kind: String, id: String)? = nil) {
        change(teamId) { $0.sendMessage(text, to: to, ref: ref) }
    }

    /// Lokale Mitteilung für neue Nachrichten (Inhalt bleibt auf dem Gerät, kein Push-Dienst)
    func notifyNew(enabled: Bool) {
        guard enabled else { return }
        for i in teams.indices {
            let tid = teams[i].membership.teamId
            guard inboxActive(tid, enabled: true), let s = sessions[tid] else { continue }
            let me = teams[i].membership.memberId
            let fresh = s.messages().filter { ($0.1["sentAt"]?.intValue ?? 0) > Int(max(teams[i].notifiedAt, teams[i].seenMessagesAt))
                && $0.1["from"]?.stringValue != me }
            guard let last = fresh.last else { continue }
            teams[i].notifiedAt = Int64(last.1["sentAt"]?.intValue ?? 0)
            let c = UNMutableNotificationContent()
            c.title = s.teamName
            let who = s.memberName(last.1["from"]?.stringValue ?? "")
            c.body = fresh.count == 1 ? "\(who.isEmpty ? "Neue Nachricht" : who): \(last.1["text"]?.stringValue ?? "")"
                : "\(fresh.count) neue Nachrichten"
            c.sound = .default
            c.userInfo = ["team": tid]
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "team-\(tid)", content: c, trigger: nil))
        }
        persist()
    }

    static func requestNotifications() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
    }

    // MARK: Hintergrund

    static func scheduleRefresh() {
        let r = BGAppRefreshTaskRequest(identifier: refreshTask)
        r.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(r)
    }
}
