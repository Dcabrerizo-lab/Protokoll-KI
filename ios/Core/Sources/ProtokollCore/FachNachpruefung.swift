import Foundation

/// Bewertet Texte akustisch: Log-Wahrscheinlichkeit je Text auf derselben Audiostelle (Whisper, Teacher Forcing).
public protocol AkustikModell: AnyObject {
    func score(_ clip: [Float], _ texts: [String], prompt: String) throws -> [Double]
}

/// Akustische Nachprüfung unsicherer Fachbegriffe (Modellpaket „Fachbegriffe genauer“), wie die Android-App
/// (engine/FachNachpruefung.kt, ohne Vorlauf): je Satz offene Stellen suchen, Whisper bewertet Original und
/// Varianten, ein Vorschlag ersetzt die Stelle nur nach FachStellen.entscheide. Nichts wird frei geschrieben.
/// Whisper ohne Vorgabe, Sprache fest Deutsch: Text eines Ausschnitts (schon angeglichen).
public protocol FreiErkenner: AnyObject {
    func erkenne(_ clip: [Float]) -> String
}

public final class FachNachpruefung {
    public struct Satz: Equatable { public let start: Double; public let end: Double; public let text: String }

    public struct Ergebnis {
        public let segments: [Segment]
        public let saetze: Int, geprueft: Int, geaendert: Int
        public let beispiele: [(String, String)]
    }

    public static let RAND_VOR = 0.25, RAND_NACH = 0.35, MAX_SATZ = 28.0
    static let rate = 16000.0

    let own: [String], domain: [String]
    let samples: Int
    let clip: (Int, Int) -> [Float]
    let modell: () throws -> AkustikModell
    var model: AkustikModell?
    let frei: (() throws -> FreiErkenner)?
    var freiModel: FreiErkenner?

    /// `clip(a, b)`: Samples [a, b) mit derselben Verstärkung wie die Spracherkennung; `modell` wird erst bei Bedarf geladen
    /// `frei`: freie Neuerkennung auf Deutsch für Sätze mit englischen Ausrutschern (nil = aus)
    public init(own: [String], domain: [String], samples: Int, clip: @escaping (Int, Int) -> [Float],
                frei: (() throws -> FreiErkenner)? = nil, modell: @escaping () throws -> AkustikModell) {
        self.own = own; self.domain = domain; self.samples = samples; self.clip = clip; self.frei = frei; self.modell = modell
    }

    /// Englisch-Ausrutscher: deutsche Neuerkennung, wenn sie gewinnt (FachStellen.waehleDrift), sonst nil
    func drift(_ korr: String, _ a: Int, _ b: Int) -> String? {
        guard let f = frei, FachStellen.englisch(korr) > 0 else { return nil }
        let m: FreiErkenner
        if let x = freiModel { m = x } else { guard let x = try? f() else { return nil }; freiModel = x; m = x }
        let wk = Vocabulary.correct(m.erkenne(clip(a, b)), own: own, domain: domain)
        return FachStellen.waehleDrift(korr, wk, domain: domain) ? wk : nil
    }

    func pruefe(_ korr: String, _ a: Int, _ b: Int) throws -> String? {
        let st = FachStellen.stellen(korr, domain)
        if !FachStellen.zuPruefen(st) { return nil }
        let vars = FachStellen.varianten(korr, st, domain: domain)
        if vars.isEmpty { return nil }
        let c = clip(a, b)
        let prompt = FachStellen.prompt(st)
        let m: AkustikModell
        if let x = model { m = x } else { m = try modell(); model = m }
        let s = try m.score(c, [korr] + vars.map { $0.text }, prompt: prompt)
        let v = Array(s.dropFirst())
        let anw = FachStellen.anwaerter(s[0], vars, v, st)
        let o = anw.isEmpty ? [0.0] : try m.score(c, [korr] + anw.map { vars[$0].text }, prompt: "")
        var ohne: [Int: Double] = [:]
        for (j, k) in anw.enumerated() { ohne[k] = o[j + 1] - o[0] }
        return FachStellen.anwenden(korr, st, FachStellen.entscheide(s[0], vars, v, st, ohne: ohne))
    }

