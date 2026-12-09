import Foundation
import SwiftUI
import UIKit

@MainActor
final class AppStore: ObservableObject {
    @Published var identity: LocalDeviceIdentity
    @Published var pairedHost: PairedHostConfig?
    @Published var connectionState: ConnectionState = .disconnected

    @Published var bots: [BotItem] = []
    @Published var rooms: [RoomItem] = []
    @Published var agents: [AgentItem] = []
    @Published var approvals: [ApprovalItem] = []
    @Published var avatars: [String: UIImage] = [:]

    @Published var activeConversation: ActiveConversation?
    @Published var messages: [ChatMessageItem] = []
    @Published var streamingText: String = ""
    @Published var isStreaming: Bool = false
    @Published var isLoadingMessages = false
    @Published var isLoadingEarlier = false
    @Published var hasMoreMessages = false
    @Published var isSending = false
    @Published var isSyncing = false
    @Published var activeTransportLabel: String = "公网隧道"
    @Published var bannerError: String?
    @Published var botDetails: [String: BotRuntimeDetail] = [:]
    @Published var lastReadAt: [String: Double] = (UserDefaults.standard.dictionary(forKey: "dsmobile.lastReadAt") as? [String: Double]) ?? [:]

    var totalUnreadCount: Int {
        let botUnread = bots.filter { hasUnread(id: $0.id, lastAt: $0.lastAt) }.count
        let roomUnread = rooms.filter { hasUnread(id: $0.id, lastAt: $0.lastAt) }.count
        return botUnread + roomUnread
    }

    func hasUnread(id: String, lastAt: Double?) -> Bool {
        guard let lastAt, lastAt > 0 else { return false }
        if activeConversation?.id == id { return false }
        let read = lastReadAt[id] ?? 0
        return lastAt > read
    }

    func markRead(id: String, lastAt: Double?) {
        let ts = max(lastAt ?? 0, Date().timeIntervalSince1970 * 1000)
        lastReadAt[id] = ts
        UserDefaults.standard.set(lastReadAt, forKey: "dsmobile.lastReadAt")
        NotificationManager.shared.updateBadgeCount(totalUnreadCount + approvals.count)
        reconcileLivePolling()
    }

    private var client: RelayClient?
    private var refreshTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var livePollTask: Task<Void, Never>?
    private var reconnectAttempts = 0
    private var lastRevision: Int?
    private var lastLiveKey: String?
    private var activeCursor: JSONValue?
    private var messageLoadID: UUID?
    private var fetchingAvatars: Set<String> = []

    init() {
        let id = KeychainStore.shared.loadOrCreateIdentity()
        self.identity = id
        self.pairedHost = KeychainStore.shared.loadPairedHost(for: id)

        // 0ms cold-start hydration from local disk cache
        if let host = self.pairedHost, let cached = LocalCacheStore.shared.loadTeam(hostDeviceId: host.hostDeviceId) {
            self.bots = cached.bots
            self.rooms = cached.rooms
            self.agents = cached.agents
            self.lastRevision = cached.revision
            self.lastLiveKey = cached.liveKey
            hydrateCachedAvatars(for: cached.bots)
        }

        let args = ProcessInfo.processInfo.arguments
        if let idx = args.firstIndex(of: "--pair-uri"), idx + 1 < args.count {
            try? pair(withRawURI: args[idx + 1])
            return
        }
        if let host = self.pairedHost {
            startClient(with: host)
        }
    }

    var isConnected: Bool {
        if case .connected = connectionState { return true }
        return false
    }

    var hostDisplayName: String {
        if case .connected(let name) = connectionState { return name }
        return pairedHost?.hostName ?? "未配对"
    }

    // MARK: - Pairing & Lifecycle

