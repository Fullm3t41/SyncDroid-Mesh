package com.syncdroid.shared.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChatSendPlanTest {
    private val day = CHAT_FULL_RESEND_INTERVAL_MILLIS
    private val now = 1_000L * day

    @Test
    fun aPeerHeardFromForTheFirstTimeGetsTheWholeHistory() {
        val plan = planChatSend(previous = null, newestLocalOrder = 40, nowMillis = now)
        assertNull(plan.afterLocalOrder)
        assertEquals(ChatSentMark(40, now), plan.markOnceReceived)
    }

    @Test
    fun afterThatAPeerGetsOnlyWhatReachedThisDeviceSince() {
        val plan = planChatSend(ChatSentMark(40, now - day / 2), newestLocalOrder = 43, nowMillis = now)
        assertEquals(40, plan.afterLocalOrder)
        // The time of the last whole send carries over, so the daily resend still comes round.
        assertEquals(ChatSentMark(43, now - day / 2), plan.markOnceReceived)
    }

    @Test
    fun withNothingNewNothingIsSent() {
        val plan = planChatSend(ChatSentMark(40, now - 1), newestLocalOrder = 40, nowMillis = now)
        assertEquals(40, plan.afterLocalOrder)
    }

    @Test
    fun theWholeHistoryGoesOutAgainOnceADay() {
        assertNull(planChatSend(ChatSentMark(40, now - day), 40, now).afterLocalOrder)
        assertEquals(40, planChatSend(ChatSentMark(40, now - day + 1), 40, now).afterLocalOrder)
    }

    @Test
    fun aMarkThatCannotBeTrustedSendsTheWholeHistory() {
        // The clock went backwards.
        assertNull(planChatSend(ChatSentMark(40, now + 60_000), 40, now).afterLocalOrder)
        // Local order went backwards: the database was rebuilt and its rows numbered again.
        assertNull(planChatSend(ChatSentMark(40, now - 1), 12, now).afterLocalOrder)
    }

    @Test
    fun aMarkSurvivesBeingStoredAsText() {
        val mark = ChatSentMark(1_234, now)
        assertEquals(mark, decodeChatSentMark(mark.encode()))
        listOf(null, "", "12", "a,b", "12,13,14", "-1,5").forEach { assertNull(decodeChatSentMark(it), "Read $it") }
    }
}
