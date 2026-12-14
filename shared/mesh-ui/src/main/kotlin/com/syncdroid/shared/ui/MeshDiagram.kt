package com.syncdroid.shared.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class DiagramPeer(
    val name: String,
    val initials: String,
    val online: Boolean,
    val lastOnlineAtMillis: Long?,
    val syncing: Boolean,
    val syncProgress: Float?,
    val deviceId: String = name,
    /** This device has an open session with the peer. */
    val connected: Boolean = online,
    /** Other devices the peer has a session with, and whether that session is syncing. */
    val links: Map<String, Boolean> = emptyMap(),
    /** The [MeshDeviceIcon] key the peer picked, or null for its initials. */
    val icon: String? = null,
)

internal enum class MeshLineKind { Syncing, Connected, InRange, Offline }

internal data class MeshLine(val from: String, val to: String, val kind: MeshLineKind)

private const val LOCAL_NODE_ID = "\u0000this-device"
private const val MAX_ANIMATION_FRAMES = 600
/** Maps narrower than this, in dp, use the compact devices: every phone in portrait. */
private const val COMPACT_BELOW = 480
private const val COMPACT_LOCAL_CIRCLE = 40
private const val COMPACT_PEER_RING = 34

/**
 * Every line on the map. Sessions this device has, sessions between other devices, and for a
 * device with no session at all, a faint line back to this device: plain if it is in range,
 * dashed if it is offline, so it stays attached to the web.
 */
internal fun meshLines(peers: List<DiagramPeer>): List<MeshLine> {
    val present = peers.associateBy { it.deviceId }
    val lines = linkedMapOf<Pair<String, String>, MeshLineKind>()
    fun add(a: String, b: String, kind: MeshLineKind) {
        val key = if (a < b) a to b else b to a
        val existing = lines[key]
        if (existing == null || kind.ordinal < existing.ordinal) lines[key] = kind
    }
    for (peer in peers) {
        when {
            peer.syncing -> add(LOCAL_NODE_ID, peer.deviceId, MeshLineKind.Syncing)
            peer.connected && peer.online -> add(LOCAL_NODE_ID, peer.deviceId, MeshLineKind.Connected)
        }
        if (!peer.online) continue
        for ((other, syncing) in peer.links) {
            if (present[other]?.online != true) continue
            add(peer.deviceId, other, if (syncing) MeshLineKind.Syncing else MeshLineKind.Connected)
        }
    }
    val attached = lines.keys.flatMapTo(HashSet()) { listOf(it.first, it.second) }
    for (peer in peers) if (peer.deviceId !in attached) {
        add(LOCAL_NODE_ID, peer.deviceId, if (peer.online) MeshLineKind.InRange else MeshLineKind.Offline)
    }
    return lines.map { (key, kind) -> MeshLine(key.first, key.second, kind) }
}

