package com.synctosh.app.ui

import com.synctosh.app.mesh.LocalFolderBindingState
import com.synctosh.app.mesh.MeshFolder
import kotlinx.coroutines.flow.flowOf
import com.syncdroid.shared.ui.FolderTransferHistory
import com.syncdroid.shared.ui.FolderLiveTransfers
import com.syncdroid.shared.sync.TransferDirection
import com.syncdroid.shared.sync.RecentFileTransfer
import com.syncdroid.shared.sync.FolderTransferEntry
import com.syncdroid.shared.sync.LiveFileTransfer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.synctosh.app.mesh.CloudAccountStatus
import com.synctosh.app.mesh.VisiblePairingOffer
import com.synctosh.app.model.MeshPeer
import com.synctosh.app.model.ThemeMode
import com.syncdroid.shared.cloud.CloudProvider
import com.syncdroid.shared.cloud.CloudSyncPolicy
import com.syncdroid.shared.cloud.CloudSyncScope
import com.syncdroid.shared.update.UpdateState
import java.io.File
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** UI interaction regressions; OS integrations are tested on their native platforms. */
@OptIn(ExperimentalTestApi::class)
class UiWorkflowTest {
    @Test fun pastedPairingCodeCanBeSubmittedWithEnter() = runComposeUiTest {
        var joined: String? = null
        setContent { SyncToshTheme(ThemeMode.Light) {
            JoinMeshDialog(5, false, null, {}, { joined = it })
        } }
        onNode(hasSetTextAction()).performTextInput("123 456")
        onNodeWithText("Join", substring = false).assertIsEnabled()
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        runOnIdle { assertEquals("123456", joined) }
    }

    @Test fun clearingCodeAndLockoutPreventPairing() = runComposeUiTest {
        var attempts by mutableStateOf(5)
        var joined = false
        setContent { SyncToshTheme(ThemeMode.Dark) {
            JoinMeshDialog(attempts, false, null, {}, { joined = true })
        } }
        onNode(hasSetTextAction()).performTextInput("123456")
        onNode(hasSetTextAction()).performTextClearance()
        onNodeWithText("Join", substring = false).assertIsNotEnabled()
        onNode(hasSetTextAction()).performTextInput("12345")
        onNodeWithText("Join", substring = false).assertIsNotEnabled()
        onNode(hasSetTextAction()).performTextInput("6")
        runOnIdle { attempts = 0 }
        onNodeWithText("Join", substring = false).assertIsNotEnabled()
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        runOnIdle { assertEquals(false, joined) }
    }

    @Test fun pairingInProgressDisablesDuplicateSubmission() = runComposeUiTest {
        var busy by mutableStateOf(false)
        var submissions = 0
        setContent { SyncToshTheme(ThemeMode.Light) {
            JoinMeshDialog(5, busy, null, {}, { submissions++; busy = true })
        } }
        onNode(hasSetTextAction()).performTextInput("123456")
        onNodeWithText("Join", substring = false).performClick()
        onNodeWithText("Pairing…").assertIsNotEnabled()
        onNodeWithText("Cancel").assertIsNotEnabled()
        onNode(hasSetTextAction()).assertDoesNotExist()
        runOnIdle { assertEquals(1, submissions) }
    }

    @Test fun expiredOfferDoesNotDisplayAnUnusableCode() = runComposeUiTest {
        setContent { SyncToshTheme(ThemeMode.Light) {
            PairingOfferDialog(VisiblePairingOffer("123456", 0L), {})
        } }
        onNodeWithText("This code has expired.", substring = true).assertIsDisplayed()
        onNodeWithText("123  456").assertDoesNotExist()
    }

    @Test fun firstRunOffersBothSetupPaths() = runComposeUiTest {
        var start = false
        var join = false
        setContent { ReviewSurface {
            SyncScreen("My computer", emptyList(), emptyList(), null, "Ready to sync",
                false, true, {}, {}, {}, { start = true }, { join = true })
        } }
        onNodeWithText("Start a mesh").performClick()
        onNodeWithText("Join with code").performClick()
        onNodeWithText("Sync now").assertDoesNotExist()
        runOnIdle { assertTrue(start && join) }
    }

