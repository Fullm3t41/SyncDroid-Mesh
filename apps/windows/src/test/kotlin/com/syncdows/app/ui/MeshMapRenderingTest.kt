package com.syncdows.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.syncdows.app.model.MeshPeer
import java.io.File
import javax.swing.SwingUtilities
import kotlin.test.Test

class MeshMapRenderingTest {
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun rendersLongNamesAndDetailsAtWideAndNarrowWidths() {
        SwingUtilities.invokeAndWait {
            for ((width, scale) in listOf(900 to 1f, 380 to 1.5f, 360 to 1f)) {
                val scene = ImageComposeScene(width = width, height = 1800, density = Density(1f, scale)) {
                    MaterialTheme {
                        Column {
                            LocalMeshView("Living room Windows gaming computer", (0 until 8).map { index ->
                                MeshPeer("device-$index", listOf("Bedroom handheld gaming device", "Galaxy Fold 5", "Office desktop computer", "A very long device name that must wrap completely")[index % 4],
                                    online = index % 3 != 0, lastOnlineAtMillis = 1788540000000L,
                                    syncing = index == 1, syncProgress = if (index == 1) 0.63f else null,
                                    connected = index == 1 || index == 2,
                                    // A small web between other devices: 2-4-5 and 5-7, with 4-5 syncing.
                                    links = mapOf(
                                        2 to mapOf("device-4" to false),
                                        4 to mapOf("device-2" to false, "device-5" to true),
                                        5 to mapOf("device-4" to true, "device-7" to false),
                                        7 to mapOf("device-5" to false),
                                    )[index].orEmpty())
                            }, {})
                        }
                    }
                }
                try {
                    scene.render().close()
                    val image = scene.render()
                    File("build/mesh-map-$width.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                    image.close()
                } finally { scene.close() }
            }
        }
    }
}
