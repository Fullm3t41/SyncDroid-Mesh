package com.syncdroid.shared.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One device on the map: its whole label box, in pixels. The first node is this device. */
internal data class MeshWebNode(val id: String, val width: Int, val height: Int)

/**
 * A self-arranging layout for the mesh map. Linked devices pull together like springs, every
 * device pushes the others away, and label boxes never overlap, so the map settles where the
 * connection lines are short and clear. This device stays pinned in the middle.
 *
 * It is deterministic: the same devices and links always settle the same way. Positions are kept
 * between updates, so a device joining or a link changing moves the map smoothly instead of
 * rebuilding it.
 */
internal class MeshWebLayout {
    private val x = HashMap<String, Double>()
    private val y = HashMap<String, Double>()
    private val vx = HashMap<String, Double>()
    private val vy = HashMap<String, Double>()
    private var nodes: List<MeshWebNode> = emptyList()
    private var edges: List<Pair<String, String>> = emptyList()
    private var gap = 16
    private var fallback: MeshMapPlan? = null
    // Whether the grid is showing because the web could not settle without overlaps, as opposed
    // to the map being too narrow; only the first sticks while sizes change.
    private var gridFromOverlap = false
    // The part of the layout area the map shows: from the top of the highest box to the bottom of
    // the lowest, so the empty room the layout keeps for moving does not show as blank space.
    // It only grows while the map moves, and shrinks to fit once it rests.
    private var viewTop = 0.0
    private var viewBottom = 0.0

    var width = 0
        private set
    var height = 0
        private set

    /**
     * Applies the current devices, links and space. Returns true when anything changed, after
     * which [step] moves the map toward its new resting place.
     */
    fun update(nodes: List<MeshWebNode>, edges: List<Pair<String, String>>, width: Int, minimumHeight: Int, gap: Int): Boolean {
        require(nodes.isNotEmpty())
        val ids = nodes.mapTo(HashSet()) { it.id }
        val cleanEdges = edges.filter { (a, b) -> a != b && a in ids && b in ids }
            .map { (a, b) -> if (a < b) a to b else b to a }.distinct().sortedWith(compareBy({ it.first }, { it.second }))
        val height = requiredHeight(nodes, width, minimumHeight, gap)
        if (nodes == this.nodes && cleanEdges == this.edges && width == this.width && height == this.height && gap == this.gap) {
            return false
        }
        // A map already on the grid stays on it while only sizes change: hopping back to the web
        // and then to the grid again each time a label changed made the map flicker.
        // Widths change when the map switches between full and compact devices, which may well
        // fit as a web, so that gets a fresh try.
        val keepGrid = gridFromOverlap && nodes.map { it.id } == this.nodes.map { it.id } && cleanEdges == this.edges &&
            nodes.map { it.width } == this.nodes.map { it.width }
        val hadView = this.width > 0
        if (this.width > 0 && (width != this.width || height != this.height)) {
            val sx = width.toDouble() / this.width
            val sy = height.toDouble() / this.height
            x.keys.forEach { x[it] = x.getValue(it) * sx }
            y.keys.forEach { y[it] = y.getValue(it) * sy }
            viewTop *= sy; viewBottom *= sy
        }
        this.nodes = nodes
        this.edges = cleanEdges
        this.width = width
        this.height = height
        this.gap = gap
        this.fallback = null
        this.gridFromOverlap = false
        (x.keys - ids).toList().forEach { x.remove(it); y.remove(it); vx.remove(it); vy.remove(it) }
        nodes.forEachIndexed { index, node -> if (node.id !in x) place(index, node) }
        if (hadView) growView() else fitView()
        // Without room for two grid columns, a web is a tall column with lines running behind the
        // labels (two boxes with only a gap between them still looked that way), so a window that
        // narrow gets the tidy grid instead. This is checked afresh on every update, so widening
        // the window brings the web back.
        val columns = (width - gap) / (nodes.maxOf { it.width } + gap)
        if (keepGrid) useFallback(fromOverlap = true)
        else if (nodes.size > 2 && columns < 2) useFallback(fromOverlap = false)
        return true
    }

