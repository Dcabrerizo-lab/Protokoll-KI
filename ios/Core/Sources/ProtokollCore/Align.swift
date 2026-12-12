import Foundation

/// Nachbearbeitung der Spracherkennung: Sprecherabschnitte, Erkennungsfenster, Wörter mit Zeitstempeln, Lücken
/// nachhören, Namen nachhören, Sätze den Sprechern zuordnen (Nachclustering). Port von pkpc/transcribe.py
/// (selbst Port von Transcriber.kt/TokenAlign.kt). Die Modelle selbst (sherpa-onnx) stecken in der App.
public enum Align {
    public static let rate = 16000

    public struct Turn: Equatable, Sendable {
        public var start: Double, end: Double, speaker: Int
        public init(_ start: Double, _ end: Double, _ speaker: Int) { self.start = start; self.end = end; self.speaker = speaker }
    }

    public struct Word: Equatable, Sendable {
        public var text: String, start: Double, end: Double
        public init(_ text: String, _ start: Double, _ end: Double) { self.text = text; self.start = start; self.end = end }
    }

    // ---------------------------------------------------------------- Pegel

    /// Wie AudioLevel.kt: lautere Hälfte der 25-ms-Abschnitte auf ca. -20 dBFS, max. 100-fach.
    public static func gain(_ samples: [Float]) -> Double {
        let frame = 400
        let frames = samples.count / frame
        if frames == 0 { return 1 }
        var rms = [Double](repeating: 0, count: frames)
        samples.withUnsafeBufferPointer { p in
            for f in 0..<frames {
                var acc = 0.0
                for i in f * frame..<(f + 1) * frame { let v = Double(p[i]); acc += v * v }
                rms[f] = (acc / Double(frame)).squareRoot()
            }
        }
        let median = rms.sorted()[frames / 2]
        let loud = rms.filter { $0 >= median }
        if loud.isEmpty { return 1 }
        let level = max(loud.reduce(0, +) / Double(loud.count), 1e-5)
        return min(0.1 / level, 100)
    }

    public static func amplify(_ samples: ArraySlice<Float>, _ g: Double) -> [Float] {
        if g == 1 { return Array(samples) }
        let gf = Float(g)
        return samples.map { min(max($0 * gf, -1), 1) }
    }

    public static func normalize(_ samples: [Float]) -> [Float] {
        let g = gain(samples)
        if g >= 0.9 && g <= 1.1 { return samples }
        return amplify(samples[...], g)
    }

    static let speechRms = 0.0079
    static let frameLen = 400

    /// Sekunden mit Sprache (25-ms-Rahmen über -42 dBFS) zwischen Index a und b.
    public static func speechSeconds(_ samples: [Float], _ a: Int, _ b: Int) -> Double {
        let lo = max(0, a), hi = min(b, samples.count)
        if hi <= lo { return 0 }
        let n = (hi - lo) / frameLen
        if n == 0 { return 0 }
        var count = 0
        for f in 0..<n {
            var acc = 0.0
            for i in lo + f * frameLen..<lo + (f + 1) * frameLen { let v = Double(samples[i]); acc += v * v }
            if (acc / Double(frameLen)).squareRoot() > speechRms { count += 1 }
        }
        return Double(count) * Double(frameLen) / Double(rate)
    }

    public static func quietest(_ samples: [Float], _ a: Double, _ b: Double) -> Double {
        let win = rate / 10
        var best = b, bestE = Double.infinity
        var pos = Int(a * Double(rate))
        let end = min(Int(b * Double(rate)), samples.count - win)
        while pos < end {
            var e: Float = 0
            for i in pos..<pos + win { e += samples[i] * samples[i] }
            if Double(e) < bestE { bestE = Double(e); best = (Double(pos) + Double(win) / 2) / Double(rate) }
            pos += win / 2
        }
        return best
    }

    // ---------------------------------------------------------------- Sprecherabschnitte

