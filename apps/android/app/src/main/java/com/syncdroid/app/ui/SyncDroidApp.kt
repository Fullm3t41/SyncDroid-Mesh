package com.syncdroid.app.ui

import kotlinx.coroutines.flow.combine
import com.syncdroid.shared.discovery.meshPeerLinks
import com.syncdroid.shared.sync.FolderTransferEntry
import com.syncdroid.shared.ui.FileTransferCard
import com.syncdroid.shared.ui.lastFolderTransferLabel
import com.syncdroid.shared.ui.FolderLiveTransfers
import com.syncdroid.shared.ui.FolderTransferHistory
import com.syncdroid.shared.ui.MeshDeviceIconPicker
import com.syncdroid.shared.ui.meshInitials
import com.syncdroid.shared.sync.LiveFileTransfer
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.text.InputFilter
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import androidx.core.content.FileProvider
import com.syncdroid.app.model.PeerDevice
import com.syncdroid.app.BuildConfig
import com.syncdroid.app.model.SaveStatus
import com.syncdroid.app.model.SaveFolder
import com.syncdroid.app.data.SyncDroidDatabase
import com.syncdroid.app.data.ActivityEventEntity
import com.syncdroid.app.data.SyncExceptionEventEntity
import com.syncdroid.app.data.ChatMessageEntity
import com.syncdroid.app.cloud.CloudSyncPolicy
import com.syncdroid.app.cloud.CloudSyncPolicyStore
import com.syncdroid.app.cloud.CloudSyncScope
import com.syncdroid.app.mesh.AndroidDeviceIdentity
import com.syncdroid.app.mesh.ChatAttachmentStore
import com.syncdroid.app.mesh.LocalFolderBindingState
import com.syncdroid.app.mesh.LocalDeviceNameStore
import com.syncdroid.app.mesh.deviceIconBook
import com.syncdroid.app.mesh.LocalMeshProfileStore
import com.syncdroid.app.mesh.MembershipEvent
import com.syncdroid.app.mesh.MeshFolderRepository
import com.syncdroid.app.mesh.MeshChatRepository
import com.syncdroid.app.mesh.MeshMembershipRepository
import com.syncdroid.app.mesh.toDomain
import com.syncdroid.app.mesh.PairingCodeOffer
import com.syncdroid.app.mesh.PairingCodes
import com.syncdroid.app.mesh.PairingCoordinator
import com.syncdroid.app.mesh.PairingAttemptLimiter
import com.syncdroid.app.mesh.defaultDeviceName
import com.syncdroid.app.mesh.decodePublicKey
import com.syncdroid.app.notifications.SyncNotificationCenter
import com.syncdroid.app.service.SyncServiceController
import com.syncdroid.app.sync.FileHistoryAction
import com.syncdroid.app.sync.FileHistoryRepository
import com.syncdroid.app.scheduling.alignedDiscoveryWindows
import com.syncdroid.app.scheduling.DiscoveryPolicy
import com.syncdroid.app.scheduling.DiscoveryPolicyStore
import com.syncdroid.app.storage.SyncFilterRules
import com.syncdroid.app.storage.FolderConfiguration
import com.syncdroid.app.storage.FolderConfigurationStore
import com.syncdroid.app.storage.managedStorageRoots
import com.syncdroid.app.storage.StorageSyncWarning
import com.syncdroid.app.storage.formatStorageBytes
import com.syncdroid.app.ui.components.LocalMesh
import com.syncdroid.app.ui.components.SaveCard
import com.syncdroid.app.ui.theme.SyncDroidTheme
import com.syncdroid.app.ui.theme.ThemePreferenceStore
import com.syncdroid.app.update.AndroidUpdateInstaller
import com.syncdroid.app.update.AndroidUpdateProvider
import com.syncdroid.app.wifi.WifiSyncPolicy
import com.syncdroid.app.wifi.WifiSyncPolicyStore
import com.syncdroid.app.wifi.hasWifiRuntimePermission
import com.syncdroid.app.wifi.requiredWifiRuntimePermissions
import com.syncdroid.app.wifi.rememberWifiConnectionState
import java.time.LocalDateTime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.syncdroid.app.sync.VersionVector
import com.syncdroid.app.sync.ConflictResolutionRepository
import com.syncdroid.app.sync.ConflictVersionDetails
import com.syncdroid.app.sync.FolderDeletionPolicy
import com.syncdroid.app.sync.FolderExceptionRepository
import com.syncdroid.app.sync.SyncStatusStore
import com.syncdroid.app.sync.relativeLastSyncLabel
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONArray
import androidx.core.view.WindowCompat
import com.syncdroid.shared.update.UpdateState
import com.syncdroid.shared.update.OutdatedOfflineBundleException

internal enum class MainTab(val label: String, val icon: ImageVector) {
    Sync("Sync", Icons.Rounded.Sync),
    Folders("Folders", Icons.Rounded.Folder),
    Devices("Devices", Icons.Rounded.Devices),
    Chat("Chat", Icons.Rounded.ChatBubbleOutline),
    Settings("Settings", Icons.Rounded.Settings),
}

private enum class ConflictReviewAction { KeepLocal, KeepRemote, KeepBoth }

/**
 * The space a screen has been given. Handhelds are held sideways, so a screen can be wide and
 * short; phones are narrow and tall. Each screen measures its own space, so the same rules hold
 * in split-screen and on foldables.
 */
internal data class ScreenSpace(val width: Dp, val height: Dp) {
    /** Sideways. Navigation moves to the side, where it costs width instead of height. */
    val landscape: Boolean get() = width > height

    /** Too short for a large title and its description above the content. */
    val short: Boolean get() = height < 600.dp

    /** Sideways with room for two columns, so the lower half of a screen is not a scroll away. */
    val twoPane: Boolean get() = landscape && width >= 600.dp

    val verticalPadding: Dp get() = if (short) 12.dp else 22.dp
}

/**
 * The peers to show as syncing. A sync that finds nothing to do is over in a fraction of a second,
 * and showing each one makes the Sync heading, the Sync now button and the peer's ring flash. A
 * peer is shown once its sync has lasted [SYNC_INDICATOR_DELAY_MILLIS], and is dropped the moment
 * it ends. A sync already running when the screen opens is shown at once.
 */
@Composable
internal fun rememberSettledSyncPeers(active: Set<String>): Set<String> {
    var settled by remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        settled = settled intersect active
        if (!settled.containsAll(active)) {
            delay(SYNC_INDICATOR_DELAY_MILLIS)
            settled = active
        }
    }
    // Intersected here as well, so a finished sync disappears in the same frame it ends.
    return settled intersect active
}

internal const val SYNC_INDICATOR_DELAY_MILLIS = 500L

/**
 * The five main tabs: a bar along the bottom when the window is upright, and a rail down the side
 * when it is sideways. A bottom bar takes a fifth of the height of a handheld held in landscape.
 */
@Composable
internal fun MainScaffold(
    selectedTab: MainTab,
    onTabSelected: (MainTab) -> Unit,
    showNavigation: Boolean,
    keyboardVisible: Boolean,
    content: @Composable (PaddingValues) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sideNavigation = showNavigation && ScreenSpace(maxWidth, maxHeight).landscape
        Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (sideNavigation) {
                NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                    // Scrolls so every tab stays reachable on the smallest handheld screens.
                    Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        MainTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = { onTabSelected(tab) },
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            }
            Scaffold(
                // The rail already sits clear of anything on the start edge.
                modifier = Modifier.weight(1f).then(
                    if (sideNavigation) {
                        Modifier.consumeWindowInsets(
                            WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Start),
                        )
                    } else Modifier,
                ),
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    if (showNavigation && !sideNavigation && !keyboardVisible) {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            MainTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = selectedTab == tab,
                                    onClick = { onTabSelected(tab) },
                                    icon = { Icon(tab.icon, contentDescription = null) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                    }
                },
                content = content,
            )
        }
    }
}

/**
 * The title of a main tab. With room it is a large title above a line of description; in a short
 * window both share one row with the screen's action, leaving the height for the content.
 */
