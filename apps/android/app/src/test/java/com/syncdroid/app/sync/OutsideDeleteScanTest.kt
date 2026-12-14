package com.syncdroid.app.sync

import androidx.room.Room
import com.syncdroid.app.data.DeviceEntity
import com.syncdroid.app.data.FolderIndexStateEntity
import com.syncdroid.app.data.LocalFolderBindingEntity
import com.syncdroid.app.data.SyncDroidDatabase
import com.syncdroid.app.data.SyncFolderEntity
import com.syncdroid.app.mesh.DeviceSigner
import com.syncdroid.app.mesh.MembershipEvent
import com.syncdroid.app.mesh.MeshMembershipRepository
import com.syncdroid.app.mesh.deviceIdFor
import com.syncdroid.app.storage.SyncFilterRules
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A file deleted outside the app is removed from this device only, unless it was renamed or moved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OutsideDeleteScanTest {
    @get:Rule val files = TemporaryFolder()

    private class Folder(
        val db: SyncDroidDatabase,
        val snapshots: SnapshotRepository,
        val exceptions: FolderExceptionRepository,
        val deviceId: String,
        val root: File,
    ) {
        suspend fun scan() = snapshots.scanDirectFolder("saves", deviceId, root, SyncFilterRules())
        suspend fun version(path: String) = db.syncDao().fileVersion("saves", path)
        suspend fun removedHere() = exceptions.locallyActivePaths("saves", deviceId)
    }

    private fun withFolder(policy: String? = null, test: suspend Folder.() -> Unit) = runBlocking(Dispatchers.IO) {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SyncDroidDatabase::class.java).build()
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
            MeshMembershipRepository(db.meshDao()).apply(
                "mesh",
                MembershipEvent.createAddDevice(
                    "mesh", "Odin", keys.public, signer, emptyList(), VersionVector(mapOf(signer.deviceId to 1)),
                ),
            ).getOrThrow()
            // A second device shares the folder, so a local delete cannot complete as "absent everywhere".
            db.meshDao().upsertDevice(DeviceEntity("mesh", "other-device", "Laptop", "key", "print", "TRUSTED",
                signer.deviceId, 1, null))
            val root = files.newFolder("saves")
            val folder = SyncFolderEntity("saves", "mesh", "Saves", "[]", "[]", true,
                createdByDeviceId = signer.deviceId, versionVectorJson = "{}", createdAtMillis = 1)
            db.syncDao().upsertFolder(if (policy == null) folder else folder.copy(deletionPolicy = policy))
            db.syncDao().upsertLocalBinding(LocalFolderBindingEntity("saves", signer.deviceId, root.path, "CONFIGURED", 1))
            db.syncDao().upsertFolderIndexState(FolderIndexStateEntity("saves", "other-device", 7, 0, 0, 0, 1))
            Folder(db, SnapshotRepository(db, signer), FolderExceptionRepository(db, signer), signer.deviceId, root).test()
        } finally {
            db.close()
        }
    }

    @Test fun newFoldersRemoveOutsideDeletesFromThisDeviceOnly() = withFolder {
        assertEquals(FolderDeletionPolicy.OVERWRITE_ONLY.name, db.syncDao().getFolder("saves")!!.deletionPolicy)
        File(root, "slot.sav").writeText("level 20")
        scan()
        File(root, "slot.sav").delete()
        scan()

        val kept = version("slot.sav")!!
        assertFalse("Other devices must keep their copy", kept.deleted)
        assertEquals(setOf("slot.sav"), removedHere())
    }

    @Test fun aRenameOutsideTheAppIsSharedInsteadOfLeavingBothNames() = withFolder {
        File(root, "old").mkdirs()
        File(root, "old/slot.sav").writeText("level 20")
        File(root, "gone.sav").writeText("level 3")
        scan()
        File(root, "new").mkdirs()
        check(File(root, "old/slot.sav").renameTo(File(root, "new/slot.sav")))
        File(root, "gone.sav").delete()
        scan()

        assertTrue("The old name is deleted on every device", version("old/slot.sav")!!.deleted)
        assertFalse(version("new/slot.sav")!!.deleted)
        assertFalse(version("gone.sav")!!.deleted)
        assertEquals(setOf("gone.sav"), removedHere())
    }

    @Test fun switchedOffAnOutsideDeleteIsSharedWithEveryDevice() = withFolder(FolderDeletionPolicy.PROPAGATE.name) {
        File(root, "slot.sav").writeText("level 20")
        scan()
        File(root, "slot.sav").delete()
        scan()

        assertTrue(version("slot.sav")!!.deleted)
        assertEquals(emptySet<String>(), removedHere())
    }

    @Test fun aRemovedFileCanThenBeDeletedFromAllDevices() = withFolder {
        File(root, "slot.sav").writeText("level 20")
        scan()
        File(root, "slot.sav").delete()
        scan()

        val binding = db.syncDao().getBinding("saves", deviceId)!!
        FileHistoryRepository(RuntimeEnvironment.getApplication(), db, deviceId)
            .deleteFromAllDevices(binding, listOf("slot.sav"), notOnThisDevice = setOf("slot.sav"))
        exceptions.undo("saves", "slot.sav")

        assertTrue(version("slot.sav")!!.deleted)
        assertEquals(emptySet<String>(), removedHere())
    }
}
