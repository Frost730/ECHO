package com.echo.offlinecommunications.core.transport

import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.wifi.WifiManager
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.domain.HotspotCredentials
import com.echo.offlinecommunications.domain.TransportHealthSnapshot
import com.echo.offlinecommunications.domain.TransportSelectionMode
import com.echo.offlinecommunications.domain.TransportType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Intelligent Automatic Transport Manager.
 *
 * Evaluates hardware availability, permissions, Google Play Services availability,
 * radio state, measured latency, and battery mode.
 *
 * Key invariants:
 * - Never activates conflicting transports simultaneously.
 * - Debounces automatic switching (cooldown >= 15s) to prevent rapid oscillation.
 * - Never uses the internet as a fallback.
 * - Clearly logs and surfaces when user interaction is required (e.g., Local Hotspot QR/system prompt).
 */
class TransportManager(
    private val context: Context,
    val nearbyTransport: NearbyTransport,
    val wifiDirectTransport: WifiDirectTransport,
    val bluetoothTransport: BluetoothTransport,
    val localHotspotTransport: LocalHotspotTransport,
    private val logger: DiagnosticsLogger
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _activeTransport = MutableStateFlow<EchoTransport?>(null)
    val activeTransport: StateFlow<EchoTransport?> = _activeTransport.asStateFlow()

    private val _selectedMode = MutableStateFlow(TransportSelectionMode.AUTOMATIC)
    val selectedMode: StateFlow<TransportSelectionMode> = _selectedMode.asStateFlow()

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val _lastSwitchReason = MutableStateFlow<String?>(null)
    val lastSwitchReason: StateFlow<String?> = _lastSwitchReason.asStateFlow()

    private var eventForwardJob: Job? = null
    private var lastSwitchTimestampMs: Long = 0L
    private var lastDisplayName: String = "ECHO"
    private var lastLowPowerMode: Boolean = false

    val hotspotCredentials: StateFlow<HotspotCredentials?> = localHotspotTransport.credentials

    init {
        listOf(nearbyTransport, wifiDirectTransport, bluetoothTransport, localHotspotTransport).forEach { transport ->
            scope.launch {
                transport.events.collect { evt ->
                    if (_activeTransport.value?.transportType == transport.transportType) {
                        _events.emit(evt)
                    }
                }
            }
        }
    }

    suspend fun startWithMode(
        mode: TransportSelectionMode,
        localDisplayName: String,
        lowPowerMode: Boolean
    ): Result<TransportType> {
        _selectedMode.value = mode
        lastDisplayName = localDisplayName
        lastLowPowerMode = lowPowerMode

        val candidates = selectCandidateOrder(mode)
        if (candidates.isEmpty()) {
            return Result.failure(IllegalStateException("No transport candidate available for mode $mode"))
        }

        for (candidate in candidates) {
            if (!candidate.isSupported() || !candidate.hasRequiredPermissions()) {
                logger.log(
                    "TM",
                    "Skipping ${candidate.transportType.displayName}: supported=${candidate.isSupported()}, perms=${candidate.hasRequiredPermissions()}"
                )
                continue
            }
            val activated = switchToTransport(
                target = candidate,
                localDisplayName = localDisplayName,
                lowPowerMode = lowPowerMode,
                reason = "Selected by ${mode.displayName} mode"
            )
            if (activated.isSuccess) {
                return Result.success(candidate.transportType)
            }
        }

        return Result.failure(
            IllegalStateException("All candidate offline transports failed or lacked permissions/radios")
        )
    }

    suspend fun attemptFallbackIfNeeded(reason: String): Result<TransportType>? {
        val currentType = _activeTransport.value?.transportType
        val isHotspotHostDrop = currentType == TransportType.LOCAL_HOTSPOT &&
            reason.contains(LocalHotspotTransport.HOST_DROPPED_PREFIX, ignoreCase = true)
        if (_selectedMode.value != TransportSelectionMode.AUTOMATIC && !isHotspotHostDrop) {
            logger.log("TM", "Fallback skipped because manual mode ${_selectedMode.value} is active")
            return null
        }
        val now = System.currentTimeMillis()
        if (!isHotspotHostDrop && now - lastSwitchTimestampMs < SWITCH_COOLDOWN_MS) {
            logger.log("TM", "Transport switch suppressed by cooldown (${SWITCH_COOLDOWN_MS}ms)")
            return null
        }
        val candidateOrder = if (isHotspotHostDrop) {
            listOf(wifiDirectTransport, nearbyTransport, bluetoothTransport)
        } else {
            selectCandidateOrder(TransportSelectionMode.AUTOMATIC)
        }
        val candidates = candidateOrder
            .filter { it.transportType != currentType && it.isSupported() && it.hasRequiredPermissions() }

        for (next in candidates) {
            val res = switchToTransport(
                target = next,
                localDisplayName = lastDisplayName,
                lowPowerMode = lastLowPowerMode,
                reason = if (isHotspotHostDrop) "Hotspot host dropped failover" else "Automatic fallback: $reason"
            )
            if (res.isSuccess) {
                return Result.success(next.transportType)
            }
        }
        return Result.failure(IllegalStateException("No fallback offline transport available"))
    }

    private suspend fun switchToTransport(
        target: EchoTransport,
        localDisplayName: String,
        lowPowerMode: Boolean,
        reason: String
    ): Result<Unit> {
        val current = _activeTransport.value
        val needsHotspotHostStart = target.transportType == TransportType.LOCAL_HOTSPOT &&
            localHotspotTransport.credentials.value == null
        if (current != null &&
            current.transportType == target.transportType &&
            current.state.value == TransportState.ACTIVE &&
            !needsHotspotHostStart
        ) {
            return Result.success(Unit)
        }

        // Stop previous active transport cleanly to prevent radio/Wi-Fi hardware conflicts.
        if (current != null) {
            runCatching { current.stop() }
        }
        _activeTransport.value = target
        lastSwitchTimestampMs = System.currentTimeMillis()
        _lastSwitchReason.value = reason

        val result = target.start(localDisplayName, lowPowerMode)
        if (result.isFailure) {
            _activeTransport.value = null
            logger.log("TM", "Failed to start ${target.transportType}: ${result.exceptionOrNull()?.message}", isError = true)
        } else {
            logger.log("TM", "Active transport -> ${target.transportType.displayName} ($reason)")
        }
        return result
    }

    fun selectCandidateOrder(mode: TransportSelectionMode): List<EchoTransport> {
        return when (mode) {
            TransportSelectionMode.AUTOMATIC -> listOf(
                nearbyTransport,
                wifiDirectTransport,
                bluetoothTransport,
                localHotspotTransport
            )
            TransportSelectionMode.NEARBY_ONLY -> listOf(nearbyTransport)
            TransportSelectionMode.WIFI_DIRECT_ONLY -> listOf(wifiDirectTransport)
            TransportSelectionMode.BLUETOOTH_ONLY -> listOf(bluetoothTransport)
            TransportSelectionMode.LOCAL_HOTSPOT_ONLY -> listOf(localHotspotTransport)
        }
    }

    suspend fun stopAll() {
        eventForwardJob?.cancel()
        listOf(nearbyTransport, wifiDirectTransport, bluetoothTransport, localHotspotTransport).forEach {
            runCatching { it.stop() }
        }
        _activeTransport.value = null
    }

    suspend fun startLocalHotspotHostSession(
        localDisplayName: String,
        lowPowerMode: Boolean
    ): Result<TransportType> {
        return startWithMode(
            mode = TransportSelectionMode.LOCAL_HOTSPOT_ONLY,
            localDisplayName = localDisplayName,
            lowPowerMode = lowPowerMode
        )
    }

    suspend fun joinLocalHotspotAsClient(
        ssid: String,
        passphrase: String,
        localDisplayName: String? = null,
        lowPowerMode: Boolean? = null
    ) {
        localDisplayName?.let { lastDisplayName = it }
        lowPowerMode?.let { lastLowPowerMode = it }
        val current = _activeTransport.value
        if (current != null && current.transportType != TransportType.LOCAL_HOTSPOT) {
            runCatching { current.stop() }
        }
        _selectedMode.value = TransportSelectionMode.LOCAL_HOTSPOT_ONLY
        _activeTransport.value = localHotspotTransport
        localHotspotTransport.activateClientMode()
        localHotspotTransport.connectToLocalHotspot(ssid, passphrase)
    }

    suspend fun joinLocalHotspotGateway(
        hostIp: String? = null,
        localDisplayName: String? = null,
        lowPowerMode: Boolean? = null
    ) {
        localDisplayName?.let { lastDisplayName = it }
        lowPowerMode?.let { lastLowPowerMode = it }
        val current = _activeTransport.value
        if (current != null && current.transportType != TransportType.LOCAL_HOTSPOT) {
            runCatching { current.stop() }
        }
        _selectedMode.value = TransportSelectionMode.LOCAL_HOTSPOT_ONLY
        _activeTransport.value = localHotspotTransport
        localHotspotTransport.activateClientMode()
        localHotspotTransport.connectToGatewayHost(hostIp)
    }

    fun detectLocalHotspotGatewayIp(): String? = localHotspotTransport.detectJoinedWifiGatewayIp()

    suspend fun sendPayload(endpointId: String, bytes: ByteArray): Result<Unit> {
        val active = _activeTransport.value
            ?: return Result.failure(IllegalStateException("No active offline transport"))
        return active.sendPayload(endpointId, bytes)
    }

    suspend fun sendPayloadToEndpoints(endpointIds: List<String>, bytes: ByteArray): Int {
        val active = _activeTransport.value ?: return 0
        return active.sendPayloadToEndpoints(endpointIds, bytes)
    }

    suspend fun broadcastPayload(bytes: ByteArray, excludeEndpointId: String? = null) {
        _activeTransport.value?.broadcastPayload(bytes, excludeEndpointId)
    }

    suspend fun requestConnection(endpointId: String, localDisplayName: String): Result<Unit> {
        val active = _activeTransport.value
            ?: return Result.failure(IllegalStateException("No active offline transport"))
        return active.requestConnection(endpointId, localDisplayName)
    }

    suspend fun acceptConnection(endpointId: String): Result<Unit> {
        val active = _activeTransport.value
            ?: return Result.failure(IllegalStateException("No active offline transport"))
        return active.acceptConnection(endpointId)
    }

    suspend fun rejectConnection(endpointId: String) {
        _activeTransport.value?.rejectConnection(endpointId)
    }

    suspend fun disconnectEndpoint(endpointId: String) {
        _activeTransport.value?.disconnectEndpoint(endpointId)
    }

    suspend fun startDiscovery(lowPowerMode: Boolean) {
        _activeTransport.value?.startDiscovery(lowPowerMode)
    }

    suspend fun updateAdvertisedName(localDisplayName: String, lowPowerMode: Boolean) {
        lastDisplayName = localDisplayName
        lastLowPowerMode = lowPowerMode
        _activeTransport.value?.updateAdvertisedName(localDisplayName, lowPowerMode)
    }

    suspend fun refreshAdvertisingAndDiscovery(localDisplayName: String, lowPowerMode: Boolean) {
        lastDisplayName = localDisplayName
        lastLowPowerMode = lowPowerMode
        _activeTransport.value?.refreshAdvertisingAndDiscovery(localDisplayName, lowPowerMode)
    }

    fun buildHealthSnapshot(
        directPeerCount: Int,
        reachablePeerCount: Int,
        avgLatencyMs: Long?,
        minLatencyMs: Long? = null,
        maxLatencyMs: Long? = null
    ): TransportHealthSnapshot {
        val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return TransportHealthSnapshot(
            activeTransport = _activeTransport.value?.transportType,
            selectedMode = _selectedMode.value,
            isPlayServicesAvailable = nearbyTransport.isSupported(),
            isWifiEnabled = wifiMgr?.isWifiEnabled == true,
            isBluetoothEnabled = btMgr?.adapter?.isEnabled == true,
            directPeerCount = directPeerCount,
            reachablePeerCount = reachablePeerCount,
            avgLatencyMs = avgLatencyMs,
            lastSwitchReason = _lastSwitchReason.value,
            hotspotCredentials = _activeTransport.value?.takeIf {
                it.transportType == TransportType.LOCAL_HOTSPOT
            }?.let { localHotspotTransport.credentials.value },
            minLatencyMs = minLatencyMs,
            maxLatencyMs = maxLatencyMs
        )
    }

    companion object {
        private const val SWITCH_COOLDOWN_MS = 15_000L
    }
}
