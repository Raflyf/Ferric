package dev.livelydesk.ferric.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.livelydesk.ferric.core.PlaybackUiState
import dev.livelydesk.ferric.ui.theme.FerricModalBottomSheet
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.ferricGlassSurface
import kotlin.math.roundToInt
import uniffi.ferric_mobile_ffi.FfiConnectPeer
import uniffi.ferric_mobile_ffi.FfiDeviceKind
import uniffi.ferric_mobile_ffi.FfiPendingConnectPeer
import uniffi.ferric_mobile_ffi.FfiQrCode
import uniffi.ferric_mobile_ffi.FfiTrustedDevice

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(
    state: PlaybackUiState,
    onDismiss: () -> Unit,
    onSheetVisibilityChanged: (Boolean) -> Unit,
    onSetConnectEnabled: (Boolean) -> Unit,
    onSwitchSpeaker: (String) -> Unit,
    onSetVolume: (String, Float) -> Unit,
    onPreviewVolume: (String, Float) -> Unit = onSetVolume,
    onOpenSystemOutputSwitcher: () -> Unit,
    onLoadQrCode: (Boolean) -> Unit,
    onCopyPairingUri: (String) -> Unit,
    onScanQrCode: () -> Unit,
    onPairWithUri: (String) -> Unit,
    onApprovePeer: (String) -> Unit,
    onDenyPeer: (String) -> Unit,
    onRevokeTrustedDevice: (String) -> Unit,
) {
    val palette = LocalFerricPalette.current
    val connect = state.connectState
    val activePeer: FfiConnectPeer? = connect.peers.firstOrNull {
        it.connected && it.deviceId == connect.activeSpeakerId
    }
    val activeName = if (connect.isLocalActiveSpeaker || activePeer == null) {
        "This phone"
    } else {
        activePeer.deviceName
    }
    val activeSubtitle = if (connect.isLocalActiveSpeaker || activePeer == null) {
        state.currentTrack?.let { "${it.title} - ${it.artist}" } ?: state.activeOutputRoute
    } else {
        if (activePeer.nowPlayingTitle.isNotBlank()) {
            "${activePeer.nowPlayingTitle} - ${activePeer.nowPlayingArtist}"
        } else if (activePeer.viaRelay) {
            "Linked over Cloud E2EE · Anywhere"
        } else {
            "Connected over encrypted Wi-Fi LAN"
        }
    }
    val activeTargetId = if (connect.isLocalActiveSpeaker || activePeer == null) {
        connect.localDeviceId
    } else {
        activePeer.deviceId
    }
    val remoteVol = if (connect.isLocalActiveSpeaker || activePeer == null) {
        state.localVolume
    } else {
        activePeer.volumeNorm
    }

    var isDraggingVol by remember { mutableStateOf(false) }
    var sliderVol by remember(activeTargetId) { mutableFloatStateOf(remoteVol.coerceIn(0f, 1f)) }
    var lastVolPushUptimeMs by remember { mutableLongStateOf(0L) }
    var lastVolCommitUptimeMs by remember { mutableLongStateOf(0L) }
    var showGuestQr by remember { mutableStateOf(false) }
    var manualUri by remember { mutableStateOf("") }

    LaunchedEffect(remoteVol, isDraggingVol) {
        if (isDraggingVol) return@LaunchedEffect
        val rem = 1_200L - (android.os.SystemClock.uptimeMillis() - lastVolCommitUptimeMs)
        if (rem > 0L) kotlinx.coroutines.delay(rem)
        if (!isDraggingVol) {
            sliderVol = remoteVol.coerceIn(0f, 1f)
        }
    }

    DisposableEffect(Unit) {
        onSheetVisibilityChanged(true)
        onDispose { onSheetVisibilityChanged(false) }
    }

    FerricModalBottomSheet(
        onDismissRequest = onDismiss,
        coverShade = state.coverShade,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Connect",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = if (!connect.enabled) {
                            "Ferric Connect is off · Local playback and music accounts stay active"
                        } else if (connect.isAccountReady) {
                            if (connect.relayConnected) {
                                "Cloud E2EE + Wi-Fi Connect active (works across any network)"
                            } else {
                                "Auto-Connect active (same Spotify / YouTube Music account)"
                            }
                        } else {
                            "Sign in to Spotify or YouTube Music on PC & phone to link automatically anywhere"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                }
                Switch(
                    checked = connect.enabled,
                    onCheckedChange = { enabled ->
                        if (!enabled) showGuestQr = false
                        onSetConnectEnabled(enabled)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.onAccent,
                        checkedTrackColor = palette.accent,
                        uncheckedThumbColor = palette.textSecondary,
                        uncheckedTrackColor = palette.elevated,
                        uncheckedBorderColor = palette.border,
                    ),
                )
            }

            if (!connect.enabled) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.elevated,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Ferric Connect is turned off",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "Cloud Relay, local Wi-Fi discovery, and remote device control are stopped. Turn the switch above back on anytime to auto-link with your Desktop PC.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                        )
                    }
                }
            } else {
            // Active Speaker Highlight Card (Connect-style)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = palette.cornerRadiusDp,
                        accentGlow = palette.accent,
                        fallbackColor = palette.elevated,
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Equalizer,
                                    contentDescription = null,
                                    tint = palette.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = activeName,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = activeSubtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = if (activePeer != null && !connect.isLocalActiveSpeaker && activePeer.deviceKind == FfiDeviceKind.DESKTOP) {
                                Icons.Rounded.Computer
                            } else {
                                Icons.Rounded.Smartphone
                            },
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(30.dp),
                        )
                    }

                    // Live Volume Slider (controls active Desktop PC or Phone directly)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "Volume",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                        Slider(
                            value = sliderVol,
                            onValueChange = { nextVol ->
                                isDraggingVol = true
                                sliderVol = nextVol
                                val nowUp = android.os.SystemClock.uptimeMillis()
                                if (nowUp - lastVolPushUptimeMs >= 20L) {
                                    lastVolPushUptimeMs = nowUp
                                    onPreviewVolume(activeTargetId, nextVol)
                                }
                            },
                            onValueChangeFinished = {
                                isDraggingVol = false
                                lastVolCommitUptimeMs = android.os.SystemClock.uptimeMillis()
                                onSetVolume(activeTargetId, sliderVol)
                            },
                            valueRange = 0f..1f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = palette.accent,
                                activeTrackColor = palette.accent,
                                inactiveTrackColor = palette.border,
                            ),
                        )
                        Text(
                            text = "${(sliderVol * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                            modifier = Modifier.width(36.dp),
                        )
                    }
                }
            }

            // Pending 1-click TOFU Device Approval requests
            if (connect.pendingApprovals.isNotEmpty()) {
                Text(
                    text = "Approval needed",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.accent,
                )
                connect.pendingApprovals.forEach { pending ->
                    PendingApprovalCard(
                        pending = pending,
                        onAllow = { onApprovePeer(pending.deviceId) },
                        onDeny = { onDenyPeer(pending.deviceId) },
                    )
                }
            }

            // Switch Output To: Device List
            Text(
                text = "Switch output to",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textSecondary,
            )

            DeviceTargetRow(
                title = "This phone",
                subtitle = state.activeOutputRoute,
                isDesktop = false,
                isActive = connect.isLocalActiveSpeaker,
                isConnected = true,
                onClick = { onSwitchSpeaker(connect.localDeviceId) },
            )

            if (connect.peers.isEmpty() && connect.pendingApprovals.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .ferricGlassSurface(
                            palette = palette,
                            cornerRadius = 14.dp,
                            fallbackColor = palette.elevated,
                        ),
                ) {
                    Text(
                        text = if (connect.relayConnected) {
                            "Cloud E2EE online · Open Ferric Desktop signed into the same Spotify or YouTube Music account on any Wi-Fi or cellular network."
                        } else {
                            "Searching Wi-Fi (${connect.localIp}:${connect.localTcpPort}) and Cloud Relay for Ferric Desktop or other devices on the same account..."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                connect.peers.forEach { peer ->
                    val modeTag = if (peer.viaRelay) "Cloud E2EE" else "Wi-Fi Direct"
                    DeviceTargetRow(
                        title = peer.deviceName,
                        subtitle = if (peer.connected) {
                            if (peer.nowPlayingTitle.isNotBlank()) {
                                "$modeTag · ${peer.nowPlayingTitle} - ${peer.nowPlayingArtist}"
                            } else {
                                "Connected · $modeTag"
                            }
                        } else {
                            "Connecting · ${peer.addr}"
                        },
                        isDesktop = peer.deviceKind == FfiDeviceKind.DESKTOP,
                        isActive = peer.deviceId == connect.activeSpeakerId,
                        isConnected = peer.connected,
                        onClick = { onSwitchSpeaker(peer.deviceId) },
                    )
                }
            }
            }

            // Trusted Devices management (visible even while Connect is paused so devices can be revoked anytime)
            if (connect.trustedDevices.isNotEmpty()) {
                Text(
                    text = "Trusted devices",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textSecondary,
                )
                connect.trustedDevices.forEach { device ->
                    TrustedDeviceRow(
                        device = device,
                        onRevoke = { onRevokeTrustedDevice(device.deviceId) },
                    )
                }
            }

            // System Audio Output Switcher (Bluetooth / Wired / Phone Speaker)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .ferricGlassSurface(
                        palette = palette,
                        cornerRadius = 22.dp,
                        fallbackColor = palette.elevated,
                    )
                    .clickable(onClick = onOpenSystemOutputSwitcher),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Rounded.Speaker, contentDescription = null, tint = palette.textPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text("System Audio Output (${state.activeOutputRoute})", color = palette.textPrimary)
                }
            }

            // Guest Mode QR / Pairing URI fallback (only when Connect is enabled)
            if (connect.enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        showGuestQr = !showGuestQr
                        if (showGuestQr) onLoadQrCode(false)
                    },
                ) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = null, tint = palette.accent)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (showGuestQr) "Hide QR Pairing" else "Guest QR Pairing",
                        color = palette.accent,
                    )
                }
                OutlinedButton(
                    onClick = onScanQrCode,
                    border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.55f)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Scan QR", color = palette.accent)
                }
            }

            if (showGuestQr) {
                GuestQrSection(
                    qrCode = state.connectQrCode,
                    manualUri = manualUri,
                    onManualUriChange = { manualUri = it },
                    onScanQr = onScanQrCode,
                    onRegenerate = { onLoadQrCode(true) },
                    onCopyUri = onCopyPairingUri,
                    onPair = {
                        if (manualUri.isNotBlank()) {
                            onPairWithUri(manualUri.trim())
                            manualUri = ""
                        }
                    },
                )
            }
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun DeviceTargetRow(
    title: String,
    subtitle: String,
    isDesktop: Boolean,
    isActive: Boolean,
    isConnected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 14.dp,
                accentGlow = if (isActive) palette.accent else Color.Unspecified,
                fallbackColor = if (isActive) palette.elevated else palette.surface,
            )
            .clickable(enabled = isConnected, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = if (isDesktop) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                contentDescription = null,
                tint = if (isActive) palette.accent else palette.textPrimary,
                modifier = Modifier.size(24.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isActive) palette.accent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isActive) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Active output",
                    tint = palette.accent,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun GuestQrSection(
    qrCode: FfiQrCode?,
    manualUri: String,
    onManualUriChange: (String) -> Unit,
    onScanQr: () -> Unit,
    onRegenerate: () -> Unit,
    onCopyUri: (String) -> Unit,
    onPair: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = palette.cornerRadiusDp,
                fallbackColor = palette.elevated,
            ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Button(
                onClick = onScanQr,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = null,
                    tint = if (palette.isLight) Color.White else Color.Black,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Scan Desktop QR Code",
                    color = if (palette.isLight) Color.White else Color.Black,
                )
            }
            if (qrCode != null && qrCode.size > 0u) {
                val qrDim = qrCode.size.toInt()
                Box(
                    modifier = Modifier
                        .size(164.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .padding(10.dp),
                ) {
                    Canvas(modifier = Modifier.size(144.dp)) {
                        val cell = size.width / qrDim.toFloat()
                        for (y in 0 until qrDim) {
                            for (x in 0 until qrDim) {
                                val idx = y * qrDim + x
                                if (idx < qrCode.modules.size && qrCode.modules[idx]) {
                                    drawRect(
                                        color = Color.Black,
                                        topLeft = Offset(x * cell, y * cell),
                                        size = Size(cell + 0.5f, cell + 0.5f),
                                    )
                                }
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRegenerate) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Regenerate")
                    }
                    OutlinedButton(onClick = { onCopyUri(qrCode.uri) }) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy URI")
                    }
                }
            }

            OutlinedTextField(
                value = manualUri,
                onValueChange = onManualUriChange,
                singleLine = true,
                label = { Text("Paste Desktop ferric://pair?... URI") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = onPair,
                enabled = manualUri.trim().startsWith("ferric://pair?"),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Pair Guest Device", color = if (palette.isLight) Color.White else Color.Black)
            }
        }
    }
}

