import Foundation
import ProtokollCore

/// Sprachmodell auf dem iPhone (llama.cpp über ios/App/Native/pk_llm.cpp, Grafikchip über Metal).
final class LlamaModel: TextModel {
    private let e: OpaquePointer
    let contextSize: Int
    /// Gleichbleibende Anweisungsteile (für vorberechnete Prompt-Anfänge, wie in der Android-App)
    var prefixes: [String] = [Prompts.SYSTEM]

    private static let once: Void = { pk_llm_init() }()

    init(path: URL, context: Int) throws {
        _ = LlamaModel.once
        guard let h = pk_llm_load(path.path, Int32(context), 0, 999) else {
            throw LlmError.failed("Das Sprachmodell konnte nicht geladen werden (zu wenig Arbeitsspeicher?).")
        }
        e = h
        contextSize = Int(pk_llm_context_size(h))
        pk_llm_set_cache_dir(h, AppPaths.kvcache.path)
    }

    deinit { pk_llm_free(e) }

    func cancel() { pk_llm_cancel(e) }

    func countTokens(_ text: String) -> Int { Int(pk_llm_count_tokens(e, text)) }

    final class Box {
        let f: ((Double) -> Bool)?
        let maxTokens: Int
        init(_ f: ((Double) -> Bool)?, _ maxTokens: Int) { self.f = f; self.maxTokens = maxTokens }
    }

    func complete(system: String, user: String, maxTokens: Int, temperature: Float, grammar: String?,
                  progress: ((Double) -> Bool)?) throws -> String {
        let box = Box(progress, maxTokens)
        let arg = Unmanaged.passRetained(box).toOpaque()
        defer { Unmanaged<Box>.fromOpaque(arg).release() }
        let pre = prefixes.filter { !$0.isEmpty }.joined(separator: "\u{1f}")
        let out = pk_llm_complete(e, system, user, Int32(maxTokens), temperature, grammar ?? "", pre.isEmpty ? nil : pre,
                                  { phase, done, total, a in
            guard let a else { return 1 }
            let b = Unmanaged<Box>.fromOpaque(a).takeUnretainedValue()
            guard let f = b.f else { return 1 }
            // Einlesen zählt 30 %, Schreiben 70 % (wie LlamaEngine in der Android-App)
            let frac = phase == 0 ? 0.3 * Double(done) / Double(max(1, total))
                                  : 0.3 + 0.7 * min(1, Double(done) / Double(max(1, total)))
            return f(frac) ? 1 : 0
        }, arg)
        guard let out else { throw LlmError.cancelled }
        defer { free(out) }
        let s = String(cString: out)
        if s == "\u{1}PROMPT_TOO_LONG" { throw LlmError.failed("Das Transkript ist für das Sprachmodell zu lang.") }
        if s == "\u{1}DECODE_FAILED" { throw LlmError.failed("Das Sprachmodell ist bei der Auswertung abgebrochen.") }
        return s
    }
}
