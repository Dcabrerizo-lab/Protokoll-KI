import AVFoundation
import Foundation

/// Aufnahme in 16 kHz Mono (das brauchen Spracherkennung und Sprechererkennung), läuft auch bei gesperrtem Bildschirm.
@MainActor
final class Recorder: ObservableObject {
    @Published private(set) var isRecording = false
    @Published private(set) var isPaused = false
    @Published private(set) var seconds: Double = 0
    @Published private(set) var level: Float = 0          // 0…1 für die Pegelanzeige
    @Published var error: String?

    private let engine = AVAudioEngine()
    private var file: AVAudioFile?
    private var converter: AVAudioConverter?
    private let target = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 16000, channels: 1, interleaved: false)!
    private var written: AVAudioFramePosition = 0
    private var observers: [NSObjectProtocol] = []

    static func requestPermission() async -> Bool {
        await withCheckedContinuation { c in
            AVAudioApplication.requestRecordPermission { c.resume(returning: $0) }
        }
    }

    func start(to url: URL) throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .default, options: [.allowBluetooth, .defaultToSpeaker, .mixWithOthers])
        try session.setActive(true)
        let settings: [String: Any] = [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1,
                                       AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false]
        file = try AVAudioFile(forWriting: url, settings: settings, commonFormat: .pcmFormatFloat32, interleaved: false)
        written = 0
        try startEngine()
        isRecording = true
        isPaused = false
        userPaused = false
        seconds = 0
        // Anruf, Siri, Wecker: pausieren und danach von selbst weiter aufnehmen (das System hält die Audio-Engine dabei an)
        observers.append(NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil,
                                                                queue: .main) { [weak self] n in
            guard let raw = n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
            Task { @MainActor in
                guard let self, self.isRecording else { return }
                if type == .began { self.isPaused = true; self.level = 0; self.interrupted = true } else { self.restartAfterChange() }
            }
        })
        // Kopfhörer oder Bluetooth-Mikrofon an/ab: neues Eingangsformat, Engine neu verdrahten
        observers.append(NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine,
                                                                queue: .main) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.isRecording, !self.interrupted else { return }
                self.restartAfterChange()
            }
        })
    }

    private var interrupted = false
    /// Von Hand pausiert (vertraulicher Teil): bleibt pausiert, auch wenn ein Anruf endet oder Kopfhörer verbunden werden
    private var userPaused = false

    private func startEngine() throws {
        let input = engine.inputNode
        let inFormat = input.outputFormat(forBus: 0)
        guard inFormat.sampleRate > 0 else { throw NSError(domain: "pk", code: 1, userInfo: [NSLocalizedDescriptionKey: "Kein Mikrofon verfügbar"]) }
        converter = AVAudioConverter(from: inFormat, to: target)
        input.installTap(onBus: 0, bufferSize: 4096, format: inFormat) { [weak self] buf, _ in
            self?.process(buf)
        }
        engine.prepare()
        try engine.start()
    }

    private func restartAfterChange() {
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        do {
            try AVAudioSession.sharedInstance().setActive(true)
            try startEngine()
            interrupted = false
            error = nil
            isPaused = Recorder.pausedAfterRestart(userPaused: userPaused)
        } catch {
            isPaused = true
            self.error = "Die Aufnahme ist unterbrochen. Bitte auf Fortsetzen tippen."
        }
    }

    nonisolated private func process(_ buf: AVAudioPCMBuffer) {
        Task { @MainActor in self.convertAndWrite(buf) }
    }

    private func convertAndWrite(_ buf: AVAudioPCMBuffer) {
        guard isRecording, !isPaused, let converter, let file else { return }
        let ratio = target.sampleRate / buf.format.sampleRate
        let cap = AVAudioFrameCount(Double(buf.frameLength) * ratio + 32)
        guard let out = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: cap) else { return }
        var fed = false
        var err: NSError?
        converter.convert(to: out, error: &err) { _, status in
            if fed { status.pointee = .noDataNow; return nil }
            fed = true
            status.pointee = .haveData
            return buf
        }
        guard err == nil, out.frameLength > 0 else { return }
        do { try file.write(from: out) } catch { self.error = "Schreiben fehlgeschlagen: \(error.localizedDescription)" }
        written += AVAudioFramePosition(out.frameLength)
        seconds = Double(written) / 16000
        if let ch = out.floatChannelData?[0] {
            var peak: Float = 0
            for i in 0..<Int(out.frameLength) { peak = max(peak, abs(ch[i])) }
            level = min(1, peak * 1.5)
        }
    }

    /// Nach Unterbrechung/Gerätewechsel läuft die Aufnahme nur weiter, wenn nicht von Hand pausiert wurde
    nonisolated static func pausedAfterRestart(userPaused: Bool) -> Bool { userPaused }

    func pause() { userPaused = true; isPaused = true; level = 0 }
    func resume() {
        guard isRecording else { return }
        userPaused = false
        if interrupted || !engine.isRunning { restartAfterChange() } else { isPaused = false }
    }

    func stop() {
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        file = nil
        converter = nil
        isRecording = false
        isPaused = false
        userPaused = false
        interrupted = false
        level = 0
        observers.forEach { NotificationCenter.default.removeObserver($0) }
        observers = []
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

enum AudioIO {
    /// Beliebige Audiodatei (WAV, M4A, MP3, Sprachmemo …) als 16 kHz Mono Float
    static func readMono16k(_ url: URL) throws -> [Float] {
        let f = try AVAudioFile(forReading: url)
        let target = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 16000, channels: 1, interleaved: false)!
        let src = f.processingFormat
        guard let conv = AVAudioConverter(from: src, to: target) else {
            throw NSError(domain: "pk", code: 2, userInfo: [NSLocalizedDescriptionKey: "Audioformat nicht unterstützt"])
        }
        var out: [Float] = []
        out.reserveCapacity(Int(Double(f.length) * 16000 / src.sampleRate) + 16000)
        let chunk: AVAudioFrameCount = 65536
        var done = false
        while !done {
            guard let ob = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: AVAudioFrameCount(Double(chunk) * 16000 / src.sampleRate) + 64)
            else { break }
            var err: NSError?
            let status = conv.convert(to: ob, error: &err) { _, st in
                guard let ib = AVAudioPCMBuffer(pcmFormat: src, frameCapacity: chunk) else { st.pointee = .endOfStream; return nil }
                do { try f.read(into: ib, frameCount: chunk) } catch { st.pointee = .endOfStream; return nil }
                if ib.frameLength == 0 { st.pointee = .endOfStream; return nil }
                st.pointee = .haveData
                return ib
            }
            if let err { throw err }
            if let ch = ob.floatChannelData?[0], ob.frameLength > 0 {
                out.append(contentsOf: UnsafeBufferPointer(start: ch, count: Int(ob.frameLength)))
            }
            if status == .endOfStream || status == .error || ob.frameLength == 0 { done = true }
        }
        return out
    }

    /// 16-Bit-WAV schreiben (Import wird in dieses Format umgewandelt)
    static func writeWav(_ samples: [Float], to url: URL) throws {
        let settings: [String: Any] = [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1,
                                       AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false]
        let fmt = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 16000, channels: 1, interleaved: false)!
        let f = try AVAudioFile(forWriting: url, settings: settings, commonFormat: .pcmFormatFloat32, interleaved: false)
        var i = 0
        while i < samples.count {
            let n = min(65536, samples.count - i)
            guard let b = AVAudioPCMBuffer(pcmFormat: fmt, frameCapacity: AVAudioFrameCount(n)) else { break }
            b.frameLength = AVAudioFrameCount(n)
            samples.withUnsafeBufferPointer { p in b.floatChannelData![0].update(from: p.baseAddress! + i, count: n) }
            try f.write(from: b)
            i += n
        }
    }
}
