package com.syncdroid.shared.protocol

/**
 * What this device has sent one peer of the mesh chat: every message it held up to
 * [throughLocalOrder], and when it last sent the whole history.
 *
 * Local order is the order messages reached this device, not the time they were written. A message
 * written offline days ago arrives after everything already held here, so it is still sent on.
 */
data class ChatSentMark(val throughLocalOrder: Long, val fullSentAtMillis: Long)

/** Which chat messages one session sends a peer, and what to remember once the peer has them. */
data class ChatSendPlan(
    /** Send only messages that reached this device after this local order; null sends everything. */
    val afterLocalOrder: Long?,
    /** Keep this once the peer has shown it took the messages in, and not before. */
    val markOnceReceived: ChatSentMark,
)

/**
 * Plans the chat a session sends a peer. Every session used to send the whole history, up to 5,000
 * messages, even when the peer already had all of them.
 *
 * The whole history still goes out to a peer heard from for the first time, once a day after that,
 * and whenever the mark cannot be trusted: the clock went backwards, or local order went backwards
 * because the database was rebuilt. The daily resend also heals a peer that lost messages, such as
 * one restored from a backup, without any change to what peers send each other.
 */
fun planChatSend(previous: ChatSentMark?, newestLocalOrder: Long, nowMillis: Long): ChatSendPlan {
    if (previous == null ||
        nowMillis - previous.fullSentAtMillis !in 0 until CHAT_FULL_RESEND_INTERVAL_MILLIS ||
        previous.throughLocalOrder > newestLocalOrder
    ) {
        return ChatSendPlan(afterLocalOrder = null, markOnceReceived = ChatSentMark(newestLocalOrder, nowMillis))
    }
    return ChatSendPlan(
        afterLocalOrder = previous.throughLocalOrder,
        markOnceReceived = ChatSentMark(newestLocalOrder, previous.fullSentAtMillis),
    )
}

/** How often a peer is sent the whole chat history even when it should already have it. */
const val CHAT_FULL_RESEND_INTERVAL_MILLIS = 24L * 60 * 60 * 1_000

/** Stores a mark as text, for settings files. */
fun ChatSentMark.encode(): String = "$throughLocalOrder,$fullSentAtMillis"

/** Reads a mark stored by [encode]; null for anything else, which sends the whole history once. */
fun decodeChatSentMark(text: String?): ChatSentMark? {
    val parts = text?.split(',')?.takeIf { it.size == 2 } ?: return null
    val through = parts[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
    val fullAt = parts[1].toLongOrNull() ?: return null
    return ChatSentMark(through, fullAt)
}
