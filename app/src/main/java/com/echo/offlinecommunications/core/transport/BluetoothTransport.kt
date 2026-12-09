package com.echo.offlinecommunications.core.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import com.echo.offlinecommunications.core.protocol.EchoProtocol
import com.echo.offlinecommunications.domain.TransportType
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
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Fallback offline transport using Bluetooth Classic RFCOMM sockets for voice/data
 * paired with BLE advertising & scanning for low-energy ECHO beacon discovery.
 *
 * BLE alone is not assumed to carry live audio across heterogeneous Android hardware;
 * RFCOMM provides reliable framed bidirectional transfer for low-bandwidth Opus voice and text.
 */
@SuppressLint("MissingPermission")
class BluetoothTransport(
    private val context: Context,
    private val permissionManager: EchoPermissionManager,
    private val logger: DiagnosticsLogger
) : EchoTransport {

    override val transportType: TransportType = TransportType.BLUETOOTH

    private val _state = MutableStateFlow(TransportState.IDLE)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val _connectedEndpointIds = MutableStateFlow<Set<String>>(emptySet())
    override val connectedEndpointIds: StateFlow<Set<String>> = _connectedEndpointIds.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bluetoothManager: BluetoothManager? by lazy {
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    }
    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private var serverSocket: BluetoothServerSocket? = null
    private var acceptJob: Job? = null
    private var discoveryJob: Job? = null
    private var receiverRegistered = false
    private var isBleAdvertising = false
    private var isBleScanning = false

    private val links = ConcurrentHashMap<String, BtSocketLink>()
    private val knownDevices = ConcurrentHashMap<String, BluetoothDevice>()
    @Volatile
    private var localName: String = "ECHO"

    private class BtSocketLink(
        val address: String,
        val socket: BluetoothSocket,
        val output: DataOutputStream
    ) {
        @Volatile
        var readJob: Job? = null
    }

    override fun isSupported(): Boolean {
        val bt = adapter ?: return false
        return bt.isEnabled
    }

    override fun hasRequiredPermissions(): Boolean = permissionManager.audit().bluetoothGranted

    override suspend fun start(localDisplayName: String, lowPowerMode: Boolean): Result<Unit> {
        val bt = adapter
        if (bt == null) {
            _state.value = TransportState.UNAVAILABLE
            return Result.failure(IllegalStateException("Bluetooth hardware unavailable"))
        }
        if (!bt.isEnabled) {
            _state.value = TransportState.UNAVAILABLE
            return Result.failure(IllegalStateException("Bluetooth is turned off"))
        }
        if (!hasRequiredPermissions()) {
            _state.value = TransportState.ERROR
            return Result.failure(SecurityException("Missing Bluetooth permissions"))
        }

        _state.value = TransportState.STARTING
        localName = localDisplayName
        registerDiscoveryReceiver()
        startRfcommServer(bt)
        startBleAdvertising(bt, localDisplayName)
        emitBondedDevices(bt)
        startDiscovery(lowPowerMode)
        _state.value = TransportState.ACTIVE
        logger.log("BT", "Bluetooth RFCOMM + BLE beacon transport started")
        return Result.success(Unit)
    }

    override suspend fun updateAdvertisedName(localDisplayName: String, lowPowerMode: Boolean): Result<Unit> {
        val bt = adapter ?: return Result.success(Unit)
        if (_state.value != TransportState.ACTIVE || !bt.isEnabled) return Result.success(Unit)
        if (localName == localDisplayName && isBleAdvertising) return Result.success(Unit)
        localName = localDisplayName
        stopBleAdvertising()
        startBleAdvertising(bt, localDisplayName)
        return Result.success(Unit)
    }

    override suspend fun refreshAdvertisingAndDiscovery(localDisplayName: String, lowPowerMode: Boolean) {
        val bt = adapter ?: return
        if (_state.value != TransportState.ACTIVE || !bt.isEnabled) return
        localName = localDisplayName
        if (acceptJob?.isActive != true) {
            startRfcommServer(bt)
        }
        stopBleAdvertising()
        startBleAdvertising(bt, localDisplayName)
        stopDiscovery()
        startDiscovery(lowPowerMode)
    }

    override suspend fun stop() {
        discoveryJob?.cancel()
        discoveryJob = null
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        stopBleAdvertising()
        stopBleScanning()
        runCatching { adapter?.cancelDiscovery() }
        unregisterDiscoveryReceiver()
        links.values.toList().forEach { closeLinkIfCurrent(it.address, it, "Transport stopped") }
        knownDevices.clear()
        _connectedEndpointIds.value = emptySet()
        _state.value = TransportState.IDLE
        logger.log("BT", "Bluetooth transport stopped")
    }

    override suspend fun startDiscovery(lowPowerMode: Boolean) {
        val bt = adapter ?: return
        if (!bt.isEnabled || !hasRequiredPermissions()) return
        startBleScanning(bt, lowPowerMode)

        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            val intervalMs = if (lowPowerMode) 40_000L else 20_000L
            while (isActive) {
                runCatching {
                    if (!bt.isDiscovering) {
                        bt.startDiscovery()
                    }
                }
                delay(intervalMs)
            }
        }
    }

    override suspend fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        stopBleScanning()
        runCatching { adapter?.cancelDiscovery() }
    }

    override suspend fun requestConnection(endpointId: String, localDisplayName: String): Result<Unit> =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val bt = adapter ?: return@withContext Result.failure(IllegalStateException("Bluetooth adapter unavailable"))
            if (!hasRequiredPermissions()) {
                return@withContext Result.failure(SecurityException("Bluetooth permission denied"))
            }

            val device = knownDevices[endpointId] ?: runCatching { bt.getRemoteDevice(endpointId) }.getOrNull()
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown Bluetooth device $endpointId"))

            runCatching {
                if (bt.isDiscovering) bt.cancelDiscovery()
                val socket = device.createInsecureRfcommSocketToServiceRecord(ECHO_RFCOMM_UUID)
                socket.connect()
                attachSocket(device.address, device.name ?: device.address, socket)
            }.onFailure {
                logger.log("BT", "RFCOMM connect failed ($endpointId): ${it.message}", isError = true)
                _events.tryEmit(
                    TransportEvent.ConnectionFailed(endpointId, TransportType.BLUETOOTH, it.message ?: "RFCOMM error")
                )
            }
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
            ?: return Result.failure(IllegalStateException("No RFCOMM link for $endpointId"))
        return runCatching {
            synchronized(link.output) {
                link.output.writeInt(bytes.size)
                link.output.write(bytes)
                link.output.flush()
            }
        }.onFailure {
            logger.log("BT", "RFCOMM write error ($endpointId): ${it.message}", isError = true)
            closeLinkIfCurrent(endpointId, link, "RFCOMM write error")
        }
    }

    override suspend fun broadcastPayload(bytes: ByteArray, excludeEndpointId: String?) {
        links.keys.filter { it != excludeEndpointId }.forEach { addr ->
            sendPayload(addr, bytes)
        }
    }

    private fun startRfcommServer(bt: BluetoothAdapter) {
        acceptJob?.cancel()
        acceptJob = scope.launch {
            runCatching {
                val ss = bt.listenUsingInsecureRfcommWithServiceRecord("ECHO_RFCOMM", ECHO_RFCOMM_UUID)
                serverSocket = ss
                logger.log("BT", "RFCOMM listener active")
                while (isActive) {
                    val socket = ss.accept()
                    val remote = socket.remoteDevice
                    knownDevices[remote.address] = remote
                    attachSocket(remote.address, remote.name ?: remote.address, socket)
                }
            }.onFailure { ex ->
                if (isActive) {
                    logger.log("BT", "RFCOMM server stopped: ${ex.message}", isError = true)
                }
            }
        }
    }

    private fun attachSocket(address: String, displayName: String, socket: BluetoothSocket) {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        val newLink = BtSocketLink(address, socket, output)
        // Silently replace any prior colliding RFCOMM socket without emitting a spurious disconnect.
        links.put(address, newLink)?.let { old ->
            old.readJob?.cancel()
            runCatching { old.socket.close() }
        }
        val readJob = scope.launch {
            try {
                while (isActive) {
                    val len = input.readInt()
                    if (len <= 0 || len > EchoProtocol.MAX_PAYLOAD_BYTES + 64) {
                        throw IllegalArgumentException("Invalid BT frame length $len")
                    }
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    _events.tryEmit(
                        TransportEvent.PayloadReceived(
                            endpointId = address,
                            transportType = TransportType.BLUETOOTH,
                            data = buf
                        )
                    )
                }
            } catch (_: EOFException) {
                closeLinkIfCurrent(address, newLink, "Peer closed RFCOMM")
            } catch (ex: Exception) {
                if (isActive) {
                    closeLinkIfCurrent(address, newLink, ex.message ?: "RFCOMM read failure")
                }
            }
        }
        newLink.readJob = readJob
        _connectedEndpointIds.value = links.keys.toSet()
        _events.tryEmit(
            TransportEvent.ConnectionEstablished(address, displayName, TransportType.BLUETOOTH)
        )
    }

    private fun closeLinkIfCurrent(address: String, expectedLink: BtSocketLink, reason: String) {
        if (!links.remove(address, expectedLink)) return
        expectedLink.readJob?.cancel()
        runCatching { expectedLink.socket.close() }
        _connectedEndpointIds.value = links.keys.toSet()
        _events.tryEmit(TransportEvent.Disconnected(address, TransportType.BLUETOOTH, reason))
    }

    private fun emitBondedDevices(bt: BluetoothAdapter) {
        runCatching { bt.bondedDevices }.getOrNull()?.forEach { device ->
            knownDevices[device.address] = device
            _events.tryEmit(
                TransportEvent.EndpointDiscovered(
                    DiscoveredEndpoint(
                        endpointId = device.address,
                        advertisedName = device.name ?: device.address,
                        transportType = TransportType.BLUETOOTH
                    )
                )
            )
        }
    }

    private fun startBleAdvertising(bt: BluetoothAdapter, displayName: String) {
        val advertiser = bt.bluetoothLeAdvertiser ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val nameBytes = encodeBleNameBytes(displayName, maxBytes = 20)
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(ECHO_BLE_SERVICE_UUID))
            .addServiceData(ParcelUuid(ECHO_BLE_SERVICE_UUID), nameBytes)
            .build()
        runCatching {
            advertiser.startAdvertising(settings, data, bleAdvertiseCallback)
            isBleAdvertising = true
        }
    }

    private fun encodeBleNameBytes(name: String, maxBytes: Int): ByteArray {
        var trimmed = name.ifBlank { "ECHO" }
        var bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
        while (bytes.size > maxBytes && trimmed.isNotEmpty()) {
            trimmed = trimmed.dropLast(1)
            bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
        }
        return bytes
    }

    private fun stopBleAdvertising() {
        if (!isBleAdvertising) return
        runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(bleAdvertiseCallback) }
        isBleAdvertising = false
    }

    private fun startBleScanning(bt: BluetoothAdapter, lowPowerMode: Boolean) {
        if (isBleScanning) return
        val scanner = bt.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(ECHO_BLE_SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(
                if (lowPowerMode) ScanSettings.SCAN_MODE_LOW_POWER
                else ScanSettings.SCAN_MODE_BALANCED
            )
            .build()
        runCatching {
            scanner.startScan(listOf(filter), settings, bleScanCallback)
            isBleScanning = true
        }
    }

    private fun stopBleScanning() {
        if (!isBleScanning) return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(bleScanCallback) }
        isBleScanning = false
    }

    private val bleAdvertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            logger.log("BT", "BLE discovery beacon active")
        }

        override fun onStartFailure(errorCode: Int) {
            logger.log("BT", "BLE beacon failed code=$errorCode")
        }
    }

    private val bleScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val res = result ?: return
            val dev = res.device ?: return
            knownDevices[dev.address] = dev
            val serviceData = res.scanRecord?.getServiceData(ParcelUuid(ECHO_BLE_SERVICE_UUID))
            val advName = serviceData?.let { String(it, StandardCharsets.UTF_8) }
                ?: dev.name
                ?: dev.address
            _events.tryEmit(
                TransportEvent.EndpointDiscovered(
                    DiscoveredEndpoint(
                        endpointId = dev.address,
                        advertisedName = advName,
                        transportType = TransportType.BLUETOOTH,
                        rssi = res.rssi
                    )
                )
            )
        }
    }

    private fun registerDiscoveryReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(btReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(btReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterDiscoveryReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(btReceiver) }
        receiverRegistered = false
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    if (device != null) {
                        knownDevices[device.address] = device
                        val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                        _events.tryEmit(
                            TransportEvent.EndpointDiscovered(
                                DiscoveredEndpoint(
                                    endpointId = device.address,
                                    advertisedName = device.name ?: device.address,
                                    transportType = TransportType.BLUETOOTH,
                                    rssi = if (rssi == Short.MIN_VALUE.toInt()) null else rssi
                                )
                            )
                        )
                    }
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (btState == BluetoothAdapter.STATE_OFF) {
                        _state.value = TransportState.UNAVAILABLE
                    } else if (btState == BluetoothAdapter.STATE_ON && _state.value == TransportState.UNAVAILABLE) {
                        _state.value = TransportState.ACTIVE
                    }
                }
            }
        }
    }

    companion object {
        val ECHO_RFCOMM_UUID: UUID = UUID.fromString("e540b010-4c6f-4d28-9f0a-7c8d11ec0001")
        val ECHO_BLE_SERVICE_UUID: UUID = UUID.fromString("0000EC40-0000-1000-8000-00805F9B34FB")
    }
}
