import Foundation
import ProtokollCore

/// Auswertung einer Aufnahme auf dem iPhone: Sprechererkennung → Spracherkennung (Parakeet) → Nachclustering →
/// Fachwortkorrektur → Protokoll und Aufgaben (Qwen). Gleicher Ablauf wie pc/pkpc/core.py (_transcribe, _summarize).
final class Pipeline: @unchecked Sendable {
    struct Input {
        var meeting: Meeting
        var audio: URL
        var vocabulary: [String]
        var domain: [String]
        var openTasks: [OpenTask]
        var set: ModelSet
        var summaryOnly: Bool
        /// Zusatzpaket „Fachbegriffe genauer“ geladen und das iPhone hat genug Arbeitsspeicher
        var fach: Bool = false
        /// Einstellung „Aufgaben erkennen“
        var detectTasks: Bool = true
    }

    struct Output {
        var segments: [Segment]
        var speakers: [Speaker]
        var durationSec: Double
        var result: GeneratorResult?
        /// erkannte Hauptsprache und (bei Sprachwechsel) alle gesprochenen Sprachen; nil = nicht neu bestimmt
        var language: String?
        var spokenLanguages: [String]?
        /// Kurzfassungen für Gäste (in der Sprache der Gäste)
        var versions: [MeetingVersion] = []
    }

    /// Ergebnis der Spracherkennung je Sprecher (nur mit Sprachpaket)
    private var langPlan: LanguageMix.Plan?

    private var cancelled = false
    private var llm: LlamaModel?
    private let lock = NSLock()

    func cancel() {
        lock.lock(); cancelled = true; let l = llm; lock.unlock()
        l?.cancel()
    }

    var isCancelled: Bool { lock.lock(); defer { lock.unlock() }; return cancelled }

    /// progress(Anteil 0…1, Text, Zwischenstand des Transkripts oder nil); Rückgabe false = abbrechen
    func run(_ inp: Input, progress: @escaping (Double, String, [Segment]?) -> Void) throws -> Output {
        var segments = inp.meeting.segments
        var speakers = inp.meeting.speakers
        var duration = inp.meeting.durationSec
        let transcribe = !inp.summaryOnly || segments.isEmpty
        if transcribe {
            let t = try self.transcribe(inp) { f, text, segs in progress(0.8 * f, text, segs) }
            segments = t.0; speakers = t.1; duration = t.2
        }
        if isCancelled { throw LlmError.cancelled }
        progress(transcribe ? 0.8 : 0, "Lade Sprachmodell …", nil)
        let base = transcribe ? 0.8 : 0.0
        var m = inp.meeting
        m.segments = segments
        m.speakers = speakers
        if let p = langPlan, let d = p.dominant {
            m.language = d
            m.spokenLanguages = p.languages.count > 1 ? p.languages : []
        }
        m.protocolLanguage = "de"
        let (res, versions) = try summarize(m, inp) { f, text in progress(base + (1 - base) * f, text, nil); return !self.isCancelled }
        return Output(segments: segments, speakers: speakers, durationSec: duration, result: res,
                      language: langPlan?.dominant, spokenLanguages: langPlan.map { $0.languages.count > 1 ? $0.languages : [] },
                      versions: versions)
    }

    // MARK: Mitschreiben

