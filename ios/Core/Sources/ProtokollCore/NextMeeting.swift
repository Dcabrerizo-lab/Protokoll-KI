import Foundation

/// Nächster Termin aus dem Gespräch („Die nächste Teamsitzung ist am vierzehnten Dezember.“) ins Protokoll, wenn das
/// Sprachmodell ihn nicht übernommen hat (wie termin.py und NextMeeting.kt). Nur eindeutige Nennungen mit Datum.
public enum NextMeeting {
    static let monate = ["Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober",
                         "November", "Dezember"]
    static let ordinale = ["erst", "zweit", "dritt", "viert", "fünft", "sechst", "siebt", "acht", "neunt", "zehnt", "elft",
                           "zwölft", "dreizehnt", "vierzehnt", "fünfzehnt", "sechzehnt", "siebzehnt", "achtzehnt", "neunzehnt",
                           "zwanzigst", "einundzwanzigst", "zweiundzwanzigst", "dreiundzwanzigst", "vierundzwanzigst",
                           "fünfundzwanzigst", "sechsundzwanzigst", "siebenundzwanzigst", "achtundzwanzigst",
                           "neunundzwanzigst", "dreißigst", "einunddreißigst"]
    static let art = "(?:[Ss]itzung|[Rr]unde|[Bb]esprechung|[Tt]reffen|[Kk]onferenz|[Tt]ermin)"
    static let naechste: Re = {
        let m = monate.joined(separator: "|")
        let o = ordinale.sorted { $0.count > $1.count }.joined(separator: "|")
        return Re("(?<![\\p{L}\\d_])[Nn]ächste[nrs]?\\s+((?:\\p{L}+[\\s-])?\\p{L}*\(art))(?![\\p{L}\\d_])[^.?!]{0,30}?"
                  + "(?<![\\p{L}\\d_])(?:am|zum|für den|auf den)\\s+(?:(?:Montag|Dienstag|Mittwoch|Donnerstag|Freitag|Samstag|Sonntag),?\\s+"
                  + "(?:den\\s+)?)?(?:(\\d{1,2})\\.\\s*(\(m))|(\(o))(?:en|e)\\s+(\(m)))(?![\\p{L}\\d_])")
    }()
    static let artWort = Re("\\p{L}*\(art)$")
    /// „Dann sprechen wir Frau Möller wieder … am einundzwanzigsten Dezember“, „Wir sehen uns am 3. Mai wieder“
    static let wieder: Re = {
        let m = monate.joined(separator: "|")
        let o = ordinale.sorted { $0.count > $1.count }.joined(separator: "|")
        return Re("(?<![\\p{L}\\d_])(?:(?:sprechen|sehen|treffen|besprechen|hören)\\s+wir\\s+(?:[^.?!]{0,40}?\\s)?(?:uns\\s+)?wieder"
                  + "|[Ww]ir\\s+(?:sehen|treffen)\\s+uns(?:\\s+wieder)?)(?![\\p{L}\\d_])[^.?!]{0,30}?"
                  + "(?<![\\p{L}\\d_])(?:am|zum)\\s+(?:(?:Montag|Dienstag|Mittwoch|Donnerstag|Freitag|Samstag|Sonntag),?\\s+"
                  + "(?:den\\s+)?)?(?:(\\d{1,2})\\.\\s*(\(m))|(\(o))(?:en|e)\\s+(\(m)))(?![\\p{L}\\d_])")
    }()

    static let wochentage: Set<String> = ["montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag", "sonntag"]
    static let anlass = Re("(?<![\\p{L}\\d_])(?:zur|zum|zu\\s+unserer|zu\\s+unserem)\\s+(\\p{L}+)", ignoreCase: true)
    static let treffenWort = Re("(?:sitzung|runde|besprechung|treffen|konferenz|termin|gespräch|übergabe|versammlung|visite|jour|team|austausch|abstimmung|kreis|ausschuss|gremium|plenum)$")
    static let satzende = Re("(?<!\\d)[.?!](?=\\s|$)")
    static let wiederWort = Re("(?<![\\p{L}\\d_])wieder(?![\\p{L}\\d_])", ignoreCase: true)

