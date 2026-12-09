package com.syncdows.app.mesh

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.syncdroid.shared.diagnostics.SyncLog
import com.syncdroid.shared.sync.withSessionKeepAlive
import com.syncdroid.shared.protocol.PairingCompletionMessage

data class PeerTlsIdentity(val publicKeySpki: ByteArray)

class DeviceTlsContext(
    identity: WindowsDeviceIdentity,
    trustedTlsKeys: Collection<ByteArray> = emptyList(),
    allowUnknownPeer: Boolean = false,
) {
    private val context = SSLContext.getInstance("TLSv1.2").apply {
        val password = "syncdows-runtime".toCharArray()
        val keys = KeyStore.getInstance("PKCS12").apply {
            load(null, password)
            setKeyEntry("syncdows", identity.privateKey(), password, arrayOf(identity.certificate))
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).run {
            init(keys, password); keyManagers
        }
        init(
            keyManagers,
            arrayOf<TrustManager>(PinnedTrustManager(trustedTlsKeys.map(ByteArray::copyOf), allowUnknownPeer)),
            null,
        )
    }

    fun serverSocket(port: Int = 0): SSLServerSocket =
        (context.serverSocketFactory.createServerSocket(port) as SSLServerSocket).apply {
            enabledProtocols = arrayOf("TLSv1.2")
            needClientAuth = true
        }

    fun clientSocket(): SSLSocket =
        (context.socketFactory.createSocket() as SSLSocket).apply {
            enabledProtocols = arrayOf("TLSv1.2")
            useClientMode = true
            soTimeout = PEER_INACTIVITY_TIMEOUT_MILLIS
        }
}

private class PinnedTrustManager(
    private val trustedKeys: Collection<ByteArray>,
    private val allowUnknown: Boolean,
) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun check(chain: Array<out X509Certificate>?) {
        val certificate = chain?.singleOrNull() ?: throw CertificateException("Peer must present one certificate")
        certificate.checkValidity()
        if (allowUnknown) return
        if (trustedKeys.none { it.contentEquals(certificate.publicKey.encoded) }) {
            throw CertificateException("Peer TLS key is not pinned")
        }
    }
}

class AuthenticatedPeerConnection internal constructor(
    private val socket: SSLSocket,
    private val onClosed: () -> Unit = {},
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val lastActivityMillis = AtomicLong(System.currentTimeMillis())
    private val lastSentAtMillis = AtomicLong(System.currentTimeMillis())

    /** Whether the peer skips empty frames. Versions before keep-alives fail the sync on one. */
    @Volatile
    internal var peerSupportsKeepAlive: Boolean = false
    val peerTlsIdentity: PeerTlsIdentity by lazy {
        val certificate = socket.session.peerCertificates.singleOrNull() as? X509Certificate
            ?: throw CertificateException("Peer must present one certificate")
        PeerTlsIdentity(certificate.publicKey.encoded)
    }
    private val input = DataInputStream(socket.inputStream.buffered())
    private val output = DataOutputStream(socket.outputStream.buffered())

    suspend fun send(message: ByteArray) = withContext(Dispatchers.IO) {
        require(message.size <= MAX_MESSAGE_BYTES)
        markActivity()
        synchronized(output) { output.writeInt(message.size); output.write(message); output.flush() }
        markActivity()
        lastSentAtMillis.set(System.currentTimeMillis())
    }

    suspend fun receive(): ByteArray = withContext(Dispatchers.IO) {
        var message: ByteArray? = null
        while (message == null) {
            markActivity()
            val size = input.readInt().also { require(it in 0..MAX_MESSAGE_BYTES) }
            // An empty frame is a keep-alive: the peer is busy scanning or writing and has nothing
            // to say yet. No real message is empty. Reading it restarts the inactivity limit.
            if (size > 0) message = ByteArray(size).also(input::readFully)
        }
        markActivity()
        message
    }

    internal suspend fun sendKeepAlive() = withContext(Dispatchers.IO) {
        synchronized(output) { output.writeInt(0); output.flush() }
        markActivity()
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
                    val size = input.readInt().also { require(it in 0..MAX_MESSAGE_BYTES) }
                    input.skipNBytes(size.toLong())
                }
            }
        }
    }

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

    internal fun inactiveSince(cutoffMillis: Long): Boolean = lastActivityMillis.get() <= cutoffMillis
    private fun markActivity() { lastActivityMillis.set(System.currentTimeMillis()) }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            socket.close()
        } finally {
            onClosed()
        }
    }
}

internal class PeerSocketTracker : Closeable {
    private val closed = AtomicBoolean(false)
    private val sockets = ConcurrentHashMap.newKeySet<SSLSocket>()

    fun register(socket: SSLSocket) {
        check(!closed.get()) { "Peer socket tracker is closed" }
        sockets += socket
        if (closed.get() && sockets.remove(socket)) {
            socket.close()
            error("Peer socket tracker closed during connection setup")
        }
    }

    fun release(socket: SSLSocket) {
        sockets.remove(socket)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        sockets.toList().forEach { socket -> runCatching { socket.close() } }
        sockets.clear()
    }
}

