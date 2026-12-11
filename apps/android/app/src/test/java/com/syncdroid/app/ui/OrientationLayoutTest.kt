package com.syncdroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.syncdroid.app.cloud.CloudSyncPolicy
import com.syncdroid.app.cloud.CloudSyncScope
import com.syncdroid.app.data.ChatMessageEntity
import com.syncdroid.app.data.ConflictEntity
import com.syncdroid.app.data.FileVersionEntity
import com.syncdroid.app.data.RemoteFileVersionEntity
import com.syncdroid.app.sync.ConflictVersionDetails
import com.syncdroid.app.model.PeerDevice
import com.syncdroid.app.model.SaveFolder
import com.syncdroid.app.model.SaveStatus
import com.syncdroid.app.ui.theme.SyncDroidTheme
import com.syncdroid.shared.sync.LiveFileTransfer
import com.syncdroid.shared.sync.TransferDirection
import com.syncdroid.shared.update.OfflineSeedState
import com.syncdroid.shared.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A phone held upright. */
private const val PHONE = "w393dp-h852dp"
/** An Odin 2 Mini held sideways: 832 x 468 dp, less the status bar. */
private const val HANDHELD = "w832dp-h444dp-land"
/** A Retroid Pocket 2S: a 3.5 inch 4:3 screen. */
private const val SMALL_HANDHELD = "w427dp-h320dp-land"
/** A tablet or unfolded phone held upright. */
private const val TABLET = "w850dp-h1080dp"

