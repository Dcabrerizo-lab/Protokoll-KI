import Foundation

/// Kurzfassung für Gäste in ihrer Sprache, wortgleich mit Android (engine/GuestSummary.kt) und PC (pkpc/gaeste.py):
/// aus dem fertigen deutschen Protokoll Kernpunkte, Beschlüsse und Aufgaben, Zeile für Zeile übersetzt und geprüft
/// (Zahlen vollständig, keine neuen Namen, nicht auf Deutsch geblieben). Verantwortliche und Fristen bleiben unverändert.
public enum GuestSummary {
    public static let KIND = "gaeste"
    public static let COMPACT_SET = "kompakt"
    public static let MAX_KEY_POINTS = 5, MAX_DECISIONS = 5

    public struct Words { public let title, keyPoints, decisions, tasks, owner, due, open, native, notice: String }

    public static func words(_ lang: String) -> Words? {
        guard let w = Prompts.GUEST_WORDS[lang], w.count == 9 else { return nil }
        return Words(title: w[0], keyPoints: w[1], decisions: w[2], tasks: w[3], owner: w[4], due: w[5], open: w[6], native: w[7], notice: w[8])
    }

    public static func offered(_ code: String) -> Bool { Prompts.GUEST_RELIABLE.contains(code) || Prompts.GUEST_LESS_ACCURATE.contains(code) }
    public static func accurate(_ code: String, compact: Bool = false) -> Bool { !compact && Prompts.GUEST_RELIABLE.contains(code) }
    public static func compactModel(_ name: String) -> Bool { name.lowercased().contains("qwen2.5-1.5b") }
    /// alle angebotenen Sprachen (für die Auswahl von Hand)
    public static var all: [String] { Prompts.GUEST_RELIABLE + Prompts.GUEST_LESS_ACCURATE }

    public static func code(_ c: String) -> String {
        String(c.lowercased().replacingOccurrences(of: "_", with: "-").split(separator: "-", omittingEmptySubsequences: false).first ?? "")
    }

    /// Sprachen der Gäste: Protokoll auf Deutsch, gesprochen (auch) in anderen angebotenen Sprachen
    public static func languages(_ m: Meeting) -> [String] {
        let lang = code(m.language).isEmpty ? "de" : code(m.language)
        let german = m.protocolLanguage == "de" || (m.protocolLanguage.isEmpty && (lang == "de" || lang == "auto"))
        if !german { return [] }
        var out: [String] = []
        for c in m.spokenLanguages + [m.language] {
            let x = code(c)
            if !x.isEmpty && x != "de" && offered(x) && !out.contains(x) { out.append(x) }
        }
        return out
    }

    public static func missingLanguages(_ m: Meeting) -> [String] {
        languages(m).filter { l in !m.versions.contains { $0.kind == KIND && $0.lang == l } }
    }

