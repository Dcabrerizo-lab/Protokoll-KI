import ProtokollCore
import SwiftUI
import UniformTypeIdentifiers

/// Startseite: alle Besprechungen und Sprachnotizen, Aufnahme, Sprachnotiz und Import
struct MeetingsView: View {
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var processor: Processor
    @EnvironmentObject var nav: AppNavigation
    @State private var query = ""
    @State private var recording: RecordView.Kind?
    @State private var importing = false
    @State private var importError: String?
    @State private var path: [String] = []

    var filtered: [Meeting] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        guard !q.isEmpty else { return store.meetings }
        return store.meetings.filter { m in
            m.title.lowercased().contains(q) || m.summary.overview.lowercased().contains(q)
                || m.tasks.contains { $0.text.lowercased().contains(q) } || (store.folder(m.folderId)?.name.lowercased().contains(q) ?? false)
        }
    }

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if store.meetings.isEmpty {
                    EmptyStart()
                } else {
                    List {
                        ForEach(filtered) { m in
                            NavigationLink(value: m.id) { MeetingRow(meeting: m) }
                        }
                        .onDelete { idx in idx.map { filtered[$0].id }.forEach(store.delete) }
                    }
                    .listStyle(.plain)
                    .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Protokolle durchsuchen")  // immer sichtbar (vorher erst beim Herunterziehen)
                }
            }
            .navigationTitle("Protokolle")
            .navigationDestination(for: String.self) { MeetingDetailView(id: $0) }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { importing = true } label: { Label("Audiodatei importieren", systemImage: "square.and.arrow.down") }
                }
            }
            .safeAreaInset(edge: .bottom) {
                HStack(spacing: 12) {
                    Button { recording = .note } label: {
                        Label("Sprachnotiz", systemImage: "mic.badge.plus").frame(maxWidth: .infinity).padding(.vertical, 14)
                    }
                    .buttonStyle(.bordered)
                    .accessibilityHint("Kurzes Diktat, wird zu einem Vermerk mit Aufgaben")
                    Button { recording = .meeting } label: {
                        Label("Aufnahme", systemImage: "record.circle").frame(maxWidth: .infinity).padding(.vertical, 14)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(Theme.record)
                }
                .font(.headline)
                .padding(.horizontal)
                .padding(.vertical, 10)
                .background(.bar)
            }
            .fullScreenCover(item: $recording) { kind in
                RecordView(kind: kind) { id in
                    recording = nil
                    if let id { path = [id] }
                }
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.audio, .mpeg4Audio, .wav, .mp3], allowsMultipleSelection: false) { r in
                if case .success(let urls) = r, let u = urls.first { importAudio(u) }
            }
            .alert("Import fehlgeschlagen", isPresented: Binding(get: { importError != nil }, set: { if !$0 { importError = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(importError ?? "") }
            .onChange(of: nav.startNote) { _, v in if v { recording = .note; nav.startNote = false } }
            .onChange(of: nav.openMeeting) { _, v in if let v { path = [v]; nav.openMeeting = nil } }
            .onAppear { if let v = nav.openMeeting { path = [v]; nav.openMeeting = nil } }
        }
    }

    func importAudio(_ url: URL) {
        let ok = url.startAccessingSecurityScopedResource()
        defer { if ok { url.stopAccessingSecurityScopedResource() } }
        do {
            let samples = try AudioIO.readMono16k(url)
            guard samples.count > 16000 else { throw NSError(domain: "pk", code: 3, userInfo: [NSLocalizedDescriptionKey: "Die Datei ist zu kurz."]) }
            var m = store.create(title: url.deletingPathExtension().lastPathComponent)
            try AudioIO.writeWav(samples, to: store.audioURL(m))
            m.status = .RECORDED
            m.durationSec = Double(samples.count) / 16000
            store.save(m)
            processor.enqueue(m.id)
            path = [m.id]
        } catch {
            importError = error.localizedDescription
        }
    }
}

struct EmptyStart: View {
    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "waveform.circle").font(.system(size: 64)).foregroundStyle(Theme.accent)
            Text("Noch keine Protokolle").font(.title2.bold())
            Text("Tippen Sie auf „Aufnahme“ für eine Besprechung oder auf „Sprachnotiz“ für ein kurzes Diktat. Alles wird auf diesem iPhone ausgewertet. Nichts wird ohne Ihr Zutun weitergegeben.")
                .multilineTextAlignment(.center).foregroundStyle(.secondary).padding(.horizontal, 32)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct MeetingRow: View {
    @EnvironmentObject var store: MeetingStore
    let meeting: Meeting

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: meeting.isNote ? "mic.fill" : "person.2.fill")
                .foregroundStyle(meeting.isNote ? .orange : Theme.accent)
                .frame(width: 28, height: 28)
            VStack(alignment: .leading, spacing: 4) {
                Text(meeting.title.isEmpty ? "Ohne Titel" : meeting.title).font(.headline).lineLimit(2)
                HStack(spacing: 6) {
                    Text(Date(timeIntervalSince1970: Double(meeting.createdAt) / 1000), format: .dateTime.day().month().year().hour().minute())
                    if meeting.durationSec > 0 { Text("· " + ProtocolText.clock(meeting.durationSec)) }
                    if let f = store.folder(meeting.folderId) { Text("· " + f.name).lineLimit(1) }
                }
                .font(.caption).foregroundStyle(.secondary)
                StatusLine(meeting: meeting)
            }
        }
        .padding(.vertical, 4)
    }
}

struct StatusLine: View {
    let meeting: Meeting
    var body: some View {
        switch meeting.status {
        case .TRANSCRIBING, .SUMMARIZING:
            ProgressView(value: meeting.progress) { Text(meeting.progressText).font(.caption) }
        case .QUEUED: Text("Wartet auf Auswertung").font(.caption).foregroundStyle(.secondary)
        case .FAILED: Text(meeting.error ?? "Fehlgeschlagen").font(.caption).foregroundStyle(.red).lineLimit(2)
        case .RECORDED: Text("Aufgenommen, noch nicht ausgewertet").font(.caption).foregroundStyle(.secondary)
        case .RECORDING: Text("Aufnahme läuft").font(.caption).foregroundStyle(.red)
        case .DONE:
            let open = meeting.tasks.filter { !$0.done }.count
            if open > 0 { Text("\(open) offene Aufgabe\(open == 1 ? "" : "n")").font(.caption).foregroundStyle(.secondary) }
        }
    }
}
