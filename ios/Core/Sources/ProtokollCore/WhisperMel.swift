import Foundation

/// Log-Mel-Merkmale für Whisper, genau wie die Android-App (engine/WhisperMel.kt) und faster-whisper:
/// 30-s-Fenster (Rest Stille), Hann 400, Schritt 160, Slaney-Mel-Filter, log10, Dynamik 8, (x + 4) / 4.
public enum WhisperMel {
    public static let RATE = 16000, N_FFT = 400, HOP = 160, MAX_FRAMES = 3000
    static let CHUNK = MAX_FRAMES * HOP
    static let BINS = N_FFT / 2 + 1

    /// Kurzes Encoder-Fenster: so viele Rahmen wie der Ausschnitt plus 1 s, gerade Zahl
    public static func shortFrames(_ samples: Int) -> Int { min(MAX_FRAMES, (samples / HOP + 100) / 2 * 2) }

    static let filterMemo = Memo<Int, [[Float]]>(4)
    public static func filters(_ nMels: Int) -> [[Float]] { filterMemo.get(nMels) { makeFilters(nMels) } }

    static func makeFilters(_ nMels: Int) -> [[Float]] {
        let binHz = 1.0 / (Double(N_FFT) * (1.0 / Double(RATE)))
        let fftFreqs = (0..<BINS).map { Double($0) * binHz }
        let maxMel = 45.245640471924965
        let step = maxMel / Double(nMels + 1)
        let mels = (0..<(nMels + 2)).map { $0 == nMels + 1 ? maxMel : Double($0) * step }
        let fSp = 200.0 / 3, minLogHz = 1000.0
        let minLogMel = minLogHz / fSp
        let logStep = log(6.4) / 27.0
        let freqs = mels.map { $0 >= minLogMel ? minLogHz * exp(logStep * ($0 - minLogMel)) : fSp * $0 }
        return (0..<nMels).map { m in
            let fdLow = freqs[m + 1] - freqs[m], fdHigh = freqs[m + 2] - freqs[m + 1]
            let enorm = 2.0 / (freqs[m + 2] - freqs[m])
            return (0..<BINS).map { k in
                let lower = -(freqs[m] - fftFreqs[k]) / fdLow
                let upper = (freqs[m + 2] - fftFreqs[k]) / fdHigh
                return Float(max(0.0, min(lower, upper)) * enorm)
            }
        }
    }

    static let window: [Double] = (0..<N_FFT).map { Double(Float(0.5 - 0.5 * cos(2.0 * Double.pi * Double($0) / Double(N_FFT)))) }

    /// Log-Mel über die ersten `frames` Rahmen; Ergebnis zeilenweise [nMels, frames]
    public static func logMel(_ x: [Float], nMels: Int, frames: Int = MAX_FRAMES) -> [Float] {
        precondition(frames >= 1 && frames <= MAX_FRAMES)
        let n = min(x.count, CHUNK)
        let fb = filters(nMels)
        let fft = Fft400()
        var re = [Double](repeating: 0, count: N_FFT)
        var power = [Double](repeating: 0, count: BINS)
        var logs = [Double](repeating: 0, count: nMels * frames)
        var maxLog = -Double.infinity
        func sample(_ idx: Int) -> Double {
            var i = idx
            if i < 0 { i = -i }
            if i >= CHUNK { i = 2 * (CHUNK - 1) - i }
            return i < n ? Double(x[i]) : 0.0
        }
        for f in 0..<frames {
            let start = f * HOP - N_FFT / 2
            for i in 0..<N_FFT { re[i] = sample(start + i) * window[i] }
            fft.powerSpectrum(re, &power)
            for m in 0..<nMels {
                let w = fb[m]
                var s = 0.0
                for k in 0..<BINS { s += Double(w[k]) * power[k] }
                let lg = log10(max(s, 1e-10))
                logs[m * frames + f] = lg
                if lg > maxLog { maxLog = lg }
            }
        }
        if frames < MAX_FRAMES { maxLog = max(maxLog, -10.0) }
        let floor = maxLog - 8.0
        return logs.map { Float((max($0, floor) + 4.0) / 4.0) }
    }

    /// FFT der Länge 400 (Basis 2·2·2·2·5·5), reelles Eingangssignal
    final class Fft400 {
        let cosT = (0..<N_FFT).map { cos(2.0 * Double.pi * Double($0) / Double(N_FFT)) }
        let sinT = (0..<N_FFT).map { -sin(2.0 * Double.pi * Double($0) / Double(N_FFT)) }
        let factors = [2, 2, 2, 2, 5, 5]
        var bufRe: [[Double]], bufIm: [[Double]]
        var outRe = [Double](repeating: 0, count: N_FFT), outIm = [Double](repeating: 0, count: N_FFT)
        let zero = [Double](repeating: 0, count: N_FFT)
        init() {
            bufRe = Array(repeating: [Double](repeating: 0, count: N_FFT), count: 7)
            bufIm = Array(repeating: [Double](repeating: 0, count: N_FFT), count: 7)
        }

        func powerSpectrum(_ x: [Double], _ power: inout [Double]) {
            rec(x, zero, 0, 1, N_FFT, out: -1, 0, 0)
            for k in 0..<BINS { power[k] = outRe[k] * outRe[k] + outIm[k] * outIm[k] }
        }

        // out: -1 = outRe/outIm, sonst bufRe/bufIm[out]
        func rec(_ inRe: [Double], _ inIm: [Double], _ off: Int, _ stride: Int, _ n: Int, out: Int, _ outOff: Int, _ depth: Int,
                 src: Int = -2) {
            if n == 1 {
                let a = src == -2 ? inRe[off] : bufRe[src][off], b = src == -2 ? inIm[off] : bufIm[src][off]
                set(out, outOff, a, b)
                return
            }
            let p = factors[depth]
            let m = n / p
            for r in 0..<p { rec(inRe, inIm, off + r * stride, stride * p, m, out: depth, outOff + r * m, depth + 1, src: src) }
            let step = N_FFT / n
            for k in 0..<n {
                var sRe = 0.0, sIm = 0.0
                let km = k % m
                for r in 0..<p {
                    let a = bufRe[depth][outOff + r * m + km], b = bufIm[depth][outOff + r * m + km]
                    let t = (r * k % n) * step
                    let c = cosT[t], s = sinT[t]
                    sRe += a * c - b * s
                    sIm += a * s + b * c
                }
                set(out, outOff + k, sRe, sIm)
            }
        }

        @inline(__always) func set(_ out: Int, _ i: Int, _ a: Double, _ b: Double) {
            if out < 0 { outRe[i] = a; outIm[i] = b } else { bufRe[out][i] = a; bufIm[out][i] = b }
        }
    }
}
