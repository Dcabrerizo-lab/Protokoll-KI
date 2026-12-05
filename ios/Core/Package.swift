// swift-tools-version:5.9
// Logik der iPhone-App ohne Oberfläche und ohne KI-Bibliotheken: Datenmodell, Prompts, Protokoll-Erzeugung,
// Spracherkennungs-Nachbearbeitung, Wörterbuch, Fristen, Teambereich. Läuft auch unter Linux
// (Tests: docker run --rm -v "$PWD":/w -w /w/ios/Core swift:6.1-noble swift test).
import PackageDescription

var deps: [Package.Dependency] = []
var coreDeps: [Target.Dependency] = []
#if os(Linux)
// Auf Apple-Geräten übernimmt CryptoKit die Verschlüsselung, unter Linux (nur Tests) swift-crypto
deps.append(.package(url: "https://github.com/apple/swift-crypto.git", "3.0.0"..<"4.0.0"))
coreDeps.append(.product(name: "Crypto", package: "swift-crypto"))
#endif

let package = Package(
    name: "ProtokollCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "ProtokollCore", targets: ["ProtokollCore"])],
    dependencies: deps,
    targets: [
        .target(name: "ProtokollCore", dependencies: coreDeps, resources: [.process("Resources")]),
        .testTarget(name: "ProtokollCoreTests", dependencies: ["ProtokollCore"], resources: [.copy("Fixtures")]),
    ]
)
