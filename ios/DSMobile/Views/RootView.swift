import SwiftUI

struct RootView: View {
    @EnvironmentObject private var store: AppStore

    var body: some View {
        if store.pairedHost == nil {
            PairingView()
        } else {
            TabView {
                SidebarListView()
                    .tabItem {
                        Label("对话", systemImage: "bubble.left.and.bubble.right.fill")
                    }
                    .badge(store.totalUnreadCount)

                ApprovalsView()
                    .tabItem {
                        Label("审批", systemImage: "checkmark.shield.fill")
                    }
                    .badge(store.approvals.count)

                SettingsView()
                    .tabItem {
                        Label("连接", systemImage: "lock.shield.fill")
                    }
            }
        }
    }
}
