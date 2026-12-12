import Foundation

/// Deutsche Fristangaben in feste Daten umrechnen (Port von pkpc/dates.py bzw. engine/DateResolver.kt).
public enum Dates {
    static let wd = ["Mo.", "Di.", "Mi.", "Do.", "Fr.", "Sa.", "So."]
    static let weekdays: [(String, Int)] = [("montag", 0), ("dienstag", 1), ("mittwoch", 2), ("donnerstag", 3), ("freitag", 4),
                                            ("samstag", 5), ("sonnabend", 5), ("sonntag", 6)]
    static let months: [(String, Int)] = [("januar", 1), ("jänner", 1), ("jan", 1), ("februar", 2), ("feb", 2), ("märz", 3), ("maerz", 3),
                                          ("april", 4), ("apr", 4), ("mai", 5), ("juni", 6), ("juli", 7), ("august", 8), ("aug", 8),
                                          ("september", 9), ("sept", 9), ("sep", 9), ("oktober", 10), ("okt", 10), ("november", 11),
                                          ("nov", 11), ("dezember", 12), ("dez", 12)]
    static let numbers: [String: Int] = ["einem": 1, "einer": 1, "ein": 1, "eine": 1, "zwei": 2, "drei": 3, "vier": 4,
                                         "fünf": 5, "sechs": 6, "sieben": 7, "acht": 8, "zehn": 10, "vierzehn": 14]
    static let monthAlt = months.map { $0.0 }.joined(separator: "|")
    static func month(_ s: String) -> Int { months.first(where: { $0.0 == s })!.1 }

    /// Kalendertag ohne Zeitzone (proleptisch gregorianisch, wie Pythons date)
    public struct Day: Equatable, Comparable, Hashable, Sendable {
        public let y: Int, m: Int, d: Int
        public init?(_ y: Int, _ m: Int, _ d: Int) {
            guard m >= 1, m <= 12, d >= 1, d <= Day.daysIn(y, m), y >= 1, y <= 9999 else { return nil }
            self.y = y; self.m = m; self.d = d
        }
        init(unchecked y: Int, _ m: Int, _ d: Int) { self.y = y; self.m = m; self.d = d }
        static func isLeap(_ y: Int) -> Bool { (y % 4 == 0 && y % 100 != 0) || y % 400 == 0 }
        static func daysIn(_ y: Int, _ m: Int) -> Int {
            [31, isLeap(y) ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][m - 1]
        }
        /// Tage seit 0001-01-01 (wie date.toordinal() - 1)
        var ordinal: Int {
            let y1 = y - 1
            var n = y1 * 365 + y1 / 4 - y1 / 100 + y1 / 400
            for mm in 1..<m { n += Day.daysIn(y, mm) }
            return n + d - 1
        }
        static func from(ordinal o: Int) -> Day {
            var y = 1 + o / 366
            while Day(unchecked: y + 1, 1, 1).ordinal <= o { y += 1 }
            var rest = o - Day(unchecked: y, 1, 1).ordinal
            var m = 1
            while rest >= daysIn(y, m) { rest -= daysIn(y, m); m += 1 }
            return Day(unchecked: y, m, rest + 1)
        }
        /// Montag = 0 wie Python
        public var weekday: Int { (ordinal) % 7 }
        public func adding(days n: Int) -> Day { .from(ordinal: ordinal + n) }
        public static func < (a: Day, b: Day) -> Bool { a.ordinal < b.ordinal }

