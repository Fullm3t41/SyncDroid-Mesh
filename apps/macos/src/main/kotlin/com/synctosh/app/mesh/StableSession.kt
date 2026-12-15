package com.synctosh.app.mesh

import com.syncdroid.shared.sync.RecentFileTransfer
import com.syncdroid.shared.sync.FileTransferMonitor
import com.syncdroid.shared.sync.LiveFileTransfer
import com.syncdroid.shared.sync.TransferDirection
import com.syncdroid.shared.protocol.FileTransferMessage
import com.syncdroid.shared.protocol.LOCAL_PEER_CAPABILITIES
import com.syncdroid.shared.protocol.MESH_SESSION_BUSY_REASON
import com.syncdroid.shared.protocol.PEER_CAPABILITY_KEEP_ALIVE
import com.syncdroid.shared.protocol.capabilities
import com.syncdroid.shared.protocol.stablePeerProofNonce
import com.syncdroid.shared.protocol.MeshSessionMessage
import com.syncdroid.shared.protocol.SessionFolderKey
import com.syncdroid.shared.cloud.FolderKeyMaterial
import com.syncdroid.shared.protocol.verifyEcdsaSha256
import com.syncdroid.shared.sync.ActiveTransferClaims
import com.syncdroid.shared.sync.activeTransferKey
import com.syncdroid.shared.sync.fitIndexUpdates
import com.syncdroid.shared.update.MeshUpdateCache
import com.syncdroid.shared.update.MeshUpdateExchange
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CancellationException

fun StablePeerProof.isValid(): Boolean = runCatching {
    val key = decodePublicKey(publicKeyBase64)
    deviceIdFor(key) == deviceId && verifyEcdsaSha256(key, payload(), signatureBase64)
}.getOrDefault(false)

class StablePeerAuthenticator(
    private val store: MeshStore,
    private val identity: MacDeviceIdentity,
    private val groupId: String,
    /** What to announce to the peer. Tests pass none to stand in for a version that predates them. */
    private val capabilities: Set<String> = LOCAL_PEER_CAPABILITIES,
) {
    suspend fun authenticate(connection: AuthenticatedPeerConnection): String {
        connection.send(StablePeerProofCodec.encode(createProof()))
        val remote = StablePeerProofCodec.decode(connection.receive())
        require(remote.groupId == groupId && remote.isValid()) { "Peer identity proof is invalid" }
        connection.peerSupportsKeepAlive = PEER_CAPABILITY_KEEP_ALIVE in remote.capabilities
        val tlsKey = Base64.getEncoder().encodeToString(connection.peerTlsIdentity.publicKeySpki)
        require(remote.tlsPublicKeyBase64 == tlsKey) { "Peer proof is not bound to this TLS connection" }
        val member = store.devices(groupId).firstOrNull { it.deviceId == remote.deviceId }
            ?: error("Peer is not a member of this mesh")
        require(member.trusted && member.identityPublicKeyBase64 == remote.publicKeyBase64) { "Peer is not trusted" }
        if (member.tlsPublicKeyBase64 == null) {
            store.recordTlsKey(groupId, remote.deviceId, connection.peerTlsIdentity.publicKeySpki)
        } else {
            require(member.tlsPublicKeyBase64 == remote.tlsPublicKeyBase64) { "Pinned peer TLS key changed" }
        }
        return remote.deviceId
    }

    private fun createProof(): StablePeerProof {
        val publicKey = Base64.getEncoder().encodeToString(identity.publicKey.encoded)
        val unsigned = StablePeerProof(
            groupId,
            identity.deviceId,
            publicKey,
            publicKey,
            stablePeerProofNonce(
                ByteArray(32).also(SecureRandom()::nextBytes).let { Base64.getEncoder().encodeToString(it) },
                capabilities,
            ),
            "",
        )
        return unsigned.copy(signatureBase64 = Base64.getEncoder().encodeToString(identity.sign(unsigned.payload())))
    }
}