@Composable
internal fun MeshDiagram(
    currentDevice: String,
    peers: List<DiagramPeer>,
    onRenameCurrentDevice: () -> Unit,
    modifier: Modifier = Modifier,
    /** The [MeshDeviceIcon] key this device picked, or null for its initials. */
    currentDeviceIcon: String? = null,
) {
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val line = MaterialTheme.colorScheme.outline
    val hub = MaterialTheme.colorScheme.onSurface
    val spoke = MaterialTheme.colorScheme.secondary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ordered = peers.distinctBy { it.deviceId }.sortedBy { it.deviceId }
    val lines = meshLines(ordered)
    val animating = ordered.any { it.syncing && it.syncProgress == null } || lines.any { it.kind == MeshLineKind.Syncing }
    // Read only while drawing, so a running sync redraws the lines without recomposing the map.
    val still = remember { mutableFloatStateOf(0f) }
    val phaseState: State<Float> = if (animating) rememberInfiniteTransition(label = "mesh progress").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1_200, easing = LinearEasing)),
        label = "mesh progress rotation",
    ) else still

    val web = remember { MeshWebLayout() }
    var frame by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val motion = remember { arrayOfNulls<Job>(1) }

    androidx.compose.ui.layout.SubcomposeLayout(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(surface),
    ) { constraints ->
        check(frame >= 0) // Reading the frame counter lays the map out again on each animation frame.
        val width = constraints.maxWidth
        val padding = minOf(16.dp.roundToPx(), width / 4)
        val gap = 16.dp.roundToPx()
        // Phones and narrow windows get small circles with a one-line pill, so the map stays a
        // readable web instead of a tall stack of wrapped names.
        val compact = width < COMPACT_BELOW.dp.roundToPx()
        val nodeWidth = minOf((if (compact) 120 else 128).dp.roundToPx(), (width - padding * 2).coerceAtLeast(1))
        val nodes = subcompose("devices") {
            if (compact) CompactLocalNode(currentDevice, currentDeviceIcon, onRenameCurrentDevice, hub, spoke) else Column(
                Modifier.combinedClickable(onClick = {}, onLongClick = onRenameCurrentDevice, onLongClickLabel = "Rename this device"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier.size(58.dp),
                    color = hub,
                    shape = CircleShape,
                    border = androidx.compose.foundation.BorderStroke(3.dp, spoke),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        val glyph = MeshDeviceIcon.of(currentDeviceIcon)
                        if (glyph != null) MeshDeviceGlyph(glyph, MaterialTheme.colorScheme.surface, 30.dp)
                        else Text(meshInitials(currentDevice),
                            color = MaterialTheme.colorScheme.surface,
                            style = MaterialTheme.typography.titleLarge)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(currentDevice, style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center, modifier = Modifier.background(surface))
                Text("This device", style = MaterialTheme.typography.bodySmall,
                    color = muted, textAlign = TextAlign.Center, modifier = Modifier.background(surface))
            }
            ordered.forEach { peer ->
                if (compact) CompactPeerNode(peer, phaseState, line, spoke) else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        if (peer.syncing) {
                            Canvas(Modifier.matchParentSize()) {
                                val inset = 2.dp.toPx()
                                drawCircle(color = line.copy(alpha = 0.35f),
                                    radius = size.minDimension / 2f - inset,
                                    style = Stroke(width = 3.dp.toPx()))
                                drawArc(color = spoke,
                                    startAngle = if (peer.syncProgress == null) phaseState.value - 90f else -90f,
                                    sweepAngle = peer.syncProgress?.let { 360f * it.coerceIn(0f, 1f) } ?: 105f,
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
                            }
                        }
                        Surface(Modifier.size(40.dp), color = if (peer.online) spoke else MaterialTheme.colorScheme.surface, shape = CircleShape) {
                            Box(contentAlignment = Alignment.Center) {
                                val ink = if (peer.online) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onSurfaceVariant
                                val glyph = MeshDeviceIcon.of(peer.icon)
                                if (glyph != null) MeshDeviceGlyph(glyph, ink, 24.dp)
                                else Text(peer.initials, color = ink, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(peer.name, style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center, modifier = Modifier.background(surface))
                    val detail = when {
                        peer.syncing -> peer.syncProgress?.let { "Syncing ${(it.coerceIn(0f, 1f) * 100).toInt()}%" } ?: "Syncing…"
                        peer.online -> "Online"
                        else -> lastSeenLabel(peer.lastOnlineAtMillis)
                    }
                    Text(detail, style = MaterialTheme.typography.labelSmall,
                        color = muted, textAlign = TextAlign.Center, modifier = Modifier.background(surface))
                }
            }
        // A fixed width keeps a box the same size as its label changes ("Syncing 9%" to "10%").
        }.map { it.measure(androidx.compose.ui.unit.Constraints.fixedWidth(nodeWidth)) }

        val ids = listOf(LOCAL_NODE_ID) + ordered.map { it.deviceId }
        // Nodes are measured at their natural width; the label box is at least a circle wide.
        val webNodes = nodes.mapIndexed { i, node -> MeshWebNode(ids[i], node.width + padding, node.height) }
        val firstLayout = web.width == 0
        val changed = web.update(webNodes, lines.map { it.from to it.to }, width - padding * 2, 300.dp.roundToPx(), gap)
        if (changed) {
            motion[0]?.cancel()
            if (firstLayout) web.settle() else motion[0] = scope.launch {
                var quiet = 0
                var frames = 0
                // Capped so a map that keeps twitching by a fraction of a pixel still stops.
                while (quiet < 10 && frames++ < MAX_ANIMATION_FRAMES) {
                    withFrameNanos { }
                    quiet = if (web.atRest(web.step())) quiet + 1 else 0
                    frame++
                }
                web.finish()
                frame++
            }
        }
        val mapHeight = web.mapHeight() + padding * 2
        val corners = ids.indices.associate { i ->
            val (left, top) = web.topLeft(ids[i])
            ids[i] to Triple(left + padding + (webNodes[i].width - nodes[i].width) / 2, top + padding, nodes[i].width)
        }
        // Where each circle's centre sits below the top of its box.
        val localCircle = (if (compact) COMPACT_LOCAL_CIRCLE / 2 else 29).dp.roundToPx()
        val peerCircle = (if (compact) COMPACT_PEER_RING / 2 else 26).dp.roundToPx()
        fun centre(id: String): Offset {
            val (left, top, nodeWidthPx) = corners.getValue(id)
            return Offset(left + nodeWidthPx / 2f, (top + if (id == LOCAL_NODE_ID) localCircle else peerCircle).toFloat())
        }
        val drawn = when {
            web.onGrid -> emptyList()
            web.onRing -> lines.filter { it.from == LOCAL_NODE_ID || it.to == LOCAL_NODE_ID }
            else -> lines
        }
        val segments = drawn.map { Triple(centre(it.from), centre(it.to), it.kind) }
        val canvas = subcompose("connections") {
            Canvas(Modifier) {
                val phase = phaseState.value
                segments.forEach { (start, end, kind) ->
                    when (kind) {
                        MeshLineKind.Syncing -> drawLine(spoke, start, end, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f), -phase / 360f * 34f))
                        MeshLineKind.Connected -> drawLine(spoke.copy(alpha = 0.65f), start, end, strokeWidth = 2.5.dp.toPx())
                        MeshLineKind.InRange -> drawLine(line.copy(alpha = 0.6f), start, end, strokeWidth = 1.dp.toPx())
                        MeshLineKind.Offline -> drawLine(line, start, end, strokeWidth = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 6f)))
                    }
                }
            }
        }.single().measure(androidx.compose.ui.unit.Constraints.fixed(width, mapHeight))
        layout(width, mapHeight) {
            canvas.place(0, 0)
            nodes.forEachIndexed { index, node ->
                val (left, top) = corners.getValue(ids[index])
                node.place(left, top)
            }
        }
    }
}

