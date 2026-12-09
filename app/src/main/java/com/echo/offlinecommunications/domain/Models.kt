package com.echo.offlinecommunications.domain

enum class TransportType(val displayName: String, val shortCode: String) {
    NEARBY("Nearby Connections", "NEARBY"),
    WIFI_DIRECT("Wi-Fi Direct", "WFD"),
    BLUETOOTH("Bluetooth RFCOMM", "BT"),
    LOCAL_HOTSPOT("Local Hotspot", "HOTSPOT")
}

enum class TransportSelectionMode(val displayName: String, val description: String) {
    AUTOMATIC("Automatic", "Best available offline radio"),
    NEARBY_ONLY("Nearby Connections", "Google Nearby (P2P_CLUSTER / P2P)"),
    WIFI_DIRECT_ONLY("Wi-Fi Direct", "Direct 802.11 P2P (no GMS/router)"),
    BLUETOOTH_ONLY("Bluetooth", "RFCOMM voice + BLE beacon"),
    LOCAL_HOTSPOT_ONLY("Local Hotspot", "Local-only Wi-Fi AP + QR")
}

enum class PttRadioState(val label: String) {
    OFFLINE("OFFLINE"),
    DISCOVERING("DISCOVERING"),
    CONNECTING("CONNECTING"),
    READY("READY"),
    REQUESTING_TX("REQUESTING TX"),
    TRANSMITTING("TRANSMITTING"),
    RECEIVING("RECEIVING"),
    CHANNEL_BUSY("CHANNEL BUSY"),
    RECONNECTING("RECONNECTING"),
    CONNECTION_LOST("CONNECTION LOST"),
    ERROR("ERROR")
}

enum class PeerAuthState {
    DISCOVERED,
    CONNECTING,
    AWAITING_VERIFICATION,
    AUTHENTICATED,
    REJECTED,
    BLOCKED,
    DISCONNECTED
}

enum class AudioCodecType(val wireName: String) {
    OPUS_16K("OPUS16"),
    OPUS_48K("OPUS48"),
    PCM_16K("PCM16")
}

enum class AudioOutputRoute(val displayName: String) {
    SPEAKER("Speaker"),
    EARPIECE("Earpiece"),
    WIRED_HEADSET("Wired Headset"),
    BLUETOOTH_HEADSET("Bluetooth Headset")
}

enum class AudioQualityProfile(
    val displayName: String,
    val sampleRateHz: Int,
    val opusBitrateBps: Int
) {
    LOW_BANDWIDTH("Low Bandwidth (12 kbps)", 16000, 12000),
    BALANCED("Balanced Voice (20 kbps)", 16000, 20000),
    HIGH_CLARITY("High Clarity (32 kbps)", 48000, 32000)
}

data class PeerDevice(
    val deviceId: String,
    val alias: String,
    val endpointId: String,
    val transportType: TransportType,
    val authState: PeerAuthState,
    val verificationCode: String? = null,
    val isIncomingConnection: Boolean = false,
    val publicKeyBase64: String? = null,
    val keyFingerprint: String? = null,
    val isDirect: Boolean = true,
    val hopCount: Int = 1,
    val viaDeviceId: String? = null,
    val isRelayOptIn: Boolean = false,
    val supportedTransports: Set<TransportType> = setOf(transportType),
    val rssiOrQuality: Int? = null,
    val measuredLatencyMs: Long? = null,
    val lastSeenEpochMs: Long = System.currentTimeMillis(),
    val advertisedChannelName: String? = null,
    val advertisedChannelPrivate: Boolean = false
)

enum class ChannelType {
    GROUP,
    PRIVATE
}

enum class ChannelSecurityStatus(val label: String, val isEncrypted: Boolean) {
    OPEN_UNENCRYPTED("OPEN (UNENCRYPTED)", false),
    E2EE_PROTECTED("E2EE PROTECTED", true),
    E2EE_DIRECT("E2EE DIRECT", true)
}