    func pair(withRawURI uri: String, customServerOverride: String? = nil) throws {
        let offer = try PairingOffer.parse(uri)
        let server = (customServerOverride?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? offer.serverURL
        let normalizedServer = Self.normalizeServerURL(server)
        let config = PairedHostConfig(
            serverURL: normalizedServer,
            hostDeviceId: offer.hostDeviceId,
            hostPublicKey: offer.hostPublicKey,
            hostName: offer.hostName,
            pendingPairingCode: offer.pairingCode,
            identityDeviceId: identity.deviceId
        )
        KeychainStore.shared.savePairedHost(config)
        self.pairedHost = config
        self.lastRevision = nil
        self.lastLiveKey = nil
        self.bannerError = nil
        startClient(with: config)
    }

    func updateServerURL(_ newURL: String, lanURL: String? = nil) {
        guard var host = pairedHost else { return }
        host.serverURL = Self.normalizeServerURL(newURL)
        if let lanURL {
            let trimmed = lanURL.trimmingCharacters(in: .whitespacesAndNewlines)
            host.lanServerURL = trimmed.isEmpty ? nil : Self.normalizeServerURL(trimmed)
        }
        KeychainStore.shared.savePairedHost(host)
        self.pairedHost = host
        startClient(with: host)
    }

    func reconnect() {
        reconnectTask?.cancel()
        reconnectAttempts = 0
        bannerError = nil
        guard let host = pairedHost else { return }
        startClient(with: host)
    }

    func handleScenePhase(_ phase: ScenePhase) {
        guard pairedHost != nil else { return }
        if phase == .active {
            if !isConnected {
                reconnect()
            } else {
                // Probe connection liveness after returning from background:
                // always fetch fresh previews/lastAt (without `since`) so list shows latest messages immediately.
                isSyncing = true
                Task { [weak self] in
                    guard let self else { return }
                    let alive = await self.probeAndRefresh(timeoutSeconds: 6.0)
                    self.isSyncing = false
                    if !alive {
                        self.reconnect()
                    }
                }
            }
        } else if phase == .background {
            livePollTask?.cancel()
            BackgroundSyncManager.shared.scheduleNextRefresh()
        }
    }

    private func probeAndRefresh(timeoutSeconds: Double) async -> Bool {
        guard let client, isConnected else { return false }
        let ok = await withTaskGroup(of: Bool.self) { group in
            group.addTask { @MainActor in
                do {
                    // Omit `since` so ds-bot returns fresh `preview` & `lastAt` even if state.revision didn't bump.
                    let payload: [String: JSONValue] = ["avatars": .string("ref")]
                    let res = try await client.callBot(endpoint: "state", payload: payload)
                    if res["ok"]?.boolValue == true, let value = res["value"] {
                        self.parseState(value)
                        if let conv = self.activeConversation {
                            await self.loadMessages(for: conv, silent: true)
                        }
                        return true
                    }
                    return false
                } catch {
                    return false
                }
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(timeoutSeconds * 1_000_000_000))
                return false
            }
            let first = await group.next() ?? false
            group.cancelAll()
            return first
        }
        return ok
    }

    func clearCache() {
        LocalCacheStore.shared.clearAll()
        lastRevision = nil
        lastLiveKey = nil
        avatars.removeAll()
        Task { await refreshState(forceFull: true) }
    }

    func unpair() {
        Task {
            await client?.disconnect()
            client = nil
        }
        refreshTask?.cancel()
        KeychainStore.shared.clearPairedHost()
        LocalCacheStore.shared.clearAll()
        pairedHost = nil
        bots = []
        rooms = []
        agents = []
        approvals = []
        messages = []
        avatars = [:]
        activeConversation = nil
        messageLoadID = nil
        isLoadingMessages = false
        lastRevision = nil
        lastLiveKey = nil
        connectionState = .disconnected
    }

    private static func normalizeServerURL(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while s.hasSuffix("/") { s.removeLast() }
        if let url = URL(string: s), url.path.isEmpty || url.path == "/" {
            s += "/v1/link"
        }
        return s
    }

    private func lanCandidateURL(for host: PairedHostConfig) -> String? {
        if let explicit = host.lanServerURL?.trimmingCharacters(in: .whitespacesAndNewlines), !explicit.isEmpty {
            return Self.normalizeServerURL(explicit)
        }
        let cleanName = host.hostName.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleanName.hasSuffix(".local"), !cleanName.contains(" ") {
            return "ws://\(cleanName):8787/v1/link"
        }
        return nil
    }

    /// Probes local LAN Relay /healthz with a 450ms timeout; falls back seamlessly to WAN Cloudflare Tunnel.
    private func resolveFastestURL(for host: PairedHostConfig) async -> (url: String, isLAN: Bool) {
        if host.serverURL.hasPrefix("ws://127.0.0.1") || host.serverURL.hasPrefix("ws://localhost") {
            return (host.serverURL, true)
        }
        guard let lanWS = lanCandidateURL(for: host),
              let wsComponents = URLComponents(string: lanWS),
              let lanHost = wsComponents.host else {
            return (host.serverURL, false)
        }
        let port = wsComponents.port ?? 8787
        guard let healthURL = URL(string: "http://\(lanHost):\(port)/healthz") else {
            return (host.serverURL, false)
        }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 0.45
        cfg.timeoutIntervalForResource = 0.50
        cfg.waitsForConnectivity = false
        let probeSession = URLSession(configuration: cfg)
        defer { probeSession.invalidateAndCancel() }
        do {
            let (_, resp) = try await probeSession.data(from: healthURL)
            if let http = resp as? HTTPURLResponse, http.statusCode == 200 {
                return (lanWS, true)
            }
        } catch {
            // Not on same LAN (e.g. cellular 5G) — fall back to WAN tunnel immediately
        }
        return (host.serverURL, false)
    }

    private func startClient(with host: PairedHostConfig) {
        let previous = self.client
        let newClient = RelayClient(identity: identity, host: host)
        self.client = newClient

        Task {
            await previous?.disconnect()
            await newClient.setCallbacks(
                onStateChange: { [weak self] state in
                    Task { @MainActor in
                        guard let self, self.client === newClient else { return }
                        self.handleConnectionState(state)
                    }
                },
                onEvent: { [weak self] eventName, data in
                    Task { @MainActor in
                        guard let self, self.client === newClient else { return }
                        self.handleFeedEvent(name: eventName, data: data)
                    }
                },
                onPairingCompleted: { [weak self] resolvedName in
                    Task { @MainActor in
                        guard let self, self.client === newClient, var cfg = self.pairedHost else { return }
                        cfg.hostName = resolvedName
                        cfg.pendingPairingCode = nil
                        KeychainStore.shared.savePairedHost(cfg)
                        self.pairedHost = cfg
                    }
                }
            )
            let chosen = await self.resolveFastestURL(for: host)
            await MainActor.run {
                guard self.client === newClient else { return }
                self.activeTransportLabel = chosen.isLAN ? "局域网直连 (LAN)" : "公网隧道 (Cloudflare)"
            }
            await newClient.connect(resolvedURL: chosen.url)
        }
    }

