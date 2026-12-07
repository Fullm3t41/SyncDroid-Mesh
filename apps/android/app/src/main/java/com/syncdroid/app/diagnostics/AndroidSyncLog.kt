package com.syncdroid.app.diagnostics

import android.content.Context
import com.syncdroid.shared.diagnostics.SyncLog
import java.io.File

/**
 * Keeps the sync log in the app's own folder on shared storage
 * (`Android/data/com.syncdroid.app/files/logs/sync.log`), where a file manager on a computer or
 * `adb pull` can read it without the app being debuggable. Other apps cannot read that folder.
 */
object AndroidSyncLog {
    fun install(context: Context) {
        val root = context.applicationContext.getExternalFilesDir(null) ?: context.applicationContext.filesDir
        SyncLog.install(File(File(root, "logs"), "sync.log").toPath())
    }
}
