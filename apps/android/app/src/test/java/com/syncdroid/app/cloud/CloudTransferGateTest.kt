package com.syncdroid.app.cloud

import com.syncdroid.shared.sync.LocalWorkPulse
import com.syncdroid.shared.sync.WorkStoppedException
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*

class CloudTransferGateTest {
    @Test fun cloudWaitsForMeshAndNewMeshSessionsRetry() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val mesh = launch { CloudTransferGate.tryMesh { started.complete(Unit); release.await() } }
            started.await()
            var cloudRan = false
            val cloud = launch { CloudTransferGate.cloud { cloudRan = true } }
            yield()
            assertFalse(cloudRan)
            assertNull(CloudTransferGate.tryMesh<Unit> { error("A new mesh session must not enter") })
            release.complete(Unit)
            mesh.join(); cloud.join()
            assertTrue(cloudRan)
            assertEquals("accepted", CloudTransferGate.tryMesh { "accepted" })
        }
    }
    @Test fun cancelledCloudWaitDoesNotLeaveMeshBlocked() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val mesh = launch { CloudTransferGate.tryMesh { started.complete(Unit); release.await() } }
            started.await()
            val cloud = launch { CloudTransferGate.cloud { error("Must not run") } }
            yield(); cloud.cancelAndJoin()
            assertEquals("accepted", CloudTransferGate.tryMesh { "accepted" })
            release.complete(Unit); mesh.join()
        }
    }

    @Test fun aFileActionStopsASessionWaitingOnItsPeerInsteadOfWaitingForIt() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            // Stands in for a read from a peer that is not answering; closing the socket ends it.
            val peerReply = CompletableDeferred<Unit>()
            val stops = AtomicInteger()
            val session = async {
                runCatching {
                    CloudTransferGate.tryMesh(onStop = {
                        stops.incrementAndGet()
                        peerReply.completeExceptionally(SocketException("Socket closed"))
                    }) { started.complete(Unit); peerReply.await() }
                }
            }
            started.await()

            assertEquals("deleted", CloudTransferGate.userAction { "deleted" })

            val ended = session.await().exceptionOrNull()
            assertTrue("The session ends as stopped, not as a failed sync: $ended", ended is WorkStoppedException)
            assertTrue(ended?.cause is SocketException)
            assertEquals(1, stops.get())
            assertEquals("accepted", CloudTransferGate.tryMesh { "accepted" })
        }
    }

    @Test fun aFileActionStopsASessionThatIsScanningAtItsNextStep() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val session = async(Dispatchers.IO) {
                runCatching {
                    CloudTransferGate.tryMesh {
                        started.complete(Unit)
                        // A scan: local work that never touches the connection.
                        while (true) { LocalWorkPulse.beat(); Thread.sleep(1) }
                        @Suppress("UNREACHABLE_CODE") Unit
                    }
                }
            }
            started.await()

            var sessionsRunningDuringAction = -1
            CloudTransferGate.userAction {
                sessionsRunningDuringAction = if (session.isCompleted) 0 else 1
            }

            assertEquals("The action runs only once the session is out of the way", 0, sessionsRunningDuringAction)
            assertTrue(session.await().exceptionOrNull() is WorkStoppedException)
        }
    }

    @Test fun aFileActionDoesNotQueueBehindCloudSyncWaitingForTheSameSession() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val peerReply = CompletableDeferred<Unit>()
            val order = java.util.Collections.synchronizedList(mutableListOf<String>())
            val session = launch {
                runCatching {
                    CloudTransferGate.tryMesh(onStop = { peerReply.completeExceptionally(SocketException("Socket closed")) }) {
                        started.complete(Unit); peerReply.await()
                    }
                }
            }
            started.await()
            val cloud = launch { CloudTransferGate.cloud { order += "cloud" } }
            yield()
            assertTrue("Cloud sync on its own waits for the session", order.isEmpty())

            CloudTransferGate.userAction { order += "action" }

            session.join(); cloud.join()
            assertEquals(listOf("cloud", "action"), order)
        }
    }

    @Test fun aSessionThatFinishesAnywayKeepsItsResult() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val session = async { CloudTransferGate.tryMesh(onStop = { finish.complete(Unit) }) { started.complete(Unit); finish.await(); "synced" } }
            started.await()
            CloudTransferGate.userAction { }
            assertEquals("synced", session.await())
        }
    }
}
