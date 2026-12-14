package com.syncdroid.shared.sync

import kotlin.test.Test
import kotlin.test.assertEquals

class OutsideMoveDetectionTest {
    @Test
    fun renameWithSameContentIsAMove() {
        assertEquals(
            mapOf("saves/old.sav" to "saves/new.sav"),
            detectOutsideMoves(
                missing = listOf(ScannedContent("saves/old.sav", "ABC", 10)),
                appeared = listOf(ScannedContent("saves/new.sav", "abc", 10)),
            ),
        )
    }

    @Test
    fun deleteWithoutMatchingContentIsNotAMove() {
        assertEquals(
            emptyMap(),
            detectOutsideMoves(
                missing = listOf(ScannedContent("a.txt", "aaa", 10)),
                appeared = listOf(ScannedContent("b.txt", "bbb", 10), ScannedContent("c.txt", "aaa", 11)),
            ),
        )
    }

    @Test
    fun emptyFilesAreNeverPaired() {
        assertEquals(
            emptyMap(),
            detectOutsideMoves(
                missing = listOf(ScannedContent("a.txt", "e3b0", 0)),
                appeared = listOf(ScannedContent("b.txt", "e3b0", 0)),
            ),
        )
    }

    @Test
    fun movesPairOneToOneAndPreferTheSameFileName() {
        assertEquals(
            mapOf("x/one.sav" to "y/one.sav", "x/two.sav" to "y/two.sav"),
            detectOutsideMoves(
                missing = listOf(ScannedContent("x/two.sav", "same", 5), ScannedContent("x/one.sav", "same", 5)),
                appeared = listOf(ScannedContent("y/one.sav", "same", 5), ScannedContent("y/two.sav", "same", 5)),
            ),
        )
    }

    @Test
    fun extraMissingCopyStaysADelete() {
        val moves = detectOutsideMoves(
            missing = listOf(ScannedContent("a/copy.sav", "same", 5), ScannedContent("b/copy.sav", "same", 5)),
            appeared = listOf(ScannedContent("b/renamed.sav", "same", 5)),
        )
        assertEquals(mapOf("b/copy.sav" to "b/renamed.sav"), moves)
    }
}
