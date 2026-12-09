package com.echo.offlinecommunications.core.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets

/**
 * JSON-encoded control & messaging payloads transported inside EchoProtocol binary frames.
 * Using explicit @Serializable DTOs with ignoreUnknownKeys and strict field validation.
 */
object ControlCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    inline fun <reified T> encode(value: T): ByteArray {
        return json.encodeToString(value).toByteArray(StandardCharsets.UTF_8)
    }

    inline fun <reified T> decode(bytes: ByteArray): Result<T> {
        return runCatching {
            val str = String(bytes, StandardCharsets.UTF_8)
            json.decodeFromString<T>(str)
        }
    }
}

@Serializable
data class HelloPayload(
    val deviceId: String,
    val alias: String,
    val publicKeyBase64: String,
    val ephemeralPublicKeyBase64: String,
    val supportedCodecs: List<String>,
    val isRelayOptIn: Boolean,
    val supportedTransports: List<String>,
    val protocolVersion: Int = 1
)

@Serializable
data class AuthConfirmPayload(
    val deviceId: String,
    val sasVerified: Boolean,
    val signatureProofBase64: String
)

@Serializable
data class PttControlPayload(
    val channelId: String,
    val speakerDeviceId: String,
    val speakerAlias: String,
    val coordinatorDeviceId: String,
    val leaseDurationMs: Long = 30_000L,
    val sequence: Long = 0L,
    val reason: String? = null
)

@Serializable
data class EncryptedEnvelopePayload(
    val messageId: String,
    val channelId: String,
    val senderDeviceId: String,
    val recipientDeviceId: String? = null,
    val keyEpoch: Int,
    val counter: Long,
    val nonceBase64: String,
    val ciphertextBase64: String,
    val isEncrypted: Boolean
)

@Serializable
data class PlainTextPayload(
    val messageId: String,
    val channelId: String,
    val senderDeviceId: String,
    val senderAlias: String,
    val recipientDeviceId: String? = null,
    val content: String,
    val timestampMs: Long
)

@Serializable
data class TextAckPayload(
    val messageId: String,
    val channelId: String,
    val ackByDeviceId: String,
    val timestampMs: Long
)

@Serializable
data class ChannelSyncPayload(
    val channelId: String,
    val number: Int,
    val name: String,
    val ownerDeviceId: String,
    val isPrivateProtected: Boolean,
    val memberIds: List<String>,
    val keyEpoch: Int,
    val action: String, // "CREATE", "ADVERTISE", "JOIN", "LEAVE", "RENAME", "TRANSFER_OWNER", "INVITE_INFO", "MEMBER_APPROVED"
    val ownerAlias: String = ""
)

@Serializable
data class ChannelJoinRequestPayload(
    val channelId: String,
    val channelName: String,
    val requesterDeviceId: String,
    val requesterAlias: String,
    val timestampMs: Long
)

@Serializable
data class ChannelJoinDecisionPayload(
    val channelId: String,
    val channelName: String,
    val ownerDeviceId: String,
    val ownerAlias: String,
    val requesterDeviceId: String,
    val approved: Boolean,
    val reason: String = ""
)

/**
 * Packs/unpacks an optional active custom channel hint into the Nearby/BT advertised endpoint name
 * without breaking trusted peer alias matching.
 */
object ChannelBeaconCodec {
    data class DecodedBeacon(
        val peerAlias: String,
        val advertisedChannelName: String? = null,
        val isPrivateProtected: Boolean = false
    )

    fun encode(alias: String, channelName: String?, isPrivateProtected: Boolean): String {
        val cleanAlias = alias.replace("|", "").trim().take(18).ifBlank { "ECHO" }
        val cleanCh = channelName?.replace("|", "")?.trim()?.take(16).orEmpty()
        if (cleanCh.isEmpty()) return cleanAlias
        val visibilityTag = if (isPrivateProtected) "L" else "P"
        return "$cleanAlias|$visibilityTag:$cleanCh"
    }

    fun decode(rawEndpointName: String): DecodedBeacon {
        val sepIndex = rawEndpointName.lastIndexOf('|')
        if (sepIndex <= 0 || sepIndex + 3 > rawEndpointName.length) {
            return DecodedBeacon(peerAlias = rawEndpointName)
        }
        val tagAndName = rawEndpointName.substring(sepIndex + 1)
        val isPrivate = when {
            tagAndName.startsWith("L:") -> true
            tagAndName.startsWith("P:") -> false
            else -> return DecodedBeacon(peerAlias = rawEndpointName)
        }
        val channelName = tagAndName.substring(2).trim().ifBlank { null }
            ?: return DecodedBeacon(peerAlias = rawEndpointName)
        val peerAlias = rawEndpointName.substring(0, sepIndex).trim().ifBlank { rawEndpointName }
        return DecodedBeacon(
            peerAlias = peerAlias,
            advertisedChannelName = channelName,
            isPrivateProtected = isPrivate
        )
    }
}

@Serializable
data class ChannelKeyDistPayload(
    val channelId: String,
    val keyEpoch: Int,
    val peerSessionEpoch: Int = 1,
    val encryptedChannelKeyBase64: String,
    val nonceBase64: String,
    val senderDeviceId: String,
    val counter: Long
)

@Serializable
data class SosAlertPayload(
    val alertId: String,
    val senderDeviceId: String,
    val senderAlias: String,
    val timestampMs: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val hopCount: Int = 0
)

@Serializable
data class SosAckPayload(
    val alertId: String,
    val ackDeviceId: String,
    val ackAlias: String,
    val timestampMs: Long
)

@Serializable
data class SosCancelPayload(
    val alertId: String,
    val senderDeviceId: String,
    val timestampMs: Long
)

@Serializable
data class MeshNeighborEntry(
    val deviceId: String,
    val alias: String,
    val hopCount: Int,
    val isRelayOptIn: Boolean,
    val qualityScore: Int
)

@Serializable
data class MeshTopologyPayload(
    val originDeviceId: String,
    val originAlias: String,
    val isRelayOptIn: Boolean,
    val sequence: Long,
    val neighbors: List<MeshNeighborEntry>
)

@Serializable
data class MeshEnvelopePayload(
    val packetId: String,
    val originDeviceId: String,
    val destinationDeviceId: String?, // null = channel/broadcast flood
    val channelId: String?,
    val hopCount: Int,
    val ttl: Int,
    val innerPacketType: Byte,
    val innerPayloadBase64: String
)

@Serializable
data class KeyRotatePayload(
    val senderDeviceId: String,
    val newEpoch: Int,
    val newEphemeralPublicKeyBase64: String,
    val isAck: Boolean = false
)

@Serializable
data class PingPongPayload(
    val senderDeviceId: String,
    val pingId: Long,
    val sentAtMs: Long
)
