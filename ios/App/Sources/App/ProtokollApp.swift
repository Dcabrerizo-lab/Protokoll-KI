import BackgroundTasks
import ProtokollCore
import SwiftUI
import UserNotifications

@main
struct ProtokollApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate
    @StateObject private var store = MeetingStore()
    @StateObject private var processor = Processor()
    @StateObject private var downloader = ModelDownloader()
    @StateObject private var teams = TeamStore()
    @StateObject private var nav = AppNavigation.shared
    @StateObject private var lock = AppLock()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .overlay {
                    if store.settings.appLock && !DemoMode.active {
                        if lock.locked { LockScreen(lock: lock) } else if phase != .active { PrivacyCover() }
                    }
                }
                .environmentObject(store)
                .environmentObject(processor)
                .environmentObject(downloader)
                .environmentObject(teams)
                .environmentObject(nav)
                .onAppear {
                    if DemoMode.active { DemoMode.seed(store: store, teams: teams, nav: nav) }
                    processor.attach(store)
                    if !DemoMode.active {
                        store.resumeIds.filter { id in store.meeting(id).map { !$0.segments.isEmpty || store.hasAudio($0) } ?? false }
                            .forEach { processor.enqueue($0) }
                        store.resumeIds = []
                    }
                    AppDelegate.teams = teams
                    AppDelegate.inboxEnabled = { store.settings.teamInbox }
                }
                .onChange(of: downloader.running) { _, running in if !running { processor.modelsReady() } }
                .task {
                    // K5: nicht gespeicherte Sicherungskopien aus dem Zwischenspeicher entfernen
                    await Task.detached(priority: .utility) { Backup.removeLeftovers() }.value
                    // Entrauschen (8,8 MB) für bestehende Installationen nachladen
                    if ModelCatalog.ready(ModelCatalog.set(store.settings.modelSet)) && !ModelCatalog.enhancerReady && !DemoMode.active {
                        await downloader.download(ModelCatalog.optional)
                    }
                }
                .onChange(of: store.settings.appLock) { _, on in if on { lock.enabledNow() } }
                .onOpenURL { url in nav.open(url) }
                .tint(Theme.accent)
        }
        .onChange(of: phase) { _, p in
            switch p {
            case .active:
                teams.startForegroundSync()
                store.applyRetention()
                if store.settings.appLock && !DemoMode.active { lock.unlockIfNeeded() }
            case .background:
                if store.settings.appLock {
                    lock.lock()
                    // Offene Blätter (Teilen, Bearbeiten) liegen über der Sperre: schließen, sonst blieben sie nach
                    // der Rückkehr sichtbar und bedienbar
                    AppLock.dismissPresented()
                }
                teams.stopForegroundSync()
                if store.settings.teamInbox && !teams.teams.isEmpty { TeamStore.scheduleRefresh() }
            default: break
            }
        }
    }
}

/// Hintergrundabgleich des Teams und Tippen auf Mitteilungen
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    @MainActor static var teams: TeamStore?
    @MainActor static var inboxEnabled: () -> Bool = { false }

    func application(_ app: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        BGTaskScheduler.shared.register(forTaskWithIdentifier: TeamStore.refreshTask, using: nil) { task in
            Task { @MainActor in
                TeamStore.scheduleRefresh()
                guard let teams = AppDelegate.teams else { task.setTaskCompleted(success: false); return }
                task.expirationHandler = { task.setTaskCompleted(success: false) }
                await teams.syncAll()
                teams.notifyNew(enabled: AppDelegate.inboxEnabled())
                task.setTaskCompleted(success: true)
            }
        }
        return true
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent n: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive r: UNNotificationResponse) async {
        if let tid = r.notification.request.content.userInfo["team"] as? String {
            await MainActor.run { AppNavigation.shared.openTeamInbox(tid) }
        }
    }
}

/// Sprungziele (Einladungslink, Mitteilung, Kurzbefehl)
@MainActor
final class AppNavigation: ObservableObject {
    static let shared = AppNavigation()
    enum Tab: Hashable { case meetings, folders, tasks, team, settings }
    @Published var tab: Tab = .meetings
    @Published var pendingInvite: String?
    @Published var openTeam: String?
    @Published var openInbox = false
    @Published var startNote = false
    @Published var openMeeting: String?
    @Published var openFolder: String?

    func open(_ url: URL) {
        let s = url.absoluteString
        if s.hasPrefix("protokollki://team") || s.contains("/team/#") || s.contains("/team#") {
            pendingInvite = s
            tab = .team
        } else if s.hasPrefix("protokollki://note") {
            tab = .meetings
            startNote = true
        }
    }

    func openTeamInbox(_ tid: String) {
        tab = .team
        openTeam = tid
        openInbox = true
    }
}

enum Theme {
    static let accent = Color(red: 0.310, green: 0.275, blue: 0.898)   // #4F46E5 wie das Android-Symbol
    static let record = Color(red: 0.87, green: 0.18, blue: 0.2)
}

struct RootView: View {
    @EnvironmentObject var store: MeetingStore
    @EnvironmentObject var nav: AppNavigation
    @EnvironmentObject var teams: TeamStore

    var body: some View {
        if !store.settings.onboarded {
            OnboardingView()
        } else {
            TabView(selection: $nav.tab) {
                MeetingsView().tabItem { Label("Protokolle", systemImage: "waveform") }.tag(AppNavigation.Tab.meetings)
                FoldersView().tabItem { Label("Dokumentation", systemImage: "folder") }.tag(AppNavigation.Tab.folders)
                TasksView().tabItem { Label("Aufgaben", systemImage: "checklist") }.tag(AppNavigation.Tab.tasks)
                TeamView().tabItem { Label("Team", systemImage: "person.3") }.tag(AppNavigation.Tab.team)
                    .badge(store.settings.teamInbox ? teams.teams.reduce(0) { $0 + teams.unread($1.membership.teamId) } : 0)
                SettingsView().tabItem { Label("Einstellungen", systemImage: "gearshape") }.tag(AppNavigation.Tab.settings)
            }
        }
    }
}
