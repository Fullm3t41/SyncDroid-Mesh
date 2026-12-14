package com.syncdroid.app.mesh

import com.syncdroid.shared.sync.LiveFileTransfer
import android.content.Context
import android.util.Log
import com.syncdroid.app.data.SyncDroidDatabase
import com.syncdroid.app.data.LocalFolderBindingEntity
import com.syncdroid.app.scheduling.nextRendezvousStart
import com.syncdroid.app.sync.TransferRateSampler
import com.syncdroid.app.storage.StorageSyncWarning
import com.syncdroid.shared.sync.MeshRouteCandidate
import com.syncdroid.shared.sync.initialMeshFanoutTargets
import com.syncdroid.shared.sync.propagationFanoutTargets
import com.syncdroid.shared.protocol.MeshSessionMessage
import com.syncdroid.shared.diagnostics.SyncLog
import com.syncdroid.shared.discovery.DeviceIconBook
import com.syncdroid.shared.discovery.MeshLanDiscovery
import com.syncdroid.shared.protocol.decodeEcPublicKeyBase64
import com.syncdroid.shared.protocol.DeviceIconAnnouncement
import com.syncdroid.shared.discovery.MeshLinkReport
import com.syncdroid.shared.discovery.ReportedMeshLinks
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.syncdroid.shared.update.MeshUpdateCache
import java.io.Closeable
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

sealed interface MeshRuntimeEvent {
    data class DiscoveryWaiting(val nextWindowAtMillis: Long) : MeshRuntimeEvent
    data class DiscoveryActive(val windowEndsAtMillis: Long?) : MeshRuntimeEvent
    data class PresenceChanged(val peerIds: Set<String>) : MeshRuntimeEvent
    /** What nearby devices report about their own sessions, for drawing the whole mesh. */
    data class LinksReported(val reports: List<ReportedMeshLinks>) : MeshRuntimeEvent
    /** A trusted device picked a new map icon, now kept in the device icon book. */
    data object DeviceIconsChanged : MeshRuntimeEvent
    data class SyncStarted(val peerId: String, val peerName: String) : MeshRuntimeEvent
    data class TransferProgress(
        val peerId: String,
        val peerName: String,
        val bytesPerSecond: Long,
        val transferredBytes: Long,
        val totalBytes: Long,
    ) : MeshRuntimeEvent
    data class FileTransferChanged(val peerId: String, val file: LiveFileTransfer?) : MeshRuntimeEvent
    data class SyncCompleted(
        val peerId: String,
        val peerName: String,
        val folderIds: Set<String>,
        val storageWarning: StorageSyncWarning? = null,
    ) : MeshRuntimeEvent
    data class SyncFailed(
        val peerId: String,
        val peerName: String,
        val reason: String,
        val storageWarning: StorageSyncWarning? = null,
    ) : MeshRuntimeEvent
    /** A started session ended without syncing because another session with the peer won, or the runtime stopped. */
    data class SyncInterrupted(val peerId: String, val peerName: String) : MeshRuntimeEvent
    data class ChatMessagesReceived(
        val count: Int,
        val authorName: String,
        val preview: String,
    ) : MeshRuntimeEvent
}