@Composable
private fun CompactLocalNode(name: String, icon: String?, onRename: () -> Unit, hub: Color, spoke: Color) {
    Column(
        Modifier
            .combinedClickable(onClick = {}, onLongClick = onRename, onLongClickLabel = "Rename this device")
            .semantics(mergeDescendants = true) { contentDescription = "$name, this device" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            modifier = Modifier.size(COMPACT_LOCAL_CIRCLE.dp),
            color = hub,
            shape = CircleShape,
            border = androidx.compose.foundation.BorderStroke(2.dp, spoke),
        ) {
            Box(contentAlignment = Alignment.Center) {
                val glyph = MeshDeviceIcon.of(icon)
                // Sized in dp, not sp, so large text sizes do not clip the initials inside the circle.
                if (glyph != null) MeshDeviceGlyph(glyph, MaterialTheme.colorScheme.surface, 23.dp)
                else Text(meshInitials(name), color = MaterialTheme.colorScheme.surface, style = MaterialTheme.typography.titleSmall,
                    fontSize = with(LocalDensity.current) { 15.dp.toSp() }, maxLines = 1, softWrap = false)
            }
        }
        Spacer(Modifier.height(4.dp))
        MeshPill(name, null, emphasised = true)
    }
}

@Composable
private fun CompactPeerNode(peer: DiagramPeer, phaseState: State<Float>, line: Color, spoke: Color) {
    val detail = when {
        peer.syncing -> peer.syncProgress?.let { "Syncing ${(it.coerceIn(0f, 1f) * 100).toInt()}%" } ?: "Syncing"
        peer.online -> "Online"
        else -> lastSeenLabel(peer.lastOnlineAtMillis)
    }
    Column(
        Modifier.semantics(mergeDescendants = true) { contentDescription = "${peer.name}, $detail" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(COMPACT_PEER_RING.dp), contentAlignment = Alignment.Center) {
            if (peer.syncing) {
                Canvas(Modifier.matchParentSize()) {
                    val inset = 1.5.dp.toPx()
                    val stroke = 2.5.dp.toPx()
                    drawCircle(color = line.copy(alpha = 0.35f), radius = size.minDimension / 2f - inset, style = Stroke(width = stroke))
                    drawArc(color = spoke,
                        startAngle = if (peer.syncProgress == null) phaseState.value - 90f else -90f,
                        sweepAngle = peer.syncProgress?.let { 360f * it.coerceIn(0f, 1f) } ?: 105f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                        style = Stroke(width = stroke, cap = StrokeCap.Round))
                }
            }
            Surface(Modifier.size(26.dp), color = if (peer.online) spoke else MaterialTheme.colorScheme.surface, shape = CircleShape) {
                Box(contentAlignment = Alignment.Center) {
                    val ink = if (peer.online) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onSurfaceVariant
                    val glyph = MeshDeviceIcon.of(peer.icon)
                    if (glyph != null) MeshDeviceGlyph(glyph, ink, 17.dp)
                    else Text(peer.initials, style = MaterialTheme.typography.labelSmall, fontSize = with(LocalDensity.current) { 10.dp.toSp() },
                        maxLines = 1, softWrap = false, color = ink)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        // A filled circle already says the device is online, so the pill only adds sync progress
        // or when an offline device was last seen.
        val short = when {
            peer.syncing -> peer.syncProgress?.let { "${(it.coerceIn(0f, 1f) * 100).toInt()}%" }
            peer.online -> null
            else -> shortLastSeen(peer.lastOnlineAtMillis)
        }
        MeshPill(peer.name, short, emphasised = false)
    }
}

/** A device's name on one line, cut short if need be, with an optional short detail after it. */
@Composable
private fun MeshPill(name: String, detail: String?, emphasised: Boolean) {
    // This device's pill is filled, which marks it out now that there is no "This device" line.
    val fill = if (emphasised) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surface
    val ink = if (emphasised) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface
    Surface(
        shape = RoundedCornerShape(50),
        color = fill,
        contentColor = ink,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Layout(
            content = {
                Text(name, style = if (emphasised) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (detail != null) {
                    Text(" · $detail", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = ink.copy(alpha = 0.75f))
                }
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        ) { parts, constraints ->
            // The name comes first: the detail gets what the name leaves, but never more than half
            // of the pill, so at large text sizes the name is not squeezed down to "…".
            val max = constraints.maxWidth
            val nameWants = parts[0].maxIntrinsicWidth(constraints.maxHeight)
            val detail = parts.getOrNull(1)?.let {
                val room = maxOf(max - nameWants, max / 2)
                it.measure(Constraints(maxWidth = minOf(it.maxIntrinsicWidth(constraints.maxHeight), room)))
            }
            val label = parts[0].measure(Constraints(maxWidth = (max - (detail?.width ?: 0)).coerceAtLeast(0)))
            val height = maxOf(label.height, detail?.height ?: 0)
            layout(label.width + (detail?.width ?: 0), height) {
                label.place(0, (height - label.height) / 2)
                detail?.place(label.width, (height - detail.height) / 2)
            }
        }
    }
}

/**
 * How long ago an offline device was last seen, in a few characters ("5m", "3h", "4d", "2w",
 * "6mo", "1y"), so the device's name keeps most of the pill. Screen readers get the full date.
 */
internal fun shortLastSeen(lastOnlineAtMillis: Long?, nowMillis: Long = System.currentTimeMillis()): String? {
    // A time ahead of this device's clock says nothing useful; "now" beside an offline circle
    // would read as online.
    if (lastOnlineAtMillis == null || lastOnlineAtMillis > nowMillis + 60_000) return null
    val minutes = ((nowMillis - lastOnlineAtMillis) / 60_000).coerceAtLeast(0)
    val days = minutes / (60 * 24)
    return when {
        minutes < 1 -> "<1m"
        minutes < 60 -> "${minutes}m"
        minutes < 60 * 24 -> "${minutes / 60}h"
        days < 14 -> "${days}d"
        days < 60 -> "${days / 7}w"
        days < 365 -> "${days / 30}mo"
        else -> "${days / 365}y"
    }
}

/**
 * When a device that is not here now was last seen: the time if that was today, otherwise the date.
 * A date and a time together are wider than a device's label, and wrapped with "PM" on a line of
 * its own.
 */
internal fun lastSeenLabel(
    lastOnlineAtMillis: Long?,
    now: ZonedDateTime = ZonedDateTime.now(),
    locale: Locale = Locale.getDefault(),
): String {
    if (lastOnlineAtMillis == null) return "Offline"
    val seen = Instant.ofEpochMilli(lastOnlineAtMillis).atZone(now.zone)
    val format = if (seen.toLocalDate() == now.toLocalDate()) DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    else DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
    // Some locales separate the time from AM/PM with a narrow no-break space; keep it a plain one.
    return "Last seen " + seen.format(format.withLocale(locale)).replace('\u202F', ' ')
}
