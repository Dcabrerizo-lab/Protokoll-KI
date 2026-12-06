import Foundation
import ProtokollCore
import SherpaOnnxC

/// Dünne Hülle um die C-Schnittstelle von sherpa-onnx (Spracherkennung Parakeet, Sprechererkennung, Stimm-Vektoren).
/// Gleiche Modelle und Einstellungen wie Android und PC (pc/pkpc/transcribe.py, catalog.py).
enum SherpaError: LocalizedError {
    case load(String)
    var errorDescription: String? {
        switch self { case .load(let s): return s }
    }
}

/// C-Zeichenketten, die bis zum Ende eines Aufrufs gültig bleiben
final class CStrings {
    private var ptrs: [UnsafeMutablePointer<CChar>] = []
    func callAsFunction(_ s: String) -> UnsafePointer<CChar> {
        let p = strdup(s)!
        ptrs.append(p)
        return UnsafePointer(p)
    }
    deinit { ptrs.forEach { free($0) } }
}

func engineThreads() -> Int32 {
    Int32(max(2, min(4, ProcessInfo.processInfo.activeProcessorCount - 2)))
}

final class ParakeetRecognizer {
    private let rec: OpaquePointer

    init(dir: URL) throws {
        let s = CStrings()
        var c = SherpaOnnxOfflineRecognizerConfig()
        c.feat_config.sample_rate = 16000
        c.feat_config.feature_dim = 80
        c.model_config.transducer.encoder = s(dir.appendingPathComponent("parakeet-encoder.int8.onnx").path)
        c.model_config.transducer.decoder = s(dir.appendingPathComponent("parakeet-decoder.int8.onnx").path)
        c.model_config.transducer.joiner = s(dir.appendingPathComponent("parakeet-joiner.int8.onnx").path)
        c.model_config.tokens = s(dir.appendingPathComponent("parakeet-tokens.txt").path)
        c.model_config.num_threads = engineThreads()
        c.model_config.provider = s("cpu")
        c.model_config.model_type = s("nemo_transducer")
        c.decoding_method = s("greedy_search")
        guard let r = SherpaOnnxCreateOfflineRecognizer(&c) else { throw SherpaError.load("Spracherkennung konnte nicht geladen werden") }
        rec = r
    }

    deinit { SherpaOnnxDestroyOfflineRecognizer(rec) }

    /// Wörter mit Zeitstempeln (wie recognize_window/decode in transcribe.py)
    func decode(_ samples: [Float], offset: Double) -> [Align.Word] {
        guard !samples.isEmpty, let st = SherpaOnnxCreateOfflineStream(rec) else { return [] }
        defer { SherpaOnnxDestroyOfflineStream(st) }
        samples.withUnsafeBufferPointer { SherpaOnnxAcceptWaveformOffline(st, 16000, $0.baseAddress, Int32($0.count)) }
        SherpaOnnxDecodeOfflineStream(rec, st)
        guard let r = SherpaOnnxGetOfflineStreamResult(st) else { return [] }
        defer { SherpaOnnxDestroyOfflineRecognizerResult(r) }
        let n = Int(r.pointee.count)
        var tokens: [String] = []
        var ts: [Double] = []
        var du: [Double]? = r.pointee.durations != nil ? [] : nil
        for i in 0..<n {
            if let arr = r.pointee.tokens_arr, let t = arr[i] { tokens.append(String(cString: t)) } else { tokens.append("") }
            if let p = r.pointee.timestamps { ts.append(Double(p[i])) }
            if let p = r.pointee.durations { du?.append(Double(p[i])) }
        }
        return Align.tokensToWords(tokens, ts, du, offset)
    }
}

final class SpeakerEmbedder {
    private let ext: OpaquePointer

    init(model: URL) throws {
        let s = CStrings()
        var c = SherpaOnnxSpeakerEmbeddingExtractorConfig()
        c.model = s(model.path)
        c.num_threads = engineThreads()
        c.provider = s("cpu")
        guard let e = SherpaOnnxCreateSpeakerEmbeddingExtractor(&c) else { throw SherpaError.load("Stimmerkennung konnte nicht geladen werden") }
        ext = e
    }

    deinit { SherpaOnnxDestroySpeakerEmbeddingExtractor(ext) }

