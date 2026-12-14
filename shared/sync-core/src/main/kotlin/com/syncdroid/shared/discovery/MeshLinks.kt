package com.syncdroid.shared.discovery

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/**
 * The devices this device has an open session with right now, and which of those sessions are
 * moving files. Every device shares its own report on the local network, so each device can draw
 * the whole mesh, including the connections between other devices.
 */
data class MeshLinkReport(val connected: Set<String>, val syncing: Set<String>)

/** A report heard from another device. Device IDs are carried as short [meshLinkTag]s. */
data class ReportedMeshLinks(
    val deviceId: String,
    val connectedTags: Set<String>,
    val syncingTags: Set<String>,
    val receivedAtMillis: Long,
)

/** A short, fixed-size stand-in for a device ID, so a report fits in one small datagram. */
fun meshLinkTag(deviceId: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(deviceId.toByteArray(StandardCharsets.UTF_8))
        .copyOfRange(0, 6)
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

/**
 * Who each known device is connected to, from what the other devices report.
 *
 * The result maps a device to the devices it has a session with and whether that session is
 * syncing. A link counts when either end reports it, so a device running an older version, which
 * reports nothing, still shows its links to devices that do. Links to this device are left out:
 * this device knows its own sessions first-hand. Unknown devices and tags are ignored.
 */
fun meshPeerLinks(
    localDeviceId: String,
    knownDeviceIds: Collection<String>,
    reports: Collection<ReportedMeshLinks>,
): Map<String, Map<String, Boolean>> {
    val peers = knownDeviceIds.filter { it != localDeviceId }.toSet()
    val byTag = peers.associateBy(::meshLinkTag)
    val links = mutableMapOf<String, MutableMap<String, Boolean>>()
    fun add(first: String, second: String, syncing: Boolean) {
        if (first == second) return
        val forward = links.getOrPut(first, ::mutableMapOf)
        forward[second] = (forward[second] ?: false) || syncing
        val backward = links.getOrPut(second, ::mutableMapOf)
        backward[first] = (backward[first] ?: false) || syncing
    }
    for (report in reports) {
        if (report.deviceId !in peers) continue
        for (tag in report.connectedTags) {
            val other = byTag[tag] ?: continue
            add(report.deviceId, other, tag in report.syncingTags)
        }
    }
    return links
}

internal object MeshLinkWire {
    const val PREFIX = "SDML1"
    const val MAX_TAGS = 64
    private val TAG = Regex("[A-Za-z0-9_-]{8}")

    fun encode(groupTag: String, deviceId: String, report: MeshLinkReport): String {
        val connected = report.connected.take(MAX_TAGS)
        val syncing = report.syncing.filter(connected::contains)
        return "$PREFIX|$groupTag|$deviceId|${connected.joinToString(",", transform = ::meshLinkTag)}|" +
            syncing.joinToString(",", transform = ::meshLinkTag)
    }

    /** Returns null for anything malformed, from another mesh, or larger than a mesh can be. */
    fun decode(message: String, groupTag: String, nowMillis: Long): ReportedMeshLinks? {
        val parts = message.split('|')
        if (parts.size != 5 || parts[0] != PREFIX || parts[1] != groupTag) return null
        fun tags(field: String): Set<String>? {
            if (field.isEmpty()) return emptySet()
            val values = field.split(',')
            if (values.size > MAX_TAGS || values.any { !it.matches(TAG) }) return null
            return values.toSet()
        }
        val connected = tags(parts[3]) ?: return null
        val syncing = tags(parts[4]) ?: return null
        return ReportedMeshLinks(parts[2], connected, syncing intersect connected, nowMillis)
    }
}
