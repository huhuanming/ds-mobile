import SwiftUI

struct SidebarListView: View {
    @EnvironmentObject private var store: AppStore
    @State private var searchText = ""

    private var mainBot: BotItem? {
        store.bots.first { $0.isMain }
    }

    private var otherBots: [BotItem] {
        let list = store.bots
            .filter { $0.id != mainBot?.id }
            .sorted { ($0.lastAt ?? 0) > ($1.lastAt ?? 0) }
        return searchText.isEmpty ? list : list.filter { $0.name.localizedCaseInsensitiveContains(searchText) }
    }

    private var filteredRooms: [RoomItem] {
        let list = store.rooms.sorted { ($0.lastAt ?? 0) > ($1.lastAt ?? 0) }
        return searchText.isEmpty ? list : list.filter { $0.name.localizedCaseInsensitiveContains(searchText) }
    }

    private var filteredAgents: [AgentItem] {
        searchText.isEmpty ? store.agents : store.agents.filter { $0.name.localizedCaseInsensitiveContains(searchText) }
    }

    private var shortHostName: String {
        store.hostDisplayName
            .replacingOccurrences(of: ".local", with: "")
            .replacingOccurrences(of: " (SimTest)", with: "")
    }

    var body: some View {
        NavigationStack {
            List {
                if let err = store.bannerError, !isConnectingOrSyncing {
                    Section {
                        HStack(spacing: 10) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundStyle(.orange)
                            Text(err)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Spacer()
                            Button("重连") { store.reconnect() }
                                .font(.caption.bold())
                        }
                    }
                }

                // Pending approvals callout banner
                if !store.approvals.isEmpty {
                    Section {
                        HStack(spacing: 10) {
                            Image(systemName: "hand.raised.fill")
                                .foregroundStyle(.white)
                                .frame(width: 28, height: 28)
                                .background(Color.orange.gradient, in: RoundedRectangle(cornerRadius: 8))
                            VStack(alignment: .leading, spacing: 1) {
                                Text("\(store.approvals.count) 项待审批操作")
                                    .font(.subheadline.weight(.semibold))
                                Text("点击下方「审批」标签快速放行或拒绝")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                        }
                        .padding(.vertical, 2)
                    }
                }

                // Featured Main Bot Hero Tile (1:1 DS Bot centered Whale + Star + Role pill)
                if let main = mainBot, searchText.isEmpty || main.name.localizedCaseInsensitiveContains(searchText) {
                    Section {
                        let conv = ActiveConversation(
                            kind: .bot,
                            id: main.id,
                            sessionId: main.sessionId,
                            title: main.name,
                            subtitle: main.role,
                            colorHex: main.resolvedColor
                        )
                        NavigationLink(value: conv) {
                            VStack(spacing: 8) {
                                BotAvatarView(bot: main, size: 68, showMainStar: true, showWorkingDot: false)
                                Text(main.name)
                                    .font(.headline.weight(.semibold))
                                Text(main.role)
                                    .font(.caption.weight(.medium))
                                    .foregroundStyle(.secondary)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 3)
                                    .background(Color(.tertiarySystemFill), in: Capsule())
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                        }
                    }
                }

                if !otherBots.isEmpty {
                    Section("DS Bot 团队") {
                        ForEach(otherBots) { bot in
                            let conv = ActiveConversation(
                                kind: .bot,
                                id: bot.id,
                                sessionId: bot.sessionId,
                                title: bot.name,
                                subtitle: bot.role,
                                colorHex: bot.resolvedColor
                            )
                            NavigationLink(value: conv) {
                                HStack(spacing: 12) {
                                    BotAvatarView(bot: bot, size: 40, showWorkingDot: true)
                                    VStack(alignment: .leading, spacing: 2) {
                                        HStack(spacing: 5) {
                                            Text(bot.name)
                                                .font(.body.weight(.medium))
                                            if bot.isPrivate {
                                                Image(systemName: "lock.fill")
                                                    .font(.caption2)
                                                    .foregroundStyle(.secondary)
                                            }
                                            Spacer()
                                            if let ts = formatShortTime(bot.lastAt) {
                                                Text(ts)
                                                    .font(.caption2)
                                                    .foregroundStyle(.tertiary)
                                            }
                                        }
                                        Text(bot.isWorking ? "在做了..." : (bot.preview ?? bot.role))
                                            .font(.caption)
                                            .foregroundStyle(bot.isWorking ? Color(hex: 0x10B981) : .secondary)
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                    if store.hasUnread(id: bot.id, lastAt: bot.lastAt) {
                                        Circle()
                                            .fill(Color.dsAccent)
                                            .frame(width: 8, height: 8)
                                    }
                                }
                                .padding(.vertical, 3)
                            }
                        }
                    }
                }

                if !filteredRooms.isEmpty {
                    Section("群聊") {
                        ForEach(filteredRooms) { room in
                            let conv = ActiveConversation(
                                kind: .room,
                                id: room.id,
                                sessionId: room.sessionId,
                                title: room.name,
                                subtitle: "\(room.memberIds.count) 位成员",
                                colorHex: "violet"
                            )
                            NavigationLink(value: conv) {
                                HStack(spacing: 12) {
                                    RoomAvatarGridView(memberIds: room.memberIds, size: 40)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(room.name)
                                            .font(.body.weight(.medium))
                                        Text(room.preview ?? "\(room.memberIds.count) 位 Bot 成员")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                    if room.isWorking {
                                        ProgressView().controlSize(.small)
                                    } else if store.hasUnread(id: room.id, lastAt: room.lastAt) {
                                        Circle()
                                            .fill(Color.dsAccent)
                                            .frame(width: 8, height: 8)
                                    }
                                }
                                .padding(.vertical, 3)
                            }
                        }
                    }
                }

                if !filteredAgents.isEmpty {
                    Section("DSH Agent 会话") {
                        ForEach(filteredAgents) { agent in
                            let conv = ActiveConversation(
                                kind: .agent,
                                id: agent.id,
                                sessionId: agent.sessionId,
                                title: agent.name,
                                subtitle: agent.preset,
                                colorHex: "green"
                            )
                            NavigationLink(value: conv) {
                                HStack(spacing: 12) {
                                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                                        .fill(Color(dsColorName: "green").opacity(0.15))
                                        .frame(width: 38, height: 38)
                                        .overlay {
                                            Image(systemName: "terminal.fill")
                                                .font(.subheadline)
                                                .foregroundStyle(Color(dsColorName: "green"))
                                        }
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(agent.name)
                                            .font(.body.weight(.medium))
                                        Text(agent.preset)
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    if agent.isWorking {
                                        ProgressView().controlSize(.small)
                                    }
                                }
                            }
                        }
                    }
                }

                if store.bots.isEmpty && store.rooms.isEmpty && store.agents.isEmpty {
                    Section {
                        VStack(spacing: 10) {
                            if store.isConnected {
                                Text("暂无会话")
                                    .foregroundStyle(.secondary)
                            } else {
                                ProgressView()
                                Text(statusText)
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 32)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .searchable(text: $searchText, prompt: "搜索 Bot、群聊或 Agent")
            .refreshable {
                await store.refreshState(forceFull: true)
            }
            .navigationTitle("DS Bot")
            .navigationBarTitleDisplayMode(.large)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    statusPill
                }
            }
            .navigationDestination(for: ActiveConversation.self) { conv in
                ChatView(conversation: conv)
            }
        }
    }

    private func formatShortTime(_ ms: Double?) -> String? {
        guard let ms, ms > 0 else { return nil }
        let date = Date(timeIntervalSince1970: ms > 1e12 ? ms / 1000.0 : ms)
        let cal = Calendar.current
        let fmt = DateFormatter()
        if cal.isDateInToday(date) {
            fmt.dateFormat = "HH:mm"
        } else if cal.isDateInYesterday(date) {
            return "昨天"
        } else {
            fmt.dateFormat = "MM/dd"
        }
        return fmt.string(from: date)
    }

    private var statusText: String {
        switch store.connectionState {
        case .disconnected: return "离线"
        case .connecting: return "连接中"
        case .handshaking: return "握手中"
        case .connected: return "E2EE"
        case .failed: return "断开"
        }
    }

    private var isConnectingOrSyncing: Bool {
        if store.isSyncing { return true }
        switch store.connectionState {
        case .connecting, .handshaking: return true
        default: return false
        }
    }

    private var statusPill: some View {
        Button {
            if !store.isConnected {
                store.reconnect()
            } else {
                Task { await store.refreshState(forceFull: false) }
            }
        } label: {
            HStack(spacing: 5) {
                if isConnectingOrSyncing {
                    ProgressView()
                        .controlSize(.mini)
                    Text(store.connectionState == .handshaking ? "握手中" : "重连中")
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(.secondary)
                } else {
                    Circle()
                        .fill(store.isConnected ? Color.green : Color.orange)
                        .frame(width: 7, height: 7)
                    Image(systemName: "lock.fill")
                        .font(.system(size: 10, weight: .semibold))
                        .foregroundStyle(store.isConnected ? .primary : .secondary)
                }
            }
            .fixedSize()
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(statusText)
    }
}
