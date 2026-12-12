import LocalAuthentication
import SwiftUI

/// App-Sperre (Face ID, Touch ID oder Gerätecode) und Sichtschutz: Inhalte erscheinen nicht im App-Wechsler.
@MainActor
final class AppLock: ObservableObject {
    @Published private(set) var locked = true
    @Published var error: String?
    private var authenticating = false
    /// Automatisch nur einmal nach dem Start bzw. nach der Rückkehr aus dem Hintergrund fragen.
    /// Sonst würde ein abgebrochener Face-ID-Dialog (App kurz inaktiv, dann wieder aktiv) sofort neu erscheinen.
    private var needsPrompt = true

    func lock() { locked = true; needsPrompt = true }

    /// Alles schließen, was über der Hauptansicht liegt (Blätter, Teilen-Menü, Dialoge)
    static func dismissPresented() {
        for scene in UIApplication.shared.connectedScenes {
            guard let ws = scene as? UIWindowScene else { continue }
            for w in ws.windows { w.rootViewController?.dismiss(animated: false) }
        }
    }

    /// Sperre gerade eingeschaltet: nicht sofort aussperren, erst beim nächsten Verlassen der App
    func enabledNow() { locked = false; needsPrompt = false; error = nil }

    func unlockIfNeeded() {
        guard locked, needsPrompt else { return }
        needsPrompt = false
        unlock()
    }

    func unlock() {
        guard !authenticating else { return }
        let ctx = LAContext()
        ctx.localizedCancelTitle = "Abbrechen"
        var err: NSError?
        guard ctx.canEvaluatePolicy(.deviceOwnerAuthentication, error: &err) else {
            // ohne Gerätecode kann iOS nicht sperren: nicht aussperren, aber darauf hinweisen
            locked = false
            error = "Auf diesem iPhone ist kein Code eingerichtet. Die App-Sperre wirkt erst mit Gerätecode."
            return
        }
        authenticating = true
        ctx.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: "Protokoll KI entsperren") { ok, e in
            Task { @MainActor in
                self.authenticating = false
                if ok { self.locked = false; self.error = nil }
                else if let e = e as? LAError, e.code != .userCancel, e.code != .appCancel, e.code != .systemCancel {
                    self.error = e.localizedDescription
                }
            }
        }
    }
}

struct LockScreen: View {
    @ObservedObject var lock: AppLock
    var body: some View {
        VStack(spacing: 18) {
            Spacer()
            Image(systemName: "lock.fill").font(.system(size: 54)).foregroundStyle(Theme.accent)
            Text("Protokoll KI ist gesperrt").font(.title2.bold())
            Text("Ihre Protokolle sind geschützt.").foregroundStyle(.secondary)
            if let e = lock.error { Text(e).font(.footnote).foregroundStyle(.red).multilineTextAlignment(.center).padding(.horizontal) }
            Spacer()
            Button { lock.unlock() } label: { Text("Entsperren").frame(maxWidth: .infinity).padding(.vertical, 6) }
                .buttonStyle(.borderedProminent).padding(.horizontal, 32).padding(.bottom, 40)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
        .onAppear { lock.unlockIfNeeded() }
    }
}

/// Sichtschutz, solange die App nicht im Vordergrund ist (App-Wechsler, Kontrollzentrum)
struct PrivacyCover: View {
    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "waveform.badge.mic").font(.system(size: 60)).foregroundStyle(Theme.accent)
            Text("Protokoll KI").font(.title2.bold())
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
    }
}