@Composable
private fun ScreenHeader(
    title: String,
    detail: String,
    space: ScreenSpace,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    if (space.short) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            // On a small screen a description cut off after two words says nothing, so it is left out.
            val describe = space.width >= 600.dp
            Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = if (describe) Modifier else Modifier.weight(1f))
            if (describe) {
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            action?.invoke()
        }
    } else {
        Column(modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.displaySmall, modifier = Modifier.weight(1f))
                action?.invoke()
            }
            Text(detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SyncDroidApp(openFoldersRequest: Int = 0) {
    val context = LocalContext.current
    val view = LocalView.current
    val systemDarkTheme = isSystemInDarkTheme()
    val themePreferenceStore = remember(context) { ThemePreferenceStore(context) }
    val updateService = remember(context) { AndroidUpdateProvider.get(context) }
    val updateState by updateService.state.collectAsState()
    val offlineSeedState by updateService.seedState.collectAsState()
    var offlineBundleOperationInProgress by remember { mutableStateOf(false) }
    var installUpdateWhenSyncFinishes by remember { mutableStateOf(false) }
    var darkTheme by rememberSaveable {
        mutableStateOf(themePreferenceStore.load(systemDarkTheme))
    }
    var selectedTab by rememberSaveable { mutableStateOf(MainTab.Sync) }
    var showPowerSettings by rememberSaveable { mutableStateOf(false) }
    var showWifiRules by rememberSaveable { mutableStateOf(false) }
    var showCloudSettings by rememberSaveable { mutableStateOf(false) }
    var showFileHistory by rememberSaveable { mutableStateOf(false) }
    var showPairing by rememberSaveable { mutableStateOf(false) }
    var pairingInProgress by remember { mutableStateOf(false) }
    var pairingJoinJob by remember { mutableStateOf<Job?>(null) }
    var folderSettingsId by rememberSaveable { mutableStateOf<String?>(null) }
    var openFolderContentsId by rememberSaveable { mutableStateOf<String?>(null) }
    var pairingOffer by remember { mutableStateOf<PairingCodeOffer?>(null) }
    var showFileManager by rememberSaveable { mutableStateOf(false) }
    var openCreateOnFileManager by rememberSaveable { mutableStateOf(false) }
    var showStorageChoice by rememberSaveable { mutableStateOf(false) }
    var pendingSystemUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSystemName by rememberSaveable { mutableStateOf("") }
    var folderBeingConfiguredId by rememberSaveable { mutableStateOf<String?>(null) }
    var showRenameDevice by rememberSaveable { mutableStateOf(false) }
    var renameDeviceDraft by rememberSaveable { mutableStateOf("") }
    var iconDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var leavingMesh by remember { mutableStateOf(false) }
    var dismissedWifiSuggestionSsid by rememberSaveable { mutableStateOf<String?>(null) }
    var observedWifiSuggestionSsid by rememberSaveable { mutableStateOf<String?>(null) }
    var showConflictReview by rememberSaveable { mutableStateOf(false) }
    var conflictReviewFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    var conflictResolutionError by remember { mutableStateOf<String?>(null) }
    var resolvingConflict by remember { mutableStateOf(false) }

    LaunchedEffect(openFoldersRequest) {
        if (openFoldersRequest > 0) {
            selectedTab = MainTab.Folders
            showPowerSettings = false
            showWifiRules = false
            showCloudSettings = false
            showFileHistory = false
            folderSettingsId = null
            openFolderContentsId = null
            showFileManager = false
            pendingSystemUri = null
        }
    }

    val folderStore = remember(context) { FolderConfigurationStore(context) }
    val database = remember(context) { SyncDroidDatabase.get(context) }
    val identity = remember { AndroidDeviceIdentity() }
    val fileHistory = remember(context, database, identity.deviceId) {
        FileHistoryRepository(context, database, identity.deviceId)
    }
    val historyEvents by remember(database) {
        database.activityDao().observeRecent()
    }.collectAsState(initial = emptyList())
    var meshIdentityError by remember { mutableStateOf<String?>(null) }
    val deviceNameStore = remember(context) { LocalDeviceNameStore(context) }
    var localDeviceName by rememberSaveable { mutableStateOf(deviceNameStore.load()) }
    val iconBook = remember(context) { deviceIconBook(context) }
    var localDeviceIcon by remember { mutableStateOf(iconBook.ownIcon()) }
    val notifications = remember(context) { SyncNotificationCenter(context) }
    val syncStatusStore = remember(context) { SyncStatusStore(context) }
    val syncServiceSnapshot by SyncServiceController.snapshot.collectAsState()
    val storageWarning = syncServiceSnapshot.storageWarning
    LaunchedEffect(installUpdateWhenSyncFinishes, syncServiceSnapshot.activePeerIds.isEmpty(), updateState) {
        if (!installUpdateWhenSyncFinishes) return@LaunchedEffect
        val ready = updateState as? UpdateState.Ready
        if (ready == null) {
            installUpdateWhenSyncFinishes = false
        } else if (syncServiceSnapshot.activePeerIds.isEmpty()) {
            installUpdateWhenSyncFinishes = false
            openUpdateInstaller(context, ready)
        }
    }
    var dismissedStorageWarningKey by rememberSaveable { mutableStateOf<String?>(null) }
    val appInForeground by SyncServiceController.appInForeground.collectAsState()
    val activeSyncPeerIds = rememberSettledSyncPeers(syncServiceSnapshot.activePeerIds)
    val onlinePeerIds = syncServiceSnapshot.onlinePeerIds
    val lastSuccessfulSyncMillis = remember(syncStatusStore, syncServiceSnapshot.syncRevision) {
        syncStatusStore.lastSuccessfulSyncMillis()
    }
    val meshProfileStore = remember(context) { LocalMeshProfileStore(context) }
    var meshProfileRevision by remember { mutableIntStateOf(0) }
    val meshProfile = remember(meshProfileStore, meshProfileRevision) { meshProfileStore.getOrCreate() }
    var pairingCoordinator by remember { mutableStateOf<PairingCoordinator?>(null) }
    var pairingStatus by remember { mutableStateOf<String?>(null) }
    val pairingAttemptLimiter = remember(context) { PairingAttemptLimiter(context) }
    var pairingAttemptRevision by remember { mutableIntStateOf(0) }
    val pairingAttemptState = remember(pairingAttemptRevision, showPairing) { pairingAttemptLimiter.state() }
    val meshMembership = remember(database) { MeshMembershipRepository(database.meshDao()) }
    val meshFolders = remember(database, identity.deviceId) {
        MeshFolderRepository(database, identity.deviceId)
    }
    val folderExceptions = remember(database, identity.deviceId) {
        FolderExceptionRepository(database, identity)
    }
    val conflictResolutions = remember(context, database, identity.deviceId) {
        ConflictResolutionRepository(context, database, identity.deviceId)
    }
    val meshChat = remember(database, identity.deviceId) { MeshChatRepository(database, identity) }
    val scope = rememberCoroutineScope()
    val chatAttachments = remember(context, database) { ChatAttachmentStore(context, database) }
    val chatAttachmentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val createdAtMillis = System.currentTimeMillis()
                    val prepared = chatAttachments.prepare(context.contentResolver, uri, createdAtMillis)
                    try {
                        val message = meshChat.createSigned(
                            groupId = meshProfile.groupId,
                            body = "",
                            attachment = prepared.metadata,
                            createdAtMillis = createdAtMillis,
                        )
                        chatAttachments.commit(message, prepared)
                        meshChat.receive(message)
                    } catch (error: Throwable) {
                        prepared.temporaryFile.delete()
                        throw error
                    }
                }
                SyncServiceController.propagateChatChange(context)
            }.onFailure { error ->
                Toast.makeText(
                    context,
                    error.message ?: "Could not attach that file.",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    LaunchedEffect(updateService) { updateService.checkForUpdate(force = false) }
    LaunchedEffect(fileHistory) { fileHistory.cleanupExpired() }
    val localFolderViews by remember(database, identity.deviceId, meshProfile.groupId) {
        database.syncDao().observeLocalFolderViews(identity.deviceId, meshProfile.groupId)
    }.collectAsState(initial = emptyList())
    val meshDevices by remember(database, meshProfile.groupId) {
        database.meshDao().observeDevices(meshProfile.groupId)
    }.collectAsState(initial = emptyList())
    val chatMessages by remember(database, meshProfile.groupId) {
        database.chatDao().observeMessages(meshProfile.groupId)
    }.collectAsState(initial = emptyList())
    val unresolvedConflicts by remember(database) {
        database.syncDao().observeUnresolvedConflicts()
    }.collectAsState(initial = emptyList())
    val conflictsBeingReviewed = unresolvedConflicts.filter {
        conflictReviewFolderId == null || it.folderId == conflictReviewFolderId
    }
    val activeConflict = conflictsBeingReviewed.firstOrNull()
    val activeConflictDetails by produceState<ConflictVersionDetails?>(
        initialValue = null,
        activeConflict?.conflictId,
    ) {
        value = activeConflict?.let { conflictResolutions.details(it) }
    }
    val activeSyncExceptions by remember(folderExceptions) {
        folderExceptions.observeLocalExceptions()
    }.collectAsState(initial = emptyList())
    val wifiPolicyStore = remember(context) { WifiSyncPolicyStore(context) }
    val discoveryPolicyStore = remember(context) { DiscoveryPolicyStore(context) }
    val cloudAccounts = remember(context) { com.syncdroid.app.cloud.AndroidCloudAccounts.get(context) }
    val cloudAccountRevision by cloudAccounts.revision.collectAsState()
    val cloudProgress by com.syncdroid.app.cloud.AndroidCloudStatus.state.collectAsState()
    val cloudPolicyStore = remember(context) { CloudSyncPolicyStore(context) }
    var cloudPolicyRevision by remember { mutableIntStateOf(0) }
    val cloudPolicy = remember(cloudPolicyStore, cloudPolicyRevision) { cloudPolicyStore.load() }
    var wifiPolicyRevision by remember { mutableIntStateOf(0) }
    var discoveryPolicyRevision by remember { mutableIntStateOf(0) }
    val discoveryPolicy = remember(
        discoveryPolicyStore,
        discoveryPolicyRevision,
        syncServiceSnapshot.policyRevision,
    ) { discoveryPolicyStore.load() }
    var wifiPermissionRevision by remember { mutableIntStateOf(0) }
    var notificationPermissionRevision by remember { mutableIntStateOf(0) }
    val wifiPolicy = remember(wifiPolicyStore, wifiPolicyRevision) { wifiPolicyStore.load() }
    val wifiPermissionGranted = remember(wifiPermissionRevision) { hasWifiRuntimePermission(context) }
    val wifiConnection = rememberWifiConnectionState(wifiPolicyRevision + wifiPermissionRevision)
    val syncAllowed = wifiPermissionGranted && wifiPolicy.allowsSyncWithForegroundOverride(
        isWifiConnected = wifiConnection.isWifiConnected,
        currentSsid = wifiConnection.ssid,
        appInForeground = appInForeground,
    )
    val legacySaves = remember(folderStore) {
        folderStore.load().map { configuration ->
                SaveFolder(
                    game = configuration.name,
                    path = configuration.path,
                    level = 0,
                    updatedOn = "Not yet synced",
                    copies = 1,
                    status = SaveStatus.Synced,
                    filterSummary = configuration.rules.summary(),
                )
        }
    }
    val transferringFolders = syncServiceSnapshot.fileTransfers.values.mapNotNullTo(mutableSetOf()) { it.folderId }
    val meshSaves = localFolderViews.map { folder ->
        val rules = SyncFilterRules(
            includes = JSONArray(folder.includePatternsJson).toStringList(),
            excludes = JSONArray(folder.excludePatternsJson).toStringList(),
        )
        val hasConflict = unresolvedConflicts.any { it.folderId == folder.folderId }
        SaveFolder(
            game = folder.displayName,
            lastFileSyncMillis = folder.lastFileSyncMillis,
            path = folder.localLocation.orEmpty(),
            level = 0,
            updatedOn = when {
                folder.bindingState == LocalFolderBindingState.PENDING_CONFIGURATION.name -> "Needs a local folder"
                folder.bindingState == LocalFolderBindingState.DECLINED.name -> "Declined on this device"
                else -> lastFolderTransferLabel(folder.lastFileSyncMillis)
            },
            copies = 1,
            status = when {
                folder.bindingState == LocalFolderBindingState.PENDING_CONFIGURATION.name -> SaveStatus.Configure
                folder.bindingState == LocalFolderBindingState.DECLINED.name -> SaveStatus.Declined
                hasConflict -> SaveStatus.Conflict
                folder.folderId in transferringFolders -> SaveStatus.Syncing
                else -> SaveStatus.Synced
            },
            filterSummary = rules.summary(),
            meshFolderId = folder.folderId,
            overwriteOnly = folder.deletionPolicy == FolderDeletionPolicy.OVERWRITE_ONLY.name,
            exceptionCount = activeSyncExceptions.count { it.folderId == folder.folderId },
            supportsFolderSettings = true,
        )
    }
    val configuredSaves = (legacySaves + meshSaves).sortedWith(
        compareByDescending<SaveFolder> { it.lastFileSyncMillis }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.game }
            .thenBy { it.meshFolderId },
    )
    val trustedPeers = meshDevices.filter { it.deviceId != identity.deviceId && it.trustState == "TRUSTED" }
    val trustedPeerIds = trustedPeers.map { it.deviceId }
    val peerLinks = remember(trustedPeerIds, syncServiceSnapshot.linkReports) {
        meshPeerLinks(identity.deviceId, trustedPeerIds, syncServiceSnapshot.linkReports)
    }
    // The background service keeps the icons it hears and bumps the revision when one changes.
    val peerIcons = remember(syncServiceSnapshot.iconRevision) { iconBook.peerIcons() }
    val peerDevices = trustedPeers
        .map { device ->
            val online = device.deviceId in onlinePeerIds || device.deviceId in activeSyncPeerIds
            PeerDevice(
                deviceId = device.deviceId,
                name = device.displayName,
                detail = if (online) "Online" else device.lastSeenAtMillis?.let { "Previously connected" } ?: "Not currently online",
                online = online,
                initials = device.displayName.initials(),
                lastOnlineAtMillis = device.lastSeenAtMillis,
                syncing = device.deviceId in activeSyncPeerIds,
                syncProgress = syncServiceSnapshot.peerSyncProgress[device.deviceId],
                connected = device.deviceId in activeSyncPeerIds,
                links = peerLinks[device.deviceId].orEmpty(),
                icon = peerIcons[device.deviceId],
            )
        }
    val currentWifiSsid = wifiConnection.ssid.takeIf { wifiConnection.isWifiConnected }
    val wifiAlreadyApproved = wifiPolicy.allowsSync(wifiConnection.isWifiConnected, currentWifiSsid)
    val trustedDeviceIds = meshDevices
        .asSequence()
        .filter { it.deviceId != identity.deviceId && it.trustState == "TRUSTED" }
        .map { it.deviceId }
        .toSet()
    val joinedMeshHasOtherDevices = trustedDeviceIds.isNotEmpty()
    val showWifiSuggestion = appInForeground &&
        currentWifiSsid != null &&
        !wifiAlreadyApproved &&
        joinedMeshHasOtherDevices &&
        dismissedWifiSuggestionSsid != currentWifiSsid

    LaunchedEffect(wifiConnection.isWifiConnected, currentWifiSsid) {
        if (currentWifiSsid != observedWifiSuggestionSsid) {
            observedWifiSuggestionSsid = currentWifiSsid
            dismissedWifiSuggestionSsid = null
        }
    }

    suspend fun ensureLocalMembership() {
        val existing = database.meshDao().getDevice(meshProfile.groupId, identity.deviceId)
            ?: if (
                meshMembership.restoreCreatorProjection(
                    groupId = meshProfile.groupId,
                    groupName = meshProfile.groupName,
                    expectedCreatorDeviceId = identity.deviceId,
                )
            ) database.meshDao().getDevice(meshProfile.groupId, identity.deviceId) else null
        if (existing != null) {
            if (existing.displayName != localDeviceName) {
                val parents = database.meshDao().membershipEvents(meshProfile.groupId)
                val version = parents.fold(VersionVector()) { merged, event ->
                    merged.merge(VersionVector.fromJson(event.versionVectorJson))
                }.increment(identity.deviceId)
                meshMembership.apply(
                    meshProfile.groupName,
                    MembershipEvent.createDeviceNameUpdate(
                        groupId = meshProfile.groupId,
                        subjectDisplayName = localDeviceName,
                        signer = identity,
                        parentEventIds = parents.map { it.eventId },
                        version = version,
                    ),
                ).getOrThrow()
            }
            return
        }
        val bootstrap = MembershipEvent.createAddDevice(
            groupId = meshProfile.groupId,
            subjectDisplayName = localDeviceName,
            subjectPublicKey = identity.publicKey,
            signer = identity,
            parentEventIds = emptyList(),
            version = VersionVector().increment(identity.deviceId),
        )
        meshMembership.apply(meshProfile.groupName, bootstrap).getOrThrow()
    }

    suspend fun ensureLocalMembershipSafely(): Boolean = try {
        ensureLocalMembership()
        meshIdentityError = null
        true
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        meshIdentityError = "This mesh was created with an earlier device identity. Start or join a mesh again to restore secure syncing."
        android.util.Log.e("SyncDroidIdentity", "Could not establish local mesh membership", error)
        false
    }

    LaunchedEffect(meshProfile.groupId, identity.deviceId) {
        ensureLocalMembershipSafely()
    }
    LaunchedEffect(showPairing) {
        if (showPairing && pairingOffer == null) pairingOffer = PairingCodes.create()
    }
    LaunchedEffect(
        unresolvedConflicts.size,
        localFolderViews.count { it.bindingState == LocalFolderBindingState.PENDING_CONFIGURATION.name },
        notificationPermissionRevision,
    ) {
        notifications.updateActionItems(
            conflicts = unresolvedConflicts.size,
            foldersToConfigure = localFolderViews.count {
                it.bindingState == LocalFolderBindingState.PENDING_CONFIGURATION.name
            },
        )
    }
    LaunchedEffect(showPairing, pairingOffer?.invitationId, meshProfile.groupId) {
        if (!showPairing) return@LaunchedEffect
        val offer = pairingOffer ?: return@LaunchedEffect
        if (!ensureLocalMembershipSafely()) {
            pairingStatus = meshIdentityError
            return@LaunchedEffect
        }
        val coordinator = PairingCoordinator(
            context,
            database,
            identity,
            meshProfileStore,
            onMembershipAdded = { addedDeviceId ->
                SyncServiceController.propagateMembershipChange(context, addedDeviceId)
            },
        )
        pairingCoordinator = coordinator
        try {
            coordinator.offer(offer, meshProfile)
            launch { coordinator.status.collect { pairingStatus = it } }
            awaitCancellation()
        } finally {
            coordinator.close()
            if (pairingCoordinator === coordinator) pairingCoordinator = null
        }
    }

    fun addFolder(path: String, name: String, rules: SyncFilterRules) {
        val configureId = folderBeingConfiguredId
        folderBeingConfiguredId = null
        scope.launch {
            if (!ensureLocalMembershipSafely()) return@launch
            if (configureId != null) {
                meshFolders.configureLocalFolder(configureId, path)
            } else {
                meshFolders.announceLocalFolder(
                    groupId = meshProfile.groupId,
                    localLocation = path,
                    displayName = name,
                    rules = rules,
                    signer = identity,
                )
            }
        }
    }

    fun updateLocalDeviceName(name: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > 64 || cleanName == localDeviceName) return
        scope.launch {
            if (!ensureLocalMembershipSafely()) return@launch
            val parents = database.meshDao().membershipEvents(meshProfile.groupId)
            val version = parents.fold(VersionVector()) { merged, event ->
                merged.merge(VersionVector.fromJson(event.versionVectorJson))
            }.increment(identity.deviceId)
            meshMembership.apply(
                meshProfile.groupName,
                MembershipEvent.createDeviceNameUpdate(
                    groupId = meshProfile.groupId,
                    subjectDisplayName = cleanName,
                    signer = identity,
                    parentEventIds = parents.map { it.eventId },
                    version = version,
                ),
            ).getOrThrow()
            deviceNameStore.save(cleanName)
            localDeviceName = cleanName
        }
    }

    suspend fun recordDeviceRemoval(deviceId: String) {
        check(ensureLocalMembershipSafely()) { meshIdentityError ?: "Could not verify this mesh identity" }
        val target = requireNotNull(database.meshDao().getDevice(meshProfile.groupId, deviceId)) {
            "Device is no longer part of this mesh"
        }
        require(target.trustState == "TRUSTED") { "Device is no longer part of this mesh" }
        val parents = database.meshDao().membershipEvents(meshProfile.groupId)
        val version = parents.fold(VersionVector()) { merged, event ->
            merged.merge(VersionVector.fromJson(event.versionVectorJson))
        }.increment(identity.deviceId)
        meshMembership.apply(
            meshProfile.groupName,
            MembershipEvent.createRemoveDevice(
                groupId = meshProfile.groupId,
                subjectDisplayName = target.displayName,
                subjectPublicKey = decodePublicKey(target.publicKeyBase64),
                signer = identity,
                parentEventIds = parents.map { it.eventId },
                version = version,
            ),
        ).getOrThrow()
    }

    fun removeMeshDevice(deviceId: String) {
        scope.launch {
            runCatching { recordDeviceRemoval(deviceId) }
                .onSuccess { SyncServiceController.requestRefresh(context) }
                .onFailure { error ->
                    meshIdentityError = error.message ?: "Could not remove this device from the mesh."
                }
        }
    }

    fun leaveCurrentMesh() {
        if (leavingMesh) return
        leavingMesh = true
        scope.launch {
            try {
                val previousSyncRevision = SyncServiceController.snapshot.value.syncRevision
                val hasOnlinePeer = peerDevices.any(PeerDevice::online)
                recordDeviceRemoval(identity.deviceId)
                SyncServiceController.requestRefresh(context)
                if (hasOnlinePeer) {
                    withTimeoutOrNull(LEAVE_MESH_ANNOUNCEMENT_TIMEOUT_MILLIS) {
                        SyncServiceController.snapshot.first { it.syncRevision > previousSyncRevision }
                    }
                }
                meshProfileStore.createNew("My mesh")
                meshProfileRevision++
                SyncServiceController.requestRefresh(context)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                meshIdentityError = error.message ?: "Could not leave the mesh."
            } finally {
                leavingMesh = false
            }
        }
    }

    val systemFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            pendingSystemUri = uri.toString()
            pendingSystemName = folderDisplayName(context, uri)
        }
    }
    val updateBundleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !offlineBundleOperationInProgress) {
            scope.launch {
                offlineBundleOperationInProgress = true
                try {
                    val version = runCatching {
                        context.contentResolver.openInputStream(uri).use { input ->
                            updateService.importOfflineBundle(
                                requireNotNull(input) { "Could not open the selected update bundle" },
                            )
                        }
                    }.getOrElse { error ->
                        if (error is OutdatedOfflineBundleException) {
                            val deleted = withContext(Dispatchers.IO) {
                                runCatching {
                                    if (DocumentsContract.isDocumentUri(context, uri)) {
                                        DocumentsContract.deleteDocument(context.contentResolver, uri)
                                    } else {
                                        context.contentResolver.delete(uri, null, null) > 0
                                    }
                                }.getOrDefault(false)
                            }
                            throw OutdatedOfflineBundleException(error.bundleVersion, error.minimumVersion, deleted)
                        }
                        throw error
                    }
                    SyncServiceController.requestRefresh(context)
                    Toast.makeText(context, "Update $version verified and seeded to the mesh.", Toast.LENGTH_LONG).show()
                } catch (error: Throwable) {
                    Toast.makeText(
                        context,
                        error.message ?: "Could not import the offline update bundle.",
                        Toast.LENGTH_LONG,
                    ).show()
                } finally {
                    offlineBundleOperationInProgress = false
                }
            }
        }
    }
    val allFilesSettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            showFileManager = true
        } else {
            systemFolderLauncher.launch(null)
        }
    }
    val appPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        wifiPermissionRevision++
        notificationPermissionRevision++
        SyncServiceController.requestRefresh(context)
    }
    LaunchedEffect(Unit) {
        val missing = buildList {
            addAll(requiredWifiRuntimePermissions().filter {
                context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
            })
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) appPermissionLauncher.launch(missing.toTypedArray())
    }

    fun beginAddFolder() {
        openCreateOnFileManager = false
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> systemFolderLauncher.launch(null)
            Environment.isExternalStorageManager() -> showFileManager = true
            else -> showStorageChoice = true
        }
    }

    fun beginConfigureFolder(save: SaveFolder, createNew: Boolean) {
        folderBeingConfiguredId = save.meshFolderId
        openCreateOnFileManager = createNew
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> systemFolderLauncher.launch(null)
            Environment.isExternalStorageManager() -> showFileManager = true
            else -> showStorageChoice = true
        }
    }

    fun declineFolder(save: SaveFolder) {
        scope.launch {
            meshFolders.declineLocalFolder(save.meshFolderId)
        }
    }

    fun acceptWifiSuggestion() {
        val ssid = currentWifiSsid ?: return
        wifiPolicyStore.save(wifiPolicy.withNetworkEnabled(ssid))
        dismissedWifiSuggestionSsid = ssid
        wifiPolicyRevision++
        SyncServiceController.requestRefresh(context)
    }

    fun openConflictReview(folderId: String? = null) {
        conflictReviewFolderId = folderId
        conflictResolutionError = null
        showConflictReview = true
    }

    fun resolveActiveConflict(action: ConflictReviewAction) {
        val details = activeConflictDetails ?: return
        if (resolvingConflict) return
        resolvingConflict = true
        conflictResolutionError = null
        scope.launch {
            try {
                when (action) {
                    ConflictReviewAction.KeepLocal -> conflictResolutions.keepLocal(details)
                    ConflictReviewAction.KeepRemote -> conflictResolutions.keepRemote(details)
                    ConflictReviewAction.KeepBoth -> conflictResolutions.keepBoth(details)
                }
                SyncServiceController.requestRefresh(context)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                conflictResolutionError = error.message ?: "The conflict could not be resolved."
            } finally {
                resolvingConflict = false
            }
        }
    }

    LaunchedEffect(showConflictReview, activeConflict?.conflictId) {
        if (showConflictReview && activeConflict == null) {
            showConflictReview = false
            conflictReviewFolderId = null
        }
    }

    fun closePairing() {
        pairingJoinJob?.cancel()
        pairingJoinJob = null
        pairingInProgress = false
        showPairing = false
    }

    BackHandler(enabled = showPowerSettings || showWifiRules || showCloudSettings || showFileHistory ||
        showPairing || openFolderContentsId != null || folderSettingsId != null || showFileManager ||
        pendingSystemUri != null || selectedTab != MainTab.Sync) {
        when {
            showPowerSettings -> showPowerSettings = false
            showWifiRules -> { showWifiRules = false; showPowerSettings = true }
            showCloudSettings -> showCloudSettings = false
            showFileHistory -> showFileHistory = false
            showPairing -> closePairing()
            openFolderContentsId != null -> openFolderContentsId = null
            folderSettingsId != null -> folderSettingsId = null
            showFileManager -> showFileManager = false
            pendingSystemUri != null -> pendingSystemUri = null
            else -> selectedTab = MainTab.Sync
        }
    }

    SyncDroidTheme(darkTheme = darkTheme) {
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        SideEffect {
            val activity = context as? Activity ?: return@SideEffect
            activity.window.statusBarColor = android.graphics.Color.TRANSPARENT
            activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
            activity.window.isStatusBarContrastEnforced = false
            activity.window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
        Box(Modifier.fillMaxSize()) {
            MainScaffold(
                selectedTab = selectedTab,
                onTabSelected = { selectedTab = it },
                showNavigation = !showPowerSettings && !showWifiRules && !showCloudSettings && !showFileHistory && !showPairing && folderSettingsId == null && openFolderContentsId == null && !showFileManager && pendingSystemUri == null,
                keyboardVisible = imeVisible,
            ) { scaffoldPadding ->
            if (showPowerSettings) {
                PowerSettingsScreen(
                    modifier = Modifier.padding(scaffoldPadding),
                    onBack = { showPowerSettings = false },
                    wifiPolicy = wifiPolicy,
                    discoveryPolicy = discoveryPolicy,
                    onDiscoveryPolicyChanged = { updated ->
                        discoveryPolicyStore.save(updated)
                        discoveryPolicyRevision++
                        SyncServiceController.requestRefresh(context)
                    },
                    onOpenWifiRules = {
                        showPowerSettings = false
                        showWifiRules = true
                    },
                )
            } else if (showWifiRules) {
                WifiRulesScreen(
                    onBack = {
                        showWifiRules = false
                        showPowerSettings = true
                    },
                    onRulesChanged = {
                        wifiPolicyRevision++
                        SyncServiceController.requestRefresh(context)
                    },
                    modifier = Modifier.padding(scaffoldPadding),
                )
            } else if (showCloudSettings) {
                CloudSyncSettingsScreen(
                    accounts = cloudAccounts,
                    accountRevision = cloudAccountRevision,
                    cloudProgress = cloudProgress,
                    onConnect = { context.startActivity(cloudAccounts.signInIntent(it)) },
                    onDisconnect = { provider -> scope.launch { cloudAccounts.disconnect(provider) } },
                    onSyncNow = { com.syncdroid.app.service.SyncServiceController.requestCloudSync(context) },
                    policy = cloudPolicy,
                    onScopeChanged = { scope ->
                        cloudPolicyStore.setScope(scope)
                        cloudPolicyRevision++
                    },
                    onBack = { showCloudSettings = false },
                    modifier = Modifier.padding(scaffoldPadding),
                )
            } else if (showFileHistory) {
                FileHistoryScreen(
                    events = historyEvents,
                    folderNames = localFolderViews.associate { it.folderId to it.displayName },
                    deviceNames = buildMap {
                        meshDevices.forEach { put(it.deviceId, it.displayName) }
                        put(identity.deviceId, localDeviceName)
                    },
                    onRecover = { event ->
                        val recoveredPath = fileHistory.recover(event.eventId)
                        event.folderId?.let { folderId ->
                            if (recoveredPath in folderExceptions.locallyActivePaths(folderId)) {
                                folderExceptions.undo(folderId, recoveredPath)
                            }
                        }
                        SyncServiceController.requestRefresh(context)
                    },
                    onBack = { showFileHistory = false },
                    modifier = Modifier.padding(scaffoldPadding),
                )
            } else if (showPairing) {
                PairingScreen(
                    offer = pairingOffer,
                    busy = pairingInProgress,
                    status = pairingStatus,
                    currentMeshName = meshProfile.groupName,
                    canStartNewMesh = meshDevices.none {
                        it.deviceId != identity.deviceId && it.trustState == "TRUSTED"
                    } &&
                        localFolderViews.isEmpty(),
                    joinAttemptsRemaining = pairingAttemptState.attemptsRemaining(System.currentTimeMillis()),
                    joinLockedUntilMillis = pairingAttemptState.lockedUntilMillis,
                    onJoin = { code ->
                        val attemptState = pairingAttemptLimiter.state()
                        pairingAttemptRevision++
                        val coordinator = pairingCoordinator
                        if (pairingInProgress) {
                            // Keep one discovery/handshake active so repeated taps cannot consume attempts.
                        } else if (attemptState.lockedUntilMillis > System.currentTimeMillis()) {
                            pairingStatus = "Too many incorrect codes. Pairing is temporarily locked."
                        } else if (coordinator == null) {
                            pairingStatus = "Pairing is still starting. Try again in a moment."
                        } else {
                            pairingInProgress = true
                            pairingJoinJob = scope.launch(start = CoroutineStart.LAZY) {
                                try {
                                    val joined = coordinator.join(code)
                                    pairingAttemptLimiter.recordSuccess()
                                    pairingAttemptRevision++
                                    pairingStatus = "Joined ${joined.groupName}. This device is now trusted."
                                    meshProfileRevision++
                                    SyncServiceController.requestRefresh(context)
                                } catch (_: TimeoutCancellationException) {
                                    pairingStatus = "No nearby pairing device found. Keep its code screen open and connect both devices to the same Wi-Fi, then try again."
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (_: Throwable) {
                                    val updated = pairingAttemptLimiter.recordFailure()
                                    pairingAttemptRevision++
                                    pairingStatus = if (updated.lockedUntilMillis > System.currentTimeMillis()) {
                                        "Five unsuccessful codes. Pairing is locked for 15 minutes."
                                    } else {
                                        "${updated.attemptsRemaining(System.currentTimeMillis())} attempts remaining."
                                    }
                                } finally {
                                    if (pairingJoinJob === coroutineContext[Job]) {
                                        pairingJoinJob = null
                                        pairingInProgress = false
                                    }
                                }
                            }
                            pairingJoinJob?.start()
                        }
                    },
                    onStartNewMesh = { name ->
                        meshProfileStore.createNew(name)
                        meshProfileRevision++
                        SyncServiceController.requestRefresh(context)
                        pairingStatus = "New mesh ready · share the code below"
                    },
                    onRegenerate = { pairingOffer = PairingCodes.create() },
                    onBack = ::closePairing,
                    modifier = Modifier.padding(scaffoldPadding),
                )
            } else if (openFolderContentsId != null) {
                val folder = configuredSaves.firstOrNull { it.meshFolderId == openFolderContentsId }
                if (folder == null) {
                    LaunchedEffect(openFolderContentsId) { openFolderContentsId = null }
                } else {
                    ConfiguredFolderContentsScreen(
                        folder = folder,
                        deviceNames = buildMap {
                            meshDevices.forEach { put(it.deviceId, it.displayName) }
                            put(identity.deviceId, localDeviceName)
                        },
                        loadVersions = { database.syncDao().fileVersions(folder.meshFolderId) },
                        onExclude = { paths ->
                            paths.forEach { folderExceptions.record(folder.meshFolderId, it) }
                        },
                        onDeleteEverywhere = { paths, permanent ->
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.syncdroid.app.cloud.CloudTransferGate.userAction {
                                    val binding = requireNotNull(database.syncDao().getBinding(folder.meshFolderId, identity.deviceId))
                                    fileHistory.deleteFromAllDevices(binding, paths, permanent)
                                }
                            }
                        },
                        onDelete = { paths ->
                            val binding = requireNotNull(
                                database.syncDao().getBinding(folder.meshFolderId, identity.deviceId),
                            ) { "This folder is not configured on this device" }
                            val versions = database.syncDao().fileVersions(folder.meshFolderId)
                                .filter { it.relativePath in paths }
                            require(versions.size == paths.distinct().size) {
                                "Sync the folder once before deleting these files so recovery can be prepared"
                            }
                            fileHistory.deleteWithRecovery(binding, versions)
                        },
                        onFilesChanged = { SyncServiceController.requestRefresh(context) },
                        onBack = { openFolderContentsId = null },
                        modifier = Modifier.padding(scaffoldPadding),
                        loadRemovedPaths = {
                            val excluded = folderExceptions.locallyActivePaths(folder.meshFolderId)
                            database.syncDao().fileVersions(folder.meshFolderId)
                                .filter { !it.deleted && it.relativePath in excluded }
                                .mapTo(mutableSetOf()) { it.relativePath }
                        },
                        onDeleteRemovedEverywhere = { path ->
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.syncdroid.app.cloud.CloudTransferGate.userAction {
                                    val binding = requireNotNull(database.syncDao().getBinding(folder.meshFolderId, identity.deviceId))
                                    fileHistory.deleteFromAllDevices(binding, listOf(path), notOnThisDevice = setOf(path))
                                    // Gone everywhere now, so a file later created at this path may sync again.
                                    folderExceptions.undo(folder.meshFolderId, path)
                                }
                            }
                        },
                        onAllowSyncAgain = { path ->
                            fileHistory.allowFileSyncAgain(folder.meshFolderId, path, folderExceptions)
                        },
                    )
                }
            } else if (folderSettingsId != null) {
                val folder = configuredSaves.firstOrNull { it.meshFolderId == folderSettingsId }
                if (folder == null) {
                    LaunchedEffect(folderSettingsId) { folderSettingsId = null }
                } else {
                    FolderSettingsScreen(
                        folder = folder,
                        exceptions = activeSyncExceptions.filter { it.folderId == folder.meshFolderId },
                        onOverwriteOnlyChanged = { enabled ->
                            scope.launch {
                                folderExceptions.setDeletionPolicy(
                                    folder.meshFolderId,
                                    if (enabled) FolderDeletionPolicy.OVERWRITE_ONLY else FolderDeletionPolicy.PROPAGATE,
                                )
                            }
                        },
                        onUndoException = { relativePath ->
                            scope.launch {
                                runCatching { fileHistory.allowFileSyncAgain(folder.meshFolderId, relativePath, folderExceptions) }
                                    .onSuccess { SyncServiceController.requestRefresh(context) }
                                    .onFailure { Toast.makeText(context, it.message ?: "Could not undo the exclusion", Toast.LENGTH_LONG).show() }
                            }
                        },
                        onBack = { folderSettingsId = null },
                        modifier = Modifier.padding(scaffoldPadding),
                    )
                }
            } else if (showFileManager) {
                FileManagerScreen(
                    storageRoots = remember(context) { managedStorageRoots(context) },
                    onBack = { showFileManager = false },
                    openCreateFolderInitially = openCreateOnFileManager,
                    onFolderSelected = { path, name, rules ->
                        addFolder(path, name, rules)
                        showFileManager = false
                    },
                    modifier = Modifier.padding(scaffoldPadding),
                )
            } else if (pendingSystemUri != null) {
                FilterEditorScreen(
                    folderName = pendingSystemName,
                    initialRules = SyncFilterRules(),
                    onBack = { pendingSystemUri = null },
                    onSave = { rules ->
                        addFolder(pendingSystemUri.orEmpty(), pendingSystemName, rules)
                        pendingSystemUri = null
                    },
                    modifier = Modifier.padding(scaffoldPadding),
                )
            } else {
                when (selectedTab) {
                    MainTab.Sync -> SyncScreen(
                        fileTransfers = syncServiceSnapshot.fileTransfers,
                        statusText = if (activeSyncPeerIds.isNotEmpty()) {
                            "Sync in progress"
                        } else {
                            relativeLastSyncLabel(lastSuccessfulSyncMillis)
                        },
                        currentDeviceName = localDeviceName,
                        syncAllowed = syncAllowed,
                        currentDeviceIcon = localDeviceIcon,
                        wifiGateEnabled = wifiPolicy.requireApprovedWifi,
                        currentSsid = wifiConnection.ssid,
                        peers = peerDevices,
                        folders = configuredSaves,
                        reviewCount = unresolvedConflicts.size,
                        onReviewConflicts = { openConflictReview() },
                        onRenameCurrentDevice = {
                            renameDeviceDraft = localDeviceName
                            iconDraft = localDeviceIcon
                            showRenameDevice = true
                        },
                        onSyncNow = { SyncServiceController.requestRefresh(context) },
                        onPairDevice = { showPairing = true },
                        modifier = Modifier.padding(scaffoldPadding),
                    )
                    MainTab.Folders -> FoldersScreen(
                        folders = configuredSaves,
                        activeFolders = transferringFolders,
                        liveDetails = { folder ->
                            FolderLiveTransfers(folder.meshFolderId, syncServiceSnapshot.fileTransfers,
                                meshDevices.associate { it.deviceId to it.displayName })
                        },
                        recentDetails = { folder ->
                            if (folder.supportsFolderSettings) FolderTransferHistory(
                                folder.meshFolderId, meshDevices.associate { it.deviceId to it.displayName },
                                observe = { id ->
                                    combine(database.activityDao().observeTransfers(id), folderExceptions.observeLocalExceptions()) { rows, events ->
                                        val excluded = events.filter { it.folderId == id }.mapTo(mutableSetOf()) { it.relativePath }
                                        rows.map { FolderTransferEntry(it.transfer, it.isCurrent && it.transfer.path !in excluded) }
                                    }
                                },
                                removable = folder.path.isNotBlank() && folder.status != SaveStatus.Declined,
                                remove = {
                                    fileHistory.removeTransferredCopy(it, folderExceptions)
                                    SyncServiceController.requestRefresh(context)
                                },
                            )
                        },
                        onAddFolder = ::beginAddFolder,
                        onCreateFolderFor = { beginConfigureFolder(it, createNew = true) },
                        onChooseFolderFor = { beginConfigureFolder(it, createNew = false) },
                        onDeclineFolder = ::declineFolder,
                        cloudPolicy = cloudPolicy,
                        onCloudFolderChanged = { folderId, enabled ->
                            cloudPolicyStore.setFolderEnabled(folderId, enabled)
                            cloudPolicyRevision++
                        },
                        onOpenFolderSettings = { folderSettingsId = it.meshFolderId },
                        onOpenFolder = { openFolderContentsId = it.meshFolderId },
                        onReviewConflicts = { openConflictReview(it.meshFolderId) },
                        modifier = Modifier.padding(scaffoldPadding),
                    )
                    MainTab.Devices -> DevicesScreen(
                        localDeviceName = localDeviceName,
                        localDeviceIcon = localDeviceIcon,
                        devices = peerDevices,
                        onPairDevice = {
                            pairingOffer = PairingCodes.create()
                            showPairing = true
                        },
                        onRemoveDevice = ::removeMeshDevice,
                        onLeaveMesh = ::leaveCurrentMesh,
                        leavingMesh = leavingMesh,
                        modifier = Modifier.padding(scaffoldPadding),
                    )
                    MainTab.Chat -> ChatScreen(
                        messages = chatMessages,
                        currentDeviceId = identity.deviceId,
                        deviceNames = meshDevices.associate { it.deviceId to it.displayName },
                        onSend = { body ->
                            scope.launch {
                                meshChat.send(meshProfile.groupId, body)
                                SyncServiceController.propagateChatChange(context)
                            }
                        },
                        onAttach = { chatAttachmentLauncher.launch(arrayOf("*/*")) },
                        onOpenAttachment = { message ->
                            openChatAttachment(context, chatAttachments, message)
                        },
                        modifier = Modifier.padding(scaffoldPadding),
                    )
                    MainTab.Settings -> SettingsScreen(
                        updateState = updateState,
                        offlineSeedState = offlineSeedState,
                        onUpdateAction = {
                            when (val current = updateState) {
                                is UpdateState.Available -> scope.launch { updateService.downloadUpdate() }
                                // Android stops the app to install it, which would cut off a sync in progress.
                                is UpdateState.Ready -> if (syncServiceSnapshot.activePeerIds.isEmpty()) {
                                    openUpdateInstaller(context, current)
                                } else if (!installUpdateWhenSyncFinishes) {
                                    installUpdateWhenSyncFinishes = true
                                    Toast.makeText(
                                        context,
                                        "The update will open when the current sync finishes.",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } else Unit
                                is UpdateState.Failed -> scope.launch {
                                    if (current.updateStillAvailable) updateService.downloadUpdate()
                                    else updateService.checkForUpdate()
                                }
                                is UpdateState.Idle, is UpdateState.UpToDate -> scope.launch { updateService.checkForUpdate() }
                                is UpdateState.Checking, is UpdateState.Downloading -> Unit
                            }
                        },
                        onImportUpdateBundle = { updateBundleLauncher.launch(arrayOf("*/*")) },
                        onDownloadUpdateBundle = {
                            if (!offlineBundleOperationInProgress) scope.launch {
                                offlineBundleOperationInProgress = true
                                try {
                                    val version = updateService.downloadAndImportLatestOfflineBundle()
                                    SyncServiceController.requestRefresh(context)
                                    Toast.makeText(
                                        context,
                                        "Update $version downloaded and seeded to the mesh.",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } catch (error: Throwable) {
                                    Toast.makeText(
                                        context,
                                        error.message ?: "Could not download the offline update bundle.",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } finally {
                                    offlineBundleOperationInProgress = false
                                }
                            }
                        },
                        offlineBundleBusy = offlineBundleOperationInProgress,
                        darkTheme = darkTheme,
                        onDarkThemeChange = { selectedDarkTheme ->
                            darkTheme = selectedDarkTheme
                            themePreferenceStore.save(selectedDarkTheme)
                        },
                        onOpenPowerSettings = { showPowerSettings = true },
                        onOpenCloudSettings = { showCloudSettings = true },
                        onOpenFileHistory = { showFileHistory = true },
                        cloudScope = cloudPolicy.scope,
                        modifier = Modifier.padding(scaffoldPadding),
                    )
                }
            }
            }
            AnimatedVisibility(
                visible = showWifiSuggestion,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
            ) {
                WifiNetworkSuggestionBanner(
                    ssid = currentWifiSsid.orEmpty(),
                    onYes = ::acceptWifiSuggestion,
                    onNo = { dismissedWifiSuggestionSsid = currentWifiSsid },
                )
            }
        }

        if (showStorageChoice) {
            StorageAccessDialog(
                onDismiss = { showStorageChoice = false },
                onGrantAccess = {
                    showStorageChoice = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        allFilesSettingsLauncher.launch(manageAllFilesIntent(context))
                    } else {
                        systemFolderLauncher.launch(null)
                    }
                },
                onUseSystemPicker = {
                    showStorageChoice = false
                    systemFolderLauncher.launch(null)
                },
            )
        }
        if (showRenameDevice) {
            AlertDialog(
                onDismissRequest = { showRenameDevice = false },
                title = { Text("Update this device") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("This nickname identifies the device throughout your trusted mesh.")
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = renameDeviceDraft,
                            onValueChange = { if (it.length <= 64) renameDeviceDraft = it },
                            label = { Text("Device name") },
                            singleLine = true,
                        )
                        Spacer(Modifier.height(16.dp))
                        MeshDeviceIconPicker(iconDraft, meshInitials(renameDeviceDraft), onSelect = { iconDraft = it })
                    }
                },
                confirmButton = {
                    val nameChanged = renameDeviceDraft.isNotBlank() && renameDeviceDraft.trim() != localDeviceName
                    val iconChanged = iconDraft != localDeviceIcon
                    TextButton(
                        onClick = {
                            if (nameChanged) updateLocalDeviceName(renameDeviceDraft)
                            if (iconChanged) {
                                runCatching { iconBook.setOwnIcon(iconDraft) }
                                localDeviceIcon = iconBook.ownIcon()
                            }
                            showRenameDevice = false
                        },
                        enabled = renameDeviceDraft.isNotBlank() && (nameChanged || iconChanged),
                    ) { Text("Update") }
                },
                dismissButton = {
                    TextButton(onClick = { showRenameDevice = false }) { Text("Cancel") }
                },
            )
        }
        if (showConflictReview && activeConflict != null) {
            ConflictReviewDialog(
                details = activeConflictDetails,
                remainingCount = conflictsBeingReviewed.size,
                localDeviceName = localDeviceName,
                deviceNames = meshDevices.associate { it.deviceId to it.displayName },
                resolving = resolvingConflict,
                error = conflictResolutionError,
                onKeepLocal = { resolveActiveConflict(ConflictReviewAction.KeepLocal) },
                onKeepRemote = { resolveActiveConflict(ConflictReviewAction.KeepRemote) },
                onKeepBoth = { resolveActiveConflict(ConflictReviewAction.KeepBoth) },
                onDismiss = {
                    if (!resolvingConflict) {
                        showConflictReview = false
                        conflictReviewFolderId = null
                    }
                },
            )
        }
        if (
            appInForeground && storageWarning != null &&
            dismissedStorageWarningKey != storageWarning.key
        ) {
            StorageSyncWarningDialog(
                warning = storageWarning,
                onSyncAnyway = {
                    (storageWarning as? StorageSyncWarning.Low)?.let { warning ->
                        SyncServiceController.approveLowStorageSync(context, warning)
                    }
                    dismissedStorageWarningKey = null
                },
                onDismiss = { dismissedStorageWarningKey = storageWarning.key },
            )
        }
    }
}