@Composable
private fun PendingApprovalCard(
    pending: FfiPendingConnectPeer,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    val transport = if (pending.viaRelay) "Cloud E2EE" else "Wi-Fi Direct"
    val statusText = when {
        pending.locallyApproved -> "Waiting for approval on ${pending.deviceName}..."
        pending.peerAlreadyApproved -> "Approved on other device · Tap Allow to link"
        else -> "$transport · Wants to connect to this phone"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .ferricGlassSurface(
                palette = palette,
                cornerRadius = 14.dp,
                accentGlow = palette.accent,
                fallbackColor = palette.elevated,
            ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (pending.deviceKind == FfiDeviceKind.DESKTOP) {
                        Icons.Rounded.Computer
                    } else {
                        Icons.Rounded.Smartphone
                    },
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(24.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pending.deviceName,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onAllow,
                    enabled = !pending.locallyApproved,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (pending.locallyApproved) "Waiting..." else "Allow",
                        color = if (palette.isLight) Color.White else Color.Black,
                    )
                }
                OutlinedButton(
                    onClick = onDeny,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Deny", color = palette.textPrimary)
                }
            }
        }
    }
}

@Composable
private fun TrustedDeviceRow(
    device: FfiTrustedDevice,
    onRevoke: () -> Unit,
) {
    val palette = LocalFerricPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (device.deviceKind == FfiDeviceKind.DESKTOP) {
                    Icons.Rounded.Computer
                } else {
                    Icons.Rounded.Smartphone
                },
                contentDescription = null,
                tint = if (device.connected) palette.accent else palette.textSecondary,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.deviceName,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "#${device.fingerprint} · ${if (device.connected) "Online" else "Offline"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(onClick = onRevoke) {
                Text("Revoke", color = palette.textSecondary)
            }
        }
    }
}
