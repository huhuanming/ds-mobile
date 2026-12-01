package com.dsmobile.app.model

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ConversationKind { BOT, ROOM, AGENT }

@Serializable
data class BotItem(
    val id: String,
    val name: String,
    val role: String,
    val model: String? = null,
    val engine: String? = null,
    val instructions: String? = null,
    val workspace: String? = null,
    val avatarRef: String? = null,
    val avatarShape: String? = null,
    val preview: String? = null,
    val lastAt: Double? = null,
    val colorHex: String? = null,
    val sessionId: String,
    val isMain: Boolean = false,
    val isPrivate: Boolean = false,
    val isWorking: Boolean = false,
)

@Serializable
data class RoomItem(
    val id: String,
    val name: String,
    val preview: String? = null,
    val lastAt: Double? = null,
    val memberIds: List<String> = emptyList(),
    val sessionId: String,
    val isWorking: Boolean = false,
)

@Serializable
data class AgentItem(
    val id: String,
    val name: String,
    val sessionId: String,
    val preset: String,
    val isWorking: Boolean = false,
)

@Serializable
data class ToolStepItem(
    val id: String,
    val name: String,
    val summary: String,
    val status: String,
)

enum class PendingAttachmentKind { IMAGE, VIDEO, FILE }

data class PendingAttachment(
    val id: String = UUID.randomUUID().toString(),
    val kind: PendingAttachmentKind,
    val name: String,
    val mediaType: String,
    val bytes: ByteArray,
    val thumbnail: Bitmap? = null,
)

@Serializable
data class MessageAttachmentSummary(
    val id: String,
    val kind: String, // "image", "video", "file"
    val name: String,
    val bytes: Int? = null,
)

@Serializable
data class ChatMessageItem(
    val id: String,
    val kind: String,
    val senderName: String? = null,
    val senderColor: String? = null,
    val text: String,
    val thinking: String? = null,
    val thinkingMs: Int? = null,
    val steps: List<ToolStepItem> = emptyList(),
    val attachments: List<MessageAttachmentSummary> = emptyList(),
    val timestampMs: Long? = null,
    val isEvent: Boolean = false,
)

data class ApprovalItem(
    val id: String,
    val botId: String?,
    val sessionId: String?,
    val title: String,
    val detail: String,
    val toolName: String?,
)

data class BotRuntimeDetail(
    val memorySummary: String? = null,
    val memoryCount: Int = 0,
    val tokens24h: Int = 0,
    val tokensTotal: Int = 0,
    val isLoading: Boolean = false,
)

data class ActiveConversation(
    val kind: ConversationKind,
    val id: String,
    val sessionId: String,
    val title: String,
    val subtitle: String,
    val colorName: String,
)

object DSColors {
    val Accent = Color(0xFF4D6BFE)
    val AccentDark = Color(0xFF6A84FF)
    val Green = Color(0xFF10B981)
    val StarGold = Color(0xFFFFB020)

    private val legacy = mapOf(
        "kimi" to "charcoal", "zai" to "graphite", "minimax" to "rose",
        "stepfun" to "sky", "mimo" to "tangerine", "qwen" to "cobalt",
    )

    fun ink(name: String?, dark: Boolean = false): Color {
        val raw = name?.lowercase().orEmpty()
        val key = legacy[raw] ?: raw
        return when (key) {
            "deepseek" -> if (dark) Color(0xFF6A84FF) else Color(0xFF4D6BFE)
            "charcoal" -> if (dark) Color(0xFFF1F2F4) else Color(0xFF141416)
            "graphite" -> if (dark) Color(0xFFD6D6DA) else Color(0xFF2D2D2D)
            "rose" -> if (dark) Color(0xFFFF5A7A) else Color(0xFFEC2F6B)
            "sky" -> if (dark) Color(0xFF2EE6E0) else Color(0xFF0AA8D6)
            "tangerine" -> if (dark) Color(0xFFFF8A2E) else Color(0xFFFF6900)
            "cobalt" -> if (dark) Color(0xFF5C78FF) else Color(0xFF082DFF)
            "brown" -> if (dark) Color(0xFF7C5332) else Color(0xFF9A6B44)
            "red" -> if (dark) Color(0xFFE02135) else Color(0xFFFF3E51)
            "orange" -> if (dark) Color(0xFFFF5E00) else Color(0xFFFF6B1A)
            "yellow", "amber", "gold" -> if (dark) Color(0xFFF59E0B) else Color(0xFFFFB020)
            "green", "emerald", "teal" -> Color(0xFF10B981)
            "cyan" -> if (dark) Color(0xFF0891B2) else Color(0xFF06B6D4)
            "blue", "indigo" -> if (dark) Color(0xFF3B82F6) else Color(0xFF2563EB)
            "violet", "purple" -> if (dark) Color(0xFF7C3AED) else Color(0xFF8B5CF6)
            "magenta", "pink" -> Color(0xFFF43F85)
            "gray" -> if (dark) Color(0xFF6E737B) else Color(0xFF8A8F98)
            "aurora" -> if (dark) Color(0xFF2EE6E0) else Color(0xFF00B8D4)
            else -> {
                if (raw.startsWith("#") && raw.length == 7) {
                    val v = raw.substring(1).toLongOrNull(16)
                    if (v != null) Color(0xFF000000L or v) else Accent
                } else Accent
            }
        }
    }
}
