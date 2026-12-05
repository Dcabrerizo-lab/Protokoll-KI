import ProtokollCore
import SwiftUI

/// Dokumentation: eigene Ordnerstruktur (pro Klient/in, Patient/in, Gremium, Projekt) mit Sprachnotizen und Protokollen
struct FoldersView: View {
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var nav: AppNavigation
    @State private var newFolder = false
    @State private var path = NavigationPath()
    @State private var showArchived = false

    var visible: [Folder] { store.folders.filter { $0.parentId.isEmpty && (showArchived || !$0.archived) }.sorted { $0.name.localizedCompare($1.name) == .orderedAscending } }

    var body: some View {
        NavigationStack(path: $path) {
            List {
                let unsorted = store.meetings.filter { $0.isNote && $0.folderId.isEmpty }
                if !unsorted.isEmpty {
                    Section {
                        NavigationLink(value: FolderRoute.unsorted) {
                            Label("Ohne Ordner (\(unsorted.count))", systemImage: "tray")
                        }
                    }
                }
                ForEach(Folder.types, id: \.0) { type, label in
                    let fs = visible.filter { $0.type == type }
                    if !fs.isEmpty {
                        Section(label) {
                            ForEach(fs) { f in
                                NavigationLink(value: FolderRoute.folder(f.id)) {
                                    HStack {
                                        Label(f.name, systemImage: icon(f.type))
                                        Spacer()
                                        Text("\(store.meetings.filter { $0.folderId == f.id }.count)").foregroundStyle(.secondary)
                                    }
                                    .opacity(f.archived ? 0.5 : 1)
                                }
                            }
                        }
                    }
                }
                if store.folders.isEmpty {
                    Section {
                        Text("Legen Sie Ordner an, z. B. je Klient/in, Patient/in oder Gremium. Sprachnotizen landen dann direkt in der richtigen Akte. Wenn Sie im Diktat „Notiz für Frau Meier“ sagen, schlägt die App den Ordner selbst vor.")
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .navigationTitle("Dokumentation")
            .navigationDestination(for: FolderRoute.self) { FolderDetail(route: $0) }
            .navigationDestination(for: String.self) { MeetingDetailView(id: $0) }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { newFolder = true } label: { Label("Neuer Ordner", systemImage: "folder.badge.plus") }
                }
                ToolbarItem(placement: .topBarLeading) {
                    if store.folders.contains(where: { $0.archived }) {
                        Toggle(isOn: $showArchived) { Text("Archiv") }.toggleStyle(.button)
                    }
                }
            }
            .sheet(isPresented: $newFolder) { NewFolderSheet { _ in } }
            .onAppear { if let f = nav.openFolder { path.append(FolderRoute.folder(f)); nav.openFolder = nil } }
        }
    }

    func icon(_ t: String) -> String {
        ["klient": "person.crop.circle", "patient": "cross.case", "gremium": "person.3", "projekt": "hammer"][t] ?? "folder"
    }
}

enum FolderRoute: Hashable { case unsorted, folder(String) }

struct FolderDetail: View {
    let route: FolderRoute
    @EnvironmentObject var store: MeetingStore
    @Environment(\.dismiss) private var dismiss
    @State private var rename = false
    @State private var name = ""

    var folder: Folder? { if case .folder(let id) = route { return store.folder(id) }; return nil }
    var items: [Meeting] {
        switch route {
        case .unsorted: return store.meetings.filter { $0.isNote && $0.folderId.isEmpty }
        case .folder(let id): return store.meetings.filter { $0.folderId == id }
        }
    }

    var body: some View {
        List {
            if items.isEmpty { Text("Noch nichts in diesem Ordner.").foregroundStyle(.secondary) }
            ForEach(items) { m in NavigationLink(value: m.id) { MeetingRow(meeting: m) } }
        }
        .navigationTitle(folder?.name ?? "Ohne Ordner")
        .toolbar {
            if let f = folder {
                Menu {
                    Button { name = f.name; rename = true } label: { Label("Umbenennen", systemImage: "pencil") }
                    Button {
                        store.saveFolders(store.folders.map { var x = $0; if x.id == f.id { x.archived.toggle() }; return x })
                    } label: { Label(f.archived ? "Aus dem Archiv holen" : "Archivieren", systemImage: "archivebox") }
                    if items.isEmpty {
                        Button(role: .destructive) {
                            store.saveFolders(store.folders.filter { $0.id != f.id })
                            dismiss()
                        } label: { Label("Ordner löschen", systemImage: "trash") }
                    }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("Ordner bearbeiten")
            }
        }
        .alert("Ordner umbenennen", isPresented: $rename) {
            TextField("Name", text: $name)
            Button("Sichern") {
                let n = name.trimmingCharacters(in: .whitespaces)
                guard !n.isEmpty, let f = folder else { return }
                store.saveFolders(store.folders.map { var x = $0; if x.id == f.id { x.name = n }; return x })
            }
            Button("Abbrechen", role: .cancel) {}
        }
    }
}

struct NewFolderSheet: View {
    let created: (Folder) -> Void
    @EnvironmentObject var store: MeetingStore
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var type = "klient"

    var body: some View {
        NavigationStack {
            Form {
                TextField("Name, z. B. Frau Meier oder MAV", text: $name)
                Picker("Art", selection: $type) {
                    ForEach(Folder.types, id: \.0) { Text($0.1).tag($0.0) }
                }
            }
            .navigationTitle("Neuer Ordner")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Anlegen") { created(store.addFolder(name, type: type)); dismiss() }
                        .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

struct FolderPicker: View {
    let meetingId: String
    @EnvironmentObject var store: MeetingStore
    @Environment(\.dismiss) private var dismiss
    @State private var newFolder = false

    var body: some View {
        NavigationStack {
            List {
                if let m = store.meeting(meetingId), let s = Folder.suggest(m.title + " " + m.segments.prefix(6).map { $0.text }.joined(separator: " "), store.folders),
                   s.id != m.folderId {
                    Section("Vorschlag aus dem Diktat") { row(s) }
                }
                Section {
                    Button { assign("") } label: { Label("Kein Ordner", systemImage: "tray") }
                    ForEach(store.folders.filter { !$0.archived }) { row($0) }
                    Button { newFolder = true } label: { Label("Neuer Ordner …", systemImage: "folder.badge.plus") }
                }
            }
            .navigationTitle("Ordner wählen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Fertig") { dismiss() } } }
            .sheet(isPresented: $newFolder) { NewFolderSheet { assign($0.id) } }
        }
    }

    func row(_ f: Folder) -> some View {
        Button { assign(f.id) } label: {
            HStack {
                Text(f.name)
                Spacer()
                if store.meeting(meetingId)?.folderId == f.id { Image(systemName: "checkmark") }
            }
        }
    }

    func assign(_ id: String) {
        store.update(meetingId) { $0.folderId = id }
        dismiss()
    }
}
