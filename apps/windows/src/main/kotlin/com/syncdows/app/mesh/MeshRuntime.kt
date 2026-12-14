package com.syncdows.app.mesh

import com.syncdroid.shared.diagnostics.SyncLog
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.Flow
import com.syncdroid.shared.sync.FolderTransferEntry
import com.syncdroid.shared.sync.RecentFileTransfer
import kotlinx.coroutines.flow.update
import com.syncdroid.shared.sync.formatTransferRate
import com.syncdroid.shared.sync.LiveFileTransfer
import com.syncdroid.shared.sync.LocalWorkPulse
import com.syncdroid.shared.sync.WorkStop
import com.syncdroid.shared.protocol.PairingCompletionMessage
import com.syncdroid.shared.sync.MeshRouteCandidate
import com.syncdroid.shared.sync.initialMeshFanoutTargets
import com.syncdroid.shared.sync.propagationFanoutTargets
import com.syncdroid.shared.update.MeshUpdateCache
import com.syncdroid.shared.discovery.DeviceIconBook
import com.syncdroid.shared.discovery.MeshLanDiscovery
import com.syncdroid.shared.discovery.MeshLinkReport
import com.syncdroid.shared.protocol.DeviceIconAnnouncement
import com.syncdroid.shared.discovery.ReportedMeshLinks
import com.syncdroid.shared.discovery.meshPeerLinks
import com.syncdroid.shared.cloud.CloudProvider
import com.syncdroid.shared.cloud.CloudSyncTrigger
import com.syncdroid.shared.cloud.PairingFolderKeyCrypto
import com.syncdows.app.model.MeshPeer
import com.syncdows.app.platform.AppPreferences
import com.syncdows.app.platform.WindowsWifi
import java.io.Closeable
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.file.Path
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout

data class VisiblePairingOffer(val code: String, val expiresAtMillis: Long)

data class MeshRuntimeState(
    val localDeviceId: String = "",
    val profile: MeshProfile? = null,
    val peers: List<MeshPeer> = emptyList(),
    /** The map icon this device picked, or null for its initials. */
    val deviceIcon: String? = null,
    val folders: List<MeshFolder> = emptyList(),
    val chatMessages: List<MeshChatMessage> = emptyList(),
    val fileHistory: List<FileHistoryEvent> = emptyList(),
    val conflicts: List<FileConflictReview> = emptyList(),
    val syncExceptions: List<SyncExceptionState> = emptyList(),
    val currentWifiName: String? = null,
    val registeredWifiNames: Set<String> = emptySet(),
    val cloudAccounts: List<CloudAccountStatus> = emptyList(),
    val status: String = "Ready to connect",
    val pairingOffer: VisiblePairingOffer? = null,
    val busy: Boolean = false,
    val attemptsRemaining: Int = 5,
    val error: String? = null,
)

