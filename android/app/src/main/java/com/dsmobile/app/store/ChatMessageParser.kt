package com.dsmobile.app.store

import com.dsmobile.app.model.ChatMessageItem
import com.dsmobile.app.model.MessageAttachmentSummary
import com.dsmobile.app.model.ToolStepItem
import com.dsmobile.app.network.arrayOrNull
import com.dsmobile.app.network.objectOrNull
import com.dsmobile.app.network.primitiveOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

internal object ChatMessageParser {
    fun parseMessages(value: JsonObject): List<ChatMessageItem> {
        val rawList = value["items"]?.arrayOrNull
            ?: value["messages"]?.arrayOrNull
            ?: value["turns"]?.arrayOrNull
            ?: value["rows"]?.arrayOrNull
            ?: error("Missing chat message array")
        return rawList.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { parseSingleMessage(it, idx) }
        }
    }

    fun parseSingleMessage(obj: JsonObject, idx: Int): ChatMessageItem? {
        val seqId = obj["seq"]?.primitiveOrNull?.intOrNull?.let { seq ->
            val blk = obj["block"]?.primitiveOrNull?.intOrNull ?: 0
            "seq-$seq-$blk"
        }
        val id = obj["id"]?.primitiveOrNull?.contentOrNull ?: seqId ?: "msg-$idx"
        val kind = obj["kind"]?.primitiveOrNull?.contentOrNull ?: obj["role"]?.primitiveOrNull?.contentOrNull ?: "bot"
        val text = extractText(obj)
        val attachments = extractAttachments(obj, id)
        if (text.isEmpty() && attachments.isEmpty() && kind != "event") return null
        val steps = obj["steps"]?.arrayOrNull?.mapIndexedNotNull { sIdx, sElem ->
            val sObj = sElem as? JsonObject ?: return@mapIndexedNotNull null
            ToolStepItem(
                id = "$id-s$sIdx",
                name = sObj["name"]?.primitiveOrNull?.contentOrNull ?: sObj["tool"]?.primitiveOrNull?.contentOrNull ?: sObj["kind"]?.primitiveOrNull?.contentOrNull ?: "tool",
                summary = sObj["summary"]?.primitiveOrNull?.contentOrNull ?: sObj["input"]?.primitiveOrNull?.contentOrNull ?: sObj["text"]?.primitiveOrNull?.contentOrNull ?: "",
                status = sObj["status"]?.primitiveOrNull?.contentOrNull ?: "ok",
            )
        } ?: emptyList()

        val ts = obj["time"]?.primitiveOrNull?.doubleOrNull ?: obj["timestamp"]?.primitiveOrNull?.doubleOrNull
        return ChatMessageItem(
            id = id,
            kind = kind,
            senderName = obj["name"]?.primitiveOrNull?.contentOrNull ?: obj["senderName"]?.primitiveOrNull?.contentOrNull,
            senderColor = obj["color"]?.primitiveOrNull?.contentOrNull,
            text = text.ifEmpty { obj["event"]?.primitiveOrNull?.contentOrNull ?: "" },
            thinking = obj["thinking"]?.primitiveOrNull?.contentOrNull ?: obj["reasoning"]?.primitiveOrNull?.contentOrNull,
            thinkingMs = obj["thinkingMs"]?.primitiveOrNull?.intOrNull ?: obj["duration"]?.primitiveOrNull?.intOrNull,
            steps = steps,
            attachments = attachments,
            timestampMs = ts?.let { if (it > 1e12) it.toLong() else (it * 1000).toLong() },
            isEvent = kind == "event",
        )
    }

    private fun extractAttachments(obj: JsonObject, messageId: String): List<MessageAttachmentSummary> {
        val out = mutableListOf<MessageAttachmentSummary>()
        val imageRefs = obj["imageRefs"]?.arrayOrNull ?: obj["images"]?.arrayOrNull
        imageRefs?.forEachIndexed { i, elem ->
            val img = elem as? JsonObject ?: return@forEachIndexed
            val attId = img["attachmentId"]?.primitiveOrNull?.contentOrNull ?: "$messageId-img-$i"
            val name = img["name"]?.primitiveOrNull?.contentOrNull ?: "图片 ${i + 1}"
            out.add(MessageAttachmentSummary(attId, "image", name, img["bytes"]?.primitiveOrNull?.intOrNull))
        }
        // DS Bot can return an image count without attachment metadata for older messages.
        if (imageRefs.isNullOrEmpty() && (obj["images"]?.primitiveOrNull?.intOrNull ?: 0) > 0) {
            out.add(MessageAttachmentSummary("$messageId-img-0", "image", "图片"))
        }
        val fileRefs = obj["fileRefs"]?.arrayOrNull ?: obj["files"]?.arrayOrNull
        fileRefs?.forEachIndexed { i, elem ->
            val f = elem as? JsonObject ?: return@forEachIndexed
            val attId = f["attachmentId"]?.primitiveOrNull?.contentOrNull ?: "$messageId-file-$i"
            val name = f["name"]?.primitiveOrNull?.contentOrNull ?: "文件 ${i + 1}"
            val lower = name.lowercase()
            val isVideo = lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".m4v") || lower.endsWith(".webm")
            out.add(MessageAttachmentSummary(attId, if (isVideo) "video" else "file", name, f["bytes"]?.primitiveOrNull?.intOrNull))
        }
        return out
    }

    private fun extractText(obj: JsonObject): String {
        obj["text"]?.primitiveOrNull?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { return it }
        obj["content"]?.primitiveOrNull?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { return it }
        obj["content"]?.arrayOrNull?.let { arr ->
            val joined = arr.mapNotNull { it.objectOrNull?.get("text")?.primitiveOrNull?.contentOrNull }.joinToString("\n")
            if (joined.isNotEmpty()) return joined
        }
        obj["texts"]?.arrayOrNull?.mapNotNull { it.primitiveOrNull?.contentOrNull }
            ?.joinToString("\n")?.takeIf { it.isNotEmpty() }?.let { return it }
        obj["reply"]?.primitiveOrNull?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { return it }
        return ""
    }
}
