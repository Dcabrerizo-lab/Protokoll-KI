import Foundation

/// Byte-BPE-Tokenizer von Whisper aus `<name>-tokens.txt` (Zeilen „base64 rang“), genau wie die Android-App
/// (engine/WhisperTokenizer.kt) und tiktoken.
public final class WhisperTokenizer: @unchecked Sendable {
    var ranks: [[UInt8]: Int] = [:]

    public init(lines: [String]) {
        ranks.reserveCapacity(70_000)
        for ln in lines {
            let p = ln.trimmingCharacters(in: .whitespacesAndNewlines).split(whereSeparator: { $0.isWhitespace })
            if p.count != 2 { continue }
            guard let id = Int(p[1]), let d = Data(base64Encoded: String(p[0])) else { continue }
            ranks[[UInt8](d)] = id
        }
    }

    public convenience init(file: URL) throws {
        self.init(lines: try String(contentsOf: file, encoding: .utf8).components(separatedBy: "\n"))
    }

    public var size: Int { ranks.count }

    static let ws = "\\t\\n\\u000B\\f\\r \\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"
    static let pre = Re("'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\(ws)\\p{L}\\p{N}]+|[\(ws)]+(?![^\(ws)])|[\(ws)]+")

    public func encode(_ text: String) -> [Int] {
        var out: [Int] = []
        for piece in WhisperTokenizer.pre.findall(text) { bpe([UInt8](piece.utf8), &out) }
        return out
    }

    func bpe(_ piece: [UInt8], _ out: inout [Int]) {
        if let r = ranks[piece] { out.append(r); return }
        var parts = piece.map { [$0] }
        while parts.count > 1 {
            var best = Int.max, idx = -1
            for i in 0..<(parts.count - 1) {
                if let r = ranks[parts[i] + parts[i + 1]], r < best { best = r; idx = i }
            }
            if idx < 0 { break }
            parts[idx] += parts[idx + 1]
            parts.remove(at: idx + 1)
        }
        for p in parts { if let r = ranks[p] { out.append(r) } }
    }
}
