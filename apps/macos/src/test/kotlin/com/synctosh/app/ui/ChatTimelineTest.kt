package com.synctosh.app.ui

import com.syncdroid.shared.ui.CHAT_RECENT_WINDOW_MILLIS
import com.syncdroid.shared.ui.ChatTimelineItem
import com.syncdroid.shared.ui.chatMonthName
import com.syncdroid.shared.ui.chatMonthRange
import com.syncdroid.shared.ui.chatTimeline
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChatTimelineTest {
    private val zone = ZoneOffset.UTC
    private fun at(year: Int, month: Int, day: Int) = LocalDateTime.of(year, month, day, 12, 0).toInstant(zone).toEpochMilli()
    private val now = at(2026, 12, 15)

    private data class Msg(val id: String, val at: Long)
    private fun timeline(messages: List<Msg>, showEarlier: Boolean, toggled: Set<Int> = emptySet()) =
        chatTimeline(messages, Msg::at, Msg::id, now, zone, showEarlier, toggled)
    private fun List<ChatTimelineItem<Msg>>.describe() = map { item ->
        when (item) {
            is ChatTimelineItem.Message -> item.message.id
            is ChatTimelineItem.Earlier -> "earlier ${item.count}${if (item.open) " open" else ""}"
            is ChatTimelineItem.Year -> "${item.year} (${item.count})${if (item.open) " open" else ""}"
            is ChatTimelineItem.Month -> "${item.month}"
            ChatTimelineItem.Recent -> "recent"
        }
    }

    private val history = listOf(
        Msg("2024-jun", at(2024, 6, 2)),
        Msg("2025-mar-a", at(2025, 3, 4)),
        Msg("2025-mar-b", at(2025, 3, 20)),
        Msg("2025-nov", at(2025, 11, 9)),
        Msg("2026-feb", at(2026, 2, 1)),
        Msg("2026-oct", at(2026, 10, 30)),
        Msg("2026-dec", at(2026, 12, 14)),
    )

    @Test
    fun withNoOlderMessagesTheChatLooksAsItAlwaysDid() {
        val recent = listOf(Msg("a", at(2026, 11, 20)), Msg("b", at(2026, 12, 14)))
        assertEquals(listOf("a", "b"), timeline(recent, showEarlier = false).describe())
        assertEquals(listOf("a", "b"), timeline(recent, showEarlier = true).describe())
    }

    @Test
    fun messagesOlderThan30DaysWaitBehindOneRow() {
        assertEquals(listOf("earlier 6", "2026-dec"), timeline(history, showEarlier = false).describe())
        val earlier = timeline(history, showEarlier = false).first() as ChatTimelineItem.Earlier
        assertEquals(at(2024, 6, 2), earlier.firstMillis)
        assertEquals(at(2026, 10, 30), earlier.lastMillis)
    }

    @Test
    fun theBoundaryIsExactly30Days() {
        val edge = listOf(Msg("old", now - CHAT_RECENT_WINDOW_MILLIS - 1), Msg("kept", now - CHAT_RECENT_WINDOW_MILLIS))
        assertEquals(listOf("earlier 1", "kept"), timeline(edge, showEarlier = false).describe())
    }

    @Test
    fun openedHistoryIsArchivedByYearWithOnlyTheLatestYearOpen() {
        assertEquals(
            listOf(
                "earlier 6 open",
                "2024 (1)",
                "2025 (3)",
                "2026 (2) open", "2026-02", "2026-feb", "2026-10", "2026-oct",
                "recent", "2026-dec",
            ),
            timeline(history, showEarlier = true).describe(),
        )
    }

    @Test
    fun aYearCanBeOpenedAndTheLatestOneClosed() {
        assertEquals(
            listOf(
                "earlier 6 open",
                "2024 (1)",
                "2025 (3) open", "2025-03", "2025-mar-a", "2025-mar-b", "2025-11", "2025-nov",
                "2026 (2)",
                "recent", "2026-dec",
            ),
            timeline(history, showEarlier = true, toggled = setOf(2025, 2026)).describe(),
        )
    }

    @Test
    fun keysAreUniqueSoTheListCanTrackRows() {
        val items = timeline(history, showEarlier = true, toggled = setOf(2024, 2025))
        assertEquals(items.size, items.map { it.key }.toSet().size)
        assertTrue(items.none { it is ChatTimelineItem.Recent } || items.last() !is ChatTimelineItem.Recent)
    }

    @Test
    fun theRangeOfOlderMessagesReadsNaturally() {
        assertEquals("Mar–Nov 2026", chatMonthRange(at(2026, 3, 1), at(2026, 11, 2), zone, Locale.UK))
        assertEquals("Nov 2025–Feb 2026", chatMonthRange(at(2025, 11, 1), at(2026, 2, 2), zone, Locale.UK))
        assertEquals("Nov 2026", chatMonthRange(at(2026, 11, 1), at(2026, 11, 20), zone, Locale.UK))
        assertEquals("March", chatMonthName(YearMonth.of(2025, 3), Locale.UK))
    }
}
