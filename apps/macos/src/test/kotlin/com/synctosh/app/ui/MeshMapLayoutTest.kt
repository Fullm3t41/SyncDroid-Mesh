package com.synctosh.app.ui

import com.syncdroid.shared.ui.DiagramPeer
import com.syncdroid.shared.ui.MeshLineKind
import com.syncdroid.shared.ui.MeshWebLayout
import com.syncdroid.shared.ui.MeshWebNode
import com.syncdroid.shared.ui.meshLines
import com.syncdroid.shared.ui.planMeshMap
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MeshMapLayoutTest {
    @Test fun gridFallbackFitsWithoutOverlappingAtEveryWindowSize() {
        for (width in listOf(120, 280, 400, 550, 800, 1200)) {
            for (peers in 0..64) {
                for (scale in listOf(1, 2, 3)) {
                    val padding = minOf(20, width / 4)
                    val nodeWidth = minOf(156 * scale, width - padding * 2)
                    val heights = (0..peers).map { (100 + (it % 5) * 45) * scale }
                    val plan = planMeshMap(width, nodeWidth, heights, padding, 24, 420)
                    val context = "width=$width peers=$peers scale=$scale"
                    plan.positions.forEachIndexed { i, position ->
                        assertTrue(position.x >= 0 && position.x + nodeWidth <= width, context)
                        assertTrue(position.y >= 0 && position.y + heights[i] <= plan.height, context)
                        for (j in 0 until i) {
                            val other = plan.positions[j]
                            assertTrue(position.x >= other.x + nodeWidth || other.x >= position.x + nodeWidth ||
                                position.y >= other.y + heights[j] || other.y >= position.y + heights[i], context)
                        }
                    }
                }
            }
        }
    }

    @Test fun webSettlesWithoutOverlapsInsideTheMapAtEveryWindowSize() {
        for (width in listOf(160, 300, 320, 350, 400, 640, 900, 1400)) {
            for (peers in listOf(0, 1, 2, 3, 5, 8, 13, 24)) {
                val nodes = (0..peers).map { MeshWebNode(if (it == 0) "me" else "p$it", 120 + (it % 3) * 10, 90 + (it % 4) * 20) }
                val edges = (1..peers).flatMap { i -> listOfNotNull("me" to "p$i", if (i > 1) "p$i" to "p${i - 1}" else null) }
                val layout = MeshWebLayout()
                layout.update(nodes, edges, width, 300, 16)
                layout.settle()
                val context = "width=$width peers=$peers"
                assertFalse(layout.overlaps(), context)
                nodes.forEach { node ->
                    val (x, y) = layout.topLeft(node.id)
                    assertTrue(x >= 0 && x + node.width <= maxOf(width, node.width), "$context ${node.id} x=$x")
                    assertTrue(y >= 0 && y + node.height <= layout.mapHeight(), "$context ${node.id} y=$y")
                }
            }
        }
    }

    @Test fun thisDeviceStaysInTheMiddleAndLinkedDevicesSitCloser() {
        val nodes = listOf(MeshWebNode("me", 120, 100)) + (1..6).map { MeshWebNode("p$it", 120, 100) }
        // p1 and p2 are linked to each other but not to this device; p6 is linked to nothing.
        val edges = listOf("me" to "p3", "me" to "p4", "me" to "p5", "p1" to "p2", "p2" to "p3")
        val layout = MeshWebLayout()
        layout.update(nodes, edges, 900, 300, 16)
        layout.settle()
        val (mx, my) = layout.topLeft("me")
        assertEquals(900 / 2, mx + 60, "this device is centred")
        fun centre(id: String) = layout.topLeft(id).let { (x, y) -> x + 60.0 to y + 50.0 }
        fun distance(a: String, b: String) = centre(a).let { (ax, ay) -> centre(b).let { (bx, by) -> hypot(ax - bx, ay - by) } }
        assertTrue(distance("p1", "p2") < distance("p1", "p5"), "linked devices pull together")
        assertTrue(my >= 0)
    }

    @Test fun sameDevicesAlwaysSettleTheSameWay() {
        val nodes = listOf(MeshWebNode("me", 120, 100)) + (1..5).map { MeshWebNode("p$it", 120, 100) }
        val edges = listOf("me" to "p1", "p1" to "p2", "p2" to "p3", "me" to "p4", "p4" to "p5")
        val first = MeshWebLayout().apply { update(nodes, edges, 700, 300, 16); settle() }
        val second = MeshWebLayout().apply { update(nodes, edges, 700, 300, 16); settle() }
        nodes.forEach { assertEquals(first.topLeft(it.id), second.topLeft(it.id)) }
    }

    @Test fun aChangedLinkMovesTheMapAndItComesToRestAgain() {
        val nodes = listOf(MeshWebNode("me", 120, 100)) + (1..4).map { MeshWebNode("p$it", 120, 100) }
        val layout = MeshWebLayout()
        layout.update(nodes, listOf("me" to "p1", "me" to "p2"), 800, 300, 16)
        layout.settle()
        assertTrue(layout.update(nodes, listOf("me" to "p1", "me" to "p2", "p3" to "p4"), 800, 300, 16))
        assertFalse(layout.update(nodes, listOf("p4" to "p3", "p2" to "me", "me" to "p1"), 800, 300, 16), "same links in any order")
        var steps = 0
        while (!layout.atRest(layout.step()) && steps < 2_000) steps++
        layout.finish()
        assertTrue(steps < 2_000, "the map comes to rest")
        assertFalse(layout.overlaps())
    }

    @Test fun linesShowEveryConnectionAndKeepLoneDevicesAttached() {
        fun peer(id: String, online: Boolean = true, connected: Boolean = false, syncing: Boolean = false, links: Map<String, Boolean> = emptyMap()) =
            DiagramPeer(id, id.take(2), online, null, syncing, null, id, connected, links)
        val lines = meshLines(listOf(
            peer("phone", connected = true, links = mapOf("mac" to true)),
            peer("mac", links = mapOf("phone" to true, "tablet" to false)),
            peer("tablet", links = mapOf("mac" to false, "laptop" to false)),
            peer("laptop", online = false, links = mapOf("tablet" to false)),
            peer("watch"),
            peer("nas", syncing = true, connected = true),
        ))
        fun kind(a: String, b: String) = lines.singleOrNull { setOf(it.from, it.to) == setOf(a, b) }?.kind
        val me = lines.first { it.to == "phone" || it.from == "phone" }.let { if (it.from == "phone") it.to else it.from }
        assertEquals(MeshLineKind.Connected, kind(me, "phone"))
        assertEquals(MeshLineKind.Syncing, kind("phone", "mac"))
        assertEquals(MeshLineKind.Connected, kind("mac", "tablet"))
        assertEquals(null, kind("tablet", "laptop"), "no live link to an offline device")
        assertEquals(MeshLineKind.Offline, kind(me, "laptop"))
        assertEquals(MeshLineKind.InRange, kind(me, "watch"))
        assertEquals(MeshLineKind.Syncing, kind(me, "nas"))
        assertEquals(null, kind(me, "mac"), "a device linked to others needs no line back to this one")
        assertEquals(lines.size, lines.map { setOf(it.from, it.to) }.distinct().size, "each pair is drawn once")
    }
    @Test fun narrowingThenWideningTheWindowBringsTheWebBack() {
        val nodes = listOf(MeshWebNode("me", 140, 100)) + (1..4).map { MeshWebNode("p$it", 140, 100) }
        val edges = listOf("me" to "p1", "p1" to "p2", "me" to "p3", "p3" to "p4")
        val layout = MeshWebLayout()
        layout.update(nodes, edges, 900, 300, 16)
        layout.settle()
        assertFalse(layout.onGrid || layout.onRing, "a wide window shows the web")
        layout.update(nodes, edges, 250, 300, 16)
        assertTrue(layout.onGrid || layout.onRing, "too narrow for two boxes across")
        assertFalse(layout.onGrid && layout.onRing)
        layout.update(nodes, edges, 900, 300, 16)
        layout.settle()
        assertFalse(layout.onGrid || layout.onRing, "widening again brings the web back")
        assertFalse(layout.overlaps())
    }
    @Test fun theMapIsOnlyAsTallAsItsDevices() {
        val nodes = listOf(MeshWebNode("me", 136, 60)) + (1..8).map { MeshWebNode("p$it", 136, 60) }
        val layout = MeshWebLayout()
        layout.update(nodes, (1..8).map { "me" to "p$it" }, 328, 300, 16)
        layout.settle()
        assertFalse(layout.onGrid)
        val tops = nodes.map { layout.topLeft(it.id).second }
        assertEquals(0, tops.min(), "no blank band above the highest device")
        assertTrue(nodes.indices.maxOf { tops[it] + nodes[it].height } >= layout.mapHeight() - 1, "no blank band below the lowest")
    }

    @Test fun lastSeenIsShortOnPhones() {
        val now = 1_800_000_000_000L
        val minute = 60_000L
        assertEquals(null, com.syncdroid.shared.ui.shortLastSeen(null, now))
        assertEquals("<1m", com.syncdroid.shared.ui.shortLastSeen(now - 10_000, now))
        assertEquals(null, com.syncdroid.shared.ui.shortLastSeen(now + 60 * minute, now), "a time ahead of the clock")
        assertEquals("5m", com.syncdroid.shared.ui.shortLastSeen(now - 5 * minute, now))
        assertEquals("3h", com.syncdroid.shared.ui.shortLastSeen(now - 3 * 60 * minute, now))
        assertEquals("4d", com.syncdroid.shared.ui.shortLastSeen(now - 4 * 1440 * minute, now))
        assertEquals("3w", com.syncdroid.shared.ui.shortLastSeen(now - 21 * 1440 * minute, now))
        assertEquals("6mo", com.syncdroid.shared.ui.shortLastSeen(now - 190 * 1440 * minute, now))
        assertEquals("2y", com.syncdroid.shared.ui.shortLastSeen(now - 800 * 1440 * minute, now))
    }
}
