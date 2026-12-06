import Foundation

/// Protokoll als Text zum Teilen: Markdown (Nachrichten, Notizen-Apps, Fachsysteme) und HTML (Grundlage für PDF).
/// Gleiche Gliederung wie die Ausgabe der Android-App: Kopf, Überblick, Themen, Beschlüsse, offene Punkte, Aufgaben.
public enum ProtocolText {
    public struct Options: Sendable {
        public var transcript: Bool
        public var signatures: Bool
        public var folderName: String
        public init(transcript: Bool = false, signatures: Bool = true, folderName: String = "") {
            self.transcript = transcript; self.signatures = signatures; self.folderName = folderName
        }
    }

    enum Block: Equatable {
        case title(String)
        case meta(String, String)
        case heading(String)
        case paragraph(String)
        case bullets([String])
        case numbered([String])
        case tasks([(text: String, owner: String, due: String, done: Bool)])
        case speech(String, String, String)          // Zeit, Name, Text
        case signatures([String])

        static func == (a: Block, b: Block) -> Bool { String(describing: a) == String(describing: b) }
    }

    public static func speakerName(_ m: Meeting, _ id: Int) -> String {
        if let s = m.speakers.first(where: { $0.id == id }), !s.name.isEmpty { return s.name }
        return "Person \(id + 1)"
    }

    public static func clock(_ sec: Double) -> String {
        let s = max(0, Int(sec.rounded(.down)))
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }

