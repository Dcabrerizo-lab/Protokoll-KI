import Foundation

/// KI-Modelle für das iPhone (gleiche Dateien wie Android, ModelCatalog.kt) und ihr Download.
struct ModelFile: Hashable {
    let name: String
    let urls: [String]
    let bytes: Int64
}

struct ModelSet: Identifiable, Hashable {
    let id: String
    let label: String
    let fitsFor: String
    let description: String
    let minRamGb: Double
    let llm: ModelFile
    let context: Int
    var compactJson: Bool { id == "kompakt" }
}

enum ModelCatalog {
    static let gh = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
    static let hf = "https://huggingface.co"
    static let mirror = "https://github.com/Dcabrerizo-lab/Protokoll-KI/releases/download/models-v1"
    static let segmentation = "pyannote-segmentation-3-0.onnx"
    static let embedding = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"

    static let common: [ModelFile] = [
        ModelFile(name: segmentation, urls: ["\(mirror)/\(segmentation)"], bytes: 5_992_913),
        ModelFile(name: embedding, urls: ["\(gh)/speaker-recongition-models/\(embedding)"], bytes: 29_596_979),
        ModelFile(name: "parakeet-encoder.int8.onnx", urls: ["\(mirror)/parakeet-encoder.int8.onnx"], bytes: 652_000_000),
        ModelFile(name: "parakeet-decoder.int8.onnx", urls: ["\(mirror)/parakeet-decoder.int8.onnx"], bytes: 11_800_000),
        ModelFile(name: "parakeet-joiner.int8.onnx", urls: ["\(mirror)/parakeet-joiner.int8.onnx"], bytes: 6_400_000),
        ModelFile(name: "parakeet-tokens.txt", urls: ["\(mirror)/parakeet-tokens.txt"], bytes: 94_000),
    ]

    static let q4 = ModelFile(name: "Qwen3-4B-Instruct-2507-Q4_0.gguf",
                              urls: ["\(hf)/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_0.gguf"],
                              bytes: 2_375_000_000)

    static let sets: [ModelSet] = [
        ModelSet(id: "premium", label: "Premium", fitsFor: "iPhone 15 Pro, iPhone 16, iPhone 17 · 8 GB Arbeitsspeicher",
                 description: "Sehr gute Qualität. Parakeet-Spracherkennung und Qwen3 4B.", minRamGb: 7.0, llm: q4, context: 16384),
        ModelSet(id: "standard", label: "Standard", fitsFor: "iPhone 13 Pro, 14, 15 · 6 GB Arbeitsspeicher",
                 description: "Gute Qualität. Parakeet-Spracherkennung und Qwen3 4B (kürzerer Kontext).", minRamGb: 5.0, llm: q4, context: 8192),
        ModelSet(id: "kompakt", label: "Kompakt", fitsFor: "ältere iPhones · 4 GB Arbeitsspeicher",
                 description: "Schnell und sparsam. Parakeet-Spracherkennung und Qwen2.5 1.5B.", minRamGb: 0,
                 llm: ModelFile(name: "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                                urls: ["\(hf)/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"],
                                bytes: 1_117_320_736), context: 8192),
    ]

    /// Zusatzpaket „Fachbegriffe genauer“: Whisper small für die akustische Nachprüfung (wie Android ModelCatalog.fach).
    /// Messung: Fachbegriffe klar 88 → 97 %, Lärm 82 → 94 %. Nur ab 8-GB-iPhones (zusätzlich ~0,5 GB Arbeitsspeicher).
    static let fachPrefix = "small"
    static let fach: [ModelFile] = [
        ModelFile(name: "small-encoder.int8.onnx", urls: ["\(mirror)/small-encoder.int8.onnx"], bytes: 112_442_483),
        ModelFile(name: "small-decoder.int8.onnx", urls: ["\(mirror)/small-decoder.int8.onnx"], bytes: 262_226_114),
        ModelFile(name: "small-tokens.txt", urls: ["\(mirror)/small-tokens.txt"], bytes: 816_730),
    ]
    static let fachMinRamGb = 6.5
    static var fachSuitable: Bool { ramGb >= fachMinRamGb }
    static var fachReady: Bool { fach.allSatisfy(installed) }

    /// Sprachverbesserung bei Lärm (DPDFNet, Apache-2.0, 8,8 MB); optional: fehlt sie, wird nicht entrauscht
    static let enhancer = ModelFile(name: "dpdfnet_baseline.onnx", urls: ["\(gh)/speech-enhancement-models/dpdfnet_baseline.onnx"], bytes: 8_791_035)
    static var enhancerReady: Bool { installed(enhancer) }

    static var ramGb: Double { Double(ProcessInfo.processInfo.physicalMemory) / 1_073_741_824 }
    static var recommended: ModelSet { sets.first { ramGb >= $0.minRamGb } ?? sets.last! }
    static func set(_ id: String) -> ModelSet { sets.first { $0.id == id } ?? recommended }

    static var all: [ModelFile] { common + sets.map { $0.llm } + fach + [enhancer] }
    static func path(_ name: String) -> URL { AppPaths.models.appendingPathComponent(name) }
    /// vollständig geladen: abgebrochene oder falsche Dateien (z. B. Fehlerseite statt Modell) zählen nicht
    static func installed(_ f: ModelFile) -> Bool { complete(fileSize(path(f.name)), f) }
    static func complete(_ size: Int64, _ f: ModelFile) -> Bool { size > 1000 && Double(size) >= Double(f.bytes) * 0.85 }

