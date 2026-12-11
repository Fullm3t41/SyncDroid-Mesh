package com.syncdroid.shared.sync

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class WorkStopTest {
    @Test
    fun aStoppedSyncIsInterruptedAtItsNextStepOnWhateverThreadItRuns() = runBlocking<Unit> {
        val stop = WorkStop()
        withContext(LocalWorkPulse.stoppedBy(stop)) {
            LocalWorkPulse.beat()
            withContext(Dispatchers.IO) { LocalWorkPulse.beat() }

            assertTrue(stop.request(), "The first request is the one that stops it")
            assertFalse(stop.request(), "Asking again changes nothing")

            assertFailsWith<WorkStoppedException> { LocalWorkPulse.beat() }
            // Scans and copies run on IO threads, not the thread the sync started on.
            assertFailsWith<WorkStoppedException> { withContext(Dispatchers.IO) { LocalWorkPulse.beat() } }
        }
    }

    @Test
    fun onlyTheSyncThatWasAskedToStopIsInterrupted() = runBlocking<Unit> {
        val stopped = WorkStop().also { it.request() }
        val running = WorkStop()

        withContext(LocalWorkPulse.stoppedBy(running)) { LocalWorkPulse.beat() }
        withContext(Dispatchers.IO + LocalWorkPulse.stoppedBy(stopped)) {
            assertFailsWith<WorkStoppedException> { LocalWorkPulse.beat() }
        }
        // The file action that asked for the stop does its own copying outside any sync.
        withContext(Dispatchers.IO) { LocalWorkPulse.beat() }
        LocalWorkPulse.beat()
    }

    @Test
    fun aStopIsNotOneOfTheErrorsAScanSkipsAFolderFor() {
        // Desktop scans carry on past a folder that fails with one of these. A stopped scan that
        // carried on would run to the end of every folder before the sync gave way.
        val stop: Throwable = WorkStoppedException()
        assertFalse(stop is IOException)
        assertFalse(stop is IllegalStateException)
        assertFalse(stop is IllegalArgumentException)
    }
}
