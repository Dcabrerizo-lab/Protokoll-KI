import Foundation

/// Regeln zur Nachbearbeitung der Aufgaben anhand des Transkripts, wortgleich mit transkriptregeln.py am PC und
/// engine/TranscriptRules.kt der App (nur der Teil, den die Aufgaben-Nachbearbeitung braucht): Zusagen und Aufträge im
/// Gespräch erkennen und als Aufgabe formulieren, Fristen nur übernehmen, wenn sie im Gespräch stehen, Ablauf der
/// Sitzung und Erledigtes aussortieren. Prüfung über Fixtures/aufgaben_paritaet.json.
public enum TranscriptRules {

    static let L = #"[^\W\d_]"#            // \p{L}
    static let LD = #"[^\W_]"#             // [\p{L}\d]
    static let LH = #"(?:[^\W\d_]|-)"#     // [\p{L}-]
    static let S = #"[ \t\n\x0B\f\r]"#     // \s der JVM (nur ASCII-Leerraum)

    /// Wie _rx in transkriptregeln.py: \s wie in der App nur ASCII-Leerraum
    static func rx(_ pattern: String, _ ignoreCase: Bool = false) -> Re {
        Re(pattern.replacingOccurrences(of: #"\s"#, with: S), ignoreCase: ignoreCase)
    }

    static let months = "januar|februar|märz|april|mai|juni|juli|august|september|oktober|november|dezember"

    /// Satzgrenze: Leerraum nach ".", "?" oder "!" – aber nicht im Datum ("bis zum 20. Dezember")
    static let sentenceRe = rx([#"(?<=[.?!])(?!(?<=\d\.)\s+(?i:"#, months, #")(?!"#, L, #"))\s+"#].joined())

    public static func sentences(_ text: String) -> [String] { sentenceRe.split(text) }

    static let numbers: [String: Int] = [
        "null": 0, "keine": 0, "keiner": 0, "niemand": 0, "ein": 1, "eine": 1, "einer": 1,
        "eins": 1, "einen": 1, "zwei": 2, "drei": 3, "vier": 4, "fünf": 5, "sechs": 6,
        "sieben": 7, "acht": 8, "neun": 9, "zehn": 10, "elf": 11, "zwölf": 12,
        "dreizehn": 13, "vierzehn": 14, "fünfzehn": 15, "sechzehn": 16, "siebzehn": 17,
        "achtzehn": 18, "neunzehn": 19, "zwanzig": 20,
    ]
    static let intRe = Re("[+-]?[0-9]+")

    static func number(_ w: String) -> Int? {
        if intRe.fullMatch(w), let n = Int(w), n >= 0, n <= 999 { return n }
        return numbers[w.lowercased()]
    }

    static let stop: Set<String> = ["über", "wird", "werden", "wurde", "eine", "einen", "einem", "einer", "dass", "sich",
        "nicht", "noch", "dann", "auch", "abstimmung", "antrag", "angenommen", "abgelehnt", "beschluss",
        "beschlossen", "stimmen", "enthaltung", "enthaltungen", "einstimmig", "euro", "jahr", "danke", "euch",
        "ihnen", "gerne", "ordnung", "prima", "okay", "genau", "alles", "klar", "selbstverständlich", "selbst"]
    static let stemRe = rx([LD, "{4,}"].joined())

    static func stems(_ t: String) -> Set<String> {
        Set(stemRe.findall(t.lowercased()).filter { !stop.contains($0) }.map { $0.pslice(0, 5) })
    }

    static func cap(_ s: String) -> String { s.pslice(0, 1).uppercased() + s.pslice(1) }

    // MARK: Wer ist wer

    static let address = rx([#"\b(Frau|Herr)\s+(?:Dr\.\s+)?([A-ZÄÖÜ]"#, LH, "{1,30})"].joined())

    static func formal(_ title: String, _ name: String) -> String { "\(title == "Herrn" ? "Herr" : title) \(name)" }

    static let selfCommit = rx([#"\b(mache ich|übernehme ich|erledige ich|kläre ich|das kann ich|ich kümmere mich|ich übernehme|ich mache|"#, #"ich schreibe|ich melde|ich messe|ich rufe|ich kläre|ich erstelle|ich bestelle|ich organisiere|ich trage|"#, #"ich dokumentiere|ich schicke|ich sende|ich frage|ich gebe|ich bereite|ich prüfe|ich besorge|ich hole|"#, #"ich buche|ich lade|ich sammle|ich kontrolliere|ich informiere|ich kontaktiere|ich plane|ich bringe|"#, #"ich kaufe|ich reserviere|ich verschicke|ich sorge|ich aktualisiere|ich überprüfe|ich spreche|ich bereite)\b"#].joined(), true)
    static let request = rx([#"\b(?i:können|könnten|würden|kümmern|übernehmen|holen|schalten|erstellen|bestellen|klären|"#, #"laden|melden|schicken|senden|prüfen|bereiten|organisieren|tragen|rufen|schreiben)\s+Sie\b"#].joined())

    public enum Kind: String, Sendable { case SELF, REQUEST, ASSIGN, PLEASE }

    public struct Commitment: Equatable, Sendable {
        public let ref: Int
        public let sentence: String
        public let kind: Kind
    }

    static let staffVerbs = ["übernimmt|organisiert|beantragt|kümmert sich|klärt|erstellt|bestellt|fordert|ruft|schreibt|meldet|", "prüft|kontaktiert|informiert|besorgt|holt|plant|dokumentiert|trägt|schickt|lädt"].joined()
    /// Wie staffVerbs, das End-t darf fehlen („Frau Schmidt beantrag …“, Lärm)
    static let staffVerbsLoose = staffVerbs.components(separatedBy: "|").map { v -> String in
        let w = v.components(separatedBy: " ")[0]
        return (w.hasSuffix("t") ? w + "?" : w) + v.pslice(w.plen)
    }.joined(separator: "|")
    static let staffDoes = rx([#"\b(?:Frau|Herr)\s+(?:Dr\.\s+)?[A-ZÄÖÜ]"#, LH, #"{1,30}\s+(?:"#, staffVerbsLoose, #")\b"#].joined())
    static let pleaseDo = rx([#"\bbitte\s+(?:"#, LH, #"+\s+){0,5}"#, L, #"+(?:en|ern|eln)\s*[.!]?$"#].joined(), true)
    static let anaphoric = rx([#"^(?:ja|gut|okay|gerne|klar)?\s*,?\s*(?:das|die|den|dies|es)\s+"#, #"(?:kann|mache|übernehme|erledige|kläre|machen)\s+(?:ich|wir)\b"#].joined(), true)
    static let doneByMe = rx(#"^(.{8,}?),\s*(?:das|die|den|dies)\s+(?:mache|übernehme|erledige|kläre)\s+ich\s*(.*)$"#, true)
    static let mustFirst = rx(#"^(muss|müssen|sollte|sollten)\s+(der|die|das|den|ein|eine)\s+(\S+)\s+(.+)$"#, true)
    static let confirm = rx([#"^\s*(?:ja|jawohl|gerne|gern|mache ich|in ordnung|okay|ok|verstanden|klar|alles klar|"#, #"wird gemacht|geht klar)\b"#].joined(), true)
    static let andStaffVerb = rx([#",?\s+und\s+(?=(?:"#, staffVerbs, #")\b)"#].joined())

    /// Sätze, die eine Aufgabe vergeben oder zusagen (Selbstverpflichtung mit Inhalt, Bitte an jemanden, Zuweisung in
    /// dritter Person, Bitte ohne Person). Bloße Zusagen ohne Inhalt ("Ja, mache ich.") zählen nicht.
    public static func commitments(_ segments: [Segment]) -> [Commitment] {
        var out: [Commitment] = []
        for (i, seg) in segments.enumerated() {
            for raw in sentences(seg.text) {
                let sen = raw.pstrip
                if sen.isEmpty { continue }
                let content = stems(selfCommit.sub(sen) { _ in " " }).count
                let kind: Kind?
                if anaphoric.matches(sen) { kind = nil }          // "Das kann ich machen" – Inhalt steht im Beitrag davor
                else if request.matches(sen) { kind = .REQUEST }
                else if staffDoes.matches(sen) { kind = .ASSIGN }
                else if selfCommit.matches(sen) && content >= 2 { kind = .SELF }
                else if pleaseDo.matches(sen) { kind = .PLEASE }
                else { kind = nil }
                guard let k = kind else { continue }
                let c = Commitment(ref: i, sentence: sen, kind: k)
                out += k == .ASSIGN ? splitAssignment(c) : [c]
            }
        }
        return out
    }

    /// "Frau Wolf fordert … an und bestellt …" -> zwei Aufträge an Frau Wolf
    static func splitAssignment(_ c: Commitment) -> [Commitment] {
        guard let m = staffDoes.search(c.sentence), let a = address.search(m.group(0) ?? "") else { return [c] }
        let name = a.group(0) ?? ""
        let parts = andStaffVerb.split(c.sentence.pslice(m.start()))
        if parts.count < 2 { return [c] }
        return [Commitment(ref: c.ref, sentence: c.sentence.pslice(0, m.start()) + parts[0], kind: c.kind)]
            + parts.dropFirst().map { Commitment(ref: c.ref, sentence: "\(name) \($0)", kind: c.kind) }
    }

    /// Antwort auf eine Bitte ("Ja, mache ich bis Mittwoch.", "In Ordnung, …")
    public static func isConfirmation(_ text: String) -> Bool { confirm.matches(text) || selfCommit.matches(text) }

    static func sentenceFor(_ taskText: String, _ text: String) -> String {
        let sens = sentences(text).filter { !$0.pstrip.isEmpty }
        if sens.count <= 1 || taskText.pstrip.isEmpty { return text }
        let w = stems(taskText)
        var best = sens[0], bestScore = -1
        for s in sens {
            let sc = stems(s).intersection(w).count
            if sc > bestScore { best = s; bestScore = sc }
        }
        return stems(best).intersection(w).isEmpty ? text : best
    }

    /// Name aus einer Zuweisung im Satz ("Frau Albers übernimmt …"), sonst nil
    public static func assignee(_ sentence: String) -> String? {
        guard let m = staffDoes.search(sentence), let a = address.search(m.group(0) ?? "") else { return nil }
        return formal(a.group(1) ?? "", a.group(2) ?? "")
    }

    // MARK: Zuständige aus dem Beleg (wie ownerFromRef/explicitOwner in TranscriptRules.kt und transkriptregeln.py)

    static let staffVerbAfter = rx([#"^\s+(?:"#, staffVerbsLoose, #")\b"#].joined())
    static let bareVocative = rx([#"^\s+(?:bitte\s+)?(?i:können|könnten|würden|kümmern|übernehmen|holen|schalten|erstellen|bestellen|"#, #"klären|laden|melden|schicken|senden|prüfen|bereiten|organisieren|tragen|rufen|schreiben|wie)"#, #"\s+(?:Sie|sieht|geht)\b"#].joined())
    static let secondPerson = rx(#"\b(Sie|Ihnen|Ihr|Ihre|Ihren|bitte)\b"#)
    /// "Frau X, ich habe …": Anrede, aber die Sprecherin redet von sich – keine Zuweisung an Frau X
    static let selfAfter = rx(#"^,\s*(?:ich|wir)\b"#, true)
    static let bitteRe = rx(#"(?:^Bitte\s+|\bbitte\s+)"#)
    static let mirRe = rx(#"\b(?:mir|Mir|mich|Mich)\b"#)
    static let labelRe = Re(#"^(?:Person|Sprecher(?:in)?) \d+$"#)
    // „mir … schicken“: Empfänger mit „an“ vor das Verb (P2026-12-41, wie _MIR_SEND in transkriptregeln.py)
    // nur Versand-Verben, nicht bei „mir und Frau Kern“ (P2026-12-53)
    static let mirSendRe = rx(#"^(.*?)\b[Mm]ir\s+(?!(?:und|oder|sowie)\b)(.*?)\s*\b(schicken|senden|zuschicken|zusenden|mailen|weiterleiten)([.!]?)$"#)

    /// Aus einer Bitte gebildete Aufgabe ohne Gesprächsform: "bitte" weg, "mir"/"mich" = wer bat (wenn namentlich bekannt)
    public static func ichBezug(_ text: String, _ speaker: String?) -> String {
        var t = bitteRe.sub(text, "")
        if let sp = speaker, !labelRe.matches(sp) {
            let s = sp.hasPrefix("Herr ") ? "Herrn " + sp.dropFirst(5) : sp      // mir/mich: Dativ/Akkusativ
            if let m = mirSendRe.search(t.pstrip), !mirRe.matches((m.group(1) ?? "") + (m.group(2) ?? "")) {
                t = "\(m.group(1) ?? "") \(m.group(2) ?? "") an \(s) \(m.group(3) ?? "")\(m.group(4) ?? "")"
                    .components(separatedBy: .whitespaces).filter { !$0.isEmpty }.joined(separator: " ")
            } else {
                t = mirRe.sub(t) { _ in s }
            }
        }
        return t.pstrip.isEmpty ? text : cap(t.pstrip)
    }

    static func after(_ m: Re.Match) -> String { m.ns.substring(from: m.utf16Range.location + m.utf16Range.length) }

    static func sentenceAround(_ text: String, _ pos: Int) -> String {
        let ns = text as NSString
        let marks = CharacterSet(charactersIn: ".?!")
        let back = ns.rangeOfCharacter(from: marks, options: .backwards, range: NSRange(location: 0, length: min(max(pos - 1, 0) + 1, ns.length)))
        let start = back.location == NSNotFound ? 0 : back.location + 1
        let fwd = ns.rangeOfCharacter(from: marks, options: [], range: NSRange(location: min(pos, ns.length), length: ns.length - min(pos, ns.length)))
        let end = fwd.location == NSNotFound ? ns.length : fwd.location + 1
        return ns.substring(with: NSRange(location: start, length: max(end - start, 0)))
    }

    /// "Frau X, …" (Anrede mit Komma/Fragezeichen) oder "Frau X beantragt …" (Zuweisung), sonst nil
    public static func assignedName(_ sentence: String) -> String? {
        for m in address.finditer(sentence) {
            let a = after(m)
            if selfAfter.matches(a) { continue }
            if let c = a.first, ",?!".contains(c) { return formal(m.group(1) ?? "", m.group(2) ?? "") }
            if staffVerbAfter.matches(a) || bareVocative.matches(a) { return formal(m.group(1) ?? "", m.group(2) ?? "") }
        }
        return nil
    }

    static func vocativeName(_ text: String) -> String? {
        for m in address.finditer(text) {
            let a = after(m)
            let comma = a.first.map { ",?".contains($0) } ?? false
            if (comma || bareVocative.matches(a)) && secondPerson.matches(sentenceAround(text, m.utf16Range.location)) {
                return formal(m.group(1) ?? "", m.group(2) ?? "")
            }
        }
        return nil
    }

    static func selfRequest(_ sentence: String) -> (Bool, Bool, Int?, Int?) {
        let selfAt = selfCommit.search(sentence)?.start()
        let reqAt = [request.search(sentence)?.start(), pleaseDo.search(sentence)?.start()].compactMap { $0 }.min()
        let isSelf = selfAt != nil && (reqAt == nil || selfAt! < reqAt!)
        let isRequest = reqAt != nil && (selfAt == nil || reqAt! < selfAt!)
        return (isSelf, isRequest, selfAt, reqAt)
    }

    /// Zuständige Person aus dem Beleg: Anrede/Zuweisung, Selbstverpflichtung oder Bitte an das Gegenüber; sonst nil
    public static func ownerFromRef(_ ref: Int, _ segments: [Segment], _ names: (Int) -> String?, _ label: (Int) -> String,
                                    _ taskText: String = "") -> String? {
        guard segments.indices.contains(ref) else { return nil }
        let seg = segments[ref]
        func who(_ spk: Int) -> String { names(spk) ?? label(spk) }
        let sentence = sentenceFor(taskText, seg.text)
        if let name = assignedName(sentence), name.lowercased() != (names(seg.speakerId) ?? "").lowercased(),
           name.lowercased() != label(seg.speakerId).lowercased() { return name }
        let (isSelf, isRequest, _, _) = selfRequest(sentence)
        if isSelf && !isRequest {
            // Bloße Zusage ("Ja, das mache ich.") auf eine Bitte mit Anrede: die angesprochene Person
            if stems(selfCommit.sub(sentence, " ")).isEmpty, ref > 0, segments[ref - 1].speakerId != seg.speakerId,
               let v = vocativeName(segments[ref - 1].text) { return v }
            return who(seg.speakerId)
        }
        if isRequest && !isSelf {
            // Bitte ohne Namen: gemeint ist das Gegenüber (wer direkt antwortet, sonst wer zuvor sprach)
            for i in [ref + 1, ref - 1] where segments.indices.contains(i) && segments[i].speakerId != seg.speakerId {
                return who(segments[i].speakerId)
            }
        }
        return nil
    }

    /// Eindeutige Zuweisung im Belegsatz, die eine Namensangabe des Modells überstimmt
    public static func explicitOwner(_ ref: Int, _ segments: [Segment], _ names: (Int) -> String?, _ taskText: String) -> String? {
        guard segments.indices.contains(ref) else { return nil }
        let seg = segments[ref]
        let sentence = sentenceFor(taskText, seg.text)
        let shared = stems(sentence).intersection(stems(taskText)).count
        if shared < 1 { return nil }
        if let name = assignedName(sentence), name.lowercased() != (names(seg.speakerId) ?? "").lowercased() { return name }
        if shared < 2 { return nil }
        let (_, _, selfAt, reqAt) = selfRequest(sentence)
        guard let sa = selfAt else { return nil }
        return reqAt == nil || sa < reqAt! ? names(seg.speakerId) : nil
    }

    /// Hat die Person spk im Umfeld des Belegs selbst etwas zugesagt?
    public static func selfCommittedNear(_ spk: Int, _ ref: Int, _ segments: [Segment]) -> Bool {
        [ref - 1, ref, ref + 1].contains { segments.indices.contains($0) && segments[$0].speakerId == spk && selfCommit.matches(segments[$0].text) }
    }

    // MARK: Aufgabentext aus einem Satz

    static let filler = rx([#"^(?:dann vereinbaren wir|dann beschließen wir|wir vereinbaren|wir beschließen|vereinbaren wir|"#, #"beschließen wir|noch ein hinweis|unter verschiedenes|in ordnung|sehr gut|vereinbart|allgemein|"#, #"außerdem|ja|gut|prima|okay|ok|genau|also|und|dann|danke)\s*[,:]?\s+"#].joined(), true)
    static let vocativeStart = rx([#"^(?:Frau|Herr)\s+(?:Dr\.\s+)?"#, LH, #"+(?:\s*,\s*|\s+(?=(?:bitte\s+)?"#, L, #"+\s+Sie\b))"#].joined())
    static let modalQ = rx(#"^(?:können|könnten|würden)\s+Sie\s+(?:bitte\s+)?(.+)$"#, true)
    static let imperative = rx(["^(?:bitte\\s+)?(", L, #"+(?:en|ern|eln))\s+Sie\s+(sich\s+)?(?:bitte\s+)?(.+)$"#].joined(), true)
    static let firstPerson = rx([#"^(?:das\s+)?ich\s+("#, L, #"+e)\s+(mich\s+)?(.+)$"#].joined(), true)
    static let andFirst = rx(["^(", L, #"+e)\s+(.+)$"#].joined())
    static let thirdPerson = rx([#"\b(?:Frau|Herr)\s+(?:Dr\.\s+)?[A-ZÄÖÜ]"#, LH, #"{1,30}\s+("#, staffVerbs, #")\s+(.+)$"#].joined())
    static let andThird = rx(["^(", staffVerbs, #")\s+(.+)$"#].joined())
    static let pleaseTail = rx(#"^(.*?),?\s*bitte\s+(.+)$"#, true)
    static let und = rx(#"\s+und\s+"#)
    static let ws = rx(#"\s+"#)
    static let particles: Set<String> = ["an", "auf", "aus", "ab", "ein", "zu", "vor", "nach", "mit", "weiter", "fest", "zurück",
                                         "um", "her", "hin", "weg", "los", "durch", "bereit", "fertig", "vorbei"]
    static let irregular3sg: [String: String] = ["übernimmt": "übernehmen", "trägt": "tragen", "lädt": "laden",
                                                 "nimmt": "nehmen", "gibt": "geben", "hält": "halten", "kümmert sich": "kümmern"]
    static let notVerb: Set<String> = ["eine", "keine", "seine", "ihre", "meine", "deine", "unsere", "alle", "beide", "diese",
        "jede", "welche", "einige", "viele", "andere", "dieselbe", "solche", "manche", "jene", "derselbe", "sowie", "ebenfalls"]

    /// Teilt wie Kotlin split(limit = 2) / Pythons re.split(maxsplit=1)
    static func split2(_ re: Re, _ s: String) -> [String] {
        guard let m = re.search(s) else { return [s] }
        return [s.pslice(0, m.start()), s.pslice(m.end())]
    }

    static func g(_ m: Re.Match, _ i: Int) -> String { m.group(i) ?? "" }

    static func inf1sg(_ v: String) -> String {
        if !v.hasSuffix("iere") && (v.hasSuffix("ere") || v.hasSuffix("ele")) { return v.pslice(0, -1) + "n" }   // kümmere -> kümmern
        if v.plen > 3 && v.hasSuffix("le"), let c = v.pslice(-3, -2).unicodeScalars.first,
           !"aeiouäöü".unicodeScalars.contains(c) { return v.pslice(0, -2) + "eln" }                          // sammle -> sammeln
        return v + "n"
    }

    static func inf3sg(_ v: String) -> String {
        if let irr = irregular3sg[v.lowercased()] { return irr }
        if v.hasSuffix("iert") { return v.pslice(0, -1) + "en" }
        if v.hasSuffix("ert") || v.hasSuffix("elt") { return v.pslice(0, -1) + "n" }
        if v.hasSuffix("det") || v.hasSuffix("tet") { return v.pslice(0, -2) + "en" }
        if v.hasSuffix("t") { return v.pslice(0, -1) + "en" }
        return v
    }

    /// "alle bis Freitag ein" + "laden" -> "alle bis Freitag einladen"
    static func verbLast(_ rest: String, _ verb: String, _ reflexive: Bool) -> String {
        var words = ws.split(rest.pstrip)
        var particle: String? = nil
        if let last = words.last?.lowercased(), particles.contains(last), words.count > 1 {
            particle = last
            words.removeLast()
        }
        let v = (particle ?? "") + verb.lowercased()
        return (reflexive ? "sich " : "") + (words + [v]).joined(separator: " ")
    }

    /// Formuliert eine Zusage oder einen Auftrag als Aufgabe im Infinitiv, ohne Sprachmodell
    /// ("Können Sie den Dienstplan bis Mittwoch aushängen?" -> "Den Dienstplan bis Mittwoch aushängen").
    public static func phraseTask(_ sentence: String) -> String {
        var t = sentence.pstrip.prstrip(".!? ")
        for _ in 0..<4 { t = filler.sub(t) { _ in "" } }
        t = vocativeStart.sub(t) { _ in "" }
        for _ in 0..<2 { t = filler.sub(t) { _ in "" } }
        var out: String? = nil
        if let m = doneByMe.search(t) {
            let tail = g(m, 2).pstrip
            let body = mustFirst.sub(g(m, 1).pstrip) { x in "\(g(x, 2)) \(g(x, 3)) \(g(x, 1).lowercased()) \(g(x, 4))" }
            out = body + (tail.isEmpty ? "" : " (\(tail))")
        }
        if out == nil, let m = modalQ.search(t) { out = g(m, 1) }
        if out == nil, let m = imperative.search(t) {
            let parts = split2(und, g(m, 3))
            let first = verbLast(parts[0], g(m, 1), !g(m, 2).pstrip.isEmpty)
            if parts.count == 2 {
                if let m2 = imperative.search(parts[1].pstrip) {
                    out = "\(first) und \(verbLast(g(m2, 3), g(m2, 1), !g(m2, 2).pstrip.isEmpty))"
                } else { out = "\(first) und \(parts[1])" }
            } else { out = first }
        }
        if out == nil, let m = firstPerson.search(t) {
            let parts = split2(und, g(m, 3).components(separatedBy: ", bitte ")[0])
            let first = verbLast(parts[0], inf1sg(g(m, 1)), !g(m, 2).pstrip.isEmpty)
            if parts.count == 2 {
                if let m2 = andFirst.search(parts[1].pstrip), g(m2, 1).plen >= 4, !notVerb.contains(g(m2, 1).lowercased()),
                   g(m2, 1).unicodeScalars.first?.isLowerP == true {
                    out = "\(first) und \(verbLast(g(m2, 2), inf1sg(g(m2, 1)), false))"
                } else { out = "\(first) und \(parts[1])" }
            } else { out = first }
        }
        if out == nil, let m = thirdPerson.search(t) {
            let prefix = t.pslice(0, m.start()).pstrip.prstrip(",: ")
            let verb = g(m, 1)
            let parts = split2(und, g(m, 2).components(separatedBy: ", bitte ")[0])
            let first = verbLast(parts[0], inf3sg(verb), verb.hasPrefix("kümmert"))
            var body = first
            if parts.count == 2 {
                if let m2 = andThird.search(parts[1].pstrip) {
                    body = "\(first) und \(verbLast(g(m2, 2), inf3sg(g(m2, 1)), false))"
                } else { body = "\(first) und \(parts[1])" }
            }
            out = !prefix.isEmpty && !filler.matches(prefix + " ") ? "\(body) (\(prefix))" : body
        }
        if out == nil, let m = pleaseTail.search(t), pleaseDo.matches(t) {
            let ctx = g(m, 1).pstrip.prstrip(",:")
            let todo = g(m, 2).pstrip
            out = ctx.isEmpty ? todo : todo.contains(" ") ? "\(todo) (\(ctx))" : "\(ctx): \(todo)"
        }
        let clean = ws.sub((out ?? t).replacingOccurrences(of: ",", with: "")) { _ in " " }.pstrip
        return cap(clean)
    }

    // MARK: Fristen

    static let deadline = rx([#"\bbis\s+(?=((?:zum|zur|spätestens|ende|anfang|mitte|nächsten|nächste|kommenden|kommende|"#, #"übermorgen|morgen|heute)?\s*[^.,;!?]{2,28}))"#].joined(), true)
    static let ordinals = ["erst", "zweit", "dritt", "viert", "fünft", "sechst", "siebt", "acht", "neunt", "zehnt",
        "elft", "zwölft", "dreizehnt", "vierzehnt", "fünfzehnt", "sechzehnt", "siebzehnt", "achtzehnt", "neunzehnt",
        "zwanzigst", "einundzwanzigst", "zweiundzwanzigst", "dreiundzwanzigst", "vierundzwanzigst", "fünfundzwanzigst",
        "sechsundzwanzigst", "siebenundzwanzigst", "achtundzwanzigst", "neunundzwanzigst", "dreißigst", "einunddreißigst"]
    // nach Länge absteigend, bei gleicher Länge in Listenfolge (wie sortedByDescending / sorted(reverse=True))
    static let ordAlt = ordinals.enumerated().sorted { a, b in
        a.element.plen != b.element.plen ? a.element.plen > b.element.plen : a.offset < b.offset
    }.map { $0.element }.joined(separator: "|")
    static let ordinalDate = rx([#"\b("#, ordAlt, #")(?:e|en|er|es|em)\s+("#, months, #")\b"#].joined(), true)
    static let monthEnd = rx([#"\b("#, months, #")ende\b"#].joined(), true)
    static let dayOnly = rx(#"zum\s+\d{1,2}\.?"#, true)             // nur als Ganzes (fullMatch)
    static let dottedDate = rx([#"(\d{1,2})\.\s+("#, months, #")\b"#].joined(), true)
    static let dayMonth = rx([#"(\d{1,2})\s+("#, months, #")\b"#].joined(), true)
    static let thisWeek = rx(#"\b(?:in\s+)?(?:noch\s+)?diese[rn]?\s+woche\b"#, true)
    static let ordinalDay = rx([#"\b(zum|am|ab)\s+("#, ordAlt, #")(?:e|en|er|es|em)\b(?!\s+(?:mal|schritt|punkt|teil|termin))"#].joined(), true)
    static let dayPart = rx(#"\b(montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag)(morgen|vormittag|mittag|nachmittag|abend)\b"#, true)
    static let card = ["zwei|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf|dreizehn|vierzehn|fünfzehn|sechzehn|siebzehn|", "achtzehn|neunzehn|zwanzig"].joined()
    static let clock = rx([#"\b(?:"#, card, #")\s+uhr\b"#].joined(), true)
    static let past = rx(#"\b(?:hat|hatte|hatten|haben|war|waren|wurde|wurden)\b"#, true)
    static let cardinal = rx([#"\b("#, card, #")\b"#].joined(), true)
    static let softDue = rx([#"(?<!guten\s)\b(in\s+(?:einem|einer|zwei|drei|vier|fünf|sechs|acht|zehn|\d+)\s+"#, #"(?:tagen|tag|wochen|woche|monaten|monat)|heute(?:\s+noch)?|übermorgen|morgen(?:\s+früh)?|"#, #"nächste[nr]?\s+woche|(?:noch\s+)?diese\s+woche|täglich|um\s+(?:\d{1,2}|"#, card, #")\s+uhr)\b"#].joined(), true)
    static let dueFiller: Set<String> = ["bis", "zum", "zur", "ende", "anfang", "mitte", "spätestens", "noch", "nach", "der",
                                         "dem", "den", "des", "möglichst", "etwa", "ca", "am", "im", "in"]
    static let timeWord = rx([#"\d|\b(?:"#, months, #"|montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag|heute|morgen|übermorgen|woche|"#, #"wochen|monat|monats|monaten|tag|tagen|jahr|jahres|quartal|sitzung|treffen|besprechung|uhr|ende|anfang|mitte|"#, #"täglich|wöchentlich|monatlich|sofort|umgehend|zeitnah|bald|nächste"#, L, #"*|kommende"#, L, #"*|vor|"#, #"nach\s+(?:der|dem)\s+(?:sitzung|treffen|besprechung|urlaub|ferien)|ferien|urlaub|wochenende|feiertag"#, L, #"*|"#, #"weihnacht"#, L, #"*|ostern|silvester|früh|mittag|abend|nachmittag|vormittag)\b"#].joined(), true)
    static let bareMonth = rx([#"^\s*(?:im\s+|bis\s+)?("#, months, #")\s*$"#].joined(), true)
    static let ldRe = rx([LD, "+"].joined())
    static let digitsRe = Re(#"\d+"#)

    static func ordIndex(_ s: String) -> Int { (ordinals.firstIndex(of: s.lowercased()) ?? -1) + 1 }

    /// "um vierzehn Uhr" -> "um 14 Uhr" (nur für Vergleiche und Uhrzeiten)
    static func cardinals(_ text: String) -> String {
        cardinal.sub(text) { m in number(m.group(0) ?? "").map { String($0) } ?? (m.group(0) ?? "") }
    }

    /// "zum zwanzigsten Dezember" -> "zum 20. Dezember", "bis zum fünfzehnten" -> "bis zum 15."
    public static func normalizeOrdinals(_ text: String) -> String {
        let t = ordinalDate.sub(dayPart.sub(text, #"\1 \2"#)) { m in "\(ordIndex(g(m, 1))). \(g(m, 2))" }
        return ordinalDay.sub(t) { m in "\(g(m, 1)) \(ordIndex(g(m, 2)))." }
    }

    /// Frist: "zwanzigsten Dezember" -> "20. Dezember", "möglichst diese Woche" -> "Ende dieser Woche".
    public static func normalizeDue(_ text: String) -> String {
        var t = monthEnd.sub(normalizeOrdinals(text)) { m in "Ende \(cap(g(m, 1)))" }
        if thisWeek.matches(t) && !t.lowercased().contains("ende") { t = "Ende dieser Woche" }
        return clock.sub(t) { m in cardinals(m.group(0) ?? "") }
    }

    /// "Januar", obwohl "bis Ende Januar" gesagt wurde -> "Ende Januar"
    public static func expandMonth(_ due: String, _ context: String) -> String {
        guard let m = bareMonth.search(due) else { return due }
        let month = g(m, 1)
        var q: [String] = []
        for x in rx([#"\b(Ende|Anfang|Mitte)\s+"#, month, #"\b"#].joined(), true).finditer(context) {
            let v = g(x, 1).lowercased()
            if !q.contains(v) { q.append(v) }
        }
        return q.count == 1 ? "\(cap(q[0])) \(cap(month))" : due
    }

    /// Steht die Frist des Modells so im Gespräch? Erfundene oder umgerechnete Angaben gelten als nicht belegt.
    public static func dueSupported(_ due: String, _ context: String) -> Bool {
        let words = ldRe.findall(normalizeDue(due).lowercased()).filter { w in
            !dueFiller.contains(w) && (w.plen >= 2 || w.unicodeScalars.first?.isDigitP == true)
        }
        if words.isEmpty { return true }
        if !timeWord.matches(normalizeDue(due)) { return false }
        let ctx = cardinals(normalizeOrdinals(dayPart.sub(context, #"\1 \2"#))).lowercased()
        let ctxNumbers = Set(digitsRe.findall(ctx).map { $0.plstrip("0") })
        let nums = words.filter { w in w.unicodeScalars.allSatisfy { $0.isDigitP } }.map { $0.plstrip("0") }
        if nums.contains(where: { !$0.isEmpty && !ctxNumbers.contains($0) }) { return false }
        let ctxWords = Set(ldRe.findall(ctx))
        return words.contains { w in ctxWords.contains { x in
            x == w || (min(x.plen, w.plen) >= 4 && (x.hasPrefix(w) || w.hasPrefix(x)) && abs(x.plen - w.plen) <= 2)
        } }
    }

    /// Zeitangabe ohne "bis" ("in zwei Wochen", "heute noch", "um vierzehn Uhr", "täglich"), nur wenn eindeutig.
    public static func softDeadline(_ text: String) -> String? {
        var keys: [String] = [], first: [String] = []
        for m in softDue.finditer(text) {
            let v = (m.group(0) ?? "").pstrip
            if !keys.contains(v.lowercased()) { keys.append(v.lowercased()); first.append(v) }
        }
        guard first.count == 1 else { return nil }
        let one = first[0]
        return normalizeDue(one.lowercased().hasSuffix("uhr") ? cardinals(one) : one)
    }

    /// Zeitangabe aus dem ganzen Satz, wenn er kein Geschehen schildert ("kommt morgen früh, bitte annehmen")
    public static func eventDeadline(_ sentence: String) -> String? { past.matches(sentence) ? nil : softDeadline(sentence) }

    /// Eindeutige Frist aus dem Beleg ("bis Freitag", "bis Ende März"), sonst nil.
    public static func deadlineFromRef(_ raw: String, _ meeting: Dates.Day) -> String? {
        let text = dottedDate.sub(normalizeOrdinals(raw), #"\1 \2"#)
        var found: [String] = []
        for m in deadline.finditer(text) {
            let words = ws.split(g(m, 1).pstrip)
            let cands = (1...min(4, words.count)).map { words.prefix($0).joined(separator: " ") }
            var hit = cands.first(where: { Dates.parse($0, meeting) != nil || $0.lowercased().hasSuffix("sitzung") })
            if hit == nil { hit = cands.first(where: { dayOnly.fullMatch($0) }) }
            if let h = hit, !found.contains(h) { found.append(h) }
        }
        guard found.count == 1 else { return nil }
        let it = dayMonth.sub(found[0], #"\1. \2"#)
        return dayOnly.fullMatch(it) && !it.hasSuffix(".") ? it + "." : it
    }

    // MARK: Erledigtes, Ablauf

    static let stateDone = rx([#"\b(?:ist|sind)\s+(?:schon\s+|bereits\s+)?(?:unterschrieben|abgeschlossen|erledigt|bestellt|"#, #"verschickt|eingereicht|ge"#, L, #"{2,}(?:t|en))\s*(?:[.!;,]|$)"#].joined(), true)
    static let reported = rx([#"\b(?:(?:habe|haben)\s+(?:ich|wir)|(?:ich|wir)\s+(?:habe|haben))\b"#, #"(?![^,.;]*\b(?:bis|noch nicht|nicht)\b)[^,.;]*\b(?:ge"#, L, #"{2,}(?:t|en)|"#, L, #"{2,}ge"#, L, #"{2,}en|"#, L, #"{3,}iert|abgeschlossen|erledigt)\s*(?:[,.;!]|$)"#].joined(), true)

    /// Der Belegsatz berichtet nur über bereits Geschehenes: daraus folgt keine neue Aufgabe.
    public static func reportedDone(_ taskText: String, _ text: String) -> Bool {
        let s = sentenceFor(taskText, text)
        return (reported.matches(s) || stateDone.matches(s)) && !selfCommit.matches(s) && !request.matches(s) && !pleaseDo.matches(s)
    }

    static let proceduralRe = rx([#"^(?:"#, L, #"+\s+){0,3}?(?:eröffne"#, L, #"*|begrüße"#, L, #"*|schließe"#, L, #"*|beende"#, L, #"*)\s+(?:"#, L, #"+\s+){0,3}"#, #"(?:sitzung|besprechung|elternabend|versammlung|treffen|runde|teambesprechung|qualitätszirkel|abend)\b|"#,
        #"^(?:"#, L, #"+\s+){0,2}(?:sitzung|besprechung|elternabend|versammlung|treffen|runde|teambesprechung|qualitätszirkel|abend)\s+(?:eröffne"#, L, #"*|begrüße"#, L, #"*|schließe"#, L, #"*|beende"#, L, #"*)$"#].joined(), true)

    /// Ablauf der Sitzung selbst ("Den Elternabend eröffnen") ist keine Aufgabe.
    public static func procedural(_ taskText: String) -> Bool { proceduralRe.matches(taskText.pstrip) }
}
