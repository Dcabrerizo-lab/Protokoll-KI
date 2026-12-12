import AVFoundation
import ProtokollCore
import SwiftUI

/// Ein Protokoll: Ergebnis, Aufgaben, Transkript, Teilen, Ordner, Team
struct MeetingDetailView: View {
    let id: String
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var processor: Processor
    @EnvironmentObject var teams: TeamStore
    @Environment(\.dismiss) private var dismiss
    @State private var section = DemoMode.active ? DemoMode.section : 0
    @State private var share: ShareItem?
    @State private var shareError: String?
    @State private var pickFolder = false
    @State private var renameSpeakers = false
    @State private var captureConsent = false
    @State private var sendToTeam = false
    @State private var confirmDelete = false
    @State private var confirmDeleteAudio = false
    @State private var editTitle = false
    @State private var titleDraft = ""
    @StateObject private var player = AudioPlayer()

    var body: some View {
        if let m = store.meeting(id) {
            content(m)
        } else {
            ContentUnavailableView("Nicht mehr vorhanden", systemImage: "trash")
        }
    }

    func content(_ m: Meeting) -> some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 6) {
                    Text(m.title.isEmpty ? "Ohne Titel" : m.title).font(.title2.bold())
                        .onTapGesture { titleDraft = m.title; editTitle = true }
                    HStack(spacing: 6) {
                        Text(ProtocolText.dateText(m.createdAt))
                        if m.durationSec > 0 { Text("· " + ProtocolText.clock(m.durationSec)) }
                    }
                    .font(.subheadline).foregroundStyle(.secondary)
                    Button { pickFolder = true } label: {
                        Label(store.folder(m.folderId)?.name ?? "Keinem Ordner zugeordnet", systemImage: "folder")
                            .font(.subheadline)
                    }
                    .buttonStyle(.borderless)
                }
                statusBlock(m)
            }
            if m.status == .DONE || !m.segments.isEmpty {
                Picker("Ansicht", selection: $section) {
                    Text(m.isNote ? "Vermerk" : "Protokoll").tag(0)
                    Text("Aufgaben (\(m.tasks.filter { !$0.done }.count))").tag(1)
                    Text("Transkript").tag(2)
                }
                .pickerStyle(.segmented)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets())
                switch section {
                case 0: SummarySection(meeting: m)
                case 1: TasksSection(meeting: m)
                default: TranscriptSection(meeting: m, player: player, audio: store.audioURL(m))
                }
            }
        }
        .listStyle(.insetGrouped)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { menu(m) }
        }
        .sheet(item: $share, onDismiss: { Exporter.cleanup() }) { ShareSheet(items: $0.items) }
        .sheet(isPresented: $pickFolder) { FolderPicker(meetingId: m.id) }
        .sheet(isPresented: $renameSpeakers) { SpeakerNamesSheet(meetingId: m.id) }
        .sheet(isPresented: $captureConsent) { ConsentSheet(meetingId: m.id) }
        .sheet(isPresented: $sendToTeam) { SendToTeamSheet(meeting: m) }
        .alert("Teilen fehlgeschlagen", isPresented: Binding(get: { shareError != nil }, set: { if !$0 { shareError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(shareError ?? "") }
        .alert("Kurzfassung für Gäste", isPresented: Binding(get: { processor.guestError != nil }, set: { if !$0 { processor.guestError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(processor.guestError ?? "") }
        .alert("Titel ändern", isPresented: $editTitle) {
            TextField("Titel", text: $titleDraft)
            Button("Speichern") { store.update(m.id) { $0.title = titleDraft } }
            Button("Abbrechen", role: .cancel) {}
        }
        .confirmationDialog("Protokoll und Aufnahme löschen?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) { player.stop(); store.delete(m.id); dismiss() }
        }
        .confirmationDialog("Nur die Aufnahme löschen? Protokoll, Aufgaben und Transkript bleiben. Neu auswerten oder anhören geht danach nicht mehr.",
                            isPresented: $confirmDeleteAudio, titleVisibility: .visible) {
            Button("Aufnahme löschen", role: .destructive) { player.stop(); store.deleteAudio(m.id) }
        }
        .onDisappear { player.stop() }
    }

    @ViewBuilder
    func statusBlock(_ m: Meeting) -> some View {
        switch m.status {
        case .TRANSCRIBING, .SUMMARIZING, .QUEUED:
            VStack(alignment: .leading, spacing: 8) {
                ProgressView(value: m.progress) { Text(m.progressText.isEmpty ? "Wartet …" : m.progressText) }
                Text("Die Auswertung läuft auf diesem iPhone. Sie können die App weiter benutzen.").font(.caption).foregroundStyle(.secondary)
                Button("Abbrechen", role: .destructive) { processor.cancel(m.id) }.buttonStyle(.borderless)
            }
        case .RECORDED:
            Button { processor.enqueue(m.id) } label: { Label("Jetzt auswerten", systemImage: "sparkles") }
        case .FAILED:
            VStack(alignment: .leading, spacing: 8) {
                Text(m.error ?? "Auswertung fehlgeschlagen").foregroundStyle(.red)
                Button { processor.enqueue(m.id) } label: { Label("Erneut versuchen", systemImage: "arrow.clockwise") }
                    .disabled(m.audioDeleted && m.segments.isEmpty)
            }
        default: EmptyView()
        }
    }

    func menu(_ m: Meeting) -> some View {
        Menu {
            Section("Teilen") {
                Button { export(m, pdf: true) } label: { Label("Als PDF", systemImage: "doc.richtext") }
                Button { export(m, pdf: false) } label: { Label("Als Text (Markdown)", systemImage: "doc.plaintext") }
                Button { share = ShareItem(items: [ProtocolText.markdown(m, opts(m))]) } label: { Label("Text kopieren/senden", systemImage: "text.bubble") }
                if !teams.teams.isEmpty && m.status == .DONE {
                    Button { sendToTeam = true } label: { Label("Ins Team geben", systemImage: "person.3") }
                }
            }
            Section {
                Button { renameSpeakers = true } label: { Label("Sprecher benennen", systemImage: "person.text.rectangle") }
                    .disabled(m.speakers.isEmpty)
                Button { pickFolder = true } label: { Label("Ordner ändern", systemImage: "folder") }
                if !m.isNote {
                    Button { captureConsent = true } label: {
                        Label(m.consent == nil ? "Einwilligung erfassen" : "Einwilligung ändern", systemImage: "checkmark.shield")
                    }
                }
                Menu {
                    Picker("Art", selection: Binding(get: { m.mode }, set: { v in store.update(m.id) { $0.mode = v } })) {
                        Text("Ergebnisprotokoll").tag("ERGEBNIS")
                        Text("Wortprotokoll").tag("WORT")
                    }
                } label: { Label("Protokollart", systemImage: "text.alignleft") }
                Button { processor.enqueue(m.id, summaryOnly: true) } label: { Label("Protokoll neu schreiben", systemImage: "sparkles") }
                    .disabled(m.segments.isEmpty || processor.busyId == m.id)
                if m.mode == "ERGEBNIS" && !m.summary.isEmpty {
                    Menu {
                        ForEach(GuestSummary.all, id: \.self) { l in
                            let compact = store.settings.modelSet == GuestSummary.COMPACT_SET
                            Button(GuestSummary.languageName(l) + (GuestSummary.accurate(l, compact: compact) ? "" : " (ungenauer)")) {
                                processor.guestSummary(m.id, l)
                            }
                        }
                    } label: { Label("Kurzfassung für Gäste …", systemImage: "globe") }
                    .disabled(processor.busyId != nil)
                }
            }
            Section {
                if !m.audioDeleted {
                    Button(role: .destructive) { confirmDeleteAudio = true } label: { Label("Aufnahme löschen (Text behalten)", systemImage: "waveform.slash") }
                }
                Button(role: .destructive) { confirmDelete = true } label: { Label("Löschen", systemImage: "trash") }
            }
        } label: { Image(systemName: "ellipsis.circle") }
        .accessibilityLabel("Weitere Aktionen")
    }

    func opts(_ m: Meeting) -> ProtocolText.Options {
        ProtocolText.Options(transcript: false, signatures: true, folderName: store.folder(m.folderId)?.name ?? "")
    }

    func export(_ m: Meeting, pdf: Bool) {
        do {
            let u = pdf ? try Exporter.pdf(m, opts(m)) : try Exporter.markdown(m, opts(m))
            share = ShareItem(items: [u])
        } catch {
            shareError = error.localizedDescription
        }
    }
}

// MARK: Abschnitte

struct SummarySection: View {
    let meeting: Meeting
    @EnvironmentObject var processor: Processor
    var body: some View {
        let s = meeting.summary
        if meeting.status != .DONE && s.isEmpty {
            Section { Text("Das Protokoll erscheint, sobald die Auswertung fertig ist.").foregroundStyle(.secondary) }
        }
        if !s.overview.isEmpty {
            Section(meeting.isNote ? "Inhalt" : "Überblick") { Text(s.overview).textSelection(.enabled) }
        }
        ForEach(Array(s.topics.enumerated()), id: \.offset) { i, t in
            Section("\(i + 1). \(t.title)") {
                ForEach(Array(t.points.enumerated()), id: \.offset) { _, p in Text("• " + p).textSelection(.enabled) }
            }
        }
        if !s.decisions.isEmpty {
            Section("Beschlüsse") { ForEach(Array(s.decisions.enumerated()), id: \.offset) { _, d in Text("• " + d) } }
        }
        if !s.openPoints.isEmpty {
            Section("Offene Punkte") { ForEach(Array(s.openPoints.enumerated()), id: \.offset) { _, d in Text("• " + d) } }
        }
        let done = meeting.followUps.filter { $0.done }
        if !done.isEmpty {
            Section("Erledigt aus früheren Besprechungen") { ForEach(Array(done.enumerated()), id: \.offset) { _, f in Text("✓ " + f.text) } }
        }
        if let c = meeting.consent {
            Section { Label(c.note(), systemImage: "checkmark.shield").font(.footnote) }
        }
        let guests = meeting.versions.filter { $0.kind == GuestSummary.KIND }.sorted { $0.lang < $1.lang }
        ForEach(guests) { v in
            Section(GuestSummary.heading(v.lang)) {
                Text(v.text.components(separatedBy: "\n").filter { !($0.hasPrefix("# ")) }
                        .map { $0.hasPrefix("#") ? String($0.drop(while: { $0 == "#" })).trimmingCharacters(in: .whitespaces).uppercased() : $0 }
                        .joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines))
                    .textSelection(.enabled)
                ShareLink(item: v.text) { Label("Teilen", systemImage: "square.and.arrow.up") }
            }
        }
        if processor.guestBusy == meeting.id {
            Section { HStack { ProgressView(); Text("Kurzfassung für Gäste wird erstellt …") } }
        }
    }
}

struct TasksSection: View {
    let meeting: Meeting
    @EnvironmentObject var store: MeetingStore
    @State private var editing: TaskItem?

    var body: some View {
        Section {
            if meeting.tasks.isEmpty { Text("Keine Aufgaben erkannt.").foregroundStyle(.secondary) }
            ForEach(meeting.tasks) { t in
                TaskRow(task: t) { store.setTaskDone(meeting.id, t.id, $0) }
                    .contentShape(Rectangle())
                    .onTapGesture { editing = t }
            }
            .onDelete { idx in store.update(meeting.id) { m in m.tasks.remove(atOffsets: idx) } }
            Button { editing = TaskItem(text: "") } label: { Label("Aufgabe hinzufügen", systemImage: "plus") }
        }
        .sheet(item: $editing) { t in
            TaskEditor(task: t) { new in
                store.update(meeting.id) { m in
                    var n = new; n.edited = true
                    if let i = m.tasks.firstIndex(where: { $0.id == n.id }) { m.tasks[i] = n } else if !n.text.isEmpty { m.tasks.append(n) }
                }
            }
        }
    }
}

struct TaskRow: View {
    let task: TaskItem
    var subtitle: String? = nil
    let toggle: (Bool) -> Void
    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Button { toggle(!task.done) } label: {
                Image(systemName: task.done ? "checkmark.circle.fill" : "circle").font(.title3)
                    .foregroundStyle(task.done ? .green : .secondary)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(task.done ? "Erledigt, antippen für offen" : "Offen, antippen für erledigt")
            VStack(alignment: .leading, spacing: 3) {
                Text(task.text).strikethrough(task.done).foregroundStyle(task.done ? .secondary : .primary)
                HStack(spacing: 10) {
                    Label(task.owner, systemImage: "person").labelStyle(.titleAndIcon)
                    Label(task.due, systemImage: "calendar")
                }
                .font(.caption).foregroundStyle(.secondary)
                if let subtitle { Text(subtitle).font(.caption2).foregroundStyle(.tertiary).lineLimit(1) }
                if let n = task.doneNote, task.done { Text(n).font(.caption2).foregroundStyle(.green) }
            }
        }
    }
}

struct TaskEditor: View {
    @State var task: TaskItem
    let save: (TaskItem) -> Void
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            Form {
                TextField("Aufgabe", text: $task.text, axis: .vertical)
                TextField("Wer", text: $task.owner)
                TextField("Bis wann (z. B. 15.12.2026)", text: $task.due)
                Toggle("Erledigt", isOn: $task.done)
            }
            .navigationTitle("Aufgabe")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Sichern") { save(task); dismiss() }.disabled(task.text.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

struct TranscriptSection: View {
    let meeting: Meeting
    @ObservedObject var player: AudioPlayer
    let audio: URL
    @EnvironmentObject var store: MeetingStore

    var body: some View {
        if !meeting.audioDeleted && FileManager.default.fileExists(atPath: audio.path) {
            Section {
                HStack {
                    Button { player.toggle(audio) } label: {
                        Image(systemName: player.playing ? "pause.circle.fill" : "play.circle.fill").font(.largeTitle)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel(player.playing ? "Pause" : "Abspielen")
                    Text(ProtocolText.clock(player.time)).monospacedDigit()
                    Spacer()
                    Text(ProtocolText.clock(meeting.durationSec)).monospacedDigit().foregroundStyle(.secondary)
                }
            }
        }
        Section {
            if meeting.segments.isEmpty { Text("Noch kein Transkript.").foregroundStyle(.secondary) }
            ForEach(Array(meeting.segments.enumerated()), id: \.offset) { _, s in
                VStack(alignment: .leading, spacing: 3) {
                    HStack {
                        Text(ProtocolText.speakerName(meeting, s.speakerId)).font(.caption.bold()).foregroundStyle(color(s.speakerId))
                        Text(ProtocolText.clock(s.start)).font(.caption).foregroundStyle(.secondary).monospacedDigit()
                    }
                    Text(s.text).textSelection(.enabled)
                        .fontWeight(player.playing && player.time >= s.start && player.time < s.end ? .semibold : .regular)
                }
                .contentShape(Rectangle())
                .onTapGesture { if !meeting.audioDeleted { player.play(audio, at: s.start) } }
            }
        }
    }

    func color(_ id: Int) -> Color {
        [Theme.accent, .orange, .green, .purple, .pink, .teal, .brown, .indigo][abs(id) % 8]
    }
}

@MainActor
final class AudioPlayer: NSObject, ObservableObject, AVAudioPlayerDelegate {
    @Published private(set) var playing = false
    @Published private(set) var time: Double = 0
    private var p: AVAudioPlayer?
    private var url: URL?
    private var timer: Timer?

    func toggle(_ u: URL) { playing ? pause() : play(u, at: nil) }

    func play(_ u: URL, at: Double?) {
        if url != u || p == nil {
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
            try? AVAudioSession.sharedInstance().setActive(true)
            p = try? AVAudioPlayer(contentsOf: u)
            p?.delegate = self
            url = u
        }
        if let at { p?.currentTime = max(0, at - 0.3) }
        p?.play()
        playing = p?.isPlaying ?? false
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.time = self?.p?.currentTime ?? 0 }
        }
    }

    func pause() { p?.pause(); playing = false; timer?.invalidate() }

    func stop() { p?.stop(); p = nil; url = nil; playing = false; timer?.invalidate() }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor in self.playing = false; self.timer?.invalidate() }
    }
}

