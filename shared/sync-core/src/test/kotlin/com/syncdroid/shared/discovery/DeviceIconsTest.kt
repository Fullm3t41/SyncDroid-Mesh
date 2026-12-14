package com.syncdroid.shared.discovery

import com.syncdroid.shared.protocol.DeviceIconAnnouncement
import com.syncdroid.shared.protocol.deviceIdForPublicKey
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DeviceIconsTest {
    private val groupId = "private-mesh-identifier"
    private val groupTag = meshLanGroupTag(groupId)
    private val local = "local-device-identifier"

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    private fun signer(pair: KeyPair): (ByteArray) -> ByteArray = { payload ->
        Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(payload); sign() }
    }

    private fun announce(pair: KeyPair, icon: String, at: Long) =
        DeviceIconAnnouncement.signed(groupId, deviceIdForPublicKey(pair.public), icon, at, signer(pair))

    private class Store { var text: String? = null }

    private fun book(store: Store = Store()) = DeviceIconBook({ store.text }, { store.text = it })

    @Test fun theDatagramCarriesTheWholeSignedAnnouncement() {
        val announcement = announce(keyPair(), "dual-screen", 1_788_540_000_000L)
        val message = DeviceIconWire.encode(groupTag, announcement)
        assertEquals(announcement, DeviceIconWire.decode(message, groupTag, groupId))
        assertTrue(message.length < 512, "fits in one small datagram: ${message.length}")
    }

    @Test fun malformedDatagramsAndOtherMeshesAreIgnored() {
        val message = DeviceIconWire.encode(groupTag, announce(keyPair(), "phone", 5L))
        assertNull(DeviceIconWire.decode(message, meshLanGroupTag("another mesh"), "another mesh"))
        assertNull(DeviceIconWire.decode(message.replace("|phone|", "|Phone|"), groupTag, groupId))
        assertNull(DeviceIconWire.decode("$message|extra", groupTag, groupId))
        assertNull(DeviceIconWire.decode(message.replace("|5|", "|-5|"), groupTag, groupId))
        assertNull(DeviceIconWire.decode("SDMI1|$groupTag|short|phone|5|abc", groupTag, groupId))
    }

    @Test fun versionsWithoutIconsSeeNothingTheyKnow() {
        // 1.2.25 only reads link reports and announcements; neither decoder accepts an icon datagram.
        val message = DeviceIconWire.encode(groupTag, announce(keyPair(), "laptop", 5L))
        assertNull(MeshLinkWire.decode(message, groupTag, 0L))
        assertFalse(message.startsWith("SDMA1|") || message.startsWith("SDMQ1"))
    }

    @Test fun thisDevicesIconIsKeptAndItsTimeOnlyMovesForward() {
        val store = Store()
        val icons = book(store)
        assertNull(icons.ownIcon())
        assertNull(icons.ownAnnouncement(groupId, local) { it }, "nothing to share before an icon is picked")

        icons.setOwnIcon("handheld", nowMillis = 1_000L)
        assertEquals("handheld", book(store).ownIcon(), "read back from the store")
        // A clock set back still produces a newer announcement.
        icons.setOwnIcon("laptop", nowMillis = 500L)
        val pair = keyPair()
        val first = icons.ownAnnouncement(groupId, deviceIdForPublicKey(pair.public), signer(pair))!!
        assertEquals("laptop", first.icon)
        assertEquals(1_001L, first.updatedAtMillis)

        icons.setOwnIcon(null, nowMillis = 2_000L)
        assertNull(icons.ownIcon())
        val cleared = icons.ownAnnouncement(groupId, deviceIdForPublicKey(pair.public), signer(pair))!!
        assertEquals("", cleared.icon, "going back to initials is shared too")
    }

    @Test fun anAnnouncementIsSignedOncePerChange() {
        val icons = book()
        icons.setOwnIcon("phone", nowMillis = 1L)
        var signatures = 0
        val pair = keyPair()
        val sign: (ByteArray) -> ByteArray = { signatures++; signer(pair)(it) }
        val id = deviceIdForPublicKey(pair.public)
        val first = icons.ownAnnouncement(groupId, id, sign)
        assertSame(first, icons.ownAnnouncement(groupId, id, sign))
        assertEquals(1, signatures)
        icons.setOwnIcon("tablet", nowMillis = 2L)
        icons.ownAnnouncement(groupId, id, sign)
        assertEquals(2, signatures)
    }

    @Test fun onlyNewerIconsSignedByATrustedDeviceAreKept() {
        val icons = book()
        val peer = keyPair()
        val peerId = deviceIdForPublicKey(peer.public)

        assertFalse(icons.accept(announce(peer, "phone", 10L), local, null), "not a trusted member")
        assertTrue(icons.accept(announce(peer, "phone", 10L), local, peer.public))
        assertEquals(mapOf(peerId to "phone"), icons.peerIcons())

        assertFalse(icons.accept(announce(peer, "tablet", 9L), local, peer.public), "an older one replayed")
        assertFalse(icons.accept(announce(peer, "tablet", 10L), local, peer.public), "the same time again")
        val forged = announce(peer, "phone", 11L).copy(icon = "server")
        assertFalse(icons.accept(forged, local, peer.public), "a changed icon breaks the signature")
        assertFalse(icons.accept(announce(keyPair(), "server", 20L).copy(deviceId = peerId), local, peer.public),
            "signed by another key")
        assertEquals(mapOf(peerId to "phone"), icons.peerIcons())

        assertTrue(icons.accept(announce(peer, "", 12L), local, peer.public))
        assertEquals(emptyMap(), icons.peerIcons(), "back to initials")
        assertFalse(icons.accept(announce(peer, "phone", 11L), local, peer.public),
            "the cleared icon's time still blocks older ones")
    }

    @Test fun anotherDeviceCannotSetThisDevicesIcon() {
        val icons = book()
        icons.setOwnIcon("laptop", nowMillis = 1L)
        val pair = keyPair()
        val id = deviceIdForPublicKey(pair.public)
        assertFalse(icons.accept(announce(pair, "phone", 99L), id, pair.public))
        assertEquals("laptop", icons.ownIcon())
    }

    @Test fun theStoreStaysSmallWithManyDevices() {
        val store = Store()
        val icons = book(store)
        icons.setOwnIcon("desktop", nowMillis = 1L)
        repeat(130) { index -> val pair = keyPair(); icons.accept(announce(pair, "phone", 100L + index), local, pair.public) }
        assertTrue(store.text!!.length < 8_192, "within an 8 KB preference value: ${store.text!!.length}")
        assertEquals("desktop", icons.ownIcon(), "this device's own icon is never dropped")
        assertTrue(icons.peerIcons().size in 90..96)
    }

    @Test fun anIconDatedFarAheadIsRefusedUntilItsTimeComesWithinReach() {
        val icons = book()
        val peer = keyPair()
        val day = 24L * 60 * 60 * 1_000
        val ahead = announce(peer, "tablet", 10 * day)
        assertFalse(icons.accept(ahead, local, peer.public, nowMillis = 8 * day))
        assertTrue(icons.accept(ahead, local, peer.public, nowMillis = 9 * day + 1))
    }

    @Test fun repeatsAreCheckedAgainOnlyAfterAWhile() {
        // A device repeats its icon every second; one heard before the device was trusted must
        // still be checked again later, but not every second.
        val filter = DeviceIconFilter(repeatAfterMillis = 60_000L)
        val heard = announce(keyPair(), "phone", 5L)
        assertTrue(filter.admit(heard, 0L))
        assertFalse(filter.admit(heard, 1_000L))
        assertFalse(filter.admit(heard, 59_999L))
        assertTrue(filter.admit(heard, 60_000L))
    }

    @Test fun aFloodForOneDeviceIsCappedAndLeavesOtherDevicesAlone() {
        val filter = DeviceIconFilter(perDevicePerSecond = 2)
        val target = announce(keyPair(), "laptop", 1_000L)
        val forgeries = (0 until 200).map { target.copy(updatedAtMillis = Long.MAX_VALUE - it) }
        assertEquals(2, forgeries.count { filter.admit(it, 0L) })
        assertEquals(2, forgeries.reversed().count { filter.admit(it, 1_000L) }, "a new second, a new budget")
        assertTrue(filter.admit(announce(keyPair(), "phone", 5L), 1_000L), "another device is unaffected")
    }

    @Test fun aClockThatRanAheadDoesNotHoldBackLaterIcons() {
        val icons = book()
        val day = 24L * 60 * 60 * 1_000
        icons.setOwnIcon("handheld", nowMillis = 400 * day)
        icons.setOwnIcon("laptop", nowMillis = 30 * day)
        val pair = keyPair()
        val next = icons.ownAnnouncement(groupId, deviceIdForPublicKey(pair.public), signer(pair))!!
        assertEquals(30 * day, next.updatedAtMillis, "starts again from now, which other devices accept")
        icons.setOwnIcon("phone", nowMillis = 30 * day - 5)
        assertEquals(30 * day + 1, icons.ownAnnouncement(groupId, deviceIdForPublicKey(pair.public), signer(pair))!!.updatedAtMillis,
            "a small step back still moves forward")
    }

    @Test fun twoBooksOverOneStoreDoNotUndoEachOthersWrites() {
        val store = Store()
        val window = book(store)
        val service = book(store)
        val peers = List(40) { keyPair() }
        val writer = Thread { peers.forEachIndexed { index, pair -> service.accept(announce(pair, "phone", 100L + index), local, pair.public) } }
        writer.start()
        repeat(200) { window.setOwnIcon(if (it % 2 == 0) "laptop" else "desktop", nowMillis = 1_000L + it) }
        writer.join()
        assertEquals("desktop", window.ownIcon())
        assertEquals(40, service.peerIcons().size)
    }

    @Test fun aDamagedStoreReadsAsInitials() {
        val store = Store().apply { text = "garbage\n|Bad Icon|x\nok-device|phone|nope" }
        assertNull(book(store).ownIcon())
        assertEquals(emptyMap(), book(store).peerIcons())
    }
}
