import CryptoKit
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
    /// Fester Stand (Commit) der Hugging-Face-Ablagen, passend zu [sha256]: eine spätere Änderung dort bricht die Prüfsumme nicht.
    static let hfQwen3_4b = "\(hf)/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/a06e946bb6b655725eafa393f4a9745d460374c9"
    static let hfQwen25_15b = "\(hf)/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9"

    /// SHA-256 aller Dateien (gleiche Werte wie ModelCatalog.kt und pkpc/catalog.py, Test test_p60_*; M5).
    /// Passt eine geladene Datei nicht, wird sie verworfen und einmal neu geladen.
    static let sha256: [String: String] = [
        "pyannote-segmentation-3-0.onnx": "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079",
        "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx": "98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5",
        "parakeet-encoder.int8.onnx": "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479",
        "parakeet-decoder.int8.onnx": "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
        "parakeet-joiner.int8.onnx": "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
        "parakeet-tokens.txt": "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
        "Qwen3-4B-Instruct-2507-Q4_0.gguf": "e0ba675d86ab277c61701c6793659b2ae801d95e3be791464c321e6fbf613be2",
        "qwen2.5-1.5b-instruct-q4_k_m.gguf": "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
        "small-encoder.int8.onnx": "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
        "small-decoder.int8.onnx": "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
        "small-tokens.txt": "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
        "dpdfnet_baseline.onnx": "debaf0e8893479fca91b8b4c1eae8db195aa8980ccc9012f5809fde2b738151a",
    ]

    /// true, wenn keine Prüfsumme bekannt ist oder sie stimmt (liest in 1-MB-Stücken, nicht im Hauptthread aufrufen)
    static func sha256Ok(_ name: String, _ url: URL) -> Bool {
        guard let want = sha256[name] else { return true }
        guard let h = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? h.close() }
        var hasher = SHA256()
        while true {
            let chunk = autoreleasepool { h.readData(ofLength: 1 << 20) }
            if chunk.isEmpty { break }
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined() == want
    }

    static let common: [ModelFile] = [
        ModelFile(name: segmentation, urls: ["\(mirror)/\(segmentation)"], bytes: 5_992_913),
        ModelFile(name: embedding, urls: ["\(gh)/speaker-recongition-models/\(embedding)"], bytes: 29_596_979),
        ModelFile(name: "parakeet-encoder.int8.onnx", urls: ["\(mirror)/parakeet-encoder.int8.onnx"], bytes: 652_000_000),
        ModelFile(name: "parakeet-decoder.int8.onnx", urls: ["\(mirror)/parakeet-decoder.int8.onnx"], bytes: 11_800_000),
        ModelFile(name: "parakeet-joiner.int8.onnx", urls: ["\(mirror)/parakeet-joiner.int8.onnx"], bytes: 6_400_000),
        ModelFile(name: "parakeet-tokens.txt", urls: ["\(mirror)/parakeet-tokens.txt"], bytes: 94_000),
    ]

    static let q4 = ModelFile(name: "Qwen3-4B-Instruct-2507-Q4_0.gguf",
                              urls: ["\(hfQwen3_4b)/Qwen3-4B-Instruct-2507-Q4_0.gguf"],
                              bytes: 2_375_773_280)

    static let sets: [ModelSet] = [
        ModelSet(id: "premium", label: "Premium", fitsFor: "iPhone 15 Pro, iPhone 16, iPhone 17 · 8 GB Arbeitsspeicher",
                 description: "Sehr gute Qualität. Parakeet-Spracherkennung und Qwen3 4B.", minRamGb: 7.0, llm: q4, context: 16384),
        ModelSet(id: "standard", label: "Standard", fitsFor: "iPhone 13 Pro, 14, 15 · 6 GB Arbeitsspeicher",
                 description: "Gute Qualität. Parakeet-Spracherkennung und Qwen3 4B (kürzerer Kontext).", minRamGb: 5.0, llm: q4, context: 8192),
        ModelSet(id: "kompakt", label: "Kompakt", fitsFor: "ältere iPhones · 4 GB Arbeitsspeicher",
                 description: "Schnell und sparsam. Parakeet-Spracherkennung und Qwen2.5 1.5B.", minRamGb: 0,
                 llm: ModelFile(name: "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                                urls: ["\(hfQwen25_15b)/qwen2.5-1.5b-instruct-q4_k_m.gguf"],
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
        Self.removeCheckLeftovers()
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
        corrupt = [:]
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
        // Die Datei unter location verschwindet nach dieser Methode: erst in eine Prüfdatei verschieben (schnell),
        // die Prüfsumme dann außerhalb des Hauptthreads rechnen (2,4 GB dauern einige Sekunden).
        let check = ModelCatalog.path(name + ".pruefen")
        var ok = false
        if code == 200 || code == 206, let f = ModelCatalog.all.first(where: { $0.name == name }), ModelCatalog.complete(fileSize(location), f) {
            try? FileManager.default.removeItem(at: check)
            ok = (try? FileManager.default.moveItem(at: location, to: check)) != nil
        }
        MainActor.assumeIsolated {
            if ok, let f = current {
                verify(f, check)
            } else {
                failOver("Download fehlgeschlagen (\(code))")
            }
        }
    }

    /// K11 (Fable 20.12.): Endete die App während der Prüfung, blieb eine „.pruefen“-Datei (bis 2,4 GB) liegen,
    /// wenn danach ein anderes Paket gewählt wurde. Beim Start aufräumen (es läuft dann noch kein Download).
    nonisolated static func removeCheckLeftovers() {
        let fm = FileManager.default
        let files = (try? fm.contentsOfDirectory(at: AppPaths.models, includingPropertiesForKeys: nil)) ?? []
        for f in files where f.pathExtension == "pruefen" { try? fm.removeItem(at: f) }
    }

    /// Wie oft eine Datei mit falscher Prüfsumme ankam (je Download-Lauf)
    private var corrupt: [String: Int] = [:]

    private func verify(_ f: ModelFile, _ check: URL) {
        text = "Prüfe KI-Modelle (Teil \(fileCount - queue.count + 1) von \(fileCount)) …"
        Task.detached(priority: .userInitiated) {
            let good = ModelCatalog.sha256Ok(f.name, check)
            await MainActor.run { self.verified(f, check, good) }
        }
    }

    /// M5: passt die Prüfsumme nicht (abgebrochen, verändert), Datei verwerfen und einmal ganz neu laden;
    /// beim zweiten Mal verständliche Meldung statt eines späteren unklaren Ladefehlers.
    private func verified(_ f: ModelFile, _ check: URL, _ good: Bool) {
        if good {
            let target = ModelCatalog.path(f.name)
            try? FileManager.default.removeItem(at: target)
            if (try? FileManager.default.moveItem(at: check, to: target)) != nil {
                doneBytes += f.bytes
                queue.removeFirst()
                urlIndex = 0
                failures = 0
                next()
            } else {
                failOver("Datei konnte nicht gespeichert werden")
            }
            return
        }
        try? FileManager.default.removeItem(at: check)
        resumeData.removeValue(forKey: f.name)
        corrupt[f.name, default: 0] += 1
        if corrupt[f.name, default: 0] >= 2 {
            error = Self.corruptMessage
            queue = []
            continuation?.resume()
            continuation = nil
            return
        }
        next()
    }

    static let corruptMessage = "Eine heruntergeladene KI-Datei war beschädigt und wurde gelöscht. Bitte erneut starten, am besten im WLAN. Bereits geladene Teile bleiben erhalten."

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
