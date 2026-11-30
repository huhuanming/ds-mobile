import Foundation

/// Matches ds-bot/link.js SecureMessageCodec (DSBF 48KB fragmentation).
final class SecureFragmentCodec {
    private static let magic: [UInt8] = [68, 83, 66, 70] // "DSBF"
    private static let version: UInt8 = 1
    private static let headerBytes = 17
    private static let chunkBytes = 48 * 1024
    private static let maxMessageBytes = 4 * 1024 * 1024

    private struct Assembly {
        let total: Int
        let totalBytes: Int
        var receivedBytes: Int
        var updatedAt: Date
        var chunks: [Data]
    }

    private var nextMessageId: UInt32 = 1
    private var assemblies: [UInt32: Assembly] = [:]

    func encode(_ message: Data) -> [Data] {
        if message.count <= Self.chunkBytes {
            return [message]
        }
        let messageId = nextMessageId
        nextMessageId = (nextMessageId == UInt32.max) ? 1 : nextMessageId + 1
        let total = Int(ceil(Double(message.count) / Double(Self.chunkBytes)))
        var frames: [Data] = []
        frames.reserveCapacity(total)

        for idx in 0..<total {
            let start = idx * Self.chunkBytes
            let end = min(message.count, start + Self.chunkBytes)
            let chunk = message.subdata(in: start..<end)

            var frame = Data(capacity: Self.headerBytes + chunk.count)
            frame.append(contentsOf: Self.magic)
            frame.append(Self.version)
            var midBE = messageId.bigEndian
            var idxBE = UInt16(idx).bigEndian
            var totBE = UInt16(total).bigEndian
            var lenBE = UInt32(message.count).bigEndian
            withUnsafeBytes(of: &midBE) { frame.append(contentsOf: $0) }
            withUnsafeBytes(of: &idxBE) { frame.append(contentsOf: $0) }
            withUnsafeBytes(of: &totBE) { frame.append(contentsOf: $0) }
            withUnsafeBytes(of: &lenBE) { frame.append(contentsOf: $0) }
            frame.append(chunk)
            frames.append(frame)
        }
        return frames
    }

    func decode(_ frame: Data) -> Data? {
        sweepExpired()
        guard frame.count >= 4,
              frame[0] == Self.magic[0],
              frame[1] == Self.magic[1],
              frame[2] == Self.magic[2],
              frame[3] == Self.magic[3] else {
            return frame
        }
        guard frame.count >= Self.headerBytes, frame[4] == Self.version else { return nil }

        let messageId = readUInt32BE(frame, offset: 5)
        let index = Int(readUInt16BE(frame, offset: 9))
        let total = Int(readUInt16BE(frame, offset: 11))
        let totalBytes = Int(readUInt32BE(frame, offset: 13))

        guard messageId > 0, total >= 2, index < total, totalBytes <= Self.maxMessageBytes else { return nil }
        let chunk = frame.subdata(in: Self.headerBytes..<frame.count)

        if assemblies[messageId] == nil {
            guard index == 0 else { return nil }
            assemblies[messageId] = Assembly(
                total: total,
                totalBytes: totalBytes,
                receivedBytes: 0,
                updatedAt: Date(),
                chunks: []
            )
        }
        guard var assembly = assemblies[messageId],
              assembly.total == total,
              assembly.totalBytes == totalBytes,
              index == assembly.chunks.count else {
            assemblies.removeValue(forKey: messageId)
            return nil
        }

        assembly.chunks.append(chunk)
        assembly.receivedBytes += chunk.count
        assembly.updatedAt = Date()

        if assembly.chunks.count < total {
            assemblies[messageId] = assembly
            return nil
        }

        assemblies.removeValue(forKey: messageId)
        var full = Data(capacity: totalBytes)
        for part in assembly.chunks {
            full.append(part)
        }
        return full
    }

    func reset() {
        assemblies.removeAll()
        nextMessageId = 1
    }

    private func sweepExpired() {
        let now = Date()
        assemblies = assemblies.filter { now.timeIntervalSince($0.value.updatedAt) < 30 }
    }

    private func readUInt16BE(_ data: Data, offset: Int) -> UInt16 {
        (UInt16(data[offset]) << 8) | UInt16(data[offset + 1])
    }

    private func readUInt32BE(_ data: Data, offset: Int) -> UInt32 {
        (UInt32(data[offset]) << 24)
            | (UInt32(data[offset + 1]) << 16)
            | (UInt32(data[offset + 2]) << 8)
            | UInt32(data[offset + 3])
    }
}
