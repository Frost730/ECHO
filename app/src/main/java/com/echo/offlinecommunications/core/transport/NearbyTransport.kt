package com.echo.offlinecommunications.core.transport

import android.content.Context
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import com.echo.offlinecommunications.domain.TransportType
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Primary offline transport backed by Google Nearby Connections API.
 * Uses P2P_CLUSTER for multi-peer group communications and optionally P2P_POINT_TO_POINT
 * for high-bandwidth private sessions.
 *
 * Awaits GMS Task completions and serializes start/stop/discovery transitions so
 * repeated scans and session restarts reliably re-discover nearby peers.
 */
class NearbyTransport(
    private val context: Context,
    private val permissionManager: EchoPermissionManager,
    private val logger: DiagnosticsLogger
) : EchoTransport {

    override val transportType: TransportType = TransportType.NEARBY

    private val _state = MutableStateFlow(TransportState.IDLE)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val _connectedEndpointIds = MutableStateFlow<Set<String>>(emptySet())
    override val connectedEndpointIds: StateFlow<Set<String>> = _connectedEndpointIds.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val endpointNames = ConcurrentHashMap<String, String>()
    private val pendingLostJobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var currentStrategy: Strategy = Strategy.P2P_CLUSTER
    @Volatile
    private var isAdvertising = false
    @Volatile
    private var isDiscovering = false
    @Volatile
    private var localName: String = "ECHO"
    @Volatile
    private var lastLowPowerMode: Boolean = false
    @Volatile
    private var lastDiscoveryStartMs: Long = 0L

    private val connectionsClient: ConnectionsClient by lazy {
        Nearby.getConnectionsClient(context)
    }

    override fun isSupported(): Boolean {
        val status = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        }.getOrDefault(ConnectionResult.SERVICE_MISSING)
        return status == ConnectionResult.SUCCESS
    }

    override fun hasRequiredPermissions(): Boolean {
        val audit = permissionManager.audit()
        return (audit.bluetoothGranted || audit.wifiDiscoveryGranted) &&
            permissionManager.hasNearbyLocationPermissions()
    }

    fun setStrategy(usePointToPoint: Boolean) {
        currentStrategy = if (usePointToPoint) Strategy.P2P_POINT_TO_POINT else Strategy.P2P_CLUSTER
    }

    override suspend fun start(localDisplayName: String, lowPowerMode: Boolean): Result<Unit> =
        lifecycleMutex.withLock {
            if (!isSupported()) {
                _state.value = TransportState.UNAVAILABLE
                return Result.failure(IllegalStateException("Google Play Services unavailable"))
            }
            if (!hasRequiredPermissions()) {
                _state.value = TransportState.ERROR
                return Result.failure(SecurityException("Missing Nearby Bluetooth/Wi-Fi permissions"))
            }
            localName = localDisplayName
            lastLowPowerMode = lowPowerMode
            _state.value = TransportState.STARTING

            // Ensure any previous session state in Play Services ClientProxy is completely cleared first.
            stopInternal()
            delay(180L)

            if (!permissionManager.isSystemLocationEnabled()) {
                logger.log("NEARBY", "System Location toggle is OFF — Nearby BLE/Wi-Fi discovery may fail", isError = true)
            }

            val advResult = startAdvertisingInternal(localDisplayName, lowPowerMode)
            val discResult = startDiscoveryInternal(lowPowerMode)

            return if (advResult.isSuccess && discResult.isSuccess) {
                _state.value = TransportState.ACTIVE
                logger.log("NEARBY", "Started Nearby (${currentStrategyName()}, lowPower=$lowPowerMode)")
                Result.success(Unit)
            } else {
                stopInternal()
                _state.value = TransportState.ERROR
                val err = discResult.exceptionOrNull() ?: advResult.exceptionOrNull()
                    ?: IllegalStateException("Nearby start failed")
                Result.failure(err)
            }
        }

    private suspend fun startAdvertisingInternal(name: String, lowPowerMode: Boolean): Result<Unit> {
        if (isAdvertising) {
            runCatching { connectionsClient.stopAdvertising() }
            isAdvertising = false
            delay(150L)
        }
        val options = AdvertisingOptions.Builder()
            .setStrategy(currentStrategy)
            .setLowPower(lowPowerMode)
            .build()

        val res = connectionsClient
            .startAdvertising(name, SERVICE_ID, connectionLifecycleCallback, options)
            .awaitTask()

        return if (res.isSuccess) {
            isAdvertising = true
            Result.success(Unit)
        } else {
            val code = (res.exceptionOrNull() as? ApiException)?.statusCode
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
                isAdvertising = true
                Result.success(Unit)
            } else {
                logger.log("NEARBY", "Advertising failed: ${res.exceptionOrNull()?.message}", isError = true)
                res.map { }
            }
        }
    }

    override suspend fun startDiscovery(lowPowerMode: Boolean) {
        lastLowPowerMode = lowPowerMode
        lifecycleMutex.withLock {
            startDiscoveryInternal(lowPowerMode)
        }
    }

    override suspend fun updateAdvertisedName(localDisplayName: String, lowPowerMode: Boolean): Result<Unit> =
        lifecycleMutex.withLock {
            if (_state.value != TransportState.ACTIVE) return@withLock Result.success(Unit)
            if (localName == localDisplayName && isAdvertising) return@withLock Result.success(Unit)
            localName = localDisplayName
            lastLowPowerMode = lowPowerMode
            startAdvertisingInternal(localDisplayName, lowPowerMode)
        }

    override suspend fun refreshAdvertisingAndDiscovery(localDisplayName: String, lowPowerMode: Boolean) {
        lifecycleMutex.withLock {
            if (_state.value != TransportState.ACTIVE) return@withLock
            localName = localDisplayName
            lastLowPowerMode = lowPowerMode
            startAdvertisingInternal(localDisplayName, lowPowerMode)
            startDiscoveryInternal(lowPowerMode || _connectedEndpointIds.value.isNotEmpty())
        }
    }

    private fun scheduleDiscoveryResumeAfterLinkEvent(delayMs: Long = 1200L) {
        scope.launch {
            delay(delayMs)
            lifecycleMutex.withLock {
                if (_state.value == TransportState.ACTIVE && !isDiscovering) {
                    val lowPower = lastLowPowerMode || _connectedEndpointIds.value.isNotEmpty()
                    startDiscoveryInternal(lowPower)
                }
            }
        }
    }

    private suspend fun startDiscoveryInternal(lowPowerMode: Boolean): Result<Unit> {
        if (!isSupported() || !hasRequiredPermissions()) {
            return Result.failure(IllegalStateException("Nearby unavailable or permissions missing"))
        }
        if (isDiscovering) {
            val now = System.currentTimeMillis()
            if (now - lastDiscoveryStartMs < 2500L) {
                logger.log("NEARBY", "Discovery already active; skipping rapid restart")
                return Result.success(Unit)
            }
            runCatching { connectionsClient.stopDiscovery() }
            isDiscovering = false
            delay(250L)
        }
        val options = DiscoveryOptions.Builder()
            .setStrategy(currentStrategy)
            .setLowPower(lowPowerMode)
            .build()

        val res = connectionsClient
            .startDiscovery(SERVICE_ID, endpointDiscoveryCallback, options)
            .awaitTask()

        return if (res.isSuccess) {
            isDiscovering = true
            lastDiscoveryStartMs = System.currentTimeMillis()
            logger.log("NEARBY", "Discovery active (${currentStrategyName()})")
            Result.success(Unit)
        } else {
            val code = (res.exceptionOrNull() as? ApiException)?.statusCode
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) {
                isDiscovering = true
                Result.success(Unit)
            } else {
                val apiCode = (res.exceptionOrNull() as? ApiException)?.statusCode
                val isPermissionOrLocation = apiCode == 8034 || apiCode == 8030 || apiCode == 8031 || apiCode == 8032 || apiCode == 8033 || apiCode == 8035 || apiCode == 8036
                val msg = when {
                    !permissionManager.isSystemLocationEnabled() ->
                        "Turn ON phone Location toggle (Settings > Location) for Nearby discovery"
                    isPermissionOrLocation ->
                        "Grant Location & Nearby permissions (code=$apiCode)"
                    else -> res.exceptionOrNull()?.message ?: "Unknown discovery error"
                }
                logger.log("NEARBY", "Discovery failed: $msg", isError = true)
                _events.tryEmit(
                    TransportEvent.TransportError(
                        TransportType.NEARBY,
                        msg,
                        recoverable = !isPermissionOrLocation && permissionManager.isSystemLocationEnabled()
                    )
                )
                res.map { }
            }
        }
    }

    override suspend fun stopDiscovery() {
        lifecycleMutex.withLock {
            if (isDiscovering) {
                runCatching { connectionsClient.stopDiscovery() }
                isDiscovering = false
                delay(150L)
            }
        }
    }

    override suspend fun stop() {
        lifecycleMutex.withLock {
            stopInternal()
            _state.value = TransportState.IDLE
            logger.log("NEARBY", "Nearby transport stopped")
        }
    }

    private suspend fun stopInternal() {
        pendingLostJobs.values.forEach { it.cancel() }
        pendingLostJobs.clear()
        runCatching {
            if (isAdvertising) connectionsClient.stopAdvertising()
        }
        runCatching {
            if (isDiscovering) connectionsClient.stopDiscovery()
        }
        runCatching {
            connectionsClient.stopAllEndpoints()
        }
        delay(200L)
        isAdvertising = false
        isDiscovering = false
        endpointNames.clear()
        _connectedEndpointIds.value = emptySet()
    }

    override suspend fun requestConnection(endpointId: String, localDisplayName: String): Result<Unit> {
        // Pause active BLE/Wi-Fi discovery during connection setup to avoid BLE/BT radio contention
        // (common cause of operationResultCode 3513 / ConnectBleSocket failure in Airplane Mode).
        val wasDiscovering = isDiscovering
        if (wasDiscovering) {
            stopDiscovery()
            delay(250L)
        }

        var res = connectionsClient
            .requestConnection(localDisplayName, endpointId, connectionLifecycleCallback)
            .awaitTask()

        if (res.isFailure) {
            val code = (res.exceptionOrNull() as? ApiException)?.statusCode
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT) {
                _connectedEndpointIds.value = _connectedEndpointIds.value + endpointId
                _events.tryEmit(
                    TransportEvent.ConnectionEstablished(
                        endpointId,
                        endpointNames[endpointId] ?: endpointId,
                        TransportType.NEARBY
                    )
                )
                return Result.success(Unit)
            }
            // Retry once after radio settle if BLE/BT setup collided
            delay(500L)
            res = connectionsClient
                .requestConnection(localDisplayName, endpointId, connectionLifecycleCallback)
                .awaitTask()
        }

        return if (res.isSuccess) {
            logger.log("NEARBY", "Connection requested to $endpointId")
            Result.success(Unit)
        } else {
            if (wasDiscovering) {
                scope.launch { startDiscovery(lastLowPowerMode) }
            }
            logger.log("NEARBY", "Connection request failed ($endpointId): ${res.exceptionOrNull()?.message}", isError = true)
            res.map { }
        }
    }

    override suspend fun acceptConnection(endpointId: String): Result<Unit> {
        val res = connectionsClient.acceptConnection(endpointId, payloadCallback).awaitTask()
        return if (res.isSuccess) {
            Result.success(Unit)
        } else {
            logger.log("NEARBY", "Accept failed ($endpointId): ${res.exceptionOrNull()?.message}", isError = true)
            res.map { }
        }
    }

    override suspend fun rejectConnection(endpointId: String) {
        runCatching { connectionsClient.rejectConnection(endpointId).awaitTask() }
        logger.log("NEARBY", "Rejected connection $endpointId")
    }

    override suspend fun disconnectEndpoint(endpointId: String) {
        runCatching { connectionsClient.disconnectFromEndpoint(endpointId) }
        _connectedEndpointIds.value = _connectedEndpointIds.value - endpointId
        endpointNames.remove(endpointId)
        _events.tryEmit(TransportEvent.Disconnected(endpointId, TransportType.NEARBY, "Disconnected by user"))
    }

    override suspend fun sendPayload(endpointId: String, bytes: ByteArray): Result<Unit> {
        if (bytes.size > MAX_BYTES_PAYLOAD) {
            return Result.failure(IllegalArgumentException("Payload ${bytes.size} exceeds Nearby BYTES limit"))
        }
        if (!_connectedEndpointIds.value.contains(endpointId)) {
            return Result.failure(IllegalStateException("Endpoint $endpointId not connected"))
        }
        return connectionsClient.sendPayload(endpointId, Payload.fromBytes(bytes)).awaitTask().map { }
    }

    override suspend fun sendPayloadToEndpoints(endpointIds: List<String>, bytes: ByteArray): Int {
        if (bytes.size > MAX_BYTES_PAYLOAD) return 0
        val activeTargets = endpointIds.filter { _connectedEndpointIds.value.contains(it) }
        if (activeTargets.isEmpty()) return 0
        if (activeTargets.size == 1) {
            return if (sendPayload(activeTargets.first(), bytes).isSuccess) 1 else 0
        }
        val res = connectionsClient.sendPayload(activeTargets, Payload.fromBytes(bytes)).awaitTask()
        return if (res.isSuccess) activeTargets.size else 0
    }

    override suspend fun broadcastPayload(bytes: ByteArray, excludeEndpointId: String?) {
        val targets = _connectedEndpointIds.value.filter { it != excludeEndpointId }
        if (targets.isEmpty() || bytes.size > MAX_BYTES_PAYLOAD) return
        connectionsClient.sendPayload(targets, Payload.fromBytes(bytes))
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            pendingLostJobs.remove(endpointId)?.cancel()
            endpointNames[endpointId] = info.endpointName
            logger.log("NEARBY", "Discovered ${info.endpointName} ($endpointId)")
            _events.tryEmit(
                TransportEvent.EndpointDiscovered(
                    DiscoveredEndpoint(
                        endpointId = endpointId,
                        advertisedName = info.endpointName,
                        transportType = TransportType.NEARBY
                    )
                )
            )
        }

        override fun onEndpointLost(endpointId: String) {
            // Debounce transient WifiLan mDNS flaps so devices don't flicker away mid-tap.
            pendingLostJobs.remove(endpointId)?.cancel()
            pendingLostJobs[endpointId] = scope.launch {
                delay(LOST_ENDPOINT_DEBOUNCE_MS)
                pendingLostJobs.remove(endpointId)
                logger.log("NEARBY", "Lost endpoint $endpointId")
                _events.tryEmit(TransportEvent.EndpointLost(endpointId, TransportType.NEARBY))
            }
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            pendingLostJobs.remove(endpointId)?.cancel()
            endpointNames[endpointId] = info.endpointName
            logger.log(
                "NEARBY",
                "Connection initiated with ${info.endpointName}, authDigits=${info.authenticationDigits}"
            )
            // Require explicit verification of matching authenticationDigits before trust.
            _events.tryEmit(
                TransportEvent.ConnectionInitiated(
                    endpointId = endpointId,
                    endpointName = info.endpointName,
                    transportType = TransportType.NEARBY,
                    verificationDigits = info.authenticationDigits,
                    isIncoming = info.isIncomingConnection
                )
            )
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            val name = endpointNames[endpointId] ?: endpointId
            when (result.status.statusCode) {
                ConnectionsStatusCodes.STATUS_OK -> {
                    _connectedEndpointIds.value = _connectedEndpointIds.value + endpointId
                    logger.log("NEARBY", "Connected to $name ($endpointId)")
                    _events.tryEmit(
                        TransportEvent.ConnectionEstablished(endpointId, name, TransportType.NEARBY)
                    )
                    scheduleDiscoveryResumeAfterLinkEvent(1500L)
                }
                ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED -> {
                    logger.log("NEARBY", "Connection rejected by $name")
                    _events.tryEmit(
                        TransportEvent.ConnectionFailed(endpointId, TransportType.NEARBY, "Rejected")
                    )
                    scheduleDiscoveryResumeAfterLinkEvent(1000L)
                }
                else -> {
                    logger.log("NEARBY", "Connection failed ($endpointId): ${result.status.statusMessage}", isError = true)
                    _events.tryEmit(
                        TransportEvent.ConnectionFailed(
                            endpointId,
                            TransportType.NEARBY,
                            result.status.statusMessage ?: "Code ${result.status.statusCode}"
                        )
                    )
                    scheduleDiscoveryResumeAfterLinkEvent(1000L)
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            _connectedEndpointIds.value = _connectedEndpointIds.value - endpointId
            val name = endpointNames.remove(endpointId) ?: endpointId
            logger.log("NEARBY", "Disconnected from $name ($endpointId)")
            _events.tryEmit(
                TransportEvent.Disconnected(endpointId, TransportType.NEARBY, "Peer disconnected")
            )
            scheduleDiscoveryResumeAfterLinkEvent(800L)
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val bytes = payload.asBytes() ?: return
                _events.tryEmit(
                    TransportEvent.PayloadReceived(
                        endpointId = endpointId,
                        transportType = TransportType.NEARBY,
                        data = bytes
                    )
                )
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            // BYTES payloads arrive atomically in onPayloadReceived.
        }
    }

    private suspend fun <T> Task<T>.awaitTask(): Result<T> {
        val deferred = CompletableDeferred<Result<T>>()
        addOnSuccessListener { result -> deferred.complete(Result.success(result)) }
        addOnFailureListener { ex -> deferred.complete(Result.failure(ex)) }
        addOnCanceledListener {
            deferred.complete(Result.failure(IllegalStateException("Task cancelled")))
        }
        return deferred.await()
    }

    private fun currentStrategyName(): String =
        if (currentStrategy == Strategy.P2P_POINT_TO_POINT) "P2P_POINT_TO_POINT" else "P2P_CLUSTER"

    companion object {
        const val SERVICE_ID = "com.echo.offlinecommunications.nearby.v1"
        private const val MAX_BYTES_PAYLOAD = 32_768
        private const val LOST_ENDPOINT_DEBOUNCE_MS = 8_000L
    }
}