class MeshRuntime(
    context: Context,
    private val database: SyncDroidDatabase,
    private val identity: AndroidDeviceIdentity,
    private val groupId: String,
    private val groupName: String,
    private val rendezvousIntervalMinutes: Int = 3 * 60,
    private val scheduledDiscoveryEnabled: Boolean = true,
    private val rendezvousWindowSeconds: Long = 5 * 60,
    private val discoverImmediately: Boolean = false,
    private val appInForeground: StateFlow<Boolean>,
    private val updateCache: MeshUpdateCache? = null,
    private val onEvent: (MeshRuntimeEvent) -> Unit = {},
) : Closeable {
    private val appContext = context.applicationContext
    private val deviceIcons: DeviceIconBook = deviceIconBook(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activePeers = ConcurrentHashMap.newKeySet<String>()
    private val peerJobs = ConcurrentHashMap<String, Job>()
    private val peerEndpoints = ConcurrentHashMap<String, DiscoveredMeshPeer>()
    private val lastSessionAtMillis = ConcurrentHashMap<String, Long>()
    private val propagationSignals = Channel<PropagationSignal>(Channel.BUFFERED)
    private val sessionStateLock = Any()
    private val closeRequested = AtomicBoolean(false)
    private var acceptingDiscoveredSessions = false
    private var server: MeshPeerServer? = null
    private var discovery: MeshNsdDiscovery? = null

    suspend fun start() {
        check(server == null) { "Mesh runtime is already active" }
        val trusted = database.meshDao().trustedDevices(groupId)
        val tls = DeviceTlsContext.create(identity, trusted, allowUnknownPeer = true)
        val peerServer = MeshPeerServer(tls) { connection -> runSessionOnce(connection) }
        val port = peerServer.start()
        server = peerServer
        val client = MeshPeerClient(tls)
        scope.launch {
            var initialDiscoveryPending = discoverImmediately
            appInForeground.collectLatest { foreground ->
                if (shouldRunContinuousDiscovery(foreground, scheduledDiscoveryEnabled)) {
                    initialDiscoveryPending = false
                    onEvent(MeshRuntimeEvent.DiscoveryActive(windowEndsAtMillis = null))
                    runDiscoveryWindow(client, port, null)
                } else {
                    // Background discovery remains aligned to the configured rendezvous grid.
                    // A window is allowed to drain if it already started a sync.
                    if (initialDiscoveryPending) {
                        initialDiscoveryPending = false
                        onEvent(MeshRuntimeEvent.DiscoveryActive(System.currentTimeMillis() + rendezvousWindowSeconds * 1_000))
                        runDiscoveryWindow(client, port, rendezvousWindowSeconds * 1_000)
                    }
                    while (isActive) {
                        val now = ZonedDateTime.now()
                        val nextWindowAtMillis = nextRendezvousStart(now.toLocalDateTime(), rendezvousIntervalMinutes)
                            .atZone(now.zone)
                            .toInstant()
                            .toEpochMilli()
                        val delayMillis = (nextWindowAtMillis - System.currentTimeMillis()).coerceAtLeast(1)
                        onEvent(MeshRuntimeEvent.DiscoveryWaiting(nextWindowAtMillis))
                        delay(delayMillis)
                        onEvent(MeshRuntimeEvent.DiscoveryActive(System.currentTimeMillis() + rendezvousWindowSeconds * 1_000))
                        runDiscoveryWindow(client, port, rendezvousWindowSeconds * 1_000)
                    }
                }
            }
        }
    }

    private suspend fun runDiscoveryWindow(client: MeshPeerClient, port: Int, durationMillis: Long?) {
        val nsd = MeshNsdDiscovery(appContext, identity.deviceId)
        val lan = runCatching {
            // Sessions on this device always sync, so every connected device is also syncing.
            MeshLanDiscovery(identity.deviceId, groupId, linkReport = {
                activePeers.toSet().let { MeshLinkReport(connected = it, syncing = it) }
            }, iconAnnouncement = {
                deviceIcons.ownAnnouncement(groupId, identity.deviceId, identity::sign)
            }, onIconHeard = { heard -> scope.launch { acceptDeviceIcon(heard) } }).also { it.start(port) }
        }.getOrNull()
        val initialContacted = mutableSetOf<String>()
        val loggedLanPeerIds = mutableSetOf<String>()
        var latestPeers = emptyMap<String, DiscoveredMeshPeer>()
        synchronized(sessionStateLock) { acceptingDiscoveredSessions = true }
        discovery = nsd
        nsd.start(port)
        val collector = scope.launch {
            combine(nsd.peers, lan?.peers ?: flowOf(emptyMap())) { nsdPeers, lanPeers ->
                val fallbackPeers = lanPeers.mapValues { (_, peer) ->
                    DiscoveredMeshPeer(
                        peer.deviceId,
                        "LAN fallback",
                        peer.address,
                        peer.port,
                        peer.protocolMajor,
                        peer.lastSeenAtMillis,
                    )
                }
                mergeDiscoveredPeers(fallbackPeers, nsdPeers)
            }.collect { peers ->
                latestPeers = peers
                peers.forEach { (deviceId, peer) -> peerEndpoints[deviceId] = peer }
                peers.values.filter { it.serviceName == "LAN fallback" && loggedLanPeerIds.add(it.deviceId) }
                    .forEach { peer ->
                        Log.d(TAG, "LAN fallback discovered ${peer.deviceId.take(8)} at ${peer.address.hostAddress}:${peer.port}")
                    }
                delay(ROUTING_SETTLE_MILLIS)
                val removed = peerJobs.keys - peers.keys
                removed.forEach { id ->
                    if (id !in activePeers) peerJobs.remove(id)?.cancel()
                }
                val trustedIds = database.meshDao().trustedDevices(groupId)
                    .mapTo(mutableSetOf()) { it.deviceId }
                val eligible = peers.filterValues { it.protocolMajor == 2 && it.deviceId in trustedIds }
                onEvent(MeshRuntimeEvent.PresenceChanged(eligible.keys))
                val remainingFanout = (ROUTING_FANOUT - initialContacted.size).coerceAtLeast(0)
                val targets = initialMeshFanoutTargets(identity.deviceId, eligible.keys, ROUTING_FANOUT)
                    .filterNot(initialContacted::contains)
                    .take(remainingFanout)
                targets.forEach { deviceId ->
                    initialContacted += deviceId
                    launchPeerConnection(client, requireNotNull(eligible[deviceId]), retry = true)
                }
            }
        }
        val linkCollector = lan?.let { discovery ->
            scope.launch {
                // Reports repeat every second; pass one on only when what it says has changed.
                discovery.linkReports
                    .map { reports -> reports.values.map { it.copy(receivedAtMillis = 0L) }.sortedBy { it.deviceId } }
                    .distinctUntilChanged()
                    .collect { onEvent(MeshRuntimeEvent.LinksReported(it)) }
            }
        }
        val propagationWorker = scope.launch {
            for (signal in propagationSignals) {
                delay(PROPAGATION_COALESCE_MILLIS)
                val trustedIds = database.meshDao().trustedDevices(groupId)
                    .mapTo(mutableSetOf()) { it.deviceId }
                val available = latestPeers.filterValues {
                    it.protocolMajor == 2 && it.deviceId in trustedIds
                }
                val targets = propagationFanoutTargets(
                    localDeviceId = identity.deviceId,
                    sourceDeviceId = signal.sourcePeerId,
                    peers = available.keys.map { deviceId ->
                        MeshRouteCandidate(
                            deviceId = deviceId,
                            lastSessionAtMillis = lastSessionAtMillis[deviceId] ?: 0L,
                            active = deviceId in activePeers || peerJobs[deviceId]?.isActive == true,
                        )
                    },
                    maxFanout = signal.maxFanout,
                )
                targets.forEach { deviceId ->
                    available[deviceId]?.let { launchPeerConnection(client, it, retry = false) }
                }
            }
        }
        try {
            if (durationMillis == null) collector.join() else delay(durationMillis)
        } finally {
            // A timed window ending, or the app moving to the background, must not
            // tear down an established transfer. Keep NSD advertised until every
            // active session has drained, then atomically stop admitting new ones.
            withContext(NonCancellable) {
                awaitActiveSyncsBeforeDiscoveryShutdown()
                collector.cancelAndJoin()
                propagationWorker.cancelAndJoin()
                peerJobs.values.forEach(Job::cancel)
                peerJobs.clear()
                peerEndpoints.clear()
                onEvent(MeshRuntimeEvent.PresenceChanged(emptySet()))
                linkCollector?.cancelAndJoin()
                onEvent(MeshRuntimeEvent.LinksReported(emptyList()))
                lan?.close()
                nsd.close()
                if (discovery === nsd) discovery = null
            }
        }
    }

    /** Keeps an icon another trusted device signed, and tells the app so it redraws the map. */
    private suspend fun acceptDeviceIcon(heard: DeviceIconAnnouncement) {
        val record = database.meshDao().trustedDevices(groupId).firstOrNull { it.deviceId == heard.deviceId }
        val key = record?.let { runCatching { decodeEcPublicKeyBase64(it.publicKeyBase64) }.getOrNull() }
        if (deviceIcons.accept(heard, identity.deviceId, key)) onEvent(MeshRuntimeEvent.DeviceIconsChanged)
    }

    fun propagateMembershipChange(sourcePeerId: String) {
        propagationSignals.trySend(PropagationSignal(sourcePeerId))
    }

    fun propagateLocalChatChange(): Boolean = synchronized(sessionStateLock) {
        acceptingDiscoveredSessions
    }.also { active ->
        if (active) propagationSignals.trySend(PropagationSignal(identity.deviceId, Int.MAX_VALUE))
    }

    private fun launchPeerConnection(
        client: MeshPeerClient,
        peer: DiscoveredMeshPeer,
        retry: Boolean,
    ) {
        if (peer.deviceId in activePeers || peerJobs[peer.deviceId]?.isActive == true) return
        peerJobs[peer.deviceId] = scope.launch {
            val startedAtMillis = System.currentTimeMillis()
            var collisions = 0
            val failureKey = "connect:${peer.deviceId}"
            do {
                if (peer.deviceId in activePeers) break
                // A colliding session that won the race may already have synced with this peer.
                if ((lastSessionAtMillis[peer.deviceId] ?: 0L) >= startedAtMillis) break
                val endpoint = peerEndpoints[peer.deviceId] ?: peer
                var sessionStarted = false
                val attempt = runCatching {
                    client.connect(endpoint.address, endpoint.port).use { connection ->
                        StablePeerAuthenticator(database, identity, groupId).authenticate(connection)
                        require(connection.peer.deviceId == peer.deviceId) {
                            "NSD identity does not match mesh identity"
                        }
                        sessionStarted = true
                        SyncLog.clearRepeating(failureKey)
                        runSessionOnce(connection, outbound = true)
                    }
                }
                val busy = attempt.exceptionOrNull() is PeerSessionBusyException
                attempt.exceptionOrNull()?.let { error ->
                    if (busy) {
                        Log.d(TAG, "Peer ${peer.deviceId.take(8)} already has a session; retrying after collision backoff")
                    } else {
                        Log.w(TAG, "Could not connect to ${peer.deviceId.take(8)} at ${endpoint.address.hostAddress}:${endpoint.port}", error)
                        // A failed session is logged where it failed; this covers not reaching the peer at all.
                        if (!sessionStarted) {
                            SyncLog.warnRepeating(
                                failureKey,
                                "Could not connect to ${peerDisplayName(peer.deviceId)} at ${endpoint.address.hostAddress}:${endpoint.port}",
                                error,
                            )
                        }
                    }
                }
                val connected = attempt.isSuccess
                // A collision proves the peer is reachable, so retry it even for one-shot propagation.
                if (connected || (!retry && !busy)) break
                val retryDelay = if (busy) {
                    val base = if (identity.deviceId < peer.deviceId) LOWER_ID_COLLISION_RETRY_MILLIS
                    else HIGHER_ID_COLLISION_RETRY_MILLIS
                    // Back off while the peer keeps a stale slot open, e.g. queued behind another transfer.
                    val backoff = base shl collisions.coerceAtMost(MAX_COLLISION_BACKOFF_SHIFT)
                    collisions++
                    backoff.coerceAtMost(CONNECTION_RETRY_MILLIS)
                } else {
                    collisions = 0
                    CONNECTION_RETRY_MILLIS
                }
                delay(retryDelay)
            } while (isActive)
        }
    }

    private suspend fun awaitActiveSyncsBeforeDiscoveryShutdown() {
        while (true) {
            val keepDiscoveryActive = synchronized(sessionStateLock) {
                shouldKeepDiscoveryActiveWhileSyncing(activePeers.size, closeRequested.get()).also { keepActive ->
                    if (!keepActive) acceptingDiscoveredSessions = false
                }
            }
            if (!keepDiscoveryActive) return
            delay(ACTIVE_SYNC_DRAIN_POLL_MILLIS)
        }
    }

    /** Outbound connections are authenticated by the caller before their discovered identity is checked. */
    private suspend fun runSessionOnce(
        connection: AuthenticatedPeerConnection,
        outbound: Boolean = false,
    ) {
        if (!outbound) StablePeerAuthenticator(database, identity, groupId).authenticate(connection)
        val admitted = synchronized(sessionStateLock) {
            acceptingDiscoveredSessions && activePeers.add(connection.peer.deviceId)
        }
        if (!admitted) {
            connection.declineBusySession()
            // When both devices dial at once, the peer may reject the session this device kept,
            // so the dialler backs off and retries rather than assuming the other session syncs.
            if (outbound) throw PeerSessionBusyException()
            return
        }
        val peerName = peerDisplayName(connection.peer.deviceId)
        var filesSynced = false
        val startedAtNanos = System.nanoTime()
        fun elapsed() = "%.1f s".format(java.util.Locale.ROOT, (System.nanoTime() - startedAtNanos) / 1_000_000_000.0)
        try {
            SyncLog.info("Sync with $peerName started (${if (outbound) "this device connected" else "peer connected"})")
            val incomingTransferred = AtomicLong(0L)
            val incomingTotal = AtomicLong(0L)
            val currentRate = AtomicLong(0L)
            fun publishTransferProgress() {
                onEvent(MeshRuntimeEvent.TransferProgress(
                    connection.peer.deviceId,
                    peerName,
                    currentRate.get(),
                    incomingTransferred.get(),
                    incomingTotal.get(),
                ))
            }
            val rateSampler = TransferRateSampler { bytesPerSecond ->
                currentRate.set(bytesPerSecond)
                publishTransferProgress()
            }
            val session = MeshSyncSession(
                context = appContext,
                database = database,
                identity = identity,
                groupId = groupId,
                groupName = groupName,
                updateCache = updateCache,
                onFileTransfer = { file -> onEvent(MeshRuntimeEvent.FileTransferChanged(connection.peer.deviceId, file)) },
                onBytesTransferred = rateSampler::record,
                onIncomingTransferPlanned = { totalBytes ->
                    incomingTotal.set(totalBytes)
                    publishTransferProgress()
                },
                onIncomingBytesTransferred = { bytes ->
                    incomingTransferred.addAndGet(bytes)
                    publishTransferProgress()
                },
                // The app is told a sync has started only now. A peer that is busy declines here, and
                // this device then retries every few seconds; announcing each attempt made the Sync
                // screen flicker between "Sync in progress" and the last sync time until it got through.
                onPeerAnswered = { onEvent(MeshRuntimeEvent.SyncStarted(connection.peer.deviceId, peerName)) },
            )
            val result = session.runFiles(connection)
            lastSessionAtMillis[connection.peer.deviceId] = System.currentTimeMillis()
            if (result.appliedChangeCount > 0 || result.replicatedStateChanged) {
                propagationSignals.trySend(PropagationSignal(connection.peer.deviceId))
            }
            if (result.newChatMessages.isNotEmpty()) {
                val latest = result.newChatMessages.maxWith(
                    compareBy(MeshChatMessage::createdAtMillis, MeshChatMessage::messageId),
                )
                val authorName = database.meshDao().getDevice(groupId, latest.authorDeviceId)?.displayName
                    ?: latest.authorDeviceId.take(8)
                onEvent(MeshRuntimeEvent.ChatMessagesReceived(
                    count = result.newChatMessages.size,
                    authorName = authorName,
                    preview = latest.body,
                ))
            }
            val syncedFolders = database.syncDao().configuredBindings(identity.deviceId, groupId)
                .map(LocalFolderBindingEntity::folderId)
                .filterTo(mutableSetOf()) {
                    it !in result.storageBlockedFolderIds && database.syncDao().unresolvedConflictCount(it) == 0
                }
            onEvent(MeshRuntimeEvent.SyncCompleted(
                connection.peer.deviceId,
                peerName,
                syncedFolders,
                result.storageWarning,
            ))
            filesSynced = true
            SyncLog.info(
                "Sync with $peerName completed in ${elapsed()}: ${result.appliedChangeCount} changes applied" +
                    (result.storageWarning?.let { ", storage warning" } ?: "") +
                    (result.storageBlockedFolderIds.takeIf { it.isNotEmpty() }?.let { ", ${it.size} folders blocked by storage" } ?: ""),
            )
            session.exchangeUpdates(connection)
        } catch (error: PeerSessionBusyException) {
            Log.d(TAG, "Concurrent session with $peerName was superseded")
            SyncLog.info(
                if (error is SyncPausedForFileActionException) {
                    "Sync with $peerName paused after ${elapsed()} so a file change made in the app could be saved; it will be retried"
                } else {
                    "Sync with $peerName stepped aside after ${elapsed()}: another session with it is running or it is busy"
                },
            )
            onEvent(MeshRuntimeEvent.SyncInterrupted(connection.peer.deviceId, peerName))
            throw error
        } catch (error: CancellationException) {
            if (!filesSynced) {
                SyncLog.warn("Sync with $peerName interrupted after ${elapsed()}: background sync stopped before it finished")
                onEvent(MeshRuntimeEvent.SyncInterrupted(connection.peer.deviceId, peerName))
            }
            throw error
        } catch (error: Throwable) {
            if (filesSynced) {
                // Files are already in sync; only the optional update exchange that follows ended early.
                Log.w(TAG, "Update exchange with $peerName ended early", error)
                SyncLog.warn("Update exchange with $peerName ended early after ${elapsed()}", error)
            } else {
                Log.e(TAG, "Mesh sync with $peerName failed", error)
                SyncLog.error("Sync with $peerName failed after ${elapsed()}", error)
                onEvent(MeshRuntimeEvent.SyncFailed(
                    connection.peer.deviceId,
                    peerName,
                    error.message ?: "Unknown sync error",
                ))
            }
            throw error
        } finally {
            synchronized(sessionStateLock) { activePeers.remove(connection.peer.deviceId) }
        }
    }

    private suspend fun peerDisplayName(deviceId: String): String =
        database.meshDao().getDevice(groupId, deviceId)?.displayName ?: deviceId.take(8)

    override fun close() {
        closeRequested.set(true)
        synchronized(sessionStateLock) { acceptingDiscoveredSessions = false }
        discovery?.close()
        server?.close()
        peerJobs.values.forEach(Job::cancel)
        peerJobs.clear()
        peerEndpoints.clear()
        discovery = null
        server = null
        scope.cancel()
    }

    private companion object {
        const val ACTIVE_SYNC_DRAIN_POLL_MILLIS = 100L
        const val CONNECTION_RETRY_MILLIS = 5_000L
        const val LOWER_ID_COLLISION_RETRY_MILLIS = 150L
        const val HIGHER_ID_COLLISION_RETRY_MILLIS = 750L
        const val MAX_COLLISION_BACKOFF_SHIFT = 5
        const val PROPAGATION_COALESCE_MILLIS = 300L
        const val ROUTING_SETTLE_MILLIS = 750L
        const val ROUTING_FANOUT = 2
        const val TAG = "SyncDroidMesh"
    }
}

private data class PropagationSignal(
    val sourcePeerId: String,
    val maxFanout: Int = 2,
)

private fun mergeDiscoveredPeers(
    fallback: Map<String, DiscoveredMeshPeer>,
    nsd: Map<String, DiscoveredMeshPeer>,
): Map<String, DiscoveredMeshPeer> = (fallback.keys + nsd.keys).associateWith { deviceId ->
    listOfNotNull(fallback[deviceId], nsd[deviceId]).maxBy(DiscoveredMeshPeer::lastSeenAtMillis)
}

internal fun shouldRunContinuousDiscovery(appInForeground: Boolean, scheduledDiscoveryEnabled: Boolean): Boolean =
    appInForeground || !scheduledDiscoveryEnabled

internal fun shouldKeepDiscoveryActiveWhileSyncing(activeSyncCount: Int, runtimeClosing: Boolean): Boolean =
    activeSyncCount > 0 && !runtimeClosing