data class Channel(
    val channelId: String,
    val number: Int,
    val name: String,
    val type: ChannelType,
    val ownerDeviceId: String,
    val ownerAlias: String = "",
    val isPrivateProtected: Boolean,
    val securityStatus: ChannelSecurityStatus,
    val memberIds: Set<String> = emptySet(),
    val activeSpeakerId: String? = null,
    val activeSpeakerAlias: String? = null,
    val keyEpoch: Int = 1,
    val unreadCount: Int = 0
)

data class ChannelJoinRequest(
    val requestId: String,
    val channelId: String,
    val channelName: String,
    val channelNumber: Int,
    val isPrivateProtected: Boolean,
    val requesterDeviceId: String,
    val requesterAlias: String,
    val requestedAtMs: Long
)

enum class MessageDeliveryStatus {
    SENDING,
    SENT_TO_TRANSPORT,
    DELIVERED_ACK,
    RELAYED,
    FAILED
}

data class ChatMessage(
    val messageId: String,
    val channelId: String,
    val senderDeviceId: String,
    val senderAlias: String,
    val recipientDeviceId: String? = null,
    val content: String,
    val timestampMs: Long,
    val isOutgoing: Boolean,
    val isEncrypted: Boolean,
    val hopCount: Int = 0,
    val deliveryStatus: MessageDeliveryStatus = MessageDeliveryStatus.SENDING
)

data class SosAlert(
    val alertId: String,
    val senderDeviceId: String,
    val senderAlias: String,
    val timestampMs: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val hopCount: Int = 0,
    val isCancelled: Boolean = false,
    val acknowledgedByAliases: Map<String, String> = emptyMap(),
    val isLocalOrigin: Boolean = false
)

data class MeshRouteInfo(
    val destinationDeviceId: String,
    val destinationAlias: String,
    val nextHopDeviceId: String,
    val hopCount: Int,
    val isDirect: Boolean,
    val isRelayNode: Boolean,
    val expiresAtMs: Long,
    val qualityScore: Int
)

data class TransportHealthSnapshot(
    val activeTransport: TransportType?,
    val selectedMode: TransportSelectionMode,
    val isPlayServicesAvailable: Boolean,
    val isWifiEnabled: Boolean,
    val isBluetoothEnabled: Boolean,
    val directPeerCount: Int,
    val reachablePeerCount: Int,
    val avgLatencyMs: Long?,
    val lastSwitchReason: String?,
    val hotspotCredentials: HotspotCredentials? = null,
    val minLatencyMs: Long? = null,
    val maxLatencyMs: Long? = null
)

data class HotspotCredentials(
    val ssid: String,
    val passphrase: String,
    val hostAddress: String,
    val port: Int,
    val isLocalOnly: Boolean = true
)

data class AudioMetricsSnapshot(
    val activeCodec: AudioCodecType,
    val sampleRateHz: Int,
    val bitrateBps: Int,
    val outputRoute: AudioOutputRoute,
    val jitterBufferDepthFrames: Int,
    val droppedStalePackets: Long,
    val lostPackets: Long,
    val estimatedLatencyMs: Long,
    val waveformSamples: List<Float>
)

data class DiagnosticEvent(
    val timestampMs: Long,
    val category: String,
    val message: String,
    val isError: Boolean = false
)

data class UserSettings(
    val deviceAlias: String = "",
    val transportMode: TransportSelectionMode = TransportSelectionMode.AUTOMATIC,
    val audioQuality: AudioQualityProfile = AudioQualityProfile.BALANCED,
    val preferredOutputRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER,
    val notificationSoundsEnabled: Boolean = true,
    val hapticFeedbackEnabled: Boolean = true,
    val meshRelayEnabled: Boolean = false,
    val meshMaxHops: Int = 2,
    val experimentalMeshVoiceEnabled: Boolean = false,
    val batterySavingMode: Boolean = false,
    val maxPttDurationSec: Int = 30,
    val sosIncludeLocation: Boolean = false,
    val autoTrustKnownPeers: Boolean = true
)
