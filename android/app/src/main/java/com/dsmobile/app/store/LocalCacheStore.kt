package com.dsmobile.app.store

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.dsmobile.app.model.AgentItem
import com.dsmobile.app.model.BotItem
import com.dsmobile.app.model.ChatMessageItem
import com.dsmobile.app.model.RoomItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class CachedTeamSnapshot(
    val hostDeviceId: String,
    val revision: Int? = null,
    val liveKey: String? = null,
    val bots: List<BotItem> = emptyList(),
    val rooms: List<RoomItem> = emptyList(),
    val agents: List<AgentItem> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

class LocalCacheStore(context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val baseDir = File(context.cacheDir, "ds-mobile-cache").apply { mkdirs() }
    private val chatDir = File(baseDir, "chats").apply { mkdirs() }
    private val avatarDir = File(baseDir, "avatars").apply { mkdirs() }

    private fun sanitize(s: String): String =
        s.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").take(80)

    fun loadTeam(hostDeviceId: String): CachedTeamSnapshot? {
        val f = File(baseDir, "team-v2-${sanitize(hostDeviceId)}.json")
        if (!f.exists()) return null
        return runCatching { json.decodeFromString<CachedTeamSnapshot>(f.readText()) }.getOrNull()
    }

    fun saveTeam(snapshot: CachedTeamSnapshot) {
        val f = File(baseDir, "team-v2-${sanitize(snapshot.hostDeviceId)}.json")
        runCatching { f.writeText(json.encodeToString(snapshot)) }
    }

    fun loadMessages(hostDeviceId: String, conversationId: String): List<ChatMessageItem> {
        val f = File(chatDir, "${sanitize(hostDeviceId)}-${sanitize(conversationId)}.json")
        if (!f.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<ChatMessageItem>>(f.readText()) }.getOrDefault(emptyList())
    }

    fun saveMessages(messages: List<ChatMessageItem>, hostDeviceId: String, conversationId: String) {
        val trimmed = if (messages.size > 120) messages.takeLast(120) else messages
        val f = File(chatDir, "${sanitize(hostDeviceId)}-${sanitize(conversationId)}.json")
        runCatching { f.writeText(json.encodeToString(trimmed)) }
    }

    fun loadAvatar(ref: String): Bitmap? {
        val f = File(avatarDir, "${sanitize(ref)}.img")
        if (!f.exists()) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
    }

    fun saveAvatar(bytes: ByteArray, ref: String) {
        val f = File(avatarDir, "${sanitize(ref)}.img")
        runCatching { f.writeBytes(bytes) }
    }

    fun clearAll() {
        baseDir.deleteRecursively()
        baseDir.mkdirs()
        chatDir.mkdirs()
        avatarDir.mkdirs()
    }
}
