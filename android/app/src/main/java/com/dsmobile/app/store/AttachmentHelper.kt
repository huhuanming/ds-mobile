package com.dsmobile.app.store

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.dsmobile.app.model.PendingAttachment
import com.dsmobile.app.model.PendingAttachmentKind
import java.io.ByteArrayOutputStream
import kotlin.math.max

object AttachmentHelper {
    /**
     * ds-bot link.js MAX_SECURE_MESSAGE_BYTES is 4 MB; after canonical Base64 (~1.33x)
     * plus JSON RPC envelope, 2.8 MB raw binary is the safe per-attachment ceiling.
     */
    const val MAX_UPLOAD_BYTES = 2_800_000

    fun prepareFromUri(context: Context, uri: Uri): PendingAttachment {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)?.lowercase().orEmpty()
        val displayName = queryDisplayName(context, uri)
        val lowerName = displayName.lowercase()

        val isImage = mime.startsWith("image/") ||
            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ||
            lowerName.endsWith(".png") || lowerName.endsWith(".webp") || lowerName.endsWith(".heic")
        val isVideo = mime.startsWith("video/") ||
            lowerName.endsWith(".mp4") || lowerName.endsWith(".mov") ||
            lowerName.endsWith(".m4v") || lowerName.endsWith(".webm")

        if (isImage) {
            val raw = resolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("无法读取所选图片")
            return prepareImageBytes(raw, displayName)
        }

        val raw = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_UPLOAD_BYTES) {
                    error(if (isVideo) "单个视频超过加密通道上限 (2.8 MB)，请裁剪或压缩后再发送" else "单个文件超过加密通道上限 (2.8 MB)")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: error("无法读取所选文件")

        if (isVideo) {
            val thumb = extractVideoThumbnail(context, uri)
            val safeName = displayName.ifBlank { "video-${System.currentTimeMillis() / 1000}.mp4" }
            return PendingAttachment(
                kind = PendingAttachmentKind.VIDEO,
                name = safeName,
                mediaType = mime.ifBlank { "video/mp4" },
                bytes = raw,
                thumbnail = thumb,
            )
        }

        val safeName = displayName.ifBlank { "file-${System.currentTimeMillis() / 1000}" }
        return PendingAttachment(
            kind = PendingAttachmentKind.FILE,
            name = safeName,
            mediaType = mime.ifBlank { "application/octet-stream" },
            bytes = raw,
            thumbnail = null,
        )
    }

    private fun prepareImageBytes(raw: ByteArray, originalName: String): PendingAttachment {
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size)
            ?: error("无法解析所选图片")
        val resized = downscaleIfNeeded(decoded, 2048)
        val qualities = intArrayOf(82, 65, 45, 30)
        var finalBytes: ByteArray? = null
        for (q in qualities) {
            val baos = ByteArrayOutputStream()
            resized.compress(Bitmap.CompressFormat.JPEG, q, baos)
            val candidate = baos.toByteArray()
            if (candidate.size <= MAX_UPLOAD_BYTES) {
                finalBytes = candidate
                break
            }
        }
        val bytes = finalBytes ?: error("图片压缩后仍超过加密通道上限 (2.8 MB)")
        val thumb = downscaleIfNeeded(resized, 180)
        val stem = originalName.substringBeforeLast('.', missingDelimiterValue = originalName).ifBlank {
            "photo-${System.currentTimeMillis() / 1000}"
        }
        return PendingAttachment(
            kind = PendingAttachmentKind.IMAGE,
            name = "$stem.jpg",
            mediaType = "image/jpeg",
            bytes = bytes,
            thumbnail = thumb,
        )
    }

    private fun downscaleIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxDim || longest <= 0) return bitmap
        val scale = maxDim.toFloat() / longest.toFloat()
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun extractVideoThumbnail(context: Context, uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val frame = retriever.getFrameAtTime(100_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            frame?.let { downscaleIfNeeded(it, 180) }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }

    fun formatByteCount(bytes: Int): String {
        if (bytes < 1024) return "$bytes B"
        if (bytes < 1024 * 1024) return "${bytes / 1024} KB"
        return String.format("%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
    }
}
