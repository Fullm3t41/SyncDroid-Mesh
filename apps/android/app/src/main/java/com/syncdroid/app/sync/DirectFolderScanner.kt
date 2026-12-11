package com.syncdroid.app.sync

import com.syncdroid.shared.sync.isSyncIgnoredPath
import com.syncdroid.app.storage.SyncFilterRules
import com.syncdroid.shared.sync.ContentBlockManifest
import com.syncdroid.shared.sync.ContentBlockManifestBuilder
import com.syncdroid.shared.sync.ScanHashCache
import java.io.File
import java.io.FileInputStream

class DirectFolderScanner {
    fun listRelativeFilePaths(rootDirectory: File): Set<String> {
        val root = rootDirectory.canonicalFile
        require(root.isDirectory) { "Sync root is not a readable directory" }
        return root.walkTopDown().onFail { _, error -> throw error }
            .filter(File::isFile)
            .map { file ->
                val safeFile = file.canonicalFile
                require(safeFile.toPath().startsWith(root.toPath())) { "Folder contains a file outside its root" }
                safeFile.relativeTo(root).invariantSeparatorsPath
            }
            .toSet()
    }

    fun scan(
        rootDirectory: File,
        rules: SyncFilterRules,
        excludedRelativePaths: Set<String> = emptySet(),
        cache: ScanHashCache? = null,
        blockLists: ScannedBlockLists? = null,
    ): List<FileManifestEntry> {
        val root = rootDirectory.canonicalFile
        require(root.isDirectory) { "Sync root is not a readable directory" }

        return root.walkTopDown().onFail { _, error -> throw error }
            .filter { it.isFile }
            .map { file ->
                val safeFile = file.canonicalFile
                require(safeFile.toPath().startsWith(root.toPath())) { "Folder contains a file outside its root" }
                val relativePath = safeFile.relativeTo(root).invariantSeparatorsPath
                relativePath to safeFile
            }
            .filter { (relativePath) ->
                relativePath !in excludedRelativePaths && !isSyncIgnoredPath(relativePath) && rules.shouldSync(relativePath)
            }
            .map { (relativePath, file) -> stableEntry(relativePath, file, cache, blockLists) }
            .sortedBy(FileManifestEntry::relativePath)
            .toList()
    }

    private fun stableEntry(
        relativePath: String,
        file: File,
        cache: ScanHashCache?,
        blockLists: ScannedBlockLists?,
    ): FileManifestEntry {
        repeat(MAX_HASH_ATTEMPTS) {
            val startedAtMillis = System.currentTimeMillis()
            val sizeBefore = file.length()
            val modifiedBefore = file.lastModified()
            cache?.reusableHash(relativePath, sizeBefore, modifiedBefore)?.let { known ->
                return FileManifestEntry(relativePath, sizeBefore, modifiedBefore, known)
            }
            // A file large enough to be sent in blocks needs a block list as well as its hash. Both
            // come from this one read; working the list out later means reading the file twice.
            val blocks = if (blockLists != null && sizeBefore >= ContentBlockManifestBuilder.RESUMABLE_THRESHOLD_BYTES) {
                try {
                    FileInputStream(file).use { ContentBlockManifestBuilder.build(sizeBefore, it) }
                } catch (_: IllegalArgumentException) {
                    return@repeat // The size changed while it was read; read it again.
                }
            } else null
            val hash = blocks?.contentSha256 ?: FileInputStream(file).buffered().use(FileHasher::sha256)
            if (sizeBefore == file.length() && modifiedBefore == file.lastModified()) {
                blocks?.let { blockLists?.offer(relativePath, it) }
                cache?.record(relativePath, sizeBefore, modifiedBefore, hash, startedAtMillis)
                return FileManifestEntry(
                    relativePath = relativePath,
                    sizeBytes = sizeBefore,
                    modifiedAtMillis = modifiedBefore,
                    sha256 = hash,
                )
            }
        }
        error("File changed repeatedly while it was being scanned: $relativePath")
    }

    private companion object {
        const val MAX_HASH_ATTEMPTS = 2
    }
}

/**
 * Block lists worked out while a scan read its files, kept until the scan is saved. Bounded: a
 * folder with more blocks than [maxBlocks] keeps the first ones, and the rest are worked out when
 * a peer is first told about those files, as all of them used to be.
 */
class ScannedBlockLists(private val maxBlocks: Int = 200_000) {
    private val lists = LinkedHashMap<String, ContentBlockManifest>()
    private var blockCount = 0

    fun offer(relativePath: String, blocks: ContentBlockManifest) {
        if (blockCount + blocks.blocks.size > maxBlocks) return
        lists.put(relativePath, blocks)?.let { blockCount -= it.blocks.size }
        blockCount += blocks.blocks.size
    }

    fun all(): Map<String, ContentBlockManifest> = lists
}
