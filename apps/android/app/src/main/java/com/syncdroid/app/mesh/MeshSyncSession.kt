package com.syncdroid.app.mesh

import com.syncdroid.app.sync.FolderExceptionRepository
import com.syncdroid.app.data.FolderTransferEntity
import com.syncdroid.shared.sync.RecentFileTransfer
import com.syncdroid.shared.sync.FileTransferMonitor
import com.syncdroid.shared.sync.LiveFileTransfer
import com.syncdroid.shared.sync.TransferDirection
import android.content.Context
import android.net.Uri
import com.syncdroid.app.data.FileVersionEntity
import com.syncdroid.app.data.LocalFolderBindingEntity
import com.syncdroid.app.data.RemoteFileVersionEntity
import com.syncdroid.app.data.SyncDroidDatabase
import com.syncdroid.app.storage.SyncFilterRules
import com.syncdroid.app.storage.LowStorageApprovalStore
import com.syncdroid.app.storage.StorageCapacity
import com.syncdroid.app.storage.StorageCapacityGuard
import com.syncdroid.app.storage.StorageSyncWarning
import com.syncdroid.app.cloud.AndroidFolderKeyStore
import com.syncdroid.shared.cloud.CloudEncryptedObjects
import com.syncdroid.app.sync.AtomicFileApplier
import com.syncdroid.app.sync.BlockManifest
import com.syncdroid.app.sync.BlockManifestBuilder
import com.syncdroid.app.sync.BlockManifestRepository
import com.syncdroid.app.sync.CASE_CLASH_REASON
import com.syncdroid.app.sync.FileSyncAction
import com.syncdroid.app.sync.FileSyncPlan
import com.syncdroid.app.sync.FileHistoryRepository
import com.syncdroid.app.sync.FileTransferWireCodec
import com.syncdroid.app.sync.DocumentTreeFileApplier
import com.syncdroid.app.sync.FolderIndexUpdate
import com.syncdroid.app.sync.IndexAcceptance
import com.syncdroid.app.sync.IndexedFileRecord
import com.syncdroid.app.sync.PeerFileServer
import com.syncdroid.app.sync.RemoteIndexRepository
import com.syncdroid.app.sync.ResumableBlockPeerClient
import com.syncdroid.app.sync.ResumableBlockReceiver
import com.syncdroid.app.sync.SnapshotRepository
import com.syncdroid.app.sync.SyncFileApplier
import com.syncdroid.app.sync.VersionVector
import com.syncdroid.app.sync.WholeFilePeerClient
import com.syncdroid.shared.protocol.FileTransferMessage
import com.syncdroid.shared.protocol.MESH_SESSION_BUSY_REASON
import com.syncdroid.shared.protocol.MeshSessionMessage
import com.syncdroid.shared.protocol.SessionFolderKey
import com.syncdroid.shared.sync.ActiveTransferClaims
import com.syncdroid.shared.sync.activeTransferKey
import com.syncdroid.shared.sync.fitIndexUpdates
import com.syncdroid.shared.update.MeshUpdateCache
import com.syncdroid.shared.update.MeshUpdateExchange
import java.io.File
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

