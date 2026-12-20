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
    public static func copyDirectoryAtomically(from src: URL, to target: URL, staging: URL) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: staging, withIntermediateDirectories: true)
        let tmp = staging.appendingPathComponent(UUID().uuidString)
        do {
            try fm.copyItem(at: src, to: tmp)
            try fm.moveItem(at: tmp, to: target)
        } catch {
            try? fm.removeItem(at: tmp)
            throw error
        }
    }

    /// Reste abgebrochener Übernahmen entfernen (z. B. App während des Kopierens beendet).
    public static func clearStaging(_ staging: URL) {
        try? FileManager.default.removeItem(at: staging)
    }
}
