import SwiftUI

enum ConversationKind: String, Hashable, Codable {
    case bot
    case room
    case agent
}

struct BotItem: Identifiable, Hashable, Codable {
    let id: String
    let name: String
    let role: String
    let model: String?
    let engine: String?
    let instructions: String?
    let workspace: String?
    let avatarRef: String?
    let avatarShape: String?
    let preview: String?
    let lastAt: Double?
    let colorHex: String?
    let sessionId: String
    let isMain: Bool
    let isPrivate: Bool
    var isWorking: Bool = false

    var resolvedShape: String {
        DSCharacterPack.shared.resolveShape(explicit: avatarShape, botId: id, isMain: isMain)
    }

    var resolvedColor: String {
        DSCharacterPack.shared.resolveColor(explicit: colorHex, botId: id, isMain: isMain)
    }
}

struct RoomItem: Identifiable, Hashable, Codable {
    let id: String
    let name: String
    let preview: String?
    let lastAt: Double?
    let memberIds: [String]
    let sessionId: String
    var isWorking: Bool = false
}

struct AgentItem: Identifiable, Hashable, Codable {
    let id: String
    let name: String
    let sessionId: String
    let preset: String
    var isWorking: Bool = false
}

struct ToolStepItem: Identifiable, Equatable, Codable {
    let id: String
    let name: String
    let summary: String
    let status: String
}

struct ChatMessageItem: Identifiable, Equatable, Codable {
    let id: String
    let kind: String // "user", "bot", "assistant", "event"
    let senderName: String?
    let senderColor: String?
    let text: String
    let thinking: String?
    let thinkingMs: Int?
    let steps: [ToolStepItem]
    let timestamp: Date?
    let isEvent: Bool
}

struct ApprovalItem: Identifiable, Equatable {
    let id: String
    let botId: String?
    let sessionId: String?
    let title: String
    let detail: String
    let toolName: String?
}

struct BotRuntimeDetail: Equatable {
    var memorySummary: String?
    var memoryCount: Int = 0
    var tokens24h: Int = 0
    var tokensTotal: Int = 0
    var isLoading: Bool = false
}

struct ActiveConversation: Hashable {
    let kind: ConversationKind
    let id: String
    let sessionId: String
    let title: String
    let subtitle: String
    let colorHex: String
}

/// Official ds-bot ink palette from ds-bot/src/client/inks.js
extension Color {
    static let dsAccent = Color(hex: 0x4D6BFE)

    init(hex: UInt32) {
        self.init(
            red: Double((hex >> 16) & 0xFF) / 255.0,
            green: Double((hex >> 8) & 0xFF) / 255.0,
            blue: Double(hex & 0xFF) / 255.0
        )
    }

    init(dsColorName name: String, dark: Bool = false) {
        let legacy: [String: String] = [
            "kimi": "charcoal", "zai": "graphite", "minimax": "rose",
            "stepfun": "sky", "mimo": "tangerine", "qwen": "cobalt",
        ]
        let key = legacy[name.lowercased()] ?? name.lowercased()
        switch key {
        case "deepseek": self = Color(hex: dark ? 0x6A84FF : 0x4D6BFE)
        case "charcoal": self = Color(hex: dark ? 0xF1F2F4 : 0x141416)
        case "graphite": self = Color(hex: dark ? 0xD6D6DA : 0x2D2D2D)
        case "rose": self = Color(hex: dark ? 0xFF5A7A : 0xEC2F6B)
        case "sky": self = Color(hex: dark ? 0x2EE6E0 : 0x0AA8D6)
        case "tangerine": self = Color(hex: dark ? 0xFF8A2E : 0xFF6900)
        case "cobalt": self = Color(hex: dark ? 0x5C78FF : 0x082DFF)
        case "brown": self = Color(hex: dark ? 0x7C5332 : 0x9A6B44)
        case "red": self = Color(hex: dark ? 0xE02135 : 0xFF3E51)
        case "orange": self = Color(hex: dark ? 0xFF5E00 : 0xFF6B1A)
        case "yellow", "amber", "gold": self = Color(hex: dark ? 0xF59E0B : 0xFFB020)
        case "green", "emerald", "teal": self = Color(hex: dark ? 0x10B981 : 0x10B981)
        case "cyan": self = Color(hex: dark ? 0x0891B2 : 0x06B6D4)
        case "blue", "indigo": self = Color(hex: dark ? 0x3B82F6 : 0x2563EB)
        case "violet", "purple": self = Color(hex: dark ? 0x7C3AED : 0x8B5CF6)
        case "magenta", "pink": self = Color(hex: dark ? 0xF43F85 : 0xF43F85)
        case "gray": self = Color(hex: dark ? 0x6E737B : 0x8A8F98)
        case "aurora": self = Color(hex: dark ? 0x2EE6E0 : 0x00B8D4)
        default:
            if name.hasPrefix("#"), name.count == 7, let val = UInt32(name.dropFirst(), radix: 16) {
                self = Color(hex: val)
            } else {
                self = .dsAccent
            }
        }
    }

    static func dsAvatarGradient(for name: String) -> LinearGradient {
        if name.lowercased() == "aurora" {
            return LinearGradient(
                colors: [Color(hex: 0xA4FFB0), Color(hex: 0x00F0E4), Color(hex: 0x2E9EF7)],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
        }
        let base = Color(dsColorName: name)
        return LinearGradient(
            colors: [base.opacity(0.92), base],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
    }
}
