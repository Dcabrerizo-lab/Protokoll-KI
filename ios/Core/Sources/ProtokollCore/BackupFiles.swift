import Foundation

/// Dateihilfen für „Sichern & Handywechsel“ am iPhone (Fable-Kurzprüfung 20.12., K1 und K3).
public enum BackupFiles {
    /// Felder der Einstellungen, die nie in eine (unverschlüsselte) Sicherung gehören:
    /// Hausserver-Kopplung (Zugangsschlüssel, Fingerabdruck, Adressen) gehört zum alten Gerät.
    public static let deviceOnlyKeys = ["server"]

    /// K1: Einstellungen für die Sicherung ohne Hausserver-Kopplung und mit ausgeschalteter App-Sperre.
    /// Liefert nil, wenn die Datei kein JSON-Objekt ist (dann wird sie nicht gesichert statt roh kopiert).
    public static func sanitizedSettings(_ data: Data) -> Data? {
        guard var obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        for k in deviceOnlyKeys { obj.removeValue(forKey: k) }
        obj["appLock"] = false
        return try? JSONSerialization.data(withJSONObject: obj, options: [.sortedKeys])
    }

    /// K3: Ordner so kopieren, dass am Ziel nie ein halber Ordner liegen bleibt.
    /// Erst in einen Zwischenordner (gleiches Laufwerk) kopieren, dann in einem Schritt umbenennen;
    /// bei einem Fehler wird der Zwischenstand gelöscht und der Fehler weitergegeben.
    /// K4: Mit [requiredFile] muss die Kopie diese Datei enthalten und darf keine iCloud-Platzhalter
    /// („.name.icloud“, noch nicht heruntergeladen) enthalten; sonst gilt die Kopie als fehlgeschlagen.
    public static func copyDirectoryAtomically(from src: URL, to target: URL, staging: URL, requiredFile: String? = nil) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: staging, withIntermediateDirectories: true)
        let tmp = staging.appendingPathComponent(UUID().uuidString)
        do {
            try fm.copyItem(at: src, to: tmp)
            if let requiredFile {
                guard fm.fileExists(atPath: tmp.appendingPathComponent(requiredFile).path), placeholders(in: tmp).isEmpty else {
                    throw CocoaError(.fileReadNoSuchFile)
                }
            }
            try fm.moveItem(at: tmp, to: target)
        } catch {
            try? fm.removeItem(at: tmp)
            throw error
        }
    }

    // MARK: iCloud Drive (K4, Fable 20.12.)

    /// Noch nicht heruntergeladene iCloud-Dateien liegen als „.name.icloud“ vor. Liefert „name“ oder nil.
    public static func realName(ofPlaceholder name: String) -> String? {
        guard name.hasPrefix("."), name.hasSuffix(".icloud"), name.count > ".icloud".count + 1 else { return nil }
        return String(name.dropFirst().dropLast(".icloud".count))
    }

    /// Platzhaltername zu einer Datei („meeting.json“ → „.meeting.json.icloud“).
    public static func placeholderName(for name: String) -> String { "." + name + ".icloud" }

    /// Ein gesicherter Besprechungsordner: „meeting.json“ ist da oder liegt noch als iCloud-Platzhalter vor.
    /// Vorher wurden Ordner mit Platzhalter stillschweigend übergangen (Besprechungen fehlten ohne Hinweis).
    public static func looksLikeMeeting(_ dir: URL) -> Bool {
        let fm = FileManager.default
        return fm.fileExists(atPath: dir.appendingPathComponent("meeting.json").path)
            || fm.fileExists(atPath: dir.appendingPathComponent(placeholderName(for: "meeting.json")).path)
    }

    /// Alle iCloud-Platzhalter unter [dir] (rekursiv), als Adresse der echten Datei.
    public static func placeholders(in dir: URL) -> [URL] {
        guard let en = FileManager.default.enumerator(at: dir, includingPropertiesForKeys: nil) else { return [] }
        var out: [URL] = []
        for case let f as URL in en {
            if let real = realName(ofPlaceholder: f.lastPathComponent) {
                out.append(f.deletingLastPathComponent().appendingPathComponent(real))
            }
        }
        return out
    }

    /// K6 (Fable 20.12.): eigene Wörter beim Übernehmen zusammenführen statt ersetzen (Groß-/Kleinschreibung egal,
    /// Reihenfolge: zuerst die des Geräts).
    public static func mergeWords(_ mine: [String], _ backup: [String]) -> [String] {
        var seen = Set<String>()
        var out: [String] = []
        for w in mine + backup {
            let t = w.trimmingCharacters(in: .whitespacesAndNewlines)
            if t.isEmpty || !seen.insert(t.lowercased()).inserted { continue }
            out.append(t)
        }
        return out
    }

    /// Reste abgebrochener Übernahmen entfernen (z. B. App während des Kopierens beendet).
    public static func clearStaging(_ staging: URL) {
        try? FileManager.default.removeItem(at: staging)
    }
}