@Composable
private fun StorageSyncWarningDialog(
    warning: StorageSyncWarning,
    onSyncAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isLowStorage = warning is StorageSyncWarning.Low
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (isLowStorage) "Low storage before sync" else "Storage is full")
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (isLowStorage) {
                        "One or more sync destinations have less than the smaller of 10 GB or 5% of their total capacity available. SyncDroid-Mesh has paused before transferring files."
                    } else {
                        "SyncDroid-Mesh cannot safely receive more data on the destinations below. Incoming file transfers are disabled until enough space is available. Files on other devices are not deleted or changed."
                    },
                )
                warning.destinations.forEach { destination ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(destination.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${formatStorageBytes(destination.availableBytes)} available",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (isLowStorage) {
                                Text(
                                    "Warning threshold: ${formatStorageBytes(destination.warningThresholdBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (warning is StorageSyncWarning.Full && warning.incomingSizeBytes != null) {
                    Text(
                        "The incoming file requires ${formatStorageBytes(warning.incomingSizeBytes)} of space before temporary transfer overhead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isLowStorage) {
                    Text(
                        "If you continue, approval remains valid for these destinations until their storage state changes. A full-storage warning cannot be overridden.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = if (isLowStorage) onSyncAnyway else onDismiss) {
                Text(if (isLowStorage) "Sync anyway" else "OK")
            }
        },
        dismissButton = if (isLowStorage) {
            { TextButton(onClick = onDismiss) { Text("Not now") } }
        } else {
            null
        },
    )
}

@Composable
internal fun ConflictReviewDialog(
    details: ConflictVersionDetails?,
    remainingCount: Int,
    localDeviceName: String,
    deviceNames: Map<String, String>,
    resolving: Boolean,
    error: String?,
    onKeepLocal: () -> Unit,
    onKeepRemote: () -> Unit,
    onKeepBoth: () -> Unit,
    onDismiss: () -> Unit,
) {
    val remoteDeviceName = details?.remote?.let { remote ->
        deviceNames[remote.deviceId] ?: remote.deviceId.take(8)
    }.orEmpty()
    // Sideways there is no height for two stacked versions above four stacked buttons: the versions
    // go side by side and the buttons two to a row, and whatever still does not fit scrolls.
    val sideways = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 600 }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = if (sideways) Modifier.widthIn(max = 640.dp) else Modifier,
        properties = DialogProperties(usePlatformDefaultWidth = !sideways),
        title = {
            Column {
                Text("Review file conflict")
                Text(
                    "$remainingCount ${if (remainingCount == 1) "conflict" else "conflicts"} remaining",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            if (details == null) {
                Text("Loading both versions…")
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        details.local.relativePath,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val local: @Composable (Modifier) -> Unit = { cardModifier ->
                        ConflictVersionCard(
                            title = "On $localDeviceName",
                            editorName = deviceNames[details.local.originDeviceId]
                                ?: details.local.originDeviceId.take(8),
                            sizeBytes = details.local.sizeBytes,
                            modifiedAtMillis = details.local.modifiedAtMillis,
                            sha256 = details.local.contentSha256,
                            deleted = details.local.deleted,
                            modifier = cardModifier,
                        )
                    }
                    val remote: @Composable (Modifier) -> Unit = { cardModifier ->
                        ConflictVersionCard(
                            title = "From $remoteDeviceName",
                            editorName = deviceNames[details.remote.originDeviceId]
                                ?: details.remote.originDeviceId.ifBlank { details.remote.deviceId }.take(8),
                            sizeBytes = details.remote.sizeBytes,
                            modifiedAtMillis = details.remote.modifiedAtMillis,
                            sha256 = details.remote.contentSha256,
                            deleted = details.remote.deleted,
                            modifier = cardModifier,
                        )
                    }
                    if (sideways) {
                        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            local(Modifier.weight(1f).fillMaxHeight())
                            remote(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        local(Modifier.fillMaxWidth())
                        remote(Modifier.fillMaxWidth())
                    }
                    Text(
                        "Keep both preserves this device's copy as ${details.suggestedRenamedPath}. The selected remote copy returns to the original filename when that device is available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (error != null) {
                        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            val keepLocal: @Composable (Modifier) -> Unit = { buttonModifier ->
                Button(
                    onClick = onKeepLocal,
                    enabled = details != null && !resolving,
                    modifier = buttonModifier,
                ) { Text("Keep this device's version", textAlign = TextAlign.Center) }
            }
            val keepRemote: @Composable (Modifier) -> Unit = { buttonModifier ->
                OutlinedButton(
                    onClick = onKeepRemote,
                    enabled = details != null && !resolving,
                    modifier = buttonModifier,
                ) {
                    Text(if (remoteDeviceName.isEmpty()) "Keep other version" else "Keep $remoteDeviceName version",
                        textAlign = TextAlign.Center)
                }
            }
            val keepBoth: @Composable (Modifier) -> Unit = { buttonModifier ->
                OutlinedButton(
                    onClick = onKeepBoth,
                    enabled = details?.local?.deleted == false && !resolving,
                    modifier = buttonModifier,
                ) { Text(if (resolving) "Resolving…" else "Keep both") }
            }
            val later: @Composable (Modifier) -> Unit = { buttonModifier ->
                TextButton(
                    onClick = onDismiss,
                    enabled = !resolving,
                    modifier = buttonModifier,
                ) { Text("Review later") }
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(if (sideways) 4.dp else 8.dp),
            ) {
                if (sideways) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        keepLocal(Modifier.weight(1f))
                        keepRemote(Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        later(Modifier.weight(1f))
                        keepBoth(Modifier.weight(1f))
                    }
                } else {
                    keepLocal(Modifier.fillMaxWidth())
                    keepRemote(Modifier.fillMaxWidth())
                    keepBoth(Modifier.fillMaxWidth())
                    later(Modifier.fillMaxWidth())
                }
            }
        },
    )
}

@Composable
private fun ConflictVersionCard(
    title: String,
    editorName: String,
    sizeBytes: Long,
    modifiedAtMillis: Long,
    sha256: String,
    deleted: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                if (deleted) "Deleted version" else "${formatConflictFileSize(sizeBytes)} · edited ${formatChatTime(modifiedAtMillis)}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Last edited by ${editorName.ifBlank { "Unknown device" }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sha256.isNotBlank()) {
                Text(
                    "Hash ${sha256.take(12)}…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatConflictFileSize(bytes: Long): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_024 * 1_024 -> "%.1f KB".format(Locale.getDefault(), bytes / 1_024.0)
    bytes < 1_024L * 1_024 * 1_024 -> "%.1f MB".format(Locale.getDefault(), bytes / (1_024.0 * 1_024))
    else -> "%.1f GB".format(Locale.getDefault(), bytes / (1_024.0 * 1_024 * 1_024))
}

@Composable
private fun WifiNetworkSuggestionBanner(
    ssid: String,
    onYes: () -> Unit,
    onNo: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Add this Wi-Fi network?", style = MaterialTheme.typography.titleMedium)
                Text(
                    ssid,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onNo) { Text("No") }
            TextButton(onClick = onYes) { Text("Yes") }
        }
    }
}

@Composable
internal fun ChatScreen(
    messages: List<ChatMessageEntity>,
    currentDeviceId: String,
    deviceNames: Map<String, String>,
    onSend: (String) -> Unit,
    onAttach: () -> Unit,
    onOpenAttachment: (ChatMessageEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var showCopiedConfirmation by remember { mutableStateOf(false) }
    var copyConfirmationToken by remember { mutableIntStateOf(0) }
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    // Older messages open for this visit only: leaving the chat closes them again.
    var showEarlier by rememberSaveable { mutableStateOf(false) }
    var toggledYears by remember { mutableStateOf(emptySet<Int>()) }
    val timeline = remember(messages, showEarlier, toggledYears) {
        com.syncdroid.shared.ui.chatTimeline(
            messages, ChatMessageEntity::createdAtMillis, ChatMessageEntity::messageId,
            System.currentTimeMillis(), java.time.ZoneId.systemDefault(), showEarlier, toggledYears,
        )
    }
    fun sendDraft() {
        val message = draft.trim()
        if (message.isNotEmpty()) {
            onSend(message)
            draft = ""
        }
    }
    LaunchedEffect(messages.lastOrNull()?.messageId) {
        if (timeline.isNotEmpty()) listState.animateScrollToItem(timeline.lastIndex)
    }
    LaunchedEffect(copyConfirmationToken) {
        if (showCopiedConfirmation) {
            val expectedToken = copyConfirmationToken
            delay(1_000)
            if (copyConfirmationToken == expectedToken) showCopiedConfirmation = false
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().imePadding()) {
      val space = ScreenSpace(maxWidth, maxHeight)
      val short = space.short
      Column(Modifier.fillMaxSize()) {
        if (short) {
            // Sideways, or with the keyboard open, the messages need the height more than the title does.
            Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Mesh chat", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                if (space.width >= 600.dp) Text(
                    "Private group chat for trusted devices on this mesh",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        } else Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
            Text("Mesh chat", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Private group chat for trusted devices on this mesh",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(
                    modifier = Modifier.padding(40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = CircleShape,
                    ) {
                        Icon(
                            Icons.Rounded.ChatBubbleOutline,
                            contentDescription = null,
                            modifier = Modifier.padding(16.dp).size(28.dp),
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Text("Start the conversation", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Messages will reach the other devices during the next local mesh sync.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(timeline, key = { it.key }) { item ->
                    if (item !is com.syncdroid.shared.ui.ChatTimelineItem.Message) {
                        com.syncdroid.shared.ui.ChatHistoryRow(
                            item,
                            onToggleEarlier = {
                                showEarlier = !showEarlier
                                toggledYears = emptySet()
                            },
                            onToggleYear = { year -> toggledYears = if (year in toggledYears) toggledYears - year else toggledYears + year },
                        )
                        return@items
                    }
                    val message = item.message
                    ChatMessageRow(
                        message = message,
                        authorName = deviceNames[message.authorDeviceId]
                            ?: message.authorDeviceId.take(8),
                        isCurrentDevice = message.authorDeviceId == currentDeviceId,
                        onCopy = {
                            if (message.body.isNotEmpty()) {
                                clipboard.setText(AnnotatedString(message.body))
                                showCopiedConfirmation = true
                                copyConfirmationToken++
                            }
                        },
                        onOpenAttachment = { onOpenAttachment(message) },
                    )
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.background,
            shadowElevation = 5.dp,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if (short) 6.dp else 12.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onAttach) {
                    Icon(Icons.Rounded.AttachFile, contentDescription = "Attach a file")
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= 4_000) draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Message the mesh") },
                    shape = RoundedCornerShape(24.dp),
                    minLines = 1,
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = { sendDraft() },
                        onDone = { sendDraft() },
                        onGo = { sendDraft() },
                    ),
                )
                val canSend = draft.isNotBlank()
                Surface(
                    color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    shape = CircleShape,
                ) {
                    IconButton(
                        onClick = ::sendDraft,
                        enabled = canSend,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send message")
                    }
                }
            }
        }
      }
      if (showCopiedConfirmation) {
          Surface(
              modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 88.dp),
              color = MaterialTheme.colorScheme.inverseSurface,
              contentColor = MaterialTheme.colorScheme.inverseOnSurface,
              shape = RoundedCornerShape(18.dp),
              shadowElevation = 5.dp,
          ) {
              Text(
                  "Copied text.",
                  modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                  style = MaterialTheme.typography.labelLarge,
              )
          }
      }
    }
}

@Composable
private fun ChatMessageRow(
    message: ChatMessageEntity,
    authorName: String,
    isCurrentDevice: Boolean,
    onCopy: () -> Unit,
    onOpenAttachment: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isCurrentDevice) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (!isCurrentDevice) {
            Surface(
                modifier = Modifier.size(32.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        authorName.initials(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(
            modifier = Modifier.fillMaxWidth(0.84f),
            horizontalAlignment = if (isCurrentDevice) Alignment.End else Alignment.Start,
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    if (isCurrentDevice) "You" else authorName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    formatChatTime(message.createdAtMillis),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(5.dp))
            Surface(
                modifier = Modifier.combinedClickable(
                    onClick = { if (message.attachmentFileName != null) onOpenAttachment() },
                    onLongClick = onCopy,
                    onLongClickLabel = "Copy message text",
                ),
                color = if (isCurrentDevice) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                contentColor = if (isCurrentDevice) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                shape = RoundedCornerShape(
                    topStart = if (isCurrentDevice) 20.dp else 6.dp,
                    topEnd = if (isCurrentDevice) 6.dp else 20.dp,
                    bottomStart = 20.dp,
                    bottomEnd = 20.dp,
                ),
            ) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 11.dp)) {
                    if (message.body.isNotEmpty()) {
                        Text(message.body, style = MaterialTheme.typography.bodyLarge)
                    }
                    if (message.body.isNotEmpty() && message.attachmentFileName != null) {
                        Spacer(Modifier.height(10.dp))
                    }
                    message.attachmentFileName?.let { fileName ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.InsertDriveFile, contentDescription = null)
                            Column(Modifier.weight(1f)) {
                                Text(fileName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    chatAttachmentSummary(
                                        message.attachmentSizeBytes ?: 0L,
                                        message.attachmentExpiresAtMillis ?: 0L,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatChatTime(timestamp: Long): String =
    SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(timestamp))

private fun chatAttachmentSummary(sizeBytes: Long, expiresAtMillis: Long): String {
    val size = when {
        sizeBytes >= 1024L * 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f GB", sizeBytes / (1024.0 * 1024 * 1024))
        sizeBytes >= 1024L * 1024 -> String.format(Locale.getDefault(), "%.1f MB", sizeBytes / (1024.0 * 1024))
        sizeBytes >= 1024L -> String.format(Locale.getDefault(), "%.1f KB", sizeBytes / 1024.0)
        else -> "$sizeBytes B"
    }
    val remainingMillis = expiresAtMillis - System.currentTimeMillis()
    val retention = if (remainingMillis <= 0L) {
        "Expired"
    } else {
        val days = ((remainingMillis + MILLIS_PER_DAY - 1) / MILLIS_PER_DAY).coerceAtLeast(1)
        "$days day${if (days == 1L) "" else "s"} remaining"
    }
    return "$size · $retention"
}

private fun openUpdateInstaller(context: Context, update: UpdateState.Ready) {
    AndroidUpdateInstaller.install(context, update.installer).onFailure {
        Toast.makeText(context, it.message ?: "Could not open the Android installer", Toast.LENGTH_LONG).show()
    }
}

private fun openChatAttachment(
    context: Context,
    store: ChatAttachmentStore,
    message: ChatMessageEntity,
) {
    val file = store.localFile(message.toDomain())
    if (file == null) {
        Toast.makeText(context, "This attachment has not downloaded yet or has expired.", Toast.LENGTH_LONG).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.chat-attachments", file)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, message.attachmentMediaType?.ifBlank { null } ?: "application/octet-stream")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(Intent.createChooser(intent, "Open attachment")) }
        .onFailure {
            Toast.makeText(context, "No app can open this attachment.", Toast.LENGTH_LONG).show()
        }
}

private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1_000

@Composable
internal fun SyncScreen(
    fileTransfers: Map<String, LiveFileTransfer>,
    statusText: String,
    currentDeviceName: String,
    syncAllowed: Boolean,
    wifiGateEnabled: Boolean,
    currentSsid: String?,
    peers: List<PeerDevice>,
    folders: List<SaveFolder>,
    reviewCount: Int,
    onReviewConflicts: () -> Unit,
    onRenameCurrentDevice: () -> Unit,
    onSyncNow: () -> Unit,
    onPairDevice: () -> Unit,
    modifier: Modifier = Modifier,
    currentDeviceIcon: String? = null,
) {
    val liveFolders = fileTransfers.values.mapNotNullTo(mutableSetOf()) { it.folderId }
    val configured = folders.filter { it.status != SaveStatus.Configure && it.status != SaveStatus.Declined }
        .sortedByDescending { it.meshFolderId in liveFolders }
    val configuredIds = configured.mapTo(mutableSetOf()) { it.meshFolderId }
    val deviceNames = peers.associate { it.deviceId to it.name }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val space = ScreenSpace(maxWidth, maxHeight)
        val header: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = if (space.short) Alignment.CenterVertically else Alignment.Top) {
                Text(statusText, modifier = Modifier.weight(1f),
                    style = if (space.short) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.displaySmall)
                Button(onClick = onSyncNow, enabled = syncAllowed && fileTransfers.isEmpty() && peers.none { it.syncing },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )) {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("Sync now")
                }
            }
        }
        val meshStatus: LazyListScope.() -> Unit = {
            item { LocalMeshHeader(syncAllowed, wifiGateEnabled, currentSsid, peers.count { it.online }) }
            if (peers.isEmpty()) {
                item {
                    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Connect another device", style = MaterialTheme.typography.titleMedium)
                            Text("Open SyncDroid-Mesh, SyncTosh or SyncDows on your other device, then pair them using a six-digit code.")
                            Button(onClick = onPairDevice) { Text("Pair a device") }
                        }
                    }
                }
            }
        }
        val metrics: LazyListScope.() -> Unit = {
            item {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(peers.count { it.online }.toString(), "online", Modifier.weight(1f).fillMaxHeight(), compact = space.short)
                    MetricCard(folders.size.toString(), "folders", Modifier.weight(1f).fillMaxHeight(), compact = space.short)
                    MetricCard(
                        reviewCount.toString(),
                        "needs review",
                        Modifier.weight(1f).fillMaxHeight(),
                        alert = reviewCount > 0,
                        onClick = onReviewConflicts.takeIf { reviewCount > 0 },
                        compact = space.short,
                    )
                }
            }
        }
        val mesh: LazyListScope.() -> Unit = {
            item {
                LocalMesh(
                    currentDevice = currentDeviceName,
                    peers = peers,
                    onCurrentDeviceLongPress = onRenameCurrentDevice,
                    currentDeviceIcon = currentDeviceIcon,
                )
            }
        }
        val activity: LazyListScope.() -> Unit = {
            fileTransfers.filterValues { it.folderId !in configuredIds }.forEach { (peerId, transfer) ->
                item(key = "transfer:$peerId") {
                    FileTransferCard(transfer, deviceNames[peerId] ?: peerId.take(8),
                        if (transfer.folderId == null) "Chat attachments" else "Shared folder")
                }
            }
            if (configured.isNotEmpty()) {
                item { SectionLabel("ACTIVE FOLDERS") }
                items(configured, key = { it.meshFolderId }) { folder ->
                    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(15.dp)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 13.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(11.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(folder.game, style = MaterialTheme.typography.titleMedium)
                                    Text(folder.updatedOn, style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            FolderLiveTransfers(folder.meshFolderId, fileTransfers, deviceNames)
                        }
                    }
                }
            } else if (folders.isEmpty()) {
                item { EmptyStateCard("No folders yet", "Add a folder to start building this mesh.") }
            }
        }
        if (space.twoPane) {
            // Sideways there is no room to stack everything: the mesh keeps the left half and the
            // folders the right, each scrolling on its own, with the status and action above both.
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                Box(Modifier.padding(top = space.verticalPadding, bottom = 12.dp)) { header() }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("sync-mesh-pane"),
                        contentPadding = PaddingValues(bottom = space.verticalPadding),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        meshStatus()
                        mesh()
                    }
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("sync-folders-pane"),
                        contentPadding = PaddingValues(bottom = space.verticalPadding),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        metrics()
                        activity()
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = space.verticalPadding),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item { header() }
                meshStatus()
                metrics()
                mesh()
                activity()
            }
        }
    }
}

