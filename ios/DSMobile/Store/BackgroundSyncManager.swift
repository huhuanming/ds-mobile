import BackgroundTasks
import Foundation

/// Uses iOS BGAppRefreshTask to periodically wake in background, silently pull incremental ds-bot state,
/// update unread badge count, and fire local notifications for new messages or approvals.
final class BackgroundSyncManager {
    static let shared = BackgroundSyncManager()
    static let taskIdentifier = "\(Bundle.main.bundleIdentifier ?? "com.dsmobile.app").refresh"

    func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.taskIdentifier, using: nil) { task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            self.handleAppRefresh(task: refreshTask)
        }
    }

    func scheduleNextRefresh() {
        let request = BGAppRefreshTaskRequest(identifier: Self.taskIdentifier)
        // Ask iOS for the earliest permitted periodic wake-up (~15 minutes)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    private func handleAppRefresh(task: BGAppRefreshTask) {
        scheduleNextRefresh()

        let work = Task {
            let ok = await performSilentSync()
            task.setTaskCompleted(success: ok)
        }

        task.expirationHandler = {
            work.cancel()
        }
    }

    private func performSilentSync() async -> Bool {
        guard let identity = KeychainStore.shared.loadIdentity(),
              let host = KeychainStore.shared.loadPairedHost(for: identity) else { return true }
        let cached = LocalCacheStore.shared.loadTeam(hostDeviceId: host.hostDeviceId)

        let client = RelayClient(identity: identity, host: host)
        let connected = await withCheckedContinuation { (cont: CheckedContinuation<Bool, Never>) in
            var resumed = false
            Task {
                await client.setCallbacks(
                    onStateChange: { state in
                        guard !resumed else { return }
                        switch state {
                        case .connected:
                            resumed = true
                            cont.resume(returning: true)
                        case .failed:
                            resumed = true
                            cont.resume(returning: false)
                        default:
                            break
                        }
                    },
                    onEvent: { _, _ in },
                    onPairingCompleted: { _ in }
                )
                await client.connect()
                try? await Task.sleep(nanoseconds: 12_000_000_000)
                if !resumed {
                    resumed = true
                    cont.resume(returning: false)
                }
            }
        }

        defer {
            Task { await client.disconnect() }
        }

        guard connected else { return false }

        var payload: [String: JSONValue] = ["avatars": .string("ref")]
        if let rev = cached?.revision { payload["since"] = .number(Double(rev)) }
        if let lk = cached?.liveKey { payload["live"] = .string(lk) }

        guard let res = try? await client.callBot(endpoint: "state", payload: payload),
              res["ok"]?.boolValue == true,
              let value = res["value"] else {
            return false
        }

        // Count pending approvals and newly updated bots
        let approvals = value["work"]?["approvals"]?.arrayValue ?? value["approvals"]?.arrayValue ?? []
        let lastReadMap = UserDefaults.standard.dictionary(forKey: "dsmobile.lastReadAt") as? [String: Double] ?? [:]

        var unreadNames: [String] = []
        if let bots = value["bots"]?.arrayValue {
            for b in bots {
                guard let id = b["id"]?.stringValue, let lastAt = b["lastAt"]?.doubleValue else { continue }
                let readAt = lastReadMap[id] ?? 0
                if lastAt > readAt {
                    unreadNames.append(b["name"]?.stringValue ?? id)
                }
            }
        }
        if let rooms = value["rooms"]?.arrayValue {
            for r in rooms {
                guard let id = r["id"]?.stringValue, let lastAt = r["lastAt"]?.doubleValue else { continue }
                let readAt = lastReadMap[id] ?? 0
                if lastAt > readAt {
                    unreadNames.append(r["name"]?.stringValue ?? id)
                }
            }
        }

        let totalBadge = unreadNames.count + approvals.count
        await MainActor.run {
            NotificationManager.shared.updateBadgeCount(totalBadge)
            if !approvals.isEmpty {
                let firstTitle = approvals.first?["title"]?.stringValue ?? "有新的权限审批"
                NotificationManager.shared.postLocalNotification(
                    id: "bg-approval-\(approvals.count)",
                    title: "DS Bot 需要审批 (\(approvals.count))",
                    body: firstTitle,
                    badge: totalBadge
                )
            } else if !unreadNames.isEmpty {
                let names = unreadNames.prefix(3).joined(separator: "、")
                NotificationManager.shared.postLocalNotification(
                    id: "bg-unread-\(Int(Date().timeIntervalSince1970))",
                    title: "DS Bot 有新消息",
                    body: "\(names) 发来了新回复",
                    badge: totalBadge
                )
            }
        }

        return true
    }
}
