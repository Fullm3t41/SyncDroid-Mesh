package com.syncdows.app.mesh

import com.syncdroid.shared.diagnostics.SyncLog
import com.syncdroid.shared.sync.ScanHashCache
import com.syncdroid.shared.sync.ScannedContent
import com.syncdroid.shared.sync.detectOutsideMoves
import com.syncdroid.shared.sync.isSyncIgnoredPath
import com.syncdroid.shared.sync.IndexExportRange
import com.syncdroid.shared.sync.FileSyncState
import com.syncdroid.shared.sync.decideFileSync as decideSharedFileSync
import com.syncdroid.shared.sync.normalizeRelativePath
import com.syncdroid.shared.sync.planIndexExport
import com.syncdroid.shared.sync.validateFolderIndexUpdate
import com.syncdows.app.platform.WindowsPathRules
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import kotlin.io.path.invariantSeparatorsPathString

data class ManagedFile(
    val relativePath: String,
    val lastSyncedAtMillis: Long?,
    val sourceDeviceName: String,
    val onThisDevice: Boolean,
    /** Removed from this device (in the app or outside it) and kept from downloading again; other devices keep it. */
    val removedFromThisDevice: Boolean = false,
)

data class FileSyncPlan(
    val action: FileSyncAction,
    val relativePath: String,
    val local: FileVersion?,
    val remote: RemoteFileVersion,
    val reason: String,
    val remoteManifest: BlockManifest?,
    val conflictResolution: PendingConflictResolution? = null,
)

internal fun FileSyncPlan.expectedContent() = com.syncdroid.shared.sync.ExpectedFileContent(
    local?.takeIf { !it.deleted && it.relativePath == relativePath }?.contentSha256,
)

fun decideFileSync(local: FileVersion?, remote: RemoteFileVersion): Pair<FileSyncAction, String> {
    require(!remote.purgeRecovery || remote.deleted) { "Recovery purge requires a deletion" }
    if (isSyncIgnoredPath(remote.relativePath)) return FileSyncAction.Nothing to "Temporary and system files are not synced"
    if (remote.purgeRecovery && local?.deleted != false && local?.purgeRecovery != true &&
        (local == null || local.version.relationTo(remote.version) != com.syncdroid.shared.protocol.CausalRelation.After)) {
        return FileSyncAction.DownloadRemote to "Removing recovery copies for a permanent deletion"
    }
    val decision = decideSharedFileSync(
        local = local?.let { FileSyncState(it.deleted, it.contentSha256, it.previousContentSha256, it.version) },
        remote = FileSyncState(remote.deleted, remote.contentSha256, remote.previousContentSha256, remote.version),
    )
    return decision.action to decision.reason
}

