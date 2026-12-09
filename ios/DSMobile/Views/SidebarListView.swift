import SwiftUI
import UIKit

struct SidebarListView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @State private var searchText = ""
    @State private var selection: ActiveConversation.Route?
    @State private var columnVisibility: NavigationSplitViewVisibility = .all
    @State private var compactColumn: NavigationSplitViewColumn = .sidebar

    private var usesSplitNavigation: Bool {
        #if targetEnvironment(macCatalyst)
        true
        #else
        UIDevice.current.userInterfaceIdiom == .pad
        #endif
    }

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

    var body: some View {
        if usesSplitNavigation {
            #if targetEnvironment(macCatalyst)
            GeometryReader { geometry in
                // Catalyst's scaled iPad idiom makes 1,100 layout points about 840 Mac window points.
                splitNavigation(narrowMacWindow: geometry.size.width < 1100)
            }
            #else
            splitNavigation(narrowMacWindow: false)
            #endif
        } else {
            NavigationStack {
                conversationList(selection: nil)
                    .listStyle(.insetGrouped)
                    .searchable(text: $searchText, prompt: "搜索 Bot、群聊或 Agent")
                    .navigationBarTitleDisplayMode(.large)
                    .navigationDestination(for: ActiveConversation.self) { conversation in
                        ChatView(conversation: conversation)
                    }
            }
        }
    }

    private func splitNavigation(narrowMacWindow: Bool) -> some View {
        NavigationSplitView(columnVisibility: $columnVisibility, preferredCompactColumn: $compactColumn) {
            conversationList(selection: $selection)
                .listStyle(.sidebar)
                .searchable(text: $searchText, placement: .sidebar, prompt: "搜索 Bot、群聊或 Agent")
                .navigationBarTitleDisplayMode(.inline)
                .navigationSplitViewColumnWidth(min: 260, ideal: 310, max: 390)
        } detail: {
            if let conversation = selectedConversation {
                ChatView(conversation: conversation, hidesTabBar: horizontalSizeClass == .compact)
                    .id(conversation.route)
                    .toolbar {
                        if narrowMacWindow {
                            ToolbarItem(placement: .topBarLeading) {
                                Button {
                                    selection = nil
                                } label: {
                                    Label("会话列表", systemImage: "chevron.left")
                                }
                            }
                        }
                    }
            } else if narrowMacWindow {
                conversationList(selection: nil, onSelect: { selection = $0 })
                    .listStyle(.insetGrouped)
                    .searchable(text: $searchText, prompt: "搜索 Bot、群聊或 Agent")
                    .navigationBarTitleDisplayMode(.inline)
            } else {
                ContentUnavailableView("选择会话", systemImage: "bubble.left.and.bubble.right")
            }
        }
        .navigationSplitViewStyle(.balanced)
        .onChange(of: narrowMacWindow, initial: true) { _, narrow in
            columnVisibility = narrow ? .detailOnly : .all
        }
    }

    private func conversationList(
        selection: Binding<ActiveConversation.Route?>?, onSelect: ((ActiveConversation.Route) -> Void)? = nil
    ) -> some View {
        List(selection: selection) {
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
                            Text("打开「审批」快速放行或拒绝")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                    }
                    .padding(.vertical, 2)
                }
            }

            if let main = mainBot, searchText.isEmpty || main.name.localizedCaseInsensitiveContains(searchText) {
                Section {
                    conversationLink(conversation(for: main), onSelect: onSelect) {
                        if usesSplitNavigation {
                            botRow(main)
                        } else {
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
            }

            if !otherBots.isEmpty {
                Section("DS Bot 团队") {
                    ForEach(otherBots) { bot in
                        conversationLink(conversation(for: bot), onSelect: onSelect) {
                            botRow(bot)
                        }
                    }
                }
            }

            if !filteredRooms.isEmpty {
                Section("群聊") {
                    ForEach(filteredRooms) { room in
                        conversationLink(conversation(for: room), onSelect: onSelect) {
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
                        conversationLink(conversation(for: agent), onSelect: onSelect) {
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
        .refreshable {
            await store.refreshState(forceFull: true)
        }
        .navigationTitle("DS Bot")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                statusPill
            }
        }
    }

    private var selectedConversation: ActiveConversation? {
        guard let selection else { return nil }
        switch selection.kind {
        case .bot:
            return store.bots.first { $0.id == selection.id && $0.sessionId == selection.sessionId }.map(conversation(for:))
        case .room:
            return store.rooms.first { $0.id == selection.id && $0.sessionId == selection.sessionId }.map(conversation(for:))
        case .agent:
            return store.agents.first { $0.id == selection.id && $0.sessionId == selection.sessionId }.map(conversation(for:))
        }
    }

    @ViewBuilder
    private func conversationLink<Label: View>(
        _ conversation: ActiveConversation, onSelect: ((ActiveConversation.Route) -> Void)?, @ViewBuilder label: () -> Label
    ) -> some View {
        if let onSelect {
            Button {
                onSelect(conversation.route)
            } label: {
                label().frame(maxWidth: .infinity, alignment: .leading)
            }
            .buttonStyle(.plain)
        } else if usesSplitNavigation {
            NavigationLink(value: conversation.route, label: label)
        } else {
            NavigationLink(value: conversation, label: label)
        }
    }

    private func conversation(for bot: BotItem) -> ActiveConversation {
        ActiveConversation(kind: .bot, id: bot.id, sessionId: bot.sessionId, title: bot.name,
                           subtitle: bot.role, colorHex: bot.resolvedColor)
    }

    private func conversation(for room: RoomItem) -> ActiveConversation {
        ActiveConversation(kind: .room, id: room.id, sessionId: room.sessionId, title: room.name,
                           subtitle: "\(room.memberIds.count) 位成员", colorHex: "violet")
    }

    private func conversation(for agent: AgentItem) -> ActiveConversation {
        ActiveConversation(kind: .agent, id: agent.id, sessionId: agent.sessionId, title: agent.name,
                           subtitle: agent.preset, colorHex: "green")
    }

    private func botRow(_ bot: BotItem) -> some View {
        HStack(spacing: 12) {
            BotAvatarView(bot: bot, size: 40, showMainStar: bot.isMain, showWorkingDot: true)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 5) {
                    Text(bot.name)
                        .font(.body.weight(.medium))
                        .lineLimit(1)
                    if bot.isPrivate {
                        Image(systemName: "lock.fill")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    if let time = formatShortTime(bot.lastAt) {
                        Text(time)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                }
                Text(bot.isWorking ? "在做了..." : (bot.preview ?? bot.role))
                    .font(.caption)
                    .foregroundStyle(bot.isWorking ? Color(hex: 0x10B981) : .secondary)
                    .lineLimit(1)
            }
            if store.hasUnread(id: bot.id, lastAt: bot.lastAt) {
                Circle()
                    .fill(Color.dsAccent)
                    .frame(width: 8, height: 8)
            }
        }
        .padding(.vertical, 3)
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
