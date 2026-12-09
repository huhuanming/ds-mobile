#if targetEnvironment(macCatalyst)
import CryptoKit
import Foundation
import OSLog
import Security

struct CatalystCredentialStore {
    let service: String

    private let logger = Logger(subsystem: "com.dsmobile.app", category: "credentials")

    private struct Envelope: Codable {
        // CryptoKit wraps this representation so only the originating Secure Enclave can use it.
        let enclaveKey: Data
        let ephemeralPublicKey: Data
        let ciphertext: Data
    }

    func save(_ data: Data, account: String) {
        guard SecureEnclave.isAvailable else { return }
        do {
            guard let access = SecAccessControlCreateWithFlags(
                nil, kSecAttrAccessibleWhenUnlockedThisDeviceOnly, .privateKeyUsage, nil
            ) else {
                logger.error("Could not create Secure Enclave access control")
                return
            }

            let enclave = try SecureEnclave.P256.KeyAgreement.PrivateKey(compactRepresentable: false, accessControl: access)
            let ephemeral = P256.KeyAgreement.PrivateKey()
            let secret = try ephemeral.sharedSecretFromKeyAgreement(with: enclave.publicKey)
            let sealed = try AES.GCM.seal(data, using: wrappingKey(secret, account: account))
            guard let ciphertext = sealed.combined else { return }

            let envelope = Envelope(
                enclaveKey: enclave.dataRepresentation,
                ephemeralPublicKey: ephemeral.publicKey.x963Representation,
                ciphertext: ciphertext
            )
            let file = try fileURL(account, createBaseDirectory: true)
            try FileManager.default.createDirectory(
                at: file.deletingLastPathComponent(), withIntermediateDirectories: true,
                attributes: [.posixPermissions: 0o700]
            )
            try JSONEncoder().encode(envelope).write(to: file, options: .atomic)
        } catch {
            logger.error("Could not encrypt or save Relay credentials")
        }
    }

    func read(account: String) -> Data? {
        guard SecureEnclave.isAvailable, let file = try? fileURL(account),
              FileManager.default.fileExists(atPath: file.path) else { return nil }
        do {
            let envelope = try JSONDecoder().decode(Envelope.self, from: Data(contentsOf: file))
            let enclave = try SecureEnclave.P256.KeyAgreement.PrivateKey(dataRepresentation: envelope.enclaveKey)
            let ephemeral = try P256.KeyAgreement.PublicKey(x963Representation: envelope.ephemeralPublicKey)
            let secret = try enclave.sharedSecretFromKeyAgreement(with: ephemeral)
            let sealed = try AES.GCM.SealedBox(combined: envelope.ciphertext)
            return try AES.GCM.open(sealed, using: wrappingKey(secret, account: account))
        } catch {
            logger.error("Could not open stored Relay credentials")
            return nil
        }
    }

    func remove(account: String) {
        guard let file = try? fileURL(account), FileManager.default.fileExists(atPath: file.path) else { return }
        do {
            try FileManager.default.removeItem(at: file)
        } catch {
            logger.error("Could not remove stored Relay credentials")
        }
    }

    private func fileURL(_ account: String, createBaseDirectory: Bool = false) throws -> URL {
        try FileManager.default.url(
            for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: createBaseDirectory
        )
            .appendingPathComponent("RelayCredentials-v1", isDirectory: true)
            .appendingPathComponent(account, isDirectory: false)
    }

    private func wrappingKey(_ secret: SharedSecret, account: String) -> SymmetricKey {
        secret.hkdfDerivedSymmetricKey(
            using: SHA256.self, salt: Data("DS Mobile Catalyst Relay credentials v1".utf8),
            sharedInfo: Data("\(service):\(account)".utf8), outputByteCount: 32
        )
    }
}
#endif