    @Test fun folderCreationRequiresMeshSetup() = runComposeUiTest {
        var hasMesh by mutableStateOf(false)
        var added = false
        setContent { ReviewSurface {
            FoldersScreen(emptyList(), hasMesh, CloudSyncPolicy(), { added = true }, {}, {}, {},
                { _, _ -> }, { emptyList() }, { _, _, _ -> }, { _, _ -> })
        } }
        onNodeWithText("Add", substring = false).assertIsNotEnabled()
        runOnIdle { hasMesh = true }
        onNodeWithText("Add", substring = false).performClick()
        runOnIdle { assertTrue(added) }
    }

    @Test fun folderTransferRemainsVisibleWhenCollapsedAndHistoryOpensAboveSettings() = runComposeUiTest {
        val peers = mapOf("odin" to "Odin2 Mini")
        val file = LiveFileTransfer("saves/slot-01.sav", TransferDirection.Receiving, 2_097_152, "saves", 16_777_216, 8_388_608)
        val recent = RecentFileTransfer("saves", "profiles/player-one.sav", "odin", TransferDirection.Receiving, 4096, "hash")
        val rows = flowOf(listOf(FolderTransferEntry(recent, true)))
        var removed: RecentFileTransfer? = null
        val folder = MeshFolder("saves", "group", "Game saves", emptyList(), emptyList(), "odin",
            LocalFolderBindingState.CONFIGURED, "/Users/test/Game saves")
        setContent { ReviewSurface {
            FoldersScreen(listOf(folder), true, CloudSyncPolicy(), {}, {}, {}, {}, { _, _ -> },
                { emptyList() }, { _, _, _ -> }, { _, _ -> },
                liveDetails = { FolderLiveTransfers(it.folderId, mapOf("odin" to file), peers) },
                recentDetails = { FolderTransferHistory(it.folderId, peers, { rows }, true) { value -> removed = value } })
        } }
        onNodeWithText("50% ·", substring = true, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Recent transfers", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Game saves", useUnmergedTree = true).performClick()
        onNodeWithText("Received from Odin2 Mini", useUnmergedTree = true).assertIsDisplayed()
        saveScreenshot("folder-transfers")
        onNodeWithContentDescription("Remove profiles/player-one.sav from this device").performClick()
        onNodeWithText("Remove", substring = false).performClick()
        runOnIdle { assertEquals(recent, removed) }
    }

    @Test fun fileRemovedFromThisDeviceCanBeDeletedFromAllDevicesByLongPressOrRightClick() = runComposeUiTest {
        val removed = com.synctosh.app.mesh.ManagedFile("saves/old.sav", null, "Odin2 Mini",
            onThisDevice = false, removedFromThisDevice = true)
        val deleted = mutableListOf<Pair<String, Boolean>>()
        val restored = mutableListOf<String>()
        setContent { ReviewSurface {
            ManageFilesDialog("Game saves", { listOf(removed) }, { path, all -> deleted += path to all },
                { restored += it }, {})
        } }
        onNodeWithText("Removed from this device · other devices keep it").assertIsDisplayed()

        // A long press opens the usual delete confirmation; only the mesh-wide choice applies.
        onNodeWithText("old.sav").performTouchInput { longClick() }
        onNodeWithText("Delete from this device").assertIsNotEnabled()
        onNodeWithText("Cancel").performClick()
        runOnIdle { assertTrue(deleted.isEmpty()) }

        // Right-click offers the same, plus allowing it to sync here again.
        onNodeWithText("old.sav").performMouseInput { rightClick() }
        // The menu item, beside the button already in the row.
        onAllNodesWithText("Allow syncing again").assertCountEquals(2)
        onNodeWithText("Delete from all devices…").performClick()
        onNodeWithText("Delete from all devices").performClick()
        runOnIdle { assertEquals(listOf("saves/old.sav" to true), deleted) }
    }

    @Test fun folderSwitchChoosesWhetherOutsideDeletesKeepOtherCopies() = runComposeUiTest {
        var keep by mutableStateOf(true)
        val changes = mutableListOf<Pair<String, Boolean>>()
        setContent { ReviewSurface {
            KeepOtherCopiesRow(MeshFolder("saves", "group", "Game saves", emptyList(), emptyList(), "odin",
                LocalFolderBindingState.CONFIGURED, "/saves", keepOtherCopiesOnLocalDelete = keep)) { id, value ->
                changes += id to value; keep = value
            }
        } }
        onNodeWithText("removes it from this", substring = true).assertIsDisplayed()
        onNode(isToggleable()).assertIsOn().performClick()
        onNodeWithText("Deleting a file outside the app deletes it on every device").assertIsDisplayed()
        runOnIdle { assertEquals(listOf("saves" to false), changes) }
    }

