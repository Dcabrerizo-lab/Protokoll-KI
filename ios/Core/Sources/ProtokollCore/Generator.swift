import Foundation

/// Sprachmodell auf dem Gerät (llama.cpp) oder im Test eine Attrappe.
public protocol TextModel: AnyObject {
    var contextSize: Int { get }
    func countTokens(_ text: String) -> Int
    /// progress(Anteil) -> false bricht ab
    func complete(system: String, user: String, maxTokens: Int, temperature: Float, grammar: String?,
                  progress: ((Double) -> Bool)?) throws -> String
}

public enum LlmError: Error, Equatable, LocalizedError {
    case cancelled
    case invalidAnswer
    case failed(String)
    public var errorDescription: String? {
        switch self {
        case .cancelled: return "Abgebrochen"
        case .invalidAnswer: return "Ungültige Antwort des Sprachmodells"
        case .failed(let s): return s
        }
    }
}

public struct OpenTask: Equatable, Sendable {
    public var key: String, taskId: String, meetingId: String, text: String, owner: String
    public init(key: String, taskId: String, meetingId: String, text: String, owner: String) {
        self.key = key; self.taskId = taskId; self.meetingId = meetingId; self.text = text; self.owner = owner
    }
}

public struct CustomSection: Equatable, Sendable, Codable {
    public var title: String
    public var hint: String
    public init(title: String, hint: String = "") { self.title = title; self.hint = hint }
}

public struct CustomTemplate: Equatable, Sendable, Codable {
    public var name: String
    public var base: String
    public var sections: [CustomSection]
    public init(name: String, base: String = "ALLGEMEIN", sections: [CustomSection]) { self.name = name; self.base = base; self.sections = sections }
    public var usedSections: [CustomSection] { sections.filter { !$0.title.pstrip.isEmpty } }
}

public struct GeneratorResult: Sendable {
    public var summary: Summary
    public var tasks: [TaskItem]
    public var completed: [OpenTask] = []
    public var completedRefs: [String: Int] = [:]
    public var sensitiveTerms: [String] = []
}

/// Protokoll, Aufgaben, Quellenbelege, Aufgaben-Abgleich und sensible Begriffe aus dem Transkript.
/// Port von pkpc/generator.py (selbst Port von ProtocolGenerator.kt); Prompts aus Generated/Prompts.swift.
public final class ProtocolGenerator {
    public let model: TextModel
    public let compactJson: Bool
    let summaryGrammar: String
    let tasksGrammar: String
    /// Einstellung „Aufgaben erkennen“: aus = keine Aufgabenliste, das Modell schreibt sie nicht mit
    public let tasksOn: Bool

    static let weekdayLong = ["Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"]

    public init(model: TextModel, compactJson: Bool = false, tasksOn: Bool = true) {
        self.model = model
        self.compactJson = compactJson
        self.tasksOn = tasksOn
        summaryGrammar = compactJson ? ProtocolGenerator.compact(Prompts.SUMMARY_GRAMMAR) : Prompts.SUMMARY_GRAMMAR
        tasksGrammar = compactJson ? ProtocolGenerator.compact(Prompts.TASKS_GRAMMAR) : Prompts.TASKS_GRAMMAR
    }

    // ---------------------------------------------------------------- Regeln

    public static func extraRules(hasAgenda: Bool, hasOpenTasks: Bool, template: String = "ALLGEMEIN", hasHighlights: Bool = false) -> String {
        var out = Prompts.TASK_RULES
        if let rule = Prompts.TEMPLATE_RULES[template] { out += "\n" + rule }
        if hasAgenda { out += "\n" + Prompts.AGENDA_RULE }
        out += "\n" + (hasOpenTasks ? Prompts.FOLLOWUP_RULE : "\"erledigte_aufgaben\": immer leere Liste.")
        if hasHighlights { out += "\n" + Prompts.HIGHLIGHT_RULE }
        out += "\n" + Prompts.CITE_RULE
        return out
    }

    public static func cleanTitle(_ s: String) -> String {
        // wie templates.clean_title: Anführungszeichen/Steuerzeichen raus, höchstens 80 Zeichen
        let filtered = s.unicodeScalars.filter { !"\"„“”".unicodeScalars.contains($0) && $0.value >= 32 }
        var v = String.UnicodeScalarView(); v.append(contentsOf: filtered)
        return String(v).pstrip.pslice(0, 80)
    }

    public static func customRule(_ t: CustomTemplate) -> String? {
        let secs = t.usedSections
        if secs.isEmpty { return nil }
        var out = "Vorlage „\(cleanTitle(t.name))“: \(Prompts.CUSTOM_RULE_HEAD)"
        for (i, sec) in secs.enumerated() {
            out += "\n\(i + 1). \"\(sec.title)\""
            if !sec.hint.isEmpty { out += ": \(sec.hint)" }
        }
        return out + "\n" + Prompts.CUSTOM_RULE_TAIL
    }

    public static func templateHead(_ rule: String?, _ header: String) -> String {
        rule == nil ? header : "\(rule!)\n\n\(header)"
    }