/// Einwilligung der Anwesenden abhaken (gleiches Format wie Android/PC, erscheint als Vermerk im Protokoll)
struct ConsentSheet: View {
    let meetingId: String
    @EnvironmentObject var store: MeetingStore
    @Environment(\.dismiss) private var dismiss
    @State private var names: [String] = []
    @State private var agreed: Set<String> = []
    @State private var newName = ""
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(names, id: \.self) { n in
                        Button {
                            if agreed.contains(n) { agreed.remove(n) } else { agreed.insert(n) }
                        } label: {
                            HStack {
                                Image(systemName: agreed.contains(n) ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(agreed.contains(n) ? Theme.accent : .secondary)
                                Text(n).foregroundStyle(.primary)
                            }
                        }
                        .accessibilityValue(agreed.contains(n) ? "zugestimmt" : "nicht zugestimmt")
                    }
                    HStack {
                        TextField("Name hinzufügen", text: $newName).onSubmit(add)
                        Button("Hinzufügen", action: add).disabled(newName.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                } header: { Text("Anwesende, die zugestimmt haben") } footer: {
                    Text("Der Vermerk mit Datum und Namen steht am Ende des Protokolls und in jedem Export.")
                }
                if store.meeting(meetingId)?.consent != nil {
                    Section {
                        Button("Einwilligung entfernen", role: .destructive) {
                            store.update(meetingId) { $0.consent = nil }
                            dismiss()
                        }
                    }
                }
            }
            .navigationTitle("Einwilligung")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Sichern") {
                        let list = names.filter { agreed.contains($0) }
                        store.update(meetingId) { $0.consent = MeetingConsent(at: nowMs(), participants: list, total: names.count) }
                        dismiss()
                    }
                    .disabled(agreed.isEmpty)
                }
            }
            .onAppear(perform: load)
        }
    }

    func add() {
        let n = newName.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty else { return }
        if !names.contains(n) { names.append(n) }
        agreed.insert(n)
        newName = ""
    }

    func load() {
        guard !loaded, let m = store.meeting(meetingId) else { return }
        loaded = true
        var all = m.participants
        for sp in m.speakers where !sp.name.isEmpty && !sp.name.hasPrefix("Person ") { all.append(sp.name) }
        if let c = m.consent { all += c.participants; agreed = Set(c.participants) }
        var seen = Set<String>()
        names = all.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty && seen.insert($0).inserted }
    }
}