    private func handleConnectionState(_ state: ConnectionState) {
        self.connectionState = state
        switch state {
        case .connected:
            reconnectTask?.cancel()
            reconnectAttempts = 0
            bannerError = nil
            // Full state refresh (with avatars:ref, ~8KB) on connect so previews & lastAt are never stale.
            Task { await refreshState(forceFull: true) }
        case .failed(let msg):
            // Suppress transient background-resume socket abort noise; only show error after 3 failed retries.
            if reconnectAttempts >= 3 {
                bannerError = msg
            } else {
                bannerError = nil
            }
            scheduleAutoReconnect()
        case .disconnected:
            if pairedHost != nil {
                scheduleAutoReconnect()
            }
        case .connecting, .handshaking:
            bannerError = nil
        }
    }

    private func scheduleAutoReconnect() {
        guard pairedHost != nil else { return }
        reconnectTask?.cancel()
        let attempt = reconnectAttempts
        reconnectAttempts = min(reconnectAttempts + 1, 6)
        let delaySecs = attempt == 0 ? 0.3 : min(pow(2.0, Double(attempt - 1)), 15.0)
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delaySecs * 1_000_000_000))
            guard !Task.isCancelled, let self, self.pairedHost != nil, !self.isConnected else { return }
            if let host = self.pairedHost {
                self.startClient(with: host)
            }
        }
    }

    private func handleFeedEvent(name: String, data: JSONValue) {
        switch name {
        case "stream":
            guard let conv = activeConversation else { return }
            let botId = data["botId"]?.stringValue
            let sessionId = data["sessionId"]?.stringValue
            guard botId == conv.id || sessionId == conv.sessionId else { return }
            if let phase = data["phase"]?.stringValue {
                if phase == "start" {
                    streamingText = ""
                    isStreaming = true
                } else if phase == "end" {
                    isStreaming = false
                    streamingText = ""
                    scheduleRefresh(includeActiveChat: true)
                }
            } else if let delta = data["text"]?.stringValue, !delta.isEmpty {
                isStreaming = true
                streamingText += delta
            }

        case "message":
            let msgBotId = data["botId"]?.stringValue
            let msgSessionId = data["sessionId"]?.stringValue
            let parsedIncoming = data["item"].flatMap { parseSingleMessage($0, fallbackIndex: messages.count) }
            // Immediately update sidebar preview & lastAt for that bot so unread dot & order update at 0ms
            if let targetIdx = bots.firstIndex(where: { $0.id == msgBotId || $0.sessionId == msgSessionId }),
               let inc = parsedIncoming, !inc.isEvent, !inc.text.isEmpty {
                let b = bots[targetIdx]
                let ts = (inc.timestamp?.timeIntervalSince1970 ?? Date().timeIntervalSince1970) * 1000.0
                bots[targetIdx] = BotItem(
                    id: b.id, name: b.name, role: b.role, model: b.model, engine: b.engine,
                    instructions: b.instructions, workspace: b.workspace, avatarRef: b.avatarRef,
                    avatarShape: b.avatarShape, preview: inc.text, lastAt: ts,
                    colorHex: b.colorHex, sessionId: b.sessionId, isMain: b.isMain,
                    isPrivate: b.isPrivate, isWorking: b.isWorking
                )
                NotificationManager.shared.updateBadgeCount(totalUnreadCount + approvals.count)
            }
            if let conv = activeConversation, (msgBotId == conv.id || msgSessionId == conv.sessionId) {
                isStreaming = false
                streamingText = ""
                if let parsed = parsedIncoming {
                    if let existingIdx = messages.firstIndex(where: { $0.id == parsed.id }) {
                        messages[existingIdx] = parsed
                    } else if parsed.kind == "user",
                              let localIdx = messages.lastIndex(where: { $0.id.hasPrefix("local-") && $0.text == parsed.text }) {
                        messages[localIdx] = parsed
                    } else {
                        messages.append(parsed)
                    }
                    if let hostId = pairedHost?.hostDeviceId {
                        LocalCacheStore.shared.saveMessages(messages, hostDeviceId: hostId, conversationId: conv.id)
                    }
                    markRead(id: conv.id, lastAt: Date().timeIntervalSince1970 * 1000.0)
                } else {
                    scheduleRefresh(includeActiveChat: true, forceFullState: true)
                }
                return
            }
            scheduleRefresh(includeActiveChat: false, forceFullState: true)

        case "room":
            let roomId = data["roomId"]?.stringValue
            if let conv = activeConversation, conv.kind == .room, (roomId == nil || roomId == conv.id) {
                scheduleRefresh(includeActiveChat: true, forceFullState: true)
            } else {
                scheduleRefresh(includeActiveChat: false, forceFullState: true)
            }

        case "revision", "live", "state":
            scheduleRefresh(includeActiveChat: activeConversation != nil, forceFullState: name == "revision")

        case "notice":
            let sender = data["name"]?.stringValue ?? "DS Bot"
            let text = data["text"]?.stringValue ?? "收到新消息"
            let botId = data["botId"]?.stringValue ?? data["roomId"]?.stringValue
            if botId == nil || botId != activeConversation?.id {
                NotificationManager.shared.postLocalNotification(
                    id: "notice-\(UUID().uuidString)",
                    title: sender,
                    body: text,
                    badge: totalUnreadCount + approvals.count + 1
                )
            }
            scheduleRefresh(includeActiveChat: botId != nil && botId == activeConversation?.id, forceFullState: true)

        default:
            break
        }
    }

    private func scheduleRefresh(includeActiveChat: Bool, forceFullState: Bool = false) {
        refreshTask?.cancel()
        refreshTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 200_000_000)
            guard !Task.isCancelled, let self else { return }
            await self.refreshState(forceFull: forceFullState)
            if includeActiveChat, let conv = self.activeConversation {
                await self.loadMessages(for: conv, silent: true)
            }
        }
    }

    // MARK: - Incremental State Sync & Caching

    func refreshState(forceFull: Bool = false) async {
        guard let client, isConnected else { return }
        var payload: [String: JSONValue] = ["avatars": .string("ref")]
        if !forceFull {
            if let rev = lastRevision { payload["since"] = .number(Double(rev)) }
            if let lk = lastLiveKey { payload["live"] = .string(lk) }
        }
        do {
            let res = try await client.callBot(endpoint: "state", payload: payload)
            guard res["ok"]?.boolValue == true, let value = res["value"] else { return }
            parseState(value)
        } catch {
            bannerError = error.localizedDescription
        }
    }

    func openConversation(_ conv: ActiveConversation) {
        activeConversation = conv
        messageLoadID = nil
        isLoadingMessages = false
        activeCursor = nil
        hasMoreMessages = false
        streamingText = ""
        isStreaming = false
        let ts = bots.first(where: { $0.id == conv.id })?.lastAt ?? rooms.first(where: { $0.id == conv.id })?.lastAt
        markRead(id: conv.id, lastAt: ts)

        // Instant render from disk cache before network round-trip
        if let hostId = pairedHost?.hostDeviceId {
            let cached = LocalCacheStore.shared.loadMessages(hostDeviceId: hostId, conversationId: conv.id)
            self.messages = cached
        } else {
            self.messages = []
        }

        Task { await loadMessages(for: conv, silent: !self.messages.isEmpty) }
        reconcileLivePolling()
    }

    func closeConversation(_ conv: ActiveConversation) {
        guard activeConversation?.route == conv.route else { return }
        activeConversation = nil
        messageLoadID = nil
        isLoadingMessages = false
        livePollTask?.cancel()
        livePollTask = nil
    }

    private func isConversationWorking(_ conv: ActiveConversation) -> Bool {
        switch conv.kind {
        case .bot: return bots.first(where: { $0.id == conv.id })?.isWorking ?? false
        case .room: return rooms.first(where: { $0.id == conv.id })?.isWorking ?? false
        case .agent: return agents.first(where: { $0.id == conv.id })?.isWorking ?? false
        }
    }

    /// Keeps DSH Agents, Group Chats, and tool-heavy Bot turns updating live every 1.5s while busy.
    private func reconcileLivePolling() {
        guard let conv = activeConversation, isConnected, (isConversationWorking(conv) || isSending) else {
            livePollTask?.cancel()
            livePollTask = nil
            return
        }
        if livePollTask != nil { return }
        livePollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                guard !Task.isCancelled, let self, let active = self.activeConversation, self.isConnected else { break }
                if !self.isStreaming {
                    await self.loadMessages(for: active, silent: true)
                }
                await self.refreshState(forceFull: false)
                if !self.isConversationWorking(active) && !self.isStreaming && !self.isSending {
                    break
                }
            }
            self?.livePollTask = nil
        }
    }

    func loadMessages(for conv: ActiveConversation, silent: Bool = false) async {
        guard let client, isConnected, activeConversation?.route == conv.route else { return }
        let loadID = UUID()
        messageLoadID = loadID
        if !silent { isLoadingMessages = true }
        defer {
            if messageLoadID == loadID {
                isLoadingMessages = false
            }
        }

        do {
            let res = try await fetchChatPage(client: client, conv: conv, cursor: nil)
            guard res["ok"]?.boolValue == true, let value = res["value"] else { return }
            if activeConversation?.route == conv.route, messageLoadID == loadID {
                let parsed = parseMessages(value)
                self.messages = parsed
                let nextCursor = value["cursor"]
                self.activeCursor = (nextCursor == nil || nextCursor == .null) ? nil : nextCursor
                self.hasMoreMessages = self.activeCursor != nil
                if let hostId = pairedHost?.hostDeviceId {
                    LocalCacheStore.shared.saveMessages(parsed, hostDeviceId: hostId, conversationId: conv.id)
                }
            }
        } catch {
            if !silent, messageLoadID == loadID { bannerError = error.localizedDescription }
        }
    }

    func loadEarlierMessages() async {
        guard let conv = activeConversation, let cursor = activeCursor, let client, isConnected, !isLoadingEarlier else { return }
        isLoadingEarlier = true
        defer { isLoadingEarlier = false }

        do {
            let res = try await fetchChatPage(client: client, conv: conv, cursor: cursor)
            guard res["ok"]?.boolValue == true, let value = res["value"] else { return }
            if activeConversation?.id == conv.id {
                let older = parseMessages(value)
                let existingIds = Set(messages.map(\.id))
                let uniqueOlder = older.filter { !existingIds.contains($0.id) }
                self.messages.insert(contentsOf: uniqueOlder, at: 0)
                let nextCursor = value["cursor"]
                self.activeCursor = (nextCursor == nil || nextCursor == .null) ? nil : nextCursor
                self.hasMoreMessages = self.activeCursor != nil
            }
        } catch {
            bannerError = error.localizedDescription
        }
    }

    private func fetchChatPage(client: RelayClient, conv: ActiveConversation, cursor: JSONValue?) async throws -> JSONValue {
        var payload: [String: JSONValue] = [:]
        if let cursor { payload["cursor"] = cursor }
        switch conv.kind {
        case .bot:
            payload["botId"] = .string(conv.id)
            payload["steps"] = .bool(true)
            return try await client.callBot(endpoint: "chat", payload: payload)
        case .room:
            payload["roomId"] = .string(conv.id)
            return try await client.callBot(endpoint: "room-chat", payload: payload)
        case .agent:
            payload["agentId"] = .string(conv.id)
            payload["steps"] = .bool(true)
            return try await client.callBot(endpoint: "agent-chat", payload: payload)
        }
    }

    // MARK: - Bot Details (Memory + Usage)

    func loadBotDetail(botId: String) async {
        guard let client, isConnected else { return }
        var detail = botDetails[botId] ?? BotRuntimeDetail()
        detail.isLoading = true
        botDetails[botId] = detail

        async let memTask = try? client.callBot(endpoint: "memory-view", payload: ["botId": .string(botId)])
        async let usageTask = try? client.callBot(endpoint: "usage-summary", payload: ["botId": .string(botId)])

        let (memRes, usageRes) = await (memTask, usageTask)
        if let mv = memRes?["value"] {
            detail.memorySummary = mv["summary"]?.stringValue
            detail.memoryCount = mv["count"]?.intValue ?? mv["entries"]?.arrayValue?.count ?? 0
        }
        if let uv = usageRes?["value"] {
            detail.tokens24h = uv["day"]?["total"]?.intValue ?? uv["tokens24h"]?.intValue ?? uv["total"]?.intValue ?? 0
            detail.tokensTotal = uv["total"]?["tokens"]?.intValue ?? uv["allTime"]?["total"]?.intValue ?? detail.tokens24h
        }
        detail.isLoading = false
        botDetails[botId] = detail
    }

    // MARK: - Actions

    func sendMessage(_ text: String, attachments: [PendingAttachment] = []) async -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!trimmed.isEmpty || !attachments.isEmpty), let conv = activeConversation, let client, isConnected else { return false }
        isSending = true
        defer { isSending = false }

        let localId = "local-\(UUID().uuidString)"
        let localAttachments = attachments.map {
            MessageAttachmentSummary(id: $0.id, kind: $0.kind.rawValue, name: $0.name, bytes: $0.data.count)
        }
        messages.append(ChatMessageItem(
            id: localId,
            kind: "user",
            senderName: nil,
            senderColor: nil,
            text: trimmed,
            thinking: nil,
            thinkingMs: nil,
            steps: [],
            attachments: localAttachments,
            timestamp: Date(),
            isEvent: false
        ))

        do {
            var stagedImageIds: [String] = []
            var stagedFileIds: [String] = []

            for att in attachments {
                let b64 = att.data.base64EncodedString()
                if att.kind == .image {
                    let stageRes = try await client.callBot(endpoint: "stage-image", payload: [
                        "mediaType": .string(att.mediaType),
                        "data": .string(b64),
                        "name": .string(att.name),
                    ])
                    guard stageRes["ok"]?.boolValue == true,
                          let id = stageRes["value"]?["id"]?.stringValue else {
                        let msg = stageRes["error"]?["message"]?.stringValue ?? "图片上传失败"
                        bannerError = msg
                        messages.removeAll { $0.id == localId }
                        return false
                    }
                    stagedImageIds.append(id)
                } else {
                    let stageRes = try await client.callBot(endpoint: "stage-file", payload: [
                        "name": .string(att.name),
                        "data": .string(b64),
                    ])
                    guard stageRes["ok"]?.boolValue == true,
                          let id = stageRes["value"]?["id"]?.stringValue else {
                        let msg = stageRes["error"]?["message"]?.stringValue ?? "文件上传失败"
                        bannerError = msg
                        messages.removeAll { $0.id == localId }
                        return false
                    }
                    stagedFileIds.append(id)
                }
            }

            var sendPayload: [String: JSONValue] = [
                "sessionId": .string(conv.sessionId),
                "text": .string(trimmed),
            ]
            if !stagedImageIds.isEmpty {
                sendPayload["images"] = .array(stagedImageIds.map { .string($0) })
            }
            if !stagedFileIds.isEmpty {
                sendPayload["files"] = .array(stagedFileIds.map { .string($0) })
            }

            let res = try await client.callBot(endpoint: "send", payload: sendPayload)
            if res["ok"]?.boolValue != true {
                bannerError = res["error"]?["message"]?.stringValue ?? "发送失败"
                messages.removeAll { $0.id == localId }
                return false
            }
            await refreshState(forceFull: false)
            await loadMessages(for: conv, silent: true)
            reconcileLivePolling()
            return true
        } catch {
            bannerError = error.localizedDescription
            messages.removeAll { $0.id == localId }
            return false
        }
    }

    func stopCurrentWork() async {
        guard let conv = activeConversation, let client, isConnected else { return }
        do {
            switch conv.kind {
            case .bot:
                _ = try await client.callBot(endpoint: "stop-chat", payload: ["botId": .string(conv.id)])
            case .room:
                _ = try await client.callBot(endpoint: "stop-room-work", payload: ["roomId": .string(conv.id)])
            case .agent:
                _ = try await client.callBot(endpoint: "stop-agent", payload: [
                    "agentId": .string(conv.id),
                    "sessionId": .string(conv.sessionId),
                ])
            }
            await refreshState(forceFull: false)
        } catch {
            bannerError = error.localizedDescription
        }
    }

    func answerApproval(_ approval: ApprovalItem, allow: Bool) async {
        guard let client, isConnected else { return }
        do {
            let choice = allow ? "once" : "deny"
            _ = try await client.callBot(endpoint: "approval-answer", payload: [
                "id": .string(approval.id),
                "choice": .string(choice),
            ])
            approvals.removeAll { $0.id == approval.id }
            await refreshState(forceFull: false)
        } catch {
            bannerError = error.localizedDescription
        }
    }

    // MARK: - Avatar Lazy Fetch + Disk Cache

    private func hydrateCachedAvatars(for bots: [BotItem]) {
        for bot in bots {
            guard let ref = bot.avatarRef, !ref.isEmpty, avatars[ref] == nil else { continue }
            if let img = LocalCacheStore.shared.loadAvatar(ref: ref) {
                avatars[ref] = img
            }
        }
    }

    private func fetchMissingAvatars(for bots: [BotItem]) {
        guard let client, isConnected else { return }
        for bot in bots {
            guard let ref = bot.avatarRef, !ref.isEmpty else { continue }
            if avatars[ref] != nil || fetchingAvatars.contains(ref) { continue }
            if let cached = LocalCacheStore.shared.loadAvatar(ref: ref) {
                avatars[ref] = cached
                continue
            }
            fetchingAvatars.insert(ref)
            Task { [weak self] in
                defer { self?.fetchingAvatars.remove(ref) }
                guard let res = try? await client.callBot(endpoint: "avatar", payload: ["botId": .string(bot.id), "ref": .string(ref)]),
                      res["ok"]?.boolValue == true,
                      let dataStr = res["value"]?["data"]?.stringValue ?? res["value"]?["image"]?.stringValue else {
                    return
                }
                let rawB64 = dataStr.components(separatedBy: ",").last ?? dataStr
                if let imgData = Data(base64Encoded: rawB64), let img = UIImage(data: imgData) {
                    LocalCacheStore.shared.saveAvatar(imgData, ref: ref)
                    self?.avatars[ref] = img
                }
            }
        }
    }

    // MARK: - Parsing

    private func extractWorkingIds(from value: JSONValue) -> Set<String> {
        var ids = Set<String>()
        // Legacy / fallback running array
        for item in value["work"]?["running"]?.arrayValue ?? value["running"]?.arrayValue ?? [] {
            if let s = item.stringValue { ids.insert(s) }
            if let s = item["sessionId"]?.stringValue { ids.insert(s) }
            if let s = item["botId"]?.stringValue { ids.insert(s) }
        }
        // Real ds-bot live() structure: work.bots, work.agents, work.rooms, work.activeRooms, work.turns
        if let work = value["work"] {
            for dictKey in ["bots", "agents", "rooms", "turns"] {
                if let obj = work[dictKey]?.objectValue {
                    for (k, v) in obj {
                        if v == .null || v == .bool(false) { continue }
                        if let arr = v.arrayValue, arr.isEmpty { continue }
                        if let sub = v.objectValue, sub.isEmpty { continue }
                        ids.insert(k)
                        if let sid = v["sessionId"]?.stringValue { ids.insert(sid) }
                        if let bid = v["botId"]?.stringValue { ids.insert(bid) }
                    }
                }
            }
            for r in work["activeRooms"]?.arrayValue ?? [] {
                if let s = r.stringValue { ids.insert(s) }
            }
        }
        return ids
    }

    private func parseState(_ value: JSONValue) {
        if let rev = value["revision"]?.intValue { lastRevision = rev }
        if let lk = value["liveKey"]?.stringValue { lastLiveKey = lk }

        let workingSessions = extractWorkingIds(from: value)

        // Always update live approvals & working badges even on incremental `unchanged: true`
        if value["work"] != nil || value["approvals"] != nil {
            let approvalArray = value["work"]?["approvals"]?.arrayValue ?? value["approvals"]?.arrayValue ?? []
            self.approvals = approvalArray.compactMap { item in
                guard let id = item["id"]?.stringValue else { return nil }
                let tool = item["tool"]?.stringValue ?? item["toolName"]?.stringValue ?? item["kind"]?.stringValue
                let title = item["title"]?.stringValue ?? tool ?? "需要审批"
                let detail = item["summary"]?.stringValue ?? item["command"]?.stringValue ?? item["description"]?.stringValue ?? item["text"]?.stringValue ?? ""
                return ApprovalItem(
                    id: id,
                    botId: item["botId"]?.stringValue,
                    sessionId: item["sessionId"]?.stringValue,
                    title: title,
                    detail: detail,
                    toolName: tool
                )
            }
        }

        // Incremental fast-path: team roster unchanged!
        if value["unchanged"]?.boolValue == true {
            for i in bots.indices {
                bots[i].isWorking = workingSessions.contains(bots[i].id) || workingSessions.contains(bots[i].sessionId)
            }
            for i in rooms.indices {
                rooms[i].isWorking = workingSessions.contains(rooms[i].id) || workingSessions.contains(rooms[i].sessionId)
            }
            for i in agents.indices {
                agents[i].isWorking = workingSessions.contains(agents[i].id) || workingSessions.contains(agents[i].sessionId)
            }
            reconcileLivePolling()
            return
        }

        let mainBotIds = Set((value["mainBotIds"]?.arrayValue ?? []).compactMap { $0.stringValue })

        if let botArray = value["bots"]?.arrayValue {
            self.bots = botArray.compactMap { item in
                guard let id = item["id"]?.stringValue else { return nil }
                let name = item["name"]?.stringValue ?? id
                let preview = item["preview"]?.stringValue
                let model = item["model"]?.stringValue ?? item["appliedModel"]?.stringValue
                let engine = item["engine"]?.stringValue
                let role = item["role"]?.stringValue ?? model ?? "DS Bot"
                let instructions = item["instructions"]?.stringValue ?? item["systemPrompt"]?.stringValue
                let workspace = item["workspace"]?.stringValue ?? item["cwd"]?.stringValue
                let avatarRef = item["avatarRef"]?.stringValue ?? item["photoRef"]?.stringValue ?? item["avatar"]?["image"]?.stringValue
                let avatarShape = item["avatar"]?["shape"]?.stringValue ?? item["shape"]?.stringValue
                let explicitColor = item["color"]?.stringValue
                let sessionId = item["sessionId"]?.stringValue ?? item["chat"]?.stringValue ?? id
                let isMain = mainBotIds.contains(id) || (item["main"]?.boolValue ?? item["isMain"]?.boolValue ?? false)
                let isPrivate = item["private"]?.boolValue ?? false
                let working = workingSessions.contains(id) || workingSessions.contains(sessionId) || (item["working"]?.boolValue ?? false)
                return BotItem(
                    id: id,
                    name: name,
                    role: role,
                    model: model,
                    engine: engine,
                    instructions: instructions,
                    workspace: workspace,
                    avatarRef: avatarRef,
                    avatarShape: avatarShape,
                    preview: preview,
                    lastAt: item["lastAt"]?.doubleValue,
                    colorHex: explicitColor,
                    sessionId: sessionId,
                    isMain: isMain,
                    isPrivate: isPrivate,
                    isWorking: working
                )
            }
            fetchMissingAvatars(for: self.bots)
        }

        if let roomArray = value["rooms"]?.arrayValue {
            self.rooms = roomArray.compactMap { item in
                guard let id = item["id"]?.stringValue else { return nil }
                let name = item["name"]?.stringValue ?? "群聊"
                let preview = item["preview"]?.stringValue
                let members = (item["members"]?.arrayValue ?? []).compactMap { $0.stringValue }
                let sessionId = item["sessionId"]?.stringValue ?? id
                let working = workingSessions.contains(id) || workingSessions.contains(sessionId) || (item["working"]?.boolValue ?? false)
                return RoomItem(id: id, name: name, preview: preview, lastAt: item["lastAt"]?.doubleValue, memberIds: members, sessionId: sessionId, isWorking: working)
            }
        }

        if let agentArray = value["agents"]?.arrayValue {
            self.agents = agentArray.compactMap { item in
                guard let id = item["id"]?.stringValue else { return nil }
                let name = item["name"]?.stringValue ?? item["title"]?.stringValue ?? "DSH Agent"
                let sessionId = item["sessionId"]?.stringValue ?? id
                let preset = item["preset"]?.stringValue ?? item["agentPreset"]?.stringValue ?? "dsh"
                let working = workingSessions.contains(id) || workingSessions.contains(sessionId)
                return AgentItem(id: id, name: name, sessionId: sessionId, preset: preset, isWorking: working)
            }
        }

        // Persist updated snapshot to disk cache
        if let hostId = pairedHost?.hostDeviceId {
            LocalCacheStore.shared.saveTeam(CachedTeamSnapshot(
                hostDeviceId: hostId,
                revision: lastRevision,
                liveKey: lastLiveKey,
                bots: bots,
                rooms: rooms,
                agents: agents,
                updatedAt: Date()
            ))
        }
        NotificationManager.shared.updateBadgeCount(totalUnreadCount + approvals.count)
        reconcileLivePolling()
    }

    private func parseMessages(_ value: JSONValue) -> [ChatMessageItem] {
        let rawList = value["items"]?.arrayValue
            ?? value["messages"]?.arrayValue
            ?? value["turns"]?.arrayValue
            ?? value["rows"]?.arrayValue
            ?? []

        var out: [ChatMessageItem] = []
        for (idx, item) in rawList.enumerated() {
            if let parsed = parseSingleMessage(item, fallbackIndex: idx) {
                out.append(parsed)
            }
        }
        return out
    }

    private func parseSingleMessage(_ item: JSONValue, fallbackIndex idx: Int) -> ChatMessageItem? {
        let seqId: String? = item["seq"]?.intValue.map { seq in
            let blk = item["block"]?.intValue ?? 0
            return "seq-\(seq)-\(blk)"
        }
        let id = item["id"]?.stringValue ?? seqId ?? "msg-\(idx)"
        let kind = item["kind"]?.stringValue ?? item["role"]?.stringValue ?? "bot"
        let text = extractText(from: item)
        let attachments = extractAttachments(from: item, messageId: id)
        if text.isEmpty && attachments.isEmpty && kind != "event" { return nil }

        let tsMs = item["time"]?.doubleValue ?? item["timestamp"]?.doubleValue
        let date = tsMs.map { Date(timeIntervalSince1970: $0 > 1e12 ? $0 / 1000.0 : $0) }
        let sender = item["name"]?.stringValue ?? item["senderName"]?.stringValue
        let color = item["color"]?.stringValue
        let thinking = item["thinking"]?.stringValue ?? item["reasoning"]?.stringValue
        let thinkingMs = item["thinkingMs"]?.intValue ?? item["duration"]?.intValue
        let steps: [ToolStepItem] = (item["steps"]?.arrayValue ?? []).enumerated().compactMap { sIdx, s in
            let sName = s["name"]?.stringValue ?? s["tool"]?.stringValue ?? s["kind"]?.stringValue ?? "tool"
            let sSummary = s["summary"]?.stringValue ?? s["input"]?.stringValue ?? s["text"]?.stringValue ?? ""
            let sStatus = s["status"]?.stringValue ?? "ok"
            return ToolStepItem(id: "\(id)-s\(sIdx)", name: sName, summary: sSummary, status: sStatus)
        }

        return ChatMessageItem(
            id: id,
            kind: kind,
            senderName: sender,
            senderColor: color,
            text: text.isEmpty ? (item["event"]?.stringValue ?? "") : text,
            thinking: thinking,
            thinkingMs: thinkingMs,
            steps: steps,
            attachments: attachments,
            timestamp: date,
            isEvent: kind == "event"
        )
    }

    private func extractAttachments(from item: JSONValue, messageId: String) -> [MessageAttachmentSummary] {
        var list: [MessageAttachmentSummary] = []
        if let imgs = item["images"]?.arrayValue {
            for (i, img) in imgs.enumerated() {
                let attId = img["attachmentId"]?.stringValue ?? "\(messageId)-img-\(i)"
                let name = img["name"]?.stringValue ?? "图片 \(i + 1)"
                list.append(MessageAttachmentSummary(id: attId, kind: "image", name: name, bytes: img["bytes"]?.intValue))
            }
        }
        if let files = item["files"]?.arrayValue {
            for (i, f) in files.enumerated() {
                let attId = f["attachmentId"]?.stringValue ?? "\(messageId)-file-\(i)"
                let name = f["name"]?.stringValue ?? "文件 \(i + 1)"
                let lower = name.lowercased()
                let isVideo = lower.hasSuffix(".mp4") || lower.hasSuffix(".mov") || lower.hasSuffix(".m4v") || lower.hasSuffix(".webm")
                list.append(MessageAttachmentSummary(id: attId, kind: isVideo ? "video" : "file", name: name, bytes: f["bytes"]?.intValue))
            }
        }
        return list
    }

    private func extractText(from item: JSONValue) -> String {
        if let s = item["text"]?.stringValue, !s.isEmpty { return s }
        if let s = item["content"]?.stringValue, !s.isEmpty { return s }
        if let blocks = item["content"]?.arrayValue {
            let joined = blocks.compactMap { $0["text"]?.stringValue }.joined(separator: "\n")
            if !joined.isEmpty { return joined }
        }
        if let s = item["reply"]?.stringValue, !s.isEmpty { return s }
        return ""
    }
}