@Composable
private fun LocalMeshHeader(syncAllowed: Boolean, wifiGateEnabled: Boolean, currentSsid: String?, peerCount: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(9.dp)
                .background(
                    if (syncAllowed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                    CircleShape,
                ),
        )
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(when {
                !syncAllowed -> "Local mesh paused"
                peerCount == 0 -> "Waiting for nearby devices"
                else -> "Local mesh online"
            }, style = MaterialTheme.typography.titleLarge)
            Text(
                when {
                    !wifiGateEnabled -> "Local Wi-Fi only"
                    syncAllowed && currentSsid != null -> "Sync allowed on $currentSsid"
                    else -> "Connect to an approved Wi-Fi network to sync"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = CircleShape) {
            Text(
                if (peerCount == 1) "1 peer" else "$peerCount peers",
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun MetricCard(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    alert: Boolean = false,
    onClick: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    Card(
        modifier = if (onClick == null) modifier else modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (alert) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = if (compact) 8.dp else 14.dp)) {
            Text(
                value,
                style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                color = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (alert) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun FoldersScreen(
    folders: List<SaveFolder>,
    activeFolders: Set<String>,
    liveDetails: @Composable (SaveFolder) -> Unit,
    recentDetails: @Composable (SaveFolder) -> Unit,
    onAddFolder: () -> Unit,
    onCreateFolderFor: (SaveFolder) -> Unit = {},
    onChooseFolderFor: (SaveFolder) -> Unit = {},
    onDeclineFolder: (SaveFolder) -> Unit = {},
    cloudPolicy: CloudSyncPolicy,
    onCloudFolderChanged: (String, Boolean) -> Unit,
    onOpenFolder: (SaveFolder) -> Unit,
    onOpenFolderSettings: (SaveFolder) -> Unit,
    onReviewConflicts: (SaveFolder) -> Unit,
    modifier: Modifier = Modifier,
) {
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val ordered = folders.sortedByDescending { it.meshFolderId in activeFolders }
    val card: @Composable (SaveFolder, Modifier) -> Unit = { save, cardModifier ->
        Box(cardModifier) {
            SaveCard(
                save = save,
                liveDetails = { liveDetails(save) },
                recentDetails = { recentDetails(save) },
                expanded = expanded[save.meshFolderId] == true,
                onToggle = { expanded[save.meshFolderId] = expanded[save.meshFolderId] != true },
                onCreateNewFolder = { onCreateFolderFor(save) },
                onChooseExistingFolder = { onChooseFolderFor(save) },
                onDeclineFolder = { onDeclineFolder(save) },
                cloudEnabled = cloudPolicy.isEnabledFor(save.meshFolderId),
                cloudEditable = cloudPolicy.scope == CloudSyncScope.SELECTED_FOLDERS,
                cloudDetail = when (cloudPolicy.scope) {
                    CloudSyncScope.DISABLED -> "Disabled in global settings"
                    CloudSyncScope.SELECTED_FOLDERS -> if (cloudPolicy.isEnabledFor(save.meshFolderId)) {
                        "Enabled for this folder"
                    } else {
                        "Disabled for this folder"
                    }
                    CloudSyncScope.ALL_FOLDERS -> "Enabled by the all-folders setting"
                },
                onCloudEnabledChange = { onCloudFolderChanged(save.meshFolderId, it) },
                onOpenFolder = { onOpenFolder(save) },
                onOpenFolderSettings = { onOpenFolderSettings(save) },
                onReviewConflicts = { onReviewConflicts(save) },
            )
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val space = ScreenSpace(maxWidth, maxHeight)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = space.verticalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ScreenHeader("Folders", "Expand a folder for recent transfers and settings.", space) {
                    Button(onClick = onAddFolder) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add")
                    }
                }
                if (!space.short) Spacer(Modifier.height(8.dp))
            }
            if (space.twoPane) {
                // Two folders to a row, so a sideways screen shows twice as many before scrolling.
                items(ordered.chunked(2), key = { row -> row.joinToString("|") { it.meshFolderId } }) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        row.forEach { save -> card(save, Modifier.weight(1f)) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                items(ordered, key = { it.meshFolderId }) { save -> card(save, Modifier) }
            }
            if (folders.isEmpty()) {
                item { EmptyStateCard("No folders configured", "Add a local folder, or pair another device to receive mesh folders.") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderSettingsScreen(
    folder: SaveFolder,
    exceptions: List<SyncExceptionEventEntity>,
    onOverwriteOnlyChanged: (Boolean) -> Unit,
    onUndoException: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(folder.game) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    "Control how this folder handles files that disappear from one device.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SettingsCard {
                    SettingsSwitchRow(
                        icon = Icons.Rounded.Folder,
                        title = "Overwrite only",
                        detail = if (folder.overwriteOnly) {
                            "Files deleted outside the app are removed from this device only; other copies are kept. Renames and moves still sync."
                        } else {
                            "Deletes are synced to other devices and cloud storage"
                        },
                        checked = folder.overwriteOnly,
                        onCheckedChange = onOverwriteOnlyChanged,
                    )
                }
            }
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Text(
                        "Undoing an exception makes that file eligible again. If another device or cloud storage still has it, SyncDroid-Mesh can copy it back into this folder.",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            item {
                SectionLabel("EXCEPTED ITEMS")
            }
            if (exceptions.isEmpty()) {
                item {
                    EmptyStateCard(
                        "No exceptions",
                        if (folder.overwriteOnly) {
                            "Files deleted from this folder will appear here instead of being deleted elsewhere."
                        } else {
                            "Enable Overwrite only to keep other copies when a local file is deleted."
                        },
                    )
                }
            } else {
                items(exceptions, key = { "${it.folderId}:${it.relativePath}" }) { exception ->
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(exception.relativePath, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Excluded from future syncs",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onUndoException(exception.relativePath) }) {
                                Text("Undo")
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}

@Composable
internal fun DevicesScreen(
    localDeviceName: String,
    devices: List<PeerDevice>,
    onPairDevice: () -> Unit,
    onRemoveDevice: (String) -> Unit,
    onLeaveMesh: () -> Unit,
    leavingMesh: Boolean,
    modifier: Modifier = Modifier,
    localDeviceIcon: String? = null,
) {
    var devicePendingRemoval by remember { mutableStateOf<PeerDevice?>(null) }
    var showLeaveConfirmation by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val space = ScreenSpace(maxWidth, maxHeight)
        val header: @Composable () -> Unit = {
            ScreenHeader("Your mesh", "Every device is an equal peer. This view centres the device in your hand.", space) {
                Button(onClick = onPairDevice) {
                    Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pair")
                }
            }
        }
        val mesh: LazyListScope.() -> Unit = {
            item {
                LocalMesh(
                    currentDevice = localDeviceName,
                    peers = devices,
                    currentDeviceIcon = localDeviceIcon,
                )
            }
        }
        val deviceList: LazyListScope.() -> Unit = {
            items(devices, key = PeerDevice::deviceId) { device ->
                SwipeableDeviceRow(
                    device = device,
                    onDelete = { devicePendingRemoval = device },
                )
            }
            if (devices.isEmpty()) item { EmptyStateCard("No paired devices", "Use a six-digit code from a device already in the mesh.") }
            item {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { showLeaveConfirmation = true },
                    enabled = !leavingMesh,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (leavingMesh) "Leaving mesh…" else "Leave mesh")
                }
                Text(
                    "Leaving removes this device from the shared mesh. Your local files are not deleted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        if (space.twoPane) {
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                Box(Modifier.padding(top = space.verticalPadding, bottom = 12.dp)) { header() }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(bottom = space.verticalPadding),
                    ) { mesh() }
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(bottom = space.verticalPadding),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) { deviceList() }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = space.verticalPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item { header() }
                mesh()
                deviceList()
            }
        }
    }

    devicePendingRemoval?.let { device ->
        AlertDialog(
            onDismissRequest = { devicePendingRemoval = null },
            title = { Text("Remove ${device.name}?") },
            text = {
                Text(
                    "This signed removal will sync to the other devices. ${device.name} will no longer be able to join this mesh.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveDevice(device.deviceId)
                        devicePendingRemoval = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { devicePendingRemoval = null }) { Text("Cancel") }
            },
        )
    }

    if (showLeaveConfirmation) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirmation = false },
            title = { Text("Leave this mesh?") },
            text = {
                Text(
                    "SyncDroid-Mesh will try to announce that this device has left, then move it to a new private mesh. Other devices and your local files will not be deleted.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLeaveConfirmation = false
                        onLeaveMesh()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Leave mesh") }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirmation = false }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableDeviceRow(
    device: PeerDevice,
    onDelete: () -> Unit,
) {
    val dismissState = rememberSwipeToDismissBoxState(
        positionalThreshold = { distance -> distance * 0.35f },
    )
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.error, RoundedCornerShape(18.dp))
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                TextButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onError),
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Delete")
                }
            }
        },
        content = { DeviceRow(device) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PairingScreen(
    offer: PairingCodeOffer?,
    busy: Boolean,
    status: String?,
    currentMeshName: String,
    canStartNewMesh: Boolean,
    joinAttemptsRemaining: Int,
    joinLockedUntilMillis: Long,
    onJoin: (String) -> Unit,
    onStartNewMesh: (String) -> Unit,
    onRegenerate: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var joinCode by rememberSaveable { mutableStateOf("") }
    var showStartMeshDialog by rememberSaveable { mutableStateOf(false) }
    var meshNameDraft by rememberSaveable(currentMeshName) { mutableStateOf(currentMeshName) }
    val pairingListState = rememberLazyListState()
    val pairingScope = rememberCoroutineScope()
    val focusedJoinScrollOffset = with(LocalDensity.current) { 48.dp.roundToPx() }
    var pairingClockMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val joinLockRemainingMillis = (joinLockedUntilMillis - pairingClockMillis).coerceAtLeast(0L)
    LaunchedEffect(joinLockedUntilMillis, offer?.expiresAtMillis) {
        while (maxOf(joinLockedUntilMillis, offer?.expiresAtMillis ?: 0L) > System.currentTimeMillis()) {
            pairingClockMillis = System.currentTimeMillis()
            delay(1_000L)
        }
        pairingClockMillis = System.currentTimeMillis()
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
    val twoPane = ScreenSpace(maxWidth, maxHeight).twoPane
    val addDevice: @Composable () -> Unit = {
        SectionLabel("ADD A DEVICE TO THIS MESH")
        Spacer(Modifier.height(8.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(20.dp),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Enter this code on the new device", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(12.dp))
                Text(
                    offer?.takeUnless { it.isExpired(pairingClockMillis) }?.code?.chunked(3)?.joinToString("  ") ?: "— — —  — — —",
                    style = MaterialTheme.typography.displayMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    when {
                        offer == null -> "Preparing a pairing code…"
                        offer.isExpired(pairingClockMillis) -> "Code expired. Generate a new code to continue."
                        else -> "Expires in ${formatLockout(offer.expiresAtMillis - pairingClockMillis)}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = onRegenerate, enabled = !busy) { Text("Generate a new code") }
            }
        }
    }
    val joinMesh: @Composable () -> Unit = {
        SectionLabel("JOIN AN EXISTING MESH")
        Spacer(Modifier.height(8.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(20.dp),
        ) {
            Column(Modifier.padding(18.dp)) {
                SixDigitCodeField(
                    value = joinCode,
                    enabled = !busy,
                    onValueChange = { value ->
                        joinCode = value.filter(Char::isDigit).take(6)
                    },
                    onFocusChanged = { focused ->
                        if (focused) {
                            pairingScope.launch {
                                delay(150)
                                pairingListState.animateScrollToItem(
                                    // The item holding the code boxes: after the introduction, the
                                    // optional new-mesh card and, when stacked, the code to show.
                                    index = 1 + (if (canStartNewMesh) 1 else 0) + (if (twoPane) 0 else 1),
                                    scrollOffset = focusedJoinScrollOffset,
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { onJoin(joinCode) },
                    enabled = joinCode.length == 6 && joinLockRemainingMillis == 0L && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (busy) "Finding device…" else "Find existing device")
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (joinLockRemainingMillis > 0L) {
                        "Too many incorrect codes · try again in ${formatLockout(joinLockRemainingMillis)}"
                    } else {
                        "$joinAttemptsRemaining attempts remaining."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                status?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Pair a device") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        LazyColumn(
            state = pairingListState,
            modifier = Modifier
                .weight(1f)
                .imePadding(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    "Both devices must be on an approved local Wi-Fi network. The existing mesh member approves the new device.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (canStartNewMesh) {
                item {
                    SectionLabel("START A NEW MESH")
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Create your own mesh", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "This device becomes the first equal member; it does not become a permanent host.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(onClick = { showStartMeshDialog = true }, enabled = !busy) {
                                Text("Start mesh")
                            }
                        }
                    }
                }
            }
            if (twoPane) {
                // Sideways, the code to show and the code to enter sit side by side, so neither is a scroll away.
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) { addDevice() }
                        Column(Modifier.weight(1f)) { joinMesh() }
                    }
                }
            } else {
                item { addDevice() }
                item { joinMesh() }
            }
        }
    }
    }
    if (showStartMeshDialog) {
        AlertDialog(
            onDismissRequest = { showStartMeshDialog = false },
            title = { Text("Start a new mesh") },
            text = {
                OutlinedTextField(
                    value = meshNameDraft,
                    onValueChange = { if (it.length <= 64) meshNameDraft = it },
                    label = { Text("Mesh name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onStartNewMesh(meshNameDraft.trim())
                        showStartMeshDialog = false
                    },
                    enabled = meshNameDraft.isNotBlank(),
                ) { Text("Start mesh") }
            },
            dismissButton = {
                TextButton(onClick = { showStartMeshDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SixDigitCodeField(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
    onFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val latestValue by rememberUpdatedState(value)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnFocusChanged by rememberUpdatedState(onFocusChanged)
    Box(modifier = modifier.widthIn(max = 520.dp)) {
        AndroidView(
            factory = { context ->
                EditText(context).apply {
                    setBackgroundColor(AndroidColor.TRANSPARENT)
                    setTextColor(AndroidColor.TRANSPARENT)
                    setHintTextColor(AndroidColor.TRANSPARENT)
                    isCursorVisible = false
                    isSingleLine = true
                    inputType = InputType.TYPE_CLASS_NUMBER
                    keyListener = DigitsKeyListener.getInstance("0123456789")
                    filters = arrayOf(InputFilter.LengthFilter(6))
                    imeOptions = EditorInfo.IME_ACTION_DONE or
                        EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    hint = "Six-digit code"
                    setPadding(0, 0, 0, 0)
                    setOnFocusChangeListener { _, hasFocus ->
                        focused = hasFocus
                        latestOnFocusChanged(hasFocus)
                    }
                    doAfterTextChanged { editable ->
                        val digits = editable?.toString().orEmpty().filter(Char::isDigit).take(6)
                        if (digits != latestValue) latestOnValueChange(digits)
                    }
                }
            },
            update = { input ->
                input.isEnabled = enabled
                if (input.text.toString() != value) {
                    input.setText(value)
                    input.setSelection(value.length)
                }
            },
            modifier = Modifier.matchParentSize(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            repeat(6) { index ->
                val active = focused && index == value.length.coerceAtMost(5)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(58.dp)
                        .background(MaterialTheme.colorScheme.background, RoundedCornerShape(12.dp))
                        .border(
                            width = if (active) 2.dp else 1.dp,
                            color = if (active) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(12.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        value.getOrNull(index)?.toString().orEmpty(),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

private fun formatLockout(remainingMillis: Long): String {
    val totalSeconds = ((remainingMillis + 999L) / 1_000L).coerceAtLeast(0L)
    return "%d:%02d".format(Locale.US, totalSeconds / 60L, totalSeconds % 60L)
}

@Composable
private fun DeviceRow(device: PeerDevice) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(44.dp),
                color = if (device.online) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.surfaceVariant,
                shape = CircleShape,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        device.initials,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (device.online) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium)
                Text(device.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                if (device.online) "Online" else "Offline",
                style = MaterialTheme.typography.labelLarge,
                color = if (device.online) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileHistoryScreen(
    events: List<ActivityEventEntity>,
    folderNames: Map<String, String>,
    deviceNames: Map<String, String>,
    onRecover: suspend (ActivityEventEntity) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var recoveringEventId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val nowMillis = System.currentTimeMillis()

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("File history") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    "Files deleted by SyncDroid-Mesh are retained on this device for 30 days. Recovering a file creates a new mesh update so it returns to the other configured devices.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            error?.let { message ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(
                            message,
                            modifier = Modifier.padding(14.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            if (events.isEmpty()) {
                item {
                    EmptyStateCard(
                        title = "No file activity yet",
                        detail = "Added, updated, synced, deleted and recovered files will appear here.",
                    )
                }
            } else {
                items(events, key = ActivityEventEntity::eventId) { event ->
                    val action = runCatching { FileHistoryAction.valueOf(event.action) }.getOrNull()
                    val recoverable = action == FileHistoryAction.DELETED &&
                        event.recoveredAtMillis == null && event.recoveryPath != null &&
                        (event.recoverableUntilMillis ?: 0L) > nowMillis
                    val folderName = event.folderId?.let(folderNames::get) ?: "Unknown folder"
                    val deviceName = event.sourceDeviceId?.let(deviceNames::get)
                        ?: event.sourceDeviceId?.take(8)
                        ?: "This device"
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SettingsIcon(
                                    when (action) {
                                        FileHistoryAction.DELETED -> Icons.Rounded.Delete
                                        FileHistoryAction.RECOVERED -> Icons.Rounded.Restore
                                        FileHistoryAction.SYNCED -> Icons.Rounded.Sync
                                        else -> Icons.Rounded.History
                                    },
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        event.relativePath?.substringAfterLast('/') ?: event.title,
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(
                                        historyActionLabel(action) + " · " + formatChatTime(event.createdAtMillis),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "$folderName · $deviceName${event.sizeBytes?.let { " · ${formatConflictFileSize(it)}" }.orEmpty()}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            event.relativePath?.takeIf { it.contains('/') }?.let { path ->
                                Text(path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (action == FileHistoryAction.DELETED) {
                                Spacer(Modifier.height(8.dp))
                                when {
                                    event.recoveredAtMillis != null -> Text(
                                        "Recovered ${formatChatTime(event.recoveredAtMillis)}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    recoverable -> Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "Recoverable until ${formatHistoryDate(requireNotNull(event.recoverableUntilMillis))}",
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        TextButton(
                                            enabled = recoveringEventId == null,
                                            onClick = {
                                                recoveringEventId = event.eventId
                                                error = null
                                                scope.launch {
                                                    runCatching { onRecover(event) }
                                                        .onFailure { error = it.message ?: "Could not recover the file" }
                                                    recoveringEventId = null
                                                }
                                            },
                                        ) {
                                            Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (recoveringEventId == event.eventId) "Recovering…" else "Recover")
                                        }
                                    }
                                    // A deletion made on this device never had a recovery copy: only one that
                                    // had a window can have run out of it.
                                    event.recoverableUntilMillis?.let { it <= nowMillis } == true -> Text(
                                        "30-day recovery window expired",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    else -> Text(
                                        "Recovery copy unavailable on this device",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun historyActionLabel(action: FileHistoryAction?): String = when (action) {
    FileHistoryAction.ADDED -> "Added"
    FileHistoryAction.UPDATED -> "Updated"
    FileHistoryAction.SYNCED -> "Synced"
    FileHistoryAction.DELETED -> "Deleted"
    FileHistoryAction.RECOVERED -> "Recovered"
    null -> "Activity"
}

private fun formatHistoryDate(timestamp: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(timestamp))

@Composable
internal fun SettingsScreen(
    updateState: UpdateState,
    offlineSeedState: com.syncdroid.shared.update.OfflineSeedState,
    onUpdateAction: () -> Unit,
    onImportUpdateBundle: () -> Unit,
    onDownloadUpdateBundle: () -> Unit,
    offlineBundleBusy: Boolean,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    onOpenPowerSettings: () -> Unit,
    onOpenCloudSettings: () -> Unit,
    onOpenFileHistory: () -> Unit,
    cloudScope: CloudSyncScope,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val advancedSettings = remember(context) {
        context.getSharedPreferences("advanced_settings", Context.MODE_PRIVATE)
    }
    var offlineUpdateImportUnlocked by remember {
        mutableStateOf(advancedSettings.getBoolean("offline_update_import_unlocked", false))
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
    val space = ScreenSpace(maxWidth, maxHeight)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = space.verticalPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { ScreenHeader("Settings", "Shape how SyncDroid-Mesh behaves on this device.", space) }
        item {
            SettingsCard {
                SettingsSwitchRow(
                    icon = if (darkTheme) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                    title = "Dark mode",
                    detail = if (darkTheme) "Using the dark appearance" else "Using the light appearance",
                    checked = darkTheme,
                    onCheckedChange = onDarkThemeChange,
                )
            }
        }
        item {
            SettingsCard {
                SettingsActionRow(
                    icon = Icons.Rounded.Cloud,
                    title = "Cloud sync",
                    detail = when (cloudScope) {
                        CloudSyncScope.DISABLED -> "Off"
                        CloudSyncScope.SELECTED_FOLDERS -> "Selected folder by folder"
                        CloudSyncScope.ALL_FOLDERS -> "Enabled for all folders"
                    },
                    onClick = onOpenCloudSettings,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                SettingsActionRow(
                    icon = Icons.Rounded.History,
                    title = "File history",
                    detail = "Updates, sync activity and 30-day recovery",
                    onClick = onOpenFileHistory,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                SettingsActionRow(
                    icon = Icons.Rounded.BatterySaver,
                    title = "Power & discovery",
                    detail = "Wi-Fi rules, schedules and ping windows",
                    onClick = onOpenPowerSettings,
                )
            }
        }
        item {
            SettingsCard {
                SettingsActionRow(
                    icon = Icons.Rounded.Info,
                    title = "About SyncDroid-Mesh",
                    detail = "Created by Fullm3t41 · version ${BuildConfig.VERSION_NAME} · GNU GPLv3",
                    showChevron = false,
                    onClick = {},
                )
            }
        }
        item { UpdateCard(updateState, onUpdateAction) }
        item {
            SettingsCard {
                SettingsActionRow(
                    icon = Icons.Rounded.Settings,
                    title = "Advanced update options",
                    detail = "Prepare and import updates for offline devices",
                    onClick = {
                        offlineUpdateImportUnlocked = !offlineUpdateImportUnlocked
                        advancedSettings.edit().putBoolean("offline_update_import_unlocked", offlineUpdateImportUnlocked).apply()
                    },
                )
            }
        }
        if (offlineUpdateImportUnlocked) {
            item {
                SettingsCard {
                    SettingsActionRow(
                        icon = Icons.Rounded.Cloud,
                        title = "Prepare updates for offline devices",
                        detail = offlineSeedState.description,
                        enabled = !offlineBundleBusy && !offlineSeedState.preparing,
                        onClick = onDownloadUpdateBundle,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    SettingsActionRow(
                        icon = Icons.Rounded.SystemUpdateAlt,
                        title = "Import offline update bundle",
                        detail = "Choose a signed .sdu file; verified outdated bundles are deleted",
                        onClick = onImportUpdateBundle,
                        enabled = !offlineBundleBusy && !offlineSeedState.preparing,
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun UpdateCard(state: UpdateState, onClick: () -> Unit) {
    val activeGreen = Color(0xFFB9EED8)
    val highlight = state is UpdateState.Available || state is UpdateState.Ready
    val progress = (state as? UpdateState.Downloading)?.progress ?: 0f
    val enabled = state !is UpdateState.Checking && state !is UpdateState.Downloading
    val title = when (state) {
        is UpdateState.Available -> "Update available"
        is UpdateState.Downloading -> "Downloading update"
        is UpdateState.Ready -> "Update ready"
        is UpdateState.Checking -> "Checking for updates"
        is UpdateState.UpToDate -> "SyncDroid-Mesh is up to date"
        is UpdateState.Failed -> if (state.updateStillAvailable) "Update download paused" else "Update check unavailable"
        is UpdateState.Idle -> "Software update"
    }
    val detail = when (state) {
        is UpdateState.Available -> "Version ${state.manifest.version} · Tap to download"
        is UpdateState.Downloading -> "${(state.progress * 100).toInt()}% · ${state.source.name}"
        is UpdateState.Ready -> "Version ${state.manifest.version} · Tap to install"
        is UpdateState.Checking -> "Looking for the latest GitHub release"
        is UpdateState.UpToDate -> "Version ${state.currentVersion} · Tap to check again"
        is UpdateState.Failed -> "${state.message} · Tap to retry"
        is UpdateState.Idle -> "Version ${state.currentVersion} · Tap to check"
    }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (highlight) activeGreen.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surface,
        ),
    ) {
        Box {
            if (state is UpdateState.Downloading) {
                Canvas(Modifier.fillMaxWidth(progress).height(74.dp)) {
                    drawRect(activeGreen.copy(alpha = 0.34f))
                }
            }
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.size(42.dp),
                    color = if (highlight || state is UpdateState.Downloading) activeGreen.copy(alpha = 0.32f)
                    else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(13.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudSyncSettingsScreen(
    accounts: com.syncdroid.app.cloud.AndroidCloudAccounts,
    accountRevision: Int,
    cloudProgress: com.syncdroid.app.cloud.CloudProgress,
    onConnect: (com.syncdroid.shared.cloud.CloudProvider) -> Unit,
    onDisconnect: (com.syncdroid.shared.cloud.CloudProvider) -> Unit,
    onSyncNow: () -> Unit,
    policy: CloudSyncPolicy,
    onScopeChanged: (CloudSyncScope) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Cloud sync") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    "Choose whether cloud sync is disabled, selected folder by folder, or inherited by every mesh folder.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SectionLabel("CLOUD COVERAGE")
                Spacer(Modifier.height(8.dp))
                SettingsCard {
                    CloudScopeRow(
                        title = "Off",
                        detail = "Keep all files on the local mesh",
                        selected = policy.scope == CloudSyncScope.DISABLED,
                        onClick = { onScopeChanged(CloudSyncScope.DISABLED) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    CloudScopeRow(
                        title = "Folder by folder",
                        detail = "Each expanded folder card has its own cloud switch",
                        selected = policy.scope == CloudSyncScope.SELECTED_FOLDERS,
                        onClick = { onScopeChanged(CloudSyncScope.SELECTED_FOLDERS) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    CloudScopeRow(
                        title = "All folders",
                        detail = "Cloud sync is inherited by every current and future folder",
                        selected = policy.scope == CloudSyncScope.ALL_FOLDERS,
                        onClick = { onScopeChanged(CloudSyncScope.ALL_FOLDERS) },
                    )
                }
            }
            item {
                SectionLabel("ACCOUNTS")
                Spacer(Modifier.height(8.dp))
                SettingsCard {
                    com.syncdroid.shared.cloud.CloudProvider.entries.forEach { provider ->
                        val connected = remember(accountRevision, provider) { accounts.connected(provider) }
                        SettingsActionRow(Icons.Rounded.Cloud, provider.displayName,
                            if (connected) "Connected · select to disconnect" else if (accounts.configured(provider)) "Sign in to your cloud account" else "Sign-in is not available in this build yet",
                            onClick = { if (connected) onDisconnect(provider) else onConnect(provider) },
                            enabled = !cloudProgress.busy && accounts.configured(provider))
                    }
                    SettingsActionRow(Icons.Rounded.Cloud, "Sync cloud now", cloudProgress.message,
                        onClick = onSyncNow, enabled = !cloudProgress.busy && policy.scope != CloudSyncScope.DISABLED &&
                            com.syncdroid.shared.cloud.CloudProvider.entries.any(accounts::connected))
                }
            }
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Text(
                        "Already-paired devices can exchange encrypted files through the same cloud account on different networks. Off registered Wi-Fi, use Sync cloud now to pull and push changes. Automatic cloud checks run only on registered Wi-Fi.",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudScopeRow(
    title: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.size(24.dp),
            shape = CircleShape,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        ) {
            if (selected) Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PowerSettingsScreen(
    onBack: () -> Unit,
    wifiPolicy: WifiSyncPolicy,
    discoveryPolicy: DiscoveryPolicy,
    onDiscoveryPolicyChanged: (DiscoveryPolicy) -> Unit,
    onOpenWifiRules: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interval = discoveryPolicy.intervalMinutes
    val windowDuration = if (discoveryPolicy.windowSeconds < 60) {
        "${discoveryPolicy.windowSeconds} seconds"
    } else {
        "${discoveryPolicy.windowSeconds / 60} minutes"
    }
    val scheduleNow by produceState(initialValue = LocalDateTime.now()) {
        while (true) {
            val now = LocalDateTime.now()
            val millisToNextMinute = ((60 - now.second) * 1_000L - now.nano / 1_000_000L)
                .coerceAtLeast(100L)
            delay(millisToNextMinute)
            value = LocalDateTime.now()
        }
    }
    val windows = alignedDiscoveryWindows(
        scheduleNow,
        intervalMinutes = interval,
        windowSeconds = discoveryPolicy.windowSeconds,
        count = 3,
    )
    val showWindowDates = interval >= 24 * 60 || windows.any {
        it.start.toLocalDate() != scheduleNow.toLocalDate()
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Power & discovery") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    "Coordinate short discovery windows so sleeping devices still have time to meet.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SettingsCard {
                    SettingsSwitchRow(
                        icon = Icons.Rounded.BatterySaver,
                        title = "Always-on discovery",
                        detail = "Keep looking for peers 24/7, ideal for plugged-in devices",
                        checked = discoveryPolicy.alwaysOnDiscovery,
                        onCheckedChange = {
                            onDiscoveryPolicyChanged(discoveryPolicy.copy(scheduledDiscoveryEnabled = !it))
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    SettingsActionRow(
                        icon = Icons.Rounded.Wifi,
                        title = "Wi-Fi sync switch",
                        detail = "${wifiPolicy.enabledNetworkCount()} registered networks enabled",
                        onClick = onOpenWifiRules,
                    )
                }
            }
            item {
                SectionLabel("DISCOVERY INTERVAL")
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier.alpha(if (discoveryPolicy.alwaysOnDiscovery) 0.38f else 1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiscoveryPolicy.SUPPORTED_INTERVALS.sorted().chunked(4).forEach { intervalRow ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            intervalRow.forEach { minutes ->
                                IntervalButton(
                                    minutes = minutes,
                                    selected = interval == minutes,
                                    enabled = !discoveryPolicy.alwaysOnDiscovery,
                                    onClick = {
                                        onDiscoveryPolicyChanged(
                                            discoveryPolicy.copy(intervalMinutes = minutes, windowSecondsOverride = null),
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
            item {
                SectionLabel("DISCOVERY WINDOW")
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.alpha(if (discoveryPolicy.alwaysOnDiscovery) 0.38f else 1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiscoveryPolicy.SUPPORTED_WINDOWS_SECONDS.sorted().forEach { seconds ->
                        WindowButton(
                            seconds = seconds,
                            selected = discoveryPolicy.windowSeconds == seconds,
                            enabled = !discoveryPolicy.alwaysOnDiscovery,
                            onClick = {
                                onDiscoveryPolicyChanged(discoveryPolicy.copy(windowSecondsOverride = seconds))
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            item {
                SettingsCard {
                    if (discoveryPolicy.alwaysOnDiscovery) {
                        SettingsInfoRow(Icons.Rounded.Sync, "Discovery status", "Always active in the background")
                    } else {
                        SettingsInfoRow(Icons.Rounded.Schedule, "Rendezvous starts", windows.first().startLabel(showWindowDates))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                        SettingsInfoRow(Icons.Rounded.Schedule, "Following ping", windows[1].startLabel(showWindowDates))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                        SettingsInfoRow(Icons.Rounded.Sync, "Discovery window", windowDuration)
                    }
                }
            }
            if (!discoveryPolicy.alwaysOnDiscovery) item {
                SectionLabel("UPCOMING WINDOWS")
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    windows.forEachIndexed { index, window ->
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(15.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 15.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    modifier = Modifier.size(28.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = CircleShape,
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("${index + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                }
                                Spacer(Modifier.width(11.dp))
                                Text(window.label(showWindowDates), style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.weight(1f))
                                Text("active $windowDuration", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Spacer(Modifier.width(11.dp))
                        Text(
                            if (discoveryPolicy.alwaysOnDiscovery) {
                                "Discovery stays available continuously, including while SyncDroid-Mesh is in the background. This uses more power and is best suited to plugged-in devices. Your scheduled settings are preserved for later."
                            } else {
                                "Rendezvous times share a midnight-based calendar on every device. The 48-hour cadence runs on alternating midnights and the weekly cadence runs Monday at 00:00. Fresh installs check every three hours, and discovery windows can remain open for 5, 10 or 15 minutes. Your selected window is $windowDuration."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun IntervalButton(
    minutes: Int,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(14.dp),
    ) {
        // The tick sits beside the label: above it, the chosen button stood taller than its row.
        Row(
            modifier = Modifier.padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) Icon(Icons.Rounded.Check, null, modifier = Modifier.size(15.dp))
            Text(intervalButtonLabel(minutes), style = MaterialTheme.typography.labelLarge)
        }
    }
}

private fun intervalButtonLabel(minutes: Int): String = when {
    minutes == 7 * 24 * 60 -> "1 wk"
    minutes % (24 * 60) == 0 -> "${minutes / 60} hr"
    minutes % 60 == 0 -> "${minutes / 60} hr"
    else -> "$minutes min"
}

@Composable
private fun WindowButton(
    seconds: Long,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) Icon(Icons.Rounded.Check, null, modifier = Modifier.size(15.dp))
            Text(if (seconds < 60) "${seconds}s" else "${seconds / 60} min", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(content = content)
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIcon(icon)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    detail: String,
    onClick: () -> Unit,
    showChevron: Boolean = true,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIcon(icon)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showChevron) {
            Spacer(Modifier.width(12.dp))
            Text("›", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsInfoRow(icon: ImageVector, title: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIcon(icon)
        Spacer(Modifier.width(13.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SettingsIcon(icon: ImageVector) {
    Surface(
        modifier = Modifier.size(40.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StorageAccessDialog(
    onDismiss: () -> Unit,
    onGrantAccess: () -> Unit,
    onUseSystemPicker: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose how to browse") },
        text = {
            Text(
                "Allow full file access to use SyncDroid-Mesh's built-in file manager and create folders. " +
                    "If you prefer not to, Android's folder picker will be used instead.",
            )
        },
        confirmButton = { TextButton(onClick = onGrantAccess) { Text("Allow built-in manager") } },
        dismissButton = { TextButton(onClick = onUseSystemPicker) { Text("Use system picker") } },
    )
}

private fun folderDisplayName(context: Context, uri: Uri): String {
    val displayName = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
    return displayName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast(':')?.takeIf { it.isNotBlank() }
        ?: "Selected folder"
}

@RequiresApi(Build.VERSION_CODES.R)
private fun manageAllFilesIntent(context: Context): Intent = Intent(
    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
    Uri.Builder().scheme("package").opaquePart(context.packageName).build(),
)

private fun JSONArray.toStringList(): List<String> =
    List(length()) { index -> getString(index) }

@Composable
private fun EmptyStateCard(title: String, detail: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.padding(18.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun String.initials(): String = trim()
    .split(Regex("\\s+"))
    .filter(String::isNotBlank)
    .take(2)
    .joinToString("") { it.take(1).uppercase() }
    .ifBlank { "?" }

private const val LEAVE_MESH_ANNOUNCEMENT_TIMEOUT_MILLIS = 30_000L
