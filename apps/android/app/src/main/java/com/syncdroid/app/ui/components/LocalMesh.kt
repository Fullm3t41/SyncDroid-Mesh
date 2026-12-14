package com.syncdroid.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.syncdroid.app.model.PeerDevice
import com.syncdroid.shared.ui.DiagramPeer
import com.syncdroid.shared.ui.MeshDiagram

@Composable
fun LocalMesh(
    currentDevice: String,
    peers: List<PeerDevice>,
    onCurrentDeviceLongPress: () -> Unit = {},
    modifier: Modifier = Modifier,
    currentDeviceIcon: String? = null,
) {
    MeshDiagram(
        currentDevice, peers.map { DiagramPeer(it.name, it.initials, it.online, it.lastOnlineAtMillis, it.syncing, it.syncProgress, it.deviceId, it.connected, it.links, it.icon) },
        onCurrentDeviceLongPress, modifier, currentDeviceIcon,
    )
}
