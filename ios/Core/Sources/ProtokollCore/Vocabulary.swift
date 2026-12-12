import Foundation

/// Eigenes Wörterbuch und Branchen-Wortschatz: phonetische Korrektur des Transkripts
/// (Port von pkpc/vocabulary.py bzw. engine/Vocabulary.kt, muss gleich arbeiten).
public enum Vocabulary {
    static let word = Re(#"[^\W_][\w'’-]*"#)
    static let nonAlnum = Re(#"[\W_]+"#)

    static let protected: Set<String> = [
        "aber", "alle", "also", "auch", "dann", "dass", "denn", "dies", "diese", "dieser", "doch",
        "eine", "einen", "einer", "haben", "heute", "hier", "jetzt", "kann", "können", "machen",
        "mehr", "noch", "oder", "schon", "sein", "sind", "unser", "wenn", "werden", "wieder", "wird",
        "woche", "morgen", "gerne", "genau", "danke", "bitte", "termin", "frage", "fragen", "gut",
        "mache", "habe", "hatte", "würde", "sollte", "müssen", "nicht", "nichts", "etwas", "ganz",
    ]

    static let noJoin: Set<String> = [
        "ab", "alle", "am", "an", "ans", "auch", "auf", "aus", "bei", "beim", "bis", "da", "das", "dem", "den",
        "der", "des", "die", "dort", "durch", "ein", "eine", "einen", "frei", "für", "ganz", "gegen", "gleich",
        "gut", "her", "hier", "hin", "hinter", "im", "in", "ins", "jetzt", "kein", "mehr", "mit", "nach", "neben",
        "neu", "nicht", "noch", "nur", "oder", "ohne", "schon", "sehr", "selbst", "so", "teil", "über", "um",
        "und", "unter", "viel", "voll", "vom", "von", "vor", "weiter", "wenig", "wie", "wieder", "zu", "zum",
        "zur", "zwischen",
    ]

    static let inflection = ["innen", "ern", "nen", "en", "er", "es", "em", "in", "e", "n", "s"]
    static let adjEnd = ["e", "en", "es", "em"]

    static let NO = 0, PLAIN = 1, GENITIVE = 2

    // MARK: Grundfunktionen

    static func words(_ s: String) -> [String] { word.findall(s) }

    public static func cleanTerms(_ terms: [String]) -> [String] {
        var seen = Set<String>(), out: [String] = []
        for raw in terms {
            let t = raw.pstrip
            if t.plen >= 2 && !seen.contains(t.lowercased()) {
                seen.insert(t.lowercased()); out.append(t)
            }
        }
        return out
    }

    static let normMemo = Memo<String, String>(), flatMemo = Memo<String, String>(), codeMemo = Memo<String, String>()
    static let stemMemo = Memo<String, Set<String>>(), entryMemo = Memo<[String], [Entry]>(16)

    public static func norm(_ s: String) -> String { normMemo.get(s) { normRaw(s) } }

    static func normRaw(_ s: String) -> String {
        var v = String.UnicodeScalarView()
        for c in s.lowercased().replacingOccurrences(of: "ß", with: "ss").unicodeScalars where c.isAlnum { v.append(c) }
        return String(v)
    }

    /// Normalform ohne Umlaute: "Hilfepläne" und "Hilfeplane" gleich
    public static func flat(_ s: String) -> String { flatMemo.get(s) { flatRaw(s) } }

    static func flatRaw(_ s: String) -> String {
        var v = String.UnicodeScalarView()
        for c in norm(s).unicodeScalars {
            switch c {
            case "ä": v.append("a")
            case "ö": v.append("o")
            case "ü": v.append("u")
            default: v.append(c)
            }
        }
        return String(v)
    }

    public static func levenshtein(_ a: String, _ b: String) -> Int {
        levenshtein(Array(a.unicodeScalars), Array(b.unicodeScalars))
    }

    static func levenshtein(_ a: [Unicode.Scalar], _ b: [Unicode.Scalar]) -> Int {
        if a == b { return 0 }
        if a.isEmpty { return b.count }
        if b.isEmpty { return a.count }
        var prev = Array(0...b.count)
        var cur = [Int](repeating: 0, count: b.count + 1)
        for i in 1...a.count {
            cur[0] = i
            for j in 1...b.count {
                let cost = a[i - 1] == b[j - 1] ? 0 : 1
                cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            swap(&prev, &cur)
        }
        return prev[b.count]
    }

    /// Editierdistanz, aber höchstens limit + 1
    struct LevKey: Hashable { let a: String, b: String, limit: Int }
    static let levMemo = Memo<LevKey, Int>(262144)

    public static func boundedLevenshtein(_ a: String, _ b: String, _ limit: Int) -> Int {
        levMemo.get(LevKey(a: a, b: b, limit: limit)) { boundedLevenshtein(Array(a.unicodeScalars), Array(b.unicodeScalars), limit) }
    }

    static func boundedLevenshtein(_ a: [Unicode.Scalar], _ b: [Unicode.Scalar], _ limit: Int) -> Int {
        if abs(a.count - b.count) > limit { return limit + 1 }
        if a == b { return 0 }
        if a.isEmpty || b.isEmpty { return max(a.count, b.count) }
        var prev = Array(0...b.count)
        var cur = [Int](repeating: 0, count: b.count + 1)
        for i in 1...a.count {
            cur[0] = i
            var best = i
            for j in 1...b.count {
                let cost = a[i - 1] == b[j - 1] ? 0 : 1
                cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if cur[j] < best { best = cur[j] }
            }
            if best > limit { return limit + 1 }
            swap(&prev, &cur)
        }
        return min(prev[b.count], limit + 1)
    }

    /// Kölner Phonetik
    public static func colognePhonetic(_ inp: String) -> String { codeMemo.get(inp) { cologneRaw(inp) } }

    static func cologneRaw(_ inp: String) -> String {
        var s: [Unicode.Scalar] = []
        for c in inp.lowercased().unicodeScalars {
            let m: Unicode.Scalar
            switch c {
            case "ä": m = "a"
            case "ö": m = "o"
            case "ü": m = "u"
            case "ß": m = "s"
            default: m = c
            }
            if m >= "a" && m <= "z" { s.append(m) }
        }
        if s.isEmpty { return "" }
        func isIn(_ c: Unicode.Scalar, _ set: String) -> Bool { set.unicodeScalars.contains(c) }
        var codes = ""
        for (i, c) in s.enumerated() {
            let prev: Unicode.Scalar = i > 0 ? s[i - 1] : " "
            let nxt: Unicode.Scalar = i < s.count - 1 ? s[i + 1] : " "
            let code: String
            if isIn(c, "aeijouy") { code = "0" }
            else if c == "h" { code = "" }
            else if c == "b" { code = "1" }
            else if c == "p" { code = nxt == "h" ? "3" : "1" }
            else if isIn(c, "dt") { code = isIn(nxt, "csz") ? "8" : "2" }
            else if isIn(c, "fvw") { code = "3" }
            else if isIn(c, "gkq") { code = "4" }
            else if c == "c" {
                if i == 0 { code = isIn(nxt, "ahkloqrux") ? "4" : "8" }
                else if isIn(prev, "sz") { code = "8" }
                else if isIn(nxt, "ahkoqux") { code = "4" }
                else { code = "8" }
            }
            else if c == "x" { code = isIn(prev, "ckq") ? "8" : "48" }
            else if c == "l" { code = "5" }
            else if isIn(c, "mn") { code = "6" }
            else if c == "r" { code = "7" }
            else if isIn(c, "sz") { code = "8" }
            else { code = "" }
            codes += code
        }
        var dedup: [Character] = []
        for ch in codes where dedup.last != ch { dedup.append(ch) }
        guard let first = dedup.first else { return "" }
        return String(first) + String(dedup.dropFirst().filter { $0 != "0" })
    }

    /// Wort und seine Formen ohne Beugungsendung (Stamm mindestens 4 Buchstaben)
    static func stems(_ w: String) -> Set<String> { stemMemo.get(w) { stemsRaw(w) } }

    static func stemsRaw(_ w: String) -> Set<String> {
        var out: Set<String> = [w]
        let n = w.plen
        for suf in inflection where w.hasSuffix(suf) && n - suf.plen >= 4 { out.insert(w.pslice(0, n - suf.plen)) }
        return out
    }

    // MARK: Einträge

    static let afterTitle = Re(#"(?<![\p{L}\p{N}_])(?:Frau|Herrn?)\s+(?:Dr\.\s+)?$"#)

    final class Entry {
        let term: String
        let words: Int
        let norm: String
        let normLen: Int
        let code: String
        let domain: Bool
        let termWords: [String]
        /// Enthält eine Abkürzung ("MVG-EKD", "HbA1c", "E-Akte")
        let abbreviation: Bool

        init(_ term: String, _ words: Int, _ norm: String, _ code: String, _ domain: Bool) {
            self.term = term; self.words = words; self.norm = norm; self.normLen = norm.plen; self.code = code; self.domain = domain
            termWords = Vocabulary.words(term)
            abbreviation = Vocabulary.nonAlnum.split(term).contains { p in !p.isEmpty && Vocabulary.isAbbrevPart(p) }
        }

        var joinable: Bool { words == 1 && normLen >= 6 }
    }

    static func isAbbrevPart(_ p: String) -> Bool {
        let sc = Array(p.unicodeScalars)
        return sc.count == 1 || sc.contains { $0.isDigitP } || sc.dropFirst().contains { $0.isUpperP }
    }

    final class Span {
        let text: String
        let start: Int       // UTF-16
        let end: Int
        let words: [String]
        let initial: Bool
        let norm: String
        let normLen: Int
        lazy var code: String = Vocabulary.colognePhonetic(text)
        lazy var stemSet: Set<String> = Vocabulary.stems(Vocabulary.flat(norm))

        init(_ text: String, _ start: Int, _ end: Int, _ words: [String], _ initial: Bool) {
            self.text = text; self.start = start; self.end = end; self.words = words; self.initial = initial
            norm = Vocabulary.norm(text); normLen = norm.plen
        }
    }

    static func entries(_ terms: [String], _ domain: Bool) -> [Entry] {
        entryMemo.get(terms + [domain ? "\u{1}d" : "\u{1}o"]) { entriesRaw(terms, domain) }
    }

    static func entriesRaw(_ terms: [String], _ domain: Bool) -> [Entry] {
        terms.compactMap { t in
            let w = words(t)
            return !w.isEmpty && t.plen >= 4 ? Entry(t, w.count, norm(t), colognePhonetic(t), domain) : nil
        }
    }

    // MARK: Abgleich

    static func fuzzy(_ code: String, _ n: String, _ e: Entry) -> Bool {
        let nl = n.plen
        if abs(nl - e.normLen) > 4 { return false }
        let dist = boundedLevenshtein(n, e.norm, 4)
        let ratio = Double(dist) / Double(max(nl, e.normLen, 1))
        if dist > 4 { return false }
        if e.domain {
            if e.abbreviation { return false }
            let ln = e.normLen
            if code == e.code { return (ln >= 5 && dist <= 1) || (ln >= 10 && ratio <= 0.25) }
            return (ln >= 9 && dist <= 1) || (ln >= 14 && ratio <= 0.15)
        }
        if code == e.code { return e.normLen < 5 ? dist <= 1 : ratio <= 0.4 }
        return e.normLen >= 8 && ratio <= 0.15
    }

    /// Ob die Wörter eine gebeugte Form des Begriffs sind
    static func inflected(_ words: [String], _ termWords: [String]) -> Bool {
        if termWords.count != words.count { return false }
        var found = false
        for (a, b) in zip(words, termWords) {
            let fa = flat(a), fb = flat(b)
            if fa == fb { continue }
            if stems(fa).isDisjoint(with: stems(fb)) { return false }
            found = true
        }
        return found
    }

    /// [long] enthält [short] als Teil eines anderen Kompositums
    static func otherCompound(_ long: String, _ short: String) -> Bool {
        if long.plen <= short.plen || !long.contains(short) { return false }
        return !long.hasPrefix(short) || long.plen - short.plen >= 3
    }

    static func adjectiveLike(_ w: String, _ initial: Bool) -> Bool {
        guard w.plen >= 3, let f = w.unicodeScalars.first else { return false }
        let lw = w.lowercased()
        return (f.isLowerP || initial) && adjEnd.contains { lw.hasSuffix($0) }
    }

    static func exactJoin(_ words: [String], _ target: String) -> Bool {
        let rest = words.dropFirst().map { flat($0) }.joined()
        let first = flat(words[0])
        if first + rest == target { return true }
        return adjEnd.contains { e in first.hasSuffix(e) && first.pslice(0, first.plen - e.plen) + rest == target }
    }

    /// Ob an [start] (UTF-16) ein Satz beginnt
    static func sentenceInitial(_ ns: NSString, _ start: Int) -> Bool {
        let before = ns.substring(to: start).prstripWS
        guard let l = before.unicodeScalars.last else { return true }
        return ".!?:".unicodeScalars.contains(l)
    }

    static func restFar(_ a: String, _ b: String) -> Bool {
        let lim = max(1, b.plen / 8)
        return boundedLevenshtein(a, b, lim) > lim
    }

    static func match(_ s: Span, _ e: Entry, _ known: Set<String>, _ forms: Set<String>) -> Int {
        let n = s.norm
        if n == e.norm {
            if s.text == e.term { return NO }
            if e.domain && s.text.plen == e.term.plen && s.text.pslice(1) == e.term.pslice(1) { return NO }
            return PLAIN
        }
        if abs(s.normLen - e.normLen) > 5 { return NO }
        if e.words == 1 && protected.contains(n) { return NO }
        if known.contains(n) { return NO }
        if e.domain && (Branchen.protectedNorms.contains(n) || inflected(s.words, e.termWords)) { return NO }
        if e.domain && s.words.count == 1 && !s.stemSet.isDisjoint(with: forms) { return NO }
        if e.domain && (otherCompound(n, e.norm) || otherCompound(e.norm, n)) { return NO }
        if e.domain && s.words.count == 1 && (e.term.unicodeScalars.first?.isUpperP ?? false) && adjectiveLike(s.text, false) {
            return NO
        }
        if e.domain && s.words.count > 1 {
            let tw = e.termWords
            if zip(s.words, tw).contains(where: { a, b in noJoin.contains(norm(b)) && norm(a) != norm(b) }) { return NO }
            let f0 = flat(s.words[0]), t0 = flat(tw[0])
            if f0 != t0 && !stems(f0).isDisjoint(with: stems(t0)) &&
                restFar(flat(s.words.dropFirst().joined()), flat(tw.dropFirst().joined())) {
                return NO
            }
        }
        if fuzzy(s.code, n, e) { return PLAIN }
        if n.hasSuffix("s") && !e.norm.hasSuffix("s") && s.normLen > 4 {
            let base = n.pslice(0, -1)
            if base == e.norm { return s.text.pslice(0, -1) != e.term ? GENITIVE : NO }
            if fuzzy(colognePhonetic(s.text.pslice(0, -1)), base, e) { return GENITIVE }
        }
        return NO
    }

    /// Getrennt erkanntes Kompositum ("Pflege Kasse") als Einwortbegriff
    static func joined(_ s: Span, _ e: Entry, _ forms: Set<String>) -> String? {
        let n = s.norm
        if abs(s.normLen - e.normLen) > 4 { return nil }
        if s.words.contains(where: { noJoin.contains(norm($0)) }) { return nil }
        if e.domain && adjectiveLike(s.words[0], s.initial) && !exactJoin(s.words, flat(e.norm)) { return nil }
        if n == e.norm { return e.term }
        if !e.domain || e.normLen < 10 || s.code != e.code { return nil }
        if Branchen.protectedNorms.contains(n) || inflected([n], [e.norm]) { return nil }
        if s.words.contains(where: { w in stems(flat(w)).contains { forms.contains($0) } }) { return nil }
        let dist = boundedLevenshtein(n, e.norm, 4)
        return dist <= 4 && Double(dist) / Double(max(s.normLen, e.normLen)) <= 0.2 ? e.term : nil
    }

    // MARK: SGB-Zahlen

    static let numberWords = ["eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun",
                              "zehn", "elf", "zwölf", "dreizehn", "vierzehn"]
    static let roman = ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII", "XIII", "XIV"]
    static let reSGB = Re(#"(?<![^\W_])(SGB|Sozialgesetzbuch)[ -]+(1[0-4]|[1-9]|"# + numberWords.joined(separator: "|") +
                          #")(?![^\W_])"#, ignoreCase: true)

    /// "SGB 11", "SGB elf" → "SGB XI"
    public static func sgbNumerals(_ text: String) -> String {
        reSGB.sub(text) { m in
            let v = m.group(2)!.lowercased()
            let n = Int(v) ?? ((numberWords.firstIndex(of: v) ?? 0) + 1)
            let book = m.group(1)!.lowercased() == "sgb" ? "SGB" : "Sozialgesetzbuch"
            return "\(book) \(roman[n - 1])"
        }
    }

    // MARK: Korrektur

    /// Eigene Begriffe ([own], Vorrang) und Branchen-Wortschatz ([domain], strengere Regeln), danach der zweite
    /// Schritt (Fachkorrektur) mit dem Branchen-Wortschatz.
    public static func correct(_ text: String, own: [String], domain: [String] = [], second: Bool = true) -> String {
        var out = correctFirst(text, own, domain)
        if !domain.isEmpty && second { out = Fachkorrektur.correct(out, domain, own) }
        return out
    }

    static let namePart = Re("[A-ZÄÖÜ][a-zäöüß]")

    /// Kann `term` ein Name sein (ein Wortteil groß-klein wie „Graf“, „de Vries“, „McDonald“; nicht „GMAV“)?
    static func nameLike(_ term: String) -> Bool { namePart.matches(term) }

    static func correctFirst(_ text: String, _ own: [String], _ domain: [String]) -> String {
        if text.pstrip.isEmpty || (own.isEmpty && domain.isEmpty) { return text }
        let src = domain.isEmpty ? text : sgbNumerals(text)
        let ownEntries = entries(own, false)
        let ownNorms = Set(ownEntries.map { $0.norm })
        let unsorted = ownEntries + entries(domain, true).filter { !ownNorms.contains($0.norm) }
        // stabil sortiert: eigene Begriffe vor Branchenbegriffen
        let entries = unsorted.enumerated().sorted { ($0.element.words, $1.offset) > ($1.element.words, $0.offset) }.map { $0.element }
        if entries.isEmpty { return src }
        // nach „Frau/Herr“ nur Namen einsetzen: kein Fachbegriff, auch nicht aus dem eigenen Wörterbuch („GMAV“)
        let domainNorms = Set(domain.map { norm($0) })
        let noName = Set(entries.filter { $0.domain || domainNorms.contains($0.norm) || !nameLike($0.term) }.map { ObjectIdentifier($0) })
        let known = Set(entries.map { $0.norm })
        var forms = Set<String>()
        if !domain.isEmpty { for e in entries { forms.formUnion(stems(flat(e.norm))) } }
        let ns = src as NSString
        let tokens = word.rx.matches(in: src, range: NSRange(location: 0, length: ns.length)).map { $0.range }
        var cache: [Int: Span?] = [:]
        let punct = Set(".,;:!?".unicodeScalars)

        func span(_ i: Int, _ n: Int) -> Span? {
            let key = i * 64 + n
            if let c = cache[key] { return c }
            let first = tokens[i], last = tokens[i + n - 1]
            let end = last.location + last.length
            let t = ns.substring(with: NSRange(location: first.location, length: end - first.location))
            var s: Span? = nil
            if !(n > 1 && t.unicodeScalars.contains(where: { punct.contains($0) })) {
                s = Span(t, first.location, end, tokens[i..<(i + n)].map { ns.substring(with: $0) }, sentenceInitial(ns, first.location))
            }
            cache[key] = .some(s)
            return s
        }

        var byLen: [Int: [Int]] = [:]
        for (idx, e) in entries.enumerated() { byLen[e.words * 4096 + e.normLen, default: []].append(idx) }
        var wordCounts: [Int] = []
        for e in entries where !wordCounts.contains(e.words) { wordCounts.append(e.words) }

        func candidates(_ words: Int, _ ln: Int, _ tol: Int, _ offset: Int, _ out: inout [Int]) {
            for x in (ln - tol)...(ln + tol) {
                for idx in byLen[words * 4096 + x] ?? [] where offset == 0 || entries[idx].joinable {
                    out.append(idx * 4 + offset)
                }
            }
        }

        var out = ""
        var pos = 0
        var i = 0
        while i < tokens.count {
            var used = 0, replacement = ""
            var pairs: [Int] = []
            for k in wordCounts {
                if i + k > tokens.count { continue }
                guard let s = span(i, k) else { continue }
                candidates(k, s.normLen, 5, 0, &pairs)
                if k == 1 {
                    for extra in 1...2 {
                        if i + 1 + extra > tokens.count { break }
                        guard let sj = span(i, 1 + extra) else { break }
                        candidates(1, sj.normLen, 4, extra, &pairs)
                    }
                }
            }
            let titled = afterTitle.rx.firstMatch(in: src, range: NSRange(location: max(0, tokens[i].location - 16), length: tokens[i].location - max(0, tokens[i].location - 16))) != nil
            for p in pairs.sorted() {
                let e = entries[p / 4]
                if titled && noName.contains(ObjectIdentifier(e)) { continue }   // nach „Frau/Herr“ steht ein Name, kein Fachbegriff
                let w = e.words + p % 4
                guard let s = span(i, w) else { continue }
                let r: String?
                if w == e.words {
                    let m = match(s, e, known, forms)
                    r = m == PLAIN ? e.term : m == GENITIVE ? e.term + "s" : nil
                } else {
                    r = joined(s, e, forms)
                }
                if let r {
                    used = w; replacement = r
                    break
                }
            }
            if used > 0, let s = span(i, used) {
                out += ns.substring(with: NSRange(location: pos, length: s.start - pos))
                out += replacement
                pos = s.end
                i += used
            } else {
                i += 1
            }
        }
        out += ns.substring(from: pos)
        return addressedNames(out, ownEntries.filter { !noName.contains(ObjectIdentifier($0)) }, known)
    }

    static let reAddressed = Re(#"(?<![^\W\d_])(Frau|Herrn?)\s+([A-ZÄÖÜ][^\W\d_-]*(?:-[^\W\d_]+)*)(?![^\W\d_])"#)

    /// Name nach "Frau"/"Herr", der in keiner Liste steht, klanglich eindeutig ein eigener Name
    static func addressedNames(_ text: String, _ own: [Entry], _ known: Set<String>) -> String {
        let names = own.filter { $0.words == 1 && ($0.term.unicodeScalars.first?.isUpperP ?? false) && $0.normLen >= 4 }
        if names.isEmpty { return text }
        return reAddressed.sub(text) { m in
            let whole = m.group(0)!, heard = m.group(2)!
            if !(3...31).contains(heard.plen) { return whole }
            let n = norm(heard)
            if known.contains(n) || protected.contains(n) { return whole }
            if let best = soundMatch(heard, names) { return "\(m.group(1)!) \(best.term)" }
            return whole
        }
    }

    /// Klanglich eindeutig nächster Name (höchstens 2 Abweichungen und 30 %, kein Gleichstand) oder nil
    static func soundMatch(_ heard: String, _ names: [Entry]) -> Entry? {
        if names.isEmpty { return nil }
        let n = norm(heard), h = sound(heard)
        let scored = names.enumerated().map { ($0.element, levenshtein(h, sound($0.element.term)), $0.offset) }
            .sorted { ($0.1, $0.2) < ($1.1, $1.2) }
        let best = scored[0].0, dist = scored[0].1
        let second = scored.count > 1 ? scored[1].1 : 1 << 30
        let ok = dist <= 2 && best.norm != n && Double(dist) / Double(max(h.plen, sound(best.term).plen)) <= 0.3 && second > dist
        return ok ? best : nil
    }

    /// Ein nach "Herr"/"Frau" gehörtes Wort als Name aus names: gleich geschrieben oder klanglich eindeutig
    public static func nameFor(_ heard: String, _ names: [String]) -> String? {
        let n = norm(heard)
        if n.plen < 2 { return nil }
        let single = names.map { $0.pstrip }.filter { !$0.contains(" ") && nameLike($0) }
        if let x = single.first(where: { norm($0) == n }) { return x }
        if !(3...31).contains(heard.plen) || protected.contains(n) { return nil }
        return soundMatch(heard, entries(single.filter { norm($0).plen >= 4 }, false))?.term
    }

    static let reYVowel = Re("^y(?=[aeiou])")
    static let reDehnH = Re("(?<=[aeiou])h(?![aeiou])")

    /// Lautschrift für Namen
    public static func sound(_ name: String) -> String {
        var s = flat(name)
        for (a, b) in [("sch", "S"), ("ph", "f"), ("th", "t"), ("dt", "t"), ("tz", "z"), ("ck", "k"), ("v", "f"),
                       ("w", "v"), ("z", "ts"), ("ie", "i")] {
            s = s.replacingOccurrences(of: a, with: b)
        }
        s = reYVowel.sub(s, "j").replacingOccurrences(of: "y", with: "i")
        s = reDehnH.sub(s, "")
        var out = String.UnicodeScalarView()
        for c in s.unicodeScalars where out.last != c { out.append(c) }
        return String(out)
    }

    /// Eigene Begriffe plus die Branchenbegriffe, die im Transkript vorkommen (auch gebeugt)
    public static func forPrompt(_ text: String, own: [String], domain: [String], limit: Int = 60) -> [String] {
        let ownClean = cleanTerms(own)
        if domain.isEmpty { return Array(ownClean.prefix(limit)) }
        let ownNorms = Set(ownClean.map { norm($0) })
        let tokens = words(text).map { flat($0) }
        let tokenStems = tokens.map { stems($0) }
        var index: [String: Set<Int>] = [:]
        for (i, st) in tokenStems.enumerated() { for x in st { index[x, default: []].insert(i) } }

        func at(_ i: Int, _ w: String) -> Bool {
            i < tokens.count && (tokens[i] == w || (w.plen > 3 && stems(w).contains { tokenStems[i].contains($0) }))
        }

        var hits: [String] = []
        var seen = Set<String>()
        for term in domain {
            let ws = words(term).map { flat($0) }
            if ws.isEmpty || ownNorms.contains(norm(term)) || seen.contains(term.lowercased()) { continue }
            let first = ws[0]
            var starts = Set<Int>()
            if first.plen > 3 {
                for x in stems(first) { starts.formUnion(index[x] ?? []) }
            } else {
                starts = (index[first] ?? []).filter { tokens[$0] == first }
            }
            if starts.contains(where: { s in ws.indices.allSatisfy { at(s + $0, ws[$0]) } }) {
                hits.append(term)
                seen.insert(term.lowercased())
            }
        }
        let nah = naheBegriffe(text, domain, schon: hits + ownClean)
        return Array((ownClean + hits + nah).prefix(limit))
    }

    /// Wie FachStellen.HOCH_AEHNLICH: so ähnlich, dass ein Hörfehler naheliegt.
    public static let NAH_SCHWELLE = 0.85
    public static let NAH_MAX = 8

    /// Branchenbegriffe, die im Transkript wohl verhört wurden („neuen Sitzer“ → Neunsitzer): beste Vorschläge der
    /// offenen Fachbegriff-Stellen (Zeile für Zeile) ab NAH_SCHWELLE, nur als Schreibhilfe für das Sprachmodell.
    /// Gleich in pc/pkpc/vocabulary.nahe_begriffe und Vocabulary.kt.
    public static func naheBegriffe(_ text: String, _ domain: [String], schon: [String] = []) -> [String] {
        if domain.isEmpty { return [] }
        var domStems = Set<String>()
        for t in domain {   // nur Ein-Wort-Begriffe („Neues Begutachtungsassessment“ sperrt nicht „neuen“)
            let ws = words(t)
            if ws.count == 1 { domStems.formUnion(stems(flat(ws[0]))) }
        }
        var seen = Set(schon.map { $0.lowercased() })
        // schon erkannte Begriffe als Wortfolgen: eine Stelle, die einen davon enthält, ist kein Hörfehler
        let da = schon.map { words($0).map { flat($0) } }.filter { !$0.isEmpty }.map { " " + $0.joined(separator: " ") + " " }
        var out: [String] = []
        for line in text.components(separatedBy: "\n") {
            if out.count >= NAH_MAX { break }
            for st in FachStellen.stellen(line, domain) {
                guard let best = st.vorschlaege.first else { continue }
                let ws = words(st.window)
                if best.score < NAH_SCHWELLE || seen.contains(best.term.lowercased()) || ws.isEmpty { continue }
                if ws.contains(where: { !stems(flat($0)).isDisjoint(with: domStems) }) { continue }
                let fenster = " " + ws.map { flat($0) }.joined(separator: " ") + " "
                if da.contains(where: { fenster.contains($0) }) { continue }
                if ws.count == 1 && !(ws[0].first?.isUppercase ?? false) { continue }
                if String(flat(ws[0]).prefix(1)) != String(flat(best.term).prefix(1)) { continue }
                seen.insert(best.term.lowercased())
                out.append(best.term)
            }
        }
        return Array(out.prefix(NAH_MAX))
    }
}
