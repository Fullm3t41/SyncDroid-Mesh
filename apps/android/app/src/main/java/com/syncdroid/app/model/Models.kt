package com.syncdroid.app.model

data class PeerDevice(
    val deviceId: String,
    val name: String,
    val detail: String,
    val online: Boolean,
    val initials: String,
    val lastOnlineAtMillis: Long? = null,
    val syncing: Boolean = false,
    val syncProgress: Float? = null,
    /** This device has an open session with the peer. */
    val connected: Boolean = false,
    /** Other devices the peer reports a session with, and whether that session is syncing. */
    val links: Map<String, Boolean> = emptyMap(),
    /** The map icon the peer picked, or null for its initials. */
    val icon: String? = null,
)

data class SaveFolder(
    val game: String,
    val path: String,
    val level: Int,
    val updatedOn: String,
    val copies: Int,
    val status: SaveStatus,
    val filterSummary: String = "All files",
    val meshFolderId: String = path,
    val overwriteOnly: Boolean = false,
    val exceptionCount: Int = 0,
    val supportsFolderSettings: Boolean = false,
    val lastFileSyncMillis: Long? = null,
)

enum class SaveStatus { Synced, Syncing, Conflict, Configure, Declined }
