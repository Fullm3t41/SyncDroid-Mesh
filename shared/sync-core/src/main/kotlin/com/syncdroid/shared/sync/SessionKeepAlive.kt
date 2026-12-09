package com.syncdroid.shared.sync

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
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
    private val stop = ThreadLocal<WorkStop?>()

    /**
     * Counts one step. In a sync that has been asked to stop (see [stoppedBy]) it throws instead,
     * which is how a scan or copy that never touches the network gets interrupted.
     */
    fun beat() {
        steps.incrementAndGet()
        if (stop.get()?.requested == true) throw WorkStoppedException()
    }

    fun count(): Long = steps.get()

    /** A coroutine context in which [beat] throws once [workStop] has been requested. */
    fun stoppedBy(workStop: WorkStop): CoroutineContext = stop.asContextElement(workStop)
}

/**
 * Asks one sync to give way to something the user is waiting for, such as deleting a file. A sync
 * can spend many minutes on a large folder; the user's own action should not queue behind it.
 */
class WorkStop {
    private val flag = AtomicBoolean(false)

    val requested: Boolean get() = flag.get()

    /** Returns true the first time it is called. */
    fun request(): Boolean = flag.compareAndSet(false, true)
}

/**
 * Local sync work was stopped part-way. Deliberately not an IOException or IllegalStateException:
 * scans skip a folder that fails with one of those, and a stopped scan must end the sync instead.
 */
class WorkStoppedException(cause: Throwable? = null) : RuntimeException("Sync stopped for a file action", cause)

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
