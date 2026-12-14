package com.syncdroid.shared.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** One stroke of a device icon, on a 24 by 24 grid. */
internal sealed interface GlyphPart {
    /** An outlined rounded rectangle. */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float, val radius: Float) : GlyphPart
    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : GlyphPart
    /** A filled dot, such as a thumbstick. */
    data class Dot(val x: Float, val y: Float, val radius: Float) : GlyphPart
}

/**
 * The icons a device can show on the mesh map instead of its initials. Each is a few strokes,
 * drawn in one weight, so they read at the size of the smallest circle on a phone.
 *
 * [key] is what travels between devices: never rename one. A key this version does not know,
 * from a newer one, shows the device's initials.
 */
enum class MeshDeviceIcon(val key: String, val label: String, internal val parts: List<GlyphPart>) {
    Phone("phone", "Phone", listOf(
        GlyphPart.Box(7f, 2.5f, 17f, 21.5f, 2.5f),
        GlyphPart.Line(11f, 18.5f, 13f, 18.5f),
    )),
    Foldable("foldable", "Foldable phone", listOf(
        GlyphPart.Box(3.5f, 4f, 20.5f, 20f, 2.5f),
        GlyphPart.Line(12f, 4.5f, 12f, 19.5f),
    )),
    Tablet("tablet", "Tablet", listOf(
        GlyphPart.Box(4.5f, 2.5f, 19.5f, 21.5f, 2.5f),
        GlyphPart.Line(11f, 18.5f, 13f, 18.5f),
    )),
    Handheld("handheld", "Handheld", listOf(
        GlyphPart.Box(1.5f, 7f, 22.5f, 17f, 4.5f),
        GlyphPart.Box(7.5f, 9.5f, 16.5f, 14.5f, 0.5f),
        GlyphPart.Dot(4.5f, 10.5f, 1.3f),
        GlyphPart.Dot(19.5f, 13.5f, 1.3f),
    )),
    HandheldTrackpads("handheld-pads", "Handheld with trackpads", listOf(
        GlyphPart.Box(1f, 6.5f, 23f, 17.5f, 3.5f),
        GlyphPart.Box(7.5f, 9f, 16.5f, 15f, 0.5f),
        GlyphPart.Dot(4.2f, 9.6f, 1.2f),
        GlyphPart.Dot(19.8f, 9.6f, 1.2f),
        GlyphPart.Line(3.4f, 13.8f, 5f, 13.8f),
        GlyphPart.Line(19f, 13.8f, 20.6f, 13.8f),
    )),
    HandheldCompact("handheld-mini", "Compact handheld", listOf(
        GlyphPart.Box(3.5f, 8f, 20.5f, 16f, 4f),
        GlyphPart.Box(8.5f, 10f, 15.5f, 14f, 0.5f),
        GlyphPart.Dot(6f, 12f, 1.1f),
        GlyphPart.Dot(18f, 12f, 1.1f),
    )),
    DualScreen("dual-screen", "Dual-screen handheld", listOf(
        GlyphPart.Box(4f, 2.5f, 20f, 11f, 1.5f),
        GlyphPart.Box(4f, 13f, 20f, 21.5f, 1.5f),
        GlyphPart.Line(10.5f, 17.25f, 13.5f, 17.25f),
        GlyphPart.Dot(7.2f, 17.25f, 1.1f),
        GlyphPart.Dot(16.8f, 17.25f, 1.1f),
    )),
    Laptop("laptop", "Laptop", listOf(
        GlyphPart.Box(5f, 5f, 19f, 15.5f, 1.5f),
        GlyphPart.Line(2.5f, 19f, 21.5f, 19f),
    )),
    Desktop("desktop", "Desktop PC", listOf(
        GlyphPart.Box(3f, 4f, 21f, 16f, 1.5f),
        GlyphPart.Line(12f, 16f, 12f, 20f),
        GlyphPart.Line(8.5f, 20f, 15.5f, 20f),
    )),
    AllInOne("all-in-one", "All-in-one", listOf(
        GlyphPart.Box(3f, 3.5f, 21f, 17f, 2f),
        GlyphPart.Line(3.5f, 13.5f, 20.5f, 13.5f),
        GlyphPart.Line(10.5f, 17f, 9.5f, 20.5f),
        GlyphPart.Line(13.5f, 17f, 14.5f, 20.5f),
        GlyphPart.Line(8.5f, 20.5f, 15.5f, 20.5f),
    )),
    Server("server", "Server or NAS", listOf(
        GlyphPart.Box(5.5f, 2.5f, 18.5f, 21.5f, 2f),
        GlyphPart.Line(9f, 7.5f, 15f, 7.5f),
        GlyphPart.Line(9f, 11.5f, 15f, 11.5f),
        GlyphPart.Dot(12f, 17f, 1.3f),
    ));

