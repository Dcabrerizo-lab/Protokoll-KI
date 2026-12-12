import ProtokollCore
import SwiftUI
import VisionKit

/// Teambereich: gemeinsame Aufgaben und Protokolle, Team-Postfach. Nur über den Hausserver der Einrichtung,
/// Ende-zu-Ende verschlüsselt (Schlüssel nur auf den Geräten der Mitglieder).
struct TeamView: View {
    @EnvironmentObject var teams: TeamStore
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var nav: AppNavigation
    @State private var joining = false
    @State private var path: [String] = []

    var body: some View {
        NavigationStack(path: $path) {
            List {
                if teams.damaged {
                    Section {
                        Label("Die gespeicherten Teams waren beschädigt und konnten nicht geladen werden. Bitte nehmen Sie die Einladungen erneut an.",
                              systemImage: "exclamationmark.triangle").foregroundStyle(.red)
                    }
                }
                if teams.teams.isEmpty {
                    Section {
                        VStack(alignment: .leading, spacing: 10) {
                            Label("Gemeinsam arbeiten, ohne fremde Cloud", systemImage: "person.3").font(.headline)
                            Text("Aufgaben und Protokolle mit dem Team teilen: über den Hausserver Ihrer Einrichtung, Ende-zu-Ende verschlüsselt. Der Server kann nichts lesen.")
                                .foregroundStyle(.secondary)
                            Text("Lassen Sie sich von der Teamleitung eine Einladung geben (QR-Code oder Link).").font(.callout)
                        }
                        .padding(.vertical, 6)
                    }
                }
                ForEach(teams.teams, id: \.membership.teamId) { e in
                    let tid = e.membership.teamId
                    NavigationLink(value: tid) {
                        HStack {
                            VStack(alignment: .leading) {
                                Text(teams.session(tid)?.teamName ?? e.membership.name).font(.headline)
                                Text("\(teams.session(tid)?.tasks().filter { !($0.1["done"]?.truthy ?? false) }.count ?? 0) offene Aufgaben")
                                    .font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer()
                            let n = store.settings.teamInbox ? teams.unread(tid) : 0
                            if n > 0 { Text("\(n)").font(.caption.bold()).padding(6).background(Circle().fill(.red)).foregroundStyle(.white) }
                        }
                    }
                }
                Section {
                    Button { joining = true } label: { Label("Einladung annehmen", systemImage: "qrcode.viewfinder") }
                }
            }
            .navigationTitle("Team")
            .navigationDestination(for: String.self) { TeamDetail(teamId: $0) }
            .refreshable { await teams.syncAll() }
            .sheet(isPresented: $joining) { JoinTeamSheet(initial: nav.pendingInvite ?? "") { tid in path = [tid] } }
            .onChange(of: nav.pendingInvite) { _, v in if v != nil { joining = true } }
            .onChange(of: nav.openTeam) { _, v in if let v { path = [v]; nav.openTeam = nil } }
            .onAppear { if let v = nav.openTeam { path = [v]; nav.openTeam = nil } }
        }
    }
}

struct TeamDetail: View {
    let teamId: String
    @EnvironmentObject var teams: TeamStore
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var nav: AppNavigation
    @State private var tab = 0
    @State private var newTask = false
    @State private var inviteLink: String?
    @State private var inviteError: String?
    @State private var confirmLeave = false
    @Environment(\.dismiss) private var dismiss

    var session: TeamSession? { teams.session(teamId) }
    var inbox: Bool { teams.inboxActive(teamId, enabled: store.settings.teamInbox) }
    var canEdit: Bool { (session?.state.role ?? "read") != "read" }