    static let sentence = Re(#"(?<=[.!?])\s+"#)

    /// Deutsche Zeilen zum Übersetzen: K = Kernpunkte, B = Beschlüsse, A = Aufgaben
    public static func lines(_ m: Meeting) -> [(String, String)] {
        let s = m.summary
        var key: [String] = []
        let ov = sentence.split(s.overview.trimmingCharacters(in: .whitespacesAndNewlines)).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        for x in Array(ov.prefix(2)) + s.topics.flatMap({ $0.points.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) } }) {
            if !x.isEmpty && !key.contains(x) && key.count < MAX_KEY_POINTS { key.append(x) }
        }
        var out = key.enumerated().map { ("K\($0.offset + 1)", $0.element) }
        let dec = s.decisions.filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }.prefix(MAX_DECISIONS)
        for (i, d) in dec.enumerated() { out.append(("B\(i + 1)", d.trimmingCharacters(in: .whitespacesAndNewlines))) }
        for (i, t) in m.tasks.enumerated() { out.append(("A\(i + 1)", t.text.trimmingCharacters(in: .whitespacesAndNewlines))) }
        return out
    }

    public static func languageName(_ code: String) -> String { Prompts.LANGUAGE_NAMES[code] ?? code }

    public static func translatePrompt(_ batch: [(String, String)], _ source: String, _ target: String) -> (String, String) {
        let text = batch.map { "\($0.0): \($0.1)" }.joined(separator: "\n")
        return (Prompts.TRANSLATE_SYSTEM, pyFormat(Prompts.TRANSLATE_PROMPT, [languageName(source), languageName(target), text]))
    }

    public static func prompt(_ m: Meeting, _ lang: String) -> (String, String) { translatePrompt(lines(m), "de", lang) }

    static let lineId = Re(#"^\s*[*_]{0,2}\s*([A-Z]+[0-9]*(?:\.[0-9]+)?)\s*[*_]{0,2}\s*[:：]\s*(.*)$"#)

    public static func parseTranslation(_ raw: String, _ expected: [String]) -> [(String, String)] {
        let want = Set(expected)
        var out: [(String, String)] = []
        for line in raw.components(separatedBy: "\n") {
            guard let mt = lineId.search(line), mt.utf16Range.location == 0 else { continue }
            let id = mt.group(1) ?? "", text = (mt.group(2) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if want.contains(id) && !out.contains(where: { $0.0 == id }) && !text.isEmpty { out.append((id, text)) }
        }
        return out
    }

    static let titleName = Re(#"(?<![^\W\d_])(?:Frau|Herrn?|Mrs?\.?|Ms\.?|Dr\.|Prof\.)\s+(?:Dr\.\s+)?([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)"#)
    static let numberRe = Re("[0-9]+")
    static let srcWord = Re(#"[^\W_]+"#)

    static func known(_ name: String, _ words: Set<String>) -> Bool {
        let n = name.lowercased()
        return words.contains(n) || (n.hasSuffix("s") && words.contains(String(n.dropLast()))) || n.split(separator: "-", omittingEmptySubsequences: false).allSatisfy { words.contains(String($0)) }
    }

    /// Übersetzte Zeile: keine neuen Namen mit Anrede, keine neuen Zahlen
    public static func checkTranslatedLine(_ src: String, _ dst: String) -> Bool {
        let words = Set(srcWord.findall(src).map { $0.lowercased() })
        let nums = Set(numberRe.findall(src).filter { $0.count <= 9 }.compactMap { Int($0) })
        for mt in titleName.finditer(dst) where !known(mt.group(1) ?? "", words) { return false }
        return numberRe.findall(dst).filter { $0.count <= 9 }.allSatisfy { nums.contains(Int($0)!) || Int($0)! <= 12 }
    }

    static let letters = Re(#"[^\W\d_]+"#)
    static let dateRe = Re(#"[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{4}"#)
    static let german: Set<String> = ["und", "der", "das", "ist", "sind", "wird", "werden", "wurde", "wurden", "nicht", "fehlen", "fehlt",
        "für", "mit", "auf", "dem", "eine", "einen", "einer", "sich", "auch", "zum", "zur", "vom", "beim", "über", "soll",
        "sollen", "muss", "bitte", "noch", "aus"]
    static let notName: Set<String> = ["frau", "herr", "herrn", "pani", "pan", "pana", "bey", "hanım", "hanim", "mr", "mrs", "ms",
        "dr", "prof", "offen", "person", "alle", "team", "gemeinsam", "all", "everyone", "sprecher", "sprecherin", "unklar",
        "unbekannt", "niemand"]

    public static func germanWords(_ text: String) -> Int { letters.findall(text.lowercased()).filter { german.contains($0) }.count }

    static func hasNumber(_ n: String, _ text: String) -> Bool { Re("(?<![0-9])\(n)(?![0-9])").matches(text) }

    public static func accept(_ src: String, _ dst: String) -> Bool {
        let d = dst.trimmingCharacters(in: .whitespacesAndNewlines)
        if d.isEmpty || !checkTranslatedLine(src, d) { return false }
        if numberRe.findall(src).contains(where: { !hasNumber($0, d) }) { return false }
        if germanWords(d) >= 2 { return false }
        return !(d.lowercased() == src.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() && letters.findall(src).count >= 2)
    }

    static func stripMarks(_ s: String) -> String {
        var x = Substring(s.trimmingCharacters(in: .whitespacesAndNewlines))
        while let f = x.first, f == "*" || f == "_" { x = x.dropFirst() }
        while let l = x.last, l == "*" || l == "_" { x = x.dropLast() }
        return x.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Antwort des Modells → geprüfte Zeilen je Kennung
    public static func take(_ raw: String, _ todo: [(String, String)]) -> [String: String] {
        let src = Dictionary(todo, uniquingKeysWith: { a, _ in a })
        var out: [String: String] = [:]
        for (k, v) in parseTranslation(raw, todo.map { $0.0 }) {
            let x = stripMarks(v)
            if accept(src[k] ?? "", x) { out[k] = x }
        }
        return out
    }

    public static func required(_ m: Meeting) -> [String] {
        var out: [String] = []
        func add(_ s: String) { if !out.contains(s) { out.append(s) } }
        for t in m.tasks {
            for w in letters.findall(t.owner) where w.count >= 3 && !notName.contains(w.lowercased()) { add(w) }
            for d in dateRe.findall(t.due) { add(d) }
            for n in numberRe.findall(t.text) { add(n) }
        }
        return out
    }

    public static func missing(_ text: String, _ req: [String]) -> [String] {
        let low = text.lowercased()
        return req.filter { r in r.allSatisfy({ $0.isASCII && $0.isNumber }) ? !hasNumber(r, text) : !low.contains(r.lowercased()) }
    }

    public static func body(_ m: Meeting, _ lang: String, _ tr: [String: String]) -> String {
        guard let w = words(lang) else { return "" }
        let keys = lines(m).map { $0.0 }
        var parts: [String] = []
        let kp = keys.filter { $0.hasPrefix("K") }.compactMap { tr[$0] }
        if !kp.isEmpty { parts.append("## \(w.keyPoints)\n" + kp.map { "- \($0)" }.joined(separator: "\n")) }
        let dec = keys.filter { $0.hasPrefix("B") }.compactMap { tr[$0] }
        if !dec.isEmpty { parts.append("## \(w.decisions)\n" + dec.map { "- \($0)" }.joined(separator: "\n")) }
        if !m.tasks.isEmpty {
            func v(_ s: String) -> String {
                let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
                return t.isEmpty || t.lowercased() == "offen" ? w.open : t
            }
            parts.append("## \(w.tasks)\n" + m.tasks.enumerated().map { i, t in
                "- \(tr["A\(i + 1)"] ?? t.text.trimmingCharacters(in: .whitespacesAndNewlines)) – \(w.owner): \(v(t.owner)), \(w.due): \(v(t.due))"
            }.joined(separator: "\n"))
        }
        return parts.joined(separator: "\n\n")
    }

    public static func compose(_ m: Meeting, _ lang: String, _ body: String) -> String {
        guard let w = words(lang) else { return body }
        let title = m.title.trimmingCharacters(in: .whitespacesAndNewlines)
        return "# \(w.title): \(title.isEmpty ? "Besprechung" : title)\n\n⚠ \(w.notice)\n⚠ \(Prompts.GUEST_NOTICE_DE)\n\n" + body.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func heading(_ lang: String) -> String { words(lang).map { "\($0.title) · \($0.native)" } ?? lang }

    /// Kurzfassung erzeugen. `complete(system, user, maxTokens, temperature)` ruft das Sprachmodell; nil, wenn nichts entsteht.
    public static func generate(_ m: Meeting, _ lang: String, contextSize: Int, modelName: String, nowMs: Int64,
                                complete: (String, String, Int, Float) throws -> String) rethrows -> MeetingVersion? {
        if !offered(lang) { return nil }
        let src = lines(m)
        var tr: [String: String] = [:]
        for temp: Float in [0.1, 0.0] {
            let todo = src.filter { tr[$0.0] == nil }
            if todo.isEmpty { break }
            let (system, user) = translatePrompt(todo, "de", lang)
            let chars = todo.reduce(0) { $0 + $1.1.count }
            let raw = try complete(system, user, min(max(256, contextSize / 2), chars / 2 + 300), temp)
            tr.merge(take(raw, todo)) { a, _ in a }
        }
        if m.tasks.isEmpty && !tr.keys.contains(where: { $0.hasPrefix("K") }) { return nil }
        return MeetingVersion(kind: KIND, lang: lang, text: compose(m, lang, body(m, lang, tr)), createdAt: nowMs, model: modelName)
    }
}