class MeshRuntime(
    private val preferences: AppPreferences,
    private val deviceName: () -> String,
    private val store: MeshStore = MeshStore(),
    private val identity: WindowsDeviceIdentity = WindowsDeviceIdentity(),
    private val updateCache: MeshUpdateCache? = null,
    initiallyForeground: Boolean = true,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lanDiscovery = PairingLanDiscovery(identity.deviceId)
    private val bonjour = BonjourDiscovery(identity.deviceId)
    private val lanMeshPeers = MutableStateFlow<Map<String, DiscoveredPeer>>(emptyMap())
    /** What the other devices report about their own sessions, for drawing the whole mesh. */
    private val lanLinkReports = MutableStateFlow<Map<String, ReportedMeshLinks>>(emptyMap())
    /** This device's map icon and the ones other devices picked; the window and the worker share it. */
    private val deviceIcons = DeviceIconBook({ preferences.deviceIcons }, { preferences.deviceIcons = it })
    private val mutableState = MutableStateFlow(MeshRuntimeState(deviceIcon = deviceIcons.ownIcon()))
    val state: StateFlow<MeshRuntimeState> = mutableState.asStateFlow()
    private val mutableFileTransfers = MutableStateFlow<Map<String, LiveFileTransfer>>(emptyMap())
    val fileTransfers = mutableFileTransfers.asStateFlow()
    private var pairingServer: MeshPeerServer? = null
    private var meshServer: MeshPeerServer? = null
    private var meshLanDiscovery: MeshLanDiscovery? = null
    private var meshLanCollector: Job? = null
    private var meshPort: Int? = null
    private val activeSessions = ConcurrentHashMap.newKeySet<String>()
    private val sessionProgress = ConcurrentHashMap<String, Float>()

    /**
     * Peers whose session is under way: the peer has answered and files are being compared or moved.
     * [activeSessions] also holds sessions that are only open, which the peer may still decline as
     * busy; showing those as syncing made the peer's ring and the Sync now button flash.
     */
    private val syncingPeers = ConcurrentHashMap.newKeySet<String>()
    private val automaticallyContactedPeers = ConcurrentHashMap.newKeySet<String>()

    /** How often in a row an automatic connection to a peer has failed, and what was last shown for it. */
    private val connectionBackoff = ConnectionBackoff()
    private val reportedFailures = ConcurrentHashMap<String, String>()

    /** When each online peer was last heard from. Kept here so an announcement costs no database write. */
    private val lastHeardAtMillis = ConcurrentHashMap<String, Long>()
    private val lastSessionAtMillis = ConcurrentHashMap<String, Long>()
    private val retiredPeerServers = ConcurrentHashMap.newKeySet<MeshPeerServer>()
    private val connectionJobs = ConcurrentHashMap<String, Job>()
    private val stableConnections = ConcurrentHashMap.newKeySet<AuthenticatedPeerConnection>()
    private val outboundSockets = PeerSocketTracker()
    private val syncMutex = Mutex()

    /** The sync holding [syncMutex], if one is, so a file action can stop it. */
    @Volatile
    private var runningSync: RunningSync? = null
    private val fileHistory = FileHistoryRepository(store, identity.deviceId)
    private val chatAttachments = ChatAttachmentStore(store)
    private val cloud = DesktopCloudSync(preferences, store, identity, syncMutex,
        automaticAllowed = { backgroundWifiAllowed(WindowsWifi.currentSsid()) }) { cloudStatus ->
        mutableState.value = mutableState.value.copy(status = cloudStatus, busy = false)
    }
    private var expiryJob: Job? = null
    private var backgroundScheduleJob: Job? = null
    private var discoveryRetryJob: Job? = null
    private val closeStarted = AtomicBoolean(false)
    @Volatile private var windowForeground = initiallyForeground
    @Volatile private var discoveryActive = initiallyForeground
    @Volatile private var closing = false

    init {
        fileHistory.cleanupExpired()
        refresh("Ready to connect")
        store.profile()?.let(::startMeshNetworking)
        scope.launch { setDiscoveryActive(initiallyForeground) }
        scope.launch {
            combine(bonjour.peers, lanMeshPeers) { peers, fallback ->
                mergeDiscoveredPeers(fallback, peers).also { merged ->
                    merged.forEach { (deviceId, peer) -> lastHeardAtMillis[deviceId] = peer.lastSeenAtMillis }
                }
            }
                // Every announcement carries a new "last seen" time, and with a few devices online
                // several arrive each second. Reacting to each one reloaded the whole screen from the
                // database, looked up the Wi-Fi name and cleared any error on show, and could keep
                // restarting the settle delay below so that the peers were never dialled.
                .whenPeersComeOrGo()
                .collectLatest { peers ->
                    // A device that has just appeared or moved is worth trying straight away.
                    connectionBackoff.clear()
                    refreshPeers(peers)
                    if (!discoveryActive) return@collectLatest
                    delay(ROUTING_SETTLE_MILLIS)
                    val profile = store.profile() ?: return@collectLatest
                    connectToAvailablePeers(profile, peers.values, initiatorOrdering = true)
                }
        }
        scope.launch {
            // Every device repeats its report each second. Re-applying the links each time, and
            // only writing when they differ, also repairs a peer list that another writer replaced
            // with an older copy.
            lanLinkReports.collect { reports ->
                mutableState.update { state ->
                    val links = peerLinks(reports, state.peers.map(MeshPeer::deviceId))
                    val peers = state.peers.map { it.copy(links = links[it.deviceId].orEmpty()) }
                    if (peers == state.peers) state else state.copy(peers = peers)
                }
            }
        }
        scope.launch {
            // A peer that could not be reached, or was busy, is tried again here.
            while (isActive) {
                delay(CONNECTION_RETRY_MILLIS)
                if (!discoveryActive) continue
                val peers = discoveredPeers()
                if (peers.isEmpty()) continue
                val profile = store.profile() ?: continue
                connectToAvailablePeers(profile, peers.values, initiatorOrdering = true)
            }
        }
        scope.launch {
            // Folders, chat and history change while a sync or cloud run is under way, and once more
            // as it ends. Nothing needs reloading while this device is idle.
            var wasWorking = false
            while (isActive) {
                delay(LIVE_REFRESH_MILLIS)
                val working = activeSessions.isNotEmpty() || syncMutex.isLocked
                if (working || wasWorking) runCatching { refreshSyncedData() }
                wasWorking = working
            }
        }
        scope.launch {
            while (isActive) {
                val current = WindowsWifi.currentSsid()
                mutableState.value = mutableState.value.copy(
                    currentWifiName = current,
                    registeredWifiNames = preferences.registeredWifiNames,
                )
                delay(if (windowForeground) FOREGROUND_WIFI_POLL_MILLIS else BACKGROUND_WIFI_POLL_MILLIS)
            }
        }
        scope.launch {
            while (isActive && !closing) {
                if ((windowForeground || preferences.alwaysOnDiscovery) && backgroundWifiAllowed(WindowsWifi.currentSsid())) {
                    runCatching { cloud.sync(CloudSyncTrigger.SCHEDULED_WINDOW) }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else report(it) }
                }
                delay(60_000)
            }
        }
        if (!windowForeground) restartBackgroundSchedule()
    }

    fun setWindowForeground(foreground: Boolean) {
        if (windowForeground == foreground) return
        windowForeground = foreground
        if (foreground) {
            backgroundScheduleJob?.cancel()
            backgroundScheduleJob = null
            scope.launch {
                setDiscoveryActive(true)
                val profile = store.profile()
                refresh(if (profile == null) "Ready to connect" else "Discovery active while SyncDows is open")
                if (profile != null) connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
            }
        } else {
            restartBackgroundSchedule()
        }
    }

    fun discoveryScheduleChanged() {
        if (!windowForeground) restartBackgroundSchedule()
    }

    /** Stops accepting new work, then preserves any authenticated transfer until it completes. */
    suspend fun closeAfterActiveTransfers() {
        windowForeground = false
        setDiscoveryActive(false)
        // Cloud runs use their own mutex. Finish them before cancelling their scheduling job.
        cloud.stopAndDrain()
        backgroundScheduleJob?.cancel()
        backgroundScheduleJob = null
        setDiscoveryActive(false)
        connectionJobs.toMap()
            .filterKeys { it !in activeSessions }
            .values
            .forEach(Job::cancel)
        while (activeSessions.isNotEmpty() || syncMutex.isLocked) {
            closeStalledPeerConnections()
            delay(500)
        }
        close()
    }

    fun registerCurrentWifi() {
        val current = WindowsWifi.currentSsid() ?: mutableState.value.currentWifiName
        if (current.isNullOrBlank()) {
            report(IllegalStateException("Connect this PC to Wi-Fi before adding the network"))
            return
        }
        preferences.registeredWifiNames = preferences.registeredWifiNames + current
        mutableState.value = mutableState.value.copy(
            currentWifiName = current,
            registeredWifiNames = preferences.registeredWifiNames,
            error = null,
        )
        discoveryScheduleChanged()
    }

    fun removeRegisteredWifi(name: String) {
        preferences.registeredWifiNames = preferences.registeredWifiNames - name
        mutableState.value = mutableState.value.copy(
            registeredWifiNames = preferences.registeredWifiNames,
            error = null,
        )
        discoveryScheduleChanged()
    }

    fun createMesh(groupName: String) = scope.launch {
        updateBusy("Creating encrypted mesh identity…")
        runCatching { store.createMesh(groupName, deviceName(), identity) }
            .onSuccess {
                startMeshNetworking(it)
                refresh("Mesh ready · add another device when you’re ready")
            }
            .onFailure(::report)
    }

    fun createPairingOffer() = scope.launch {
        val profile = store.profile()
        if (profile == null) {
            report(IllegalStateException("Start a mesh before adding another device"))
            return@launch
        }
        updateBusy("Opening a secure pairing offer…")
        runCatching {
            stopPairingOffer()
            val offer = PairingCodeOffer.create()
            val attempts = AtomicInteger(0)
            val server = MeshPeerServer(DeviceTlsContext(identity, allowUnknownPeer = true)) { connection ->
                require(!offer.expired() && attempts.incrementAndGet() <= 5) { "Pairing offer expired" }
                val handshake = PairingHandshake(
                    PairingRole.Inviter,
                    offer.invitationId,
                    offer.code,
                    PairingIdentity.from(identity, deviceName()),
                )
                val result = PairingConnectionProtocol(connection, handshake).run()
                completeInvitation(profile, connection, result)
            }
            val port = server.start()
            pairingServer = server
            lanDiscovery.advertise(port, offer.invitationId)
            bonjour.advertisePairing(port, offer.invitationId)
            mutableState.value = mutableState.value.copy(
                status = "Pairing code ready",
                pairingOffer = VisiblePairingOffer(offer.code, offer.expiresAtMillis),
                busy = false,
                error = null,
            )
            expiryJob = scope.launch {
                delay((offer.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0))
                stopPairingOffer()
                refresh("Pairing code expired")
            }
        }.onFailure(::report)
    }

    fun joinMesh(code: String) = scope.launch {
        if (!code.matches(Regex("\\d{6}"))) {
            report(IllegalArgumentException("Enter all six digits")); return@launch
        }
        val limiter = preferences.pairingAttemptState().normalized()
        if (limiter.locked) {
            mutableState.value = mutableState.value.copy(
                attemptsRemaining = 0,
                error = "0 attempts remaining.",
            )
            return@launch
        }
        updateBusy("Searching this Wi-Fi for a matching pairing offer…")
        runCatching {
            val offers = withTimeout(12_000) {
                while (isActive) {
                    val found = (bonjour.pairingOffers.value + lanDiscovery.offers.value).values.distinctBy {
                        Triple(it.invitationId, it.address.hostAddress, it.port)
                    }
                    if (found.isNotEmpty()) return@withTimeout found
                    delay(150)
                }
                emptyList()
            }
            var lastError: Throwable? = null
            for (offer in offers) {
                val result = runCatching { withTimeout(35_000) { joinOffer(offer, code) } }
                if (result.isSuccess) {
                    preferences.clearPairingAttempts()
                    store.profile()?.let(::startMeshNetworking)
                    refresh("Joined ${store.profile()?.groupName.orEmpty()}")
                    return@launch
                }
                lastError = result.exceptionOrNull()
            }
            throw IllegalArgumentException("The code did not match a nearby pairing offer", lastError)
        }.onFailure {
            val next = preferences.recordPairingFailure()
            mutableState.value = mutableState.value.copy(
                busy = false,
                attemptsRemaining = next.attemptsRemaining,
                error = "${next.attemptsRemaining} attempts remaining.",
            )
        }
    }

    fun dismissError() { mutableState.value = mutableState.value.copy(error = null) }

    fun renameDevice(newName: String) = scope.launch {
        val cleanName = newName.trim()
        if (cleanName.isEmpty() || cleanName.length > 64) {
            report(IllegalArgumentException("Enter a device name up to 64 characters"))
            return@launch
        }
        preferences.deviceName = cleanName
        val profile = store.profile()
        if (profile == null) {
            refresh("Device name updated")
            return@launch
        }
        runCatching {
            val events = store.membershipEvents(profile.groupId)
            val event = MembershipEvent.createUpdateDeviceName(
                profile.groupId,
                cleanName,
                identity.publicKey,
                identity,
                events.map(MembershipEvent::eventId),
                events.fold(VersionVector()) { version, item -> version.merge(item.version) }.increment(identity.deviceId),
            )
            store.applyMembership(profile.groupName, event)
            refresh("Device name updated across the mesh")
            connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
        }.onFailure(::report)
    }

    /** Picks the icon this device shows on every device's map; null goes back to initials. */
    fun setDeviceIcon(icon: String?) = scope.launch {
        runCatching {
            deviceIcons.setOwnIcon(icon)
            mutableState.update { it.copy(deviceIcon = deviceIcons.ownIcon()) }
        }.onFailure(::report)
    }

    /** Keeps an icon another trusted device signed, and redraws the map if any changed. */
    private fun acceptDeviceIcon(profile: MeshProfile, heard: DeviceIconAnnouncement) {
        val record = store.devices(profile.groupId).firstOrNull { it.trusted && it.deviceId == heard.deviceId }
        val key = record?.let { runCatching { decodePublicKey(it.identityPublicKeyBase64) }.getOrNull() }
        if (deviceIcons.accept(heard, identity.deviceId, key)) refreshPeers(discoveredPeers())
    }

    fun removeDevice(deviceId: String) = scope.launch {
        val profile = store.profile() ?: return@launch
        val target = store.devices(profile.groupId).firstOrNull { it.deviceId == deviceId && it.trusted }
        if (target == null || target.deviceId == identity.deviceId) {
            report(IllegalArgumentException("This mesh device is no longer available"))
            return@launch
        }
        updateBusy("Removing ${target.displayName} from the mesh…")
        runCatching {
            val events = store.membershipEvents(profile.groupId)
            val event = MembershipEvent.createRemoveDevice(
                profile.groupId,
                target.displayName,
                decodePublicKey(target.identityPublicKeyBase64),
                identity,
                events.map(MembershipEvent::eventId),
                events.fold(VersionVector()) { version, item -> version.merge(item.version) }.increment(identity.deviceId),
            )
            store.applyMembership(profile.groupName, event)
            connectionJobs.remove(deviceId)?.cancel()
            refresh("${target.displayName} removed from the mesh")
            connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
        }.onFailure(::report)
    }

    fun leaveMesh() = scope.launch {
        val profile = store.profile() ?: return@launch
        val trusted = store.devices(profile.groupId).filter { it.trusted && it.deviceId != identity.deviceId }
        val peer = discoveredPeers().values.firstOrNull { discovered ->
            trusted.any { it.deviceId == discovered.deviceId }
        }
        if (peer == null) {
            report(IllegalStateException("Bring another trusted mesh device online before leaving so the signed removal can be delivered"))
            return@launch
        }
        updateBusy("Leaving ${profile.groupName}…")
        runCatching {
            val events = store.membershipEvents(profile.groupId)
            val removal = MembershipEvent.createRemoveDevice(
                profile.groupId,
                deviceName(),
                identity.publicKey,
                identity,
                events.map(MembershipEvent::eventId),
                events.fold(VersionVector()) { version, item -> version.merge(item.version) }.increment(identity.deviceId),
            )
            MeshPeerClient(DeviceTlsContext(identity, allowUnknownPeer = true))
                .connect(peer.address, peer.port)
                .use { connection ->
                    val remoteId = StablePeerAuthenticator(store, identity, profile.groupId).authenticate(connection)
                    store.applyMembership(profile.groupName, removal)
                    MeshFileSyncSession(store, identity, profile, updateCache).run(connection, remoteId)
                }
            stopMeshNetworking()
            store.clearMesh()
            refresh("Ready to connect")
        }.onFailure { error ->
            val selfStillTrusted = runCatching {
                store.devices(profile.groupId).any { it.deviceId == identity.deviceId && it.trusted }
            }.getOrDefault(false)
            if (selfStillTrusted) {
                report(error)
            } else {
                stopMeshNetworking()
                store.clearMesh()
                refresh("Ready to connect")
                mutableState.value = mutableState.value.copy(
                    error = "SyncDows left locally, but another device may still list this PC until an administrator removes it.",
                )
            }
        }
    }

    fun configureFolder(folderId: String, localPath: Path) = scope.launch {
        runCatching {
            store.configureFolder(folderId, identity.deviceId, localPath)
            refresh("Folder configured")
            store.profile()?.let { connectToAvailablePeers(it, discoveredPeers().values, initiatorOrdering = false) }
        }.onFailure(::report)
    }

    fun createFolder(
        displayName: String,
        localPath: Path,
        includePatterns: List<String>,
        excludePatterns: List<String>,
    ) = scope.launch {
        val profile = store.profile()
        if (profile == null) {
            report(IllegalStateException("Start or join a mesh before adding a folder"))
            return@launch
        }
        updateBusy("Adding folder to the mesh…")
        runCatching {
            require(java.nio.file.Files.isDirectory(localPath)) { "Choose an available local folder" }
            val announcement = FolderAnnouncement.create(
                profile.groupId,
                displayName,
                includePatterns,
                excludePatterns,
                identity,
            )
            check(store.applyFolder(announcement)) { "This folder is already in the mesh" }
            store.configureFolder(announcement.folderId, identity.deviceId, localPath)
            FileSyncEngine(store, identity, profile).scanConfiguredFolders()
            refresh("Folder added · ready to sync")
            connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
        }.onFailure(::report)
    }

    fun syncNow() = scope.launch {
        val profile = store.profile() ?: return@launch
        updateBusy("Looking for trusted devices…")
        // Asking again by hand is a reason to be told again about a device that is still failing.
        reportedFailures.clear()
        runCatching { cloud.sync(CloudSyncTrigger.MANUAL) }.onFailure(::report)
        val discovered = discoveredPeers()
        connectToAvailablePeers(profile, discovered.values, initiatorOrdering = false)
        if (discovered.isEmpty()) refresh("No trusted devices are currently online")
        // From here each device's own ring shows whether it is syncing. A device that is busy or
        // out of reach starts no session, so nothing else would ever clear this.
        else mutableState.update { it.copy(busy = false) }
    }

    fun syncCloudNow() = scope.launch {
        updateBusy("Syncing cloud files…")
        runCatching { cloud.sync(CloudSyncTrigger.MANUAL) }
            .onSuccess { result -> refresh("Cloud sync finished · ${result.uploadedFiles} up, ${result.downloadedFiles} down, ${result.conflicts} conflicts") }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else report(it) }
    }

    fun connectCloud(provider: CloudProvider) = scope.launch {
        updateBusy("Connecting ${provider.displayName}…")
        runCatching { cloud.connect(provider) }
            .onSuccess { refresh("${provider.displayName} connected") }
            .onFailure(::report)
    }

    fun disconnectCloud(provider: CloudProvider) {
        cloud.disconnect(provider)
        refresh("${provider.displayName} disconnected")
    }

    fun sendChat(body: String) = scope.launch {
        val profile = store.profile()
        if (profile == null) {
            report(IllegalStateException("Join a mesh before sending a message"))
            return@launch
        }
        runCatching {
            val message = MeshChatMessage.create(profile.groupId, body, identity)
            check(store.applyChat(message)) { "This message is already in the mesh" }
            refresh("Message ready to sync")
            connectToAvailablePeers(
                profile,
                discoveredPeers().values,
                initiatorOrdering = false,
                maxFanout = Int.MAX_VALUE,
            )
        }.onFailure(::report)
    }

    fun sendChatAttachment(source: Path, body: String = "") =
        sendChatAttachments(listOf(source), body)

    fun sendChatAttachments(sources: List<Path>, body: String = "") = scope.launch {
        val profile = store.profile()
        if (profile == null) {
            report(IllegalStateException("Join a mesh before sending an attachment"))
            return@launch
        }
        val files = sources.map(Path::toAbsolutePath).map(Path::normalize).distinct()
        if (files.isEmpty()) return@launch
        updateBusy("Preparing attachment…")
        val errors = mutableListOf<Throwable>()
        var preparedCount = 0
        files.forEachIndexed { index, source ->
            runCatching {
                val createdAtMillis = System.currentTimeMillis() + index
                val attachment = chatAttachments.describe(source, createdAtMillis)
                val message = MeshChatMessage.create(profile.groupId, body, identity, createdAtMillis, attachment)
                chatAttachments.import(message, source)
                check(store.applyChat(message)) { "This attachment is already in the mesh" }
                preparedCount++
            }.onFailure(errors::add)
        }
        if (preparedCount > 0) {
            refresh(if (preparedCount == 1) "Attachment ready to sync" else "$preparedCount attachments ready to sync")
            connectToAvailablePeers(
                profile, discoveredPeers().values, initiatorOrdering = false, maxFanout = Int.MAX_VALUE,
            )
        }
        errors.firstOrNull()?.let(::report)
    }

    fun chatAttachmentPath(messageId: String): Path? {
        val profile = store.profile() ?: return null
        val message = store.chatMessage(profile.groupId, messageId) ?: return null
        return chatAttachments.localPath(message)
    }

    fun recentTransfers(folderId: String) = combine(
        store.transferHistoryRevision,
        state.map { it.fileHistory }.distinctUntilChanged(),
    ) { _, _ ->
        store.recentTransfers(folderId).map { transfer ->
            val current = store.fileVersion(folderId, transfer.path)
            FolderTransferEntry(transfer, current != null && !current.deleted &&
                current.contentSha256 == transfer.contentSha256 &&
                !store.localActiveSyncException(folderId, transfer.path, identity.deviceId))
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.IO)

    suspend fun removeTransferredCopy(transfer: RecentFileTransfer) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        aheadOfSync {
            val engine = FileSyncEngine(store, identity, requireNotNull(store.profile()))
            engine.deleteFromThisDevice(transfer.folderId, transfer.path, transfer.contentSha256)
            refresh("File removed from this device")
        }
    }

    suspend fun filesForManagement(folderId: String): List<ManagedFile> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        aheadOfSync { FileSyncEngine(store, identity, requireNotNull(store.profile())).managedFiles(folderId) }
    }

    suspend fun restoreManagedFile(folderId: String, relativePath: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        aheadOfSync {
            FileSyncEngine(store, identity, requireNotNull(store.profile())).allowFileSyncAgain(folderId, relativePath)
            refresh("File can download again on the next sync")
        }
    }

    suspend fun setKeepOtherCopiesOnLocalDelete(folderId: String, keep: Boolean) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        aheadOfSync {
            store.setKeepOtherCopiesOnLocalDelete(folderId, identity.deviceId, keep)
            refresh(if (keep) "Files deleted outside the app stay on other devices" else "Files deleted outside the app are deleted on every device")
        }
    }

    suspend fun deleteManagedFile(folderId: String, relativePath: String, allDevices: Boolean) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        aheadOfSync {
            val engine = FileSyncEngine(store, identity, requireNotNull(store.profile()))
            if (allDevices) engine.deleteFromAllDevices(folderId, listOf(relativePath))
            else engine.deleteFromThisDevice(folderId, relativePath)
            refresh(if (allDevices) "Deletion saved · applies on the next sync" else "File removed from this device · other copies are kept")
        }
    }

    suspend fun deleteFilesFromAllDevices(folderId: String, paths: List<String>) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        aheadOfSync {
            val profile = requireNotNull(store.profile())
            FileSyncEngine(store, identity, profile).deleteFromAllDevices(folderId, paths)
            refresh("Deletion saved · other devices will apply it on their next sync")
        }
    }

    fun recoverFile(eventId: String) = scope.launch {
        val profile = store.profile() ?: return@launch
        updateBusy("Recovering file…")
        runCatching {
            aheadOfSync {
                val path = fileHistory.recover(eventId, profile)
                store.historyEvent(eventId)?.folderId?.let { folderId ->
                    if (store.localActiveSyncException(folderId, path, identity.deviceId)) {
                        store.recordSyncException(folderId, path, active = false, signer = identity)
                    }
                }
                FileSyncEngine(store, identity, profile).scanConfiguredFolders(recordHistory = false)
            }
            refresh("File recovered · ready to sync")
            connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
        }.onFailure(::report)
    }

    fun undoSyncException(folderId: String, relativePath: String) = scope.launch {
        val profile = store.profile() ?: return@launch
        updateBusy("Restoring $relativePath to synchronization…")
        runCatching {
            aheadOfSync {
                val root = FileSyncEngine(store, identity, profile).configuredRoot(folderId)
                if (root != null && !java.nio.file.Files.exists(root.resolve(relativePath))) {
                    store.resetExcludedFile(folderId, relativePath, identity.deviceId)
                }
                store.recordSyncException(folderId, relativePath, active = false, signer = identity)
            }
            refresh("Exception removed · file can sync again")
            connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
        }.onFailure(::report)
    }

    fun keepLocalConflict(conflictId: String) = scope.launch {
        val profile = store.profile() ?: return@launch
        updateBusy("Resolving conflict with this PC's copy…")
        runCatching {
            store.resolveConflictKeepLocal(conflictId, identity.deviceId)
            refresh("Conflict resolved · local copy kept")
            connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
        }.onFailure(::report)
    }

    fun keepRemoteConflict(conflictId: String) = queueConflictResolution(
        conflictId,
        ConflictResolutionAction.KEEP_REMOTE,
    )

    fun keepBothConflict(conflictId: String) = queueConflictResolution(
        conflictId,
        ConflictResolutionAction.KEEP_BOTH,
    )

    private fun queueConflictResolution(conflictId: String, action: ConflictResolutionAction) = scope.launch {
        val profile = store.profile() ?: return@launch
        runCatching {
            val target = store.queueConflictResolution(conflictId, action, identity.deviceId)
            refresh(
                if (action == ConflictResolutionAction.KEEP_BOTH) {
                    "Conflict resolution queued · remote copy will be saved as $target"
                } else {
                    "Conflict resolution queued · waiting for the source device"
                },
            )
            connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
        }.onFailure(::report)
    }

    fun declineFolder(folderId: String) = scope.launch {
        runCatching {
            store.declineFolder(folderId, identity.deviceId)
            refresh("Folder declined on this PC")
        }.onFailure(::report)
    }

    private suspend fun completeInvitation(
        profile: MeshProfile,
        connection: AuthenticatedPeerConnection,
        pairing: PairingResult,
    ) {
        val parents = store.membershipEvents(profile.groupId)
        val version = parents.fold(VersionVector()) { merged, event -> merged.merge(event.version) }.increment(identity.deviceId)
        val add = MembershipEvent.createAddDevice(
            profile.groupId,
            pairing.remoteIdentity.displayName,
            pairing.remoteIdentity.decodePublicKey(),
            identity,
            parents.map { it.eventId },
            version,
        )
        store.applyMembership(profile.groupName, add)
        store.recordTlsKey(profile.groupId, pairing.remoteIdentity.deviceId, connection.peerTlsIdentity.publicKeySpki)
        connection.send(
            PairingCompletionCodec.encode(
                PairingCompletionMessage.Complete(
                    profile.groupId,
                    profile.groupName,
                    MeshWireCodec.encode(store.exportBundle()),
                    cloud.pairingKeys(profile).map { PairingFolderKeyCrypto.wrap(it, pairing.sessionKey) },
                ),
            ),
        )
        require(PairingCompletionCodec.decode(connection.receive()) == PairingCompletionMessage.Ack)
        stopPairingOffer()
        refresh("Paired with ${pairing.remoteIdentity.displayName}")
        connectToAvailablePeers(
            profile,
            discoveredPeers().values,
            initiatorOrdering = false,
            sourcePeerId = pairing.remoteIdentity.deviceId,
        )
    }

    private suspend fun joinOffer(offer: PairingOffer, code: String) {
        MeshPeerClient(DeviceTlsContext(identity, allowUnknownPeer = true)).connect(offer.address, offer.port).use { connection ->
            val handshake = PairingHandshake(
                PairingRole.Joiner,
                offer.invitationId,
                code,
                PairingIdentity.from(identity, deviceName()),
            )
            val result = PairingConnectionProtocol(connection, handshake).run()
            require(result.remoteIdentity.deviceId == offer.deviceId) { "Pairing identity differs from discovery" }
            val completion = PairingCompletionCodec.decode(connection.receive()) as? PairingCompletionMessage.Complete
                ?: error("Existing device did not finish pairing")
            val bundle = MeshWireCodec.decode(completion.meshBundle)
            require(bundle.membershipEvents.any { it.subjectDeviceId == identity.deviceId }) {
                "Pairing response did not authorize this PC"
            }
            val profile = store.importBundle(
                bundle,
                expectedOfferingIdentity = result.remoteIdentity,
                requiredLocalDeviceId = identity.deviceId,
            )
            completion.folderKeys.forEach { wrapped ->
                cloud.importPairingKey(PairingFolderKeyCrypto.unwrap(wrapped, result.sessionKey))
            }
            require(profile.groupId == completion.groupId && profile.groupName == completion.groupName)
            store.recordTlsKey(profile.groupId, result.remoteIdentity.deviceId, connection.peerTlsIdentity.publicKeySpki)
            connection.send(PairingCompletionCodec.encode(PairingCompletionMessage.Ack))
        }
    }

    private fun refresh(status: String) {
        val profile = store.profile()
        val discovered = discoveredPeers()
        val peers = profile?.let { peerList(it, discovered) }.orEmpty()
        mutableState.value = mutableState.value.copy(
            localDeviceId = identity.deviceId,
            profile = profile,
            peers = peers,
            deviceIcon = deviceIcons.ownIcon(),
            folders = profile?.let { store.folders(it.groupId, identity.deviceId) }.orEmpty(),
            chatMessages = profile?.let { store.chatMessages(it.groupId) }.orEmpty(),
            fileHistory = store.fileHistory(),
            conflicts = store.unresolvedConflictReviews(),
            syncExceptions = store.activeSyncExceptions(),
            currentWifiName = WindowsWifi.currentSsid() ?: mutableState.value.currentWifiName,
            registeredWifiNames = preferences.registeredWifiNames,
            cloudAccounts = cloud.accounts(),
            status = status,
            busy = false,
            attemptsRemaining = preferences.pairingAttemptState().normalized().attemptsRemaining,
            error = null,
        )
    }

    private fun peerList(profile: MeshProfile, discovered: Map<String, DiscoveredPeer>): List<MeshPeer> {
        // A device that has gone has its last time written once, here, rather than on every announcement.
        lastHeardAtMillis.keys.filterNot(discovered::containsKey).forEach { deviceId ->
            lastHeardAtMillis.remove(deviceId)?.let { store.markSeen(profile.groupId, deviceId, it) }
        }
        val trusted = store.devices(profile.groupId).filter { it.trusted && it.deviceId != identity.deviceId }
        val links = peerLinks(lanLinkReports.value, trusted.map { it.deviceId })
        val icons = deviceIcons.peerIcons()
        return trusted
            .map { device ->
                val live = discovered[device.deviceId]
                if (live != null) store.markSeen(profile.groupId, device.deviceId, live.lastSeenAtMillis)
                MeshPeer(
                    device.deviceId,
                    device.displayName,
                    live != null || device.deviceId in activeSessions,
                    live?.lastSeenAtMillis ?: device.lastSeenAtMillis,
                    syncing = device.deviceId in syncingPeers,
                    syncProgress = sessionProgress[device.deviceId],
                    connected = device.deviceId in activeSessions,
                    links = links[device.deviceId].orEmpty(),
                    icon = icons[device.deviceId],
                )
            }
    }

    private fun peerLinks(reports: Map<String, ReportedMeshLinks>, peerIds: Collection<String>) =
        meshPeerLinks(identity.deviceId, peerIds, reports.values)

    /** Updates who is online. The status line, any error on show and everything else are left alone. */
    private fun refreshPeers(discovered: Map<String, DiscoveredPeer>) {
        val profile = store.profile() ?: return
        val peers = peerList(profile, discovered)
        mutableState.update { it.copy(peers = peers) }
    }

    /** Reloads what a sync changes as it runs, leaving the status line, any error and the peers alone. */
    private fun refreshSyncedData() {
        val profile = store.profile() ?: return
        val folders = store.folders(profile.groupId, identity.deviceId)
        val chatMessages = store.chatMessages(profile.groupId)
        val history = store.fileHistory()
        val conflicts = store.unresolvedConflictReviews()
        mutableState.update {
            it.copy(folders = folders, chatMessages = chatMessages, fileHistory = history, conflicts = conflicts)
        }
    }

    private fun startMeshNetworking(profile: MeshProfile) {
        if (meshServer != null) return
        val server = MeshPeerServer(DeviceTlsContext(identity, allowUnknownPeer = true)) { connection ->
            if (!discoveryActive) return@MeshPeerServer
            runStableSession(connection, profile)
        }
        val port = server.start()
        meshServer = server
        meshPort = port
        bonjour.advertiseMesh(port)
        runCatching {
            MeshLanDiscovery(identity.deviceId, profile.groupId, linkReport = {
                MeshLinkReport(connected = activeSessions.toSet(), syncing = syncingPeers.toSet())
            }, iconAnnouncement = {
                deviceIcons.ownAnnouncement(profile.groupId, identity.deviceId, identity::sign)
            }, onIconHeard = { heard -> scope.launch { acceptDeviceIcon(profile, heard) } })
        }.getOrNull()?.let { lan ->
            meshLanDiscovery = lan
            meshLanCollector = scope.launch {
                launch { lan.linkReports.collect { lanLinkReports.value = it } }
                lan.peers.collectLatest { peers ->
                    lanMeshPeers.value = peers.mapValues { (_, peer) ->
                        DiscoveredPeer(peer.deviceId, peer.address, peer.port, peer.protocolMajor, peer.lastSeenAtMillis)
                    }
                }
            }
        }
        if (discoveryActive) setDiscoveryActive(true)
    }

    private fun stopMeshNetworking() {
        connectionJobs.values.forEach(Job::cancel)
        connectionJobs.clear()
        meshServer?.let { server ->
            server.close()
            retiredPeerServers += server
        }
        meshServer = null
        meshLanCollector?.cancel(); meshLanCollector = null
        meshLanDiscovery?.close(); meshLanDiscovery = null; meshPort = null
        lanMeshPeers.value = emptyMap()
        lanLinkReports.value = emptyMap()
        bonjour.stopMeshAdvertisement()
    }

    /**
     * Runs a file action the user is waiting for, with no sync running. A sync in progress is
     * stopped rather than waited for: a large folder can keep one going for many minutes, and the
     * window would show nothing happening until it ended. The peer is told this device is busy and
     * the sync is retried.
     */
    private suspend fun <T> aheadOfSync(block: suspend () -> T): T =
        syncMutex.withLockAheadOf(stopHolder = { runningSync?.stepAside() }, block = block)

    private suspend fun runStableSession(connection: AuthenticatedPeerConnection, profile: MeshProfile) {
        stableConnections += connection
        try {
            val remoteId = StablePeerAuthenticator(store, identity, profile.groupId).authenticate(connection)
            if (!activeSessions.add(remoteId)) {
                // Both devices dialled each other at once. Say so explicitly; a bare close looks
                // like a failed sync to the peer even though the other session carries on.
                connection.declineAsBusy()
                return
            }
            val peerName = peerDisplayName(profile, remoteId)
            val sessionStartedAtNanos = System.nanoTime()
            fun elapsed() = "%.1f s".format(java.util.Locale.ROOT, (System.nanoTime() - sessionStartedAtNanos) / 1_000_000_000.0)
            var filesSynced = false
            var putOff = false
            var pausedForFileAction = false
            SyncLog.info("Sync with $peerName started")
            try {
                // One device is served at a time. A device that has waited this long is told so; left
                // on a silent connection it gives up at the five-minute limit and reports a failed sync.
                if (!syncMutex.lockWithin(SESSION_QUEUE_WAIT_MILLIS)) {
                    putOff = true
                    SyncLog.info("Sync with $peerName put off after ${elapsed()}: this PC is still busy with another device")
                    connection.declineAsBusy()
                    throw PeerSessionBusyException()
                }
                val running = RunningSync(connection)
                runningSync = running
                try {
                    var transferred = 0L
                    var incomingTransferred = 0L
                    var incomingTotal = 0L
                    var displayedPercent = -1
                    val startedAt = System.nanoTime()
                    val result = kotlinx.coroutines.withContext(LocalWorkPulse.stoppedBy(running.stop)) { MeshFileSyncSession(
                        store = store,
                        identity = identity,
                        profile = profile,
                        updateCache = updateCache,
                        onFileTransfer = { file ->
                            mutableFileTransfers.update { active ->
                                if (file == null) active - remoteId else active + (remoteId to file)
                            }
                        },
                        onBytesTransferred = { bytes ->
                            transferred += bytes
                            val seconds = ((System.nanoTime() - startedAt) / 1_000_000_000.0).coerceAtLeast(0.1)
                            mutableState.value = mutableState.value.copy(
                                status = "Syncing files · ${formatTransferRate((transferred / seconds).toLong())}",
                            )
                        },
                        onIncomingTransferPlanned = { total ->
                            incomingTotal = total
                            displayedPercent = -1
                            sessionProgress.remove(remoteId)
                            updatePeerSyncState(remoteId)
                        },
                        onIncomingBytesTransferred = { bytes ->
                            incomingTransferred += bytes
                            if (incomingTotal > 0L) {
                                val progress = (incomingTransferred.toDouble() / incomingTotal).toFloat().coerceIn(0f, 1f)
                                val percent = (progress * 100).toInt()
                                if (percent != displayedPercent) {
                                    displayedPercent = percent
                                    sessionProgress[remoteId] = progress
                                    updatePeerSyncState(remoteId)
                                }
                            }
                        },
                        // Nothing is shown until the peer answers. A peer that declines as busy used to
                        // leave "Scanning configured folders…" on screen with nothing being scanned.
                        onPeerAnswered = {
                            syncingPeers.add(remoteId)
                            updatePeerSyncState(remoteId)
                            mutableState.value = mutableState.value.copy(status = "Scanning configured folders…")
                        },
                    ).runFiles(connection, remoteId) }
                    lastSessionAtMillis[remoteId] = System.currentTimeMillis()
                    connectionBackoff.succeeded(remoteId)
                    reportedFailures.remove(remoteId)
                    val conflicts = store.unresolvedConflicts().size
                    filesSynced = true
                    SyncLog.info(
                        "Sync with $peerName completed in ${elapsed()}: ${result.appliedChangeCount} changes applied" +
                            if (conflicts == 0) "" else ", $conflicts conflicts need review",
                    )
                    refresh(if (conflicts == 0) "Files synced" else "$conflicts file conflict${if (conflicts == 1) "" else "s"} need review")
                    if (result.appliedChangeCount > 0 || result.metadataChanged) {
                        connectToAvailablePeers(
                            profile,
                            discoveredPeers().values,
                            initiatorOrdering = false,
                            sourcePeerId = remoteId,
                        )
                    }
                } catch (error: Exception) {
                    // Stopping closes the connection under the sync, so it can fail in many ways.
                    if (running.stop.requested && error !is CancellationException) {
                        pausedForFileAction = true
                        throw PeerSessionBusyException().apply { initCause(error) }
                    }
                    throw error
                } finally {
                    runningSync = null
                    syncMutex.unlock()
                }
                // Keep the peer authenticated and tracked, but let other peers sync files meanwhile.
                exchangeMeshUpdates(updateCache, identity.deviceId, remoteId, connection)
            } catch (error: Throwable) {
                when {
                    error is PeerSessionBusyException -> when {
                        putOff -> Unit
                        pausedForFileAction -> SyncLog.info(
                            "Sync with $peerName paused after ${elapsed()} so a file change made in the app could be saved; it will be retried",
                        )
                        else -> SyncLog.info("Sync with $peerName stepped aside after ${elapsed()}: the peer is busy with another session")
                    }
                    error is CancellationException -> if (!filesSynced) {
                        SyncLog.warn("Sync with $peerName interrupted after ${elapsed()}: syncing stopped before it finished")
                    }
                    filesSynced -> SyncLog.warn("Update exchange with $peerName ended early after ${elapsed()}", error)
                    else -> SyncLog.error("Sync with $peerName failed after ${elapsed()}", error)
                }
                throw error
            } finally {
                sessionProgress.remove(remoteId)
                syncingPeers.remove(remoteId)
                activeSessions.remove(remoteId)
                updatePeerSyncState(remoteId)
            }
        } catch (error: Throwable) {
            // A failed sync is logged above; this covers a peer that never got as far as syncing.
            if (error !is PeerSessionBusyException) SyncLog.warnRepeating("handshake", "A peer connection failed before syncing", error)
            throw error
        } finally {
            stableConnections.remove(connection)
        }
    }

    private fun peerDisplayName(profile: MeshProfile, deviceId: String): String =
        store.devices(profile.groupId).firstOrNull { it.deviceId == deviceId }?.displayName ?: deviceId.take(8)

    private fun updatePeerSyncState(peerId: String) {
        mutableState.value = mutableState.value.copy(
            peers = mutableState.value.peers.map { peer ->
                if (peer.deviceId == peerId) peer.copy(
                    syncing = peerId in syncingPeers,
                    syncProgress = sessionProgress[peerId],
                    connected = peerId in activeSessions,
                ) else peer
            },
        )
    }

    private fun connectToAvailablePeers(
        profile: MeshProfile,
        peers: Collection<DiscoveredPeer>,
        initiatorOrdering: Boolean,
        sourcePeerId: String? = null,
        maxFanout: Int = ROUTING_FANOUT,
    ) {
        if (!discoveryActive) return
        val trustedIds = store.devices(profile.groupId)
            .filter(TrustedDevice::trusted)
            .mapTo(mutableSetOf(), TrustedDevice::deviceId)
        val available = peers.filter { it.protocolMajor == 2 && it.deviceId in trustedIds }
            .associateBy(DiscoveredPeer::deviceId)
        val targetIds = if (initiatorOrdering) {
            val remaining = (ROUTING_FANOUT - automaticallyContactedPeers.size).coerceAtLeast(0)
            // A peer that keeps failing is left alone for a while; Sync now still tries it at once.
            initialMeshFanoutTargets(identity.deviceId, available.keys.filter(connectionBackoff::ready), ROUTING_FANOUT)
                .filterNot(automaticallyContactedPeers::contains)
                .take(remaining)
                .also { automaticallyContactedPeers.addAll(it) }
        } else {
            propagationFanoutTargets(
                localDeviceId = identity.deviceId,
                sourceDeviceId = sourcePeerId,
                peers = available.keys.map { deviceId ->
                    MeshRouteCandidate(
                        deviceId,
                        lastSessionAtMillis[deviceId] ?: 0L,
                        connectionJobs[deviceId]?.isActive == true || deviceId in activeSessions,
                    )
                },
                maxFanout = maxFanout,
            )
        }
        targetIds.mapNotNull(available::get).forEach { peer ->
            if (connectionJobs[peer.deviceId]?.isActive == true || peer.deviceId in activeSessions) return@forEach
            connectionJobs[peer.deviceId] = scope.launch {
                runCatching {
                    MeshPeerClient(DeviceTlsContext(identity, allowUnknownPeer = true), outboundSockets)
                        .connect(peer.address, peer.port)
                        .use { runStableSession(it, profile) }
                }.onFailure { reportSessionFailure(peer.deviceId, it) }
            }
        }
    }

    private fun reportSessionFailure(peerId: String, error: Throwable) {
        // runStableSession releases its own activeSessions slot. Releasing it here as well would
        // drop the slot held by a concurrent inbound session with the same peer.
        automaticallyContactedPeers.remove(peerId)
        connectionJobs.remove(peerId)
        if (error is CancellationException || error is PeerSessionBusyException) return
        connectionBackoff.failed(peerId)
        val peerName = store.profile()
            ?.let { profile -> store.devices(profile.groupId).firstOrNull { it.deviceId == peerId } }
            ?.displayName
            ?: "Trusted device"
        SyncLog.warnRepeating("connect:$peerId", "Could not sync with $peerName", error)
        val current = mutableState.value
        mutableState.value = if (error.isTransientPeerAvailabilityFailure()) {
            current.copy(status = "$peerName is unavailable · retrying automatically")
        } else {
            val message = error.message?.takeIf(String::isNotBlank) ?: "Secure mesh session failed"
            // The same failure is raised once, not again on every retry.
            val alreadyShown = reportedFailures.put(peerId, message) == message
            current.copy(status = "$peerName needs attention", error = if (alreadyShown) current.error else message)
        }
    }

    private fun updateBusy(status: String) {
        mutableState.value = mutableState.value.copy(status = status, busy = true, error = null)
    }

    private fun report(error: Throwable) {
        mutableState.value = mutableState.value.copy(
            busy = false,
            error = error.message ?: "Mesh operation failed",
        )
    }

    private fun stopPairingOffer() {
        expiryJob?.cancel(); expiryJob = null
        pairingServer?.let { server ->
            server.close()
            retiredPeerServers += server
        }
        pairingServer = null
        lanDiscovery.stopAdvertising(); bonjour.stopPairingAdvertisement()
        mutableState.value = mutableState.value.copy(pairingOffer = null)
    }

    private fun restartBackgroundSchedule() {
        backgroundScheduleJob?.cancel()
        backgroundScheduleJob = scope.launch {
            while (isActive && !windowForeground) {
                val currentWifi = WindowsWifi.currentSsid()
                mutableState.value = mutableState.value.copy(
                    currentWifiName = currentWifi,
                    registeredWifiNames = preferences.registeredWifiNames,
                )
                if (!backgroundWifiAllowed(currentWifi)) {
                    if (windowForeground) break
                    suspendDiscoveryAndDrain()
                    refresh("Background discovery paused · connect to a registered Wi-Fi")
                    delay(BACKGROUND_WIFI_POLL_MILLIS)
                    continue
                }
                if (preferences.alwaysOnDiscovery) {
                    setDiscoveryActive(true)
                    refresh("Background discovery always on")
                    store.profile()?.let { profile ->
                        connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
                    }
                    while (
                        isActive && !windowForeground && preferences.alwaysOnDiscovery &&
                        backgroundWifiAllowed(WindowsWifi.currentSsid())
                    ) delay(1_000)
                    continue
                }
                val now = LocalDateTime.now()
                val window = currentOrNextDiscoveryWindow(
                    now,
                    preferences.discoveryIntervalMinutes.coerceAtLeast(1),
                    preferences.discoveryWindowSeconds.coerceAtLeast(1),
                )
                val zone = ZoneId.systemDefault()
                val startMillis = window.start.atZone(zone).toInstant().toEpochMilli()
                val waitForStart = startMillis - System.currentTimeMillis()
                if (waitForStart > 0) {
                    if (windowForeground) break
                    suspendDiscoveryAndDrain()
                    refresh("Background sync scheduled · ${BACKGROUND_TIME_FORMAT.format(window.start)}")
                    val remainingToStart = startMillis - System.currentTimeMillis()
                    if (remainingToStart > 0) delay(remainingToStart)
                }
                if (windowForeground) break
                val endMillis = window.end.atZone(zone).toInstant().toEpochMilli()
                if (System.currentTimeMillis() >= endMillis) continue
                setDiscoveryActive(true)
                refresh("Background discovery window open")
                runCatching { cloud.sync(CloudSyncTrigger.SCHEDULED_WINDOW) }.onFailure(::report)
                store.profile()?.let { profile ->
                    connectToAvailablePeers(profile, discoveredPeers().values, initiatorOrdering = false)
                }
                val remaining = endMillis - System.currentTimeMillis()
                if (remaining > 0) delay(remaining)
                if (!windowForeground) suspendDiscoveryAndDrain()
            }
        }
    }

    private suspend fun suspendDiscoveryAndDrain() {
        setDiscoveryActive(false)
        connectionJobs
            .filterKeys { it !in activeSessions }
            .values
            .forEach(Job::cancel)
        waitForActiveWorkToFinish()
    }

    private suspend fun waitForActiveWorkToFinish() {
        while (
            !windowForeground &&
            (activeSessions.isNotEmpty() || syncMutex.isLocked)
        ) {
            closeStalledPeerConnections()
            delay(500)
        }
    }

    private fun closeStalledPeerConnections(nowMillis: Long = System.currentTimeMillis()) {
        val cutoff = nowMillis - PEER_INACTIVITY_TIMEOUT_MILLIS
        stableConnections.filter { it.inactiveSince(cutoff) }.forEach(AuthenticatedPeerConnection::close)
    }

    private fun discoveredPeers(): Map<String, DiscoveredPeer> =
        mergeDiscoveredPeers(lanMeshPeers.value, bonjour.peers.value)

    private fun backgroundWifiAllowed(currentWifi: String?): Boolean {
        val registered = preferences.registeredWifiNames
        return currentWifi != null && currentWifi in registered
    }

    @Synchronized
    private fun setDiscoveryActive(active: Boolean) {
        if (closing) return
        val changed = discoveryActive != active
        discoveryActive = active
        if (changed && active) {
            automaticallyContactedPeers.clear()
            connectionBackoff.clear()
        }
        if (!active) {
            discoveryRetryJob?.cancel()
            discoveryRetryJob = null
            runCatching { lanDiscovery.setEnabled(false) }
            runCatching { bonjour.setEnabled(false) }
            meshLanDiscovery?.stop()
            return
        }
        if (applyDiscoveryStateLocked()) {
            discoveryRetryJob?.cancel()
            discoveryRetryJob = null
        } else if (discoveryRetryJob?.isActive != true) {
            discoveryRetryJob = scope.launch {
                var waitMillis = DISCOVERY_RETRY_INITIAL_MILLIS
                while (isActive) {
                    delay(waitMillis)
                    val ready = synchronized(this@MeshRuntime) {
                        closing || !discoveryActive || applyDiscoveryStateLocked()
                    }
                    if (ready) break
                    waitMillis = (waitMillis * 2).coerceAtMost(DISCOVERY_RETRY_MAX_MILLIS)
                }
            }
        }
    }

    private fun applyDiscoveryStateLocked(): Boolean {
        var ready = true
        val pairingNeeded = windowForeground || pairingServer != null
        val pairingResult = runCatching { lanDiscovery.setEnabled(pairingNeeded) }
        if (pairingResult.isFailure || (pairingNeeded && !lanDiscovery.isRunning)) ready = false
        val bonjourResult = runCatching { bonjour.setEnabled(true) }
        if (bonjourResult.isFailure || !bonjour.isRunning) ready = false
        meshPort?.let { port ->
            val lan = meshLanDiscovery
            if (lan == null || runCatching { lan.start(port) }.isFailure || !lan.isRunning) ready = false
        }
        return ready
    }

    override fun close() {
        if (!closeStarted.compareAndSet(false, true)) return
        closing = true
        discoveryActive = false
        val meshToAwait = meshServer
        backgroundScheduleJob?.cancel(); backgroundScheduleJob = null
        discoveryRetryJob?.cancel(); discoveryRetryJob = null
        stopPairingOffer(); meshServer?.close(); meshServer = null
        val serversToAwait = retiredPeerServers.toList() + listOfNotNull(meshToAwait)
        meshLanCollector?.cancel(); meshLanCollector = null
        meshLanDiscovery?.close(); meshLanDiscovery = null; meshPort = null
        connectionJobs.values.forEach(Job::cancel); connectionJobs.clear()
        outboundSockets.close()
        lanDiscovery.close(); bonjour.close()
        val runtimeJob = scope.coroutineContext[Job]
        scope.cancel()
        runBlocking {
            runtimeJob?.join()
            serversToAwait.forEach { it.awaitClosed() }
        }
        retiredPeerServers.clear()
        runCatching {
            store.profile()?.let { profile ->
                lastHeardAtMillis.forEach { (deviceId, atMillis) -> store.markSeen(profile.groupId, deviceId, atMillis) }
            }
        }
        store.close()
    }
}

