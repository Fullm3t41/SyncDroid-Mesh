package com.syncdroid.app.cloud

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
}
