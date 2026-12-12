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

    public struct Termin: Equatable { public let label: String; public let day: Int; public let month: Int }

    /// Zuletzt genannte nächste Sitzung/Runde/Besprechung mit Datum, sonst nil.
    public static func find(_ texts: [String]) -> Termin? {
        var found: Termin?
        for t in texts {
            let treffer = naechste.finditer(t).map { ($0, true) } + wieder.finditer(t).map { ($0, false) }
            for (m, isNaechste) in treffer.sorted(by: { $0.0.r.range.location < $1.0.r.range.location }) {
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
