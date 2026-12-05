import Foundation

/// Kontext fürs Protokoll: Notizen, Fotos (erkannter Text) und markierte Stellen (Port von pkpc/context.py).
public enum MeetingContext {
    static let maxChars = 1800
    static let maxItem = 500
    static let headDE = "Notizen und Fotos der Protokollführung (ergänzende Hinweise, nicht Teil des Gesprächs; nur übernehmen, was zum Gespräch passt):"
    static let moreDE = "- … (weitere Notizen gekürzt)"
    static let markedDE = "Markierte Stelle"
    static let markedTopicDE = "Markierte Stellen"

    public static func segmentAt(_ segments: [Segment], _ sec: Double) -> Int {
        if segments.isEmpty { return -1 }
        for (i, s) in segments.enumerated() where s.start <= sec && sec <= s.end { return i }
        let before = segments.indices.filter { segments[$0].start <= sec }
        if let b = before.max(by: { segments[$0].start < segments[$1].start }) { return b }
        return 0
    }

    static let reNL = Re(#"\s*\n\s*"#)
    static let reWS = Re(#"\s+"#)

    public static func clip(_ text: String, _ limit: Int) -> String {
        let one = reWS.sub(reNL.sub(text, " / "), " ").pstrip
        if one.plen <= limit { return one }
        let cut = one.pslice(0, limit)
        let sp = cut.prfind(" ")
        return (sp > limit / 2 ? cut.pslice(0, sp) : cut).prstrip(" ,;/") + " …"
    }

    static func line(_ n: MeetingNote, _ segments: [Segment]) -> String? {
        let text = n.text.pstrip, ocr = n.ocr.pstrip
        if text.isEmpty && ocr.isEmpty { return nil }
        let idx = segmentAt(segments, n.atSec)
        let where_ = idx >= 0 ? "Zu Zeile [\(idx)]: " : ""
        let body: String
        if n.isPhoto {
            let cap = text.isEmpty ? "Foto" : "Foto „\(clip(text, 120))“"
            body = cap + (ocr.isEmpty ? "" : ", darauf erkannter Text: " + clip(ocr, maxItem))
        } else {
            body = "Notiz: " + clip(text, maxItem)
        }
        return "- \(where_)\(body)"
    }

    public static func promptBlock(_ notes: [MeetingNote], _ segments: [Segment]) -> String {
        let lines = notes.enumerated().sorted { ($0.element.atSec, $0.offset) < ($1.element.atSec, $1.offset) }
            .compactMap { line($0.element, segments) }
        let useful = lines.filter { !($0.hasSuffix(": Foto") || $0 == "- Foto") }
        if useful.isEmpty { return "" }
        var out = headDE
        for (i, x) in useful.enumerated() {
            if out.plen + 1 + x.plen > maxChars {
                if i > 0 { out += "\n" + moreDE }
                break
            }
            out += "\n" + x
        }
        return out
    }

    static func cited(_ s: Summary, _ tasks: [TaskItem]) -> Set<Int> {
        let refs = s.topics.flatMap { $0.refs } + s.decisionRefs + s.openPointRefs + tasks.map { $0.ref }
        return Set(refs.filter { $0 >= 0 })
    }

    public static func nearestTopic(_ s: Summary, _ ref: Int) -> Int {
        if s.topics.isEmpty { return -1 }
        var best = -1
        var dist: Int?
        for (i, t) in s.topics.enumerated() {
            for r in t.refs where r >= 0 && (dist == nil || abs(r - ref) < dist!) {
                best = i; dist = abs(r - ref)
            }
        }
        return best >= 0 ? best : s.topics.count - 1
    }

    public static func ensureHighlights(_ s: Summary, _ segments: [Segment], _ marked: Set<Int>, _ tasks: [TaskItem]) -> Summary {
        if marked.isEmpty || segments.isEmpty { return s }
        var out = s
        for r in marked.sorted() {
            if !(0..<segments.count).contains(r) { continue }
            if cited(out, tasks).contains(where: { abs($0 - r) <= 1 }) { continue }
            let text = clip(segments[r].text, 240).prstrip(". …")
            if text.psplitSpace().count < 3 { continue }
            let point = "\(markedDE): „\(text)“"
            let t = nearestTopic(out, r)
            if t < 0 {
                out.topics.append(Topic(title: markedTopicDE, points: [point], refs: [r]))
            } else {
                var topic = out.topics[t]
                var padded = (0..<topic.points.count).map { $0 < topic.refs.count ? topic.refs[$0] : -1 }
                let at = padded.firstIndex(where: { $0 > r }) ?? topic.points.count
                topic.points.insert(point, at: at)
                padded.insert(r, at: at)
                topic.refs = padded
                out.topics[t] = topic
            }
        }
        return out
    }
}
