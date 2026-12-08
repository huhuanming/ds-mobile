package com.dsmobile.app.store

import android.content.Context
import com.dsmobile.app.model.ActiveConversation
import com.dsmobile.app.network.BotRequestRejected
import com.dsmobile.app.network.RelayClient
import com.dsmobile.app.network.arrayOrNull
import com.dsmobile.app.network.objectOrNull
import com.dsmobile.app.network.primitiveOrNull
import com.dsmobile.app.network.requireBotValue
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

internal data class RelayNotice(
    val sequence: Long?,
    val time: Long?,
    val kind: String?,
    val botId: String?,
    val roomId: String?,
    val sessionId: String?,
    val title: String,
    val text: String,
) {
    val key: String? get() = time?.let { timestamp -> sequence?.let { "$timestamp:$it" } }
    val targetId: String? get() = roomId ?: botId ?: sessionId
    val needsAttention get() = kind in attentionKinds

    fun isFor(conversation: ActiveConversation?): Boolean =
        conversation != null && (targetId == conversation.id || sessionId == conversation.sessionId)

    companion object {
        private val attentionKinds = setOf("approval", "question", "secret", "connector", "handoff")

        fun parse(value: JsonObject): RelayNotice {
            fun field(key: String) = value[key]?.primitiveOrNull?.contentOrNull
            val sender = field("name") ?: "DS Bot"
            val kind = field("kind")
            val title = when (kind) {
                "approval" -> "$sender 需要审批"
                "group" -> field("title") ?: sender
                else -> sender
            }
            return RelayNotice(
                sequence = value["seq"]?.primitiveOrNull?.longOrNull,
                time = value["time"]?.primitiveOrNull?.longOrNull,
                kind = kind,
                botId = field("botId"),
                roomId = field("roomId"),
                sessionId = field("sessionId"),
                title = title,
                text = field("text")?.takeIf { it.isNotBlank() }
                    ?: if (kind == "approval") "有新的权限审批" else "收到新消息",
            )
        }
    }
}

@Serializable
internal data class NoticeCheckpoint(
    val boot: String? = null,
    val sequence: Long = 0,
    val recent: List<String> = emptyList(),
) {
    fun record(notice: RelayNotice): NoticeCheckpoint {
        val key = notice.key ?: return this
        return copy(recent = (recent + key).takeLast(400))
    }

    fun contains(notice: RelayNotice) = notice.key?.let(recent::contains) == true

    fun advance(boot: String, sequence: Long, notices: List<RelayNotice>, deliver: (RelayNotice) -> Unit): NoticeCheckpoint {
        if (this.boot == boot && this.sequence > sequence) return this

        var checkpoint = this
        for (notice in notices) {
            if (checkpoint.contains(notice)) continue
            // Establish a baseline on first use without notifying the past history.
            if (this.boot != null) deliver(notice)
            checkpoint = checkpoint.record(notice)
        }
        return checkpoint.copy(boot = boot, sequence = sequence)
    }
}

internal class RelayNoticeDelivery(private val context: Context) {
    private val prefs = context.getSharedPreferences("dsmobile_notices", Context.MODE_PRIVATE)
    private val readPrefs = context.getSharedPreferences("dsmobile_read_state", Context.MODE_PRIVATE)
    private val diagnostics = DiagnosticLog.get(context)

    suspend fun sync(
        client: RelayClient,
        hostId: String,
        isCurrent: () -> Boolean,
        shouldNotify: (RelayNotice) -> Boolean,
    ): Boolean {
        val checkpoint = load(hostId)
        val payload = buildJsonObject {
            checkpoint.boot?.let { put("boot", JsonPrimitive(it)) }
            put("since", JsonPrimitive(checkpoint.sequence))
        }
        val response = try {
            client.callBot("notices", payload).requireBotValue()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: BotRequestRejected) {
            return false
        } catch (failure: Exception) {
            diagnostics.record("notice.sync_failed", failure)
            return false
        }
        val boot = response["boot"]?.primitiveOrNull?.contentOrNull ?: return false
        val sequence = response["seq"]?.primitiveOrNull?.longOrNull ?: return false
        val notices = response["notices"]?.arrayOrNull
            ?.mapNotNull { it.objectOrNull?.let(RelayNotice::parse) } ?: return false
        synchronized(this) {
            if (!isCurrent()) return false
            val updated = load(hostId).advance(boot, sequence, notices) { notice ->
                val readAt = notice.targetId?.let { Double.fromBits(readPrefs.getLong(it, 0L)) } ?: 0.0
                if (shouldNotify(notice) && (notice.needsAttention || (notice.time ?: 0L) > readAt)) post(notice)
            }
            save(hostId, updated)
        }
        return true
    }

    @Synchronized
    fun handleLive(hostId: String, notice: RelayNotice, shouldNotify: (RelayNotice) -> Boolean) {
        val checkpoint = load(hostId)
        if (checkpoint.contains(notice)) return
        if (shouldNotify(notice)) post(notice)
        if (notice.key != null) save(hostId, checkpoint.record(notice))
    }

    private fun post(notice: RelayNotice) {
        val id = ("relay:${notice.kind.orEmpty()}:${notice.targetId ?: notice.title}").hashCode()
        NotificationHelper.notify(context, id, notice.title, notice.text)
    }

    private fun load(hostId: String): NoticeCheckpoint =
        prefs.getString(hostId, null)?.let { runCatching { Json.decodeFromString<NoticeCheckpoint>(it) }.getOrNull() }
            ?: NoticeCheckpoint()

    private fun save(hostId: String, checkpoint: NoticeCheckpoint) {
        prefs.edit().putString(hostId, Json.encodeToString(NoticeCheckpoint.serializer(), checkpoint)).apply()
    }
}
