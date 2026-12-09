import CryptoKit
import Foundation
import Security

struct LocalDeviceIdentity: Codable {
    let deviceId: String
    let publicKey: String
    let privateKey: String
    let accessToken: String
}

struct PairedHostConfig: Codable, Equatable {
    var serverURL: String
    var lanServerURL: String?
    let hostDeviceId: String
    let hostPublicKey: String
    var hostName: String
    var pendingPairingCode: String?
}

final class KeychainStore {
    static let shared = KeychainStore()
    #if targetEnvironment(macCatalyst)
    private let service = "\(Bundle.main.bundleIdentifier ?? "com.dsmobile.app").mac.keychain"
    #else
    private let service = "com.dsmobile.app.keychain"
    #endif

    private let identityAccount = "local-device-identity-v1"
    private let hostAccount = "paired-host-config-v1"

    func loadOrCreateIdentity() -> LocalDeviceIdentity {
        if let existing: LocalDeviceIdentity = read(account: identityAccount) {
            return existing
        }
        let priv = Curve25519.KeyAgreement.PrivateKey()
        let pubB64 = Base64Url.encode(priv.publicKey.rawRepresentation)
        let privB64 = Base64Url.encode(priv.rawRepresentation)
        let deviceId = (try? DeviceIdentityHelper.deviceId(forPublicKeyBase64Url: pubB64)) ?? "d-invalid"
        let identity = LocalDeviceIdentity(
            deviceId: deviceId,
            publicKey: pubB64,
            privateKey: privB64,
            accessToken: DeviceIdentityHelper.randomToken(bytes: 32)
        )
        save(identity, account: identityAccount)
        return identity
    }

    func loadPairedHost() -> PairedHostConfig? {
        read(account: hostAccount)
    }

    func savePairedHost(_ config: PairedHostConfig) {
        save(config, account: hostAccount)
    }

    func clearPairedHost() {
        delete(account: hostAccount)
    }

    private func save<T: Encodable>(_ value: T, account: String) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        delete(account: account)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            kSecValueData as String: data,
        ]
        let status = SecItemAdd(query as CFDictionary, nil)
        #if targetEnvironment(simulator)
        if status == errSecMissingEntitlement {
            UserDefaults.standard.set(data, forKey: "\(service).\(account)")
        }
        #endif
    }

    private func read<T: Decodable>(account: String) -> T? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data {
            return try? JSONDecoder().decode(T.self, from: data)
        }
        #if targetEnvironment(simulator)
        if status == errSecMissingEntitlement,
           let data = UserDefaults.standard.data(forKey: "\(service).\(account)") {
            return try? JSONDecoder().decode(T.self, from: data)
        }
        #endif
        return nil
    }

    private func delete(account: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
        #if targetEnvironment(simulator)
        UserDefaults.standard.removeObject(forKey: "\(service).\(account)")
        #endif
    }
}
