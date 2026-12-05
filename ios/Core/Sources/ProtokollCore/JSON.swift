import Foundation

/// Kleiner, strenger JSON-Leser mit Typen wie Pythons json.loads (int/float/bool getrennt), damit die Antworten des
/// Sprachmodells auf iPhone und Linux-Tests genau wie im PC-Programm ausgewertet werden.
public indirect enum JValue: Equatable, Sendable {
    case null
    case bool(Bool)
    case int(String)
    case float(Double)
    case string(String)
    case array([JValue])
    case object([String: JValue])

    public subscript(_ key: String) -> JValue? {
        if case .object(let o) = self { return o[key] }
        return nil
    }

    public var isNull: Bool { if case .null = self { return true }; return false }

    /// Python bool(x)
    public var truthy: Bool {
        switch self {
        case .null: return false
        case .bool(let b): return b
        case .int(let s): return !(Int(s) == 0 || s == "-0")
        case .float(let d): return d != 0
        case .string(let s): return !s.isEmpty
        case .array(let a): return !a.isEmpty
        case .object(let o): return !o.isEmpty
        }
    }

    /// Python str(x)
    public var pyStr: String {
        switch self {
        case .null: return "None"
        case .bool(let b): return b ? "True" : "False"
        case .int(let s): return s.hasPrefix("-0") && Int(s) == 0 ? "0" : (Int(s).map { String($0) } ?? s)
        case .float(let d): return JValue.pyFloat(d)
        case .string(let s): return s
        case .array(let a): return "[" + a.map { $0.pyRepr }.joined(separator: ", ") + "]"
        case .object(let o): return "{" + o.map { "'\($0.key)': \($0.value.pyRepr)" }.joined(separator: ", ") + "}"
        }
    }

    var pyRepr: String {
        if case .string(let s) = self { return "'" + s + "'" }
        return pyStr
    }

    static func pyFloat(_ d: Double) -> String {
        if d.isNaN { return "nan" }
        if d.isInfinite { return d > 0 ? "inf" : "-inf" }
        var s = "\(d)"
        if s.contains("e") {
            // Swift: 1e+16 / 1e-05 wie Python
            return s
        }
        if !s.contains(".") { s += ".0" }
        return s
    }

    public static func parse(_ text: String) -> JValue? {
        var p = Parser(Array(text.unicodeScalars))
        p.ws()
        guard let v = p.value() else { return nil }
        p.ws()
        return p.i == p.s.count ? v : nil
    }

    struct Parser {
        let s: [Unicode.Scalar]
        var i = 0
        init(_ s: [Unicode.Scalar]) { self.s = s }

        mutating func ws() {
            while i < s.count, s[i] == " " || s[i] == "\t" || s[i] == "\n" || s[i] == "\r" { i += 1 }
        }

        mutating func lit(_ w: String) -> Bool {
            let u = Array(w.unicodeScalars)
            guard i + u.count <= s.count, Array(s[i..<i + u.count]) == u else { return false }
            i += u.count
            return true
        }

        mutating func value() -> JValue? {
            guard i < s.count else { return nil }
            switch s[i] {
            case "{":
                i += 1; ws()
                var o: [String: JValue] = [:]
                if i < s.count, s[i] == "}" { i += 1; return .object(o) }
                while true {
                    ws()
                    guard i < s.count, s[i] == "\"", let k = string() else { return nil }
                    ws()
                    guard i < s.count, s[i] == ":" else { return nil }
                    i += 1; ws()
                    guard let v = value() else { return nil }
                    o[k] = v
                    ws()
                    guard i < s.count else { return nil }
                    if s[i] == "," { i += 1; continue }
                    if s[i] == "}" { i += 1; return .object(o) }
                    return nil
                }
            case "[":
                i += 1; ws()
                var a: [JValue] = []
                if i < s.count, s[i] == "]" { i += 1; return .array(a) }
                while true {
                    ws()
                    guard let v = value() else { return nil }
                    a.append(v)
                    ws()
                    guard i < s.count else { return nil }
                    if s[i] == "," { i += 1; continue }
                    if s[i] == "]" { i += 1; return .array(a) }
                    return nil
                }
            case "\"":
                return string().map { .string($0) }
            case "t": return lit("true") ? .bool(true) : nil
            case "f": return lit("false") ? .bool(false) : nil
            case "n": return lit("null") ? .null : nil
            case "N": return lit("NaN") ? .float(.nan) : nil
            case "I": return lit("Infinity") ? .float(.infinity) : nil
            default:
                return number()
            }
        }

        mutating func number() -> JValue? {
            let start = i
            if i < s.count, s[i] == "-" {
                i += 1
                if lit("Infinity") { return .float(-.infinity) }
            }
            guard i < s.count, ("0"..."9").contains(s[i]) else { return nil }
            if s[i] == "0" { i += 1 } else { while i < s.count, ("0"..."9").contains(s[i]) { i += 1 } }
            var isFloat = false
            if i < s.count, s[i] == ".", i + 1 < s.count, ("0"..."9").contains(s[i + 1]) {
                isFloat = true; i += 1
                while i < s.count, ("0"..."9").contains(s[i]) { i += 1 }
            }
            if i < s.count, s[i] == "e" || s[i] == "E" {
                var j = i + 1
                if j < s.count, s[j] == "+" || s[j] == "-" { j += 1 }
                if j < s.count, ("0"..."9").contains(s[j]) {
                    isFloat = true; i = j
                    while i < s.count, ("0"..."9").contains(s[i]) { i += 1 }
                }
            }
            var v = String.UnicodeScalarView(); v.append(contentsOf: s[start..<i])
            let t = String(v)
            return isFloat ? Double(t).map { .float($0) } : .int(t)
        }

        mutating func string() -> String? {
            i += 1
            var out = String.UnicodeScalarView()
            while i < s.count {
                let c = s[i]
                if c == "\"" { i += 1; return String(out) }
                if c.value < 0x20 { return nil }                 // wie Python (strict)
                if c == "\\" {
                    guard i + 1 < s.count else { return nil }
                    let e = s[i + 1]
                    i += 2
                    switch e {
                    case "\"": out.append("\"")
                    case "\\": out.append("\\")
                    case "/": out.append("/")
                    case "b": out.append("\u{8}")
                    case "f": out.append("\u{c}")
                    case "n": out.append("\n")
                    case "r": out.append("\r")
                    case "t": out.append("\t")
                    case "u":
                        guard let hi = hex4() else { return nil }
                        if (0xD800..<0xDC00).contains(hi), i + 1 < s.count, s[i] == "\\", s[i + 1] == "u" {
                            let save = i
                            i += 2
                            if let lo = hex4(), (0xDC00..<0xE000).contains(lo) {
                                out.append(Unicode.Scalar(0x10000 + ((hi - 0xD800) << 10) + (lo - 0xDC00))!)
                            } else {
                                i = save
                                out.append("\u{FFFD}")
                            }
                        } else if let u = Unicode.Scalar(hi) {
                            out.append(u)
                        } else {
                            out.append("\u{FFFD}")
                        }
                    default: return nil
                    }
                    continue
                }
                out.append(c)
                i += 1
            }
            return nil
        }

        mutating func hex4() -> UInt32? {
            guard i + 4 <= s.count else { return nil }
            var v: UInt32 = 0
            for k in 0..<4 {
                guard let d = Int(String(s[i + k]), radix: 16) else { return nil }
                v = v * 16 + UInt32(d)
            }
            i += 4
            return v
        }
    }
}

