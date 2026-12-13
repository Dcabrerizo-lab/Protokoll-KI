import ProtokollCore
import SwiftUI

struct SettingsView: View {
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var downloader: ModelDownloader
    @State private var vocabText = ""
    @State private var confirmDeleteAll = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Über mich") {
                    TextField("Mein Name (für Aufgaben und Team)", text: $store.settings.ownName)
                        .textContentType(.name)
                }
                Section {
                    Picker("Branche", selection: Binding(get: { store.settings.branche }, set: { v in
                        let old = store.settings.branche
                        store.settings.branche = v
                        store.settings.subareas = []
                        store.settings.defaultTemplate = Branchen.nextTemplate(store.settings.defaultTemplate, old: old, new: v)
                    })) {
                        ForEach(Branchen.all) { Text($0.label).tag($0.name) }
                    }
                    let subs = Branchen.subareasOf(store.settings.branche)
                    if !subs.isEmpty {
                        NavigationLink("Bereiche (\(store.settings.subareas.count))") { SubareaPicker() }
                    }
                    Picker("Standardvorlage", selection: $store.settings.defaultTemplate) {
                        ForEach(Templates.all) { Text($0.label).tag($0.name) }
                    }
                } header: { Text("Fachgebiet") } footer: {
                    Text("Die Branche bestimmt die Fachbegriffe, die die Spracherkennung richtig schreibt.")
                }
                Section {
                    NavigationLink("Eigene Begriffe und Namen (\(store.settings.vocabulary.count))") { VocabularyEditor() }
                } footer: { Text("Namen von Kolleginnen und Kollegen, Klientinnen und Klienten, Orten sowie Abkürzungen werden dann richtig geschrieben.") }

                ModelSection()

                Section {
                    Toggle("Aufgaben erkennen", isOn: $store.settings.detectTasks)
                    Toggle("Aufgaben über Besprechungen verfolgen", isOn: $store.settings.trackTasks)
                        .disabled(!store.settings.detectTasks)
                    Toggle("Aufnahme nach der Auswertung behalten", isOn: $store.settings.keepAudio)
                } header: { Text("Auswertung") } footer: {
                    Text("Ohne „Aufgaben erkennen“ ist das Protokoll etwas schneller fertig, enthält dann aber keine Aufgabenliste. Ohne gespeicherte Aufnahme bleibt nur der Text auf dem iPhone.")
                }
                Section {
                    Toggle("Team-Postfach", isOn: Binding(get: { store.settings.teamInbox }, set: { v in
                        store.settings.teamInbox = v
                        if v { TeamStore.requestNotifications() }
                    }))
                } header: { Text("Team") } footer: {
                    Text("Kurze Nachrichten, Protokolle und Aufgaben an Kolleginnen und Kollegen über den Hausserver der Einrichtung, Ende-zu-Ende verschlüsselt. Standardmäßig aus. Die Verwaltung des Hausservers kann das Postfach für alle abschalten.")
                }
                Section {
                    Toggle("App-Sperre (Face ID oder Code)", isOn: $store.settings.appLock)
                    Picker("Aufnahmen löschen nach", selection: $store.settings.audioRetentionDays) {
                        Text("Nie").tag(0); Text("7 Tagen").tag(7); Text("30 Tagen").tag(30); Text("90 Tagen").tag(90)
                    }
                } header: { Text("Schutz") } footer: {
                    Text("Mit App-Sperre fragt die App beim Öffnen nach Face ID oder Code und zeigt im App-Wechsler keine Inhalte. Bei einer Löschfrist werden Aufnahmen fertiger Protokolle danach entfernt; Protokoll, Aufgaben und Transkript bleiben.")
                }
                // S2 (Laienprüfung 13.12.): eigener Weg für den Handywechsel (Daten sind nicht im iPhone-Backup)
                Section {
                    NavigationLink { BackupView() } label: {
                        Label("Sichern & Handywechsel", systemImage: "externaldrive.badge.plus")
                    }
                } footer: {
                    Text("Vor einem neuen iPhone hier alles sichern – die App zieht aus Datenschutzgründen nicht automatisch mit um.")
                }
                Section("Datenschutz") {
                    Label("Alle Aufnahmen und Protokolle bleiben auf diesem iPhone.", systemImage: "lock.iphone")
                    Label("Die KI läuft auf dem Gerät, ohne Internet.", systemImage: "cpu")
                    Label("Kein Konto, keine Werbung, keine Analyse.", systemImage: "hand.raised")
                    Button("Alle Protokolle löschen", role: .destructive) { confirmDeleteAll = true }
                }
                Section("Über die App") {
                    LabeledContent("Version", value: "\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "–") (\(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "–"))")
                    ForEach(LegalDoc.allCases) { doc in
                        NavigationLink(doc.title) { LegalView(doc: doc) }
                    }
                }
            }
            .navigationTitle("Einstellungen")
            .confirmationDialog("Alle Protokolle, Sprachnotizen und Aufnahmen löschen?", isPresented: $confirmDeleteAll, titleVisibility: .visible) {
                Button("Alles löschen", role: .destructive) { store.meetings.map { $0.id }.forEach(store.delete) }
            }
        }
    }
}