class FileSyncEngine(
    private val store: MeshStore,
    private val identity: WindowsDeviceIdentity,
    private val profile: MeshProfile,
) {
    private val history = FileHistoryRepository(store, identity.deviceId)

    /**
     * Scans every configured folder that can be read. A folder on an unplugged drive, or one with an
     * unreadable subfolder, keeps its last index instead of failing the sync of every other folder.
     * Nothing in it is marked deleted.
     */
    fun scanConfiguredFolders(recordHistory: Boolean = true) {
        store.configuredFolders(profile.groupId, identity.deviceId).forEach { folder ->
            try {
                scanFolder(folder, recordHistory)
            } catch (_: java.io.IOException) {
            } catch (_: java.io.UncheckedIOException) {
            } catch (_: IllegalArgumentException) {
            } catch (_: IllegalStateException) {
            }
        }
    }

    /** Scans one folder, failing if it cannot be read. */
    fun scanConfiguredFolder(folderId: String, recordHistory: Boolean = true) {
        scanFolder(requireNotNull(store.configuredFolders(profile.groupId, identity.deviceId).find { it.folderId == folderId }), recordHistory)
    }

    fun managedFiles(folderId: String): List<ManagedFile> {
        val folder = requireNotNull(store.configuredFolders(profile.groupId, identity.deviceId).find { it.folderId == folderId })
        scanFolder(folder, true)
        val root = requireNotNull(configuredRoot(folderId))
        val names = store.devices(profile.groupId).associate { it.deviceId to it.displayName }
        return store.fileVersions(folderId).filterNot { it.deleted }.sortedBy { it.relativePath }.map {
            val onThisDevice = Files.isRegularFile(root.resolve(it.relativePath))
            ManagedFile(it.relativePath, store.lastSyncedAt(it), names[it.originDeviceId] ?: it.originDeviceId.ifBlank { "Unknown device" },
                onThisDevice, !onThisDevice && store.localActiveSyncException(folderId, it.relativePath, identity.deviceId))
        }
    }

    fun allowFileSyncAgain(folderId: String, relativePath: String) {
        val root = requireNotNull(configuredRoot(folderId))
        val path = normalizedRelativePath(relativePath)
        if (!Files.exists(root.resolve(path))) store.resetExcludedFile(folderId, path, identity.deviceId)
        store.recordSyncException(folderId, path, active = false, signer = identity)
    }

    fun deleteFromThisDevice(folderId: String, relativePath: String, expectedHash: String? = null) {
        val root = requireNotNull(configuredRoot(folderId))
        val file = requireNotNull(store.fileVersion(folderId, normalizedRelativePath(relativePath)))
        require(!file.deleted && Files.isRegularFile(root.resolve(file.relativePath))) { "This file is not on this device" }
        require(expectedHash == null || expectedHash == file.contentSha256) { "This file has changed since the transfer" }
        val wasExcluded = store.localActiveSyncException(folderId, file.relativePath, identity.deviceId)
        store.recordSyncException(folderId, file.relativePath, active = true, signer = identity)
        try { history.deleteWithRecovery(root, file, identity.deviceId) }
        catch (error: Exception) {
            if (!wasExcluded && Files.exists(root.resolve(file.relativePath))) {
                store.recordSyncException(folderId, file.relativePath, active = false, signer = identity)
            }
            throw error
        }
        val state = requireNotNull(store.folderIndexState(folderId, identity.deviceId))
        store.saveLocalIndex(emptyList(), state.copy(indexEpoch = randomEpoch()))
    }

    /** Explicit deletion bypasses overwrite-only scanning and retains a versioned tombstone. */
    fun deleteFromAllDevices(folderId: String, paths: List<String>, permanent: Boolean = false) {
        val root = requireNotNull(configuredRoot(folderId)) { "Folder is not configured" }
        require(Files.isDirectory(root)) { "Folder is unavailable" }
        require(paths.isNotEmpty()) { "Select a file" }
        val selected = paths.distinct().map { path ->
            requireNotNull(store.fileVersion(folderId, normalizedRelativePath(path))) { "Sync this file before deleting it" }
        }.filterNot { it.deleted }
        selected.forEach { version ->
            val state = requireNotNull(store.folderIndexState(folderId, identity.deviceId))
            val now = System.currentTimeMillis()
            if (permanent) history.deletePermanently(root, version)
            else if (Files.exists(root.resolve(version.relativePath))) history.deleteWithRecovery(root, version, identity.deviceId, now)
            val sequence = state.maxSequence + 1
            store.saveLocalIndex(listOf(version.copy(sizeBytes = 0, modifiedAtMillis = now,
                contentSha256 = "", previousContentSha256 = version.contentSha256, deleted = true,
                version = version.version.increment(identity.deviceId), originDeviceId = identity.deviceId,
                localSequence = sequence, purgeRecovery = permanent)), state.copy(maxSequence = sequence, metadataReceivedSequence = sequence,
                contentAppliedSequence = sequence, updatedAtMillis = now))
            // A file removed from this device only is now gone everywhere, so this path may sync again if recreated.
            if (store.localActiveSyncException(folderId, version.relativePath, identity.deviceId)) {
                store.recordSyncException(folderId, version.relativePath, active = false, signer = identity)
            }
        }
    }

    fun buildCatalog(remoteDeviceId: String): List<FolderClock> =
        store.folders(profile.groupId, identity.deviceId).mapNotNull { folder ->
            val local = store.folderIndexState(folder.folderId, identity.deviceId) ?: return@mapNotNull null
            val knownPeer = store.folderIndexState(folder.folderId, remoteDeviceId)
            FolderClock(
                folder.folderId,
                local.indexEpoch,
                local.maxSequence,
                knownPeer?.indexEpoch ?: 0,
                knownPeer?.metadataReceivedSequence ?: 0,
                knownPeer?.contentAppliedSequence ?: 0,
            )
        }

    fun buildUpdatesForPeer(remoteCatalog: List<FolderClock>): List<FolderIndexUpdate> {
        val peerByFolder = remoteCatalog.associateBy(FolderClock::folderId)
        return store.folders(profile.groupId, identity.deviceId).mapNotNull { folder ->
            val local = store.folderIndexState(folder.folderId, identity.deviceId) ?: return@mapNotNull null
            val root = configuredRoot(folder.folderId) ?: return@mapNotNull null
            val peer = peerByFolder[folder.folderId]
            val range = planIndexExport(
                local.indexEpoch,
                local.maxSequence,
                peer?.knownPeerIndexEpoch,
                peer?.knownPeerReceivedSequence,
            ) ?: return@mapNotNull null
            val versions = (if (range.fullIndex) store.fileVersions(folder.folderId) else {
                store.fileVersionsAfter(folder.folderId, range.previousSequence)
            }).sortedBy(FileVersion::localSequence)
            indexUpdate(folder.folderId, local.indexEpoch, range, versions, root)
        }
    }

    fun buildFullUpdate(folderId: String): FolderIndexUpdate? {
        val folder = store.folders(profile.groupId, identity.deviceId).firstOrNull { it.folderId == folderId } ?: return null
        val root = configuredRoot(folderId) ?: return null
        val local = store.folderIndexState(folderId, identity.deviceId) ?: return null
        val versions = store.fileVersions(folderId).sortedBy(FileVersion::localSequence)
        require(versions.size <= MAX_INDEX_FILES) { "Folder index is too large for one cloud manifest" }
        return indexUpdate(folder.folderId, local.indexEpoch, IndexExportRange(true, 0, local.maxSequence), versions, root)
    }

    private fun indexUpdate(
        folderId: String,
        indexEpoch: Long,
        range: IndexExportRange,
        versions: List<FileVersion>,
        root: Path,
    ): FolderIndexUpdate {
        val records = versions
            .filter { it.deleted || !store.localActiveSyncException(folderId = it.folderId, relativePath = it.relativePath, deviceId = identity.deviceId) }
            .map { it.toIndexedRecord(root) }
        // Peers reject an index whose last record does not end its range, and a file removed from
        // this device only can hold the newest sequence. Stop the range at the last record sent;
        // the next exchange carries the empty remainder.
        val lastSequence = records.lastOrNull()?.sequence ?: range.lastSequence
        return FolderIndexUpdate(folderId, indexEpoch, range.previousSequence, lastSequence, range.fullIndex, records)
    }

    fun receiveIndexes(remoteDeviceId: String, updates: List<FolderIndexUpdate>, pendingFolderIds: Set<String>? = null): List<FileSyncPlan> {
        val plans = mutableListOf<FileSyncPlan>()
        updates.forEach { update ->
            validateFolderIndexUpdate(update)
            require(store.folders(profile.groupId, identity.deviceId).any { it.folderId == update.folderId }) {
                "Peer sent an index for another mesh"
            }
            val unsafe = unsafeIncomingPaths(update.folderId, update.files.map { it.relativePath to it.deleted })
            require(store.acceptRemoteIndex(remoteDeviceId, update)) { "A full index is required" }
            val localByPath = store.fileVersions(update.folderId).associateBy(FileVersion::relativePath)
            update.files.map { it.toRemote(update.folderId, remoteDeviceId) }.forEach { remote ->
                val local = localByPath[remote.relativePath]
                plans += planFor(local, remote, unsafe[remote.relativePath])
            }
        }
        val receivedKeys = plans.mapTo(mutableSetOf()) { it.key() }
        store.folders(profile.groupId, identity.deviceId).filter { pendingFolderIds == null || it.folderId in pendingFolderIds }.forEach { folder ->
            val pending = store.pendingRemoteVersions(folder.folderId, remoteDeviceId)
                .filterNot { "${it.folderId}\u0000${it.relativePath}\u0000${it.remoteSequence}" in receivedKeys }
            val unsafe = unsafeIncomingPaths(folder.folderId, pending.map { it.relativePath to it.deleted })
            pending.forEach { remote ->
                val local = store.fileVersion(folder.folderId, remote.relativePath)
                plans += planFor(local, remote, unsafe[remote.relativePath])
            }
        }
        return plans.sortedWith(compareBy({ it.remote.folderId }, { it.remote.remoteSequence }))
    }

    /**
     * Incoming live paths this PC cannot store under their own spelling: names Windows forbids,
     * names differing only by capitalization from another incoming file, or from an existing file
     * or parent folder. Each becomes a conflict for the user to rename, so one such file no longer
     * stops every other file from syncing. Deletions only ever affect the exact spelling indexed here.
     * When the same changes also delete the clashing local spelling, it is a rename: the new spelling
     * waits one session for the old file to be removed instead of becoming a conflict.
     */
    private fun unsafeIncomingPaths(folderId: String, incoming: List<Pair<String, Boolean>>): Map<String, String> {
        val livePaths = incoming.filterNot { it.second }.map { it.first }
        val deletedPaths = incoming.filter { it.second }.mapTo(mutableSetOf()) { it.first }
        val unsafe = linkedMapOf<String, String>()
        livePaths.forEach { path ->
            if (runCatching { WindowsPathRules.validateRelativePath(path) }.isFailure) unsafe[path] = INVALID_NAME_REASON
        }
        livePaths.filterNot(unsafe::containsKey).groupBy { it.lowercase(java.util.Locale.ROOT) }.values.forEach { spellings ->
            spellings.distinct().sorted().drop(1).forEach { unsafe[it] = CASE_ALIAS_REASON }
        }
        val root = configuredRoot(folderId) ?: return unsafe
        val localSpellings = store.fileVersions(folderId).filterNot { it.deleted }.map { it.relativePath }
            .groupBy { it.lowercase(java.util.Locale.ROOT) }
        livePaths.filterNot(unsafe::containsKey).forEach { path ->
            val clashing = localSpellings[path.lowercase(java.util.Locale.ROOT)].orEmpty().filter { it != path }
            when {
                clashing.isNotEmpty() && clashing.all(deletedPaths::contains) -> unsafe[path] = CASE_RENAME_PENDING_REASON
                clashing.isNotEmpty() || parentSpelledDifferently(root, path) -> unsafe[path] = CASE_ALIAS_REASON
            }
        }
        return unsafe
    }

    private fun planFor(local: FileVersion?, remote: RemoteFileVersion, unsafeReason: String?): FileSyncPlan {
        val resolution = store.pendingConflictResolution(local, remote)
        val (action, reason) = when {
            resolution != null -> FileSyncAction.DownloadRemote to "Applying the selected conflict resolution"
            unsafeReason != null -> FileSyncAction.Conflict to unsafeReason
            !remote.deleted && store.localActiveSyncException(
                remote.folderId,
                remote.relativePath,
                identity.deviceId,
            ) ->
                FileSyncAction.Nothing to "This device has an active overwrite-only exception"
            else -> decideFileSync(local, remote)
        }
        if (action == FileSyncAction.Conflict && reason != CASE_RENAME_PENDING_REASON) store.recordConflict(local, remote)
        return FileSyncPlan(
            action,
            resolution?.targetRelativePath ?: remote.relativePath,
            local,
            remote,
            reason,
            store.remoteBlockManifest(remote),
            resolution,
        )
    }

    fun configuredRoot(folderId: String): Path? = store.configuredFolders(profile.groupId, identity.deviceId)
        .firstOrNull { it.folderId == folderId }
        ?.localPath
        ?.let(Path::of)
        ?.takeIf(Files::isDirectory)

    fun markRemoteApplied(remoteDeviceId: String, remote: RemoteFileVersion, acknowledge: Boolean) {
        store.markRemoteApplied(remote, remoteDeviceId, identity.deviceId, acknowledge)
    }

    private fun scanFolder(folder: MeshFolder, recordHistory: Boolean) {
        val root = Path.of(requireNotNull(folder.localPath)).toAbsolutePath().normalize()
        require(Files.isDirectory(root)) { "Configured folder is unavailable: ${folder.displayName}" }
        val scanned = scanWithCache(folder, root)
        val previous = store.fileVersions(folder.folderId).associateBy(FileVersion::relativePath)
        val priorState = store.folderIndexState(folder.folderId, identity.deviceId)
        val state = priorState ?: FolderIndexState(
            folder.folderId,
            identity.deviceId,
            randomEpoch(),
            0,
            0,
            0,
            System.currentTimeMillis(),
        )
        var nextSequence = state.maxSequence
        var changed = false
        val updated = linkedMapOf<String, FileVersion>()
        val historyChanges = mutableListOf<Pair<FileHistoryAction, FileVersion>>()
        scanned.forEach { file ->
            val old = previous[file.relativePath]
            val unchanged = old != null && !old.deleted && old.sizeBytes == file.sizeBytes &&
                old.contentSha256.equals(file.sha256, true)
            updated[file.relativePath] = if (unchanged) old else {
                changed = true
                nextSequence++
                FileVersion(
                    folder.folderId,
                    file.relativePath,
                    old?.fileId ?: UUID.randomUUID().toString(),
                    file.sizeBytes,
                    file.modifiedAtMillis,
                    file.sha256,
                    old?.contentSha256?.takeIf(String::isNotBlank),
                    false,
                    (old?.version ?: VersionVector()).increment(identity.deviceId),
                    identity.deviceId,
                    nextSequence,
                ).also { current ->
                    historyChanges += (if (old == null || old.deleted) FileHistoryAction.ADDED else FileHistoryAction.UPDATED) to current
                }
            }
        }
        val scannedPaths = scanned.mapTo(mutableSetOf(), ScannedFile::relativePath)
        // Peers drop records this device excludes only when they fetch a full index, so any change to what is
        // excluded here gets a new index epoch below, as "Delete from this device" does.
        var exclusionsChanged = false
        scannedPaths.forEach { path ->
            // A file is back at a path removed from this device (restored from the bin, or saved again): sync it again.
            if (store.localActiveSyncException(folder.folderId, path, identity.deviceId)) {
                store.recordSyncException(folder.folderId, path, active = false, signer = identity)
                // Updates skipped while it was excluded must be fetched again.
                store.forgetPeerIndexes(folder.folderId, identity.deviceId)
                exclusionsChanged = true
            }
        }
        val excludedHere = previous.keys.filterTo(mutableSetOf()) { path ->
            path !in scannedPaths && store.localActiveSyncException(folder.folderId, path, identity.deviceId)
        }
        val movedAway = if (!folder.keepOtherCopiesOnLocalDelete) emptySet() else detectOutsideMoves(
            missing = previous.values.filter {
                it.relativePath !in scannedPaths && !it.deleted && !isSyncIgnoredPath(it.relativePath) && it.relativePath !in excludedHere
            }.map { ScannedContent(it.relativePath, it.contentSha256, it.sizeBytes) },
            appeared = scanned.filter { previous[it.relativePath]?.deleted ?: true }
                .map { ScannedContent(it.relativePath, it.sha256, it.sizeBytes) },
        ).keys
        previous.forEach { (path, old) ->
            if (path in scannedPaths) return@forEach
            if (isSyncIgnoredPath(path)) {
                updated[path] = old
                return@forEach
            }
            if (!old.deleted && path !in excludedHere && folder.keepOtherCopiesOnLocalDelete && path !in movedAway) {
                // Deleted outside the app: same as "Delete from this device". Other devices keep their copies and this
                // path stops downloading here until the user allows syncing again or deletes it from all devices.
                // A rename or move (same content at a new path) is still shared, so other devices do not keep both names.
                store.recordSyncException(folder.folderId, path, active = true, signer = identity)
                exclusionsChanged = true
                if (recordHistory) history.recordDetectedDeletion(old)
                updated[path] = old
                return@forEach
            }
            if (old.deleted && path in excludedHere) {
                // Deleted on every device since it was removed here, so a file later made at this path may sync again.
                store.recordSyncException(folder.folderId, path, active = false, signer = identity)
                exclusionsChanged = true
                updated[path] = old
                return@forEach
            }
            updated[path] = if (old.deleted || path in excludedHere) old else {
                changed = true
                nextSequence++
                old.copy(
                    sizeBytes = 0,
                    modifiedAtMillis = System.currentTimeMillis(),
                    contentSha256 = "",
                    previousContentSha256 = old.contentSha256.takeIf(String::isNotBlank),
                    deleted = true,
                    version = old.version.increment(identity.deviceId),
                    originDeviceId = identity.deviceId,
                    localSequence = nextSequence,
                ).also { historyChanges += FileHistoryAction.DELETED to old }
            }
        }
        if (changed || priorState == null) {
            val now = System.currentTimeMillis()
            store.saveLocalIndex(
                updated.values.toList(),
                state.copy(
                    maxSequence = nextSequence,
                    metadataReceivedSequence = nextSequence,
                    contentAppliedSequence = nextSequence,
                    updatedAtMillis = now,
                ),
            )
            if (recordHistory) historyChanges.forEach { (action, version) ->
                if (action == FileHistoryAction.DELETED) history.recordDetectedDeletion(version, now)
                else history.recordChange(action, version, identity.deviceId, now)
            }
        }
        if (exclusionsChanged) {
            val current = requireNotNull(store.folderIndexState(folder.folderId, identity.deviceId))
            store.saveLocalIndex(emptyList(), current.copy(indexEpoch = randomEpoch()))
        }
    }

    /**
     * Scans [root] with this folder's hash cache so unchanged files are not read again, and keeps
     * whatever was read even when the scan fails part-way.
     */
    private fun scanWithCache(folder: MeshFolder, root: Path): List<ScannedFile> {
        val indexed = store.fileVersions(folder.folderId).filterNot(FileVersion::deleted)
            .associate { it.relativePath to it.contentSha256 }
        val cache = ScanHashCache.open(
            store.storageDirectory.resolve("scan-cache"), folder.folderId, root.toString(), indexed,
        )
        val startedAtNanos = System.nanoTime()
        var scanned: List<ScannedFile>? = null
        try {
            return scanFiles(root, folder.includePatterns, folder.excludePatterns, cache).also { scanned = it }
        } finally {
            cache.save(scanned?.mapTo(mutableSetOf(), ScannedFile::relativePath))
            val seconds = (System.nanoTime() - startedAtNanos) / 1_000_000_000.0
            if (scanned == null || cache.hashedCount > 0 || seconds >= SLOW_SCAN_SECONDS) {
                val outcome = scanned?.let { "${it.size} files" } ?: "did not finish"
                SyncLog.info(
                    "Scanned \"${folder.displayName}\": $outcome, ${cache.hashedCount} read, " +
                        "${cache.reusedCount} unchanged, " + "%.1f s".format(java.util.Locale.ROOT, seconds),
                )
            }
        }
    }

    private fun FileVersion.toIndexedRecord(root: Path): IndexedFileRecord {
        val manifest = if (!deleted && sizeBytes >= BlockManifestBuilder.RESUMABLE_THRESHOLD_BYTES) {
            store.localBlockManifest(this) ?: BlockManifestBuilder.build(this, root.resolve(relativePath)).also {
                store.storeLocalBlockManifest(it)
            }
        } else null
        return IndexedFileRecord(
            relativePath,
            fileId,
            sizeBytes,
            modifiedAtMillis,
            contentSha256,
            previousContentSha256,
            originDeviceId,
            deleted,
            version,
            localSequence,
            blockSizeBytes = manifest?.blockSizeBytes ?: 0,
            blocks = manifest?.blocks ?: emptyList(),
            purgeRecovery = purgeRecovery,
        )
    }

    private companion object {
        const val MAX_INDEX_FILES = 50_000
    }
}

