package com.syncdroid.app.ui

import com.syncdroid.app.cloud.CloudSyncPolicy
import com.syncdroid.app.model.SaveStatus
import com.syncdroid.app.model.SaveFolder
import kotlinx.coroutines.flow.flowOf
import com.syncdroid.shared.ui.FolderTransferHistory
import com.syncdroid.shared.ui.FolderLiveTransfers
import com.syncdroid.shared.sync.TransferDirection
import com.syncdroid.shared.sync.RecentFileTransfer
import com.syncdroid.shared.sync.FolderTransferEntry
import com.syncdroid.shared.sync.LiveFileTransfer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.syncdroid.app.model.PeerDevice
import com.syncdroid.app.ui.components.LocalMesh
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.syncdroid.app.storage.ManagedStorageRoot
import com.syncdroid.app.ui.theme.SyncDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val files = TemporaryFolder()

    @Test fun clearingTheNativeCodeInputDisablesJoin() {
        compose.setContent {
            SyncDroidTheme { Surface {
                PairingScreen(null, false, null, "My mesh", false, 5, 0L, {}, {}, {}, {})
            } }
        }
        compose.onNodeWithText("Find existing device").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { codeInput().setText("123456") }
        compose.onNodeWithText("Find existing device").assertIsEnabled()
        saveScreenshot("pairing-code-light")
        compose.runOnIdle { codeInput().setText("") }
        compose.onNodeWithText("Find existing device").assertIsNotEnabled()
    }

    @Test fun joiningDisablesInputAndDuplicateAttempts() {
        var busy by mutableStateOf(false)
        val submitted = mutableListOf<String>()
        compose.setContent {
            SyncDroidTheme(darkTheme = true) { Surface {
                PairingScreen(null, busy, null, "My mesh", false, 5, 0L,
                    { submitted += it; busy = true }, {}, {}, {})
            } }
        }
        compose.onNodeWithText("Find existing device").performScrollTo()
        compose.runOnIdle { codeInput().setText("123456") }
        compose.onNodeWithText("Find existing device").performClick()
        compose.onNodeWithText("Finding device…").assertIsNotEnabled()
        saveScreenshot("pairing-busy-dark")
        compose.runOnIdle {
            assertEquals(listOf("123456"), submitted)
            assertFalse(codeInput().isEnabled)
        }
    }

    @Test fun systemBackTraversesFolderBeforeLeavingPicker() {
        val root = files.newFolder("Storage")
        root.resolve("Child/Nested").mkdirs()
        var exits = 0
        compose.setContent {
            SyncDroidTheme { Surface {
                FileManagerScreen(listOf(ManagedStorageRoot("test", "Storage", root, false)),
                    onBack = { exits++ }, onFolderSelected = { _, _, _ -> })
            } }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Child").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Child").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Nested").fetchSemanticsNodes().isNotEmpty() }
        saveScreenshot("folder-picker-child")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Child").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(0, exits) }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test fun meshLabelsKeepTheirSpaceAtLargeFontSizes() {
        val names = listOf("Family gaming handheld", "Fold 5", "Living room tablet", "Retroid Pocket 2S")
        val peers = names.mapIndexed { index, name ->
            PeerDevice(index.toString(), name, "", index == 0, name.take(2), syncing = index == 0, syncProgress = 0.42f)
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                SyncDroidTheme { LocalMesh("Odin2 Mini", peers, modifier = Modifier.width(340.dp).verticalScroll(rememberScrollState())) }
            }
        }
        // A phone-width map shows the short "42%" in the device's pill.
        val labels = (names + "Odin2 Mini" + "42%").map {
            compose.onNodeWithText(it, substring = it == "42%", useUnmergedTree = true).getUnclippedBoundsInRoot()
        }
        labels.forEachIndexed { i, a ->
            for (b in labels.take(i)) {
                org.junit.Assert.assertTrue("Overlapping labels: $a and $b",
                    a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top)
            }
        }
        saveScreenshot("mesh-large-text")
    }

    @Test
    @Config(qualifiers = "w850dp-h1080dp")
    fun syncScreenPreviewKeepsFoldersBelowTheMeshAndTheActionOnTheRight() {
        var active by mutableStateOf(false)
        val folder = SaveFolder("Game saves", "/storage/Game saves", 0, "Last file sync 12/6/26, 10:48 PM",
            2, SaveStatus.Synced, meshFolderId = "saves")
        val screenshots = folder.copy(game = "Screenshots", path = "/storage/Screenshots", meshFolderId = "pictures",
            updatedOn = "Last file sync 12/6/26, 9:05 PM", lastFileSyncMillis = 1_796_553_600_000L)
        val file = LiveFileTransfer("profiles/slot-03.sav", TransferDirection.Sending,
            2_621_440L, "saves", 160_000_000L, 67_200_000L)
        compose.setContent {
            SyncDroidTheme(darkTheme = true) { Surface {
                SyncScreen(
                    fileTransfers = if (active) mapOf("mac" to file) else emptyMap(),
                    statusText = if (active) "Sync in progress" else "Files are up to date",
                    currentDeviceName = "Odin2 Mini", syncAllowed = true, wifiGateEnabled = true, currentSsid = "Home Wi-Fi",
                    peers = listOf(PeerDevice("mac", "MacBook Air", "", true, "MA", syncing = active,
                        syncProgress = if (active) 0.42f else null), PeerDevice("pc", "Windows PC", "", true, "WP"),
                        PeerDevice("fold", "Fold 5", "", false, "F5"), PeerDevice("tablet", "Tablet", "", false, "T")),
                    folders = listOf(folder, screenshots), reviewCount = 0, onReviewConflicts = {}, onRenameCurrentDevice = {},
                    onSyncNow = {}, onPairDevice = {},
                )
            } }
        }
        val sync = compose.onNodeWithText("Sync now")
        val bounds = sync.getUnclippedBoundsInRoot()
        assertTrue(bounds.left > compose.onRoot().getUnclippedBoundsInRoot().right / 2)
        sync.assertIsEnabled()
        saveScreenshot("sync-layout-idle")
        compose.runOnIdle { active = true }
        sync.assertIsNotEnabled()
        assertEquals(bounds, sync.getUnclippedBoundsInRoot())
        val device = compose.onNodeWithText("Odin2 Mini").getUnclippedBoundsInRoot()
        assertTrue(compose.onNodeWithText("ACTIVE FOLDERS").getUnclippedBoundsInRoot().top >= device.bottom)
        compose.onNodeWithText("profiles/slot-03.sav").assertIsDisplayed()
        compose.onNodeWithText("42% ·", substring = true).assertIsDisplayed()
        saveScreenshot("sync-layout-active")
    }

    @Test fun folderArrowShowsPeerAndConfirmsLocalRemoval() {
        val peers = mapOf("odin" to "Odin2 Mini")
        val file = LiveFileTransfer("saves/slot-01.sav", TransferDirection.Receiving, 2_097_152, "saves", 16_777_216, 8_388_608)
        val recent = RecentFileTransfer("saves", "profiles/player-one.sav", "odin", TransferDirection.Receiving, 4096, "hash")
        val rows = flowOf(listOf(FolderTransferEntry(recent, true)))
        var removed: RecentFileTransfer? = null
        val folder = SaveFolder("Game saves", "/storage/saves", 0, "Today at 10:15", 2, SaveStatus.Syncing, meshFolderId = "saves")
        compose.setContent {
            SyncDroidTheme { Surface {
                FoldersScreen(listOf(folder), setOf("saves"),
                    liveDetails = { FolderLiveTransfers(it.meshFolderId, mapOf("odin" to file), peers) },
                    recentDetails = { FolderTransferHistory(it.meshFolderId, peers, { rows }, true) { value -> removed = value } },
                    onAddFolder = {}, cloudPolicy = CloudSyncPolicy(), onCloudFolderChanged = { _, _ -> },
                    onOpenFolder = {}, onOpenFolderSettings = {}, onReviewConflicts = {})
            } }
        }
        compose.onNodeWithText("50% ·", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Recent transfers", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Expand", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Received from Odin2 Mini", useUnmergedTree = true).assertIsDisplayed()
        saveScreenshot("folder-transfers")
        compose.onNodeWithContentDescription("Remove profiles/player-one.sav from this device").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(null, removed) }
        compose.onNodeWithContentDescription("Remove profiles/player-one.sav from this device").performClick()
        compose.onNodeWithText("Remove", substring = false).performClick()
        compose.runOnIdle { assertEquals(recent, removed) }
    }

    @Test fun folderContentsListFilesRemovedFromThisDeviceAndHoldingOneDeletesItEverywhere() {
        val root = files.newFolder("Removed")
        root.resolve("kept.sav").writeText("level 2")
        val folder = SaveFolder("Game saves", root.path, 0, "Today", 2, SaveStatus.Synced, meshFolderId = "saves")
        val deletedEverywhere = mutableListOf<String>()
        val allowed = mutableListOf<String>()
        var removed by mutableStateOf(setOf("gone.sav", "old/slot.sav"))
        compose.setContent {
            SyncDroidTheme { Surface {
                ConfiguredFolderContentsScreen(
                    folder = folder, deviceNames = emptyMap(), loadVersions = { emptyList() },
                    onExclude = {}, onDelete = {}, onDeleteEverywhere = { _, _ -> },
                    onFilesChanged = {}, onBack = {},
                    loadRemovedPaths = { removed },
                    onDeleteRemovedEverywhere = { deletedEverywhere += it; removed = removed - it },
                    onAllowSyncAgain = { allowed += it; removed = removed - it },
                )
            } }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("gone.sav").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("kept.sav").assertExists()
        compose.onAllNodesWithText("Removed from this device · other devices keep it").assertCountEquals(1)
        compose.onNodeWithText("Holds files removed from this device").assertExists()
        saveScreenshot("folder-contents-removed")

        // Holding a removed file asks before deleting it across the mesh.
        compose.onNodeWithText("gone.sav").performTouchInput { longClick() }
        compose.onNodeWithText("Delete gone.sav from all devices?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(deletedEverywhere.isEmpty()) }
        compose.onNodeWithText("gone.sav").performTouchInput { longClick() }
        compose.onNodeWithText("Delete from all devices").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("gone.sav").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(listOf("gone.sav"), deletedEverywhere) }

        // A folder that only holds removed files opens even though it is gone from disk.
        compose.onNodeWithText("old").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("slot.sav").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("slot.sav").performTouchInput { longClick() }
        compose.onNodeWithText("Allow syncing again").performClick()
        compose.runOnIdle { assertEquals(listOf("old/slot.sav"), allowed) }
        // Nothing is left in that folder, so the list goes back up instead of showing an error.
        compose.waitUntil(5_000) { compose.onAllNodesWithText("kept.sav").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("The selected location is not a folder").assertDoesNotExist()
    }

    @Test fun removedEntriesSkipNamesStillOnDisk() {
        val listed = listOf(com.syncdroid.app.storage.ConfiguredFolderEntry("back.sav", "a/back.sav", false, 1, 1))
        assertEquals(
            listOf(
                RemovedFolderEntry("deep", "a/deep", isDirectory = true),
                RemovedFolderEntry("gone.sav", "a/gone.sav", isDirectory = false),
            ),
            removedEntriesIn("a", setOf("a/gone.sav", "a/back.sav", "a/deep/x.sav", "a/deep/y.sav", "b/other.sav"), listed),
        )
    }

    private fun codeInput(): EditText = requireNotNull(findEditText(compose.activity.window.decorView))

    private fun saveScreenshot(name: String) {
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val output = File("build/ui-review/$name.png").apply { parentFile?.mkdirs() }
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun findEditText(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) findEditText(view.getChildAt(index))?.let { return it }
        }
        return null
    }
}
