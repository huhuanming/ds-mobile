import Foundation
import UIKit

enum ConnectionState: Equatable {
    case disconnected
    case connecting
    case handshaking
    case connected(hostName: String)
    case failed(String)
}

/// Manages WebSocket connection to self-hosted Relay + Noise_IK E2EE tunnel + ds-bot RPC/Event demux.
actor RelayClient {
    private let identity: LocalDeviceIdentity
    private var host: PairedHostConfig

    private var session: URLSession?
    private var wsTask: URLSessionWebSocketTask?
    private var noise: NoiseIKInitiator?
    private let incomingCodec = SecureFragmentCodec()
    private let outgoingCodec = SecureFragmentCodec()

    private var connectionId: String?
    private var activeURL: String?
    private var sendCounter: Int = 0
    private var recvLastCounter: Int = -1
    private var isRunning = false
    private var receiveTask: Task<Void, Never>?
    private var pingTask: Task<Void, Never>?

    private var pendingRPCs: [String: CheckedContinuation<JSONValue, Error>] = [:]
    private var onStateChange: (@Sendable (ConnectionState) -> Void)?
    private var onEvent: (@Sendable (String, JSONValue) -> Void)?
    private var onPairingCompleted: (@Sendable (String) -> Void)?

    init(identity: LocalDeviceIdentity, host: PairedHostConfig) {
        self.identity = identity
        self.host = host
    }

    func setCallbacks(
        onStateChange: @escaping @Sendable (ConnectionState) -> Void,
        onEvent: @escaping @Sendable (String, JSONValue) -> Void,
        onPairingCompleted: @escaping @Sendable (String) -> Void
    ) {
        self.onStateChange = onStateChange
        self.onEvent = onEvent
        self.onPairingCompleted = onPairingCompleted
    }

    func updateHost(_ newHost: PairedHostConfig) {
        self.host = newHost
    }

    func connect(resolvedURL: String? = nil) {
        disconnect()
        isRunning = true
        onStateChange?(.connecting)

        let targetStr = resolvedURL ?? host.serverURL
        self.activeURL = targetStr
        guard let url = URL(string: targetStr) else {
            onStateChange?(.failed("无效的 Relay 地址"))
            return
        }

        let config = URLSessionConfiguration.default
        config.waitsForConnectivity = true
        let urlSession = URLSession(configuration: config)
        self.session = urlSession

        let task = urlSession.webSocketTask(with: url)
        self.wsTask = task
        task.resume()

        receiveTask = Task { [weak self] in
            guard let self else { return }
            await self.sendHello()
            await self.receiveLoop(task: task)
        }

        pingTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 20_000_000_000)
                guard !Task.isCancelled, let self else { break }
                await self.sendHeartbeatPing()
            }
        }
    }

    private func sendHeartbeatPing() async {
        guard isRunning, let wsTask else { return }
        wsTask.sendPing { [weak self] error in
            if let error, let self {
                Task { await self.handlePingFailure(error) }
            }
        }
        await sendControl(type: "ping", payload: ["ts": .number(Date().timeIntervalSince1970 * 1000)])
    }

    private func handlePingFailure(_ error: Error) {
        guard isRunning else { return }
        wsTask?.cancel(with: .goingAway, reason: nil)
        onStateChange?(.failed(error.localizedDescription))
    }

    func disconnect() {
        isRunning = false
        pingTask?.cancel()
        pingTask = nil
        receiveTask?.cancel()
        receiveTask = nil
        wsTask?.cancel(with: .normalClosure, reason: nil)
        wsTask = nil
        session?.invalidateAndCancel()
        session = nil
        noise?.destroy()
        noise = nil
        connectionId = nil
        sendCounter = 0
        recvLastCounter = -1
        incomingCodec.reset()
        outgoingCodec.reset()

        for (_, cont) in pendingRPCs {
            cont.resume(throwing: NSError(domain: "DSMobile", code: -1, userInfo: [NSLocalizedDescriptionKey: "连接已断开"]))
        }
        pendingRPCs.removeAll()
        onStateChange?(.disconnected)
    }

    /// Calls `ds-bot` RPC endpoint over the Noise_IK encrypted tunnel.
    func callBot(endpoint: String, payload: [String: JSONValue] = [:]) async throws -> JSONValue {
        guard let noise, noise.isComplete, let connectionId else {
            throw NoiseError.notReady
        }
        let reqId = UUID().uuidString
        let msg = SecureMessage(
            v: 1,
            id: reqId,
            type: "rpc.request",
            timestamp: Int64(Date().timeIntervalSince1970 * 1000),
            payload: [
                "method": .string("bot"),
                "params": .object([
                    "endpoint": .string(endpoint),
                    "payload": .object(payload),
                ]),
            ]
        )
        let plain = try JSONEncoder().encode(msg)
        return try await withCheckedThrowingContinuation { continuation in
            pendingRPCs[reqId] = continuation
            Task { [weak self] in
                guard let self else { return }
                do {
                    try await self.sendEncrypted(plain, connectionId: connectionId)
                } catch {
                    await self.failPendingRPC(id: reqId, error: error)
                }
            }
        }
    }

    private func failPendingRPC(id: String, error: Error) {
        if let cont = pendingRPCs.removeValue(forKey: id) {
            cont.resume(throwing: error)
        }
    }

    // MARK: - Control Frame Send / Receive

    private func sendControl(type: String, payload: [String: JSONValue]) async {
        guard let wsTask else { return }
        let frame = ControlFrame(
            v: 1,
            id: UUID().uuidString,
            type: type,
            timestamp: Int64(Date().timeIntervalSince1970 * 1000),
            payload: payload
        )
        guard let data = try? JSONEncoder().encode(frame),
              let text = String(data: data, encoding: .utf8) else { return }
        try? await wsTask.send(.string(text))
    }

    private func sendHello() async {
        await sendControl(type: "hello", payload: [
            "role": .string("client"),
            "deviceId": .string(identity.deviceId),
            "identityKey": .string(identity.publicKey),
            "accessToken": .string(identity.accessToken),
            "protocols": .array([.number(1)]),
            "capabilities": .array([.string("transport.relay")]),
        ])
    }

    private func sendEncrypted(_ plaintext: Data, connectionId: String) async throws {
        guard let noise, noise.isComplete else { throw NoiseError.notReady }
        for chunk in outgoingCodec.encode(plaintext) {
            let ct = try noise.encrypt(chunk)
            let counter = sendCounter
            sendCounter += 1
            await sendControl(type: "relay", payload: [
                "connectionId": .string(connectionId),
                "targetDeviceId": .string(host.hostDeviceId),
                "counter": .number(Double(counter)),
                "ciphertext": .string(Base64Url.encode(ct)),
            ])
        }
    }

    private func receiveLoop(task: URLSessionWebSocketTask) async {
        while isRunning && !Task.isCancelled {
            do {
                let message = try await task.receive()
                let text: String
                switch message {
                case .string(let str): text = str
                case .data(let data): text = String(data: data, encoding: .utf8) ?? ""
                @unknown default: continue
                }
                guard let data = text.data(using: .utf8),
                      let frame = try? JSONDecoder().decode(ControlFrame.self, from: data) else {
                    continue
                }
                try await handleControlFrame(frame)
            } catch {
                if isRunning {
                    onStateChange?(.failed(error.localizedDescription))
                }
                break
            }
        }
    }

    private func handleControlFrame(_ frame: ControlFrame) async throws {
        let p = frame.payload
        switch frame.type {
        case "hello.ack":
            await sendControl(type: "connect.request", payload: [
                "hostDeviceId": .string(host.hostDeviceId),
            ])

        case "ping":
            await sendControl(type: "pong", payload: p)

        case "connect.accepted":
            guard let cid = p["connectionId"]?.stringValue else { return }
            self.connectionId = cid
            onStateChange?(.handshaking)

            let prologue = try NoiseIKInitiator.makePrologue(
                connectionId: cid,
                hostDeviceId: host.hostDeviceId,
                clientDeviceId: identity.deviceId
            )
            let session = try NoiseIKInitiator(
                localPrivateKeyBase64Url: identity.privateKey,
                remotePublicKeyBase64Url: host.hostPublicKey,
                prologue: prologue
            )
            self.noise = session

            let deviceName = await MainActor.run { UIDevice.current.name }
            var helloObj: [String: String] = ["name": String(deviceName.prefix(64))]
            if let code = host.pendingPairingCode, !code.isEmpty {
                helloObj["pairingCode"] = code
            }
            let helloBytes = try JSONEncoder().encode(helloObj)
            let hs1 = try session.writeHandshakeMessage1(payload: helloBytes)

            await sendControl(type: "secure.handshake", payload: [
                "connectionId": .string(cid),
                "targetDeviceId": .string(host.hostDeviceId),
                "step": .number(1),
                "data": .string(Base64Url.encode(hs1)),
            ])

        case "connect.rejected", "error":
            let code = p["code"]?.stringValue ?? "ERROR"
            let msg = p["message"]?.stringValue ?? code
            onStateChange?(.failed("\(code): \(msg)"))
            wsTask?.cancel(with: .goingAway, reason: nil)

        case "secure.handshake":
            guard p["step"]?.intValue == 2,
                  let dataStr = p["data"]?.stringValue,
                  let noise else { return }
            let raw = try Base64Url.decode(dataStr)
            let hostHelloData = try noise.readHandshakeMessage2(raw)
            let hostHello = (try? JSONDecoder().decode([String: String].self, from: hostHelloData)) ?? [:]
            let resolvedName = hostHello["name"] ?? host.hostName
            host.hostName = resolvedName
            host.pendingPairingCode = nil
            onPairingCompleted?(resolvedName)
            onStateChange?(.connected(hostName: resolvedName))

        case "relay":
            guard let noise, noise.isComplete,
                  let counter = p["counter"]?.intValue,
                  counter > recvLastCounter,
                  let ctStr = p["ciphertext"]?.stringValue else { return }
            recvLastCounter = counter
            let ct = try Base64Url.decode(ctStr)
            let chunk = try noise.decrypt(ct)
            guard let fullData = incomingCodec.decode(chunk) else { return }
            guard let msg = try? JSONDecoder().decode(SecureMessage.self, from: fullData) else { return }
            handleSecureMessage(msg)

        default:
            break
        }
    }

    private func handleSecureMessage(_ msg: SecureMessage) {
        switch msg.type {
        case "rpc.response":
            guard let reqId = msg.payload["requestId"]?.stringValue,
                  let cont = pendingRPCs.removeValue(forKey: reqId) else { return }
            cont.resume(returning: msg.payload["result"] ?? .null)

        case "rpc.error":
            guard let reqId = msg.payload["requestId"]?.stringValue,
                  let cont = pendingRPCs.removeValue(forKey: reqId) else { return }
            let text = msg.payload["message"]?.stringValue ?? msg.payload["code"]?.stringValue ?? "RPC error"
            cont.resume(throwing: NSError(domain: "DSMobile.RPC", code: -2, userInfo: [NSLocalizedDescriptionKey: text]))

        case "event":
            if let name = msg.payload["event"]?.stringValue {
                onEvent?(name, msg.payload["data"] ?? .null)
            }

        default:
            break
        }
    }
}
