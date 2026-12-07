import Foundation

/// Zweiter Korrekturschritt für den Branchen-Wortschatz (Port von pkpc/fachkorrektur.py bzw. engine/Fachkorrektur.kt):
/// buchstabierte Abkürzungen, lange Fachwörter mit mehreren Lautfehlern oder zerlegt, abgeschnittene Endungen.
public enum Fachkorrektur {
    typealias V = Vocabulary

    static let letters: [String: String] = [
        "a": "a", "ah": "a", "be": "b", "beh": "b", "ce": "c", "ze": "c", "zeh": "c", "tse": "c", "de": "d", "deh": "d",
        "e": "e", "eh": "e", "ef": "f", "eff": "f", "ge": "g", "geh": "g", "ha": "h", "hah": "h", "i": "i", "ih": "i",
        "jot": "j", "ka": "k", "kah": "k", "el": "l", "ell": "l", "em": "m", "emm": "m", "en": "n", "enn": "n",
        "o": "o", "oh": "o", "pe": "p", "peh": "p", "ku": "q", "kuh": "q", "er": "r", "err": "r", "es": "s", "ess": "s",
        "te": "t", "teh": "t", "u": "u", "uh": "u", "vau": "v", "fau": "v", "we": "w", "weh": "w", "ix": "x",
        "zett": "z", "ä": "a", "ö": "o", "ü": "u",
    ]
    static let confusable = ["mn", "bp", "dt", "fvw", "gkc", "scz"]
    static let inner: Set<String> = ["an", "auf", "aus", "bei", "für", "im", "in", "mit", "nach", "um", "unter", "über", "vom",
                                     "von", "vor", "zu", "zum", "zur"]

    struct Term {
        let term: String
        let key: String
        let keyLen: Int
        let code: String
        let abbrev: String
        let mixed: Bool
        let spelled: String
        let words: [String]
    }

    /// Vergleichsform: klein, ohne Umlaute, Akzente und Trennzeichen
    static let keyMemo = Memo<String, String>(), termMemo = Memo<[String], [Term]>(16)

    public static func key(_ s: String) -> String { keyMemo.get(s) { keyRaw(s) } }

    static func keyRaw(_ s: String) -> String {
        var v = String.UnicodeScalarView()
        for c in V.flat(s).decomposedStringWithCanonicalMapping.unicodeScalars
        where c.properties.canonicalCombiningClass == .notReordered { v.append(c) }
        return String(v)
    }

    static func spelled(_ t: String) -> String {
        var v = String.UnicodeScalarView()
        for (i, c) in t.unicodeScalars.enumerated() where c.isAlnum && !(i > 0 && "aeiouäöü".unicodeScalars.contains(c)) {
            v.append(c)
        }
        return key(String(v))
    }

    static func terms(_ domain: [String]) -> [Term] { termMemo.get(domain) { termsRaw(domain) } }

    static func termsRaw(_ domain: [String]) -> [Term] {
        var out: [Term] = []
        for t in domain {
            let parts = V.nonAlnum.split(t).filter { !$0.isEmpty }
            let k = key(t)
            if k.plen < 2 { continue }
            let ab = parts.filter { V.isAbbrevPart($0) }.map { key($0) }.joined()
            let mixed = !ab.isEmpty && parts.contains { !V.isAbbrevPart($0) && $0.plen >= 5 }
            let sp = !ab.isEmpty && !mixed ? spelled(t) : ""
            out.append(Term(term: t, key: k, keyLen: k.plen, code: V.colognePhonetic(t), abbrev: ab, mixed: mixed,
                            spelled: sp != k ? sp : "", words: V.words(t)))
        }
        return out
    }

