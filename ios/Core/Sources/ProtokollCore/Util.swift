import Foundation

// Hilfen, damit die Swift-Fassung genau wie die Python-/Kotlin-Fassung rechnet: reguläre Ausdrücke wie Pythons `re`
// (auf Unicode-Zeichen statt UTF-16), Längen und Schnitte in Unicode-Zeichen (Python zählt Codepunkte), printf wie `%`.

public final class Re: @unchecked Sendable {
    public let rx: NSRegularExpression

    public init(_ pattern: String, ignoreCase: Bool = false) {
        var opts: NSRegularExpression.Options = []
        if ignoreCase { opts.insert(.caseInsensitive) }
        // swiftlint:disable:next force_try
        rx = try! NSRegularExpression(pattern: pattern, options: opts)
    }

    public struct Match {
        public let ns: NSString
        public let r: NSTextCheckingResult
        public func group(_ i: Int = 0) -> String? {
            guard i < r.numberOfRanges else { return nil }
            let rg = r.range(at: i)
            return rg.location == NSNotFound ? nil : ns.substring(with: rg)
        }
        /// Anfang/Ende in Unicode-Zeichen (wie Python), nicht UTF-16
        public func start(_ i: Int = 0) -> Int { scalarOffset(ns, r.range(at: i).location) }
        public func end(_ i: Int = 0) -> Int { scalarOffset(ns, r.range(at: i).location + r.range(at: i).length) }
        public var utf16Range: NSRange { r.range }
    }

    public func search(_ s: String) -> Match? {
        let ns = s as NSString
        guard let r = rx.firstMatch(in: s, range: NSRange(location: 0, length: ns.length)) else { return nil }
        return Match(ns: ns, r: r)
    }

    public func matches(_ s: String) -> Bool { search(s) != nil }

    public func fullMatch(_ s: String) -> Bool {
        let ns = s as NSString
        guard let r = rx.firstMatch(in: s, options: [.anchored], range: NSRange(location: 0, length: ns.length)) else { return false }
        return r.range.length == ns.length
    }

    public func finditer(_ s: String) -> [Match] {
        let ns = s as NSString
        return rx.matches(in: s, range: NSRange(location: 0, length: ns.length)).map { Match(ns: ns, r: $0) }
    }

    public func findall(_ s: String) -> [String] { finditer(s).compactMap { $0.group(0) } }

    public func sub(_ s: String, _ repl: (Match) -> String) -> String {
        let ns = s as NSString
        var out = ""
        var pos = 0
        for r in rx.matches(in: s, range: NSRange(location: 0, length: ns.length)) {
            out += ns.substring(with: NSRange(location: pos, length: r.range.location - pos))
            out += repl(Match(ns: ns, r: r))
            pos = r.range.location + r.range.length
        }
        out += ns.substring(from: pos)
        return out
    }

    /// Ersetzung mit Vorlage wie Python (\1, \g<1>)
    public func sub(_ s: String, _ template: String) -> String {
        sub(s) { m in
            var out = ""
            var it = Array(template)
            var i = 0
            while i < it.count {
                if it[i] == "\\", i + 1 < it.count, let d = it[i + 1].wholeNumberValue {
                    out += m.group(d) ?? ""
                    i += 2
                } else {
                    out.append(it[i]); i += 1
                }
            }
            it.removeAll()
            return out
        }
    }

    public func split(_ s: String) -> [String] {
        let ns = s as NSString
        var out: [String] = []
        var pos = 0
        for r in rx.matches(in: s, range: NSRange(location: 0, length: ns.length)) {
            out.append(ns.substring(with: NSRange(location: pos, length: r.range.location - pos)))
            pos = r.range.location + r.range.length
        }
        out.append(ns.substring(from: pos))
        return out
    }
}

func scalarOffset(_ ns: NSString, _ utf16: Int) -> Int {
    let s = ns.substring(to: utf16)
    return s.unicodeScalars.count
}

public extension String {
    /// Länge in Unicode-Zeichen (wie Python len)
    var plen: Int { unicodeScalars.count }

    /// Schnitt wie Python s[a:b] (Unicode-Zeichen, negative Indizes vom Ende)
    func pslice(_ a: Int? = nil, _ b: Int? = nil) -> String {
        let sc = Array(unicodeScalars)
        let n = sc.count
        func norm(_ x: Int?, _ d: Int) -> Int {
            guard var v = x else { return d }
            if v < 0 { v += n }
            return Swift.min(Swift.max(v, 0), n)
        }
        let lo = norm(a, 0), hi = norm(b, n)
        if lo >= hi { return "" }
        var out = String.UnicodeScalarView()
        out.append(contentsOf: sc[lo..<hi])
        return String(out)
    }

    /// Python str.strip() ohne Argument: Leerraum an beiden Enden
    var pstrip: String { trimmingCharacters(in: .whitespacesAndNewlines) }

    func prstrip(_ chars: String) -> String {
        var sc = Array(unicodeScalars)
        let set = Set(chars.unicodeScalars)
        while let l = sc.last, set.contains(l) { sc.removeLast() }
        var v = String.UnicodeScalarView(); v.append(contentsOf: sc); return String(v)
    }

