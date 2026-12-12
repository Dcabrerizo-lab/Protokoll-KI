import Foundation

/// Aufnahme nach einem Absturz retten: Wird die App während der Aufnahme beendet (Akku leer, vom System beendet),
/// stehen im Kopf der WAV-Datei noch die Längen vom Anfang (0). Die Datei gälte dann als leer, obwohl der Ton
/// vollständig auf der Platte liegt. Hier werden die Längen aus der Dateigröße nachgetragen (wie die Android-App).
public enum WavRepair {
    /// true = Kopf wurde berichtigt; false = nichts zu tun oder keine WAV-Datei.
    @discardableResult
    public static func repair(_ url: URL) -> Bool {
        guard let h = try? FileHandle(forUpdating: url) else { return false }
        defer { try? h.close() }
        guard let size = try? h.seekToEnd(), size > 44 else { return false }
        guard (try? h.seek(toOffset: 0)) != nil,
              let raw = try? h.read(upToCount: Int(min(size, 65536))) else { return false }
        let head = [UInt8](raw)
        guard head.count >= 12, Array(head[0..<4]) == Array("RIFF".utf8), Array(head[8..<12]) == Array("WAVE".utf8) else { return false }
        func u32(_ o: Int) -> UInt64 {
            UInt64(head[o]) | UInt64(head[o + 1]) << 8 | UInt64(head[o + 2]) << 16 | UInt64(head[o + 3]) << 24
        }
        func le32(_ v: UInt64) -> Data {
            let x = UInt32(truncatingIfNeeded: min(v, UInt64(UInt32.max)))
            return Data([UInt8(x & 0xff), UInt8((x >> 8) & 0xff), UInt8((x >> 16) & 0xff), UInt8((x >> 24) & 0xff)])
        }
        var o = 12
        while o + 8 <= head.count {
            let len = u32(o + 4)
            if Array(head[o..<o + 4]) == Array("data".utf8) {
                let want = size - UInt64(o) - 8, riff = size - 8
                if len == min(want, UInt64(UInt32.max)) && u32(4) == min(riff, UInt64(UInt32.max)) { return false }
                do {
                    try h.seek(toOffset: UInt64(o + 4)); try h.write(contentsOf: le32(want))
                    try h.seek(toOffset: 4); try h.write(contentsOf: le32(riff))
                    try h.synchronize()
                    return true
                } catch { return false }
            }
            let next = UInt64(o) + 8 + len + (len & 1)
            guard next < UInt64(head.count) else { return false }
            o = Int(next)
        }
        return false
    }
}
