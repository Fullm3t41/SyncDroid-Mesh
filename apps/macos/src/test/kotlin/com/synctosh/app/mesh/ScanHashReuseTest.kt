package com.synctosh.app.mesh

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals

class ScanHashReuseTest {
    private fun hashOf(text: String) = sha256Hex(ByteArrayInputStream(text.toByteArray()))

    /** Rewrites [file] without changing its size or modified time, which no scan can tell from an untouched file. */
    private fun rewriteUnnoticed(file: Path, text: String) {
        val modified = Files.getLastModifiedTime(file)
        Files.writeString(file, text)
        Files.setLastModifiedTime(file, modified)
    }

    private fun age(file: Path, seconds: Long) =
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - seconds * 1_000))

    private fun withFolder(test: (MeshStore, FileSyncEngine, String, Path) -> Unit) {
        val dir = Files.createTempDirectory("scan-reuse-")
        val identity = MacDeviceIdentity("scan-reuse", dir.resolve("identity.p12"), legacyKeyStoreFactory = null)
        MeshStore(dir.resolve("mesh.db")).use { store ->
            val profile = store.createMesh("Review", "Local", identity)
            val unsigned = FolderAnnouncement(
                "", profile.groupId, "scan-folder", "Saves", emptyList(), emptyList(), identity.deviceId,
                VersionVector().increment(identity.deviceId), System.currentTimeMillis(), "",
            )
            val payload = unsigned.canonicalPayload()
            val folder = unsigned.copy(eventId = eventIdFor(payload),
                signatureBase64 = java.util.Base64.getEncoder().encodeToString(identity.sign(payload)))
            store.importBundle(MeshStateBundle(profile.groupName, store.membershipEvents(profile.groupId), listOf(folder)))
            val root = Files.createDirectory(dir.resolve("files"))
            store.configureFolder(folder.folderId, identity.deviceId, root)
            test(store, FileSyncEngine(store, identity, profile), folder.folderId, root)
        }
    }

    @Test fun anUnchangedFileIsNotReadAgainButAChangedOneIs() = withFolder { store, engine, folderId, root ->
        val file = Files.createDirectories(root.resolve("nested")).resolve("slot.sav")
        Files.writeString(file, "level 20")
        age(file, 60)
        engine.scanConfiguredFolders()
        assertEquals(hashOf("level 20"), store.fileVersion(folderId, "nested/slot.sav")!!.contentSha256)

        // Same size and time: the stored hash stands, which shows the file was not read.
        rewriteUnnoticed(file, "level 99")
        engine.scanConfiguredFolders()
        assertEquals(hashOf("level 20"), store.fileVersion(folderId, "nested/slot.sav")!!.contentSha256)

        // A new modified time is a change, even at the same size.
        age(file, 30)
        engine.scanConfiguredFolders()
        val updated = store.fileVersion(folderId, "nested/slot.sav")!!
        assertEquals(hashOf("level 99"), updated.contentSha256)
        assertEquals(hashOf("level 20"), updated.previousContentSha256)
    }

    @Test fun aFileScannedStraightAfterItChangedIsReadAgain() = withFolder { store, engine, folderId, root ->
        // Coarse storage timestamps can hide a second write made right after the first.
        val file = root.resolve("slot.sav")
        Files.writeString(file, "level 20")
        engine.scanConfiguredFolders()
        rewriteUnnoticed(file, "level 99")
        engine.scanConfiguredFolders()
        assertEquals(hashOf("level 99"), store.fileVersion(folderId, "slot.sav")!!.contentSha256)
    }

    @Test fun aFileReplacedBySyncIsReadAgainEvenWithTheSameSizeAndTime() = withFolder { store, engine, folderId, root ->
        val file = root.resolve("slot.sav")
        Files.writeString(file, "level 20")
        age(file, 60)
        engine.scanConfiguredFolders()
        // A sync wrote new content and moved the index to it; the cache still holds the old hash.
        rewriteUnnoticed(file, "level 99")
        val indexed = store.fileVersion(folderId, "slot.sav")!!
        val state = store.folderIndexState(folderId, indexed.originDeviceId)!!
        store.saveLocalIndex(listOf(indexed.copy(contentSha256 = hashOf("level 99"))), state)
        engine.scanConfiguredFolders()
        val current = store.fileVersion(folderId, "slot.sav")!!
        assertEquals(hashOf("level 99"), current.contentSha256)
        assertEquals(indexed.localSequence, current.localSequence)
    }

    @Test fun aScanStoppedForAFileActionEndsInsteadOfSkippingTheFolder() = withFolder { store, engine, folderId, root ->
        Files.writeString(root.resolve("slot.sav"), "level 20")
        Files.writeString(root.resolve("other.sav"), "level 3")
        engine.scanConfiguredFolders()
        val before = store.fileVersions(folderId)

        val stop = com.syncdroid.shared.sync.WorkStop().also { it.request() }
        val outcome = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withContext(com.syncdroid.shared.sync.LocalWorkPulse.stoppedBy(stop)) {
                runCatching { engine.scanConfiguredFolders() }
            }
        }

        // An unreadable folder is skipped and the sync carries on. A stopped scan must end the sync.
        assertEquals(true, outcome.exceptionOrNull() is com.syncdroid.shared.sync.WorkStoppedException)
        assertEquals(before, store.fileVersions(folderId))
    }
}
