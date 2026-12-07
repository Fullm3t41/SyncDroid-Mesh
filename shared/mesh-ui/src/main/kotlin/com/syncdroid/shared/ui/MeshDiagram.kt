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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal data class DiagramPeer(
    val name: String,
    val initials: String,
    val online: Boolean,
    val lastOnlineAtMillis: Long?,
    val syncing: Boolean,
    val syncProgress: Float?,
)

@Composable
internal fun MeshDiagram(
    currentDevice: String,
    peers: List<DiagramPeer>,
    onRenameCurrentDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val line = MaterialTheme.colorScheme.outline
    val hub = MaterialTheme.colorScheme.onSurface
    val spoke = MaterialTheme.colorScheme.secondary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val progressRotation = if (peers.any { it.syncing && it.syncProgress == null }) rememberInfiniteTransition(label = "mesh progress").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1_200, easing = LinearEasing)),
        label = "mesh progress rotation",
    ).value else 0f

    androidx.compose.ui.layout.SubcomposeLayout(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(surface),
    ) { constraints ->
        val width = constraints.maxWidth
        val padding = minOf(16.dp.roundToPx(), width / 4)
        val gap = 16.dp.roundToPx()
        val nodeWidth = minOf(136.dp.roundToPx(), (width - padding * 2).coerceAtLeast(1))
        val ordered = peers.sortedByDescending { if (it.syncing) 2 else if (it.online) 1 else 0 }
        val nodes = subcompose("devices") {
            Column(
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
                        Text(currentDevice.trim().split(Regex("\\s+"))
                            .filter(String::isNotBlank).take(2)
                            .joinToString("") { it.first().uppercase() }.ifBlank { "?" },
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
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                        if (peer.syncing) {
                            Canvas(Modifier.matchParentSize()) {
                                val inset = 2.dp.toPx()
                                drawCircle(color = line.copy(alpha = 0.35f),
                                    radius = size.minDimension / 2f - inset,
                                    style = Stroke(width = 3.dp.toPx()))
                                drawArc(color = spoke,
                                    startAngle = if (peer.syncProgress == null) progressRotation - 90f else -90f,
                                    sweepAngle = peer.syncProgress?.let { 360f * it.coerceIn(0f, 1f) } ?: 105f,
                                    useCenter = false,
                                    topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                                    size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
                            }
                        }
                        Surface(Modifier.size(40.dp), color = if (peer.online) spoke else MaterialTheme.colorScheme.surface, shape = CircleShape) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(peer.initials, color = if (peer.online) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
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
        }.map { it.measure(androidx.compose.ui.unit.Constraints.fixedWidth(nodeWidth)) }
        val plan = planMeshMap(width, nodeWidth, nodes.map { it.height }, padding, gap, 332.dp.roundToPx())
        val canvas = subcompose("connections") {
            Canvas(Modifier) {
                val local = plan.positions[0]
                val origin = androidx.compose.ui.geometry.Offset(local.x + nodeWidth / 2f, local.y + 29.dp.toPx())
                if (plan.radial) ordered.forEachIndexed { index, peer ->
                    val position = plan.positions[index + 1]
                    drawLine(
                        color = if (peer.online) spoke.copy(alpha = 0.65f) else line,
                        start = origin,
                        end = androidx.compose.ui.geometry.Offset(position.x + nodeWidth / 2f, position.y + 26.dp.toPx()),
                        strokeWidth = if (peer.online) 2.5.dp.toPx() else 1.5.dp.toPx(),
                        pathEffect = if (peer.online) null else PathEffect.dashPathEffect(floatArrayOf(7f, 6f)),
                    )
                }
            }
        }.single().measure(androidx.compose.ui.unit.Constraints.fixed(width, plan.height))
        layout(width, plan.height) {
            canvas.place(0, 0)
            nodes.forEachIndexed { index, node ->
                val position = plan.positions[index]
                node.place(position.x, position.y)
            }
        }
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