class MeshPeerServer(
    private val tls: DeviceTlsContext,
    private val handshakeTimeoutMillis: Int = PEER_HANDSHAKE_TIMEOUT_MILLIS,
    private val onConnection: suspend (AuthenticatedPeerConnection) -> Unit,
) : Closeable {
    private val running = AtomicBoolean(false)
    private var server: SSLServerSocket? = null
    private var scope: CoroutineScope? = null
    private var lifecycleJob: Job? = null
    private val activeSockets = ConcurrentHashMap.newKeySet<SSLSocket>()
    val port get() = server?.localPort ?: 0

    fun start(): Int {
        check(running.compareAndSet(false, true))
        val socket = tls.serverSocket()
        server = socket
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope
        lifecycleJob = serverScope.coroutineContext[Job]
        serverScope.launch {
            while (isActive && running.get()) {
                val accepted = try {
                    socket.accept() as SSLSocket
                } catch (error: Exception) {
                    if (!running.get() || socket.isClosed) break
                    // A passing failure (no free file handles, a network change) must not end the
                    // listener: nothing restarts it, so no device could reach this one again until
                    // the app was reopened.
                    SyncLog.warnRepeating("accept", "Could not accept a peer connection", error)
                    delay(ACCEPT_RETRY_MILLIS)
                    continue
                }
                // A caller that connects and then says nothing is dropped after the handshake limit
                // rather than holding a thread for the five-minute inactivity limit.
                accepted.soTimeout = handshakeTimeoutMillis
                activeSockets += accepted
                if (!running.get()) {
                    activeSockets.remove(accepted)
                    accepted.close()
                    break
                }
                launch {
                    try {
                        runCatching {
                            accepted.startHandshake()
                            accepted.soTimeout = PEER_INACTIVITY_TIMEOUT_MILLIS
                            AuthenticatedPeerConnection(accepted).use { connection ->
                                connection.peerTlsIdentity
                                onConnection(connection)
                            }
                        }
                    } finally {
                        activeSockets.remove(accepted)
                        runCatching { accepted.close() }
                    }
                }
            }
        }
        return socket.localPort
    }

    override fun close() {
        running.set(false)
        runCatching { server?.close() }
        activeSockets.iterator().asSequence().toList().forEach { socket -> runCatching { socket.close() } }
        scope?.cancel()
        server = null
        scope = null
    }

    suspend fun awaitClosed() {
        lifecycleJob?.join()
        lifecycleJob = null
    }
}

internal class MeshPeerClient(
    private val tls: DeviceTlsContext,
    private val socketTracker: PeerSocketTracker? = null,
) {
    suspend fun connect(address: InetAddress, port: Int): AuthenticatedPeerConnection = withContext(Dispatchers.IO) {
        val socket = tls.clientSocket()
        try {
            socketTracker?.register(socket)
            socket.connect(InetSocketAddress(address, port), PEER_CONNECT_TIMEOUT_MILLIS)
            socket.soTimeout = PEER_HANDSHAKE_TIMEOUT_MILLIS
            socket.startHandshake()
            socket.soTimeout = PEER_INACTIVITY_TIMEOUT_MILLIS
            AuthenticatedPeerConnection(socket) { socketTracker?.release(socket) }
                .also { it.peerTlsIdentity }
        } catch (error: Throwable) {
            socketTracker?.release(socket)
            runCatching { socket.close() }
            throw error
        }
    }
}

class PairingConnectionProtocol(
    private val connection: AuthenticatedPeerConnection,
    private val handshake: PairingHandshake,
) {
    suspend fun run(): PairingResult {
        connection.send(PairingWireCodec.encode(handshake.createRound1()))
        handshake.receiveRound1(connection.receive().decodeAs())
        connection.send(PairingWireCodec.encode(handshake.createRound2()))
        handshake.receiveRound2(connection.receive().decodeAs())
        connection.send(PairingWireCodec.encode(handshake.createRound3()))
        handshake.receiveRound3(connection.receive().decodeAs())
        connection.send(PairingWireCodec.encode(handshake.createConfirmation()))
        return handshake.finish(connection.receive().decodeAs())
    }

    private inline fun <reified T> ByteArray.decodeAs(): T = PairingWireCodec.decode(this) as? T
        ?: error("Unexpected pairing message order")
}

object PairingCompletionCodec {
    fun encode(message: PairingCompletionMessage): ByteArray =
        com.syncdroid.shared.protocol.PairingCompletionWireCodec.encode(message)

    fun decode(bytes: ByteArray): PairingCompletionMessage =
        com.syncdroid.shared.protocol.PairingCompletionWireCodec.decode(bytes)
}

private const val MAX_MESSAGE_BYTES = 16 * 1024 * 1024
private const val PEER_CONNECT_TIMEOUT_MILLIS = 10_000
private const val PEER_HANDSHAKE_TIMEOUT_MILLIS = 30_000
private const val ACCEPT_RETRY_MILLIS = 1_000L
private const val STEP_ASIDE_LINGER_MILLIS = 250L
private const val STEP_ASIDE_LIMIT_MILLIS = 1_500L
// This is an inactivity limit, not a transfer-duration limit: every successful socket read resets it.
internal const val PEER_INACTIVITY_TIMEOUT_MILLIS = 300_000
