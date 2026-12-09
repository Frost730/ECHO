package com.echo.offlinecommunications.feature.messages

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.echo.offlinecommunications.app.EchoUiState
import com.echo.offlinecommunications.domain.Channel
import com.echo.offlinecommunications.domain.ChatMessage
import com.echo.offlinecommunications.domain.MessageDeliveryStatus
import com.echo.offlinecommunications.domain.PeerAuthState
import com.echo.offlinecommunications.ui.components.QrCodeImage
import com.echo.offlinecommunications.ui.components.StatusPill
import com.echo.offlinecommunications.ui.components.TacticalPanel
import com.echo.offlinecommunications.ui.theme.EchoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val QUICK_MESSAGES = listOf(
    "Are you receiving?",
    "Please respond.",
    "Arrived safely.",
    "Need assistance.",
    "Connection check.",
    "Meet at the agreed location."
)

@Composable
fun MessagesScreen(
    state: EchoUiState,
    onSelectChannel: (String) -> Unit,
    onCreateChannel: (String, Int, Boolean) -> Unit,
    onRenameChannel: (String, String) -> Unit,
    onTransferOwnership: (String, String) -> Unit,
    onRemoveMember: (String, String) -> Unit,
    onLeaveChannel: (String) -> Unit,
    onInvitePeerToChannel: (String, String) -> Unit,
    onRequestJoinChannel: (String) -> Unit,
    onApproveJoinRequest: (String) -> Unit,
    onRejectJoinRequest: (String) -> Unit,
    onConnectAndJoinBeacon: (String, String) -> Unit,
    onCreateInviteUri: (String) -> String?,
    onJoinFromInviteUri: (String) -> Boolean,
    onSendMessage: (String, String) -> Unit,
    onRetryMessage: (String) -> Unit,
    onClearMessages: (String) -> Unit
) {
    var draft by remember { mutableStateOf("") }
    var showChannelModal by remember { mutableStateOf(false) }
    var showInviteModal by remember { mutableStateOf(false) }

    val activeChannel = state.activeChannel
    val messages = state.activeChannelMessages

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.BgMain)
            .padding(12.dp)
    ) {
        // Header + Channel Management Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "CHANNELS & TEXT",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "RAM-ONLY SESSION",
                    color = EchoColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp
                )
            }
            Row {
                IconButton(onClick = { showInviteModal = true }) {
                    Icon(Icons.Default.QrCode2, contentDescription = "Channel QR Invite", tint = EchoColors.Accent)
                }
                IconButton(onClick = { showChannelModal = true }) {
                    Icon(Icons.Default.Add, contentDescription = "Manage Channels", tint = EchoColors.Accent)
                }
                if (activeChannel != null) {
                    IconButton(onClick = { onClearMessages(activeChannel.channelId) }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear messages", tint = EchoColors.TextSecondary)
                    }
                }
            }
        }

        // Channel Selector Strip (Joined & Active Channels)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            state.joinedChannels.forEach { ch ->
                val selected = ch.channelId == state.activeChannelId
                Surface(
                    modifier = Modifier.clickable { onSelectChannel(ch.channelId) },
                    color = if (selected) EchoColors.AccentDim else EchoColors.BgSecondary,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, if (selected) EchoColors.Accent else EchoColors.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (ch.securityStatus.isEncrypted) {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = EchoColors.Accent, modifier = Modifier.height(12.dp))
                        }
                        Text(
                            text = "CH-${ch.number} ${ch.name}",
                            color = if (selected) EchoColors.Accent else EchoColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                        if (ch.unreadCount > 0) {
                            StatusPill(text = "${ch.unreadCount}", color = EchoColors.Warning)
                        }
                    }
                }
            }
        }

        if (state.incomingJoinRequests.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            state.incomingJoinRequests.forEach { req ->
                TacticalPanel(borderColor = EchoColors.Warning, backgroundColor = EchoColors.WarningDim) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${req.requesterAlias} -> CH-${req.channelNumber} ${req.channelName}",
                            color = EchoColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { onApproveJoinRequest(req.requestId) },
                                colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("APPROVE", fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = { onRejectJoinRequest(req.requestId) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("DENY", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = EchoColors.Emergency)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }

        val beaconPeers = state.peers.filter { p ->
            !p.advertisedChannelName.isNullOrBlank() &&
                state.channels.none { it.name.equals(p.advertisedChannelName, ignoreCase = true) }
        }
        if (state.discoveredChannels.isNotEmpty() || beaconPeers.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.discoveredChannels.forEach { ch ->
                    val isPending = state.pendingOutgoingJoinChannelIds.contains(ch.channelId)
                    Surface(
                        modifier = Modifier.clickable(enabled = !isPending) {
                            if (ch.isPrivateProtected) onRequestJoinChannel(ch.channelId) else onSelectChannel(ch.channelId)
                        },
                        color = EchoColors.BgSecondary,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, if (ch.isPrivateProtected) EchoColors.Warning else EchoColors.Accent.copy(alpha = 0.6f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "CH-${ch.number} ${ch.name}",
                                color = EchoColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            StatusPill(
                                text = when {
                                    isPending -> "PENDING"
                                    ch.isPrivateProtected -> "ASK JOIN"
                                    else -> "JOIN PUBLIC"
                                },
                                color = if (ch.isPrivateProtected) EchoColors.Warning else EchoColors.Accent
                            )
                        }
                    }
                }
                beaconPeers.forEach { peer ->
                    val chName = peer.advertisedChannelName ?: return@forEach
                    Surface(
                        modifier = Modifier.clickable { onConnectAndJoinBeacon(peer.endpointId, chName) },
                        color = EchoColors.BgSecondary,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, if (peer.advertisedChannelPrivate) EchoColors.Warning else EchoColors.Accent.copy(alpha = 0.6f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "#$chName (${peer.alias})",
                                color = EchoColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            )
                            StatusPill(
                                text = if (peer.advertisedChannelPrivate) "PRIVATE" else "PUBLIC",
                                color = if (peer.advertisedChannelPrivate) EchoColors.Warning else EchoColors.Accent
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Message List
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    TacticalPanel {
                        Text(
                            text = "NO MESSAGES IN ${activeChannel?.name ?: "CHANNEL"}",
                            color = EchoColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "No messages yet. Kept in RAM only for this session.",
                            color = EchoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
            }
            items(messages, key = { it.messageId }) { msg ->
                MessageBubble(
                    message = msg,
                    onRetry = { onRetryMessage(msg.messageId) }
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // Quick Predefined Messages Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QUICK_MESSAGES.forEach { preset ->
                OutlinedButton(
                    onClick = {
                        activeChannel?.let { onSendMessage(it.channelId, preset) }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = preset,
                        fontSize = 10.sp,
                        color = EchoColors.TextPrimary
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // Composer
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= 512) draft = it },
                placeholder = { Text("Send offline text...", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val chId = activeChannel?.channelId ?: return@Button
                    if (draft.isNotBlank()) {
                        onSendMessage(chId, draft)
                        draft = ""
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
        }
    }

    if (showChannelModal) {
        ChannelManageDialog(
            state = state,
            activeChannel = activeChannel,
            onCreateChannel = onCreateChannel,
            onRenameChannel = onRenameChannel,
            onTransferOwnership = onTransferOwnership,
            onRemoveMember = onRemoveMember,
            onLeaveChannel = onLeaveChannel,
            onInvitePeer = onInvitePeerToChannel,
            onDismiss = { showChannelModal = false }
        )
    }

    if (showInviteModal && activeChannel != null) {
        ChannelInviteDialog(
            channel = activeChannel,
            inviteUri = onCreateInviteUri(activeChannel.channelId),
            onJoinFromUri = onJoinFromInviteUri,
            onDismiss = { showInviteModal = false }
        )
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    onRetry: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val borderColor = when {
        message.deliveryStatus == MessageDeliveryStatus.FAILED -> EchoColors.Emergency
        message.isOutgoing -> EchoColors.Accent.copy(alpha = 0.55f)
        else -> EchoColors.BorderActive
    }
    TacticalPanel(
        borderColor = borderColor,
        backgroundColor = if (message.isOutgoing) EchoColors.BgElevated else EchoColors.BgSecondary
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${message.senderAlias} • ${fmt.format(Date(message.timestampMs))}",
                color = if (message.isOutgoing) EchoColors.Accent else EchoColors.ReceivingBlue,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = (if (message.isEncrypted) "E2EE" else "OPEN") +
                    (if (message.hopCount > 0) " • ${message.hopCount}H" else ""),
                color = if (message.isEncrypted) EchoColors.Accent else EchoColors.Warning,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = message.content,
            color = EchoColors.TextPrimary,
            fontSize = 13.sp
        )
        if (message.isOutgoing) {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = message.deliveryStatus.name,
                    color = if (message.deliveryStatus == MessageDeliveryStatus.FAILED) EchoColors.Emergency else EchoColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp
                )
                if (message.deliveryStatus == MessageDeliveryStatus.FAILED) {
                    Text(
                        text = "RETRY",
                        color = EchoColors.Warning,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        modifier = Modifier.clickable { onRetry() }
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelManageDialog(
    state: EchoUiState,
    activeChannel: Channel?,
    onCreateChannel: (String, Int, Boolean) -> Unit,
    onRenameChannel: (String, String) -> Unit,
    onTransferOwnership: (String, String) -> Unit,
    onRemoveMember: (String, String) -> Unit,
    onLeaveChannel: (String) -> Unit,
    onInvitePeer: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var numberStr by remember { mutableStateOf("2") }
    var isProtected by remember { mutableStateOf(true) }
    var renameText by remember { mutableStateOf(activeChannel?.name ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EchoColors.BgSecondary,
        title = { Text("CHANNEL MANAGEMENT", fontFamily = FontFamily.Monospace) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text("CREATE GROUP CHANNEL", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = EchoColors.Accent)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Channel Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = numberStr,
                    onValueChange = { numberStr = it.filter { ch -> ch.isDigit() }.take(3) },
                    label = { Text("Logical Channel Number (1-999)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isProtected, onCheckedChange = { isProtected = it })
                    Text("Private Channel (E2EE + Host Approval)", fontSize = 12.sp)
                }
                Button(
                    onClick = {
                        onCreateChannel(name, numberStr.toIntOrNull() ?: 2, isProtected)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = EchoColors.Accent, contentColor = EchoColors.BgMain)
                ) {
                    Text("CREATE CHANNEL", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }

                if (activeChannel != null && activeChannel.ownerDeviceId == state.localDeviceId) {
                    Spacer(Modifier.height(6.dp))
                    Text("OWNED CHANNEL CONTROLS", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = EchoColors.Accent)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = renameText,
                            onValueChange = { renameText = it },
                            label = { Text("Rename") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { onRenameChannel(activeChannel.channelId, renameText) }) {
                            Text("SAVE", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                        }
                    }
                    if (activeChannel.isPrivateProtected) {
                        val authPeers = state.peers.filter { it.authState == PeerAuthState.AUTHENTICATED }
                        authPeers.forEach { p ->
                            OutlinedButton(
                                onClick = { onInvitePeer(activeChannel.channelId, p.deviceId) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("SHARE E2EE KEY WITH ${p.alias}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                            }
                        }
                    }
                    val transferableMembers = state.peers.filter {
                        it.authState == PeerAuthState.AUTHENTICATED && activeChannel.memberIds.contains(it.deviceId)
                    }
                    if (transferableMembers.isNotEmpty() && activeChannel.channelId != "ch-open-1") {
                        transferableMembers.forEach { member ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onTransferOwnership(activeChannel.channelId, member.deviceId) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("OWNER: ${member.alias}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                                }
                                OutlinedButton(
                                    onClick = { onRemoveMember(activeChannel.channelId, member.deviceId) }
                                ) {
                                    Text("REMOVE", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = EchoColors.Emergency)
                                }
                            }
                        }
                    }
                }
                if (activeChannel != null && activeChannel.channelId != "ch-open-1") {
                    OutlinedButton(
                        onClick = {
                            onLeaveChannel(activeChannel.channelId)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("LEAVE CHANNEL", fontFamily = FontFamily.Monospace, color = EchoColors.Emergency)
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

@Composable
private fun ChannelInviteDialog(
    channel: Channel,
    inviteUri: String?,
    onJoinFromUri: (String) -> Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var joinInput by remember { mutableStateOf("") }
    var joinFeedback by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EchoColors.BgSecondary,
        title = { Text("CHANNEL INVITE QR", fontFamily = FontFamily.Monospace) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (inviteUri != null) {
                    QrCodeImage(content = inviteUri)
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("ECHO Channel Invite", inviteUri))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("COPY INVITE URI (${channel.name})", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }
                }
                OutlinedTextField(
                    value = joinInput,
                    onValueChange = { joinInput = it },
                    label = { Text("Paste echo://join?... Invite URI") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val ok = onJoinFromUri(joinInput)
                        joinFeedback = if (ok) "Joined channel!" else "Invalid invite URI"
                        if (ok) onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("JOIN BY INVITE URI", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                if (joinFeedback != null) {
                    Text(joinFeedback!!, color = EchoColors.Warning, fontSize = 11.sp)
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