    func transcribe(_ inp: Input, progress: @escaping (Double, String, [Segment]?) -> Void) throws -> ([Segment], [Speaker], Double) {
        progress(0, "Lade Aufnahme …", nil)
        let samples = try AudioIO.readMono16k(inp.audio)
        if samples.count < 16000 { throw LlmError.failed("Die Aufnahme ist zu kurz.") }
        let duration = Double(samples.count) / 16000
        progress(0.01, "Erkenne Sprecher …", nil)
        let seg = ModelCatalog.path(ModelCatalog.segmentation), emb = ModelCatalog.path(ModelCatalog.embedding)
        var turns: [Align.Turn]
        do {
            let d = try Diarizer(segmentation: seg, embedding: emb, speakers: inp.meeting.expectedSpeakers)
            turns = d.process(Align.normalize(samples)) { f in progress(0.25 * f, "Erkenne Sprecher …", nil); return !self.isCancelled }
            // Teilnehmerliste als Obergrenze: mehr Stimmen als Teilnehmende sind meist im Lärm/Hall getrennte Stimmen
            let nList = inp.meeting.participants.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.count
            if inp.meeting.expectedSpeakers <= 0 && nList >= 2 && Set(turns.map { $0.speaker }).count > nList && !isCancelled {
                let d2 = try Diarizer(segmentation: seg, embedding: emb, speakers: nList)
                turns = d2.process(Align.normalize(samples)) { f in progress(0.25 * f, "Erkenne Sprecher …", nil); return !self.isCancelled }
            }
        }
        if isCancelled { throw LlmError.cancelled }
        let chunks = Align.planChunks(turns, samples)
        let count = (chunks.map { $0.speaker }.max() ?? 0) + 1
        let speakers = (0..<count).map { Speaker(id: $0, name: "Person \($0 + 1)") }
        // Sprachpaket: Sprache je Sprecher bestimmen (auch Sprachen, die nur Whisper kennt, und Sprachwechsel)
        langPlan = nil
        if inp.fach, let lid = try? LanguageIdentifier(dir: AppPaths.models) {
            progress(0.25, "Erkenne Sprache …", nil)
            let gl = Align.gain(samples)
            var found: [Int: [String?]] = [:]
            for (spk, groups) in LanguageMix.samples(chunks) {
                found[spk] = groups.map { group -> String? in
                    var x: [Float] = []
                    for (fa, fb) in group {
                        let a = min(max(Int(fa * 16000), 0), samples.count), b = min(max(Int(fb * 16000), a), samples.count)
                        x += Align.amplify(samples[a..<b], gl)
                    }
                    return x.count >= 16000 ? lid.identify(x) : nil
                }
            }
            let p = LanguageMix.plan(chunks, found)
            if p.dominant != nil { langPlan = p }
            if isCancelled { throw LlmError.cancelled }
        }
        let german = langPlan?.dominant == nil || langPlan?.dominant == "de"

        var g = Align.gain(samples)
        if g >= 0.9 && g <= 1.1 { g = 1.0 }
        // Lärm: Spracherkennung auf entrauschter Fassung (nur bei Bedarf; Sprechererkennung bleibt beim Original)
        var asr = samples
        var ga = g
        if ModelCatalog.enhancerReady && SpeechEnhancer.needed(SpeechEnhancer.measure(samples)) {
            progress(0.25, "Verbessere Sprache bei Lärm …", nil)
            if let den = try? Denoiser(model: ModelCatalog.path(ModelCatalog.enhancer.name)),
               let y = SpeechEnhancer.enhance(samples, denoise: { den.run($0) }, progress: { f in
                   progress(0.25, "Verbessere Sprache bei Lärm … \(Int(100 * f)) %", nil); return !self.isCancelled }) {
                asr = y
                ga = 1.0   // schon pegelangeglichen
            }
            if isCancelled { throw LlmError.cancelled }
        }
        let rec = try ParakeetRecognizer(dir: AppPaths.models)
        let wins = Align.parakeetWindows(asr, chunks, "de")
        let rate = 16000
        func piece(_ a: Int, _ b: Int) -> [Float] { ga == 1.0 ? Array(asr[a..<b]) : Align.amplify(asr[a..<b], ga) }
        func decode(_ x: [Float], _ off: Double) -> [Align.Word] { rec.decode(x, offset: off) }
        func again(_ fa: Double, _ fb: Double) -> [Align.Word] {
            let a = min(max(Int(fa * Double(rate)), 0), asr.count)
            let b = min(max(Int(fb * Double(rate)), a), asr.count)
            return b - a >= rate / 4 ? Align.recognizeWindow(piece(a, b), Double(a) / Double(rate), decode: decode) : []
        }
        var words: [Align.Word] = []
        var segments: [Segment] = []
        var tries: [String: Int] = [:]
        let names = inp.vocabulary
        for (i, (wa, wb)) in wins.enumerated() {
            if isCancelled { throw LlmError.cancelled }
            let a = min(max(Int(wa * Double(rate)), 0), samples.count)
            let b = min(max(Int(wb * Double(rate)), a), samples.count)
            if b - a >= rate / 4 {
                let found = Align.recognizeWindow(piece(a, b), wa, decode: decode)
                words += Align.hearNamesAgain(found, names, again, &tries)
            }
            segments = Align.wordsToSegments(words, chunks, renumber: false)
                .map { Segment(speakerId: $0.speakerId, start: $0.start, end: $0.end, text: Align.clean($0.text)) }
                .filter { !$0.text.isEmpty }
            let f = Double(i + 1) / Double(max(1, wins.count))
            progress(0.25 + 0.7 * f, "Schreibe mit … \(Int(100 * f)) %", segments)
        }
        // Sprecher in Sprachen, die Parakeet nicht kennt (z. B. Türkisch, Arabisch): Abschnitte mit Whisper erkennen
        if let p = langPlan {
            var byLang: [String: [Align.Turn]] = [:]
            for c in chunks { if let l = p.bySpeaker[c.speaker], LanguageMix.whisper.contains(l) { byLang[l, default: []].append(c) } }
            var doneCount = 0
            let total = byLang.values.reduce(0) { $0 + $1.count }
            for (l, cs) in byLang.sorted(by: { $0.key < $1.key }) {
                guard let wr = try? WhisperRecognizer(dir: AppPaths.models, language: l) else { continue }
                for c in cs {
                    if isCancelled { throw LlmError.cancelled }
                    var neu: [Align.Word] = []
                    var t = c.start
                    while t < c.end - 0.25 {
                        let e = min(c.end, t + 28)
                        let a = min(max(Int(t * Double(rate)), 0), asr.count), b = min(max(Int(e * Double(rate)), a), asr.count)
                        if b - a >= rate / 4 { neu += LanguageMix.spread(wr.text(piece(a, b)).trimmingCharacters(in: .whitespacesAndNewlines), t, e) }
                        t = e
                    }
                    words = LanguageMix.replace(words, c.start, c.end, with: neu)
                    doneCount += 1
                    progress(0.95, "Schreibe mit (\(GuestSummary.languageName(l))) … \(doneCount) von \(total)", nil)
                }
            }
            if total > 0 {
                segments = Align.wordsToSegments(words, chunks, renumber: false)
                    .map { Segment(speakerId: $0.speakerId, start: $0.start, end: $0.end, text: Align.clean($0.text)) }
                    .filter { !$0.text.isEmpty }
            }
        }
        // Nachclustering: jeder Satz zum ähnlichsten Sprecher, gleiche Stimmen zusammen (wie App und PC)
        if !words.isEmpty && Set(chunks.map { $0.speaker }).count >= 2, let ext = try? SpeakerEmbedder(model: emb) {
            progress(0.96, "Ordne Sprecher zu …", nil)
            let spk = Align.refineSpeakers(words, chunks, embed: { fa, fb in
                let a = min(max(Int(fa * Double(rate)), 0), samples.count)
                let b = min(max(Int(fb * Double(rate)), a), samples.count)
                if b - a < rate { return nil }
                return g == 1.0 ? ext.embed(samples[a..<b]) : ext.embed(Align.amplify(samples[a..<b], g)[...])
            }, minSpeakers: inp.meeting.expectedSpeakers)
            segments = Align.wordsToSegments(words, chunks, renumber: false, speakers: spk)
                .map { Segment(speakerId: $0.speakerId, start: $0.start, end: $0.end, text: Align.clean($0.text)) }
                .filter { !$0.text.isEmpty }
        }
        // Eigenes Wörterbuch und Branchen-Wortschatz
        let domain = german ? inp.domain : []
        if !inp.vocabulary.isEmpty || !domain.isEmpty {
            progress(0.98, "Prüfe Fachbegriffe …", nil)
            segments = segments.map {
                var s = $0
                s.text = Vocabulary.correct(s.text, own: inp.vocabulary, domain: domain)
                return s
            }
        }
        // Akustische Nachprüfung unsicherer Fachbegriffe (Zusatzpaket, nur deutsche Besprechungen)
        if inp.fach && german && !inp.domain.isEmpty && !words.isEmpty {
            progress(0.98, "Prüfe Fachbegriffe genauer …", nil)
            let f = FachNachpruefung(own: inp.vocabulary, domain: inp.domain, samples: samples.count,
                                     clip: { a, b in g == 1.0 ? Array(samples[a..<b]) : Align.amplify(samples[a..<b], g) },
                                     frei: { try WhisperRecognizer(dir: AppPaths.models, language: "de") },
                                     modell: { try OrtWhisper(dir: AppPaths.models) })
            if let r = try? f.anwenden(words, segments, progress: { done, total in
                progress(0.98, "Prüfe Fachbegriffe genauer … \(done) von \(total)", nil); return !self.isCancelled }) {
                segments = r.segments
            }
            if isCancelled { throw LlmError.cancelled }
        }
        let used = Set(segments.map { $0.speakerId })
        if segments.isEmpty { throw LlmError.failed("In der Aufnahme wurde keine Sprache erkannt.") }
        // Sprecher aus dem Gespräch benennen (Vorstellung, Anrede, Teilnehmerliste), wie Android/PC; nur Deutsch
        var named = speakers
        if german { named = SpeakerNaming.nameSpeakers(segments, speakers, participants: inp.meeting.participants, note: inp.meeting.isNote) }
        return (segments, named.filter { used.contains($0.id) }, duration)
    }