private const val CASE_ALIAS_REASON =
    "File names differ only by capitalization. Rename one so every device uses the same spelling."
private const val CASE_RENAME_PENDING_REASON = "Waiting for the previous capitalization to be removed"
private const val INVALID_NAME_REASON =
    "Windows does not allow this file name. Rename it on the device that created it."

/** Whether an existing parent folder of [relativePath] is spelled differently on a case-insensitive disk. */
internal fun parentSpelledDifferently(root: Path, relativePath: String): Boolean {
    var current = root
    for (component in relativePath.split('/').dropLast(1)) {
        val next = current.resolve(component)
        if (!Files.isDirectory(next)) return false
        val wanted = java.text.Normalizer.normalize(component, java.text.Normalizer.Form.NFC)
        val exact = Files.list(current).use { entries ->
            entries.anyMatch { java.text.Normalizer.normalize(it.fileName.toString(), java.text.Normalizer.Form.NFC) == wanted }
        }
        if (!exact) return true
        current = next
    }
    return false
}

private data class ScannedFile(val relativePath: String, val sizeBytes: Long, val modifiedAtMillis: Long, val sha256: String)

private const val SLOW_SCAN_SECONDS = 5.0

private fun scanFiles(root: Path, includes: List<String>, excludes: List<String>, cache: ScanHashCache?): List<ScannedFile> {
    val rootReal = root.toRealPath()
    return Files.walk(rootReal).use { paths ->
        paths.filter { path ->
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)
        }.map { path ->
            val real = path.toRealPath(LinkOption.NOFOLLOW_LINKS)
            require(real.startsWith(rootReal)) { "Folder contains a file outside its root" }
            rootReal.relativize(real).invariantSeparatorsPathString to real
        }.filter { (relativePath) -> !isSyncIgnoredPath(relativePath) && shouldSync(relativePath, includes, excludes) }
            .map { (relativePath, path) -> stableFile(relativePath, path, cache) }
            .sorted(compareBy(ScannedFile::relativePath))
            .toList()
    }
}

