package com.syncdroid.shared.discovery

import com.syncdroid.shared.protocol.DEVICE_ICON_NAME
import com.syncdroid.shared.protocol.DeviceIconAnnouncement
import java.security.PublicKey

/**
 * Datagram form of a [DeviceIconAnnouncement]. Older versions act only on the prefixes they know,
 * so they skip these.
 */
internal object DeviceIconWire {
    const val PREFIX = "SDMI1"
    private val SAFE_ID = Regex("[A-Za-z0-9_-]{8,128}")
    private val SIGNATURE = Regex("[A-Za-z0-9+/=]{16,256}")

    fun encode(groupTag: String, announcement: DeviceIconAnnouncement): String =
        "$PREFIX|$groupTag|${announcement.deviceId}|${announcement.icon}|${announcement.updatedAtMillis}|" +
            announcement.signatureBase64

    /** Returns null for anything malformed or from another mesh. The signature is checked later. */
    fun decode(message: String, groupTag: String, groupId: String): DeviceIconAnnouncement? {
        val parts = message.split('|')
        if (parts.size != 6 || parts[0] != PREFIX || parts[1] != groupTag) return null
        val deviceId = parts[2].takeIf { it.matches(SAFE_ID) } ?: return null
        val icon = parts[3].takeIf { it.matches(DEVICE_ICON_NAME) } ?: return null
        val updatedAt = parts[4].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val signature = parts[5].takeIf { it.matches(SIGNATURE) } ?: return null
        return DeviceIconAnnouncement(groupId, deviceId, icon, updatedAt, signature)
    }
}

/**
 * Decides which heard icon datagrams reach the app, where each costs a key lookup and a signature
 * check. Devices repeat theirs every second, so a repeat is passed on again only after a while:
 * often enough that an icon heard before its device was trusted is checked again soon after.
 * Each device ID gets its own small budget of distinct datagrams a second, so a flood of
 * forgeries for one device cannot crowd out the others. Forgeries aimed at one device can still
 * delay that device's icon; anyone able to do that on the network can already disrupt its
 * discovery the same way.
 */
internal class DeviceIconFilter(
    private val repeatAfterMillis: Long = 60_000L,
    private val perDevicePerSecond: Int = 2,
    private val maxRemembered: Int = 512,
) {
    private val forwarded = LinkedHashMap<DeviceIconAnnouncement, Long>()
    private val windows = LinkedHashMap<String, LongArray>()

    @Synchronized
    fun admit(heard: DeviceIconAnnouncement, nowMillis: Long): Boolean {
        forwarded[heard]?.let { if (nowMillis - it < repeatAfterMillis) return false }
        // [0] is when this device's current second began, [1] how many were passed on in it.
        val window = windows.getOrPut(heard.deviceId) { longArrayOf(nowMillis, 0) }
        if (nowMillis - window[0] >= 1_000L || nowMillis < window[0]) { window[0] = nowMillis; window[1] = 0 }
        if (window[1] >= perDevicePerSecond) return false
        window[1]++
        trim(forwarded) { nowMillis - it >= repeatAfterMillis }
        trim(windows) { nowMillis - it[0] >= 1_000L }
        forwarded.remove(heard)
        forwarded[heard] = nowMillis
        return true
    }

    /** Keeps a map within [maxRemembered], dropping stale entries first, then the oldest. */
    private fun <K, V> trim(map: LinkedHashMap<K, V>, stale: (V) -> Boolean) {
        if (map.size < maxRemembered) return
        map.entries.removeIf { stale(it.value) }
        val iterator = map.entries.iterator()
        while (map.size >= maxRemembered && iterator.hasNext()) { iterator.next(); iterator.remove() }
    }

    @Synchronized
    fun clear() {
        forwarded.clear()
        windows.clear()
    }
}

/**
 * This device's chosen map icon and the icons heard from other devices, kept as text in whatever
 * store the app has, so the icons stay on the map while a device is out of range.
 *
 * Every call reads the store again, because the app's window and its background service each
 * keep a book over the same store. All books in a process share one lock, so a write by one
 * cannot undo a write by another made between its read and its write.
 */