    // MARK: Protokoll

    func summarize(_ m: Meeting, _ inp: Input, progress: @escaping (Double, String) -> Bool) throws -> (GeneratorResult, [MeetingVersion]) {
        let model = try LlamaModel(path: ModelCatalog.path(inp.set.llm.name), context: inp.set.context)
        lock.lock(); llm = model; lock.unlock()
        defer { lock.lock(); llm = nil; lock.unlock() }
        if isCancelled { throw LlmError.cancelled }
        let gen = ProtocolGenerator(model: model, compactJson: inp.set.compactJson, tasksOn: inp.detectTasks)
        let vocab = Vocabulary.forPrompt(m.segments.map { $0.text }.joined(separator: "\n"), own: inp.vocabulary, domain: inp.domain)
        let spoken = !m.spokenLanguages.isEmpty ? m.spokenLanguages
            : (GuestSummary.code(m.language).isEmpty || m.language == "auto" ? [] : [GuestSummary.code(m.language)])
        var res = try gen.generate(title: m.title, dateMillis: m.createdAt, segments: m.segments, speakers: m.speakers,
                                   wantSummary: m.mode == "ERGEBNIS", agenda: m.agenda, openTasks: inp.openTasks,
                                   template: m.template, vocabulary: vocab, highlights: m.highlights, notes: m.notes,
                                   spoken: spoken, progress: progress)
        // nächster Termin aus dem Gespräch, falls im Protokoll vergessen (wie Android/PC)
        if !m.isNote && (m.protocolLanguage.isEmpty || m.protocolLanguage == "de") {
            res.summary = NextMeeting.complete(res.summary, m.segments.map { $0.text })
        }
        // Kurzfassung für Gäste: automatisch mit Standard und größer, mit „kompakt“ nur auf Knopfdruck (wie Android)
        var versions: [MeetingVersion] = []
        if m.mode == "ERGEBNIS" && inp.set.id != GuestSummary.COMPACT_SET {
            var g = m
            g.summary = res.summary
            g.tasks = res.tasks
            for l in GuestSummary.missingLanguages(g) {
                if isCancelled { throw LlmError.cancelled }
                _ = progress(1, "Kurzfassung für Gäste (\(GuestSummary.languageName(l))) …")
                if let v = try? guest(g, l, model, inp.set) { versions.append(v) }
            }
        }
        return (res, versions)
    }

