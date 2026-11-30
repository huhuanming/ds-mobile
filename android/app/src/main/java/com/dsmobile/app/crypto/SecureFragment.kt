package com.dsmobile.app.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/** Matches ds-bot/link.js SecureMessageCodec (DSBF 48KB fragmentation). */
class SecureFragmentCodec {
    companion object {
        private val MAGIC = byteArrayOf(68, 83, 66, 70) // "DSBF"
        private const val VERSION: Byte = 1
        private const val HEADER_BYTES = 17
        private const val CHUNK_BYTES = 48 * 1024
        private const val MAX_MESSAGE_BYTES = 4 * 1024 * 1024
    }

    private data class Assembly(
        val total: Int,
        val totalBytes: Int,
        var receivedBytes: Int,
        var updatedAtMs: Long,
        val chunks: MutableList<ByteArray> = mutableListOf(),
    )

    private var nextMessageId: Int = 1
    private val assemblies = mutableMapOf<Int, Assembly>()

    fun encode(message: ByteArray): List<ByteArray> {
        if (message.size <= CHUNK_BYTES) return listOf(message)
        val messageId = nextMessageId
        nextMessageId = if (nextMessageId == Int.MAX_VALUE) 1 else nextMessageId + 1
        val total = ceil(message.size.toDouble() / CHUNK_BYTES.toDouble()).toInt()
        val frames = ArrayList<ByteArray>(total)
        for (idx in 0 until total) {
            val start = idx * CHUNK_BYTES
            val end = minOf(message.size, start + CHUNK_BYTES)
            val chunkLen = end - start
            val buf = ByteBuffer.allocate(HEADER_BYTES + chunkLen).order(ByteOrder.BIG_ENDIAN)
            buf.put(MAGIC)
            buf.put(VERSION)
            buf.putInt(messageId)
            buf.putShort(idx.toShort())
            buf.putShort(total.toShort())
            buf.putInt(message.size)
            buf.put(message, start, chunkLen)
            frames.add(buf.array())
        }
        return frames
    }

    fun decode(frame: ByteArray): ByteArray? {
        sweepExpired()
        if (frame.size < 4 ||
            frame[0] != MAGIC[0] || frame[1] != MAGIC[1] ||
            frame[2] != MAGIC[2] || frame[3] != MAGIC[3]
        ) {
            return frame
        }
        if (frame.size < HEADER_BYTES || frame[4] != VERSION) return null
        val buf = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
        buf.position(5)
        val messageId = buf.int
        val index = buf.short.toInt() and 0xFFFF
        val total = buf.short.toInt() and 0xFFFF
        val totalBytes = buf.int
        if (messageId == 0 || total < 2 || index >= total || totalBytes > MAX_MESSAGE_BYTES) return null

        val chunk = frame.copyOfRange(HEADER_BYTES, frame.size)
        val existing = assemblies[messageId]
        val assembly = if (existing == null) {
            if (index != 0) return null
            Assembly(total, totalBytes, 0, System.currentTimeMillis()).also { assemblies[messageId] = it }
        } else {
            if (existing.total != total || existing.totalBytes != totalBytes || index != existing.chunks.size) {
                assemblies.remove(messageId)
                return null
            }
            existing
        }

        assembly.chunks.add(chunk)
        assembly.receivedBytes += chunk.size
        assembly.updatedAtMs = System.currentTimeMillis()
        if (assembly.chunks.size < total) return null

        assemblies.remove(messageId)
        val full = ByteArray(totalBytes)
        var offset = 0
        for (part in assembly.chunks) {
            part.copyInto(full, offset)
            offset += part.size
        }
        return full
    }

    fun reset() {
        assemblies.clear()
        nextMessageId = 1
    }

    private fun sweepExpired() {
        val now = System.currentTimeMillis()
        assemblies.entries.removeIf { now - it.value.updatedAtMs > 30_000L }
    }
}