    public static func planChunks(_ turns: [Turn], _ samples: [Float]) -> [Turn] {
        let total = Double(samples.count) / Double(rate)
        if turns.isEmpty { return splitLong(Turn(0, total, 0), samples) }
        var merged: [Turn] = []
        for raw in turns {
            let last = merged.last
            var t = raw
            if let l = last, raw.start < l.end, raw.speaker != l.speaker { t.start = l.end }
            if t.end - t.start <= 0 { continue }
            if let l = last, l.speaker == t.speaker, t.start - l.end < 1.0 {
                merged[merged.count - 1].end = max(l.end, t.end)
            } else if let l = last, t.end <= l.end {
                continue
            } else {
                merged.append(t)
            }
        }
        var cleaned: [Turn] = []
        for t in merged {
            if t.end - t.start < 0.6, !cleaned.isEmpty {
                cleaned[cleaned.count - 1].end = max(cleaned[cleaned.count - 1].end, t.end)
            } else {
                cleaned.append(t)
            }
        }
        var remap: [Int: Int] = [:]
        var out: [Turn] = []
        for t in cleaned {
            let sid: Int
            if let v = remap[t.speaker] { sid = v } else { sid = remap.count; remap[t.speaker] = sid }
            out += splitLong(Turn(t.start, t.end, sid), samples)
        }
        return out
    }

    static func splitLong(_ t: Turn, _ samples: [Float]) -> [Turn] {
        var out: [Turn] = []
        var start = t.start
        while t.end - start > 28.0 {
            let cut = quietest(samples, start + 18.0, start + 26.0)
            out.append(Turn(start, cut, t.speaker))
            start = cut
        }
        out.append(Turn(start, t.end, t.speaker))
        return out
    }

    // ---------------------------------------------------------------- Wörter

    /// Teilwörter zu Wörtern; führendes Leerzeichen (oder „▁“) beginnt ein neues Wort.
    public static func tokensToWords(_ tokens: [String], _ timestamps: [Double], _ durations: [Double]?, _ offset: Double) -> [Word] {
        var out: [Word] = []
        var text = "", start = 0.0, end = 0.0
        func flush() {
            let t = text.pstrip
            if !t.isEmpty { out.append(Word(t, start, end)) }
        }
        var pendingSpace = false
        for (i, tok) in tokens.enumerated() {
            let raw = tok.replacingOccurrences(of: "▁", with: " ")
            if raw.isEmpty { continue }
            if raw.pstrip.isEmpty { pendingSpace = true; continue }
            if i >= timestamps.count { continue }
            let ts = offset + timestamps[i]
            let dur = (durations != nil && i < durations!.count && durations![i] > 0) ? durations![i] : 0.08
            let newWord = raw.hasPrefix(" ") || pendingSpace || text.isEmpty
            pendingSpace = false
            if newWord {
                flush()
                text = ""; start = ts
            }
            text += newWord ? raw.plstripWS : raw
            end = ts + dur
        }
        flush()
        return out
    }

    public static let gapMin = 1.0, gapSpeech = 0.5, gapPad = 0.3

    public static func silentGaps(_ words: [Word], _ start: Double, _ end: Double, minGap: Double = gapMin) -> [(Double, Double)] {
        var out: [(Double, Double)] = []
        var prev = start
        for w in words {
            if w.start - prev >= minGap { out.append((prev, w.start)) }
            prev = max(prev, w.end)
        }
        if end - prev >= minGap { out.append((prev, end)) }
        return out
    }

    static func wkey(_ w: Word) -> String {
        var v = String.UnicodeScalarView()
        v.append(contentsOf: w.text.lowercased().unicodeScalars.filter { $0.isAlnum })
        return String(v)
    }

