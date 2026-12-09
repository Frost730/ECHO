package com.echo.offlinecommunications.core.session

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.util.Base64
import com.echo.offlinecommunications.core.audio.EchoAudioEngine
import com.echo.offlinecommunications.core.audio.OpusAudioCodec
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.core.mesh.MeshRouter
import com.echo.offlinecommunications.core.network.QrCodeGenerator
import com.echo.offlinecommunications.core.network.SosLocationProvider
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import com.echo.offlinecommunications.core.protocol.AuthConfirmPayload
import com.echo.offlinecommunications.core.protocol.ChannelBeaconCodec
import com.echo.offlinecommunications.core.protocol.ChannelJoinDecisionPayload
import com.echo.offlinecommunications.core.protocol.ChannelJoinRequestPayload
import com.echo.offlinecommunications.core.protocol.ChannelKeyDistPayload
import com.echo.offlinecommunications.core.protocol.ChannelSyncPayload
import com.echo.offlinecommunications.core.protocol.ControlCodec
import com.echo.offlinecommunications.core.protocol.EchoProtocol
import com.echo.offlinecommunications.core.protocol.EncryptedEnvelopePayload
import com.echo.offlinecommunications.core.protocol.HelloPayload
import com.echo.offlinecommunications.core.protocol.KeyRotatePayload
import com.echo.offlinecommunications.core.protocol.MeshEnvelopePayload
import com.echo.offlinecommunications.core.protocol.MeshTopologyPayload
import com.echo.offlinecommunications.core.protocol.PingPongPayload
import com.echo.offlinecommunications.core.protocol.PlainTextPayload
import com.echo.offlinecommunications.core.protocol.PttControlPayload
import com.echo.offlinecommunications.core.protocol.SosAckPayload
import com.echo.offlinecommunications.core.protocol.SosAlertPayload
import com.echo.offlinecommunications.core.protocol.SosCancelPayload
import com.echo.offlinecommunications.core.protocol.TextAckPayload
import com.echo.offlinecommunications.core.security.EchoCryptoManager
import com.echo.offlinecommunications.core.transport.TransportEvent
import com.echo.offlinecommunications.core.transport.TransportManager
import com.echo.offlinecommunications.data.EchoPreferencesRepository
import com.echo.offlinecommunications.data.TrustedPeerRecord
import com.echo.offlinecommunications.domain.AudioCodecType
import com.echo.offlinecommunications.domain.AudioMetricsSnapshot
import com.echo.offlinecommunications.domain.Channel
import com.echo.offlinecommunications.domain.ChannelJoinRequest
import com.echo.offlinecommunications.domain.ChannelSecurityStatus
import com.echo.offlinecommunications.domain.ChannelType
import com.echo.offlinecommunications.domain.ChatMessage
import com.echo.offlinecommunications.domain.MeshRouteInfo
import com.echo.offlinecommunications.domain.MessageDeliveryStatus
import com.echo.offlinecommunications.domain.PeerAuthState
import com.echo.offlinecommunications.domain.PeerDevice
import com.echo.offlinecommunications.domain.PttRadioState
import com.echo.offlinecommunications.domain.SosAlert
import com.echo.offlinecommunications.domain.TransportHealthSnapshot
import com.echo.offlinecommunications.domain.TransportSelectionMode
import com.echo.offlinecommunications.domain.TransportType
import com.echo.offlinecommunications.domain.UserSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class EchoSessionCoordinator(
    private val context: Context,
    private val preferences: EchoPreferencesRepository,
    private val permissionManager: EchoPermissionManager,
    private val crypto: EchoCryptoManager,
    private val transportManager: TransportManager,
    private val audioEngine: EchoAudioEngine,
    private val opusCodec: OpusAudioCodec,
    private val floorController: PttFloorController,
    private val meshRouter: MeshRouter,
    private val sosLocationProvider: SosLocationProvider,
    private val logger: DiagnosticsLogger
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audioTxDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _localDeviceId = MutableStateFlow("")
    val localDeviceId: StateFlow<String> = _localDeviceId.asStateFlow()

    private val _settings = MutableStateFlow(UserSettings())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private val _radioState = MutableStateFlow(PttRadioState.OFFLINE)
    val radioState: StateFlow<PttRadioState> = _radioState.asStateFlow()

    private val _sessionActive = MutableStateFlow(false)
    val sessionActive: StateFlow<Boolean> = _sessionActive.asStateFlow()

    private val _statusBanner = MutableStateFlow("Tap START to begin offline session")
    val statusBanner: StateFlow<String> = _statusBanner.asStateFlow()

    private val _peers = MutableStateFlow<List<PeerDevice>>(emptyList())
    val peers: StateFlow<List<PeerDevice>> = _peers.asStateFlow()

    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels.asStateFlow()

    private val _activeChannelId = MutableStateFlow(DEFAULT_CHANNEL_ID)
    val activeChannelId: StateFlow<String> = _activeChannelId.asStateFlow()

    private val _messagesByChannel = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    val messagesByChannel: StateFlow<Map<String, List<ChatMessage>>> = _messagesByChannel.asStateFlow()

    private val _sosAlerts = MutableStateFlow<List<SosAlert>>(emptyList())
    val sosAlerts: StateFlow<List<SosAlert>> = _sosAlerts.asStateFlow()

    private val _incomingJoinRequests = MutableStateFlow<List<ChannelJoinRequest>>(emptyList())
    val incomingJoinRequests: StateFlow<List<ChannelJoinRequest>> = _incomingJoinRequests.asStateFlow()

    private val _pendingOutgoingJoinChannelIds = MutableStateFlow<Set<String>>(emptySet())
    val pendingOutgoingJoinChannelIds: StateFlow<Set<String>> = _pendingOutgoingJoinChannelIds.asStateFlow()

    private val _batteryPercent = MutableStateFlow(readInitialBatteryPercent())
    val batteryPercent: StateFlow<Int> = _batteryPercent.asStateFlow()

    private val _isLocationEnabled = MutableStateFlow(permissionManager.isSystemLocationEnabled())
    val isLocationEnabled: StateFlow<Boolean> = _isLocationEnabled.asStateFlow()

    private val _radioToggleRevision = MutableStateFlow(0)
    val radioToggleRevision: StateFlow<Int> = _radioToggleRevision.asStateFlow()

    private val _txDurationSec = MutableStateFlow(0)
    val txDurationSec: StateFlow<Int> = _txDurationSec.asStateFlow()

    val audioMetrics: StateFlow<AudioMetricsSnapshot> = audioEngine.metrics
    val meshRoutes: StateFlow<Map<String, MeshRouteInfo>> = meshRouter.routes

    private val endpointToDeviceId = ConcurrentHashMap<String, String>()
    private val deviceIdToEndpoint = ConcurrentHashMap<String, String>()
    private val pendingEphemeralKeys = ConcurrentHashMap<String, Pair<ByteArray, ByteArray>>()
    private val pendingKeyRotations = ConcurrentHashMap<String, Pair<ByteArray, ByteArray>>()
    private val pendingAcceptEndpoints = ConcurrentHashMap.newKeySet<String>()
    private val peerCodecs = ConcurrentHashMap<String, List<String>>()
    private val pendingPttGrantDeferred = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val pendingPings = ConcurrentHashMap<Long, Pair<String, Long>>() // pingId -> (deviceId, sentMs)
    private val blockedDeviceIds = MutableStateFlow<Set<String>>(emptySet())
    private val trustedPeers = MutableStateFlow<Map<String, TrustedPeerRecord>>(emptyMap())
    private val pendingAutoVerifiedNearby = ConcurrentHashMap.newKeySet<String>()
    private val blockedAliasByDeviceId = ConcurrentHashMap<String, String>()
    private val rejectedAliases = ConcurrentHashMap<String, Long>()
    private val manuallyDisconnectedAliases = ConcurrentHashMap.newKeySet<String>()
    private val lastAutoConnectByAlias = ConcurrentHashMap<String, Long>()
    private val pendingBeaconJoinByPeerAlias = ConcurrentHashMap<String, String>()
    private val lastRxAudioByChannel = ConcurrentHashMap<String, Pair<String, Long>>()
    private val meshHelloSentTo = ConcurrentHashMap.newKeySet<String>()

    private val audioSeq = AtomicLong(0L)
    private val pingSeq = AtomicLong(0L)
    @Volatile
    private var isPttHeld = false
    private var pttRequestJob: Job? = null
    private var txTimerJob: Job? = null
    private var maintenanceJob: Job? = null
    private var receivingIdleJob: Job? = null
    private var radioRecoveryJob: Job? = null
    private var batteryReceiverRegistered = false
    private var radioReceiverRegistered = false

    init {
        scope.launch {
            val id = preferences.getOrCreateLocalDeviceId()
            _localDeviceId.value = id
            crypto.getOrCreateIdentity()
            ensureDefaultChannel(id)
        }
        var prevBatterySaving: Boolean? = null
        scope.launch {
            preferences.settingsFlow.collect { s ->
                val batteryChanged = prevBatterySaving != null && prevBatterySaving != s.batterySavingMode
                prevBatterySaving = s.batterySavingMode
                _settings.value = s
                audioEngine.updateSettings(s.audioQuality, s.preferredOutputRoute)
                if (batteryChanged && _sessionActive.value) {
                    transportManager.refreshAdvertisingAndDiscovery(
                        localDisplayName = currentAdvertisedDisplayName(),
                        lowPowerMode = s.batterySavingMode
                    )
                }
            }
        }
        scope.launch {
            preferences.blockedDeviceIdsFlow.collect { blocked ->
                blockedDeviceIds.value = blocked
            }
        }
        scope.launch {
            preferences.trustedPeersFlow.collect { trusted ->
                trustedPeers.value = trusted
            }
        }
        scope.launch {
            transportManager.events.collect { event ->
                handleTransportEvent(event)
            }
        }
        audioEngine.setAudioFocusLostHandler {
            if (_radioState.value == PttRadioState.TRANSMITTING || _radioState.value == PttRadioState.REQUESTING_TX) {
                onPttReleased("Audio focus lost (e.g., incoming phone call)")
            }
        }
        registerBatteryReceiver()
        registerRadioStateReceiver()
    }

    private fun ensureDefaultChannel(localId: String) {
        val presets = listOf(
            DEFAULT_CHANNEL_ID to (1 to "OPEN"),
            "ch-tac-2" to (2 to "TACTICAL"),
            "ch-tac-3" to (3 to "PATROL"),
            "ch-tac-4" to (4 to "COMMAND"),
            "ch-tac-5" to (5 to "LOGISTICS"),
            "ch-tac-6" to (6 to "RESCUE"),
            "ch-tac-7" to (7 to "RECON"),
            "ch-tac-8" to (8 to "STANDBY")
        )
        val existingIds = _channels.value.map { it.channelId }.toSet()
        val missing = presets.filterNot { (id, _) -> existingIds.contains(id) }.map { (id, numName) ->
            Channel(
                channelId = id,
                number = numName.first,
                name = numName.second,
                type = ChannelType.GROUP,
                ownerDeviceId = localId,
                isPrivateProtected = false,
                securityStatus = ChannelSecurityStatus.OPEN_UNENCRYPTED,
                memberIds = setOf(localId)
            )
        }
        if (missing.isNotEmpty()) {
            _channels.value = (missing + _channels.value).sortedBy { it.number }
        }
    }

    fun isPresetChannelId(channelId: String): Boolean =
        channelId == DEFAULT_CHANNEL_ID || channelId.startsWith("ch-tac-")

    private fun isChannelJoined(channel: Channel, localId: String): Boolean =
        isPresetChannelId(channel.channelId) ||
            channel.type == ChannelType.PRIVATE ||
            channel.ownerDeviceId == localId ||
            channel.memberIds.contains(localId)

    private fun currentAdvertisedDisplayName(): String {
        val localId = _localDeviceId.value
        val active = _channels.value.firstOrNull { it.channelId == _activeChannelId.value }
        val customToAdvertise = when {
            active != null && active.type == ChannelType.GROUP && !isPresetChannelId(active.channelId) && active.ownerDeviceId == localId -> active
            else -> _channels.value.firstOrNull {
                it.type == ChannelType.GROUP && !isPresetChannelId(it.channelId) && it.ownerDeviceId == localId
            }
        }
        return ChannelBeaconCodec.encode(
            alias = _settings.value.deviceAlias,
            channelName = customToAdvertise?.name,
            isPrivateProtected = customToAdvertise?.isPrivateProtected == true
        )
    }

    private fun refreshAdvertisedBeacon() {
        if (!_sessionActive.value) return
        scope.launch {
            transportManager.updateAdvertisedName(
                localDisplayName = currentAdvertisedDisplayName(),
                lowPowerMode = _settings.value.batterySavingMode
            )
        }
    }

    fun stepChannel(delta: Int) {
        val localId = _localDeviceId.value
        val list = _channels.value.filter { isChannelJoined(it, localId) }
        if (list.isEmpty()) return
        val currentIdx = list.indexOfFirst { it.channelId == _activeChannelId.value }.coerceAtLeast(0)
        val nextIdx = (currentIdx + delta + list.size) % list.size
        selectChannel(list[nextIdx].channelId)
    }

    fun selectPresetChannelNumber(number: Int) {
        val target = _channels.value.firstOrNull {
            isPresetChannelId(it.channelId) && it.number == number
        } ?: return
        selectChannel(target.channelId)
    }

    suspend fun startSession(): Result<TransportType> {
        val id = _localDeviceId.value.ifBlank { preferences.getOrCreateLocalDeviceId().also { _localDeviceId.value = it } }
        ensureDefaultChannel(id)
        val currentSettings = preferences.settingsFlow.first()
        _settings.value = currentSettings
        _radioState.value = PttRadioState.DISCOVERING
        _statusBanner.value = "Starting ${currentSettings.transportMode.displayName}..."

        if (currentSettings.transportMode != TransportSelectionMode.BLUETOOTH_ONLY &&
            !permissionManager.isSystemLocationEnabled()
        ) {
            logger.log("SESSION", "Phone Location toggle is OFF; Nearby/Wi-Fi scanning may fail", isError = true)
        }

        val result = transportManager.startWithMode(
            mode = currentSettings.transportMode,
            localDisplayName = currentAdvertisedDisplayName(),
            lowPowerMode = currentSettings.batterySavingMode
        )

        if (result.isSuccess) {
            _sessionActive.value = true
            val transport = result.getOrThrow()
            _statusBanner.value = if (!permissionManager.isSystemLocationEnabled() &&
                (transport == TransportType.NEARBY || transport == TransportType.WIFI_DIRECT)
            ) {
                "Turn ON phone Location toggle for discovery"
            } else {
                "Active via ${transport.displayName}"
            }
            startMaintenanceLoop()
        } else {
            _sessionActive.value = false
            _radioState.value = PttRadioState.ERROR
            _statusBanner.value = result.exceptionOrNull()?.message ?: "Unable to start offline transport"
        }
        return result
    }

    suspend fun ensureHotspotClientSessionReady(): Pair<String, Boolean> {
        val id = _localDeviceId.value.ifBlank { preferences.getOrCreateLocalDeviceId().also { _localDeviceId.value = it } }
        ensureDefaultChannel(id)
        val settings = preferences.settingsFlow.first()
        _settings.value = settings
        _sessionActive.value = true
        startMaintenanceLoop()
        refreshIdleRadioState()
        return currentAdvertisedDisplayName() to settings.batterySavingMode
    }

    suspend fun stopSession() {
        onPttReleased("Session ended")
        audioEngine.stopPlayback()
        maintenanceJob?.cancel()
        maintenanceJob = null
        transportManager.stopAll()
        endpointToDeviceId.clear()
        deviceIdToEndpoint.clear()
        pendingEphemeralKeys.clear()
        pendingKeyRotations.clear()
        pendingAcceptEndpoints.clear()
        pendingAutoVerifiedNearby.clear()
        manuallyDisconnectedAliases.clear()
        rejectedAliases.clear()
        blockedAliasByDeviceId.clear()
        lastAutoConnectByAlias.clear()
        pendingBeaconJoinByPeerAlias.clear()
        lastRxAudioByChannel.clear()
        meshHelloSentTo.clear()
        floorController.clearAll()
        meshRouter.clearAll()
        _incomingJoinRequests.value = emptyList()
        _pendingOutgoingJoinChannelIds.value = emptySet()
        _peers.value = emptyList()
        _messagesByChannel.value = emptyMap() // Ephemeral in-memory messages cleared on session end
        _sessionActive.value = false
        _radioState.value = PttRadioState.OFFLINE
        _statusBanner.value = "Session ended"
        logger.log("SESSION", "Session stopped and temporary in-memory data cleared")
    }

    suspend fun switchTransportMode(mode: TransportSelectionMode) {
        preferences.updateSettings { it.copy(transportMode = mode) }
        if (_sessionActive.value) {
            startSession()
        }
    }

    fun triggerDiscoveryScan() {
        if (!_sessionActive.value) return
        scope.launch {
            transportManager.refreshAdvertisingAndDiscovery(
                localDisplayName = currentAdvertisedDisplayName(),
                lowPowerMode = _settings.value.batterySavingMode
            )
            _statusBanner.value = "Scanning for nearby ECHO radios..."
        }
    }

    fun updateAlias(rawAlias: String) {
        val clean = rawAlias.replace("|", "").trim().take(24)
        if (clean.isBlank()) return
        scope.launch {
            preferences.updateSettings { it.copy(deviceAlias = clean) }
            _settings.value = _settings.value.copy(deviceAlias = clean)
            refreshAdvertisedBeacon()
        }
    }

    fun refreshLocationAndRadioStatus() {
        _isLocationEnabled.value = permissionManager.isSystemLocationEnabled()
        _radioToggleRevision.value = _radioToggleRevision.value + 1
    }

    fun connectToPeer(endpointId: String) {
        if (isRelayedEndpointId(endpointId)) {
            val targetId = endpointId.removePrefix(RELAYED_ENDPOINT_PREFIX)
            scope.launch {
                updatePeerState(endpointId, PeerAuthState.CONNECTING)
                sendHelloViaMesh(targetId)
            }
            return
        }
        val currentPeer = _peers.value.firstOrNull { it.endpointId == endpointId }
        if (currentPeer?.authState == PeerAuthState.CONNECTING) return
        val targetAlias = currentPeer?.alias
        if (targetAlias != null) {
            manuallyDisconnectedAliases.remove(targetAlias)
            rejectedAliases.remove(targetAlias)
        }
        scope.launch {
            updatePeerState(endpointId, PeerAuthState.CONNECTING)
            _radioState.value = PttRadioState.CONNECTING
            val res = transportManager.requestConnection(endpointId, currentAdvertisedDisplayName())
            if (res.isFailure) {
                updatePeerState(endpointId, PeerAuthState.DISCONNECTED)
                refreshIdleRadioState()
                val msg = res.exceptionOrNull()?.message.orEmpty()
                _statusBanner.value = if (msg.contains("3513") || msg.contains("13:")) {
                    "Nearby link failed (no Wi-Fi LAN / BLE rejected). Try Wi-Fi Direct mode on both phones."
                } else {
                    "Connect failed: $msg"
                }
            } else {
                // Guard against silent Nearby stalls where ConnectionInitiated/Result never arrives
                scope.launch {
                    delay(15_000L)
                    val stillConnecting = _peers.value.any {
                        it.endpointId == endpointId && it.authState == PeerAuthState.CONNECTING
                    }
                    if (stillConnecting && _sessionActive.value) {
                        logger.log("LINK", "Connection attempt timed out for $endpointId", isError = true)
                        abortPendingConnection(
                            endpointId = endpointId,
                            nextState = PeerAuthState.DISCONNECTED,
                            banner = "Connection timed out — try again"
                        )
                    }
                }
            }
        }
    }

    fun cancelPeerConnection(endpointId: String) {
        val targetAlias = _peers.value.firstOrNull { it.endpointId == endpointId }?.alias
        if (targetAlias != null) {
            manuallyDisconnectedAliases.add(targetAlias)
        }
        scope.launch {
            abortPendingConnection(
                endpointId = endpointId,
                nextState = PeerAuthState.DISCONNECTED,
                banner = "Connection cancelled"
            )
        }
    }

    private suspend fun abortPendingConnection(
        endpointId: String,
        nextState: PeerAuthState,
        banner: String
    ) {
        pendingAutoVerifiedNearby.remove(endpointId)
        pendingAcceptEndpoints.remove(endpointId)
        pendingEphemeralKeys.remove(endpointId)
        transportManager.rejectConnection(endpointId)
        transportManager.disconnectEndpoint(endpointId)
        updatePeerState(endpointId, nextState)
        _statusBanner.value = banner
        refreshIdleRadioState()
        transportManager.startDiscovery(_settings.value.batterySavingMode)
    }

    fun confirmPeerVerification(endpointId: String) {
        scope.launch {
            val peer = _peers.value.firstOrNull { it.endpointId == endpointId } ?: return@launch
            if (pendingAcceptEndpoints.remove(endpointId)) {
                // Nearby ConnectionInitiated verification before payload channel opens
                val acceptRes = transportManager.acceptConnection(endpointId)
                if (acceptRes.isFailure) {
                    updatePeerState(endpointId, PeerAuthState.DISCONNECTED)
                    _statusBanner.value = "Accept failed: ${acceptRes.exceptionOrNull()?.message}"
                    refreshIdleRadioState()
                }
            } else {
                // X25519 SAS verification after HELLO handshake (Wi-Fi Direct / BT / Hotspot)
                val devId = peer.deviceId
                sendAuthConfirm(endpointId, devId)
                promotePeerAuthenticated(endpointId, devId)
            }
        }
    }

    fun rejectPeerVerification(endpointId: String) {
        val targetAlias = _peers.value.firstOrNull { it.endpointId == endpointId }?.alias
        if (targetAlias != null) {
            rejectedAliases[targetAlias] = System.currentTimeMillis()
        }
        scope.launch {
            pendingAcceptEndpoints.remove(endpointId)
            pendingAutoVerifiedNearby.remove(endpointId)
            transportManager.rejectConnection(endpointId)
            updatePeerState(endpointId, PeerAuthState.REJECTED)
            refreshIdleRadioState()
        }
    }

    fun disconnectPeer(deviceId: String) {
        scope.launch {
            _peers.value.firstOrNull { it.deviceId == deviceId }?.alias?.let {
                manuallyDisconnectedAliases.add(it)
            }
            val endpointId = deviceIdToEndpoint[deviceId] ?: deviceId
            transportManager.disconnectEndpoint(endpointId)
            handleEndpointDisconnected(endpointId, "Disconnected by user")
        }
    }

    fun blockPeer(deviceId: String) {
        scope.launch {
            val peer = _peers.value.firstOrNull { it.deviceId == deviceId || it.endpointId == deviceId }
            val alias = peer?.alias
            if (!alias.isNullOrBlank() && alias !in DEFAULT_SHARED_ALIASES) {
                blockedAliasByDeviceId[deviceId] = alias
            }
            val isResolvedIdentity = peer != null && (peer.deviceId != peer.endpointId || peer.authState == PeerAuthState.AUTHENTICATED)
            if (isResolvedIdentity) {
                preferences.blockDevice(deviceId)
                preferences.removeTrustedPeer(deviceId)
            }
            val endpointId = deviceIdToEndpoint[deviceId] ?: peer?.endpointId
            if (endpointId != null) {
                pendingAcceptEndpoints.remove(endpointId)
                pendingAutoVerifiedNearby.remove(endpointId)
                transportManager.rejectConnection(endpointId)
                transportManager.disconnectEndpoint(endpointId)
                handleEndpointDisconnected(endpointId, "Blocked")
            }
            crypto.removePeerSession(deviceId)
            _peers.value = _peers.value.filterNot { it.deviceId == deviceId || it.endpointId == deviceId }
            logger.log("SEC", "Blocked peer ${peer?.alias ?: deviceId}")
        }
    }

    fun clearTrustedPeers() {
        scope.launch {
            preferences.clearTrustedPeers()
            logger.log("SEC", "Cleared remembered trusted squad radios")
        }
    }

    fun unblockPeer(deviceId: String) {
        blockedAliasByDeviceId.remove(deviceId)
        scope.launch {
            preferences.unblockDevice(deviceId)
        }
    }

    private fun isAliasBlocked(alias: String): Boolean {
        return alias.isNotBlank() &&
            alias !in DEFAULT_SHARED_ALIASES &&
            blockedAliasByDeviceId.values.contains(alias)
    }

    // --- Push-To-Talk Control ---

    fun onPttPressed() {
        if (!_sessionActive.value) {
            _statusBanner.value = "Start an offline session before transmitting"
            return
        }
        if (!permissionManager.audit().microphoneGranted) {
            _radioState.value = PttRadioState.ERROR
            _statusBanner.value = "Microphone permission required for Push-To-Talk"
            return
        }
        if (_radioState.value == PttRadioState.RECEIVING) {
            _radioState.value = PttRadioState.CHANNEL_BUSY
            audioEngine.playNotificationTone(EchoAudioEngine.EchoTone.CHANNEL_BUSY, _settings.value.notificationSoundsEnabled)
            _statusBanner.value = "Channel busy — wait for active speaker to release"
            scope.launch {
                delay(500L)
                if (_radioState.value == PttRadioState.CHANNEL_BUSY) {
                    val hasSpeaker = _channels.value.firstOrNull { it.channelId == _activeChannelId.value }?.activeSpeakerId != null
                    if (hasSpeaker) {
                        _radioState.value = PttRadioState.RECEIVING
                    } else {
                        refreshIdleRadioState()
                    }
                }
            }
            return
        }
        if (_radioState.value == PttRadioState.TRANSMITTING || _radioState.value == PttRadioState.REQUESTING_TX) {
            return
        }

        val chId = _activeChannelId.value
        val channel = _channels.value.firstOrNull { it.channelId == chId } ?: return
        val localId = _localDeviceId.value
        val localAlias = _settings.value.deviceAlias
        val leaseMs = _settings.value.maxPttDurationSec * 1000L

        val authPeers = authenticatedPeersForChannel(channel)
        if (authPeers.isEmpty() && meshRouter.routes.value.values.none { !it.isDirect }) {
            _statusBanner.value = "No authenticated peers connected on ${channel.name}"
            return
        }

        isPttHeld = true
        _radioState.value = PttRadioState.REQUESTING_TX
        pttRequestJob?.cancel()
        pttRequestJob = scope.launch {
            val coordinatorId = floorController.determineCoordinator(
                localDeviceId = localId,
                ownerDeviceId = channel.ownerDeviceId,
                activeParticipantIds = channel.memberIds + authPeers.map { it.deviceId }
            )

            val granted = if (coordinatorId == localId || authPeers.none { it.deviceId == coordinatorId }) {
                val res = floorController.handleRequest(chId, localId, localId, localAlias, leaseMs)
                val isGrant = res.speakerDeviceId == localId
                if (isGrant) {
                    broadcastFrameToChannelPeers(channel, EchoProtocol.PacketType.PTT_GRANT, ControlCodec.encode(res))
                }
                isGrant
            } else {
                val deferred = CompletableDeferred<Boolean>()
                pendingPttGrantDeferred[chId] = deferred
                val req = PttControlPayload(
                    channelId = chId,
                    speakerDeviceId = localId,
                    speakerAlias = localAlias,
                    coordinatorDeviceId = coordinatorId,
                    leaseDurationMs = leaseMs
                )
                sendControlToPeer(coordinatorId, EchoProtocol.PacketType.PTT_REQUEST, ControlCodec.encode(req))
                withTimeoutOrNull(500L) { deferred.await() } ?: run {
                    // Coordinator unreachable fallback: reclaim local floor if still idle
                    val fallback = floorController.handleRequest(chId, localId, localId, localAlias, leaseMs)
                    fallback.speakerDeviceId == localId
                }
            }

            if (!isPttHeld) {
                if (granted) {
                    floorController.releaseSpeaker(chId, localId)
                    val rel = PttControlPayload(chId, localId, localAlias, localId, reason = "Released before TX")
                    broadcastFrameToChannelPeers(channel, EchoProtocol.PacketType.PTT_RELEASE, ControlCodec.encode(rel))
                }
                refreshIdleRadioState()
                return@launch
            }

            if (!granted) {
                _radioState.value = PttRadioState.CHANNEL_BUSY
                audioEngine.playNotificationTone(EchoAudioEngine.EchoTone.CHANNEL_BUSY, _settings.value.notificationSoundsEnabled)
                _statusBanner.value = "Channel busy"
                delay(500L)
                refreshIdleRadioState()
                return@launch
            }

            beginMicrophoneTransmission(channel)
        }
    }

    private fun beginMicrophoneTransmission(channel: Channel) {
        val codecType = selectAudioCodecForSession(channel)
        _radioState.value = PttRadioState.TRANSMITTING
        _txDurationSec.value = 0
        updateChannelSpeaker(channel.channelId, _localDeviceId.value, _settings.value.deviceAlias)
        audioEngine.playNotificationTone(EchoAudioEngine.EchoTone.PTT_GRANT, _settings.value.notificationSoundsEnabled)

        val captureRes = audioEngine.startCapture(codecType) { encodedAudio ->
            sendLiveAudioFrame(channel, codecType, encodedAudio)
        }
        if (captureRes.isFailure) {
            onPttReleased("Microphone capture failed")
            return
        }

        txTimerJob?.cancel()
        val maxSec = _settings.value.maxPttDurationSec
        txTimerJob = scope.launch {
            var elapsed = 0
            while (isActive && elapsed < maxSec && _radioState.value == PttRadioState.TRANSMITTING) {
                delay(1000L)
                elapsed++
                _txDurationSec.value = elapsed
            }
            if (_radioState.value == PttRadioState.TRANSMITTING) {
                onPttReleased("Transmission duration limit (${maxSec}s) reached")
            }
        }
    }

    fun onPttReleased(reason: String = "Button released") {
        isPttHeld = false
        pttRequestJob?.cancel()
        pttRequestJob = null
        txTimerJob?.cancel()
        txTimerJob = null
        val playReleaseTone = _settings.value.notificationSoundsEnabled
        val wasTransmitting = _radioState.value == PttRadioState.TRANSMITTING ||
            _radioState.value == PttRadioState.REQUESTING_TX
        audioEngine.stopCapture(deferAudioFocusRelease = wasTransmitting && playReleaseTone)
        _txDurationSec.value = 0

        if (wasTransmitting) {
            val chId = _activeChannelId.value
            val localId = _localDeviceId.value
            floorController.releaseSpeaker(chId, localId)
            updateChannelSpeaker(chId, null, null)
            audioEngine.playNotificationTone(
                EchoAudioEngine.EchoTone.PTT_RELEASE,
                playReleaseTone,
                abandonFocusAfter = playReleaseTone
            )

            val ch = _channels.value.firstOrNull { it.channelId == chId }
            val rel = PttControlPayload(
                channelId = chId,
                speakerDeviceId = localId,
                speakerAlias = _settings.value.deviceAlias,
                coordinatorDeviceId = localId,
                reason = reason
            )
            scope.launch {
                broadcastFrameToChannelPeers(ch, EchoProtocol.PacketType.PTT_RELEASE, ControlCodec.encode(rel))
            }
            logger.log("PTT", "TX stopped: $reason")
            refreshIdleRadioState()
        }
    }

    private fun sendLiveAudioFrame(channel: Channel, codecType: AudioCodecType, encodedAudio: ByteArray) {
        val localId = _localDeviceId.value
        val seq = audioSeq.incrementAndGet()
        val now = System.currentTimeMillis()
        val codecCode = OpusAudioCodec.toWireCode(codecType)

        scope.launch(audioTxDispatcher) {
            if (channel.type == ChannelType.PRIVATE) {
                val recipientId = channel.memberIds.firstOrNull { it != localId } ?: return@launch
                val aad = "$localId|${channel.channelId}|audio|$seq".toByteArray(StandardCharsets.UTF_8)
                val box = crypto.encryptForPeer(recipientId, encodedAudio, aad).getOrNull() ?: return@launch
                val pkt = EchoProtocol.AudioPacket(
                    codecCode = codecCode,
                    sequenceNumber = seq,
                    timestampMs = now,
                    channelId = channel.channelId,
                    senderId = localId,
                    isEncrypted = true,
                    keyEpoch = box.keyEpoch,
                    audioBytes = box.nonce + box.ciphertext
                )
                val frame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.AUDIO_FRAME, EchoProtocol.encodeAudioPacket(pkt))
                val ep = deviceIdToEndpoint[recipientId]
                if (ep != null) {
                    transportManager.sendPayload(ep, frame)
                } else if (_settings.value.experimentalMeshVoiceEnabled || isStarHotspotActive()) {
                    sendViaMesh(recipientId, channel.channelId, EchoProtocol.PacketType.AUDIO_FRAME, EchoProtocol.encodeAudioPacket(pkt))
                }
            } else if (channel.isPrivateProtected) {
                val aad = "$localId|${channel.channelId}|audio|$seq".toByteArray(StandardCharsets.UTF_8)
                val box = crypto.encryptForChannel(channel.channelId, localId, encodedAudio, aad).getOrNull() ?: return@launch
                val pkt = EchoProtocol.AudioPacket(
                    codecCode = codecCode,
                    sequenceNumber = seq,
                    timestampMs = now,
                    channelId = channel.channelId,
                    senderId = localId,
                    isEncrypted = true,
                    keyEpoch = box.keyEpoch,
                    audioBytes = box.nonce + box.ciphertext
                )
                val payload = EchoProtocol.encodeAudioPacket(pkt)
                val frame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.AUDIO_FRAME, payload)
                broadcastFrameToChannelPeers(channel, EchoProtocol.PacketType.AUDIO_FRAME, payload, frame)
                val hasRelayedChannelMember = _peers.value.any {
                    it.authState == PeerAuthState.AUTHENTICATED && !it.isDirect && channel.memberIds.contains(it.deviceId)
                }
                if (_settings.value.experimentalMeshVoiceEnabled || (isStarHotspotActive() && hasRelayedChannelMember)) {
                    sendViaMesh(null, channel.channelId, EchoProtocol.PacketType.AUDIO_FRAME, payload)
                }
            } else {
                val pkt = EchoProtocol.AudioPacket(
                    codecCode = codecCode,
                    sequenceNumber = seq,
                    timestampMs = now,
                    channelId = channel.channelId,
                    senderId = localId,
                    isEncrypted = false,
                    keyEpoch = 0,
                    audioBytes = encodedAudio
                )
                val payload = EchoProtocol.encodeAudioPacket(pkt)
                val frame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.AUDIO_FRAME, payload)
                broadcastFrameToChannelPeers(channel, EchoProtocol.PacketType.AUDIO_FRAME, payload, frame)
                val hasRelayedOpenPeer = _peers.value.any {
                    it.authState == PeerAuthState.AUTHENTICATED &&
                        !it.isDirect &&
                        (isPresetChannelId(channel.channelId) || channel.memberIds.contains(it.deviceId))
                }
                if (_settings.value.experimentalMeshVoiceEnabled || (isStarHotspotActive() && hasRelayedOpenPeer)) {
                    sendViaMesh(null, channel.channelId, EchoProtocol.PacketType.AUDIO_FRAME, payload)
                }
            }
        }
    }

    // --- Channels & Messaging ---

    fun selectChannel(channelId: String) {
        val localId = _localDeviceId.value
        val target = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        if (!isChannelJoined(target, localId)) {
            if (target.isPrivateProtected && !crypto.hasChannelKey(channelId)) {
                requestJoinChannel(channelId)
            } else {
                joinChannel(channelId)
            }
            return
        }
        if (_radioState.value == PttRadioState.TRANSMITTING) {
            onPttReleased("Channel switched")
        }
        _activeChannelId.value = channelId
        _channels.value = _channels.value.map {
            if (it.channelId == channelId) it.copy(unreadCount = 0) else it
        }
        refreshAdvertisedBeacon()
    }

    fun createGroupChannel(name: String, number: Int, isPrivateProtected: Boolean): Channel {
        val localId = _localDeviceId.value
        val localAlias = _settings.value.deviceAlias
        val chId = "ch-${UUID.randomUUID().toString().take(8)}"
        val security = if (isPrivateProtected) {
            crypto.createOrRotateChannelKey(chId, 1)
            ChannelSecurityStatus.E2EE_PROTECTED
        } else {
            ChannelSecurityStatus.OPEN_UNENCRYPTED
        }
        val channel = Channel(
            channelId = chId,
            number = number.coerceIn(1, 999),
            name = name.trim().ifBlank { "CH-$number" },
            type = ChannelType.GROUP,
            ownerDeviceId = localId,
            ownerAlias = localAlias,
            isPrivateProtected = isPrivateProtected,
            securityStatus = security,
            memberIds = setOf(localId),
            keyEpoch = 1
        )
        _channels.value = _channels.value + channel
        _activeChannelId.value = chId
        refreshAdvertisedBeacon()

        scope.launch {
            val sync = ChannelSyncPayload(
                channelId = channel.channelId,
                number = channel.number,
                name = channel.name,
                ownerDeviceId = channel.ownerDeviceId,
                isPrivateProtected = channel.isPrivateProtected,
                memberIds = channel.memberIds.toList(),
                keyEpoch = channel.keyEpoch,
                action = "CREATE",
                ownerAlias = localAlias
            )
            broadcastFrameToAuthenticated(EchoProtocol.PacketType.CHANNEL_SYNC, ControlCodec.encode(sync))
        }
        return channel
    }

    fun renameOwnedChannel(channelId: String, newName: String) {
        val localId = _localDeviceId.value
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        if (ch.ownerDeviceId != localId) return
        val clean = newName.trim().take(28).ifBlank { return }
        _channels.value = _channels.value.map {
            if (it.channelId == channelId) it.copy(name = clean) else it
        }
        refreshAdvertisedBeacon()
        scope.launch {
            val sync = ChannelSyncPayload(
                channelId = ch.channelId,
                number = ch.number,
                name = clean,
                ownerDeviceId = ch.ownerDeviceId,
                isPrivateProtected = ch.isPrivateProtected,
                memberIds = ch.memberIds.toList(),
                keyEpoch = ch.keyEpoch,
                action = "RENAME",
                ownerAlias = ch.ownerAlias.ifBlank { _settings.value.deviceAlias }
            )
            broadcastFrameToAuthenticated(EchoProtocol.PacketType.CHANNEL_SYNC, ControlCodec.encode(sync))
        }
    }

    fun transferChannelOwnership(channelId: String, newOwnerDeviceId: String) {
        val localId = _localDeviceId.value
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        if (ch.ownerDeviceId != localId || !ch.memberIds.contains(newOwnerDeviceId)) return
        val newOwnerAlias = _peers.value.firstOrNull { it.deviceId == newOwnerDeviceId }?.alias ?: ch.ownerAlias
        _channels.value = _channels.value.map {
            if (it.channelId == channelId) it.copy(ownerDeviceId = newOwnerDeviceId, ownerAlias = newOwnerAlias) else it
        }
        scope.launch {
            val sync = ChannelSyncPayload(
                channelId = ch.channelId,
                number = ch.number,
                name = ch.name,
                ownerDeviceId = newOwnerDeviceId,
                isPrivateProtected = ch.isPrivateProtected,
                memberIds = ch.memberIds.toList(),
                keyEpoch = ch.keyEpoch,
                action = "TRANSFER_OWNER",
                ownerAlias = newOwnerAlias
            )
            broadcastFrameToAuthenticated(EchoProtocol.PacketType.CHANNEL_SYNC, ControlCodec.encode(sync))
        }
    }

    fun removeMemberFromOwnedChannel(channelId: String, memberDeviceId: String) {
        val localId = _localDeviceId.value
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        if (ch.ownerDeviceId != localId || memberDeviceId == localId || !ch.memberIds.contains(memberDeviceId)) return
        val updatedMembers = ch.memberIds - memberDeviceId
        val nextEpoch = if (ch.isPrivateProtected) ch.keyEpoch + 1 else ch.keyEpoch
        if (ch.isPrivateProtected) {
            crypto.createOrRotateChannelKey(channelId, nextEpoch)
        }
        _channels.value = _channels.value.map {
            if (it.channelId == channelId) it.copy(memberIds = updatedMembers, keyEpoch = nextEpoch) else it
        }
        scope.launch {
            val sync = ChannelSyncPayload(
                channelId = ch.channelId,
                number = ch.number,
                name = ch.name,
                ownerDeviceId = ch.ownerDeviceId,
                isPrivateProtected = ch.isPrivateProtected,
                memberIds = updatedMembers.toList(),
                keyEpoch = nextEpoch,
                action = "MEMBER_REMOVED",
                ownerAlias = ch.ownerAlias.ifBlank { _settings.value.deviceAlias }
            )
            val rawSync = ControlCodec.encode(sync)
            val sent = broadcastFrameToAuthenticated(EchoProtocol.PacketType.CHANNEL_SYNC, rawSync)
            if (sent == 0 || hasRelayedOrRemotePeers()) {
                sendViaMesh(null, ch.channelId, EchoProtocol.PacketType.CHANNEL_SYNC, rawSync)
            }
            if (ch.isPrivateProtected) {
                updatedMembers.filter { it != localId }.forEach { remainingId ->
                    invitePeerToProtectedChannel(channelId, remainingId)
                }
            }
        }
    }

    fun joinChannel(channelId: String) {
        val localId = _localDeviceId.value
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        if (ch.isPrivateProtected && ch.ownerDeviceId != localId && !crypto.hasChannelKey(channelId)) {
            requestJoinChannel(channelId)
            return
        }
        val updatedMembers = ch.memberIds + localId
        _channels.value = _channels.value.map {
            if (it.channelId == channelId) it.copy(memberIds = updatedMembers) else it
        }
        _pendingOutgoingJoinChannelIds.value = _pendingOutgoingJoinChannelIds.value - channelId
        _activeChannelId.value = channelId
        refreshAdvertisedBeacon()
        scope.launch {
            val sync = ChannelSyncPayload(
                channelId = ch.channelId,
                number = ch.number,
                name = ch.name,
                ownerDeviceId = ch.ownerDeviceId,
                isPrivateProtected = ch.isPrivateProtected,
                memberIds = updatedMembers.toList(),
                keyEpoch = ch.keyEpoch,
                action = "JOIN",
                ownerAlias = ch.ownerAlias
            )
            broadcastFrameToAuthenticated(EchoProtocol.PacketType.CHANNEL_SYNC, ControlCodec.encode(sync))
        }
    }

    fun requestJoinChannel(channelId: String) {
        val localId = _localDeviceId.value
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        if (isChannelJoined(ch, localId)) {
            selectChannel(channelId)
            return
        }
        if (!ch.isPrivateProtected || crypto.hasChannelKey(channelId)) {
            joinChannel(channelId)
            return
        }
        _pendingOutgoingJoinChannelIds.value = _pendingOutgoingJoinChannelIds.value + channelId
        val req = ChannelJoinRequestPayload(
            channelId = ch.channelId,
            channelName = ch.name,
            requesterDeviceId = localId,
            requesterAlias = _settings.value.deviceAlias,
            timestampMs = System.currentTimeMillis()
        )
        scope.launch {
            val ok = sendControlToPeerOrMesh(
                peerDeviceId = ch.ownerDeviceId,
                channelId = ch.channelId,
                type = EchoProtocol.PacketType.CHANNEL_JOIN_REQUEST,
                payload = ControlCodec.encode(req)
            )
            if (!ok) {
                _pendingOutgoingJoinChannelIds.value = _pendingOutgoingJoinChannelIds.value - channelId
                _statusBanner.value = "Host for ${ch.name} unreachable"
            } else {
                _statusBanner.value = "Join request sent for ${ch.name}"
            }
        }
    }

    fun approveChannelJoinRequest(requestId: String) {
        val req = _incomingJoinRequests.value.firstOrNull { it.requestId == requestId } ?: return
        _incomingJoinRequests.value = _incomingJoinRequests.value.filterNot { it.requestId == requestId }
        val ch = _channels.value.firstOrNull { it.channelId == req.channelId } ?: return
        val localId = _localDeviceId.value
        if (ch.ownerDeviceId != localId) return

        val chKey = crypto.getChannelKey(ch.channelId)
            ?: crypto.createOrRotateChannelKey(ch.channelId, ch.keyEpoch)
        val updatedMembers = ch.memberIds + req.requesterDeviceId
        _channels.value = _channels.value.map {
            if (it.channelId == ch.channelId) {
                it.copy(memberIds = updatedMembers, securityStatus = ChannelSecurityStatus.E2EE_PROTECTED)
            } else it
        }

        scope.launch {
            val aad = "$localId|${req.requesterDeviceId}|chkey|${ch.channelId}|${chKey.epoch}".toByteArray(StandardCharsets.UTF_8)
            val box = crypto.encryptForPeer(req.requesterDeviceId, chKey.keyBytes, aad).getOrNull()
            if (box != null) {
                val dist = ChannelKeyDistPayload(
                    channelId = ch.channelId,
                    keyEpoch = chKey.epoch,
                    peerSessionEpoch = box.keyEpoch,
                    encryptedChannelKeyBase64 = Base64.encodeToString(box.ciphertext, Base64.NO_WRAP),
                    nonceBase64 = Base64.encodeToString(box.nonce, Base64.NO_WRAP),
                    senderDeviceId = localId,
                    counter = box.counter
                )
                sendControlToPeerOrMesh(
                    peerDeviceId = req.requesterDeviceId,
                    channelId = ch.channelId,
                    type = EchoProtocol.PacketType.CHANNEL_KEY_DIST,
                    payload = ControlCodec.encode(dist)
                )
            }
            val decision = ChannelJoinDecisionPayload(
                channelId = ch.channelId,
                channelName = ch.name,
                ownerDeviceId = localId,
                ownerAlias = _settings.value.deviceAlias,
                requesterDeviceId = req.requesterDeviceId,
                approved = true
            )
            sendControlToPeerOrMesh(
                peerDeviceId = req.requesterDeviceId,
                channelId = ch.channelId,
                type = EchoProtocol.PacketType.CHANNEL_JOIN_DECISION,
                payload = ControlCodec.encode(decision)
            )
            val sync = ChannelSyncPayload(
                channelId = ch.channelId,
                number = ch.number,
                name = ch.name,
                ownerDeviceId = ch.ownerDeviceId,
                isPrivateProtected = ch.isPrivateProtected,
                memberIds = updatedMembers.toList(),
                keyEpoch = ch.keyEpoch,
                action = "MEMBER_APPROVED",
                ownerAlias = _settings.value.deviceAlias
            )
            broadcastFrameToAuthenticated(EchoProtocol.PacketType.CHANNEL_SYNC, ControlCodec.encode(sync))
            _statusBanner.value = "Approved ${req.requesterAlias} for ${ch.name}"
        }
    }

    fun rejectChannelJoinRequest(requestId: String) {
        val req = _incomingJoinRequests.value.firstOrNull { it.requestId == requestId } ?: return
        _incomingJoinRequests.value = _incomingJoinRequests.value.filterNot { it.requestId == requestId }
        val decision = ChannelJoinDecisionPayload(
            channelId = req.channelId,
            channelName = req.channelName,
            ownerDeviceId = _localDeviceId.value,
            ownerAlias = _settings.value.deviceAlias,
            requesterDeviceId = req.requesterDeviceId,
            approved = false,
            reason = "Declined by channel host"
        )
        scope.launch {
            sendControlToPeerOrMesh(
                peerDeviceId = req.requesterDeviceId,
                channelId = req.channelId,
                type = EchoProtocol.PacketType.CHANNEL_JOIN_DECISION,
                payload = ControlCodec.encode(decision)
            )
        }
    }

    fun connectAndJoinBeaconChannel(endpointId: String, advertisedChannelName: String) {
        val peer = _peers.value.firstOrNull { it.endpointId == endpointId } ?: return
        pendingBeaconJoinByPeerAlias[peer.alias] = advertisedChannelName
        if (peer.authState == PeerAuthState.AUTHENTICATED) {
            val match = _channels.value.firstOrNull {
                !isPresetChannelId(it.channelId) &&
                    it.type == ChannelType.GROUP &&
                    it.name.equals(advertisedChannelName, ignoreCase = true)
            }
            if (match != null) {
                pendingBeaconJoinByPeerAlias.remove(peer.alias)
                if (match.isPrivateProtected && !crypto.hasChannelKey(match.channelId)) {
                    requestJoinChannel(match.channelId)
                } else {
                    joinChannel(match.channelId)
                }
            }
        } else {
            connectToPeer(endpointId)
        }
    }

    fun leaveChannel(channelId: String) {
        if (isPresetChannelId(channelId)) return
        val localId = _localDeviceId.value
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        crypto.removeChannelKey(channelId)
        _channels.value = _channels.value.filterNot { it.channelId == channelId }
        clearChannelMessages(channelId)
        if (_activeChannelId.value == channelId) {
            _activeChannelId.value = DEFAULT_CHANNEL_ID
        }
        refreshAdvertisedBeacon()
        scope.launch {
            val sync = ChannelSyncPayload(
                channelId = ch.channelId,
                number = ch.number,
                name = ch.name,
                ownerDeviceId = ch.ownerDeviceId,
                isPrivateProtected = ch.isPrivateProtected,
                memberIds = (ch.memberIds - localId).toList(),
                keyEpoch = ch.keyEpoch,
                action = "LEAVE",
                ownerAlias = ch.ownerAlias
            )
            broadcastFrameToAuthenticated(EchoProtocol.PacketType.CHANNEL_SYNC, ControlCodec.encode(sync))
        }
    }

    fun invitePeerToProtectedChannel(channelId: String, peerDeviceId: String) {
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        if (!ch.isPrivateProtected) return
        val chKey = crypto.getChannelKey(channelId) ?: return
        val localId = _localDeviceId.value

        scope.launch {
            val aad = "$localId|$peerDeviceId|chkey|$channelId|${chKey.epoch}".toByteArray(StandardCharsets.UTF_8)
            val box = crypto.encryptForPeer(peerDeviceId, chKey.keyBytes, aad).getOrNull() ?: return@launch
            val dist = ChannelKeyDistPayload(
                channelId = channelId,
                keyEpoch = chKey.epoch,
                peerSessionEpoch = box.keyEpoch,
                encryptedChannelKeyBase64 = Base64.encodeToString(box.ciphertext, Base64.NO_WRAP),
                nonceBase64 = Base64.encodeToString(box.nonce, Base64.NO_WRAP),
                senderDeviceId = localId,
                counter = box.counter
            )
            sendControlToPeer(peerDeviceId, EchoProtocol.PacketType.CHANNEL_KEY_DIST, ControlCodec.encode(dist))
            val updatedMembers = ch.memberIds + peerDeviceId
            _channels.value = _channels.value.map {
                if (it.channelId == channelId) it.copy(memberIds = updatedMembers) else it
            }
        }
    }

    fun createChannelInviteUri(channelId: String): String? {
        val ch = _channels.value.firstOrNull { it.channelId == channelId } ?: return null
        val keyB64 = if (ch.isPrivateProtected) {
            crypto.getChannelKey(channelId)?.keyBytes?.let {
                Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP)
            }
        } else null
        return QrCodeGenerator.buildChannelInviteUri(
            channelId = ch.channelId,
            channelNumber = ch.number,
            channelName = ch.name,
            ownerDeviceId = ch.ownerDeviceId,
            isPrivateProtected = ch.isPrivateProtected,
            inviteSecretBase64 = keyB64
        )
    }

    fun joinChannelFromInviteUri(rawUri: String): Boolean {
        val parsed = QrCodeGenerator.parseChannelInviteUri(rawUri) ?: return false
        val localId = _localDeviceId.value
        var secStatus = ChannelSecurityStatus.OPEN_UNENCRYPTED
        if (parsed.isPrivateProtected && !parsed.inviteSecretBase64.isNullOrBlank()) {
            val keyBytes = runCatching {
                Base64.decode(parsed.inviteSecretBase64, Base64.URL_SAFE or Base64.NO_WRAP)
            }.getOrNull()
            if (keyBytes != null && keyBytes.size == 32) {
                crypto.installChannelKey(parsed.channelId, 1, keyBytes)
                secStatus = ChannelSecurityStatus.E2EE_PROTECTED
            }
        }
        val existing = _channels.value.firstOrNull { it.channelId == parsed.channelId }
        if (existing == null) {
            _channels.value = _channels.value + Channel(
                channelId = parsed.channelId,
                number = parsed.channelNumber,
                name = parsed.channelName,
                type = ChannelType.GROUP,
                ownerDeviceId = parsed.ownerDeviceId,
                isPrivateProtected = parsed.isPrivateProtected,
                securityStatus = secStatus,
                memberIds = setOf(parsed.ownerDeviceId, localId).filter { it.isNotBlank() }.toSet()
            )
        }
        joinChannel(parsed.channelId)
        return true
    }

    fun openPrivateChannel(peerDeviceId: String, selectImmediately: Boolean = true): Channel? {
        val peer = _peers.value.firstOrNull { it.deviceId == peerDeviceId } ?: return null
        val localId = _localDeviceId.value
        val chId = privateChannelId(localId, peerDeviceId)
        val existing = _channels.value.firstOrNull { it.channelId == chId }
        if (existing != null) {
            if (selectImmediately) selectChannel(chId)
            return existing
        }
        val ch = Channel(
            channelId = chId,
            number = 900 + (_channels.value.count { it.type == ChannelType.PRIVATE } + 1),
            name = "DM: ${peer.alias}",
            type = ChannelType.PRIVATE,
            ownerDeviceId = localId,
            isPrivateProtected = true,
            securityStatus = ChannelSecurityStatus.E2EE_DIRECT,
            memberIds = setOf(localId, peerDeviceId)
        )
        _channels.value = _channels.value + ch
        if (selectImmediately) selectChannel(chId)
        return ch
    }

    fun sendTextMessage(channelId: String, content: String) {
        val clean = content.trim()
        if (clean.isBlank()) return
        val channel = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        val localId = _localDeviceId.value
        val localAlias = _settings.value.deviceAlias
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()

        val msg = ChatMessage(
            messageId = msgId,
            channelId = channelId,
            senderDeviceId = localId,
            senderAlias = localAlias,
            recipientDeviceId = if (channel.type == ChannelType.PRIVATE) {
                channel.memberIds.firstOrNull { it != localId }
            } else null,
            content = clean,
            timestampMs = now,
            isOutgoing = true,
            isEncrypted = channel.securityStatus.isEncrypted,
            deliveryStatus = MessageDeliveryStatus.SENDING
        )
        appendMessage(msg)
        dispatchTextMessage(channel, msg)
    }

    fun retryMessage(messageId: String) {
        val all = _messagesByChannel.value
        for ((chId, list) in all) {
            val target = list.firstOrNull { it.messageId == messageId } ?: continue
            val channel = _channels.value.firstOrNull { it.channelId == chId } ?: return
            updateMessageStatus(chId, messageId, MessageDeliveryStatus.SENDING)
            dispatchTextMessage(channel, target)
            return
        }
    }

    fun clearChannelMessages(channelId: String) {
        _messagesByChannel.value = _messagesByChannel.value - channelId
    }

    private fun dispatchTextMessage(channel: Channel, msg: ChatMessage) {
        scope.launch {
            val plain = PlainTextPayload(
                messageId = msg.messageId,
                channelId = channel.channelId,
                senderDeviceId = msg.senderDeviceId,
                senderAlias = msg.senderAlias,
                recipientDeviceId = msg.recipientDeviceId,
                content = msg.content,
                timestampMs = msg.timestampMs
            )
            val plainBytes = ControlCodec.encode(plain)

            val sent = if (channel.type == ChannelType.PRIVATE) {
                val targetId = msg.recipientDeviceId ?: return@launch
                val aad = "${msg.senderDeviceId}|${channel.channelId}|${msg.messageId}".toByteArray(StandardCharsets.UTF_8)
                val box = crypto.encryptForPeer(targetId, plainBytes, aad).getOrNull()
                if (box == null) {
                    updateMessageStatus(channel.channelId, msg.messageId, MessageDeliveryStatus.FAILED)
                    return@launch
                }
                val env = EncryptedEnvelopePayload(
                    messageId = msg.messageId,
                    channelId = channel.channelId,
                    senderDeviceId = msg.senderDeviceId,
                    recipientDeviceId = targetId,
                    keyEpoch = box.keyEpoch,
                    counter = box.counter,
                    nonceBase64 = Base64.encodeToString(box.nonce, Base64.NO_WRAP),
                    ciphertextBase64 = Base64.encodeToString(box.ciphertext, Base64.NO_WRAP),
                    isEncrypted = true
                )
                val envBytes = ControlCodec.encode(env)
                val directOk = sendControlToPeer(targetId, EchoProtocol.PacketType.TEXT_MESSAGE, envBytes)
                if (!directOk) {
                    sendViaMesh(targetId, channel.channelId, EchoProtocol.PacketType.TEXT_MESSAGE, envBytes)
                } else true
            } else if (channel.isPrivateProtected) {
                if (!crypto.hasChannelKey(channel.channelId)) {
                    updateMessageStatus(channel.channelId, msg.messageId, MessageDeliveryStatus.FAILED)
                    return@launch
                }
                val aad = "${msg.senderDeviceId}|${channel.channelId}|${msg.messageId}".toByteArray(StandardCharsets.UTF_8)
                val box = crypto.encryptForChannel(channel.channelId, msg.senderDeviceId, plainBytes, aad).getOrNull()
                if (box == null) {
                    updateMessageStatus(channel.channelId, msg.messageId, MessageDeliveryStatus.FAILED)
                    return@launch
                }
                val env = EncryptedEnvelopePayload(
                    messageId = msg.messageId,
                    channelId = channel.channelId,
                    senderDeviceId = msg.senderDeviceId,
                    keyEpoch = box.keyEpoch,
                    counter = box.counter,
                    nonceBase64 = Base64.encodeToString(box.nonce, Base64.NO_WRAP),
                    ciphertextBase64 = Base64.encodeToString(box.ciphertext, Base64.NO_WRAP),
                    isEncrypted = true
                )
                val envBytes = ControlCodec.encode(env)
                val count = broadcastFrameToChannelPeers(channel, EchoProtocol.PacketType.TEXT_MESSAGE, envBytes)
                val meshOk = if (count == 0 || hasRelayedOrRemotePeers()) {
                    sendViaMesh(null, channel.channelId, EchoProtocol.PacketType.TEXT_MESSAGE, envBytes)
                } else false
                count > 0 || meshOk
            } else {
                val env = EncryptedEnvelopePayload(
                    messageId = msg.messageId,
                    channelId = channel.channelId,
                    senderDeviceId = msg.senderDeviceId,
                    keyEpoch = 0,
                    counter = 0L,
                    nonceBase64 = "",
                    ciphertextBase64 = Base64.encodeToString(plainBytes, Base64.NO_WRAP),
                    isEncrypted = false
                )
                val envBytes = ControlCodec.encode(env)
                val count = broadcastFrameToChannelPeers(channel, EchoProtocol.PacketType.TEXT_MESSAGE, envBytes)
                val meshOk = if (count == 0 || hasRelayedOrRemotePeers()) {
                    sendViaMesh(null, channel.channelId, EchoProtocol.PacketType.TEXT_MESSAGE, envBytes)
                } else false
                count > 0 || meshOk
            }

            updateMessageStatus(
                channel.channelId,
                msg.messageId,
                if (sent) MessageDeliveryStatus.SENT_TO_TRANSPORT else MessageDeliveryStatus.FAILED
            )
        }
    }

    // --- Emergency SOS ---

    fun triggerSosAlert(): SosAlert {
        val localId = _localDeviceId.value
        val alias = _settings.value.deviceAlias
        val cachedCoords = sosLocationProvider.getLastKnownCoordinatesIfConsented(_settings.value.sosIncludeLocation)
        val alertId = "sos-${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()

        val alert = SosAlert(
            alertId = alertId,
            senderDeviceId = localId,
            senderAlias = alias,
            timestampMs = now,
            latitude = cachedCoords?.latitude,
            longitude = cachedCoords?.longitude,
            accuracyMeters = cachedCoords?.accuracyMeters,
            isLocalOrigin = true
        )
        _sosAlerts.value = listOf(alert) + _sosAlerts.value

        scope.launch {
            val coords = sosLocationProvider.getFreshOrCachedCoordinatesIfConsented(_settings.value.sosIncludeLocation)
                ?: cachedCoords
            if (coords != null && (coords.latitude != cachedCoords?.latitude || coords.longitude != cachedCoords.longitude)) {
                _sosAlerts.value = _sosAlerts.value.map {
                    if (it.alertId == alertId) {
                        it.copy(
                            latitude = coords.latitude,
                            longitude = coords.longitude,
                            accuracyMeters = coords.accuracyMeters
                        )
                    } else it
                }
            }
            val payload = SosAlertPayload(
                alertId = alertId,
                senderDeviceId = localId,
                senderAlias = alias,
                timestampMs = now,
                latitude = coords?.latitude,
                longitude = coords?.longitude,
                accuracyMeters = coords?.accuracyMeters
            )
            val bytes = ControlCodec.encode(payload)
            val sent = broadcastFrameToAuthenticated(EchoProtocol.PacketType.SOS_ALERT, bytes)
            if (sent == 0 || hasRelayedOrRemotePeers()) {
                sendViaMesh(null, null, EchoProtocol.PacketType.SOS_ALERT, bytes)
            }
            logger.log("SOS", "Broadcast local SOS alert $alertId")
        }
        return alert
    }

    fun acknowledgeSosAlert(alertId: String) {
        val localId = _localDeviceId.value
        val alias = _settings.value.deviceAlias
        _sosAlerts.value = _sosAlerts.value.map {
            if (it.alertId == alertId) {
                it.copy(acknowledgedByAliases = it.acknowledgedByAliases + (localId to alias))
            } else it
        }
        scope.launch {
            val ack = SosAckPayload(
                alertId = alertId,
                ackDeviceId = localId,
                ackAlias = alias,
                timestampMs = System.currentTimeMillis()
            )
            val bytes = ControlCodec.encode(ack)
            val sent = broadcastFrameToAuthenticated(EchoProtocol.PacketType.SOS_ACK, bytes)
            if (sent == 0 || hasRelayedOrRemotePeers()) {
                sendViaMesh(null, null, EchoProtocol.PacketType.SOS_ACK, bytes)
            }
        }
    }

    fun cancelSosAlert(alertId: String) {
        val localId = _localDeviceId.value
        _sosAlerts.value = _sosAlerts.value.map {
            if (it.alertId == alertId && it.senderDeviceId == localId) {
                it.copy(isCancelled = true)
            } else it
        }
        scope.launch {
            val cancel = SosCancelPayload(
                alertId = alertId,
                senderDeviceId = localId,
                timestampMs = System.currentTimeMillis()
            )
            val bytes = ControlCodec.encode(cancel)
            broadcastFrameToAuthenticated(EchoProtocol.PacketType.SOS_CANCEL, bytes)
            sendViaMesh(null, null, EchoProtocol.PacketType.SOS_CANCEL, bytes)
        }
    }

    suspend fun resetAllLocalData() {
        stopSession()
        crypto.resetAllKeys()
        preferences.clearTrustedPeers()
        val freshId = preferences.resetAll()
        _localDeviceId.value = freshId
        _sosAlerts.value = emptyList()
        _channels.value = emptyList()
        ensureDefaultChannel(freshId)
        _activeChannelId.value = DEFAULT_CHANNEL_ID
        logger.clear()
    }

    fun buildTransportHealthSnapshot(): TransportHealthSnapshot {
        val directCount = _peers.value.count { it.authState == PeerAuthState.AUTHENTICATED && it.isDirect }
        val totalReachable = (meshRouter.routes.value.keys +
            _peers.value.filter { it.authState == PeerAuthState.AUTHENTICATED }.map { it.deviceId }).toSet().size
        val latencies = _peers.value.mapNotNull { it.measuredLatencyMs }
        val avgLat = if (latencies.isNotEmpty()) latencies.average().toLong() else null
        return transportManager.buildHealthSnapshot(
            directPeerCount = directCount,
            reachablePeerCount = totalReachable,
            avgLatencyMs = avgLat,
            minLatencyMs = latencies.minOrNull(),
            maxLatencyMs = latencies.maxOrNull()
        )
    }

    // --- Transport Event Processing ---

    private suspend fun handleTransportEvent(event: TransportEvent) {
        when (event) {
            is TransportEvent.EndpointDiscovered -> {
                val ep = event.endpoint
                val beacon = ChannelBeaconCodec.decode(ep.advertisedName)
                if (blockedDeviceIds.value.contains(ep.endpointId) || isAliasBlocked(beacon.peerAlias)) {
                    return
                }
                val rejectedAt = rejectedAliases[beacon.peerAlias]
                val recentlyRejected = rejectedAt != null && (System.currentTimeMillis() - rejectedAt) < 30_000L
                val existing = _peers.value.firstOrNull { it.endpointId == ep.endpointId }
                if (existing == null) {
                    if (recentlyRejected) return
                    // Remove stale disconnected/rejected duplicates with the same advertised alias on rediscovery
                    val cleaned = _peers.value.filterNot {
                        it.alias == beacon.peerAlias &&
                            (it.authState == PeerAuthState.DISCONNECTED || it.authState == PeerAuthState.REJECTED)
                    }
                    _peers.value = cleaned + PeerDevice(
                        deviceId = ep.endpointId,
                        alias = beacon.peerAlias,
                        endpointId = ep.endpointId,
                        transportType = ep.transportType,
                        authState = PeerAuthState.DISCOVERED,
                        rssiOrQuality = ep.rssi,
                        advertisedChannelName = beacon.advertisedChannelName,
                        advertisedChannelPrivate = beacon.isPrivateProtected
                    )
                } else {
                    val nextAuth = if ((existing.authState == PeerAuthState.DISCONNECTED ||
                            existing.authState == PeerAuthState.REJECTED) && !recentlyRejected
                    ) {
                        PeerAuthState.DISCOVERED
                    } else {
                        existing.authState
                    }
                    val metadataUnchanged = existing.authState == PeerAuthState.AUTHENTICATED &&
                        nextAuth == PeerAuthState.AUTHENTICATED &&
                        existing.alias == beacon.peerAlias &&
                        existing.transportType == ep.transportType &&
                        existing.advertisedChannelName == beacon.advertisedChannelName &&
                        existing.advertisedChannelPrivate == beacon.isPrivateProtected
                    if (!metadataUnchanged) {
                        upsertPeer(
                            existing.copy(
                                alias = beacon.peerAlias,
                                transportType = ep.transportType,
                                authState = nextAuth,
                                verificationCode = if (nextAuth == PeerAuthState.DISCOVERED) null else existing.verificationCode,
                                rssiOrQuality = ep.rssi,
                                lastSeenEpochMs = System.currentTimeMillis(),
                                advertisedChannelName = beacon.advertisedChannelName,
                                advertisedChannelPrivate = beacon.isPrivateProtected
                            )
                        )
                    }
                }

                // Auto-reconnect to previously trusted squad radios (staggered to avoid simultaneous collisions)
                val isKnownTrusted = _settings.value.autoTrustKnownPeers &&
                    trustedPeers.value.values.any { it.alias == beacon.peerAlias }
                val shouldAutoConnect = isKnownTrusted &&
                    _sessionActive.value &&
                    !recentlyRejected &&
                    !manuallyDisconnectedAliases.contains(beacon.peerAlias) &&
                    _peers.value.none {
                        it.alias == beacon.peerAlias &&
                            (it.authState == PeerAuthState.CONNECTING ||
                                it.authState == PeerAuthState.AWAITING_VERIFICATION ||
                                it.authState == PeerAuthState.AUTHENTICATED)
                    }
                if (shouldAutoConnect) {
                    val now = System.currentTimeMillis()
                    val lastAttempt = lastAutoConnectByAlias[beacon.peerAlias] ?: 0L
                    if (now - lastAttempt >= 10_000L) {
                        lastAutoConnectByAlias[beacon.peerAlias] = now
                        val staggerMs = if (_settings.value.deviceAlias <= beacon.peerAlias) 250L else 2200L
                        scope.launch {
                            delay(staggerMs)
                            val stillDiscovered = _peers.value.any {
                                it.endpointId == ep.endpointId && it.authState == PeerAuthState.DISCOVERED
                            }
                            if (stillDiscovered && _sessionActive.value) {
                                logger.log("LINK", "Auto-reconnecting trusted radio ${beacon.peerAlias}")
                                connectToPeer(ep.endpointId)
                            }
                        }
                    }
                }
            }

            is TransportEvent.EndpointLost -> {
                pendingAcceptEndpoints.remove(event.endpointId)
                pendingAutoVerifiedNearby.remove(event.endpointId)
                _peers.value = _peers.value.filterNot {
                    it.endpointId == event.endpointId &&
                        (it.authState == PeerAuthState.DISCOVERED ||
                            it.authState == PeerAuthState.DISCONNECTED ||
                            it.authState == PeerAuthState.AWAITING_VERIFICATION)
                }
                refreshIdleRadioState()
            }

            is TransportEvent.ConnectionInitiated -> {
                val beacon = ChannelBeaconCodec.decode(event.endpointName)
                if (blockedDeviceIds.value.contains(event.endpointId) || isAliasBlocked(beacon.peerAlias)) {
                    transportManager.rejectConnection(event.endpointId)
                    return
                }
                val knownByAlias = _settings.value.autoTrustKnownPeers &&
                    trustedPeers.value.values.any { it.alias == beacon.peerAlias }
                if (knownByAlias && event.transportType == TransportType.NEARBY) {
                    // Temporarily accept Nearby socket so HELLO can verify pinned static X25519 key
                    pendingAutoVerifiedNearby.add(event.endpointId)
                    upsertPeer(
                        (_peers.value.firstOrNull { it.endpointId == event.endpointId } ?: PeerDevice(
                            deviceId = event.endpointId,
                            alias = beacon.peerAlias,
                            endpointId = event.endpointId,
                            transportType = event.transportType,
                            authState = PeerAuthState.CONNECTING
                        )).copy(
                            alias = beacon.peerAlias,
                            transportType = event.transportType,
                            authState = PeerAuthState.CONNECTING,
                            verificationCode = event.verificationDigits,
                            isIncomingConnection = event.isIncoming,
                            advertisedChannelName = beacon.advertisedChannelName ?: _peers.value.firstOrNull { it.endpointId == event.endpointId }?.advertisedChannelName,
                            advertisedChannelPrivate = beacon.advertisedChannelName?.let { beacon.isPrivateProtected }
                                ?: _peers.value.firstOrNull { it.endpointId == event.endpointId }?.advertisedChannelPrivate
                                ?: false
                        )
                    )
                    _statusBanner.value = "Verifying ${beacon.peerAlias} (peer may need to confirm if new)"
                    transportManager.acceptConnection(event.endpointId)
                } else {
                    pendingAcceptEndpoints.add(event.endpointId)
                    val existing = _peers.value.firstOrNull { it.endpointId == event.endpointId }
                    val updated = (existing ?: PeerDevice(
                        deviceId = event.endpointId,
                        alias = beacon.peerAlias,
                        endpointId = event.endpointId,
                        transportType = event.transportType,
                        authState = PeerAuthState.AWAITING_VERIFICATION
                    )).copy(
                        alias = beacon.peerAlias,
                        transportType = event.transportType,
                        authState = PeerAuthState.AWAITING_VERIFICATION,
                        verificationCode = event.verificationDigits,
                        isIncomingConnection = event.isIncoming,
                        advertisedChannelName = beacon.advertisedChannelName ?: existing?.advertisedChannelName,
                        advertisedChannelPrivate = if (beacon.advertisedChannelName != null) beacon.isPrivateProtected else (existing?.advertisedChannelPrivate ?: false)
                    )
                    upsertPeer(updated)
                    _statusBanner.value = "Pairing request from ${beacon.peerAlias} (code ${event.verificationDigits ?: "----"})"
                    audioEngine.playNotificationTone(
                        EchoAudioEngine.EchoTone.PTT_GRANT,
                        _settings.value.notificationSoundsEnabled
                    )
                }
            }

            is TransportEvent.ConnectionEstablished -> {
                pendingAcceptEndpoints.remove(event.endpointId)
                sendHelloToEndpoint(event.endpointId)
            }

            is TransportEvent.ConnectionFailed -> {
                pendingAcceptEndpoints.remove(event.endpointId)
                pendingAutoVerifiedNearby.remove(event.endpointId)
                pendingEphemeralKeys.remove(event.endpointId)
                updatePeerState(event.endpointId, PeerAuthState.DISCONNECTED)
                _statusBanner.value = "Connection failed: ${event.reason}"
                refreshIdleRadioState()
            }

            is TransportEvent.Disconnected -> {
                handleEndpointDisconnected(event.endpointId, event.reason)
            }

            is TransportEvent.PayloadReceived -> {
                handleIncomingBytes(event.endpointId, event.data)
            }

            is TransportEvent.TransportError -> {
                logger.log("TRANSPORT", event.message, isError = true)
                _statusBanner.value = event.message
                val currentActive = transportManager.activeTransport.value
                val stillHealthy = currentActive?.state?.value == com.echo.offlinecommunications.core.transport.TransportState.ACTIVE
                val isHotspotHostDrop = event.message.contains(
                    com.echo.offlinecommunications.core.transport.LocalHotspotTransport.HOST_DROPPED_PREFIX,
                    ignoreCase = true
                )
                if (event.recoverable && _sessionActive.value && (!stillHealthy || isHotspotHostDrop)) {
                    val res = transportManager.attemptFallbackIfNeeded(event.message)
                    if (res?.isSuccess == true) {
                        val fallbackType = res.getOrThrow()
                        preferences.updateSettings { it.copy(transportMode = fallbackTransportMode(fallbackType)) }
                        refreshIdleRadioState()
                        _statusBanner.value = "Hotspot host lost — switched to ${fallbackType.displayName}"
                    }
                }
            }
        }
    }

    private fun fallbackTransportMode(type: TransportType): TransportSelectionMode = when (type) {
        TransportType.NEARBY -> TransportSelectionMode.NEARBY_ONLY
        TransportType.WIFI_DIRECT -> TransportSelectionMode.WIFI_DIRECT_ONLY
        TransportType.BLUETOOTH -> TransportSelectionMode.BLUETOOTH_ONLY
        TransportType.LOCAL_HOTSPOT -> TransportSelectionMode.LOCAL_HOTSPOT_ONLY
    }

    private suspend fun sendHelloToEndpoint(endpointId: String) {
        if (isRelayedEndpointId(endpointId)) {
            sendHelloViaMesh(endpointId.removePrefix(RELAYED_ENDPOINT_PREFIX))
            return
        }
        val frame = buildHelloFrame(endpointId)
        transportManager.sendPayload(endpointId, frame)
    }

    private suspend fun sendHelloViaMesh(targetDeviceId: String) {
        if (targetDeviceId == _localDeviceId.value || blockedDeviceIds.value.contains(targetDeviceId)) return
        val virtualEp = relayedEndpointId(targetDeviceId)
        meshHelloSentTo.add(targetDeviceId)
        val identity = crypto.getOrCreateIdentity()
        val (_, ephPub) = pendingEphemeralKeys.getOrPut(virtualEp) { crypto.generateEphemeralKeyPair() }
        val hello = HelloPayload(
            deviceId = _localDeviceId.value,
            alias = _settings.value.deviceAlias,
            publicKeyBase64 = identity.publicKeyBase64,
            ephemeralPublicKeyBase64 = Base64.encodeToString(ephPub, Base64.NO_WRAP),
            supportedCodecs = listOf(
                AudioCodecType.OPUS_16K.wireName,
                AudioCodecType.OPUS_48K.wireName,
                AudioCodecType.PCM_16K.wireName
            ),
            isRelayOptIn = _settings.value.meshRelayEnabled || isStarHotspotHost(),
            supportedTransports = listOfNotNull(transportManager.activeTransport.value?.transportType?.shortCode)
        )
        sendViaMesh(targetDeviceId, null, EchoProtocol.PacketType.HELLO, ControlCodec.encode(hello))
    }

    private suspend fun buildHelloFrame(endpointKey: String): ByteArray {
        val identity = crypto.getOrCreateIdentity()
        val (_, ephPub) = pendingEphemeralKeys.getOrPut(endpointKey) { crypto.generateEphemeralKeyPair() }
        val hello = HelloPayload(
            deviceId = _localDeviceId.value,
            alias = _settings.value.deviceAlias,
            publicKeyBase64 = identity.publicKeyBase64,
            ephemeralPublicKeyBase64 = Base64.encodeToString(ephPub, Base64.NO_WRAP),
            supportedCodecs = listOf(
                AudioCodecType.OPUS_16K.wireName,
                AudioCodecType.OPUS_48K.wireName,
                AudioCodecType.PCM_16K.wireName
            ),
            isRelayOptIn = _settings.value.meshRelayEnabled || isStarHotspotHost(),
            supportedTransports = listOfNotNull(transportManager.activeTransport.value?.transportType?.shortCode)
        )
        return EchoProtocol.encodeFrame(EchoProtocol.PacketType.HELLO, ControlCodec.encode(hello))
    }

    private suspend fun handleIncomingBytes(endpointId: String, rawBytes: ByteArray) {
        val frame = EchoProtocol.decodeFrame(rawBytes).getOrElse { ex ->
            logger.log("PROTO", "Dropped malformed frame from $endpointId: ${ex.message}", isError = true)
            return
        }
        dispatchDecodedFrame(endpointId, frame.type, frame.payload, fromMesh = false, hopCount = 0)
    }

    private suspend fun dispatchDecodedFrame(
        endpointId: String,
        type: EchoProtocol.PacketType,
        payload: ByteArray,
        fromMesh: Boolean,
        hopCount: Int
    ) {
        when (type) {
            EchoProtocol.PacketType.HELLO -> {
                val hello = ControlCodec.decode<HelloPayload>(payload).getOrNull() ?: return
                if (hello.deviceId == _localDeviceId.value) return
                if (blockedDeviceIds.value.contains(hello.deviceId)) {
                    if (!fromMesh) {
                        transportManager.disconnectEndpoint(endpointId)
                    }
                    return
                }
                val isDirectLink = !fromMesh
                val effectiveEndpointId = if (fromMesh) relayedEndpointId(hello.deviceId) else endpointId
                if (isDirectLink) {
                    endpointToDeviceId[endpointId] = hello.deviceId
                    deviceIdToEndpoint[hello.deviceId] = endpointId
                }
                peerCodecs[hello.deviceId] = hello.supportedCodecs

                val (ephPriv, ephPub) = pendingEphemeralKeys.getOrPut(effectiveEndpointId) {
                    crypto.generateEphemeralKeyPair()
                }
                val session = crypto.establishPeerSession(
                    localDeviceId = _localDeviceId.value,
                    peerDeviceId = hello.deviceId,
                    localEphemeralPriv = ephPriv,
                    localEphemeralPub = ephPub,
                    remoteStaticPubBase64 = hello.publicKeyBase64,
                    remoteEphemeralPubBase64 = hello.ephemeralPublicKeyBase64
                ).getOrNull() ?: return

                if (fromMesh && !meshHelloSentTo.contains(hello.deviceId)) {
                    sendHelloViaMesh(hello.deviceId)
                }

                val activeTransportType = transportManager.activeTransport.value?.transportType ?: TransportType.NEARBY
                // Remove any transport-layer MAC/placeholder entry in CONNECTING state for this peer
                _peers.value = _peers.value.filterNot {
                    it.transportType == activeTransportType &&
                        it.authState == PeerAuthState.CONNECTING &&
                        it.endpointId != effectiveEndpointId &&
                        (it.alias == hello.alias || activeTransportType == TransportType.WIFI_DIRECT)
                }
                val remotePubBytes = Base64.decode(hello.publicKeyBase64, Base64.NO_WRAP)
                val fingerprint = crypto.computeFingerprint(remotePubBytes)
                val pinnedRecord = trustedPeers.value[hello.deviceId]
                val keyMatchesPinned = _settings.value.autoTrustKnownPeers &&
                    pinnedRecord != null &&
                    pinnedRecord.publicKeyBase64 == hello.publicKeyBase64

                val existingPeer = _peers.value.firstOrNull {
                    it.endpointId == effectiveEndpointId || it.deviceId == hello.deviceId
                }
                val peerHopCount = if (isDirectLink) 1 else hopCount.coerceAtLeast(2)
                val wasAutoNearby = if (isDirectLink) pendingAutoVerifiedNearby.remove(endpointId) else false
                if (wasAutoNearby && !keyMatchesPinned) {
                    // Key mismatch or unknown deviceId claiming a trusted alias: require manual 4-digit check!
                    logger.log("SEC", "Pinned key check failed for ${hello.alias} — requiring manual verification", isError = true)
                    _statusBanner.value = "Security check: confirm 4-digit code for ${hello.alias}"
                    upsertPeer(
                        PeerDevice(
                            deviceId = hello.deviceId,
                            alias = hello.alias,
                            endpointId = effectiveEndpointId,
                            transportType = activeTransportType,
                            authState = PeerAuthState.AWAITING_VERIFICATION,
                            verificationCode = session.sasCode,
                            publicKeyBase64 = hello.publicKeyBase64,
                            keyFingerprint = fingerprint,
                            isRelayOptIn = hello.isRelayOptIn,
                            isDirect = isDirectLink,
                            hopCount = peerHopCount,
                            advertisedChannelName = existingPeer?.advertisedChannelName,
                            advertisedChannelPrivate = existingPeer?.advertisedChannelPrivate ?: false
                        )
                    )
                } else if ((isDirectLink && activeTransportType == TransportType.NEARBY) || keyMatchesPinned) {
                    // Either user verified Nearby digits before socket opened, or pinned X25519 key matched
                    sendAuthConfirm(effectiveEndpointId, hello.deviceId)
                    val peer = PeerDevice(
                        deviceId = hello.deviceId,
                        alias = hello.alias,
                        endpointId = effectiveEndpointId,
                        transportType = activeTransportType,
                        authState = PeerAuthState.AUTHENTICATED,
                        verificationCode = session.sasCode,
                        publicKeyBase64 = hello.publicKeyBase64,
                        keyFingerprint = fingerprint,
                        isRelayOptIn = hello.isRelayOptIn,
                        isDirect = isDirectLink,
                        hopCount = peerHopCount,
                        advertisedChannelName = existingPeer?.advertisedChannelName,
                        advertisedChannelPrivate = existingPeer?.advertisedChannelPrivate ?: false
                    )
                    upsertPeer(peer)
                    onPeerBecameAuthenticated(peer)
                } else {
                    // Require SAS verification on Wi-Fi Direct, Bluetooth, Local Hotspot, or relayed 2-hop peers
                    upsertPeer(
                        PeerDevice(
                            deviceId = hello.deviceId,
                            alias = hello.alias,
                            endpointId = effectiveEndpointId,
                            transportType = activeTransportType,
                            authState = PeerAuthState.AWAITING_VERIFICATION,
                            verificationCode = session.sasCode,
                            publicKeyBase64 = hello.publicKeyBase64,
                            keyFingerprint = fingerprint,
                            isRelayOptIn = hello.isRelayOptIn,
                            isDirect = isDirectLink,
                            hopCount = peerHopCount,
                            advertisedChannelName = existingPeer?.advertisedChannelName,
                            advertisedChannelPrivate = existingPeer?.advertisedChannelPrivate ?: false
                        )
                    )
                }
            }

            EchoProtocol.PacketType.AUTH_CONFIRM -> {
                val conf = ControlCodec.decode<AuthConfirmPayload>(payload).getOrNull() ?: return
                val boundId = if (!fromMesh) endpointToDeviceId[endpointId] else null
                if (boundId != null && boundId != conf.deviceId) return
                if (!crypto.verifyPeerAuthProof(conf.deviceId, _localDeviceId.value, conf.signatureProofBase64)) {
                    logger.log("SEC", "Rejected AUTH_CONFIRM with invalid proof from ${conf.deviceId}", isError = true)
                    return
                }
                if (conf.sasVerified) {
                    val effectiveEp = if (fromMesh) relayedEndpointId(conf.deviceId) else endpointId
                    promotePeerAuthenticated(effectiveEp, conf.deviceId)
                }
            }

            EchoProtocol.PacketType.KEY_ROTATE -> {
                val rot = ControlCodec.decode<KeyRotatePayload>(payload).getOrNull() ?: return
                val boundId = if (!fromMesh) endpointToDeviceId[endpointId] else null
                if (!isAuthorizedSender(rot.senderDeviceId) || (boundId != null && boundId != rot.senderDeviceId)) return
                if (rot.isAck) {
                    val pending = pendingKeyRotations.remove(rot.senderDeviceId) ?: return
                    crypto.rotatePeerSession(
                        localDeviceId = _localDeviceId.value,
                        peerDeviceId = rot.senderDeviceId,
                        newLocalEphPriv = pending.first,
                        newLocalEphPub = pending.second,
                        remoteNewEphPubBase64 = rot.newEphemeralPublicKeyBase64,
                        newEpoch = rot.newEpoch
                    )
                    logger.log("SEC", "Completed E2EE key rotation with ${rot.senderDeviceId} -> epoch ${rot.newEpoch}")
                } else {
                    val (newPriv, newPub) = crypto.generateEphemeralKeyPair()
                    val ackPayload = KeyRotatePayload(
                        senderDeviceId = _localDeviceId.value,
                        newEpoch = rot.newEpoch,
                        newEphemeralPublicKeyBase64 = Base64.encodeToString(newPub, Base64.NO_WRAP),
                        isAck = true
                    )
                    sendControlToPeer(rot.senderDeviceId, EchoProtocol.PacketType.KEY_ROTATE, ControlCodec.encode(ackPayload))
                    crypto.rotatePeerSession(
                        localDeviceId = _localDeviceId.value,
                        peerDeviceId = rot.senderDeviceId,
                        newLocalEphPriv = newPriv,
                        newLocalEphPub = newPub,
                        remoteNewEphPubBase64 = rot.newEphemeralPublicKeyBase64,
                        newEpoch = rot.newEpoch
                    )
                    logger.log("SEC", "Rotated E2EE session key with ${rot.senderDeviceId} -> epoch ${rot.newEpoch}")
                }
            }

            EchoProtocol.PacketType.PTT_REQUEST -> {
                val req = ControlCodec.decode<PttControlPayload>(payload).getOrNull() ?: return
                if (!isAuthorizedSender(req.speakerDeviceId)) return
                val res = floorController.handleRequest(
                    channelId = req.channelId,
                    coordinatorDeviceId = _localDeviceId.value,
                    requesterId = req.speakerDeviceId,
                    requesterAlias = req.speakerAlias,
                    requestedLeaseMs = req.leaseDurationMs
                )
                val typeToSend = if (res.speakerDeviceId == req.speakerDeviceId) {
                    EchoProtocol.PacketType.PTT_GRANT
                } else {
                    EchoProtocol.PacketType.PTT_BUSY
                }
                val ch = _channels.value.firstOrNull { it.channelId == req.channelId }
                broadcastFrameToChannelPeers(ch, typeToSend, ControlCodec.encode(res))
                if (typeToSend == EchoProtocol.PacketType.PTT_GRANT && req.channelId == _activeChannelId.value) {
                    updateChannelSpeaker(req.channelId, req.speakerDeviceId, req.speakerAlias)
                }
            }

            EchoProtocol.PacketType.PTT_GRANT -> {
                val grant = ControlCodec.decode<PttControlPayload>(payload).getOrNull() ?: return
                floorController.applyGrant(grant)
                lastRxAudioByChannel.remove(grant.channelId)
                if (!fromMesh) {
                    relayHotspotStarFrameIfHost(endpointId, type, payload)
                }
                if (grant.speakerDeviceId == _localDeviceId.value) {
                    pendingPttGrantDeferred.remove(grant.channelId)?.complete(true)
                } else if (grant.channelId == _activeChannelId.value) {
                    audioEngine.resetPlaybackJitter()
                    updateChannelSpeaker(grant.channelId, grant.speakerDeviceId, grant.speakerAlias)
                }
            }

            EchoProtocol.PacketType.PTT_BUSY -> {
                val busy = ControlCodec.decode<PttControlPayload>(payload).getOrNull() ?: return
                pendingPttGrantDeferred.remove(busy.channelId)?.complete(false)
            }

            EchoProtocol.PacketType.PTT_RELEASE -> {
                val rel = ControlCodec.decode<PttControlPayload>(payload).getOrNull() ?: return
                floorController.releaseSpeaker(rel.channelId, rel.speakerDeviceId)
                lastRxAudioByChannel.remove(rel.channelId)
                if (!fromMesh) {
                    relayHotspotStarFrameIfHost(endpointId, type, payload)
                }
                updateChannelSpeaker(rel.channelId, null, null)
                audioEngine.resetPlaybackJitter()
                if (_radioState.value == PttRadioState.RECEIVING) {
                    audioEngine.playNotificationTone(
                        EchoAudioEngine.EchoTone.RX_SQUELCH_TAIL,
                        _settings.value.notificationSoundsEnabled
                    )
                    refreshIdleRadioState()
                }
            }

            EchoProtocol.PacketType.AUDIO_FRAME -> {
                val pkt = EchoProtocol.decodeAudioPacket(payload).getOrNull() ?: return
                if (blockedDeviceIds.value.contains(pkt.senderId)) return
                val boundId = endpointToDeviceId[endpointId]
                if (!fromMesh && boundId != null && pkt.senderId != boundId) return
                if (!isAuthorizedSender(pkt.senderId) && !fromMesh) return

                if (!fromMesh && !pkt.channelId.startsWith("dm-") && !pkt.isEncrypted) {
                    relayHotspotStarFrameIfHost(endpointId, type, payload)
                }

                if (pkt.channelId.startsWith("dm-") && _channels.value.none { it.channelId == pkt.channelId }) {
                    openPrivateChannel(pkt.senderId, selectImmediately = false)
                }
                val channel = _channels.value.firstOrNull { it.channelId == pkt.channelId }
                val decodedAudio = decryptAudioIfNeeded(pkt, channel) ?: return

                if (pkt.channelId == _activeChannelId.value) {
                    val nowMs = System.currentTimeMillis()
                    val floorSpeaker = floorController.getFloor(pkt.channelId)?.takeIf { !it.isExpired(nowMs) }?.activeSpeakerId
                    val recentRx = lastRxAudioByChannel[pkt.channelId]
                    val conflictWithFloor = floorSpeaker != null && floorSpeaker != pkt.senderId
                    val conflictWithRecent = recentRx != null && recentRx.first != pkt.senderId && (nowMs - recentRx.second) < 550L
                    if (conflictWithFloor || conflictWithRecent) {
                        return
                    }
                    lastRxAudioByChannel[pkt.channelId] = pkt.senderId to nowMs
                    if (_radioState.value != PttRadioState.TRANSMITTING) {
                        _radioState.value = PttRadioState.RECEIVING
                        val alias = _peers.value.firstOrNull { it.deviceId == pkt.senderId }?.alias ?: pkt.senderId
                        updateChannelSpeaker(pkt.channelId, pkt.senderId, alias)
                        scheduleReceivingTimeout()
                    }
                    audioEngine.enqueueIncomingAudioFrame(
                        sequenceNumber = pkt.sequenceNumber,
                        timestampMs = pkt.timestampMs,
                        codecType = OpusAudioCodec.fromWireCode(pkt.codecCode),
                        encodedBytes = decodedAudio
                    )
                }
            }

            EchoProtocol.PacketType.TEXT_MESSAGE -> {
                val env = ControlCodec.decode<EncryptedEnvelopePayload>(payload).getOrNull() ?: return
                if (blockedDeviceIds.value.contains(env.senderDeviceId)) return
                val plainBytes = decryptTextEnvelope(env) ?: return
                val plain = ControlCodec.decode<PlainTextPayload>(plainBytes).getOrNull() ?: return
                if (!fromMesh && env.recipientDeviceId == null && !env.isEncrypted) {
                    relayHotspotStarFrameIfHost(endpointId, type, payload)
                }

                // Auto-create private channel without hijacking active PTT channel
                if (plain.recipientDeviceId == _localDeviceId.value &&
                    _channels.value.none { it.channelId == plain.channelId }
                ) {
                    openPrivateChannel(plain.senderDeviceId, selectImmediately = false)
                }

                val existingList = _messagesByChannel.value[plain.channelId].orEmpty()
                if (existingList.none { it.messageId == plain.messageId }) {
                    appendMessage(
                        ChatMessage(
                            messageId = plain.messageId,
                            channelId = plain.channelId,
                            senderDeviceId = plain.senderDeviceId,
                            senderAlias = plain.senderAlias,
                            recipientDeviceId = plain.recipientDeviceId,
                            content = plain.content,
                            timestampMs = plain.timestampMs,
                            isOutgoing = false,
                            isEncrypted = env.isEncrypted,
                            hopCount = hopCount,
                            deliveryStatus = MessageDeliveryStatus.DELIVERED_ACK
                        )
                    )
                    if (plain.channelId != _activeChannelId.value) {
                        _channels.value = _channels.value.map {
                            if (it.channelId == plain.channelId) it.copy(unreadCount = it.unreadCount + 1) else it
                        }
                    }
                }

                val ack = TextAckPayload(
                    messageId = plain.messageId,
                    channelId = plain.channelId,
                    ackByDeviceId = _localDeviceId.value,
                    timestampMs = System.currentTimeMillis()
                )
                val ackBytes = ControlCodec.encode(ack)
                if (fromMesh) {
                    sendViaMesh(plain.senderDeviceId, plain.channelId, EchoProtocol.PacketType.TEXT_ACK, ackBytes)
                } else {
                    sendControlToPeer(plain.senderDeviceId, EchoProtocol.PacketType.TEXT_ACK, ackBytes)
                }
            }

            EchoProtocol.PacketType.TEXT_ACK -> {
                val ack = ControlCodec.decode<TextAckPayload>(payload).getOrNull() ?: return
                updateMessageStatus(ack.channelId, ack.messageId, MessageDeliveryStatus.DELIVERED_ACK)
            }

            EchoProtocol.PacketType.CHANNEL_SYNC -> {
                val sync = ControlCodec.decode<ChannelSyncPayload>(payload).getOrNull() ?: return
                handleChannelSync(sync)
                if (!fromMesh && !sync.isPrivateProtected) {
                    relayHotspotStarFrameIfHost(endpointId, type, payload)
                }
            }

            EchoProtocol.PacketType.CHANNEL_KEY_DIST -> {
                val dist = ControlCodec.decode<ChannelKeyDistPayload>(payload).getOrNull() ?: return
                val aad = "${dist.senderDeviceId}|${_localDeviceId.value}|chkey|${dist.channelId}|${dist.keyEpoch}"
                    .toByteArray(StandardCharsets.UTF_8)
                val keyBytes = crypto.decryptFromPeer(
                    peerDeviceId = dist.senderDeviceId,
                    keyEpoch = dist.peerSessionEpoch,
                    counter = dist.counter,
                    nonce = Base64.decode(dist.nonceBase64, Base64.NO_WRAP),
                    ciphertext = Base64.decode(dist.encryptedChannelKeyBase64, Base64.NO_WRAP),
                    aadContext = aad
                ).getOrNull() ?: return
                crypto.installChannelKey(dist.channelId, dist.keyEpoch, keyBytes)
                val localId = _localDeviceId.value
                _channels.value = _channels.value.map {
                    if (it.channelId == dist.channelId) {
                        it.copy(
                            securityStatus = ChannelSecurityStatus.E2EE_PROTECTED,
                            keyEpoch = dist.keyEpoch,
                            memberIds = it.memberIds + localId
                        )
                    } else it
                }
                logger.log("SEC", "Installed E2EE key for channel ${dist.channelId} epoch=${dist.keyEpoch}")
            }

            EchoProtocol.PacketType.CHANNEL_JOIN_REQUEST -> {
                val req = ControlCodec.decode<ChannelJoinRequestPayload>(payload).getOrNull() ?: return
                if (!isAuthorizedSender(req.requesterDeviceId) && !fromMesh) return
                val ch = _channels.value.firstOrNull { it.channelId == req.channelId } ?: return
                val localId = _localDeviceId.value
                if (ch.ownerDeviceId != localId) return

                if (!ch.isPrivateProtected || ch.memberIds.contains(req.requesterDeviceId)) {
                    // Already open or approved: push key/sync cleanly
                    if (ch.isPrivateProtected) {
                        invitePeerToProtectedChannel(ch.channelId, req.requesterDeviceId)
                    }
                    return
                }
                val entry = ChannelJoinRequest(
                    requestId = "${req.channelId}:${req.requesterDeviceId}",
                    channelId = req.channelId,
                    channelName = ch.name,
                    channelNumber = ch.number,
                    isPrivateProtected = ch.isPrivateProtected,
                    requesterDeviceId = req.requesterDeviceId,
                    requesterAlias = req.requesterAlias.ifBlank {
                        _peers.value.firstOrNull { it.deviceId == req.requesterDeviceId }?.alias ?: req.requesterDeviceId.take(6)
                    },
                    requestedAtMs = req.timestampMs
                )
                _incomingJoinRequests.value = (_incomingJoinRequests.value.filterNot { it.requestId == entry.requestId } + entry)
                _statusBanner.value = "${entry.requesterAlias} requests to join CH-${ch.number} ${ch.name}"
                audioEngine.playNotificationTone(
                    EchoAudioEngine.EchoTone.PTT_GRANT,
                    _settings.value.notificationSoundsEnabled
                )
                logger.log("CH", "Join request from ${entry.requesterAlias} for ${ch.name}")
            }

            EchoProtocol.PacketType.CHANNEL_JOIN_DECISION -> {
                val dec = ControlCodec.decode<ChannelJoinDecisionPayload>(payload).getOrNull() ?: return
                val localId = _localDeviceId.value
                if (dec.requesterDeviceId != localId) return
                _pendingOutgoingJoinChannelIds.value = _pendingOutgoingJoinChannelIds.value - dec.channelId
                if (dec.approved) {
                    val hasKey = crypto.hasChannelKey(dec.channelId)
                    _channels.value = _channels.value.map {
                        if (it.channelId == dec.channelId) {
                            it.copy(
                                memberIds = it.memberIds + localId,
                                securityStatus = if (hasKey) ChannelSecurityStatus.E2EE_PROTECTED else it.securityStatus
                            )
                        } else it
                    }
                    _activeChannelId.value = dec.channelId
                    refreshAdvertisedBeacon()
                    audioEngine.playNotificationTone(
                        EchoAudioEngine.EchoTone.PTT_GRANT,
                        _settings.value.notificationSoundsEnabled
                    )
                    _statusBanner.value = "Approved by ${dec.ownerAlias} for ${dec.channelName}"
                } else {
                    audioEngine.playNotificationTone(
                        EchoAudioEngine.EchoTone.CHANNEL_BUSY,
                        _settings.value.notificationSoundsEnabled
                    )
                    _statusBanner.value = "${dec.channelName}: ${dec.reason.ifBlank { "Join declined by host" }}"
                }
            }

            EchoProtocol.PacketType.SOS_ALERT -> {
                val sos = ControlCodec.decode<SosAlertPayload>(payload).getOrNull() ?: return
                if (_sosAlerts.value.none { it.alertId == sos.alertId }) {
                    _sosAlerts.value = listOf(
                        SosAlert(
                            alertId = sos.alertId,
                            senderDeviceId = sos.senderDeviceId,
                            senderAlias = sos.senderAlias,
                            timestampMs = sos.timestampMs,
                            latitude = sos.latitude,
                            longitude = sos.longitude,
                            accuracyMeters = sos.accuracyMeters,
                            hopCount = hopCount
                        )
                    ) + _sosAlerts.value
                    audioEngine.playNotificationTone(
                        EchoAudioEngine.EchoTone.SOS_ALERT,
                        _settings.value.notificationSoundsEnabled
                    )
                }
            }

            EchoProtocol.PacketType.SOS_ACK -> {
                val ack = ControlCodec.decode<SosAckPayload>(payload).getOrNull() ?: return
                _sosAlerts.value = _sosAlerts.value.map {
                    if (it.alertId == ack.alertId) {
                        it.copy(acknowledgedByAliases = it.acknowledgedByAliases + (ack.ackDeviceId to ack.ackAlias))
                    } else it
                }
            }

            EchoProtocol.PacketType.SOS_CANCEL -> {
                val cancel = ControlCodec.decode<SosCancelPayload>(payload).getOrNull() ?: return
                _sosAlerts.value = _sosAlerts.value.map {
                    if (it.alertId == cancel.alertId && it.senderDeviceId == cancel.senderDeviceId) {
                        it.copy(isCancelled = true)
                    } else it
                }
            }

            EchoProtocol.PacketType.MESH_TOPOLOGY -> {
                val topo = ControlCodec.decode<MeshTopologyPayload>(payload).getOrNull() ?: return
                if (meshRouter.ingestTopology(_localDeviceId.value, topo)) {
                    syncRelayedPeersFromMeshRoutes()
                    // Forward topology update one hop further if relay is enabled
                    if (_settings.value.meshRelayEnabled) {
                        val frame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.MESH_TOPOLOGY, payload)
                        transportManager.broadcastPayload(frame, excludeEndpointId = endpointId)
                    }
                }
            }

            EchoProtocol.PacketType.MESH_ENVELOPE -> {
                val env = ControlCodec.decode<MeshEnvelopePayload>(payload).getOrNull() ?: return
                val innerType = EchoProtocol.PacketType.fromCode(env.innerPacketType) ?: return
                val innerBytes = Base64.decode(env.innerPayloadBase64, Base64.NO_WRAP)

                // Deliver locally if targeted at us or broadcast
                val isForLocal = env.destinationDeviceId == null || env.destinationDeviceId == _localDeviceId.value
                if (isForLocal && env.originDeviceId != _localDeviceId.value) {
                    if (meshRouter.markPacketSeen("deliver-${env.packetId}")) {
                        dispatchDecodedFrame(endpointId, innerType, innerBytes, fromMesh = true, hopCount = env.hopCount + 1)
                    }
                }

                // Relay onward with explicit owner consent OR as active star-hotspot host repeater
                if (env.destinationDeviceId != _localDeviceId.value) {
                    val asHostRepeater = isStarHotspotHost()
                    val forwarded = meshRouter.evaluateRelay(
                        localDeviceId = _localDeviceId.value,
                        envelope = env,
                        relayEnabled = _settings.value.meshRelayEnabled || asHostRepeater,
                        maxConfiguredHops = _settings.value.meshMaxHops,
                        experimentalMeshVoiceEnabled = _settings.value.experimentalMeshVoiceEnabled || asHostRepeater,
                        batteryPercent = _batteryPercent.value,
                        batterySavingMode = _settings.value.batterySavingMode
                    )
                    if (forwarded != null) {
                        val relayFrame = EchoProtocol.encodeFrame(
                            EchoProtocol.PacketType.MESH_ENVELOPE,
                            ControlCodec.encode(forwarded)
                        )
                        val destId = forwarded.destinationDeviceId
                        val nextHopId = destId?.let { meshRouter.routes.value[it]?.nextHopDeviceId ?: it }
                        val targetEp = nextHopId?.let { deviceIdToEndpoint[it] }
                        if (targetEp != null && targetEp != endpointId) {
                            transportManager.sendPayload(targetEp, relayFrame)
                        } else {
                            transportManager.broadcastPayload(relayFrame, excludeEndpointId = endpointId)
                        }
                    }
                }
            }

            EchoProtocol.PacketType.PING -> {
                val ping = ControlCodec.decode<PingPongPayload>(payload).getOrNull() ?: return
                val pong = ping.copy(senderDeviceId = _localDeviceId.value)
                sendControlToPeerOrMesh(ping.senderDeviceId, null, EchoProtocol.PacketType.PONG, ControlCodec.encode(pong))
            }

            EchoProtocol.PacketType.PONG -> {
                val pong = ControlCodec.decode<PingPongPayload>(payload).getOrNull() ?: return
                val record = pendingPings.remove(pong.pingId) ?: return
                val rtt = (System.currentTimeMillis() - record.second).coerceAtLeast(1L)
                _peers.value = _peers.value.map {
                    if (it.deviceId == record.first) it.copy(measuredLatencyMs = rtt) else it
                }
                if (rtt > 350L) {
                    logger.log("LINK", "High RTT ${rtt}ms to ${record.first} (Location ON allows faster Wi-Fi upgrade)")
                }
            }

            EchoProtocol.PacketType.DISCONNECT -> {
                handleEndpointDisconnected(endpointId, "Peer closed session")
            }

            EchoProtocol.PacketType.AUTH_CHALLENGE -> Unit
        }
    }

    private fun decryptAudioIfNeeded(pkt: EchoProtocol.AudioPacket, channel: Channel?): ByteArray? {
        if (!pkt.isEncrypted) return pkt.audioBytes
        if (pkt.audioBytes.size <= 12) return null
        val nonce = pkt.audioBytes.copyOfRange(0, 12)
        val ciphertext = pkt.audioBytes.copyOfRange(12, pkt.audioBytes.size)
        val aad = "${pkt.senderId}|${pkt.channelId}|audio|${pkt.sequenceNumber}".toByteArray(StandardCharsets.UTF_8)

        val isPrivateDm = channel?.type == ChannelType.PRIVATE || pkt.channelId.startsWith("dm-")
        return if (isPrivateDm) {
            val counter = java.nio.ByteBuffer.wrap(nonce, 4, 8).long
            crypto.decryptFromPeer(pkt.senderId, pkt.keyEpoch, counter, nonce, ciphertext, aad).getOrNull()
        } else {
            val counter = java.nio.ByteBuffer.wrap(nonce, 4, 8).long
            crypto.decryptFromChannel(pkt.channelId, pkt.senderId, pkt.keyEpoch, counter, nonce, ciphertext, aad).getOrNull()
        }
    }

    private fun decryptTextEnvelope(env: EncryptedEnvelopePayload): ByteArray? {
        if (!env.isEncrypted) {
            return runCatching { Base64.decode(env.ciphertextBase64, Base64.NO_WRAP) }.getOrNull()
        }
        val nonce = runCatching { Base64.decode(env.nonceBase64, Base64.NO_WRAP) }.getOrNull() ?: return null
        val cipher = runCatching { Base64.decode(env.ciphertextBase64, Base64.NO_WRAP) }.getOrNull() ?: return null
        val aad = "${env.senderDeviceId}|${env.channelId}|${env.messageId}".toByteArray(StandardCharsets.UTF_8)

        return if (env.recipientDeviceId != null) {
            crypto.decryptFromPeer(env.senderDeviceId, env.keyEpoch, env.counter, nonce, cipher, aad).getOrNull()
        } else {
            crypto.decryptFromChannel(env.channelId, env.senderDeviceId, env.keyEpoch, env.counter, nonce, cipher, aad).getOrNull()
        }
    }

    private fun handleChannelSync(sync: ChannelSyncPayload) {
        val localId = _localDeviceId.value
        if (sync.action == "MEMBER_REMOVED" && !sync.memberIds.contains(localId)) {
            crypto.removeChannelKey(sync.channelId)
            _channels.value = _channels.value.filterNot { it.channelId == sync.channelId }
            clearChannelMessages(sync.channelId)
            if (_activeChannelId.value == sync.channelId) {
                _activeChannelId.value = DEFAULT_CHANNEL_ID
            }
            _statusBanner.value = "Removed from ${sync.name} by host"
            return
        }
        val existing = _channels.value.firstOrNull { it.channelId == sync.channelId }
        val resolvedOwnerAlias = sync.ownerAlias.ifBlank {
            _peers.value.firstOrNull { it.deviceId == sync.ownerDeviceId }?.alias
                ?: existing?.ownerAlias
                ?: sync.ownerDeviceId.take(6)
        }
        val security = when {
            !sync.isPrivateProtected -> ChannelSecurityStatus.OPEN_UNENCRYPTED
            crypto.hasChannelKey(sync.channelId) -> ChannelSecurityStatus.E2EE_PROTECTED
            else -> ChannelSecurityStatus.OPEN_UNENCRYPTED // Never show E2EE badge until key is held
        }
        val resolvedMembers = when {
            // Host should never let unapproved peers self-add into a private channel via JOIN sync
            sync.action == "JOIN" && sync.isPrivateProtected && sync.ownerDeviceId == localId ->
                existing?.memberIds ?: sync.memberIds.toSet()
            sync.action == "JOIN" && !sync.isPrivateProtected ->
                (existing?.memberIds ?: emptySet()) + sync.memberIds.toSet()
            else -> sync.memberIds.toSet()
        }
        val updated = Channel(
            channelId = sync.channelId,
            number = sync.number,
            name = sync.name,
            type = ChannelType.GROUP,
            ownerDeviceId = sync.ownerDeviceId,
            ownerAlias = resolvedOwnerAlias,
            isPrivateProtected = sync.isPrivateProtected,
            securityStatus = security,
            memberIds = resolvedMembers,
            keyEpoch = sync.keyEpoch,
            unreadCount = existing?.unreadCount ?: 0
        )
        _channels.value = if (existing == null) {
            _channels.value + updated
        } else {
            _channels.value.map { if (it.channelId == sync.channelId) updated else it }
        }

        // Auto-complete a pending beacon channel tap if user asked to connect & join this channel
        val wantedName = pendingBeaconJoinByPeerAlias[resolvedOwnerAlias]
        if (wantedName != null &&
            updated.name.equals(wantedName, ignoreCase = true) &&
            !isChannelJoined(updated, localId)
        ) {
            pendingBeaconJoinByPeerAlias.remove(resolvedOwnerAlias)
            if (updated.isPrivateProtected && !crypto.hasChannelKey(updated.channelId)) {
                requestJoinChannel(updated.channelId)
            } else {
                joinChannel(updated.channelId)
            }
        }

        // Rotate protected group channel key when a member leaves and local device is owner
        if (sync.action == "LEAVE" &&
            sync.isPrivateProtected &&
            updated.ownerDeviceId == localId &&
            existing != null
        ) {
            val newEpoch = existing.keyEpoch + 1
            crypto.createOrRotateChannelKey(updated.channelId, newEpoch)
            _channels.value = _channels.value.map {
                if (it.channelId == updated.channelId) it.copy(keyEpoch = newEpoch) else it
            }
            updated.memberIds.filter { it != localId }.forEach { remainingId ->
                invitePeerToProtectedChannel(updated.channelId, remainingId)
            }
        }
    }

    private suspend fun sendAuthConfirm(endpointId: String, peerDeviceId: String) {
        val proofAad = "AUTH_CONFIRM|${_localDeviceId.value}|$peerDeviceId".toByteArray(StandardCharsets.UTF_8)
        val proofBox = crypto.encryptForPeer(peerDeviceId, proofAad, proofAad).getOrNull()
        val proofB64 = if (proofBox != null) {
            "${proofBox.keyEpoch}:${proofBox.counter}:${Base64.encodeToString(proofBox.ciphertext, Base64.NO_WRAP)}"
        } else {
            crypto.getOrCreateIdentity().fingerprint
        }
        val payload = AuthConfirmPayload(
            deviceId = _localDeviceId.value,
            sasVerified = true,
            signatureProofBase64 = proofB64
        )
        val raw = ControlCodec.encode(payload)
        if (isRelayedEndpointId(endpointId) || !deviceIdToEndpoint.containsKey(peerDeviceId)) {
            sendViaMesh(peerDeviceId, null, EchoProtocol.PacketType.AUTH_CONFIRM, raw)
        } else {
            val frame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.AUTH_CONFIRM, raw)
            transportManager.sendPayload(endpointId, frame)
        }
    }

    private fun promotePeerAuthenticated(endpointId: String, deviceId: String) {
        val target = _peers.value.firstOrNull { it.endpointId == endpointId || it.deviceId == deviceId } ?: return
        if (target.authState == PeerAuthState.AUTHENTICATED) return
        val promoted = target.copy(authState = PeerAuthState.AUTHENTICATED)
        upsertPeer(promoted)
        onPeerBecameAuthenticated(promoted)
        logger.log("SEC", "Peer authenticated: ${target.alias} (${target.deviceId})")
    }

    private fun onPeerBecameAuthenticated(peer: PeerDevice) {
        persistTrustedPeer(peer)
        if (peer.isDirect) {
            meshRouter.updateDirectNeighbor(peer.deviceId, peer.alias, peer.isRelayOptIn)
        }
        syncDefaultChannelMember(peer.deviceId)
        syncCustomChannelsToPeer(peer.deviceId)
        refreshIdleRadioState()
        scope.launch {
            if (isStarHotspotHost() && peer.isDirect) {
                broadcastStarHotspotTopology()
            }
            delay(1_200L)
            if (_sessionActive.value && _peers.value.any { it.deviceId == peer.deviceId && it.authState == PeerAuthState.AUTHENTICATED }) {
                pingPeer(peer.deviceId)
            }
        }
    }

    private suspend fun broadcastStarHotspotTopology() {
        val topo = meshRouter.buildLocalTopologyAnnouncement(
            localDeviceId = _localDeviceId.value,
            localAlias = _settings.value.deviceAlias,
            relayEnabled = true
        )
        broadcastFrameToAuthenticated(EchoProtocol.PacketType.MESH_TOPOLOGY, ControlCodec.encode(topo))
    }

    private fun syncRelayedPeersFromMeshRoutes() {
        val localId = _localDeviceId.value
        val activeTransport = transportManager.activeTransport.value?.transportType ?: return
        val shouldDiscoverRelayed = isStarHotspotClient() || _settings.value.meshRelayEnabled
        val indirectRoutes = if (shouldDiscoverRelayed) {
            meshRouter.routes.value.values.filter {
                !it.isDirect &&
                    it.destinationDeviceId != localId &&
                    !blockedDeviceIds.value.contains(it.destinationDeviceId) &&
                    !deviceIdToEndpoint.containsKey(it.destinationDeviceId)
            }
        } else {
            emptyList()
        }
        val reachableIds = indirectRoutes.map { it.destinationDeviceId }.toSet()
        // Prune relayed peers that are no longer reachable
        _peers.value = _peers.value.filter { peer ->
            peer.isDirect || reachableIds.contains(peer.deviceId)
        }

        val toHandshake = mutableListOf<String>()
        for (route in indirectRoutes) {
            val existing = _peers.value.firstOrNull { it.deviceId == route.destinationDeviceId }
            if (existing == null) {
                upsertPeer(
                    PeerDevice(
                        deviceId = route.destinationDeviceId,
                        alias = route.destinationAlias,
                        endpointId = relayedEndpointId(route.destinationDeviceId),
                        transportType = activeTransport,
                        authState = PeerAuthState.CONNECTING,
                        isDirect = false,
                        hopCount = route.hopCount
                    )
                )
                toHandshake += route.destinationDeviceId
            }
        }
        if (toHandshake.isNotEmpty()) {
            scope.launch {
                toHandshake.forEach { targetId ->
                    sendHelloViaMesh(targetId)
                }
            }
        }
    }

    private fun isStarHotspotActive(): Boolean =
        transportManager.activeTransport.value?.transportType == TransportType.LOCAL_HOTSPOT

    private fun isStarHotspotHost(): Boolean =
        isStarHotspotActive() && transportManager.hotspotCredentials.value != null

    private fun isStarHotspotClient(): Boolean =
        isStarHotspotActive() && transportManager.hotspotCredentials.value == null

    private fun relayedEndpointId(deviceId: String): String = "$RELAYED_ENDPOINT_PREFIX$deviceId"

    private fun isRelayedEndpointId(endpointId: String): Boolean =
        endpointId.startsWith(RELAYED_ENDPOINT_PREFIX)

    private fun syncCustomChannelsToPeer(peerDeviceId: String) {
        val localId = _localDeviceId.value
        val localAlias = _settings.value.deviceAlias
        val customToShare = _channels.value.filter {
            it.type == ChannelType.GROUP &&
                !isPresetChannelId(it.channelId) &&
                (it.ownerDeviceId == localId || !it.isPrivateProtected)
        }
        if (customToShare.isEmpty()) return
        scope.launch {
            customToShare.forEach { ch ->
                val sync = ChannelSyncPayload(
                    channelId = ch.channelId,
                    number = ch.number,
                    name = ch.name,
                    ownerDeviceId = ch.ownerDeviceId,
                    isPrivateProtected = ch.isPrivateProtected,
                    memberIds = ch.memberIds.toList(),
                    keyEpoch = ch.keyEpoch,
                    action = "ADVERTISE",
                    ownerAlias = ch.ownerAlias.ifBlank { localAlias }
                )
                sendControlToPeerOrMesh(peerDeviceId, ch.channelId, EchoProtocol.PacketType.CHANNEL_SYNC, ControlCodec.encode(sync))
            }
        }
    }

    private fun persistTrustedPeer(peer: PeerDevice) {
        val pubB64 = peer.publicKeyBase64 ?: return
        val fp = peer.keyFingerprint ?: return
        scope.launch {
            preferences.saveTrustedPeer(
                TrustedPeerRecord(
                    deviceId = peer.deviceId,
                    alias = peer.alias,
                    publicKeyBase64 = pubB64,
                    fingerprint = fp
                )
            )
        }
    }

    private fun syncDefaultChannelMember(peerDeviceId: String) {
        _channels.value = _channels.value.map { ch ->
            if (ch.channelId == DEFAULT_CHANNEL_ID || ch.channelId.startsWith("ch-tac-")) {
                ch.copy(memberIds = ch.memberIds + peerDeviceId)
            } else ch
        }
    }

    private fun handleEndpointDisconnected(endpointId: String, reason: String) {
        pendingAcceptEndpoints.remove(endpointId)
        pendingAutoVerifiedNearby.remove(endpointId)
        val devId = endpointToDeviceId.remove(endpointId) ?: endpointId
        deviceIdToEndpoint.remove(devId)
        pendingEphemeralKeys.remove(endpointId)
        pendingEphemeralKeys.remove(relayedEndpointId(devId))
        meshHelloSentTo.remove(devId)
        meshRouter.removeDirectNeighbor(devId)
        syncRelayedPeersFromMeshRoutes()

        val localId = _localDeviceId.value
        floorController.onPeerDisconnected(devId) { chId ->
            val ch = _channels.value.firstOrNull { it.channelId == chId }
            val activeIds = authenticatedPeersForChannel(ch).map { it.deviceId }.toSet()
            floorController.determineCoordinator(localId, ch?.ownerDeviceId ?: localId, activeIds)
        }
        _channels.value = _channels.value.map {
            if (it.activeSpeakerId == devId) it.copy(activeSpeakerId = null, activeSpeakerAlias = null) else it
        }
        _peers.value = _peers.value.map {
            if (it.endpointId == endpointId || it.deviceId == devId) {
                it.copy(authState = PeerAuthState.DISCONNECTED)
            } else it
        }
        logger.log("LINK", "Peer disconnected ($devId): $reason")
        if (isStarHotspotHost()) {
            scope.launch { broadcastStarHotspotTopology() }
        }
        refreshIdleRadioState()
    }

    private suspend fun sendControlToPeer(
        peerDeviceId: String,
        type: EchoProtocol.PacketType,
        payload: ByteArray
    ): Boolean {
        val ep = deviceIdToEndpoint[peerDeviceId] ?: return false
        val frame = EchoProtocol.encodeFrame(type, payload)
        return transportManager.sendPayload(ep, frame).isSuccess
    }

    private suspend fun sendControlToPeerOrMesh(
        peerDeviceId: String,
        channelId: String?,
        type: EchoProtocol.PacketType,
        payload: ByteArray
    ): Boolean {
        if (sendControlToPeer(peerDeviceId, type, payload)) return true
        if (_settings.value.meshRelayEnabled || isStarHotspotActive()) {
            return sendViaMesh(peerDeviceId, channelId, type, payload)
        }
        return false
    }

    private suspend fun broadcastFrameToAuthenticated(
        type: EchoProtocol.PacketType,
        payload: ByteArray,
        preEncodedFrame: ByteArray? = null
    ): Int {
        val frame = preEncodedFrame ?: EchoProtocol.encodeFrame(type, payload)
        val directEndpoints = _peers.value
            .filter { it.authState == PeerAuthState.AUTHENTICATED && it.isDirect }
            .map { it.endpointId }
        return transportManager.sendPayloadToEndpoints(directEndpoints, frame)
    }

    private suspend fun relayHotspotStarFrameIfHost(
        sourceEndpointId: String,
        type: EchoProtocol.PacketType,
        payload: ByteArray
    ) {
        if (transportManager.activeTransport.value?.transportType != TransportType.LOCAL_HOTSPOT) return
        if (transportManager.hotspotCredentials.value == null) return
        val targets = _peers.value
            .filter { it.authState == PeerAuthState.AUTHENTICATED && it.endpointId != sourceEndpointId }
            .map { it.endpointId }
        if (targets.isEmpty()) return
        val originId = endpointToDeviceId[sourceEndpointId] ?: _localDeviceId.value
        val env = MeshEnvelopePayload(
            packetId = UUID.randomUUID().toString(),
            originDeviceId = originId,
            destinationDeviceId = null,
            channelId = null,
            hopCount = 0,
            ttl = 1,
            innerPacketType = type.code,
            innerPayloadBase64 = Base64.encodeToString(payload, Base64.NO_WRAP)
        )
        val relayFrame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.MESH_ENVELOPE, ControlCodec.encode(env))
        transportManager.sendPayloadToEndpoints(targets, relayFrame)
    }

    private suspend fun broadcastFrameToChannelPeers(
        channel: Channel?,
        type: EchoProtocol.PacketType,
        payload: ByteArray,
        preEncodedFrame: ByteArray? = null
    ): Int {
        val frame = preEncodedFrame ?: EchoProtocol.encodeFrame(type, payload)
        val channelPeers = authenticatedPeersForChannel(channel)
        val directEndpoints = channelPeers.filter { it.isDirect }.map { it.endpointId }
        var sent = transportManager.sendPayloadToEndpoints(directEndpoints, frame)
        if (type != EchoProtocol.PacketType.AUDIO_FRAME && type != EchoProtocol.PacketType.MESH_ENVELOPE) {
            val hasRelayed = channelPeers.any { !it.isDirect }
            if (hasRelayed && (_settings.value.meshRelayEnabled || isStarHotspotActive())) {
                if (sendViaMesh(null, channel?.channelId, type, payload)) {
                    sent++
                }
            }
        }
        return sent
    }

    private suspend fun sendViaMesh(
        destinationDeviceId: String?,
        channelId: String?,
        innerType: EchoProtocol.PacketType,
        innerPayload: ByteArray
    ): Boolean {
        val authDirect = _peers.value.filter { it.authState == PeerAuthState.AUTHENTICATED }
        if (authDirect.isEmpty()) return false
        val packetId = UUID.randomUUID().toString()
        meshRouter.markPacketSeen(packetId)
        val env = MeshEnvelopePayload(
            packetId = packetId,
            originDeviceId = _localDeviceId.value,
            destinationDeviceId = destinationDeviceId,
            channelId = channelId,
            hopCount = 0,
            ttl = _settings.value.meshMaxHops.coerceIn(1, 3),
            innerPacketType = innerType.code,
            innerPayloadBase64 = Base64.encodeToString(innerPayload, Base64.NO_WRAP)
        )
        val frame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.MESH_ENVELOPE, ControlCodec.encode(env))
        var anyOk = false
        authDirect.forEach { p ->
            if (transportManager.sendPayload(p.endpointId, frame).isSuccess) anyOk = true
        }
        return anyOk
    }

    private suspend fun pingPeer(peerDeviceId: String) {
        val sentAt = System.currentTimeMillis()
        val pingId = pingSeq.incrementAndGet()
        pendingPings[pingId] = peerDeviceId to sentAt
        val ping = PingPongPayload(_localDeviceId.value, pingId, sentAt)
        sendControlToPeerOrMesh(peerDeviceId, null, EchoProtocol.PacketType.PING, ControlCodec.encode(ping))
    }

    private fun startMaintenanceLoop() {
        maintenanceJob?.cancel()
        maintenanceJob = scope.launch {
            while (isActive && _sessionActive.value) {
                delay(8_000L)
                // 1. Check expired PTT floors
                val expired = floorController.checkExpiredFloors()
                expired.forEach { chId -> updateChannelSpeaker(chId, null, null) }

                // 2. Prune stale mesh routes and broadcast local topology when Mesh Relay or Star-Hotspot Host is active
                val authPeers = _peers.value.filter { it.authState == PeerAuthState.AUTHENTICATED }
                meshRouter.pruneExpiredRoutes()
                syncRelayedPeersFromMeshRoutes()
                if ((_settings.value.meshRelayEnabled || isStarHotspotHost()) && authPeers.isNotEmpty()) {
                    val topo = meshRouter.buildLocalTopologyAnnouncement(
                        localDeviceId = _localDeviceId.value,
                        localAlias = _settings.value.deviceAlias,
                        relayEnabled = _settings.value.meshRelayEnabled || isStarHotspotHost()
                    )
                    broadcastFrameToAuthenticated(EchoProtocol.PacketType.MESH_TOPOLOGY, ControlCodec.encode(topo))
                }

                // 3. Prune expired pings & ping authenticated peers concurrently for accurate RTT
                val now = System.currentTimeMillis()
                pendingPings.entries.removeIf { now - it.value.second > 15_000L }
                authPeers.forEach { peer ->
                    scope.launch { pingPeer(peer.deviceId) }

                    if (crypto.needsKeyRotation(peer.deviceId) && !pendingKeyRotations.containsKey(peer.deviceId)) {
                        val session = crypto.getPeerSession(peer.deviceId)
                        if (session != null) {
                            val (priv, pub) = crypto.generateEphemeralKeyPair()
                            pendingKeyRotations[peer.deviceId] = priv to pub
                            val rot = KeyRotatePayload(
                                senderDeviceId = _localDeviceId.value,
                                newEpoch = session.epoch + 1,
                                newEphemeralPublicKeyBase64 = Base64.encodeToString(pub, Base64.NO_WRAP),
                                isAck = false
                            )
                            sendControlToPeer(peer.deviceId, EchoProtocol.PacketType.KEY_ROTATE, ControlCodec.encode(rot))
                        }
                    }
                }
            }
        }
    }

    private fun scheduleReceivingTimeout() {
        receivingIdleJob?.cancel()
        receivingIdleJob = scope.launch {
            delay(500L)
            if (_radioState.value == PttRadioState.RECEIVING || _radioState.value == PttRadioState.CHANNEL_BUSY) {
                updateChannelSpeaker(_activeChannelId.value, null, null)
                refreshIdleRadioState()
            }
        }
    }

    private fun refreshIdleRadioState() {
        if (!_sessionActive.value) {
            _radioState.value = PttRadioState.OFFLINE
            return
        }
        val hasAuth = _peers.value.any { it.authState == PeerAuthState.AUTHENTICATED }
        _radioState.value = if (hasAuth) PttRadioState.READY else PttRadioState.DISCOVERING
        val transportType = transportManager.activeTransport.value?.transportType
        val transportName = transportType?.displayName ?: "Offline"
        _statusBanner.value = if (hasAuth) {
            "$transportName • ${_peers.value.count { it.authState == PeerAuthState.AUTHENTICATED }} peer(s)"
        } else if (transportType == TransportType.LOCAL_HOTSPOT) {
            if (transportManager.hotspotCredentials.value != null) {
                "Local Hotspot host ready (share QR)"
            } else {
                "Local Hotspot connecting..."
            }
        } else {
            "Scanning via $transportName"
        }
    }

    private fun selectAudioCodecForSession(channel: Channel): AudioCodecType {
        val transport = transportManager.activeTransport.value?.transportType
        if (transport == TransportType.BLUETOOTH) {
            return AudioCodecType.OPUS_16K // Low-bandwidth voice profile on RFCOMM
        }
        val prefRate = _settings.value.audioQuality.sampleRateHz
        val authPeers = authenticatedPeersForChannel(channel)
        if (authPeers.isEmpty()) return AudioCodecType.OPUS_16K
        val firstSupported = peerCodecs[authPeers.first().deviceId] ?: listOf(AudioCodecType.OPUS_16K.wireName)
        return opusCodec.negotiateBestCodec(firstSupported, prefRate)
    }

    private fun authenticatedPeersForChannel(channel: Channel?): List<PeerDevice> {
        val auth = _peers.value.filter { it.authState == PeerAuthState.AUTHENTICATED }
        if (channel == null || isPresetChannelId(channel.channelId)) return auth
        return auth.filter { channel.memberIds.contains(it.deviceId) }
    }

    private fun isAuthorizedSender(deviceId: String): Boolean {
        return _peers.value.any { it.deviceId == deviceId && it.authState == PeerAuthState.AUTHENTICATED }
    }

    private fun hasRelayedOrRemotePeers(): Boolean {
        return _peers.value.any { !it.isDirect && it.authState == PeerAuthState.AUTHENTICATED } ||
            meshRouter.routes.value.values.any { !it.isDirect }
    }

    private fun updateChannelSpeaker(channelId: String, speakerId: String?, speakerAlias: String?) {
        _channels.value = _channels.value.map {
            if (it.channelId == channelId) {
                it.copy(activeSpeakerId = speakerId, activeSpeakerAlias = speakerAlias)
            } else it
        }
    }

    private fun upsertPeer(peer: PeerDevice) {
        val filtered = _peers.value.filterNot {
            it.endpointId == peer.endpointId || it.deviceId == peer.deviceId
        }
        _peers.value = filtered + peer
    }

    private fun updatePeerState(endpointId: String, authState: PeerAuthState) {
        _peers.value = _peers.value.map {
            if (it.endpointId == endpointId || it.deviceId == endpointId) it.copy(authState = authState) else it
        }
    }

    private fun appendMessage(msg: ChatMessage) {
        val current = _messagesByChannel.value.toMutableMap()
        val list = (current[msg.channelId].orEmpty() + msg).takeLast(MAX_IN_MEMORY_MESSAGES_PER_CHANNEL)
        current[msg.channelId] = list
        _messagesByChannel.value = current
    }

    private fun updateMessageStatus(channelId: String, messageId: String, status: MessageDeliveryStatus) {
        val current = _messagesByChannel.value.toMutableMap()
        val list = current[channelId] ?: return
        current[channelId] = list.map { if (it.messageId == messageId) it.copy(deliveryStatus = status) else it }
        _messagesByChannel.value = current
    }

    private fun readInitialBatteryPercent(): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        return if (cap in 1..100) cap else 100
    }

    private fun registerBatteryReceiver() {
        if (batteryReceiverRegistered) return
        registerSystemReceiver(IntentFilter(Intent.ACTION_BATTERY_CHANGED)) { intent ->
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                _batteryPercent.value = (level * 100) / scale
            }
        }
        batteryReceiverRegistered = true
    }

    private fun registerRadioStateReceiver() {
        if (radioReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        registerSystemReceiver(filter) { intent ->
            _isLocationEnabled.value = permissionManager.isSystemLocationEnabled()
            _radioToggleRevision.value = _radioToggleRevision.value + 1
            if (!_sessionActive.value) return@registerSystemReceiver
            val btRestored = intent.action == BluetoothAdapter.ACTION_STATE_CHANGED &&
                intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON
            val wifiRestored = intent.action == WifiManager.WIFI_STATE_CHANGED_ACTION &&
                intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1) == WifiManager.WIFI_STATE_ENABLED
            val locRestored = intent.action == LocationManager.MODE_CHANGED_ACTION &&
                _isLocationEnabled.value
            if (btRestored || wifiRestored || locRestored) {
                radioRecoveryJob?.cancel()
                radioRecoveryJob = scope.launch {
                    delay(800L)
                    if (_sessionActive.value) {
                        logger.log("NEARBY", "Radio/Location restored (${intent.action}) — refreshing advertising & discovery")
                        transportManager.refreshAdvertisingAndDiscovery(
                            localDisplayName = currentAdvertisedDisplayName(),
                            lowPowerMode = _settings.value.batterySavingMode
                        )
                    }
                }
            }
        }
        radioReceiverRegistered = true
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerSystemReceiver(filter: IntentFilter, onReceiveAction: (Intent) -> Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent != null) onReceiveAction(intent)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
    }

    companion object {
        const val DEFAULT_CHANNEL_ID = "ch-open-1"
        private const val MAX_IN_MEMORY_MESSAGES_PER_CHANNEL = 150
        private const val RELAYED_ENDPOINT_PREFIX = "mesh:"
        private val DEFAULT_SHARED_ALIASES = setOf("ECHO", "ECHO-UNIT")

        fun privateChannelId(a: String, b: String): String {
            return if (a <= b) "dm-$a-$b" else "dm-$b-$a"
        }
    }
}