    /// freier Speicher für neue Dateien (Fotos/Apps dürfen dafür vom System aufgeräumt werden)
    static var freeBytes: Int64 {
        let v = try? AppPaths.models.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return v?.volumeAvailableCapacityForImportantUsage ?? Int64.max
    }
    static func files(_ s: ModelSet) -> [ModelFile] { common + [s.llm] }
    static func ready(_ s: ModelSet) -> Bool { files(s).allSatisfy(installed) }
    /// beim Laden mitgeholt, aber nicht nötig zum Start (Entrauschen)
    static let optional: [ModelFile] = [enhancer]
    static var asrReady: Bool { common.allSatisfy(installed) }
}

func fileSize(_ url: URL) -> Int64 {
    guard let a = try? FileManager.default.attributesOfItem(atPath: url.path), let n = a[.size] as? NSNumber else { return 0 }
    return n.int64Value
}

/// Lädt die Modelle nacheinander, setzt abgebrochene Downloads fort und hält den Bildschirm wach.
@MainActor
final class ModelDownloader: NSObject, ObservableObject, URLSessionDownloadDelegate {
    @Published private(set) var running = false
    @Published private(set) var fraction: Double = 0
    @Published private(set) var text = ""
    @Published var error: String?

    private var session: URLSession!
    private var queue: [ModelFile] = []
    private var current: ModelFile?
    private var doneBytes: Int64 = 0
    private var totalBytes: Int64 = 1
    private var resumeData: [String: Data] = [:]
    private var urlIndex = 0
    private var fileCount = 1
    private var continuation: CheckedContinuation<Void, Never>?

    override init() {
        super.init()
        let cfg = URLSessionConfiguration.default
        cfg.waitsForConnectivity = true
        cfg.timeoutIntervalForRequest = 60
        cfg.httpAdditionalHeaders = ["User-Agent": "ProtokollKI-iOS"]
        session = URLSession(configuration: cfg, delegate: self, delegateQueue: .main)
    }

    func download(_ set: ModelSet) async {
        guard !running else { return }
        await download(ModelCatalog.files(set) + ModelCatalog.optional)
    }

    /// Zusatzpaket „Fachbegriffe genauer“ (rund 375 MB)
    func downloadFach() async { await download(ModelCatalog.fach) }

    func download(_ files: [ModelFile]) async {
        guard !running else { return }
        let todo = files.filter { !ModelCatalog.installed($0) }
        if todo.isEmpty { return }
        let need = todo.reduce(Int64(0)) { $0 + $1.bytes }
        if ModelCatalog.freeBytes < need + 500_000_000 {
            error = String(format: "Zu wenig freier Speicher: Die KI braucht %.1f GB, frei sind %.1f GB. Bitte Platz schaffen (z. B. Fotos oder Apps löschen) und erneut starten.",
                           Double(need + 500_000_000) / 1e9, Double(ModelCatalog.freeBytes) / 1e9)
            return
        }
        running = true
        error = nil
        failures = 0
        queue = todo
        fileCount = todo.count
        totalBytes = max(1, need)
        doneBytes = 0
        UIApplicationShim.idleTimer(disabled: true)
        // kurz in den Hintergrund gewechselt: einige Minuten weiterladen
        let bg = UIApplicationShim.beginBackground("Modelle laden")
        await withCheckedContinuation { c in
            continuation = c
            next()
        }
        UIApplicationShim.endBackground(bg)
        UIApplicationShim.idleTimer(disabled: false)
        running = false
    }

    private func next() {
        guard !queue.isEmpty else { finish(); return }
        let f = queue[0]
        current = f
        if urlIndex >= f.urls.count { urlIndex = 0 }
        text = "Lade KI-Modelle (Teil \(fileCount - queue.count + 1) von \(fileCount)) …"
        let task: URLSessionDownloadTask
        if let d = resumeData.removeValue(forKey: f.name) {
            task = session.downloadTask(withResumeData: d)
        } else {
            task = session.downloadTask(with: URL(string: f.urls[urlIndex])!)
        }
        task.taskDescription = f.name
        task.resume()
    }

    private func finish() {
        fraction = 1
        text = "Fertig"
        continuation?.resume()
        continuation = nil
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                                totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        MainActor.assumeIsolated {
            fraction = min(1, Double(doneBytes + totalBytesWritten) / Double(totalBytes))
            let mb = Double(doneBytes + totalBytesWritten) / 1_000_000, all = Double(totalBytes) / 1_000_000
            text = String(format: "%.0f von %.0f MB", mb, all)
        }
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        let name = downloadTask.taskDescription ?? ""
        let code = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 0
        let target = ModelCatalog.path(name)
        var ok = false
        if code == 200 || code == 206, let f = ModelCatalog.all.first(where: { $0.name == name }), ModelCatalog.complete(fileSize(location), f) {
            try? FileManager.default.removeItem(at: target)
            ok = (try? FileManager.default.moveItem(at: location, to: target)) != nil
        }
        MainActor.assumeIsolated {
            if ok, let f = current {
                doneBytes += f.bytes
                queue.removeFirst()
                urlIndex = 0
                failures = 0
                next()
            } else {
                failOver("Download fehlgeschlagen (\(code))")
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let error else { return }
        let data = (error as NSError).userInfo[NSURLSessionDownloadTaskResumeData] as? Data
        let name = task.taskDescription ?? ""
        MainActor.assumeIsolated {
            if let data { resumeData[name] = data }
            failOver(error.localizedDescription)
        }
    }

    private var failures = 0

    private func failOver(_ msg: String) {
        failures += 1
        guard let f = current, failures < 12 else {
            error = "Die Modelle konnten nicht geladen werden: \(msg). Bitte Internetverbindung prüfen und erneut starten."
            queue = []
            continuation?.resume()
            continuation = nil
            return
        }
        if resumeData[f.name] == nil { urlIndex = (urlIndex + 1) % f.urls.count }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in self?.next() }
    }
}