    /** Moves every device one small step. Returns how far the furthest one moved, in pixels. */
    fun step(): Double {
        if (fallback != null) return 0.0
        val count = nodes.size
        val cx = width / 2.0
        val cy = height / 2.0
        val fx = DoubleArray(count)
        val fy = DoubleArray(count)
        val px = DoubleArray(count) { x.getValue(nodes[it].id) }
        val py = DoubleArray(count) { y.getValue(nodes[it].id) }
        val typical = nodes.sumOf { (it.width + it.height) / 2.0 } / count
        for (i in 0 until count) for (j in i + 1 until count) {
            var dx = px[j] - px[i]
            var dy = py[j] - py[i]
            if (abs(dx) < 0.01 && abs(dy) < 0.01) { dx = 0.5 + j * 0.01; dy = 0.25 }
            val distance = hypot(dx, dy)
            val push = min(REPULSION * typical * typical / (distance * distance), MAX_FORCE)
            fx[i] -= dx / distance * push; fy[i] -= dy / distance * push
            fx[j] += dx / distance * push; fy[j] += dy / distance * push
        }
        val index = nodes.withIndex().associate { it.value.id to it.index }
        val rest = typical * 1.6 + gap
        for ((a, b) in edges) {
            val i = index.getValue(a)
            val j = index.getValue(b)
            val dx = px[j] - px[i]
            val dy = py[j] - py[i]
            val distance = max(hypot(dx, dy), 0.01)
            val pull = (distance - rest) * SPRING
            fx[i] += dx / distance * pull; fy[i] += dy / distance * pull
            fx[j] -= dx / distance * pull; fy[j] -= dy / distance * pull
        }
        var moved = 0.0
        for (i in 1 until count) {
            val id = nodes[i].id
            fx[i] += (cx - px[i]) * GRAVITY
            fy[i] += (cy - py[i]) * GRAVITY
            var nvx = (vx.getValue(id) + fx[i]) * DAMPING
            var nvy = (vy.getValue(id) + fy[i]) * DAMPING
            val speed = hypot(nvx, nvy)
            if (speed > MAX_SPEED) { nvx *= MAX_SPEED / speed; nvy *= MAX_SPEED / speed }
            vx[id] = nvx; vy[id] = nvy
            px[i] += nvx; py[i] += nvy
        }
        // Label boxes must never overlap: separate any that do along the shorter overlap.
        repeat(3) {
            for (i in 0 until count) for (j in i + 1 until count) {
                val dx = px[j] - px[i]
                val dy = py[j] - py[i]
                val ox = (nodes[i].width + nodes[j].width) / 2.0 + gap - abs(dx)
                val oy = (nodes[i].height + nodes[j].height) / 2.0 + gap - abs(dy)
                if (ox <= 0 || oy <= 0) continue
                val share = if (i == 0) 0.0 else 0.5
                val sx = if (dx > 0 || (dx == 0.0 && j % 2 == 0)) 1 else -1
                val sy = if (dy > 0 || (dy == 0.0 && j % 2 == 0)) 1 else -1
                // Separate along the shorter overlap, unless that would push a box off the map:
                // a box pushed against the edge and clamped back stays overlapping for good.
                val fitsX = inside(px[i] - sx * ox * share, nodes[i].width, width) &&
                    inside(px[j] + sx * ox * (1 - share), nodes[j].width, width)
                val fitsY = inside(py[i] - sy * oy * share, nodes[i].height, height) &&
                    inside(py[j] + sy * oy * (1 - share), nodes[j].height, height)
                val alongX = if (ox < oy) fitsX || !fitsY else !fitsY && fitsX
                if (alongX) {
                    px[i] -= sx * ox * share; px[j] += sx * ox * (1 - share)
                } else {
                    py[i] -= sy * oy * share; py[j] += sy * oy * (1 - share)
                }
                for (k in intArrayOf(i, j)) {
                    px[k] = px[k].coerceIn(nodes[k].width / 2.0, max(nodes[k].width / 2.0, width - nodes[k].width / 2.0))
                    py[k] = py[k].coerceIn(nodes[k].height / 2.0, max(nodes[k].height / 2.0, height - nodes[k].height / 2.0))
                }
            }
        }
        px[0] = cx; py[0] = cy
        for (i in 0 until count) {
            val node = nodes[i]
            val nx = px[i].coerceIn(node.width / 2.0, max(node.width / 2.0, width - node.width / 2.0))
            val ny = py[i].coerceIn(node.height / 2.0, max(node.height / 2.0, height - node.height / 2.0))
            moved = max(moved, hypot(nx - x.getValue(node.id), ny - y.getValue(node.id)))
            x[node.id] = nx; y[node.id] = ny
        }
        easeView()
        return moved
    }

    /** Runs the layout until it rests. If boxes still overlap, falls back to a tidy grid. */
    fun settle(maxSteps: Int = 1_500) {
        var quiet = 0
        for (stepIndex in 0 until maxSteps) {
            quiet = if (step() < SETTLED) quiet + 1 else 0
            if (quiet >= 10) break
        }
        fitView()
        if (overlaps()) useFallback(fromOverlap = true)
    }

    /** Whether the map has come to rest; used to stop animating. */
    fun atRest(lastMove: Double): Boolean = lastMove < SETTLED

    /** Called when an animated update has stopped moving, in case it rested in a tangle. */
    fun finish() {
        fitView()
        if (overlaps()) useFallback(fromOverlap = true)
    }

    private fun fitView() {
        viewTop = nodes.minOf { y.getValue(it.id) - it.height / 2.0 }
        viewBottom = nodes.maxOf { y.getValue(it.id) + it.height / 2.0 }
    }