object StablePeerProofCodec {
    fun encode(value: StablePeerProof): ByteArray =
        com.syncdroid.shared.protocol.StablePeerProofWireCodec.encode(value)

    fun decode(bytes: ByteArray): StablePeerProof =
        com.syncdroid.shared.protocol.StablePeerProofWireCodec.decode(bytes)
}

object MeshSessionCodec {
    fun encode(message: MeshSessionMessage): ByteArray =
        com.syncdroid.shared.protocol.MeshSessionWireCodec.encode(message)

    fun decode(bytes: ByteArray): MeshSessionMessage =
        com.syncdroid.shared.protocol.MeshSessionWireCodec.decode(bytes)
}

class MeshFileSyncSession(
    private val store: MeshStore,
    private val identity: MacDeviceIdentity,
    private val profile: MeshProfile,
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

    private val history = FileHistoryRepository(store, identity.deviceId)
    private val chatAttachments = ChatAttachmentStore(store)

    suspend fun run(connection: AuthenticatedPeerConnection, remoteDeviceId: String): MeshFileSyncResult {
        val result = runFiles(connection, remoteDeviceId)
        exchangeMeshUpdates(updateCache, identity.deviceId, remoteDeviceId, connection)
        return result
    }

    suspend fun runFiles(connection: AuthenticatedPeerConnection, remoteDeviceId: String): MeshFileSyncResult =
        connection.keepingAlive { fileTransfer.duringSession { exchangeFiles(connection, remoteDeviceId) } }

    private suspend fun exchangeFiles(connection: AuthenticatedPeerConnection, remoteDeviceId: String): MeshFileSyncResult {
        history.cleanupExpired()
        cleanupStaleTransfers(store, transferCache())
        val metadataCountBefore = store.exportBundle().replicatedItemCount()
        val chatPlan = com.syncdroid.shared.protocol.planChatSend(
            store.chatSentMark(profile.groupId, remoteDeviceId),
            store.newestChatLocalOrder(profile.groupId),
            System.currentTimeMillis(),
        )
        val bundle = store.exportBundle(chatPlan.afterLocalOrder, chatPlan.markOnceReceived.throughLocalOrder)
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.Metadata(MeshWireCodec.encode(bundle))))
        val remoteMetadata = connection.receiveSession<MeshSessionMessage.Metadata>()
        onPeerAnswered()
        store.importBundle(MeshWireCodec.decode(remoteMetadata.bundle))
        exchangeFolderKeys(connection)
        // The peer sends its folder keys only after it has taken in our mesh state, chat included.
        store.saveChatSentMark(profile.groupId, remoteDeviceId, chatPlan.markOnceReceived)
        val chatMessages = store.chatMessages(profile.groupId)
        chatAttachments.cleanupExpired(chatMessages)
        val missingAttachments = chatAttachments.missing(chatMessages)
        val metadataChanged = store.exportBundle().replicatedItemCount() > metadataCountBefore

        val engine = FileSyncEngine(store, identity, profile)
        engine.scanConfiguredFolders()
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.Catalog(engine.buildCatalog(remoteDeviceId))))
        val remoteCatalog = connection.receiveSession<MeshSessionMessage.Catalog>().folders
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.IndexBatch(fitIndexUpdates(engine.buildUpdatesForPeer(remoteCatalog)))))
        val remoteUpdates = connection.receiveSession<MeshSessionMessage.IndexBatch>().updates
        val candidatePlans = engine.receiveIndexes(remoteDeviceId, remoteUpdates)
        val transferClaims = ActiveTransferClaims.claim(
            candidatePlans.filter { it.action == FileSyncAction.DownloadRemote && !it.remote.deleted }
                .map(FileSyncPlan::transferClaimKey),
        )
        try {
        val plans = candidatePlans.filter { plan ->
            plan.action != FileSyncAction.DownloadRemote || plan.remote.deleted ||
                transferClaims.owns(plan.transferClaimKey())
        }
        val prepared = plans.map { plan ->
            val root = engine.configuredRoot(plan.remote.folderId)
            val manifest = plan.remoteManifest?.copy(relativePath = plan.relativePath).takeIf {
                plan.action == FileSyncAction.DownloadRemote && !plan.remote.deleted && root != null
            }
            val missingBlocks = manifest?.let {
                ResumableBlockReceiver(store, transferCache(), AtomicFileApplier(root!!, plan.expectedContent())).missingBlocks(it)
            }.orEmpty()
            val requestCount = when {
                plan.action != FileSyncAction.DownloadRemote || plan.remote.deleted || root == null -> 0
                manifest != null -> missingBlocks.size
                else -> 1
            }
            val expectedBytes = when {
                requestCount == 0 -> 0L
                manifest != null -> manifest.blocks
                    .filter { it.index in missingBlocks }
                    .sumOf { it.sizeBytes.toLong() }
                else -> plan.remote.sizeBytes
            }
            PreparedDownload(plan, manifest, requestCount, expectedBytes)
        }
        val localRequests = prepared.sumOf(PreparedDownload::requestCount) + missingAttachments.size
        onIncomingTransferPlanned(
            prepared.sumOf(PreparedDownload::expectedBytes) +
                missingAttachments.sumOf { it.attachment?.sizeBytes ?: 0L },
        )
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.TransferPlan(localRequests)))
        val remoteRequests = connection.receiveSession<MeshSessionMessage.TransferPlan>().requestCount

        val appliedChangeCount = if (identity.deviceId < remoteDeviceId) {
            val count = downloadPhase(connection, remoteDeviceId, prepared, missingAttachments, engine)
            connection.send(MeshSessionCodec.encode(MeshSessionMessage.PhaseDone))
            serveRequests(connection, remoteRequests, engine, remoteDeviceId)
            count
        } else {
            serveRequests(connection, remoteRequests, engine, remoteDeviceId)
            val count = downloadPhase(connection, remoteDeviceId, prepared, missingAttachments, engine)
            connection.send(MeshSessionCodec.encode(MeshSessionMessage.PhaseDone))
            count
        }
        store.markSeen(profile.groupId, remoteDeviceId)
        return MeshFileSyncResult(appliedChangeCount, metadataChanged)
        } finally {
            transferClaims.close()
        }
    }

    private suspend fun exchangeFolderKeys(connection: AuthenticatedPeerConnection) {
        val keys = DesktopFolderKeyStore(store, identity)
        val local = store.folders(profile.groupId, identity.deviceId).flatMap { folder ->
            keys.all(folder.folderId).map { SessionFolderKey(it.folderId, it.keyId, it.bytes) }
        }
        connection.send(MeshSessionCodec.encode(MeshSessionMessage.FolderKeys(local)))
        val remote = connection.receiveSession<MeshSessionMessage.FolderKeys>()
        val knownFolders = store.folders(profile.groupId, identity.deviceId).mapTo(mutableSetOf(), MeshFolder::folderId)
        remote.keys.filter { it.folderId in knownFolders }.forEach { value ->
            keys.import(FolderKeyMaterial(value.folderId, value.keyId, value.keyBytes))
        }
    }

    private suspend fun downloadPhase(
        connection: AuthenticatedPeerConnection,
        remoteDeviceId: String,
        downloads: List<PreparedDownload>,
        attachmentDownloads: List<MeshChatMessage>,
        engine: FileSyncEngine,
    ): Int {
        val onIncomingBytes: (Long) -> Unit = { bytes ->
            recordPayload(bytes)
            onIncomingBytesTransferred(bytes)
        }
        val acknowledgementBlocked = mutableSetOf<String>()
        var appliedChangeCount = 0
        downloads.forEach { prepared ->
            val plan = prepared.plan
            val folderId = plan.remote.folderId
            when (plan.action) {
                FileSyncAction.Conflict, FileSyncAction.SendLocal -> acknowledgementBlocked += folderId
                FileSyncAction.Nothing -> if (folderId !in acknowledgementBlocked) {
                    store.acknowledgeRemoteApplied(folderId, remoteDeviceId, plan.remote.remoteSequence)
                }
                FileSyncAction.DownloadRemote -> {
                    val root = engine.configuredRoot(folderId)
                    if (root == null) {
                        acknowledgementBlocked += folderId
                        return@forEach
                    }
                    val applier = AtomicFileApplier(root, plan.expectedContent())
                    if (!plan.remote.deleted && prepared.requestCount > 0) {
                        fileTransfer.start(folderId, plan.relativePath, TransferDirection.Receiving,
                            plan.remote.sizeBytes, plan.remote.sizeBytes - prepared.expectedBytes)
                    }
                    val localBefore = store.fileVersion(folderId, plan.remote.relativePath)
                    if (plan.remote.deleted) {
                        if (plan.remote.purgeRecovery) {
                            applier.delete(plan.relativePath)
                            history.purgeRecoveries(folderId, plan.relativePath)
                        } else if (localBefore != null && !localBefore.deleted &&
                            java.nio.file.Files.exists(root.resolve(plan.relativePath))
                        ) {
                            // A file already removed from this device only has nothing to keep a recovery copy of.
                            history.deleteWithRecovery(
                                root,
                                localBefore,
                                plan.remote.originDeviceId.ifBlank { remoteDeviceId },
                            )
                        } else {
                            applier.delete(plan.relativePath)
                        }
                    } else if (prepared.manifest != null) {
                        if (prepared.requestCount > 0) {
                            val completed = ResumableBlockPeerClient(
                                ResumableBlockReceiver(store, transferCache(), applier),
                                onIncomingBytes,
                            ).fetchMissing(connection, prepared.manifest, plan.remote.relativePath)
                            require(completed) { "Resumable transfer did not receive every block" }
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
                            plan.relativePath,
                        )
                    }
                    fileTransfer.clear()
                    if (plan.conflictResolution != null) {
                        store.finalizeConflictResolution(plan.conflictResolution, plan.remote, identity.deviceId)
                    } else {
                        engine.markRemoteApplied(remoteDeviceId, plan.remote, folderId !in acknowledgementBlocked)
                    }
                    appliedChangeCount++
                    if (!plan.remote.deleted) {
                        if (prepared.requestCount > 0) {
                            store.recordTransfer(RecentFileTransfer(folderId, plan.relativePath, remoteDeviceId,
                                TransferDirection.Receiving, plan.remote.sizeBytes, plan.remote.contentSha256))
                        }
                        history.recordSynced(plan.remote.copy(relativePath = plan.relativePath))
                        store.fileVersion(folderId, plan.relativePath)?.let { store.noteFileSynced(it) }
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
        return appliedChangeCount
    }

    private suspend fun serveRequests(
        connection: AuthenticatedPeerConnection,
        requestCount: Int,
        engine: FileSyncEngine,
        remoteDeviceId: String,
    ) {
        var previous: FileVersion? = null
        fun acknowledgePrevious() {
            previous?.let { file ->
                store.noteFileSynced(file)
                store.recordTransfer(RecentFileTransfer(file.folderId, file.relativePath, remoteDeviceId,
                    TransferDirection.Sending, file.sizeBytes, file.contentSha256))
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
                chatAttachments.serve(connection, request, ::recordPayload, onStart = { name ->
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
            val root = folderId?.let(engine::configuredRoot)
            if (root == null) {
                connection.send(FileTransferWireCodec.encode(FileTransferMessage.Error("Folder is not available on this Mac")))
            } else {
                val path = when (request) {
                    is FileTransferMessage.WholeFileRequest -> request.relativePath
                    is FileTransferMessage.BlockRequest -> request.relativePath
                    else -> null
                }
                val file = path?.let { store.fileVersion(requireNotNull(folderId), it) }
                fileTransfer.startSending(request, file?.sizeBytes)
                PeerFileServer(store, root, ::recordPayload).serve(connection, request)
                if (request is FileTransferMessage.WholeFileRequest) fileTransfer.clear()
                previous = file?.takeUnless { it.deleted }
            }
        }
        fileTransfer.clear()
        connection.receiveSession<MeshSessionMessage.PhaseDone>()
        acknowledgePrevious()
    }

    private fun transferCache(): java.nio.file.Path = java.nio.file.Path.of(
        System.getProperty("user.home"), "Library", "Application Support", "SyncTosh", "transfers",
    )

    private data class PreparedDownload(
        val plan: FileSyncPlan,
        val manifest: BlockManifest?,
        val requestCount: Int,
        val expectedBytes: Long,
    )
}

private fun FileSyncPlan.transferClaimKey(): String =
    activeTransferKey(remote.folderId, remote.fileId, remote.contentSha256)

data class MeshFileSyncResult(
    val appliedChangeCount: Int,
    val metadataChanged: Boolean,
)

private fun MeshStateBundle.replicatedItemCount(): Int =
    membershipEvents.size + folderAnnouncements.size + syncExceptionEvents.size + chatMessages.size

class MetadataOnlyMeshSession(
    private val store: MeshStore,
    private val identity: MacDeviceIdentity,
    private val profile: MeshProfile,
) {
    suspend fun run(connection: AuthenticatedPeerConnection, remoteDeviceId: String) =
        MeshFileSyncSession(store, identity, profile).run(connection, remoteDeviceId)
}

private suspend inline fun <reified T : MeshSessionMessage> AuthenticatedPeerConnection.receiveSession(): T {
    return when (val value = MeshSessionCodec.decode(receive())) {
        is MeshSessionMessage.Error -> if (value.reason == MESH_SESSION_BUSY_REASON) {
            throw PeerSessionBusyException()
        } else {
            error(value.reason)
        }
        is T -> value
        else -> error("Unexpected mesh session message")
    }
}

/** The peer already has a session with this device, so this connection was a duplicate rather than a failed sync. */
internal class PeerSessionBusyException : IllegalStateException(MESH_SESSION_BUSY_REASON)

/** Ends this sync from outside it, telling the peer this device is busy. Returns at once. */
internal fun AuthenticatedPeerConnection.stepAsideAsBusy() =
    stepAside(MeshSessionCodec.encode(MeshSessionMessage.Error(MESH_SESSION_BUSY_REASON)))

/** Declines a duplicate session so the peer sees a collision instead of a failed sync. */
internal suspend fun AuthenticatedPeerConnection.declineAsBusy() {
    runCatching { send(MeshSessionCodec.encode(MeshSessionMessage.Error(MESH_SESSION_BUSY_REASON))) }
    // Closing with the peer's opening message unread resets the connection, and Windows then
    // discards the reply before the peer can read it. Wait for the peer to hang up first.
    drainUntilClosed(BUSY_DRAIN_TIMEOUT_MILLIS)
}

private const val BUSY_DRAIN_TIMEOUT_MILLIS = 2_000L

suspend fun exchangeMeshUpdates(
    cache: MeshUpdateCache?, localDeviceId: String, remoteDeviceId: String,
    connection: AuthenticatedPeerConnection,
) {
    cache?.let {
        runCatching {
            MeshUpdateExchange(it).run(localDeviceId, remoteDeviceId,
                send = { message -> connection.send(MeshSessionCodec.encode(message)) },
                receive = { MeshSessionCodec.decode(connection.receive()) })
        }.onFailure { error -> if (error is CancellationException) throw error }
    }
}