    var body: some View {
        let _ = teams.revision
        List {
            if let err = teams.lastError[teamId] {
                Section { Label(err, systemImage: "exclamationmark.triangle").foregroundStyle(.orange).font(.callout) }
            }
            Picker("Bereich", selection: $tab) {
                Text("Aufgaben").tag(0)
                Text("Protokolle").tag(1)
                if inbox { Text(teams.unread(teamId) > 0 ? "Postfach (\(teams.unread(teamId)))" : "Postfach").tag(3) }
                Text("Mitglieder").tag(2)
            }
            .pickerStyle(.segmented)
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())
            switch tab {
            case 0: tasks
            case 1: protocols
            case 3: TeamInboxSection(teamId: teamId)
            default: members
            }
        }
        .navigationTitle(session?.teamName ?? "Team")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await teams.sync(teamId) }
        .toolbar {
            if teams.syncing.contains(teamId) { ToolbarItem(placement: .topBarTrailing) { ProgressView() } }
        }
        .sheet(isPresented: $newTask) {
            TaskEditor(task: TaskItem(text: "", owner: store.settings.ownName.isEmpty ? "offen" : store.settings.ownName)) { t in
                teams.change(teamId) { $0.addTask(t.text, owner: t.owner, due: t.due) }
            }
        }
        .sheet(item: Binding(get: { inviteLink.map { InviteShare(link: $0) } }, set: { inviteLink = $0?.link })) { InviteSheet(link: $0.link) }
        .alert("Einladung fehlgeschlagen", isPresented: Binding(get: { inviteError != nil }, set: { if !$0 { inviteError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(inviteError ?? "") }
        .confirmationDialog("Team auf diesem iPhone verlassen?", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("Verlassen", role: .destructive) { teams.leave(teamId); dismiss() }
        }
        .onAppear { if nav.openInbox && inbox { tab = 3; nav.openInbox = false } }
        .onChange(of: tab) { _, t in if t == 3 { teams.markSeen(teamId) } }
    }

    @ViewBuilder var tasks: some View {
        let list = (session?.tasks() ?? []).sorted { a, b in
            let da = a.1["done"]?.truthy ?? false, db = b.1["done"]?.truthy ?? false
            return da != db ? !da : (a.1["createdAt"]?.intValue ?? 0) > (b.1["createdAt"]?.intValue ?? 0)
        }
        Section {
            if list.isEmpty { Text("Noch keine Aufgaben im Team.").foregroundStyle(.secondary) }
            ForEach(list, id: \.0) { rid, v in
                let t = TaskItem(text: v["text"]?.stringValue ?? "", owner: v["owner"]?.stringValue ?? "offen",
                                 due: v["due"]?.stringValue ?? "offen", done: v["done"]?.truthy ?? false)
                TaskRow(task: t, subtitle: v["meetingTitle"]?.stringValue) { done in
                    guard canEdit else { return }
                    teams.change(teamId) { $0.setDone(rid, done, byName: store.settings.ownName) }
                }
            }
            if canEdit { Button { newTask = true } label: { Label("Aufgabe hinzufügen", systemImage: "plus") } }
        }
    }

    @ViewBuilder var protocols: some View {
        let list = (session?.records(kind: "protocol") ?? []).sorted { ($0.1["date"]?.intValue ?? 0) > ($1.1["date"]?.intValue ?? 0) }
        Section {
            if list.isEmpty { Text("Noch keine Protokolle geteilt. Öffnen Sie ein Protokoll und wählen Sie „Ins Team geben“.").foregroundStyle(.secondary) }
            ForEach(list, id: \.0) { rid, v in
                NavigationLink { TeamProtocolView(record: v) } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(v["title"]?.stringValue ?? "Protokoll").font(.headline)
                        Text("\(ProtocolText.dateText(Int64(v["date"]?.intValue ?? 0))) · geteilt von \(v["sharedBy"]?.stringValue ?? "?")")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }

    @ViewBuilder var members: some View {
        Section("Mitglieder") {
            ForEach(session?.state.members.filter { !$0.revoked } ?? [], id: \.id) { mb in
                HStack {
                    Text(session?.memberName(mb.id).isEmpty == false ? session!.memberName(mb.id) : "Mitglied \(mb.id.prefix(4))")
                    if mb.id == session?.membership.memberId { Text("(ich)").foregroundStyle(.secondary) }
                    Spacer()
                    Text(["admin": "Verwalten", "edit": "Bearbeiten", "read": "Nur lesen"][mb.role] ?? mb.role).font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        Section {
            if canEdit {
                Menu {
                    Button("Darf bearbeiten") { invite("edit") }
                    Button("Nur lesen") { invite("read") }
                    if session?.state.role == "admin" { Button("Darf verwalten") { invite("admin") } }
                } label: { Label("Jemanden einladen", systemImage: "person.badge.plus") }
            }
            Button("Team auf diesem iPhone verlassen", role: .destructive) { confirmLeave = true }
        } footer: {
            Text("Einladungen gelten 72 Stunden und nur einmal. Der Schlüssel steckt im Link und erreicht den Server nie.")
        }
    }

    func invite(_ role: String) {
        Task {
            do { inviteLink = try await teams.invite(teamId, role: role) } catch { inviteError = error.localizedDescription }
        }
    }
}

struct InviteShare: Identifiable { let link: String; var id: String { link } }

struct InviteSheet: View {
    let link: String
    @Environment(\.dismiss) private var dismiss
    @State private var forBrowser = false
    /// Gleiche Einladung als Link für die Web-Ansicht (Schlüssel nur hinter "#", der Server sieht ihn nie)
    private var webLink: String? {
        guard let inv = try? TeamInvite.parse(link), let base = inv.urls.first else { return nil }
        return inv.webLink(base)
    }
    var body: some View {
        let shown = forBrowser ? (webLink ?? link) : link
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    if webLink != nil {
                        Picker("Einladung für", selection: $forBrowser) {
                            Text("Für die App").tag(false)
                            Text("Für den Browser").tag(true)
                        }.pickerStyle(.segmented)
                    }
                    if let img = QR.image(shown) {
                        Image(uiImage: img).interpolation(.none).resizable().scaledToFit().frame(maxWidth: 260)
                            .accessibilityLabel("QR-Code der Einladung")
                    }
                    Text(forBrowser
                         ? "Im Browser eines Rechners im Netz der Einrichtung öffnen. Der Link gilt einmal und 72 Stunden. Er enthält den Teamschlüssel: nur sicher weitergeben, nicht per offener E-Mail. Beim ersten Öffnen warnt der Browser einmal vor dem eigenen Zertifikat des Hausservers."
                         : "Mit der Kamera der Protokoll-KI-App scannen oder den Link sicher weitergeben (nicht per offener E-Mail). Gilt einmal und 72 Stunden.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary).padding(.horizontal)
                    ShareLink(item: shown) { Label("Link teilen", systemImage: "square.and.arrow.up") }.buttonStyle(.borderedProminent)
                }
                .padding()
            }
            .navigationTitle("Einladung")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } } }
        }
    }
}

enum QR {
    static func image(_ text: String) -> UIImage? {
        guard let f = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        f.setValue(Data(text.utf8), forKey: "inputMessage")
        f.setValue("M", forKey: "inputCorrectionLevel")
        guard let out = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
              let cg = CIContext().createCGImage(out, from: out.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

struct TeamProtocolView: View {
    let record: [String: JValue]
    var body: some View {
        List {
            Section {
                Text(record["title"]?.stringValue ?? "").font(.title3.bold())
                Text(ProtocolText.dateText(Int64(record["date"]?.intValue ?? 0))).foregroundStyle(.secondary)
                let p = (record["participants"]?.arrayValue ?? []).compactMap { $0.stringValue }
                if !p.isEmpty { Text("Anwesend: " + p.joined(separator: ", ")).font(.callout) }
            }
            if let o = record["overview"]?.stringValue, !o.isEmpty { Section("Überblick") { Text(o) } }
            ForEach(Array((record["topics"]?.arrayValue ?? []).enumerated()), id: \.offset) { i, t in
                Section("\(i + 1). \(t["title"]?.stringValue ?? "")") {
                    ForEach(Array((t["points"]?.arrayValue ?? []).enumerated()), id: \.offset) { _, x in Text("• " + (x.stringValue ?? "")) }
                }
            }
            list("Beschlüsse", "decisions")
            list("Offene Punkte", "openPoints")
        }
        .navigationTitle("Protokoll")
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder func list(_ title: String, _ key: String) -> some View {
        let items = (record[key]?.arrayValue ?? []).compactMap { $0.stringValue }
        if !items.isEmpty { Section(title) { ForEach(Array(items.enumerated()), id: \.offset) { _, x in Text("• " + x) } } }
    }
}

struct TeamInboxSection: View {
    let teamId: String
    @EnvironmentObject var teams: TeamStore
    @EnvironmentObject var store: MeetingStore
    @State private var text = ""
    @State private var to = ""

    var body: some View {
        let _ = teams.revision
        let s = teams.session(teamId)
        let me = s?.membership.memberId ?? ""
        Section {
            let msgs = teams.messages(teamId)
            if msgs.isEmpty { Text("Noch keine Nachrichten. Alles ist Ende-zu-Ende verschlüsselt.").foregroundStyle(.secondary) }
            ForEach(msgs, id: \.0) { _, v in
                let mine = v["from"]?.stringValue == me
                let rec = (v["to"]?.arrayValue ?? []).compactMap { $0.stringValue }
                VStack(alignment: mine ? .trailing : .leading, spacing: 4) {
                    Text(v["text"]?.stringValue ?? "")
                        .padding(10)
                        .background(RoundedRectangle(cornerRadius: 12).fill(mine ? Theme.accent.opacity(0.15) : Color(.secondarySystemBackground)))
                    HStack(spacing: 6) {
                        Text(mine ? "Ich" : (s?.memberName(v["from"]?.stringValue ?? "") ?? ""))
                        Text(rec.isEmpty ? "an alle" : "an " + rec.map { s?.memberName($0) ?? "" }.joined(separator: ", "))
                        Text(Date(timeIntervalSince1970: Double(v["sentAt"]?.intValue ?? 0) / 1000), format: .dateTime.day().month().hour().minute())
                    }
                    .font(.caption2).foregroundStyle(.secondary)
                    if let ref = v["ref"], let rid = ref["id"]?.stringValue, let r = s?.state.records[rid] {
                        Text((ref["kind"]?.stringValue == "protocol" ? "Protokoll: " : "Aufgabe: ") + (r["title"]?.stringValue ?? r["text"]?.stringValue ?? ""))
                            .font(.caption).foregroundStyle(Theme.accent)
                    }
                }
                .frame(maxWidth: .infinity, alignment: mine ? .trailing : .leading)
                .listRowSeparator(.hidden)
            }
        }
        .onAppear { teams.markSeen(teamId) }
        if (s?.state.role ?? "read") != "read" {
            Section("Neue Nachricht") {
                Picker("An", selection: $to) {
                    Text("Alle").tag("")
                    ForEach(s?.state.members.filter { !$0.revoked && $0.id != me } ?? [], id: \.id) { mb in
                        Text(s?.memberName(mb.id).isEmpty == false ? s!.memberName(mb.id) : "Mitglied \(mb.id.prefix(4))").tag(mb.id)
                    }
                }
                TextField("Kurze Nachricht", text: $text, axis: .vertical).lineLimit(1...5)
                    .onChange(of: text) { _, v in if v.count > 2000 { text = String(v.prefix(2000)) } }
                Button {
                    let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !t.isEmpty else { return }
                    teams.send(teamId, text: t, to: to.isEmpty ? [] : [to])
                    text = ""
                } label: { Label("Senden", systemImage: "paperplane.fill") }
                .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
    }
}

struct JoinTeamSheet: View {
    @State var initial: String
    let joined: (String) -> Void
    @EnvironmentObject var teams: TeamStore
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var nav: AppNavigation
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var busy = false
    @State private var error: String?
    @State private var scanning = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Einladungslink", text: $initial, axis: .vertical).lineLimit(2...4)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    if DataScannerViewController.isSupported {
                        Button { scanning = true } label: { Label("QR-Code scannen", systemImage: "qrcode.viewfinder") }
                    }
                    if UIPasteboard.general.hasStrings {
                        Button { initial = UIPasteboard.general.string ?? "" } label: { Label("Einfügen", systemImage: "doc.on.clipboard") }
                    }
                }
                Section {
                    TextField("Ihr Name im Team", text: $name).textContentType(.name)
                } footer: { Text("Das Team sieht diesen Namen bei Aufgaben und Nachrichten.") }
                if let error { Section { Text(error).foregroundStyle(.red) } }
            }
            .navigationTitle("Einladung annehmen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { nav.pendingInvite = nil; dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else {
                        Button("Beitreten") { join() }
                            .disabled(initial.isEmpty || name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
            }
            .sheet(isPresented: $scanning) {
                QRScanner { code in initial = code; scanning = false }.ignoresSafeArea()
            }
            .onAppear { if name.isEmpty { name = store.settings.ownName } }
        }
    }

    func join() {
        busy = true
        error = nil
        Task {
            do {
                let tid = try await teams.join(initial.trimmingCharacters(in: .whitespacesAndNewlines), name: name.trimmingCharacters(in: .whitespaces))
                nav.pendingInvite = nil
                dismiss()
                joined(tid)
            } catch {
                self.error = error.localizedDescription
            }
            busy = false
        }
    }
}

struct QRScanner: UIViewControllerRepresentable {
    let found: (String) -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let vc = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], qualityLevel: .balanced,
                                           isHighlightingEnabled: true)
        vc.delegate = context.coordinator
        try? vc.startScanning()
        return vc
    }

    func updateUIViewController(_ vc: DataScannerViewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(found) }

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let found: (String) -> Void
        var done = false
        init(_ f: @escaping (String) -> Void) { found = f }
        func dataScanner(_ s: DataScannerViewController, didAdd items: [RecognizedItem], allItems: [RecognizedItem]) {
            for i in items {
                if case .barcode(let b) = i, let v = b.payloadStringValue, !done, v.contains("t=") || v.hasPrefix("protokollki://") {
                    done = true
                    s.stopScanning()
                    found(v)
                }
            }
        }
    }
}

