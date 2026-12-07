package com.syncdroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncIndicatorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var active by mutableStateOf(emptySet<String>())

    /** Every distinct value the screen was given, in order. */
    private val shown = mutableListOf<Set<String>>()

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val syncing = rememberSettledSyncPeers(active)
            SideEffect { if (shown.lastOrNull() != syncing) shown += syncing }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun after(millis: Long, change: () -> Unit = {}) {
        // Applied as a snapshot, so the paused test clock still sees the change on its next frame.
        compose.runOnUiThread { androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot(change) }
        // One frame at a time, so work started by one frame (the settle delay) runs in the next.
        val end = compose.mainClock.currentTime + millis
        while (compose.mainClock.currentTime < end) compose.mainClock.advanceTimeByFrame()
    }

    @Test fun syncsThatEndAtOnceAreNeverShown() {
        show()
        // Three sessions in a row that each found nothing to do.
        repeat(3) {
            after(SYNC_INDICATOR_DELAY_MILLIS - 100) { active = setOf("mac") }
            after(200) { active = emptySet() }
        }
        after(SYNC_INDICATOR_DELAY_MILLIS * 2)
        assertEquals(listOf(emptySet<String>()), shown)
    }

    @Test fun aSyncThatLastsIsShownAndClearsTheMomentItEnds() {
        show()
        after(SYNC_INDICATOR_DELAY_MILLIS + 100) { active = setOf("mac") }
        assertEquals(setOf("mac"), shown.last())
        // A second device joining does not hide the first while the second settles.
        after(100) { active = setOf("mac", "thor") }
        assertEquals(setOf("mac"), shown.last())
        after(SYNC_INDICATOR_DELAY_MILLIS)
        assertEquals(setOf("mac", "thor"), shown.last())
        after(16) { active = emptySet() }
        assertEquals(emptySet<String>(), shown.last())
        assertEquals(listOf(emptySet(), setOf("mac"), setOf("mac", "thor"), emptySet()), shown)
    }

    @Test fun aSyncAlreadyRunningWhenTheScreenOpensIsShownAtOnce() {
        active = setOf("mac")
        show()
        assertEquals(listOf(setOf("mac")), shown)
    }
}
