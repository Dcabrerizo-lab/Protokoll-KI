import UIKit

/// UIKit-Aufrufe an einer Stelle (Bildschirm wach halten, Hintergrundzeit für laufende Auswertungen)
@MainActor
enum UIApplicationShim {
    static func idleTimer(disabled: Bool) { UIApplication.shared.isIdleTimerDisabled = disabled }

    /// Bittet iOS um Zeit, damit eine Auswertung beim Wechsel in eine andere App weiterläuft
    static func beginBackground(_ name: String) -> UIBackgroundTaskIdentifier {
        var id: UIBackgroundTaskIdentifier = .invalid
        id = UIApplication.shared.beginBackgroundTask(withName: name) {
            UIApplication.shared.endBackgroundTask(id)
            id = .invalid
        }
        return id
    }

    static func endBackground(_ id: UIBackgroundTaskIdentifier) {
        if id != .invalid { UIApplication.shared.endBackgroundTask(id) }
    }
}