    @Test fun removingADeviceIsDiscoverableAndRequiresConfirmation() = runComposeUiTest {
        var removed: String? = null
        setContent { ReviewSurface {
            DevicesScreen("My computer", listOf(MeshPeer("phone", "Phone", false)),
                {}, {}, {}, { removed = it }, true)
        } }
        onNodeWithContentDescription("Options for Phone").performScrollTo().performClick()
        onNodeWithText("Delete", substring = false).performClick()
        onNodeWithText("Delete Phone?").assertIsDisplayed()
        runOnIdle { assertEquals(null, removed) }
        onNodeWithText("Cancel").performClick()
        runOnIdle { assertEquals(null, removed) }
        onNodeWithContentDescription("Options for Phone").performClick()
        onNodeWithText("Delete", substring = false).performClick()
        onNodeWithText("Delete", substring = false).performClick()
        runOnIdle { assertEquals("phone", removed) }
    }

    @Test fun chatEnterSendsAndClearsTheDraft() = runComposeUiTest {
        var message: String? = null
        var mesh by mutableStateOf(false)
        setContent { ReviewSurface {
            ChatScreen(emptyList(), "me", emptyMap(), mesh, { message = it }, {}, {}, {}, { null })
        } }
        onNodeWithText("Send").assertIsNotEnabled()
        onNodeWithContentDescription("Attach a file").assertIsNotEnabled()
        runOnIdle { mesh = true }
        onNode(hasSetTextAction()).performTextInput("Hello mesh")
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        runOnIdle { assertEquals("Hello mesh", message) }
        onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        onNodeWithText("Send").assertIsNotEnabled()
    }

    @Test fun settingsActionsAndAppearanceAreReachable() = runComposeUiTest {
        val opened = mutableListOf<String>()
        var mode by mutableStateOf(ThemeMode.Light)
        setContent { ReviewSurface(mode) { ReviewSettings(mode, { mode = it }, { opened += it }) } }
        onNodeWithText("Dark", substring = false).performClick()
        runOnIdle { assertEquals(ThemeMode.Dark, mode) }
        for (label in listOf("Cloud sync", "File conflicts", "File history", "Power & discovery", "Background operation")) {
            onNodeWithText(label, substring = false).performScrollTo().performClick()
        }
        runOnIdle { assertEquals(listOf("cloud", "conflicts", "history", "power", "background"), opened) }
        onNodeWithText("Advanced update options").performScrollTo().performClick()
        onNodeWithText("Import offline update bundle").performScrollTo().assertIsDisplayed()
        onNodeWithText("About SyncTosh").performScrollTo().assertHasNoClickAction()
    }

    @Test fun meshDiagramShowsDeviceNamesAtLargeTextSizes() = runComposeUiTest {
        setContent { ReviewSurface(width = 420, fontScale = 1.5f) {
            LocalMeshView("My personal computer", listOf(MeshPeer("phone", "Work phone", true)), {})
        } }
        onNodeWithText("My personal computer").assertIsDisplayed()
        onNodeWithText("Work phone").assertIsDisplayed()
        saveScreenshot("mesh-large-text")
    }

