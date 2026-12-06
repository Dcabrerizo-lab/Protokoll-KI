import Foundation

/// Sprachverbesserung bei Lärm vor der Spracherkennung, wie Android (engine/SpeechEnhancer.kt) und PC (pkpc/enhance.py):
/// nur bei geringem Störabstand UND schwankendem Störgeräusch (Stimmengewirr, Verkehr, Hall), mit DPDFNet in Blöcken.
/// Gleichmäßiges Rauschen bleibt unverändert. Die Sprechererkennung bleibt beim Original.
public enum SpeechEnhancer {
    public static let SNR_LIMIT: Float = 18, SPREAD_MIN: Float = 4
    public static let BLOCK_SEC: Float = 30, OVERLAP_SEC: Float = 0.5
    public static let ATTENUATION_LIMIT_DB: Float = 12
    static let frame = 400

    public struct Noise: Equatable {
        public let snrDb: Float, spreadDb: Float
        public init(_ snrDb: Float, _ spreadDb: Float) { self.snrDb = snrDb; self.spreadDb = spreadDb }
    }

    /// Störabstand (90. zu 10. Perzentil der Rahmenenergie) und Schwankung (30. zu 5.), dB
    public static func measure(_ x: [Float]) -> Noise {
        let frames = x.count / frame
        if frames < 20 { return Noise(99, 0) }
        var e = [Double](repeating: 0, count: frames)
        x.withUnsafeBufferPointer { p in
            for f in 0..<frames {
                var s = 0.0
                for i in f * frame..<(f + 1) * frame { let v = Double(p[i]); s += v * v }
                e[f] = s / Double(frame)
            }
        }
        e.sort()
        func q(_ p: Double) -> Double { e[Int(p * Double(frames - 1))] + 1e-12 }
        return Noise(Float(10 * log10(q(0.9) / q(0.1))), Float(10 * log10(q(0.3) / q(0.05))))
    }

    public static func needed(_ n: Noise) -> Bool { n.snrDb < SNR_LIMIT && n.spreadDb >= SPREAD_MIN }

    /// Pegelangleich, dann blockweise `denoise` mit Überblendung; Ergebnis gleich lang wie `x`. nil bei Abbruch.
    public static func enhance(_ x: [Float], denoise: ([Float]) throws -> [Float], progress: (Float) -> Bool = { _ in true }) rethrows -> [Float]? {
        var g = Align.gain(x)
        if g >= 0.9 && g <= 1.1 { g = 1 }
        let block = Int(BLOCK_SEC * 16000), ov = Int(OVERLAP_SEC * 16000)
        var out: [Float] = []
        out.reserveCapacity(x.count)
        var tail: [Float]?
        var pos = 0
        while pos < x.count {
            let a = max(0, pos - ov), b = min(x.count, pos + block)
            let raw = Align.amplify(x[a..<b], g)
            var y = try denoise(raw)
            if y.count < b - a { y += [Float](repeating: 0, count: b - a - y.count) }
            var start = 0
            if let prev = tail, a < pos {
                let k = pos - a
                for i in 0..<k {
                    let w = (Float(i) + 0.5) / Float(k)
                    out.append(prev[i] * (1 - w) + y[i] * w)
                }
                start = k
            }
            let keep = b < x.count ? min(ov, b - a - start) : 0
            let end = b - a - keep
            if end > start { out.append(contentsOf: y[start..<end]) }
            tail = keep > 0 ? Array(y[end..<(b - a)]) : nil
            pos = b
            if !progress(Float(pos) / Float(x.count)) { return nil }
        }
        return out
    }
}
