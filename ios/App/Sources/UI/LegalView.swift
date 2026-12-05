import SwiftUI

/// Rechtstexte (Datenschutz, Lizenzen, Impressum) – dieselben Dateien wie in der Android-App und am PC
/// (app/src/main/assets/legal, als Ordner „legal“ im App-Bundle). Zeilen mit „[BITTE AUSFÜLLEN …]“ werden
/// nicht angezeigt. Die Lizenzhinweise sind für MIT/Apache/CC BY Pflicht bei der Weitergabe.
enum LegalDoc: String, CaseIterable, Identifiable {
    case datenschutz, lizenzen, impressum
    var id: String { rawValue }

    var title: String {
        switch self {
        case .datenschutz: return "Datenschutzerklärung"
        case .lizenzen: return "Open-Source-Lizenzen"
        case .impressum: return "Impressum"
        }
    }

    var text: String {
        guard let url = Bundle.main.url(forResource: rawValue, withExtension: "md", subdirectory: "legal"),
              let raw = try? String(contentsOf: url, encoding: .utf8) else { return "" }
        return raw.components(separatedBy: "\n").filter { !$0.contains("[BITTE AUSFÜLLEN") }.joined(separator: "\n")
    }
}

struct LegalView: View {
    let doc: LegalDoc

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 6) {
                ForEach(Array(doc.text.components(separatedBy: "\n").enumerated()), id: \.offset) { i, line in
                    if line.hasPrefix("# ") {
                        if i > 0 { Text(line.dropFirst(2)).font(.title2.bold()) }
                    } else if line.hasPrefix("## ") {
                        Text(line.dropFirst(3)).font(.headline).padding(.top, 12)
                    } else if line.hasPrefix("- ") {
                        Text("• " + line.dropFirst(2)).font(.callout).foregroundStyle(.secondary)
                    } else if !line.trimmingCharacters(in: .whitespaces).isEmpty {
                        Text(line).font(.callout).foregroundStyle(.secondary)
                    }
                }
            }
            .textSelection(.enabled)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding()
        }
        .navigationTitle(doc.title)
        .navigationBarTitleDisplayMode(.inline)
    }
}