    static let reNonAlnum = Re(#"[\W_]+"#)

    static func loose(_ s: String) -> String { reNonAlnum.sub(s.lowercased(), " ").pstrip }

    static func isConfusable(_ a: Unicode.Scalar, _ b: Unicode.Scalar) -> Bool {
        confusable.contains { $0.unicodeScalars.contains(a) && $0.unicodeScalars.contains(b) }
    }

    /// Wie eine Abkürzung geschrieben: mind. 2 Großbuchstaben oder Ziffer mit Buchstaben
    static func capsToken(_ w: String) -> Bool {
        let sc = w.unicodeScalars
        return sc.filter { $0.isUpperP }.count >= 2 || (sc.contains { $0.isDigitP } && sc.contains { $0.properties.isAlphabetic })
    }

    static func letterForm(_ words: [String]) -> (String, Int, Int) {
        var out = "", names = 0, caps = 0
        for w in words {
            let lw = w.lowercased()
            if let l = letters[lw], words.count > 1 {
                out += l; names += 1
            } else {
                out += key(w)
                if capsToken(w) { caps += 1 }
            }
        }
        return (out, names, caps)
    }

    static func abbrevMatch(_ form: String, _ names: Int, _ caps: Int, _ t: Term, _ prefixes: [String: Int]) -> Bool {
        if form == t.key || (form == t.spelled && caps >= 1) { return names >= 2 || caps >= 1 }
        let fl = form.plen
        if caps >= 1 && names == 0 && fl >= 3 && t.keyLen == fl + 1 && t.key.hasPrefix(form) {
            return prefixes[form, default: 0] == 1
        }
        if fl == t.keyLen && fl >= 4 && caps >= 1 && names == 0 {
            let diff = zip(form.unicodeScalars, t.key.unicodeScalars).filter { $0 != $1 }
            return diff.count == 1 && isConfusable(diff[0].0, diff[0].1)
        }
        return false
    }

    static func head(_ s: String) -> String { s.hasPrefix("pf") ? "f" : s.pslice(0, 1) }

    static let orthoPairs = [("chs", "x"), ("cks", "x"), ("ks", "x"), ("th", "t"), ("ph", "f"), ("dt", "t"), ("y", "i")]
    static let reDouble = Re(#"(.)\1+"#)

    /// Schreibvarianten gleichen Klangs angeglichen
    public static func ortho(_ s: String) -> String {
        var s = s
        for (a, b) in orthoPairs { s = s.replacingOccurrences(of: a, with: b) }
        return reDouble.sub(s, "\\1")
    }

    static func orthoClose(_ n: String, _ k: String) -> Bool {
        let o = ortho(n), ot = ortho(k)
        return Double(V.boundedLevenshtein(o, ot, 3)) / Double(max(o.plen, ot.plen)) <= 0.15
    }

    static func close(_ n: String, _ code: String, _ t: Term, _ k: Int) -> (Int, Int)? {
        let ln = t.keyLen, nl = n.plen
        let trunc = k == 1 && ln >= 10 && ln - nl <= 3 && t.key.hasPrefix(n)
        if abs(nl - ln) > max(2, ln / 6) && !trunc { return nil }
        if head(n) != head(t.key) && code.pslice(0, 1) != t.code.pslice(0, 1) { return nil }
        let d = V.boundedLevenshtein(n, t.key, 6)
        if d > 6 {
            if k == 1 && ln >= 10 && code == t.code && orthoClose(n, t.key) { return (d, 0) }
            return nil
        }
        let dc = V.boundedLevenshtein(code, t.code, 3)
        let r = Double(d) / Double(max(nl, ln))
        var ok: Bool
        if k == 1 {
            if ln < 10 {
                ok = d <= 1 && dc <= 1
            } else {
                ok = (r <= 0.25 && dc <= 1) || (r <= 0.3 && dc == 0)
                ok = ok || (dc == 0 && orthoClose(n, t.key))
            }
            ok = ok || trunc
        } else {
            ok = d <= 1 || (r <= 0.15 && dc == 0) || (r <= 0.25 && dc == 0 && ln >= 12)
        }
        return ok ? (d, dc) : nil
    }

    static func partOf(_ words: [String], _ t: Term) -> Bool {
        let own = Set(t.words.map { $0.lowercased() })
        return words.allSatisfy { key($0).plen >= 4 || inner.contains($0.lowercased()) || own.contains($0.lowercased()) }
    }

    static func isSep(_ s: String) -> Bool {
        s.unicodeScalars.allSatisfy { $0.properties.isWhitespace || "-–./".unicodeScalars.contains($0) }
    }

    /// Zweiter Korrekturschritt mit dem Branchen-Wortschatz [domain]; eigene Begriffe und Namen ([own]) bleiben.
    public static func correct(_ text: String, _ domain: [String], _ own: [String] = []) -> String {
        if text.pstrip.isEmpty || domain.isEmpty { return text }
        let terms = terms(domain)
        let mine = Fachkorrektur.terms(own)
        let exact = Set(terms.map { $0.term } + mine.map { $0.term })
        let keys = Set(terms.map { $0.key } + mine.map { $0.key })
        var forms = Set<String>()
        for t in terms + mine { forms.formUnion(V.stems(t.key)) }
        var byLen: [Int: [Term]] = [:]
        for t in terms { byLen[t.keyLen, default: []].append(t) }
        let abbrevs = terms.filter { !$0.abbrev.isEmpty && !$0.mixed }
        var prefixes: [String: Int] = [:]
        for t in terms where t.keyLen > 3 {
            for j in 3..<t.keyLen { prefixes[t.key.pslice(0, j), default: 0] += 1 }
        }
        let protected = Branchen.protectedNorms
        let ns = text as NSString
        let tokens = V.word.rx.matches(in: text, range: NSRange(location: 0, length: ns.length)).map { $0.range }
        func end(_ r: NSRange) -> Int { r.location + r.length }

        var out = ""
        var pos = 0
        var i = 0
        while i < tokens.count {
            let st = tokens[i].location, lo = max(0, st - 16)
            if V.afterTitle.rx.firstMatch(in: text, range: NSRange(location: lo, length: st - lo)) != nil {
                i += 1   // nach „Frau/Herr“ steht ein Name, kein Fachbegriff
                continue
            }
            var best: ((Int, Int, Int), Int, String)? = nil
            func offer(_ c: ((Int, Int, Int), Int, String)) {
                if best == nil || c.0 < best!.0 { best = c }
            }
            var skip = 0
            for k in stride(from: 1, through: min(6, tokens.count - i), by: 1) {
                if k > 1 && !isSep(ns.substring(with: NSRange(location: end(tokens[i + k - 2]),
                                                              length: tokens[i + k - 1].location - end(tokens[i + k - 2])))) {
                    break
                }
                let words = tokens[i..<(i + k)].map { ns.substring(with: $0) }
                let span = ns.substring(with: NSRange(location: tokens[i].location, length: end(tokens[i + k - 1]) - tokens[i].location))
                if exact.contains(span) { skip = k }
                let n = key(span)
                if n.isEmpty { continue }
                let nl = n.plen
                let (form, names, caps) = letterForm(words)
                if names + caps > 0 {
                    let fl = form.plen
                    for t in abbrevs where abs(fl - t.keyLen) <= 1 && abbrevMatch(form, names, caps, t, prefixes) {
                        offer(((0, 0, -k), k, t.term))
                    }
                }
                let lows = words.map { $0.lowercased() }
                if k > 4 || (k > 1 && (V.noJoin.contains(lows[0]) || V.noJoin.contains(lows[k - 1]))) { continue }
                let innerWords = k > 2 ? Set(lows[1..<(k - 1)].filter { V.noJoin.contains($0) }) : Set<String>()
                var part = false
                let initial = V.sentenceInitial(ns, tokens[i].location)
                let hyphen = words.contains { w in w.contains("-") && w.components(separatedBy: "-").contains { capsToken($0) } }
                let short = k > 1 && words.contains { key($0).plen < 4 && !inner.contains($0.lowercased()) }
                let nStems = V.stems(n)
                if k == 1 {
                    if protected.contains(V.norm(span)) || keys.contains(n) ||
                        (!nStems.isDisjoint(with: forms) && !keys.contains(where: { $0.plen > nl && $0.hasPrefix(n) })) {
                        continue
                    }
                } else if !nStems.isDisjoint(with: forms) && !keys.contains(n) {
                    continue
                } else {
                    part = words.contains { w in
                        let kw = key(w)
                        return keys.contains(kw) || (kw.plen >= 6 && !V.stems(kw).isDisjoint(with: forms))
                    }
                }
                var code: String? = nil
                let tol = max(2, nl / 3)
                for ln in (nl - tol)...(nl + tol) {
                    for t in byLen[ln] ?? [] {
                        if t.keyLen < 7 || (!t.abbrev.isEmpty && !t.mixed) { continue }
                        if n == t.key && loose(span) == loose(t.term) { continue }
                        if k > 1 {
                            let tl = Set(t.words.map { $0.lowercased() })
                            if !innerWords.subtracting(inner).subtracting(tl).isEmpty { continue }
                            if V.inflected(words, t.words) { continue }
                            if t.words.count > 1 && key(words[0]) != key(t.words[0]) &&
                                !V.stems(key(words[0])).isDisjoint(with: V.stems(key(t.words[0]))) {
                                continue
                            }
                            if part && (nl != t.keyLen || V.boundedLevenshtein(n, t.key, 1) > 1) { continue }
                        }
                        if !t.mixed {
                            if hyphen && !t.term.contains("-") { continue }
                            if (n.hasPrefix(t.key) && nl > t.keyLen) || V.otherCompound(n, t.key) { continue }
                            if k == 1 && (t.term.unicodeScalars.first?.isUpperP ?? false) && V.adjectiveLike(span, false) { continue }
                            if k > 1 && (t.keyLen < 10 || (short && !partOf(words, t)) ||
                                         (t.words.count == 1 && V.adjectiveLike(words[0], initial) && !V.exactJoin(words, t.key))) {
                                continue
                            }
                        }
                        let m: (Int, Int)?
                        if t.mixed {
                            if !(form.hasPrefix(t.abbrev) || form.hasSuffix(t.abbrev)) { continue }
                            m = close(form, V.colognePhonetic(form), t, 1)
                        } else {
                            if code == nil { code = V.colognePhonetic(span) }
                            m = close(n, code!, t, k)
                        }
                        if let m { offer(((m.0, m.1, -k), k, t.term)) }
                    }
                }
            }
            if skip > 0 {
                i += skip
            } else if let b = best {
                let k = b.1
                out += ns.substring(with: NSRange(location: pos, length: tokens[i].location - pos))
                out += b.2
                pos = end(tokens[i + k - 1])
                i += k
            } else {
                i += 1
            }
        }
        out += ns.substring(from: pos)
        return out
    }
}
