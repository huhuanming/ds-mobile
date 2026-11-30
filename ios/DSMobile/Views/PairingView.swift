import SwiftUI

struct PairingView: View {
    @EnvironmentObject private var store: AppStore
    @State private var manualURI = ""
    @State private var customRelayURL = ""
    @State private var showScanner = false
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 24) {
                    // Header branding
                    VStack(spacing: 12) {
                        ZStack {
                            RoundedRectangle(cornerRadius: 22, style: .continuous)
                                .fill(Color.dsAccent.gradient)
                                .frame(width: 72, height: 72)
                            Image(systemName: "lock.shield.fill")
                                .font(.system(size: 34))
                                .foregroundStyle(.white)
                        }
                        Text("DS Mobile")
                            .font(.largeTitle.bold())
                        Text("零信任端到端加密 · 直连你的本机 DSH & DS Bot")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                    }
                    .padding(.top, 24)

                    // Security guarantees card
                    VStack(alignment: .leading, spacing: 10) {
                        Label("Noise_IK 端到端加密，私钥仅存本机 Keychain", systemImage: "key.fill")
                        Label("自建本机 Relay + Cloudflare Tunnel，无第三方云", systemImage: "network.badge.shield.half.filled")
                        Label("中继仅转发密文，被攻破也无法控机或窃密", systemImage: "checkmark.seal.fill")
                    }
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(16)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))

                    // Scan QR button
                    Button {
                        showScanner = true
                    } label: {
                        Label("扫描电脑端 DS Bot 配对二维码", systemImage: "qrcode.viewfinder")
                            .font(.headline)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 14)
                    }
                    .buttonStyle(.borderedProminent)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))

                    // Manual URI fallback
                    VStack(alignment: .leading, spacing: 12) {
                        Text("或手动粘贴配对链接")
                            .font(.subheadline.weight(.medium))

                        TextField("dsbot://pair?v=1&server=...", text: $manualURI, axis: .vertical)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .font(.system(.caption, design: .monospaced))
                            .padding(12)
                            .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 12))

                        TextField("可选：覆盖 Relay 地址 (如 wss://ds.yourdomain.com/v1/link)", text: $customRelayURL)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                            .font(.system(.caption, design: .monospaced))
                            .padding(12)
                            .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 12))

                        if let errorMessage {
                            Text(errorMessage)
                                .font(.footnote)
                                .foregroundStyle(.red)
                        }

                        Button("连接并配对") {
                            submitPairing(manualURI)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .buttonStyle(.bordered)
                        .disabled(manualURI.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    .padding(16)
                    .background(Color(.systemBackground), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .stroke(Color(.separator).opacity(0.4), lineWidth: 0.5)
                    )

                    Text("在电脑端 DeepSeek Harness → 设置 → Connect → Phone 中开启手机访问并生成二维码")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 32)
            }
            .background(Color(.systemGroupedBackground))
            .navigationBarHidden(true)
            .sheet(isPresented: $showScanner) {
                QRScannerView { scanned in
                    showScanner = false
                    manualURI = scanned
                    submitPairing(scanned)
                }
            }
        }
    }

    private func submitPairing(_ uri: String) {
        errorMessage = nil
        do {
            try store.pair(withRawURI: uri, customServerOverride: customRelayURL)
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
