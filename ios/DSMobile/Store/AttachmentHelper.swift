import AVFoundation
import Foundation
import PhotosUI
import SwiftUI
import UIKit
import UniformTypeIdentifiers

enum AttachmentError: LocalizedError {
    case unreadable
    case tooLarge(limitMB: Double)
    case videoExportFailed

    var errorDescription: String? {
        switch self {
        case .unreadable:
            return "无法读取所选文件，请重试"
        case .tooLarge(let limitMB):
            return String(format: "单个文件/视频超过加密通道上限 (%.1f MB)，请压缩后再发送", limitMB)
        case .videoExportFailed:
            return "视频转码失败，请尝试裁剪短一点或重新选择"
        }
    }
}

struct VideoTransferable: Transferable {
    let url: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(contentType: .movie) { movie in
            SentTransferredFile(movie.url)
        } importing: { received in
            let ext = received.file.pathExtension.isEmpty ? "mov" : received.file.pathExtension
            let dest = FileManager.default.temporaryDirectory
                .appendingPathComponent("ds-video-\(UUID().uuidString).\(ext)")
            if FileManager.default.fileExists(atPath: dest.path) {
                try? FileManager.default.removeItem(at: dest)
            }
            try FileManager.default.copyItem(at: received.file, to: dest)
            return Self(url: dest)
        }
    }
}

enum AttachmentHelper {
    /// link.js MAX_SECURE_MESSAGE_BYTES is 4 MB; after canonical Base64 (~1.33x) + JSON envelope,
    /// 2.8 MB raw binary is the safe per-attachment ceiling.
    static let maxUploadBytes = 2_800_000
    static let maxUploadMB = 2.8

    static func prepareImage(data: Data, suggestedName: String? = nil) throws -> PendingAttachment {
        guard let image = UIImage(data: data) else {
            throw AttachmentError.unreadable
        }
        let resized = downscaleIfNeeded(image, maxDimension: 2048)
        let qualities: [CGFloat] = [0.82, 0.65, 0.45, 0.30]
        var compressed: Data?
        for q in qualities {
            if let jpeg = resized.jpegData(compressionQuality: q), jpeg.count <= maxUploadBytes {
                compressed = jpeg
                break
            }
        }
        guard let finalData = compressed else {
            throw AttachmentError.tooLarge(limitMB: maxUploadMB)
        }
        let thumb = downscaleIfNeeded(resized, maxDimension: 180).jpegData(compressionQuality: 0.7)
        let baseName = sanitizeBaseName(suggestedName, defaultPrefix: "photo", ext: "jpg")
        return PendingAttachment(
            kind: .image,
            name: baseName,
            mediaType: "image/jpeg",
            data: finalData,
            thumbnailData: thumb
        )
    }

    static func prepareVideo(url: URL) async throws -> PendingAttachment {
        let thumb = generateVideoThumbnail(url: url)
        let originalName = sanitizeBaseName(url.lastPathComponent, defaultPrefix: "video", ext: "mp4")

        if let rawData = try? Data(contentsOf: url), rawData.count <= maxUploadBytes {
            let ext = url.pathExtension.lowercased()
            let mediaType = ext == "mov" ? "video/quicktime" : "video/mp4"
            return PendingAttachment(
                kind: .video,
                name: originalName,
                mediaType: mediaType,
                data: rawData,
                thumbnailData: thumb
            )
        }

        // Auto-compress oversized video using AVAssetExportSession
        for preset in [AVAssetExportPresetMediumQuality, AVAssetExportPresetLowQuality] {
            if let exported = try? await exportVideo(url: url, preset: preset),
               exported.count <= maxUploadBytes {
                let mp4Name = replaceExtension(originalName, newExt: "mp4")
                return PendingAttachment(
                    kind: .video,
                    name: mp4Name,
                    mediaType: "video/mp4",
                    data: exported,
                    thumbnailData: thumb
                )
            }
        }
        throw AttachmentError.tooLarge(limitMB: maxUploadMB)
    }