    public static func fillGap(_ words: [Word], _ gap: (Double, Double), _ heard: [Word]) -> [Word] {
        var add = heard.filter { gap.0 <= ($0.start + $0.end) / 2 && ($0.start + $0.end) / 2 <= gap.1 }
        if add.isEmpty { return words }
        let before = Array(words.filter { $0.end <= gap.0 + 1e-3 }.map(wkey).suffix(4))
        let after = Array(words.filter { $0.start >= gap.1 - 1e-3 }.map(wkey).prefix(4))
        var k = min(4, add.count, after.count)
        while k > 0 {
            if add.suffix(k).map(wkey) == Array(after.prefix(k)) { add = Array(add.dropLast(k)); break }
            k -= 1
        }
        k = min(4, add.count, before.count)
        while k > 0 {
            if add.prefix(k).map(wkey) == Array(before.suffix(k)) { add = Array(add.dropFirst(k)); break }
            k -= 1
        }
        return (words + add).enumerated().sorted { ($0.element.start, $0.offset) < ($1.element.start, $1.offset) }.map { $0.element }
    }

    /// Ein Fenster erkennen (schon verstärkt); wortlose Lücken mit Sprache einzeln nachprüfen.
    /// decode(Stück, Versatz) liefert Wörter mit Zeitstempeln der ganzen Aufnahme.
    public static func recognizeWindow(_ piece: [Float], _ offset: Double, decode: ([Float], Double) -> [Word]) -> [Word] {
        var words = decode(piece, offset)
        for (g0, g1) in silentGaps(words, offset, offset + Double(piece.count) / Double(rate)) {
            let a = Int((g0 - offset) * Double(rate)), b = Int((g1 - offset) * Double(rate))
            if speechSeconds(piece, a, b) < gapSpeech { continue }
            let pa = max(0, a - Int(gapPad * Double(rate))), pb = min(piece.count, b + Int(gapPad * Double(rate)))
            if pb - pa < rate / 4 { continue }
            words = fillGap(words, (g0, g1), decode(Array(piece[pa..<pb]), offset + Double(pa) / Double(rate)))
        }
        return words
    }

    // ---------------------------------------------------------------- Namen nachhören

    static let addressWords: Set<String> = ["herr", "herrn", "frau"]

    static func bare(_ t: String) -> String {
        let keep = Set(t.unicodeScalars.filter { !($0.isAlnum || $0 == "-") })
        var sc = Array(t.unicodeScalars)[...]
        while let f = sc.first, keep.contains(f) { sc.removeFirst() }
        while let l = sc.last, keep.contains(l) { sc.removeLast() }
        var v = String.UnicodeScalarView(); v.append(contentsOf: sc); return String(v)
    }

    public static func unknownAddressed(_ words: [Word], _ known: (String) -> Bool) -> [Int] {
        var out: [Int] = []
        if words.count < 2 { return out }
        for i in 0..<words.count - 1 {
            let b = bare(words[i + 1].text)
            let lastIsAlpha = words[i].text.unicodeScalars.last.map { $0.properties.isAlphabetic } ?? false
            if addressWords.contains(bare(words[i].text).lowercased()) && lastIsAlpha && b.plen >= 2
                && (b.unicodeScalars.first?.isUpperP ?? false) && !known(b) {
                out.append(i + 1)
            }
        }
        return out
    }

    public static func contextPieces(_ words: [Word], _ idx: Int, maxLen: Double = 12.0) -> [(Double, Double)] {
        func ends(_ k: Int) -> Bool { [".", "?", "!"].contains(words[k].text.pslice(-1)) }
        func sStart(_ k0: Int) -> Int { var k = k0; while k > 0 && !ends(k - 1) { k -= 1 }; return k }
        func sEnd(_ k0: Int) -> Int { var k = k0; while k < words.count - 1 && !ends(k) { k += 1 }; return k }
        let s = sStart(max(0, idx - 1))
        let e = sEnd(idx)
        let before = s > 0 ? sStart(s - 1) : s
        let after = e < words.count - 1 ? sEnd(e + 1) : e
        let t = words[idx]
        func piece(_ a: Int, _ b: Int) -> (Double, Double) {
            (max(0.0, words[a].start - gapPad, t.start - maxLen / 2), min(words[b].end + gapPad, t.end + maxLen / 2))
        }
        var out: [(Double, Double)] = []
        for p in [piece(s, after), piece(before, after), piece(before, e)] where !out.contains(where: { $0 == p }) {
            out.append(p)
        }
        return out
    }

