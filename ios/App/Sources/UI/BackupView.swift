import ProtokollCore
import SwiftUI
import UniformTypeIdentifiers

/// S2 (Laienprüfung 13.12.): Handywechsel am iPhone. Die Daten der App sind bewusst vom iPhone-Backup ausgeschlossen
/// (Datenschutz, AppPaths.root); ohne eigene Sicherung gingen beim Wechsel alle Besprechungen verloren. Jetzt wie am
/// Android-Handy: alles in einen Ordner sichern (Dateien-App, USB-Stick, PC) und auf dem neuen iPhone übernehmen.
/// Gesichert werden Besprechungen mit Aufnahmen und Fotos, Ordner und Einstellungen; nicht die KI-Modelle (zu groß),
/// nicht Hausserver-Kopplung und App-Sperre (neu einrichten; die Kopplung kommt gar nicht erst in die Sicherung).
enum Backup {
    struct Result: Sendable { var ok = 0; var failed = 0; var settings = false }

    /// Legt den Sicherungsordner im Zwischenspeicher an; der Nutzer verschiebt ihn danach an seinen Ort.
    /// Läuft im Hintergrund (Aufnahmen können groß sein). Bei einem Fehler bleibt kein halber Ordner liegen.
    static func make() throws -> (URL, Int) {
        let fm = FileManager.default
        let stamp = DateFormatter()
        stamp.dateFormat = "yyyy-MM-dd HH.mm"
        removeLeftovers()                               // K5: ältere, nicht gespeicherte Kopien
        let out = fm.temporaryDirectory.appendingPathComponent("\(tempPrefix)\(stamp.string(from: Date()))")
        try? fm.removeItem(at: out)
        do {
            try fm.createDirectory(at: out.appendingPathComponent("meetings"), withIntermediateDirectories: true)
            var count = 0
            let dirs = (try? fm.contentsOfDirectory(at: AppPaths.meetings, includingPropertiesForKeys: nil)) ?? []
            for d in dirs where fm.fileExists(atPath: d.appendingPathComponent("meeting.json").path) {
                try fm.copyItem(at: d, to: out.appendingPathComponent("meetings").appendingPathComponent(d.lastPathComponent))
                count += 1
            }
            let folders = AppPaths.root.appendingPathComponent("folders.json")
            if fm.fileExists(atPath: folders.path) { try fm.copyItem(at: folders, to: out.appendingPathComponent("folders.json")) }
            // K1 (Fable 20.12.): Einstellungen ohne Hausserver-Kopplung (Zugangsschlüssel) und ohne App-Sperre,
            // denn die Sicherung ist unverschlüsselt und liegt danach z. B. in iCloud Drive oder auf einem USB-Stick.
            if let raw = try? Data(contentsOf: AppPaths.root.appendingPathComponent("settings.json")),
               let clean = BackupFiles.sanitizedSettings(raw) {
                try clean.write(to: out.appendingPathComponent("settings.json"), options: .atomic)
            }
            return (out, count)
        } catch {
            try? fm.removeItem(at: out)
            throw error
        }
    }

    static let tempPrefix = "Protokoll KI Sicherung "

    /// K5 (Fable 20.12.): Die Sicherung entsteht zuerst im Zwischenspeicher (unverschlüsselt). Wurde der
    /// Speichern-Dialog abgebrochen oder die App beendet, blieb die Kopie dort liegen. Beim Start, vor jeder neuen
    /// Sicherung und nach dem Dialog aufräumen.
    static func removeLeftovers() {
        let fm = FileManager.default
        let items = (try? fm.contentsOfDirectory(at: fm.temporaryDirectory, includingPropertiesForKeys: nil)) ?? []
        for u in items where u.lastPathComponent.hasPrefix(tempPrefix) { try? fm.removeItem(at: u) }
    }

    /// K4 (Fable 20.12.): In iCloud Drive liegen noch nicht geladene Dateien als Platzhalter vor. Download
    /// anstoßen und warten, bis alles da ist. Läuft im Hintergrund. false, wenn nach [patience] Sekunden ohne
    /// Fortschritt noch etwas fehlt (dann zählt die Besprechung als „nicht lesbar“, nichts halb Kopiertes).
    static func downloadFromICloud(_ files: () -> [URL], patience: TimeInterval = 600) -> Bool {
        let fm = FileManager.default
        var pending = files()
        var lastCount = pending.count
        var deadline = Date().addingTimeInterval(patience)
        while !pending.isEmpty {
            for f in pending { try? fm.startDownloadingUbiquitousItem(at: f) }
            if Date() > deadline { return false }
            Thread.sleep(forTimeInterval: 0.5)
            pending = files()
            if pending.count < lastCount { lastCount = pending.count; deadline = Date().addingTimeInterval(patience) }
        }
        return true
    }

