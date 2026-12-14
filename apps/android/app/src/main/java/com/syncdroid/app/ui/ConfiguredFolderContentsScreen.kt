package com.syncdroid.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.syncdroid.app.data.FileVersionEntity
import com.syncdroid.app.model.SaveFolder
import com.syncdroid.app.storage.ConfiguredFolderEntry
import com.syncdroid.app.storage.configuredFolderSource
import com.syncdroid.app.storage.parentFolderPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ConfiguredFolderContentsScreen(
    folder: SaveFolder,
    deviceNames: Map<String, String>,
    loadVersions: suspend () -> List<FileVersionEntity>,
    onExclude: suspend (List<String>) -> Unit,
    onDelete: suspend (List<String>) -> Unit,
    onDeleteEverywhere: suspend (List<String>, Boolean) -> Unit,
    onFilesChanged: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Indexed files removed from this device only (for example deleted outside the app); other devices keep them. */
    loadRemovedPaths: suspend () -> Set<String> = { emptySet() },
    onDeleteRemovedEverywhere: suspend (String) -> Unit = {},
    onAllowSyncAgain: suspend (String) -> Unit = {},
) {
    val context = LocalContext.current
    val sourceResult = remember(folder.path) { runCatching { configuredFolderSource(context, folder.path) } }
    val source = sourceResult.getOrNull()
    val scope = rememberCoroutineScope()
    var currentDirectory by remember(folder.meshFolderId) { mutableStateOf("") }
    var entries by remember(folder.meshFolderId) { mutableStateOf<List<ConfiguredFolderEntry>?>(null) }
    var versions by remember(folder.meshFolderId) { mutableStateOf<Map<String, FileVersionEntity>>(emptyMap()) }
    var selectedPaths by remember(folder.meshFolderId) { mutableStateOf<Set<String>>(emptySet()) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(sourceResult.exceptionOrNull()?.message) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showPermanentDeleteDialog by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var removedPaths by remember(folder.meshFolderId) { mutableStateOf<Set<String>>(emptySet()) }
    var removedTarget by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(currentDirectory, refreshKey, source) {
        if (source == null) return@LaunchedEffect
        entries = null
        var leftEmptyFolder = false
        runCatching {
            val removed = loadRemovedPaths()
            val listed = withContext(Dispatchers.IO) {
                runCatching { source.list(currentDirectory) }.getOrElse { failure ->
                    // A folder that now holds only files removed from this device no longer exists on disk.
                    when {
                        removed.any { it.startsWith("$currentDirectory/") } -> emptyList()
                        // Gone from disk with nothing removed left in it (its last removed file was just dealt with): go up.
                        currentDirectory.isNotBlank() -> {
                            leftEmptyFolder = true
                            emptyList()
                        }
                        else -> throw failure
                    }
                }
            }
            Triple(listed, loadVersions(), removed)
        }.onSuccess { (listed, indexed, removed) ->
            if (leftEmptyFolder) {
                currentDirectory = parentFolderPath(currentDirectory)
                return@LaunchedEffect
            }
            entries = listed
            versions = indexed.associateBy(FileVersionEntity::relativePath)
            removedPaths = removed
            error = null
        }.onFailure {
            entries = emptyList()
            error = it.message ?: "Could not open this folder"
        }
    }

    fun navigateBack() {
        when {
            selectedPaths.isNotEmpty() -> selectedPaths = emptySet()
            currentDirectory.isNotBlank() -> currentDirectory = parentFolderPath(currentDirectory)
            else -> onBack()
        }
    }

    BackHandler { if (!removing) navigateBack() }

    fun removeSelected(exclude: Boolean, everywhere: Boolean = false, permanent: Boolean = false) {
        val paths = selectedPaths.toList()
        if (paths.isEmpty() || source == null) return
        scope.launch {
            removing = true
            runCatching {
                if (exclude) onExclude(paths)
                if (everywhere) onDeleteEverywhere(paths, permanent) else onDelete(paths)
            }.onSuccess {
                selectedPaths = emptySet()
                showDeleteDialog = false
                showPermanentDeleteDialog = false
                refreshKey++
                onFilesChanged()
            }.onFailure {
                error = it.message ?: "Could not remove the selected files"
                showDeleteDialog = false
                showPermanentDeleteDialog = false
            }
            removing = false
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(if (selectedPaths.isEmpty()) folder.game else "${selectedPaths.size} selected")
                },
                navigationIcon = {
                    IconButton(onClick = ::navigateBack, enabled = !removing) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        floatingActionButton = {
            if (selectedPaths.isNotEmpty()) {
                Surface(
                    modifier = Modifier.size(56.dp).combinedClickable(
                        enabled = !removing,
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClickLabel = "Delete selected files",
                        onLongClickLabel = "Permanently delete from all devices",
                        onClick = { showDeleteDialog = true },
                        onLongClick = { showPermanentDeleteDialog = true },
                    ),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                    shadowElevation = 6.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete selected files")
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Text(
                        if (currentDirectory.isBlank()) "Folder contents" else currentDirectory,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "Hold a file to select it. Hold the bin to permanently delete the selection across all devices. Synced from identifies the device that made the latest edit. Hold a removed file to delete it from all devices.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    error?.let {
                        Text(
                            it,
                            modifier = Modifier.padding(top = 10.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            when (val visibleEntries = entries) {
                null -> item { Text("Loading…", modifier = Modifier.padding(20.dp)) }
                else -> {
                    val removedEntries = removedEntriesIn(currentDirectory, removedPaths, visibleEntries)
                    if (visibleEntries.isEmpty() && removedEntries.isEmpty() && error == null) {
                        item {
                            Text(
                                "This folder is empty.",
                                modifier = Modifier.padding(20.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(visibleEntries, key = ConfiguredFolderEntry::relativePath) { entry ->
                        val selected = entry.relativePath in selectedPaths
                        Surface(
                            color = if (selected) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {
                                        if (entry.isDirectory && selectedPaths.isEmpty()) {
                                            currentDirectory = entry.relativePath
                                        } else if (!entry.isDirectory && selectedPaths.isNotEmpty()) {
                                            selectedPaths = if (selected) {
                                                selectedPaths - entry.relativePath
                                            } else {
                                                selectedPaths + entry.relativePath
                                            }
                                        }
                                    },
                                    onLongClick = {
                                        if (!entry.isDirectory) selectedPaths = selectedPaths + entry.relativePath
                                    },
                                ),
                        ) {
                            FolderContentRow(entry, versions[entry.relativePath], deviceNames)
                        }
                        HorizontalDivider(modifier = Modifier.padding(start = 68.dp))
                    }
                    items(removedEntries, key = { "removed:${it.relativePath}" }) { entry ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    enabled = !removing,
                                    onClickLabel = if (entry.isDirectory) "Open ${entry.name}" else null,
                                    onLongClickLabel = if (entry.isDirectory) null else "Delete ${entry.name} from all devices",
                                    onClick = {
                                        if (entry.isDirectory && selectedPaths.isEmpty()) currentDirectory = entry.relativePath
                                    },
                                    onLongClick = { if (!entry.isDirectory) removedTarget = entry.relativePath },
                                ),
                        ) {
                            RemovedContentRow(entry, versions[entry.relativePath], deviceNames)
                        }
                        HorizontalDivider(modifier = Modifier.padding(start = 68.dp))
                    }
                }
            }
        }
    }

    if (showPermanentDeleteDialog) {
        AlertDialog(
            onDismissRequest = { if (!removing) showPermanentDeleteDialog = false },
            title = { Text("Permanently delete from all devices?") },
            text = {
                Column {
                    Text("Delete ${selectedPaths.size} selected file(s) and their SyncDroid recovery copies on every device’s next sync? This cannot be undone through File history. Independently edited copies require conflict review. All devices need this app version; cloud-provider backups or trash may remain.")
                    if (removing) RemovingIndicator()
                }
            },
            confirmButton = {
                TextButton(enabled = !removing, onClick = { removeSelected(exclude = false, everywhere = true, permanent = true) }) {
                    Text("Delete permanently", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(enabled = !removing, onClick = { showPermanentDeleteDialog = false }) { Text("Cancel") } },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { if (!removing) showDeleteDialog = false },
            title = { Text("Remove ${selectedPaths.size} ${if (selectedPaths.size == 1) "file" else "files"}?") },
            text = {
                Column {
                    Text("Delete from all devices applies on each device’s next sync, including cloud sync, even in overwrite-only folders. Independently edited copies need conflict review. Recovery copies are kept for 30 days.")
                    Text("Delete using folder rule follows the folder setting: normal folders share the deletion; overwrite-only folders keep the other copies.", modifier = Modifier.padding(top = 10.dp))
                    if (folder.supportsFolderSettings) {
                        Text(
                            "Delete & exclude also records exceptions so these paths are not restored by future syncs. You can undo them in Folder settings.",
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                    if (removing) RemovingIndicator()
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { removeSelected(exclude = false, everywhere = true) }, enabled = !removing) {
                        Text("Delete from all devices", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { removeSelected(exclude = false) }, enabled = !removing) {
                        Text("Delete using folder rule", color = MaterialTheme.colorScheme.error)
                    }
                    if (folder.supportsFolderSettings) {
                        TextButton(onClick = { removeSelected(exclude = true) }, enabled = !removing) {
                            Text("Delete & exclude", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }, enabled = !removing) { Text("Cancel") }
            },
        )
    }

    removedTarget?.let { path ->
        fun act(action: suspend (String) -> Unit, failure: String) {
            scope.launch {
                removing = true
                runCatching { action(path) }
                    .onSuccess { refreshKey++; onFilesChanged() }
                    .onFailure { error = it.message ?: failure }
                removedTarget = null
                removing = false
            }
        }
        AlertDialog(
            onDismissRequest = { if (!removing) removedTarget = null },
            title = { Text("Delete ${path.substringAfterLast('/')} from all devices?") },
            text = {
                Column {
                    Text("This file was removed from this device only, so other devices still have it.")
                    Text(
                        "Delete from all devices applies on each device’s next sync, including cloud sync, even in overwrite-only folders. Independently edited copies need conflict review. Recovery copies are kept for 30 days.",
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    if (removing) RemovingIndicator()
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { act(onDeleteRemovedEverywhere, "Could not delete this file") }, enabled = !removing) {
                        Text("Delete from all devices", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { act(onAllowSyncAgain, "Could not allow syncing again") }, enabled = !removing) {
                        Text("Allow syncing again")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { removedTarget = null }, enabled = !removing) { Text("Cancel") }
            },
        )
    }
}

/** A file removed from this device only, or a folder that now holds only such files. */
internal data class RemovedFolderEntry(val name: String, val relativePath: String, val isDirectory: Boolean)

/**
 * The removed-from-this-device entries to show in [currentDirectory]: its own removed files, plus a folder for
 * each subfolder that no longer exists on disk but still holds removed files. Anything [listed] on disk wins.
 */
internal fun removedEntriesIn(
    currentDirectory: String,
    removedPaths: Set<String>,
    listed: List<ConfiguredFolderEntry>,
): List<RemovedFolderEntry> {
    val prefix = if (currentDirectory.isBlank()) "" else "$currentDirectory/"
    val listedNames = listed.mapTo(mutableSetOf(), ConfiguredFolderEntry::name)
    val files = mutableListOf<RemovedFolderEntry>()
    val folders = sortedSetOf<String>()
    for (path in removedPaths) {
        if (!path.startsWith(prefix)) continue
        val rest = path.removePrefix(prefix)
        val name = rest.substringBefore('/')
        if (name.isBlank() || name in listedNames) continue
        if ('/' in rest) folders += name else files += RemovedFolderEntry(name, path, isDirectory = false)
    }
    return folders.map { RemovedFolderEntry(it, prefix + it, isDirectory = true) } + files.sortedBy { it.name.lowercase() }
}

@Composable
private fun RemovedContentRow(entry: RemovedFolderEntry, version: FileVersionEntity?, deviceNames: Map<String, String>) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile,
            contentDescription = null,
            modifier = Modifier.size(28.dp),
            tint = muted.copy(alpha = 0.5f),
        )
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.name, style = MaterialTheme.typography.titleSmall, color = muted)
            Text(
                if (entry.isDirectory) "Holds files removed from this device" else "Removed from this device · other devices keep it",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
            if (!entry.isDirectory) {
                Text("Synced from: ${editorName(version, deviceNames)}", style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }
    }
}

/** Shown in a delete dialog while its buttons are disabled, so the wait does not look like a hang. */
@Composable
private fun RemovingIndicator() {
    Text(
        "Removing…",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 14.dp),
    )
    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
}

@Composable
private fun FolderContentRow(
    entry: ConfiguredFolderEntry,
    version: FileVersionEntity?,
    deviceNames: Map<String, String>,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile,
            contentDescription = null,
            modifier = Modifier.size(28.dp),
            tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.name, style = MaterialTheme.typography.titleSmall)
            if (entry.isDirectory) {
                Text("Folder", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    "${formatSize(entry.sizeBytes)} · Last edited ${formatDate(entry.modifiedAtMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Synced from: ${editorName(version, deviceNames)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun editorName(version: FileVersionEntity?, deviceNames: Map<String, String>): String {
    val deviceId = version?.originDeviceId?.takeIf(String::isNotBlank) ?: return "Not indexed yet"
    return deviceNames[deviceId] ?: "Unknown device · ${deviceId.take(8)}"
}

private fun formatDate(millis: Long): String = if (millis <= 0) {
    "Unknown"
} else {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
}
