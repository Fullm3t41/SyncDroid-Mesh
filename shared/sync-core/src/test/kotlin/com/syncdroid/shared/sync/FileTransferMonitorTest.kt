package com.syncdroid.shared.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class FileTransferMonitorTest {
    @Test
    fun repeatedBlockRequestsUseOnlyBytesTransferredForThisFile() {
        var now = 0L
        val updates = mutableListOf<LiveFileTransfer?>()
        val monitor = FileTransferMonitor({ now }, updates::add)
        monitor.start("folder", "game.sav", TransferDirection.Sending)
        monitor.record(800)
        now = 400_000_000
        monitor.start("folder", "game.sav", TransferDirection.Sending)
        monitor.record(200)
        now = 1_000_000_000
        monitor.sample()
        assertEquals(1000L, updates.last()?.bytesPerSecond)
        now += 1_000_000_000
        monitor.sample()
        assertEquals(0L, updates.last()?.bytesPerSecond)
        monitor.start("folder", "game.sav", TransferDirection.Receiving)
        assertNull(updates.last()?.bytesPerSecond)
        monitor.record(50)
        monitor.start("other folder", "game.sav", TransferDirection.Receiving)
        monitor.record(20)
        now += 1_000_000_000
        monitor.sample()
        assertEquals(20L, updates.last()?.bytesPerSecond)
    }

    @Test
    fun resumeIncludesSavedBytesInProgressAndOnlyNewBytesInSpeed() {
        var now = 0L
        val updates = mutableListOf<LiveFileTransfer?>()
        val monitor = FileTransferMonitor({ now }, updates::add)
        monitor.start("saves", "large.sav", TransferDirection.Receiving, totalBytes = 1000, alreadyReceived = 400)
        assertEquals(400L, updates.last()?.completedBytes)
        repeat(2) {
            monitor.record(300)
            now += 1_000_000_000
            monitor.sample()
        }
        assertEquals(1000L, updates.last()?.completedBytes)
        assertEquals(300L, updates.last()?.bytesPerSecond)
        monitor.start("chat", "image.png", TransferDirection.Receiving, totalBytes = 100, folderId = null)
        assertNull(updates.last()?.folderId)
        assertEquals(0L, updates.last()?.completedBytes)
    }

    @Test
    fun interruptedSessionClearsVisibleTransfer() {
        val updates = mutableListOf<LiveFileTransfer?>()
        val monitor = FileTransferMonitor(onChange = updates::add)
        assertFailsWith<CancellationException> {
            runBlocking {
                monitor.duringSession {
                    monitor.start("saves", "game.sav", TransferDirection.Receiving)
                    throw CancellationException("Disconnected")
                }
            }
        }
        assertEquals(listOf(LiveFileTransfer("game.sav", TransferDirection.Receiving, folderId = "saves"), null), updates)
    }
}
