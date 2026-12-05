import Foundation

/// Branchen, Unterbereiche und Fachwortschatz (Daten aus pkpc/branchen.py, erzeugt von scripts/ios/gen_core.py).
public struct Branche: Decodable, Sendable, Identifiable {
    public let name: String
    public let label: String
    public let description: String
    public let template: String
    public let terms: [String]
    public var id: String { name }
}

public struct Subarea: Decodable, Sendable, Identifiable {
    public let name: String
    public let label: String
    public let branche: String
    public let terms: [String]
    public var id: String { name }
}

public enum Branchen {
    struct Data: Decodable {
        let branchen: [Branche]
        let subareas: [Subarea]
        let protected: [String]
    }

    static let data: Data = {
        guard let url = Bundle.module.url(forResource: "branchen", withExtension: "json"),
              let raw = try? Foundation.Data(contentsOf: url),
              let d = try? JSONDecoder().decode(Data.self, from: raw) else {
            return Data(branchen: [Branche(name: "ALLGEMEIN", label: "Allgemein", description: "", template: "ALLGEMEIN", terms: [])],
                        subareas: [], protected: [])
        }
        return d
    }()

    public static var all: [Branche] { data.branchen }
    public static let protectedNorms: Set<String> = Set(data.protected)

    public static func brancheOf(_ name: String?) -> Branche {
        data.branchen.first { $0.name == (name ?? "") } ?? data.branchen.first { $0.name == "ALLGEMEIN" } ?? data.branchen[0]
    }

    public static func subareasOf(_ branche: String) -> [Subarea] { data.subareas.filter { $0.branche == branche } }

    /// Fachwortschatz der Branche samt gewählter Unterbereiche (Reihenfolge wie in der App)
    public static func terms(_ branche: String, _ subareas: [String] = []) -> [String] {
        let b = brancheOf(branche)
        var lists = [b.terms]
        let chosen = Set(subareas)
        for u in data.subareas where chosen.contains(u.name) && u.branche == b.name { lists.append(u.terms) }
        var seen = Set<String>(), out: [String] = []
        for t in lists.joined() where !seen.contains(t.lowercased()) {
            seen.insert(t.lowercased()); out.append(t)
        }
        return out
    }

    public static func nextTemplate(_ current: String, old: String, new: String) -> String {
        current == brancheOf(old).template ? brancheOf(new).template : current
    }
}
