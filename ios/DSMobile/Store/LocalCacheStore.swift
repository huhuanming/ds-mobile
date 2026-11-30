import Foundation
import UIKit

struct CachedTeamSnapshot: Codable {
    let hostDeviceId: String
    let revision: Int?
    let liveKey: String?
    let bots: [BotItem]
    let rooms: [RoomItem]
    let agents: [AgentItem]
    let updatedAt: Date
}

/// Lightweight on-disk cache in App Caches/ for instant cold-start rendering & avatar reuse.
final class LocalCacheStore {
    static let shared = LocalCacheStore()

    private let fm = FileManager.default
    private let baseDir: URL
    private let chatDir: URL
    private let avatarDir: URL

    private init() {
        let caches = fm.urls(for: .cachesDirectory, in: .userDomainMask).first ?? URL(fileURLWithPath: NSTemporaryDirectory())
        baseDir = caches.appendingPathComponent("ds-mobile-cache", isDirectory: true)
        chatDir = baseDir.appendingPathComponent("chats", isDirectory: true)
        avatarDir = baseDir.appendingPathComponent("avatars", isDirectory: true)
        try? fm.createDirectory(at: chatDir, withIntermediateDirectories: true)
        try? fm.createDirectory(at: avatarDir, withIntermediateDirectories: true)
    }

    // MARK: - Team Snapshot

    private func teamFile(for hostDeviceId: String) -> URL {
        baseDir.appendingPathComponent("team-v2-\(sanitize(hostDeviceId)).json")
    }

    func loadTeam(hostDeviceId: String) -> CachedTeamSnapshot? {
        guard let data = try? Data(contentsOf: teamFile(for: hostDeviceId)) else { return nil }
        return try? JSONDecoder().decode(CachedTeamSnapshot.self, from: data)
    }

    func saveTeam(_ snapshot: CachedTeamSnapshot) {
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        try? data.write(to: teamFile(for: snapshot.hostDeviceId), options: .atomic)
    }

    // MARK: - Per-Conversation Messages

    private func chatFile(hostDeviceId: String, conversationId: String) -> URL {
        chatDir.appendingPathComponent("\(sanitize(hostDeviceId))-\(sanitize(conversationId)).json")
    }

    func loadMessages(hostDeviceId: String, conversationId: String) -> [ChatMessageItem] {
        guard let data = try? Data(contentsOf: chatFile(hostDeviceId: hostDeviceId, conversationId: conversationId)) else {
            return []
        }
        return (try? JSONDecoder().decode([ChatMessageItem].self, from: data)) ?? []
    }

    func saveMessages(_ messages: [ChatMessageItem], hostDeviceId: String, conversationId: String) {
        // Keep last 120 messages cached per conversation to keep disk I/O tiny
        let trimmed = messages.count > 120 ? Array(messages.suffix(120)) : messages
        guard let data = try? JSONEncoder().encode(trimmed) else { return }
        try? data.write(to: chatFile(hostDeviceId: hostDeviceId, conversationId: conversationId), options: .atomic)
    }

    // MARK: - Avatar Image Cache (keyed by avatarRef hash)

    private func avatarFile(ref: String) -> URL {
        avatarDir.appendingPathComponent("\(sanitize(ref)).img")
    }

    func loadAvatar(ref: String) -> UIImage? {
        guard let data = try? Data(contentsOf: avatarFile(ref: ref)) else { return nil }
        return UIImage(data: data)
    }

    func saveAvatar(_ data: Data, ref: String) {
        try? data.write(to: avatarFile(ref: ref), options: .atomic)
    }

    func clearAll() {
        try? fm.removeItem(at: baseDir)
        try? fm.createDirectory(at: chatDir, withIntermediateDirectories: true)
        try? fm.createDirectory(at: avatarDir, withIntermediateDirectories: true)
    }

    private func sanitize(_ s: String) -> String {
        String(s.unicodeScalars.map { CharacterSet.alphanumerics.contains($0) ? Character($0) : "_" }.prefix(80))
    }
}