    /// Dateien unter [url], die in iCloud liegen, aber noch nicht (aktuell) auf dem Gerät sind: Platzhalter
    /// „.name.icloud“ und Dateien, die iOS als nicht heruntergeladen meldet.
    static func notDownloaded(in url: URL) -> [URL] {
        var out = BackupFiles.placeholders(in: url)
        let keys: Set<URLResourceKey> = [.isUbiquitousItemKey, .ubiquitousItemDownloadingStatusKey, .isDirectoryKey]
        if let en = FileManager.default.enumerator(at: url, includingPropertiesForKeys: Array(keys)) {
            for case let f as URL in en where BackupFiles.realName(ofPlaceholder: f.lastPathComponent) == nil {
                guard let v = try? f.resourceValues(forKeys: keys), v.isUbiquitousItem == true, v.isDirectory != true,
                      let st = v.ubiquitousItemDownloadingStatus else { continue }
                if st != .current { out.append(f) }
            }
        }
        return out
    }

    /// Ablage, in der beim Übernehmen zuerst kopiert wird (gleiches Laufwerk wie die Besprechungen, damit
    /// das Umbenennen ein einziger Schritt ist). Liegt außerhalb von „meetings“, damit nie ein halber Ordner
    /// als Besprechung gelesen wird.
    static var staging: URL { AppPaths.root.appendingPathComponent("uebernahme-zwischenstand") }

    /// Dateien kopieren (läuft im Hintergrund, K2). Liefert nil, wenn der Ordner nicht lesbar ist.
    static func copyMeetings(from root: URL) -> Result? {
        let fm = FileManager.default
        let scoped = root.startAccessingSecurityScopedResource()
        defer { if scoped { root.stopAccessingSecurityScopedResource() } }
        BackupFiles.clearStaging(staging)               // Reste einer abgebrochenen Übernahme
        defer { BackupFiles.clearStaging(staging) }
        let src = root.appendingPathComponent("meetings")
        guard let dirs = try? fm.contentsOfDirectory(at: src, includingPropertiesForKeys: nil) else {
            return fm.fileExists(atPath: root.path) ? Result() : nil
        }
        // Ordner und Einstellungen liegen oben; in iCloud Drive evtl. noch nicht geladen (K4)
        let top = ["folders.json", "settings.json"]
        _ = downloadFromICloud({
            top.filter { fm.fileExists(atPath: root.appendingPathComponent(BackupFiles.placeholderName(for: $0)).path) }
                .map { root.appendingPathComponent($0) }
        }, patience: 120)
        var r = Result()
        for d in dirs where BackupFiles.looksLikeMeeting(d) {
            let target = AppPaths.meetings.appendingPathComponent(d.lastPathComponent)
            if fm.fileExists(atPath: target.path) { continue }      // schon da: nichts überschreiben
            // K4: erst alles aus iCloud laden; was nicht ankommt, zählt als „nicht lesbar“ statt still zu fehlen
            guard downloadFromICloud({ notDownloaded(in: d) }) else { r.failed += 1; continue }
            // K3: erst vollständig kopieren, dann umbenennen. Ein Abbruch hinterlässt keinen halben Ordner,
            // der beim nächsten Versuch als „schon da“ für immer übersprungen würde. Koordiniert lesen (iCloud).
            var coordError: NSError?
            var copyError: Error?
            NSFileCoordinator().coordinate(readingItemAt: d, options: [], error: &coordError) { url in
                do { try BackupFiles.copyDirectoryAtomically(from: url, to: target, staging: staging, requiredFile: "meeting.json") }
                catch { copyError = error }
            }
            if coordError == nil && copyError == nil { r.ok += 1 } else { r.failed += 1 }
        }
        return r
    }

    /// Übernimmt eine Sicherung: vorhandene Besprechungen bleiben, neue kommen dazu; Einstellungen ohne Kopplung/Sperre.
    /// K2 (Fable 20.12.): Das Kopieren läuft im Hintergrund, sonst friert die Anzeige bei vielen Aufnahmen ein.
    @MainActor
    static func restore(from root: URL, into store: MeetingStore) async -> Result? {
        guard var r = await Task.detached(priority: .userInitiated, operation: { copyMeetings(from: root) }).value else {
            return nil
        }
        let scoped = root.startAccessingSecurityScopedResource()
        defer { if scoped { root.stopAccessingSecurityScopedResource() } }
        if let folders = readJSON([Folder].self, from: root.appendingPathComponent("folders.json")) {
            let have = Set(store.folders.map(\.id))
            store.saveFolders(store.folders + folders.filter { !have.contains($0.id) })
        }
        if var s = readJSON(AppSettings.self, from: root.appendingPathComponent("settings.json")) {
            // Kopplung und App-Sperre gehören zum Gerät: die dieses iPhones bleiben (eine Sicherung hat keine)
            s.server = store.settings.server
            s.appLock = store.settings.appLock
            s.onboarded = true
            s.modelSet = store.settings.modelSet
            s.vocabulary = BackupFiles.mergeWords(store.settings.vocabulary, s.vocabulary)   // K6a: nicht ersetzen
            store.settings = s
            r.settings = true
        }
        store.reload()
        return r
    }
}