    func embed(_ samples: ArraySlice<Float>) -> [Double]? {
        guard let st = SherpaOnnxSpeakerEmbeddingExtractorCreateStream(ext) else { return nil }
        defer { SherpaOnnxDestroyOnlineStream(st) }
        Array(samples).withUnsafeBufferPointer { SherpaOnnxOnlineStreamAcceptWaveform(st, 16000, $0.baseAddress, Int32($0.count)) }
        SherpaOnnxOnlineStreamInputFinished(st)
        guard SherpaOnnxSpeakerEmbeddingExtractorIsReady(ext, st) != 0,
              let v = SherpaOnnxSpeakerEmbeddingExtractorComputeEmbedding(ext, st) else { return nil }
        defer { SherpaOnnxSpeakerEmbeddingExtractorDestroyEmbedding(v) }
        let dim = Int(SherpaOnnxSpeakerEmbeddingExtractorDim(ext))
        return (0..<dim).map { Double(v[$0]) }
    }
}

/// Sprechererkennung (pyannote-Segmentierung 3.0, CAM++, Schwelle 0,6, Fensterversatz 0,2)
final class Diarizer {
    private let sd: OpaquePointer

    init(segmentation: URL, embedding: URL, speakers: Int) throws {
        let s = CStrings()
        var c = SherpaOnnxOfflineSpeakerDiarizationConfig()
        c.segmentation.pyannote.model = s(segmentation.path)
        c.segmentation.pyannote.window_shift_ratio = 0.2
        c.segmentation.num_threads = engineThreads()
        c.segmentation.provider = s("cpu")
        c.embedding.model = s(embedding.path)
        c.embedding.num_threads = engineThreads()
        c.embedding.provider = s("cpu")
        c.clustering.num_clusters = Int32(speakers > 0 ? speakers : -1)
        c.clustering.threshold = 0.6
        c.min_duration_on = 0.3
        c.min_duration_off = 0.5
        guard let d = SherpaOnnxCreateOfflineSpeakerDiarization(&c) else {
            throw SherpaError.load("Modelle für die Sprechererkennung fehlen oder sind beschädigt.")
        }
        sd = d
    }

    deinit { SherpaOnnxDestroyOfflineSpeakerDiarization(sd) }

    final class ProgressBox {
        let f: (Double) -> Bool
        init(_ f: @escaping (Double) -> Bool) { self.f = f }
    }

    func process(_ samples: [Float], progress: @escaping (Double) -> Bool) -> [Align.Turn] {
        let box = ProgressBox(progress)
        let arg = Unmanaged.passRetained(box).toOpaque()
        defer { Unmanaged<ProgressBox>.fromOpaque(arg).release() }
        let res: OpaquePointer? = samples.withUnsafeBufferPointer { p in
            SherpaOnnxOfflineSpeakerDiarizationProcessWithCallback(sd, p.baseAddress, Int32(p.count), { done, total, a in
                guard let a else { return 0 }
                let b = Unmanaged<ProgressBox>.fromOpaque(a).takeUnretainedValue()
                return b.f(total > 0 ? Double(done) / Double(total) : 0) ? 0 : 1
            }, arg)
        }
        guard let res else { return [] }
        defer { SherpaOnnxOfflineSpeakerDiarizationDestroyResult(res) }
        let n = Int(SherpaOnnxOfflineSpeakerDiarizationResultGetNumSegments(res))
        guard n > 0, let segs = SherpaOnnxOfflineSpeakerDiarizationResultSortByStartTime(res) else { return [] }
        defer { SherpaOnnxOfflineSpeakerDiarizationDestroySegment(segs) }
        return (0..<n).map { Align.Turn(Double(segs[$0].start), Double(segs[$0].end), Int(segs[$0].speaker)) }
    }
}

/// Entrauschen mit DPDFNet über sherpa-onnx (wie Android SpeechEnhancer.enhanceToFile)
final class Denoiser {
    private let den: OpaquePointer

    init(model: URL) throws {
        let s = CStrings()
        var c = SherpaOnnxOfflineSpeechDenoiserConfig()
        c.model.dpdfnet.model = s(model.path)
        c.model.dpdfnet.attenuation_limit_db = SpeechEnhancer.ATTENUATION_LIMIT_DB
        c.model.num_threads = 1   // rechnet Rahmen für Rahmen; mehr Threads machten es langsamer (Messung Android)
        c.model.provider = s("cpu")
        guard let d = SherpaOnnxCreateOfflineSpeechDenoiser(&c) else { throw SherpaError.load("Entrauschen konnte nicht geladen werden") }
        den = d
    }

    deinit { SherpaOnnxDestroyOfflineSpeechDenoiser(den) }

