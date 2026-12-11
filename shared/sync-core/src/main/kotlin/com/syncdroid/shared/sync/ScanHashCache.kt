package com.syncdroid.shared.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Remembers the hash of each file in one synced folder together with the size and modified time it
 * was read at, so a scan only reads files that changed since the last one. Without it every sync
 * re-reads every byte of every folder before the two devices exchange anything, and a large folder
 * keeps the peer waiting until its connection times out.
 *
 * A hash is reused only when all of these hold:
 * - the size and modified time still match;
 * - the file had been left alone for [RACY_WINDOW_MILLIS] before it was read. Storage with coarse
 *   timestamps (FAT keeps two seconds) can hide a second write made straight after the first, so a
 *   file read that soon after a change is read again on the next scan;
 * - the folder's index does not record other content for the path. When a sync replaces a file, the
 *   index moves to the new content, so the old cached hash is never applied to the new file even if
 *   its size and time happen to match. A file the index does not know yet keeps its hash: that is
 *   a file read by a scan that never finished, and reading it again would mean a first scan of a
 *   large folder starts from nothing every time the app is stopped part-way.
 *
 * The cache is written every [SAVE_INTERVAL_MILLIS] while a scan reads files, not only when the
 * scan ends, for the same reason.
 *
 * The cache is disposable: a missing, unreadable or mismatched file only means the next scan reads
 * everything once. It never decides what a file contains without the file's own size and time.
 */