struct BackupView: View {
    @EnvironmentObject var store: MeetingStore
    @State private var folder: URL?
    @State private var moving = false
    @State private var importing = false
    @State private var message: String?
    @State private var busy = false
    @State private var restoring = false
    @State private var savedCount = 0
    @State private var confirmRestore = false

    var body: some View {
        Form {
            Section {
                Step(n: 1, text: "„Alles sichern“ tippen und einen Ort wählen, z. B. „Auf meinem iPhone“, iCloud Drive oder einen USB-Stick.")
                Step(n: 2, text: "Den Ordner auf das neue iPhone bringen, z. B. per AirDrop, über iCloud Drive oder mit dem USB-Stick.")
                Button {
                    busy = true
                    Task {
                        // Kopieren im Hintergrund (Aufnahmen können groß sein), Anzeige wieder auf dem Hauptthread
                        let r = await Task.detached { Result { try Backup.make() } }.value
                        busy = false
                        switch r {
                        case .success(let (url, count)): folder = url; savedCount = count; moving = true
                        case .failure: message = "Die Sicherung konnte nicht angelegt werden. Ist genug Speicher frei?"
                        }
                    }
                } label: {
                    Label(busy ? "Bitte warten …" : "Alles sichern", systemImage: "externaldrive.badge.plus")
                }
                .disabled(busy || restoring)
            } header: { Text("Auf dem alten iPhone") }
            Section {
                Step(n: 3, text: "Protokoll KI installieren und die KI-Modelle einmal laden (die Sicherung enthält sie nicht, sie sind zu groß).")
                Step(n: 4, text: "„Sicherung übernehmen“ tippen und den Ordner wählen.")
                Button { confirmRestore = true } label: {
                    Label(restoring ? "Bitte warten …" : "Sicherung übernehmen", systemImage: "square.and.arrow.down")
                }
                .disabled(busy || restoring)
            } header: { Text("Auf dem neuen iPhone") }
            Section {
                Text("Gesichert werden alle Besprechungen mit Aufnahmen und Fotos, Ordner und Einstellungen. Neu einrichten müssen Sie: Verbindung zum Hausserver, Teams und App-Sperre. Die Sicherung ist nicht verschlüsselt – bewahren Sie den Ordner sicher auf und löschen Sie ihn nach dem Wechsel.")
                    .font(.footnote).foregroundStyle(.secondary)
                Text("Aus Datenschutzgründen sind die Daten der App nicht im iPhone-Backup und ziehen nicht automatisch mit auf ein neues iPhone um.")
                    .font(.footnote).foregroundStyle(.secondary)
            } header: { Text("Gut zu wissen") }
        }
        .navigationTitle("Sichern & Handywechsel")
        .fileMover(isPresented: $moving, file: folder) { result in
            if case .success = result {
                // K6b: tatsächlich gesicherte Zahl statt der Anzahl in der Liste
                message = savedCount == 1 ? "1 Besprechung gesichert." : "\(savedCount) Besprechungen gesichert."
            } else if case .failure = result {
                message = "Die Sicherung wurde nicht gespeichert."
            }
            Backup.removeLeftovers()      // K5: keine unverschlüsselte Kopie im Zwischenspeicher lassen
            folder = nil
        }
        .alert("Sicherung übernehmen?", isPresented: $confirmRestore) {
            Button("Ordner wählen") { importing = true }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Besprechungen auf diesem iPhone bleiben, die aus der Sicherung kommen dazu. Die Einstellungen werden durch die der Sicherung ersetzt; Ihre eigenen Wörter werden zusammengeführt.")
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.folder]) { result in
            guard case .success(let url) = result else { return }
            restoring = true
            Task {
                let r = await Backup.restore(from: url, into: store)
                restoring = false
                guard let r else {
                    message = "Der Ordner konnte nicht gelesen werden."
                    return
                }
                if r.ok == 0 && r.failed == 0 {
                    message = r.settings ? "Einstellungen übernommen." : "In diesem Ordner liegen keine gesicherten Besprechungen."
                } else if r.failed == 0 {
                    message = r.ok == 1 ? "1 Besprechung übernommen." : "\(r.ok) Besprechungen übernommen."
                } else {
                    // K4: z. B. noch nicht aus iCloud Drive geladen; ein neuer Versuch übernimmt nur die fehlenden
                    message = "\(r.ok) Besprechungen übernommen, \(r.failed) nicht lesbar. Bitte erneut „Sicherung übernehmen“ tippen (bei iCloud Drive mit Internetverbindung). Bereits übernommene Besprechungen bleiben erhalten."
                }
            }
        }
        .alert(message ?? "", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        }
    }
}

private struct Step: View {
    let n: Int
    let text: String
    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Text("\(n)").font(.subheadline.bold()).frame(width: 26, height: 26)
                .background(Circle().fill(Color.accentColor.opacity(0.18)))
            Text(text).font(.subheadline)
        }
    }
}
