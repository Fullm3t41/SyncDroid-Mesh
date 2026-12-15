package com.syncdows.app.mesh

import com.syncdroid.shared.protocol.planChatSend
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

/** A sync sends a peer only the chat it does not have yet. */
class ChatSendTest {
    private suspend fun sync(mesh: PairedMesh) {
        val serverDone = CompletableDeferred<Unit>()
        val server = MeshPeerServer(DeviceTlsContext(mesh.inviterIdentity, allowUnknownPeer = true)) { connection ->
            val remote = StablePeerAuthenticator(mesh.inviterStore, mesh.inviterIdentity, mesh.groupId).authenticate(connection)
            MeshFileSyncSession(mesh.inviterStore, mesh.inviterIdentity, mesh.inviterProfile).run(connection, remote)
            serverDone.complete(Unit)
        }
        try {
            MeshPeerClient(DeviceTlsContext(mesh.joinerIdentity, allowUnknownPeer = true))
                .connect(InetAddress.getLoopbackAddress(), server.start())
                .use { connection ->
                    val remote = StablePeerAuthenticator(mesh.joinerStore, mesh.joinerIdentity, mesh.groupId).authenticate(connection)
                    MeshFileSyncSession(mesh.joinerStore, mesh.joinerIdentity, mesh.joinerProfile).run(connection, remote)
                }
            withTimeout(10_000) { serverDone.await() }
        } finally {
            server.close()
        }
    }

    /** What the inviter would send the joiner now, by the rule a sync uses. */
    private fun nextChatForJoiner(mesh: PairedMesh, nowMillis: Long = System.currentTimeMillis()): List<String> {
        val store = mesh.inviterStore
        val plan = planChatSend(
            store.chatSentMark(mesh.groupId, mesh.joinerIdentity.deviceId),
            store.newestChatLocalOrder(mesh.groupId),
            nowMillis,
        )
        return store.exportBundle(plan.afterLocalOrder, plan.markOnceReceived.throughLocalOrder).chatMessages.map { it.body }
    }

    @Test
    fun afterASyncOnlyNewMessagesAreSentEvenOnesWrittenEarlier() = pairedMesh { mesh ->
        assertNull(mesh.inviterStore.chatSentMark(mesh.groupId, mesh.joinerIdentity.deviceId))
        assertEquals(listOf("Sent before the sync"), nextChatForJoiner(mesh), "A peer never synced with gets everything")

        sync(mesh)

        assertEquals(listOf(mesh.message), mesh.joinerStore.chatMessages(mesh.groupId))
        val mark = assertNotNull(mesh.inviterStore.chatSentMark(mesh.groupId, mesh.joinerIdentity.deviceId))
        assertEquals(mesh.inviterStore.newestChatLocalOrder(mesh.groupId), mark.throughLocalOrder)
        assertNotNull(mesh.joinerStore.chatSentMark(mesh.groupId, mesh.inviterIdentity.deviceId), "Both sides keep a mark")
        assertEquals(emptyList(), nextChatForJoiner(mesh), "Nothing new, so no chat is sent")

        val fresh = MeshChatMessage.create(mesh.groupId, "Written after the sync", mesh.inviterIdentity, System.currentTimeMillis())
        assertTrue(mesh.inviterStore.applyChat(fresh))
        // Written long ago on another device and only now passed on to this one.
        val late = MeshChatMessage.create(mesh.groupId, "Written offline", mesh.joinerIdentity, 50)
        assertTrue(mesh.inviterStore.applyChat(late))
        assertEquals(listOf("Written offline", "Written after the sync"), nextChatForJoiner(mesh))

        // A day on, the whole history goes out again in case the peer lost some of it.
        assertEquals(3, nextChatForJoiner(mesh, System.currentTimeMillis() + 25L * 60 * 60 * 1_000).size)
    }
}
