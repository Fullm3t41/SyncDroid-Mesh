package com.syncdroid.shared.sync

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class SessionKeepAliveTest {
    private val interval = 40L

    @Test
    fun aDeviceThatIsWorkingButSilentKeepsThePeerInformed() = runBlocking {
        val work = AtomicLong()
        val sent = AtomicInteger()

        val result = withSessionKeepAlive(true, { 0L }, { sent.incrementAndGet() }, interval, work::get) {
            // A scan: the thread is busy the whole time and nothing goes to the peer.
            val until = System.nanoTime() + 400_000_000
            while (System.nanoTime() < until) { work.incrementAndGet(); Thread.sleep(2) }
            "scanned"
        }

        assertEquals("scanned", result)
        assertTrue(sent.get() >= 3, "Sent ${sent.get()} keep-alives in ten intervals")
    }

    @Test
    fun aDeviceThatHasStoppedMakingProgressSaysNothing() = runBlocking {
        val sent = AtomicInteger()

        // A hung scan must still be dropped by the peer at its inactivity limit.
        withSessionKeepAlive(true, { 0L }, { sent.incrementAndGet() }, interval, { 7L }) { delay(400) }

        assertEquals(0, sent.get())
    }

    @Test
    fun anOlderPeerIsNeverSentOne() = runBlocking {
        val work = AtomicLong()
        val sent = AtomicInteger()

        withSessionKeepAlive(false, { 0L }, { sent.incrementAndGet() }, interval, work::get) {
            repeat(100) { work.incrementAndGet(); delay(4) }
        }

        assertEquals(0, sent.get())
    }

    @Test
    fun nothingExtraIsSentWhileRealMessagesAreFlowing() = runBlocking {
        val work = AtomicLong()
        val sent = AtomicInteger()

        withSessionKeepAlive(true, System::currentTimeMillis, { sent.incrementAndGet() }, interval, work::get) {
            repeat(100) { work.incrementAndGet(); delay(4) }
        }

        assertEquals(0, sent.get())
    }

    @Test
    fun aLostConnectionEndsTheKeepAlivesNotTheSync() = runBlocking {
        val work = AtomicLong()
        val attempts = AtomicInteger()

        val result = withSessionKeepAlive(true, { 0L }, { attempts.incrementAndGet(); error("socket closed") }, interval, work::get) {
            repeat(100) { work.incrementAndGet(); delay(4) }
            "the session reports its own failure"
        }

        assertEquals("the session reports its own failure", result)
        assertEquals(1, attempts.get())
    }

    @Test
    fun aFailedSyncStillFailsAndStopsTheKeepAlives() = runBlocking {
        val work = AtomicLong()
        val sent = AtomicInteger()

        assertFailsWith<IllegalStateException> {
            withSessionKeepAlive(true, { 0L }, { sent.incrementAndGet() }, interval, work::get) {
                work.incrementAndGet()
                error("scan failed")
            }
        }
        val afterFailure = sent.get()
        work.incrementAndGet()
        delay(interval * 4)

        assertEquals(afterFailure, sent.get())
    }

    @Test
    fun scanningAndHashingCountAsWork() {
        val before = LocalWorkPulse.count()

        ContentBlockManifestBuilder.build(3, "abc".byteInputStream())

        assertTrue(LocalWorkPulse.count() > before)
    }
}