    static func prepareFile(url: URL) async throws -> PendingAttachment {
        let accessed = url.startAccessingSecurityScopedResource()
        defer { if accessed { url.stopAccessingSecurityScopedResource() } }

        let type = UTType(filenameExtension: url.pathExtension)
        if let type, type.conforms(to: .image) {
            let raw = try Data(contentsOf: url)
            return try prepareImage(data: raw, suggestedName: url.lastPathComponent)
        }
        if let type, type.conforms(to: .movie) || type.conforms(to: .video) {
            return try await prepareVideo(url: url)
        }

        let raw = try Data(contentsOf: url)
        guard raw.count <= maxUploadBytes else {
            throw AttachmentError.tooLarge(limitMB: maxUploadMB)
        }
        let name = url.lastPathComponent.isEmpty ? "file-\(Int(Date().timeIntervalSince1970))" : url.lastPathComponent
        let mime = type?.preferredMIMEType ?? "application/octet-stream"
        return PendingAttachment(
            kind: .file,
            name: name,
            mediaType: mime,
            data: raw,
            thumbnailData: nil
        )
    }

    static func formatByteCount(_ bytes: Int) -> String {
        if bytes < 1024 { return "\(bytes) B" }
        if bytes < 1024 * 1024 { return String(format: "%.0f KB", Double(bytes) / 1024.0) }
        return String(format: "%.1f MB", Double(bytes) / (1024.0 * 1024.0))
    }

    // MARK: - Private helpers

    private static func downscaleIfNeeded(_ image: UIImage, maxDimension: CGFloat) -> UIImage {
        let size = image.size
        let longest = max(size.width, size.height)
        guard longest > maxDimension, longest > 0 else { return image }
        let scale = maxDimension / longest
        let target = CGSize(width: floor(size.width * scale), height: floor(size.height * scale))
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        return UIGraphicsImageRenderer(size: target, format: format).image { _ in
            image.draw(in: CGRect(origin: .zero, size: target))
        }
    }

    private static func generateVideoThumbnail(url: URL) -> Data? {
        let asset = AVURLAsset(url: url)
        let gen = AVAssetImageGenerator(asset: asset)
        gen.appliesPreferredTrackTransform = true
        gen.maximumSize = CGSize(width: 240, height: 240)
        guard let cg = try? gen.copyCGImage(at: CMTime(seconds: 0.1, preferredTimescale: 600), actualTime: nil) else {
            return nil
        }
        return UIImage(cgImage: cg).jpegData(compressionQuality: 0.7)
    }

    private static func exportVideo(url: URL, preset: String) async throws -> Data {
        let asset = AVURLAsset(url: url)
        guard let session = AVAssetExportSession(asset: asset, presetName: preset) else {
            throw AttachmentError.videoExportFailed
        }
        let outURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("ds-export-\(UUID().uuidString).mp4")
        defer { try? FileManager.default.removeItem(at: outURL) }

        session.outputURL = outURL
        session.outputFileType = .mp4
        session.shouldOptimizeForNetworkUse = true

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            session.exportAsynchronously {
                switch session.status {
                case .completed:
                    cont.resume()
                default:
                    cont.resume(throwing: session.error ?? AttachmentError.videoExportFailed)
                }
            }
        }
        return try Data(contentsOf: outURL)
    }

    private static func sanitizeBaseName(_ raw: String?, defaultPrefix: String, ext: String) -> String {
        let trimmed = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            return "\(defaultPrefix)-\(Int(Date().timeIntervalSince1970)).\(ext)"
        }
        return replaceExtension(trimmed, newExt: ext)
    }

    private static func replaceExtension(_ name: String, newExt: String) -> String {
        let ns = name as NSString
        let stem = ns.deletingPathExtension
        return "\(stem.isEmpty ? "file" : stem).\(newExt)"
    }
}
