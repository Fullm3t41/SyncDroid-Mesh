package com.synctosh.app.mesh

import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout

/** Deleting or restoring a file in the app must not wait for the sync in progress to finish. */
class FileActionPriorityTest {
    @Test
    fun aFileActionStopsTheSyncHoldingTheLockInsteadOfWaitingForIt() = runBlocking {
        withTimeout(5_000) {
            val lock = Mutex()
            val syncRunning = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val asked = AtomicInteger()
            val sync = launch {
                lock.lock()
                try { syncRunning.complete(Unit); stopped.await() } finally { lock.unlock() }
            }
            syncRunning.await()

            val result = lock.withLockAheadOf(stopHolder = { asked.incrementAndGet(); stopped.complete(Unit) }, pollMillis = 5) {
                assertTrue(lock.isLocked, "The action runs with the lock held, so no sync runs beside it")
                "deleted"
            }

            assertEquals("deleted", result)
            assertTrue(asked.get() >= 1)
            sync.join()
            assertTrue(lock.tryLock(), "The lock is free again for the next sync")
        }
    }

    @Test
    fun aSyncThatTakesTheLockWhileTheActionWaitsIsStoppedToo() = runBlocking {
        withTimeout(5_000) {
            val lock = Mutex()
            val firstRunning = CompletableDeferred<Unit>()
            val stops = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
            val holder = AtomicInteger(-1)
            val first = launch {
                lock.lock(); holder.set(0)
                try { firstRunning.complete(Unit); stops[0].await() } finally { holder.set(-1); lock.unlock() }
            }
            firstRunning.await()
            // A second device was already queued for its turn; it gets the lock ahead of the action.
            val second = launch {
                lock.lock(); holder.set(1)
                try { stops[1].await() } finally { holder.set(-1); lock.unlock() }
            }

            lock.withLockAheadOf(stopHolder = { holder.get().takeIf { it >= 0 }?.let { stops[it].complete(Unit) } }, pollMillis = 5) {}

            first.join(); second.join()
            assertTrue(stops.all { it.isCompleted })
        }
    }

    @Test
    fun withNoSyncRunningAFileActionRunsStraightAway() = runBlocking {
        val asked = AtomicInteger()
        assertEquals(3, Mutex().withLockAheadOf(stopHolder = { asked.incrementAndGet() }) { 3 })
        assertEquals(0, asked.get())
    }

    @Test
    fun aPeerWaitingOnAStoppedSyncIsToldThisDeviceIsBusyNotLeftWithAFailedSync() = pairedMesh { mesh ->
        val serverEnded = CompletableDeferred<Throwable?>()
        val server = MeshPeerServer(DeviceTlsContext(mesh.inviterIdentity, allowUnknownPeer = true)) { connection ->
            StablePeerAuthenticator(mesh.inviterStore, mesh.inviterIdentity, mesh.groupId).authenticate(connection)
            val running = RunningSync(connection)
            // Stands in for a sync busy with a long scan: it reads what the peer sent and says nothing back.
            connection.receive()
            running.stepAside()
            running.stepAside() // Asking twice sends one message.
            serverEnded.complete(runCatching { while (true) connection.receive() }.exceptionOrNull())
        }
        try {
            MeshPeerClient(DeviceTlsContext(mesh.joinerIdentity, allowUnknownPeer = true))
                .connect(InetAddress.getLoopbackAddress(), server.start())
                .use { connection ->
                    val remote = StablePeerAuthenticator(mesh.joinerStore, mesh.joinerIdentity, mesh.groupId).authenticate(connection)
                    // Busy is retried quietly. Any other ending is reported to the user as a failed sync.
                    assertFailsWith<PeerSessionBusyException> {
                        MeshFileSyncSession(mesh.joinerStore, mesh.joinerIdentity, mesh.joinerProfile).run(connection, remote)
                    }
                }
            assertTrue(withTimeout(10_000) { serverEnded.await() } != null, "The stopped sync's own connection was closed")
        } finally {
            server.close()
        }
    }
}