    func plstrip(_ chars: String) -> String {
        var sc = Array(unicodeScalars)[...]
        let set = Set(chars.unicodeScalars)
        while let f = sc.first, set.contains(f) { sc.removeFirst() }
        var v = String.UnicodeScalarView(); v.append(contentsOf: sc); return String(v)
    }

    func pstrip(_ chars: String) -> String { plstrip(chars).prstrip(chars) }

    /// Python str.rstrip() ohne Argument
    var prstripWS: String {
        var sc = Array(unicodeScalars)
        while let l = sc.last, l.properties.isWhitespace { sc.removeLast() }
        var v = String.UnicodeScalarView(); v.append(contentsOf: sc); return String(v)
    }

    /// Python str.rfind
    func prfind(_ sub: String) -> Int {
        guard let r = range(of: sub, options: .backwards) else { return -1 }
        return self[..<r.lowerBound].unicodeScalars.count
    }

    func pfind(_ sub: String) -> Int {
        guard let r = range(of: sub) else { return -1 }
        return self[..<r.lowerBound].unicodeScalars.count
    }

    /// Python str.split(" ") (genau ein Leerzeichen, leere Teile bleiben)
    func psplitSpace() -> [String] { components(separatedBy: " ") }

    /// Python str.split() ohne Argument
    func psplitWS() -> [String] {
        split(whereSeparator: { $0.isWhitespace }).map(String.init)
    }

    var plower: String { lowercased() }
}

public extension Unicode.Scalar {
    /// Python str.isalnum() für ein Zeichen
    var isAlnum: Bool { properties.isAlphabetic || properties.numericType != nil }
    var isDigitP: Bool { properties.numericType == .decimal }
    var isUpperP: Bool { properties.isUppercase }
    var isLowerP: Bool { properties.isLowercase }
}

/// printf-Ersatz für Pythons `%` mit %s, %d und %%
public func pyFormat(_ template: String, _ args: [CustomStringConvertible]) -> String {
    var out = ""
    var i = template.startIndex
    var k = 0
    while i < template.endIndex {
        let c = template[i]
        if c == "%" {
            let n = template.index(after: i)
            if n < template.endIndex {
                let f = template[n]
                if f == "%" { out.append("%"); i = template.index(after: n); continue }
                if f == "s" || f == "d" {
                    out += k < args.count ? args[k].description : ""
                    k += 1
                    i = template.index(after: n)
                    continue
                }
            }
        }
        out.append(c)
        i = template.index(after: i)
    }
    return out
}

extension Array {
    subscript(safe i: Int) -> Element? { i >= 0 && i < count ? self[i] : nil }
}

/// Reihenfolge erhalten, Doppelte (ohne Groß/Klein) entfernen
public func distinctCI(_ items: [String]) -> [String] {
    var seen = Set<String>(), out: [String] = []
    for s in items where !seen.contains(s.lowercased()) {
        seen.insert(s.lowercased()); out.append(s)
    }
    return out
}

/// Kleiner threadsicherer Zwischenspeicher (wie functools.lru_cache, mit Obergrenze: danach geleert)
final class Memo<K: Hashable, V>: @unchecked Sendable {
    private var store: [K: V] = [:]
    private let lock = NSLock()
    private let limit: Int
    init(_ limit: Int = 65536) { self.limit = limit }
    func get(_ k: K, _ make: () -> V) -> V {
        lock.lock()
        if let v = store[k] { lock.unlock(); return v }
        lock.unlock()
        let v = make()
        lock.lock()
        if store.count >= limit { store.removeAll(keepingCapacity: true) }
        store[k] = v
        lock.unlock()
        return v
    }
}

/// Dateiname aus einem Titel, genau wie am PC (pkpc.export.sanitize_file_name) und in Android
/// (ExportContent.sanitizeFileName): verbotene Zeichen und Steuerzeichen → „_“, Leerraum zusammengefasst, höchstens
/// 80 Zeichen und 180 Bytes, unter Windows reservierte Namen mit „_“. Vorher ersetzte das iPhone durch „-“ und ließ
/// Steuerzeichen stehen (Abschlussprüfung 12.12., P2026-12-23).
public enum FileName {
    static let reserved: Set<String> = {
        var r: Set<String> = ["CON", "PRN", "AUX", "NUL"]
        for i in 1...9 { r.insert("COM\(i)"); r.insert("LPT\(i)") }
        return r
    }()

    public static func sanitize(_ title: String) -> String {
        let bad = Set("\\/:*?\"<>|".unicodeScalars)
        var v = String.UnicodeScalarView()
        for u in title.unicodeScalars { v.append(bad.contains(u) || u.value < 0x20 ? "_" : u) }
        var c = String(v).split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
        c = c.trimmingCharacters(in: CharacterSet(charactersIn: "._ "))
        func trimEnd(_ s: inout String) { while s.hasSuffix(".") || s.hasSuffix(" ") { s.removeLast() } }
        if c.unicodeScalars.count > 80 {
            c = String(String.UnicodeScalarView(c.unicodeScalars.prefix(80))).trimmingCharacters(in: .whitespaces)
        }
        trimEnd(&c)
        if reserved.contains((c.components(separatedBy: ".").first ?? "").uppercased()) { c += "_" }
        while c.utf8.count > 180 { c.removeLast(); trimEnd(&c) }
        return c.isEmpty ? "Protokoll" : c
    }
}
