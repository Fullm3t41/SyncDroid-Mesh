package com.syncdroid.app.mesh

import android.util.Log
import com.syncdroid.shared.diagnostics.SyncLog
import com.syncdroid.shared.protocol.PEER_CAPABILITY_KEEP_ALIVE
import com.syncdroid.shared.sync.withSessionKeepAlive
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AuthenticatedPeerConnection internal constructor(
    private val socket: SSLSocket,
    initialPeer: PeerIdentity,
) : Closeable {
    var peer: PeerIdentity = initialPeer
        private set

    /** Whether the peer skips empty frames. Versions before keep-alives fail the sync on one. */
    @Volatile
    var peerSupportsKeepAlive: Boolean = false
        private set
    private val lastSentAtMillis = AtomicLong(System.currentTimeMillis())
    private val input = DataInputStream(socket.inputStream.buffered())
    private val output = DataOutputStream(socket.outputStream.buffered())

    suspend fun send(message: ByteArray) = withContext(Dispatchers.IO) {
        require(message.size <= MAX_MESSAGE_BYTES) { "Mesh message is too large" }
        synchronized(output) {
            output.writeInt(message.size)
            output.write(message)
            output.flush()
        }
        lastSentAtMillis.set(System.currentTimeMillis())
    }

    suspend fun receive(): ByteArray = withContext(Dispatchers.IO) { readMeshMessage(input) }

    private suspend fun sendKeepAlive() = withContext(Dispatchers.IO) {
        synchronized(output) {
            output.writeInt(0)
            output.flush()
        }
        lastSentAtMillis.set(System.currentTimeMillis())
    }

    /** Runs a sync, telling the peer every so often that slow local work is still moving. */
    internal suspend fun <T> keepingAlive(block: suspend () -> T): T =
        withSessionKeepAlive(peerSupportsKeepAlive, lastSentAtMillis::get, ::sendKeepAlive, block = block)

    /** Discards incoming messages until the peer hangs up or [timeoutMillis] passes. */
    internal suspend fun drainUntilClosed(timeoutMillis: Long) {
        withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + timeoutMillis
            runCatching {
                while (true) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    socket.soTimeout = remaining.toInt()
                    var unread = input.readInt().also { require(it in 0..MAX_MESSAGE_BYTES) }
                    while (unread > 0) {
                        val skipped = input.skipBytes(unread)
                        if (skipped > 0) unread -= skipped else { input.readByte(); unread-- }
                    }
                }
            }
        }
    }

    override fun close() = socket.close()

    /**
     * Ends a sync from outside it, so something the user is waiting for can run. The peer is sent
     * [busyMessage], which it retries quietly; a bare close would look like a failed sync to it.
     * Returns at once. The connection closes shortly after the peer has had time to read the
     * message, or at [STEP_ASIDE_LIMIT_MILLIS] if this device is stuck sending to a peer that has
     * stopped reading.
     */
    internal fun stepAside(busyMessage: ByteArray) {
        thread(isDaemon = true, name = "mesh-step-aside") {
            runCatching {
                synchronized(output) {
                    output.writeInt(busyMessage.size)
                    output.write(busyMessage)
                    output.flush()
                }
                Thread.sleep(STEP_ASIDE_LINGER_MILLIS)
            }
            runCatching { close() }
        }
        thread(isDaemon = true, name = "mesh-step-aside-limit") {
            runCatching { Thread.sleep(STEP_ASIDE_LIMIT_MILLIS) }
            runCatching { close() }
        }
    }

    internal fun bindAuthenticatedPeer(value: PeerIdentity, capabilities: Set<String> = emptySet()) {
        peer = value
        peerSupportsKeepAlive = PEER_CAPABILITY_KEEP_ALIVE in capabilities
    }
}

/**
 * Reads the next message, passing over keep-alives. A keep-alive is an empty frame: the peer is
 * busy scanning or writing and has nothing to say yet. No real message is empty, and reading one
 * restarts the socket's inactivity limit.
 */
