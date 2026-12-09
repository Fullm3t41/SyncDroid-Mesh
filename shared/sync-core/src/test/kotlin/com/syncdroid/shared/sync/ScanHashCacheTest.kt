package com.syncdroid.shared.sync

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScanHashCacheTest {
    private val directory = Files.createTempDirectory("scan-hash-cache")
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)
    private val modified = 1_000_000L
    private val settled = modified + ScanHashCache.RACY_WINDOW_MILLIS

    private fun open(indexed: Map<String, String> = mapOf("save.dat" to hashA), root: String = "/sync") =
        ScanHashCache.open(directory, "folder", root, indexed)

    private fun stored(hashedAt: Long = settled, hash: String = hashA) {
        open().apply {
            record("save.dat", 10, modified, hash, hashedAt)
            save(setOf("save.dat"))
        }
    }

    @Test
    fun reusesHashOfAnUnchangedFileAcrossScans() {
        stored()
        val cache = open()
        assertEquals(hashA, cache.reusableHash("save.dat", 10, modified))
        assertEquals(1, cache.reusedCount)
        assertEquals(0, cache.hashedCount)
    }

    @Test
    fun readsAgainWhenSizeOrModifiedTimeChanged() {
        stored()
        assertNull(open().reusableHash("save.dat", 11, modified))
        assertNull(open().reusableHash("save.dat", 10, modified + 1))
        assertNull(open().reusableHash("other.dat", 10, modified))
    }

    @Test
    fun readsAgainWhenTheFileWasHashedTooSoonAfterItChanged() {
        // Coarse timestamps can hide a second write made right after the first.
        stored(hashedAt = settled - 1)
        assertNull(open().reusableHash("save.dat", 10, modified))
    }

    @Test
    fun readsAgainWhenTheIndexRecordsOtherContent() {
        // A sync replaced the file: the index moved on, so the cached hash must not describe it.
        stored()
        assertNull(open(indexed = mapOf("save.dat" to hashB)).reusableHash("save.dat", 10, modified))
    }

    @Test
    fun aFileReadByAScanThatNeverFinishedIsNotReadAgain() {
        // The scan was stopped before it reached the index, so the index does not know the file.
        stored()
        assertEquals(hashA, open(indexed = emptyMap()).reusableHash("save.dat", 10, modified))
    }

    @Test
    fun whatAScanHasReadIsWrittenWhileItRunsNotOnlyWhenItEnds() {
        // Stands in for the app being killed part-way through a large folder: save() is never called.
        ScanHashCache.open(directory, "folder", "/sync", emptyMap(), saveIntervalMillis = 0)
            .record("rom-1.nds", 10, modified, hashA, settled)
        assertEquals(hashA, open(indexed = emptyMap()).reusableHash("rom-1.nds", 10, modified))

        // At the normal interval a scan that has only just begun has written nothing yet.
        open(indexed = emptyMap()).record("rom-2.nds", 20, modified, hashB, settled)
        assertNull(open(indexed = emptyMap()).reusableHash("rom-2.nds", 20, modified))
    }

    @Test
    fun ignoresACacheWrittenForAnotherLocation() {
        stored()
        assertNull(open(root = "/elsewhere").reusableHash("save.dat", 10, modified))
    }

    @Test
    fun neverTrustsAFileWithoutAModifiedTime() {
        open().apply {
            record("save.dat", 10, 0, hashA, settled)
            save(setOf("save.dat"))
        }
        assertNull(open().reusableHash("save.dat", 10, 0))
    }

    @Test
    fun forgetsFilesThatLeftTheFolderButKeepsAnUnfinishedScan() {
        open(indexed = mapOf("save.dat" to hashA, "gone.dat" to hashB)).apply {
            record("save.dat", 10, modified, hashA, settled)
            record("gone.dat", 20, modified, hashB, settled)
            save(null)
        }
        val both = open(indexed = mapOf("save.dat" to hashA, "gone.dat" to hashB))
        assertEquals(hashB, both.reusableHash("gone.dat", 20, modified))
        both.save(setOf("save.dat"))
        val pruned = open(indexed = mapOf("save.dat" to hashA, "gone.dat" to hashB))
        assertNull(pruned.reusableHash("gone.dat", 20, modified))
        assertEquals(hashA, pruned.reusableHash("save.dat", 10, modified))
    }

    @Test
    fun aDamagedCacheFileIsTreatedAsEmpty() {
        stored()
        Files.list(directory).use { files -> files.forEach { Files.write(it, byteArrayOf(1, 2, 3)) } }
        val cache = open()
        assertNull(cache.reusableHash("save.dat", 10, modified))
        cache.record("save.dat", 10, modified, hashA, settled)
        cache.save(setOf("save.dat"))
        assertEquals(hashA, open().reusableHash("save.dat", 10, modified))
    }
}
