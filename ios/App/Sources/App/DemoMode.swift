import Foundation
import ProtokollCore

/// Bildschirmfotos für den App Store: Start mit "-pkdemo -pkscreen <name>" (nur im Simulator, siehe ios.yml).
/// Erfundene Beispieldaten aus scripts/store/demo_data.py, echte Oberfläche der App.
@MainActor
enum DemoMode {
    /// Nur im Simulator bzw. in Testversionen: in der ausgelieferten App darf ein Startparameter weder die
    /// Besprechungen löschen noch die App-Sperre umgehen.
    static var active: Bool {
        #if DEBUG || targetEnvironment(simulator)
        return ProcessInfo.processInfo.arguments.contains("-pkdemo")
        #else
        return false
        #endif
    }

    static var screen: String {
        let a = ProcessInfo.processInfo.arguments
        guard let i = a.firstIndex(of: "-pkscreen"), i + 1 < a.count else { return "meetings" }
        return a[i + 1]
    }

    /// Anfangsreiter im Protokoll (0 Protokoll, 1 Aufgaben, 2 Transkript)
    static var section: Int {
        let a = ProcessInfo.processInfo.arguments
        guard let i = a.firstIndex(of: "-pksection"), i + 1 < a.count else { return 0 }
        return Int(a[i + 1]) ?? 0
    }

    struct IdleTransport: TeamTransport {
        let members: [JValue]
        func sync(since: Int) async throws -> (Int, JValue) {
            (200, .object(["records": .array([]), "seq": .num(max(since, 100)), "role": .string("edit"), "inbox": .bool(true),
                           "members": .array(members)]))
        }
        func put(rid: String, blob: String, base: Int) async throws -> (Int, JValue) { (200, .object(["seq": .num(base + 1)])) }
    }

    static func seed(store: MeetingStore, teams: TeamStore, nav: AppNavigation) {
        guard let url = Bundle.main.url(forResource: "store-demo", withExtension: "json"),
              let raw = try? Data(contentsOf: url),
              let data = JValue.parse(String(decoding: raw, as: UTF8.self)) else { return }
        store.meetings.map { $0.id }.forEach(store.delete)
        for m in data["meetings"]?.arrayValue ?? [] {
            if let d = m.jsonText.data(using: .utf8), let meeting = try? JSONDecoder().decode(Meeting.self, from: d) { store.save(meeting) }
        }
        if let d = (data["folders"] ?? .array([])).jsonText.data(using: .utf8), let f = try? JSONDecoder().decode([Folder].self, from: d) {
            store.saveFolders(f)
        }
        var s = store.settings
        s.onboarded = true
        s.branche = Branchen.all.first { $0.name == "SOZIAL" }?.name ?? s.branche
        s.ownName = "Ich"
        s.teamInbox = true
        store.settings = s
        store.reload()

        if let t = data["team"] {
            var st = TeamState()
            st.inbox = true
            st.seq = 100
            func rec(_ id: String, _ o: [String: JValue]) { st.records[id] = o; st.server[id] = o; st.seqs[id] = 1 }
            rec("team", ["kind": .string("team"), "name": t["name"] ?? .string("Team")])
            var members: [JValue] = []
            for m in t["members"]?.arrayValue ?? [] {
                let a = m.arrayValue ?? []
                guard a.count >= 3, let id = a[0].stringValue else { continue }
                rec("m-\(id)", ["kind": .string("member"), "name": a[2]])
                members.append(.object(["id": .string(id), "role": a[1], "revoked": .bool(false)]))
            }
            let now = nowMs()
            for (i, x) in (t["tasks"]?.arrayValue ?? []).enumerated() {
                let a = x.arrayValue ?? []
                guard a.count >= 5 else { continue }
                rec("t-demo\(i)", ["kind": .string("task"), "text": a[0], "owner": a[1], "due": a[2], "done": a[3],
                                   "doneBy": a[3].truthy ? a[1] : .string(""), "meetingTitle": a[4], "createdAt": .num(now - Int64(10 - i) * 60_000)])
            }
            rec("p-demo", ["kind": .string("protocol"), "title": .string("Teamsitzung Wohngruppe Sonnenhof"), "date": .num(now - 3_600_000),
                           "sharedBy": .string("Anna Berger"), "overview": .string("Dienstplan, Weihnachtsfeier und Neuaufnahme besprochen.")])
            for (i, x) in (t["messages"]?.arrayValue ?? []).enumerated() {
                let a = x.arrayValue ?? []
                guard a.count >= 3 else { continue }
                rec("n-demo\(i)", ["kind": .string("msg"), "from": a[0], "text": a[1], "to": .array([]), "sentAt": a[2]])
            }
            let m = TeamMembership(urls: ["https://haus.local:8765"], fingerprint: "00", teamId: "0123456789abcdef",
                                   key: TeamCrypto.newTeamKey(), memberId: t["me"]?.stringValue ?? "me", token: "demo", role: "edit",
                                   name: t["name"]?.stringValue ?? "Team")
            teams.addLocal(m, state: st, transport: IdleTransport(members: members))
        }

        switch screen {
        case "detail": nav.tab = .meetings; nav.openMeeting = "demo-team"
        case "note": nav.tab = .meetings; nav.openMeeting = "demo-note-meier"
        case "tasks": nav.tab = .tasks
        case "folders": nav.tab = .folders
        case "folder": nav.tab = .folders; nav.openFolder = "f-meier"
        case "team": nav.tab = .team; nav.openTeam = "0123456789abcdef"
        case "inbox": nav.openTeamInbox("0123456789abcdef")
        case "settings": nav.tab = .settings
        default: nav.tab = .meetings
        }
    }
}
