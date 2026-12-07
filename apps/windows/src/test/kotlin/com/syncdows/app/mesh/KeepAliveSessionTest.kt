package com.syncdows.app.mesh

import java.net.InetAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class KeepAliveSessionTest {
    @Test
    fun aPeerThatSendsKeepAlivesWhileItWorksIsWaitedForAndTheSyncCompletes() = pairedMesh { mesh ->
        val serverDone = CompletableDeferred<Boolean>()
        val server = MeshPeerServer(DeviceTlsContext(mesh.inviterIdentity, allowUnknownPeer = true)) { connection ->
            val remote = StablePeerAuthenticator(mesh.inviterStore, mesh.inviterIdentity, mesh.groupId).authenticate(connection)
            // Stands in for a long scan: the peer hears only "still working" before the first message.
            repeat(3) { connection.sendKeepAlive() }
            MetadataOnlyMeshSession(mesh.inviterStore, mesh.inviterIdentity, mesh.inviterProfile).run(connection, remote)
            serverDone.complete(connection.peerSupportsKeepAlive)
        }
        try {
            MeshPeerClient(DeviceTlsContext(mesh.joinerIdentity, allowUnknownPeer = true))
                .connect(InetAddress.getLoopbackAddress(), server.start())
                .use { connection ->
                    val remote = StablePeerAuthenticator(mesh.joinerStore, mesh.joinerIdentity, mesh.groupId).authenticate(connection)
                    assertTrue(connection.peerSupportsKeepAlive)
                    MeshFileSyncSession(mesh.joinerStore, mesh.joinerIdentity, mesh.joinerProfile).run(connection, remote)
                }
            assertTrue(withTimeout(10_000) { serverDone.await() })
            assertEquals(listOf(mesh.message), mesh.joinerStore.chatMessages(mesh.groupId), "The sync went through")
        } finally {
            server.close()
        }
    }

    @Test
    fun aPeerOnAnOlderVersionIsRecognisedAndSyncsWithoutKeepAlives() = pairedMesh { mesh ->
        val serverDone = CompletableDeferred<Unit>()
        val server = MeshPeerServer(DeviceTlsContext(mesh.inviterIdentity, allowUnknownPeer = true)) { connection ->
            // An older version announces nothing in its proof.
            val remote = StablePeerAuthenticator(mesh.inviterStore, mesh.inviterIdentity, mesh.groupId, capabilities = emptySet())
                .authenticate(connection)
            MetadataOnlyMeshSession(mesh.inviterStore, mesh.inviterIdentity, mesh.inviterProfile).run(connection, remote)
            serverDone.complete(Unit)
        }
        try {
            MeshPeerClient(DeviceTlsContext(mesh.joinerIdentity, allowUnknownPeer = true))
                .connect(InetAddress.getLoopbackAddress(), server.start())
                .use { connection ->
                    val remote = StablePeerAuthenticator(mesh.joinerStore, mesh.joinerIdentity, mesh.groupId).authenticate(connection)
                    assertFalse(connection.peerSupportsKeepAlive, "It would fail the sync on a keep-alive, so it gets none")
                    MeshFileSyncSession(mesh.joinerStore, mesh.joinerIdentity, mesh.joinerProfile).run(connection, remote)
                }
            withTimeout(10_000) { serverDone.await() }
            assertEquals(listOf(mesh.message), mesh.joinerStore.chatMessages(mesh.groupId), "The sync went through")
        } finally {
            server.close()
        }
    }

    private class PairedMesh(
        val inviterStore: MeshStore,
        val joinerStore: MeshStore,
        val inviterIdentity: WindowsDeviceIdentity,
        val joinerIdentity: WindowsDeviceIdentity,
        val inviterProfile: MeshProfile,
        val joinerProfile: MeshProfile,
        val message: MeshChatMessage,
    ) {
        val groupId: String get() = inviterProfile.groupId
    }

    /** Two devices already in one mesh, with a chat message only the inviter has. */
    private fun pairedMesh(test: suspend (PairedMesh) -> Unit) = runBlocking<Unit> {
        val directory = Files.createTempDirectory("syncdows-keep-alive-test")
        val inviterIdentity = memoryIdentity("keep-alive-inviter")
        val joinerIdentity = memoryIdentity("keep-alive-joiner")
        MeshStore(directory.resolve("inviter.db")).use { inviterStore ->
            MeshStore(directory.resolve("joiner.db")).use { joinerStore ->
                val profile = inviterStore.createMesh("Home mesh", "Desktop A", inviterIdentity)
                val parents = inviterStore.membershipEvents(profile.groupId)
                inviterStore.applyMembership(
                    profile.groupName,
                    MembershipEvent.createAddDevice(
                        profile.groupId,
                        "Desktop B",
                        joinerIdentity.publicKey,
                        inviterIdentity,
                        parents.map { it.eventId },
                        parents.fold(VersionVector()) { merged, event -> merged.merge(event.version) }
                            .increment(inviterIdentity.deviceId),
                    ),
                )
                val joinerProfile = joinerStore.importBundle(MeshWireCodec.decode(MeshWireCodec.encode(inviterStore.exportBundle())))
                val message = MeshChatMessage.create(profile.groupId, "Sent before the sync", inviterIdentity, 100)
                assertTrue(inviterStore.applyChat(message))
                test(PairedMesh(inviterStore, joinerStore, inviterIdentity, joinerIdentity, profile, joinerProfile, message))
            }
        }
    }

    private fun memoryIdentity(alias: String): WindowsDeviceIdentity {
        val path = Files.createTempDirectory("syncdows-keep-alive-identity").resolve("identity.p12")
        return WindowsDeviceIdentity(alias, path, legacyKeyStoreFactory = null)
    }
}
