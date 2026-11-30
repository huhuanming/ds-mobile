import SwiftUI

struct BotDetailView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.dismiss) private var dismiss
    let bot: BotItem

    private var detail: BotRuntimeDetail {
        store.botDetails[bot.id] ?? BotRuntimeDetail()
    }

    var body: some View {
        NavigationStack {
            List {
                // Header card
                Section {
                    HStack(spacing: 14) {
                        BotAvatarView(bot: bot, size: 56)
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 6) {
                                Text(bot.name)
                                    .font(.title3.bold())
                                if bot.isMain {
                                    Text("Main")
                                        .font(.caption2.weight(.bold))
                                        .padding(.horizontal, 7)
                                        .padding(.vertical, 2)
                                        .background(Color.dsAccent.opacity(0.14), in: Capsule())
                                        .foregroundStyle(Color.dsAccent)
                                }
                                if bot.isPrivate {
                                    Label("私密", systemImage: "lock.fill")
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            Text(bot.role)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.vertical, 4)
                }

                // Model & Runtime info
                Section("配置信息") {
                    if let model = bot.model, !model.isEmpty {
                        LabeledContent("模型", value: model)
                    }
                    if let engine = bot.engine, !engine.isEmpty {
                        LabeledContent("本地引擎", value: engine)
                    }
                    if let workspace = bot.workspace, !workspace.isEmpty {
                        LabeledContent("工作目录") {
                            Text(workspace)
                                .font(.system(.caption, design: .monospaced))
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.trailing)
                        }
                    }
                    LabeledContent("Bot ID") {
                        Text(bot.id)
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                }

                // System instructions
                if let instructions = bot.instructions, !instructions.isEmpty {
                    Section("角色指令") {
                        Text(instructions)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .textSelection(.enabled)
                    }
                }

                // Memory & Token Usage (fetched live on demand)
                Section("记忆与用量") {
                    if detail.isLoading {
                        HStack {
                            ProgressView().controlSize(.small)
                            Text("正在从本机读取记忆与用量...")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    } else {
                        LabeledContent("记忆条目", value: "\(detail.memoryCount) 条")
                        if let summary = detail.memorySummary, !summary.isEmpty {
                            Text(summary)
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        }
                        if detail.tokens24h > 0 || detail.tokensTotal > 0 {
                            LabeledContent("24 小时 Token", value: formatTokens(detail.tokens24h))
                            LabeledContent("累计 Token", value: formatTokens(detail.tokensTotal))
                        }
                    }
                }
            }
            .navigationTitle("Bot 详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("完成") { dismiss() }
                }
            }
            .task {
                await store.loadBotDetail(botId: bot.id)
            }
        }
    }

    private func formatTokens(_ count: Int) -> String {
        if count >= 1_000_000 { return String(format: "%.2fM", Double(count) / 1_000_000.0) }
        if count >= 1_000 { return String(format: "%.1fK", Double(count) / 1_000.0) }
        return "\(count)"
    }
}
