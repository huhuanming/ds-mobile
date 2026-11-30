import SwiftUI

struct ApprovalsView: View {
    @EnvironmentObject private var store: AppStore

    var body: some View {
        NavigationStack {
            Group {
                if store.approvals.isEmpty {
                    ContentUnavailableView(
                        "暂无待审批操作",
                        systemImage: "checkmark.shield",
                        description: Text("当 Bot 或 DSH Agent 请求执行命令或敏感操作时，会实时推送到这里。")
                    )
                } else {
                    List {
                        ForEach(store.approvals) { item in
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    Label(item.title, systemImage: "exclamationmark.shield.fill")
                                        .font(.headline)
                                        .foregroundStyle(.orange)
                                    Spacer()
                                }
                                if !item.detail.isEmpty {
                                    Text(item.detail)
                                        .font(.system(.caption, design: .monospaced))
                                        .padding(10)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 8))
                                }
                                HStack(spacing: 12) {
                                    Button("拒绝", role: .destructive) {
                                        Task { await store.answerApproval(item, allow: false) }
                                    }
                                    .buttonStyle(.bordered)
                                    .frame(maxWidth: .infinity)

                                    Button("仅允许本次") {
                                        Task { await store.answerApproval(item, allow: true) }
                                    }
                                    .buttonStyle(.borderedProminent)
                                    .frame(maxWidth: .infinity)
                                }
                            }
                            .padding(.vertical, 6)
                        }
                    }
                    .listStyle(.insetGrouped)
                }
            }
            .navigationTitle("权限审批")
            .refreshable {
                await store.refreshState()
            }
        }
    }
}