// MARK: Schreiben und Codable (für Teameinträge und lokale Speicherung)

public extension JValue {
    static func num(_ i: Int) -> JValue { .int(String(i)) }
    static func num(_ i: Int64) -> JValue { .int(String(i)) }

    var stringValue: String? { if case .string(let s) = self { return s }; return nil }
    var intValue: Int? {
        switch self {
        case .int(let s): return Int(s)
        case .float(let d): return d.isFinite ? Int(d) : nil
        default: return nil
        }
    }
    var boolValue: Bool? { if case .bool(let b) = self { return b }; return nil }
    var arrayValue: [JValue]? { if case .array(let a) = self { return a }; return nil }
    var objectValue: [String: JValue]? { if case .object(let o) = self { return o }; return nil }

    /// Kompaktes JSON (UTF-8 direkt, wie json.dumps(ensure_ascii=False, separators=(",", ":"))), Schlüssel sortiert
    var jsonText: String {
        switch self {
        case .null: return "null"
        case .bool(let b): return b ? "true" : "false"
        case .int(let s): return s
        case .float(let d):
            if d.isNaN { return "NaN" }
            if d.isInfinite { return d > 0 ? "Infinity" : "-Infinity" }
            return JValue.pyFloat(d)
        case .string(let s): return JValue.quote(s)
        case .array(let a): return "[" + a.map { $0.jsonText }.joined(separator: ",") + "]"
        case .object(let o):
            return "{" + o.keys.sorted().map { JValue.quote($0) + ":" + o[$0]!.jsonText }.joined(separator: ",") + "}"
        }
    }

    static func quote(_ s: String) -> String {
        var out = "\""
        for c in s.unicodeScalars {
            switch c {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            case "\u{8}": out += "\\b"
            case "\u{c}": out += "\\f"
            default:
                if c.value < 0x20 { out += String(format: "\\u%04x", c.value) } else { out.unicodeScalars.append(c) }
            }
        }
        return out + "\""
    }
}

extension JValue: Codable {
    public init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null }
        else if let b = try? c.decode(Bool.self) { self = .bool(b) }
        else if let i = try? c.decode(Int64.self) { self = .int(String(i)) }
        else if let d = try? c.decode(Double.self) { self = .float(d) }
        else if let s = try? c.decode(String.self) { self = .string(s) }
        else if let a = try? c.decode([JValue].self) { self = .array(a) }
        else { self = .object(try c.decode([String: JValue].self)) }
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .null: try c.encodeNil()
        case .bool(let b): try c.encode(b)
        case .int(let s): if let i = Int64(s) { try c.encode(i) } else { try c.encode(Double(s) ?? 0) }
        case .float(let d): try c.encode(d)
        case .string(let s): try c.encode(s)
        case .array(let a): try c.encode(a)
        case .object(let o): try c.encode(o)
        }
    }
}
