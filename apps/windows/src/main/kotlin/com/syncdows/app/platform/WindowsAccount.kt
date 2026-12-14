package com.syncdows.app.platform

/**
 * The Windows account this process runs as, read from its access token, so it is right whether
 * or not SyncDows was started as administrator and does not depend on names that can be changed.
 */
internal data class WindowsAccount(val sid: String, val domain: String, val name: String) {
    val qualifiedName: String get() = "$domain\\$name"

    companion object {
        private val SID = Regex("S-1-[0-9]+(-[0-9]+)+")

        fun current(): WindowsAccount? = runCatching {
            val token = com.sun.security.auth.module.NTSystem()
            WindowsAccount(token.userSID, token.domain, token.name)
        }.getOrNull()?.takeIf { SID.matches(it.sid) && it.domain.isNotBlank() && it.name.isNotBlank() }
    }
}
