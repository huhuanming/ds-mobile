import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var store: AppStore
    @State private var editingRelayURL = ""
    @State private var editingLanURL = ""
    @State private var showUnpairConfirm = false

    var body: some View {
        NavigationStack {
            Form {
                Section("连接状态") {
                    LabeledContent("主机名称", value: store.hostDisplayName)
                    LabeledContent("当前通道", value: store.activeTransportLabel)
                    LabeledContent("加密协议", value: "Noise_IK_25519_ChaChaPoly_SHA256")
                    LabeledContent("当前状态") {
                        Text(statusLabel)
                            .foregroundStyle(store.isConnected ? .green : .orange)
                    }
                    Button("立即重连") {
                        store.reconnect()
                    }
                }

                Section("自建中继地址 (局域网优先 + 公网回落)") {
                    TextField("公网: wss://ds.yourdomain.com/v1/link", text: $editingRelayURL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .font(.system(.caption, design: .monospaced))

                    TextField("局域网(可选，默认自动): ws://Mac.local:8787/v1/link", text: $editingLanURL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .font(.system(.caption, design: .monospaced))

                    Button("保存并切换 Relay") {
                        store.updateServerURL(editingRelayURL, lanURL: editingLanURL)
                    }
                    .disabled(editingRelayURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }

                Section("设备身份指纹 (Keychain)") {
                    LabeledContent("本机 Device ID") {
                        Text(store.identity.deviceId)
                            .font(.system(.caption2, design: .monospaced))
                            .textSelection(.enabled)
                    }
                    if let host = store.pairedHost {
                        LabeledContent("Mac Device ID") {
                            Text(host.hostDeviceId)
                                .font(.system(.caption2, design: .monospaced))
                                .textSelection(.enabled)
                        }
                    }
                }

                Section("缓存与同步") {
                    LabeledContent("同步模式", value: "增量同步 (revision + liveKey)")
                    Button("清除本地缓存并重新同步") {
                        store.clearCache()
                    }
                }

                Section {
                    Button("解除配对", role: .destructive) {
                        showUnpairConfirm = true
                    }
                }
            }
            .navigationTitle("安全与连接")
            .onAppear {
                editingRelayURL = store.pairedHost?.serverURL ?? ""
                editingLanURL = store.pairedHost?.lanServerURL ?? ""
            }
            .confirmationDialog("确定要解除与当前 Mac 的配对吗？", isPresented: $showUnpairConfirm, titleVisibility: .visible) {
                Button("解除配对", role: .destructive) {
                    store.unpair()
                }
                Button("取消", role: .cancel) {}
            }
        }
    }

    private var statusLabel: String {
        switch store.connectionState {
        case .disconnected: return "未连接"
        case .connecting: return "连接中"
        case .handshaking: return "Noise 握手中"
        case .connected: return "已端到端加密连接"
        case .failed(let msg): return "失败：\(msg)"
        }
    }
}
