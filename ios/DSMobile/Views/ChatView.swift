import SwiftUI

struct ChatView: View {
    @EnvironmentObject private var store: AppStore
    let conversation: ActiveConversation

    @AppStorage("chat.layout.flat") private var flatLayout = false
    @State private var draft = ""
    @State private var showBotDetail = false
    @FocusState private var composerFocused: Bool

    private var activeBot: BotItem? {
        guard conversation.kind == .bot else { return nil }
        return store.bots.first { $0.id == conversation.id }
    }

    private var isWorking: Bool {
        switch conversation.kind {
        case .bot: return store.bots.first { $0.id == conversation.id }?.isWorking ?? false
        case .room: return store.rooms.first { $0.id == conversation.id }?.isWorking ?? false
        case .agent: return store.agents.first { $0.id == conversation.id }?.isWorking ?? false
        }
    }

    private var relatedApprovals: [ApprovalItem] {
        store.approvals.filter {
            $0.botId == conversation.id || $0.sessionId == conversation.sessionId
        }
    }

    private var isReconnectingBanner: String? {
        if store.isSyncing { return "正在同步最新消息..." }
        switch store.connectionState {
        case .connecting: return "正在重连 Relay..."
        case .handshaking: return "Noise_IK 加密握手中..."
        case .failed: return "连接已断开，正在自动重连..."
        default: return nil
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            // Reconnecting / syncing banner
            if let banner = isReconnectingBanner {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.mini)
                    Text(banner)
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(.secondary)
                    Spacer()
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                .background(Color(.secondarySystemBackground))
            }

            // DS Bot Header Island (working status + quick stop)
            if isWorking || store.isStreaming {
                HStack(spacing: 10) {
                    ProgressView().controlSize(.small)
                    Text("\(conversation.title) 正在思考与执行...")
                        .font(.caption.weight(.medium))
                    Spacer()
                    Button("停止") {
                        Task { await store.stopCurrentWork() }
                    }
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.red)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.ultraThinMaterial, in: Capsule())
                .overlay(Capsule().stroke(Color.dsAccent.opacity(0.25), lineWidth: 0.75))
                .padding(.horizontal, 14)
                .padding(.top, 8)
                .padding(.bottom, 4)
            }

            // Inline approvals banner
            if !relatedApprovals.isEmpty {
                VStack(spacing: 8) {
                    ForEach(relatedApprovals) { approval in
                        HStack(spacing: 10) {
                            Image(systemName: "hand.raised.fill")
                                .foregroundStyle(.orange)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(approval.title)
                                    .font(.caption.bold())
                                if !approval.detail.isEmpty {
                                    Text(approval.detail)
                                        .font(.system(.caption2, design: .monospaced))
                                        .foregroundStyle(.secondary)
                                        .lineLimit(2)
                                }
                            }
                            Spacer()
                            Button("拒绝") {
                                Task { await store.answerApproval(approval, allow: false) }
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                            .tint(.red)

                            Button("允许") {
                                Task { await store.answerApproval(approval, allow: true) }
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)
                        }
                        .padding(10)
                        .background(Color.orange.opacity(0.10), in: RoundedRectangle(cornerRadius: 12))
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
            }

            // Messages list
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: flatLayout ? 16 : 12) {
                        if store.hasMoreMessages {
                            Button {
                                Task { await store.loadEarlierMessages() }
                            } label: {
                                if store.isLoadingEarlier {
                                    ProgressView().controlSize(.small)
                                } else {
                                    Text("加载更早消息")
                                        .font(.caption.weight(.medium))
                                        .foregroundStyle(Color.dsAccent)
                                }
                            }
                            .padding(.vertical, 6)
                        }

                        if store.isLoadingMessages && store.messages.isEmpty {
                            ProgressView("加载对话中...")
                                .padding(.top, 40)
                        } else if store.messages.isEmpty {
                            VStack(spacing: 12) {
                                if let bot = activeBot {
                                    BotAvatarView(bot: bot, size: 68, showMainStar: true)
                                } else {
                                    Circle()
                                        .fill(Color.dsAvatarGradient(for: conversation.colorHex))
                                        .frame(width: 56, height: 56)
                                        .overlay {
                                            Text(String(conversation.title.prefix(1)))
                                                .font(.title2.bold())
                                                .foregroundStyle(.white)
                                        }
                                }
                                Text(conversation.title)
                                    .font(.headline)
                                Text(conversation.subtitle)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            .padding(.top, 60)
                        } else {
                            ForEach(store.messages) { msg in
                                MessageRowView(
                                    message: msg,
                                    defaultColor: conversation.colorHex,
                                    defaultBotName: conversation.title,
                                    flatLayout: flatLayout
                                )
                                .id(msg.id)
                            }

                            // Live streaming reply bubble (token-by-token)
                            if store.isStreaming && !store.streamingText.isEmpty {
                                MessageRowView(
                                    message: ChatMessageItem(
                                        id: "streaming-live",
                                        kind: "bot",
                                        senderName: conversation.title,
                                        senderColor: conversation.colorHex,
                                        text: store.streamingText + " ▍",
                                        thinking: nil,
                                        thinkingMs: nil,
                                        steps: [],
                                        timestamp: Date(),
                                        isEvent: false
                                    ),
                                    defaultColor: conversation.colorHex,
                                    defaultBotName: conversation.title,
                                    flatLayout: flatLayout
                                )
                                .id("streaming-live")
                            }
                        }

                        Color.clear
                            .frame(height: 1)
                            .id("chat-bottom")
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 12)
                }
                .defaultScrollAnchor(.bottom)
                .onAppear {
                    DispatchQueue.main.async {
                        proxy.scrollTo("chat-bottom", anchor: .bottom)
                    }
                }
                .onChange(of: store.messages.last?.id) { _, _ in
                    withAnimation(.easeOut(duration: 0.18)) {
                        proxy.scrollTo("chat-bottom", anchor: .bottom)
                    }
                }
                .onChange(of: store.isLoadingMessages) { _, loading in
                    if !loading {
                        DispatchQueue.main.async {
                            proxy.scrollTo("chat-bottom", anchor: .bottom)
                        }
                    }
                }
                .onChange(of: store.streamingText) { _, newText in
                    if !newText.isEmpty {
                        proxy.scrollTo("chat-bottom", anchor: .bottom)
                    }
                }
            }

