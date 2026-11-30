import CryptoKit
import Foundation

enum NoiseError: LocalizedError {
    case invalidKey(String)
    case handshakeOrder(String)
    case notReady
    case destroyed
    case decryptionFailed
    case nonceOverflow
    case invalidPrologue

    var errorDescription: String? {
        switch self {
        case .invalidKey(let msg): return "Invalid key: \(msg)"
        case .handshakeOrder(let msg): return "Noise handshake error: \(msg)"
        case .notReady: return "Noise transport is not ready"
        case .destroyed: return "Noise session is closed"
        case .decryptionFailed: return "Noise decryption failed"
        case .nonceOverflow: return "Noise nonce exhausted"
        case .invalidPrologue: return "Invalid Noise prologue"
        }
    }
}

/// Exact Noise_IK_25519_ChaChaPoly_SHA256 initiator matching ds-bot/link.js.
final class NoiseIKInitiator {
    static let protocolName = "Noise_IK_25519_ChaChaPoly_SHA256"

    private final class CipherState {
        private var key: SymmetricKey?
        private var nonce: UInt64 = 0

        var hasKey: Bool { key != nil }

        func initializeKey(_ rawKey: Data) {
            self.key = SymmetricKey(data: rawKey)
            self.nonce = 0
        }

        private func makeNonce() throws -> ChaChaPoly.Nonce {
            guard nonce < UInt64.max else { throw NoiseError.nonceOverflow }
            var bytes = Data(count: 12)
            var le = nonce.littleEndian
            withUnsafeBytes(of: &le) { src in
                bytes.replaceSubrange(4..<12, with: src)
            }
            nonce += 1
            return try ChaChaPoly.Nonce(data: bytes)
        }

        func encryptWithAd(_ ad: Data, plaintext: Data) throws -> Data {
            guard let key else { return plaintext }
            let n = try makeNonce()
            let sealed = try ChaChaPoly.seal(plaintext, using: key, nonce: n, authenticating: ad)
            var out = Data(capacity: sealed.ciphertext.count + sealed.tag.count)
            out.append(sealed.ciphertext)
            out.append(sealed.tag)
            return out
        }

        func decryptWithAd(_ ad: Data, ciphertext: Data) throws -> Data {
            guard let key else { return ciphertext }
            guard ciphertext.count >= 16 else { throw NoiseError.decryptionFailed }
            let n = try makeNonce()
            let ct = ciphertext.prefix(ciphertext.count - 16)
            let tag = ciphertext.suffix(16)
            let box = try ChaChaPoly.SealedBox(nonce: n, ciphertext: ct, tag: tag)
            do {
                return try ChaChaPoly.open(box, using: key, authenticating: ad)
            } catch {
                throw NoiseError.decryptionFailed
            }
        }
    }

    private let localStatic: Curve25519.KeyAgreement.PrivateKey
    private let remoteStatic: Curve25519.KeyAgreement.PublicKey
    private var ephemeral: Curve25519.KeyAgreement.PrivateKey?

    private var h: Data
    private var ck: Data
    private let hsCipher = CipherState()

    private var sendCipher: CipherState?
    private var recvCipher: CipherState?
    private var step = 0
    private var isDestroyed = false

    var isComplete: Bool { sendCipher != nil && recvCipher != nil && !isDestroyed }

    static func makePrologue(connectionId: String, hostDeviceId: String, clientDeviceId: String) throws -> Data {
        for v in [connectionId, hostDeviceId, clientDeviceId] {
            if v.isEmpty || v.contains("\0") { throw NoiseError.invalidPrologue }
        }
        return Data("DS-BOT-LINK\0v=1\0connection=\(connectionId)\0host=\(hostDeviceId)\0client=\(clientDeviceId)".utf8)
    }

