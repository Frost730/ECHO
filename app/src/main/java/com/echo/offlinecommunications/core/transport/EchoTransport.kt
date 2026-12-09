package com.echo.offlinecommunications.core.transport

import com.echo.offlinecommunications.domain.TransportType
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class TransportState {
    IDLE,
    STARTING,
    ACTIVE,
    RECONNECTING,
    ERROR,
    UNAVAILABLE
}

data class DiscoveredEndpoint(
    val endpointId: String,
    val advertisedName: String,
    val transportType: TransportType,
    val rssi: Int? = null
)

sealed interface TransportEvent {
    data class EndpointDiscovered(val endpoint: DiscoveredEndpoint) : TransportEvent
    data class EndpointLost(val endpointId: String, val transportType: TransportType) : TransportEvent

    /**
     * Triggered when an incoming or outgoing physical link requires user/SAS authentication verification.
     * For Nearby Connections, verificationDigits comes directly from Nearby ConnectionInfo.authenticationDigits.
     * For Wi-Fi Direct / Bluetooth / Hotspot, ECHO performs X25519 handshake and supplies the derived 4-digit SAS.
     */
    data class ConnectionInitiated(
        val endpointId: String,
        val endpointName: String,
        val transportType: TransportType,
        val verificationDigits: String?,
        val isIncoming: Boolean
    ) : TransportEvent

    data class ConnectionEstablished(
        val endpointId: String,
        val endpointName: String,
        val transportType: TransportType
    ) : TransportEvent

    data class ConnectionFailed(
        val endpointId: String,
        val transportType: TransportType,
        val reason: String
    ) : TransportEvent

    data class Disconnected(
        val endpointId: String,
        val transportType: TransportType,
        val reason: String
    ) : TransportEvent

    data class PayloadReceived(
        val endpointId: String,
        val transportType: TransportType,
        val data: ByteArray
    ) : TransportEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PayloadReceived) return false
            return endpointId == other.endpointId &&
                transportType == other.transportType &&
                data.contentEquals(other.data)
        }

        override fun hashCode(): Int {
            var result = endpointId.hashCode()
            result = 31 * result + transportType.hashCode()
            result = 31 * result + data.contentHashCode()
            return result
        }
    }

    data class TransportError(
        val transportType: TransportType,
        val message: String,
        val recoverable: Boolean
    ) : TransportEvent
}

interface EchoTransport {
    val transportType: TransportType
    val state: StateFlow<TransportState>
    val events: SharedFlow<TransportEvent>
    val connectedEndpointIds: StateFlow<Set<String>>

    fun isSupported(): Boolean
    fun hasRequiredPermissions(): Boolean

    suspend fun start(localDisplayName: String, lowPowerMode: Boolean): Result<Unit>
    suspend fun updateAdvertisedName(localDisplayName: String, lowPowerMode: Boolean): Result<Unit> =
        Result.success(Unit)
    suspend fun refreshAdvertisingAndDiscovery(localDisplayName: String, lowPowerMode: Boolean) {
        startDiscovery(lowPowerMode)
    }
    suspend fun stop()

    suspend fun startDiscovery(lowPowerMode: Boolean)
    suspend fun stopDiscovery()

    suspend fun requestConnection(endpointId: String, localDisplayName: String): Result<Unit>
    suspend fun acceptConnection(endpointId: String): Result<Unit>
    suspend fun rejectConnection(endpointId: String)
    suspend fun disconnectEndpoint(endpointId: String)

    suspend fun sendPayload(endpointId: String, bytes: ByteArray): Result<Unit>
    suspend fun sendPayloadToEndpoints(endpointIds: List<String>, bytes: ByteArray): Int = coroutineScope {
        if (endpointIds.isEmpty()) return@coroutineScope 0
        if (endpointIds.size == 1) {
            return@coroutineScope if (sendPayload(endpointIds.first(), bytes).isSuccess) 1 else 0
        }
        endpointIds.map { id -> async { sendPayload(id, bytes).isSuccess } }.awaitAll().count { it }
    }
    suspend fun broadcastPayload(bytes: ByteArray, excludeEndpointId: String? = null)
}
