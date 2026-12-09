package com.echo.offlinecommunications.feature.radio

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echo.offlinecommunications.app.EchoUiState
import com.echo.offlinecommunications.domain.PttRadioState
import com.echo.offlinecommunications.domain.SosAlert
import com.echo.offlinecommunications.ui.components.RealAudioWaveform
import com.echo.offlinecommunications.ui.components.StatusPill
import com.echo.offlinecommunications.ui.components.TacticalPanel
import com.echo.offlinecommunications.ui.theme.EchoColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RadioScreen(
    state: EchoUiState,
    onToggleSession: () -> Unit,
    onPttPress: () -> Unit,
    onPttRelease: () -> Unit,
    onSelectChannel: (String) -> Unit,
    onStepChannel: (Int) -> Unit,
    onSelectPresetNumber: (Int) -> Unit,
    onRequestJoinChannel: (String) -> Unit,
    onApproveJoinRequest: (String) -> Unit,
    onRejectJoinRequest: (String) -> Unit,
    onConfirmVerification: (String) -> Unit,
    onRejectVerification: (String) -> Unit,
    onConnectAndJoinBeacon: (String, String) -> Unit,
    onTriggerSos: () -> Unit,
    onAckSos: (String) -> Unit,
    onCancelSos: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDevices: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var showChannelPicker by remember { mutableStateOf(false) }
    var showSosModal by remember { mutableStateOf(false) }
    var sosHoldProgress by remember { mutableFloatStateOf(0f) }
    var sosHoldJob by remember { mutableStateOf<Job?>(null) }

    val activeChannel = state.activeChannel
    val radioState = state.radioState
    val pttColor = when (radioState) {
        PttRadioState.READY -> EchoColors.Accent
        PttRadioState.TRANSMITTING -> EchoColors.AccentBright
        PttRadioState.RECEIVING -> EchoColors.ReceivingBlue
        PttRadioState.CONNECTING,
        PttRadioState.REQUESTING_TX,
        PttRadioState.CHANNEL_BUSY,
        PttRadioState.RECONNECTING -> EchoColors.Warning
        PttRadioState.ERROR,
        PttRadioState.CONNECTION_LOST -> EchoColors.Emergency
        PttRadioState.OFFLINE,
        PttRadioState.DISCOVERING -> EchoColors.OfflineGrey
    }

    val activeSosList = state.sosAlerts.filter { !it.isCancelled }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.BgMain)
    ) {
        // Subtle technical grid backdrop
        Canvas(modifier = Modifier.fillMaxSize()) {
            val step = 36.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(
                    color = EchoColors.BorderSubtle.copy(alpha = 0.25f),
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 1f
                )
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(
                    color = EchoColors.BorderSubtle.copy(alpha = 0.25f),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1f
                )
                y += step
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // --- TOP SECTION ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "ECHO",
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 2.sp
                    )
                    StatusPill(text = "P2P", color = EchoColors.Accent)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(
                        text = radioState.label,
                        color = pttColor
                    )
                    Row(
                        modifier = Modifier
                            .background(EchoColors.BgSecondary, RoundedCornerShape(4.dp))
                            .border(1.dp, EchoColors.BorderSubtle, RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.BatteryStd,
                            contentDescription = "Battery",
                            tint = if (state.batteryPercent < 20) EchoColors.Warning else EchoColors.TextSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = "${state.batteryPercent}%",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = EchoColors.TextPrimary
                        )
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = EchoColors.TextSecondary
                        )
                    }
                }
            }

            if (activeSosList.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                TacticalPanel(
                    borderColor = EchoColors.Emergency,
                    backgroundColor = EchoColors.EmergencyDim,
                    modifier = Modifier.clickable { showSosModal = true }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "SOS",
                                tint = EchoColors.Emergency,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "SOS ACTIVE (${activeSosList.size}) • TAP TO VIEW",
                                color = EchoColors.Emergency,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = activeSosList.first().senderAlias,
                            color = EchoColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            if (state.incomingJoinRequests.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                val req = state.incomingJoinRequests.first()
                TacticalPanel(
                    borderColor = EchoColors.Warning,
                    backgroundColor = EchoColors.WarningDim
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "JOIN REQUEST (${state.incomingJoinRequests.size})",
                                color = EchoColors.Warning,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                            Text(
                                text = "${req.requesterAlias} -> CH-${req.channelNumber.toString().padStart(2, '0')} ${req.channelName}",
                                color = EchoColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { onApproveJoinRequest(req.requestId) },
                                colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                            ) {
                                Text("APPROVE", fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(onClick = { onRejectJoinRequest(req.requestId) }) {
                                Text("DENY", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = EchoColors.Emergency)
                            }
                        }
                    }
                }
            }

            if (state.pendingVerificationPeers.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                val peer = state.pendingVerificationPeers.first()
                TacticalPanel(
                    borderColor = EchoColors.Warning,
                    backgroundColor = EchoColors.WarningDim
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PAIRING CHECK (${peer.verificationCode ?: "----"})",
                                color = EchoColors.Warning,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                            Text(
                                text = "${peer.alias} (${peer.transportType.shortCode})",
                                color = EchoColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { onConfirmVerification(peer.endpointId) },
                                colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                            ) {
                                Text("CONFIRM", fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(onClick = { onRejectVerification(peer.endpointId) }) {
                                Text("REJECT", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = EchoColors.Emergency)
                            }
                        }
                    }
                }
            }

            // --- CHANNEL & SESSION BAR ---
            Spacer(Modifier.height(8.dp))
            TacticalPanel(borderColor = EchoColors.BorderActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showChannelPicker = true }
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onStepChannel(-1) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ChevronLeft,
                                    contentDescription = "Previous Channel",
                                    tint = EchoColors.Accent
                                )
                            }
                            Text(
                                text = "CH-${activeChannel?.number?.toString()?.padStart(2, '0') ?: "01"}",
                                color = EchoColors.Accent,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = activeChannel?.name ?: "OPEN",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            IconButton(
                                onClick = { onStepChannel(1) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = "Next Channel",
                                    tint = EchoColors.Accent
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val isEnc = activeChannel?.securityStatus?.isEncrypted == true
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (isEnc) Icons.Default.Lock else Icons.Default.LockOpen,
                                    contentDescription = null,
                                    tint = if (isEnc) EchoColors.Accent else EchoColors.Warning,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = activeChannel?.securityStatus?.label ?: "OPEN (UNENCRYPTED)",
                                    color = if (isEnc) EchoColors.Accent else EchoColors.Warning,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                )
                            }
                            Text(
                                text = "PARTICIPANTS: ${activeChannel?.memberIds?.size ?: 1}",
                                color = EchoColors.TextSecondary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            )
                        }
                    }

                    Button(
                        onClick = onToggleSession,
                        shape = RoundedCornerShape(6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.sessionActive) EchoColors.AccentDim else EchoColors.BgElevated,
                            contentColor = if (state.sessionActive) EchoColors.Accent else EchoColors.TextPrimary
                        ),
                        border = BorderStroke(
                            1.dp,
                            if (state.sessionActive) EchoColors.Accent else EchoColors.BorderActive
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (state.sessionActive) "ONLINE" else "START",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (state.statusBanner.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = state.statusBanner,
                        color = EchoColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
                // 1-Tap Tactical Channel Dial (CH-01..CH-08)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    (1..8).forEach { chNum ->
                        val isCurrent = activeChannel?.number == chNum
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(26.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (isCurrent) EchoColors.Accent else EchoColors.BgMain)
                                .border(
                                    1.dp,
                                    if (isCurrent) EchoColors.Accent else EchoColors.BorderSubtle,
                                    RoundedCornerShape(4.dp)
                                )
                                .clickable { onSelectPresetNumber(chNum) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = chNum.toString().padStart(2, '0'),
                                color = if (isCurrent) EchoColors.BgMain else EchoColors.TextSecondary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }

            // --- CENTRAL PTT SECTION ---
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val speakerText = when {
                    radioState == PttRadioState.TRANSMITTING -> "TX: ${state.settings.deviceAlias}"
                    activeChannel?.activeSpeakerAlias != null -> "RX: ${activeChannel.activeSpeakerAlias}"
                    state.sessionActive && state.reachableCount == 0 -> "NO VERIFIED PEERS"
                    state.sessionActive -> "CHANNEL CLEAR"
                    else -> "RADIO STANDBY"
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = speakerText,
                        color = pttColor,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    Text(
                        text = formatDuration(state.txDurationSec),
                        color = if (radioState == PttRadioState.TRANSMITTING) EchoColors.AccentBright else EchoColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                Spacer(Modifier.height(10.dp))

                // Concentric PTT Button
                PttCircularButton(
                    radioState = radioState,
                    accentColor = pttColor,
                    enabled = state.sessionActive,
                    onPress = {
                        if (state.settings.hapticFeedbackEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        onPttPress()
                    },
                    onRelease = {
                        if (state.settings.hapticFeedbackEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        onPttRelease()
                    }
                )

                Spacer(Modifier.height(14.dp))

                // Real audio waveform from microphone or incoming AudioTrack stream
                RealAudioWaveform(
                    samples = state.audioMetrics?.waveformSamples ?: List(28) { 0f },
                    barColor = pttColor,
                    isActive = radioState == PttRadioState.TRANSMITTING || radioState == PttRadioState.RECEIVING
                )
            }

            // --- BOTTOM TELEMETRY & SOS SECTION ---
            TacticalPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TelemetryCell(
                        label = "TRANSPORT",
                        value = state.transportHealth?.activeTransport?.shortCode ?: "NONE"
                    )
                    TelemetryCell(
                        label = "DIRECT",
                        value = "${state.directAuthenticatedCount}",
                        modifier = Modifier.clickable { onOpenDevices() }
                    )
                    TelemetryCell(
                        label = "REACHABLE",
                        value = "${state.reachableCount}"
                    )
                    val rttDisplay = state.transportHealth?.let { health ->
                        val minMs = health.minLatencyMs
                        val maxMs = health.maxLatencyMs
                        when {
                            minMs != null && maxMs != null && (maxMs - minMs) >= 15L -> "${minMs}-${maxMs}ms"
                            health.avgLatencyMs != null -> "${health.avgLatencyMs}ms"
                            else -> "--"
                        }
                    } ?: "--"
                    TelemetryCell(
                        label = "RTT",
                        value = rttDisplay
                    )
                }

                Spacer(Modifier.height(10.dp))

                // 3-Second Hold Emergency Assistance Button
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(EchoColors.EmergencyDim)
                        .border(1.dp, EchoColors.Emergency, RoundedCornerShape(6.dp))
                        .pointerInput(state.sessionActive) {
                            detectTapGestures(
                                onPress = {
                                    sosHoldJob?.cancel()
                                    sosHoldProgress = 0f
                                    sosHoldJob = scope.launch {
                                        val totalSteps = 30
                                        for (step in 1..totalSteps) {
                                            delay(100L)
                                            sosHoldProgress = step / totalSteps.toFloat()
                                        }
                                        if (state.settings.hapticFeedbackEnabled) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        }
                                        onTriggerSos()
                                        showSosModal = true
                                        sosHoldProgress = 0f
                                    }
                                    tryAwaitRelease()
                                    sosHoldJob?.cancel()
                                    sosHoldProgress = 0f
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (sosHoldProgress > 0f) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .padding(2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(sosHoldProgress)
                                    .height(46.dp)
                                    .background(EchoColors.Emergency.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Emergency SOS",
                            tint = EchoColors.Emergency,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (sosHoldProgress > 0f) {
                                "HOLDING SOS ${(sosHoldProgress * 3f).format1()}s / 3.0s"
                            } else {
                                "HOLD 3S FOR LOCAL SOS BROADCAST"
                            },
                            color = EchoColors.Emergency,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }

    if (showChannelPicker) {
        AlertDialog(
            onDismissRequest = { showChannelPicker = false },
            containerColor = EchoColors.BgSecondary,
            title = {
                Text("SELECT CHANNEL", fontFamily = FontFamily.Monospace, color = EchoColors.TextPrimary)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.joinedChannels.forEach { ch ->
                        val selected = ch.channelId == state.activeChannelId
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectChannel(ch.channelId)
                                    showChannelPicker = false
                                },
                            color = if (selected) EchoColors.AccentDim else EchoColors.BgMain,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) EchoColors.Accent else EchoColors.BorderSubtle
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = "CH-${ch.number.toString().padStart(2, '0')} ${ch.name}",
                                        color = EchoColors.TextPrimary,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                    Text(
                                        text = ch.securityStatus.label,
                                        color = if (ch.securityStatus.isEncrypted) EchoColors.Accent else EchoColors.Warning,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                }
                                Text(
                                    text = "${ch.memberIds.size} MBR",
                                    color = EchoColors.TextSecondary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }

                    val beaconPeers = state.peers.filter { p ->
                        !p.advertisedChannelName.isNullOrBlank() &&
                            state.channels.none { it.name.equals(p.advertisedChannelName, ignoreCase = true) }
                    }
                    if (state.discoveredChannels.isNotEmpty() || beaconPeers.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "NEARBY DISCOVERED CHANNELS",
                            color = EchoColors.Accent,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        )
                        state.discoveredChannels.forEach { ch ->
                            val isPending = state.pendingOutgoingJoinChannelIds.contains(ch.channelId)
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = EchoColors.BgMain,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, EchoColors.BorderSubtle)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "CH-${ch.number.toString().padStart(2, '0')} ${ch.name}",
                                            color = EchoColors.TextPrimary,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        )
                                        Text(
                                            text = (if (ch.isPrivateProtected) "PRIVATE • APPROVAL" else "PUBLIC • OPEN") +
                                                if (ch.ownerAlias.isNotBlank()) " • ${ch.ownerAlias}" else "",
                                            color = if (ch.isPrivateProtected) EchoColors.Warning else EchoColors.Accent,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            if (ch.isPrivateProtected) onRequestJoinChannel(ch.channelId) else onSelectChannel(ch.channelId)
                                            showChannelPicker = false
                                        },
                                        enabled = !isPending,
                                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                                    ) {
                                        Text(
                                            text = when {
                                                isPending -> "PENDING"
                                                ch.isPrivateProtected -> "ASK JOIN"
                                                else -> "JOIN"
                                            },
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                        beaconPeers.forEach { peer ->
                            val chName = peer.advertisedChannelName ?: return@forEach
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = EchoColors.BgMain,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, EchoColors.BorderSubtle)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "#$chName",
                                            color = EchoColors.TextPrimary,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        )
                                        Text(
                                            text = "${if (peer.advertisedChannelPrivate) "PRIVATE" else "PUBLIC"} • ${peer.alias}",
                                            color = if (peer.advertisedChannelPrivate) EchoColors.Warning else EchoColors.Accent,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            onConnectAndJoinBeacon(peer.endpointId, chName)
                                            showChannelPicker = false
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                                    ) {
                                        Text("CONNECT", fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { showChannelPicker = false }) {
                    Text("CLOSE", fontFamily = FontFamily.Monospace)
                }
            }
        )
    }

    if (showSosModal) {
        SosAlertsDialog(
            alerts = state.sosAlerts,
            localDeviceId = state.localDeviceId,
            onAck = onAckSos,
            onCancel = onCancelSos,
            onDismiss = { showSosModal = false }
        )
    }
}

@Composable
private fun PttCircularButton(
    radioState: PttRadioState,
    accentColor: Color,
    enabled: Boolean,
    onPress: () -> Unit,
    onRelease: () -> Unit
) {
    val isPulsing = radioState == PttRadioState.TRANSMITTING ||
        radioState == PttRadioState.RECEIVING ||
        radioState == PttRadioState.CONNECTING ||
        radioState == PttRadioState.REQUESTING_TX

    val infiniteTransition = rememberInfiniteTransition(label = "ptt_ring")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ptt_pulse"
    )

    val labelText = when (radioState) {
        PttRadioState.TRANSMITTING -> "TRANSMITTING"
        PttRadioState.RECEIVING -> "RECEIVING"
        PttRadioState.CHANNEL_BUSY -> "CHANNEL BUSY"
        PttRadioState.REQUESTING_TX -> "REQUESTING"
        PttRadioState.CONNECTING -> "CONNECTING"
        PttRadioState.RECONNECTING -> "RECONNECTING"
        PttRadioState.ERROR, PttRadioState.CONNECTION_LOST -> "LINK ERROR"
        PttRadioState.OFFLINE -> "SESSION OFF"
        else -> "HOLD TO TALK"
    }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnRelease by rememberUpdatedState(onRelease)

    Box(
        modifier = Modifier.size(216.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.37f
            drawCircle(
                color = accentColor.copy(alpha = 0.28f),
                radius = baseRadius + 16.dp.toPx(),
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )
            if (isPulsing) {
                val expand = 24.dp.toPx() * pulse
                drawCircle(
                    color = accentColor.copy(alpha = (1f - pulse) * 0.65f),
                    radius = baseRadius + 10.dp.toPx() + expand,
                    center = center,
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        Box(
            modifier = Modifier
                .size(164.dp)
                .clip(CircleShape)
                .background(
                    if (radioState == PttRadioState.TRANSMITTING) {
                        accentColor.copy(alpha = 0.25f)
                    } else {
                        EchoColors.BgSecondary
                    }
                )
                .border(2.5.dp, accentColor, CircleShape)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!currentEnabled) return@awaitEachGesture
                        down.consume()
                        currentOnPress()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { change ->
                                    if (change.id == down.id) {
                                        change.consume()
                                    }
                                }
                                if (event.changes.none { it.id == down.id && it.pressed }) {
                                    break
                                }
                            }
                        } finally {
                            currentOnRelease()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (enabled) Icons.Default.Mic else Icons.Default.MicOff,
                    contentDescription = "Push To Talk",
                    tint = accentColor,
                    modifier = Modifier.size(42.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = labelText,
                    color = EchoColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun TelemetryCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            color = EchoColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp
        )
        Text(
            text = value,
            color = EchoColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun SosAlertsDialog(
    alerts: List<SosAlert>,
    localDeviceId: String,
    onAck: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EchoColors.BgSecondary,
        title = {
            Text("LOCAL SOS DISPATCH", fontFamily = FontFamily.Monospace, color = EchoColors.Emergency)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "DISCLAIMER: Local peer broadcast only. ECHO does NOT contact emergency services, cellular networks, or satellites.",
                    color = EchoColors.Warning,
                    fontSize = 11.sp
                )
                if (alerts.isEmpty()) {
                    Text("No SOS alerts in current session.", color = EchoColors.TextSecondary, fontSize = 12.sp)
                } else {
                    alerts.take(5).forEach { alert ->
                        TacticalPanel(
                            borderColor = if (alert.isCancelled) EchoColors.BorderSubtle else EchoColors.Emergency,
                            backgroundColor = EchoColors.BgMain
                        ) {
                            Text(
                                text = "${alert.senderAlias} • ${fmt.format(Date(alert.timestampMs))}" +
                                    if (alert.isCancelled) " [CANCELLED]" else "",
                                color = EchoColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                            if (alert.latitude != null && alert.longitude != null) {
                                Text(
                                    text = "GPS: ${"%.5f".format(alert.latitude)}, ${"%.5f".format(alert.longitude)} (±${alert.accuracyMeters?.toInt() ?: 0}m)",
                                    color = EchoColors.Accent,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                )
                            }
                            Text(
                                text = if (alert.acknowledgedByAliases.isEmpty()) {
                                    "Unacknowledged — delivery not confirmed"
                                } else {
                                    "ACK by: ${alert.acknowledgedByAliases.values.joinToString(", ")}"
                                },
                                color = if (alert.acknowledgedByAliases.isEmpty()) EchoColors.Warning else EchoColors.Accent,
                                fontSize = 10.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!alert.isCancelled && alert.senderDeviceId != localDeviceId) {
                                    Button(
                                        onClick = { onAck(alert.alertId) },
                                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                                    ) {
                                        Text("ACKNOWLEDGE", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                                    }
                                }
                                if (!alert.isCancelled && alert.senderDeviceId == localDeviceId) {
                                    OutlinedButton(onClick = { onCancel(alert.alertId) }) {
                                        Text("CANCEL SOS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = EchoColors.Emergency)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("CLOSE", fontFamily = FontFamily.Monospace)
            }
        }
    )
}

private fun formatDuration(totalSec: Int): String {
    val m = totalSec / 60
    val s = totalSec % 60
    return "%02d:%02d".format(m, s)
}

private fun Float.format1(): String = "%.1f".format(this)
