package com.echo.offlinecommunications.core.transport

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import com.echo.offlinecommunications.core.protocol.EchoProtocol
import com.echo.offlinecommunications.domain.TransportType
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Direct device-to-device transport using Android WifiP2pManager + local TCP sockets.
 * Operates without any conventional Wi-Fi router or Google Play Services.
 */
@SuppressLint("MissingPermission")
class WifiDirectTransport(
    private val context: Context,
    private val permissionManager: EchoPermissionManager,
    private val logger: DiagnosticsLogger
) : EchoTransport {

    override val transportType: TransportType = TransportType.WIFI_DIRECT

    private val _state = MutableStateFlow(TransportState.IDLE)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val _connectedEndpointIds = MutableStateFlow<Set<String>>(emptySet())
    override val connectedEndpointIds: StateFlow<Set<String>> = _connectedEndpointIds.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val manager: WifiP2pManager? by lazy {
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    }
    private val wifiManager: WifiManager? by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    }

    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false
    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var discoveryJob: Job? = null
    private val sockets = ConcurrentHashMap<String, SocketLink>()
    private val discoveredDevices = ConcurrentHashMap<String, WifiP2pDevice>()
    @Volatile
    private var localAlias: String = "ECHO"
    @Volatile
    private var lastLowPowerMode: Boolean = false
    @Volatile
    private var wasGroupFormed: Boolean = false

    private class SocketLink(
        val endpointId: String,
        val socket: Socket,
        val output: DataOutputStream
    ) {
        @Volatile
        var readJob: Job? = null
    }

    override fun isSupported(): Boolean {
        return context.packageManager.hasSystemFeature("android.hardware.wifi.direct") &&
            manager != null &&
            (wifiManager?.isWifiEnabled == true)
    }

    override fun hasRequiredPermissions(): Boolean = permissionManager.audit().wifiDiscoveryGranted

    override suspend fun start(localDisplayName: String, lowPowerMode: Boolean): Result<Unit> {
        val p2p = manager ?: return Result.failure(IllegalStateException("WifiP2pManager unavailable"))
        if (!hasRequiredPermissions()) {
            _state.value = TransportState.ERROR
            return Result.failure(SecurityException("Missing Wi-Fi Direct discovery permissions"))
        }
        if (wifiManager?.isWifiEnabled != true) {
            _state.value = TransportState.UNAVAILABLE
            return Result.failure(IllegalStateException("Wi-Fi is turned off"))
        }

        localAlias = localDisplayName
        lastLowPowerMode = lowPowerMode
        wasGroupFormed = false
        _state.value = TransportState.STARTING
        channel = p2p.initialize(context, Looper.getMainLooper()) {
            logger.log("WFD", "Wi-Fi Direct channel disconnected", isError = true)
            _state.value = TransportState.RECONNECTING
        }
        registerReceiver()
        startDiscovery(lowPowerMode)
        _state.value = TransportState.ACTIVE
        logger.log("WFD", "Wi-Fi Direct transport started")
        return Result.success(Unit)
    }

    override suspend fun stop() {
        discoveryJob?.cancel()
        discoveryJob = null
        serverJob?.cancel()
        serverJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        sockets.values.toList().forEach { closeSocketIfCurrent(it.endpointId, it, "Transport stopped") }
        unregisterReceiver()
        runCatching {
            val ch = channel
            if (ch != null) {
                manager?.stopPeerDiscovery(ch, null)
                manager?.removeGroup(ch, null)
            }
        }
        channel = null
        discoveredDevices.clear()
        _connectedEndpointIds.value = emptySet()
        _state.value = TransportState.IDLE
        logger.log("WFD", "Wi-Fi Direct transport stopped")
    }

    override suspend fun startDiscovery(lowPowerMode: Boolean) {
        lastLowPowerMode = lowPowerMode
        val p2p = manager ?: return
        val ch = channel ?: return
        if (!hasRequiredPermissions()) return
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            val intervalMs = if (lowPowerMode) 25_000L else 12_000L
            while (isActive) {
                p2p.discoverPeers(
                    ch,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            logger.log("WFD", "Peer discovery initiated")
                        }

                        override fun onFailure(reason: Int) {
                            logger.log("WFD", "Peer discovery error code=$reason", isError = true)
                            if (reason != WifiP2pManager.BUSY) {
                                _events.tryEmit(
                                    TransportEvent.TransportError(
                                        TransportType.WIFI_DIRECT,
                                        if (!permissionManager.isSystemLocationEnabled()) {
                                            "Turn ON Location & Wi-Fi for Wi-Fi Direct discovery"
                                        } else {
                                            "Wi-Fi Direct discovery failed (code=$reason)"
                                        },
                                        recoverable = true
                                    )
                                )
                            }
                        }
                    }
                )
                delay(intervalMs)
            }
        }
    }

    override suspend fun refreshAdvertisingAndDiscovery(localDisplayName: String, lowPowerMode: Boolean) {
        localAlias = localDisplayName
        stopDiscovery()
        startDiscovery(lowPowerMode)
    }

    override suspend fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        val ch = channel ?: return
        runCatching { manager?.stopPeerDiscovery(ch, null) }
    }

    override suspend fun requestConnection(endpointId: String, localDisplayName: String): Result<Unit> {
        val p2p = manager ?: return Result.failure(IllegalStateException("WifiP2pManager unavailable"))
        val ch = channel ?: return Result.failure(IllegalStateException("Wi-Fi Direct not initialized"))
        val config = WifiP2pConfig().apply {
            deviceAddress = endpointId
        }
        val deferred = CompletableDeferred<Result<Unit>>()
        p2p.connect(
            ch,
            config,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    logger.log("WFD", "Wi-Fi P2P connect initiated to $endpointId")
                    deferred.complete(Result.success(Unit))
                }

                override fun onFailure(reason: Int) {
                    val err = "Wi-Fi P2P connect failed (code=$reason)"
                    logger.log("WFD", err, isError = true)
                    deferred.complete(Result.failure(IllegalStateException(err)))
                }
            }
        )
        return deferred.await()
    }

    override suspend fun acceptConnection(endpointId: String): Result<Unit> {
        // Socket connections on Wi-Fi Direct are authenticated at the ECHO X25519 handshake layer.
        return Result.success(Unit)
    }

    override suspend fun rejectConnection(endpointId: String) {
        disconnectEndpoint(endpointId)
    }

    override suspend fun disconnectEndpoint(endpointId: String) {
        sockets[endpointId]?.let { closeSocketIfCurrent(endpointId, it, "Disconnected by user") }
        if (endpointId.contains(":")) {
            // If called with pre-HELLO MAC endpointId, tear down any group sockets too
            sockets.values.toList().forEach { closeSocketIfCurrent(it.endpointId, it, "Wi-Fi Direct link disconnected") }
        }
        val ch = channel ?: return
        runCatching { manager?.removeGroup(ch, null) }
    }

    override suspend fun sendPayload(endpointId: String, bytes: ByteArray): Result<Unit> {
        val link = sockets[endpointId]
            ?: return Result.failure(IllegalStateException("No open Wi-Fi Direct socket for $endpointId"))
        return runCatching {
            synchronized(link.output) {
                link.output.writeInt(bytes.size)
                link.output.write(bytes)
                link.output.flush()
            }
        }.onFailure {
            logger.log("WFD", "Send failed to $endpointId: ${it.message}", isError = true)
            closeSocketIfCurrent(endpointId, link, "Socket write failure")
        }
    }

    override suspend fun broadcastPayload(bytes: ByteArray, excludeEndpointId: String?) {
        sockets.keys.filter { it != excludeEndpointId }.forEach { id ->
            sendPayload(id, bytes)
        }
    }

    fun createAutonomousGroup() {
        val ch = channel ?: return
        manager?.createGroup(
            ch,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    logger.log("WFD", "Autonomous Wi-Fi Direct group created")
                }

                override fun onFailure(reason: Int) {
                    logger.log("WFD", "Create group failed code=$reason", isError = true)
                }
            }
        )
    }

    private fun handleConnectionInfo(info: WifiP2pInfo) {
        if (!info.groupFormed) {
            if (wasGroupFormed) {
                wasGroupFormed = false
                logger.log("WFD", "Wi-Fi Direct group closed — resetting sockets and resuming discovery")
                sockets.values.toList().forEach { closeSocketIfCurrent(it.endpointId, it, "Wi-Fi Direct group closed") }
                scope.launch { startDiscovery(lastLowPowerMode) }
            }
            return
        }
        wasGroupFormed = true
        if (info.isGroupOwner) {
            startSocketServer()
        } else {
            val ownerHost = info.groupOwnerAddress?.hostAddress ?: return
            connectToGroupOwner(ownerHost)
        }
    }

    private fun startSocketServer() {
        if (serverJob?.isActive == true) return
        serverJob = scope.launch {
            runCatching {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(WFD_SOCKET_PORT))
                }
                serverSocket = ss
                logger.log("WFD", "Group Owner TCP server listening on port $WFD_SOCKET_PORT")
                while (isActive && !ss.isClosed) {
                    val client = ss.accept()
                    val remoteId = client.inetAddress?.hostAddress ?: "wfd-${System.currentTimeMillis()}"
                    attachSocket(remoteId, "WFD-$remoteId", client)
                }
            }.onFailure { ex ->
                if (isActive) {
                    logger.log("WFD", "Server socket error: ${ex.message}", isError = true)
                }
            }
        }
    }

    private fun connectToGroupOwner(host: String) {
        scope.launch {
            var attempt = 0
            while (isActive && attempt < 4 && !sockets.containsKey(host)) {
                attempt++
                val connected = runCatching {
                    val p2pNetwork = findLocalWifiNetwork()
                    val socket = p2pNetwork?.socketFactory?.createSocket() ?: Socket()
                    socket.connect(InetSocketAddress(host, WFD_SOCKET_PORT), 4000)
                    attachSocket(host, "WFD-GO-$host", socket)
                    true
                }.getOrElse {
                    logger.log("WFD", "GO connect attempt $attempt failed: ${it.message}")
                    false
                }
                if (connected) break
                delay(1200L * attempt)
            }
        }
    }

    private fun findLocalWifiNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                return net
            }
        }
        return null
    }

    private fun attachSocket(endpointId: String, displayName: String, socket: Socket) {
        runCatching { socket.tcpNoDelay = true }
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        val newLink = SocketLink(endpointId, socket, output)
        // Silently close any superseded socket so its closing readJob cannot tear down this new link.
        sockets.put(endpointId, newLink)?.let { old ->
            old.readJob?.cancel()
            runCatching { old.socket.close() }
        }
        val readJob = scope.launch {
            try {
                while (isActive) {
                    val len = input.readInt()
                    if (len <= 0 || len > EchoProtocol.MAX_PAYLOAD_BYTES + 64) {
                        throw IllegalArgumentException("Invalid WFD frame size: $len")
                    }
                    val data = ByteArray(len)
                    input.readFully(data)
                    _events.tryEmit(
                        TransportEvent.PayloadReceived(
                            endpointId = endpointId,
                            transportType = TransportType.WIFI_DIRECT,
                            data = data
                        )
                    )
                }
            } catch (_: EOFException) {
                closeSocketIfCurrent(endpointId, newLink, "Peer closed socket")
            } catch (ex: Exception) {
                if (isActive) {
                    closeSocketIfCurrent(endpointId, newLink, ex.message ?: "Socket read error")
                }
            }
        }

        newLink.readJob = readJob
        _connectedEndpointIds.value = sockets.keys.toSet()
        logger.log("WFD", "Socket link established with $endpointId")
        _events.tryEmit(
            TransportEvent.ConnectionEstablished(
                endpointId = endpointId,
                endpointName = displayName,
                transportType = TransportType.WIFI_DIRECT
            )
        )
    }

    private fun closeSocketIfCurrent(endpointId: String, expectedLink: SocketLink, reason: String) {
        if (!sockets.remove(endpointId, expectedLink)) return
        expectedLink.readJob?.cancel()
        runCatching { expectedLink.socket.close() }
        _connectedEndpointIds.value = sockets.keys.toSet()
        _events.tryEmit(TransportEvent.Disconnected(endpointId, TransportType.WIFI_DIRECT, reason))
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(p2pReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(p2pReceiver) }
        receiverRegistered = false
    }

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val ch = channel ?: return
            when (action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        _state.value = TransportState.UNAVAILABLE
                        logger.log("WFD", "Wi-Fi P2P disabled", isError = true)
                    } else if (_state.value == TransportState.UNAVAILABLE) {
                        _state.value = TransportState.ACTIVE
                    }
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    if (!hasRequiredPermissions()) return
                    manager?.requestPeers(ch) { peerList ->
                        val currentIds = peerList.deviceList.map { it.deviceAddress }.toSet()
                        val previousIds = discoveredDevices.keys.toSet()
                        (previousIds - currentIds).forEach { lostId ->
                            discoveredDevices.remove(lostId)
                            _events.tryEmit(TransportEvent.EndpointLost(lostId, TransportType.WIFI_DIRECT))
                        }
                        peerList.deviceList.forEach { dev ->
                            discoveredDevices[dev.deviceAddress] = dev
                            _events.tryEmit(
                                TransportEvent.EndpointDiscovered(
                                    DiscoveredEndpoint(
                                        endpointId = dev.deviceAddress,
                                        advertisedName = dev.deviceName.ifBlank { dev.deviceAddress },
                                        transportType = TransportType.WIFI_DIRECT
                                    )
                                )
                            )
                        }
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    manager?.requestConnectionInfo(ch) { info ->
                        if (info != null) {
                            handleConnectionInfo(info)
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val WFD_SOCKET_PORT = 45882
    }
}
