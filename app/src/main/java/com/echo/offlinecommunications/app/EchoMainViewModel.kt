package com.echo.offlinecommunications.app

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import com.echo.offlinecommunications.core.permissions.PermissionAuditSnapshot
import com.echo.offlinecommunications.core.security.EchoCryptoManager
import com.echo.offlinecommunications.core.session.EchoSessionCoordinator
import com.echo.offlinecommunications.core.transport.TransportManager
import com.echo.offlinecommunications.data.EchoPreferencesRepository
import com.echo.offlinecommunications.domain.AudioMetricsSnapshot
import com.echo.offlinecommunications.domain.AudioOutputRoute
import com.echo.offlinecommunications.domain.AudioQualityProfile
import com.echo.offlinecommunications.domain.Channel
import com.echo.offlinecommunications.domain.ChannelJoinRequest
import com.echo.offlinecommunications.domain.ChannelType
import com.echo.offlinecommunications.domain.ChatMessage
import com.echo.offlinecommunications.domain.DiagnosticEvent
import com.echo.offlinecommunications.domain.HotspotCredentials
import com.echo.offlinecommunications.domain.MeshRouteInfo
import com.echo.offlinecommunications.domain.PeerAuthState
import com.echo.offlinecommunications.domain.PeerDevice
import com.echo.offlinecommunications.domain.PttRadioState
import com.echo.offlinecommunications.domain.SosAlert
import com.echo.offlinecommunications.domain.TransportHealthSnapshot
import com.echo.offlinecommunications.domain.TransportSelectionMode
import com.echo.offlinecommunications.domain.UserSettings
import com.echo.offlinecommunications.service.EchoSessionService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class EchoUiState(
    val localDeviceId: String = "",
    val localFingerprint: String = "",
    val settings: UserSettings = UserSettings(),
    val sessionActive: Boolean = false,
    val radioState: PttRadioState = PttRadioState.OFFLINE,
    val statusBanner: String = "",
    val peers: List<PeerDevice> = emptyList(),
    val channels: List<Channel> = emptyList(),
    val activeChannelId: String = EchoSessionCoordinator.DEFAULT_CHANNEL_ID,
    val messagesByChannel: Map<String, List<ChatMessage>> = emptyMap(),
    val sosAlerts: List<SosAlert> = emptyList(),
    val batteryPercent: Int = 100,
    val txDurationSec: Int = 0,
    val audioMetrics: AudioMetricsSnapshot? = null,
    val meshRoutes: Map<String, MeshRouteInfo> = emptyMap(),
    val transportHealth: TransportHealthSnapshot? = null,
    val hotspotCredentials: HotspotCredentials? = null,
    val permissionAudit: PermissionAuditSnapshot? = null,
    val diagnostics: List<DiagnosticEvent> = emptyList(),
    val blockedDeviceIds: Set<String> = emptySet(),
    val availableOutputRoutes: Set<AudioOutputRoute> = emptySet(),
    val isSystemLocationEnabled: Boolean = true,
    val trustedPeersCount: Int = 0,
    val incomingJoinRequests: List<ChannelJoinRequest> = emptyList(),
    val pendingOutgoingJoinChannelIds: Set<String> = emptySet()
) {
    private fun isPreset(ch: Channel): Boolean =
        ch.channelId == EchoSessionCoordinator.DEFAULT_CHANNEL_ID || ch.channelId.startsWith("ch-tac-")

    val joinedChannels: List<Channel>
        get() = channels.filter {
            isPreset(it) ||
                it.type == ChannelType.PRIVATE ||
                it.ownerDeviceId == localDeviceId ||
                it.memberIds.contains(localDeviceId)
        }

    val discoveredChannels: List<Channel>
        get() = channels.filter {
            !isPreset(it) &&
                it.type == ChannelType.GROUP &&
                it.ownerDeviceId != localDeviceId &&
                !it.memberIds.contains(localDeviceId)
        }

    val pendingVerificationPeers: List<PeerDevice>
        get() = peers.filter { it.authState == PeerAuthState.AWAITING_VERIFICATION }

    val activeChannel: Channel?
        get() = channels.firstOrNull { it.channelId == activeChannelId }

    val activeChannelMessages: List<ChatMessage>
        get() = messagesByChannel[activeChannelId].orEmpty()

    val directAuthenticatedCount: Int
        get() = peers.count { it.authState == PeerAuthState.AUTHENTICATED && it.isDirect }

    val reachableCount: Int
        get() = (meshRoutes.keys + peers.filter { it.authState == PeerAuthState.AUTHENTICATED }.map { it.deviceId }).toSet().size

    val totalUnreadMessages: Int
        get() = joinedChannels.sumOf { it.unreadCount }
}