    private func guest(_ m: Meeting, _ lang: String, _ model: LlamaModel, _ set: ModelSet) throws -> MeetingVersion? {
        try GuestSummary.generate(m, lang, contextSize: set.context, modelName: set.llm.name,
                                  nowMs: Int64(Date().timeIntervalSince1970 * 1000)) { system, user, maxTokens, temp in
            try model.complete(system: system, user: user, maxTokens: maxTokens, temperature: temp, grammar: nil,
                               progress: { _ in !self.isCancelled })
        }
    }

    /// Kurzfassung für Gäste auf Knopfdruck (lädt das Sprachmodell)
    func guestSummary(_ m: Meeting, _ lang: String, set: ModelSet) throws -> MeetingVersion? {
        let model = try LlamaModel(path: ModelCatalog.path(set.llm.name), context: set.context)
        lock.lock(); llm = model; lock.unlock()
        defer { lock.lock(); llm = nil; lock.unlock() }
        return try guest(m, lang, model, set)
    }
}

/// Warteschlange der Auswertungen (eine nach der anderen, im Hintergrund)
@MainActor
final class Processor: ObservableObject {
    @Published private(set) var busyId: String?
    private var queue: [(String, Bool)] = []
    private var pipeline: Pipeline?
    private weak var store: MeetingStore?

