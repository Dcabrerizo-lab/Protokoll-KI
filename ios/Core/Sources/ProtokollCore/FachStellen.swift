import Foundation

/// Unsichere Fachbegriff-Stellen eines (schon korrigierten) Satzes und die Auswahlregel der akustischen
/// Nachprüfung. Wortgleich mit der Android-App (engine/FachStellen.kt) und dem PC-Programm
/// (pkpc/fach_zweitdurchgang.py); geprüft über die Golden-Datei fach_handy/stellen.json.
/// Positionen zählen Unicode-Zeichen (wie Python; bei deutschen Texten gleich den UTF-16-Stellen in Kotlin).
public enum FachStellen {
    public static let SCHWELLE = 0.72
    public static let SUCHE = 0.62
    public static let TOP = 8
    public static let MAX_VORSCHLAEGE = 3
    public static let ABSTAND = 0.0
    public static let GEWICHT_OHNE = 0.15
    public static let HOCH_AEHNLICH = 0.85
    public static let HOCH_ABSTAND = 2.0

    static let wordRe = Re(#"[\p{L}\p{N}_]+(?:-[\p{L}\p{N}_]+)*"#)
    static let lettersRe = Re(#"[\p{L}\p{N}_]+"#)
    static let spaceRe = Re(#"\s+"#)
    /// Wie Vocabulary.WORD der Android-App
    static let vocabWord = Re(#"[\p{L}\p{N}][\p{L}\p{N}'’-]*"#)
    static let stop: Set<String> = ["und", "oder", "aber", "die", "der", "das", "den", "dem", "des", "ein", "eine", "einen",
        "einem", "einer", "ist", "sind", "war", "wir", "sie", "ich", "es", "er", "zu", "in", "im", "an", "am", "auf",
        "mit", "von", "vor", "für", "um", "so", "wie", "wenn", "dass", "nicht", "auch", "noch", "nur", "uns",
        "sich", "hat", "haben", "wird", "werden", "kann", "muss", "müssen", "jetzt", "durch", "über", "bei"]
    static let buchstabe: [Character: String] = ["a": "a", "b": "be", "c": "ze", "d": "de", "e": "e", "f": "ef",
        "g": "ge", "h": "ha", "i": "i", "j": "jot", "k": "ka", "l": "el", "m": "em", "n": "en",
        "o": "o", "p": "pe", "q": "ku", "r": "er", "s": "es", "t": "te", "u": "u", "v": "fau",
        "w": "we", "x": "ix", "y": "ypsilon", "z": "zet"]

    public struct Kandidat: Equatable { public let term: String; public let score: Double; public let start: Int; public let end: Int; public let window: String }
    public struct Vorschlag: Equatable { public let term: String; public let score: Double }
    public struct Stelle: Equatable { public let start: Int; public let end: Int; public let window: String; public var vorschlaege: [Vorschlag] }
    public struct Variante: Equatable { public let stelle: Int; public let vorschlag: Int; public let text: String }

    struct Prep { let term: String; let key: String; let code: String }
    static let prepMemo = Memo<[String], [Prep]>(4)

    static func prep(_ domain: [String]) -> [Prep] {
        prepMemo.get(domain) {
            var seen = Set<String>()
            return domain.compactMap { t in
                let k = Fachkorrektur.key(t)
                if k.isEmpty || !seen.insert(t).inserted { return nil }
                return Prep(term: t, key: k, code: Vocabulary.colognePhonetic(t))
            }
        }
    }

    /// Ähnlichkeit 0…1 über die längste gemeinsame Teilfolge (wie rapidfuzz Indel.normalized_similarity)
    static func sim(_ a: String, _ b: String) -> Double { sim(Array(a.unicodeScalars), Array(b.unicodeScalars)) }

    static func sim(_ a: [Unicode.Scalar], _ b: [Unicode.Scalar]) -> Double {
        let total = a.count + b.count
        if total == 0 { return 1.0 }
        var prev = [Int](repeating: 0, count: b.count + 1)
        var cur = [Int](repeating: 0, count: b.count + 1)
        if !a.isEmpty && !b.isEmpty {
            for i in 1...a.count {
                for j in 1...b.count {
                    cur[j] = a[i - 1] == b[j - 1] ? prev[j - 1] + 1 : max(prev[j], cur[j - 1])
                }
                swap(&prev, &cur)
            }
        }
        let dist = total - 2 * prev[b.count]
        return 1.0 - Double(dist) / Double(total)
    }

    static func abkuerzung(_ term: String) -> Bool {
        Fachkorrektur.key(term).unicodeScalars.count <= 5 && term.dropFirst().contains { $0.isUppercase }
    }

    static func buchstabiert(_ w: String) -> String {
        var out = ""
        for tok in lettersRe.findall(w) {
            let upper = tok.contains { $0.isUppercase } && !tok.contains { $0.isLowercase }
            let n = tok.unicodeScalars.count
            if n == 1 || (upper && n <= 5) {
                for c in Fachkorrektur.key(tok) { out += buchstabe[c] ?? String(c) }
            } else { out += Fachkorrektur.key(tok) }
        }
        return out
    }

    static func wortzahl(_ t: String) -> Int { wordRe.finditer(t).count }

    static func slice(_ u: [Unicode.Scalar], _ a: Int, _ b: Int) -> String {
        var v = String.UnicodeScalarView(); v.append(contentsOf: u[a..<b]); return String(v)
    }

    struct Win {
        let s: Int, e: Int, w: String, n: Int
        let key: String, code: String, spelled: String
        let keyLen: Int, spelledLen: Int
        let stop: Bool
        let core: (Int, Int)?
        init(_ s: Int, _ e: Int, _ w: String, _ n: Int) {
            self.s = s; self.e = e; self.w = w; self.n = n
            key = Fachkorrektur.key(w); code = Vocabulary.colognePhonetic(w); spelled = FachStellen.buchstabiert(w)
            keyLen = key.unicodeScalars.count; spelledLen = spelled.unicodeScalars.count
            let parts = FachStellen.spaceRe.split(w)
            let lw = w.lowercased()
            stop = FachStellen.stop.contains(lw) || FachStellen.stop.contains(parts.first!.lowercased()) || FachStellen.stop.contains(parts.last!.lowercased())
            if !stop || FachStellen.stop.contains(lw) { core = nil } else {
                let ts = FachStellen.wordRe.finditer(w)
                var a = 0, b = ts.count
                while a < b && FachStellen.stop.contains(ts[a].group()!.lowercased()) { a += 1 }
                while b > a && FachStellen.stop.contains(ts[b - 1].group()!.lowercased()) { b -= 1 }
                core = a < b ? (s + ts[a].start(), s + ts[b - 1].end()) : nil
            }
        }
    }

    /// Kandidaten (streng), beste zuerst; je Begriff das ähnlichste Fenster (siehe FachStellen.kt)
    public static func kandidaten(_ text: String, _ domain: [String], top: Int = TOP, minScore: Double = SUCHE) -> [Kandidat] {
        let u = Array(text.unicodeScalars)
        let toks = wordRe.finditer(text)
        let terms = prep(domain)
        let kmax = max(4, terms.map { wortzahl($0.term) + 1 }.max() ?? 4)
        var wins: [Win] = []
        for i in toks.indices {
            for k in 1...max(1, min(kmax, toks.count - i)) where i + k <= toks.count {
                let s = toks[i].start(), e = toks[i + k - 1].end()
                let w = Win(s, e, slice(u, s, e), k)
                if !w.key.isEmpty { wins.append(w) }
            }
            let tv = toks[i].group()!
            if tv.contains("-") {
                var pos = toks[i].start()
                for part in tv.split(separator: "-", omittingEmptySubsequences: false).map(String.init) {
                    let n = part.unicodeScalars.count
                    if n > 0 {
                        let w = Win(pos, pos + n, part, 1)
                        if !w.key.isEmpty { wins.append(w) }
                    }
                    pos += n + 1
                }
            }
        }
        var best: [String: Kandidat] = [:]
        var order: [String] = []
        func setBest(_ t: String, _ k: Kandidat) { if best[t] == nil { order.append(t) }; best[t] = k }
        struct ExtKey: Hashable { let t: String; let a: Int; let b: Int }
        var ext: [ExtKey: Kandidat] = [:]
        for t in terms {
            let kt = t.key
            let ktLen = kt.unicodeScalars.count
            let short = ktLen <= 5
            let abk = abkuerzung(t.term)
            let bt = abk ? buchstabiert(t.term) : ""
            let btLen = bt.unicodeScalars.count
            let nmax = max(4, wortzahl(t.term) + 1)
            for w in wins {
                if w.n > nmax { continue }
                if abk {
                    if abs(w.spelledLen - btLen) > max(3, btLen / 2) || w.stop { continue }
                    let sc = max(sim(w.key, kt), sim(w.spelled, bt)) - 0.1
                    let old = best[t.term]
                    if sc >= minScore && (old == nil || sc > old!.score) { setBest(t.term, Kandidat(term: t.term, score: sc, start: w.s, end: w.e, window: w.w)) }
                    continue
                }
                if abs(w.keyLen - ktLen) > max(3, ktLen / 2) { continue }
                if w.keyLen < 4 || (w.stop && w.core == nil) { continue }
                var sc = sim(w.key, kt)
                if !t.code.isEmpty && !w.code.isEmpty && ktLen >= 7 && t.code.unicodeScalars.count >= 4 && sc >= 0.6 {
                    sc = max(sc, 0.95 * sim(w.code, t.code))
                }
                if short { sc -= 0.1 }
                if w.keyLen < ktLen && (kt.hasSuffix(w.key) || kt.hasPrefix(w.key)) && !w.w.contains(" ") { sc -= 0.1 }
                if w.stop {
                    let c = w.core!
                    let k3 = ExtKey(t: t.term, a: c.0, b: c.1)
                    if let old = ext[k3], !(sc > old.score) { continue }
                    ext[k3] = Kandidat(term: t.term, score: sc, start: w.s, end: w.e, window: w.w)
                    continue
                }
                let old = best[t.term]
                if sc >= minScore && (old == nil || sc > old!.score) { setBest(t.term, Kandidat(term: t.term, score: sc, start: w.s, end: w.e, window: w.w)) }
            }
        }
        for term in order {
            let c = best[term]!
            if let x = ext[ExtKey(t: term, a: c.start, b: c.end)], x.score > c.score { best[term] = x }
        }
        let list = order.enumerated().map { ($0.offset, best[$0.element]!) }
        return Array(list.sorted { $0.1.score != $1.1.score ? $0.1.score > $1.1.score : $0.0 < $1.0 }.map { $0.1 }.prefix(top))
    }

    /// Offene Stellen des Satzes (Kandidaten, deren Begriff noch nicht genau so dasteht), nach Position
    public static func stellen(_ text: String, _ domain: [String]) -> [Stelle] {
        if domain.isEmpty || text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return [] }
        var out: [Stelle] = []
        for c in kandidaten(text, domain) where !gefunden(c.term, text) {
            if let gi = out.firstIndex(where: { c.start < $0.end && c.end > $0.start }) {
                if out[gi].vorschlaege.count < MAX_VORSCHLAEGE { out[gi].vorschlaege.append(Vorschlag(term: c.term, score: round3(c.score))) }
            } else {
                out.append(Stelle(start: c.start, end: c.end, window: c.window, vorschlaege: [Vorschlag(term: c.term, score: round3(c.score))]))
            }
        }
        return out.enumerated().sorted { $0.element.start != $1.element.start ? $0.element.start < $1.element.start : $0.offset < $1.offset }.map { $0.element }
    }

    /// Wie Pythons round(x, 3): printf rundet den exakten Binärwert
    static func round3(_ x: Double) -> Double { Double(String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), x))! }

    /// Parakeet rutscht bei Hall/leisen Stellen manchmal ins Englische („How 1000 Euro“). Eindeutig englische Wörter,
    /// wortgleich mit FachStellen.ENGLISCH (Android) und fach_zweitdurchgang.ENGLISCH (PC).
    public static let ENGLISCH: Set<String> = Set(("the to of and for you your i i'm i'll it's got get how what is are were with this " +
        "that these those there they them we our my me be been being have has had does did would could should please " +
        "thanks thank exactly yes yeah well right because about which who where when why from into just very really " +
        "documentation").split(separator: " ").map(String.init))
    static let enWort = Re("[A-Za-z']+")

    /// Anzahl eindeutig englischer Wörter (für deutsche Besprechungen)
    public static func englisch(_ text: String) -> Int { enWort.findall(text).filter { ENGLISCH.contains($0.lowercased()) }.count }

    /// Englisch-Ausrutscher: die deutsche Neuerkennung `frei` ersetzt den Satz, wenn sie weniger englische Wörter hat,
    /// etwa gleich lang ist und kein Branchenbegriff des Satzes verloren geht.
    static let anredeRe = Re("(?<![\\p{L}\\p{N}_])(?:Frau|Herrn?)\\s+(?:Dr\\.\\s+)?[A-ZÄÖÜ]")
    static let kuerzelRe = Re("(?<![\\p{L}\\p{N}_])[A-ZÄÖÜ]{2,}(?![\\p{L}\\p{N}_])")

    /// Abkürzungen, die nur die freie Erkennung schreibt und die kein Branchenbegriff sind („Them Sitzung“ → „TM-Sitzung“).
    public static func neueKuerzel(_ korr: String, _ frei: String, domain: [String]) -> Set<String> {
        Set(kuerzelRe.findall(frei)).subtracting(kuerzelRe.findall(korr)).subtracting(domain)
    }

    public static func waehleDrift(_ korr: String, _ frei: String, domain: [String]) -> Bool {
        if frei.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || englisch(frei) >= englisch(korr)
            || !neueKuerzel(korr, frei, domain: domain).isEmpty { return false }
        // eine Anrede („…, Frau Lorenz?“) darf nicht verloren gehen
        if anredeRe.finditer(frei).count < anredeRe.finditer(korr).count { return false }
        let nw = wordRe.finditer(frei).count, np = wordRe.finditer(korr).count
        if nw == 0 || nw < np / 2 - 1 || nw > 2 * np + 3 { return false }
        return domain.filter { gefunden($0, korr) }.allSatisfy { gefunden($0, frei) }
    }

    public static func zuPruefen(_ stellen: [Stelle]) -> Bool { stellen.contains { s in s.vorschlaege.contains { $0.score >= SCHWELLE } } }

    public static func varianten(_ text: String, _ stellen: [Stelle], min: Double = SCHWELLE, domain: [String]? = nil) -> [Variante] {
        let vorher = domain?.filter { gefunden($0, text) } ?? []
        var out: [Variante] = []
        for (gi, g) in stellen.enumerated() {
            for (ci, v) in g.vorschlaege.enumerated() {
                if v.score < min { continue }
                let neu = anwenden(text, stellen, [gi: ci])
                if domain != nil && !vorher.allSatisfy({ gefunden($0, neu) }) { continue }
                out.append(Variante(stelle: gi, vorschlag: ci, text: neu))
            }
        }
        return out
    }

    static func gleicheSchreibung(_ stellen: [Stelle], _ v: Variante) -> Bool {
        Fachkorrektur.key(stellen[v.stelle].window) == Fachkorrektur.key(stellen[v.stelle].vorschlaege[v.vorschlag].term)
    }

    public static func prompt(_ stellen: [Stelle]) -> String {
        var seen = Set<String>(), terms: [String] = []
        for s in stellen { for v in s.vorschlaege where seen.insert(v.term).inserted { terms.append(v.term) } }
        return terms.isEmpty ? "" : terms.joined(separator: ", ") + "."
    }

    static func spielraum(_ stellen: [Stelle], _ v: Variante) -> Double {
        stellen[v.stelle].vorschlaege[v.vorschlag].score >= HOCH_AEHNLICH ? HOCH_ABSTAND : 0.0
    }

    public static func anwaerter(_ original: Double, _ varianten: [Variante], _ scores: [Double], _ stellen: [Stelle]) -> [Int] {
        varianten.indices.filter {
            scores[$0] - original > ABSTAND - spielraum(stellen, varianten[$0]) &&
                stellen[varianten[$0].stelle].vorschlaege[varianten[$0].vorschlag].score >= SCHWELLE
        }
    }

    /// Auswahlregel (siehe FachStellen.kt): Ergebnis Stelle → Vorschlag
    public static func entscheide(_ original: Double, _ varianten: [Variante], _ scores: [Double], _ stellen: [Stelle],
                                  ohne: [Int: Double]? = nil) -> [Int: Int] {
        var best: [Int: (Int, Double)] = [:]
        for (i, v) in varianten.enumerated() {
            let s = scores[i]
            let vs = stellen[v.stelle].vorschlaege[v.vorschlag].score
            if vs >= SCHWELLE && gleicheSchreibung(stellen, v) {
                if let b = best[v.stelle], !(b.1 < Double.infinity) { continue }
                best[v.stelle] = (v.vorschlag, Double.infinity)
                continue
            }
            let m = spielraum(stellen, v)
            if let ohne {
                guard let o = ohne[i] else { continue }
                if s - original + m + GEWICHT_OHNE * o <= 0 { continue }
            }
            if s - original > ABSTAND - m && vs >= SCHWELLE {
                if let b = best[v.stelle], !(s > b.1) { continue }
                best[v.stelle] = (v.vorschlag, s)
            }
        }
        return best.mapValues { $0.0 }
    }

    public static func anwenden(_ text: String, _ stellen: [Stelle], _ wahl: [Int: Int]) -> String {
        var u = Array(text.unicodeScalars)
        var shift = 0
        for (i, g) in stellen.enumerated() {
            guard let ci = wahl[i] else { continue }
            let term = Array(g.vorschlaege[ci].term.unicodeScalars)
            u.replaceSubrange((g.start + shift)..<(g.end + shift), with: term)
            shift += term.count - (g.end - g.start)
        }
        var v = String.UnicodeScalarView(); v.append(contentsOf: u); return String(v)
    }

    static func same(_ a: String, _ b: String) -> Bool {
        a == b || (a.dropFirst() == b.dropFirst() && a.prefix(1).lowercased() == b.prefix(1).lowercased())
    }

    static func trimDash(_ s: String) -> String { var x = s; while x.hasSuffix("-") { x.removeLast() }; return x }

    /// Fachbegriff genau im Text; vorangehende Adjektive dürfen gebeugt sein
    public static func gefunden(_ term: String, _ text: String) -> Bool {
        let tw = vocabWord.findall(term).map(trimDash)
        if tw.isEmpty { return false }
        let keepDash = term.hasSuffix("-")
        let tt = vocabWord.findall(text).map { keepDash ? $0 : trimDash($0) }
        if tt.count < tw.count { return false }
        for i in 0...(tt.count - tw.count) {
            var ok = true
            for (j, w) in tw.enumerated() {
                let t = tt[i + j]
                ok = (j == tw.count - 1 || w == "und") ? same(t, w)
                    : same(t, w) || !Vocabulary.stems(Vocabulary.flat(t)).isDisjoint(with: Vocabulary.stems(Vocabulary.flat(w)))
                if !ok { break }
            }
            if ok { return true }
        }
        return false
    }
}