    public static func dateText(_ ms: Int64) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "de_DE")
        f.timeZone = TimeZone.current
        f.dateFormat = "dd.MM.yyyy, HH:mm 'Uhr'"
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }

    static func blocks(_ m: Meeting, _ o: Options) -> [Block] {
        let tpl = Templates.of(m.template)
        var out: [Block] = []
        out.append(.title(m.title.isEmpty ? (m.isNote ? "Sprachnotiz" : tpl.documentTitle) : m.title))
        out.append(.meta(m.isNote ? "Art" : "Dokument", m.isNote ? "Sprachnotiz / Aktenvermerk" : tpl.documentTitle))
        out.append(.meta("Datum", dateText(m.createdAt)))
        if m.durationSec > 0 { out.append(.meta("Dauer", clock(m.durationSec))) }
        if !o.folderName.isEmpty { out.append(.meta("Ordner", o.folderName)) }
        if !m.location.isEmpty { out.append(.meta("Ort", m.location)) }
        if !m.chair.isEmpty { out.append(.meta("Leitung", m.chair)) }
        if !m.minuteTaker.isEmpty { out.append(.meta("Protokoll", m.minuteTaker)) }
        var people = m.participants
        if people.isEmpty {
            let used = Set(m.segments.map { $0.speakerId })
            people = m.speakers.filter { used.contains($0.id) && !$0.name.isEmpty && !$0.name.hasPrefix("Person ") }.map { $0.name }
        }
        if !people.isEmpty && !m.isNote { out.append(.meta("Anwesend", people.joined(separator: ", "))) }
        if !m.agenda.isEmpty { out.append(.heading("Tagesordnung")); out.append(.numbered(m.agenda)) }

        let s = m.summary
        if !s.overview.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            out.append(.heading(m.isNote ? "Inhalt" : "Überblick"))
            out.append(.paragraph(s.overview))
        }
        if !s.topics.isEmpty {
            out.append(.heading(m.isNote ? "Einzelheiten" : "Besprochene Themen"))
            for (i, t) in s.topics.enumerated() {
                out.append(.heading("\(i + 1). \(t.title)"))
                if !t.points.isEmpty { out.append(.bullets(t.points)) }
            }
        }
        if !s.decisions.isEmpty { out.append(.heading("Beschlüsse")); out.append(.bullets(s.decisions)) }
        if !s.openPoints.isEmpty { out.append(.heading("Offene Punkte")); out.append(.bullets(s.openPoints)) }
        if !m.tasks.isEmpty {
            out.append(.heading("Aufgaben"))
            out.append(.tasks(m.tasks.map { ($0.text, $0.owner, $0.due, $0.done) }))
        }
        let done = m.followUps.filter { $0.done }
        if !done.isEmpty {
            out.append(.heading("Erledigt aus früheren Besprechungen"))
            out.append(.bullets(done.map { $0.owner.isEmpty || $0.owner == "offen" ? $0.text : "\($0.text) (\($0.owner))" }))
        }
        if m.mode == "ERGEBNIS" { out += guestBlocks(m) }
        if m.mode == "WORT" || o.transcript, !m.segments.isEmpty {
            out.append(.heading(m.mode == "WORT" ? "Wortprotokoll" : "Transkript"))
            for seg in m.segments { out.append(.speech(clock(seg.start), speakerName(m, seg.speakerId), seg.text)) }
        }
        if let c = m.consent { out.append(.paragraph(c.note())) }
        if o.signatures && !tpl.signatures.isEmpty && !m.isNote { out.append(.signatures(tpl.signatures)) }
        return out
    }

    static let mdNum = Re(#"^(\d{1,3})[.)]\s+(.*)$"#)

    /// Kurzfassungen für Gäste als eigene Abschnitte („Özet · Türkçe“, darunter der Text), wie pkpc/export.py guest_blocks
    static func guestBlocks(_ m: Meeting) -> [Block] {
        var out: [Block] = []
        let vs = m.versions.filter { $0.kind == GuestSummary.KIND && !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        for v in vs.sorted(by: { $0.lang < $1.lang }) {
            out.append(.heading(GuestSummary.heading(v.lang)))
            var bullets: [String] = [], nums: [String] = []
            func flush() {
                if !bullets.isEmpty { out.append(.bullets(bullets)); bullets = [] }
                if !nums.isEmpty { out.append(.numbered(nums)); nums = [] }
            }
            for raw in v.text.trimmingCharacters(in: .whitespacesAndNewlines).components(separatedBy: "\n") {
                let line = raw.trimmingCharacters(in: .whitespaces)
                if line.isEmpty || (line.hasPrefix("# ") && !line.hasPrefix("## ")) { continue }
                if line.hasPrefix("#") {
                    flush(); out.append(.heading(String(line.drop(while: { $0 == "#" })).trimmingCharacters(in: .whitespaces)))
                } else if ["- ", "* ", "• "].contains(String(line.prefix(2))) {
                    if !nums.isEmpty { flush() }
                    bullets.append(String(line.dropFirst(2)).trimmingCharacters(in: .whitespaces))
                } else if let g = mdNum.search(line) {
                    if !bullets.isEmpty { flush() }
                    nums.append((g.group(2) ?? "").trimmingCharacters(in: .whitespaces))
                } else {
                    flush(); out.append(.paragraph(line))
                }
            }
            flush()
        }
        return out
    }

    public static func markdown(_ m: Meeting, _ o: Options = Options()) -> String {
        var lines: [String] = []
        var metaOpen = false
        for b in blocks(m, o) {
            if case .meta = b {} else if metaOpen { lines.append(""); metaOpen = false }
            switch b {
            case .title(let t): lines.append("# \(t)"); lines.append("")
            case .meta(let k, let v): lines.append("**\(k):** \(v)  "); metaOpen = true
            case .heading(let h):
                lines.append((h.first?.isNumber ?? false ? "### " : "## ") + h); lines.append("")
            case .paragraph(let p): lines.append(p); lines.append("")
            case .bullets(let items): lines += items.map { "- \($0)" }; lines.append("")
            case .numbered(let items): lines += items.enumerated().map { "\($0.offset + 1). \($0.element)" }; lines.append("")
            case .tasks(let ts):
                lines.append("| | Aufgabe | Wer | Bis wann |")
                lines.append("|---|---|---|---|")
                for t in ts { lines.append("| \(t.done ? "✓" : "☐") | \(cell(t.text)) | \(cell(t.owner)) | \(cell(t.due)) |") }
                lines.append("")
            case .speech(let at, let who, let text): lines.append("**\(who)** (\(at)): \(text)"); lines.append("")
            case .signatures(let roles):
                lines.append("---"); lines.append("")
                for r in roles { lines.append("\(r): ______________________________"); lines.append("") }
            }
        }
        while lines.last == "" { lines.removeLast() }
        return lines.joined(separator: "\n") + "\n"
    }

    static func cell(_ s: String) -> String { s.replacingOccurrences(of: "|", with: "/").replacingOccurrences(of: "\n", with: " ") }

    public static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;").replacingOccurrences(of: "\"", with: "&quot;")
    }

    /// Druckfertiges HTML (A4, ruhige Schrift); die App macht daraus ein PDF
    public static func html(_ m: Meeting, _ o: Options = Options()) -> String {
        var h = """
        <!doctype html><html lang="de"><head><meta charset="utf-8"><style>
        body{font-family:-apple-system,Helvetica,Arial,sans-serif;font-size:11pt;line-height:1.45;color:#1d1d1f;margin:0}
        h1{font-size:18pt;margin:0 0 8pt}h2{font-size:13pt;margin:16pt 0 6pt;border-bottom:1px solid #d2d2d7;padding-bottom:3pt}
        h3{font-size:11.5pt;margin:10pt 0 4pt}table.meta td{padding:1pt 10pt 1pt 0;vertical-align:top}table.meta td:first-child{color:#6e6e73}
        table.tasks{border-collapse:collapse;width:100%}table.tasks th,table.tasks td{border:1px solid #d2d2d7;padding:4pt 6pt;text-align:left;vertical-align:top}
        table.tasks th{background:#f5f5f7}ul,ol{margin:0 0 6pt 16pt;padding:0}p.sp{margin:0 0 5pt}.t{color:#6e6e73;font-size:9pt}
        .sig{display:inline-block;width:45%;margin:28pt 4% 0 0;border-top:1px solid #1d1d1f;padding-top:3pt;font-size:9pt;color:#6e6e73}
        </style></head><body>
        """
        var meta: [(String, String)] = []
        func flushMeta() {
            guard !meta.isEmpty else { return }
            h += "<table class=\"meta\">" + meta.map { "<tr><td>\(escape($0.0))</td><td>\(escape($0.1))</td></tr>" }.joined() + "</table>"
            meta = []
        }
        for b in blocks(m, o) {
            if case .meta(let k, let v) = b { meta.append((k, v)); continue }
            flushMeta()
            switch b {
            case .title(let t): h += "<h1>\(escape(t))</h1>"
            case .meta: break
            case .heading(let x): h += (x.first?.isNumber ?? false) ? "<h3>\(escape(x))</h3>" : "<h2>\(escape(x))</h2>"
            case .paragraph(let p): h += "<p>\(escape(p).replacingOccurrences(of: "\n", with: "<br>"))</p>"
            case .bullets(let items): h += "<ul>" + items.map { "<li>\(escape($0))</li>" }.joined() + "</ul>"
            case .numbered(let items): h += "<ol>" + items.map { "<li>\(escape($0))</li>" }.joined() + "</ol>"
            case .tasks(let ts):
                h += "<table class=\"tasks\"><tr><th></th><th>Aufgabe</th><th>Wer</th><th>Bis wann</th></tr>"
                h += ts.map { "<tr><td>\($0.done ? "✓" : "☐")</td><td>\(escape($0.text))</td><td>\(escape($0.owner))</td><td>\(escape($0.due))</td></tr>" }.joined()
                h += "</table>"
            case .speech(let at, let who, let text):
                h += "<p class=\"sp\"><b>\(escape(who))</b> <span class=\"t\">\(escape(at))</span><br>\(escape(text))</p>"
            case .signatures(let roles): h += roles.map { "<span class=\"sig\">\(escape($0))</span>" }.joined()
            }
        }
        flushMeta()
        return h + "</body></html>"
    }

    /// Kurzfassung für das Team (Protokoll-Eintrag im Teambereich, Format wie Android/PC/Web)
    public static func teamRecord(_ m: Meeting, taskIds: [String], sharedBy: String) -> [String: JValue] {
        let s = m.summary
        var people = m.participants
        if people.isEmpty { people = m.speakers.filter { !$0.name.isEmpty && !$0.name.hasPrefix("Person ") }.map { $0.name } }
        return [
            "kind": .string("protocol"), "title": .string(m.title), "date": .num(m.createdAt),
            "template": .string(Templates.of(m.template).label),
            "participants": .array(people.map { .string($0) }),
            "overview": .string(s.overview),
            "topics": .array(s.topics.map { .object(["title": .string($0.title), "points": .array($0.points.map { .string($0) })]) }),
            "decisions": .array(s.decisions.map { .string($0) }),
            "openPoints": .array(s.openPoints.map { .string($0) }),
            "taskIds": .array(taskIds.map { .string($0) }),
            "sharedBy": .string(sharedBy),
        ]
    }
}