    func bounds(_ sl: [Satz], _ i: Int) -> (Int, Int)? {
        let s = sl[i]
        if s.end - s.start > Self.MAX_SATZ || s.end - s.start < 0.2 { return nil }
        let prevEnd = i > 0 ? sl[i - 1].end : 0
        let nextStart = i + 1 < sl.count ? sl[i + 1].start : Double(samples) / Self.rate
        let a = min(max(Int((s.start - min(Self.RAND_VOR, max(0.08, (s.start - prevEnd) / 2))) * Self.rate), 0), samples)
        let b = min(max(Int((s.end + min(Self.RAND_NACH, max(0.08, (nextStart - s.end) / 2))) * Self.rate), a), samples)
        return b - a < Int(Self.rate) / 4 ? nil : (a, b)
    }

    /// Sätze aus den Wörtern der Spracherkennung prüfen und geänderte Sätze in die korrigierten Beiträge einsetzen.
    /// `progress(erledigt, gesamt)` → weiter?
    public func anwenden(_ words: [Align.Word], _ segments: [Segment], progress: (Int, Int) -> Bool = { _, _ in true }) throws -> Ergebnis {
        let sl = Self.saetze(words)
        let segOf = sl.map { Self.segmentOf($0, segments) }
        let todo = sl.indices.filter { segOf[$0] >= 0 }
        var neu: [(Int, String, String)] = []
        var geprueft = 0
        for (n, i) in todo.enumerated() {
            if !progress(n, todo.count) { break }
            guard let r = bounds(sl, i) else { continue }
            let korr = Vocabulary.correct(sl[i].text, own: own, domain: domain)
            if let d = drift(korr, r.0, r.1) {
                geprueft += 1
                neu.append((i, korr, d))
                continue
            }
            guard let res = try pruefe(korr, r.0, r.1) else { continue }
            geprueft += 1
            if res != korr { neu.append((i, korr, res)) }
        }
        var out = segments
        var beispiele: [(String, String)] = []
        var geaendert = 0
        for (i, alt, ersatz) in neu {
            let si = segOf[i]
            guard let rg = out[si].text.range(of: alt) else { continue }
            out[si].text.replaceSubrange(rg, with: ersatz)
            geaendert += 1
            if beispiele.count < 20 { beispiele.append((alt, ersatz)) }
        }
        return Ergebnis(segments: out, saetze: sl.count, geprueft: geprueft, geaendert: geaendert, beispiele: beispiele)
    }

    static let spaceBeforePunct = Re(#" ([.,!?;:])"#)
    static let whitespace = Re(#"\s+"#)

    /// Sätze aus den Wörtern: bis zu einem Wort mit . ? ! am Ende
    public static func saetze(_ words: [Align.Word]) -> [Satz] {
        var out: [Satz] = []
        var first = 0
        for i in words.indices {
            let last = words[i].text.last
            if last == "." || last == "?" || last == "!" || i == words.count - 1 {
                let ws = words[first...i]
                let text = whitespace.sub(spaceBeforePunct.sub(ws.map { $0.text }.joined(separator: " "), "\\1"), " ")
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                if !text.isEmpty { out.append(Satz(start: ws.first!.start, end: ws.last!.end, text: text)) }
                first = i + 1
            }
        }
        return out
    }

    /// Beitrag, in dem der ganze Satz liegt (nach Zeit), sonst -1
    static func segmentOf(_ s: Satz, _ segments: [Segment]) -> Int {
        let eps = 1e-3
        guard let i = segments.firstIndex(where: { s.start >= $0.start - eps && s.start <= $0.end + eps }) else { return -1 }
        return s.end <= segments[i].end + eps ? i : -1
    }
}
