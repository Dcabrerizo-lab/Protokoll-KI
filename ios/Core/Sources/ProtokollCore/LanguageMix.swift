import Foundation

/// Sprachen einer Besprechung (wie Android LanguageMix): Sprache je Sprecher aus bis zu 30 s seiner Beiträge
/// (bei viel Redezeit auch vom Ende), gesprochene Sprachen nach Redezeit. Parakeet erkennt 25 europäische Sprachen
/// selbst; andere Sprachen (z. B. Türkisch, Arabisch) schreibt das Sprachpaket (Whisper small).
public enum LanguageMix {
    /// Sprachen, die Parakeet TDT v3 selbst erkennt
    public static let parakeet: Set<String> = ["bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv",
                                               "lt", "mt", "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk"]
    /// Sprachen, die das Sprachpaket auf dem Handy gut genug schreibt (wie Android Lang mit whisper und onPhone)
    public static let whisper: Set<String> = ["tr", "ar", "fa", "zh", "vi", "id", "sq", "sr", "bs", "ku", "ja", "ko", "hi", "he"]
    public static let SECOND_SAMPLE_SEC = 60.0

    /// Ausschnitte bis `maxSec` Sprache (Beiträge unter 0,3 s übersprungen), wie Transcriber.speechPieces
    public static func speechPieces(_ turns: [(Double, Double)], _ maxSec: Double) -> [(Double, Double)] {
        var out: [(Double, Double)] = []
        var left = maxSec
        for (a, b) in turns.sorted(by: { $0.0 < $1.0 }) {
            if left <= 0 { break }
            let len = max(0, b - a)
            if len < 0.3 { continue }
            let take = min(len, left)
            out.append((a, a + take))
            left -= take
        }
        return out
    }

    /// Prüfstellen je Sprecher: Anfang, bei viel Redezeit auch das Ende
    public static func samples(_ turns: [Align.Turn], maxSec: Double = 30) -> [Int: [[(Double, Double)]]] {
        var out: [Int: [[(Double, Double)]]] = [:]
        for spk in Set(turns.map { $0.speaker }) {
            let own = turns.filter { $0.speaker == spk }.sorted { $0.start < $1.start }.map { ($0.start, $0.end) }
            let total = own.reduce(0.0) { $0 + ($1.1 - $1.0) }
            let first = speechPieces(own, maxSec)
            var groups = [first]
            if total >= SECOND_SAMPLE_SEC {
                let last = speechPieces(own.map { (-$0.1, -$0.0) }, maxSec).map { (-$0.1, -$0.0) }.sorted { $0.0 < $1.0 }
                groups.append(last)
            }
            if groups.contains(where: { !$0.isEmpty }) { out[spk] = groups }
        }
        return out
    }

    public struct Plan: Equatable {
        public let bySpeaker: [Int: String]
        public let languages: [String]
        public var dominant: String? { languages.first }
    }

    static func usable(_ c: String?) -> String? {
        guard let c, !c.isEmpty else { return nil }
        return parakeet.contains(c) || whisper.contains(c) ? c : nil
    }

    /// Plan aus den erkannten Sprachen je Sprecher und Prüfstelle
    public static func plan(_ turns: [Align.Turn], _ found: [Int: [String?]]) -> Plan {
        var by: [Int: String] = [:]
        var two: [Int: [String]] = [:]
        for (spk, list) in found {
            var known: [String] = []
            for c in list { if let u = usable(c), !known.contains(u) { known.append(u) } }
            guard let f = known.first else { continue }
            by[spk] = f
            if known.count > 1 { two[spk] = known }
        }
        var seconds: [String: Double] = [:]
        for t in turns { if let l = by[t.speaker] { seconds[l, default: 0] += t.end - t.start } }
        for (_, ls) in two { for l in ls where seconds[l] == nil { seconds[l] = 0 } }
        let langs = seconds.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.map { $0.key }
        return Plan(bySpeaker: by, languages: langs)
    }

    /// Wörter aus dem Text eines Abschnitts (ohne Zeitstempel je Wort): gleichmäßig nach Zeichenzahl verteilt
    public static func spread(_ text: String, _ start: Double, _ end: Double) -> [Align.Word] {
        let ws = text.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        if ws.isEmpty || end <= start { return [] }
        let total = Double(ws.reduce(0) { $0 + $1.count + 1 })
        var pos = 0.0
        return ws.map { w in
            let a = start + (end - start) * pos / total
            pos += Double(w.count + 1)
            return Align.Word(w, a, start + (end - start) * (pos - 1) / total)
        }
    }

    /// Wörter im Zeitraum [start, end) (nach Wortmitte) durch `neu` ersetzen, zeitlich geordnet
    public static func replace(_ words: [Align.Word], _ start: Double, _ end: Double, with neu: [Align.Word]) -> [Align.Word] {
        let keep = words.filter { let m = ($0.start + $0.end) / 2; return m < start || m >= end }
        return (keep + neu).sorted { $0.start < $1.start }
    }
}
