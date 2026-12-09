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
    let identityDeviceId: String?
}

final class KeychainStore {
    static let shared = KeychainStore()
    #if targetEnvironment(macCatalyst)
    private let service = "\(Bundle.main.bundleIdentifier ?? "com.dsmobile.app").mac.keychain"
    private var catalystCredentials: CatalystCredentialStore { CatalystCredentialStore(service: service) }
    #else
    private let service = "com.dsmobile.app.keychain"
    #endif

    private let identityAccount = "local-device-identity-v1"
    private let hostAccount = "paired-host-config-v1"

    func loadIdentity() -> LocalDeviceIdentity? {
        read(account: identityAccount)
    }

    func loadOrCreateIdentity() -> LocalDeviceIdentity {
        if let existing = loadIdentity() {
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

    func loadPairedHost(for identity: LocalDeviceIdentity) -> PairedHostConfig? {
        guard let host: PairedHostConfig = read(account: hostAccount),
              host.identityDeviceId == nil || host.identityDeviceId == identity.deviceId else { return nil }
        return host
    }

    func savePairedHost(_ config: PairedHostConfig) {
        save(config, account: hostAccount)
    }

    func clearPairedHost() {
        delete(account: hostAccount)
    }

    private func save<T: Encodable>(_ value: T, account: String) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        let query = itemQuery(account: account)
        let values: [String: Any] = [
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            kSecValueData as String: data,
        ]
        var status = SecItemUpdate(query as CFDictionary, values as CFDictionary)
        if status == errSecItemNotFound {
            let newItem = query.merging(values) { _, new in new }
            status = SecItemAdd(newItem as CFDictionary, nil)
            if status == errSecDuplicateItem {
                status = SecItemUpdate(query as CFDictionary, values as CFDictionary)
            }
        }
        #if targetEnvironment(macCatalyst)
        if status == errSecMissingEntitlement {
            catalystCredentials.save(data, account: account)
        } else if status == errSecSuccess {
            catalystCredentials.remove(account: account)
        }
        #elseif targetEnvironment(simulator)
        if status == errSecMissingEntitlement {
            UserDefaults.standard.set(data, forKey: "\(service).\(account)")
        }
        #endif
    }

    private func itemQuery(account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    private func read<T: Decodable>(account: String) -> T? {
        var query = itemQuery(account: account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data {
            return try? JSONDecoder().decode(T.self, from: data)
        }
        #if targetEnvironment(macCatalyst)
        if status == errSecMissingEntitlement || status == errSecItemNotFound,
           let data = catalystCredentials.read(account: account) {
            return try? JSONDecoder().decode(T.self, from: data)
        }
        #elseif targetEnvironment(simulator)
        if status == errSecMissingEntitlement,
           let data = UserDefaults.standard.data(forKey: "\(service).\(account)") {
            return try? JSONDecoder().decode(T.self, from: data)
        }
        #endif
        return nil
    }

    private func delete(account: String) {
        let query = itemQuery(account: account)
        SecItemDelete(query as CFDictionary)
        #if targetEnvironment(macCatalyst)
        catalystCredentials.remove(account: account)
        #elseif targetEnvironment(simulator)
        UserDefaults.standard.removeObject(forKey: "\(service).\(account)")
        #endif
    }
}