class MeshSyncSession(
    context: Context,
    private val database: SyncDroidDatabase,
    private val identity: AndroidDeviceIdentity,
    private val groupId: String,
    private val groupName: String,
    private val updateCache: MeshUpdateCache? = null,
    private val onBytesTransferred: (Long) -> Unit = {},
    private val onIncomingTransferPlanned: (Long) -> Unit = {},
    private val onIncomingBytesTransferred: (Long) -> Unit = {},
    onFileTransfer: (LiveFileTransfer?) -> Unit = {},
    /**
     * Called once the peer has answered the opening message, which is the first sign it has taken
     * this session rather than declining it as busy or leaving it queued behind another device.
     */
    private val onPeerAnswered: () -> Unit = {},
) {
    private val fileTransfer = FileTransferMonitor(onChange = onFileTransfer)

    private fun recordPayload(bytes: Long) {
        fileTransfer.record(bytes)
        onBytesTransferred(bytes)
    }

    private val appContext = context.applicationContext
    private val syncDao = database.syncDao()
    private val replication = MeshReplicationRepository(database, identity)
    private val folderExceptions = FolderExceptionRepository(database, identity)
    private val snapshots = SnapshotRepository(
        database,
        identity,
        scanCacheDirectory = File(appContext.filesDir, "scan-cache"),
    )
    private val remoteIndexes = RemoteIndexRepository(database, identity.deviceId)
    private val blockManifests = BlockManifestRepository(syncDao)
    private val fileHistory = FileHistoryRepository(appContext, database, identity.deviceId)
    private val storageCapacity = StorageCapacityGuard(appContext)
    private val lowStorageApprovals = LowStorageApprovalStore(appContext)
    private val chatAttachments = ChatAttachmentStore(appContext, database)
    private val folderKeys = AndroidFolderKeyStore(appContext, syncDao)
    private val chatSentMarks = ChatSentMarkStore(appContext)

    suspend fun run(connection: AuthenticatedPeerConnection): MeshSyncResult {
        val result = runFiles(connection)
        exchangeUpdates(connection)
        return result
    }

    suspend fun exchangeUpdates(connection: AuthenticatedPeerConnection) {
        updateCache?.let { cache ->
            runCatching {
                MeshUpdateExchange(cache).run(identity.deviceId, connection.peer.deviceId,
                    send = { connection.send(MeshSessionCodec.encode(it)) },
                    receive = { MeshSessionCodec.decode(connection.receive()) })
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    suspend fun runFiles(connection: AuthenticatedPeerConnection): MeshSyncResult {
        val result = try {
            com.syncdroid.app.cloud.CloudTransferGate.tryMesh(
                onStop = { connection.stepAside(MeshSessionCodec.encode(MeshSessionMessage.Error(SESSION_BUSY_REASON))) },
            ) {
                fileTransfer.duringSession { connection.keepingAlive { runFilesAdmitted(connection) } }
            }
        } catch (stopped: com.syncdroid.shared.sync.WorkStoppedException) {
            throw SyncPausedForFileActionException(stopped)
        }
        if (result != null) return result
        connection.declineBusySession()
        throw PeerSessionBusyException()
    }

    private suspend fun runFilesAdmitted(connection: AuthenticatedPeerConnection): MeshSyncResult {
        val remoteDeviceId = connection.peer.deviceId
        require(database.meshDao().getDevice(groupId, remoteDeviceId)?.trustState == "TRUSTED") {
            "The connected device is not a trusted member of this mesh"
        }

        val chatPlan = com.syncdroid.shared.protocol.planChatSend(
            chatSentMarks.load(groupId, remoteDeviceId),
            replication.newestChatLocalOrder(groupId),
            System.currentTimeMillis(),
        )
        val receiveResult = exchangeMetadata(connection, chatPlan)
        onPeerAnswered()
        exchangeFolderKeys(connection)
        // The peer sends its folder keys only after it has taken in our mesh state, chat included.
        chatSentMarks.save(groupId, remoteDeviceId, chatPlan.markOnceReceived)
        chatAttachments.cleanupExpired(groupId)
        cleanupStaleTransfers()
        val missingAttachments = chatAttachments.missing(
            database.chatDao().recentMessages(groupId, MAX_REPLICATED_CHAT_ATTACHMENTS)
                .asReversed().map { it.toDomain() },
        )
        scanConfiguredFolders()

        val localCatalog = buildCatalog(remoteDeviceId)
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.Catalog(localCatalog)))
        val remoteCatalog = connection.receiveSession<MeshSessionMessage.Catalog>().folders

        val updates = fitIndexUpdates(buildUpdatesForPeer(remoteCatalog))
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.IndexBatch(updates)))
        val receivedUpdates = connection.receiveSession<MeshSessionMessage.IndexBatch>().updates
        val receivedPlans = receiveIndexes(remoteDeviceId, receivedUpdates)
        val receivedKeys = receivedPlans.mapTo(mutableSetOf()) { it.planKey() }
        val pendingPlans = remoteIndexes.pendingPlans(
            remoteDeviceId,
            syncDao.enabledFolders(groupId).map { it.folderId },
        ).filterNot { it.planKey() in receivedKeys }
        val candidatePlans = (receivedPlans + pendingPlans)
            .sortedWith(compareBy({ it.remote.folderId }, { it.remote.remoteSequence }))
        val transferClaims = ActiveTransferClaims.claim(
            candidatePlans.filter { it.action == FileSyncAction.DownloadRemote && !it.remote.deleted }
                .map(FileSyncPlan::transferClaimKey),
        )
        try {
        val plans = candidatePlans.filter { plan ->
            plan.action != FileSyncAction.DownloadRemote || plan.remote.deleted ||
                transferClaims.owns(plan.transferClaimKey())
        }
        val prepared = prepareDownloads(plans)
        val localRequestCount = prepared.sumOf(PreparedDownload::requestCount) + missingAttachments.size
        onIncomingTransferPlanned(
            prepared.sumOf(PreparedDownload::expectedBytes) +
                missingAttachments.sumOf { it.attachment?.sizeBytes ?: 0L },
        )
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.TransferPlan(localRequestCount)))
        val remoteRequestCount = connection.receiveSession<MeshSessionMessage.TransferPlan>().requestCount

        val downloadResult = if (identity.deviceId < remoteDeviceId) {
            val result = downloadPhase(connection, remoteDeviceId, prepared, missingAttachments)
            connection.send(MeshSessionCodec.encode(MeshSessionMessage.PhaseDone))
            serveRequests(connection, remoteRequestCount, remoteDeviceId)
            result
        } else {
            serveRequests(connection, remoteRequestCount, remoteDeviceId)
            val result = downloadPhase(connection, remoteDeviceId, prepared, missingAttachments)
            connection.send(MeshSessionCodec.encode(MeshSessionMessage.PhaseDone))
            result
        }
        database.meshDao().updateLastSeen(groupId, remoteDeviceId, System.currentTimeMillis())
        return MeshSyncResult(
            newChatMessages = receiveResult.newChatMessages,
            storageWarning = mergeStorageWarnings(downloadResult.warnings),
            storageBlockedFolderIds = downloadResult.blockedFolderIds,
            appliedChangeCount = downloadResult.appliedChangeCount,
            replicatedStateChanged = receiveResult.replicatedStateChanged,
        )
        } finally {
            transferClaims.close()
        }
    }

    suspend fun syncCloudFolder(remote: com.syncdroid.shared.cloud.CloudRemoteStore, folderId: String): com.syncdroid.shared.cloud.CloudTransferResult {
        val folder = requireNotNull(syncDao.getFolder(folderId))
        require(folder.groupId == groupId)
        val binding = requireNotNull(syncDao.getBinding(folderId, identity.deviceId))
        require(binding.state == "CONFIGURED" && !binding.localLocation.isNullOrBlank()) { "Folder is not configured" }
        val location = requireNotNull(binding.localLocation)
        if (!location.startsWith("content://", true)) require(File(location).isDirectory) { "The configured folder is unavailable" }
        val key = folderKeys.getOrCreate(folderId).shared()
        scanConfiguredFolders()
        val parent = remote.ensureFolder(remote.ensureFolder(remote.rootId, "SyncDroid"), folder.displayName)
        val items = remote.list(parent).associateBy { it.name }
        var result = com.syncdroid.shared.cloud.CloudTransferResult()
        for (publisher in database.meshDao().trustedDevices(groupId).filter { it.deviceId != identity.deviceId }) {
            val manifests = folderKeys.all(folderId).mapNotNull { saved ->
                val candidateKey = saved.shared()
                val item = items[CloudEncryptedObjects.manifestName(candidateKey, publisher.deviceId)] ?: return@mapNotNull null
                require(item.sizeBytes in 1..(64L * 1024 * 1024 + 1024)) { "Cloud manifest is too large" }
                val temp = File.createTempFile("cloud-manifest-", ".sdenc", transferCache())
                try {
                    remote.download(item.id, temp.toPath())
                    // An unsigned or forged manifest is skipped rather than stopping this folder's sync.
                    runCatching {
                        candidateKey to CloudEncryptedObjects.decryptManifest(
                            candidateKey, publisher.deviceId, temp.readBytes(), decodePublicKey(publisher.publicKeyBase64),
                        )
                    }.getOrNull()
                } finally { temp.delete() }
            }
            val (sourceKey, manifest) = manifests.maxByOrNull { it.second.publishedAtMillis } ?: continue
            var blocked = false
            for (plan in receiveIndexes(publisher.deviceId, listOf(manifest.index))) {
                require(plan.remote.folderId == folderId)
                when (plan.action) {
                    FileSyncAction.Conflict, FileSyncAction.SendLocal -> {
                        blocked = true
                        if (plan.action == FileSyncAction.Conflict) result = result.copy(conflicts = result.conflicts + 1)
                    }
                    FileSyncAction.Nothing -> if (!blocked) remoteIndexes.acknowledgeRemoteApplied(publisher.deviceId, plan.remote)
                    FileSyncAction.DownloadRemote -> {
                        val applier = requireNotNull(binding.fileApplierOrNull(plan)) { "Folder permission is unavailable" }
                        if (!plan.remote.deleted && applier.storageProblem(plan.relativePath) != null) {
                            remoteIndexes.recordConflict(folderId, plan.local, plan.remote)
                            blocked = true
                            result = result.copy(conflicts = result.conflicts + 1)
                            continue
                        }
                        val before = syncDao.fileVersion(folderId, plan.relativePath)
                        if (plan.remote.deleted) {
                            if (plan.remote.purgeRecovery) {
                                applier.delete(plan.relativePath)
                                fileHistory.purgeRecoveries(folderId, plan.relativePath)
                            } else if (before != null && !before.deleted) fileHistory.deleteWithRecovery(binding, listOf(before), publisher.deviceId, skipMissing = true)
                            else applier.delete(plan.relativePath)
                        } else {
                            check(storageCapacity.warningForIncomingFile(binding, plan.remote.sizeBytes, lowStorageApprovals) == null) {
                                "Not enough approved free space for this cloud download"
                            }
                            val name = if (manifest.publisherScopedFiles) CloudEncryptedObjects.publisherFileName(sourceKey, publisher.deviceId,
                                plan.remote.fileId, plan.remote.contentSha256)
                                else CloudEncryptedObjects.fileName(sourceKey, plan.remote.fileId, plan.remote.contentSha256)
                            val item = items[name] ?: error("Cloud file is missing; retry sync after the other device finishes uploading")
                            val encrypted = File.createTempFile("cloud-download-", ".sdenc", transferCache())
                            val plain = File.createTempFile("cloud-download-", ".part", transferCache())
                            try {
                                remote.download(item.id, encrypted.toPath())
                                CloudEncryptedObjects.decryptFile(sourceKey, plan.remote.fileId, plan.remote.contentSha256, encrypted.toPath(), plain.toPath())
                                plain.inputStream().use { applier.apply(plan.relativePath, it, plan.remote.contentSha256, plan.remote.modifiedAtMillis) }
                            } finally { encrypted.delete(); plain.delete() }
                            fileHistory.recordRemoteApplied(plan.remote, before == null || before.deleted)
                            result = result.copy(downloadedFiles = result.downloadedFiles + 1,
                                transferredBytes = result.transferredBytes + plan.remote.sizeBytes)
                        }
                        remoteIndexes.markRemoteApplied(publisher.deviceId, plan.remote, !blocked)
                    }
                }
            }
        }
        val current = buildUpdatesForPeer(emptyList()).single { it.folderId == folderId }
        val liveNames = mutableSetOf<String>()
        for (file in current.files.filterNot { it.deleted }) {
            val name = CloudEncryptedObjects.publisherFileName(key, identity.deviceId, file.fileId, file.contentSha256)
            liveNames += name
            if (name in items) continue
            val direct = binding.directDirectoryOrNull()
            val staged = if (direct == null) materializeSafRequest(binding,
                FileTransferMessage.WholeFileRequest(folderId, file.fileId, file.relativePath, file.contentSha256)) else null
            val root = requireNotNull(direct ?: staged) { "Cloud upload source is unavailable" }
            val source = File(root, file.relativePath).canonicalFile
            require(source.toPath().startsWith(root.canonicalFile.toPath()))
            val encrypted = File.createTempFile("cloud-upload-", ".sdenc", transferCache())
            try {
                CloudEncryptedObjects.encryptFile(key, file.fileId, file.contentSha256, source.toPath(), encrypted.toPath())
                remote.upload(parent, name, encrypted.toPath())
                result = result.copy(uploadedFiles = result.uploadedFiles + 1, transferredBytes = result.transferredBytes + file.sizeBytes)
            } finally { encrypted.delete(); staged?.deleteRecursively() }
        }
        val manifest = com.syncdroid.shared.cloud.CloudFolderManifest(folderId, folder.displayName, identity.deviceId,
            System.currentTimeMillis(), current, publisherScopedFiles = true)
        val temp = File.createTempFile("cloud-publish-", ".sdenc", transferCache())
        try {
            temp.writeBytes(CloudEncryptedObjects.encryptManifest(key, manifest, identity::sign))
            remote.upload(parent, CloudEncryptedObjects.manifestName(key, identity.deviceId), temp.toPath())
        } finally { temp.delete() }
        val ledgerId = UUID.nameUUIDFromBytes(parent.toByteArray())
        com.syncdroid.shared.cloud.CloudRetentionLedger(File(appContext.filesDir, "cloud-retention/$ledgerId.json").toPath())
            .expiredObjects(items.values, liveNames, folderKeys.all(folderId).map { CloudEncryptedObjects.publisherFilePrefix(it.shared(), identity.deviceId) })
            .forEach { remote.trash(it.id) }
        return result
    }

    private fun com.syncdroid.app.cloud.FolderKeyMaterial.shared() =
        com.syncdroid.shared.cloud.FolderKeyMaterial(folderId, keyId, bytes)

    private suspend fun exchangeMetadata(
        connection: AuthenticatedPeerConnection,
        chatPlan: com.syncdroid.shared.protocol.ChatSendPlan,
    ): MeshReceiveResult {
        val local = MeshWireCodec.encode(replication.export(
            groupId, groupName, chatPlan.afterLocalOrder, chatPlan.markOnceReceived.throughLocalOrder,
        ))
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.Metadata(local)))
        val remote = try {
            connection.receiveSession<MeshSessionMessage.Metadata>()
        } catch (timeout: SocketTimeoutException) {
            // Desktop apps sync one peer at a time and queue the rest, so a long wait before the
            // first reply means the peer is busy rather than that this sync failed.
            throw PeerSessionBusyException().apply { initCause(timeout) }
        }
        return replication.receive(MeshWireCodec.decode(remote.bundle))
    }

    private suspend fun exchangeFolderKeys(connection: AuthenticatedPeerConnection) {
        val local = syncDao.folderKeys().flatMap { stored ->
            folderKeys.all(stored.folderId).map { SessionFolderKey(it.folderId, it.keyId, it.bytes) }
        }
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.FolderKeys(local)))
        val remote = connection.receiveSession<MeshSessionMessage.FolderKeys>()
        val knownFolders = syncDao.enabledFolders(groupId).mapTo(mutableSetOf()) { it.folderId }
        remote.keys.filter { it.folderId in knownFolders }.forEach { value ->
            folderKeys.import(value.folderId, value.keyId, value.keyBytes)
        }
    }

    private suspend fun scanConfiguredFolders() {
        val folders = syncDao.enabledFolders(groupId).associateBy { it.folderId }
        syncDao.configuredBindings(identity.deviceId, groupId).forEach { binding ->
            val folder = folders[binding.folderId] ?: return@forEach
            val rules = SyncFilterRules(
                includes = JSONArray(folder.includePatternsJson).strings(),
                excludes = JSONArray(folder.excludePatternsJson).strings(),
            )
            val location = binding.configuredLocationOrNull() ?: return@forEach
            if (location.startsWith("content://", true)) {
                snapshots.scanDocumentTree(appContext, folder.folderId, identity.deviceId, Uri.parse(location), rules)
            } else {
                val root = File(location)
                if (root.isDirectory) snapshots.scanDirectFolder(folder.folderId, identity.deviceId, root, rules)
            }
        }
    }

    private suspend fun buildCatalog(remoteDeviceId: String): List<FolderClock> =
        syncDao.enabledFolders(groupId).mapNotNull { folder ->
            val local = syncDao.folderIndexState(folder.folderId, identity.deviceId) ?: return@mapNotNull null
            val knownPeer = syncDao.folderIndexState(folder.folderId, remoteDeviceId)
            FolderClock(
                folder.folderId,
                local.indexEpoch,
                local.maxSequence,
                knownPeer?.indexEpoch ?: 0,
                knownPeer?.metadataReceivedSequence ?: 0,
                knownPeer?.contentAppliedSequence ?: 0,
            )
        }

    private suspend fun buildUpdatesForPeer(remoteCatalog: List<FolderClock>): List<FolderIndexUpdate> {
        val peerByFolder = remoteCatalog.associateBy(FolderClock::folderId)
        return syncDao.enabledFolders(groupId).mapNotNull { folder ->
            val local = syncDao.folderIndexState(folder.folderId, identity.deviceId) ?: return@mapNotNull null
            val peer = peerByFolder[folder.folderId]
            val full = peer == null || peer.knownPeerIndexEpoch != local.indexEpoch ||
                peer.knownPeerReceivedSequence > local.maxSequence
            val previous = if (full) 0 else peer.knownPeerReceivedSequence
            if (!full && previous == local.maxSequence) return@mapNotNull null
            val versions = (if (full) syncDao.fileVersions(folder.folderId) else {
                syncDao.fileVersionsAfter(folder.folderId, previous, MAX_INDEX_FILES)
            }).sortedBy(FileVersionEntity::localSequence)
            // A capped query ends the range at its last record; the peer asks for the rest next session.
            val lastSequence = if (!full && versions.size >= MAX_INDEX_FILES) versions.last().localSequence else local.maxSequence
            val binding = syncDao.getBinding(folder.folderId, identity.deviceId)
            val excluded = folderExceptions.locallyActivePaths(folder.folderId)
            val records = versions.filter { it.deleted || it.relativePath !in excluded }.map { it.toIndexedRecord(binding) }
            FolderIndexUpdate(
                folder.folderId,
                local.indexEpoch,
                previous,
                records.lastOrNull()?.sequence ?: lastSequence,
                full,
                records,
            )
        }
    }

    private suspend fun FileVersionEntity.toIndexedRecord(binding: LocalFolderBindingEntity?): IndexedFileRecord {
        var manifest: BlockManifest? = null
        if (!deleted && sizeBytes >= RESUMABLE_THRESHOLD_BYTES) {
            val root = binding?.directDirectoryOrNull()
            val source = root?.let { File(it, relativePath) }
            if (source?.isFile == true) {
                manifest = blockManifests.load(folderId, fileId, relativePath, sizeBytes, contentSha256)
                if (manifest == null || !manifest.contentSha256.equals(contentSha256, true)) {
                    val built = BlockManifestBuilder.build(folderId, fileId, relativePath, source)
                    if (built.contentSha256.equals(contentSha256, true)) {
                        blockManifests.store(built)
                        manifest = built
                    }
                }
            }
        }
        return IndexedFileRecord(
            relativePath,
            fileId,
            sizeBytes,
            modifiedAtMillis,
            contentSha256,
            previousContentSha256,
            originDeviceId,
            deleted,
            VersionVector.fromJson(versionVectorJson),
            localSequence,
            manifest?.blockSizeBytes ?: 0,
            manifest?.blocks ?: emptyList(),
            purgeRecovery,
        )
    }

    private suspend fun receiveIndexes(
        remoteDeviceId: String,
        updates: List<FolderIndexUpdate>,
    ): List<FileSyncPlan> = buildList {
        for (update in updates) {
            require(syncDao.getFolder(update.folderId)?.groupId == groupId) { "Peer sent an index for another mesh" }
            val (acceptance, plans) = remoteIndexes.receive(remoteDeviceId, update)
            require(acceptance !is IndexAcceptance.RequiresFullIndex) { "A full index is required" }
            addAll(plans)
        }
    }.sortedWith(compareBy({ it.remote.folderId }, { it.remote.remoteSequence }))

    private suspend fun prepareDownloads(plans: List<FileSyncPlan>): List<PreparedDownload> {
        val deletedSpellings = plans.filter { it.remote.deleted }
            .mapTo(mutableSetOf()) { it.remote.folderId to it.relativePath.lowercase(java.util.Locale.ROOT) }
        return plans.map { plan ->
            if (plan.action != FileSyncAction.DownloadRemote || plan.remote.deleted) {
                PreparedDownload(plan, null, 0, 0L)
            } else {
                val binding = syncDao.getBinding(plan.remote.folderId, identity.deviceId)
                val applier = binding?.fileApplierOrNull(plan)
                val storageProblem = applier?.storageProblem(plan.relativePath)
                if (applier == null) {
                    PreparedDownload(plan, null, 0, 0L)
                } else if (storageProblem != null) {
                    // A capitalization-only rename deletes the old spelling in the same changes: wait one
                    // session for it to go instead of reporting a conflict.
                    val renaming = storageProblem == CASE_CLASH_REASON &&
                        (plan.remote.folderId to plan.relativePath.lowercase(java.util.Locale.ROOT)) in deletedSpellings
                    if (!renaming) remoteIndexes.recordConflict(plan.remote.folderId, plan.local, plan.remote)
                    PreparedDownload(plan.copy(action = FileSyncAction.Conflict, reason = storageProblem), null, 0, 0L)
                } else {
                    val storageWarning = storageCapacity.warningForIncomingFile(
                        binding,
                        plan.remote.sizeBytes,
                        lowStorageApprovals,
                    )
                    if (storageWarning != null) {
                        PreparedDownload(plan, null, 0, 0L, storageWarning)
                    } else if (plan.remoteManifest != null) {
                        val receiver = blockReceiver(applier)
                        val missingBlocks = receiver.missingBlocks(plan.remoteManifest)
                        PreparedDownload(
                            plan,
                            receiver,
                            missingBlocks.size,
                            plan.remoteManifest.blocks
                                .filter { it.index in missingBlocks }
                                .sumOf { it.sizeBytes.toLong() },
                        )
                    } else {
                        PreparedDownload(plan, null, 1, plan.remote.sizeBytes)
                    }
                }
            }
        }
    }

    private suspend fun downloadPhase(
        connection: AuthenticatedPeerConnection,
        remoteDeviceId: String,
        downloads: List<PreparedDownload>,
        attachmentDownloads: List<MeshChatMessage>,
    ): DownloadPhaseResult {
        val onIncomingBytes: (Long) -> Unit = { bytes ->
            recordPayload(bytes)
            onIncomingBytesTransferred(bytes)
        }
        val acknowledgementBlocked = mutableSetOf<String>()
        val storageBlockedFolders = mutableSetOf<String>()
        val storageWarnings = mutableListOf<StorageSyncWarning>()
        var appliedChangeCount = 0
        for (prepared in downloads) {
            val plan = prepared.plan
            val folderId = plan.remote.folderId
            when (plan.action) {
                FileSyncAction.Conflict, FileSyncAction.SendLocal -> acknowledgementBlocked += folderId
                FileSyncAction.Nothing -> if (folderId !in acknowledgementBlocked) {
                    remoteIndexes.acknowledgeRemoteApplied(remoteDeviceId, plan.remote)
                }
                FileSyncAction.DownloadRemote -> {
                    val binding = syncDao.getBinding(folderId, identity.deviceId)
                    val applier = binding?.fileApplierOrNull(plan)
                    if (applier == null) {
                        acknowledgementBlocked += folderId
                        continue
                    }
                    val storageWarning = prepared.storageWarning ?: if (!plan.remote.deleted) {
                        storageCapacity.warningForIncomingFile(
                            binding,
                            plan.remote.sizeBytes,
                            lowStorageApprovals,
                        )
                    } else {
                        null
                    }
                    if (storageWarning != null) {
                        acknowledgementBlocked += folderId
                        storageBlockedFolders += folderId
                        storageWarnings += storageWarning
                        continue
                    }
                    if (!plan.remote.deleted && prepared.requestCount > 0) {
                        fileTransfer.start(folderId, plan.relativePath, TransferDirection.Receiving,
                            plan.remote.sizeBytes, plan.remote.sizeBytes - prepared.expectedBytes)
                    }
                    val localBefore = syncDao.fileVersion(folderId, plan.relativePath)
                    if (plan.remote.deleted) {
                        if (plan.remote.purgeRecovery) {
                            applier.delete(plan.relativePath)
                            fileHistory.purgeRecoveries(folderId, plan.relativePath)
                        } else if (localBefore != null && !localBefore.deleted) {
                            fileHistory.deleteWithRecovery(
                                binding = binding,
                                versions = listOf(localBefore),
                                sourceDeviceId = plan.remote.originDeviceId.ifBlank { remoteDeviceId },
                                skipMissing = true,
                            )
                        } else {
                            applier.delete(plan.relativePath)
                        }
                    } else if (plan.remoteManifest != null && prepared.blockReceiver != null) {
                        if (prepared.requestCount > 0) {
                            check(ResumableBlockPeerClient(
                                prepared.blockReceiver,
                                onIncomingBytes,
                            ).fetchMissing(connection, plan.remoteManifest))
                        }
                        binding.directDirectoryOrNull()?.let {
                            File(it, plan.relativePath).setLastModified(plan.remote.modifiedAtMillis)
                        }
                    } else {
                        WholeFilePeerClient(transferCache(), onIncomingBytes).fetch(
                            connection,
                            FileTransferMessage.WholeFileRequest(
                                plan.remote.folderId,
                                plan.remote.fileId,
                                plan.remote.relativePath,
                                plan.remote.contentSha256,
                            ),
                            applier,
                        )
                    }
                    fileTransfer.clear()
                    remoteIndexes.markRemoteApplied(remoteDeviceId, plan.remote, folderId !in acknowledgementBlocked)
                    appliedChangeCount++
                    if (!plan.remote.deleted) {
                        if (prepared.requestCount > 0) {
                            database.activityDao().recordTransfer(FolderTransferEntity(RecentFileTransfer(folderId,
                                plan.relativePath, remoteDeviceId, TransferDirection.Receiving, plan.remote.sizeBytes,
                                plan.remote.contentSha256)))
                        }
                        fileHistory.recordRemoteApplied(
                            remote = plan.remote,
                            wasNew = localBefore == null || localBefore.deleted,
                        )
                    }
                }
            }
        }
        attachmentDownloads.forEach { message ->
            message.attachment?.let { fileTransfer.start(message.messageId, it.fileName, TransferDirection.Receiving, it.sizeBytes, folderId = null) }
            runCatching { chatAttachments.receive(connection, message, onIncomingBytes) }
                .onFailure { if (it is CancellationException) throw it }
            fileTransfer.clear()
        }
        return DownloadPhaseResult(storageBlockedFolders, storageWarnings, appliedChangeCount)
    }

    private suspend fun serveRequests(connection: AuthenticatedPeerConnection, requestCount: Int, remoteDeviceId: String) {
        var previous: FileVersionEntity? = null
        suspend fun acknowledgePrevious() {
            previous?.let { file ->
                database.activityDao().recordTransfer(FolderTransferEntity(RecentFileTransfer(file.folderId,
                    file.relativePath, remoteDeviceId, TransferDirection.Sending, file.sizeBytes, file.contentSha256)))
            }
            previous = null
        }
        repeat(requestCount) {
            val request = FileTransferWireCodec.decode(connection.receive())
            // A new request follows successful application of the previous file. Blocks of one file share a receipt.
            if (request !is FileTransferMessage.BlockRequest || previous?.let {
                    it.folderId == request.folderId && it.relativePath == request.relativePath &&
                        it.contentSha256 == request.contentSha256
                } != true) acknowledgePrevious()
            if (request is FileTransferMessage.AttachmentRequest) {
                chatAttachments.serve(connection, groupId, request, ::recordPayload, onStart = { name ->
                    fileTransfer.start(request.messageId, name, TransferDirection.Sending, folderId = null)
                })
                fileTransfer.clear()
                return@repeat
            }
            val folderId = when (request) {
                is FileTransferMessage.WholeFileRequest -> request.folderId
                is FileTransferMessage.BlockRequest -> request.folderId
                else -> null
            }
            val binding = folderId?.let { syncDao.getBinding(it, identity.deviceId) }
            val root = binding?.directDirectoryOrNull() ?: binding?.let { materializeSafRequest(it, request) }
            if (root == null) {
                connection.send(FileTransferWireCodec.encode(FileTransferMessage.Error("Folder is not available on this device")))
            } else {
                try {
                    PeerFileServer(syncDao, root, ::recordPayload, onFile = { version ->
                        fileTransfer.startSending(request, version.sizeBytes)
                        previous = version
                    }).serve(connection, request)
                    if (request is FileTransferMessage.WholeFileRequest) fileTransfer.clear()
                } finally {
                    if (binding?.directDirectoryOrNull() == null) root.deleteRecursively()
                }
            }
        }
        fileTransfer.clear()
        connection.receiveSession<MeshSessionMessage.PhaseDone>()
        acknowledgePrevious()
    }

    private fun blockReceiver(applier: SyncFileApplier): ResumableBlockReceiver = ResumableBlockReceiver(
        syncDao,
        transferCache(),
        applier,
    )

    private fun LocalFolderBindingEntity.fileApplierOrNull(plan: FileSyncPlan): SyncFileApplier? {
        val expected = com.syncdroid.shared.sync.ExpectedFileContent(
            plan.local?.takeIf { !it.deleted && it.relativePath == plan.relativePath }?.contentSha256,
        )
        val location = configuredLocationOrNull() ?: return null
        return if (location.startsWith("content://", true)) {
            runCatching { DocumentTreeFileApplier(appContext, Uri.parse(location), expected) }.getOrNull()
        } else {
            File(location).takeIf(File::isDirectory)?.let { AtomicFileApplier(it, expected) }
        }
    }

    private fun materializeSafRequest(binding: LocalFolderBindingEntity, request: FileTransferMessage): File? {
        val location = binding.configuredLocationOrNull()?.takeIf { it.startsWith("content://", true) } ?: return null
        val path = when (request) {
            is FileTransferMessage.WholeFileRequest -> request.relativePath
            is FileTransferMessage.BlockRequest -> request.relativePath
            else -> return null
        }
        val source = DocumentTreeFileApplier(appContext, Uri.parse(location)).open(path) ?: return null
        val root = File(transferCache(), "serve-${UUID.randomUUID()}")
        val target = File(root, path).canonicalFile
        require(target.toPath().startsWith(root.canonicalFile.toPath())) { "Requested path escapes the folder" }
        require(target.parentFile?.mkdirs() != false)
        source.use { input -> FileOutputStream(target).use(input::copyTo) }
        return root
    }

    private fun transferCache(): File = File(appContext.cacheDir, "mesh-transfers").apply { mkdirs() }

    /**
     * Removes partial downloads of versions that stopped arriving, and temporary files a crash
     * left behind. Without this they stay in the transfer cache until Android clears it.
     */
    private suspend fun cleanupStaleTransfers(nowMillis: Long = System.currentTimeMillis()) {
        val cutoff = nowMillis - STALE_TRANSFER_MILLIS
        val root = transferCache().canonicalFile
        syncDao.stalePartialTransfers(cutoff).forEach { partial ->
            syncDao.deletePartialTransfer(partial.folderId, partial.fileId, partial.contentSha256)
            File(partial.temporaryPath).canonicalFile.takeIf { it.toPath().startsWith(root.toPath()) }?.delete()
        }
        root.listFiles()?.filter { it.isFile && it.name.endsWith(".part") && it.lastModified() < cutoff }
            ?.forEach(File::delete)
    }

    private data class PreparedDownload(
        val plan: FileSyncPlan,
        val blockReceiver: ResumableBlockReceiver?,
        val requestCount: Int,
        val expectedBytes: Long,
        val storageWarning: StorageSyncWarning? = null,
    )

    private data class DownloadPhaseResult(
        val blockedFolderIds: Set<String>,
        val warnings: List<StorageSyncWarning>,
        val appliedChangeCount: Int,
    )

    private companion object {
        const val MAX_INDEX_FILES = 50_000
        const val MAX_REPLICATED_CHAT_ATTACHMENTS = 5_000
        const val RESUMABLE_THRESHOLD_BYTES = 1024 * 1024L
        const val STALE_TRANSFER_MILLIS = 7L * 24 * 60 * 60 * 1_000
    }
}