    func run(_ x: [Float]) -> [Float] {
        guard let r = x.withUnsafeBufferPointer({ SherpaOnnxOfflineSpeechDenoiserRun(den, $0.baseAddress, Int32($0.count), 16000) }) else { return x }
        defer { SherpaOnnxDestroyDenoisedAudio(r) }
        if r.pointee.sample_rate != 16000 { return x }
        return Array(UnsafeBufferPointer(start: r.pointee.samples, count: Int(r.pointee.n)))
    }
}

/// Spracherkennung der gesprochenen Sprache (Whisper small aus dem Zusatzpaket), wie Android LanguageMix
final class LanguageIdentifier {
    private let lid: OpaquePointer

    init(dir: URL, prefix: String = ModelCatalog.fachPrefix) throws {
        let s = CStrings()
        var c = SherpaOnnxSpokenLanguageIdentificationConfig()
        c.whisper.encoder = s(dir.appendingPathComponent("\(prefix)-encoder.int8.onnx").path)
        c.whisper.decoder = s(dir.appendingPathComponent("\(prefix)-decoder.int8.onnx").path)
        c.num_threads = engineThreads()
        c.provider = s("cpu")
        guard let l = SherpaOnnxCreateSpokenLanguageIdentification(&c) else { throw SherpaError.load("Spracherkennung (Sprache) konnte nicht geladen werden") }
        lid = l
    }

    deinit { SherpaOnnxDestroySpokenLanguageIdentification(lid) }

    func identify(_ samples: [Float]) -> String? {
        guard samples.count >= 16000, let st = SherpaOnnxSpokenLanguageIdentificationCreateOfflineStream(lid) else { return nil }
        defer { SherpaOnnxDestroyOfflineStream(st) }
        samples.withUnsafeBufferPointer { SherpaOnnxAcceptWaveformOffline(st, 16000, $0.baseAddress, Int32($0.count)) }
        guard let r = SherpaOnnxSpokenLanguageIdentificationCompute(lid, st) else { return nil }
        defer { SherpaOnnxDestroySpokenLanguageIdentificationResult(r) }
        guard let p = r.pointee.lang else { return nil }
        let code = String(cString: p)
        return code.isEmpty ? nil : code
    }
}

/// Whisper small für Sprachen, die Parakeet nicht kennt (z. B. Türkisch, Arabisch), wie Android das Sprachpaket
final class WhisperRecognizer: FreiErkenner {
    private let rec: OpaquePointer

    init(dir: URL, language: String, prefix: String = ModelCatalog.fachPrefix) throws {
        let s = CStrings()
        var c = SherpaOnnxOfflineRecognizerConfig()
        c.feat_config.sample_rate = 16000
        c.feat_config.feature_dim = 80
        c.model_config.whisper.encoder = s(dir.appendingPathComponent("\(prefix)-encoder.int8.onnx").path)
        c.model_config.whisper.decoder = s(dir.appendingPathComponent("\(prefix)-decoder.int8.onnx").path)
        c.model_config.whisper.language = s(language)
        c.model_config.whisper.task = s("transcribe")
        c.model_config.whisper.tail_paddings = -1
        c.model_config.tokens = s(dir.appendingPathComponent("\(prefix)-tokens.txt").path)
        c.model_config.num_threads = engineThreads()
        c.model_config.provider = s("cpu")
        c.decoding_method = s("greedy_search")
        guard let r = SherpaOnnxCreateOfflineRecognizer(&c) else { throw SherpaError.load("Sprachpaket konnte nicht geladen werden") }
        rec = r
    }

    deinit { SherpaOnnxDestroyOfflineRecognizer(rec) }

    /// Text eines Ausschnitts (höchstens 30 s je Aufruf)
    /// Freie Neuerkennung (FachNachpruefung): bereinigt, typische Whisper-Erfindungen verworfen
    func erkenne(_ samples: [Float]) -> String {
        let t = Align.clean(text(samples))
        return t.isEmpty || Align.isHallucination(t, samples.count) ? "" : t
    }

    func text(_ samples: [Float]) -> String {
        guard !samples.isEmpty, let st = SherpaOnnxCreateOfflineStream(rec) else { return "" }
        defer { SherpaOnnxDestroyOfflineStream(st) }
        samples.withUnsafeBufferPointer { SherpaOnnxAcceptWaveformOffline(st, 16000, $0.baseAddress, Int32($0.count)) }
        SherpaOnnxDecodeOfflineStream(rec, st)
        guard let r = SherpaOnnxGetOfflineStreamResult(st) else { return "" }
        defer { SherpaOnnxDestroyOfflineRecognizerResult(r) }
        return r.pointee.text.map { String(cString: $0) }?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    }
}
