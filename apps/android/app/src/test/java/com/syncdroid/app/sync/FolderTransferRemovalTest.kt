package com.syncdroid.app.sync

import androidx.room.Room
import com.syncdroid.app.data.FolderTransferEntity
import com.syncdroid.app.data.LocalFolderBindingEntity
import com.syncdroid.app.data.SyncDroidDatabase
import com.syncdroid.app.data.SyncFolderEntity
import com.syncdroid.app.mesh.DeviceSigner
import com.syncdroid.app.mesh.MembershipEvent
import com.syncdroid.app.mesh.MeshMembershipRepository
import com.syncdroid.app.mesh.deviceIdFor
import com.syncdroid.app.storage.SyncFilterRules
import com.syncdroid.shared.sync.RECENT_TRANSFERS_PER_FOLDER
import com.syncdroid.shared.sync.RecentFileTransfer
import com.syncdroid.shared.sync.TransferDirection
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderTransferRemovalTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun deviceOnlyRemovalPreservesRecoveryAndSkipsANewerPeerVersion() = runBlocking(Dispatchers.IO) {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, SyncDroidDatabase::class.java).build()
        try {
            val keys = KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"))
                generateKeyPair()
            }
            val signer = object : DeviceSigner {
                override val publicKey = keys.public
                override val deviceId = deviceIdFor(publicKey)
                override fun sign(payload: ByteArray) = Signature.getInstance("SHA256withECDSA").run {
                    initSign(keys.private)
                    update(payload)
                    sign()
                }
            }
            val id = signer.deviceId
            val peerKey = KeyPairGenerator.getInstance("EC").generateKeyPair().public
            val peer = deviceIdFor(peerKey)
            val membership = MeshMembershipRepository(db.meshDao())
            val creator = MembershipEvent.createAddDevice("mesh", "Odin", keys.public, signer, emptyList(), VersionVector(mapOf(id to 1)))
            membership.apply("mesh", creator).getOrThrow()
            membership.apply("mesh", MembershipEvent.createAddDevice("mesh", "Phone", peerKey, signer,
                listOf(creator.eventId), VersionVector(mapOf(id to 2)))).getOrThrow()
            val root = files.newFolder("saves")
            val file = root.resolve("slot.sav").apply { writeText("original") }
            val dao = db.syncDao()
            dao.upsertFolder(SyncFolderEntity("saves", "mesh", "Saves", "[]", "[]", true, createdByDeviceId = id,
                versionVectorJson = "{}", createdAtMillis = 1))
            dao.upsertLocalBinding(LocalFolderBindingEntity("saves", id, root.path, "CONFIGURED", 1))
            val snapshots = SnapshotRepository(db, signer)
            snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
            val version = requireNotNull(dao.fileVersion("saves", "slot.sav"))
            val entry = RecentFileTransfer("saves", "slot.sav", peer, TransferDirection.Sending, file.length(), version.contentSha256)
            val history = db.activityDao()
            repeat(RECENT_TRANSFERS_PER_FOLDER + 2) { history.recordTransfer(FolderTransferEntity(entry.copy(finishedAtMillis = it.toLong()))) }
            val rows = history.observeTransfers("saves").first()
            assertEquals(RECENT_TRANSFERS_PER_FOLDER, rows.size)
            assertTrue(rows.all { it.isCurrent })
            assertEquals(2L, rows.last().transfer.finishedAtMillis)
            val index = RemoteIndexRepository(db, id)
            val record = IndexedFileRecord("slot.sav", version.fileId, file.length(), 1, version.contentSha256,
                null, id, false, VersionVector.fromJson(version.versionVectorJson), 1)
            index.receive(peer, FolderIndexUpdate("saves", 4, 0, 1, true, listOf(record)))
            val exceptions = FolderExceptionRepository(db, signer)
            val repo = FileHistoryRepository(context, db, id)
            file.writeText("unscanned edit")
            assertTrue(runCatching { repo.removeTransferredCopy(entry, exceptions) }.isFailure)
            assertTrue(exceptions.locallyActivePaths("saves").isEmpty())
            assertEquals("unscanned edit", file.readText())
            file.writeText("original")
            repo.removeTransferredCopy(entry, exceptions)
            assertFalse(file.exists())
            assertEquals(setOf("slot.sav"), exceptions.locallyActivePaths("saves"))
            assertNotNull(history.activeDeletion("saves", "slot.sav", version.contentSha256)?.recoveryPath)
            snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
            assertFalse(requireNotNull(dao.fileVersion("saves", "slot.sav")).deleted)
            val newer = record.copy(contentSha256 = "a".repeat(64), previousContentSha256 = record.contentSha256,
                sequence = 2, version = record.version.increment(peer))
            val plan = index.receive(peer, FolderIndexUpdate("saves", 4, 1, 2, false, listOf(newer))).second.single()
            assertEquals(FileSyncAction.Nothing, plan.action)
            assertFalse(file.exists())
            val deletion = requireNotNull(history.activeDeletion("saves", "slot.sav", version.contentSha256))
            repo.recover(deletion.eventId)
            assertEquals("original", file.readText())
            repo.removeTransferredCopy(entry, exceptions)
            repo.allowFileSyncAgain("saves", "slot.sav", exceptions)
            snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
            assertNull(dao.fileVersion("saves", "slot.sav"))
            assertTrue(exceptions.locallyActivePaths("saves").isEmpty())
            val restoredPlan = index.receive(peer, FolderIndexUpdate("saves", 4, 0, 1, false, listOf(record))).second.single()
            assertEquals(FileSyncAction.DownloadRemote, restoredPlan.action)
        } finally {
            db.close()
        }
    }
}
