package com.syncdroid.shared.ui

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** How long a chat message stays in view before it moves into the collapsed history. */
const val CHAT_RECENT_WINDOW_MILLIS = 30L * 24 * 60 * 60 * 1_000

/**
 * One row of the chat list. Messages from the last 30 days are always shown. Older ones sit behind
 * a single row that opens them for this visit to the chat, grouped by calendar year and month.
 */
sealed interface ChatTimelineItem<out T> {
    /** A stable key for the list, unique among the items of one timeline. */
    val key: String

    data class Message<T>(val message: T, override val key: String) : ChatTimelineItem<T>

    /** Opens or closes the older messages. [firstMillis] and [lastMillis] bound them. */
    data class Earlier(
        val count: Int,
        val firstMillis: Long,
        val lastMillis: Long,
        val open: Boolean,
    ) : ChatTimelineItem<Nothing> {
        override val key: String get() = "earlier"
    }

    /** Heads one calendar year of older messages. A closed year shows only this row. */
    data class Year(val year: Int, val count: Int, val open: Boolean) : ChatTimelineItem<Nothing> {
        override val key: String get() = "year:$year"
    }

    data class Month(val month: YearMonth) : ChatTimelineItem<Nothing> {
        override val key: String get() = "month:$month"
    }

    /** Marks where the older messages end and the last 30 days begin. */
    data object Recent : ChatTimelineItem<Nothing> {
        override val key: String get() = "recent"
    }
}

/**
 * Lays out [messages], given oldest first, for the chat list.
 *
 * @param showEarlier whether the user opened the older messages on this visit.
 * @param toggledYears years the user opened or closed. By default the latest year of older
 *   messages is open and the years before it are closed.
 */
fun <T> chatTimeline(
    messages: List<T>,
    createdAtMillis: (T) -> Long,
    key: (T) -> String,
    nowMillis: Long,
    zone: ZoneId,
    showEarlier: Boolean,
    toggledYears: Set<Int> = emptySet(),
): List<ChatTimelineItem<T>> {
    val cutoff = nowMillis - CHAT_RECENT_WINDOW_MILLIS
    val (earlier, recent) = messages.partition { createdAtMillis(it) < cutoff }
    fun message(value: T) = ChatTimelineItem.Message(value, "message:${key(value)}")
    if (earlier.isEmpty()) return recent.map(::message)

    val items = mutableListOf<ChatTimelineItem<T>>(
        ChatTimelineItem.Earlier(earlier.size, createdAtMillis(earlier.first()), createdAtMillis(earlier.last()), showEarlier),
    )
    if (showEarlier) {
        val byMonth = earlier.groupBy { YearMonth.from(Instant.ofEpochMilli(createdAtMillis(it)).atZone(zone)) }
        val byYear = byMonth.keys.groupBy(YearMonth::getYear).toSortedMap()
        val latestYear = byYear.lastKey()
        byYear.forEach { (year, months) ->
            val open = (year == latestYear) != (year in toggledYears)
            items += ChatTimelineItem.Year(year, months.sumOf { byMonth.getValue(it).size }, open)
            if (open) months.sorted().forEach { month ->
                items += ChatTimelineItem.Month(month)
                byMonth.getValue(month).mapTo(items, ::message)
            }
        }
        if (recent.isNotEmpty()) items += ChatTimelineItem.Recent
    }
    recent.mapTo(items, ::message)
    return items
}

/** "Mar–Nov 2026", "Nov 2025–Feb 2026" or "Nov 2026": the months older messages span. */
fun chatMonthRange(firstMillis: Long, lastMillis: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
    val first = YearMonth.from(Instant.ofEpochMilli(firstMillis).atZone(zone))
    val last = YearMonth.from(Instant.ofEpochMilli(lastMillis).atZone(zone))
    fun name(month: YearMonth) = month.month.getDisplayName(TextStyle.SHORT, locale)
    return when {
        first == last -> "${name(first)} ${first.year}"
        first.year == last.year -> "${name(first)}–${name(last)} ${last.year}"
        else -> "${name(first)} ${first.year}–${name(last)} ${last.year}"
    }
}

/** "March", or "March 2025" when [withYear]. */
fun chatMonthName(month: YearMonth, locale: Locale = Locale.getDefault(), withYear: Boolean = false): String {
    val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
    return if (withYear) "$name ${month.year}" else name
}

/** "1 message", "312 messages". */
fun chatMessageCount(count: Int): String = if (count == 1) "1 message" else "$count messages"