            Divider()

            // DS Bot Floating Composer Bar
            HStack(alignment: .bottom, spacing: 10) {
                TextField("给 \(conversation.title) 发消息...", text: $draft, axis: .vertical)
                    .lineLimit(1...5)
                    .focused($composerFocused)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 20, style: .continuous))

                if isWorking {
                    Button {
                        Task { await store.stopCurrentWork() }
                    } label: {
                        Image(systemName: "stop.circle.fill")
                            .font(.system(size: 32))
                            .foregroundStyle(.red)
                    }
                } else {
                    Button {
                        let text = draft
                        draft = ""
                        Task { await store.sendMessage(text) }
                    } label: {
                        Image(systemName: "arrow.up.circle.fill")
                            .font(.system(size: 32))
                            .foregroundStyle(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? Color(.tertiaryLabel) : Color.dsAccent)
                    }
                    .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || store.isSending)
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(Color(.systemBackground))
        }
        .navigationTitle(conversation.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if activeBot != nil {
                    Button {
                        showBotDetail = true
                    } label: {
                        Image(systemName: "info.circle")
                    }
                }
                Menu {
                    Button {
                        flatLayout.toggle()
                    } label: {
                        Label(flatLayout ? "切换气泡布局" : "切换扁平布局", systemImage: flatLayout ? "bubble.left.and.bubble.right" : "text.alignleft")
                    }
                    Button {
                        Task { await store.loadMessages(for: conversation, silent: false) }
                    } label: {
                        Label("刷新对话", systemImage: "arrow.clockwise")
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
            }
        }
        .sheet(isPresented: $showBotDetail) {
            if let bot = activeBot {
                BotDetailView(bot: bot)
            }
        }
        .onAppear {
            store.openConversation(conversation)
        }
        .onDisappear {
            store.closeConversation()
        }
    }
}

private struct MessageRowView: View {
    let message: ChatMessageItem
    let defaultColor: String
    let defaultBotName: String
    let flatLayout: Bool

    @State private var showThinking = false
    @State private var showSteps = false
    @State private var expandEvent = false

    private var isLongEvent: Bool {
        message.text.count > 44 || message.text.contains("\n")
    }