    init(
        localPrivateKeyBase64Url: String,
        remotePublicKeyBase64Url: String,
        prologue: Data
    ) throws {
        let privBytes = try Base64Url.decode(localPrivateKeyBase64Url)
        let remBytes = try Base64Url.decode(remotePublicKeyBase64Url)
        guard privBytes.count == 32, remBytes.count == 32 else {
            throw NoiseError.invalidKey("X25519 keys must be 32 bytes")
        }
        self.localStatic = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privBytes)
        self.remoteStatic = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: remBytes)

        // Noise_IK_25519_ChaChaPoly_SHA256 is 32 bytes -> h = protocolName, ck = h
        let nameData = Data(Self.protocolName.utf8)
        if nameData.count <= 32 {
            var padded = Data(count: 32)
            padded.replaceSubrange(0..<nameData.count, with: nameData)
            self.h = padded
        } else {
            self.h = Data(SHA256.hash(data: nameData))
        }
        self.ck = self.h

        // MixHash(prologue)
        mixHash(prologue)
        // IK pre-message: <- s  => MixHash(rs)
        mixHash(remoteStatic.rawRepresentation)
    }

    /// Handshake message 1: -> e, es, s, ss
    func writeHandshakeMessage1(payload: Data) throws -> Data {
        guard !isDestroyed else { throw NoiseError.destroyed }
        guard step == 0 else { throw NoiseError.handshakeOrder("Message 1 already sent") }

        let e = Curve25519.KeyAgreement.PrivateKey()
        self.ephemeral = e

        var out = Data()
        // e
        let ePub = e.publicKey.rawRepresentation
        out.append(ePub)
        mixHash(ePub)

        // es = DH(e, rs)
        try mixKey(dh(privateKey: e, publicKey: remoteStatic))

        // s = EncryptAndHash(s.pub)
        let encS = try encryptAndHash(localStatic.publicKey.rawRepresentation)
        out.append(encS)

        // ss = DH(s, rs)
        try mixKey(dh(privateKey: localStatic, publicKey: remoteStatic))

        // payload
        let encPayload = try encryptAndHash(payload)
        out.append(encPayload)

        step = 1
        return out
    }

    /// Handshake message 2: <- e, ee, se
    func readHandshakeMessage2(_ message: Data) throws -> Data {
        guard !isDestroyed else { throw NoiseError.destroyed }
        guard step == 1, let e = self.ephemeral else {
            throw NoiseError.handshakeOrder("Unexpected handshake message 2")
        }
        guard message.count >= 32 else {
            throw NoiseError.handshakeOrder("Handshake message 2 too short")
        }

        // re
        let reBytes = message.prefix(32)
        let re = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: reBytes)
        mixHash(reBytes)

        // ee = DH(e, re)
        try mixKey(dh(privateKey: e, publicKey: re))

        // se = DH(s, re)
        try mixKey(dh(privateKey: localStatic, publicKey: re))

        // payload
        let remaining = message.dropFirst(32)
        let payload = try decryptAndHash(Data(remaining))

        // Split()
        let (k1, k2) = hkdf2(chainingKey: ck, inputKeyMaterial: Data())
        let c1 = CipherState()
        c1.initializeKey(k1)
        let c2 = CipherState()
        c2.initializeKey(k2)
        self.sendCipher = c1
        self.recvCipher = c2
        self.ephemeral = nil
        step = 2

        return payload
    }

    func encrypt(_ plaintext: Data) throws -> Data {
        guard !isDestroyed else { throw NoiseError.destroyed }
        guard let sendCipher else { throw NoiseError.notReady }
        return try sendCipher.encryptWithAd(Data(), plaintext: plaintext)
    }

    func decrypt(_ ciphertext: Data) throws -> Data {
        guard !isDestroyed else { throw NoiseError.destroyed }
        guard let recvCipher else { throw NoiseError.notReady }
        return try recvCipher.decryptWithAd(Data(), ciphertext: ciphertext)
    }

    func destroy() {
        isDestroyed = true
        sendCipher = nil
        recvCipher = nil
        ephemeral = nil
    }

    // MARK: - SymmetricState primitives

    private func mixHash(_ data: Data) {
        var combined = Data(capacity: h.count + data.count)
        combined.append(h)
        combined.append(data)
        h = Data(SHA256.hash(data: combined))
    }

    private func mixKey(_ ikm: Data) {
        let (nextCk, tempK) = hkdf2(chainingKey: ck, inputKeyMaterial: ikm)
        ck = nextCk
        hsCipher.initializeKey(tempK)
    }

    private func encryptAndHash(_ plaintext: Data) throws -> Data {
        let ct = try hsCipher.encryptWithAd(h, plaintext: plaintext)
        mixHash(ct)
        return ct
    }

    private func decryptAndHash(_ ciphertext: Data) throws -> Data {
        let pt = try hsCipher.decryptWithAd(h, ciphertext: ciphertext)
        mixHash(ciphertext)
        return pt
    }

    private func dh(
        privateKey: Curve25519.KeyAgreement.PrivateKey,
        publicKey: Curve25519.KeyAgreement.PublicKey
    ) throws -> Data {
        let shared = try privateKey.sharedSecretFromKeyAgreement(with: publicKey)
        return shared.withUnsafeBytes { Data($0) }
    }

    private func hkdf2(chainingKey: Data, inputKeyMaterial: Data) -> (Data, Data) {
        let tempKey = hmacSHA256(key: chainingKey, data: inputKeyMaterial)
        let out1 = hmacSHA256(key: tempKey, data: Data([0x01]))
        var input2 = Data(capacity: out1.count + 1)
        input2.append(out1)
        input2.append(0x02)
        let out2 = hmacSHA256(key: tempKey, data: input2)
        return (out1, out2)
    }

    private func hmacSHA256(key: Data, data: Data) -> Data {
        let symKey = SymmetricKey(data: key)
        let mac = HMAC<SHA256>.authenticationCode(for: data, using: symKey)
        return Data(mac)
    }
}
