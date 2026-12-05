import ProtokollCore
import SwiftUI

/// Erster Start: Datenschutz-Versprechen, Branche, Bereiche, Name, KI laden
struct OnboardingView: View {
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var downloader: ModelDownloader
    @State private var step = 0
    @State private var branche = "ALLGEMEIN"
    @State private var subareas: Set<String> = []
    @State private var name = ""

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                switch step {
                case 0: welcome
                case 1: branchStep
                case 2: nameStep
                default: modelStep
                }
            }
            .animation(.default, value: step)
        }
    }

    var welcome: some View {
        VStack(spacing: 20) {
            Spacer()
            Image(systemName: "waveform.badge.mic").font(.system(size: 72)).foregroundStyle(Theme.accent)
            Text("Protokoll KI").font(.largeTitle.bold())
            Text("Besprechungen aufnehmen, Protokoll und Aufgaben erhalten. Sprachnotizen landen direkt in der richtigen Akte.")
                .multilineTextAlignment(.center).padding(.horizontal, 32)
            VStack(alignment: .leading, spacing: 12) {
                Label("Alles bleibt auf diesem iPhone", systemImage: "lock.iphone")
                Label("Funktioniert ohne Internet", systemImage: "wifi.slash")
                Label("Erkennt, wer spricht", systemImage: "person.2.wave.2")
            }
            .padding()
            Spacer()
            Button { step = 1 } label: { Text("Los geht’s").frame(maxWidth: .infinity).padding(.vertical, 6) }
                .buttonStyle(.borderedProminent).padding(.horizontal).padding(.bottom, 24)
        }
    }

    var branchStep: some View {
        Form {
            Section {
                ForEach(Branchen.all) { b in
                    Button {
                        branche = b.name
                        subareas = []
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(b.label).foregroundStyle(.primary)
                                if !b.description.isEmpty { Text(b.description).font(.caption).foregroundStyle(.secondary) }
                            }
                            Spacer()
                            if branche == b.name { Image(systemName: "checkmark.circle.fill").foregroundStyle(Theme.accent) }
                        }
                    }
                }
            } header: { Text("In welchem Bereich arbeiten Sie?") } footer: {
                Text("Damit schreibt die App Fachbegriffe richtig und wählt passende Vorlagen. Später änderbar.")
            }
            let subs = Branchen.subareasOf(branche)
            if !subs.isEmpty {
                Section("Genauer (mehrere möglich)") {
                    ForEach(subs) { s in
                        Toggle(s.label, isOn: Binding(get: { subareas.contains(s.name) }, set: { if $0 { subareas.insert(s.name) } else { subareas.remove(s.name) } }))
                    }
                }
            }
        }
        .navigationTitle("Branche")
        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Weiter") { step = 2 } } }
    }

    var nameStep: some View {
        Form {
            Section {
                TextField("Vor- und Nachname", text: $name).textContentType(.name)
            } header: { Text("Wie heißen Sie?") } footer: {
                Text("Hilft bei „Ich übernehme das“ und im Team. Bleibt auf dem Gerät.")
            }
        }
        .navigationTitle("Ihr Name")
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("Zurück") { step = 1 } }
            ToolbarItem(placement: .confirmationAction) { Button("Weiter") { step = 3 } }
        }
    }

    var modelStep: some View {
        let set = ModelCatalog.recommended
        let mb = ModelCatalog.files(set).filter { !ModelCatalog.installed($0) }.reduce(Int64(0)) { $0 + $1.bytes } / 1_000_000
        return VStack(spacing: 18) {
            Spacer()
            Image(systemName: "cpu").font(.system(size: 56)).foregroundStyle(Theme.accent)
            Text("KI einrichten").font(.title.bold())
            Text("Für dieses iPhone passt „\(set.label)“. Die Modelle werden einmal geladen (\(mb) MB, am besten im WLAN) und danach nur auf dem Gerät benutzt.")
                .multilineTextAlignment(.center).padding(.horizontal, 28)
            if downloader.running {
                ProgressView(value: downloader.fraction) { Text(downloader.text).font(.caption) }.padding(.horizontal, 32)
                Text("Sie können schon loslegen. Aufnahmen werden ausgewertet, sobald die KI bereit ist. Lassen Sie die App beim Laden möglichst geöffnet.").font(.caption)
                    .foregroundStyle(.secondary).multilineTextAlignment(.center).padding(.horizontal, 32)
            } else if ModelCatalog.ready(set) {
                Label("Eingerichtet", systemImage: "checkmark.seal.fill").foregroundStyle(.green)
            }
            if let e = downloader.error { Text(e).foregroundStyle(.red).font(.caption).padding(.horizontal) }
            Spacer()
            if !downloader.running && !ModelCatalog.ready(set) {
                Button { Task { await downloader.download(set) } } label: {
                    Text("Jetzt laden").frame(maxWidth: .infinity).padding(.vertical, 6)
                }
                .buttonStyle(.borderedProminent).padding(.horizontal)
            }
            Button(downloader.running || ModelCatalog.ready(set) ? "Fertig" : "Später") { finish() }
                .padding(.bottom, 24)
        }
    }

    func finish() {
        var s = store.settings
        let old = s.branche
        s.branche = branche
        s.subareas = Array(subareas).sorted()
        s.defaultTemplate = Branchen.nextTemplate(s.defaultTemplate, old: old, new: branche)
        s.ownName = name.trimmingCharacters(in: .whitespaces)
        s.onboarded = true
        store.settings = s
    }
}