    var body: some View {
        if message.isEvent {
            if isLongEvent {
                VStack(alignment: .leading, spacing: 6) {
                    Button {
                        withAnimation(.easeInOut(duration: 0.18)) { expandEvent.toggle() }
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "clock.arrow.circlepath")
                                .font(.caption2)
                            Text(message.text.components(separatedBy: .newlines).first ?? message.text)
                                .font(.caption2.weight(.medium))
                                .lineLimit(1)
                            Spacer(minLength: 4)
                            Image(systemName: expandEvent ? "chevron.up" : "chevron.down")
                                .font(.system(size: 10, weight: .semibold))
                        }
                        .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)

                    if expandEvent {
                        Text(message.text)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .textSelection(.enabled)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            } else {
                Text(message.text)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 5)
                    .background(Color(.tertiarySystemFill), in: Capsule())
                    .frame(maxWidth: .infinity)
            }
        } else if message.kind == "user" {
            HStack {
                Spacer(minLength: 48)
                Text(message.text)
                    .font(.body)
                    .foregroundStyle(.white)
                    .textSelection(.enabled)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(Color.dsAccent, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            }
        } else {
            HStack(alignment: .top, spacing: 10) {
                if flatLayout {
                    Circle()
                        .fill(Color.dsAvatarGradient(for: message.senderColor ?? defaultColor))
                        .frame(width: 28, height: 28)
                        .overlay {
                            Text(String((message.senderName ?? defaultBotName).prefix(1)))
                                .font(.caption.bold())
                                .foregroundStyle(.white)
                        }
                        .padding(.top, 2)
                }

                VStack(alignment: .leading, spacing: 6) {
                    if let name = message.senderName, !name.isEmpty {
                        Text(name)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(Color(dsColorName: message.senderColor ?? defaultColor))
                    }

                    // Collapsible Thinking block (DS Bot style)
                    if let thinking = message.thinking, !thinking.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Button {
                                withAnimation(.easeInOut(duration: 0.18)) { showThinking.toggle() }
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: "brain.head.profile")
                                        .font(.caption2)
                                    Text(thinkingLabel)
                                        .font(.caption.weight(.medium))
                                    Image(systemName: showThinking ? "chevron.up" : "chevron.down")
                                        .font(.caption2)
                                }
                                .foregroundStyle(.secondary)
                            }
                            .buttonStyle(.plain)

                            if showThinking {
                                Text(thinking)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .padding(10)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10))
                            }
                        }
                    }

                    // Collapsible Tool Steps pills
                    if !message.steps.isEmpty {
                        VStack(alignment: .leading, spacing: 4) {
                            Button {
                                withAnimation(.easeInOut(duration: 0.18)) { showSteps.toggle() }
                            } label: {
                                HStack(spacing: 5) {
                                    Image(systemName: "wrench.and.screwdriver.fill")
                                        .font(.caption2)
                                    Text("调用了 \(message.steps.count) 个工具步骤")
                                        .font(.caption.weight(.medium))
                                    Image(systemName: showSteps ? "chevron.up" : "chevron.down")
                                        .font(.caption2)
                                }
                                .foregroundStyle(Color.dsAccent)
                            }
                            .buttonStyle(.plain)

                            if showSteps {
                                ForEach(message.steps) { step in
                                    HStack(spacing: 6) {
                                        Image(systemName: step.status == "error" ? "xmark.circle.fill" : "checkmark.circle.fill")
                                            .font(.caption2)
                                            .foregroundStyle(step.status == "error" ? .red : .green)
                                        Text(step.name)
                                            .font(.system(.caption2, design: .monospaced).weight(.semibold))
                                        if !step.summary.isEmpty {
                                            Text(step.summary)
                                                .font(.caption2)
                                                .foregroundStyle(.secondary)
                                                .lineLimit(1)
                                        }
                                    }
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 4)
                                    .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 8))
                                }
                            }
                        }
                    }

                    // Main Markdown body
                    Group {
                        if flatLayout {
                            MarkdownMessageView(text: message.text)
                        } else {
                            MarkdownMessageView(text: message.text)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 10)
                                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                        }
                    }
                }
                Spacer(minLength: flatLayout ? 8 : 28)
            }
        }
    }

    private var thinkingLabel: String {
        if let ms = message.thinkingMs, ms > 0 {
            let secs = Double(ms) / 1000.0
            return String(format: "思考过程 (%.1fs)", secs)
        }
        return "思考过程"
    }
}