struct SpeakerNamesSheet: View {
    let meetingId: String
    @EnvironmentObject var store: MeetingStore
    @Environment(\.dismiss) private var dismiss
    @State private var names: [Int: String] = [:]

    var body: some View {
        NavigationStack {
            Form {
                if let m = store.meeting(meetingId) {
                    ForEach(m.speakers, id: \.id) { sp in
                        Section {
                            TextField("Person \(sp.id + 1)", text: Binding(get: { names[sp.id] ?? "" }, set: { names[sp.id] = $0 }))
                        } footer: {
                            if let s = m.segments.first(where: { $0.speakerId == sp.id }) { Text("„\(String(s.text.prefix(90)))“") }
                        }
                    }
                }
            }
            .navigationTitle("Sprecher benennen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Sichern") {
                        store.update(meetingId) { m in
                            for i in m.speakers.indices {
                                let n = (names[m.speakers[i].id] ?? "").trimmingCharacters(in: .whitespaces)
                                m.speakers[i].name = n.isEmpty ? "Person \(m.speakers[i].id + 1)" : n
                            }
                        }
                        dismiss()
                    }
                }
            }
            .onAppear {
                for sp in store.meeting(meetingId)?.speakers ?? [] where !sp.name.hasPrefix("Person ") { names[sp.id] = sp.name }
            }
        }
    }
}