    /// „Wir treffen uns am 24. Dezember zur Weihnachtsfeier“: anderer Anlass (P2026-12-42, wie termin.anderer_anlass).
    /// pos in UTF-16 (wie NSRange).
    static func andererAnlass(_ text: String, _ pos: Int) -> Bool {
        let ns = text as NSString
        let ends = satzende.finditer(text).map { $0.r.range.location + $0.r.range.length }
        let a = ends.filter { $0 <= pos }.max() ?? 0
        let e = ends.filter { $0 > pos }.min() ?? ns.length
        let satz = ns.substring(with: NSRange(location: a, length: e - a))
        if wiederWort.matches(satz) { return false }
        for m in anlass.finditer(satz) {
            let w = (m.group(1) ?? "").lowercased()
            if treffenWort.matches(w) || wochentage.contains(w) || w.hasPrefix("nächst") || ordinale.contains(where: { w.hasPrefix($0) }) { continue }
            return true
        }
        return false
    }

    public struct Termin: Equatable { public let label: String; public let day: Int; public let month: Int }

    /// Zuletzt genannte nächste Sitzung/Runde/Besprechung mit Datum, sonst nil.
    public static func find(_ texts: [String]) -> Termin? {
        var found: Termin?
        for t in texts {
            let treffer = naechste.finditer(t).map { ($0, true) } + wieder.finditer(t).map { ($0, false) }
            for (m, isNaechste) in treffer.sorted(by: { $0.0.r.range.location < $1.0.r.range.location }) {
                if !isNaechste && andererAnlass(t, m.r.range.location) { continue }
                let o = isNaechste ? 1 : 0
                let day = m.group(1 + o).flatMap { Int($0) } ?? ((ordinale.firstIndex(of: (m.group(3 + o) ?? "").lowercased()) ?? -2) + 1)
                guard let mon = monate.firstIndex(of: m.group(2 + o) ?? m.group(4 + o) ?? ""), (1...31).contains(day) else { continue }
                var label = "Besprechung"
                if isNaechste {
                    let last = (m.group(1) ?? "").split(whereSeparator: { $0.isWhitespace }).last.map(String.init) ?? ""
                    let teil = last.split(separator: "-").last.map(String.init) ?? last
                    label = artWort.search(teil)?.group(0) ?? "Sitzung"
                }
                found = Termin(label: label.prefix(1).uppercased() + label.dropFirst(), day: day, month: mon + 1)
            }
        }
        return found
    }

    static func mentioned(_ text: String, _ day: Int, _ month: Int) -> Bool {
        let low = text.lowercased()
        return Re("(?<!\\d)0?\(day)\\.\\s*(?:0?\(month)\\.|\(monate[month - 1].lowercased()))").matches(low)
            || low.contains("\(ordinale[day - 1])en \(monate[month - 1].lowercased())")
    }

    /// Summary mit „Nächster Termin: …“ am Ende der Zusammenfassung, wenn das Datum im Protokoll fehlt.
    public static func complete(_ summary: Summary, _ texts: [String]) -> Summary {
        guard let t = find(texts), !summary.isEmpty else { return summary }
        let all = ([summary.overview] + summary.decisions + summary.openPoints
                   + summary.topics.flatMap { [$0.title] + $0.points }).joined(separator: " ")
        if mentioned(all, t.day, t.month) { return summary }
        var s = summary
        let line = "Nächster Termin: \(t.label) am \(t.day). \(monate[t.month - 1])."
        s.overview = (s.overview.trimmingCharacters(in: .whitespaces) + " " + line).trimmingCharacters(in: .whitespaces)
        return s
    }
}
