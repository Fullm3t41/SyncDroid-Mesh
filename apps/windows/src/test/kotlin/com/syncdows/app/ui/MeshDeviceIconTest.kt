package com.syncdows.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.syncdows.app.model.MeshPeer
import com.syncdroid.shared.protocol.DEVICE_ICON_NAME
import com.syncdroid.shared.ui.GlyphPart
import com.syncdroid.shared.ui.MeshDeviceGlyph
import com.syncdroid.shared.ui.MeshDeviceIcon
import com.syncdroid.shared.ui.MeshDeviceIconPicker
import java.io.File
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class MeshDeviceIconTest {
    @Test fun everyIconHasAStableKeyThatTravelsBetweenDevices() {
        val keys = MeshDeviceIcon.entries.map { it.key }
        assertEquals(keys.size, keys.toSet().size, "keys are unique")
        assertTrue(keys.all { it.isNotEmpty() && it.matches(DEVICE_ICON_NAME) })
        // Keys are on the wire: renaming one would turn other devices' icons back into initials.
        assertEquals(
            listOf("phone", "foldable", "tablet", "handheld", "handheld-pads", "handheld-mini", "dual-screen",
                "laptop", "desktop", "all-in-one", "server"),
            keys,
        )
        MeshDeviceIcon.entries.forEach { assertEquals(it, MeshDeviceIcon.of(it.key)) }
        assertNull(MeshDeviceIcon.of(null))
        assertNull(MeshDeviceIcon.of(""))
        assertNull(MeshDeviceIcon.of("hoverboard"), "an icon from a newer version shows initials")
    }

    @Test fun everyStrokeStaysInsideTheIconSquare() {
        // Strokes are 1.8 units wide, so anything nearer than 0.9 to an edge would be cut off.
        for (icon in MeshDeviceIcon.entries) for (part in icon.parts) {
            val (xs, ys) = when (part) {
                is GlyphPart.Box -> listOf(part.left, part.right) to listOf(part.top, part.bottom)
                is GlyphPart.Line -> listOf(part.x1, part.x2) to listOf(part.y1, part.y2)
                is GlyphPart.Dot -> listOf(part.x - part.radius, part.x + part.radius) to listOf(part.y - part.radius, part.y + part.radius)
            }
            assertTrue((xs + ys).all { it in 0.9f..23.1f }, "${icon.key}: $part")
        }
    }

    @Test fun thePickerChoosesAnIconOrGoesBackToInitials() = runComposeUiTest {
        var picked by mutableStateOf<String?>(null)
        setContent { MaterialTheme { MeshDeviceIconPicker(picked, "LR", onSelect = { picked = it }, Modifier.width(320.dp)) } }

        onNodeWithText("Map icon: Initials").assertExists()
        onNodeWithContentDescription("Initials").assertIsSelected()
        onNodeWithContentDescription("Handheld with trackpads").performClick()
        waitForIdle()
        assertEquals("handheld-pads", picked)
        onNodeWithText("Map icon: Handheld with trackpads").assertExists()
        onNodeWithContentDescription("Handheld with trackpads").assertIsSelected()
        onNodeWithContentDescription("Initials").assertIsNotSelected()

        onNodeWithContentDescription("Initials").performClick()
        waitForIdle()
        assertNull(picked)
    }

    /** Renders every icon in every circle the map draws, for a person to look over: build/mesh-icons-*.png. */
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun rendersEveryIconOnlineAndOfflineAtBothMapSizes() {
        val icons = MeshDeviceIcon.entries
        SwingUtilities.invokeAndWait {
            for ((width, scale) in listOf(900 to 1f, 360 to 1f, 720 to 2f)) {
                val scene = ImageComposeScene(width = width, height = 2200, density = Density(scale, 1f)) {
                    MaterialTheme {
                        Column {
                            LocalMeshView("Living room PC", icons.mapIndexed { index, icon ->
                                MeshPeer("device-$index", icon.label, online = index % 2 == 0, lastOnlineAtMillis = 1788540000000L,
                                    connected = index % 2 == 0, icon = icon.key)
                            } + MeshPeer("device-plain", "No icon chosen", online = true, connected = true), {},
                                currentDeviceIcon = MeshDeviceIcon.Desktop.key)
                        }
                    }
                }
                try {
                    scene.render().close()
                    val image = scene.render()
                    File("build/mesh-icons-map-$width-${scale.toInt()}x.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                    image.close()
                } finally { scene.close() }
            }
            // The icons large, one row on light and one on dark, to check each shape reads.
            val sheet = ImageComposeScene(width = 920, height = 200) {
                MaterialTheme {
                    Column {
                        for ((background, ink) in listOf(MaterialTheme.colorScheme.surface to MaterialTheme.colorScheme.onSurface,
                            MaterialTheme.colorScheme.secondary to MaterialTheme.colorScheme.onSecondary)) {
                            Row(Modifier.background(background).padding(12.dp)) {
                                icons.forEach { MeshDeviceGlyph(it, ink, 64.dp, Modifier.padding(end = 18.dp)) }
                            }
                        }
                    }
                }
            }
            try {
                sheet.render().close()
                val image = sheet.render()
                File("build/mesh-icons-sheet.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                image.close()
            } finally { sheet.close() }
            val picker = ImageComposeScene(width = 340, height = 260) {
                MaterialTheme { MeshDeviceIconPicker("handheld-pads", "LR", onSelect = {}, Modifier.padding(12.dp)) }
            }
            try {
                picker.render().close()
                val image = picker.render()
                File("build/mesh-icons-picker.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                image.close()
            } finally { picker.close() }
        }
    }
}
