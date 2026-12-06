package com.synctosh.app.mesh

import com.syncdroid.shared.sync.LiveFileTransfer
import com.syncdroid.shared.sync.TransferDirection
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class FileContentSyncTest {
    @Test
    fun wholeFilesUpdatesAndDeletionsSyncBetweenConfiguredPeers() = runBlocking {
        val directory = Files.createTempDirectory("synctosh-content-session")
        val firstIdentity = memoryIdentity("content-first")
        val secondIdentity = memoryIdentity("content-second")
        val firstFolder = Files.createDirectory(directory.resolve("first-folder"))
        val secondFolder = Files.createDirectory(directory.resolve("second-folder"))

        MeshStore(directory.resolve("first.db")).use { firstStore ->
            MeshStore(directory.resolve("second.db")).use { secondStore ->
                val profile = firstStore.createMesh("Content mesh", "First Mac", firstIdentity)
                val parents = firstStore.membershipEvents(profile.groupId)
                firstStore.applyMembership(
                    profile.groupName,
                    MembershipEvent.createAddDevice(
                        profile.groupId,
                        "Second Mac",
                        secondIdentity.publicKey,
                        firstIdentity,
                        parents.map { it.eventId },
                        parents.fold(VersionVector()) { vector, event -> vector.merge(event.version) }
                            .increment(firstIdentity.deviceId),
                    ),
                )
                val folder = signedFolder(profile.groupId, firstIdentity)
                firstStore.importBundle(
                    MeshStateBundle(profile.groupName, firstStore.membershipEvents(profile.groupId), listOf(folder)),
                )
                val secondProfile = secondStore.importBundle(
                    MeshWireCodec.decode(MeshWireCodec.encode(firstStore.exportBundle())),
                    requiredLocalDeviceId = secondIdentity.deviceId,
                )
                firstStore.configureFolder(folder.folderId, firstIdentity.deviceId, firstFolder)
                secondStore.configureFolder(folder.folderId, secondIdentity.deviceId, secondFolder)
                firstStore.recordTlsKey(profile.groupId, secondIdentity.deviceId, secondIdentity.publicKey.encoded)
                secondStore.recordTlsKey(profile.groupId, firstIdentity.deviceId, firstIdentity.publicKey.encoded)

                val firstFile = firstFolder.resolve("nested/slot.sav")
                Files.createDirectories(firstFile.parent)
                Files.write(firstFile, byteArrayOf(1, 2, 3, 4))
                val largeContent = ByteArray(2 * 1024 * 1024 + 73) { index -> (index * 31).toByte() }
                Files.write(firstFolder.resolve("large.sav"), largeContent)
                val sender = mutableListOf<LiveFileTransfer?>()
                val receiver = mutableListOf<LiveFileTransfer?>()
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile,
                    firstTransfer = sender::add, secondTransfer = receiver::add)
                for ((events, direction) in listOf(sender to TransferDirection.Sending, receiver to TransferDirection.Receiving)) {
                    assertEquals(setOf("large.sav", "nested/slot.sav"), events.filterNotNull().map { it.path }.toSet())
                    assertTrue(events.filterNotNull().all { it.direction == direction })
                    assertTrue(events.filterNotNull().all { it.folderId == folder.folderId })
                    assertTrue(events.filterNotNull().any { it.completedBytes == largeContent.size.toLong() && it.totalBytes == it.completedBytes })
                    assertEquals(null, events.last())
                }
                val lastFileSync = secondStore.folders(profile.groupId, secondIdentity.deviceId).single().lastFileSyncMillis
                assertTrue(lastFileSync != null)
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)
                assertEquals(lastFileSync, secondStore.folders(profile.groupId, secondIdentity.deviceId).single().lastFileSyncMillis)
                val received = secondStore.recentTransfers(folder.folderId)
                val sent = firstStore.recentTransfers(folder.folderId)
                assertEquals(2, sent.size)
                assertEquals(sent.map { it.path }, received.map { it.path })
                assertTrue(sent.all { it.peerId == secondIdentity.deviceId && it.direction == TransferDirection.Sending })
                assertTrue(received.all { it.peerId == firstIdentity.deviceId && it.direction == TransferDirection.Receiving })
                assertContentEquals(byteArrayOf(1, 2, 3, 4), Files.readAllBytes(secondFolder.resolve("nested/slot.sav")))
                assertContentEquals(largeContent, Files.readAllBytes(secondFolder.resolve("large.sav")))
                for (path in listOf("nested/slot.sav", "large.sav")) {
                    assertTrue(firstStore.lastSyncedAt(firstStore.fileVersion(folder.folderId, path)!!) != null)
                    assertTrue(secondStore.lastSyncedAt(secondStore.fileVersion(folder.folderId, path)!!) != null)
                }
                assertTrue(FileSyncEngine(secondStore, secondIdentity, secondProfile).managedFiles(folder.folderId)
                    .all { it.sourceDeviceName == "First Mac" })


                Files.write(secondFolder.resolve("nested/slot.sav"), byteArrayOf(9, 8, 7, 6, 5))
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)
                assertContentEquals(byteArrayOf(9, 8, 7, 6, 5), Files.readAllBytes(firstFile))

                val oldReceipt = received.single { it.path == "nested/slot.sav" }
                assertFailsWith<IllegalArgumentException> {
                    FileSyncEngine(secondStore, secondIdentity, secondProfile)
                        .deleteFromThisDevice(folder.folderId, oldReceipt.path, oldReceipt.contentSha256)
                }
                val excluded = received.single { it.path == "large.sav" }
                val receiverEngine = FileSyncEngine(secondStore, secondIdentity, secondProfile)
                receiverEngine.deleteFromThisDevice(folder.folderId, excluded.path, excluded.contentSha256)
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)
                assertFalse(Files.exists(secondFolder.resolve(excluded.path)))
                assertContentEquals(largeContent, Files.readAllBytes(firstFolder.resolve(excluded.path)))
                val recovery = requireNotNull(secondStore.activeDeletion(folder.folderId, excluded.path, excluded.contentSha256))
                FileHistoryRepository(secondStore, secondIdentity.deviceId).recover(recovery.eventId, secondProfile)
                assertContentEquals(largeContent, Files.readAllBytes(secondFolder.resolve(excluded.path)))
                receiverEngine.deleteFromThisDevice(folder.folderId, excluded.path, excluded.contentSha256)
                receiverEngine.allowFileSyncAgain(folder.folderId, excluded.path)
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)
                assertContentEquals(largeContent, Files.readAllBytes(secondFolder.resolve(excluded.path)))

                Files.delete(firstFile)
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)
                assertFalse(Files.exists(secondFolder.resolve("nested/slot.sav")))
                assertTrue(firstStore.unresolvedConflicts().isEmpty())
                assertTrue(secondStore.unresolvedConflicts().isEmpty())

                val deleted = secondStore.fileHistory().first { it.action == FileHistoryAction.DELETED }
                assertTrue(deleted.recoveryPath != null)
                FileHistoryRepository(secondStore, secondIdentity.deviceId).recover(deleted.eventId, secondProfile)
                FileSyncEngine(secondStore, secondIdentity, secondProfile).scanConfiguredFolders(recordHistory = false)
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)
                assertContentEquals(byteArrayOf(9, 8, 7, 6, 5), Files.readAllBytes(firstFile))
                assertTrue(secondStore.fileHistory().any { it.action == FileHistoryAction.RECOVERED })

                // Exercise both whole-file and resumable downloads after the receiving peer scanned.
                for (relativePath in listOf("nested/slot.sav", "large.sav")) {
                    val source = firstFolder.resolve(relativePath)
                    val target = secondFolder.resolve(relativePath)
                    val remoteEdit = if (relativePath == "large.sav") ByteArray(2 * 1024 * 1024) { 73 } else byteArrayOf(73)
                    Files.write(source, remoteEdit)
                    val localEdit = "edited while the remote version was downloading".toByteArray()
                    assertFailsWith<IllegalStateException> {
                        syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile,
                            beforeSecondDownload = { Files.write(target, localEdit) })
                    }
                    assertContentEquals(localEdit, Files.readAllBytes(target))
                    val receiver = FileSyncEngine(secondStore, secondIdentity, secondProfile)
                    receiver.scanConfiguredFolders()
                    val sender = FileSyncEngine(firstStore, firstIdentity, profile)
                    val plans = receiver.receiveIndexes(firstIdentity.deviceId, listOf(requireNotNull(sender.buildFullUpdate(folder.folderId))))
                    assertEquals(FileSyncAction.Conflict, plans.first { it.relativePath == relativePath }.action)
                }
            }
        }
    }

    @Test
    fun partialBlocksResumeAfterStoreIsReopened() {
        val directory = Files.createTempDirectory("synctosh-resume")
        val database = directory.resolve("mesh.db")
        val source = directory.resolve("source.sav")
        val destination = Files.createDirectory(directory.resolve("destination"))
        val transfers = Files.createDirectory(directory.resolve("transfers"))
        val content = ByteArray(700 * 1024 + 19) { index -> (index * 17 + 3).toByte() }
        Files.write(source, content)
        val version = FileVersion(
            "folder", "restored.sav", "file", content.size.toLong(), 1_700_000_000_000,
            Files.newInputStream(source).use(::sha256Hex), null, false,
            VersionVector(mapOf("sender" to 1)), "sender", 1,
        )
        val manifest = BlockManifestBuilder.build(version, source)
        val midpoint = manifest.blocks.size / 2

        MeshStore(database).use { store ->
            val receiver = ResumableBlockReceiver(store, transfers, AtomicFileApplier(destination))
            manifest.blocks.take(midpoint).forEach { block ->
                receiver.acceptBlock(manifest, block.index, blockBytes(source, block))
            }
            assertEquals(manifest.blocks.drop(midpoint).map(FileBlock::index), receiver.missingBlocks(manifest))
        }

        MeshStore(database).use { reopened ->
            val receiver = ResumableBlockReceiver(reopened, transfers, AtomicFileApplier(destination))
            assertEquals(manifest.blocks.drop(midpoint).map(FileBlock::index), receiver.missingBlocks(manifest))
            manifest.blocks.drop(midpoint).forEach { block ->
                receiver.acceptBlock(manifest, block.index, blockBytes(source, block))
            }
        }
        assertContentEquals(content, Files.readAllBytes(destination.resolve("restored.sav")))
    }

    @Test
    fun concurrentEditsCanKeepBothWithANumberedCopy() = runBlocking {
        val directory = Files.createTempDirectory("synctosh-conflict-session")
        val firstIdentity = memoryIdentity("conflict-first")
        val secondIdentity = memoryIdentity("conflict-second")
        val firstFolder = Files.createDirectory(directory.resolve("first-folder"))
        val secondFolder = Files.createDirectory(directory.resolve("second-folder"))

        MeshStore(directory.resolve("first.db")).use { firstStore ->
            MeshStore(directory.resolve("second.db")).use { secondStore ->
                val profile = firstStore.createMesh("Conflict mesh", "First Mac", firstIdentity)
                val parents = firstStore.membershipEvents(profile.groupId)
                firstStore.applyMembership(
                    profile.groupName,
                    MembershipEvent.createAddDevice(
                        profile.groupId,
                        "Second Mac",
                        secondIdentity.publicKey,
                        firstIdentity,
                        parents.map { it.eventId },
                        parents.fold(VersionVector()) { vector, event -> vector.merge(event.version) }
                            .increment(firstIdentity.deviceId),
                    ),
                )
                val folder = signedFolder(profile.groupId, firstIdentity)
                firstStore.importBundle(
                    MeshStateBundle(profile.groupName, firstStore.membershipEvents(profile.groupId), listOf(folder)),
                )
                val secondProfile = secondStore.importBundle(
                    MeshWireCodec.decode(MeshWireCodec.encode(firstStore.exportBundle())),
                    requiredLocalDeviceId = secondIdentity.deviceId,
                )
                firstStore.configureFolder(folder.folderId, firstIdentity.deviceId, firstFolder)
                secondStore.configureFolder(folder.folderId, secondIdentity.deviceId, secondFolder)
                firstStore.recordTlsKey(profile.groupId, secondIdentity.deviceId, secondIdentity.publicKey.encoded)
                secondStore.recordTlsKey(profile.groupId, firstIdentity.deviceId, firstIdentity.publicKey.encoded)

                Files.write(firstFolder.resolve("slot.sav"), byteArrayOf(1, 2, 3))
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)

                val firstEdit = byteArrayOf(10, 11, 12, 13)
                val secondEdit = byteArrayOf(20, 21, 22, 23, 24)
                Files.write(firstFolder.resolve("slot.sav"), firstEdit)
                Files.write(secondFolder.resolve("slot.sav"), secondEdit)
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)

                val conflict = firstStore.unresolvedConflictReviews().single()
                assertEquals(
                    "slot_1.sav",
                    firstStore.queueConflictResolution(
                        conflict.conflict.conflictId,
                        ConflictResolutionAction.KEEP_BOTH,
                        firstIdentity.deviceId,
                    ),
                )
                syncOnce(firstStore, firstIdentity, profile, secondStore, secondIdentity, secondProfile)

                assertContentEquals(firstEdit, Files.readAllBytes(firstFolder.resolve("slot.sav")))
                assertContentEquals(secondEdit, Files.readAllBytes(firstFolder.resolve("slot_1.sav")))
                assertTrue(firstStore.unresolvedConflicts().isEmpty())
            }
        }
    }

    private suspend fun syncOnce(
        firstStore: MeshStore,
        firstIdentity: MacDeviceIdentity,
        firstProfile: MeshProfile,
        secondStore: MeshStore,
        secondIdentity: MacDeviceIdentity,
        secondProfile: MeshProfile,
        firstTransfer: (LiveFileTransfer?) -> Unit = {},
        secondTransfer: (LiveFileTransfer?) -> Unit = {},
        beforeSecondDownload: () -> Unit = {},
    ) {
        val serverDone = CompletableDeferred<Unit>()
        val server = MeshPeerServer(DeviceTlsContext(firstIdentity, allowUnknownPeer = true)) { connection ->
            runCatching {
                val remote = StablePeerAuthenticator(firstStore, firstIdentity, firstProfile.groupId).authenticate(connection)
                MeshFileSyncSession(firstStore, firstIdentity, firstProfile, onFileTransfer = firstTransfer).run(connection, remote)
            }.onSuccess { serverDone.complete(Unit) }
                .onFailure(serverDone::completeExceptionally)
        }
        try {
            val port = server.start()
            MeshPeerClient(DeviceTlsContext(secondIdentity, allowUnknownPeer = true))
                .connect(InetAddress.getLoopbackAddress(), port)
                .use { connection ->
                    val remote = StablePeerAuthenticator(secondStore, secondIdentity, secondProfile.groupId).authenticate(connection)
                    MeshFileSyncSession(secondStore, secondIdentity, secondProfile,
                        onIncomingTransferPlanned = { if (it > 0) beforeSecondDownload() },
                        onFileTransfer = secondTransfer,
                    ).run(connection, remote)
                }
            withTimeout(15_000) { serverDone.await() }
        } finally {
            server.close()
        }
    }

    private fun signedFolder(groupId: String, signer: MacDeviceIdentity): FolderAnnouncement {
        val unsigned = FolderAnnouncement(
            eventId = "",
            groupId = groupId,
            folderId = "folder-content-test",
            displayName = "Game saves",
            includePatterns = listOf("*.sav"),
            excludePatterns = emptyList(),
            signerDeviceId = signer.deviceId,
            version = VersionVector().increment(signer.deviceId),
            createdAtMillis = System.currentTimeMillis(),
            signatureBase64 = "",
        )
        val payload = unsigned.canonicalPayload()
        return unsigned.copy(
            eventId = eventIdFor(payload),
            signatureBase64 = Base64.getEncoder().encodeToString(signer.sign(payload)),
        )
    }

    private fun memoryIdentity(alias: String): MacDeviceIdentity {
        val path: Path = Files.createTempDirectory("synctosh-content-identity").resolve("identity.p12")
        return MacDeviceIdentity(alias, path, legacyKeyStoreFactory = null)
    }

    private fun blockBytes(source: Path, block: FileBlock): ByteArray = java.io.RandomAccessFile(source.toFile(), "r").use {
        it.seek(block.offsetBytes)
        ByteArray(block.sizeBytes).also(it::readFully)
    }
}
