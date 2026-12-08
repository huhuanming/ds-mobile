package com.dsmobile.app

import com.dsmobile.app.store.NoticeCheckpoint
import com.dsmobile.app.store.RelayNotice
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayNoticesTest {
    @Test
    fun firstSyncEstablishesBaselineWithoutPostingHistoricalNotices() {
        val history = notice(5)
        val posted = mutableListOf<RelayNotice>()
        val checkpoint = NoticeCheckpoint().advance("host-boot", 5, listOf(history), posted::add)

        assertTrue(posted.isEmpty())
        assertTrue(checkpoint.contains(history))
        assertEquals(5L, checkpoint.sequence)
    }

    @Test
    fun reconnectDeliversMissingNoticeButSkipsTheOneThatArrivedLive() {
        val missed = notice(6)
        val alreadyLive = notice(7)
        val initial = NoticeCheckpoint(boot = "host-boot", sequence = 5).record(alreadyLive)
        val posted = mutableListOf<RelayNotice>()
        val checkpoint = initial.advance("host-boot", 7, listOf(missed, alreadyLive), posted::add)

        assertEquals(listOf(missed), posted)
        assertEquals(7L, checkpoint.sequence)
        assertTrue(checkpoint.contains(missed))
    }

    @Test
    fun aHostRestartCanReuseSequenceNumbers() {
        val previous = notice(2, time = 1000)
        val fresh = notice(2, time = 2000)
        val posted = mutableListOf<RelayNotice>()
        val checkpoint = NoticeCheckpoint("before", 9).record(previous)
            .advance("after", 2, listOf(fresh), posted::add)

        assertEquals(listOf(fresh), posted)
        assertEquals("after", checkpoint.boot)
        assertEquals(2L, checkpoint.sequence)
    }

    @Test
    fun approvalDoesNotGetTreatedAsAnOrdinaryMessage() {
        val payload = Json.parseToJsonElement(
            """{"seq":9,"time":1000,"kind":"approval","name":"Fixture Bot","botId":"bot","roomId":"room","text":"approve"}""",
        ).jsonObject
        val result = RelayNotice.parse(payload)

        assertEquals("Fixture Bot 需要审批", result.title)
        assertEquals("room", result.targetId)
        assertTrue(result.needsAttention)
    }

    private fun notice(sequence: Long, time: Long = sequence * 1000) =
        RelayNotice(sequence, time, "message", "fixture", null, null, "Fixture Bot", "Fixture")
}