private const val ROUTING_FANOUT = 2
private const val DISCOVERY_RETRY_INITIAL_MILLIS = 1_000L
private const val DISCOVERY_RETRY_MAX_MILLIS = 30_000L
private const val ROUTING_SETTLE_MILLIS = 750L
private const val CONNECTION_RETRY_MILLIS = 5_000L
private const val LIVE_REFRESH_MILLIS = 1_000L
private const val SESSION_QUEUE_WAIT_MILLIS = 120_000L
private const val QUEUE_POLL_MILLIS = 100L
private const val FOREGROUND_WIFI_POLL_MILLIS = 10_000L
private const val BACKGROUND_WIFI_POLL_MILLIS = 60_000L

private fun mergeDiscoveredPeers(
    fallback: Map<String, DiscoveredPeer>,
    bonjour: Map<String, DiscoveredPeer>,
): Map<String, DiscoveredPeer> = (fallback.keys + bonjour.keys).associateWith { deviceId ->
    listOfNotNull(fallback[deviceId], bonjour[deviceId]).maxBy(DiscoveredPeer::lastSeenAtMillis)
}

/**
 * Passes the discovered peers on only when a device appears, leaves or moves to another address,
 * not each time one of them is heard from again.
 */
internal fun Flow<Map<String, DiscoveredPeer>>.whenPeersComeOrGo(): Flow<Map<String, DiscoveredPeer>> =
    distinctUntilChangedBy { peers ->
        peers.mapValues { (_, peer) -> Triple(peer.address, peer.port, peer.protocolMajor) }
    }

