package com.synctosh.app

import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkerControlTest {
    @Test
    fun authenticatedLoopbackCommandIsAcknowledged() {
        val received = CountDownLatch(1)
        var command: WorkerCommand? = null
        WorkerControlServer {
            command = it
            received.countDown()
        }.use { server ->
            assertTrue(server.endpoint.send(WorkerCommand.SHOW))
            assertTrue(received.await(2, TimeUnit.SECONDS))
            assertEquals(WorkerCommand.SHOW, command)
        }
    }

    @Test
    fun transferLinesReachTheTrayAndClearWhenIdle() {
        val updates = java.util.concurrent.LinkedBlockingQueue<List<String>>()
        WorkerControlServer(onUiTransfers = { updates.add(it) }) {}.use { server ->
            for (lines in listOf(listOf("Sending to Odin", "Saves / Poké / slot.sav", "2.0 MB/s"), emptyList())) {
                assertTrue(server.endpoint.send(WorkerCommand.UI_TRANSFERS, lines))
                assertEquals(lines, updates.poll(2, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun stalledClientDoesNotStopTheAcceptLoop() {
        WorkerControlServer(readTimeoutMillis = 100) {}.use { server ->
            Socket(InetAddress.getLoopbackAddress(), server.endpoint.port).use {
                Thread.sleep(200)
            }
            assertTrue(server.endpoint.send(WorkerCommand.PING))
        }
    }

    @Test
    fun workerFileLockAllowsOnlyOneOwner() {
        val path = Files.createTempDirectory("synctosh-worker-lock").resolve("worker.lock")
        WorkerInstanceLock.tryAcquire(path).use { first ->
            assertNotNull(first)
            assertNull(WorkerInstanceLock.tryAcquire(path))
        }
        WorkerInstanceLock.tryAcquire(path).use { assertNotNull(it) }
    }
}
