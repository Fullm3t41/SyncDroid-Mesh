package com.syncdroid.app.sync

import androidx.room.Room
import com.syncdroid.app.data.LocalFolderBindingEntity
import com.syncdroid.app.data.SyncDroidDatabase
import com.syncdroid.app.data.SyncFolderEntity
import com.syncdroid.app.mesh.DeviceSigner
import com.syncdroid.app.mesh.MembershipEvent
import com.syncdroid.app.mesh.MeshMembershipRepository
import com.syncdroid.app.mesh.deviceIdFor
import com.syncdroid.app.storage.SyncFilterRules
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScanHashReuseTest {
    @get:Rule val files = TemporaryFolder()

    private fun hashOf(text: String) = FileHasher.sha256(ByteArrayInputStream(text.toByteArray()))

    /** Rewrites [file] without changing its size or modified time, which no scan can tell from an untouched file. */
    private fun File.rewriteUnnoticed(text: String) {
        val modified = lastModified()
        writeText(text)
        check(setLastModified(modified))
    }

    private fun withFolder(test: suspend (SyncDroidDatabase, SnapshotRepository, String, File) -> Unit) = runBlocking(Dispatchers.IO) {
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
            val root = files.newFolder("saves")
            db.syncDao().upsertFolder(SyncFolderEntity("saves", "mesh", "Saves", "[]", "[]", true,
                createdByDeviceId = signer.deviceId, versionVectorJson = "{}", createdAtMillis = 1))
            db.syncDao().upsertLocalBinding(LocalFolderBindingEntity("saves", signer.deviceId, root.path, "CONFIGURED", 1))
            test(db, SnapshotRepository(db, signer, scanCacheDirectory = files.newFolder("scan-cache")), signer.deviceId, root)
        } finally {
            db.close()
        }
    }

    @Test fun anUnchangedFileIsNotReadAgainButAChangedOneIs() = withFolder { db, snapshots, id, root ->
        val file = File(root, "nested/slot.sav").apply {
            parentFile!!.mkdirs()
            writeText("level 20")
            check(setLastModified(System.currentTimeMillis() - 60_000))
        }
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        assertEquals(hashOf("level 20"), db.syncDao().fileVersion("saves", "nested/slot.sav")!!.contentSha256)

        // Same size and time: the stored hash stands, which shows the file was not read.
        file.rewriteUnnoticed("level 99")
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        assertEquals(hashOf("level 20"), db.syncDao().fileVersion("saves", "nested/slot.sav")!!.contentSha256)

        // A new modified time is a change, even at the same size.
        check(file.setLastModified(System.currentTimeMillis() - 30_000))
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        val updated = db.syncDao().fileVersion("saves", "nested/slot.sav")!!
        assertEquals(hashOf("level 99"), updated.contentSha256)
        assertEquals(hashOf("level 20"), updated.previousContentSha256)
    }

    @Test fun aFileScannedStraightAfterItChangedIsReadAgain() = withFolder { db, snapshots, id, root ->
        // Coarse storage timestamps can hide a second write made right after the first.
        val file = File(root, "slot.sav").apply { writeText("level 20") }
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        file.rewriteUnnoticed("level 99")
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        assertEquals(hashOf("level 99"), db.syncDao().fileVersion("saves", "slot.sav")!!.contentSha256)
    }

    @Test fun aFileReplacedBySyncIsReadAgainEvenWithTheSameSizeAndTime() = withFolder { db, snapshots, id, root ->
        val file = File(root, "slot.sav").apply {
            writeText("level 20")
            check(setLastModified(System.currentTimeMillis() - 60_000))
        }
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        // A sync wrote new content and moved the index to it; the cache still holds the old hash.
        file.rewriteUnnoticed("level 99")
        val indexed = db.syncDao().fileVersion("saves", "slot.sav")!!
        db.syncDao().upsertFileVersions(listOf(indexed.copy(contentSha256 = hashOf("level 99"))))
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        val current = db.syncDao().fileVersion("saves", "slot.sav")!!
        assertEquals(hashOf("level 99"), current.contentSha256)
        assertEquals(indexed.localSequence, current.localSequence)
    }

    @Test fun aLargeFileGetsItsBlockListFromTheSameReadAsItsHash() = withFolder { db, snapshots, id, root ->
        val rom = File(root, "roms/game.nds").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(3 * 1024 * 1024) { (it % 251).toByte() })
        }
        File(root, "slot.sav").writeText("level 20")
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())

        // Telling a peer about the file used to read all of it a second time to build this list.
        val version = db.syncDao().fileVersion("saves", "roms/game.nds")!!
        val stored = BlockManifestRepository(db.syncDao())
            .load("saves", version.fileId, version.relativePath, version.sizeBytes, version.contentSha256)
        assertEquals(BlockManifestBuilder.build("saves", version.fileId, version.relativePath, rom), stored)
        assertEquals(rom.inputStream().use(FileHasher::sha256), version.contentSha256)

        // Small files are sent whole and need no list.
        val small = db.syncDao().fileVersion("saves", "slot.sav")!!
        assertEquals(emptyList<Any>(), db.syncDao().fileBlocks("saves", small.fileId, small.contentSha256))
    }

    @Test fun aScanStoppedForAFileActionChangesNothingInTheIndex() = withFolder { db, snapshots, id, root ->
        File(root, "slot.sav").writeText("level 20")
        File(root, "other.sav").writeText("level 3")
        snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
        val before = db.syncDao().fileVersions("saves")

        val stop = com.syncdroid.shared.sync.WorkStop().also { it.request() }
        val outcome = runCatching {
            kotlinx.coroutines.withContext(com.syncdroid.shared.sync.LocalWorkPulse.stoppedBy(stop)) {
                snapshots.scanDirectFolder("saves", id, root, SyncFilterRules())
            }
        }

        assertEquals(true, outcome.exceptionOrNull() is com.syncdroid.shared.sync.WorkStoppedException)
        // A scan cut short has seen only some of the files. None of the rest may be taken as deleted.
        assertEquals(before, db.syncDao().fileVersions("saves"))
    }
}