private fun stableFile(relativePath: String, path: Path, cache: ScanHashCache?): ScannedFile {
    repeat(2) {
        val startedAtMillis = System.currentTimeMillis()
        val size = Files.size(path)
        val modified = Files.getLastModifiedTime(path).toMillis()
        cache?.reusableHash(relativePath, size, modified)?.let { known ->
            return ScannedFile(relativePath, size, modified, known)
        }
        val hash = Files.newInputStream(path).buffered().use(::sha256Hex)
        if (size == Files.size(path) && modified == Files.getLastModifiedTime(path).toMillis()) {
            cache?.record(relativePath, size, modified, hash, startedAtMillis)
            return ScannedFile(relativePath, size, modified, hash)
        }
    }
    error("File changed repeatedly while it was being scanned: $relativePath")
}

private fun shouldSync(relativePath: String, includes: List<String>, excludes: List<String>): Boolean {
    if (excludes.any { globMatches(it, relativePath) }) return false
    return includes.isEmpty() || includes.any { globMatches(it, relativePath) }
}

private fun globMatches(rawPattern: String, path: String): Boolean {
    val pattern = rawPattern.trim().replace('\\', '/')
    if (pattern.isEmpty()) return false
    val target = if ('/' in pattern) path else path.substringAfterLast('/')
    val regex = buildString {
        append('^')
        var index = 0
        while (index < pattern.length) {
            when (val char = pattern[index]) {
                '*' -> if (index + 1 < pattern.length && pattern[index + 1] == '*') {
                    append(".*"); index++
                } else append("[^/]*")
                '?' -> append("[^/]")
                '.', '(', ')', '[', ']', '$', '^', '{', '}', '+', '|', '\\' -> append("\\$char")
                else -> append(char)
            }
            index++
        }
        append('$')
    }
    return Regex(regex, RegexOption.IGNORE_CASE).matches(target)
}

fun normalizedRelativePath(path: String): String {
    return WindowsPathRules.validateRelativePath(normalizeRelativePath(path))
}

fun sha256Hex(input: java.io.InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        com.syncdroid.shared.sync.LocalWorkPulse.beat()
        if (count > 0) digest.update(buffer, 0, count)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun IndexedFileRecord.toRemote(folderId: String, deviceId: String) = RemoteFileVersion(
    folderId,
    deviceId,
    normalizedRelativePath(relativePath),
    fileId,
    sizeBytes,
    modifiedAtMillis,
    contentSha256.lowercase(),
    previousContentSha256?.lowercase(),
    originDeviceId,
    deleted,
    version,
    sequence,
    purgeRecovery,
)

private fun FileSyncPlan.key() = "${remote.folderId}\u0000${remote.relativePath}\u0000${remote.remoteSequence}"

private fun randomEpoch(): Long = (SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1)
