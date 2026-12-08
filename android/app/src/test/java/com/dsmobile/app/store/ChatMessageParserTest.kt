package com.dsmobile.app.store

import com.dsmobile.app.network.BotRequestRejected
import com.dsmobile.app.network.requireBotValue
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageParserTest {
    @Test
    fun imageCountDoesNotPreventThePageFromLoading() {
        val messages = parse(
            """
            {"ok":true,"value":{"items":[
                {"seq":21,"kind":"user","text":"","images":1,"imageRefs":[
                    {"attachmentId":"photo","name":"fixture.png"}
                ]},
                {"seq":22,"kind":"bot","text":"reply"}
            ]}}
            """,
        )

        assertEquals(listOf("seq-21-0", "seq-22-0"), messages.map { it.id })
        assertEquals("photo", messages.first().attachments.single().id)
        assertEquals("reply", messages.last().text)
    }

    @Test
    fun legacyAttachmentsAndAttachmentOnlyMessagesStillDisplay() {
        val messages = parse(
            """
            {"ok":true,"value":{"messages":[
                {"id":"legacy","images":[{"attachmentId":"legacy-photo"}],"files":[{"name":"notes.txt"}]},
                {"id":"image-count","images":2,"imageRefs":null},
                {"id":"video","fileRefs":[{"attachmentId":"movie","name":"clip.mp4"}]}
            ]}}
            """,
        )

        assertEquals(listOf("image", "file"), messages[0].attachments.map { it.kind })
        assertEquals("image", messages[1].attachments.single().kind)
        assertEquals("video", messages[2].attachments.single().kind)
    }

    @Test
    fun optionalFieldsWithDifferentShapesDoNotDropGoodRows() {
        val messages = parse(
            """
            {"ok":true,"value":{"items":null,"rows":[
                42,
                {"id":"split","text":null,"content":[{"text":null},{"text":"good text"}],
                 "files":false,"steps":[{"name":"read","input":{"path":"fixture"}}]},
                {"id":"post","name":null,"texts":["first",null,"second"]}
            ]}}
            """,
        )

        assertEquals(listOf("good text", "first\nsecond"), messages.map { it.text })
        assertEquals("read", messages.first().steps.single().name)
        assertEquals("", messages.first().steps.single().summary)
    }

    @Test
    fun validEmptyPageIsDistinctFromRejectedOrInvalidReply() {
        assertTrue(parse("""{"ok":true,"value":{"items":[]}}""").isEmpty())
        assertThrows(BotRequestRejected::class.java) {
            parse("""{"ok":false,"error":{"message":"private server error"}}""")
        }
        assertThrows(IllegalStateException::class.java) {
            parse("""{"ok":true,"value":{"items":123}}""")
        }
    }

    private fun parse(response: String) =
        ChatMessageParser.parseMessages(Json.parseToJsonElement(response).requireBotValue())
}
