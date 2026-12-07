package com.syncdroid.shared.sync

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Counts steps of slow local work: files looked at during a scan, blocks hashed, received data
 * written out. A session uses it to tell a peer that is waiting on this device "still working"
 * rather than leaving it to give up after five silent minutes.
 *
 * It is deliberately one counter for the whole app. A session that is waiting for another
 * session's scan to finish is waiting on real work too, and a counter costs nothing to bump from
 * loops that run millions of times.
 */
object LocalWorkPulse {
    private val steps = AtomicLong()

    fun beat() {
        steps.incrementAndGet()
    }

    fun count(): Long = steps.get()
}

/** How often a working device tells a waiting peer it is still there. */
const val KEEP_ALIVE_INTERVAL_MILLIS = 20_000L

/**
 * Runs [block], sending a keep-alive whenever an interval passes in which this device did local
 * work but sent the peer nothing.
 *
 * A keep-alive is only ever sent for work that moved forward. A scan that has hung makes no
 * progress, sends nothing, and is still dropped by the peer at its inactivity limit.
 *
 * @param enabled whether the peer has said it understands keep-alives; older versions treat one
 *   as a broken message and fail the sync, so they are never sent one.
 */
suspend fun <T> withSessionKeepAlive(
    enabled: Boolean,
    lastSentAtMillis: () -> Long,
    sendKeepAlive: suspend () -> Unit,
    intervalMillis: Long = KEEP_ALIVE_INTERVAL_MILLIS,
    workCount: () -> Long = LocalWorkPulse::count,
    block: suspend () -> T,
): T {
    if (!enabled) return block()
    return coroutineScope {
        // The work being reported on usually blocks its own thread, so this runs on another.
        val heartbeat = launch(Dispatchers.IO) {
            var seen = workCount()
            while (isActive) {
                delay(intervalMillis)
                val now = workCount()
                val worked = now != seen
                seen = now
                if (!worked || System.currentTimeMillis() - lastSentAtMillis() < intervalMillis) continue
                try {
                    sendKeepAlive()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The connection has gone; the session finds that out for itself.
                    return@launch
                }
            }
        }
        try {
            block()
        } finally {
            heartbeat.cancel()
        }
    }
}
