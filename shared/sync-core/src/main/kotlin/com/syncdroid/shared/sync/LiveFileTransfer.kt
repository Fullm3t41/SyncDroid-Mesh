package com.syncdroid.shared.sync

import com.syncdroid.shared.protocol.FileTransferMessage
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class TransferDirection { Sending, Receiving }

data class LiveFileTransfer(
    val path: String,
    val direction: TransferDirection,
    val bytesPerSecond: Long? = null,
    val folderId: String? = null,
    val totalBytes: Long? = null,
    val completedBytes: Long = 0,
) {
    val fraction: Float?
        get() = totalBytes?.let { if (it == 0L) 1f else (completedBytes.toDouble() / it).toFloat().coerceIn(0f, 1f) }

    private fun directionLabel(peerName: String) = when (direction) {
        TransferDirection.Sending -> "Sending to $peerName"
        TransferDirection.Receiving -> "Receiving from $peerName"
    }

    fun detail(peerName: String) = "${directionLabel(peerName)} · ${bytesPerSecond?.let(::formatTransferRate) ?: "Measuring speed…"}"

    fun notice(peerName: String, folderName: String?): TransferNotice {
        val folder = folderName ?: if (folderId == null) "Chat attachments" else "Shared folder"
        val stats = listOfNotNull(bytesPerSecond?.let(::formatTransferRate),
            fraction?.let { "${(it * 100).toInt()}% ${if (direction == TransferDirection.Sending) "sent this session" else "received"}" })
        val verb = if (direction == TransferDirection.Sending) "Sending" else "Receiving"
        val compactTitle = "$verb · ${folder.singleLine()} / ${path.substringAfterLast('/').singleLine()}"
        return TransferNotice(compactTitle, directionLabel(peerName.singleLine()), "${folder.singleLine()} / ${path.singleLine()}",
            stats.joinToString(" · ").ifEmpty { "Measuring speed…" })
    }
}

data class TransferNotice(val compactTitle: String, val title: String, val location: String, val progress: String) {
    fun lines() = listOf(title, location, progress)
}

private fun String.singleLine() = replace('\r', ' ').replace('\n', ' ')

/** One monitor per peer session. Consecutive requests for blocks of one file share a sample. */
class FileTransferMonitor(
    private val nanoTime: () -> Long = System::nanoTime,
    private val onChange: (LiveFileTransfer?) -> Unit,
) {
    private var file: LiveFileTransfer? = null
    private var scopeId: String? = null
    private var sampleStart = 0L
    private var sampleBytes = 0L
    private var completed = 0L

    @Synchronized
    fun start(
        scopeId: String, path: String, direction: TransferDirection,
        totalBytes: Long? = null, alreadyReceived: Long = 0, folderId: String? = scopeId,
    ) {
        if (this.scopeId == scopeId && file?.path == path && file?.direction == direction) return
        this.scopeId = scopeId
        completed = alreadyReceived
        file = LiveFileTransfer(path, direction, folderId = folderId, totalBytes = totalBytes, completedBytes = completed)
        sampleStart = nanoTime()
        sampleBytes = 0
        onChange(file)
    }

    fun startSending(request: FileTransferMessage, sizeBytes: Long?) {
        when (request) {
            is FileTransferMessage.BlockRequest -> start(request.folderId, request.relativePath, TransferDirection.Sending, sizeBytes)
            is FileTransferMessage.WholeFileRequest -> start(request.folderId, request.relativePath, TransferDirection.Sending, sizeBytes)
            else -> clear()
        }
    }

    @Synchronized
    fun record(bytes: Long) {
        val active = file ?: return
        completed += bytes
        sampleBytes += bytes
        if (bytes > 0 && (active.bytesPerSecond == null || completed == active.totalBytes)) {
            val elapsed = nanoTime() - sampleStart
            if (elapsed > 0) publishRate(active, elapsed)
        }
    }

    @Synchronized
    internal fun sample() {
        val active = file ?: return
        val now = nanoTime()
        val elapsed = now - sampleStart
        if (elapsed < 500_000_000L) return
        publishRate(active, elapsed)
        sampleBytes = 0
        sampleStart = now
    }

    private fun publishRate(active: LiveFileTransfer, elapsed: Long) {
        val speed = (sampleBytes.toDouble() * 1_000_000_000.0 / elapsed).toLong()
        if (speed != active.bytesPerSecond || completed != active.completedBytes) {
            file = active.copy(bytesPerSecond = speed, completedBytes = completed)
            onChange(file)
        }
    }

    @Synchronized
    fun clear() {
        if (file == null) return
        file = null
        scopeId = null
        onChange(null)
    }

    suspend fun <T> duringSession(exchange: suspend () -> T): T = coroutineScope {
        val ticker = launch {
            while (isActive) {
                delay(1_000)
                sample()
            }
        }
        try {
            exchange()
        } finally {
            ticker.cancel()
            clear()
        }
    }
}