    @Test fun wideSyncScreenKeepsEqualMapAndFolderColumnsAndActionsOnTheRight() =
        runDesktopComposeUiTest(width = 1140, height = 720) {
            var active by mutableStateOf(false)
            val folder = MeshFolder("saves", "group", "Game saves", emptyList(), emptyList(), "odin",
                LocalFolderBindingState.CONFIGURED, "/Users/demo/Game saves", 1_796_561_680_000L)
            val screenshots = folder.copy(folderId = "pictures", displayName = "Screenshots",
                localPath = "/Users/demo/Screenshots", lastFileSyncMillis = 1_796_553_600_000L)
            val file = LiveFileTransfer("profiles/slot-03.sav", TransferDirection.Receiving,
                2_621_440L, "saves", 160_000_000L, 67_200_000L)
            setContent { ReviewSurface(ThemeMode.Dark, width = 1140, height = 720) {
                SyncScreen("MacBook Air",
                    listOf(MeshPeer("odin", "Odin2 Mini", true, syncing = active, syncProgress = if (active) 0.42f else null),
                        MeshPeer("spare", "Windows PC", true), MeshPeer("fold", "Fold 5", false),
                        MeshPeer("tablet", "Tablet", false)),
                    listOf(screenshots, folder), "My mesh", "Files are up to date", false, true, {}, {}, {}, {}, {},
                    fileTransfers = if (active) mapOf("odin" to file) else emptyMap())
            } }
            val viewport = onNodeWithTag("viewport").fetchSemanticsNode().boundsInRoot
            val sync = onNodeWithText("Sync now")
            val close = onNodeWithText("Close to menu bar")
            val syncBounds = sync.fetchSemanticsNode().boundsInRoot
            val closeBounds = close.fetchSemanticsNode().boundsInRoot
            assertTrue(syncBounds.left > viewport.center.x && closeBounds.right > viewport.right - 50)
            sync.assertIsEnabled()
            saveScreenshot("sync-layout-idle")
            runOnIdle { active = true }
            sync.assertIsNotEnabled()
            close.assertIsEnabled()
            assertEquals(syncBounds, sync.fetchSemanticsNode().boundsInRoot)
            assertEquals(closeBounds, close.fetchSemanticsNode().boundsInRoot)
            val map = onNodeWithTag("sync-device-web").fetchSemanticsNode().boundsInRoot
            val folders = onNodeWithTag("sync-active-folders").fetchSemanticsNode().boundsInRoot
            assertTrue(map.right < folders.left)
            assertEquals(map.top, folders.top)
            assertTrue(kotlin.math.abs(map.width - folders.width) <= 1f)
            onNodeWithText("profiles/slot-03.sav").assertIsDisplayed()
            onNodeWithText("42% ·", substring = true).assertIsDisplayed()
            saveScreenshot("sync-layout-active")
        }

    @Test fun syncControlsStayInPlaceAndActiveFolderStaysVisibleDuringTransfer() = runComposeUiTest {
        var transfers by mutableStateOf(emptyMap<String, LiveFileTransfer>())
        val folder = MeshFolder("saves", "group", "Game saves", emptyList(), emptyList(), "odin",
            LocalFolderBindingState.CONFIGURED, "/saves")
        setContent { ReviewSurface(width = 800) {
            SyncScreen("Desktop", listOf(MeshPeer("odin", "Odin", true)), listOf(folder), "My mesh",
                "Ready to sync", false, true, {}, {}, {}, {}, {}, fileTransfers = transfers)
        } }
        val sync = onNodeWithText("Sync now")
        val close = onNodeWithText("Close to menu bar")
        fun actionBounds() = listOf(sync, close).map { it.fetchSemanticsNode().boundsInRoot }
        val idleBounds = actionBounds()
        sync.assertIsEnabled()
        runOnIdle { transfers = mapOf("odin" to LiveFileTransfer("nested/slot.sav", TransferDirection.Receiving,
            2_097_152L, "saves", 100L, 50L)) }
        sync.assertIsNotEnabled()
        close.assertIsEnabled()
        assertEquals(idleBounds, actionBounds())
        val screen = onNode(hasScrollToIndexAction())
        screen.performScrollToNode(hasText("Game saves"))
        onNodeWithText("Game saves").assertIsDisplayed()
        // The folder section must follow the device diagram in the same scrolling column.
        val device = onNodeWithText("Desktop").fetchSemanticsNode().boundsInRoot
        val heading = onNodeWithText("ACTIVE FOLDERS").fetchSemanticsNode().boundsInRoot
        assertTrue(heading.top >= device.bottom)
        screen.performScrollToNode(hasText("50%", substring = true))
        onNodeWithText("nested/slot.sav").assertIsDisplayed()
        onNodeWithText("50%", substring = true).assertIsDisplayed()
        runOnIdle { transfers = emptyMap() }
        screen.performScrollToNode(hasText("Game saves"))
        onNodeWithText("Game saves").assertIsDisplayed()
        screen.performScrollToIndex(0)
        sync.assertIsEnabled()
        assertEquals(idleBounds, actionBounds())
    }