    public static func nameFromSecondHearing(_ words: [Word], _ idx: Int, _ heard: [Word], _ resolve: (String) -> String?) -> [Word]? {
        let t = words[idx]
        let mid = (t.start + t.end) / 2
        if heard.count < 2 { return nil }
        for m in 0..<heard.count - 1 {
            if !addressWords.contains(bare(heard[m].text).lowercased()) { continue }
            let n = heard[m + 1]
            if abs((n.start + n.end) / 2 - mid) > 0.7 { continue }
            let b = bare(n.text)
            guard let name = resolve(b) else { continue }
            var last = idx
            while last + 1 < words.count && words[last + 1].start < n.end - 0.05 { last += 1 }
            return Array(words[..<idx]) + [Word(n.text.replacingOccurrences(of: b, with: name), t.start, max(words[last].end, n.end))]
                + Array(words[(last + 1)...])
        }
        return nil
    }

    public static func hearNamesAgain(_ found: [Word], _ names: [String], _ recognize: (Double, Double) -> [Word], _ tries: inout [String: Int]) -> [Word] {
        if names.isEmpty { return found }
        var out = found
        for idx in unknownAddressed(found, { Vocabulary.nameFor($0, names) != nil }).reversed() {
            let key = out[idx].text.lowercased()
            if (tries[key] ?? 0) >= 2 { continue }
            var fixed: [Word]?
            for (a, b) in contextPieces(out, idx) {
                fixed = nameFromSecondHearing(out, idx, recognize(a, b)) { Vocabulary.nameFor($0, names) }
                if fixed != nil { break }
            }
            if let f = fixed { out = f } else { tries[key] = (tries[key] ?? 0) + 1 }
        }
        return out
    }

    // ---------------------------------------------------------------- Sätze und Sprecher

    public static func speakerAt(_ t: Double, _ turns: [Turn]) -> Int {
        if turns.isEmpty { return 0 }
        for x in turns where x.start <= t && t <= x.end { return x.speaker }
        return turns.enumerated().min { a, b in
            let da = min(abs(t - a.element.start), abs(t - a.element.end)), db = min(abs(t - b.element.start), abs(t - b.element.end))
            return (da, a.offset) < (db, b.offset)
        }!.element.speaker
    }