    /**
     * While the map moves, the view grows at once to keep every box in sight, but shrinks only a
     * little each step, so a row that empties closes up smoothly instead of snapping shut at rest.
     */
    private fun easeView() {
        val top = nodes.minOf { y.getValue(it.id) - it.height / 2.0 }
        val bottom = nodes.maxOf { y.getValue(it.id) + it.height / 2.0 }
        viewTop = if (top < viewTop) top else viewTop + (top - viewTop) * VIEW_EASE
        viewBottom = if (bottom > viewBottom) bottom else viewBottom + (bottom - viewBottom) * VIEW_EASE
    }

    private fun growView() {
        viewTop = min(viewTop, nodes.minOf { y.getValue(it.id) - it.height / 2.0 })
        viewBottom = max(viewBottom, nodes.maxOf { y.getValue(it.id) + it.height / 2.0 })
    }

    /** The top-left corner of a device's label box. */
    fun topLeft(id: String): Pair<Int, Int> {
        val node = nodes.first { it.id == id }
        fallback?.let { plan -> return plan.positions[nodes.indexOf(node)].let { it.x to it.y } }
        return (x.getValue(id) - node.width / 2.0).toInt() to (y.getValue(id) - node.height / 2.0 - viewTop).toInt()
    }

    fun mapHeight(): Int = fallback?.height ?: ceil(viewBottom - viewTop).toInt()

    /** The map is showing the grid, where lines would run through the boxes, so none are drawn. */
    val onGrid: Boolean get() = fallback?.radial == false

    /**
     * The map is showing a ring around this device: lines from this device to each other device
     * stay clear, but lines between other devices would cross the middle, so only the first are drawn.
     */
    val onRing: Boolean get() = fallback?.radial == true

    internal fun overlaps(): Boolean {
        for (i in nodes.indices) for (j in 0 until i) {
            val (ax, ay) = topLeft(nodes[i].id)
            val (bx, by) = topLeft(nodes[j].id)
            if (ax < bx + nodes[j].width && bx < ax + nodes[i].width &&
                ay < by + nodes[j].height && by < ay + nodes[i].height) return true
        }
        return false
    }

    private fun useFallback(fromOverlap: Boolean) {
        gridFromOverlap = fromOverlap
        val nodeWidth = nodes.maxOf { it.width }
        fallback = planMeshMap(width, nodeWidth, nodes.map { it.height }, gap, gap, height).let { plan ->
            // The grid is laid out for the widest box; centre narrower boxes in their cell.
            plan.copy(positions = plan.positions.mapIndexed { i, p -> MeshMapPosition(p.x + (nodeWidth - nodes[i].width) / 2, p.y) })
        }
    }

    private fun place(index: Int, node: MeshWebNode) {
        vx[node.id] = 0.0; vy[node.id] = 0.0
        if (index == 0) { x[node.id] = width / 2.0; y[node.id] = height / 2.0; return }
        // Start beside a device it is linked to, if one is already placed, else on a ring.
        val anchor = edges.firstNotNullOfOrNull { (a, b) ->
            when (node.id) { a -> b; b -> a; else -> null }?.takeIf { it in x && it != nodes[0].id }
        }
        val angle = index * GOLDEN_ANGLE
        val radius = min(width, height) / 3.0
        val ax = anchor?.let(x::getValue) ?: (width / 2.0)
        val ay = anchor?.let(y::getValue) ?: (height / 2.0)
        val reach = if (anchor == null) radius else radius / 2
        x[node.id] = ax + cos(angle) * reach
        y[node.id] = ay + sin(angle) * reach
    }

    companion object {
        private const val REPULSION = 0.9
        private const val SPRING = 0.02
        private const val GRAVITY = 0.006
        private const val DAMPING = 0.78
        private const val MAX_FORCE = 30.0
        private const val MAX_SPEED = 24.0
        private const val SETTLED = 0.2
        private const val VIEW_EASE = 0.15
        private val GOLDEN_ANGLE = PI * (3 - sqrt(5.0))

        private fun inside(centre: Double, size: Int, span: Int) =
            centre >= size / 2.0 - 0.01 && centre <= span - size / 2.0 + 0.01

        /** Enough room for every label box with space left over for the lines between them. */
        fun requiredHeight(nodes: List<MeshWebNode>, width: Int, minimumHeight: Int, gap: Int): Int {
            val widest = nodes.maxOf { it.width }
            val tallest = nodes.maxOf { it.height }
            val columns = max(1, (width - gap) / (widest + gap))
            val rows = ceil(nodes.size / columns.toDouble())
            val area = nodes.sumOf { (it.width + gap * 2.0) * (it.height + gap * 2.0) } * 2.2 / max(width, 1)
            // This device is pinned in the middle, so leave a full row above and below it; without
            // that room, devices that fit in one row had nowhere to go but on top of each other.
            val aroundCentre = if (nodes.size >= 2) nodes[0].height + 2 * (tallest + gap) + gap else 0
            return maxOf(minimumHeight, ceil(rows * (tallest + gap) * 1.4 + gap).toInt(), ceil(area).toInt(), aroundCentre)
        }
    }
}