    func attach(_ s: MeetingStore) { store = s }

    func enqueue(_ id: String, summaryOnly: Bool = false) {
        guard let store else { return }
        if busyId == id || queue.contains(where: { $0.0 == id }) { return }
        store.update(id) { $0.status = .QUEUED; $0.error = nil; $0.progress = 0; $0.progressText = "Wartet …" }
        queue.append((id, summaryOnly))
        if busyId == nil { next() }
    }

    private var waiting: [(String, Bool)] = []

    /// nach dem Laden der Modelle: wartende Aufnahmen auswerten
    func modelsReady() {
        let w = waiting
        waiting = []
        for (id, summaryOnly) in w { enqueue(id, summaryOnly: summaryOnly) }
    }

    func cancel(_ id: String) {
        if busyId == id { pipeline?.cancel() }
        queue.removeAll { $0.0 == id }
        waiting.removeAll { $0.0 == id }
        store?.update(id) { if $0.status == .QUEUED { $0.status = .RECORDED; $0.progressText = "" } }
    }

    private func next() {
        guard let store, !queue.isEmpty else { busyId = nil; return }
        let (id, summaryOnly) = queue.removeFirst()
        guard let m = store.meeting(id) else { next(); return }
        let s = store.settings
        let set = ModelCatalog.set(s.modelSet)
        guard ModelCatalog.ready(set) else {
            // wie im Einrichtungsassistenten versprochen: warten, bis die Modelle geladen sind (modelsReady)
            store.update(id) { $0.status = .QUEUED; $0.error = nil; $0.progressText = "Wartet, bis die KI geladen ist" }
            waiting.append((id, summaryOnly))
            next()
            return
        }
        busyId = id
        let open: [OpenTask] = s.trackTasks && s.detectTasks
            ? store.openTaskCandidates(for: m).enumerated().map { i, x in
                OpenTask(key: "A\(i + 1)", taskId: x.1.id, meetingId: x.0.id, text: x.1.text, owner: x.1.owner) }
            : []
        let inp = Pipeline.Input(meeting: m, audio: store.audioURL(m), vocabulary: Vocabulary.cleanTerms(s.vocabulary + m.participants),
                                 domain: s.domain, openTasks: open, set: set, summaryOnly: summaryOnly,
                                 fach: ModelCatalog.fachReady && ModelCatalog.fachSuitable, detectTasks: s.detectTasks)
        let p = Pipeline()
        pipeline = p
        let bg = UIApplicationShim.beginBackground("Auswertung")
        Task.detached(priority: .userInitiated) {
            var lastUI = Date.distantPast
            do {
                let out = try p.run(inp) { f, text, segs in
                    let now = Date()
                    guard now.timeIntervalSince(lastUI) > 0.3 || f >= 1 else { return }
                    lastUI = now
                    Task { @MainActor in
                        store.update(id, persist: false) {
                            $0.status = f < 0.8 && !summaryOnly ? .TRANSCRIBING : .SUMMARIZING
                            $0.progress = f
                            $0.progressText = text
                            if let segs { $0.segments = segs }
                        }
                    }
                }
                await MainActor.run { self.apply(id, out, open) }
            } catch {
                let cancelled = (error as? LlmError) == .cancelled || p.isCancelled
                await MainActor.run {
                    store.update(id) {
                        $0.status = cancelled ? .RECORDED : .FAILED
                        $0.error = cancelled ? nil : error.localizedDescription
                        $0.progress = 0
                        $0.progressText = ""
                    }
                }
            }
            await MainActor.run {
                UIApplicationShim.endBackground(bg)
                self.pipeline = nil
                self.busyId = nil
                self.next()
            }
        }
    }