    static let reSpacePunct = Re(#" ([.,!?;:])"#)

    static func join(_ ws: [Word]) -> String {
        reSpacePunct.sub(ws.map { $0.text }.joined(separator: " "), #"\1"#).pstrip
    }

    public static func wordsToSegments(_ words: [Word], _ turns: [Turn], maxGap: Double = 2.0, renumber: Bool = true,
                                       speakers: [Int]? = nil) -> [Segment] {
        var remap: [Int: Int] = [:]
        var out: [Segment] = []
        var cur: [Word] = []
        var curSpk = -1
        func flush() {
            guard !cur.isEmpty else { return }
            var sid = curSpk
            if renumber {
                if let v = remap[curSpk] { sid = v } else { sid = remap.count; remap[curSpk] = sid }
            }
            out.append(Segment(speakerId: sid, start: cur[0].start, end: cur[cur.count - 1].end, text: join(cur)))
        }
        for (i, w) in words.enumerated() {
            let spk = speakers != nil ? speakers![i] : speakerAt((w.start + w.end) / 2, turns)
            if let last = cur.last {
                let sentenceEnd = [".", "?", "!"].contains(last.text.pslice(-1))
                if spk != curSpk || (w.start - last.end > maxGap && sentenceEnd) {
                    var carry: Word?
                    if spk != curSpk && cur.count > 1 && ["Herr", "Herrn", "Frau"].contains(last.text) { carry = cur.removeLast() }
                    flush()
                    cur = []
                    if let c = carry { cur = [c]; curSpk = spk }
                }
            }
            if cur.isEmpty { curSpk = spk }
            cur.append(w)
        }
        flush()
        return mergeTiny(out)
    }

    static func mergeTiny(_ segs: [Segment]) -> [Segment] {
        if segs.count < 3 { return segs }
        var out: [Segment] = []
        var i = 0
        while i < segs.count {
            let s = segs[i]
            let prev = out.last
            let nxt = i + 1 < segs.count ? segs[i + 1] : nil
            if let p = prev, let n = nxt, s.text.psplitSpace().count <= 1, p.speakerId == n.speakerId, s.end - s.start < 1.0 {
                out[out.count - 1] = Segment(speakerId: p.speakerId, start: p.start, end: n.end, text: p.text + " " + s.text + " " + n.text)
                i += 2
                continue
            }
            out.append(s)
            i += 1
        }
        return out
    }

    public static func windows(_ total: Double, _ quietest: (Double, Double) -> Double, minLen: Double = 15.0, maxLen: Double = 25.0) -> [(Double, Double)] {
        var out: [(Double, Double)] = []
        var start = 0.0
        while total - start > maxLen {
            let cut = min(max(quietest(start + minLen, start + maxLen), start + minLen), start + maxLen)
            out.append((start, cut))
            start = cut
        }
        if total - start > 0.05 { out.append((start, total)) }
        return out
    }

    public static let windowMax = 25.0

    public static func turnWindows(_ turns: [(Double, Double)], _ total: Double, pad: Double = 0.2, maxLen: Double = windowMax,
                                   quietest: ((Double, Double) -> Double)? = nil) -> [(Double, Double)] {
        let ts = turns.filter { $0.1 > $0.0 }.enumerated().sorted { ($0.element.0, $0.offset) < ($1.element.0, $1.offset) }.map { $0.element }
        var out: [(Double, Double)] = []
        for (i, t) in ts.enumerated() {
            let (s0, e0) = t
            let prevEnd = i > 0 ? max(out.last?.1 ?? 0, ts[i - 1].1) : 0
            let nxt = i + 1 < ts.count ? ts[i + 1].0 : total
            var s = max(s0 - pad, prevEnd, 0)
            let e = min(e0 + pad, max(e0, (e0 + nxt) / 2), total)
            if e - s <= 0.05 { continue }
            while e - s > maxLen {
                let cut: Double
                if let q = quietest {
                    cut = min(max(q(s + maxLen - 10, s + maxLen), s + maxLen - 10), s + maxLen)
                } else {
                    cut = s + maxLen
                }
                out.append((s, cut))
                s = cut
            }
            out.append((s, e))
        }
        return out
    }

    public static func joinOverlapping(_ turns: [Turn], minGap: Double = 0.1) -> [(Double, Double)] {
        var out: [(Double, Double)] = []
        for t in turns.enumerated().sorted(by: { ($0.element.start, $0.offset) < ($1.element.start, $1.offset) }).map({ $0.element }) {
            if let l = out.last, t.start - l.1 < minGap {
                out[out.count - 1] = (l.0, max(l.1, t.end))
            } else {
                out.append((t.start, t.end))
            }
        }
        return out
    }

    /// Erkennungsfenster wie Transcriber.transcribeParakeet: Deutsch feste Fenster 15–25 s, andere Sprachen je
    /// Sprecherabschnitt; nur Fenster mit Sprache.
    public static func parakeetWindows(_ samples: [Float], _ chunks: [Turn], _ language: String) -> [(Double, Double)] {
        let total = Double(samples.count) / Double(rate)
        let q: (Double, Double) -> Double = { quietest(samples, $0, $1) }
        let wins = (language != "de" && !chunks.isEmpty) ? turnWindows(joinOverlapping(chunks), total, quietest: q) : windows(total, q)
        return wins.filter { w in chunks.isEmpty || chunks.contains { $0.end > w.0 && $0.start < w.1 } }
    }

    public static let mergeAbove = 0.55

    /// Nachclustering wie TokenAlign.refineSpeakers: je Satz ein Stimm-Vektor, jeden Satz dem ähnlichsten Sprecher
    /// zuordnen, sehr ähnliche Stimmen zusammenlegen, dann erneut zuordnen.
    public static func refineSpeakers(_ words: [Word], _ turns: [Turn], embed: (Double, Double) -> [Double]?, iters: Int = 3,
                                      mergeAbove: Double = mergeAbove, minSpeakers: Int = 0) -> [Int] {
        let spk = words.map { speakerAt(($0.start + $0.end) / 2, turns) }
        var sents: [Range<Int>] = []
        var start = 0
        for (i, w) in words.enumerated() {
            if i > start && (spk[i] != spk[i - 1] || w.start - words[i - 1].end > 0.5) {
                sents.append(start..<i); start = i
            }
            if [".", "?", "!"].contains(w.text.pslice(-1)) { sents.append(start..<(i + 1)); start = i + 1 }
        }
        if start < words.count { sents.append(start..<words.count) }
        sents = sents.filter { !$0.isEmpty }
        var lab = sents.map { spk[$0.lowerBound] }
        if Set(lab).count < 2 { return spk }
        var embs: [(Int, [Double], Double)] = []       // (Satz, normierter Vektor, Dauer), Reihenfolge wie dict in Python
        for (j, r) in sents.enumerated() {
            let a = words[r.lowerBound].start, b = words[r.upperBound - 1].end
            if b - a < 1.0 { continue }
            guard let v0 = embed(a, b) else { continue }
            let v = v0
            let nrm = max(1e-9, v.reduce(0) { $0 + $1 * $1 }.squareRoot())
            embs.append((j, v.map { $0 / nrm }, b - a))
        }
        func dot(_ x: [Double], _ y: [Double]) -> Double { zip(x, y).reduce(0) { $0 + $1.0 * $1.1 } }
        func centroids() -> ([(Int, [Double])], [Int: Double]) {
            var order: [Int] = []
            var cent: [Int: [Double]] = [:]
            var dur: [Int: Double] = [:]
            for (j, v, d) in embs {
                let k = lab[j]
                if cent[k] == nil { order.append(k); cent[k] = [Double](repeating: 0, count: v.count) }
                cent[k] = zip(cent[k]!, v).map { $0 + $1 * d }
                dur[k, default: 0] += d
            }
            let normed = order.map { k -> (Int, [Double]) in
                let c = cent[k]!
                let n = max(1e-9, c.reduce(0) { $0 + $1 * $1 }.squareRoot())
                return (k, c.map { $0 / n })
            }
            return (normed, dur)
        }
        func reassign() {
            for _ in 0..<iters {
                let (cent, _) = centroids()
                if cent.count < 2 { break }
                var changed = false
                for (j, v, _) in embs {
                    // max() in Python: bei Gleichstand der erste
                    var bestK = cent[0].0, bestV = dot(cent[0].1, v)
                    for (k, c) in cent.dropFirst() {
                        let d = dot(c, v)
                        if d > bestV { bestV = d; bestK = k }
                    }
                    if bestK != lab[j] { lab[j] = bestK; changed = true }
                }
                if !changed { break }
            }
        }
        if mergeAbove > 0 { reassign() }
        while mergeAbove > 0 {
            let (cent, dur) = centroids()
            if cent.count < 2 || cent.count <= minSpeakers { break }
            var best = -2.0
            var pair: (Int, Int)?
            for i in 0..<cent.count {
                for k in (i + 1)..<cent.count {
                    let d = dot(cent[i].1, cent[k].1)
                    if d > best { best = d; pair = (cent[i].0, cent[k].0) }
                }
            }
            guard let p = pair, best >= mergeAbove else { break }
            let (keep, gone) = dur[p.0]! >= dur[p.1]! ? (p.0, p.1) : (p.1, p.0)
            lab = lab.map { $0 == gone ? keep : $0 }
        }
        reassign()
        var out = spk
        for (j, r) in sents.enumerated() { for i in r { out[i] = lab[j] } }
        return out
    }

    // ---------------------------------------------------------------- Text

    static let reWS = Re(#"\s+"#)
    static let reNoise = Re(#"\[.*?]|\(.*?(Musik|Applaus|Lachen).*?\)"#, ignoreCase: true)

    public static func clean(_ raw: String) -> String {
        reNoise.sub(reWS.sub(raw, " "), "").pstrip
    }

    // Whisper-Halluzinationen (P2026-12-32), gleiche Regel wie pkpc/transcribe.py und TextCleanup (Kotlin):
    // Floskeln als Teilstück; Sendernamen, „Musik“, „Copyright“ nur als ganzes Wort und nur ohne sonstigen Inhalt.
    static let hallucinations = ["vielen dank fürs zuschauen", "vielen dank für's zuschauen", "danke fürs zuschauen",
                                 "amara.org", "untertitel im auftrag", "untertitel der amara",
                                 "untertitelung im auftrag", "abonniert den kanal",
                                 "kanal abonnieren", "♪",
                                 "altyazı", "abone ol", "субтитры", "продолжение следует", "дякую за перегляд",
                                 "napisy stworzone", "napisy wykonane", "اشتركوا في القناة", "ترجمة نانسي"]
    static let halluWords: Set<String> = ["untertitel", "untertitelung", "musik", "copyright", "ard", "zdf", "wdr",
                                          "swr", "ndr", "mdr", "rbb"]
    // nur am Anfang eines kurzen Abschnitts (≤ 6 Wörter), P2026-12-54
    static let halluStart = ["untertitel von ", "untertitelung des ", "untertitelung von "]
    static let halluFill: Set<String> = halluWords.union(["bis", "zum", "nächsten", "mal", "im", "auftrag", "des",
                                                          "der", "und", "von", "vielen", "dank", "danke"])

    static func halluTokens(_ t: String) -> [String] {
        var out: [String] = [], cur = String.UnicodeScalarView()
        for u in t.unicodeScalars {
            if u.properties.isAlphabetic || u.properties.numericType == .decimal { cur.append(u) }
            else if !cur.isEmpty { out.append(String(cur)); cur = String.UnicodeScalarView() }
        }
        if !cur.isEmpty { out.append(String(cur)) }
        return out
    }

    public static func isHallucination(_ text: String, _ nSamples: Int) -> Bool {
        let t = text.lowercased()
        let seconds = Double(nSamples) / Double(rate)
        if hallucinations.contains(where: { t.contains($0) }) && (t.plen < 80 || seconds < 4) { return true }
        let words = t.psplitSpace().filter { !$0.pstrip.isEmpty }
        if halluStart.contains(where: { t.pstrip.hasPrefix($0) }) && words.count <= 6 { return true }
        let toks = halluTokens(t)
        // nur wenn sonst nichts im Abschnitt steht: „Musik machen.“ bleibt (P2026-12-54)
        if toks.contains(where: { halluWords.contains($0) }) || t.contains("bis zum nächsten mal") {
            let rest = toks.filter { !halluFill.contains($0) && !$0.unicodeScalars.allSatisfy { $0.properties.numericType == .decimal } }
            if rest.isEmpty { return true }
        }
        return words.count >= 8 && Set(words).count <= 2
    }
}

extension String {
    var plstripWS: String {
        var sc = Array(unicodeScalars)[...]
        while let f = sc.first, f.properties.isWhitespace { sc.removeFirst() }
        var v = String.UnicodeScalarView(); v.append(contentsOf: sc); return String(v)
    }
}
