package com.syncdroid.app.cloud

import com.syncdroid.shared.sync.LocalWorkPulse
import com.syncdroid.shared.sync.WorkStop
import com.syncdroid.shared.sync.WorkStoppedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps mesh sessions, cloud sync and file actions made in the app from changing the same folders
 * at once. Cloud sync lets admitted mesh sessions finish first. A file action the user is waiting
 * for does not: it stops them, and they are retried afterwards.
 */
object CloudTransferGate {
    private class Admitted(val onStop: () -> Unit) {
        val stop = WorkStop()
    }

    private val lock = Any()
    private val cloudMutex = Mutex()
    private val admitted = mutableSetOf<Admitted>()
    private var cloudRequested = false

    /**
     * Runs a mesh session unless cloud sync or a file action is waiting, in which case it returns
     * null. [onStop] must make the session's blocked network calls fail, normally by closing its
     * connection. A session stopped that way ends with [WorkStoppedException].
     */
    suspend fun <T : Any> tryMesh(onStop: () -> Unit = {}, block: suspend () -> T): T? {
        val session = Admitted(onStop)
        synchronized(lock) {
            if (cloudRequested) return null
            admitted += session
        }
        return try {
            withContext(LocalWorkPulse.stoppedBy(session.stop)) { block() }
        } catch (error: Exception) {
            // Stopping closes the connection under the session, so it can fail in many ways.
            if (session.stop.requested && error !is CancellationException && error !is WorkStoppedException) {
                throw WorkStoppedException(error)
            }
            throw error
        } finally {
            synchronized(lock) { admitted -= session }
        }
    }

    /** Waits for admitted mesh sessions to finish, then runs [block] with none running. */
    suspend fun <T> cloud(block: suspend () -> T): T = exclusive(stopSessions = false, block)

    /**
     * Runs a file action the user is waiting for, with no mesh session running. Admitted sessions
     * are stopped rather than waited for: one can spend many minutes scanning or transferring, and
     * the app would sit on a dialog that cannot be dismissed until it ended.
     */
    suspend fun <T> userAction(block: suspend () -> T): T {
        // Cloud sync may already be waiting here for the same sessions; do not queue behind that wait.
        stopAdmitted()
        return exclusive(stopSessions = true, block)
    }

    private suspend fun <T> exclusive(stopSessions: Boolean, block: suspend () -> T): T = cloudMutex.withLock {
        synchronized(lock) { cloudRequested = true }
        try {
            if (stopSessions) stopAdmitted()
            while (synchronized(lock) { admitted.isNotEmpty() }) delay(50)
            block()
        } finally { synchronized(lock) { cloudRequested = false } }
    }

    private fun stopAdmitted() {
        synchronized(lock) { admitted.toList() }.forEach { session ->
            if (session.stop.request()) runCatching(session.onStop)
        }
    }
}
