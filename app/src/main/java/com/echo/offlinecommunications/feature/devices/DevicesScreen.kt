package com.echo.offlinecommunications.feature.devices

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.echo.offlinecommunications.app.EchoUiState
import com.echo.offlinecommunications.core.network.QrCodeGenerator
import com.echo.offlinecommunications.domain.PeerAuthState
import com.echo.offlinecommunications.domain.PeerDevice
import com.echo.offlinecommunications.domain.TransportSelectionMode
import com.echo.offlinecommunications.domain.TransportType
import com.echo.offlinecommunications.ui.components.LiveQrScannerDialog
import com.echo.offlinecommunications.ui.components.QrCodeImage
import com.echo.offlinecommunications.ui.components.StatusPill
import com.echo.offlinecommunications.ui.components.TacticalPanel
import com.echo.offlinecommunications.ui.theme.EchoColors

@Composable
fun DevicesScreen(
    state: EchoUiState,
    onScanClick: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onConnectPeer: (String) -> Unit,
    onCancelConnection: (String) -> Unit,
    onConnectAndJoinBeacon: (String, String) -> Unit,
    onConfirmVerification: (String) -> Unit,
    onRejectVerification: (String) -> Unit,
    onDisconnectPeer: (String) -> Unit,
    onBlockPeer: (String) -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenPrivateDm: (String) -> Unit,
    onHostHotspot: () -> Unit,
    onConnectHotspot: (String, String) -> Unit,
    onConnectHotspotGateway: (String) -> Unit,
    onDetectHotspotGatewayIp: () -> String?
) {
    var showHotspotDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.BgMain)
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "NEARBY DEVICES",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "MODE: ${state.settings.transportMode.displayName.uppercase()}",
                    color = EchoColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { showHotspotDialog = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null, tint = EchoColors.Accent)
                    Spacer(Modifier.width(4.dp))
                    Text("HOTSPOT", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                Button(
                    onClick = onScanClick,
                    enabled = state.sessionActive && state.settings.transportMode != TransportSelectionMode.LOCAL_HOTSPOT_ONLY,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EchoColors.Accent,
                        contentColor = EchoColors.BgMain
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("SCAN", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (state.permissionAudit?.canDiscoverPeers == false) {
            TacticalPanel(borderColor = EchoColors.Emergency, backgroundColor = EchoColors.EmergencyDim) {
                Text(
                    text = "RADIO PERMISSIONS MISSING",
                    color = EchoColors.Emergency,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Bluetooth / Nearby Wi-Fi permissions are required to discover nearby devices.",
                    color = EchoColors.TextPrimary,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = onRequestPermissions,
                    colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Emergency, contentColor = EchoColors.BgMain)
                ) {
                    Text("GRANT PERMISSIONS", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        val health = state.transportHealth
        val mode = state.settings.transportMode
        if (health != null && !health.isBluetoothEnabled &&
            mode != TransportSelectionMode.WIFI_DIRECT_ONLY &&
            mode != TransportSelectionMode.LOCAL_HOTSPOT_ONLY
        ) {
            TacticalPanel(borderColor = EchoColors.Warning, backgroundColor = EchoColors.WarningDim) {
                Text(
                    text = "BLUETOOTH IS OFF",
                    color = EchoColors.Warning,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Text(
                    text = "Turn ON Bluetooth in Quick Settings for Nearby/BT discovery.",
                    color = EchoColors.TextPrimary,
                    fontSize = 11.sp
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        if (health != null && !health.isWifiEnabled && mode != TransportSelectionMode.BLUETOOTH_ONLY) {
            TacticalPanel(borderColor = EchoColors.Warning, backgroundColor = EchoColors.WarningDim) {
                Text(
                    text = "WIFI IS OFF",
                    color = EchoColors.Warning,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Text(
                    text = "Turn ON Wi-Fi for faster Wi-Fi Direct / Nearby links and lower RTT.",
                    color = EchoColors.TextPrimary,
                    fontSize = 11.sp
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        if (!state.isSystemLocationEnabled && mode != TransportSelectionMode.BLUETOOTH_ONLY) {
            TacticalPanel(borderColor = EchoColors.Emergency, backgroundColor = EchoColors.EmergencyDim) {
                Text(
                    text = "DEVICE LOCATION IS OFF",
                    color = EchoColors.Emergency,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Android requires the Location toggle ON for Nearby & Wi-Fi Direct scanning.",
                    color = EchoColors.TextPrimary,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = onOpenLocationSettings,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EchoColors.Emergency,
                        contentColor = EchoColors.BgMain
                    )
                ) {
                    Text("ENABLE LOCATION", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (state.hotspotCredentials != null) {
            val creds = state.hotspotCredentials
            TacticalPanel(borderColor = EchoColors.Accent) {
                Text(
                    text = "LOCAL HOTSPOT • ${creds.ssid} / ${creds.passphrase}",
                    color = EchoColors.Accent,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        if (!state.sessionActive && state.peers.isEmpty()) {
            TacticalPanel(borderColor = EchoColors.Warning) {
                Text(
                    text = "SESSION STANDBY",
                    color = EchoColors.Warning,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Tap START on the Radio tab to scan for nearby devices.",
                    color = EchoColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        } else if (state.peers.isEmpty()) {
            val isHotspotMode = state.settings.transportMode == TransportSelectionMode.LOCAL_HOTSPOT_ONLY
            TacticalPanel {
                Text(
                    text = when {
                        isHotspotMode && state.hotspotCredentials != null -> "LOCAL HOTSPOT HOST ACTIVE"
                        isHotspotMode -> "LOCAL HOTSPOT READY"
                        else -> "SCANNING NEARBY..."
                    },
                    color = EchoColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when {
                        isHotspotMode && state.hotspotCredentials != null ->
                            "Share the SSID above or tap HOTSPOT for QR so teammates can join."
                        isHotspotMode ->
                            "Tap HOTSPOT above to generate a QR code (Host) or scan/join a teammate's hotspot."
                        else ->
                            "Ensure nearby phones have ECHO started with Wi-Fi and Bluetooth ON."
                    },
                    color = EchoColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(state.peers, key = { it.endpointId }) { peer ->
                    PeerCard(
                        peer = peer,
                        onConnect = { onConnectPeer(peer.endpointId) },
                        onCancelConnection = { onCancelConnection(peer.endpointId) },
                        onConnectAndJoinBeacon = { chName -> onConnectAndJoinBeacon(peer.endpointId, chName) },
                        onConfirmVerification = { onConfirmVerification(peer.endpointId) },
                        onRejectVerification = { onRejectVerification(peer.endpointId) },
                        onDisconnect = { onDisconnectPeer(peer.deviceId) },
                        onBlock = { onBlockPeer(peer.deviceId) },
                        onOpenPrivateDm = { onOpenPrivateDm(peer.deviceId) }
                    )
                }
            }
        }
    }

    if (showHotspotDialog) {
        HotspotDialog(
            credentials = state.hotspotCredentials,
            statusBanner = state.statusBanner,
            onHostHotspot = onHostHotspot,
            onDetectGatewayIp = onDetectHotspotGatewayIp,
            onConnectHotspot = onConnectHotspot,
            onConnectGateway = onConnectHotspotGateway,
            onDismiss = { showHotspotDialog = false }
        )
    }
}

@Composable
private fun PeerCard(
    peer: PeerDevice,
    onConnect: () -> Unit,
    onCancelConnection: () -> Unit,
    onConnectAndJoinBeacon: (String) -> Unit,
    onConfirmVerification: () -> Unit,
    onRejectVerification: () -> Unit,
    onDisconnect: () -> Unit,
    onBlock: () -> Unit,
    onOpenPrivateDm: () -> Unit
) {
    val statusColor = when (peer.authState) {
        PeerAuthState.AUTHENTICATED -> EchoColors.Accent
        PeerAuthState.AWAITING_VERIFICATION, PeerAuthState.CONNECTING -> EchoColors.Warning
        PeerAuthState.REJECTED, PeerAuthState.BLOCKED -> EchoColors.Emergency
        PeerAuthState.DISCOVERED, PeerAuthState.DISCONNECTED -> EchoColors.TextSecondary
    }

    TacticalPanel(borderColor = statusColor.copy(alpha = 0.6f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.alias,
                    color = EchoColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                val hopBadge = if (!peer.isDirect) " • RELAY ${peer.hopCount}H" else ""
                Text(
                    text = "${peer.transportType.displayName}$hopBadge • ID ${peer.deviceId.take(8).uppercase()}",
                    color = EchoColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
            StatusPill(text = peer.authState.name, color = statusColor)
        }

        if (!peer.advertisedChannelName.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "HOSTING: #${peer.advertisedChannelName} (${if (peer.advertisedChannelPrivate) "PRIVATE" else "PUBLIC"})",
                color = if (peer.advertisedChannelPrivate) EchoColors.Warning else EchoColors.Accent,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }

        val metaParts = buildList {
            peer.keyFingerprint?.let { add("FP $it") }
            peer.measuredLatencyMs?.let { add("${it}ms") }
            if (peer.isRelayOptIn) add("RELAY")
        }
        if (metaParts.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = metaParts.joinToString(" • "),
                color = EchoColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp
            )
        }

        if (peer.authState == PeerAuthState.AWAITING_VERIFICATION) {
            Spacer(Modifier.height(8.dp))
            TacticalPanel(borderColor = EchoColors.Warning, backgroundColor = EchoColors.WarningDim) {
                Text(
                    text = if (peer.isIncomingConnection) {
                        "INCOMING REQUEST — VERIFY CODE MATCHES PEER:"
                    } else {
                        "SECURITY CHECK — CONFIRM CODE MATCHES ${peer.alias}:"
                    },
                    color = EchoColors.Warning,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = peer.verificationCode ?: "----",
                    color = EchoColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    letterSpacing = 4.sp
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onConfirmVerification,
                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                    ) {
                        Text("CONFIRM MATCH", fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = onRejectVerification) {
                        Text("REJECT", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = EchoColors.Emergency)
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (peer.authState) {
                PeerAuthState.DISCOVERED, PeerAuthState.DISCONNECTED, PeerAuthState.REJECTED -> {
                    Button(
                        onClick = onConnect,
                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                    ) {
                        Text("CONNECT", fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    if (!peer.advertisedChannelName.isNullOrBlank()) {
                        OutlinedButton(onClick = { onConnectAndJoinBeacon(peer.advertisedChannelName) }) {
                            Text(
                                text = "JOIN #${peer.advertisedChannelName}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = if (peer.advertisedChannelPrivate) EchoColors.Warning else EchoColors.Accent
                            )
                        }
                    }
                }
                PeerAuthState.CONNECTING -> {
                    OutlinedButton(onClick = onCancelConnection) {
                        Text("CANCEL", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = EchoColors.Warning)
                    }
                }
                PeerAuthState.AUTHENTICATED -> {
                    Button(
                        onClick = onOpenPrivateDm,
                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.AccentDim, contentColor = EchoColors.Accent)
                    ) {
                        Text("PRIVATE CH", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                    if (peer.isDirect) {
                        OutlinedButton(onClick = onDisconnect) {
                            Text("DISCONNECT", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = EchoColors.Warning)
                        }
                    }
                }
                else -> Unit
            }
            if (peer.authState == PeerAuthState.AUTHENTICATED || peer.authState == PeerAuthState.AWAITING_VERIFICATION) {
                OutlinedButton(onClick = onBlock) {
                    Text("BLOCK", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = EchoColors.Emergency)
                }
            }
        }
    }
}

@Composable
private fun HotspotDialog(
    credentials: com.echo.offlinecommunications.domain.HotspotCredentials?,
    statusBanner: String,
    onHostHotspot: () -> Unit,
    onDetectGatewayIp: () -> String?,
    onConnectHotspot: (String, String) -> Unit,
    onConnectGateway: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var ssidInput by remember { mutableStateOf("") }
    var passInput by remember { mutableStateOf("") }
    var hostIpInput by remember {
        mutableStateOf(onDetectGatewayIp()?.takeIf { it.isNotBlank() } ?: "192.168.43.1")
    }
    var qrScanStatus by remember { mutableStateOf<String?>(null) }
    var startingHost by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    if (credentials != null && startingHost) {
        startingHost = false
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            qrScanStatus = null
            showQrScanner = true
        } else {
            qrScanStatus = "Camera permission is required to scan a host QR code."
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EchoColors.BgSecondary,
        title = { Text("LOCAL-ONLY HOTSPOT", fontFamily = FontFamily.Monospace, color = EchoColors.TextPrimary) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                if (credentials != null) {
                    Text(
                        text = "Scan from peer camera/ECHO or enter below (strictly local-only, no internet):",
                        fontSize = 11.sp,
                        color = EchoColors.TextSecondary
                    )
                    QrCodeImage(
                        content = QrCodeGenerator.buildHotspotWifiQrPayload(credentials.ssid, credentials.passphrase),
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                    Text(
                        text = "SSID: ${credentials.ssid}\nPASS: ${credentials.passphrase}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = EchoColors.Accent
                    )
                } else {
                    Button(
                        onClick = {
                            startingHost = true
                            onHostHotspot()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EchoColors.Accent,
                            contentColor = EchoColors.BgMain
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.WifiTethering, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (startingHost) "STARTING HOST HOTSPOT..." else "HOST HOTSPOT (GENERATE QR)",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }
                    if (statusBanner.contains("hotspot", ignoreCase = true) ||
                        statusBanner.contains("failed", ignoreCase = true)
                    ) {
                        Text(
                            text = statusBanner,
                            fontSize = 11.sp,
                            color = EchoColors.Warning
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        qrScanStatus = null
                        val hasCam = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasCam) {
                            showQrScanner = true
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = EchoColors.Accent)
                    Spacer(Modifier.width(6.dp))
                    Text("SCAN HOST QR CODE", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                if (qrScanStatus != null) {
                    Text(
                        text = qrScanStatus!!,
                        fontSize = 11.sp,
                        color = EchoColors.Warning
                    )
                }
                OutlinedTextField(
                    value = ssidInput,
                    onValueChange = { next ->
                        val parsedPaste = QrCodeGenerator.parseHotspotWifiQrPayload(next)
                        if (parsedPaste != null) {
                            ssidInput = parsedPaste.first
                            passInput = parsedPaste.second
                        } else {
                            ssidInput = next
                        }
                    },
                    label = { Text("Join Hotspot SSID (or paste WIFI: QR)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = passInput,
                    onValueChange = { passInput = it },
                    label = { Text("Hotspot Passphrase") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        if (ssidInput.isNotBlank()) {
                            onConnectHotspot(ssidInput.trim(), passInput.trim())
                            onDismiss()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("JOIN LOCAL HOTSPOT", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                OutlinedTextField(
                    value = hostIpInput,
                    onValueChange = { hostIpInput = it },
                    label = { Text("Already connected? Host Gateway IP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        onConnectGateway(hostIpInput.trim())
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("CONNECT TO GATEWAY", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("CLOSE", fontFamily = FontFamily.Monospace)
            }
        }
    )
    if (showQrScanner) {
        LiveQrScannerDialog(
            title = "SCAN HOST HOTSPOT QR",
            subtitle = "Point at teammate's ECHO hotspot QR code",
            onQrDecoded = { decodedPayload ->
                showQrScanner = false
                val parsed = QrCodeGenerator.parseHotspotWifiQrPayload(decodedPayload)
                if (parsed != null) {
                    ssidInput = parsed.first
                    passInput = parsed.second
                    onConnectHotspot(parsed.first, parsed.second)
                    onDismiss()
                } else {
                    qrScanStatus = "Scanned QR is not an ECHO/Wi-Fi hotspot code."
                }
            },
            onDismiss = { showQrScanner = false }
        )
    }
}