    /// Kurzfassung für Gäste auf Knopfdruck (nicht parallel zu einer Auswertung)
    @Published private(set) var guestBusy: String?
    @Published var guestError: String?

    func guestSummary(_ id: String, _ lang: String) {
        guard let store, let m = store.meeting(id), busyId == nil, guestBusy == nil else { return }
        let set = ModelCatalog.set(store.settings.modelSet)
        guard ModelCatalog.ready(set) else { guestError = "Die KI ist noch nicht geladen."; return }
        guestBusy = id
        busyId = id
        let p = Pipeline()
        pipeline = p
        var g = m
        g.protocolLanguage = "de"
        Task.detached(priority: .userInitiated) {
            let r = Result { try p.guestSummary(g, lang, set: set) }
            await MainActor.run {
                switch r {
                case .success(let v?):
                    store.update(id) { x in
                        x.versions.removeAll { $0.kind == v.kind && $0.lang == v.lang }
                        x.versions.append(v)
                    }
                case .success(nil): self.guestError = "Für diese Besprechung ließ sich keine Kurzfassung erstellen."
                case .failure(let e): if !p.isCancelled { self.guestError = e.localizedDescription }
                }
                self.guestBusy = nil
                self.pipeline = nil
                self.busyId = nil
                self.next()
            }
        }
    }

    private func apply(_ id: String, _ out: Pipeline.Output, _ open: [OpenTask]) {
        guard let store, let m = store.meeting(id) else { return }
        let dateText = DateFormatter.localizedString(from: Date(timeIntervalSince1970: Double(m.createdAt) / 1000), dateStyle: .medium, timeStyle: .none)
        if let res = out.result {
            let doneIds = Set(res.completed.map { $0.taskId })
            for t in res.completed {
                store.setTaskDone(t.meetingId, t.taskId, true, note: "Erledigt laut Besprechung „\(m.title)“ vom \(dateText)")
            }
            let follow = open.map { FollowUp(taskId: $0.taskId, meetingId: $0.meetingId, text: $0.text, owner: $0.owner,
                                             done: doneIds.contains($0.taskId), ref: res.completedRefs[$0.taskId] ?? -1) }
            store.update(id) { x in
                x.segments = out.segments
                x.speakers = out.speakers.map { sp in x.speakers.first { $0.id == sp.id && !$0.name.hasPrefix("Person ") } ?? sp }
                x.durationSec = out.durationSec
                let doneTexts = Set(x.tasks.filter { $0.done }.map { $0.text })
                x.tasks = res.tasks.map { var t = $0; if doneTexts.contains(t.text) { t.done = true }; return t }
                if x.mode == "ERGEBNIS" { x.summary = res.summary }
                x.followUps = follow
                x.sensitiveTerms = distinctCI(x.sensitiveTerms + res.sensitiveTerms)
                x.protocolLanguage = "de"
                if let l = out.language { x.language = l }
                if let sp = out.spokenLanguages { x.spokenLanguages = sp }
                for v in out.versions {
                    x.versions.removeAll { $0.kind == v.kind && $0.lang == v.lang }
                    x.versions.append(v)
                }
                // Sprachnotiz ohne Ordner: Ordner aus dem Diktat vorschlagen ("Notiz für Frau Meier", "Ordner Teamsitzung")
                if x.isNote && x.folderId.isEmpty {
                    let said = x.title + " " + out.segments.prefix(6).map { $0.text }.joined(separator: " ")
                    if let f = Folder.suggest(said, store.folders) { x.folderId = f.id }
                }
                x.status = .DONE
                x.error = nil
                x.progress = 1
                x.progressText = ""
            }
            if !store.settings.keepAudio { store.deleteAudio(id) }
        }
    }
}