    companion object {
        /** The icon for a key heard from a device, or null for initials, including unknown keys. */
        fun of(key: String?): MeshDeviceIcon? = if (key.isNullOrEmpty()) null else entries.firstOrNull { it.key == key }
    }
}

/** Draws [icon] in [color], [size] square. */
@Composable
fun MeshDeviceGlyph(icon: MeshDeviceIcon, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawGlyph(icon.parts, color) }
}

internal fun DrawScope.drawGlyph(parts: List<GlyphPart>, color: Color) {
    val unit = size.minDimension / 24f
    val origin = Offset((size.width - unit * 24f) / 2f, (size.height - unit * 24f) / 2f)
    val stroke = Stroke(width = 1.8f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun at(x: Float, y: Float) = Offset(origin.x + x * unit, origin.y + y * unit)
    for (part in parts) when (part) {
        is GlyphPart.Box -> drawRoundRect(
            color, at(part.left, part.top),
            Size((part.right - part.left) * unit, (part.bottom - part.top) * unit),
            CornerRadius(part.radius * unit), style = stroke,
        )
        is GlyphPart.Line -> drawLine(color, at(part.x1, part.y1), at(part.x2, part.y2), stroke.width, StrokeCap.Round)
        is GlyphPart.Dot -> drawCircle(color, part.radius * unit, at(part.x, part.y))
    }
}

/**
 * Lets the user pick the icon this device shows on everyone's map, or go back to initials.
 * Sits in the rename dialog, under the name field.
 */
@Composable
fun MeshDeviceIconPicker(selected: String?, initials: String, onSelect: (String?) -> Unit, modifier: Modifier = Modifier) {
    val current = MeshDeviceIcon.of(selected)
    val options = listOf<MeshDeviceIcon?>(null) + MeshDeviceIcon.entries
    Column(modifier) {
        Text("Map icon: ${current?.label ?: "Initials"}", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(8.dp))
        BoxWithConstraints {
            val cell = 44.dp
            val gap = 6.dp
            val columns = ((maxWidth + gap) / (cell + gap)).toInt().coerceIn(1, options.size)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
                options.chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEach { option ->
                            val chosen = option == current
                            val ink = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            Surface(
                                modifier = Modifier.size(cell)
                                    .selectable(chosen, role = Role.RadioButton) { onSelect(option?.key) }
                                    .semantics { contentDescription = option?.label ?: "Initials" },
                                shape = CircleShape,
                                color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (option == null) {
                                        Text(initials, color = ink, style = MaterialTheme.typography.labelLarge,
                                            fontSize = with(LocalDensity.current) { 14.dp.toSp() }, maxLines = 1, softWrap = false)
                                    } else {
                                        MeshDeviceGlyph(option, ink, 24.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A name's initials, as the map shows them: up to two letters, or "?" for a blank name. */
fun meshInitials(name: String): String = name.trim().split(Regex("\\s+"))
    .filter(String::isNotBlank).take(2)
    .joinToString("") { it.first().uppercase() }.ifBlank { "?" }