class ScanHashCache private constructor(
    private val file: Path,
    private val rootKey: String,
    private val indexedHashes: Map<String, String>,
    private val entries: MutableMap<String, Entry>,
    private val saveIntervalMillis: Long,
) {
    private data class Entry(
        val sizeBytes: Long,
        val modifiedAtMillis: Long,
        val hashedAtMillis: Long,
        val sha256: String,
    )

    private var dirty = false
    private var lastSavedAtMillis = System.currentTimeMillis()

    /** Files whose stored hash was reused since this cache was opened. */
    var reusedCount = 0
        private set

    /** Files that were read since this cache was opened. */
    var hashedCount = 0
        private set

    /** The stored hash for [relativePath] if the file is unchanged since it was read, else null. */
    @Synchronized
    fun reusableHash(relativePath: String, sizeBytes: Long, modifiedAtMillis: Long): String? {
        // Every scanner asks here once per file, which makes it the one place to count scan progress.
        LocalWorkPulse.beat()
        val entry = entries[relativePath] ?: return null
        if (modifiedAtMillis <= 0L || entry.sizeBytes != sizeBytes || entry.modifiedAtMillis != modifiedAtMillis) return null
        if (!settledBefore(modifiedAtMillis, entry.hashedAtMillis)) return null
        val indexed = indexedHashes[relativePath]
        if (indexed != null && !indexed.equals(entry.sha256, ignoreCase = true)) return null
        reusedCount++
        return entry.sha256
    }

    /**
     * Stores a hash that was read from a file with this size and modified time. [hashStartedAtMillis]
     * is the clock time just before the read began.
     */
    @Synchronized
    fun record(relativePath: String, sizeBytes: Long, modifiedAtMillis: Long, sha256: String, hashStartedAtMillis: Long) {
        hashedCount++
        val normalized = sha256.lowercase()
        if (sizeBytes < 0L || modifiedAtMillis <= 0L || !normalized.isSha256()) {
            if (entries.remove(relativePath) != null) dirty = true
            return
        }
        val entry = Entry(sizeBytes, modifiedAtMillis, hashStartedAtMillis, normalized)
        if (entries.put(relativePath, entry) != entry) dirty = true
        if (dirty && System.currentTimeMillis() - lastSavedAtMillis >= saveIntervalMillis) save()
    }

    /**
     * Writes the cache. With [presentPaths] it keeps only those files, so files that left the folder
     * are forgotten; pass null after a scan that did not finish to keep what was read so far.
     */
    @Synchronized
    fun save(presentPaths: Set<String>? = null) {
        if (presentPaths != null && entries.keys.retainAll(presentPaths)) dirty = true
        lastSavedAtMillis = System.currentTimeMillis()
        if (!dirty) return
        runCatching {
            Files.createDirectories(file.parent)
            val temporary = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
            try {
                DataOutputStream(Files.newOutputStream(temporary).buffered()).use { output ->
                    output.writeInt(MAGIC)
                    output.writeInt(FORMAT_VERSION)
                    output.writeText(rootKey)
                    output.writeInt(entries.size)
                    entries.forEach { (path, entry) ->
                        output.writeText(path)
                        output.writeLong(entry.sizeBytes)
                        output.writeLong(entry.modifiedAtMillis)
                        output.writeLong(entry.hashedAtMillis)
                        output.write(entry.sha256.hexToBytes())
                    }
                }
                try {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
                }
                dirty = false
            } finally {
                Files.deleteIfExists(temporary)
            }
        }
    }

    companion object {
        /** How long a file must have been unchanged before its hash was read for the hash to be trusted. */
        const val RACY_WINDOW_MILLIS = 5_000L

        /** How often a scan that is reading files writes what it has read so far. */
        const val SAVE_INTERVAL_MILLIS = 30_000L

        private const val MAGIC = 0x53444843 // "SDHC"
        private const val FORMAT_VERSION = 1
        private const val MAX_ENTRIES = 2_000_000
        private const val MAX_TEXT_BYTES = 64 * 1024

        /**
         * Opens the cache for [folderId] stored under [directory]. [rootKey] identifies where the
         * folder lives on this device; a cache written for another location is ignored.
         * [indexedHashes] maps each live path in the folder's index to its recorded hash.
         */
        fun open(
            directory: Path,
            folderId: String,
            rootKey: String,
            indexedHashes: Map<String, String>,
            saveIntervalMillis: Long = SAVE_INTERVAL_MILLIS,
        ): ScanHashCache {
            val file = directory.resolve(cacheFileName(folderId))
            return ScanHashCache(
                file,
                rootKey,
                indexedHashes,
                runCatching { read(file, rootKey) }.getOrNull() ?: mutableMapOf(),
                saveIntervalMillis,
            )
        }

        internal fun settledBefore(modifiedAtMillis: Long, hashedAtMillis: Long): Boolean =
            modifiedAtMillis <= hashedAtMillis - RACY_WINDOW_MILLIS

        private fun cacheFileName(folderId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(folderId.toByteArray(StandardCharsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) } + ".hashes"
        }

        private fun read(file: Path, rootKey: String): MutableMap<String, Entry>? {
            if (!Files.isRegularFile(file)) return null
            DataInputStream(Files.newInputStream(file).buffered()).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != FORMAT_VERSION) return null
                if (input.readText() != rootKey) return null
                val count = input.readInt()
                if (count !in 0..MAX_ENTRIES) return null
                val entries = HashMap<String, Entry>(count * 2)
                val hash = ByteArray(32)
                repeat(count) {
                    val path = input.readText()
                    val size = input.readLong()
                    val modified = input.readLong()
                    val hashedAt = input.readLong()
                    input.readFully(hash)
                    entries[path] = Entry(size, modified, hashedAt, hash.joinToString("") { "%02x".format(it) })
                }
                return entries
            }
        }

        private fun DataOutputStream.writeText(value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            require(bytes.size <= MAX_TEXT_BYTES) { "Path is too long to cache" }
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataInputStream.readText(): String {
            val size = readInt()
            require(size in 0..MAX_TEXT_BYTES) { "Invalid cached path" }
            return String(ByteArray(size).also(::readFully), StandardCharsets.UTF_8)
        }

        private fun String.isSha256(): Boolean = length == 64 && all { it in '0'..'9' || it in 'a'..'f' }

        private fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