class EchoMainViewModel(
    private val appContext: Context,
    private val coordinator: EchoSessionCoordinator,
    private val preferences: EchoPreferencesRepository,
    private val permissionManager: EchoPermissionManager,
    private val transportManager: TransportManager,
    private val cryptoManager: EchoCryptoManager,
    private val logger: DiagnosticsLogger,
    val availableRoutesFlow: StateFlow<Set<AudioOutputRoute>>
) : ViewModel() {

    private val permissionAuditState = MutableStateFlow(permissionManager.audit())

    val uiState: StateFlow<EchoUiState> = combine(
        combine(
            coordinator.localDeviceId,
            coordinator.settings,
            coordinator.sessionActive,
            coordinator.radioState,
            coordinator.statusBanner
        ) { id, settings, active, radio, banner ->
            Quint(id, settings, active, radio, banner)
        },
        combine(
            coordinator.peers,
            coordinator.channels,
            coordinator.activeChannelId,
            coordinator.messagesByChannel,
            coordinator.sosAlerts
        ) { peers, channels, activeCh, msgs, sos ->
            Quint(peers, channels, activeCh, msgs, sos)
        },
        combine(
            coordinator.batteryPercent,
            coordinator.txDurationSec,
            coordinator.audioMetrics,
            coordinator.meshRoutes,
            transportManager.hotspotCredentials
        ) { bat, txSec, audio, routes, hotspot ->
            Quint(bat, txSec, audio, routes, hotspot)
        },
        combine(
            permissionAuditState,
            logger.events,
            preferences.blockedDeviceIdsFlow,
            availableRoutesFlow,
            preferences.trustedPeersFlow
        ) { perms, diag, blocked, outRoutes, trusted ->
            Quint(perms, diag, blocked, outRoutes, trusted.size)
        },
        combine(
            coordinator.incomingJoinRequests,
            coordinator.pendingOutgoingJoinChannelIds,
            coordinator.isLocationEnabled,
            coordinator.radioToggleRevision
        ) { joinReqs, pendingJoinIds, locEnabled, radioRev ->
            Quad(joinReqs, pendingJoinIds, locEnabled, radioRev)
        }
    ) { g1, g2, g3, g4, g5 ->
        @Suppress("UNUSED_VARIABLE")
        val rev = g5.d
        EchoUiState(
            localDeviceId = g1.a,
            localFingerprint = cryptoManager.getOrCreateIdentity().fingerprint,
            settings = g1.b,
            sessionActive = g1.c,
            radioState = g1.d,
            statusBanner = g1.e,
            peers = g2.a,
            channels = g2.b,
            activeChannelId = g2.c,
            messagesByChannel = g2.d,
            sosAlerts = g2.e,
            batteryPercent = g3.a,
            txDurationSec = g3.b,
            audioMetrics = g3.c,
            meshRoutes = g3.d,
            transportHealth = coordinator.buildTransportHealthSnapshot(),
            hotspotCredentials = g3.e,
            permissionAudit = g4.a,
            diagnostics = g4.b,
            blockedDeviceIds = g4.c,
            availableOutputRoutes = g4.d,
            isSystemLocationEnabled = g5.c,
            trustedPeersCount = g4.e,
            incomingJoinRequests = g5.a,
            pendingOutgoingJoinChannelIds = g5.b
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = EchoUiState(
            permissionAudit = permissionManager.audit(),
            localFingerprint = cryptoManager.getOrCreateIdentity().fingerprint
        )
    )

    fun refreshPermissions() {
        permissionAuditState.value = permissionManager.audit()
        coordinator.refreshLocationAndRadioStatus()
    }

    fun getRequiredRuntimePermissions(): Array<String> =
        permissionManager.requiredRuntimePermissionsForSession()

    fun toggleSession() {
        viewModelScope.launch {
            if (uiState.value.sessionActive) {
                EchoSessionService.stop(appContext)
                coordinator.stopSession()
            } else {
                val res = coordinator.startSession()
                if (res.isSuccess) {
                    EchoSessionService.start(appContext)
                }
            }
        }
    }

    fun onPttPressed() = coordinator.onPttPressed()
    fun onPttReleased() = coordinator.onPttReleased()

    fun triggerDiscoveryScan() = coordinator.triggerDiscoveryScan()
    fun connectToPeer(endpointId: String) = coordinator.connectToPeer(endpointId)
    fun cancelPeerConnection(endpointId: String) = coordinator.cancelPeerConnection(endpointId)
    fun confirmPeerVerification(endpointId: String) = coordinator.confirmPeerVerification(endpointId)
    fun rejectPeerVerification(endpointId: String) = coordinator.rejectPeerVerification(endpointId)
    fun disconnectPeer(deviceId: String) = coordinator.disconnectPeer(deviceId)
    fun blockPeer(deviceId: String) = coordinator.blockPeer(deviceId)
    fun unblockPeer(deviceId: String) = coordinator.unblockPeer(deviceId)
    fun openPrivateChannel(peerDeviceId: String) = coordinator.openPrivateChannel(peerDeviceId)

    fun selectChannel(channelId: String) = coordinator.selectChannel(channelId)
    fun stepChannel(delta: Int) = coordinator.stepChannel(delta)
    fun selectPresetChannelNumber(number: Int) = coordinator.selectPresetChannelNumber(number)
    fun createGroupChannel(name: String, number: Int, isProtected: Boolean) =
        coordinator.createGroupChannel(name, number, isProtected)
    fun renameOwnedChannel(channelId: String, newName: String) =
        coordinator.renameOwnedChannel(channelId, newName)
    fun transferChannelOwnership(channelId: String, newOwnerId: String) =
        coordinator.transferChannelOwnership(channelId, newOwnerId)
    fun removeMemberFromOwnedChannel(channelId: String, memberDeviceId: String) =
        coordinator.removeMemberFromOwnedChannel(channelId, memberDeviceId)
    fun joinChannel(channelId: String) = coordinator.joinChannel(channelId)
    fun requestJoinChannel(channelId: String) = coordinator.requestJoinChannel(channelId)
    fun approveChannelJoinRequest(requestId: String) = coordinator.approveChannelJoinRequest(requestId)
    fun rejectChannelJoinRequest(requestId: String) = coordinator.rejectChannelJoinRequest(requestId)
    fun connectAndJoinBeaconChannel(endpointId: String, channelName: String) =
        coordinator.connectAndJoinBeaconChannel(endpointId, channelName)
    fun leaveChannel(channelId: String) = coordinator.leaveChannel(channelId)
    fun invitePeerToProtectedChannel(channelId: String, peerId: String) =
        coordinator.invitePeerToProtectedChannel(channelId, peerId)
    fun createChannelInviteUri(channelId: String): String? =
        coordinator.createChannelInviteUri(channelId)
    fun joinChannelFromInviteUri(uri: String): Boolean =
        coordinator.joinChannelFromInviteUri(uri)

    fun sendTextMessage(channelId: String, text: String) = coordinator.sendTextMessage(channelId, text)
    fun retryMessage(messageId: String) = coordinator.retryMessage(messageId)
    fun clearChannelMessages(channelId: String) = coordinator.clearChannelMessages(channelId)

    fun triggerSosAlert() = coordinator.triggerSosAlert()
    fun acknowledgeSosAlert(alertId: String) = coordinator.acknowledgeSosAlert(alertId)
    fun cancelSosAlert(alertId: String) = coordinator.cancelSosAlert(alertId)

    fun startLocalHotspotHost() {
        viewModelScope.launch {
            preferences.updateSettings { it.copy(transportMode = TransportSelectionMode.LOCAL_HOTSPOT_ONLY) }
            val (displayName, lowPower) = coordinator.ensureHotspotClientSessionReady()
            EchoSessionService.start(appContext)
            transportManager.startLocalHotspotHostSession(displayName, lowPower)
        }
    }

    fun connectLocalHotspot(ssid: String, pass: String) {
        viewModelScope.launch {
            preferences.updateSettings { it.copy(transportMode = TransportSelectionMode.LOCAL_HOTSPOT_ONLY) }
            val (displayName, lowPower) = coordinator.ensureHotspotClientSessionReady()
            EchoSessionService.start(appContext)
            transportManager.joinLocalHotspotAsClient(ssid, pass, displayName, lowPower)
        }
    }

    fun connectHotspotGateway(hostIp: String) {
        viewModelScope.launch {
            preferences.updateSettings { it.copy(transportMode = TransportSelectionMode.LOCAL_HOTSPOT_ONLY) }
            val (displayName, lowPower) = coordinator.ensureHotspotClientSessionReady()
            EchoSessionService.start(appContext)
            transportManager.joinLocalHotspotGateway(hostIp, displayName, lowPower)
        }
    }

    fun detectLocalHotspotGatewayIp(): String? = transportManager.detectLocalHotspotGatewayIp()

    fun updateAlias(alias: String) = coordinator.updateAlias(alias)

    fun setTransportMode(mode: TransportSelectionMode) {
        viewModelScope.launch { coordinator.switchTransportMode(mode) }
    }

    fun setAudioQuality(profile: AudioQualityProfile) {
        viewModelScope.launch { preferences.updateSettings { it.copy(audioQuality = profile) } }
    }

    fun setOutputRoute(route: AudioOutputRoute) {
        viewModelScope.launch { preferences.updateSettings { it.copy(preferredOutputRoute = route) } }
    }

    fun setNotificationSounds(enabled: Boolean) {
        viewModelScope.launch { preferences.updateSettings { it.copy(notificationSoundsEnabled = enabled) } }
    }

    fun setHapticFeedback(enabled: Boolean) {
        viewModelScope.launch { preferences.updateSettings { it.copy(hapticFeedbackEnabled = enabled) } }
    }

    fun setMeshRelayEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.updateSettings { it.copy(meshRelayEnabled = enabled) } }
    }

    fun setMeshMaxHops(hops: Int) {
        viewModelScope.launch { preferences.updateSettings { it.copy(meshMaxHops = hops.coerceIn(1, 3)) } }
    }

    fun setExperimentalMeshVoice(enabled: Boolean) {
        viewModelScope.launch { preferences.updateSettings { it.copy(experimentalMeshVoiceEnabled = enabled) } }
    }

    fun setBatterySavingMode(enabled: Boolean) {
        viewModelScope.launch { preferences.updateSettings { it.copy(batterySavingMode = enabled) } }
    }

    fun setSosIncludeLocation(enabled: Boolean) {
        viewModelScope.launch { preferences.updateSettings { it.copy(sosIncludeLocation = enabled) } }
    }

    fun setAutoTrustKnownPeers(enabled: Boolean) {
        viewModelScope.launch { preferences.updateSettings { it.copy(autoTrustKnownPeers = enabled) } }
    }

    fun clearTrustedPeers() = coordinator.clearTrustedPeers()

    fun resetLocalData() {
        viewModelScope.launch {
            EchoSessionService.stop(appContext)
            coordinator.resetAllLocalData()
        }
    }

    fun clearDiagnostics() = logger.clear()

    private data class Quint<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    class Factory(private val container: EchoContainer, private val appContext: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return EchoMainViewModel(
                appContext = appContext,
                coordinator = container.sessionCoordinator,
                preferences = container.preferences,
                permissionManager = container.permissionManager,
                transportManager = container.transportManager,
                cryptoManager = container.cryptoManager,
                logger = container.logger,
                availableRoutesFlow = container.audioEngine.availableRoutes
            ) as T
        }
    }
}
