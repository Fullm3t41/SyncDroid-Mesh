package com.syncdroid.shared.protocol

import java.security.PublicKey
import java.util.Base64

/** Icon names are short lowercase words, so they fit in a datagram and cannot carry markup. */
val DEVICE_ICON_NAME = Regex("[a-z0-9-]{0,24}")

/**
 * The icon a device picked for itself on the mesh map, signed with its identity key so no other
 * device can change it. An empty [icon] means the device went back to its initials. A newer
 * [updatedAtMillis] replaces an older one.
 *
 * Device names travel in signed membership events, but every version checks those field for
 * field, so a new field there would make older versions reject the event. The icon is therefore
 * a record of its own, shared beside the mesh links that older versions already ignore.
 */
data class DeviceIconAnnouncement(
    val groupId: String,
    val deviceId: String,
    val icon: String,
    val updatedAtMillis: Long,
    val signatureBase64: String,
) {
    fun payload(): ByteArray = devicePayload(groupId, deviceId, icon, updatedAtMillis)

    fun verify(publicKey: PublicKey): Boolean =
        icon.matches(DEVICE_ICON_NAME) && deviceIdForPublicKey(publicKey) == deviceId &&
            verifyEcdsaSha256(publicKey, payload(), signatureBase64)

    companion object {
        fun signed(
            groupId: String,
            deviceId: String,
            icon: String,
            updatedAtMillis: Long,
            sign: (ByteArray) -> ByteArray,
        ): DeviceIconAnnouncement {
            require(icon.matches(DEVICE_ICON_NAME)) { "Device icon names are short lowercase words" }
            val signature = sign(devicePayload(groupId, deviceId, icon, updatedAtMillis))
            return DeviceIconAnnouncement(
                groupId, deviceId, icon, updatedAtMillis, Base64.getEncoder().encodeToString(signature),
            )
        }

        private fun devicePayload(groupId: String, deviceId: String, icon: String, updatedAtMillis: Long) =
            canonicalBytes {
                string("syncdroid-device-icon-v1")
                string(groupId)
                string(deviceId)
                string(icon)
                int64(updatedAtMillis)
            }
    }
}
