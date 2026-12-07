package com.syncdroid.shared.diagnostics

import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncEventLogTest {
    private val directory = Files.createTempDirectory("sync-log")
    private val file = directory.resolve("logs").resolve("sync.log")
    private fun log(maxBytes: Long = SyncEventLog.DEFAULT_MAX_BYTES) =
        SyncEventLog(file, maxBytes, { Instant.parse("2026-12-07T11:00:00Z") }, ZoneOffset.ofHoursMinutes(10, 30))

    @Test
    fun writesOneTimestampedLinePerEvent() {
        log().append("INFO", "Sync started with Odin2 Mini")
        log().append("ERROR", "Sync with Odin2 Mini\nfailed", IOException("stream closed", SocketTimeoutException("Read timed out")))
        val lines = Files.readAllLines(file)
        assertEquals(2, lines.size)
        assertEquals("2026-12-07 21:30:00.000 +10:30 INFO  Sync started with Odin2 Mini", lines[0])
        assertTrue(lines[1].startsWith("2026-12-07 21:30:00.000 +10:30 ERROR Sync with Odin2 Mini failed: "))
        assertTrue("IOException (stream closed) <- SocketTimeoutException (Read timed out)" in lines[1])
        assertTrue(" at SyncEventLogTest." in lines[1])
    }

    @Test
    fun keepsOnePreviousLogWhenTheSizeLimitIsReached() {
        val small = log(maxBytes = 200)
        repeat(10) { small.append("INFO", "event $it") }
        val previous = file.resolveSibling("sync.log.1")
        assertTrue(Files.size(file) <= 200)
        assertTrue(Files.size(previous) <= 200)
        assertTrue(Files.readAllLines(file).last().endsWith("event 9"))
        assertFalse(Files.exists(file.resolveSibling("sync.log.2")))
    }

    @Test
    fun anUnwritableLocationNeverThrows() {
        val blocked = Files.createFile(directory.resolve("blocked"))
        SyncEventLog(blocked.resolve("sync.log")).append("INFO", "ignored")
    }

    @Test
    fun writesEachFailureOnceAndLimitsRepeatedOnes() {
        SyncLog.installForTest(log())
        try {
            val failure = IOException("Connection refused")
            SyncLog.error("Sync with Odin2 Mini failed", failure)
            SyncLog.warn("Incoming peer connection failed", failure)
            SyncLog.warn("ignored", kotlin.coroutines.cancellation.CancellationException("stopped"))
            SyncLog.warnRepeating("connect:odin", "Could not connect to Odin2 Mini", IOException("Connection refused"), 0)
            SyncLog.warnRepeating("connect:odin", "Could not connect to Odin2 Mini", IOException("Connection refused"), 5_000)
            SyncLog.warnRepeating("connect:odin", "Could not connect to Odin2 Mini", IOException("No route to host"), 10_000)
            SyncLog.warnRepeating(
                "connect:odin", "Could not connect to Odin2 Mini", IOException("No route to host"),
                10_000 + SyncLog.REPEAT_INTERVAL_MILLIS,
            )
            val lines = Files.readAllLines(file)
            assertEquals(4, lines.size)
            assertTrue("Sync with Odin2 Mini failed" in lines[0])
            assertTrue("Connection refused" in lines[1])
            assertTrue("No route to host" in lines[2])
            assertTrue("No route to host" in lines[3])
        } finally {
            SyncLog.installForTest(null)
        }
    }
}