class DeviceIconBook(
    private val load: () -> String?,
    private val save: (String) -> Unit,
) {
    data class Entry(val icon: String, val updatedAtMillis: Long)

    private var signedFor: Triple<String, String, Entry>? = null
    private var signed: DeviceIconAnnouncement? = null

    /** This device's icon name, or null for initials. */
    fun ownIcon(): String? = synchronized(LOCK) { read() }[OWN]?.icon?.ifEmpty { null }

    /**
     * Picks this device's icon; null goes back to initials. The time only moves forward, so a
     * clock set back cannot make other devices keep the old icon. The one exception is a time on
     * file further ahead than other devices accept, from a clock that ran ahead: no device kept
     * it, so the next change starts again from now rather than inheriting it.
     */
    fun setOwnIcon(icon: String?, nowMillis: Long = System.currentTimeMillis()): Unit = synchronized(LOCK) {
        val name = icon.orEmpty()
        require(name.matches(DEVICE_ICON_NAME)) { "Device icon names are short lowercase words" }
        val entries = read()
        val previous = entries[OWN]
        if (previous?.icon == name || (previous == null && name.isEmpty())) return@synchronized
        val next = (previous?.updatedAtMillis ?: 0L) + 1
        entries[OWN] = Entry(name, if (next > nowMillis + MAX_AHEAD_MILLIS) nowMillis else maxOf(nowMillis, next))
        write(entries)
    }

    /** Icons other devices picked, by device ID. Devices on initials are left out. */
    fun peerIcons(): Map<String, String> = synchronized(LOCK) {
        read().filterKeys { it != OWN }.filterValues { it.icon.isNotEmpty() }.mapValues { it.value.icon }
    }

    /**
     * This device's signed announcement, or null if it never picked an icon. Signed once per
     * change, since it is broadcast every second.
     */
    fun ownAnnouncement(groupId: String, deviceId: String, sign: (ByteArray) -> ByteArray): DeviceIconAnnouncement? {
        val entry = synchronized(LOCK) { read()[OWN] } ?: return null
        val key = Triple(groupId, deviceId, entry)
        synchronized(this) { if (signedFor == key) return signed }
        // Signed outside the shared lock: a keystore can be slow, and the window reads through it.
        val fresh = DeviceIconAnnouncement.signed(groupId, deviceId, entry.icon, entry.updatedAtMillis, sign)
        synchronized(this) { signed = fresh; signedFor = key }
        return fresh
    }

    /**
     * Keeps a heard icon if it is newer than the one on file and signed by the device's own key.
     * [publicKey] is the trusted identity key on record for the device, or null if it is not a
     * trusted member, in which case nothing is kept. A time more than a day ahead is refused, so
     * one signed by a clock that ran ahead cannot block the device's later icons once its clock is
     * right again (see [setOwnIcon]). Returns whether anything changed.
     */
    fun accept(
        announcement: DeviceIconAnnouncement,
        localDeviceId: String,
        publicKey: PublicKey?,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(LOCK) {
        if (publicKey == null || announcement.deviceId == localDeviceId) return false
        if (announcement.updatedAtMillis > nowMillis + MAX_AHEAD_MILLIS) return false
        val entries = read()
        val current = entries[announcement.deviceId]
        if (current != null && current.updatedAtMillis >= announcement.updatedAtMillis) return false
        if (!announcement.verify(publicKey)) return false
        entries[announcement.deviceId] = Entry(announcement.icon, announcement.updatedAtMillis)
        // Some stores cap a value at 8 KB, so keep this device and the most recent others.
        val trimmed = entries.entries
            .sortedWith(compareByDescending<Map.Entry<String, Entry>> { it.key == OWN }.thenByDescending { it.value.updatedAtMillis })
            .take(MAX_ENTRIES)
            .associateTo(LinkedHashMap()) { it.key to it.value }
        write(trimmed)
        true
    }

    private fun read(): MutableMap<String, Entry> {
        val text = runCatching(load).getOrNull().orEmpty()
        val entries = LinkedHashMap<String, Entry>()
        for (line in text.lineSequence()) {
            val parts = line.split('|')
            if (parts.size != 3) continue
            val icon = parts[1].takeIf { it.matches(DEVICE_ICON_NAME) } ?: continue
            val updatedAt = parts[2].toLongOrNull() ?: continue
            entries[parts[0]] = Entry(icon, updatedAt)
        }
        return entries
    }

    private fun write(entries: Map<String, Entry>) {
        save(entries.entries.joinToString("\n") { (id, entry) -> "$id|${entry.icon}|${entry.updatedAtMillis}" })
    }

    private companion object {
        /** Device IDs are never empty, so the empty key holds this device's own icon. */
        const val OWN = ""
        const val MAX_ENTRIES = 96
        const val MAX_AHEAD_MILLIS = 24L * 60 * 60 * 1_000
        /** Shared by every book in the process, since they may sit over the same store. */
        val LOCK = Any()
    }
}
