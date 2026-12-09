package com.echo.offlinecommunications.core.transport

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import com.echo.offlinecommunications.core.protocol.EchoProtocol
import com.echo.offlinecommunications.domain.HotspotCredentials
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Local-Only Wi-Fi Hotspot transport without internet routing.
 *
 * Host mode uses WifiManager.startLocalOnlyHotspot() and exposes SSID/passphrase + QR credentials
 * along with a local TCP server socket.
 * Client mode connects via Android 10+ WifiNetworkSpecifier (without NET_CAPABILITY_INTERNET)
 * or directly to the local gateway socket if the user joined via system Wi-Fi / QR scanner.
 */
@SuppressLint("MissingPermission")
class LocalHotspotTransport(
    private val context: Context,
    private val permissionManager: EchoPermissionManager,
    private val logger: DiagnosticsLogger
) : EchoTransport {

    override val transportType: TransportType = TransportType.LOCAL_HOTSPOT

    private val _state = MutableStateFlow(TransportState.IDLE)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val _connectedEndpointIds = MutableStateFlow<Set<String>>(emptySet())
    override val connectedEndpointIds: StateFlow<Set<String>> = _connectedEndpointIds.asStateFlow()

    private val _credentials = MutableStateFlow<HotspotCredentials?>(null)
    val credentials: StateFlow<HotspotCredentials?> = _credentials.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wifiManager: WifiManager? by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    }
    private val connectivityManager: ConnectivityManager? by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var boundNetwork: Network? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val links = ConcurrentHashMap<String, HotspotLink>()
    @Volatile
    private var isHostRole = false

    private class HotspotLink(
        val endpointId: String,
        val socket: Socket,
        val output: DataOutputStream
    ) {
        @Volatile
        var readJob: Job? = null
    }

    override fun isSupported(): Boolean = wifiManager != null

    override fun hasRequiredPermissions(): Boolean = permissionManager.audit().wifiDiscoveryGranted

    override suspend fun start(localDisplayName: String, lowPowerMode: Boolean): Result<Unit> {
        if (!isSupported()) {
            _state.value = TransportState.UNAVAILABLE
            return Result.failure(IllegalStateException("Wi-Fi hardware unavailable"))
        }
        if (!hasRequiredPermissions()) {
            _state.value = TransportState.ERROR
            return Result.failure(SecurityException("Missing Wi-Fi/Location permissions for Local Hotspot"))
        }
        _state.value = TransportState.STARTING
        startLocalHotspotHost()
        return Result.success(Unit)
    }

    fun startLocalHotspotHost() {
        val wm = wifiManager ?: return
        if (hotspotReservation != null && _credentials.value != null) return
        releaseNetworkCallback()
        isHostRole = true
        _state.value = TransportState.STARTING

        runCatching {
            wm.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                        if (reservation == null) {
                            _state.value = TransportState.ERROR
                            return
                        }
                        hotspotReservation = reservation
                        val (ssid, pass) = extractCredentials(reservation)
                        val hostIp = resolveSoftApIpAddress() ?: "192.168.43.1"
                        _credentials.value = HotspotCredentials(
                            ssid = ssid,
                            passphrase = pass,
                            hostAddress = hostIp,
                            port = HOTSPOT_PORT,
                            isLocalOnly = true
                        )
                        startServerSocket()
                        _state.value = TransportState.ACTIVE
                        logger.log("HOTSPOT", "Local-only hotspot started (SSID=$ssid, no internet)")
                    }

                    override fun onStopped() {
                        logger.log("HOTSPOT", "Local-only hotspot stopped by system")
                        _credentials.value = null
                        _state.value = TransportState.IDLE
                    }

                    override fun onFailed(reason: Int) {
                        isHostRole = false
                        val hint = when (reason) {
                            WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE ->
                                "Turn OFF system Portable Hotspot / Tethering first"
                            WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED ->
                                "Hotspot disallowed by device policy"
                            WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL ->
                                "No Wi-Fi channel available; ensure Wi-Fi & Location are ON"
                            else -> "Ensure Wi-Fi & Location are ON (code=$reason)"
                        }
                        logger.log("HOTSPOT", "startLocalOnlyHotspot failed code=$reason ($hint)", isError = true)
                        _state.value = TransportState.ERROR
                        _events.tryEmit(
                            TransportEvent.TransportError(
                                TransportType.LOCAL_HOTSPOT,
                                "Local hotspot failed: $hint",
                                recoverable = true
                            )
                        )
                    }
                },
                Handler(Looper.getMainLooper())
            )
        }.onFailure { ex ->
            logger.log("HOTSPOT", "startLocalOnlyHotspot threw: ${ex.message}", isError = true)
            _state.value = TransportState.ERROR
        }
    }

    fun activateClientMode() {
        isHostRole = false
        stopHostReservationOnly()
        _state.value = TransportState.ACTIVE
    }

    /**
     * Connects to another device's ECHO Local-Only Hotspot via WifiNetworkSpecifier (API 29+).
     * Explicitly marks this request as local-only (no NET_CAPABILITY_INTERNET).
     */
    fun connectToLocalHotspot(ssid: String, passphrase: String) {
        val cm = connectivityManager ?: return
        // Release local-only SoftAP host reservation before connecting as a Wi-Fi STA client.
        stopHostReservationOnly()
        releaseNetworkCallback()

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(passphrase)
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                boundNetwork = network
                val linkProps = cm.getLinkProperties(network)
                val gatewayIp = resolveGatewayIp(linkProps) ?: "192.168.43.1"
                logger.log("HOTSPOT", "Joined local hotspot $ssid, connecting to $gatewayIp:$HOTSPOT_PORT")
                connectClientSocket(network, gatewayIp, HOTSPOT_PORT)
            }

            override fun onUnavailable() {
                logger.log("HOTSPOT", "Local hotspot $ssid unavailable or cancelled", isError = true)
                _events.tryEmit(
                    TransportEvent.ConnectionFailed(ssid, TransportType.LOCAL_HOTSPOT, "Hotspot unavailable")
                )
            }

            override fun onLost(network: Network) {
                if (boundNetwork == network) {
                    boundNetwork = null
                    val hadLinks = links.isNotEmpty()
                    links.values.toList().forEach { closeLinkIfCurrent(it.endpointId, it, "Hotspot network lost") }
                    if (!isHostRole && hadLinks) {
                        notifyHotspotHostDropped("Hotspot network lost")
                    }
                }
            }
        }
        networkCallback = cb
        cm.requestNetwork(request, cb)
    }

    /**
     * Connects directly to an already-joined local hotspot gateway IP (e.g., joined via QR/system settings),
     * automatically binding to the active Wi-Fi network so cellular data does not hijack the local socket.
     */
    fun connectToGatewayHost(hostIp: String? = null, port: Int = HOTSPOT_PORT) {
        val (wifiNet, detectedGw) = detectJoinedWifiNetworkAndGateway()
        val targetNetwork = boundNetwork ?: wifiNet
        val targetIp = hostIp?.takeIf { it.isNotBlank() } ?: detectedGw ?: "192.168.43.1"
        connectClientSocket(targetNetwork, targetIp, port)
    }

    fun detectJoinedWifiGatewayIp(): String? = detectJoinedWifiNetworkAndGateway(localOnlyOnly = true).second

    private fun detectJoinedWifiNetworkAndGateway(localOnlyOnly: Boolean = false): Pair<Network?, String?> {
        val cm = connectivityManager ?: return null to null
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks.toList().ifEmpty { listOfNotNull(cm.activeNetwork) }
        var fallbackWifiNet: Network? = null
        var fallbackGw: String? = null
        for (net in networks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val gw = resolveGatewayIp(cm.getLinkProperties(net))
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && gw != null) {
                return net to gw
            }
            if (!localOnlyOnly) {
                if (fallbackWifiNet == null) fallbackWifiNet = net
                if (fallbackGw == null && gw != null) fallbackGw = gw
            }
        }
        return if (localOnlyOnly) null to null else fallbackWifiNet to fallbackGw
    }

    private fun connectClientSocket(network: Network?, hostIp: String, port: Int) {
        scope.launch {
            runCatching {
                val socket = network?.socketFactory?.createSocket() ?: Socket()
                socket.connect(InetSocketAddress(hostIp, port), 5000)
                attachSocket(hostIp, "Hotspot-Host-$hostIp", socket)
                _state.value = TransportState.ACTIVE
            }.onFailure { ex ->
                logger.log("HOTSPOT", "Client socket connect failed ($hostIp): ${ex.message}", isError = true)
                _events.tryEmit(
                    TransportEvent.ConnectionFailed(
                        hostIp,
                        TransportType.LOCAL_HOTSPOT,
                        ex.message ?: "Socket connect failed"
                    )
                )
            }
        }
    }

    override suspend fun stop() {
        isHostRole = false
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        links.values.toList().forEach { closeLinkIfCurrent(it.endpointId, it, "Hotspot stopped") }
        runCatching { hotspotReservation?.close() }
        hotspotReservation = null
        releaseNetworkCallback()
        _credentials.value = null
        _connectedEndpointIds.value = emptySet()
        _state.value = TransportState.IDLE
        logger.log("HOTSPOT", "Local hotspot transport stopped")
    }

    override suspend fun startDiscovery(lowPowerMode: Boolean) {
        // Local-only hotspot uses credential/QR pairing rather than passive scanning.
    }

    override suspend fun stopDiscovery() = Unit

    override suspend fun requestConnection(endpointId: String, localDisplayName: String): Result<Unit> {
        connectToGatewayHost(endpointId, HOTSPOT_PORT)
        return Result.success(Unit)
    }

    override suspend fun acceptConnection(endpointId: String): Result<Unit> = Result.success(Unit)

    override suspend fun rejectConnection(endpointId: String) {
        disconnectEndpoint(endpointId)
    }

    override suspend fun disconnectEndpoint(endpointId: String) {
        val current = links[endpointId] ?: return
        closeLinkIfCurrent(endpointId, current, "Disconnected by user")
    }

    override suspend fun sendPayload(endpointId: String, bytes: ByteArray): Result<Unit> {
        val link = links[endpointId]
            ?: return Result.failure(IllegalStateException("No hotspot socket for $endpointId"))
        return runCatching {
            synchronized(link.output) {
                link.output.writeInt(bytes.size)
                link.output.write(bytes)
                link.output.flush()
            }
        }.onFailure {
            closeLinkIfCurrent(endpointId, link, "Hotspot write error")
        }
    }

    override suspend fun broadcastPayload(bytes: ByteArray, excludeEndpointId: String?) {
        links.keys.filter { it != excludeEndpointId }.forEach { id ->
            sendPayload(id, bytes)
        }
    }

    private fun startServerSocket() {
        if (acceptJob?.isActive == true) return
        acceptJob = scope.launch {
            runCatching {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(HOTSPOT_PORT))
                }
                serverSocket = ss
                logger.log("HOTSPOT", "Local hotspot TCP server listening on port $HOTSPOT_PORT")
                while (isActive && !ss.isClosed) {
                    val client = ss.accept()
                    val remoteId = client.inetAddress?.hostAddress ?: "hs-${System.currentTimeMillis()}"
                    attachSocket(remoteId, "Hotspot-$remoteId", client)
                }
            }.onFailure { ex ->
                if (isActive) {
                    logger.log("HOTSPOT", "Server socket closed: ${ex.message}")
                }
            }
        }
    }

    private fun attachSocket(endpointId: String, displayName: String, socket: Socket) {
        runCatching { socket.tcpNoDelay = true }
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        val newLink = HotspotLink(endpointId, socket, output)
        // Replace any superseded socket quietly so its closing readJob cannot tear down this new link.
        links.put(endpointId, newLink)?.let { old ->
            old.readJob?.cancel()
            runCatching { old.socket.close() }
        }
        val readJob = scope.launch {
            try {
                while (isActive) {
                    val len = input.readInt()
                    if (len <= 0 || len > EchoProtocol.MAX_PAYLOAD_BYTES + 64) {
                        throw IllegalArgumentException("Invalid hotspot frame length $len")
                    }
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    _events.tryEmit(
                        TransportEvent.PayloadReceived(
                            endpointId = endpointId,
                            transportType = TransportType.LOCAL_HOTSPOT,
                            data = buf
                        )
                    )
                }
            } catch (_: EOFException) {
                closeLinkIfCurrent(endpointId, newLink, "Peer closed hotspot socket")
            } catch (ex: Exception) {
                if (isActive) {
                    closeLinkIfCurrent(endpointId, newLink, ex.message ?: "Hotspot read error")
                }
            }
        }
        newLink.readJob = readJob
        _connectedEndpointIds.value = links.keys.toSet()
        _events.tryEmit(
            TransportEvent.ConnectionEstablished(endpointId, displayName, TransportType.LOCAL_HOTSPOT)
        )
    }

    private fun closeLinkIfCurrent(endpointId: String, expectedLink: HotspotLink, reason: String) {
        if (!links.remove(endpointId, expectedLink)) return
        expectedLink.readJob?.cancel()
        runCatching { expectedLink.socket.close() }
        _connectedEndpointIds.value = links.keys.toSet()
        _events.tryEmit(TransportEvent.Disconnected(endpointId, TransportType.LOCAL_HOTSPOT, reason))
        val unintentionalClientDrop = !isHostRole &&
            links.isEmpty() &&
            reason != "Disconnected by user" &&
            reason != "Hotspot stopped" &&
            reason != "Hotspot network lost"
        if (unintentionalClientDrop) {
            notifyHotspotHostDropped(reason)
        }
    }

    private fun notifyHotspotHostDropped(reason: String) {
        _state.value = TransportState.RECONNECTING
        releaseNetworkCallback()
        _events.tryEmit(
            TransportEvent.TransportError(
                TransportType.LOCAL_HOTSPOT,
                "$HOST_DROPPED_PREFIX ($reason) — switching to offline P2P fallback",
                recoverable = true
            )
        )
    }

    private fun stopHostReservationOnly() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { hotspotReservation?.close() }
        hotspotReservation = null
        _credentials.value = null
    }

    private fun releaseNetworkCallback() {
        val cb = networkCallback ?: return
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        networkCallback = null
        boundNetwork = null
    }

    private fun extractCredentials(reservation: WifiManager.LocalOnlyHotspotReservation): Pair<String, String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val softAp = reservation.softApConfiguration
            val ssid = softAp.ssid ?: "ECHO-LOCAL"
            val pass = softAp.passphrase ?: ""
            ssid to pass
        } else {
            @Suppress("DEPRECATION")
            val cfg = reservation.wifiConfiguration
            val ssid = cfg?.SSID ?: "ECHO-LOCAL"
            val pass = cfg?.preSharedKey ?: ""
            ssid to pass
        }
    }

    private fun resolveSoftApIpAddress(): String? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val preferred = ifaces.filter { iface ->
                val name = iface.name.lowercase()
                iface.isUp && !iface.isLoopback &&
                    (name.contains("ap") || name.contains("wlan") || name.contains("swlan"))
            }
            for (iface in preferred) {
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.")) return ip
                    }
                }
            }
            null
        }.getOrNull()
    }

    private fun resolveGatewayIp(linkProperties: LinkProperties?): String? {
        val routes = linkProperties?.routes ?: return null
        for (route in routes) {
            val gw = route.gateway
            if (gw is Inet4Address && !gw.isAnyLocalAddress && !gw.isLoopbackAddress) {
                return gw.hostAddress
            }
        }
        return null
    }

    companion object {
        const val HOTSPOT_PORT = 45883
        const val HOST_DROPPED_PREFIX = "Hotspot host dropped"
    }
}