    public static func sectionsGrammar(_ sections: [CustomSection]) -> String {
        let themen = Prompts.SUMMARY_GRAMMAR.components(separatedBy: "\n").first { $0.hasPrefix("themen ::=") }!
        let fixed = (0..<sections.count).map { "abschnitt\($0 + 1)" }.joined(separator: #" ",\n    " "#)
        var rule = #"themen ::= "[\n    " "# + fixed + #" (",\n    " thema)* "\n  ]""#
        for (i, sec) in sections.enumerated() {
            rule += "\nabschnitt\(i + 1) ::= " + #""{\n      \"titel\": \""# + sec.title + #"\",\n      \"punkte\": " punktliste "\n    }""#
        }
        return Prompts.SUMMARY_GRAMMAR.replacingOccurrences(of: themen, with: rule)
    }

    public static func alignSections(_ s: Summary, _ sections: [CustomSection], noEntry: String = Prompts.NO_ENTRY) -> Summary {
        func key(_ t: String) -> String { t.lowercased().pstrip.prstrip(":.").pstrip }
        var points = Array(repeating: [String](), count: sections.count)
        var refs = Array(repeating: [Int](), count: sections.count)
        var rest: [Topic] = []
        for t in s.topics {
            guard let i = sections.firstIndex(where: { key($0.title) == key(t.title) }) else {
                if !t.points.isEmpty { rest.append(t) }
                continue
            }
            for (j, p) in t.points.enumerated() where !p.pstrip.isEmpty {
                points[i].append(p)
                refs[i].append(j < t.refs.count ? t.refs[j] : -1)
            }
        }
        let fixed = sections.enumerated().map { i, sec in
            Topic(title: sec.title, points: points[i].isEmpty ? [noEntry] : points[i], refs: points[i].isEmpty ? [-1] : refs[i])
        }
        return Summary(overview: s.overview, topics: fixed + rest, decisions: s.decisions, openPoints: s.openPoints,
                       decisionRefs: s.decisionRefs, openPointRefs: s.openPointRefs)
    }

    static let reCompact = Re(#"(,?)\\n *"#)

    /// Dieselbe Grammatik in einer Zeile (wie die App bei „Kompakt“)
    /// „Aufgaben erkennen“ aus: "aufgaben": [] fest vorgegeben (wie ProtocolGenerator.withoutTasks, generator.without_tasks)
    public static func withoutTasks(_ grammar: String) -> String {
        grammar.replacingOccurrences(of: "\" tasks tail", with: "[]\" tail")
    }

    public static func compact(_ grammar: String) -> String {
        reCompact.sub(grammar) { m in (m.group(1) ?? "").isEmpty ? "" : ", " }
    }

    // ---------------------------------------------------------------- Erzeugen

    public func generate(title: String, dateMillis: Int64, segments: [Segment], speakers: [Speaker], wantSummary: Bool,
                         agenda: [String] = [], openTasks: [OpenTask] = [], template: String = "ALLGEMEIN",
                         vocabulary: [String] = [], custom: CustomTemplate? = nil, highlights: [Double] = [],
                         notes: [MeetingNote] = [], spoken: [String] = [],
                         progress: @escaping (Double, String) -> Bool = { _, _ in true }) throws -> GeneratorResult {
        // Aufgaben aus und Wortprotokoll: nichts zu schreiben
        if !tasksOn && !wantSummary { return GeneratorResult(summary: Summary(), tasks: []) }
        var names: [Int: String] = [:]
        for s in speakers { names[s.id] = s.name }
        func nameOf(_ i: Int) -> String { names[i] ?? "Person \(i + 1)" }

        let marked = highlightedSegments(segments, highlights)
        let lines = segments.enumerated().map { i, s in "[\(i)] \(marked.contains(i) ? Prompts.MARK : "")\(nameOf(s.speakerId)): \(s.text)" }
        var participants: [String] = []
        for s in segments where !participants.contains(nameOf(s.speakerId)) { participants.append(nameOf(s.speakerId)) }
        let day = Dates.Day.fromMillis(dateMillis)
        let dateText = String(format: "%@, %02d.%02d.%d", ProtocolGenerator.weekdayLong[day.weekday], day.d, day.m, day.y)
        let tpl = Templates.of(template)
        let sections = custom?.usedSections ?? []
        let base = custom?.base ?? tpl.name
        var header = "Besprechung: \(title)\nDatum: \(dateText)\nTeilnehmende: \(participants.joined(separator: ", "))"
        if let c = custom {
            header += "\nArt: \(ProtocolGenerator.cleanTitle(c.name))"
        } else if tpl.name != "ALLGEMEIN" {
            header += "\nArt: \(tpl.label)"
        }
        if !vocabulary.isEmpty {
            header += "\nRichtige Schreibweise von Namen und Fachbegriffen: " + vocabulary.prefix(60).joined(separator: ", ")
        }
        if !agenda.isEmpty {
            header += "\nTagesordnung:\n" + agenda.enumerated().map { "TOP \($0.offset + 1): \($0.element)\n" }.joined()
        }
        if !openTasks.isEmpty {
            header += "\nOffene Aufgaben aus früheren Besprechungen:\n" + openTasks.map { "\($0.key): \($0.text) (\($0.owner))\n" }.joined()
        }
        let block = MeetingContext.promptBlock(notes, segments)
        if !block.isEmpty { header += "\n" + block }
        if let rule = ProtocolGenerator.crossLanguageRule(spoken) { header += "\n" + rule }
        header = header.prstripWS
        let head = ProtocolGenerator.templateHead(custom.flatMap { ProtocolGenerator.customRule($0) }, header)

        let ctx = model.contextSize
        let summaryMax = min(2600, ctx / 3)
        let notesMax = min(1000, ctx / 5)
        let tasksMax = min(1400, ctx / 4)
        let reserve = summaryMax + 900 + model.countTokens(head)
        let budget = max(1500, ctx - reserve)
        let chunks = chunk(lines, budget)

        let steps = Double((chunks.count > 1 && wantSummary ? chunks.count : 0) + (wantSummary ? 1 : chunks.count))
        var step = 0.0
        func prog(_ text: String, _ inner: Double = 0) -> Bool { progress(min(1, max(0, (step + inner) / steps)), text) }
        func inner(_ label: String) -> (Double) -> Bool { { f in prog(label, f) } }

        var extras: String
        var sGrammar = summaryGrammar
        if custom == nil {
            extras = ProtocolGenerator.extraRules(hasAgenda: !agenda.isEmpty, hasOpenTasks: !openTasks.isEmpty, template: tpl.name, hasHighlights: !marked.isEmpty)
        } else {
            extras = ProtocolGenerator.extraRules(hasAgenda: !agenda.isEmpty && sections.isEmpty, hasOpenTasks: !openTasks.isEmpty, template: "ALLGEMEIN", hasHighlights: !marked.isEmpty)
            if !sections.isEmpty {
                let g = ProtocolGenerator.sectionsGrammar(sections)
                sGrammar = compactJson ? ProtocolGenerator.compact(g) : g
            }
        }
        if !tasksOn { sGrammar = ProtocolGenerator.withoutTasks(sGrammar) }
        let notesHeader = marked.isEmpty ? header : header + "\n" + Prompts.HIGHLIGHT_NOTES_RULE
        var raws: [String] = []
        if wantSummary {
            var material: String
            if chunks.count == 1 {
                material = "Transkript:\n" + chunks[0]
            } else {
                var notesOut: [String] = []
                for (i, c) in chunks.enumerated() {
                    let label = "Fasse Abschnitt \(i + 1) von \(chunks.count) zusammen …"
                    if !prog(label) { throw LlmError.cancelled }
                    let n = try model.complete(system: Prompts.SYSTEM, user: pyFormat(Prompts.NOTES_PROMPT, [notesHeader, i + 1, chunks.count, c]),
                                               maxTokens: notesMax, temperature: 0.2, grammar: nil, progress: inner(label))
                    step += 1
                    notesOut.append("Notizen zu Teil \(i + 1):\n\(n)")
                }
                material = notesOut.joined(separator: "\n\n")
            }
            let label = "Schreibe Protokoll und Aufgaben …"
            if !prog(label) { throw LlmError.cancelled }
            var fitted = material
            for _ in 0..<12 {
                let tokens = model.countTokens(Prompts.SYSTEM) + model.countTokens(pyFormat(Prompts.SUMMARY_PROMPT, [extras, head, fitted]))
                if tokens + summaryMax + 64 <= ctx { break }
                fitted = ProtocolGenerator.shortenEvenly(fitted, 0.8)
            }
            raws.append(try model.complete(system: Prompts.SYSTEM, user: pyFormat(Prompts.SUMMARY_PROMPT, [extras, head, fitted]),
                                           maxTokens: summaryMax, temperature: 0.2, grammar: sGrammar, progress: inner(label)))
            step += 1
        } else {
            for (i, c) in chunks.enumerated() {
                let label = chunks.count > 1 ? "Ermittle Aufgaben (\(i + 1)/\(chunks.count)) …" : "Ermittle Aufgaben …"
                if !prog(label) { throw LlmError.cancelled }
                raws.append(try model.complete(system: Prompts.SYSTEM, user: pyFormat(Prompts.TASKS_PROMPT, [extras, header, c]),
                                               maxTokens: tasksMax, temperature: 0, grammar: tasksGrammar, progress: inner(label)))
                step += 1
            }
        }

        func safeTasks(_ r: String) -> [TaskItem] { (try? ProtocolGenerator.parseTasks(r, segments.count)) ?? [] }

        let n = segments.count
        var summary = Summary()
        if wantSummary {
            summary = (try? ProtocolGenerator.parseSummary(raws[0], n)) ?? Summary()
            if !sections.isEmpty { summary = ProtocolGenerator.alignSections(summary, sections) }
        }
        let cross = ProtocolGenerator.crossLanguageRule(spoken) != nil
        let owner: (TaskItem) -> String = { t in ProtocolGenerator.resolveOwner(t.owner, t.ref, segments, nameOf, t.text) }
        // Abschrift einer offenen Aufgabe früherer Besprechungen ohne Grundlage im Transkript: wird schon
        // als offen geführt (wie generator.py und die Android-App)
        let copied: (TaskItem) -> Bool = { t in ProtocolGenerator.isCopiedOpenTask(t, openTasks, segments) }
        // Wie ProtocolGenerator.kt und generator.py: Beleg und Frist prüfen, inhaltsleere Aufgaben verwerfen, Zusagen und
        // Aufträge im Transkript, die keine Aufgabe abdeckt, ohne weitere Modellrunde als Aufgabe ergänzen
        let refined = ProtocolGenerator.nachbearbeiten(raws.flatMap { safeTasks($0) }, segments, day, cross: cross,
                                                       owner: owner, copied: copied, nameOf: nameOf)
        var tasks = tasksOn ? refined.tasks : []
        if tasksOn && !refined.pending && wantSummary && tasks.isEmpty {
            // Keine Aufgaben und keine erkennbaren Zusagen: zur Sicherheit gezielt nachfassen (nur Aufgaben, je Abschnitt)
            let commitments = TranscriptRules.commitments(segments)
            for c in chunks {
                if !progress(0.97, "Prüfe Aufgaben …") { throw LlmError.cancelled }
                let r = try model.complete(system: Prompts.SYSTEM, user: pyFormat(Prompts.TASKS_PROMPT, [extras, header, c]),
                                           maxTokens: tasksMax, temperature: 0, grammar: tasksGrammar, progress: nil)
                raws.append(r)
                tasks += ProtocolGenerator.refineTasks(safeTasks(r), segments, commitments, day, cross: cross, owner: owner)
                    .filter { !copied($0) }
            }
        }
        var doneKeys: [String: Int] = [:]
        var doneOrder: [String] = []
        for r in raws {
            for (k, ref) in ProtocolGenerator.parseCompleted(r, n) where doneKeys[k] == nil {
                doneKeys[k] = ref; doneOrder.append(k)
            }
        }
        let completed = openTasks.filter { doneKeys[$0.key] != nil }
        var finalTasks = ProtocolGenerator.dedupe(tasks)
        if wantSummary { summary = MeetingContext.ensureHighlights(summary, segments, marked, finalTasks) }
        var sens = raws.flatMap { ProtocolGenerator.parseSensitive($0, participants) }
        if Templates.of(base).concernsClients { sens += ProtocolGenerator.addressedClients(segments, finalTasks) }
        finalTasks = ProtocolGenerator.clientOwners(finalTasks, sens, segments, nameOf, [])
        summary = ProtocolGenerator.ohneAufgabenBeschluesse(summary, finalTasks)
        _ = progress(1, "Fertig")
        var refs: [String: Int] = [:]
        for t in completed { refs[t.taskId] = doneKeys[t.key] ?? -1 }
        return GeneratorResult(summary: summary, tasks: finalTasks, completed: completed, completedRefs: refs,
                               sensitiveTerms: distinctCI(sens))
    }

    public func chunk(_ lines: [String], _ budget: Int) -> [String] {
        let everything = lines.joined(separator: "\n")
        if model.countTokens(everything) <= budget { return [everything] }
        var chunks: [String] = [], cur: [String] = []
        var curTokens = 0
        for line in lines {
            let t = model.countTokens(line) + 1
            if curTokens + t > budget && !cur.isEmpty {
                chunks.append(cur.joined(separator: "\n").pstrip)
                cur = []; curTokens = 0
            }
            cur.append(line)
            curTokens += t
        }
        if !cur.isEmpty { chunks.append(cur.joined(separator: "\n").pstrip) }
        return chunks
    }

    // ---------------------------------------------------------------- Nachbearbeitung

    static let address = Re(#"\b(Frau|Herr|Herrn)\s+(?:Dr\.\s+)?([A-ZÄÖÜ](?:[^\W\d_]|-){1,30})"#)
    static let generic = Re(#"^(Person \d+|Sprecher(in)? \d+|offen|unklar|unbekannt|keine angabe|niemand|alle|alle beteiligten|alle mitarbeitenden|das team|team|ich|sie|du|wir|er|ihr|-|n/?a|)$"#, ignoreCase: true)

    static let angesprochen = Re(#"\b(?:Frau|Herr)\s+([A-ZÄÖÜ][^\W\d_]+)\s*,|,\s*(?:Frau|Herr)\s+([A-ZÄÖÜ][^\W\d_]+)\s*[.?!]?\s*$"#)
    static let zusage = Re(#"\b(mache? ich|übernehme ich|erledige ich|kümmere mich|wird gemacht|verstanden)\b"#, ignoreCase: true)

    /// Klientin/Bewohner als Verantwortliche („Vitalzeichen von Frau Wagner kontrollieren – Frau Wagner“): zusagende
    /// andere Stimme direkt danach, sonst „offen“ (wie client_owners in pkpc.generator).
    public static func clientOwners(_ tasks: [TaskItem], _ sensitive: [String], _ segments: [Segment],
                                    _ nameOf: (Int) -> String, _ invited: [String]) -> [TaskItem] {
        var staff = Set<String>()
        for n in invited + segments.map({ nameOf($0.speakerId) }) {
            for w in n.lowercased().psplitSpace() where w.count >= 3 && !["frau", "herr", "person"].contains(w) { staff.insert(w) }
        }
        for g in segments {
            for m in angesprochen.finditer(g.text) { staff.insert((m.group(1) ?? m.group(2) ?? "").lowercased()) }
        }
        var clients = Set<String>()
        for t in sensitive {
            for w in t.lowercased().psplitSpace() where w.count >= 3 && !staff.contains(w) && !["frau", "herr", "herrn"].contains(w) {
                clients.insert(w)
            }
        }
        return tasks.map { t in
            let sur = t.owner.pstrip.isEmpty ? "" : (t.owner.pstrip.psplitSpace().last ?? "").lowercased()
            if generic.matches(t.owner.pstrip) || !clients.contains(sur) || !t.text.lowercased().contains(sur) { return t }
            var owner = "offen"
            if (0..<segments.count).contains(t.ref) {
                let spk = segments[t.ref].speakerId
                for g in segments[(t.ref + 1)..<min(t.ref + 3, segments.count)] where g.speakerId != spk {
                    if zusage.matches(g.text) { owner = nameOf(g.speakerId) }
                    break
                }
            }
            var u = t
            u.owner = owner
            return u
        }
    }

    public static func addressedClients(_ segments: [Segment], _ tasks: [TaskItem]) -> [String] {
        var staff = Set<String>()
        for t in tasks {
            for m in address.finditer(t.owner) { staff.insert(m.group(2)!.lowercased()) }
            for w in t.owner.psplitSpace() { staff.insert(w.lowercased()) }
        }
        let found = segments.flatMap { s in address.finditer(s.text).map { $0.group(2)! } }
        return distinctCI(found.filter { !staff.contains($0.lowercased()) })
    }

    static let ichTrenner = Re(#",|\bund\b"#)

    /// „Frau Fuchs, ich“: „ich“ in einer Aufzählung ist die sprechende Person des Belegs (wie ich_ersetzen).
    public static func ichErsetzen(_ owner: String, _ ref: Int, _ segments: [Segment], _ nameOf: (Int) -> String) -> String {
        let ich: Set<String> = ["ich", "mir", "mich"]
        let parts = ichTrenner.sub(owner, "\u{1}").components(separatedBy: "\u{1}").map { $0.pstrip }.filter { !$0.isEmpty }
        if parts.count < 2 || !parts.contains(where: { ich.contains($0.lowercased()) }) { return owner }
        let me = (0..<segments.count).contains(ref) ? nameOf(segments[ref].speakerId) : ""
        var out: [String] = []
        for p in parts {
            let q = ich.contains(p.lowercased()) ? me : p
            if !q.isEmpty && !out.contains(where: { $0.lowercased() == q.lowercased() }) { out.append(q) }
        }
        return out.isEmpty ? owner : out.joined(separator: ", ")
    }

    static let taskName = Re(#"(?<!für )(?<!mit )(?<!von )(?<!bei )(?<!an )(?<!zu )(?<!über )(?<!um )(?<!gegen )(?<!ohne )(?<!und )\b(Frau|Herr)\s+(?:Dr\.\s+)?([A-ZÄÖÜ](?:[^\W\d_]|-){1,30})"#)
    static let labelRe = Re(#"^(?:Person|Sprecher(?:in)?) (\d+)$"#)
    static let personRe = Re(#"^Person (\d+)$"#)

    /// Wie resolveOwner in ProtocolGenerator.kt/generator.py: Zuständige aus dem passenden Belegsatz (Anrede/Zuweisung,
    /// Selbstverpflichtung, Bitte an das Gegenüber), nicht aus der ersten Anrede im Beitrag
    public static func resolveOwner(_ owner0: String, _ ref: Int, _ segments: [Segment], _ nameOf: (Int) -> String, _ taskText: String = "") -> String {
        let o = ichErsetzen(owner0.pstrip, ref, segments, nameOf)
        func known(_ k: Int) -> String? { let n = nameOf(k); return n.isEmpty || labelRe.matches(n) ? nil : n }
        if !generic.matches(o.pstrip) {
            // Belegsatz weist ausdrücklich jemand anderem zu: der Beleg gewinnt
            if let e = TranscriptRules.explicitOwner(ref, segments, known, taskText), e.lowercased() != o.lowercased(),
               !o.lowercased().contains((e.components(separatedBy: " ").last ?? e).lowercased()) { return e }
            return o
        }
        // Name steht in der Aufgabe selbst ("Herr Wagner klärt die Telefonanlage"), nicht als Empfänger ("für Herrn X")
        let head = taskText.components(separatedBy: "(").first ?? taskText
        if let m = taskName.search(head) {
            let rest = (taskText as NSString).substring(from: m.utf16Range.location)
            if m.utf16Range.location == 0 || TranscriptRules.assignedName(rest) != nil { return "\(m.group(1)!) \(m.group(2)!)" }
        }
        let labelId = personRe.search(o).flatMap { Int($0.group(1) ?? "") }.map { $0 - 1 }
        if segments.indices.contains(ref) {
            if let f = TranscriptRules.ownerFromRef(ref, segments, known, nameOf, taskText) { return f }
            if let id = labelId, TranscriptRules.selfCommittedNear(id, ref, segments) { return known(id) ?? o }
            for i in [ref, ref - 1] where (0..<segments.count).contains(i) {
                let seg = segments[i]
                guard let m = address.search(seg.text) else { continue }
                let name = (m.group(1) == "Herrn" ? "Herr" : m.group(1)!) + " " + m.group(2)!
                // Wer spricht, meint mit der Anrede jemand anderen
                if nameOf(seg.speakerId).lowercased() == name.lowercased() { continue }
                return name
            }
        }
        if let id = labelId, let n = known(id) { return n }
        return o
    }

    static let word4 = Re(#"[^\W_]{4,}"#)
    static let stop: Set<String> = ["bitte", "sich", "sind", "wird", "werden", "noch", "dann", "auch", "eine", "einen", "einer",
                                    "dass", "diese", "dieser", "nicht", "habe", "haben", "kann", "können", "sollen"]

    static func contentWords(_ t: String) -> Set<String> { words(address.sub(t, " ")) }

    /// Fast wortgleich mit einer offenen Aufgabe (zwei gemeinsame Wörter) und ohne Grundlage im Transkript: kein
    /// Beleg, oder der Beleg teilt keine zwei Wörter mit ihr (wie is_copied_open_task in generator.py).
    public static func isCopiedOpenTask(_ t: TaskItem, _ openTasks: [OpenTask], _ segments: [Segment]) -> Bool {
        guard openTasks.contains(where: { words($0.text).intersection(words(t.text)).count >= 2 }) else { return false }
        guard segments.indices.contains(t.ref) else { return true }
        return contentWords(t.text).intersection(contentWords(segments[t.ref].text)).count < 2
    }

    static func words(_ t: String) -> Set<String> {
        Set(word4.findall(t.lowercased()).map { $0.pslice(0, 6) }.filter { !stop.contains($0) })
    }

    public static func locateRef(_ taskText: String, _ segments: [Segment]) -> Int {
        let w = words(taskText)
        if w.count < 2 { return -1 }
        var best = -1, bestScore = 1
        for (i, s) in segments.enumerated() {
            let score = words(s.text).intersection(w).count
            if score > bestScore { best = i; bestScore = score }
        }
        return best
    }

    static let markTag = Re(#"\s*\[MARKIERT\]"#)
    static let refRe = Re(#"\s*\[(\d{1,5})(?:\s*[,;–-]\s*\d{1,5})*]"#)
    static let placeholder = Re(#"\s*\[(?:zeilennummer|zeilen-nr\.?|zeile|nr\.?|nummer|quelle)]"#, ignoreCase: true)
    static let spaceBeforePunct = Re(#"\s+([.,;:!?])"#)

    static let doppelpunkt = Re(#"(?<!\.)\.\.(?!\.)|\.{4,}"#)
    /// „eingeführt. [3]. [4].“ → „eingeführt.“ (wie generator.py)
    static let refNachPunkt = Re(#"(?<=\.)(?:\s*\[\d{1,5}(?:\s*[,;–-]\s*\d{1,5})*]\s*\.)+"#)

    public static func splitRef(_ raw: String, _ segmentCount: Int) -> (String, Int) {
        var ref = -1
        for m in refRe.finditer(raw) {
            if let idx = Int(m.group(1)!), ref < 0, idx >= 0, idx < segmentCount { ref = idx }
        }
        let text = spaceBeforePunct.sub(placeholder.sub(refRe.sub(markTag.sub(refNachPunkt.sub(raw, ""), ""), ""), ""), #"\1"#).pstrip
        // „… beschlossen. [3].“ → kein doppelter Punkt („..“, aber „…“ bleibt)
        return (doppelpunkt.sub(text, "."), ref)
    }

    public static func shortenEvenly(_ text: String, _ factor: Double) -> String {
        var out: [String] = []
        for part in text.components(separatedBy: "\n\n") {
            let keep = Int(Double(part.plen) * factor)
            if part.plen <= keep { out.append(part); continue }
            let t = part.pslice(0, keep)
            let nl = t.prfind("\n")
            out.append(nl > keep / 2 ? t.pslice(0, nl) : t)
        }
        return out.joined(separator: "\n\n")
    }

    public static func repairJson(_ raw: String) -> String? {
        var stack: [Character] = []
        var inString = false, escape = false
        var cut = -1
        var cutStack: [Character] = []
        let chars = Array(raw.unicodeScalars).map { Character($0) }
        for (i, c) in chars.enumerated() {
            if inString {
                if escape { escape = false } else if c == "\\" { escape = true } else if c == "\"" { inString = false }
                continue
            }
            if c == "\"" {
                inString = true
            } else if c == "{" || c == "[" {
                stack.append(c)
            } else if c == "}" || c == "]" {
                if stack.isEmpty { break }
                stack.removeLast()
                if stack.isEmpty { return raw.pslice(0, i + 1) }
                cut = i; cutStack = stack
            } else if c == "," {
                if !stack.isEmpty { cut = i - 1; cutStack = stack }
            }
        }
        if cut < 0 { return nil }
        var s = raw.pslice(0, cut + 1).prstripWS.prstrip(",")
        for o in cutStack.reversed() { s += o == "{" ? "}" : "]" }
        return s
    }

    static func jsonObject(_ raw: String) throws -> JValue {
        func parse(_ s: String) -> JValue? {
            guard let v = JValue.parse(s), case .object = v else { return nil }
            return v
        }
        let s = raw.pfind("{"), e = raw.prfind("}")
        if s >= 0 && e > s, let v = parse(raw.pslice(s, e + 1)) { return v }
        if s >= 0, let r = repairJson(raw.pslice(s)), let v = parse(r) { return v }
        throw LlmError.invalidAnswer
    }

    /// wie _strings in generator.py: Zeichenketten und Zahlen (auch true/false, in Python int), getrimmt, ohne leere
    static func strings(_ v: JValue?) -> [String] {
        guard case .array(let a)? = v else { return [] }
        return a.compactMap { x -> String? in
            switch x {
            case .string, .int, .float, .bool:
                let t = x.pyStr.pstrip
                return t.isEmpty ? nil : t
            default: return nil
            }
        }
    }

    /// str(x or "")
    static func orEmpty(_ v: JValue?) -> String {
        guard let v = v, v.truthy else { return "" }
        return v.pyStr
    }

    public static func parseSummary(_ raw: String, _ segmentCount: Int = 1_000_000_000) throws -> Summary {
        let o = try jsonObject(raw)
        let decisions = strings(o["beschluesse"]).map { splitRef($0, segmentCount) }
        let open = strings(o["offene_punkte"]).map { splitRef($0, segmentCount) }
        var topics: [Topic] = []
        if let th = o["themen"], th.truthy, case .array(let arr) = th {
            for t in arr {
                guard case .object = t else { continue }
                let pts = strings(t["punkte"]).map { splitRef($0, segmentCount) }
                let title = splitRef(orEmpty(t["titel"]), 0).0
                if !title.isEmpty { topics.append(Topic(title: title, points: pts.map { $0.0 }, refs: pts.map { $0.1 })) }
            }
        }
        return Summary(overview: splitRef(orEmpty(o["zusammenfassung"]), 0).0, topics: topics,
                       decisions: decisions.map { $0.0 }, openPoints: open.map { $0.0 },
                       decisionRefs: decisions.map { $0.1 }, openPointRefs: open.map { $0.1 })
    }

    static func normField(_ v: String) -> String {
        var s = splitRef(v, 0).0
        if s.isEmpty { s = "offen" }
        if ["unbekannt", "n/a", "keine"].contains(s.lowercased()) || s == "-" { return "offen" }
        return s
    }

    public static func parseTasks(_ raw: String, _ segmentCount: Int = 1_000_000_000) throws -> [TaskItem] {
        guard case .array(let arr)? = try jsonObject(raw)["aufgaben"] else { return [] }
        var out: [TaskItem] = []
        for t in arr {
            guard case .object = t else { continue }
            let (raw, ref) = splitRef(orEmpty(t["aufgabe"]), segmentCount)
            let bare = speakerPrefix.sub(raw) { _ in "" }
            let text = bare.pslice(0, 1).uppercased() + bare.pslice(1)
            if text.isEmpty { continue }
            out.append(TaskItem(text: text, owner: normField(orEmpty(t["verantwortlich"])), due: normField(orEmpty(t["frist"])), ref: ref))
        }
        return out
    }

    static let aKey = Re(#"\bA\d{1,3}\b"#)

    public static func parseCompleted(_ raw: String, _ segmentCount: Int = 1_000_000_000) -> [(String, Int)] {
        guard let o = try? jsonObject(raw) else { return [] }
        var out: [(String, Int)] = []
        for s in strings(o["erledigte_aufgaben"]) {
            if let m = aKey.search(s) {
                let k = m.group(0)!
                out.append((k, splitRef(s.replacingOccurrences(of: k, with: ""), segmentCount).1))
            }
        }
        return out
    }

    public static func parseSensitive(_ raw: String, _ participants: [String] = []) -> [String] {
        let people = Set(participants.map { $0.lowercased() })
        guard let o = try? jsonObject(raw) else { return [] }
        var out: [String] = []
        for s in strings(o["sensible_daten"]) {
            let v = splitRef(s, 0).0.pstrip.pstrip("\"„“")
            if v.plen >= 3 && !people.contains(v.lowercased()) && !v.lowercased().hasPrefix("person ") { out.append(v) }
        }
        return out
    }

    static let nonWordKey = Re("[^a-zäöüß0-9 ]")

    static let langesNomen = Re(#"(?<![^\W\d_])[A-ZÄÖÜ][a-zäöüß]{7,}"#)

    /// Beschluss, der nur eine erfasste Aufgabe wiederholt: steht schon bei den Aufgaben (wie pkpc.generator).
    public static func ohneAufgabenBeschluesse(_ summary: Summary, _ tasks: [TaskItem]) -> Summary {
        if summary.decisions.isEmpty || tasks.isEmpty { return summary }
        var keep: [String] = [], refs: [Int] = []
        for (i, d) in summary.decisions.enumerated() {
            let low = d.lowercased()
            let nouns = Set(langesNomen.findall(d).map { $0.lowercased() })
            let dup = !low.contains("abstimmung") && tasks.contains { t in
                let parts = t.owner.pstrip.split(whereSeparator: { $0.isWhitespace })
                guard let lastSub = parts.last else { return false }
                let last = String(lastSub).lowercased()
                if generic.matches(t.owner.pstrip) || last.count < 3 { return false }
                let esc = NSRegularExpression.escapedPattern(for: last)
                guard Re("(?<![^\\W\\d_])\(esc)(?![^\\W\\d_])").matches(low) else { return false }
                return !nouns.isDisjoint(with: Set(langesNomen.findall(t.text).map { $0.lowercased() }))
            }
            if !dup { keep.append(d); refs.append(i < summary.decisionRefs.count ? summary.decisionRefs[i] : -1) }
        }
        if keep.count == summary.decisions.count { return summary }
        var out = summary
        out.decisions = keep
        out.decisionRefs = refs
        return out
    }

    static let fristEnde = Re(",?\\s+(?:spätestens\\s+)?bis\\s+((?:(?!bis\\b)[^\\s,;:]+\\s*){1,5}?)[.!]?$", ignoreCase: true)
    static let fristWort = Re(
        "(?:\\b(?:montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag|januar|februar|märz|april|mai|juni|juli|"
            + "august|september|oktober|november|dezember|woche|wochenende|monats?|monatsende|jahresende|quartals?|"
            + "sitzung|besprechung|termin|treffen|morgen|übermorgen|heute|früh|mittag|abend|vormittag|nachmittag|uhr)|"
            + "\\b\\d{1,2}\\.(?:\\d{1,2}\\.(?:\\d{2,4})?)?|\\bkw\\s*\\d{1,2})$", ignoreCase: true)
    static let fristVon = Re("\\b(?:von|vom|zwischen)\\s+\\S+$", ignoreCase: true)
    static let fristPunkt = Re("(?:(?<=[^\\W\\d_])\\.|!)$")

    /// „Möbelangebote einholen bis Freitag“ mit Frist Fr., 11.12.: die Frist steht schon daneben, der Titel endet
    /// vor „bis …“. Nur bei erkannter Frist und einer Zeitangabe nach „bis“ („Seite 1 bis 3“ bleibt). Wie Python.
    public static func ohneFristImTitel(_ t: TaskItem) -> TaskItem {
        let d = t.due.trimmingCharacters(in: .whitespaces).lowercased()
        if d.isEmpty || d == "offen" { return t }
        guard let m = fristEnde.search(t.text), let g = m.group(1) else { return t }
        if !fristWort.matches(fristPunkt.sub(g.trimmingCharacters(in: .whitespaces), "")) { return t }
        var rest = String(String.UnicodeScalarView(t.text.unicodeScalars.prefix(m.start())))
        while let c = rest.last, c == " " || c == "," { rest.removeLast() }
        if rest.split(whereSeparator: { $0.isWhitespace }).count < 2 || fristVon.matches(rest) { return t }
        var out = t
        out.text = rest
        return out
    }

    public static func dedupe(_ tasks: [TaskItem]) -> [TaskItem] {
        func key(_ t: TaskItem) -> Set<String> {
            Set(nonWordKey.sub(t.text.lowercased(), "").psplitSpace().filter { $0.plen > 3 })
        }
        var out: [TaskItem] = []
        for t in tasks.map(ohneFristImTitel) {
            let k = key(t)
            var dup = -1
            for (i, o) in out.enumerated() {
                if andere(t, o) { continue }
                let ok = key(o)
                let j = Double(k.intersection(ok).count) / Double(max(1, k.union(ok).count))
                // gleiche Person und gleiche Frist: schon die Hälfte gleicher Wörter ist dieselbe Aufgabe
                let same = t.owner.lowercased() == o.owner.lowercased() && t.due == o.due && t.due != "offen" &&
                    !generic.matches(t.owner.pstrip)
                // … oder drei gleiche Kernwörter außer dem Namen (wie generator.py)
                let kern = k.intersection(ok).subtracting(t.owner.lowercased().split(separator: " ").map(String.init))
                if j >= 0.6 || (same && (j >= 0.4 && k.union(ok).count >= 5 || kern.count >= 3)) || gleicherBeleg(t, o, k, ok) { dup = i; break }
            }
            if dup < 0 { out.append(t) } else if out[dup].owner == "offen" && t.owner != "offen" { out[dup] = t }
            else if out[dup].due == "offen" && t.due != "offen" && out[dup].owner.lowercased() == t.owner.lowercased() { out[dup] = t }
        }
        return out
    }

    /// „Bericht für Herrn Alt schreiben“ / „… für Herrn Berg …“: verschiedene Personen, zwei Aufgaben (wie generator.py).
    static func andere(_ t: TaskItem, _ o: TaskItem) -> Bool {
        let rx = try! NSRegularExpression(pattern: "\\b(?:Frau|Herrn?)\\s+([A-ZÄÖÜ][\\p{L}]+)")
        func names(_ s: String) -> Set<String> {
            let ns = s as NSString
            return Set(rx.matches(in: s, range: NSRange(location: 0, length: ns.length)).map { ns.substring(with: $0.range(at: 1)).lowercased() })
        }
        let a = names(t.text), b = names(o.text)
        return !a.isEmpty && !b.isEmpty && a != b
    }

    /// Zwei Aufgaben aus demselben Satz für dieselbe Person mit demselben Kern sind eine.
    static func gleicherBeleg(_ t: TaskItem, _ o: TaskItem, _ k: Set<String>, _ ok: Set<String>) -> Bool {
        let a = t.owner.trimmingCharacters(in: .whitespaces).lowercased()
        if t.ref < 0 || t.ref != o.ref || a != o.owner.trimmingCharacters(in: .whitespaces).lowercased() { return false }
        if ["offen", "alle", "team", "unklar", "unbekannt", ""].contains(a) { return false }
        return k.intersection(ok).subtracting(["frau", "herr", "herrn"]).count >= 2
    }
}

extension ProtocolGenerator {
    /// Deutsches Protokoll aus fremdsprachigem Transkript (wie cross_language_rule am PC); nil bei rein deutschem Gespräch.
    /// Anders als am PC auch bei Englisch: das iPhone schreibt Protokolle immer auf Deutsch.
    public static func crossLanguageRule(_ spoken: [String]) -> String? {
        var langs: [String] = []
        for l in spoken where !l.isEmpty && l != "auto" && !langs.contains(l) { langs.append(l) }
        if langs.isEmpty || langs == ["de"] { return nil }
        let names = langs.map { GuestSummary.languageName($0) }
        if names.count == 1 { return pyFormat(Prompts.CROSS_LANGUAGE_RULE, [names[0]]) }
        return pyFormat(Prompts.CROSS_LANGUAGES_RULE, [names.dropLast().joined(separator: ", ") + " und " + names.last!])
    }
}

// MARK: Aufgaben-Nachbearbeitung (wie ProtocolGenerator.kt und generator.nachbearbeiten am PC)

extension ProtocolGenerator {
    /// "Person 2: …", "Frau Kaiser: …" – Sprecherzeile aus dem Transkript übernommen
    static let speakerPrefix = Re(#"^\s*(?:Person \d+|Sprecher(?:in)? \d+|(?:Frau|Herr)\s+(?:Dr\.\s+)?[A-ZÄÖÜ](?:[^\W\d_]|-){1,30})\s*:\s*"#)
    static let topicSep = Re(#"\s[-–+]\s"#)
    static let topicVerb = Re(#"(?:^|\s)[a-zäöüß][^\W\d_]+(?:en|ern|eln)\b"#)
    static let topicVerbStart = Re(#"^[^\W\d_]+(?:en|ern|eln)\b"#)
    /// Vergangenes ist keine Frist
    static let pastDue = Re(#"\b(?:vorgestern|gestern|letzte[nrs]?\s+(?:woche|monat)|vergangene[nrs]?)\b"#, ignoreCase: true)

    /// Stichpunkt statt Aufgabe ("Insulintherapie - Basalinsulin abends …"): Gliederungszeichen, kein Verb im Infinitiv
    public static func topicLike(_ text: String) -> Bool {
        topicSep.matches(text) && !topicVerb.matches(text) && !topicVerbStart.matches(text.pstrip)
    }

    /// Einzelne Wörter ("Verschiedenes"), Ablauf der Sitzung und Stichpunkte sind keine Aufgaben.
    public static func keepTask(_ text: String) -> Bool {
        text.pstrip.contains(" ") && !TranscriptRules.procedural(text) && !topicLike(text)
    }

    /// Beleg einer Aufgabe prüfen: fehlt er oder passt ein anderer Beitrag deutlich besser, den besseren nehmen; gibt es
    /// eine passende Zusage, deren Beitrag.
    public static func checkRef(_ taskText: String, _ ref: Int, _ segments: [Segment],
                                _ commitments: [TranscriptRules.Commitment] = []) -> Int {
        let ok = segments.indices.contains(ref)
        let own = ok ? words(taskText).intersection(words(segments[ref].text)).count : 0
        let best = locateRef(taskText, segments)
        let bestScore = best >= 0 ? words(taskText).intersection(words(segments[best].text)).count : 0
        var r: Int
        if !ok { r = best }
        else if own > 0 && bestScore < own + 2 { r = ref }     // Nachbarzeile vertauscht: ein anderer Beitrag passt deutlich besser
        else { r = best >= 0 ? best : ref }
        let w = words(taskText)
        func shared(_ c: TranscriptRules.Commitment) -> Int {
            let s = c.sentence.lowercased()
            return w.filter { s.contains($0) }.count
        }
        if !commitments.contains(where: { $0.ref == r && shared($0) >= 1 }) {
            var top: TranscriptRules.Commitment? = nil
            for c in commitments where shared(c) >= 2 && (top == nil || shared(c) > shared(top!)) { top = c }
            if let t = top {
                r = t.ref
            } else if !segments.indices.contains(r) {
                // Ohne Beleg: genau eine Zusage mit einem gemeinsamen Wort
                var one: [Int] = []
                for c in commitments where shared(c) >= 1 && !one.contains(c.ref) { one.append(c.ref) }
                if one.count == 1 { r = one[0] }
            } else if let next = commitments.first(where: { $0.ref == r + 1 && shared($0) >= 1 }) {
                // Beleg ist die Frage davor, der Auftrag folgt direkt danach
                r = next.ref
            }
        }
        return r
    }

    /// Der Satz eines Beitrags, der die meisten Wörter mit der Aufgabe teilt (sonst der ganze Beitrag).
    static func sentenceFor(_ taskText: String, _ segText: String) -> String {
        let sens = TranscriptRules.sentences(segText).filter { !$0.pstrip.isEmpty }
        if sens.count <= 1 { return segText }
        let w = words(taskText)
        var best = sens[0], bestScore = -1
        for s in sens {
            let sc = words(s).intersection(w).count
            if sc > bestScore { best = s; bestScore = sc }
        }
        return words(best).intersection(w).isEmpty ? segText : best
    }

    /// Frist eines deutschen Protokolls aus fremdsprachigem Transkript: Vergangenes und Leeres werden „offen“.
    public static func crossLingualDue(_ due: String) -> String {
        let d = due.pstrip
        return d.isEmpty || pastDue.matches(d) ? "offen" : TranscriptRules.normalizeDue(d)
    }

    /// Frist einer Aufgabe: Angabe des Modells, wenn sie im Beleg (oder direkt davor/danach) vorkommt, sonst eine
    /// eindeutige "bis …"-Angabe aus dem Beleg, sonst "offen". Zahlwörter werden zu Ziffern.
    public static func checkDue(_ t0: TaskItem, _ segments: [Segment], _ meeting: Dates.Day) -> String {
        var t = t0
        if pastDue.matches(t.due) { t.due = "offen"; return checkDue(t, segments, meeting) }
        guard segments.indices.contains(t.ref) else {
            if t.due == "offen" || TranscriptRules.dueSupported(t.due, segments.map { $0.text }.joined(separator: " ")) {
                return TranscriptRules.normalizeDue(t.due)
            }
            return "offen"
        }
        let seg = segments[t.ref]
        let ctx = (t.ref - 1...t.ref + 1).filter { segments.indices.contains($0) }.map { segments[$0].text }.joined(separator: " ")
        if t.due != "offen" && TranscriptRules.dueSupported(t.due, ctx) {
            return TranscriptRules.normalizeDue(TranscriptRules.expandMonth(t.due, ctx))
        }
        let sentence = sentenceFor(t.text, seg.text)
        // Kurze Antwort direkt danach ("Mache ich bis Mittwoch.")
        var answer: Segment? = nil
        if t.ref + 1 < segments.count {
            let a = segments[t.ref + 1]
            if a.speakerId != seg.speakerId && a.text.plen < 60 && TranscriptRules.isConfirmation(a.text) { answer = a }
        }
        // Zeitangaben ohne "bis" nur aus dem Teil, der die Aufgabe enthält ("…, bitte auf X achten")
        let own = sentence.range(of: " bitte ", options: [.backwards, .literal]).map { String(sentence[$0.upperBound...]) } ?? sentence
        if let d = TranscriptRules.deadlineFromRef(sentence, meeting) { return d }
        if let d = TranscriptRules.deadlineFromRef(seg.text, meeting) { return d }
        if let a = answer, let d = TranscriptRules.deadlineFromRef(a.text, meeting) { return d }
        if let d = TranscriptRules.softDeadline(t.text.components(separatedBy: "(")[0]) { return d }
        if let d = TranscriptRules.softDeadline(own) { return d }
        if let a = answer, let d = TranscriptRules.softDeadline(a.text) { return d }
        return TranscriptRules.eventDeadline(sentence) ?? "offen"
    }

    static let coverDate = Dates.Day(2000, 1, 3)!

    /// Deckt die Aufgabe die Zusage ab? Beleg daneben und ein gemeinsames Wort, oder zwei gemeinsame Wörter.
    public static func covers(_ t: TaskItem, _ c: TranscriptRules.Commitment, _ segments: [Segment]) -> Bool {
        let sentence = c.sentence.lowercased()
        // Auftrag mit eigener Frist, die die Aufgabe nicht trägt: nur bei deutlicher Übereinstimmung abgedeckt
        let strict = t.due == "offen" && TranscriptRules.deadlineFromRef(c.sentence, coverDate) != nil
        // Ausdrücklich jemand anderem zugewiesen ("Frau Albers übernimmt …"): eigene Aufgabe
        if t.ref != c.ref, let who = TranscriptRules.assignee(c.sentence),
           !t.owner.lowercased().contains((who.components(separatedBy: " ").last ?? who).lowercased()) { return false }
        let shared = contentWords(t.text).filter { sentence.contains($0) }.count
        return shared >= 2 || (!strict && shared >= 1 && t.ref >= c.ref - 1 && t.ref <= c.ref + 1)
    }

    /// Zusagen und Aufträge im Transkript, die keine Aufgabe abdeckt (kleine Modelle übersehen sie oft).
    public static func pendingCommitments(_ tasks: [TaskItem], _ commitments: [TranscriptRules.Commitment],
                                          _ segments: [Segment]) -> [TranscriptRules.Commitment] {
        var out: [TranscriptRules.Commitment] = []
        for c in commitments {
            if tasks.contains(where: { covers($0, c, segments) }) { continue }
            // Zusage als Antwort auf eine Bitte direkt davor: gehört zu dieser Bitte
            if c.kind == .SELF && commitments.contains(where: { o in
                o.kind == .REQUEST && o.ref == c.ref - 1 && segments[o.ref].speakerId != segments[c.ref].speakerId }) { continue }
            if out.contains(where: { $0.ref == c.ref && $0.sentence == c.sentence }) { continue }
            out.append(c)
        }
        return out
    }

    /// Offene Zusagen regelbasiert als Aufgabe formuliert (mindestens zwei Wörter).
    public static func phrasedTasks(_ pending: [TranscriptRules.Commitment]) -> [TaskItem] {
        pending.map { TaskItem(text: TranscriptRules.phraseTask($0.sentence), owner: "offen", due: "offen", ref: $0.ref) }
            .filter { $0.text.components(separatedBy: " ").count >= 2 }
    }

    /// Beleg prüfen, Frist nur aus dem Gespräch, Datum auflösen, Verantwortliche (wie refine in ProtocolGenerator.kt).
    public static func refineTasks(_ tasks: [TaskItem], _ segments: [Segment], _ commitments: [TranscriptRules.Commitment],
                                   _ meeting: Dates.Day, cross: Bool = false, owner: ((TaskItem) -> String)? = nil) -> [TaskItem] {
        tasks.map { t0 in
            var t = t0
            t.ref = checkRef(t.text, t.ref, segments, commitments)
            // Fremdsprachiges Transkript: die deutsche Frist steht so nicht darin, die Angabe des Modells gilt
            t.due = cross ? crossLingualDue(t.due) : checkDue(t, segments, meeting)
            t.due = Dates.resolve(t.due, meeting)
            if let o = owner { t.owner = o(t) }
            return t
        }
    }

    /// Regelbasierte Nachbearbeitung der Aufgaben des Sprachmodells (wie ProtocolGenerator.generate): inhaltsleere
    /// Aufgaben verwerfen, Beleg und Frist prüfen, nur Erledigtes aussortieren, übersehene Zusagen als Aufgabe ergänzen.
    /// Rückgabe: (Aufgaben, ob übersehene Zusagen gefunden wurden – dann entfällt das gezielte Nachfassen).
    public static func nachbearbeiten(_ parsed: [TaskItem], _ segments: [Segment], _ meeting: Dates.Day, cross: Bool = false,
                                      owner: ((TaskItem) -> String)? = nil,
                                      copied: (TaskItem) -> Bool = { _ in false },
                                      nameOf: ((Int) -> String)? = nil) -> (tasks: [TaskItem], pending: Bool) {
        let commitments = TranscriptRules.commitments(segments)
        var tasks = refineTasks(parsed.filter { keepTask($0.text) }, segments, commitments, meeting, cross: cross, owner: owner)
        // Beleg berichtet nur Erledigtes ("habe ich organisiert") und enthält keine Zusage: keine Aufgabe
        tasks = tasks.filter { t in
            !(segments.indices.contains(t.ref) && !commitments.contains(where: { $0.ref == t.ref })
              && TranscriptRules.reportedDone(t.text, segments[t.ref].text))
        }
        tasks = tasks.filter { !copied($0) }
        let pending = pendingCommitments(tasks, commitments, segments)
        if !pending.isEmpty {
            var extra = refineTasks(phrasedTasks(pending), segments, commitments, meeting, cross: cross, owner: owner)
            // Erst nach der Zuständigen: "mir" in einer Bitte = wer bat (wie generator.py)
            if let n = nameOf {
                for i in extra.indices where segments.indices.contains(extra[i].ref) {
                    extra[i].text = TranscriptRules.ichBezug(extra[i].text, n(segments[extra[i].ref].speakerId))
                }
            }
            tasks += extra
        }
        return (tasks, !pending.isEmpty)
    }
}
