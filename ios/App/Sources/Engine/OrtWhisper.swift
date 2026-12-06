import Foundation
import ProtokollCore

/// Whisper (sherpa-onnx-Export, int8) als AkustikModell für die Fachbegriff-Nachprüfung, wie Android (OrtWhisper.kt):
/// Log-Mel und Tokenizer in Swift (ProtokollCore), Encoder und Decoder über pk_whisper.cpp. Kurzes Encoder-Fenster,
/// Präfix „<|sot|> de transcribe notimestamps“, Text mit führendem Leerzeichen, Summe über Text- und Ende-Token.
final class OrtWhisper: AkustikModell {
    static let maxPrompt = 223
    private let enc: Int64, dec: Int64
    let nMels: Int
    private let tokenizer: WhisperTokenizer
    private let prefixTokens: [Int]
    private let eot: Int, sotPrev: Int
    private var lastClip: [Float]?
    private var lastKv: Int64 = 0

    static func error(_ what: String) -> SherpaError {
        SherpaError.load(what + (pk_whisper_error().map { ": " + String(cString: $0) } ?? ""))
    }

    init(dir: URL, prefix: String = ModelCatalog.fachPrefix, language: String = "de") throws {
        let threads = engineThreads()
        enc = pk_whisper_open(dir.appendingPathComponent("\(prefix)-encoder.int8.onnx").path, threads)
        if enc == 0 { throw Self.error("Fachbegriff-Modell (Encoder) nicht ladbar") }
        dec = pk_whisper_open(dir.appendingPathComponent("\(prefix)-decoder.int8.onnx").path, threads)
        if dec == 0 { pk_whisper_close(enc); throw Self.error("Fachbegriff-Modell (Decoder) nicht ladbar") }
        let e = enc
        func meta(_ k: String) throws -> String {
            guard let p = pk_whisper_meta(e, k) else { throw SherpaError.load("Metadaten „\(k)“ fehlen") }
            defer { free(p) }
            return String(cString: p)
        }
        do {
            nMels = Int(try meta("n_mels")) ?? 80
            let codes = try meta("all_language_codes").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            let langs = try meta("all_language_tokens").split(separator: ",").map { Int($0.trimmingCharacters(in: .whitespaces)) ?? 0 }
            let li = codes.firstIndex(of: language) ?? codes.firstIndex(of: "de") ?? 0
            prefixTokens = [Int(try meta("sot")) ?? 0, langs[li], Int(try meta("transcribe")) ?? 0, Int(try meta("no_timestamps")) ?? 0]
            eot = Int(try meta("eot")) ?? 0
            sotPrev = Int(try meta("sot_prev")) ?? 0
            tokenizer = try WhisperTokenizer(file: dir.appendingPathComponent("\(prefix)-tokens.txt"))
        } catch {
            pk_whisper_close(dec); pk_whisper_close(enc)
            throw error
        }
    }

    deinit {
        freeKv()
        pk_whisper_close(dec)
        pk_whisper_close(enc)
    }

    func prefix(_ prompt: String) -> [Int] {
        let p = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        if p.isEmpty { return prefixTokens }
        let t = tokenizer.encode(" " + p)
        return [sotPrev] + t.suffix(Self.maxPrompt) + prefixTokens
    }

    func sequence(_ text: String, _ prompt: String) -> [Int] {
        prefix(prompt) + tokenizer.encode(" " + text.trimmingCharacters(in: .whitespacesAndNewlines)) + [eot]
    }

    private func encode(_ clip: [Float]) throws -> Int64 {
        if lastKv != 0, let l = lastClip, l == clip { return lastKv }
        freeKv()
        let maxN = WhisperMel.MAX_FRAMES * WhisperMel.HOP
        let x = clip.count > maxN ? Array(clip.prefix(maxN)) : clip
        let frames = WhisperMel.shortFrames(x.count)
        let mel = WhisperMel.logMel(x, nMels: nMels, frames: frames)
        let kv = mel.withUnsafeBufferPointer { pk_whisper_encode(enc, $0.baseAddress, Int32(nMels), Int32(frames)) }
        if kv == 0 { throw Self.error("Fachbegriff-Modell (Encoder)") }
        lastKv = kv
        lastClip = clip
        return kv
    }

    private func freeKv() {
        if lastKv != 0 { pk_whisper_free_kv(lastKv) }
        lastKv = 0
        lastClip = nil
    }

    func score(_ clip: [Float], _ texts: [String], prompt: String) throws -> [Double] {
        let kv = try encode(clip)
        let pre = Int32(prefix(prompt).count)
        var out: [Double] = []
        for t in texts {
            let seq = sequence(t, prompt).map { Int32($0) }
            var r = [0.0]
            let ok = seq.withUnsafeBufferPointer { sp in
                [Int32(seq.count)].withUnsafeBufferPointer { lp in
                    pk_whisper_score(dec, kv, sp.baseAddress, 1, Int32(seq.count), lp.baseAddress, pre, &r)
                }
            }
            if ok == 0 { freeKv(); throw Self.error("Fachbegriff-Modell (Decoder)") }
            out.append(r[0])
        }
        return out
    }
}
