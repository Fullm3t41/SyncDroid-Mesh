package com.syncdows.app.mesh

import java.net.InetAddress
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class ConnectionUpkeepTest {
    private val address = InetAddress.getLoopbackAddress()
    private fun peer(id: String, port: Int = 4000, seenAt: Long = 0L) = DiscoveredPeer(id, address, port, 2, seenAt)

    @Test
    fun hearingFromTheSameDevicesAgainIsNotAChange() = runBlocking {
        val changes = flowOf(
            mapOf("alpha-device" to peer("alpha-device", seenAt = 1)),
            // Announcements arrive about once a second from every device; only the time differs.
            mapOf("alpha-device" to peer("alpha-device", seenAt = 2)),
            mapOf("alpha-device" to peer("alpha-device", seenAt = 3)),
            mapOf("alpha-device" to peer("alpha-device", seenAt = 4), "bravo-device" to peer("bravo-device", seenAt = 4)),
            mapOf("alpha-device" to peer("alpha-device", seenAt = 5), "bravo-device" to peer("bravo-device", seenAt = 5)),
            // A device that restarts listens on a new port.
            mapOf("alpha-device" to peer("alpha-device", port = 4001, seenAt = 6), "bravo-device" to peer("bravo-device", seenAt = 6)),
            mapOf("bravo-device" to peer("bravo-device", seenAt = 7)),
        ).whenPeersComeOrGo().toList()

        assertEquals(
            listOf(setOf("alpha-device"), setOf("alpha-device", "bravo-device"), setOf("alpha-device", "bravo-device"), setOf("bravo-device")),
            changes.map { it.keys },
        )
        assertEquals(4001, changes[2].getValue("alpha-device").port)
    }

    @Test
    fun aPeerThatKeepsFailingIsRetriedLessAndLessOften() {
        var now = 0L
        val backoff = ConnectionBackoff(firstDelayMillis = 5_000, maxDelayMillis = 300_000, now = { now })
        assertTrue(backoff.ready("peer"))

        val waits = (1..8).map {
            backoff.failed("peer")
            var waited = 0L
            while (!backoff.ready("peer")) { now += 1_000; waited += 1_000 }
            waited
        }
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L), waits)

        backoff.failed("peer")
        assertFalse(backoff.ready("peer"))
        assertTrue(backoff.ready("another-peer"), "One peer failing does not hold back the others")
        backoff.succeeded("peer")
        assertTrue(backoff.ready("peer"))
        backoff.failed("peer")
        now += 5_000
        assertTrue(backoff.ready("peer"), "A success starts the count again")
    }

    @Test
    fun aQueuedSessionGivesUpWithoutTakingTheLock() = runBlocking {
        val mutex = Mutex(locked = true)
        assertFalse(mutex.lockWithin(250))
        mutex.unlock()
        assertTrue(mutex.tryLock(), "Giving up must not leave the lock held")
        mutex.unlock()
    }

    @Test
    fun aQueuedSessionRunsOnceTheOneAheadFinishes() = runBlocking {
        val mutex = Mutex(locked = true)
        launch { delay(200); mutex.unlock() }
        assertTrue(withTimeout(5_000) { mutex.lockWithin(4_000) })
        assertTrue(mutex.isLocked)
        mutex.unlock()
    }

    @Test
    fun aCallerThatNeverSpeaksIsDroppedAndTheListenerCarriesOn() = runBlocking {
        val serverIdentity = memoryIdentity("quiet-server")
        val clientIdentity = memoryIdentity("quiet-client")
        val served = CompletableDeferred<Unit>()
        val server = MeshPeerServer(DeviceTlsContext(serverIdentity, allowUnknownPeer = true), handshakeTimeoutMillis = 300) {
            served.complete(Unit)
        }
        val port = server.start()
        try {
            // A port scanner, or a device that drops off the network mid-connection, opens the
            // socket and sends nothing. It used to be held for the five-minute inactivity limit.
            val droppedAfterMillis = withContext(Dispatchers.IO) {
                Socket(address, port).use { silent ->
                    silent.soTimeout = 5_000
                    val started = System.nanoTime()
                    runCatching { silent.getInputStream().read() }
                    (System.nanoTime() - started) / 1_000_000
                }
            }
            assertTrue(droppedAfterMillis < 4_000, "Dropped after $droppedAfterMillis ms")

            MeshPeerClient(DeviceTlsContext(clientIdentity, allowUnknownPeer = true)).connect(address, port).use {
                withTimeout(5_000) { served.await() }
            }
        } finally {
            server.close()
            withTimeout(2_000) { server.awaitClosed() }
        }
    }

    private fun memoryIdentity(alias: String): WindowsDeviceIdentity {
        val path = java.nio.file.Files.createTempDirectory("syncdows-upkeep-identity").resolve("identity.p12")
        return WindowsDeviceIdentity(alias, path, legacyKeyStoreFactory = null)
    }
}
