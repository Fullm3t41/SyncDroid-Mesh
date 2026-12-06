package com.syncdroid.app.service

import android.app.Notification
import com.syncdroid.app.scheduling.DiscoveryPolicy
import com.syncdroid.shared.sync.LiveFileTransfer
import com.syncdroid.shared.sync.TransferDirection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncServiceNotificationTest {
    @Test fun transfersShowDirectionAndFolderAndHideScheduleActionsUntilIdle() {
        val builder = SyncServiceNotification(RuntimeEnvironment.getApplication())
        val policy = DiscoveryPolicy()
        for (direction in TransferDirection.entries) {
            val file = LiveFileTransfer("nested/slot.sav", direction, 2_097_152L, "folder-id", 100L, 50L)
            val notice = file.notice("Odin", "Game saves")
            val notification = builder.build(notice.title, "${notice.location}\n${notice.progress}",
                policy, syncing = true, progress = file.fraction, transferring = true, compactTitle = notice.compactTitle)
            val title = if (direction == TransferDirection.Sending) "Sending to Odin" else "Receiving from Odin"
            val verb = if (direction == TransferDirection.Sending) "Sending" else "Receiving"
            assertEquals("$verb · Game saves / slot.sav", notification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(title, notification.extras.getCharSequence(Notification.EXTRA_TITLE_BIG).toString())
            val detail = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
            assertTrue(detail.startsWith("Game saves / nested/slot.sav"))
            assertTrue(detail.contains("2.0 MB/s") && detail.contains("50%"))
            assertTrue(notification.actions.isNullOrEmpty())
        }
        val idle = builder.build("Waiting", "Ready", policy)
        assertEquals(listOf("Interval: 3h", "Window: 5m", "Sync now"), idle.actions.map { it.title.toString() })
    }
}
