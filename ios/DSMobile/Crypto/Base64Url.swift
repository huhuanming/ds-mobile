import CryptoKit
import Foundation

enum Base64Url {
    static func encode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func decode(_ string: String) throws -> Data {
        var s = string
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = s.count % 4
        if rem == 1 {
            throw NoiseError.invalidKey("Invalid base64url length")
        }
        if rem > 0 {
            s += String(repeating: "=", count: 4 - rem)
        }
        guard let data = Data(base64Encoded: s) else {
            throw NoiseError.invalidKey("Invalid base64url characters")
        }
        return data
    }
}

enum DeviceIdentityHelper {
    /// Matches ds-bot link.js: `d-${toBase64Url(sha256(publicKeyBytes).slice(0, 16))}`
    static func deviceId(forPublicKeyBase64Url publicKey: String) throws -> String {
        let bytes = try Base64Url.decode(publicKey)
        guard bytes.count == 32 else {
            throw NoiseError.invalidKey("X25519 public key must be 32 bytes")
        }
        let digest = SHA256.hash(data: bytes)
        let prefix16 = Data(digest.prefix(16))
        return "d-\(Base64Url.encode(prefix16))"
    }

    static func randomToken(bytes: Int = 32) -> String {
        var buf = Data(count: bytes)
        _ = buf.withUnsafeMutableBytes { SecRandomCopyBytes(kSecRandomDefault, bytes, $0.baseAddress!) }
        return Base64Url.encode(buf)
    }
}
