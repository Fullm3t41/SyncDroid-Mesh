package com.syncdroid.shared.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MeshLinksTest {
    private val group = meshLanGroupTag("group")

    @Test fun reportRoundTripsThroughTheWire() {
        val sent = MeshLinkReport(connected = setOf("phone-0001", "mac-000001"), syncing = setOf("mac-000001"))
        val message = MeshLinkWire.encode(group, "laptop-0001", sent)
        val received = requireNotNull(MeshLinkWire.decode(message, group, nowMillis = 5L))
        assertEquals("laptop-0001", received.deviceId)
        assertEquals(setOf(meshLinkTag("phone-0001"), meshLinkTag("mac-000001")), received.connectedTags)
        assertEquals(setOf(meshLinkTag("mac-000001")), received.syncingTags)
        assertEquals(5L, received.receivedAtMillis)
    }

    @Test fun emptyReportIsValid() {
        val message = MeshLinkWire.encode(group, "laptop-0001", MeshLinkReport(emptySet(), emptySet()))
        val received = requireNotNull(MeshLinkWire.decode(message, group, 0L))
        assertTrue(received.connectedTags.isEmpty() && received.syncingTags.isEmpty())
    }

    @Test fun rejectsOtherMeshesAndMalformedReports() {
        val message = MeshLinkWire.encode(group, "laptop-0001", MeshLinkReport(setOf("phone-0001"), emptySet()))
        assertNull(MeshLinkWire.decode(message, meshLanGroupTag("other"), 0L))
        assertNull(MeshLinkWire.decode("SDML1|$group|laptop-0001|not a tag|", group, 0L))
        assertNull(MeshLinkWire.decode("SDML1|$group|laptop-0001", group, 0L))
        assertNull(MeshLinkWire.decode("SDMA1|$group|laptop-0001|1|2", group, 0L))
        val tooMany = (0..MeshLinkWire.MAX_TAGS).joinToString(",") { meshLinkTag("device-$it") }
        assertNull(MeshLinkWire.decode("SDML1|$group|laptop-0001|$tooMany|", group, 0L))
    }

    @Test fun syncingDevicesMustAlsoBeConnected() {
        val message = MeshLinkWire.encode(group, "laptop-0001", MeshLinkReport(setOf("a-00000001"), setOf("b-00000001")))
        val received = requireNotNull(MeshLinkWire.decode(message, group, 0L))
        assertTrue(received.syncingTags.isEmpty())
    }

    @Test fun linksAreMergedFromEitherEndAndUnknownDevicesDropped() {
        val known = listOf("me-0000001", "phone-0001", "mac-000001", "tablet-001")
        val reports = listOf(
            ReportedMeshLinks("phone-0001", setOf(meshLinkTag("mac-000001"), meshLinkTag("stranger-1")), emptySet(), 0L),
            ReportedMeshLinks("tablet-001", setOf(meshLinkTag("mac-000001")), setOf(meshLinkTag("mac-000001")), 0L),
            ReportedMeshLinks("stranger-1", setOf(meshLinkTag("phone-0001")), emptySet(), 0L),
            // Links to this device come from this device's own sessions, never from reports.
            ReportedMeshLinks("mac-000001", setOf(meshLinkTag("me-0000001")), emptySet(), 0L),
        )
        val links = meshPeerLinks("me-0000001", known, reports)
        assertEquals(mapOf("mac-000001" to false), links["phone-0001"])
        assertEquals(mapOf("phone-0001" to false, "tablet-001" to true), links["mac-000001"])
        assertEquals(mapOf("mac-000001" to true), links["tablet-001"])
        assertNull(links["me-0000001"])
        assertNull(links["stranger-1"])
    }
}
