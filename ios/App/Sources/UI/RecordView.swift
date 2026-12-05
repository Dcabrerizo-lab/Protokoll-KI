import ProtokollCore
import SwiftUI

/// Aufnahme einer Besprechung oder einer Sprachnotiz. Läuft bei gesperrtem Bildschirm weiter.
struct RecordView: View {
    enum Kind: String, Identifiable { case meeting, note; var id: String { rawValue } }

    let kind: Kind
    let done: (String?) -> Void

    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var processor: Processor
    @StateObject private var rec = Recorder()
    @State private var meetingId: String?
    @State private var title = ""
    @State private var template = "ALLGEMEIN"
    @State private var speakers = 0
    @State private var folderId = ""
    @State private var newFolder = false
    @State private var confirmDiscard = false
    @State private var startError: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Form {
                    Section {
                        TextField(kind == .note ? "Worum geht es? (optional)" : "Titel der Besprechung", text: $title)
                    }
                    if kind == .note {
                        Section {
                            Picker("Ordner", selection: $folderId) {
                                Text("Automatisch vorschlagen").tag("")
                                ForEach(store.folders.filter { !$0.archived }) { f in Text(f.name).tag(f.id) }
                            }
                            Button("Neuer Ordner …") { newFolder = true }
                        } footer: {
                            Text("Ohne Auswahl ordnet die App die Notiz anhand des Diktats zu, z. B. „Notiz für Frau Meier“.")
                        }
                    } else {
                        Section {
                            Picker("Vorlage", selection: $template) {
                                ForEach(Templates.all) { t in Text(t.label).tag(t.name) }
                            }
                            Stepper(speakers == 0 ? "Personen: automatisch" : "Personen: \(speakers)", value: $speakers, in: 0...12)
                        } footer: {
                            Text("Bitte holen Sie das Einverständnis aller Anwesenden zur Aufnahme ein. Die Aufnahme bleibt auf diesem iPhone.")
                        }
                    }
                }
                .frame(maxHeight: 260)

                Spacer()
                Text(ProtocolText.clock(rec.seconds))
                    .font(.system(size: 64, weight: .light, design: .rounded)).monospacedDigit()
                    .accessibilityLabel("Aufnahmedauer \(Int(rec.seconds)) Sekunden")
                LevelBar(level: rec.level).frame(height: 10).padding(.horizontal, 48).padding(.top, 8)
                Text(rec.isPaused ? "Pausiert" : (rec.isRecording ? "Aufnahme läuft" : "Startet …"))
                    .foregroundStyle(rec.isPaused ? .orange : .secondary).padding(.top, 8)
                if let e = rec.error ?? startError { Text(e).foregroundStyle(.red).padding() }
                Spacer()

                HStack(spacing: 40) {
                    Button { rec.isPaused ? rec.resume() : rec.pause() } label: {
                        Image(systemName: rec.isPaused ? "play.fill" : "pause.fill").font(.title)
                            .frame(width: 72, height: 72).background(Circle().fill(Color(.secondarySystemBackground)))
                    }
                    .accessibilityLabel(rec.isPaused ? "Fortsetzen" : "Pause")
                    Button { finish() } label: {
                        Image(systemName: "stop.fill").font(.largeTitle).foregroundStyle(.white)
                            .frame(width: 92, height: 92).background(Circle().fill(Theme.record))
                    }
                    .accessibilityLabel("Beenden und auswerten")
                    .disabled(!rec.isRecording)
                }
                .padding(.bottom, 40)
            }
            .navigationTitle(kind == .note ? "Sprachnotiz" : "Besprechung")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Verwerfen", role: .destructive) { confirmDiscard = true } }
            }
            .confirmationDialog("Aufnahme verwerfen?", isPresented: $confirmDiscard, titleVisibility: .visible) {
                Button("Verwerfen", role: .destructive) { discard() }
                Button("Weiter aufnehmen", role: .cancel) {}
            }
            .sheet(isPresented: $newFolder) {
                NewFolderSheet { f in folderId = f.id }
            }
            .task { await start() }
            .interactiveDismissDisabled()
        }
    }

    func start() async {
        guard meetingId == nil else { return }
        template = store.settings.defaultTemplate
        guard await Recorder.requestPermission() else {
            startError = "Bitte den Zugriff auf das Mikrofon in den iPhone-Einstellungen erlauben."
            return
        }
        let m = store.create(title: "", kind: kind.rawValue)
        meetingId = m.id
        do { try rec.start(to: store.audioURL(m)) } catch { startError = error.localizedDescription }
    }

    func finish() {
        let secs = rec.seconds
        rec.stop()
        guard let id = meetingId else { done(nil); return }
        let fallback = kind == .note ? "Sprachnotiz" : Templates.of(template).documentTitle
        let df = Date().formatted(.dateTime.day().month().year())
        store.update(id) { m in
            m.title = title.trimmingCharacters(in: .whitespaces).isEmpty ? "\(fallback) \(df)" : title
            m.status = .RECORDED
            m.durationSec = secs
            if kind == .note { m.folderId = folderId } else { m.template = template; m.expectedSpeakers = speakers }
        }
        processor.enqueue(id)
        done(id)
    }

    func discard() {
        rec.stop()
        if let id = meetingId { store.delete(id) }
        done(nil)
    }
}

struct LevelBar: View {
    let level: Float
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(Color(.tertiarySystemFill))
                Capsule().fill(level > 0.9 ? Color.orange : Theme.accent).frame(width: g.size.width * CGFloat(max(0.02, level)))
                    .animation(.linear(duration: 0.1), value: level)
            }
        }
        .accessibilityHidden(true)
    }
}
