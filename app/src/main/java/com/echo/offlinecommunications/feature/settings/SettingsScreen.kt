package com.echo.offlinecommunications.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.offlinecommunications.app.EchoUiState
import com.echo.offlinecommunications.domain.AudioOutputRoute
import com.echo.offlinecommunications.domain.AudioQualityProfile
import com.echo.offlinecommunications.domain.TransportSelectionMode
import com.echo.offlinecommunications.ui.components.StatusPill
import com.echo.offlinecommunications.ui.components.TacticalPanel
import com.echo.offlinecommunications.ui.theme.EchoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    state: EchoUiState,
    onUpdateAlias: (String) -> Unit,
    onSelectTransportMode: (TransportSelectionMode) -> Unit,
    onSelectAudioQuality: (AudioQualityProfile) -> Unit,
    onSelectOutputRoute: (AudioOutputRoute) -> Unit,
    onToggleNotificationSounds: (Boolean) -> Unit,
    onToggleHaptics: (Boolean) -> Unit,
    onToggleMeshRelay: (Boolean) -> Unit,
    onChangeMeshHops: (Int) -> Unit,
    onToggleExperimentalMeshVoice: (Boolean) -> Unit,
    onToggleBatterySaving: (Boolean) -> Unit,
    onToggleSosLocation: (Boolean) -> Unit,
    onToggleAutoTrustKnownPeers: (Boolean) -> Unit,
    onClearTrustedPeers: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestSosLocationPermission: () -> Unit,
    onUnblockDevice: (String) -> Unit,
    onClearDiagnostics: () -> Unit,
    onResetLocalData: () -> Unit
) {
    var aliasDraft by remember(state.settings.deviceAlias) { mutableStateOf(state.settings.deviceAlias) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.BgMain)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "RADIO CONFIGURATION",
                color = EchoColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        }

        // Device Identity & Alias
        item {
            TacticalPanel {
                SectionTitle("LOCAL IDENTITY (EPHEMERAL / ACCOUNTLESS)")
                Text(
                    text = "ID: ${state.localDeviceId.uppercase()}  |  FP: ${state.localFingerprint}",
                    color = EchoColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = aliasDraft,
                        onValueChange = { if (it.length <= 24) aliasDraft = it },
                        label = { Text("Device Alias") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onUpdateAlias(aliasDraft) },
                        enabled = aliasDraft.trim().isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                    ) {
                        Text("SAVE", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                }
            }
        }

        // Transport Selection
        item {
            TacticalPanel {
                SectionTitle("OFFLINE TRANSPORT MODE")
                TransportSelectionMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectTransportMode(mode) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = state.settings.transportMode == mode,
                            onClick = { onSelectTransportMode(mode) }
                        )
                        Column {
                            Text(mode.displayName, color = EchoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(mode.description, color = EchoColors.TextSecondary, fontSize = 10.sp)
                        }
                    }
                }
                val gmsAvail = state.transportHealth?.isPlayServicesAvailable == true
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (gmsAvail) {
                        "Google Play Services: Available (Nearby active; GMS may collect its own platform diagnostics independently)."
                    } else {
                        "Google Play Services: Unavailable (Automatically using Wi-Fi Direct / Hotspot / Bluetooth)."
                    },
                    color = EchoColors.TextSecondary,
                    fontSize = 10.sp
                )
            }
        }

        // Audio Quality & Output Route
        item {
            TacticalPanel {
                SectionTitle("AUDIO & HEADSET ROUTING")
                AudioQualityProfile.entries.forEach { profile ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectAudioQuality(profile) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = state.settings.audioQuality == profile,
                            onClick = { onSelectAudioQuality(profile) }
                        )
                        Text(profile.displayName, color = EchoColors.TextPrimary, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("OUTPUT ROUTE", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = EchoColors.TextSecondary)
                AudioOutputRoute.entries.forEach { route ->
                    val available = state.availableOutputRoutes.contains(route) || route == AudioOutputRoute.SPEAKER || route == AudioOutputRoute.EARPIECE
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = available) { onSelectOutputRoute(route) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = state.settings.preferredOutputRoute == route,
                            onClick = { if (available) onSelectOutputRoute(route) },
                            enabled = available
                        )
                        Text(
                            text = route.displayName + if (!available) " (Not connected)" else "",
                            color = if (available) EchoColors.TextPrimary else EchoColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                }
                ToggleRow("Notification & Roger Tones", state.settings.notificationSoundsEnabled, onToggleNotificationSounds)
                ToggleRow("Haptic Feedback", state.settings.hapticFeedbackEnabled, onToggleHaptics)
            }
        }

        // Mesh & Battery
        item {
            TacticalPanel {
                SectionTitle("DECENTRALIZED MESH & BATTERY")
                ToggleRow("Opt-in Mesh Relaying", state.settings.meshRelayEnabled, onToggleMeshRelay)
                Text(
                    text = "Max Relay Hop Limit: ${state.settings.meshMaxHops} hops",
                    color = EchoColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
                Slider(
                    value = state.settings.meshMaxHops.toFloat(),
                    onValueChange = { onChangeMeshHops(it.toInt()) },
                    valueRange = 1f..3f,
                    steps = 1
                )
                ToggleRow("Experimental Multi-Hop Voice Relay", state.settings.experimentalMeshVoiceEnabled, onToggleExperimentalMeshVoice)
                ToggleRow("Battery-Saving Mode (Reduced Discovery)", state.settings.batterySavingMode, onToggleBatterySaving)
            }
        }

        // Privacy & Permissions
        item {
            TacticalPanel {
                SectionTitle("PRIVACY & PERMISSIONS")
                val audit = state.permissionAudit
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill("MIC: ${if (audit?.microphoneGranted == true) "OK" else "NO"}", if (audit?.microphoneGranted == true) EchoColors.Accent else EchoColors.Emergency)
                    StatusPill("BT: ${if (audit?.bluetoothGranted == true) "OK" else "NO"}", if (audit?.bluetoothGranted == true) EchoColors.Accent else EchoColors.Warning)
                    StatusPill("WIFI: ${if (audit?.wifiDiscoveryGranted == true) "OK" else "NO"}", if (audit?.wifiDiscoveryGranted == true) EchoColors.Accent else EchoColors.Warning)
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onRequestPermissions, modifier = Modifier.fillMaxWidth()) {
                    Text("REVIEW & GRANT RADIO PERMISSIONS", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                Spacer(Modifier.height(6.dp))
                ToggleRow(
                    title = "Auto-Connect Trusted Radios",
                    checked = state.settings.autoTrustKnownPeers,
                    onCheckedChange = onToggleAutoTrustKnownPeers
                )
                if (state.trustedPeersCount > 0) {
                    OutlinedButton(onClick = onClearTrustedPeers, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "FORGET TRUSTED RADIOS (${state.trustedPeersCount})",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = EchoColors.Warning
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                ToggleRow(
                    title = "Include GPS Coordinates in SOS (Optional)",
                    checked = state.settings.sosIncludeLocation,
                    onCheckedChange = { enabled ->
                        if (enabled && state.permissionAudit?.sosLocationGranted != true) {
                            onRequestSosLocationPermission()
                        }
                        onToggleSosLocation(enabled)
                    }
                )
                if (state.blockedDeviceIds.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("BLOCKED DEVICES", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = EchoColors.Emergency)
                    state.blockedDeviceIds.forEach { devId ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(devId.take(12).uppercase(), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                            OutlinedButton(onClick = { onUnblockDevice(devId) }) {
                                Text("UNBLOCK", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }

        // Diagnostics, Reset & About
        item {
            TacticalPanel {
                SectionTitle("DIAGNOSTICS & SYSTEM")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = { showDiagnostics = true }, modifier = Modifier.weight(1f)) {
                        Text("DIAGNOSTICS (${state.diagnostics.size})", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }
                    OutlinedButton(onClick = { showAbout = true }, modifier = Modifier.weight(1f)) {
                        Text("ABOUT ECHO", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { showResetConfirm = true },
                    colors = ButtonDefaults.buttonColors(containerColor = EchoColors.EmergencyDim, contentColor = EchoColors.Emergency),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("RESET ALL LOCAL DATA & KEYS", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }
    }

    if (showDiagnostics) {
        val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
        AlertDialog(
            onDismissRequest = { showDiagnostics = false },
            containerColor = EchoColors.BgSecondary,
            title = { Text("LOCAL DIAGNOSTICS", fontFamily = FontFamily.Monospace) },
            text = {
                LazyColumn(modifier = Modifier.height(320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(state.diagnostics.reversed()) { ev ->
                        Text(
                            text = "[${fmt.format(Date(ev.timestampMs))}] ${ev.category}: ${ev.message}",
                            color = if (ev.isError) EchoColors.Emergency else EchoColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { showDiagnostics = false }) { Text("CLOSE", fontFamily = FontFamily.Monospace) }
            },
            dismissButton = {
                OutlinedButton(onClick = onClearDiagnostics) { Text("CLEAR", fontFamily = FontFamily.Monospace) }
            }
        )
    }

    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            containerColor = EchoColors.BgSecondary,
            title = { Text("ABOUT ECHO", fontFamily = FontFamily.Monospace) },
            text = {
                Text(
                    text = "ECHO — Offline Communications v1.0.0\n\n" +
                        "• Decentralized offline voice & text over Nearby Connections, Wi-Fi Direct, Bluetooth RFCOMM, and Local-Only Hotspot.\n" +
                        "• Security: X25519 + HKDF-SHA-256 + AES-256-GCM with Keystore-wrapped local identity. Open channels are unencrypted.\n" +
                        "• Limitations: Wireless range depends on smartphone antennas and obstacles. Not a replacement for certified emergency/satellite radios.",
                    fontSize = 12.sp,
                    color = EchoColors.TextSecondary
                )
            },
            confirmButton = {
                OutlinedButton(onClick = { showAbout = false }) { Text("CLOSE", fontFamily = FontFamily.Monospace) }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = EchoColors.BgSecondary,
            title = { Text("RESET LOCAL DATA?", fontFamily = FontFamily.Monospace, color = EchoColors.Emergency) },
            text = {
                Text(
                    "This ends any active session, clears in-memory messages, deletes settings, and generates a fresh random device identity & X25519 keypair.",
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onResetLocalData()
                        showResetConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Emergency, contentColor = EchoColors.BgMain)
                ) {
                    Text("RESET", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showResetConfirm = false }) { Text("CANCEL", fontFamily = FontFamily.Monospace) }
            }
        )
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        color = EchoColors.Accent,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp
    )
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = title, color = EchoColors.TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