    @Test fun syncActionsFitANarrowWindowWithLargeText() = runComposeUiTest {
        setContent { ReviewSurface(width = 420, fontScale = 1.5f) {
            SyncScreen("My computer", emptyList(), emptyList(), "Family mesh",
                "Ready to sync", false, true, {}, {}, {}, {}, {})
        } }
        val bounds = onNodeWithTag("viewport").fetchSemanticsNode().boundsInRoot
        val sync = onNodeWithText("Sync now").fetchSemanticsNode().boundsInRoot
        saveScreenshot("sync-narrow-large-text")
        assertTrue(sync.left >= bounds.left && sync.right <= bounds.right, "Sync action clipped: $sync in $bounds")
        val title = onNodeWithText("Ready to sync").fetchSemanticsNode().boundsInRoot
        assertTrue(title.width >= 150f, "Status text squeezed to ${title.width}px")
    }

    @Test fun mainAndSettingsScreensRenderInBothThemes() = runComposeUiTest {
        var mode by mutableStateOf(ThemeMode.Light)
        var screen by mutableStateOf("sync")
        setContent { ReviewSurface(mode) {
            when (screen) {
                "sync" -> SyncScreen("My computer", emptyList(), emptyList(), null,
                    "Ready to sync", false, true, {}, {}, {}, {}, {})
                "folders" -> FoldersScreen(emptyList(), false, CloudSyncPolicy(), {}, {}, {}, {},
                    { _, _ -> }, { emptyList() }, { _, _, _ -> }, { _, _ -> })
                "devices" -> DevicesScreen("My computer", listOf(MeshPeer("phone", "Phone", true)), {}, {}, {}, {}, true)
                "chat" -> ChatScreen(emptyList(), "me", emptyMap(), true, {}, {}, {}, {}, { null })
                "settings" -> ReviewSettings(mode)
                "cloud" -> CloudSyncSettingsScreen(CloudSyncPolicy(), emptyList(), {}, { _, _ -> },
                    CloudProvider.entries.map { CloudAccountStatus(it, true, false) }, false, {}, "Ready", {}, {}, {})
                "background" -> BackgroundOperationScreen(false, false, {}, {}, {})
                "power" -> PowerDiscoveryScreen(15, 300L, false, "Home Wi-Fi", setOf("Home Wi-Fi"), {}, {}, {}, {}, {}, {})
                "history" -> FileHistoryScreen(emptyList(), emptyList(), emptyMap(), false, null, {}, {})
            }
        } }
        for (theme in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            for (page in listOf("sync", "folders", "devices", "chat", "settings", "cloud", "background", "power", "history")) {
                runOnIdle { mode = theme; screen = page }
                onNodeWithTag("viewport").assertIsDisplayed()
                saveScreenshot("${theme.name.lowercase()}-$page")
            }
        }
    }

    private fun ComposeUiTest.saveScreenshot(name: String) {
        val bitmap = onNodeWithTag("viewport").captureToImage()
        val output = File("build/ui-review/$name.png").apply { parentFile.mkdirs() }
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.encodeToData()!!.use { output.writeBytes(it.bytes) }
        }
    }
}

@Composable
private fun ReviewSurface(mode: ThemeMode = ThemeMode.Light, width: Int = 980, fontScale: Float = 1f, height: Int = 720, content: @Composable () -> Unit) {
    SyncToshTheme(mode) {
        CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
            Surface(Modifier.size(width.dp, height.dp).clipToBounds().testTag("viewport"), color = MaterialTheme.colorScheme.background) { content() }
        }
    }
}

@Composable
private fun ReviewSettings(mode: ThemeMode, onTheme: (ThemeMode) -> Unit = {}, onOpen: (String) -> Unit = {}) {
    SettingsScreen(updateState = UpdateState.Idle("1.2.16"), onUpdateAction = {}, onImportUpdateBundle = {},
        onDownloadUpdateBundle = {}, offlineUpdateImportUnlocked = false, onOfflineUpdateImportUnlocked = {},
        themeMode = mode, onThemeModeChanged = onTheme, onOpenPowerSettings = { onOpen("power") },
        onOpenFileHistory = { onOpen("history") }, conflictCount = 0, onOpenConflicts = { onOpen("conflicts") },
        cloudScope = CloudSyncScope.DISABLED,
        onOpenCloudSettings = { onOpen("cloud") }, launchAtLogin = false, noBackgroundService = false,
        onOpenBackgroundSettings = { onOpen("background") })
}