private fun FileSyncPlan.transferClaimKey(): String =
    activeTransferKey(remote.folderId, remote.fileId, remote.contentSha256)

private fun FileSyncPlan.planKey(): String =
    "${remote.folderId}\u0000${remote.relativePath}\u0000${remote.remoteSequence}"

data class MeshSyncResult(
    val newChatMessages: List<MeshChatMessage> = emptyList(),
    val storageWarning: StorageSyncWarning? = null,
    val storageBlockedFolderIds: Set<String> = emptySet(),
    val appliedChangeCount: Int = 0,
    val replicatedStateChanged: Boolean = false,
)

private fun mergeStorageWarnings(warnings: List<StorageSyncWarning>): StorageSyncWarning? {
    val full = warnings.filterIsInstance<StorageSyncWarning.Full>()
    if (full.isNotEmpty()) {
        return StorageSyncWarning.Full(
            destinations = full.flatMap(StorageSyncWarning.Full::destinations)
                .distinctBy(StorageCapacity::destinationKey),
            incomingSizeBytes = full.mapNotNull(StorageSyncWarning.Full::incomingSizeBytes).maxOrNull(),
        )
    }
    val low = warnings.filterIsInstance<StorageSyncWarning.Low>()
    return if (low.isEmpty()) null else StorageSyncWarning.Low(
        low.flatMap(StorageSyncWarning.Low::destinations).distinctBy(StorageCapacity::destinationKey),
    )
}

