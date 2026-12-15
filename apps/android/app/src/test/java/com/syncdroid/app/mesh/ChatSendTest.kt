package com.syncdroid.app.mesh

import androidx.room.Room
import com.syncdroid.app.data.ChatMessageEntity
import com.syncdroid.app.data.SyncDroidDatabase
import com.syncdroid.app.sync.VersionVector
import com.syncdroid.shared.protocol.ChatSentMark
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatSendTest {
    private fun message(id: String, createdAt: Long) = ChatMessageEntity(id, "mesh", "author", "body $id", createdAt, "sig")

    @Test fun onlyMessagesThatArrivedSinceTheLastSyncAreSent() = runBlocking(Dispatchers.IO) {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SyncDroidDatabase::class.java).build()
        try {
            val keys = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
            val signer = object : DeviceSigner {
                override val publicKey = keys.public
                override val deviceId = deviceIdFor(publicKey)
                override fun sign(payload: ByteArray) = Signature.getInstance("SHA256withECDSA").run {
                    initSign(keys.private); update(payload); sign()
                }
            }
            MeshMembershipRepository(db.meshDao()).apply(
                "mesh",
                MembershipEvent.createAddDevice("mesh", "Thor", keys.public, signer, emptyList(), VersionVector(mapOf(signer.deviceId to 1))),
            ).getOrThrow()
            val chat = db.chatDao()
            val replication = MeshReplicationRepository(db, signer)
            fun bodies(after: Long?, through: Long = Long.MAX_VALUE) = runBlocking {
                replication.export("mesh", "mesh", after, through).chatMessages.map { it.messageId }
            }

            assertEquals(0L, replication.newestChatLocalOrder("mesh"))
            chat.insertMessage(message("first", createdAt = 300))
            chat.insertMessage(message("second", createdAt = 100)) // Written earlier, arrived later.
            val synced = replication.newestChatLocalOrder("mesh")

            assertEquals("The whole history, oldest first", listOf("second", "first"), bodies(after = null))
            assertEquals(emptyList<String>(), bodies(after = synced))

            chat.insertMessage(message("first", createdAt = 300)) // A copy relayed by another device changes nothing.
            assertEquals(synced, replication.newestChatLocalOrder("mesh"))

            chat.insertMessage(message("late", createdAt = 50))
            val through = replication.newestChatLocalOrder("mesh")
            chat.insertMessage(message("after the export began", createdAt = 400))
            assertEquals(listOf("late"), bodies(after = synced, through = through))
        } finally {
            db.close()
        }
    }

    @Test fun aMarkIsKeptPerPeer() {
        val store = ChatSentMarkStore(RuntimeEnvironment.getApplication())
        assertNull(store.load("mesh", "odin"))
        store.save("mesh", "odin", ChatSentMark(12, 3_000))
        assertEquals(ChatSentMark(12, 3_000), store.load("mesh", "odin"))
        assertNull(store.load("mesh", "fold"))
        assertNull(store.load("other mesh", "odin"))
    }
}