/**
 * Spaces out automatic retries to a peer that keeps failing: 5 s after the first failure, doubling
 * to five minutes. Without it an unreachable or misbehaving peer was dialled about once a second.
 */
internal class ConnectionBackoff(
    private val firstDelayMillis: Long = CONNECTION_RETRY_MILLIS,
    private val maxDelayMillis: Long = 5 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val failures = ConcurrentHashMap<String, Int>()
    private val notBeforeMillis = ConcurrentHashMap<String, Long>()

    fun ready(peerId: String): Boolean = (notBeforeMillis[peerId] ?: 0L) <= now()

    fun failed(peerId: String) {
        val count = failures.merge(peerId, 1, Int::plus) ?: 1
        val delayMillis = (firstDelayMillis shl (count - 1).coerceAtMost(20)).coerceAtMost(maxDelayMillis)
        notBeforeMillis[peerId] = now() + delayMillis
    }

    fun succeeded(peerId: String) {
        failures.remove(peerId)
        notBeforeMillis.remove(peerId)
    }

    fun clear() {
        failures.clear()
        notBeforeMillis.clear()
    }
}

/** The sync that holds the sync lock, and the means to stop it for a file action. */
internal class RunningSync(private val connection: AuthenticatedPeerConnection) {
    val stop = WorkStop()