/**
 * The app is used upright on phones and sideways on handhelds. These tests draw every main tab at
 * both shapes, save the pictures to build/ui-review, and hold the layout rules that make each work.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = PHONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrientationLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val peers = listOf(
        PeerDevice("mac", "Studio MacBook Air", "On this Wi-Fi", true, "SM"),
        PeerDevice("thor", "AYN Thor", "Previously connected", false, "AT", lastOnlineAtMillis = 1_796_500_000_000L),
        PeerDevice("fold", "Fold 5", "Previously connected", false, "F5", lastOnlineAtMillis = 1_796_400_000_000L),
        PeerDevice("pc", "HARRIS3080TI", "Previously connected", false, "H", lastOnlineAtMillis = 1_796_300_000_000L),
        PeerDevice("rp", "Retroid Pocket 2S", "Previously connected", false, "RP", lastOnlineAtMillis = 1_787_000_000_000L),
    )
    private val folders = listOf("SyncDroid", "Bios", "states", "Game saves", "Screenshots", "PS2 memory cards", "Switch saves")
        .mapIndexed { index, name ->
            SaveFolder(name, "/storage/emulated/0/$name", 0, "Last file sync 12/7/26 9:${10 + index} PM", 2,
                SaveStatus.Synced, meshFolderId = "folder-$index")
        }
    private val messages = listOf(
        ChatMessageEntity("1", "mesh", "pc", "Uploaded the new shader pack to Bios.", 1_796_300_000_000L, ""),
        ChatMessageEntity("2", "mesh", "fold", "https://example.org/a/long/link/that/someone/pasted", 1_796_400_000_000L, ""),
        ChatMessageEntity("3", "mesh", "me", "Thanks, syncing the Odin now.", 1_796_500_000_000L, ""),
    )

    @Test fun phoneKeepsTheBottomBarAndASingleColumn() {
        showApp()
        assertBottomBar()
        val device = compose.onNodeWithText("Odin2 Mini").getUnclippedBoundsInRoot()
        val status = compose.onNodeWithText("Local mesh online").getUnclippedBoundsInRoot()
        assertTrue("The mesh follows its status on a phone", device.top >= status.bottom)
        saveEveryTab("phone")
    }

    @Test
    @Config(qualifiers = HANDHELD)
    fun handheldMovesNavigationToTheSideAndShowsFoldersBesideTheMesh() {
        showApp()
        assertSideRail()
        // Everything that matters on the Sync tab is on the first screen without scrolling.
        val height = compose.onRoot().getUnclippedBoundsInRoot().bottom
        val action = compose.onNodeWithText("Sync now").assertIsDisplayed().getUnclippedBoundsInRoot()
        val device = compose.onNodeWithText("Odin2 Mini").assertIsDisplayed().getUnclippedBoundsInRoot()
        val active = compose.onNodeWithText("ACTIVE FOLDERS").assertIsDisplayed().getUnclippedBoundsInRoot()
        val firstFolder = compose.onNodeWithText("SyncDroid").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Folders sit beside the mesh", active.left >= device.right)
        assertTrue("The first folder is on the first screen", firstFolder.bottom <= height)
        assertTrue("Sync now stays at the right edge", action.left > active.left)
        saveEveryTab("handheld")
    }

    @Test
    @Config(qualifiers = HANDHELD)
    fun handheldShowsTransfersWithoutScrolling() {
        val transfer = LiveFileTransfer("profiles/slot-03.sav", TransferDirection.Receiving,
            2_621_440L, "folder-3", 160_000_000L, 67_200_000L)
        showApp(transfers = mapOf("mac" to transfer), status = "Sync in progress")
        compose.onNodeWithText("profiles/slot-03.sav").assertIsDisplayed()
        compose.onNodeWithText("42% ·", substring = true).assertIsDisplayed()
        save("handheld-sync-active")
    }

    @Test
    @Config(qualifiers = SMALL_HANDHELD)
    fun smallHandheldKeepsEveryTabReachable() {
        showApp()
        assertSideRail()
        MainTab.entries.forEach { compose.onNodeWithText(it.label).assertIsDisplayed() }
        saveEveryTab("small-handheld")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun uprightTabletKeepsFoldersBelowTheMesh() {
        showApp()
        assertBottomBar()
        val device = compose.onNodeWithText("Odin2 Mini").getUnclippedBoundsInRoot()
        assertTrue(compose.onNodeWithText("ACTIVE FOLDERS").getUnclippedBoundsInRoot().top >= device.bottom)
        save("tablet-sync")
    }

    @Test
    @Config(qualifiers = HANDHELD)
    fun handheldConflictReviewShowsBothVersionsAndEveryChoice() {
        showConflict()
        listOf("On Odin2 Mini", "From AYN Thor", "Keep this device's version", "Keep AYN Thor version", "Keep both", "Review later")
            .forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        val local = compose.onNodeWithText("On Odin2 Mini").getUnclippedBoundsInRoot()
        val remote = compose.onNodeWithText("From AYN Thor").getUnclippedBoundsInRoot()
        assertTrue("The two versions are side by side", remote.left > local.right)
        saveScreen("handheld-conflict")
    }

    @Test fun phoneConflictReviewShowsBothVersionsAndEveryChoice() {
        showConflict()
        listOf("On Odin2 Mini", "From AYN Thor", "Keep this device's version", "Keep AYN Thor version", "Keep both", "Review later")
            .forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        saveScreen("phone-conflict")
    }

    @Test
    @Config(qualifiers = HANDHELD)
    fun handheldSecondaryScreens() {
        var screen by mutableStateOf(0)
        val root = java.nio.file.Files.createTempDirectory("storage").toFile().apply { resolve("Emulation/saves").mkdirs() }
        compose.setContent {
            SyncDroidTheme(darkTheme = true) {
                MainScaffold(MainTab.Settings, {}, showNavigation = false, keyboardVisible = false) { padding ->
                    val modifier = Modifier.padding(padding)
                    when (screen) {
                        0 -> PairingScreen(null, false, null, "My mesh", false, 5, 0L, {}, {}, {}, {}, modifier)
                        1 -> PowerSettingsScreen({}, com.syncdroid.app.wifi.WifiSyncPolicy(),
                            com.syncdroid.app.scheduling.DiscoveryPolicy(), {}, {}, modifier)
                        2 -> FileHistoryScreen(emptyList(), emptyMap(), emptyMap(), {}, {}, modifier)
                        3 -> FileManagerScreen(listOf(com.syncdroid.app.storage.ManagedStorageRoot("test", "Storage", root, false)),
                            onBack = {}, onFolderSelected = { _, _, _ -> }, modifier = modifier)
                        4 -> FilterEditorScreen("Game saves", com.syncdroid.app.storage.SyncFilterRules(), {}, {}, modifier)
                        else -> WifiRulesScreen({}, {}, modifier)
                    }
                }
            }
        }
        listOf("pairing", "power", "history", "file-manager", "filters", "wifi").forEachIndexed { index, name ->
            compose.runOnIdle { screen = index }
            compose.waitForIdle()
            save("handheld-$name")
        }
    }

    private fun showConflict() {
        val local = FileVersionEntity("folder-3", "Pokemon HeartGold/profiles/slot-03.sav", "file", 524_288, 1_796_500_000_000L,
            "a1b2c3d4e5f60718293a4b5c6d7e8f90", null, false, "{}", "me", 4)
        val remote = RemoteFileVersionEntity("folder-3", "thor", local.relativePath, "file", 524_800, 1_796_503_000_000L,
            "0f9e8d7c6b5a41322314051607182930", null, "thor", false, "{}", 9)
        val conflict = ConflictEntity("c", "folder-3", local.relativePath, "l", "r", "OPEN", 1_796_503_100_000L, null)
        compose.setContent {
            SyncDroidTheme(darkTheme = true) {
                MainScaffold(MainTab.Sync, {}, showNavigation = true, keyboardVisible = false) { padding ->
                    Tab(MainTab.Sync, emptyMap(), "Files are up to date", Modifier.padding(padding))
                }
                ConflictReviewDialog(
                    ConflictVersionDetails(conflict, local, remote, "Pokemon HeartGold/profiles/slot-03 (Odin2 Mini).sav"),
                    remainingCount = 2, localDeviceName = "Odin2 Mini",
                    deviceNames = mapOf("me" to "Odin2 Mini", "thor" to "AYN Thor"), resolving = false, error = null,
                    onKeepLocal = {}, onKeepRemote = {}, onKeepBoth = {}, onDismiss = {},
                )
            }
        }
    }

    /** Dialogs are separate windows, so the screen is captured rather than the activity's own view. */
    private fun saveScreen(name: String) {
        val output = File("build/ui-review/$name.png").apply { parentFile?.mkdirs() }
        val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun assertSideRail() {
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val tabs = MainTab.entries.map { compose.onNodeWithText(it.label).getUnclippedBoundsInRoot() }
        assertTrue("Tabs are stacked down the start edge", tabs.all { it.right < root.right / 4 })
        assertEquals(tabs.sortedBy { it.top }, tabs)
        assertTrue(tabs.zipWithNext().all { (above, below) -> below.top >= above.bottom })
    }

    private fun assertBottomBar() {
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val tabs = MainTab.entries.map { compose.onNodeWithText(it.label).getUnclippedBoundsInRoot() }
        assertTrue("Tabs run along the bottom", tabs.all { it.top > root.bottom * 3 / 4 })
        assertEquals(tabs.sortedBy { it.left }, tabs)
    }

    private fun saveEveryTab(shape: String) {
        MainTab.entries.forEach { tab ->
            compose.onNodeWithText(tab.label).performClick()
            save("$shape-${tab.label.lowercase()}")
        }
    }

    private fun showApp(transfers: Map<String, LiveFileTransfer> = emptyMap(), status: String = "Files are up to date") {
        compose.setContent {
            var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(MainTab.Sync) }
            SyncDroidTheme(darkTheme = true) {
                MainScaffold(tab, { tab = it }, showNavigation = true, keyboardVisible = false) { padding ->
                    Tab(tab, transfers, status, Modifier.padding(padding))
                }
            }
        }
    }

    @Composable
    private fun Tab(tab: MainTab, transfers: Map<String, LiveFileTransfer>, status: String, modifier: Modifier) {
        when (tab) {
            MainTab.Sync -> SyncScreen(
                fileTransfers = transfers, statusText = status, currentDeviceName = "Odin2 Mini", syncAllowed = true,
                wifiGateEnabled = true, currentSsid = "Home Wi-Fi",
                peers = if (transfers.isEmpty()) peers else peers.map {
                    if (it.deviceId == "mac") it.copy(syncing = true, syncProgress = 0.42f) else it
                },
                folders = folders, reviewCount = 0, onReviewConflicts = {}, onRenameCurrentDevice = {}, onSyncNow = {},
                onPairDevice = {}, modifier = modifier,
            )
            MainTab.Folders -> FoldersScreen(folders, emptySet(), liveDetails = {}, recentDetails = {}, onAddFolder = {},
                cloudPolicy = CloudSyncPolicy(), onCloudFolderChanged = { _, _ -> }, onOpenFolder = {},
                onOpenFolderSettings = {}, onReviewConflicts = {}, modifier = modifier)
            MainTab.Devices -> DevicesScreen("Odin2 Mini", peers, onPairDevice = {}, onRemoveDevice = {}, onLeaveMesh = {},
                leavingMesh = false, modifier = modifier)
            MainTab.Chat -> ChatScreen(messages, "me", peers.associate { it.deviceId to it.name }, onSend = {}, onAttach = {},
                onOpenAttachment = {}, modifier = modifier)
            MainTab.Settings -> SettingsScreen(UpdateState.Idle("1.2.22"), OfflineSeedState(), onUpdateAction = {},
                onImportUpdateBundle = {}, onDownloadUpdateBundle = {}, offlineBundleBusy = false, darkTheme = true,
                onDarkThemeChange = {}, onOpenPowerSettings = {}, onOpenCloudSettings = {}, onOpenFileHistory = {},
                cloudScope = CloudSyncScope.DISABLED, modifier = modifier)
        }
    }

    private fun save(name: String) {
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val output = File("build/ui-review/$name.png").apply { parentFile?.mkdirs() }
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