        public static func fromMillis(_ ms: Int64) -> Day {
            let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000)
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = TimeZone.current
            let c = cal.dateComponents([.year, .month, .day], from: date)
            return Day(unchecked: c.year!, c.month!, c.day!)
        }
    }

    public static func fmt(_ d: Day) -> String {
        String(format: "%@, %02d.%02d.%d", wd[d.weekday], d.d, d.m, d.y)
    }

    public static func resolve(_ raw: String, _ meeting: Day) -> String {
        guard let d = parse(raw, meeting) else {
            let s = raw.pstrip
            return s.isEmpty ? "offen" : s
        }
        return fmt(d)
    }

    static func num(_ s: String) -> Int? {
        if !s.isEmpty, s.unicodeScalars.allSatisfy({ $0.isDigitP }) { return Int(s) }
        return numbers[s]
    }

    static func yearFor(_ month: Int, _ day: Int, _ meeting: Day) -> Int {
        if let c = Day(meeting.y, month, day), c < meeting.adding(days: -14) { return meeting.y + 1 }
        return meeting.y
    }

    static func lastDay(_ d: Day) -> Day { Day(unchecked: d.y, d.m, Day.daysIn(d.y, d.m)) }

    static func addMonths(_ d: Day, _ n: Int) -> Day {
        let m0 = d.m - 1 + n
        let y = d.y + Int((Double(m0) / 12).rounded(.down))
        let m = ((m0 % 12) + 12) % 12 + 1
        return Day(unchecked: y, m, min(d.d, Day.daysIn(y, m)))
    }

    static func next(_ d: Day, _ wd: Int) -> Day {
        let delta = ((wd - d.weekday) % 7 + 7) % 7
        return d.adding(days: delta == 0 ? 7 : delta)
    }

    static func nextOrSame(_ d: Day, _ wd: Int) -> Day { d.adding(days: ((wd - d.weekday) % 7 + 7) % 7) }

    static let reWS = Re(#"\s+"#)
    static let rePunct = Re("[,;]")
    static let reNumeric = Re(#"(\d{1,2})\.(\d{1,2})\.(\d{2,4})?"#)
    static let reDayMonth = Re("(\\d{1,2})\\.? ?(\(monthAlt))\\b(?: (\\d{4}))?")
    static let rePart = Re("(ende|anfang|mitte|spätestens ende) (?:des )?(\(monthAlt))\\b")
    static let reMorgen = Re(#"\bmorgen\b"#)
    static let reMonthEnd = Re("ende (des|dieses) monats|monatsende|ende des laufenden monats")
    static let reNextMonthEnd = Re("ende (des )?nächsten monats")
    static let reWeekEnd = Re("ende (der|dieser) woche|wochenende")
    static let reNextWeekEnd = Re("ende (der )?nächste[nr]? woche")
    static let reYearEnd = Re("ende des jahres|jahresende")
    static let reIn = Re(#"in (\w+) (tag|tagen|woche|wochen|monat|monaten)\b"#)
    static let reNextWeekPhrase = Re("nächste woche|übernächste")
    static let reNextWeek = Re("^(bis )?(zur |in der )?nächste[nr]? woche$")
    static let reWeekday: [(Re, Int)] = weekdays.map { (Re("\\b\($0.0)\\b"), $0.1) }

    /// Zahl aus Ziffern beliebiger Schrift („15“, „١٥“): \\d des Musters trifft auch solche, Int() läse sie nicht
    /// (früher Absturz bei jedem App-Start, weil die Besprechung in der Warteschlange blieb).
    static func digits(_ s: String?) -> Int? {
        guard let s, !s.isEmpty, s.count <= 9 else { return nil }
        var v = 0
        for c in s {
            guard let n = c.wholeNumberValue, (0...9).contains(n) else { return nil }
            v = v * 10 + n
        }
        return v
    }

    public static func parse(_ raw: String, _ d: Day) -> Day? {
        let t = reWS.sub(rePunct.sub(raw.lowercased(), " "), " ").pstrip
        if t.isEmpty || t == "offen" { return nil }
        if let m = reNumeric.search(t), let day = digits(m.group(1)), let mon = digits(m.group(2)) {
            if (1...12).contains(mon), (1...31).contains(day) {
                var y: Int
                if let g3 = m.group(3) {
                    y = digits(g3) ?? yearFor(mon, day, d)
                    if y < 100 { y += 2000 }
                } else {
                    y = yearFor(mon, day, d)
                }
                return Day(y, mon, day)
            }
        }
        if let m = reDayMonth.search(t), let day = digits(m.group(1)) {
            let mon = month(m.group(2)!)
            let y = m.group(3).flatMap { digits($0) } ?? yearFor(mon, day, d)
            return Day(y, mon, day)
        }
        if let m = rePart.search(t) {
            let mon = month(m.group(2)!)
            let first = Day(unchecked: yearFor(mon, 28, d), mon, 1)
            let kind = m.group(1)!
            if kind.contains("ende") { return lastDay(first) }
            if kind == "mitte" { return Day(unchecked: first.y, first.m, 15) }
            return first
        }
        if t.contains("heute") { return d }
        if t.contains("übermorgen") { return d.adding(days: 2) }
        if reMorgen.matches(t) { return d.adding(days: 1) }
        if reMonthEnd.matches(t) { return lastDay(d) }
        if reNextMonthEnd.matches(t) { return lastDay(addMonths(d, 1)) }
        if reWeekEnd.matches(t) { return nextOrSame(d, 4) }
        if reNextWeekEnd.matches(t) { return nextOrSame(d, 4).adding(days: 7) }
        if reYearEnd.matches(t) { return Day(unchecked: d.y, 12, 31) }
        if let m = reIn.search(t), let n = num(m.group(1)!) {
            let unit = m.group(2)!
            if unit.hasPrefix("tag") { return d.adding(days: n) }
            if unit.hasPrefix("woche") { return d.adding(days: 7 * n) }
            return addMonths(d, n)
        }
        for (rx, wd) in reWeekday where rx.matches(t) {
            var dt = next(d, wd)
            if reNextWeekPhrase.matches(t) && dt < next(d, 0) { dt = dt.adding(days: 7) }
            return dt
        }
        if reNextWeek.matches(t) { return next(d, 0) }
        return nil
    }
}
