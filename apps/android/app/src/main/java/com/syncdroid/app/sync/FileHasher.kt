package com.syncdroid.app.sync

import com.syncdroid.shared.sync.LocalWorkPulse
import java.io.InputStream
import java.security.MessageDigest

object FileHasher {
    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            LocalWorkPulse.beat()
            if (count > 0) digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
