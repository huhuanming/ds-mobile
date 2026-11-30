import Foundation

struct PairingOffer {
    let serverURL: String
    let hostDeviceId: String
    let hostPublicKey: String
    let pairingCode: String
    let hostName: String

    /// Parses `dsbot://pair?v=1&server=...&host=...&key=...&code=...&name=...`
    static func parse(_ rawURI: String) throws -> PairingOffer {
        let trimmed = rawURI.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let components = URLComponents(string: trimmed),
              components.scheme == "dsbot",
              components.host == "pair" else {
            throw NSError(domain: "DSMobile", code: 1, userInfo: [NSLocalizedDescriptionKey: "不是有效的 DS Bot 配对码"])
        }
        let items = Dictionary(uniqueKeysWithValues: (components.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        guard items["v"] == "1",
              let server = items["server"], !server.isEmpty,
              let host = items["host"], !host.isEmpty,
              let key = items["key"], !key.isEmpty,
              let code = items["code"], !code.isEmpty else {
            throw NSError(domain: "DSMobile", code: 2, userInfo: [NSLocalizedDescriptionKey: "配对码缺少必要参数"])
        }
        let computed = try DeviceIdentityHelper.deviceId(forPublicKeyBase64Url: key)
        guard computed == host else {
            throw NSError(domain: "DSMobile", code: 3, userInfo: [NSLocalizedDescriptionKey: "配对码公钥指纹校验失败"])
        }
        return PairingOffer(
            serverURL: server,
            hostDeviceId: host,
            hostPublicKey: key,
            pairingCode: code,
            hostName: items["name"] ?? "Mac"
        )
    }
}

/// Dynamic JSON helper for flexible ds-bot RPC responses
enum JSONValue: Codable, Equatable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([JSONValue])
    case object([String: JSONValue])

    init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            self = .null
        } else if let b = try? container.decode(Bool.self) {
            self = .bool(b)
        } else if let n = try? container.decode(Double.self) {
            self = .number(n)
        } else if let s = try? container.decode(String.self) {
            self = .string(s)
        } else if let a = try? container.decode([JSONValue].self) {
            self = .array(a)
        } else if let o = try? container.decode([String: JSONValue].self) {
            self = .object(o)
        } else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "Unsupported JSON value")
        }
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .null: try container.encodeNil()
        case .bool(let b): try container.encode(b)
        case .number(let n): try container.encode(n)
        case .string(let s): try container.encode(s)
        case .array(let a): try container.encode(a)
        case .object(let o): try container.encode(o)
        }
    }

    var stringValue: String? { if case .string(let s) = self { return s }; return nil }
    var boolValue: Bool? { if case .bool(let b) = self { return b }; return nil }
    var doubleValue: Double? { if case .number(let n) = self { return n }; return nil }
    var intValue: Int? { if case .number(let n) = self { return Int(n) }; return nil }
    var arrayValue: [JSONValue]? { if case .array(let a) = self { return a }; return nil }
    var objectValue: [String: JSONValue]? { if case .object(let o) = self { return o }; return nil }

    subscript(key: String) -> JSONValue? {
        objectValue?[key]
    }
}

struct ControlFrame: Codable {
    let v: Int
    let id: String
    let type: String
    let timestamp: Int64
    let payload: [String: JSONValue]
}

struct SecureMessage: Codable {
    let v: Int
    let id: String
    let type: String
    let timestamp: Int64
    let payload: [String: JSONValue]
}
