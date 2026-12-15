package com.syncdroid.app.mesh

import android.content.Context
import com.syncdroid.shared.protocol.ChatSentMark
import com.syncdroid.shared.protocol.decodeChatSentMark
import com.syncdroid.shared.protocol.encode

/**
 * Remembers, per peer, which chat messages it has been sent, so a sync sends only new ones. Losing
 * this only means the whole history is sent once more.
 */
class ChatSentMarkStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("chat_sent_marks", Context.MODE_PRIVATE)

    fun load(groupId: String, peerDeviceId: String): ChatSentMark? =
        decodeChatSentMark(preferences.getString(key(groupId, peerDeviceId), null))

    fun save(groupId: String, peerDeviceId: String, mark: ChatSentMark) {
        preferences.edit().putString(key(groupId, peerDeviceId), mark.encode()).apply()
    }

    private fun key(groupId: String, peerDeviceId: String) = "$groupId|$peerDeviceId"
}
