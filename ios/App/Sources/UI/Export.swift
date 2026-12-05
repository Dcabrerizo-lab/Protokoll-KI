import ProtokollCore
import SwiftUI
import UIKit

/// PDF und Markdown aus dem Protokoll (nur lokal erzeugt, Weitergabe über das Teilen-Menü von iOS)
@MainActor
enum Exporter {
    static var dir: URL {
        let u = FileManager.default.temporaryDirectory.appendingPathComponent("export", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }

    static func safeName(_ t: String) -> String {
        let bad = CharacterSet(charactersIn: "/\\?%*|\"<>:").union(.newlines)
        var s = t.components(separatedBy: bad).joined(separator: "-").trimmingCharacters(in: .whitespaces)
        // Punkt am Ende und unter Windows reservierte Namen (CON, NUL, COM1 …): dort nicht speicherbar
        s = String(s.prefix(80)).trimmingCharacters(in: CharacterSet(charactersIn: ". "))
        var reserved: Set<String> = ["CON", "PRN", "AUX", "NUL"]
        for i in 1...9 { reserved.insert("COM\(i)"); reserved.insert("LPT\(i)") }
        if reserved.contains((s.components(separatedBy: ".").first ?? "").uppercased()) { s += "_" }
        return s.isEmpty ? "Protokoll" : s
    }

    static func markdown(_ m: Meeting, _ o: ProtocolText.Options) throws -> URL {
        let u = dir.appendingPathComponent(safeName(m.title) + ".md")
        try ProtocolText.markdown(m, o).write(to: u, atomically: true, encoding: .utf8)
        return u
    }

    static func pdf(_ m: Meeting, _ o: ProtocolText.Options) throws -> URL {
        let fmt = UIMarkupTextPrintFormatter(markupText: ProtocolText.html(m, o))
        let r = UIPrintPageRenderer()
        r.addPrintFormatter(fmt, startingAtPageAt: 0)
        let page = CGRect(x: 0, y: 0, width: 595.2, height: 841.8)        // A4
        let printable = page.insetBy(dx: 50, dy: 56)
        r.setValue(NSValue(cgRect: page), forKey: "paperRect")
        r.setValue(NSValue(cgRect: printable), forKey: "printableRect")
        let data = NSMutableData()
        UIGraphicsBeginPDFContextToData(data, page, [kCGPDFContextCreator as String: "Protokoll KI"])
        for i in 0..<max(1, r.numberOfPages) {
            UIGraphicsBeginPDFPage()
            r.drawPage(at: i, in: UIGraphicsGetPDFContextBounds())
        }
        UIGraphicsEndPDFContext()
        let u = dir.appendingPathComponent(safeName(m.title) + ".pdf")
        try data.write(to: u, options: .atomic)
        return u
    }

    /// Exportdateien nicht liegen lassen
    static func cleanup() { try? FileManager.default.removeItem(at: dir) }
}

struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ vc: UIActivityViewController, context: Context) {}
}

struct ShareItem: Identifiable {
    let id = UUID()
    let items: [Any]
}