internal fun readMeshMessage(input: DataInputStream): ByteArray {
    while (true) {
        val size = input.readInt()
        require(size in 0..MAX_MESSAGE_BYTES) { "Invalid mesh message size" }
        if (size > 0) return ByteArray(size).also(input::readFully)
    }
}

class MeshPeerServer(
    private val tls: DeviceTlsContext,
    private val onConnection: suspend (AuthenticatedPeerConnection) -> Unit,
) : Closeable {
    private val running = AtomicBoolean(false)
    private var serverSocket: SSLServerSocket? = null
    private var scope: CoroutineScope? = null
    private val activeSockets = ConcurrentHashMap.newKeySet<SSLSocket>()
    val port: Int get() = serverSocket?.localPort ?: 0

    fun start(): Int {
        check(running.compareAndSet(false, true)) { "Peer server is already running" }
        val server = tls.createServerSocket()
        serverSocket = server
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope
        serverScope.launch {
            while (isActive && running.get()) {
                val socket = try {
                    server.accept() as SSLSocket
                } catch (error: Exception) {
                    if (!running.get() || server.isClosed) break
                    // A transient accept failure must not take down the listener (or the app).
                    Log.w(TAG, "Could not accept a peer connection", error)
                    SyncLog.warnRepeating("accept", "Could not accept a peer connection", error)
                    delay(ACCEPT_RETRY_MILLIS)
                    continue
                }
                activeSockets += socket
                launch {
                    try {
                        runCatching {
                            socket.soTimeout = PEER_HANDSHAKE_TIMEOUT_MILLIS
                            socket.startHandshake()
                            socket.soTimeout = PEER_INACTIVITY_TIMEOUT_MILLIS
                            AuthenticatedPeerConnection(socket, socket.authenticatedPeerIdentity()).use { onConnection(it) }
                        }.onFailure { error ->
                            Log.e(TAG, "Incoming peer connection failed", error)
                            if (error !is PeerSessionBusyException) {
                                SyncLog.warnRepeating(
                                    "incoming:${socket.inetAddress?.hostAddress}",
                                    "Incoming connection from ${socket.inetAddress?.hostAddress} failed",
                                    error,
                                )
                            }
                        }
                    } finally {
                        activeSockets -= socket
                        runCatching { socket.close() }
                    }
                }
            }
        }
        return server.localPort
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket?.close() }
        // Cancelling cannot interrupt a blocking read; closing the sockets ends those sessions.
        activeSockets.toList().forEach { runCatching { it.close() } }
        scope?.cancel()
        serverSocket = null
        scope = null
    }
}

class MeshPeerClient(private val tls: DeviceTlsContext) {
    suspend fun connect(address: InetAddress, port: Int): AuthenticatedPeerConnection = withContext(Dispatchers.IO) {
        val socket = tls.createClientSocket()
        try {
            socket.soTimeout = PEER_HANDSHAKE_TIMEOUT_MILLIS
            socket.connect(InetSocketAddress(address, port), PEER_CONNECT_TIMEOUT_MILLIS)
            socket.startHandshake()
            socket.soTimeout = PEER_INACTIVITY_TIMEOUT_MILLIS
            AuthenticatedPeerConnection(socket, socket.authenticatedPeerIdentity())
        } catch (error: Throwable) {
            runCatching { socket.close() }
            throw error
        }
    }
}

private const val MAX_MESSAGE_BYTES = 16 * 1024 * 1024
private const val ACCEPT_RETRY_MILLIS = 1_000L
private const val PEER_CONNECT_TIMEOUT_MILLIS = 10_000
private const val PEER_HANDSHAKE_TIMEOUT_MILLIS = 30_000
private const val STEP_ASIDE_LINGER_MILLIS = 250L
private const val STEP_ASIDE_LIMIT_MILLIS = 1_500L
// An inactivity limit, matching the desktop apps: every successful read resets it.
internal const val PEER_INACTIVITY_TIMEOUT_MILLIS = 300_000
private const val TAG = "SyncDroidMesh"
