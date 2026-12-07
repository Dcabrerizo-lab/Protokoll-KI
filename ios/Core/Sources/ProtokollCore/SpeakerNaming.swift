import Foundation

/// Benennt Sprecher automatisch aus dem Gespräch (wortgleich mit SpeakerNaming.kt und pc/pkpc/sprechernamen.py,
/// Prüfung über Fixtures/sprechernamen_paritaet.json): Selbstvorstellung, Anrede („Frau Schmidt, wie sehen Sie
/// das?“ → nächste andere Stimme), Dank („Danke, Herr Kaiser.“ → vorige andere Stimme), Vornamen ohne
/// Teilnehmerliste, verhörte Namen auf die Teilnehmerliste, Moderation per Ausschluss. Lieber „Person 2“ als ein
/// falscher Name. Positionen in UTF-16 wie in Kotlin.
public enum SpeakerNaming {
    static let L = "A-Za-zÄÖÜäöüß"
    static let B = "(?<![\(L)])"
    static let NAME = "[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?"
    static let VERHOERT = Re(#"(?<![\p{L}\d_])(Frau|Herr)\s+([a-zäöüß]{3,})\s*[.,?!]"#)
    static let KEIN_NAME: Set<String> = ["und", "oder", "aber", "auch", "doch", "noch", "schon", "nicht", "ist", "sind", "war",
        "hat", "wird", "kann", "soll", "muss", "bitte", "danke", "selbst", "dabei", "dazu", "dort", "hier", "da", "so"]
    static let TITLED = Re("\(B)(Frau|Herrn|Herr|Dr\\.|Doktor)\\s+(?:Dr\\.\\s+)?(\(NAME))")
    // „Herr T, bitte.“: Name bis auf den Anfangsbuchstaben verschluckt
    static let INITIAL = Re("\(B)(Frau|Herr)\\s+([A-ZÄÖÜ])(?=\\s*[,?!.]|\\s*$)")

    /// „Herr T, bitte.“ → „Herr Thiel, bitte.“, wenn genau eine Person der Teilnehmerliste mit diesem Titel so anfängt.
    static func initials(_ text: String, _ known: [String: String]) -> String {
        if known.isEmpty { return text }
        return INITIAL.sub(text) { m in
            let t = m.group(1) ?? "", c = m.group(2) ?? ""
            let cands = known.filter { k, p in String(k.prefix(1)) == c && (p.split(whereSeparator: { $0.isWhitespace }).first.map(String.init) ?? "") == t }
            return cands.count == 1 ? "\(t) \(cands.first!.key)" : (m.group(0) ?? "")
        }
    }
    static let INTRO_STRONG = Re(
        "\(B)(?:[Mm]ein Name ist|[Ii]ch heiße|[Hh]ier spricht)\\s+(?:(?:Frau|Herr|Dr\\.)\\s+)*(\(NAME)(?:\\s+\(NAME))?)")
    static let INTRO_BIN = Re("\(B)[Ii]ch bin (?:(Frau|Herr|Dr\\.)\\s+)?(?:Dr\\.\\s+)?(\(NAME)(?:\\s+\(NAME))?)")
    static let INTRO_ARTIKEL = Re("\(B)[Ii]ch bin (?:die|der) (\(NAME))(?![\(L)])")
    static let THANKS = Re("^[^\(L)]*(?:[Dd]anke(?: schön)?|[Vv]ielen Dank|[Gg]enau|[Rr]ichtig|[Ss]uper),?\\s+" +
        "(?:(Frau|Herrn|Herr)\\s+)?(\(NAME))(?![\(L)])")
    static let VOC_START = Re("^[^\(L)]*(?:(?:[Uu]nd|[Jj]a|[Aa]lso|[Gg]ut|[Oo]kay)\\s+)?(\(NAME)),")
    static let VOC_END = Re(",\\s*(?:oder\\s+|und\\s+)?(\(NAME))\\s*\\?\\s*$")
    static let WORD = Re("[\(L)]+")
    static let ARTIKEL = Re("\(B)(?:das|des|ein|eine|einen|einem|eines|einer|kein|keine|keinen|unser|unsere|unseren)\\s+" +
        "([A-ZÄÖÜ][a-zäöüß]+)")
    static let SATZENDE = Re("[.?!]")
    static let SPACES = Re("\\s+")

    static let NOT_NAMES: Set<String> = [
        "Meinung", "Ansicht", "Auffassung", "Überzeugung", "Pflegekraft", "Leitung", "Teamleitung", "Leiterin", "Leiter",
        "Mitglied", "Kassenwart", "Vorsitzende", "Vorsitzender", "Sozialarbeiterin", "Sozialarbeiter",
        "Ärztin", "Arzt", "Praktikantin", "Praktikant", "Ich", "Wir", "Sie", "Die", "Der", "Das", "Und",
        "Also", "Ja", "Nein", "Gut", "Danke", "Okay", "Hallo", "Morgen", "Tag", "Abend",
        "Neue", "Neuer", "Erste", "Erster", "Letzte", "Letzter", "Einzige", "Vertretung", "Ansprechpartnerin",
        "Ansprechpartner", "Kollegin", "Kollege", "Kollegen", "Chef", "Chefin", "Protokollantin", "Protokollant",
        "Genau", "Richtig", "Super", "Prima", "Klar", "Stimmt", "Moment", "Ach", "Achso", "Na", "Naja", "Tja", "Leute",
        "Alle", "Frage", "Schön", "Toll", "Sorry", "Entschuldigung", "Bitte", "Übrigens", "Dann", "Aber", "Oder",
        "Sonst", "Doch", "Eben", "Wobei", "Vielleicht", "Natürlich", "Sicher", "Perfekt", "Wunderbar", "Gerne",
        "Herzlich", "Willkommen", "Liebe", "Lieber", "Punkt", "Thema", "Erstens", "Zweitens", "Drittens", "Kurz",
        "Ehrlich", "Wirklich", "Insgesamt", "Zusammengefasst", "Jedenfalls", "Trotzdem", "Allerdings", "Außerdem",
        "Hm", "Äh", "Ähm", "Ok", "Oh", "Mensch", "Gott", "Hey", "Tschüss", "Station", "Team", "Gruppe",
        "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag", "Wochenende", "Urlaub",
        "Vormittag", "Nachmittag", "Mittag", "Heute", "Morgens", "Abends", "Hier", "Dort", "Da", "Noch", "Jetzt",
        "Kinder", "Freunde", "Mädels", "Jungs", "Zusammen", "Damen", "Herren", "Ihr", "Du", "Mama", "Papa", "Schatz",
    ]
    static let NOUN_END = ["ung", "heit", "keit", "schaft", "ion", "tät", "nis", "ismus", "kraft", "leitung", "dienst"]

    static let SELBST = "[Ii]ch bin|[Hh]ier spricht|[Nn]ame ist|[Ii]ch heiße"
    static let OHNE_TITEL = "(?<!Frau )(?<!Herr )(?<!Herrn )(?<!Dr\\. )"
    static let FRAGE = "(?:wie|was|wann|wer|wo|können|könnten|würden|haben|hast|sind|bist|bitte|machen|übernehmen)(?![\(L)])"
    static let ICH = Re("\(B)(?:ich|wir)(?![\(L)])")
    static let AN_JEMAND = Re("\(B)(?:[Bb]itte|Sie|du|dir|dich|euch|ihr|Ihr)(?![\(L)])")

    static func plausible(_ w: String) -> Bool {
        !NOT_NAMES.contains(w) && !NOUN_END.contains { w.lowercased().hasSuffix($0) }
    }

    /// Gruppe als Text ("" wenn nicht beteiligt, wie Kotlins groupValues)
    static func g(_ m: Re.Match, _ i: Int) -> String { m.group(i) ?? "" }
    static func loc(_ m: Re.Match, _ i: Int = 0) -> Int { m.r.range(at: i).location }
    static func endLoc(_ m: Re.Match, _ i: Int = 0) -> Int { m.r.range(at: i).location + m.r.range(at: i).length }

    /// Ergebnis: Sprecher-Nummer → Name
    public static func guess(_ segments: [Segment], participants: [String] = []) -> [Int: String] {
        // Teilnehmerliste: Nachname → Name (Reihenfolge der ersten Nennung, letzter Wert gewinnt wie associateBy)
        var knownKeys: [String] = []
        var known: [String: String] = [:]
        for p in participants {
            let k = surname(p)
            if k.isEmpty { continue }
            if known[k] == nil { knownKeys.append(k) }
            known[k] = p
        }
        var scoreOrder: [Int] = []
        var score: [Int: [(String, Int)]] = [:]
        var sayers: [String: Set<Int>] = [:]
        var titles: [String: String] = [:]
        var fullNames: [String: String] = [:]

        func vote(_ spk: Int, _ raw: String, _ w: Int) {
            let key0 = surname(raw)
            if key0.isEmpty || NOT_NAMES.contains(key0) { return }
            let key = snap(key0, knownKeys)
            if score[spk] == nil { score[spk] = []; scoreOrder.append(spk) }
            if let i = score[spk]!.firstIndex(where: { $0.0 == key }) { score[spk]![i].1 += w } else { score[spk]!.append((key, w)) }
        }
        func say(_ key: String, _ spk: Int) { sayers[snap(key, knownKeys), default: []].insert(spk) }
        func nextOther(_ i: Int, _ spk: Int) -> Segment? { segments.dropFirst(i + 1).first { $0.speakerId != spk } }
        func prevOther(_ i: Int, _ spk: Int) -> Segment? { segments.prefix(i).last { $0.speakerId != spk } }

        var lowerWords = Set<String>()
        for s in segments {
            for w in WORD.findall(s.text) where w.first.map({ $0.isLowercase }) == true { lowerWords.insert(w) }
        }
        for s in segments { for m in ARTIKEL.finditer(s.text) { lowerWords.insert(g(m, 1).lowercased()) } }
        func firstOk(_ w: String) -> Bool { plausible(w) && !lowerWords.contains(w.lowercased()) }

        var firstToFull: [String: String] = [:]
        for s in segments {
            let names = INTRO_STRONG.finditer(s.text).map { g($0, 1) } + INTRO_BIN.finditer(s.text).map { g($0, 2) }
            for name in names {
                let parts = SPACES.split(name)
                if parts.count == 2 && parts.allSatisfy({ plausible($0) }) && firstToFull[parts[0]] == nil { firstToFull[parts[0]] = parts[1] }
            }
        }
        var vocCount: [String: Int] = [:]
        for s in segments {
            var names: [String] = []
            if let m = VOC_START.search(s.text) { names.append(g(m, 1)) }
            if let m = VOC_END.search(s.text) { names.append(g(m, 1)) }
            if let t = THANKS.search(s.text), g(t, 1).isEmpty { names.append(g(t, 2)) }
            for w in names where firstOk(w) && known[w] == nil { vocCount[w, default: 0] += 1 }
        }
        func firstKey(_ w: String) -> String { firstToFull[w] ?? w }

        for (i, s) in segments.enumerated() {
            let text = initials(s.text, known), spk = s.speakerId
            let ns = text as NSString
            for m in INTRO_STRONG.finditer(text) {
                vote(spk, g(m, 1), 3)
                if g(m, 1).contains(" ") { fullNames[surname(g(m, 1))] = g(m, 1) }
            }
            for m in INTRO_BIN.finditer(text) {
                let name = g(m, 2), title = g(m, 1)
                let parts = SPACES.split(name)
                if !title.isEmpty || known[surname(name)] != nil || (parts.count == 2 && parts.allSatisfy({ firstOk($0) })) {
                    vote(spk, name, 3)
                    if !title.isEmpty { titles[surname(name)] = title }
                    if name.contains(" ") { fullNames[surname(name)] = name }
                }
            }
            for m in INTRO_ARTIKEL.finditer(text) where firstOk(g(m, 1)) { vote(spk, firstKey(g(m, 1)), 3) }
            let titled = TITLED.finditer(text)
            let thanks = THANKS.search(text)
            for (j, m) in titled.enumerated() {
                let key = surname(g(m, 2))
                if titles[key] == nil { titles[key] = g(m, 1) }
                let before = ns.substring(to: loc(m)).lowercased()
                if before.hasSuffix("ich bin ") || before.hasSuffix("hier spricht ") || before.hasSuffix("name ist ") { continue }
                say(key, spk)
                if g(m, 1) == "Herrn" { continue }
                let sentence = before.components(separatedBy: CharacterSet(charactersIn: ".?!")).last ?? ""
                let start = loc(m)
                if ((start >= 3 && sentence.contains("dank")) || (start < 3 && isReply(text) && i > 0)) && isVocative(ns, endLoc(m)) {
                    if let t = thanks, t.r.range(at: 2).location != NSNotFound, loc(t, 2) == loc(m, 2) { continue }
                    if let p = prevOther(i, spk) { vote(p.speakerId, key, 1) }
                    continue
                }
                let endAt: Int = {
                    let from = endLoc(m)
                    let r = SATZENDE.rx.firstMatch(in: text, range: NSRange(location: from, length: ns.length - from))
                    return r?.range.location ?? ns.length
                }()
                let later = titled.dropFirst(j + 1).contains { loc($0) > endAt }
                let next = later ? nil : nextOther(i, spk)
                // spricht danach erst dieselbe Stimme weiter, ist die Antwort unsicher: keine Stimme
                let ownNext = i + 1 < segments.count && segments[i + 1].speakerId == spk
                if let n = next, isVocative(ns, endLoc(m)) { if !ownNext { vote(n.speakerId, key, 1) } }
                // Anrede am Ende, danach spricht niemand mehr („…, (D)anke für die Übergabe, Frau Peters.“): vorige Stimme
                else if next == nil && !later && start >= 3 && isVocative(ns, endLoc(m)),
                        let p = prevOther(i, spk) { vote(p.speakerId, key, 1) }
            }
            if let m = thanks {
                var key = surname(g(m, 2))
                let ok: Bool
                if g(m, 1).isEmpty && known[key] == nil && (vocCount[key] ?? 0) >= 2 {
                    key = firstKey(key)
                    ok = true
                } else { ok = !g(m, 1).isEmpty || known[key] != nil }
                say(key, spk)
                if let p = prevOther(i, spk), ok { vote(p.speakerId, key, 1) }
            }
            for key in knownKeys {
                let k = NSRegularExpression.escapedPattern(for: key)
                // wer einen Namen der Liste nennt (ohne sich damit vorzustellen), ist nicht diese Person
                let nAll = Re("\(B)\(k)(?![\(L)])").finditer(text).count
                let nSelf = Re("(?:\(SELBST))\\s+(?:(?:Frau|Herr|Dr\\.)\\s+)*(?:[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?\\s+)?\(k)(?![\(L)])|\(B)\(k)\\s+hier(?![\(L)])")
                    .finditer(text).count
                if nAll > nSelf { say(key, spk) }
                if Re("(^[^\(L)]*\(k),|,\\s*\(k)\\s*[?!.]?\\s*$|\(OHNE_TITEL)\(B)\(k),\\s*\(FRAGE))").matches(text) {
                    say(key, spk)
                    if let n = nextOther(i, spk) { vote(n.speakerId, key, 1) }
                }
            }
            for rx in [VOC_START, VOC_END] {
                guard let m = rx.search(text) else { continue }
                if (vocCount[g(m, 1)] ?? 0) >= 2 {
                    let key = firstKey(g(m, 1))
                    say(key, spk)
                    if let n = nextOther(i, spk) { vote(n.speakerId, key, 1) }
                }
            }
        }
        for (key, spks) in sayers { for spk in spks { score[spk]?.removeAll { $0.0 == key } } }

        func display(_ key: String) -> String {
            if let k = known[key] { return k }
            if let f = fullNames[key] { return f }
            guard var t = titles[key] else { return key }
            if t.hasSuffix("n") { t.removeLast() }
            return "\(t == "Doktor" ? "Dr." : t) \(key)"
        }
        // Mehrere Runden: ist ein Name vergeben, zählen seine Hinweise bei den übrigen Stimmen nicht mehr
        var out: [Int: String] = [:]
        var used = Set<String>()
        while true {
            let restOrder = scoreOrder.filter { out[$0] == nil }
            var rest: [Int: [(String, Int)]] = [:]
            for spk in restOrder { rest[spk] = (score[spk] ?? []).filter { !used.contains($0.0) } }
            var holders: [String: Int] = [:]
            for spk in restOrder { for (k, _) in rest[spk] ?? [] { holders[k, default: 0] += 1 } }
            var candidates: [(Int, String, Int)] = []
            for spk in restOrder {
                let sorted = (rest[spk] ?? []).enumerated().sorted { a, b in
                    a.element.1 != b.element.1 ? a.element.1 > b.element.1 : a.offset < b.offset
                }.map { $0.element }
                guard let best = sorted.first else { continue }
                let second = sorted.count > 1 ? sorted[1].1 : 0
                if best.1 >= (holders[best.0] == 1 ? 1 : 2) && best.1 >= 2 * second { candidates.append((spk, best.0, best.1)) }
            }
            candidates.sort { a, b in a.2 != b.2 ? a.2 > b.2 : a.0 < b.0 }
            var added = false
            for (spk, key, _) in candidates {
                if out[spk] != nil || used.contains(key) { continue }
                out[spk] = display(key)
                used.insert(key)
                added = true
            }
            if !added {
                // Gleichstand auflösen: genau eine Stimme hat den umstrittenen Namen als einzigen Hinweis, alle anderen
                // mit diesem Namen haben einen ebenso starken anderen (wie sprechernamen.py)
                for k in holders.keys.sorted() where (holders[k] ?? 0) >= 2 {
                    let own = restOrder.filter { spk in let m = rest[spk] ?? []; return m.count == 1 && m[0].0 == k }
                    let others = restOrder.compactMap { rest[$0] }.filter { m in m.contains { $0.0 == k } && !(m.count == 1) }
                    let ok = others.allSatisfy { m in
                        let vk = m.first { $0.0 == k }!.1
                        return m.contains { $0.0 != k && $0.1 >= vk }
                    }
                    if own.count == 1 && others.count == (holders[k] ?? 0) - 1 && ok {
                        out[own[0]] = display(k)
                        used.insert(k)
                        added = true
                        break
                    }
                }
            }
            if !added { break }
        }
        var restNames = knownKeys.filter { !used.contains($0) }
        // eine Stimme mit verhörtem Namen außerhalb der Liste („Frau Rührig“) belegt den einzigen offenen Platz mit
        // gleichem Titel („Frau Ulrich“): übrig bleibt die Moderation („Herr Richter“)
        func ohneN(_ s: String) -> String { s.hasSuffix("n") ? String(s.dropLast()) : s }
        for k in used.sorted() {
            let t = ohneN(titles[k] ?? "")
            let same = restNames.filter { ohneN(known[$0]?.split(whereSeparator: { $0.isWhitespace }).first.map(String.init) ?? "") == t }
            if known[k] == nil && (t == "Frau" || t == "Herr") && same.count == 1 {
                restNames.removeAll { $0 == same[0] }
                // die Liste sagt, wer da ist: die Stimme heißt dann so wie dieser Platz
                let shown = display(k)
                for (s, n) in out where n == shown { out[s] = known[same[0]] }
            }
        }
        let restSpk = Set(segments.map { $0.speakerId }).subtracting(out.keys).sorted()
        if known.count >= 2 && !out.isEmpty && restNames.count == 1 && restSpk.count == 1 &&
            !(sayers[restNames[0]] ?? []).contains(restSpk[0]) {
            out[restSpk[0]] = known[restNames[0]]
        } else if known.count >= 2 && restSpk.count == 2 && restNames.count == 2 {
            // genau zwei Stimmen und zwei Personen auf der Liste, keine benannt: wer den einen Namen nennt
            // („Danke für die Übergabe, (Frau) Peters“), ist die andere Person
            let a = restNames[0], b = restNames[1]
            // verhörte Anrede in Kleinschrift („Frau übrig.“ für Frau Ulrich) zählt für den einzigen offenen Platz mit
            // diesem Titel: wer sie ausspricht, ist nicht diese Person (wie sprechernamen.py)
            var ext: [String: Set<Int>] = [:]
            for r in restNames { ext[r] = sayers[r] ?? [] }
            for g in segments {
                for m in VERHOERT.finditer(g.text) {
                    let t = m.group(1)!, w = m.group(2)!
                    let same = restNames.filter { r in
                        var f = String(known[r]!.split(separator: " ")[0]); if f.hasSuffix("n") { f.removeLast() }
                        return f == t
                    }
                    if same.count == 1 && !KEIN_NAME.contains(w) { ext[same[0]]!.insert(g.speakerId) }
                }
            }
            for (x, y) in [(a, b), (b, a)] {
                let sx = ext[x]!.intersection(restSpk)
                let sy = ext[y]!.intersection(restSpk)
                if sx.count == 1 && sy.intersection(sx).isEmpty && sy.subtracting(sx).isEmpty {
                    let s1 = sx.first!
                    let s2 = restSpk.first { $0 != s1 }!
                    out[s1] = known[y]; out[s2] = known[x]
                    break
                }
            }
        }
        return out
    }

    /// Unbenannte Sprecher („Person 2“, ohne Stimmprofil) mit Namen aus dem Gespräch (wie nameSpeakers in der App).
    public static func nameSpeakers(_ segments: [Segment], _ speakers: [Speaker], participants: [String] = [],
                                    note: Bool = false) -> [Speaker] {
        let guessed = note ? [:] : guess(segments, participants: participants)
        return speakers.map { s in
            if let n = guessed[s.id], s.profileId == nil, s.name.hasPrefix("Person ") { return Speaker(id: s.id, name: n, profileId: nil) }
            return s
        }
    }

    static func isReply(_ text: String) -> Bool { !text.contains("?") && !AN_JEMAND.matches(text) && ICH.matches(text) }

    /// Verhörter Name auf die Teilnehmerliste („Zelig“ → „Celik“): klanglich nächster Name oder eindeutig gleicher
    /// bzw. um einen Laut abweichender Kölner Code.
    static func snap(_ key: String, _ known: [String]) -> String {
        if known.isEmpty || known.contains(key) { return key }
        if let c = closest(key, known) { return c }
        let code = Vocabulary.colognePhonetic(key)
        let cands = known.filter { k in
            let ck = Vocabulary.colognePhonetic(k)
            return !code.isEmpty && (ck == code || (code.count >= 2 && ck.prefix(1) == code.prefix(1) && Vocabulary.levenshtein(ck, code) <= 1))
        }
        return cands.count == 1 ? cands[0] : key
    }

    /// Wie NameCanon.closest: klanglich nächster Name, eindeutig und nah genug
    static func closest(_ name: String, _ names: [String]) -> String? {
        let h = Vocabulary.sound(name)
        let scored = names.map { (Vocabulary.levenshtein(h, Vocabulary.sound($0)), $0) }
            .enumerated().sorted { a, b in a.element.0 != b.element.0 ? a.element.0 < b.element.0 : a.offset < b.offset }.map { $0.element }
        guard let (d, best) = scored.first else { return nil }
        if d == 0 { return best }
        let second = scored.count > 1 ? scored[1].0 : Int.max
        return d <= 2 && Double(d) / Double(max(h.plen, Vocabulary.sound(best).plen)) <= 0.35 && second > d ? best : nil
    }

    /// Name steht als Anrede: direkt gefolgt von Komma/Fragezeichen oder am Ende des Beitrags.
    static func isVocative(_ ns: NSString, _ end: Int) -> Bool {
        let after = String(ns.substring(from: end).drop { $0.isWhitespace })
        guard let f = after.first else { return true }
        return ",?!".contains(f) || (after.hasPrefix(".") && after.utf16.count <= 1)
    }

    /// „Frau Dr. Anna Becker“ → „Becker“
    static func surname(_ name: String) -> String {
        let drop: Set<String> = ["frau", "herr", "herrn", "dr", "prof", "doktor"]
        return name.split(separator: " ", omittingEmptySubsequences: false)
            .map { $0.trimmingCharacters(in: .whitespaces).prstrip(".,") }
            .filter { !$0.isEmpty && !drop.contains($0.lowercased()) }
            .last ?? ""
    }
}
