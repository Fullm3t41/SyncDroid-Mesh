package com.syncdroid.shared.sync

/** A completed peer transfer. peerId is the connected device, including when it relays another device's file. */
data class RecentFileTransfer(
    val folderId: String,
    val path: String,
    val peerId: String,
    val direction: TransferDirection,
    val sizeBytes: Long,
    val contentSha256: String,
    val finishedAtMillis: Long = System.currentTimeMillis(),
)

data class FolderTransferEntry(val transfer: RecentFileTransfer, val canRemove: Boolean)

const val RECENT_TRANSFERS_PER_FOLDER = 8
