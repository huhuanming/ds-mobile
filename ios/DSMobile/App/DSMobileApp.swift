import SwiftUI

@main
struct DSMobileApp: App {
    @StateObject private var store = AppStore()
    @Environment(\.scenePhase) private var scenePhase

    init() {
        BackgroundSyncManager.shared.register()
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(store)
                .tint(.dsAccent)
                .onAppear {
                    NotificationManager.shared.requestPermissionIfNeeded()
                }
                .onOpenURL { url in
                    guard url.scheme == "dsbot" else { return }
                    try? store.pair(withRawURI: url.absoluteString)
                }
                .onChange(of: scenePhase) { _, newPhase in
                    store.handleScenePhase(newPhase)
                }
        }
    }
}