struct SendToTeamSheet: View {
    let meeting: Meeting
    @EnvironmentObject var teams: TeamStore
    @EnvironmentObject var store: MeetingStore
    @Environment(\.dismiss) private var dismiss
    @State private var teamId = ""
    @State private var note = ""

    var body: some View {
        NavigationStack {
            Form {
                Picker("Team", selection: $teamId) {
                    ForEach(teams.teams, id: \.membership.teamId) { e in
                        Text(teams.session(e.membership.teamId)?.teamName ?? e.membership.name).tag(e.membership.teamId)
                    }
                }
                Section {
                    Text("Geteilt werden Überblick, Themen, Beschlüsse, offene Punkte und \(meeting.tasks.filter { !$0.done }.count) offene Aufgaben. Kein Transkript, keine Aufnahme.")
                        .font(.callout).foregroundStyle(.secondary)
                }
                if store.settings.teamInbox && teams.inboxActive(teamId, enabled: true) {
                    Section("Nachricht dazu (optional)") { TextField("z. B. Bitte bis Freitag ansehen", text: $note) }
                }
            }
            .navigationTitle("Ins Team geben")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Teilen") {
                        teams.shareProtocol(meeting, to: teamId, sharedBy: store.settings.ownName)
                        let n = note.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !n.isEmpty, let rid = teams.session(teamId)?.records(kind: "protocol").first(where: { $0.1["title"]?.stringValue == meeting.title })?.0 {
                            teams.send(teamId, text: n, to: [], ref: (kind: "protocol", id: rid))
                        }
                        dismiss()
                    }
                    .disabled(teamId.isEmpty)
                }
            }
            .onAppear { if teamId.isEmpty { teamId = teams.teams.first?.membership.teamId ?? "" } }
        }
        .presentationDetents([.medium, .large])
    }
}
