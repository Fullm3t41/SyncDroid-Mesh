package com.syncdroid.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.syncdroid.shared.sync.FolderTransferEntry
import com.syncdroid.shared.sync.LiveFileTransfer
import com.syncdroid.shared.sync.RecentFileTransfer
import com.syncdroid.shared.sync.TransferDirection
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
internal fun FolderLiveTransfers(folderId: String, active: Map<String, LiveFileTransfer>, devices: Map<String, String>) {
    active.filterValues { it.folderId == folderId }.forEach { (peerId, file) ->
        FileTransferCard(file, devices[peerId] ?: peerId.take(8), modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
internal fun FileTransferCard(file: LiveFileTransfer, peer: String, folderName: String? = null, modifier: Modifier = Modifier) {
    Surface(modifier = modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.10f),
        contentColor = MaterialTheme.colorScheme.onSurface, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            folderName?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            Text(file.path, style = MaterialTheme.typography.titleSmall)
            Text(file.detail(peer), style = MaterialTheme.typography.bodySmall)
            val fraction = file.fraction
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.secondary,
                    trackColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f))
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondary)
            }
            val verb = if (file.direction == TransferDirection.Sending) "sent this session" else "received"
            val amount = sizeLabel(file.completedBytes)
            val detail = file.totalBytes?.let { "${((fraction ?: 0f) * 100).toInt()}% · $amount of ${sizeLabel(it)}" } ?: amount
            Text("$detail $verb", style = MaterialTheme.typography.labelMedium)
        }
    }
}

internal fun lastFolderTransferLabel(millis: Long?): String = millis?.let {
    "Last file sync ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))}"
} ?: "No file sync recorded"

@Composable
internal fun FolderTransferHistory(
    folderId: String,
    devices: Map<String, String>,
    observe: (String) -> Flow<List<FolderTransferEntry>>,
    removable: Boolean,
    remove: suspend (RecentFileTransfer) -> Unit,
) {
    val entries by remember(folderId) { observe(folderId) }.collectAsState(initial = null)
    var selected by remember(folderId) { mutableStateOf<RecentFileTransfer?>(null) }
    var removing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Recent transfers", style = MaterialTheme.typography.titleMedium)
        val rows = entries
        if (rows.isNullOrEmpty()) {
            Text(if (rows == null) "Loading transfers…" else "No completed transfers recorded yet.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        rows.orEmpty().forEach { entry ->
            val transfer = entry.transfer
            val peer = devices[transfer.peerId] ?: transfer.peerId.take(8)
            val source = if (transfer.direction == TransferDirection.Sending) "Sent to $peer" else "Received from $peer"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(transfer.path, style = MaterialTheme.typography.titleSmall)
                    Text(source, style = MaterialTheme.typography.bodyMedium)
                    Text("${sizeLabel(transfer.sizeBytes)} · ${date.format(Date(transfer.finishedAtMillis))}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (removable && entry.canRemove) {
                    IconButton(onClick = { selected = transfer; failure = null }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Remove ${transfer.path} from this device")
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
    selected?.let { file ->
        AlertDialog(
            onDismissRequest = { if (!removing) selected = null },
            title = { Text("Remove from this device?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(file.path, style = MaterialTheme.typography.titleSmall)
                    Text("Other devices keep their copies. A sync exception keeps this file from downloading here again.")
                    failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(enabled = !removing, onClick = {
                removing = true
                scope.launch {
                    try {
                        remove(file)
                        selected = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = e.message ?: "Could not remove this copy"
                    } finally {
                        removing = false
                    }
                }
            }) { Text(if (removing) "Removing…" else "Remove") } },
            dismissButton = { TextButton(enabled = !removing, onClick = { selected = null }) { Text("Cancel") } },
        )
    }
}

private fun sizeLabel(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.getDefault(), "%.1f GiB", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.getDefault(), "%.1f MiB", bytes / 1048576.0)
    bytes >= 1L shl 10 -> String.format(Locale.getDefault(), "%.1f KiB", bytes / 1024.0)
    else -> "$bytes B"
}