private suspend inline fun <reified T : MeshSessionMessage> AuthenticatedPeerConnection.receiveSession(): T {
    return when (val message = MeshSessionCodec.decode(receive())) {
        is MeshSessionMessage.Error -> if (message.reason == SESSION_BUSY_REASON) {
            throw PeerSessionBusyException()
        } else {
            error(message.reason)
        }
        is T -> message
        else -> error("Unexpected mesh session message")
    }
}

internal open class PeerSessionBusyException : IllegalStateException(SESSION_BUSY_REASON)

/**
 * This device stopped its own sync because the user changed a file in the app. The peer was told
 * this device is busy, and both sides retry as they do for any busy session.
 */
internal class SyncPausedForFileActionException(cause: Throwable) : PeerSessionBusyException() {
    init { initCause(cause) }
}

private fun LocalFolderBindingEntity.directDirectoryOrNull(): File? {
    val location = configuredLocationOrNull() ?: return null
    if (location.startsWith("content://", true)) return null
    return File(location).takeIf { it.isDirectory }
}

private fun LocalFolderBindingEntity.configuredLocationOrNull(): String? {
    if (state != LocalFolderBindingState.CONFIGURED.name) return null
    return localLocation?.takeIf(String::isNotBlank)
}

private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

internal const val SESSION_BUSY_REASON = MESH_SESSION_BUSY_REASON

internal suspend fun AuthenticatedPeerConnection.declineBusySession() {
    runCatching { send(MeshSessionCodec.encode(MeshSessionMessage.Error(SESSION_BUSY_REASON))) }
    drainUntilClosed(BUSY_DRAIN_TIMEOUT_MILLIS)
}

private const val BUSY_DRAIN_TIMEOUT_MILLIS = 2_000L
