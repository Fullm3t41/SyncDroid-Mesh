package com.syncdroid.shared.protocol

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceIconWireTest {
    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    private fun signer(pair: KeyPair): (ByteArray) -> ByteArray = { payload ->
        Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(payload); sign() }
    }

    @Test fun aSignedIconVerifiesOnlyWithItsOwnDevicesKey() {
        val pair = keyPair()
        val deviceId = deviceIdForPublicKey(pair.public)
        val icon = DeviceIconAnnouncement.signed("mesh", deviceId, "handheld-pads", 1_000L, signer(pair))

        assertTrue(icon.verify(pair.public))
        assertFalse(icon.verify(keyPair().public), "another device's key")
        assertFalse(icon.copy(icon = "phone").verify(pair.public), "a changed icon")
        assertFalse(icon.copy(updatedAtMillis = 2_000L).verify(pair.public), "a changed time")
        assertFalse(icon.copy(groupId = "other mesh").verify(pair.public), "another mesh")
    }

    @Test fun aDeviceCannotSignAnIconForAnotherDevice() {
        val pair = keyPair()
        val other = deviceIdForPublicKey(keyPair().public)
        val icon = DeviceIconAnnouncement.signed("mesh", other, "phone", 1_000L, signer(pair))
        assertFalse(icon.verify(pair.public))
    }

    @Test fun iconNamesAreShortLowercaseWords() {
        val pair = keyPair()
        val deviceId = deviceIdForPublicKey(pair.public)
        assertTrue(DeviceIconAnnouncement.signed("mesh", deviceId, "", 1L, signer(pair)).verify(pair.public), "initials")
        for (bad in listOf("Phone", "phone|x", "a".repeat(25), "<b>")) {
            assertFailsWith<IllegalArgumentException>(bad) { DeviceIconAnnouncement.signed("mesh", deviceId, bad, 1L, signer(pair)) }
        }
    }
}