    fun stepAside() {
        if (stop.request()) connection.stepAsideAsBusy()
    }
}

/**
 * Takes the lock for something the user is waiting for, asking whatever holds it to stop. It keeps
 * asking until the lock is free: a sync that was waiting its turn can take the lock first, and that
 * one has to give way as well.
 */
internal suspend fun <T> Mutex.withLockAheadOf(
    stopHolder: () -> Unit,
    pollMillis: Long = QUEUE_POLL_MILLIS,
    block: suspend () -> T,
): T {
    while (!tryLock()) {
        stopHolder()
        delay(pollMillis)
    }
    try {
        return block()
    } finally {
        unlock()
    }
}

/**
 * Takes the lock if it comes free within [timeoutMillis]. A timeout wrapped around [Mutex.lock] can
 * fire just as the lock is granted and leave it held for good, which would stop every later sync.
 */
internal suspend fun Mutex.lockWithin(timeoutMillis: Long): Boolean {
    val deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000
    while (!tryLock()) {
        if (System.nanoTime() >= deadlineNanos) return false
        delay(QUEUE_POLL_MILLIS)
    }
    return true
}

private data class PairingCodeOffer(
    val code: String,
    val invitationId: String,
    val expiresAtMillis: Long,
) {
    fun expired() = System.currentTimeMillis() >= expiresAtMillis

    companion object {
        fun create(): PairingCodeOffer {
            val random = SecureRandom()
            return PairingCodeOffer(
                random.nextInt(1_000_000).toString().padStart(6, '0'),
                ByteArray(16).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) },
                System.currentTimeMillis() + 5 * 60 * 1_000,
            )
        }
    }
}

internal fun Throwable.isTransientPeerAvailabilityFailure(): Boolean =
    generateSequence(this) { it.cause }.any { cause ->
        cause is ConnectException ||
            cause is NoRouteToHostException ||
            cause is SocketTimeoutException ||
            cause is SocketException ||
            cause is EOFException
    }

private val BACKGROUND_TIME_FORMAT = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")