struct ModelSection: View {
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var downloader: ModelDownloader

    var body: some View {
        let current = ModelCatalog.set(store.settings.modelSet)
        Section {
            Picker("KI-Paket", selection: $store.settings.modelSet) {
                Text("Automatisch (\(ModelCatalog.recommended.label))").tag("auto")
                ForEach(ModelCatalog.sets) { Text($0.label).tag($0.id) }
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(current.description)
                Text("Passt für: \(current.fitsFor)").font(.caption).foregroundStyle(.secondary)
            }
            if ModelCatalog.ready(current) {
                Label("Eingerichtet", systemImage: "checkmark.seal.fill").foregroundStyle(.green)
            } else if downloader.running {
                ProgressView(value: downloader.fraction) { Text(downloader.text).font(.caption) }
            } else {
                Button {
                    Task { await downloader.download(current) }
                } label: {
                    let mb = ModelCatalog.files(current).filter { !ModelCatalog.installed($0) }.reduce(Int64(0)) { $0 + $1.bytes } / 1_000_000
                    Label("KI laden (\(mb) MB, am besten im WLAN)", systemImage: "arrow.down.circle")
                }
            }
            if let e = downloader.error { Text(e).foregroundStyle(.red).font(.caption) }
        } header: { Text("KI auf dem iPhone") } footer: {
            Text("Die Modelle werden einmal geladen und danach nur auf dem Gerät benutzt. Dieses iPhone hat \(String(format: "%.0f", ModelCatalog.ramGb.rounded())) GB Arbeitsspeicher.")
        }
        if ModelCatalog.fachSuitable && ModelCatalog.ready(current) {
            Section {
                if ModelCatalog.fachReady {
                    Label("Fachbegriffe genauer: eingerichtet", systemImage: "checkmark.seal.fill").foregroundStyle(.green)
                } else if !downloader.running {
                    Button {
                        Task { await downloader.downloadFach() }
                    } label: {
                        let mb = ModelCatalog.fach.filter { !ModelCatalog.installed($0) }.reduce(Int64(0)) { $0 + $1.bytes } / 1_000_000
                        Label("Fachbegriffe genauer laden (\(mb) MB, am besten im WLAN)", systemImage: "text.badge.checkmark")
                    }
                }
            } footer: {
                Text("Ein zweites Spracherkennungsmodell hört unsichere Fachbegriffe Ihrer Branche noch einmal an. In Tests stieg die Trefferquote bei Fachbegriffen von 88 auf 97 %, bei Lärm von 82 auf 94 %. Dasselbe Paket erkennt außerdem, welche Sprache jede Person spricht, versteht auch Türkisch, Arabisch, Persisch, Kurdisch und weitere Sprachen und erstellt dann zum deutschen Protokoll eine Kurzfassung in der Sprache der Gäste. Die Auswertung dauert etwas länger.")
            }
        }
    }
}

struct SubareaPicker: View {
    @EnvironmentObject var store: MeetingStore
    var body: some View {
        List {
            ForEach(Branchen.subareasOf(store.settings.branche)) { s in
                Button {
                    if let i = store.settings.subareas.firstIndex(of: s.name) { store.settings.subareas.remove(at: i) } else { store.settings.subareas.append(s.name) }
                } label: {
                    HStack {
                        Text(s.label).foregroundStyle(.primary)
                        Spacer()
                        if store.settings.subareas.contains(s.name) { Image(systemName: "checkmark").foregroundStyle(Theme.accent) }
                    }
                }
            }
        }
        .navigationTitle("Bereiche")
    }
}

struct VocabularyEditor: View {
    @EnvironmentObject var store: MeetingStore
    @State private var text = ""
    var body: some View {
        Form {
            Section {
                TextEditor(text: $text).frame(minHeight: 260)
            } footer: { Text("Ein Begriff pro Zeile, z. B. „Frau Özdemir“, „HPG“, „Puckenhof“.") }
        }
        .navigationTitle("Eigene Begriffe")
        .onAppear { text = store.settings.vocabulary.joined(separator: "\n") }
        .onDisappear {
            store.settings.vocabulary = Vocabulary.cleanTerms(text.split(whereSeparator: \.isNewline).map(String.init))
        }
    }
}
